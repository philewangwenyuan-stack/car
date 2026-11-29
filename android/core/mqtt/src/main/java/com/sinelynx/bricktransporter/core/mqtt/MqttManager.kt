package com.sinelynx.bricktransporter.core.mqtt

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficDirection
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficEvent
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficObserver
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficObserverHub
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficStage
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficType
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.MqttClientPersistence
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.eclipse.paho.client.mqttv3.persist.MqttDefaultFilePersistence
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 基于 Eclipse Paho [MqttAsyncClient] 的轻量封装：状态 [connectionState]、连接、手动断开、可选自动重连。
 *
 * 线程：对外 [connect]、[disconnect]、[publish]、[subscribe]、[unsubscribe] 使用 [Dispatchers.IO]；
 * Paho 回调内通过 [lock] 与 [connectionState] 同步。
 *
 * 边界：本类只维护 MQTT 连接、订阅和消息分发；断网提示、后台保活、业务级重连策略由上层处理。
 */
@Singleton
class MqttManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
) {

    private val lock = Any()
    private var client: MqttAsyncClient? = null
    private var lastConfig: MqttBrokerConfig? = null
    private val subscriptions = linkedMapOf<String, Int>()

    /** 用户主动断开时为 true；再次 [connect] 时清除。 */
    private var userClosed: Boolean = false

    private val _connectionState = MutableStateFlow<MqttConnectionState>(MqttConnectionState.Disconnected)
    val connectionState: StateFlow<MqttConnectionState> = _connectionState.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<MqttInboundMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<MqttInboundMessage> = _incomingMessages.asSharedFlow()

    private var messageListener: MqttMessageListener? = null
    private val messageListeners = linkedSetOf<MqttMessageListener>()

    // MQTT_DEBUG_MODE_BEGIN - 上线前可与 feature:debug 一并删除。
    private val trafficObserverHub = MqttTrafficObserverHub { error ->
        Log.w(TAG, "MQTT debug observer failed", error)
    }
    private val trafficEventIds = AtomicLong(0L)

    fun addTrafficObserver(observer: MqttTrafficObserver): AutoCloseable {
        return trafficObserverHub.add(observer)
    }

    internal fun reportDecodeFailure(topic: String, reason: String) {
        notifyTraffic {
            MqttTrafficEvent(
                id = nextTrafficId(),
                direction = MqttTrafficDirection.INBOUND,
                type = MqttTrafficType.MESSAGE,
                stage = MqttTrafficStage.FAILED,
                topic = topic,
                detail = reason,
            )
        }
    }
    // MQTT_DEBUG_MODE_END

    /**
     * 兼容旧调用方式。新业务优先收集 [incomingMessages] 或使用 [addMessageListener]。
     */
    fun setMessageListener(listener: MqttMessageListener?) {
        synchronized(lock) { messageListener = listener }
    }

    /**
     * 原始MQTT数据监听，该方案未经过数据自动解析。非Flow方式
     */
    fun addMessageListener(listener: MqttMessageListener): AutoCloseable {
        synchronized(lock) { messageListeners += listener }
        return AutoCloseable {
            synchronized(lock) { messageListeners -= listener }
        }
    }

    /**
     * 建立连接。若已有连接会先安全关闭再连。
     *
     * @return 成功为 [Result.success]，否则 [Result.failure]（状态会变为 [MqttConnectionState.Failed]）。
     */
    suspend fun connect(config: MqttBrokerConfig): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            validateConfig(config)
        } catch (e: IllegalArgumentException) {
            synchronized(lock) {
                _connectionState.value = MqttConnectionState.Failed(e)
            }
            notifyConnection(MqttTrafficStage.FAILED, e.message)
            return@withContext Result.failure(e)
        }

        synchronized(lock) {
            userClosed = false
            lastConfig = config
            _connectionState.value = MqttConnectionState.Connecting
        }
        notifyConnection(MqttTrafficStage.STARTED, config.serverUri)

        try {
            closeClientLockedOutOnly()
        } catch (e: Exception) {
            Log.w(TAG, "close before connect", e)
        }

        val newClient = try {
            MqttAsyncClient(
                config.serverUris.firstOrNull() ?: config.serverUri,
                config.clientId,
                createPersistence(config),
            )
        } catch (e: MqttException) {
            synchronized(lock) {
                _connectionState.value = MqttConnectionState.Failed(e)
            }
            notifyConnection(MqttTrafficStage.FAILED, e.message)
            return@withContext Result.failure(e)
        }

        val options = MqttConnectOptions().apply {
            isCleanSession = config.cleanSession
            keepAliveInterval = config.keepAliveSeconds
            connectionTimeout = config.connectionTimeoutSeconds
            isAutomaticReconnect = config.automaticReconnect
            maxReconnectDelay = config.maxReconnectDelayMs
            if (config.serverUris.isNotEmpty()) {
                serverURIs = config.serverUris.toTypedArray()
            }
            userName = config.username
            if (config.password != null) {
                password = config.password.toCharArray()
            }
            if (config.willTopic != null && config.willPayload != null) {
                setWill(config.willTopic, config.willPayload, config.willQos, config.willRetained)
            }
        }

        newClient.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                LogUtils.d(TAG, "connectComplete: ${reconnect}")
                val subscriptionsToRestore = synchronized(lock) {
                    if (userClosed) return
                    _connectionState.value = MqttConnectionState.Connected(fromAutomaticReconnect = reconnect)
                    // 持久会话：进程内订阅表在断线重连或 Broker 补发前需恢复订阅
                    if (reconnect || lastConfig?.cleanSession == false) {
                        subscriptions.toMap()
                    } else {
                        emptyMap()
                    }
                }
                notifyConnection(
                    MqttTrafficStage.SUCCEEDED,
                    if (reconnect) "自动重连成功：${serverURI.orEmpty()}" else "连接成功：${serverURI.orEmpty()}",
                )
                if (subscriptionsToRestore.isNotEmpty()) {
                    restoreSubscriptions(newClient, subscriptionsToRestore)
                }
            }

            override fun connectionLost(cause: Throwable?) {
                LogUtils.d(TAG, "connectionLost: ${cause?.message ?: "null"}")
                synchronized(lock) {
                    if (userClosed) {
                        _connectionState.value = MqttConnectionState.Disconnected
                        return
                    }
                    val auto = lastConfig?.automaticReconnect == true
                    if (auto) {
                        _connectionState.value = MqttConnectionState.Reconnecting
                    } else {
                        _connectionState.value = if (cause != null) {
                            MqttConnectionState.Failed(cause)
                        } else {
                            MqttConnectionState.Disconnected
                        }
                    }
                }
                notifyConnection(
                    if (cause == null) MqttTrafficStage.INFO else MqttTrafficStage.FAILED,
                    cause?.message ?: "连接已断开",
                )
                if (cause != null) {
                    Log.w(TAG, "connectionLost", cause)
                }
            }

            override fun messageArrived(topic: String?, message: MqttMessage?) {
                if (topic == null || message == null) return
                val inbound = MqttInboundMessage(
                    topic = topic,
                    payload = (message.payload ?: ByteArray(0)).copyOf(),
                    qos = message.qos,
                    retained = message.isRetained,
                )
                LogUtils.d(TAG, "messageArrived: ${inbound.topic}")
                notifyTraffic {
                    MqttTrafficEvent(
                        id = nextTrafficId(),
                        direction = MqttTrafficDirection.INBOUND,
                        type = MqttTrafficType.MESSAGE,
                        stage = MqttTrafficStage.INFO,
                        topic = inbound.topic,
                        payload = inbound.payload.copyOf(),
                        qos = inbound.qos,
                        retained = inbound.retained,
                    )
                }
                _incomingMessages.tryEmit(inbound)
                val listeners = synchronized(lock) {
                    buildList {
                        messageListener?.let(::add)
                        addAll(messageListeners)
                    }
                }
                listeners.forEach { listener ->
                    try {
                        listener.onMessage(inbound.topic, inbound.payload.copyOf())
                    } catch (e: Exception) {
                        Log.w(TAG, "message listener failed", e)
                    }
                }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })

        synchronized(lock) { client = newClient }

        return@withContext suspendCancellableCoroutine { cont ->
            try {
                newClient.connect(options, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        if (cont.isActive) cont.resume(Result.success(Unit))
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        val err = exception ?: IllegalStateException("MQTT connect failed")
                        abandonClient(newClient)
                        synchronized(lock) {
                            if (!userClosed) {
                                _connectionState.value = MqttConnectionState.Failed(err)
                            }
                        }
                        notifyConnection(MqttTrafficStage.FAILED, err.message)
                        if (cont.isActive) {
                            cont.resume(Result.failure(err))
                        }
                    }
                })
            } catch (e: MqttException) {
                abandonClient(newClient)
                synchronized(lock) {
                    _connectionState.value = MqttConnectionState.Failed(e)
                }
                notifyConnection(MqttTrafficStage.FAILED, e.message)
                if (cont.isActive) cont.resume(Result.failure(e))
            }

            cont.invokeOnCancellation {
                try {
                    if (newClient.isConnected) {
                        newClient.disconnect()
                    }
                    newClient.close()
                } catch (_: Exception) {
                }
                synchronized(lock) {
                    if (client === newClient) client = null
                    _connectionState.value = MqttConnectionState.Disconnected
                }
            }
        }
    }

    /**
     * 手动断开：停止 Paho 自动重连，关闭客户端，状态为 [MqttConnectionState.Disconnected]。
     */
    suspend fun disconnect() = withContext(Dispatchers.IO) {
        val toClose = synchronized(lock) {
            userClosed = true
            val c = client
            client = null
            c
        }
        if (toClose == null) {
            synchronized(lock) { _connectionState.value = MqttConnectionState.Disconnected }
            return@withContext
        }
        try {
            if (toClose.isConnected) {
                val token = toClose.disconnect(5_000, null, null)
                token.waitForCompletion(10_000)
            }
        } catch (e: Exception) {
            Log.w(TAG, "disconnect", e)
        } finally {
            try {
                toClose.close()
            } catch (e: Exception) {
                Log.w(TAG, "close after disconnect", e)
            }
            synchronized(lock) {
                _connectionState.value = MqttConnectionState.Disconnected
            }
            notifyConnection(MqttTrafficStage.INFO, "用户主动断开")
        }
    }

    suspend fun publish(
        topic: String,
        payload: ByteArray,
        qos: Int = 1,
        retained: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        validateTopic(topic)
        validateQos(qos)
        val c = requireConnectedClient()
        val message = MqttMessage(payload).apply {
            this.qos = qos
            isRetained = retained
        }
        val trafficId = nextTrafficId()
        notifyPublish(trafficId, topic, payload, qos, retained, MqttTrafficStage.STARTED)
        LogUtils.d(TAG, "mqttStatus : ${client?.isConnected} publish: $topic")
        suspendCancellableCoroutine { cont ->
            try {
                c.publish(topic, message, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        notifyPublish(trafficId, topic, payload, qos, retained, MqttTrafficStage.SUCCEEDED)
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        LogUtils.d(TAG, "publish failed: ${exception?.message ?: "null"}")
                        notifyPublish(
                            trafficId,
                            topic,
                            payload,
                            qos,
                            retained,
                            MqttTrafficStage.FAILED,
                            exception?.message,
                        )
                        if (cont.isActive) {
                            cont.resumeWithException(exception ?: IllegalStateException("MQTT operation failed"))
                        }
                    }
                })
            } catch (e: MqttException) {
                notifyPublish(
                    trafficId,
                    topic,
                    payload,
                    qos,
                    retained,
                    MqttTrafficStage.FAILED,
                    e.message,
                )
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    suspend fun subscribe(topic: String, qos: Int = 1) = withContext(Dispatchers.IO) {
        validateTopic(topic)
        validateQos(qos)
        val c = requireConnectedClient()
        suspendCancellableCoroutine { cont ->
            try {
                c.subscribe(topic, qos, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        synchronized(lock) { subscriptions[topic] = qos }
                        notifySubscription(topic, qos, MqttTrafficStage.SUCCEEDED, "订阅成功")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        notifySubscription(topic, qos, MqttTrafficStage.FAILED, exception?.message)
                        if (cont.isActive) {
                            cont.resumeWithException(exception ?: IllegalStateException("MQTT operation failed"))
                        }
                    }
                })
            } catch (e: MqttException) {
                notifySubscription(topic, qos, MqttTrafficStage.FAILED, e.message)
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    suspend fun unsubscribe(topic: String) = withContext(Dispatchers.IO) {
        validateTopic(topic)
        val c = synchronized(lock) {
            subscriptions.remove(topic)
            client
        }
        if (c == null || !c.isConnected) return@withContext
        suspendCancellableCoroutine { cont ->
            try {
                c.unsubscribe(topic, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        notifySubscription(topic, null, MqttTrafficStage.SUCCEEDED, "取消订阅成功")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        notifySubscription(topic, null, MqttTrafficStage.FAILED, exception?.message)
                        if (cont.isActive) {
                            cont.resumeWithException(exception ?: IllegalStateException("MQTT operation failed"))
                        }
                    }
                })
            } catch (e: MqttException) {
                notifySubscription(topic, null, MqttTrafficStage.FAILED, e.message)
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    private fun restoreSubscriptions(clientRef: MqttAsyncClient, topics: Map<String, Int>) {
        topics.forEach { (topic, qos) ->
            try {
                clientRef.subscribe(topic, qos, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) = Unit

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        Log.w(TAG, "restore subscription failed: $topic", exception)
                    }
                })
            } catch (e: MqttException) {
                Log.w(TAG, "restore subscription failed: $topic", e)
            }
        }
    }

    /** 连接失败或弃用：从 [client] 摘除引用并 [MqttAsyncClient.close]。 */
    private fun abandonClient(clientRef: MqttAsyncClient) {
        synchronized(lock) {
            if (client === clientRef) {
                client = null
            }
        }
        try {
            clientRef.close()
        } catch (_: Exception) {
        }
    }

    private fun closeClientLockedOutOnly() {
        val old = synchronized(lock) {
            val o = client
            client = null
            o
        }
        old?.let { o ->
            try {
                if (o.isConnected) {
                    o.disconnect(3_000, null, null).waitForCompletion(5_000)
                }
            } catch (_: Exception) {
            }
            try {
                o.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun requireConnectedClient(): MqttAsyncClient {
        val c = synchronized(lock) { client }
            ?: throw IllegalStateException(NOT_CONNECTED_MESSAGE)
        if (!c.isConnected) {
            throw IllegalStateException(NOT_CONNECTED_MESSAGE)
        }
        return c
    }

    private fun createPersistence(config: MqttBrokerConfig): MqttClientPersistence {
        if (config.cleanSession) {
            return MemoryPersistence()
        }
        val dirPath = config.persistenceDirectory?.takeIf { it.isNotBlank() }
            ?: File(appContext.filesDir, "mqtt/${config.clientId}").absolutePath
        File(dirPath).mkdirs()
        return MqttDefaultFilePersistence(dirPath)
    }

    private fun validateConfig(config: MqttBrokerConfig) {
        validateTopic(config.willTopic, allowNull = true)
        validateQos(config.willQos)
        require(config.serverUri.isNotBlank()) { "MQTT serverUri must not be blank" }
        require(config.serverUris.all { it.isNotBlank() }) { "MQTT serverUris must not contain blank entries" }
        require(config.clientId.isNotBlank()) { "MQTT clientId must not be blank" }
        require(config.keepAliveSeconds > 0) { "MQTT keepAliveSeconds must be greater than 0" }
        require(config.connectionTimeoutSeconds > 0) { "MQTT connectionTimeoutSeconds must be greater than 0" }
        require(config.maxReconnectDelayMs > 0) { "MQTT maxReconnectDelayMs must be greater than 0" }
        require((config.willTopic == null) == (config.willPayload == null)) {
            "MQTT willTopic and willPayload must be set together"
        }
    }

    private fun validateTopic(topic: String?, allowNull: Boolean = false) {
        if (allowNull && topic == null) return
        require(!topic.isNullOrBlank()) { "MQTT topic must not be blank" }
    }

    private fun validateQos(qos: Int) {
        require(qos in 0..2) { "MQTT qos must be between 0 and 2" }
    }

    // MQTT_DEBUG_MODE_BEGIN - 旁路观察辅助方法，不参与正式 MQTT 业务。
    private fun nextTrafficId(): Long = trafficEventIds.incrementAndGet()

    private fun notifyTraffic(eventFactory: () -> MqttTrafficEvent) {
        trafficObserverHub.notify(eventFactory)
    }

    private fun notifyConnection(stage: MqttTrafficStage, detail: String?) {
        notifyTraffic {
            MqttTrafficEvent(
                id = nextTrafficId(),
                direction = MqttTrafficDirection.SYSTEM,
                type = MqttTrafficType.CONNECTION,
                stage = stage,
                detail = detail,
            )
        }
    }

    private fun notifySubscription(
        topic: String,
        qos: Int?,
        stage: MqttTrafficStage,
        detail: String?,
    ) {
        notifyTraffic {
            MqttTrafficEvent(
                id = nextTrafficId(),
                direction = MqttTrafficDirection.SYSTEM,
                type = MqttTrafficType.SUBSCRIPTION,
                stage = stage,
                topic = topic,
                qos = qos,
                detail = detail,
            )
        }
    }

    private fun notifyPublish(
        id: Long,
        topic: String,
        payload: ByteArray,
        qos: Int,
        retained: Boolean,
        stage: MqttTrafficStage,
        detail: String? = null,
    ) {
        notifyTraffic {
            MqttTrafficEvent(
                id = id,
                direction = MqttTrafficDirection.OUTBOUND,
                type = MqttTrafficType.PUBLISH,
                stage = stage,
                topic = topic,
                payload = payload.copyOf(),
                qos = qos,
                retained = retained,
                detail = detail,
            )
        }
    }
    // MQTT_DEBUG_MODE_END

    companion object {
        private const val TAG = "MqttManager"
        private const val NOT_CONNECTED_MESSAGE = "MQTT client is not connected"
    }
}

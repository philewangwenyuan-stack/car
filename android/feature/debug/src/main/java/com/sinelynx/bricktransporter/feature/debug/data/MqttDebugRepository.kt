package com.sinelynx.bricktransporter.feature.debug.data

import com.sinelynx.bricktransporter.core.data.di.ApplicationScope
import com.sinelynx.bricktransporter.core.mqtt.MqttManager
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficDirection
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficEvent
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficObserver
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficStage
import com.sinelynx.bricktransporter.core.mqtt.debug.MqttTrafficType
import com.sinelynx.bricktransporter.core.util.storage.MMKVKey
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Singleton
class MqttDebugRepository @Inject constructor(
    private val mqttManager: MqttManager,
    private val mmkvUtils: MMKVUtils,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    private val lock = Any()
    private val normalEvents = Channel<MqttTrafficEvent>(capacity = NORMAL_EVENT_QUEUE_CAPACITY)
    private val pendingStatuses = ConcurrentHashMap<String, MqttTrafficEvent>()
    private val statusFlushJobs = ConcurrentHashMap<String, Job>()
    private var observerRegistration: AutoCloseable? = null

    private val _snapshot = MutableStateFlow(
        MqttDebugSnapshot(
            enabled = mmkvUtils.getBoolean(MMKVKey.DEBUG_MQTT_MODE_ENABLED, false),
            connectionState = mqttManager.connectionState.value,
        ),
    )
    val snapshot: StateFlow<MqttDebugSnapshot> = _snapshot.asStateFlow()

    private val observer = MqttTrafficObserver(::onTraffic)

    init {
        applicationScope.launch {
            mqttManager.connectionState.collect { state ->
                _snapshot.update { it.copy(connectionState = state) }
            }
        }
        applicationScope.launch {
            for (event in normalEvents) {
                if (_snapshot.value.enabled) {
                    addOrUpdateEvent(event.toDebugEvent())
                }
            }
        }
        if (_snapshot.value.enabled) {
            registerObserver()
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (_snapshot.value.enabled == enabled) return
        mmkvUtils.putBoolean(MMKVKey.DEBUG_MQTT_MODE_ENABLED, enabled)
        if (enabled) {
            _snapshot.update { it.copy(enabled = true) }
            registerObserver()
        } else {
            observerRegistration?.close()
            observerRegistration = null
            statusFlushJobs.values.forEach(Job::cancel)
            statusFlushJobs.clear()
            pendingStatuses.clear()
            while (normalEvents.tryReceive().isSuccess) Unit
            _snapshot.value = MqttDebugSnapshot(
                enabled = false,
                connectionState = mqttManager.connectionState.value,
            )
        }
    }

    fun clear() {
        statusFlushJobs.values.forEach(Job::cancel)
        statusFlushJobs.clear()
        pendingStatuses.clear()
        _snapshot.update { it.copy(events = emptyList(), deviceStatuses = emptyList()) }
    }

    private fun registerObserver() {
        if (observerRegistration == null) {
            observerRegistration = mqttManager.addTrafficObserver(observer)
        }
    }

    private fun onTraffic(event: MqttTrafficEvent) {
        if (!_snapshot.value.enabled) return
        val deviceId = event.topic?.let(::deviceIdFromMqttTopic)
        if (event.direction == MqttTrafficDirection.INBOUND && event.topic?.contains("/deviceData/") == true) {
            if (deviceId != null) enqueueLatestStatus(deviceId, event)
            return
        }
        normalEvents.trySend(event)
    }

    private fun enqueueLatestStatus(deviceId: String, event: MqttTrafficEvent) {
        pendingStatuses[deviceId] = event
        synchronized(lock) {
            if (statusFlushJobs[deviceId]?.isActive == true) return
            statusFlushJobs[deviceId] = applicationScope.launch {
                delay(STATUS_REFRESH_INTERVAL_MS)
                val latest = pendingStatuses.remove(deviceId)
                if (latest != null && _snapshot.value.enabled) {
                    val payload = PayloadFormatter.format(latest.payload ?: ByteArray(0))
                    val status = DeviceStatusSnapshot(
                        deviceId = deviceId,
                        timestampMillis = latest.timestampMillis,
                        topic = latest.topic.orEmpty(),
                        payloadSize = payload.originalSize,
                        payloadPreview = payload.preview,
                        payloadTruncated = payload.truncated,
                    )
                    _snapshot.update { current ->
                        current.copy(
                            deviceStatuses = (
                                current.deviceStatuses.filterNot { it.deviceId == deviceId } + status
                            ).sortedBy(DeviceStatusSnapshot::deviceId),
                        )
                    }
                }
                statusFlushJobs.remove(deviceId)
                if (_snapshot.value.enabled) {
                    pendingStatuses[deviceId]?.let { enqueueLatestStatus(deviceId, it) }
                }
            }
        }
    }

    private fun addOrUpdateEvent(event: DebugEvent) {
        _snapshot.update { current ->
            current.copy(events = upsertBoundedEvent(current.events, event))
        }
    }

    private fun MqttTrafficEvent.toDebugEvent(): DebugEvent {
        val formattedPayload = payload?.let(PayloadFormatter::format)
        return DebugEvent(
            id = id,
            timestampMillis = timestampMillis,
            direction = when (direction) {
                MqttTrafficDirection.OUTBOUND -> DebugDirection.OUTBOUND
                MqttTrafficDirection.INBOUND -> DebugDirection.INBOUND
                MqttTrafficDirection.SYSTEM -> DebugDirection.SYSTEM
            },
            type = when {
                type == MqttTrafficType.CONNECTION -> DebugEventType.CONNECTION
                type == MqttTrafficType.SUBSCRIPTION -> DebugEventType.SUBSCRIPTION
                direction == MqttTrafficDirection.OUTBOUND -> DebugEventType.COMMAND
                topic?.endsWith("/reply") == true -> DebugEventType.REPLY
                topic?.contains("/deviceState/") == true -> DebugEventType.DEVICE_STATE
                else -> DebugEventType.MESSAGE
            },
            result = when (stage) {
                MqttTrafficStage.STARTED -> DebugEventResult.STARTED
                MqttTrafficStage.SUCCEEDED -> DebugEventResult.SUCCEEDED
                MqttTrafficStage.FAILED -> DebugEventResult.FAILED
                MqttTrafficStage.INFO -> DebugEventResult.INFO
            },
            deviceId = topic?.let(::deviceIdFromMqttTopic),
            topic = topic,
            qos = qos,
            retained = retained,
            payloadSize = formattedPayload?.originalSize ?: 0,
            payloadPreview = formattedPayload?.preview,
            payloadTruncated = formattedPayload?.truncated == true,
            detail = detail,
        )
    }

    private companion object {
        const val NORMAL_EVENT_QUEUE_CAPACITY = 512
        const val STATUS_REFRESH_INTERVAL_MS = 1_000L
    }
}

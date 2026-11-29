package com.sinelynx.bricktransporter.feature.main.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.mqtt.BuildConfig
import com.sinelynx.bricktransporter.core.mqtt.MqttBrokerConfig
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.core.mqtt.MqttManager
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MqttTestUiState(
    val brokerUri: String = "${if (BuildConfig.MQTT_SSL) "ssl" else "tcp"}://${BuildConfig.MQTT_HOST}:${BuildConfig.MQTT_PORT}",
    val clientId: String = "XM00013325120208552674925",
    val username: String = BuildConfig.MQTT_USERNAME,
    val password: String = BuildConfig.MQTT_PASSWORD,
    val topicToSubscribe: String = "rg/cloud/deviceCtrl/+/XM00013325120208552674925",
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val subscribedTopics: List<String> = emptyList(),
    val receivedMessages: List<MqttMessageItem> = emptyList(),
    val publishTopic: String = "rg/cloud/deviceCtrl/app/XM00013325120208552674925",
    val publishPayload: String = """{"control": {"Action": "https://example.com/pathplanning/test.json"}}""",
    val logs: List<String> = emptyList()
)

data class MqttMessageItem(
    val id: Long = System.currentTimeMillis() + (0..10000).random(),
    val timestamp: Long = System.currentTimeMillis(),
    val topic: String,
    val payload: String
)

@HiltViewModel
class MqttTestViewModel @Inject constructor(
    private val mqttManager: MqttManager,
    navigator: AppNavigator,
    appState: AppState
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(MqttTestUiState())
    val uiState: StateFlow<MqttTestUiState> = _uiState.asStateFlow()

    init {
        // 观察 MQTT 连接状态变化
        viewModelScope.launch {
            mqttManager.connectionState.collect { state ->
                _uiState.update { it.copy(connectionState = state) }
                addLog("MQTT 连接状态变更为: ${state.javaClass.simpleName}")
            }
        }

        // 观察接收到的 MQTT 消息流
        viewModelScope.launch {
            mqttManager.incomingMessages.collect { msg ->
                val payloadStr = String(msg.payload, Charsets.UTF_8)
                val newItem = MqttMessageItem(topic = msg.topic, payload = payloadStr)
                _uiState.update {
                    it.copy(
                        receivedMessages = listOf(newItem) + it.receivedMessages
                    )
                }
                addLog("收到消息 [${msg.topic}]: $payloadStr")
            }
        }
    }

    fun updateBrokerUri(value: String) { _uiState.update { it.copy(brokerUri = value) } }
    fun updateClientId(value: String) { _uiState.update { it.copy(clientId = value) } }
    fun updateUsername(value: String) { _uiState.update { it.copy(username = value) } }
    fun updatePassword(value: String) { _uiState.update { it.copy(password = value) } }
    fun updateTopicToSubscribe(value: String) { _uiState.update { it.copy(topicToSubscribe = value) } }
    fun updatePublishTopic(value: String) { _uiState.update { it.copy(publishTopic = value) } }
    fun updatePublishPayload(value: String) { _uiState.update { it.copy(publishPayload = value) } }

    fun connect() {
        viewModelScope.launch {
            addLog("开始连接: ${_uiState.value.brokerUri}")
            val config = MqttBrokerConfig(
                serverUri = _uiState.value.brokerUri,
                clientId = _uiState.value.clientId,
                username = _uiState.value.username.takeIf { it.isNotBlank() },
                password = _uiState.value.password.takeIf { it.isNotBlank() },
                cleanSession = true,
                automaticReconnect = false
            )
            val result = mqttManager.connect(config)
            if (result.isSuccess) {
                addLog("连接成功！")
            } else {
                addLog("连接失败: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            addLog("正在断开连接...")
            mqttManager.disconnect()
            addLog("连接已断开")
        }
    }

    fun subscribe() {
        viewModelScope.launch {
            val topic = _uiState.value.topicToSubscribe
            if (topic.isBlank()) {
                addLog("订阅主题不能为空！")
                return@launch
            }
            addLog("开始订阅: $topic")
            runCatching {
                mqttManager.subscribe(topic)
            }.onSuccess {
                _uiState.update {
                    it.copy(subscribedTopics = (it.subscribedTopics + topic).distinct())
                }
                addLog("订阅成功: $topic")
            }.onFailure {
                addLog("订阅失败: ${it.message}")
            }
        }
    }

    fun unsubscribe(topic: String) {
        viewModelScope.launch {
            addLog("开始取消订阅: $topic")
            runCatching {
                mqttManager.unsubscribe(topic)
            }.onSuccess {
                _uiState.update {
                    it.copy(subscribedTopics = it.subscribedTopics - topic)
                }
                addLog("取消订阅成功: $topic")
            }.onFailure {
                addLog("取消订阅失败: ${it.message}")
            }
        }
    }

    fun publish() {
        viewModelScope.launch {
            val topic = _uiState.value.publishTopic
            val payload = _uiState.value.publishPayload
            if (topic.isBlank()) {
                addLog("发布主题不能为空！")
                return@launch
            }
            addLog("开始发布到 [$topic]: $payload")
            runCatching {
                mqttManager.publish(topic, payload.toByteArray(Charsets.UTF_8))
            }.onSuccess {
                addLog("发布成功")
            }.onFailure {
                addLog("发布失败: ${it.message}")
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(receivedMessages = emptyList()) }
        addLog("已清空消息列表")
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    private fun addLog(message: String) {
        val timeStr = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault()).format(java.util.Date())
        _uiState.update { it.copy(logs = listOf("[$timeStr] $message") + it.logs) }
    }
}

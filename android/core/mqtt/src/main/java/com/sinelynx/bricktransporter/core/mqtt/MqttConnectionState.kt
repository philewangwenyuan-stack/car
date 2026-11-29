package com.sinelynx.bricktransporter.core.mqtt

/**
 * MQTT 连接状态，供 [MqttManager.connectionState] 收集。
 */
sealed class MqttConnectionState {

    /** 未连接或已完全断开（含用户主动断开）。 */
    data object Disconnected : MqttConnectionState()

    /** 正在与 Broker 建立连接。 */
    data object Connecting : MqttConnectionState()

    /**
     * 已连接并可收发。
     *
     * @param fromAutomaticReconnect 是否为 Paho 自动重连成功后的恢复连接。
     */
    data class Connected(val fromAutomaticReconnect: Boolean) : MqttConnectionState()

    /**
     * 连接已丢失，且 [MqttBrokerConfig.automaticReconnect] 为 true 时由 Paho 在后台尝试重连。
     */
    data object Reconnecting : MqttConnectionState()

    /** 发生不可恢复错误或已关闭自动重连后的失败终态（可再次 [MqttManager.connect]）。 */
    data class Failed(val error: Throwable) : MqttConnectionState()
}

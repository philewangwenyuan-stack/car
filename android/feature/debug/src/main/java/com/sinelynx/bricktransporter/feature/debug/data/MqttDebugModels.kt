package com.sinelynx.bricktransporter.feature.debug.data

import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState

enum class DebugDirection(val label: String) {
    ALL("全部"),
    OUTBOUND("发送"),
    INBOUND("接收"),
    SYSTEM("系统"),
}

enum class DebugEventType(val label: String) {
    CONNECTION("连接"),
    SUBSCRIPTION("订阅"),
    COMMAND("命令"),
    REPLY("回复"),
    DEVICE_STATE("设备状态"),
    MESSAGE("消息"),
}

enum class DebugEventResult(val label: String) {
    STARTED("处理中"),
    SUCCEEDED("成功"),
    FAILED("失败"),
    INFO("信息"),
}

data class DebugEvent(
    val id: Long,
    val timestampMillis: Long,
    val direction: DebugDirection,
    val type: DebugEventType,
    val result: DebugEventResult,
    val deviceId: String?,
    val topic: String?,
    val qos: Int?,
    val retained: Boolean?,
    val payloadSize: Int,
    val payloadPreview: String?,
    val payloadTruncated: Boolean,
    val detail: String?,
)

data class DeviceStatusSnapshot(
    val deviceId: String,
    val timestampMillis: Long,
    val topic: String,
    val payloadSize: Int,
    val payloadPreview: String,
    val payloadTruncated: Boolean,
)

data class MqttDebugSnapshot(
    val enabled: Boolean = false,
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val events: List<DebugEvent> = emptyList(),
    val deviceStatuses: List<DeviceStatusSnapshot> = emptyList(),
)

data class FormattedPayload(
    val preview: String,
    val originalSize: Int,
    val truncated: Boolean,
)

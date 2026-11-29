package com.sinelynx.bricktransporter.core.mqtt.client

import java.nio.charset.StandardCharsets
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * TileCarrier JSON 协议编解码器。
 *
 * 本类不负责连接 Broker 或执行业务，只在 Kotlin 数据模型、UTF-8 JSON 字节和 [MqttEvent]
 * 之间转换。解析时根据 Topic 决定 Payload 类型。
 */
class MqttProtocol(
    @PublishedApi internal val json: Json = defaultJson,
) {
    /** 将任意 `@Serializable` 请求模型编码成 MQTT UTF-8 JSON Payload。 */
    inline fun <reified T> encode(data: T): ByteArray =
        json.encodeToString(data).toByteArray(StandardCharsets.UTF_8)

    /**
     * 将目标设备的上行消息解析成类型明确的事件。
     *
     * @param topic 实际收到消息的完整 Topic。
     * @param payload MQTT 原始 Payload 字节。
     * @param productCode 当前连接所使用的平台产品编码。
     * 设备编码从消息 Topic 中解析，避免协议层绑定单一设备。
     * @return 已知消息返回对应事件；无关 Topic 返回 [MqttEvent.Unknown]；JSON 不合法返回
     * [MqttEvent.DecodeFailure]，不会向调用方抛出序列化异常。
     */
    fun decode(topic: String, payload: ByteArray, expectedProductCode: String): MqttEvent {
        val text = payload.toString(StandardCharsets.UTF_8)
        val target = MqttTopics.parseTarget(topic) ?: return MqttEvent.Unknown(topic)
        return try {
            when {
                target.kind == MqttTopicKind.STATUS && target.productCode == expectedProductCode ->
                    MqttEvent.Status(topic, target.deviceId, json.decodeFromString<DeviceStatusPayload>(text))
                target.kind == MqttTopicKind.DEVICE_STATE &&
                    target.productCode == expectedProductCode &&
                    topic.endsWith("/online") ->
                    MqttEvent.DeviceState(
                        topic,
                        target.productCode,
                        target.deviceId,
                        online = true,
                        json.decodeFromString<DeviceStateData>(text),
                    )
                target.kind == MqttTopicKind.DEVICE_STATE &&
                    target.productCode == expectedProductCode &&
                    topic.endsWith("/offline") ->
                    MqttEvent.DeviceState(
                        topic,
                        target.productCode,
                        target.deviceId,
                        online = false,
                        json.decodeFromString<DeviceStateData>(text),
                    )
                target.kind == MqttTopicKind.DEVICE_STATE &&
                    target.productCode == expectedProductCode &&
                    (topic.endsWith("/project/upload/result") ||
                        topic.endsWith("/project/download/result")) ->
                    MqttEvent.ProjectTransferResult(
                        topic,
                        target.deviceId,
                        json.decodeFromString<CommandReplyData>(text),
                    )
                target.kind == MqttTopicKind.COMMAND &&
                    topic == MqttTopics.reply(MqttTopics.globalPathGet(target.deviceId)) ->
                    MqttEvent.GlobalPathReply(
                        topic,
                        target.deviceId,
                        json.decodeFromString<GlobalPathReplyData>(text),
                    )
                target.kind == MqttTopicKind.COMMAND && topic.endsWith("/reply") ->
                    MqttEvent.CommandReply(
                        topic,
                        target.deviceId,
                        json.decodeFromString<CommandReplyData>(text),
                    )
                else -> MqttEvent.Unknown(topic)
            }
        } catch (error: SerializationException) {
            MqttEvent.DecodeFailure(topic, error.message ?: "Invalid MQTT JSON payload", error)
        } catch (error: IllegalArgumentException) {
            MqttEvent.DecodeFailure(topic, error.message ?: "Invalid MQTT payload", error)
        }
    }

    companion object {
        /**
         * 协议默认 JSON 配置：兼容嵌入式新增字段，省略请求模型中的默认值和 null 字段。
         */
        @OptIn(ExperimentalSerializationApi::class)
        val defaultJson = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
            encodeDefaults = false
        }
    }
}

/** MQTT 原始消息经过 Topic 校验和 JSON 解析后的业务事件。 */
sealed interface MqttEvent {
    /** @property data 设备周期上报的综合运行状态。 */
    data class Status(
        val topic: String,
        val deviceId: String,
        val data: DeviceStatusPayload,
    ) : MqttEvent
    /** @property online true 表示上线，false 表示正常退出或异常离线。 */
    data class DeviceState(
        val topic: String,
        val productCode: String,
        val deviceId: String,
        val online: Boolean,
        val data: DeviceStateData,
    ) : MqttEvent
    /** @property data 某条设备命令对应的统一回复。 */
    data class CommandReply(
        val topic: String,
        val deviceId: String,
        val data: CommandReplyData,
    ) : MqttEvent
    /** 导航当前全局路径的专用回复，避免与任务点位回复中的 `points` 类型混淆。 */
    data class GlobalPathReply(
        val topic: String,
        val deviceId: String,
        val data: GlobalPathReplyData,
    ) : MqttEvent
    /** 项目上传或下载后台任务主动上报的最终结果。 */
    data class ProjectTransferResult(
        val topic: String,
        val deviceId: String,
        val data: CommandReplyData,
    ) : MqttEvent
    /** 当前协议层不关心的 Topic，例如订阅通配符收到的命令请求本身。 */
    data class Unknown(val topic: String) : MqttEvent
    /**
     * 已知 Topic 的 Payload 无法解析。
     *
     * @property reason 可记录到日志的失败原因。
     * @property cause 原始解析异常，主要用于诊断。
     */
    data class DecodeFailure(val topic: String, val reason: String, val cause: Throwable? = null) : MqttEvent
}

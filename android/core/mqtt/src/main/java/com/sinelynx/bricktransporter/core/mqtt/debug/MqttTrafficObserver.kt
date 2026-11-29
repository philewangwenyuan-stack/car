package com.sinelynx.bricktransporter.core.mqtt.debug

import java.util.concurrent.CopyOnWriteArraySet

/**
 * MQTT_DEBUG_MODE
 *
 * MQTT 正式链路向调试模块暴露的只读旁路事件。该模型不参与协议解析或业务分发，
 * 调试模块移除后可连同 [MqttTrafficObserver] 及 MqttManager 中的通知点一并删除。
 */
data class MqttTrafficEvent(
    val id: Long,
    val timestampMillis: Long = System.currentTimeMillis(),
    val direction: MqttTrafficDirection,
    val type: MqttTrafficType,
    val stage: MqttTrafficStage,
    val topic: String? = null,
    val payload: ByteArray? = null,
    val qos: Int? = null,
    val retained: Boolean? = null,
    val detail: String? = null,
)

enum class MqttTrafficDirection {
    OUTBOUND,
    INBOUND,
    SYSTEM,
}

enum class MqttTrafficType {
    CONNECTION,
    SUBSCRIPTION,
    PUBLISH,
    MESSAGE,
}

enum class MqttTrafficStage {
    STARTED,
    SUCCEEDED,
    FAILED,
    INFO,
}

fun interface MqttTrafficObserver {
    /**
     * 调用方保证异常隔离；实现仍应快速返回，不应执行磁盘、网络或阻塞操作。
     */
    fun onTraffic(event: MqttTrafficEvent)
}

/**
 * MQTT_DEBUG_MODE
 *
 * 将观察者集合和异常隔离从 MqttManager 中抽离，便于独立验证旁路失败不会影响正式业务。
 */
internal class MqttTrafficObserverHub(
    private val onObserverFailure: (Throwable) -> Unit = {},
) {
    private val observers = CopyOnWriteArraySet<MqttTrafficObserver>()

    fun add(observer: MqttTrafficObserver): AutoCloseable {
        observers += observer
        return AutoCloseable { observers -= observer }
    }

    fun notify(eventFactory: () -> MqttTrafficEvent) {
        if (observers.isEmpty()) return
        val event = runCatching(eventFactory).getOrNull() ?: return
        observers.forEach { observer ->
            runCatching { observer.onTraffic(event) }
                .onFailure(onObserverFailure)
        }
    }
}

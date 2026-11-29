package com.sinelynx.bricktransporter.core.mqtt

/**
 * 连接 Broker 所需的参数。
 *
 * 自动重连由 Eclipse Paho 内部实现（[automaticReconnect]），退避间隔由库内部计算，
 * 上限由 [maxReconnectDelayMs] 映射到 [org.eclipse.paho.client.mqttv3.MqttConnectOptions.setMaxReconnectDelay]。
 *
 * @property serverUri 主 Broker 地址，例如 `tcp://host:1883` 或 `ssl://host:8883`
 * @property serverUris 可选 Broker 地址列表；非空时会交给 Paho 做 failover
 * @property maxReconnectDelayMs 仅当 [automaticReconnect] 为 true 时生效；单位毫秒
 * @property cleanSession `false` 时 Broker 可为离线客户端缓存 QoS 1/2 下行；`true` 则离线消息丢弃
 * @property persistenceDirectory Paho 本地持久化目录（[cleanSession] 为 false 时建议设置）
 */
data class MqttBrokerConfig(
    val serverUri: String,
    val clientId: String,
    val serverUris: List<String> = emptyList(),
    val username: String? = null,
    val password: String? = null,
    val keepAliveSeconds: Int = 30,
    val connectionTimeoutSeconds: Int = 30,
    val cleanSession: Boolean = false,
    val persistenceDirectory: String? = null,
    val automaticReconnect: Boolean = true,
    val maxReconnectDelayMs: Int = 128_000,
    val willTopic: String? = null,
    val willPayload: ByteArray? = null,
    val willQos: Int = 1,
    val willRetained: Boolean = false,
)

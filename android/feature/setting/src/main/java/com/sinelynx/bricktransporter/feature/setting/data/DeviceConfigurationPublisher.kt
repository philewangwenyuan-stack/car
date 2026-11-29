package com.sinelynx.bricktransporter.feature.setting.data

import com.sinelynx.bricktransporter.core.mqtt.MqttManager
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

data class DeviceConfigurationRequest(
    val wifiSsid: String,
    val wifiPassword: String,
    val serverIp: String,
    val serverPort: Int,
    val topics: List<String>,
)

class DeviceConfigurationPublisher @Inject constructor(
    private val mqttManager: MqttManager,
) {
    suspend fun publish(request: DeviceConfigurationRequest): Result<Unit> = runCatching {
        require(request.wifiSsid.isNotBlank()) { "Wi-Fi 名称不能为空" }
        require(request.serverIp.isNotBlank()) { "服务器地址不能为空" }
        require(request.serverPort in 1..65535) { "服务器端口必须在 1 到 65535 之间" }
        require(request.topics.isNotEmpty()) { "没有可配置的目标设备" }

        val payload = DeviceConfigurationPayloadFactory.create(request)
            .toByteArray(Charsets.UTF_8)
        request.topics.distinct().forEach { topic ->
            mqttManager.publish(topic, payload)
        }
    }
}

internal object DeviceConfigurationPayloadFactory {
    fun create(request: DeviceConfigurationRequest): String = buildJsonObject {
        putJsonObject("wifi") {
            put("ssid", request.wifiSsid)
            put("password", request.wifiPassword)
        }
        putJsonObject("server") {
            put("ip", request.serverIp)
            put("port", request.serverPort)
        }
    }.toString()
}

internal object DeviceConfigurationTopics {
    fun forNewDevice(sn: String): List<String> {
        val normalizedSn = sn.trim()
        require(normalizedSn.isNotEmpty()) { "设备 SN 不能为空" }
        return listOf(
            "/robot/down/device/config/$normalizedSn",
            "/robot/down/device/config/add",
        )
    }

    fun forExistingDevice(address: String): String {
        val normalizedAddress = address.trim()
        require(normalizedAddress.isNotEmpty()) { "设备地址不能为空" }
        return "/robot/down/device/config/$normalizedAddress"
    }
}

package com.sinelynx.bricktransporter.core.mqtt

fun interface MqttMessageListener {
    fun onMessage(topic: String, payload: ByteArray)
}

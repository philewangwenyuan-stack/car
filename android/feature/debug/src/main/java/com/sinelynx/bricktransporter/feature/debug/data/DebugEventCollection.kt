package com.sinelynx.bricktransporter.feature.debug.data

internal const val MAX_DEBUG_EVENTS = 300

internal fun upsertBoundedEvent(
    current: List<DebugEvent>,
    event: DebugEvent,
    maxSize: Int = MAX_DEBUG_EVENTS,
): List<DebugEvent> {
    val existingIndex = current.indexOfFirst { it.id == event.id }
    return if (existingIndex >= 0) {
        current.toMutableList().apply { set(existingIndex, event) }
    } else {
        (listOf(event) + current).take(maxSize)
    }
}

internal fun deviceIdFromMqttTopic(topic: String): String? {
    val parts = topic.split('/')
    return when {
        parts.size >= 5 && parts[2] == "deviceData" -> parts[4]
        parts.size >= 5 && parts[2] == "deviceState" -> parts[4]
        parts.size >= 4 && parts[2] == "deviceCtrl" -> parts[3]
        else -> null
    }?.takeIf(String::isNotBlank)
}

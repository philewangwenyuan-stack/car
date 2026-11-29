package com.sinelynx.bricktransporter.feature.debug.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DebugEventCollectionTest {

    @Test
    fun upsertBoundedEvent_limitsCollectionToThreeHundred() {
        val events = (1L..301L).fold(emptyList<DebugEvent>()) { current, id ->
            upsertBoundedEvent(current, event(id))
        }

        assertEquals(MAX_DEBUG_EVENTS, events.size)
        assertEquals(301L, events.first().id)
        assertEquals(2L, events.last().id)
    }

    @Test
    fun upsertBoundedEvent_updatesPublishStageWithoutDuplicate() {
        val started = event(7L, DebugEventResult.STARTED)
        val succeeded = event(7L, DebugEventResult.SUCCEEDED)

        val events = upsertBoundedEvent(upsertBoundedEvent(emptyList(), started), succeeded)

        assertEquals(1, events.size)
        assertEquals(DebugEventResult.SUCCEEDED, events.single().result)
    }

    @Test
    fun deviceIdFromMqttTopic_supportsFormalTopicShapes() {
        assertEquals("device-1", deviceIdFromMqttTopic("rg/cloud/deviceData/002/device-1"))
        assertEquals("device-2", deviceIdFromMqttTopic("rg/cloud/deviceState/002/device-2/online"))
        assertEquals("device-3", deviceIdFromMqttTopic("rg/cloud/deviceCtrl/device-3/task/start"))
        assertNull(deviceIdFromMqttTopic("invalid/topic"))
    }

    private fun event(
        id: Long,
        result: DebugEventResult = DebugEventResult.INFO,
    ) = DebugEvent(
        id = id,
        timestampMillis = id,
        direction = DebugDirection.INBOUND,
        type = DebugEventType.MESSAGE,
        result = result,
        deviceId = null,
        topic = null,
        qos = null,
        retained = null,
        payloadSize = 0,
        payloadPreview = null,
        payloadTruncated = false,
        detail = null,
    )
}

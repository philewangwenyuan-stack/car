package com.sinelynx.bricktransporter.feature.debug.viewmodel

import com.sinelynx.bricktransporter.feature.debug.data.DebugDirection
import com.sinelynx.bricktransporter.feature.debug.data.DebugEvent
import com.sinelynx.bricktransporter.feature.debug.data.DebugEventResult
import com.sinelynx.bricktransporter.feature.debug.data.DebugEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MqttDebugUiStateTest {

    @Test
    fun visibleEvents_appliesDirectionTypeDeviceAndTopicFilters() {
        val matching = event(
            id = 1L,
            direction = DebugDirection.OUTBOUND,
            type = DebugEventType.COMMAND,
            deviceId = "robot-1",
            topic = "rg/cloud/deviceCtrl/robot-1/task/start",
        )
        val state = MqttDebugUiState(
            events = listOf(
                matching,
                event(2L, DebugDirection.INBOUND, DebugEventType.REPLY, "robot-1", "reply"),
                event(3L, DebugDirection.OUTBOUND, DebugEventType.COMMAND, "robot-2", "other"),
            ),
            directionFilter = DebugDirection.OUTBOUND,
            typeFilter = DebugEventType.COMMAND,
            deviceFilter = "robot-1",
            topicQuery = "task/start",
        )

        assertEquals(listOf(matching), state.visibleEvents)
    }

    @Test
    fun filters_areCollapsedByDefault_andActiveFilterCountIgnoresDefaultValues() {
        val defaultState = MqttDebugUiState()
        val filteredState = defaultState.copy(
            directionFilter = DebugDirection.INBOUND,
            typeFilter = DebugEventType.REPLY,
            deviceFilter = "robot-1",
            topicQuery = " status ",
        )

        assertFalse(defaultState.filtersExpanded)
        assertEquals(0, defaultState.activeFilterCount)
        assertEquals(4, filteredState.activeFilterCount)
    }

    private fun event(
        id: Long,
        direction: DebugDirection,
        type: DebugEventType,
        deviceId: String,
        topic: String,
    ) = DebugEvent(
        id = id,
        timestampMillis = id,
        direction = direction,
        type = type,
        result = DebugEventResult.INFO,
        deviceId = deviceId,
        topic = topic,
        qos = 1,
        retained = false,
        payloadSize = 0,
        payloadPreview = null,
        payloadTruncated = false,
        detail = null,
    )
}

package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.feature.monitor.data.createMonitorLiveMapPreviewRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorRobotPoseFilterTest {

    @Test
    fun returnsEmptyWhenNoRobotBelongsToSelectedFloor() {
        val result = filterRobotPosesForFloor(
            selectedFloorId = FLOOR_A,
            statuses = mapOf(DEVICE_B to status(FLOOR_B)),
            poses = mapOf(DEVICE_B to pose(2f)),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun returnsSingleRobotBelongingToSelectedFloor() {
        val expectedPose = pose(1f)

        val result = filterRobotPosesForFloor(
            selectedFloorId = FLOOR_A,
            statuses = mapOf(
                DEVICE_A to status(FLOOR_A),
                DEVICE_B to status(FLOOR_B),
            ),
            poses = mapOf(
                DEVICE_A to expectedPose,
                DEVICE_B to pose(2f),
            ),
        )

        assertEquals(mapOf(DEVICE_A to expectedPose), result)
    }

    @Test
    fun returnsAllRobotsBelongingToSelectedFloor() {
        val firstPose = pose(1f)
        val secondPose = pose(2f)

        val result = filterRobotPosesForFloor(
            selectedFloorId = FLOOR_A,
            statuses = mapOf(
                DEVICE_A to status(FLOOR_A),
                DEVICE_B to status(FLOOR_A),
            ),
            poses = mapOf(
                DEVICE_A to firstPose,
                DEVICE_B to secondPose,
            ),
        )

        assertEquals(
            mapOf(
                DEVICE_A to firstPose,
                DEVICE_B to secondPose,
            ),
            result,
        )
    }

    @Test
    fun excludesRobotWithMissingFloorOrPose() {
        val result = filterRobotPosesForFloor(
            selectedFloorId = FLOOR_A,
            statuses = mapOf(
                DEVICE_A to status(""),
                DEVICE_B to status(FLOOR_A),
            ),
            poses = mapOf(DEVICE_A to pose(1f)),
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun changingFloorChangesVisibleRobots() {
        val statuses = mapOf(
            DEVICE_A to status(FLOOR_A),
            DEVICE_B to status(FLOOR_B),
        )
        val poses = mapOf(
            DEVICE_A to pose(1f),
            DEVICE_B to pose(2f),
        )

        val floorAResult = filterRobotPosesForFloor(FLOOR_A, statuses, poses)
        val floorBResult = filterRobotPosesForFloor(FLOOR_B, statuses, poses)

        assertEquals(setOf(DEVICE_A), floorAResult.keys)
        assertEquals(setOf(DEVICE_B), floorBResult.keys)
    }

    @Test
    fun joystickPoseDoesNotDependOnSelectedFloor() {
        val expectedPose = pose(1f)

        val result = resolveJoystickRobotPose(
            activeDeviceId = DEVICE_A,
            poses = mapOf(DEVICE_A to expectedPose),
        )

        assertEquals(expectedPose, result)
    }

    @Test
    fun joystickPoseIsNullWithoutActiveDeviceOrPose() {
        assertNull(resolveJoystickRobotPose(null, mapOf(DEVICE_A to pose(1f))))
        assertNull(resolveJoystickRobotPose(DEVICE_A, emptyMap()))
    }

    @Test
    fun monitorMapPreviewMatchesCreateMapStep1Parameters() {
        val request = createMonitorLiveMapPreviewRequest(includeOverlay = false)

        assertEquals("LIVE_MAP", request.mapId)
        assertFalse(request.includeOverlay)
        assertEquals("jpg", request.format)
        assertEquals(640, request.maxEdge)
    }

    private fun status(floorId: String) = DeviceStatusData(currentFloorId = floorId)

    private fun pose(x: Float) = DevicePosePayload(x = x, y = 0f, headingDeg = 0f)

    private companion object {
        const val FLOOR_A = "floor_a"
        const val FLOOR_B = "floor_b"
        const val DEVICE_A = "device_a"
        const val DEVICE_B = "device_b"
    }
}

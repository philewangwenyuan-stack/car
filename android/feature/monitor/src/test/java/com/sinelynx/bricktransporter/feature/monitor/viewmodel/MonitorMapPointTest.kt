package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorMapPointTest {
    @Test
    fun mapsSupportedProtocolTypesToStep3PointTypes() {
        assertEquals(MonitorMapPointType.BRICK_PICKUP, "loading".toMonitorMapPointType())
        assertEquals(MonitorMapPointType.BRICK_DROPOFF, "unloading".toMonitorMapPointType())
        assertEquals(MonitorMapPointType.ELEVATOR, "elevator".toMonitorMapPointType())
        assertEquals(MonitorMapPointType.PARKING, "parking".toMonitorMapPointType())
        assertNull("unknown".toMonitorMapPointType())
    }

    @Test
    fun convertsCoordinatesHeadingAndPersistedName() {
        val converted = listOf(
            point(name = "装货区", type = "loading", headingRad = PI / 2),
        ).toMonitorMapPointUiStates(MAP_A)

        assertEquals(1, converted.size)
        assertEquals("装货区", converted.single().name)
        assertEquals(1f, converted.single().pose.x, 0.001f)
        assertEquals(2f, converted.single().pose.y, 0.001f)
        assertEquals(90f, converted.single().pose.headingDeg, 0.001f)
    }

    @Test
    fun generatesStep3PrefixesPerPointTypeWhenNameIsBlank() {
        val converted = listOf(
            point(pointId = "loading_1", name = "", type = "loading"),
            point(pointId = "loading_2", name = " ", type = "loading"),
            point(pointId = "unloading_1", name = "", type = "unloading"),
            point(pointId = "elevator_1", name = "", type = "elevator"),
            point(pointId = "parking_1", name = "", type = "parking"),
        ).toMonitorMapPointUiStates(MAP_A)

        assertEquals(listOf("A1", "A2", "B1", "D1", "C1"), converted.map { it.name })
    }

    @Test
    fun keepsDisabledPointsButRejectsWrongMapUnknownTypeAndInvalidPose() {
        val converted = listOf(
            point(pointId = "disabled", enabled = false),
            point(pointId = "wrong_map", mapId = MAP_B),
            point(pointId = "unknown", type = "unknown"),
            point(pointId = "invalid_x", worldX = Double.NaN),
            point(pointId = "invalid_heading", headingRad = Double.POSITIVE_INFINITY),
        ).toMonitorMapPointUiStates(MAP_A)

        assertEquals(listOf("disabled"), converted.map { it.id })
    }

    private fun point(
        pointId: String = "point_1",
        mapId: String = MAP_A,
        name: String = "A1",
        type: String = "loading",
        worldX: Double = 1.0,
        worldY: Double = 2.0,
        headingRad: Double = 0.0,
        enabled: Boolean = true,
    ) = LocalMapPoint(
        userId = "user",
        projectId = "project",
        pointId = pointId,
        mapId = mapId,
        name = name,
        type = type,
        worldX = worldX,
        worldY = worldY,
        headingRad = headingRad,
        elevatorDeviceCode = "",
        enabled = enabled,
    )

    private companion object {
        const val MAP_A = "map_a"
        const val MAP_B = "map_b"
    }
}

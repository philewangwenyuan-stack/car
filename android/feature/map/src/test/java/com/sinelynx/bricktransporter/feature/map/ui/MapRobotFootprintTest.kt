package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.ui.geometry.Offset
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.toDevicePosePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapRobotFootprintTest {
    @Test
    fun scalesEachSideFromTheRearAxle() {
        val center = Offset(100f, 80f)
        val footprint = requireNotNull(projectRobotFootprint(center, 0f, 0f, Offset(20f, 10f)))

        assertEquals(131.4f, footprint.outline.maxOf { it.x }, 0.001f)
        assertEquals(87f, footprint.outline.minOf { it.x }, 0.001f)
        assertEquals(11.1f, footprint.outline.maxOf { it.y } - footprint.outline.minOf { it.y }, 0.001f)
        assertEquals(126.4f, footprint.arrow.first().x, 0.001f)
        assertEquals(center.y, footprint.arrow.first().y, 0.001f)
    }

    @Test
    fun subtractsMapOriginYawAndPointsUpForPositiveMapY() {
        val center = Offset(30f, 60f)
        val footprint = requireNotNull(projectRobotFootprint(center, 135f, 45f, Offset(10f, 20f)))

        assertEquals(28.6f, footprint.outline.minOf { it.y }, 0.001f)
        assertEquals(73f, footprint.outline.maxOf { it.y }, 0.001f)
        assertEquals(11.1f, footprint.outline.maxOf { it.x } - footprint.outline.minOf { it.x }, 0.001f)
        assertEquals(center.x, footprint.arrow.first().x, 0.001f)
        assertEquals(33.6f, footprint.arrow.first().y, 0.001f)
    }

    @Test
    fun rejectsInvalidHeadingOrMapScale() {
        assertNull(projectRobotFootprint(Offset.Zero, Float.NaN, 0f, Offset(10f, 10f)))
        assertNull(projectRobotFootprint(Offset.Zero, 0f, 0f, Offset(10f, 0f)))
    }

    @Test
    fun takesWorldHeadingFromTelemetryAndSupportsOlderDevices() {
        val status = DeviceStatusData(headingDeg = 15.0, baseHeadingDeg = 90.0)

        assertEquals(90f, status.toDevicePosePayload().headingDeg, 0.001f)
        assertEquals(15f, status.copy(baseHeadingDeg = null).toDevicePosePayload().headingDeg, 0.001f)
    }
}

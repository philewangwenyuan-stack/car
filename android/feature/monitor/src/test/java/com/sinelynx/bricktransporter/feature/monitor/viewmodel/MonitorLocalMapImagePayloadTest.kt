package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import androidx.compose.ui.geometry.Offset
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.ui.robotPoseToBitmapPoint
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapGeo
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorLocalMapImagePayloadTest {

    @Test
    fun localMapPayloadUsesRawGridMetadataAndAlignmentYaw() {
        val payload = createMonitorLocalMapImagePayload(
            map = localMap(alignmentYawDeg = 37.5),
            imageBytes = byteArrayOf(1, 2, 3),
        )

        assertEquals(1_000, payload.mapWidth)
        assertEquals(500, payload.mapHeight)
        assertEquals(0.05f, payload.resolution)
        assertEquals(-10.0, payload.originX, 0.0)
        assertEquals(-5.0, payload.originY, 0.0)
        assertEquals(37.5f, payload.headingDeg)
    }

    @Test
    fun invalidAlignmentYawFallsBackToZero() {
        val payload = createMonitorLocalMapImagePayload(
            map = localMap(alignmentYawDeg = Double.NaN),
            imageBytes = byteArrayOf(1),
        )

        assertEquals(0f, payload.headingDeg)
    }

    @Test
    fun rawGridPositionScalesToDifferentPreviewBitmapSize() {
        val geo = localMap(alignmentYawDeg = 0.0).toMapGeo()
        val pose = DevicePosePayload(x = 15f, y = 7.5f, headingDeg = 0f)

        val rawGridPoint = robotPoseToBitmapPoint(
            pose = pose,
            geo = geo,
            mapImageSize = 1_000 to 500,
            bitmapSize = 1_000 to 500,
        )
        val previewPoint = robotPoseToBitmapPoint(
            pose = pose,
            geo = geo,
            mapImageSize = 1_000 to 500,
            bitmapSize = 640 to 320,
        )

        assertOffsetEquals(Offset(500f, 250f), rawGridPoint)
        assertOffsetEquals(Offset(320f, 160f), previewPoint)
    }

    @Test
    fun nonZeroAlignmentYawRotatesWorldPositionLikeLiveMapGeo() {
        val geo = MapGeo(
            mapWidth = 100,
            mapHeight = 100,
            resolution = 1f,
            originX = 0.0,
            originY = 0.0,
            headingDeg = 90f,
        )

        val point = robotPoseToBitmapPoint(
            pose = DevicePosePayload(x = 0f, y = 10f, headingDeg = 0f),
            geo = geo,
            mapImageSize = 100 to 100,
            bitmapSize = 100 to 100,
        )

        assertOffsetEquals(Offset(10f, 100f), point)
    }

    private fun localMap(alignmentYawDeg: Double) = LocalMap(
        userId = "user",
        projectId = "project",
        mapId = "map",
        floorId = "floor",
        mapName = "map",
        updatedAt = 0L,
        mapOrder = 0,
        stcmLocalPath = null,
        rawGridLocalPath = "raw_grid",
        previewRawLocalPath = "preview_raw.jpg",
        previewOverlayLocalPath = null,
        gridWidth = 1_000,
        gridHeight = 500,
        resolution = 0.05,
        originX = -10.0,
        originY = -5.0,
        alignmentYawDeg = alignmentYawDeg,
    )

    private fun LocalMap.toMapGeo() = MapGeo(
        mapWidth = gridWidth,
        mapHeight = gridHeight,
        resolution = resolution.toFloat(),
        originX = originX,
        originY = originY,
        headingDeg = alignmentYawDeg.toFloat(),
    )

    private fun assertOffsetEquals(expected: Offset, actual: Offset?) {
        requireNotNull(actual)
        assertEquals(expected.x, actual.x, 0.001f)
        assertEquals(expected.y, actual.y, 0.001f)
    }
}

package com.sinelynx.bricktransporter.feature.monitor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorMapViewportTest {

    @Test
    fun updateViewport_keepsGestureCentroidStableWhileZooming() {
        val centroid = Offset(200f, 200f)

        val viewport = updateMonitorMapViewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = centroid,
            panChange = Offset.Zero,
            zoomChange = 2f,
            viewportSize = IntSize(400, 400),
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val transformedCenter = centroid * viewport.zoom + viewport.pan

        assertEquals(2f, viewport.zoom)
        assertEquals(centroid.x, transformedCenter.x, 0.0001f)
        assertEquals(centroid.y, transformedCenter.y, 0.0001f)
    }

    @Test
    fun updateViewport_limitsZoomRange() {
        val viewportSize = IntSize(400, 400)

        val maximum = updateMonitorMapViewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = Offset(200f, 200f),
            panChange = Offset.Zero,
            zoomChange = 10f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val minimum = updateMonitorMapViewport(
            zoom = 1f,
            pan = Offset.Zero,
            centroid = Offset(200f, 200f),
            panChange = Offset.Zero,
            zoomChange = 0.01f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )

        assertEquals(3f, maximum.zoom)
        assertEquals(0.5f, minimum.zoom)
    }

    @Test
    fun clampMapPan_keepsMapEdgeReachable() {
        val viewportSize = IntSize(400, 400)

        val positive = clampMonitorMapPan(
            pan = Offset(10_000f, 10_000f),
            zoom = 2f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )
        val negative = clampMonitorMapPan(
            pan = Offset(-10_000f, -10_000f),
            zoom = 2f,
            viewportSize = viewportSize,
            bitmapWidth = 400,
            bitmapHeight = 400,
        )

        assertEquals(Offset(32f, 32f), positive)
        assertEquals(Offset(-432f, -432f), negative)
    }

    /**
     * 验证 [monitorViewportPointToWorld] 能正确撤销「等比适配 → 缩放 → 平移」三层变换。
     *
     * 测试构造：
     * - 地图栅格 200×100，分辨率 0.5m/px，原点在 (0, 0)，朝向 0°；
     * - 位图尺寸与栅格一致，视口 400×200 恰好等比放大 2 倍（无黑边）；
     * - 手势缩放 2 倍、平移 (-10, 5)。
     *
     * 期望：视口点 (70, 125) 反算得到世界坐标 (10, 35)，验证点选模式下坐标换算的正确性，
     * 该结果是重定位选点能否准确落点的关键。
     */
    @Test
    fun viewportPointToWorld_reversesFitZoomAndPan() {
        val payload = MapImagePayload(
            imageBytes = byteArrayOf(1),
            mapWidth = 200,
            mapHeight = 100,
            resolution = 0.5f,
            originX = 0.0,
            originY = 0.0,
            headingDeg = 0f,
            sourceWidth = 200,
            sourceHeight = 100,
        )

        val point = monitorViewportPointToWorld(
            viewportPoint = Offset(70f, 125f),
            viewportSize = IntSize(400, 200),
            bitmapSize = 200 to 100,
            mapImagePayload = payload,
            viewportScale = 2f,
            viewportOffset = Offset(-10f, 5f),
        )

        assertEquals(10f, point?.x ?: Float.NaN, 0.0001f)
        assertEquals(35f, point?.y ?: Float.NaN, 0.0001f)
    }
}

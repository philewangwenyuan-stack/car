package com.sinelynx.bricktransporter.core.data.repository

import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class MapCoordinateTransformTest {
    @Test
    fun toPreviewPixel_convertsRosWorldCoordinatesAndFlipsYAxis() {
        val map = LocalMap(
            userId = "user-id",
            projectId = "project",
            mapId = "map",
            floorId = "floor",
            mapName = "地图",
            updatedAt = 1,
            mapOrder = 0,
            stcmLocalPath = null,
            rawGridLocalPath = "raw_grid",
            previewRawLocalPath = null,
            previewOverlayLocalPath = null,
            gridWidth = 351,
            gridHeight = 238,
            resolution = 0.05,
            originX = -9.05,
            originY = -5.4,
        )
        val point = LocalMapPoint(
            "user-id", "project", "point", "map", "P1", "loading", 0.0, 0.0, 0.0, "", true
        )

        val pixel = point.toPreviewPixel(map, previewWidth = 351, previewHeight = 238)

        assertEquals(181f, pixel.x, 0.001f)
        assertEquals(130f, pixel.y, 0.001f)
    }
}

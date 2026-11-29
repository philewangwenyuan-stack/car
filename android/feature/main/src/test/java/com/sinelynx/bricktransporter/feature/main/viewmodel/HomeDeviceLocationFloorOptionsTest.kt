package com.sinelynx.bricktransporter.feature.main.viewmodel

import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.feature.main.ui.component.FloorOptionUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeDeviceLocationFloorOptionsTest {

    @Test
    fun optionsOnlyContainFloorsWithNonBlankMapIdAndUseLatestMap() {
        val roots = projectTree()
        val maps = listOf(
            localMap(floorId = "floor_1", mapId = "map_old", mapOrder = 1),
            localMap(floorId = "floor_1", mapId = "map_latest", mapOrder = 3),
            localMap(floorId = "floor_1", mapId = "", mapOrder = 4),
            localMap(floorId = "floor_2", mapId = "   ", mapOrder = 2),
        )

        val result = buildDeviceLocationFloorOptions(roots, maps)

        assertEquals(
            listOf(FloorOptionUiState("floor_1", "A栋 / 1楼", "map_latest")),
            result,
        )
    }

    @Test
    fun optionsPreserveProjectTreeOrderAndFullPath() {
        val roots = projectTree()
        val maps = listOf(
            localMap(floorId = "floor_2", mapId = "map_2", mapOrder = 2),
            localMap(floorId = "floor_1", mapId = "map_1", mapOrder = 1),
        )

        val result = buildDeviceLocationFloorOptions(roots, maps)

        assertEquals(
            listOf(
                FloorOptionUiState("floor_1", "A栋 / 1楼", "map_1"),
                FloorOptionUiState("floor_2", "A栋 / 2楼", "map_2"),
            ),
            result,
        )
    }

    private fun projectTree(): List<ProjectTreeNode> = listOf(
        ProjectTreeNode(
            no = "building_a",
            name = "A栋",
            parentNo = "0",
            children = listOf(
                ProjectTreeNode("floor_1", "1楼", "building_a"),
                ProjectTreeNode("floor_2", "2楼", "building_a"),
            ),
        ),
    )

    private fun localMap(
        floorId: String,
        mapId: String,
        mapOrder: Int,
    ) = LocalMap(
        userId = "user",
        projectId = "project",
        mapId = mapId,
        floorId = floorId,
        mapName = mapId,
        updatedAt = 0L,
        mapOrder = mapOrder,
        stcmLocalPath = null,
        rawGridLocalPath = "",
        previewRawLocalPath = null,
        previewOverlayLocalPath = null,
        gridWidth = 0,
        gridHeight = 0,
        resolution = 0.0,
        originX = 0.0,
        originY = 0.0,
    )
}

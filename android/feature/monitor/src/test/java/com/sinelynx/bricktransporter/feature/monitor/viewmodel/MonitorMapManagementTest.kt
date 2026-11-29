package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorMapManagementTest {

    @Test
    fun lioReadyNodeWithNoInitialGuessIsNotSuccessfulLocalization() {
        val waiting = com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData(
            radarSystemStatus = "LocalizationReady",
            radarLocalizationMessage = "waiting_for_initial_pose",
            radarLocalizationReady = false,
        )
        assertEquals("请点选车辆位置并设置朝向", waiting.toLocalizationStatusText())
        assertEquals("定位成功，可以规划路径",
            waiting.copy(radarLocalizationReady = true).toLocalizationStatusText())
        assertEquals("正在重定位…", waiting.copy(
            radarSystemStatus = "LocalizationRunning",
            radarLocalizationMessage = "localization_running",
        ).toLocalizationStatusText())
    }


    @Test
    fun explicitRelocalizationRequiresLoadedMapAndPreview() {
        val loading = MonitorUiState(
            showMapManagementDialog = true,
            mapManagementFloorChangeInFlight = true,
        )
        assertFalse(loading.canOpenMapManagementRelocalization)
        val loaded = loading.copy(
            mapManagementFloorChangeInFlight = false,
            mapManagementInitialPoseAllowed = true,
        )
        assertFalse(loaded.canOpenMapManagementRelocalization)
        val waitingForPose = loaded.copy(
            joystickMapImagePayload = MapImagePayload(
                imageBytes = byteArrayOf(1), mapWidth = 10, mapHeight = 10,
                resolution = 0.1f, originX = 0.0, originY = 0.0, headingDeg = 0f,
            ),
        )
        assertTrue(waitingForPose.canOpenMapManagementRelocalization)
        assertFalse(waitingForPose.copy(isMapManagementRelocalizationSubmitting = true)
            .canOpenMapManagementRelocalization)
        assertFalse(waitingForPose.copy(showMapManagementDialog = false)
            .canOpenMapManagementRelocalization)
    }


    @Test
    fun initialFloorPrefersDeviceThenPageThenFirstAvailable() {
        val floors = listOf(
            FloorOptionUiState("floor_a", "A栋 - 1楼", "map_a"),
            FloorOptionUiState("floor_b", "A栋 - 2楼", "map_b"),
        )

        assertEquals(
            "floor_b",
            resolveMapManagementInitialFloorId("floor_b", "floor_a", floors),
        )
        assertEquals(
            "floor_a",
            resolveMapManagementInitialFloorId("missing", "floor_a", floors),
        )
        assertEquals(
            "floor_a",
            resolveMapManagementInitialFloorId("missing", "missing", floors),
        )
    }

    @Test
    fun initialFloorIgnoresOptionsWithoutMapId() {
        val floors = listOf(FloorOptionUiState("floor_a", "A栋 - 1楼", ""))

        assertNull(resolveMapManagementInitialFloorId("floor_a", "floor_a", floors))
        assertNull(resolveMapManagementFloorOption("floor_a", floors))
    }

    @Test
    fun floorSelectionReturnsMatchingFloorAndMap() {
        val expected = FloorOptionUiState("floor_b", "A栋 - 2楼", "map_b")
        val floors = listOf(
            FloorOptionUiState("floor_a", "A栋 - 1楼", "map_a"),
            expected,
        )

        assertEquals(expected, resolveMapManagementFloorOption("floor_b", floors))
        assertNull(resolveMapManagementFloorOption("missing", floors))
    }

    @Test
    fun floorDropdownOnlyKeepsOptionsWithMapId() {
        val valid = FloorOptionUiState("floor_a", "A栋 - 1楼", "map_a")
        val floors = listOf(
            valid,
            FloorOptionUiState("floor_b", "A栋 - 2楼", ""),
            FloorOptionUiState("floor_c", "A栋 - 3楼", "   "),
        )

        val result = filterMapManagementFloorOptions(floors)

        assertEquals(listOf(valid), result)
        assertTrue(result.all { it.mapId.isNotBlank() })
    }

    @Test
    fun mapManagementPoseOnlyUsesBoundDevice() {
        val expected = DevicePosePayload(x = 1f, y = 2f, headingDeg = 3f)
        val poses = mapOf(
            "device_a" to expected,
            "device_b" to DevicePosePayload(x = 4f, y = 5f, headingDeg = 6f),
        )

        assertEquals(expected, resolveMapManagementRobotPose("device_a", poses))
        assertNull(resolveMapManagementRobotPose("missing", poses))
        assertNull(resolveMapManagementRobotPose(null, poses))
    }

    /**
     * 验证 [MonitorUiState.canSaveMapManagementRelocalization] 的各项前置条件。
     *
     * 测试矩阵（栅格 100×100、分辨率 0.1m/px，覆盖世界坐标 [-5, 5]²）：
     * - 完整合法状态（编辑态 + 范围内点位 + 合法航向） → `true`；
     * - 点位越界 (20, 3) → `false`；
     * - 航向 181° 越界 → `false`；
     * - 正在提交 → `false`。
     *
     * 用例与 UI「保存」按钮禁用条件一一对应，确保地图管理弹窗不会因并发状态绕过校验。
     */
    @Test
    fun relocalizationRequiresEditingAndPositionInsideMap() {
        val payload = MapImagePayload(
            imageBytes = byteArrayOf(1),
            mapWidth = 100,
            mapHeight = 100,
            resolution = 0.1f,
            originX = 0.0,
            originY = 0.0,
            headingDeg = 0f,
            sourceWidth = 100,
            sourceHeight = 100,
        )
        val validState = MonitorUiState(
            joystickMapImagePayload = payload,
            isMapManagementRelocalizationEditing = true,
            mapManagementRelocalizationPosition = MapWorldPoint(2f, 3f),
            mapManagementRelocalizationHeadingDeg = 90f,
        )

        assertTrue(validState.canSaveMapManagementRelocalization)
        assertFalse(
            validState.copy(
                mapManagementRelocalizationPosition = MapWorldPoint(20f, 3f),
            ).canSaveMapManagementRelocalization,
        )
        assertFalse(
            validState.copy(
                mapManagementRelocalizationHeadingDeg = 181f,
            ).canSaveMapManagementRelocalization,
        )
        assertFalse(
            validState.copy(
                isMapManagementRelocalizationSubmitting = true,
            ).canSaveMapManagementRelocalization,
        )
    }
}

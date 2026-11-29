package com.sinelynx.bricktransporter.feature.task.viewmodel

import com.sinelynx.bricktransporter.core.mqtt.client.ParkingPointData
import com.sinelynx.bricktransporter.core.mqtt.client.UnloadingPointData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewTaskConfigMapperTest {
    @Test
    fun `task id uses date time format rule`() {
        val millis = 1_784_700_123_456L
        val taskId = createTaskId(millis)

        val expectedDate = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.getDefault()).format(java.util.Date(millis))
        assertEquals("task_$expectedDate", taskId)
        assertTrue(taskId.matches(Regex("task_\\d{14}")))
    }

    @Test
    fun `single floor config only binds loading point`() {
        val config = buildTaskConfig(
            taskId = "task_1784700123456",
            mapId = "map_1",
            loadingPointId = "loading_1",
            unloadingPoints = listOf(
                UnloadingPointData("unloading_1", 2),
                UnloadingPointData("unloading_2", 1),
            ),
            parkingPoints = emptyList(),
        )

        assertNull(config.startPointId)
        assertEquals("loading_1", config.loadingPointId)
        assertNull(config.endPointId)
        assertEquals(emptyList<String>(), config.selectedWorkRegionIds)
        assertEquals(emptyList<Int>(), config.regionRepeats)
        assertTrue(config.parkingPoints.isEmpty())
        assertNull(config.runSpeed)
    }

    @Test
    fun `cross floor config preserves parking map order`() {
        val parkingPoints = listOf(
            ParkingPointData("map_floor_1", "parking_floor_1", "elevator_point_1", "elevator_1"),
            ParkingPointData("map_floor_2", "parking_floor_2", "elevator_point_2", "elevator_2"),
        )

        val config = buildTaskConfig(
            taskId = "task_1784700123456",
            mapId = "map_floor_1",
            loadingPointId = "loading_1",
            unloadingPoints = listOf(UnloadingPointData("unloading_2", 3)),
            parkingPoints = parkingPoints,
        )

        assertEquals(parkingPoints, config.parkingPoints)
        assertNull(config.endPointId)
    }

    @Test
    fun `cross floor task includes route parking relations in map order`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            destPoints = listOf(DestPointConfig("dest_1", "map_floor_2", "unloading_2", 1)),
            maps = listOf(
                MapListItem("map_floor_1", "一层"),
                MapListItem("map_floor_2", "二层"),
                MapListItem("map_floor_3", "三层"),
            ),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("loading_1", "map_floor_1", "loading"),
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
                "map_floor_2" to listOf(
                    point("elevator_point_2", "map_floor_2", "elevator", elevatorDeviceCode = "elevator_2"),
                    point("parking_2", "map_floor_2", "parking", elevatorPointId = "elevator_point_2"),
                ),
                "map_floor_3" to listOf(
                    point("elevator_point_3", "map_floor_3", "elevator", elevatorDeviceCode = "elevator_3"),
                    point("parking_3", "map_floor_3", "parking", elevatorPointId = "elevator_point_3"),
                ),
            ),
        )

        val result = resolveTaskParkingPoints(state).getOrThrow()

        assertEquals(listOf("parking_1", "parking_2"), result.map { it.pointId })
        assertEquals(listOf("elevator_point_1", "elevator_point_2"), result.map { it.elevatorPointId })
        assertEquals(listOf("elevator_1", "elevator_2"), result.map { it.elevatorDeviceCode })
    }

    @Test
    fun `new route binds one elevator in both directions and requires each exit point`() {
        val maps = listOf("floor_1", "floor_2")
        fun landing(map: String, code: String): List<PointItem> {
            val cabin = "${map}_${code}_cabin"
            return listOf(
                point(cabin, map, "elevator", elevatorDeviceCode = code),
                point("${map}_${code}_parking", map, "parking", elevatorPointId = cabin),
                point("${map}_${code}_exit", map, "elevator_exit", elevatorPointId = cabin),
            )
        }
        val state = NewTaskWizardUiState(
            taskId = "route",
            isCrossFloor = true,
            startMapId = maps[0],
            destPoints = listOf(DestPointConfig("dest", maps[1], "unloading")),
            pointsByMapId = mapOf(
                maps[0] to (landing(maps[0], "A") + landing(maps[0], "B")),
                maps[1] to landing(maps[1], "A"),
            ),
        )
        val bindings = resolveTaskParkingPoints(state, requireExitPoints = true).getOrThrow()
        assertEquals(listOf("A", "A"), bindings.map { it.elevatorDeviceCode })
        assertEquals(listOf("floor_1_A_exit", "floor_2_A_exit"), bindings.map { it.exitPointId })

        val missingExit = state.copy(pointsByMapId = state.pointsByMapId +
            (maps[1] to landing(maps[1], "A").filterNot { it.type == "elevator_exit" }))
        assertTrue(resolveTaskParkingPoints(missingExit, requireExitPoints = true).isFailure)

        val multiple = state.copy(pointsByMapId = maps.associateWith { landing(it, "A") + landing(it, "B") })
        assertTrue(resolveTaskParkingPoints(multiple, requireExitPoints = true).isFailure)
        val selected = multiple.copy(autoAllocateElevator = false, selectedElevatorDeviceCode = "B",
            availableElevators = listOf(ElevatorInfo("B")))
        assertEquals(listOf("B", "B"),
            resolveTaskParkingPoints(selected, requireExitPoints = true).getOrThrow().map { it.elevatorDeviceCode })
    }

    @Test
    fun `manual elevator allocation only includes parking points bound to selected elevator`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            autoAllocateElevator = false,
            availableElevators = listOf(ElevatorInfo("elevator_2")),
            selectedElevatorDeviceCode = "elevator_2",
            startMapId = "map_floor_1",
            destPoints = listOf(DestPointConfig("dest_1", "map_floor_2", "unloading_2", 1)),
            maps = listOf(
                MapListItem("map_floor_1", "一层"),
                MapListItem("map_floor_2", "二层"),
            ),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                    point("elevator_point_1_e2", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_2"),
                    point("parking_1_e2", "map_floor_1", "parking", elevatorPointId = "elevator_point_1_e2"),
                ),
                "map_floor_2" to listOf(
                    point("elevator_point_2", "map_floor_2", "elevator", elevatorDeviceCode = "elevator_2"),
                    point("parking_2", "map_floor_2", "parking", elevatorPointId = "elevator_point_2"),
                ),
            ),
        )

        val result = resolveTaskParkingPoints(state).getOrThrow()

        assertEquals(listOf("parking_1_e2", "parking_2"), result.map { it.pointId })
        assertEquals(listOf("elevator_point_1_e2", "elevator_point_2"), result.map { it.elevatorPointId })
        assertEquals(listOf("elevator_2", "elevator_2"), result.map { it.elevatorDeviceCode })
    }

    @Test
    fun `manual elevator allocation keeps multiple parking points bound to selected elevator`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            autoAllocateElevator = false,
            availableElevators = listOf(ElevatorInfo("elevator_1")),
            selectedElevatorDeviceCode = "elevator_1",
            startMapId = "map_floor_1",
            destPoints = listOf(DestPointConfig("dest_1", "map_floor_2", "unloading_2", 1)),
            maps = listOf(
                MapListItem("map_floor_1", "一层"),
                MapListItem("map_floor_2", "二层"),
            ),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
                "map_floor_2" to listOf(
                    point("elevator_point_2", "map_floor_2", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_2", "map_floor_2", "parking", elevatorPointId = "elevator_point_2"),
                ),
            ),
        )

        val result = resolveTaskParkingPoints(state).getOrThrow()

        assertEquals(listOf("parking_1", "parking_2"), result.map { it.pointId })
    }

    @Test
    fun `manual elevator allocation rejects unavailable elevator`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            autoAllocateElevator = false,
            availableElevators = listOf(ElevatorInfo("elevator_1")),
            selectedElevatorDeviceCode = "unknown",
            startMapId = "map_floor_1",
            maps = listOf(MapListItem("map_floor_1", "一层")),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
            ),
        )

        assertEquals(
            "请选择有效电梯",
            resolveTaskParkingPoints(state).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `device assignment validation rejects unavailable manual elevator`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            autoAllocateElevator = false,
            availableElevators = listOf(ElevatorInfo("elevator_1")),
            selectedElevatorDeviceCode = "unknown",
            availableDevices = listOf(DeviceInfo(id = "device_1", name = "设备 1")),
            assignedDeviceConfigs = listOf(
                DeviceAssignmentConfig(
                    instanceId = "assignment_1",
                    deviceId = "device_1",
                    floorId = "floor_1",
                ),
            ),
            deviceMapCheckStates = mapOf("device_1" to DeviceMapCheckState.Ready),
        )

        assertEquals("请选择有效电梯", validateDeviceAssignmentSelection(state))
    }

    @Test
    fun `manual elevator allocation rejects elevator without parking point`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            autoAllocateElevator = false,
            availableElevators = listOf(ElevatorInfo("elevator_1"), ElevatorInfo("elevator_2")),
            selectedElevatorDeviceCode = "elevator_2",
            startMapId = "map_floor_1",
            maps = listOf(MapListItem("map_floor_1", "一层")),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
            ),
        )

        assertEquals(
            "地图 一层 没有所选电梯对应的泊车点",
            resolveTaskParkingPoints(state).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `cross floor task rejects parking points without elevator point binding`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            maps = listOf(MapListItem("map_floor_1", "一层")),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(point("parking_1", "map_floor_1", "parking")),
            ),
        )

        val error = resolveTaskParkingPoints(state).exceptionOrNull()

        assertNotNull(error)
        assertEquals("泊车点 parking_1 未关联电梯点", error?.message)
    }

    @Test
    fun `cross floor task requires parking relation on every route map`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            destPoints = listOf(DestPointConfig("dest_1", "map_floor_2", "unloading_2", 1)),
            maps = listOf(
                MapListItem("map_floor_1", "一层"),
                MapListItem("map_floor_2", "二层"),
            ),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator", elevatorDeviceCode = "elevator_1"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
                "map_floor_2" to listOf(point("unloading_2", "map_floor_2", "unloading")),
            ),
        )

        assertEquals(
            "地图 二层 没有可用泊车点",
            resolveTaskParkingPoints(state).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `device assignment validation requires complete parking elevator relation`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            availableDevices = listOf(DeviceInfo(id = "device_1", name = "设备 1")),
            assignedDeviceConfigs = listOf(
                DeviceAssignmentConfig(instanceId = "assignment_1", deviceId = "device_1", floorId = "floor_1"),
            ),
            deviceMapCheckStates = mapOf("device_1" to DeviceMapCheckState.Ready),
            maps = listOf(MapListItem("map_floor_1", "一层")),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(point("parking_1", "map_floor_1", "parking")),
            ),
        )

        assertEquals(
            "泊车点 parking_1 未关联电梯点",
            validateDeviceAssignmentSelection(state),
        )
    }

    @Test
    fun `cross floor task rejects missing or unbound elevator point`() {
        val missingElevatorState = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            maps = listOf(
                MapListItem("map_floor_1", "一层"),
                MapListItem("map_floor_2", "二层"),
            ),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_2"),
                ),
                "map_floor_2" to listOf(
                    point("elevator_point_2", "map_floor_2", "elevator", elevatorDeviceCode = "elevator_2"),
                ),
            ),
        )
        val unboundElevatorState = missingElevatorState.copy(
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("elevator_point_1", "map_floor_1", "elevator"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "elevator_point_1"),
                ),
            ),
        )

        assertEquals(
            "泊车点 parking_1 不能关联其他地图的电梯点",
            resolveTaskParkingPoints(missingElevatorState).exceptionOrNull()?.message,
        )
        assertEquals(
            "电梯点 elevator_point_1 未关联电梯",
            resolveTaskParkingPoints(unboundElevatorState).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `cross floor task rejects relation target that is not elevator point`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1784700123456",
            isCrossFloor = true,
            startMapId = "map_floor_1",
            maps = listOf(MapListItem("map_floor_1", "一层")),
            pointsByMapId = mapOf(
                "map_floor_1" to listOf(
                    point("loading_1", "map_floor_1", "loading"),
                    point("parking_1", "map_floor_1", "parking", elevatorPointId = "loading_1"),
                ),
            ),
        )

        assertEquals(
            "泊车点 parking_1 关联的目标不是电梯点",
            resolveTaskParkingPoints(state).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `single floor task does not include parking points`() {
        val result = resolveTaskParkingPoints(
            NewTaskWizardUiState(taskId = "task_1784700123456", isCrossFloor = false),
        ).getOrThrow()

        assertTrue(result.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `config rejects non-positive unloading repeat`() {
        buildTaskConfig(
            taskId = "task_1784700123456",
            mapId = "map_1",
            loadingPointId = "loading_1",
            unloadingPoints = listOf(UnloadingPointData("unloading_1", 0)),
            parkingPoints = emptyList(),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `config rejects parking point without elevator point id`() {
        buildTaskConfig(
            taskId = "task_1784700123456",
            mapId = "map_floor_1",
            loadingPointId = "loading_1",
            unloadingPoints = listOf(UnloadingPointData("unloading_1", 1)),
            parkingPoints = listOf(
                ParkingPointData(
                    mapId = "map_floor_1",
                    pointId = "parking_1",
                    elevatorPointId = "",
                    elevatorDeviceCode = "elevator_1",
                ),
            ),
        )
    }

    private fun point(
        id: String,
        mapId: String,
        type: String,
        elevatorDeviceCode: String = "",
        elevatorPointId: String = "",
    ) = PointItem(
        id = id,
        name = id,
        mapId = mapId,
        mapName = mapId,
        type = type,
        worldX = 0.0,
        worldY = 0.0,
        previewX = 0f,
        previewY = 0f,
        elevatorDeviceCode = elevatorDeviceCode,
        elevatorPointId = elevatorPointId,
    )
}

package com.sinelynx.bricktransporter.feature.task.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceMapSynchronizationStateTest {

    @Test
    fun `required maps include start and every distinct destination map`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1",
            startMapId = "map_start",
            destPoints = listOf(
                DestPointConfig(id = "dest_1", mapId = "map_dest"),
                DestPointConfig(id = "dest_2", mapId = "map_start"),
                DestPointConfig(id = "dest_3", mapId = ""),
            ),
        )

        assertEquals(setOf("map_start", "map_dest"), state.requiredTaskMapIds())
    }

    @Test
    fun `download queue contains only each selected device missing maps`() {
        val state = NewTaskWizardUiState(
            taskId = "task_1",
            assignedDeviceConfigs = listOf(
                DeviceAssignmentConfig("assignment_1", "device_1"),
                DeviceAssignmentConfig("assignment_2", "device_2"),
            ),
            deviceMapCheckStates = mapOf(
                "device_1" to DeviceMapCheckState.Missing(linkedSetOf("map_1", "map_2")),
                "device_2" to DeviceMapCheckState.Missing(setOf("map_2")),
            ),
        )

        assertEquals(
            listOf("device_1" to linkedSetOf("map_1", "map_2")),
            state.buildMapDownloadQueue(setOf("device_1")),
        )
    }

    @Test
    fun `aggregate progress includes completed items and current item progress`() {
        assertEquals(50, calculateMapDownloadPercent(completedItems = 1, totalItems = 3, itemPercent = 50))
        assertEquals(100, calculateMapDownloadPercent(completedItems = 3, totalItems = 3, itemPercent = 0))
        assertEquals(null, calculateMapDownloadPercent(completedItems = 0, totalItems = 0, itemPercent = 0))
    }

    @Test
    fun `missing and failed checks block device step`() {
        val base = NewTaskWizardUiState(
            taskId = "task_1",
            availableDevices = listOf(DeviceInfo("device_1", "设备 1")),
            assignedDeviceConfigs = listOf(DeviceAssignmentConfig("assignment_1", "device_1", "floor_1")),
        )

        assertEquals(
            "请先为所选设备下载任务地图",
            validateDeviceAssignmentSelection(
                base.copy(deviceMapCheckStates = mapOf("device_1" to DeviceMapCheckState.Missing(setOf("map_1")))),
            ),
        )
        assertEquals(
            "设备地图检测失败，请重试",
            validateDeviceAssignmentSelection(
                base.copy(deviceMapCheckStates = mapOf("device_1" to DeviceMapCheckState.Failed("timeout"))),
            ),
        )
    }
}

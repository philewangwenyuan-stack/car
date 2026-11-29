package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDetailsUiStateTest {

    @Test
    fun mapsReportedChassisValuesAndUnits() {
        val details = DeviceStatusData(
            chassisStatusAvailable = true,
            batteryAvailable = true,
            batteryLevel = 85.6,
            leftWheelSpeedMps = 0.82,
            rightWheelSpeedMps = -0.8,
            chassisSystemStatus = 1,
            chassisRunStatus = 1,
            chassisOperationMode = 2,
            actualSteeringAngleDeg = -0.12,
            cylinderPosition = 12,
        ).toDeviceDetailsUiState()

        assertEquals("正常", details.systemStatusText)
        assertEquals("行驶中", details.runStatusText)
        assertEquals("远程模式", details.operationModeText)
        assertEquals("0.82 m/s", details.leftWheelSpeedText)
        assertEquals("-0.80 m/s", details.rightWheelSpeedText)
        assertEquals("-6.9°", details.steeringAngleText)
        assertEquals("12", details.cylinderPositionText)
        assertEquals("86%", details.batteryText)
        assertEquals(listOf("无异常"), details.faultTexts)
        assertFalse(details.systemFault)
        assertFalse(details.hasActiveFaults)
    }

    @Test
    fun reportsUnavailableValuesInsteadOfProtocolDefaults() {
        val details = DeviceStatusData(
            chassisStatusAvailable = false,
            batteryAvailable = false,
        ).toDeviceDetailsUiState()

        assertEquals("未上报", details.systemStatusText)
        assertEquals("未上报", details.leftWheelSpeedText)
        assertEquals("未上报", details.batteryText)
        assertEquals(listOf("未上报"), details.faultTexts)
        assertFalse(details.chassisStatusAvailable)
        assertFalse(details.batteryAvailable)
    }

    @Test
    fun keepsAvailableBatteryWhenChassisStatusIsUnavailable() {
        val details = DeviceStatusData(
            chassisStatusAvailable = false,
            batteryAvailable = true,
            batteryLevel = 42.0,
        ).toDeviceDetailsUiState()

        assertEquals("未上报", details.systemStatusText)
        assertEquals("42%", details.batteryText)
        assertTrue(details.batteryAvailable)
    }

    @Test
    fun mapsUnknownCodesAndAllTriggeredFaults() {
        val details = DeviceStatusData(
            chassisStatusAvailable = true,
            chassisSystemStatus = 9,
            chassisRunStatus = 8,
            chassisOperationMode = 7,
            deviceEmergencyFault = true,
            remoteEmergencyFault = true,
            steeringWheelFault = true,
            leftWheelFault = true,
            rightWheelFault = true,
            cylinderSensorFault = true,
            collisionSensorTriggered = true,
            leftFrontObstacleTriggered = true,
            leftRearObstacleTriggered = true,
            rightFrontObstacleTriggered = true,
            rightRearObstacleTriggered = true,
        ).toDeviceDetailsUiState()

        assertEquals("未知状态(9)", details.systemStatusText)
        assertEquals("未知状态(8)", details.runStatusText)
        assertEquals("未知状态(7)", details.operationModeText)
        assertEquals(11, details.faultTexts.size)
        assertEquals("设备急停异常", details.faultTexts.first())
        assertEquals("右后方避障传感器触发", details.faultTexts.last())
        assertTrue(details.hasActiveFaults)
    }

    @Test
    fun mapsEveryReportedTaskState() {
        val expected = mapOf(
            "idle" to "空闲",
            "loading" to "装货",
            "unloading" to "卸货",
            "transporting" to "运输中",
            "returning_to_loading" to "返回装货点",
            "parking" to "泊车点等待",
            "paused" to "任务已暂停",
            "stopped" to "任务已停止",
            "completed" to "任务已完成",
            "error" to "任务异常",
        )

        expected.forEach { (taskState, text) ->
            assertEquals(
                text,
                DeviceStatusData(chassisConnected = true, taskState = taskState).toMonitorStatusText(),
            )
        }
    }

    @Test
    fun derivesManualModeSwitchAndJoystickPermissions() {
        val manual = deviceItem(controlMode = DeviceControlMode.MANUAL)
        assertTrue(manual.joystickControlAllowed)
        assertTrue(manual.modeSwitchEnabled)

        val automatic = deviceItem(controlMode = DeviceControlMode.AUTOMATIC)
        assertFalse(automatic.joystickControlAllowed)
        assertTrue(automatic.modeSwitchEnabled)

        val automaticWithRunningTask = automatic.copy(taskState = "transporting")
        assertEquals(DeviceControlMode.AUTOMATIC, automaticWithRunningTask.controlMode)
        assertTrue(automaticWithRunningTask.modeSwitchEnabled)

        val switchingToAutomatic = manual.copy(pendingControlMode = DeviceControlMode.AUTOMATIC)
        assertFalse(switchingToAutomatic.joystickControlAllowed)
        assertFalse(switchingToAutomatic.modeSwitchEnabled)

        val offline = automatic.copy(online = false)
        assertFalse(offline.modeSwitchEnabled)
    }

    @Test
    fun resolvesMonitorModeFromLatestDeviceReport() {
        assertEquals(
            DeviceControlMode.MANUAL,
            resolveMonitorControlMode(
                status = DeviceStatusData(controlMode = "manual", controlModeValue = 0),
                previousMode = DeviceControlMode.AUTOMATIC,
            ),
        )
        assertEquals(
            DeviceControlMode.AUTOMATIC,
            resolveMonitorControlMode(
                status = DeviceStatusData(controlMode = "invalid", controlModeValue = 0),
                previousMode = DeviceControlMode.MANUAL,
            ),
        )
        assertEquals(
            DeviceControlMode.AUTOMATIC,
            resolveMonitorControlMode(
                status = null,
                previousMode = DeviceControlMode.AUTOMATIC,
            ),
        )
    }

    @Test
    fun cyclesLightingFromLatestReportedStatus() {
        assertEquals(1, nextLightingStatus(0))
        assertEquals(2, nextLightingStatus(1))
        assertEquals(0, nextLightingStatus(2))
        assertNull(nextLightingStatus(null))
        assertNull(nextLightingStatus(3))
    }

    @Test
    fun derivesLightingButtonTextAndAvailability() {
        val closed = deviceItem(DeviceControlMode.MANUAL).copy(lightingStatus = 0)
        assertEquals("灯光：关闭", closed.lightingButtonText)
        assertTrue(closed.lightingControlEnabled)
        assertEquals("灯光：近光", closed.copy(lightingStatus = 1).lightingButtonText)
        assertEquals("灯光：远光", closed.copy(lightingStatus = 2).lightingButtonText)

        val pending = closed.copy(pendingLightingStatus = 1)
        assertEquals("灯光：切换中…", pending.lightingButtonText)
        assertFalse(pending.lightingControlEnabled)

        val notReported = closed.copy(lightingStatus = null)
        assertEquals("灯光：未上报", notReported.lightingButtonText)
        assertFalse(notReported.lightingControlEnabled)

        val invalid = closed.copy(lightingStatus = 3)
        assertEquals("灯光：状态异常", invalid.lightingButtonText)
        assertFalse(invalid.lightingControlEnabled)
        assertFalse(closed.copy(online = false).lightingControlEnabled)
    }

    @Test
    fun resolvesReportedMapIdToLocalMapNameWithFallbacks() {
        val mapNamesById = mapOf(
            "map-1" to "一楼施工地图",
            "map-blank" to "  ",
        )

        assertEquals("一楼施工地图", resolveCurrentMapName("map-1", mapNamesById))
        assertEquals("map-unknown", resolveCurrentMapName("map-unknown", mapNamesById))
        assertEquals("map-blank", resolveCurrentMapName("map-blank", mapNamesById))
        assertEquals("--", resolveCurrentMapName("", mapNamesById))
        assertEquals("--", resolveCurrentMapName(null, mapNamesById))
    }

    private fun deviceItem(controlMode: DeviceControlMode) = DeviceItemUiState(
        id = "device-1",
        name = "设备1",
        online = true,
        currentMapName = "一楼施工地图",
        battery = 80,
        speed = 0f,
        statusText = "空闲",
        controlMode = controlMode,
    )
}

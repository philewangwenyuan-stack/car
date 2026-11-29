package com.sinelynx.bricktransporter.feature.task.viewmodel

import com.sinelynx.bricktransporter.core.mqtt.client.ParkingPointData
import com.sinelynx.bricktransporter.core.mqtt.client.TaskConfigData
import com.sinelynx.bricktransporter.core.mqtt.client.UnloadingPointData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 生成与建图任务一致的任务 ID。
 *
 * 调用方应在一次新建任务流程开始时调用一次并持有结果，避免页面重组或重复提交改变任务 ID。
 */
internal fun createTaskId(nowMillis: Long = System.currentTimeMillis()): String {
    val dateStr = SimpleDateFormat("yyyyMMddHHmmss", Locale.getDefault()).format(Date(nowMillis))
    return "task_$dateStr"
}

/**
 * 将新建任务表单转换为嵌入式 MQTT 协议模型。
 *
 * 当前页面没有协议工作区选择能力，因此工作区及重复次数固定为空；项目 ID 由
 * [com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient] 在发送前统一注入。
 */
internal fun buildTaskConfig(
    taskId: String,
    mapId: String,
    loadingPointId: String,
    unloadingPoints: List<UnloadingPointData>,
    parkingPoints: List<ParkingPointData>,
): TaskConfigData {
    require(taskId.isNotBlank()) { "任务 ID 不能为空" }
    require(mapId.isNotBlank()) { "起始地图不能为空" }
    require(loadingPointId.isNotBlank()) { "装货点不能为空" }
    require(unloadingPoints.isNotEmpty()) { "至少需要一个卸货点" }
    require(unloadingPoints.all { it.pointId.isNotBlank() && it.repeat > 0 }) {
        "卸货点及循环次数必须有效"
    }
    require(parkingPoints.all {
        it.mapId.isNotBlank() &&
            it.pointId.isNotBlank() &&
            it.elevatorPointId.isNotBlank() &&
            it.elevatorDeviceCode.isNotBlank()
    }) {
        "跨楼层泊车点配置必须完整"
    }
    return TaskConfigData(
        taskId = taskId,
        mapId = mapId,
        selectedWorkRegionIds = emptyList(),
        regionRepeats = emptyList(),
        loadingPointId = loadingPointId,
        unloadingPoints = unloadingPoints,
        parkingPoints = parkingPoints,
    )
}

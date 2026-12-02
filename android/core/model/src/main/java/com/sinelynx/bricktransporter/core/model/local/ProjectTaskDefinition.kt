package com.sinelynx.bricktransporter.core.model.local

import kotlinx.serialization.Serializable

/**
 * project_index.json 中 tasks 节点的任务定义。
 */
@Serializable
data class ProjectTaskDefinition(
    val projectId: String,
    val taskId: String,
    val loadingPoints: List<TaskLoadingPointDefinition>,
    val unloadingPoints: List<TaskUnloadingPointDefinition>,
    val parkingPoints: List<TaskParkingPointDefinition> = emptyList(),
    val runSpeed: Double = 0.1,
)

@Serializable
data class TaskLoadingPointDefinition(
    val pointId: String,
    val mapId: String,
)

@Serializable
data class TaskUnloadingPointDefinition(
    val pointId: String,
    val mapId: String,
    val repeat: Int = 1,
    val outboundWaypointIds: List<String> = emptyList(),
    val returnWaypointIds: List<String> = emptyList(),
    val outboundStopWaypointIds: List<String> = emptyList(),
    val returnStopWaypointIds: List<String> = emptyList(),
)

@Serializable
data class TaskParkingPointDefinition(
    val mapId: String,
    val pointId: String,
    val elevatorPointId: String,
    val elevatorDeviceCode: String,
    val exitPointId: String = "",
)

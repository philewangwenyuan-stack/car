package com.sinelynx.bricktransporter.core.model.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 任务控制结果（LOWER -> APP，MSG 0x0503 TaskCommandResponse，COMP_SCHEDULER）。
 */
data class TaskCommandResponsePayload(
    val resultValue: Int,
    val message: String,
    val taskId: String
)

data class TaskConfigResponsePayload(
    val resultValue: Int,
    val isSuccess: Boolean,
    val message: String,
    val taskId: String
)

/**
 * 任务状态、进度与当前位置（LOWER -> APP，MSG 0x0504 TaskStatusReport，COMP_SCHEDULER）。
 */
data class TaskStatusReportPayload(
    val taskId: String,
    val stateValue: Int,
    val progress: Float,
    val mapVersion: Int,
    val message: String,
    val positionX: Float?,
    val positionY: Float?,
    val headingDeg: Float?,
    val replanRequested: Boolean,
    val pathPointCount: Int,
    val pathVersion: Int,
    val remainWorkArea: Float,
    val totalWorkArea: Float,
    val remainTimeS: Float,
    val currentRegionId: String,
    val currentRegionRepeatIndex: Int,
    val currentRegionRepeatTotal: Int
)

data class TaskResultRegionPayload(
    val regionId: String,
    val regionName: String,
    val targetRepeat: Int,
    val executedRepeat: Int,
    val completed: Boolean,
    val unfinishedReason: String
)

data class TaskResultResponsePayload(
    val isSuccess: Boolean,
    val message: String,
    val mapId: String,
    val taskId: String,
    val finalStateValue: Int,
    val allCompleted: Boolean,
    val stopReason: String,
    val pathVersion: Int,
    val imageFormat: String,
    //实际只需要这个字段
    val imageBytes: ByteArray?,
    val imageWidth: Int,
    val imageHeight: Int,
    val finishedAt: Long,
    val selectedWorkRegionIds: List<String>,
    val regionResults: List<TaskResultRegionPayload>
)

/**
 * 调度器任务相关下行数据，供界面或其它模块订阅。
 */
object TaskSchedulerStream {
    private val _taskConfigResponse = MutableStateFlow<TaskConfigResponsePayload?>(null)
    val taskConfigResponse: StateFlow<TaskConfigResponsePayload?> = _taskConfigResponse.asStateFlow()

    private val _taskCommandResponse = MutableStateFlow<TaskCommandResponsePayload?>(null)
    val taskCommandResponse: StateFlow<TaskCommandResponsePayload?> = _taskCommandResponse.asStateFlow()

    private val _taskStatusReport = MutableStateFlow<TaskStatusReportPayload?>(null)
    val taskStatusReport: StateFlow<TaskStatusReportPayload?> = _taskStatusReport.asStateFlow()

    private val _taskResultResponse = MutableStateFlow<TaskResultResponsePayload?>(null)
    val taskResultResponse: StateFlow<TaskResultResponsePayload?> = _taskResultResponse.asStateFlow()

    fun publishTaskConfigResponse(payload: TaskConfigResponsePayload) {
        _taskConfigResponse.value = payload
    }

    fun publishTaskCommandResponse(payload: TaskCommandResponsePayload) {
        _taskCommandResponse.value = payload
    }

    fun publishTaskStatusReport(payload: TaskStatusReportPayload) {
        _taskStatusReport.value = payload
    }

    fun publishTaskResultResponse(payload: TaskResultResponsePayload) {
        _taskResultResponse.value = payload
    }

    fun resetTaskConfigResponse() {
        _taskConfigResponse.value = null
    }

    fun resetTaskCommandResponse() {
        _taskCommandResponse.value = null
    }

    fun resetTaskResultResponse() {
        _taskResultResponse.value = null
    }

    fun reset() {
        _taskConfigResponse.value = null
        _taskCommandResponse.value = null
        _taskStatusReport.value = null
        _taskResultResponse.value = null
    }
}

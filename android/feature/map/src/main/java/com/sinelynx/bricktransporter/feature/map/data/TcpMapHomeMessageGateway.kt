package com.sinelynx.bricktransporter.feature.map.data

import com.sinelynx.bricktransporter.core.model.state.DeviceStatusStream
import com.sinelynx.bricktransporter.core.model.state.MapCatalogStream
import com.sinelynx.bricktransporter.core.model.state.MapMetricsStream
import com.sinelynx.bricktransporter.core.model.state.MapPreviewStream
import com.sinelynx.bricktransporter.core.model.state.PathPlanStream
import com.sinelynx.bricktransporter.core.model.state.TaskRegionRepeatConfig
import com.sinelynx.bricktransporter.core.model.state.TaskSchedulerStream
import com.sinelynx.bricktransporter.core.tcp.TcpManager
import javax.inject.Inject
import kotlinx.coroutines.flow.flowOf
import sl_link.SlLink

/**
 * 地图首页与导航任务的 TCP 备用实现。
 *
 * 当前不会被 Hilt 注入；保留用于后续断网场景下 App 与单台设备直接通信。
 */
class TcpMapHomeMessageGateway @Inject constructor(
    private val tcpManager: TcpManager,
) : MapHomeMessageGateway {
    override val buildDevices = flowOf<List<MapBuildDevice>>(emptyList())
    override suspend fun startDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)
    override suspend fun stopDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)
    override suspend fun requestDeviceMapCatalog(deviceId: String) =
        Result.failure<List<DeviceMapSummary>>(UnsupportedOperationException("设备地图目录协议暂未接入"))
    override suspend fun deleteDeviceMap(deviceId: String, mapId: String) =
        Result.failure<Unit>(UnsupportedOperationException("TCP 暂不支持设备地图删除"))
    override suspend fun uploadDeviceMap(deviceId: String, mapId: String) =
        Result.failure<Unit>(UnsupportedOperationException("TCP 暂不支持设备地图上传"))
    override suspend fun downloadSelectedMaps(
        deviceId: String,
        mapIds: Collection<String>,
        includeProjectIndex: Boolean,
    ) = Result.failure<Unit>(UnsupportedOperationException("TCP 暂不支持云端地图下载"))
    override val robotPose = DeviceStatusStream.pose
    override val mapCatalog = MapCatalogStream.payload
    override val mapMetrics = MapMetricsStream.payload
    override val mapPreview = MapPreviewStream.payload
    override val taskResult = TaskSchedulerStream.taskResultResponse
    override val taskConfigResult = TaskSchedulerStream.taskConfigResponse
    override val pathPlan = PathPlanStream.payload

    override fun resetMapCatalog() = MapCatalogStream.reset()
    override suspend fun requestMapCatalog() = send { tcpManager.requestMapCatalog() }
    override fun resetMapMetrics() = MapMetricsStream.reset()
    override suspend fun requestMapMetrics(mapId: String) = send { tcpManager.requestMapMetrics(mapId) }
    override fun resetMapPreview() = MapPreviewStream.reset()
    override suspend fun requestMapPreview(mapId: String) = send { tcpManager.requestMapPreview(mapId) }
    override fun resetTaskResult() = TaskSchedulerStream.resetTaskResultResponse()
    override suspend fun requestTaskResult(mapId: String, taskId: String) =
        send { tcpManager.requestTaskResult(mapId = mapId, taskId = taskId) }
    override fun resetTaskConfigResult() = TaskSchedulerStream.resetTaskConfigResponse()
    override suspend fun configureTask(
        taskId: String,
        mapId: String,
        regionRepeats: List<TaskRegionRepeatConfig>,
    ) = send {
        tcpManager.requestTaskConfig(taskId = taskId, mapId = mapId, regionRepeats = regionRepeats)
    }
    override fun resetPathPlan() = PathPlanStream.reset()
    override suspend fun requestTaskPathPlan(taskId: String) =
        send { tcpManager.requestTaskPathPlan(taskId) }
    override suspend fun startTask(taskId: String) = send {
        tcpManager.sendTaskCommand(SlLink.TaskCommandType.TASK_CMD_START, taskId)
    }

    /** 将 TCP 布尔发送结果转换成业务层统一使用的 [Result]。 */
    private inline fun send(block: () -> Boolean): Result<Unit> = runCatching {
        check(block()) { "消息发送失败" }
    }
}

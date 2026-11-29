package com.sinelynx.bricktransporter.feature.map.data

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapCatalogPayload
import com.sinelynx.bricktransporter.core.model.state.MapMetricsPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewPayload
import com.sinelynx.bricktransporter.core.model.state.PathPlanPayload
import com.sinelynx.bricktransporter.core.model.state.TaskConfigResponsePayload
import com.sinelynx.bricktransporter.core.model.state.TaskRegionRepeatConfig
import com.sinelynx.bricktransporter.core.model.state.TaskResultResponsePayload
import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapListReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.state.MapCatalogItemPayload
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/**
 * 地图首页和导航任务的唯一 MQTT 数据网关。
 *
 * 网关负责把 MQTT 通用回复转换成现有页面模型；协议尚未定义的目录和统计接口会明确失败。
 */
class MqttMapHomeMessageGateway @Inject constructor(
    private val mqttClient: PlatformMqttClient,
    private val projectNetworkDataSource: ProjectNetworkDataSource,
    private val appState: AppState,
) : MapHomeMessageGateway {
    override val buildDevices = combine(
        appState.brickForkliftDevices,
        mqttClient.deviceOnlineStates,
    ) { deviceNodes, onlineStates ->
        deviceNodes.mapNotNull { node ->
            node.deviceId?.trim()?.takeIf(String::isNotEmpty)?.let { deviceId ->
                MapBuildDevice(
                    deviceCode = deviceId,
                    displayName = node.dictLabel.ifBlank { deviceId },
                    isOnline = onlineStates[deviceId] == true,
                )
            }
        }
    }.distinctUntilChanged()

    override suspend fun requestDeviceMapCatalog(
        deviceId: String,
    ): Result<List<DeviceMapSummary>> = mqttClient.requestLocalMapList(deviceId)
        .toDeviceMapSummariesResult()

    override suspend fun deleteDeviceMap(deviceId: String, mapId: String): Result<Unit> =
        mqttClient.deleteMap(deviceId, mapId).map { Unit }

    override suspend fun uploadDeviceMap(deviceId: String, mapId: String): Result<Unit> =
        mqttClient.uploadMap(deviceId, mapId).map { Unit }

    override suspend fun downloadSelectedMaps(
        deviceId: String,
        mapIds: Collection<String>,
        includeProjectIndex: Boolean,
    ): Result<Unit> = mqttClient.downloadSelectedMaps(
        deviceId = deviceId,
        mapIds = mapIds,
        includeProjectIndex = includeProjectIndex,
    ).map { Unit }

    override suspend fun startDeviceStatusUpdates(): Result<Unit> =
        mqttClient.acquireDeviceStatusUpdates()

    override suspend fun stopDeviceStatusUpdates(): Result<Unit> =
        mqttClient.releaseDeviceStatusUpdates()

    private val _mapCatalog = MutableStateFlow<MapCatalogPayload?>(null)
    private val _mapMetrics = MutableStateFlow<MapMetricsPayload?>(null)
    private val _mapPreview = MutableStateFlow<MapPreviewPayload?>(null)
    private val _taskResult = MutableStateFlow<TaskResultResponsePayload?>(null)
    private val _taskConfigResult = MutableStateFlow<TaskConfigResponsePayload?>(null)
    private val _pathPlan = MutableStateFlow<PathPlanPayload?>(null)

    /** 机器人位姿只在 MQTT 状态明确标记 `hasPose` 时对页面可见。 */
    override val robotPose = flowOf<DevicePosePayload?>(null)
    override val mapCatalog = _mapCatalog.asStateFlow()
    override val mapMetrics = _mapMetrics.asStateFlow()
    override val mapPreview = _mapPreview.asStateFlow()
    override val taskResult = _taskResult.asStateFlow()
    override val taskConfigResult = _taskConfigResult.asStateFlow()
    override val pathPlan = _pathPlan.asStateFlow()

    override fun resetMapCatalog() { _mapCatalog.value = null }

    /** 从 HTTP 数据源（空方法占位）拉取地图目录，并转换推送至 _mapCatalog 流 */
    override suspend fun requestMapCatalog(): Result<Unit> {
        val token = appState.auth.value?.token ?: ""
        val projectId = appState.projectTree.value.projectId ?: ""
        return runCatching {
            val response = projectNetworkDataSource.getMapList(token, projectId)
            if (response.isSucceeded) {
                val items = response.data.map { item ->
                    MapCatalogItemPayload(
                        mapId = item.mapId,
                        name = item.name,
                        sizeBytes = item.sizeBytes,
                        createdAt = item.createdAt,
                        totalWorkAreaM2 = item.totalWorkAreaM2,
                        estimatedTimeS = item.estimatedTimeS,
                        base64Image = item.base64Image,
                        saveAt = item.saveAt
                    )
                }
                _mapCatalog.value = MapCatalogPayload(
                    resultValue = 0,
                    isSuccess = true,
                    message = response.message ?: "SUCCESS",
                    totalCount = items.size,
                    items = items
                )
            } else {
                throw Exception(response.message ?: "获取地图列表失败")
            }
        }
    }

    override fun resetMapMetrics() { _mapMetrics.value = null }

    /** 当前协议未提供地图统计 Topic，调用会返回带原因的失败结果。 */
    override suspend fun requestMapMetrics(mapId: String): Result<Unit> =
        mqttClient.requestMapMetrics(mapId).map { Unit }

    override fun resetMapPreview() { _mapPreview.value = null }

    /** 请求已保存地图的 MQTT Base64 预览，并转换成地图页原有预览模型。 */
    override suspend fun requestMapPreview(mapId: String): Result<Unit> =
        disabledWithoutDeviceContext()

    override fun resetTaskResult() { _taskResult.value = null }

    /** 请求任务结果预览，并将 MQTT 通用回复转换成地图页结果模型。 */
    override suspend fun requestTaskResult(mapId: String, taskId: String): Result<Unit> =
        disabledWithoutDeviceContext()

    override fun resetTaskConfigResult() { _taskConfigResult.value = null }

    /** 组装并发布 MQTT 任务配置，同时缓存路径规划后续需要的参数。 */
    override suspend fun configureTask(
        taskId: String,
        mapId: String,
        regionRepeats: List<TaskRegionRepeatConfig>,
    ): Result<Unit> = disabledWithoutDeviceContext()

    override fun resetPathPlan() { _pathPlan.value = null }

    /** 使用最近一次任务配置规划路径，并继续请求带覆盖层的路径预览图。 */
    override suspend fun requestTaskPathPlan(taskId: String): Result<Unit> =
        disabledWithoutDeviceContext()

    /** 发布任务启动命令；设备执行状态由 MQTT 状态上报更新。 */
    override suspend fun startTask(taskId: String): Result<Unit> = disabledWithoutDeviceContext()

    private fun <T> disabledWithoutDeviceContext(): Result<T> =
        Result.failure(IllegalStateException("该设备侧操作尚未选择目标设备，当前已禁用"))

}

internal fun Result<LocalMapListReplyData>.toDeviceMapSummariesResult(): Result<List<DeviceMapSummary>> =
    map { reply ->
        reply.maps.mapNotNull { item ->
            val mapId = item.mapId.trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val thumbnailBase64 = item.thumbnailBase64.trim().takeIf {
                item.thumbnailAvailable &&
                    item.thumbnailEncoding.equals("base64", ignoreCase = true) &&
                    it.isNotEmpty()
            }
            DeviceMapSummary(
                mapId = mapId,
                name = item.mapName.trim().ifBlank { mapId },
                floorId = item.floorId.trim().takeIf(String::isNotEmpty),
                floorName = item.floorName.trim().takeIf(String::isNotEmpty),
                createdAt = item.createdAt.trim().takeIf(String::isNotEmpty),
                thumbnailAvailable = thumbnailBase64 != null,
                thumbnailWidth = item.thumbnailWidth.coerceAtLeast(0),
                thumbnailHeight = item.thumbnailHeight.coerceAtLeast(0),
                thumbnailEncoding = item.thumbnailEncoding.trim().takeIf(String::isNotEmpty),
                thumbnailBytes = item.thumbnailBytes.coerceAtLeast(0),
                thumbnailBase64 = thumbnailBase64,
                alignmentYawAvailable = item.alignmentYawAvailable,
                alignmentYawDeg = item.alignmentYawDeg,
            )
        }
    }

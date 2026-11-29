package com.sinelynx.bricktransporter.feature.map.data

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapCatalogPayload
import com.sinelynx.bricktransporter.core.model.state.MapMetricsPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewPayload
import com.sinelynx.bricktransporter.core.model.state.PathPlanPayload
import com.sinelynx.bricktransporter.core.model.state.TaskConfigResponsePayload
import com.sinelynx.bricktransporter.core.model.state.TaskRegionRepeatConfig
import com.sinelynx.bricktransporter.core.model.state.TaskResultResponsePayload
import kotlinx.coroutines.flow.Flow

data class MapBuildDevice(
    val deviceCode: String,
    val displayName: String,
    val isOnline: Boolean,
)

data class DeviceMapSummary(
    val mapId: String,
    val name: String,
    val floorId: String? = null,
    val floorName: String? = null,
    val createdAt: String? = null,
    val thumbnailPath: String? = null,
    val thumbnailVersion: Long = 0L,
    val thumbnailAvailable: Boolean = false,
    val thumbnailWidth: Int = 0,
    val thumbnailHeight: Int = 0,
    val thumbnailEncoding: String? = null,
    val thumbnailBytes: Int = 0,
    val thumbnailBase64: String? = null,
    val alignmentYawAvailable: Boolean = false,
    val alignmentYawDeg: Double? = null,
)

interface MapHomeMessageGateway {
    /** 当前项目的全部搬砖车设备，包含实时在线状态。 */
    val buildDevices: Flow<List<MapBuildDevice>>
    val robotPose: Flow<DevicePosePayload?>
    val mapCatalog: Flow<MapCatalogPayload?>
    val mapMetrics: Flow<MapMetricsPayload?>
    val mapPreview: Flow<MapPreviewPayload?>
    val taskResult: Flow<TaskResultResponsePayload?>
    val taskConfigResult: Flow<TaskConfigResponsePayload?>
    val pathPlan: Flow<PathPlanPayload?>

    suspend fun startDeviceStatusUpdates(): Result<Unit>
    suspend fun stopDeviceStatusUpdates(): Result<Unit>
    /** 查询指定设备当前项目下的本地地图目录。 */
    suspend fun requestDeviceMapCatalog(deviceId: String): Result<List<DeviceMapSummary>>
    /** 删除指定设备上的地图。 */
    suspend fun deleteDeviceMap(deviceId: String, mapId: String): Result<Unit>
    /** 将指定设备本地地图文件上传到文件服务器；不负责写 project_index。 */
    suspend fun uploadDeviceMap(deviceId: String, mapId: String): Result<Unit>
    /** 将云端指定地图和可选项目索引下载到设备。 */
    suspend fun downloadSelectedMaps(
        deviceId: String,
        mapIds: Collection<String>,
        includeProjectIndex: Boolean,
    ): Result<Unit>
    fun resetMapCatalog()
    suspend fun requestMapCatalog(): Result<Unit>
    fun resetMapMetrics()
    suspend fun requestMapMetrics(mapId: String): Result<Unit>
    fun resetMapPreview()
    suspend fun requestMapPreview(mapId: String): Result<Unit>
    fun resetTaskResult()
    suspend fun requestTaskResult(mapId: String, taskId: String): Result<Unit>
    fun resetTaskConfigResult()
    suspend fun configureTask(
        taskId: String,
        mapId: String,
        regionRepeats: List<TaskRegionRepeatConfig>,
    ): Result<Unit>
    fun resetPathPlan()
    suspend fun requestTaskPathPlan(taskId: String): Result<Unit>
    suspend fun startTask(taskId: String): Result<Unit>
}

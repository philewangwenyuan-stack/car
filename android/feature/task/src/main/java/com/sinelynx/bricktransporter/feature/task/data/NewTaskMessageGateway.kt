package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.state.MapCatalogPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewPayload
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceBatchException
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.TaskConfigData
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow

interface NewTaskMessageGateway {
    val mapCatalog: Flow<MapCatalogPayload?>
    val mapPreview: Flow<MapPreviewPayload?>
    val deviceStatuses: Flow<Map<String, DeviceStatusData>>

    /** 注册设备综合状态消费者；首个消费者负责订阅设备 status Topic。 */
    suspend fun startDeviceStatusUpdates(): Result<Unit>
    /** 注销设备综合状态消费者；最后一个消费者离开后取消订阅。 */
    suspend fun stopDeviceStatusUpdates(): Result<Unit>

    /** 保留 TCP 地图预览入口，供后续断网一对一通信恢复使用。 */
    fun requestMapPreview(mapId: String): Result<Unit>
    /** 查询指定设备在当前项目下保存的本地地图 ID。 */
    suspend fun requestDeviceLocalMapIds(deviceId: String): Result<Set<String>>
    /** 将指定地图及项目索引批量下载到设备，并等待最终结果。 */
    suspend fun downloadMapsToDevice(deviceId: String, mapIds: Collection<String>): Result<Unit>
    /** 在应用级作用域中批量投递设备当前楼层；mapId 固定为空，不阻塞调用方。 */
    fun dispatchDeviceFloors(assignments: Map<String, String>)
    /** 下发任务 ID；嵌入式收到后自行拉取对应的任务和项目数据。 */
    suspend fun synchronizeTask(deviceIds: Set<String>, taskId: String): Result<Unit>
    /** 通过统一 MQTT 业务入口下发任务配置，不在页面或网关中手工拼接 Topic。 */
    suspend fun configureTask(deviceId: String, data: TaskConfigData): Result<Unit>
    suspend fun preflightTask(deviceIds: Set<String>, task: ProjectTaskDefinition): Result<Unit>
    /** 向当前项目设备列表中的全部设备发送急停。 */
    suspend fun emergencyStop(): Result<Unit>
}

internal suspend fun executeDeviceBatch(
    deviceIds: Set<String>,
    block: suspend (String) -> Unit,
): Result<Unit> = runCatching {
    require(deviceIds.isNotEmpty()) { "请至少选择一台设备" }
    val failures = coroutineScope {
        deviceIds.map { deviceId ->
            async {
                runCatching { block(deviceId) }.exceptionOrNull()?.let { deviceId to it }
            }
        }.awaitAll().filterNotNull().toMap()
    }
    if (failures.isNotEmpty()) throw DeviceBatchException(failures)
}

internal suspend fun executeDeviceFloorAssignments(
    assignments: Map<String, String>,
    block: suspend (deviceId: String, mapId: String, floorId: String) -> Unit,
): Result<Unit> = executeDeviceBatch(assignments.keys) { deviceId ->
    block(deviceId, "", assignments.getValue(deviceId))
}

package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.data.di.ApplicationScope
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.state.MapCatalogStream
import com.sinelynx.bricktransporter.core.model.state.MapPreviewStream
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.mqtt.client.TaskConfigData
import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapListReplyData
import com.sinelynx.bricktransporter.core.tcp.TcpManager
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class DefaultNewTaskMessageGateway @Inject constructor(
    private val tcpManager: TcpManager,
    private val mqttClient: PlatformMqttClient,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : NewTaskMessageGateway {
    override val mapCatalog = MapCatalogStream.payload
    override val mapPreview = MapPreviewStream.payload
    override val deviceStatuses = mqttClient.deviceStatuses

    override suspend fun startDeviceStatusUpdates(): Result<Unit> =
        mqttClient.acquireDeviceStatusUpdates()

    override suspend fun stopDeviceStatusUpdates(): Result<Unit> =
        mqttClient.releaseDeviceStatusUpdates()

    override fun requestMapPreview(mapId: String): Result<Unit> = runCatching {
        check(tcpManager.requestMapPreview(mapId)) { "地图预览请求发送失败" }
    }

    override suspend fun requestDeviceLocalMapIds(deviceId: String): Result<Set<String>> =
        mqttClient.requestLocalMapList(deviceId).map(LocalMapListReplyData::toDeviceLocalMapIds)

    override suspend fun downloadMapsToDevice(
        deviceId: String,
        mapIds: Collection<String>,
    ): Result<Unit> = mqttClient.downloadSelectedMaps(
        deviceId = deviceId,
        mapIds = mapIds,
        includeProjectIndex = true,
    ).map { Unit }

    override fun dispatchDeviceFloors(assignments: Map<String, String>) {
        // Assignments contain floor IDs only. Map loading requires explicit operator confirmation.
        LogUtils.i(TAG, "任务楼层已记录，请在车辆地图管理中确认地图与初始位姿")
    }

    override suspend fun synchronizeTask(deviceIds: Set<String>, taskId: String): Result<Unit> =
        executeDeviceBatch(deviceIds) { deviceId ->
            mqttClient.setTaskId(deviceId, taskId).getOrThrow()
        }

    override suspend fun configureTask(deviceId: String, data: TaskConfigData): Result<Unit> =
        mqttClient.configureTask(deviceId, data)

    override suspend fun preflightTask(deviceIds: Set<String>, task: ProjectTaskDefinition): Result<Unit> =
        executeDeviceBatch(deviceIds) { deviceId ->
            downloadMapsToDevice(deviceId, emptyList()).getOrThrow()
            mqttClient.preflightTask(deviceId, task).getOrThrow()
        }

    override suspend fun emergencyStop(): Result<Unit> =
        mqttClient.emergencyStopAllDevices()

    private companion object {
        const val TAG = "NewTaskMessageGateway"
    }
}

internal fun LocalMapListReplyData.toDeviceLocalMapIds(): Set<String> =
    maps.mapNotNull { map -> map.mapId.trim().takeIf(String::isNotEmpty) }.toSet()

@Module
@InstallIn(SingletonComponent::class)
abstract class TaskMessageModule {
    @Binds
    @Singleton
    abstract fun bindNewTaskMessageGateway(
        implementation: DefaultNewTaskMessageGateway,
    ): NewTaskMessageGateway
}

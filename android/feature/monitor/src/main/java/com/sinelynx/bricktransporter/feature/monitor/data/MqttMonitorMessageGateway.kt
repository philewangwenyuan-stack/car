package com.sinelynx.bricktransporter.feature.monitor.data

import android.util.Base64
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.core.mqtt.client.CommandReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelAction
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelStatus
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.mqtt.client.toDevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.PreviewRequestData
import com.sinelynx.bricktransporter.core.mqtt.client.RadarRelocalizationData
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import javax.inject.Inject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/**
 * 监控页面唯一的 MQTT 通信实现。
 *
 * 地图预览通过 `map/preview` 命令定时请求，小车位姿来自设备综合状态上报。
 */
class MqttMonitorMessageGateway @Inject constructor(
    private val mqttClient: PlatformMqttClient,
) : MonitorMessageGateway {

    /** Broker 连接成功表示 App 具备发布和订阅 MQTT 消息的条件。 */
    override val connectionState = mqttClient.connectionState.map {
        it is MqttConnectionState.Connected
    }

    override val deviceOnlineStates = mqttClient.deviceOnlineStates
    override val deviceStatuses = mqttClient.deviceStatuses

    private val snapshotMutex = Mutex()
    private val _mapImagePayload = MutableStateFlow<MapImagePayload?>(null)
    override val mapImagePayload = _mapImagePayload.asStateFlow()

    override val mapImageBytes = mapImagePayload.map { it?.imageBytes }

    /** 从 MQTT 状态上报转换出的机器人地图坐标位姿。 */
    override val robotPoses = mqttClient.deviceStatuses.map { statuses ->
        statuses.mapNotNull { (deviceId, status) ->
            status.takeIf { it.hasPose }?.let {
                deviceId to it.toDevicePosePayload()
            }
        }.toMap()
    }

    override fun isConnected(): Boolean = mqttClient.isConnected()

    override suspend fun startDeviceStatusUpdates(): Result<Unit> =
        mqttClient.acquireDeviceStatusUpdates()

    override suspend fun stopDeviceStatusUpdates(): Result<Unit> =
        mqttClient.releaseDeviceStatusUpdates()

    /** 与建图 Step1 一样显式传 `LIVE_MAP`，请求设备当前的实时地图。 */
    override suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean): Result<Unit> = snapshotMutex.withLock {
        mqttClient.requestMapPreview(
            deviceId,
            createMonitorLiveMapPreviewRequest(includeOverlay),
        ).mapCatching { reply ->
            _mapImagePayload.value = reply.toMapImagePayload()
        }.onFailure { error ->
            LogUtils.w(TAG, "实时地图快照请求失败: deviceId=$deviceId, reason=${error.message}")
        }
    }

    override suspend fun requestSavedMaps(deviceId: String) =
        mqttClient.requestLocalMapList(deviceId).map { it.maps }

    override suspend fun requestSavedPreview(deviceId: String, mapId: String) =
        mqttClient.requestMapPreview(deviceId, PreviewRequestData(mapId = mapId, includeOverlay = false))
            .mapCatching {
                check(it.mapId == mapId) { "地图预览与当前选择不匹配" }
                it.toMapImagePayload()
            }

    override suspend fun prepareLocalizationMap(
        deviceId: String,
        mapId: String,
        sessionId: String,
        syncProjectIndex: Boolean,
    ): Result<String> {
        if (syncProjectIndex) {
            val result = mqttClient.downloadSelectedMaps(deviceId, emptyList(), includeProjectIndex = true)
            result.exceptionOrNull()?.let { return Result.failure(it) }
        }
        return mqttClient.prepareLocalizationMap(deviceId, mapId, sessionId)
    }

    override suspend fun armRelocalization(deviceId: String, mapId: String, sessionId: String, armed: Boolean) =
        mqttClient.armRelocalization(deviceId, mapId, sessionId, armed)

    override suspend fun submitInitialPose(
        deviceId: String, pose: com.sinelynx.bricktransporter.core.model.state.DevicePosePayload, sessionId: String,
    ) = mqttClient.requestRadarRelocalization(
        deviceId, RadarRelocalizationData(
            sessionId = sessionId, hasInitialPose = true,
            x = pose.x.toDouble(), y = pose.y.toDouble(), headingDeg = pose.headingDeg.toDouble(),
        ),
    ).mapCatching { checkNotNull(it.requestId) }

    override suspend fun setCurrentFloor(
        deviceId: String,
        mapId: String,
        floorId: String,
    ): Result<Unit> = mqttClient.setDeviceFloorAndAwaitLocalization(deviceId, mapId, floorId)

    override suspend fun sendRadarCommand(
        deviceId: String,
        command: CreateMapRadarCommand,
    ): Result<Unit> = when (command) {
        CreateMapRadarCommand.CLEAR_MAP -> mqttClient.sendRadarMapClear(deviceId)
        CreateMapRadarCommand.ENTER_LOCALIZATION -> mqttClient.sendRadarLocalizationMode(deviceId)
        CreateMapRadarCommand.SYNC_MAP -> mqttClient.sendRadarMapSync(deviceId)
        CreateMapRadarCommand.ENTER_MAPPING -> mqttClient.sendRadarMappingMode(deviceId)
    }

    /**
     * 将监控页人工选定的初始位姿下发为雷达重定位请求（MQTT 通道）。
     *
     * 与建图 Step1 的 MQTT 实现保持一致：把 [DevicePosePayload] 的 (x, y, headingDeg)
     * 转换为协议层 [RadarRelocalizationData]，`hasInitialPose` 固定为 `true`，再交给
     * [PlatformMqttClient.requestRadarRelocalization] 完成 Topic 发布与超时等待。
     * 最后通过 `.map { Unit }` 把 `Result<CommandReplyData>` 折叠为 `Result<Unit>`，
     * 让上层 ViewModel 只关心成败与错误消息。
     */
    override suspend fun requestRadarRelocalization(
        deviceId: String,
        pose: com.sinelynx.bricktransporter.core.model.state.DevicePosePayload,
    ): Result<Unit> = mqttClient.requestRadarRelocalization(
        deviceId = deviceId,
        data = RadarRelocalizationData(
            hasInitialPose = true,
            x = pose.x.toDouble(),
            y = pose.y.toDouble(),
            headingDeg = pose.headingDeg.toDouble(),
        ),
    ).map { Unit }

    override suspend fun startTask(deviceId: String, taskId: String): Result<Unit> =
        mqttClient.startTask(deviceId, taskId)

    override suspend fun continueTask(deviceId: String, taskId: String, taskContinueToken: String): Result<Unit> =
        mqttClient.continueTask(deviceId, taskId, taskContinueToken)

    override suspend fun pauseTask(deviceId: String, taskId: String): Result<Unit> =
        mqttClient.pauseTask(deviceId, taskId)

    override suspend fun stopTask(deviceId: String, taskId: String): Result<Unit> =
        mqttClient.stopTask(deviceId, taskId)

    override suspend fun releaseElevator(deviceId: String): Result<CommandReplyData> =
        mqttClient.releaseElevator(deviceId)

    override suspend fun controlElevator(
        deviceId: String,
        action: ElevatorPanelAction,
        floor: Int?,
    ): Result<ElevatorPanelStatus> = mqttClient.controlElevator(deviceId, action, floor)

    override suspend fun requestGlobalPath(
        deviceId: String,
        timeoutMs: Long,
    ): Result<GlobalPathReplyData> = mqttClient.requestGlobalPath(
        deviceId = deviceId,
        timeoutMs = timeoutMs,
    )

    override suspend fun sendRobotControl(
        deviceId: String,
        remoteX: Float,
        remoteY: Float,
        speedRatio: Float,
        maxSpeedMps: Float,
    ): Result<Unit> = mqttClient.manualControl(
        deviceId = deviceId,
        remoteX = remoteX.toDouble(),
        remoteY = remoteY.toDouble(),
        speedRatio = speedRatio.toDouble().coerceIn(0.0, MAX_SPEED_RATIO),
        maxSpeedMps = maxSpeedMps.toDouble().coerceIn(0.0, MAX_SPEED_MPS),
    )

    override suspend fun setControlMode(deviceId: String, mode: DeviceControlMode): Result<Unit> =
        mqttClient.setControlMode(deviceId, mode)

    override suspend fun setLighting(deviceId: String, command: Int): Result<Unit> =
        mqttClient.setLighting(deviceId, command)

    override suspend fun resetFault(deviceId: String): Result<Unit> =
        mqttClient.resetFault(deviceId)

    override suspend fun controlCylinder(deviceId: String, command: String): Result<Unit> =
        mqttClient.controlCylinder(deviceId, command)

    override suspend fun setVideoStreamEnabled(
        deviceId: String,
        enabled: Boolean,
    ): Result<CommandReplyData> = mqttClient.setVideoStreamEnabled(deviceId, enabled)

    private companion object {
        const val TAG = "MqttMonitorGateway"
        const val MAX_SPEED_RATIO = 1.0
        const val MAX_SPEED_MPS = 0.6
    }
}

/** 构造监控摇杆弹窗的实时地图请求。 */
internal fun createMonitorLiveMapPreviewRequest(includeOverlay: Boolean) = PreviewRequestData(
    mapId = LIVE_MAP_ID,
    includeOverlay = includeOverlay,
)

private const val LIVE_MAP_ID = "LIVE_MAP"

/** 将 MQTT 地图预览回复转换为监控页沿用的地图图像模型。 */
private fun CommandReplyData.toMapImagePayload(): MapImagePayload {
    val encodedImage = imageBase64?.takeIf(String::isNotBlank)
        ?: error("地图预览未返回 imageBase64")
    val imageWidth = width?.takeIf { it > 0 }
        ?: error("地图预览未返回有效 width")
    val imageHeight = height?.takeIf { it > 0 }
        ?: error("地图预览未返回有效 height")
    val rawGridWidth = sourceWidth?.takeIf { it > 0 } ?: imageWidth
    val rawGridHeight = sourceHeight?.takeIf { it > 0 } ?: imageHeight
    val originData = origin ?: error("地图预览未返回 origin")
    val decodedImage = Base64.decode(encodedImage, Base64.DEFAULT)
    check(decodedImage.isNotEmpty()) { "地图预览图片为空" }
    return MapImagePayload(
        imageBytes = decodedImage,
        mapWidth = imageWidth,
        mapHeight = imageHeight,
        resolution = resolution?.toFloat()?.takeIf { it > 0f }
            ?: error("地图预览未返回有效 resolution"),
        originX = originData.x,
        originY = originData.y,
        headingDeg = originData.headingDeg.toFloat(),
        sourceWidth = rawGridWidth,
        sourceHeight = rawGridHeight,
    )
}

package com.sinelynx.bricktransporter.feature.map.create.data

import com.sinelynx.bricktransporter.core.model.state.MapImageStream
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.RadarRelocalizationData
import com.sinelynx.bricktransporter.core.tcp.TcpManager
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRoadRegion
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.flowOf

/**
 * 建图流程的 TCP 备用底层通信网关实现。
 *
 * 【设计初衷】：
 * 当前 Hilt 默认依赖注入仍绑定为 MQTT 网关；本实现保留给后续无网络/局域网环境时，App 与底盘设备一对一直连使用。
 * 需要注意的是，当前老版 TCP 协议部分能力较弱，暂不支持路网及点位上传等高阶功能。
 */
class TcpCreateMapMessageGateway @Inject constructor(
    private val tcpManager: TcpManager,
    private val mqttClient: PlatformMqttClient,
) : CreateMapMessageGateway {
    override val deviceStatuses = flowOf<Map<String, DeviceStatusData>>(emptyMap())
    
    // 监听 TCP 协议中广播的地图图像流
    override val mapImage = MapImageStream.payload
    
    // 监听 TCP 协议中广播的设备位姿数据
    override val robotPoses = flowOf<Map<String, DevicePosePayload>>(emptyMap())

    override fun isConnected(): Boolean = tcpManager.isConnected()
    
    override suspend fun startDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)
    
    override suspend fun stopDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)

    override suspend fun clearLiveMapCache(deviceId: String): Result<Unit> =
        send { tcpManager.requestLiveMapCacheClear() }

    override suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean): Result<Unit> =
        send { tcpManager.requestMapSnapshot() }

    override suspend fun sendRadarCommand(
        deviceId: String,
        command: CreateMapRadarCommand,
    ): Result<Unit> = when (command) {
        CreateMapRadarCommand.CLEAR_MAP -> mqttClient.sendRadarMapClear(deviceId)
        CreateMapRadarCommand.SYNC_MAP -> mqttClient.sendRadarMapSync(deviceId)
        CreateMapRadarCommand.ENTER_LOCALIZATION -> mqttClient.sendRadarLocalizationMode(deviceId)
        CreateMapRadarCommand.ENTER_MAPPING -> mqttClient.sendRadarMappingMode(deviceId)
    }

    /**
     * TCP 备用网关的人工雷达重定位实现。
     *
     * 旧 TCP 协议没有专门的「带初始位姿的重定位」指令，因此本方法显式转发到
     * [PlatformMqttClient.requestRadarRelocalization]，借助 MQTT 通道完成请求。
     *
     * 这样设计的目的：
     * 1. 即使部署在纯 TCP 环境，UI 仍可保留「重定位」入口；
     * 2. 业务层只依赖 [CreateMapMessageGateway] 接口，不需要根据传输层判断是否隐藏按钮；
     * 3. 失败时仍以 [Result.failure] 反馈给上层，行为与 MQTT 实现保持一致。
     *
     * 注意：本方法仅在 `mqttClient` 仍持有有效连接时才可能成功；离线场景下需要上层先
     * 确保登录态与项目树可用。
     */
    override suspend fun requestRadarRelocalization(
        deviceId: String,
        pose: DevicePosePayload,
    ): Result<Unit> = mqttClient.requestRadarRelocalization(
        deviceId = deviceId,
        data = RadarRelocalizationData(
            hasInitialPose = true,
            x = pose.x.toDouble(),
            y = pose.y.toDouble(),
            headingDeg = pose.headingDeg.toDouble(),
        ),
    ).map { Unit }

    override suspend fun sendEmergencyStop(): Result<Unit> =
        mqttClient.emergencyStopAllDevices()

    override suspend fun sendRobotControl(
        deviceId: String,
        remoteX: Float,
        remoteY: Float,
        speedRatio: Float,
        maxSpeedMps: Float,
    ): Result<Unit> = send {
        tcpManager.sendRobotControlCommand(remoteX, remoteY, speedRatio, maxSpeedMps)
    }

    override suspend fun upsertRegion(deviceId: String, region: CreateMapRegion): Result<Unit> = when (region) {
        is CreateMapClearRegion -> send {
            tcpManager.sendMapEditClearRegion(
                editId = region.regionId,
                points = region.points.map { point -> point.x to point.y },
            )
        }
        is CreateMapControlRegion ->
            Result.failure(UnsupportedOperationException("TCP 建图网关不支持控制区域（禁区/减速/单向道）上传"))
        is CreateMapRoadRegion ->
            Result.failure(UnsupportedOperationException("TCP 建图网关不支持多边形路网上传"))
    }

    override suspend fun upsertPoint(deviceId: String, point: CreateMapRecordedPoint, mapId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("TCP 建图网关不支持定标任务点位上传"))

    override suspend fun setRoadNetwork(deviceId: String, points: List<MapWorldPoint>, mapId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("TCP 建图网关不支持多边形路网上传"))

    override suspend fun deletePoint(deviceId: String, pointId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("TCP 建图网关不支持删除定标任务点位"))

    override suspend fun saveMap(
        deviceId: String,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        sameNamePolicy: String,
    ): Result<Unit> = send {
        // 旧 TCP 协议没有 floorId、floorName、sameNamePolicy 字段；保留参数是为了与 MQTT 网关维持同一业务接口。
        tcpManager.requestSaveMap(mapId, mapName)
    }

    /**
     * 将 TCP 回调底层的布尔发送结果转换成业务层统一使用的协程异常捕获 [Result]。
     */
    private inline fun send(block: () -> Boolean): Result<Unit> = runCatching {
        check(block()) { "消息发送失败" }
    }
}

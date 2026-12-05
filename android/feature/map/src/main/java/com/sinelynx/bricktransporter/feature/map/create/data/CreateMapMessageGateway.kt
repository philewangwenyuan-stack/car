package com.sinelynx.bricktransporter.feature.map.create.data

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapGeo
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class CreateMapSnapshot(val raster: CreateMapRaster, val robotPose: DevicePosePayload?)

/**
 * 新建地图与编辑流程的底层通信网关接口。
 *
 * 封装了与底盘/MQTT服务交互的全部数据源和设备指令接口，屏蔽了具体的传输协议细节（如 MQTT 和 TCP）。
 */
interface CreateMapMessageGateway {
    /** 当前项目设备的综合状态，用于控制模式等安全门禁。 */
    val deviceStatuses: Flow<Map<String, DeviceStatusData>>

    /** 当前地图预览图及其坐标元数据流。 */
    val mapImage: Flow<MapImagePayload?>
    
    /** 从底层综合状态广播中转换出的机器人当前物理世界地图位姿流。 */
    val robotPoses: Flow<Map<String, DevicePosePayload>>
 
    /** 当前底层通信客户端是否已处于连接状态。 */
    fun isConnected(): Boolean

    val connectionUpdates: Flow<Boolean> get() = flowOf(isConnected())

    suspend fun switchToManualControl(deviceId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("当前设备不支持切换手动遥控"))
    
    /** 开启定时/长连接订阅设备状态上报。 */
    suspend fun startDeviceStatusUpdates(): Result<Unit>
    
    /** 释放/停止订阅设备状态上报。 */
    suspend fun stopDeviceStatusUpdates(): Result<Unit>
    
    /** 清理设备侧实时建图缓存，为新一次建图建立干净的起点。 */
    suspend fun clearLiveMapCache(deviceId: String): Result<Unit>
    
    /** 主动触发底盘设备生成并上报当前地图的最新预览快照。 */
    suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean = true): Result<Unit>

    /** 下发 Step1 雷达地图或模式控制指令。 */
    suspend fun startMapping(deviceId: String, mapId: String, floorId: String, sessionId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("当前设备不支持建图会话"))

    suspend fun cancelMapping(deviceId: String, sessionId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("当前设备不支持取消建图"))

    suspend fun requestMappingSnapshot(deviceId: String, sessionId: String): Result<CreateMapSnapshot> =
        Result.failure(UnsupportedOperationException("当前设备不支持建图预览"))

    suspend fun saveMapping(
        deviceId: String, mapId: String, mapName: String, floorId: String, floorName: String, sessionId: String,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("当前设备不支持保存建图会话"))

    suspend fun sendRadarCommand(deviceId: String, command: CreateMapRadarCommand): Result<Unit>

    /**
     * 使用人工选择的地图位姿请求雷达重新定位，并等待设备确认受理。
     *
     * 与 [sendRadarCommand] 中单纯的「进入定位模式」不同，本接口会携带一个用户指定的
     * 初始位姿（坐标 + 航向角），引导雷达以该先验重新在当前地图上完成全局定位。
     *
     * 实现要求：
     * - MQTT 实现使用 `deviceCtrl/{product}/{deviceId}/radar/relocalization` Topic，并
     *   等待 `/reply` 业务结果；
     * - TCP 实现因老协议未定义该能力，应显式委托给 [PlatformMqttClient]，避免静默失败；
     * - 设备在收到请求后会通过 [DeviceStatusData.radarLocalizationReady] 字段持续上报
     *   最终定位结果，本方法本身只关心请求是否被受理。
     *
     * @param deviceId 目标设备编码。
     * @param pose 用户在地图上点选并填写朝向得到的位姿，使用业务层通用的
     *   [DevicePosePayload] 模型。
     * @return 设备确认受理为成功；底层通信或参数校验失败时为 [Result.failure]。
     */
    suspend fun requestRadarRelocalization(deviceId: String, pose: DevicePosePayload): Result<Unit>

    /** 编辑已有地图时按目标地图 ID 获取快照；旧传输实现默认回退到普通快照。 */
    suspend fun requestMapSnapshotForMap(
        deviceId: String,
        mapId: String,
        includeOverlay: Boolean = true,
    ): Result<Unit> = requestMapSnapshot(deviceId, includeOverlay)
    
    /** 向当前项目设备列表中的全部车辆下发紧急制动指令。 */
    suspend fun sendEmergencyStop(): Result<Unit>
    
    /**
     * 将摇杆归一化位移和实际直线速度转换为手动运动控制指令发送给底盘。
     *
     * @param remoteX 摇杆在 X 轴上的归一化偏移（-1.0 到 1.0），代表转向控制
     * @param remoteY 摇杆在 Y 轴上的归一化偏移（-1.0 到 1.0），代表前进后退控制
     * @param speedRatio 摇杆从中心到边缘的径向拨动比例（0.0 到 1.0）
     * @param maxSpeedMps 最大直线速度，单位 m/s（0.0 到 0.6）
     */
    suspend fun sendRobotControl(
        deviceId: String,
        remoteX: Float,
        remoteY: Float,
        speedRatio: Float,
        maxSpeedMps: Float,
    ): Result<Unit>
 
    /**
     * 新增或完整更新单个地图区域。
     *
     * 路网工作区、障碍区、擦除区、裁剪区、减速区和单向通行区统一使用该入口，每次调用只提交
     * 一个区域，多个区域需要逐个调用。设备以 `projectId + regionId` 作为唯一键；同一项目内再次
     * 提交相同 [CreateMapRegion.regionId] 表示完整更新，因此调用方必须在重试和编辑期间保持
     * `regionId` 稳定。
     *
     * MQTT 实现会自动填写当前项目 ID。`mapId` 字段始终随请求发送：新建地图阶段使用
     * `LIVE_MAP`，修改已有地图时使用目标地图 ID。区域顶点必须使用未经旋转的原始 map
     * 坐标，单位为米。
     */
    suspend fun upsertRegion(deviceId: String, region: CreateMapRegion): Result<Unit>

    /** 编辑已有地图时，将区域明确绑定到目标地图。 */
    suspend fun upsertRegion(deviceId: String, region: CreateMapRegion, mapId: String): Result<Unit> =
        upsertRegion(deviceId, region)

    /** 查询已有地图的完整路网边界。 */
    suspend fun getRoadNetwork(deviceId: String, mapId: String): Result<List<MapWorldPoint>> =
        Result.failure(UnsupportedOperationException("当前传输方式不支持查询路网"))

    /** 查询已有地图的全部点位。 */
    suspend fun listPoints(deviceId: String, mapId: String): Result<List<CreateMapRecordedPoint>> =
        Result.failure(UnsupportedOperationException("当前传输方式不支持查询点位"))
 
    /**
     * 将 Step3 中记录/标记的装货点、卸货点、电梯点或泊车点上传到已保存的地图上。
     *
     * @param point 已定标保存的 recordedPoint 模型数据
     * @param mapId 当前已保存地图的目标 ID
     */
    suspend fun upsertPoint(deviceId: String, point: CreateMapRecordedPoint, mapId: String): Result<Unit>

    /**
     * 设置/更新地图的路网多边形。
     */
    suspend fun setRoadNetwork(deviceId: String, points: List<MapWorldPoint>, mapId: String): Result<Unit>

    /**
     * 按 `pointId` 删除任务点位。
     */
    suspend fun deletePoint(deviceId: String, pointId: String): Result<Unit>

    /**
     * 要求设备正式保存当前建图完毕后的地图。
     *
     * @param mapId 本次生成的地图唯一 UUID
     * @param mapName 用户填写的最终地图路径/名称（如 楼栋-楼层名）
     * @param floorId 楼层节点 ID，用于做云端/空间字典的绑定
     * @param floorName 楼层节点名称
     * @param sameNamePolicy 同名覆盖策略，默认为 "replace"
     */
    suspend fun saveMap(
        deviceId: String,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        sameNamePolicy: String = "replace",
    ): Result<Unit>

}

/**
 * 内部辅助扩展函数：将底盘传输层返回的 [MapImagePayload] 适配转换成建图业务层使用的 [CreateMapRaster] 模型。
 */
internal fun MapImagePayload.toCreateMapRaster(): CreateMapRaster = CreateMapRaster(
    bytes = imageBytes,
    width = mapWidth,
    height = mapHeight,
    geo = CreateMapGeo(
        mapWidth = sourceWidth,
        mapHeight = sourceHeight,
        resolution = resolution,
        originX = originX,
        originY = originY,
        headingDeg = headingDeg,
    ),
    rawGridWidth = sourceWidth,
    rawGridHeight = sourceHeight,
    editScaleX = mapWidth.toFloat() / sourceWidth.coerceAtLeast(1),
    editScaleY = mapHeight.toFloat() / sourceHeight.coerceAtLeast(1),
)

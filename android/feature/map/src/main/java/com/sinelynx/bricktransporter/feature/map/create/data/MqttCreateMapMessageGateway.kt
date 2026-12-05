package com.sinelynx.bricktransporter.feature.map.create.data

import android.util.Base64
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.CommandReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.mqtt.client.MapCoordinateData
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.mqtt.client.toDevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.PreviewRequestData
import com.sinelynx.bricktransporter.core.mqtt.client.RegionData
import com.sinelynx.bricktransporter.core.mqtt.client.RadarRelocalizationData
import com.sinelynx.bricktransporter.core.mqtt.client.RoadNetworkData
import com.sinelynx.bricktransporter.core.mqtt.client.TaskPointData
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRoadRegion
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map

/**
 * 新建地图流程唯一的 MQTT 通信实现类。
 *
 * 封装了通过 MQTT 客户端与底盘/服务器进行的发布与订阅交互。
 * 未定义 Topic 的能力通过 [PlatformMqttClient] 预留方法明确返回失败，不再回退到旧 TCP 模式。
 */
class MqttCreateMapMessageGateway @Inject constructor(
    private val mqttClient: PlatformMqttClient,
) : CreateMapMessageGateway {
    override val deviceStatuses = mqttClient.deviceStatuses
    
    // 保留最新地图供新订阅者回放，同时允许相同快照重复发射，避免 UI 状态重置后无法恢复地图。
    private val _mapImage = MutableSharedFlow<MapImagePayload?>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val mapImage = _mapImage.asSharedFlow()

    // 观察并自动转换底盘遥测上报中的位姿数据；显示航向始终叠加实时对齐角。
    override val robotPoses = mqttClient.deviceStatuses.map { statuses ->
        statuses.mapNotNull { (deviceId, status) ->
            status.takeIf { it.hasPose }?.let {
                deviceId to it.toDevicePosePayload()
            }
        }.toMap()
    }

    override fun isConnected(): Boolean = mqttClient.isConnected()

    override val connectionUpdates = mqttClient.connectionState.map { mqttClient.isConnected() }

    override suspend fun switchToManualControl(deviceId: String): Result<Unit> =
        mqttClient.setControlMode(deviceId, DeviceControlMode.MANUAL)
    
    override suspend fun startDeviceStatusUpdates(): Result<Unit> = mqttClient.acquireDeviceStatusUpdates()
    
    override suspend fun stopDeviceStatusUpdates(): Result<Unit> = mqttClient.releaseDeviceStatusUpdates()
    
    override suspend fun clearLiveMapCache(deviceId: String): Result<Unit> =
        mqttClient.clearLiveMap(deviceId).map { Unit }
    
    /**
     * 请求新建地图阶段的实时预览。
     *
     * 新建流程必须显式使用 `LIVE_MAP`，不能根据设备状态中的历史地图 ID 推断目标地图，
     * 否则设备刚从其他地图切换到建图页面时可能返回旧地图预览。
     *
     * @param includeOverlay 是否要求设备在实时栅格图上叠加区域等业务图层。
     * @return 设备成功返回并解析预览时为成功；通信、协议解析或图片校验失败时为失败。
     */
    override suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean): Result<Unit> {
        return mqttClient.requestMapPreview(
            deviceId,
            PreviewRequestData(
                mapId = LIVE_MAP_ID,
                includeOverlay = includeOverlay
            )
        ).mapCatching { reply ->
            check(_mapImage.tryEmit(reply.toMapImagePayload())) { "地图快照分发失败" }
        }
    }

    override suspend fun startMapping(deviceId: String, mapId: String, floorId: String, sessionId: String) =
        mqttClient.startMapping(deviceId, mapId, floorId, sessionId)

    override suspend fun cancelMapping(deviceId: String, sessionId: String) =
        mqttClient.cancelMapping(deviceId, sessionId)

    override suspend fun requestMappingSnapshot(deviceId: String, sessionId: String) =
        mqttClient.requestMapPreview(
            deviceId,
            PreviewRequestData(mapId = LIVE_MAP_ID, includeOverlay = false, sessionId = sessionId),
        ).mapCatching { reply ->
            check(reply.sessionId == sessionId && reply.mapId == LIVE_MAP_ID) { "建图预览与当前会话不匹配" }
            val pose = reply.robotPose?.takeIf { it.available }?.let {
                val heading = it.baseHeadingDeg ?: it.headingDeg
                DevicePosePayload(it.x.toFloat(), it.y.toFloat(), heading.toFloat())
            }?.takeIf { it.x.isFinite() && it.y.isFinite() && it.headingDeg.isFinite() }
            CreateMapSnapshot(reply.toMapImagePayload().toCreateMapRaster(), pose)
        }

    override suspend fun saveMapping(
        deviceId: String, mapId: String, mapName: String, floorId: String, floorName: String, sessionId: String,
    ) = mqttClient.saveMap(deviceId, mapId, mapName, floorId, floorName, sessionId = sessionId).map { Unit }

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
     * 将用户在 UI 上选定的初始位姿下发为雷达人工重定位请求。
     *
     * 该方法负责业务层 [DevicePosePayload]（`Float`，弧度约定）到 MQTT 协议层
     * [RadarRelocalizationData]（`Double`，度约定）的类型转换，并把 `hasInitialPose`
     * 固定为 `true` 以告知嵌入式端必须按给出的先验完成全局定位。
     *
     * 实现说明：
     * - 完全委托 [PlatformMqttClient.requestRadarRelocalization] 处理实际 Topic 与超时；
     * - `.map { Unit }` 把 `Result<CommandReplyData>` 折叠为 `Result<Unit>`，让上层
     *   ViewModel 只关心成败与错误消息。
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

    override suspend fun requestMapSnapshotForMap(
        deviceId: String,
        mapId: String,
        includeOverlay: Boolean,
    ): Result<Unit> {
        val resolvedMapId = mapId.trim().takeIf(String::isNotEmpty)
            ?: return Result.failure(IllegalArgumentException("mapId 不能为空"))
        return mqttClient.requestMapPreview(
            deviceId,
            PreviewRequestData(
                mapId = resolvedMapId,
                includeOverlay = includeOverlay,
            )
        ).mapCatching { reply ->
            check(_mapImage.tryEmit(reply.toMapImagePayload())) { "地图快照分发失败" }
        }
    }

    override suspend fun sendEmergencyStop(): Result<Unit> =
        mqttClient.emergencyStopAllDevices()
    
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

    private companion object {
        const val MAX_SPEED_RATIO = 1.0
        const val MAX_SPEED_MPS = 0.6
    }

    override suspend fun upsertRegion(deviceId: String, region: CreateMapRegion): Result<Unit> {
        // 新建地图阶段的区域统一上传到实时建图缓存，避免误用设备状态中残留的旧地图 ID
        val mapId = LIVE_MAP_ID
        // 根据区域的实际类型，转换成 MQTT 要求的强类型 RegionData 结构
        val data = when (region) {
            is CreateMapClearRegion -> region.toMqttData(mapId)
            is CreateMapControlRegion -> region.toMqttData(mapId)
            is CreateMapRoadRegion -> region.toMqttData(mapId)
        }
        return mqttClient.upsertRegion(deviceId, data).map { Unit }
    }

    override suspend fun upsertRegion(deviceId: String, region: CreateMapRegion, mapId: String): Result<Unit> {
        val resolvedMapId = mapId.trim().takeIf(String::isNotEmpty)
            ?: return Result.failure(IllegalArgumentException("mapId 不能为空"))
        val data = when (region) {
            is CreateMapClearRegion -> region.toMqttData(resolvedMapId)
            is CreateMapControlRegion -> region.toMqttData(resolvedMapId)
            is CreateMapRoadRegion -> region.toMqttData(resolvedMapId)
        }
        return mqttClient.upsertRegion(deviceId, data).map { Unit }
    }

    override suspend fun getRoadNetwork(deviceId: String, mapId: String): Result<List<MapWorldPoint>> =
        mqttClient.getRoadNetwork(deviceId, mapId).mapCatching { reply ->
            reply.roadNetwork.toCreateMapRoadPoints()
        }

    override suspend fun listPoints(deviceId: String, mapId: String): Result<List<CreateMapRecordedPoint>> =
        mqttClient.listPoints(deviceId = deviceId, mapId = mapId).mapCatching { reply ->
            reply.points.orEmpty().toCreateMapRecordedPoints()
        }

    override suspend fun upsertPoint(
        deviceId: String,
        point: CreateMapRecordedPoint,
        mapId: String,
    ): Result<Unit> {
        val resolvedMapId = mapId.trim().takeIf(String::isNotEmpty)
            ?: LIVE_MAP_ID
        return mqttClient.upsertPoint(
            deviceId,
            TaskPointData(
                pointId = point.id,
                name = point.name,
                type = point.type.mqttType,
                mapId = resolvedMapId,
                x = point.pose.x.toDouble(),
                y = point.pose.y.toDouble(),
                headingDeg = point.pose.headingDeg.toDouble(),
                enabled = point.enabled,
            )
        ).map { Unit }
    }

    override suspend fun setRoadNetwork(
        deviceId: String,
        points: List<MapWorldPoint>,
        mapId: String,
    ): Result<Unit> {
        val resolvedMapId = mapId.trim().takeIf(String::isNotEmpty)
            ?: LIVE_MAP_ID
        return mqttClient.setRoadNetwork(
            deviceId,
            RoadNetworkData(
                projectId = "",
                mapId = resolvedMapId,
                points = points.map { MapCoordinateData(it.x.toDouble(), it.y.toDouble()) }
            )
        ).map { Unit }
    }

    override suspend fun deletePoint(deviceId: String, pointId: String): Result<Unit> =
        mqttClient.deletePoint(deviceId, pointId).map { Unit }

    override suspend fun saveMap(
        deviceId: String,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        sameNamePolicy: String,
    ): Result<Unit> =
        mqttClient.saveMap(deviceId, mapId, mapName, floorId, floorName, sameNamePolicy).map { Unit }

}

/**
 * 转换路网区域数据至 MQTT 协议格式。
 * 路网在底盘侧被识别为 "work" 工作区类型。
 */
private fun CreateMapRoadRegion.toMqttData(mapId: String): RegionData = RegionData(
    projectId = "",
    regionId = regionId,
    name = "路网",
    mapId = mapId,
    type = "work",
    points = points.map { point -> MapCoordinateData(point.x.toDouble(), point.y.toDouble()) },
)

/**
 * 转换擦除区区域数据至 MQTT 协议格式。
 * 在底盘侧被识别为 "erase" 强清空障碍物图层类型。
 */
private fun CreateMapClearRegion.toMqttData(mapId: String): RegionData = RegionData(
    projectId = "",
    regionId = regionId,
    name = "地图擦除区$id",
    mapId = mapId,
    type = "erase",
    points = points.map { point ->
        MapCoordinateData(point.x.toDouble(), point.y.toDouble())
    },
)

/**
 * 转换控制区域区域数据（禁区/减速/单向）至 MQTT 协议格式。
 * 会根据控制区域的矩形或圆形几何特性，在世界坐标系下采样或换算出顶点的闭合边界坐标点集。
 */
private fun CreateMapControlRegion.toMqttData(mapId: String): RegionData {
    val mqttType = when (type) {
        CreateMapRegionType.FORBIDDEN -> "obstacle"
        CreateMapRegionType.SLOW -> "slowdown"
        CreateMapRegionType.ONE_WAY -> "oneWay"
    }
    // 获取多边形包围框顶点
    val points = when (shape) {
        CreateMapRegionShape.RECTANGLE -> rectangleBoundaryPoints()
        CreateMapRegionShape.CIRCLE -> circleBoundaryPoints()
        CreateMapRegionShape.POLYGON -> emptyList()
    }.map { point -> MapCoordinateData(point.first.toDouble(), point.second.toDouble()) }
    
    // 如果是单向道，结合 oneWayForward 属性，顺着矩形旋转偏角生成最终指向的航向角（度）
    val oneWayHeading = rectangle?.rotationDeg
        ?.let { heading -> normalizeDegrees(heading + if (oneWayForward) 0f else 180f) }
        ?.toDouble()
        
    return RegionData(
        projectId = "",
        regionId = regionId,
        name = type.label,
        mapId = mapId,
        type = mqttType,
        points = points,
        speedLimit = if (type == CreateMapRegionType.SLOW) DEFAULT_SLOWDOWN_SPEED_MPS else null,
        headingDeg = if (type == CreateMapRegionType.ONE_WAY) oneWayHeading else null,
    )
}

/**
 * 将矩形的中心点、尺寸和旋转偏角映射转化为世界坐标下的 4 个角点序列（逆时针/顺时针闭合）。
 */
private fun CreateMapControlRegion.rectangleBoundaryPoints(): List<Pair<Float, Float>> {
    val region = requireNotNull(rectangle) { "矩形区域缺少 rectangle 数据" }
    val halfWidth = region.widthM / 2f
    val halfHeight = region.heightM / 2f
    val radians = region.rotationDeg * PI.toFloat() / 180f
    val cosine = cos(radians)
    val sine = sin(radians)
    // 局部中心对称的4个角点
    return listOf(
        -halfWidth to -halfHeight,
        halfWidth to -halfHeight,
        halfWidth to halfHeight,
        -halfWidth to halfHeight,
    ).map { (localX, localY) ->
        // 应用二维平面旋转矩阵变换，转换到世界地图坐标系
        region.center.x + localX * cosine - localY * sine to
            region.center.y + localX * sine + localY * cosine
    }
}

/**
 * 将圆形区域（圆心+半径）均匀采样 32 个顶点拟合成一个等效多边形，以便统一作为多边形发给底盘。
 */
private fun CreateMapControlRegion.circleBoundaryPoints(): List<Pair<Float, Float>> {
    val region = requireNotNull(circle) { "圆形区域缺少 circle 数据" }
    return List(CIRCLE_SEGMENT_COUNT) { index ->
        val radians = 2f * PI.toFloat() * index / CIRCLE_SEGMENT_COUNT
        region.center.x + region.radiusM * cos(radians) to
            region.center.y + region.radiusM * sin(radians)
    }
}

/**
 * 角度归一化函数，将角度限制在 [0, 360) 范围内。
 */
private fun normalizeDegrees(value: Float): Float {
    val normalized = value % 360f
    return if (normalized < 0f) normalized + 360f else normalized
}

// 减速区默认限制行驶速度，单位：米/秒
private const val DEFAULT_SLOWDOWN_SPEED_MPS = 0.3
// 圆形边界采样点数量
private const val CIRCLE_SEGMENT_COUNT = 32
private const val LIVE_MAP_ID = "LIVE_MAP"

/**
 * 将 MQTT 地图快照回复中的 Base64 编码的图像二进制流解码成业务层所需的 [MapImagePayload]。
 */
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

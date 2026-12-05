package com.sinelynx.bricktransporter.core.mqtt.client

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 手动摇杆控制请求。
 *
 * @property remoteX 摇杆横向输入，建议范围 `-1.0..1.0`。
 * @property remoteY 摇杆纵向输入，建议范围 `-1.0..1.0`。
 * @property speedRatio 摇杆从中心到边缘的径向拨动比例，范围 `0.0..1.0`。
 * @property maxSpeedMps 最大直线速度，单位 m/s，范围 `0.0..0.6`。
 */
@Serializable
data class ManualControlData(
    val remoteX: Double,
    val remoteY: Double,
    val speedRatio: Double,
    val maxSpeedMps: Double? = null,
)

/** 设备控制模式；MQTT 协议使用小写字符串。 */
enum class DeviceControlMode(val wireValue: String) {
    AUTOMATIC("automatic"),
    MANUAL("manual"),
}

/** 切换设备控制模式。 */
@Serializable
data class ControlModeData(val mode: String)

/** @property runSpeed 手动控制线速度上限，单位 m/s，范围 `0.0..0.6`。 */
@Serializable
data class SettingsWriteData(val runSpeed: Double)

/** 下发设备当前楼层设置。 */
@Serializable
data class FloorSetCurrentData(
    val projectId: String,
    val mapId: String,
    val floorId: String,
)

/** 临时开启或关闭设备视频推流；设备重启后仍以 `srs_video_enabled` 配置为准。 */
@Serializable
data class VideoStreamControlData(val enabled: Boolean)

/**
 * 使用人工指定的地图坐标和朝向请求雷达重新定位。
 *
 * 该请求体下发到 `deviceCtrl/{device}/radar/relocalization` Topic；雷达端在收到后会使用
 * 给定的初始位姿作为先验，重新在当前地图上完成一次 SLAM/AMCL 风格的全局定位。
 *
 * 典型场景：
 * 1. 用户在 Step 1 实时建图页通过点选地图并填写朝向角，强制让雷达以指定位姿重新定位；
 * 2. 建图过程中机器人被意外推离或轮子打滑，原定位已不可信，由运维手动给出一个新的先验位姿。
 *
 * @property hasInitialPose 是否携带初始位姿。固定为 `true`，与协议保留字段保持一致，避免
 *   嵌入式端在缺省时回退到默认行为。
 * @property x 人工指定的初始 X 坐标，单位米，使用未旋转的原始 map 坐标系。
 * @property y 人工指定的初始 Y 坐标，单位米，使用未旋转的原始 map 坐标系。
 * @property headingDeg 人工指定的初始航向角，单位度，遵循 `/odom` 四元数换算得到的角度约定
 *   （0° 指向 map +X 方向，逆时针为正），与 [DeviceStatusData.headingDeg] 保持一致。
 */
@Serializable
data class MapSessionData(
    val sessionId: String,
    val projectId: String,
    val mapId: String = "",
    val floorId: String = "",
    val armed: Boolean = true,
)

@Serializable
data class RadarRelocalizationData(
    val sessionId: String? = null,
    val hasInitialPose: Boolean,
    val x: Double,
    val y: Double,
    val headingDeg: Double,
)

/**
 * 任务配置请求，描述机器人执行一次搬运任务所需的完整路径上下文。
 *
 * @property taskId 任务唯一标识。
 * @property mapId 任务所属地图标识。
 * @property projectId 一级项目隔离 ID；发送前必须由 MQTT 业务入口填充。
 * @property selectedWorkRegionIds 工作区 ID，列表顺序即执行顺序；可为空。
 * @property regionRepeats 每个工作区的执行遍数，必须与 [selectedWorkRegionIds] 一一对应。
 * @property startPointId 可选起点 ID；点位必须存在、启用并属于 [mapId]。
 * @property endPointId 可选终点 ID；点位必须存在、启用并属于 [mapId]。
 * @property loadingPointId 循环运输任务的装货点 ID。
 * @property unloadingPoints 按执行顺序排列的卸货点及循环次数。
 * @property parkingPoints 跨楼层任务中每张地图对应的泊车点；用于人工换层前后停车和衔接路径。
 * @property runSpeed 可选任务运行速度，单位 m/s。
 */
@Serializable
data class TaskConfigData(
    val taskId: String,
    val mapId: String,
    val selectedWorkRegionIds: List<String> = emptyList(),
    val regionRepeats: List<Int> = emptyList(),
    val startPointId: String? = null,
    val endPointId: String? = null,
    val loadingPointId: String? = null,
    val unloadingPoints: List<UnloadingPointData> = emptyList(),
    val parkingPoints: List<ParkingPointData> = emptyList(),
    val runSpeed: Double? = null,
    val projectId: String = "",
)

/** 循环运输中的卸货点配置。 */
@Serializable
data class UnloadingPointData(
    val pointId: String,
    val repeat: Int,
    val outboundWaypointIds: List<String> = emptyList(),
    val returnWaypointIds: List<String> = emptyList(),
    val outboundStopWaypointIds: List<String> = emptyList(),
    val returnStopWaypointIds: List<String> = emptyList(),
)

/** 跨楼层运输时一张地图上的泊车点、关联电梯点及电梯设备。 */
@Serializable
data class ParkingPointData(
    val mapId: String,
    val pointId: String,
    val elevatorPointId: String,
    val elevatorDeviceCode: String,
    val exitPointId: String = "",
)

/** 设置任务 ID 通知嵌入式。 */
@Serializable
data class TaskSetIdData(val projectId: String, val taskId: String, val token: String)

/** @property projectId 任务所属项目 ID。 */
@Serializable
data class TaskStartData(val taskId: String, val projectId: String)

/** 人工继续等待装卸货或泊车点换层的任务。 */
@Serializable
data class TaskContinueData(val taskId: String, val projectId: String, val taskContinueToken: String)

/**
 * 暂停指定任务请求。
 *
 * @property taskId 要暂停的任务 ID。
 * @property reason 暂停原因，默认表示平台主动暂停。
 */
@Serializable
data class TaskPauseData(val taskId: String, val projectId: String, val reason: String = "platform_pause")

/** 手动确认当前业务状态；仅允许嵌入式文档声明的状态值。 */
@Serializable
data class TaskOperationData(val operationState: String, val projectId: String)

/**
 * 停止指定任务请求。该指令不等价于整机急停。
 *
 * @property taskId 要停止的任务 ID。
 * @property reason 停止原因，默认表示平台主动停止。
 */
@Serializable
data class TaskStopData(val taskId: String, val projectId: String, val reason: String = "platform_stop")

/** 任务执行日志查询请求。 */
@Serializable
data class TaskLogListRequestData(val projectId: String)

/** 任务执行日志单条记录明细。 */
@Serializable
data class TaskExecutionRecordDto(
    val projectId: String = "",
    val taskId: String = "",
    val executionId: String = "",
    val mapId: String = "",
    val finalMapId: String = "",
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val durationMs: Long = 0L,
    val taskState: String = "",
    val finalStatus: String = "",
    val reason: String = "",
    val progressPercent: Double = 0.0,
    val currentPointId: String = "",
    val currentUnloadingPointId: String = "",
)

/** 任务执行日志查询响应。 */
@Serializable
data class TaskLogListReplyData(
    val result: String = "",
    val message: String = "",
    val projectId: String = "",
    val count: Int = 0,
    val records: List<TaskExecutionRecordDto> = emptyList(),
    val timestamp: String = "",
) {
    val isSuccess: Boolean get() = result == "success"
}

/** 全局路径查询请求；设备端按 [maxPoints] 对过长路径等距抽样并保留首尾点。 */
@Serializable
data class GlobalPathRequestData(val maxPoints: Int)

/** 全局路径中的单个采样点。 */
@Serializable
data class GlobalPathPointData(
    val index: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val headingDeg: Double,
)

/** TileCarrier 当前全局路径查询响应。 */
@Serializable
data class GlobalPathReplyData(
    val result: String,
    val message: String,
    val topic: String,
    val available: Boolean,
    val frameId: String,
    val pathStampNs: String,
    val receivedAtNs: String,
    val totalPointCount: Int,
    val returnedPointCount: Int,
    val truncated: Boolean,
    val points: List<GlobalPathPointData>,
    val timestamp: String,
) {
    val isSuccess: Boolean get() = result == "success"
}

/**
 * 路径规划请求。
 *
 * @property taskId 本次规划对应的任务 ID。
 * @property mapId 规划使用的地图 ID。
 * @property selectedWorkRegionIds 参与规划的工作区 ID，顺序即规划顺序。
 * @property regionRepeats 各工作区的重复遍数，与 [selectedWorkRegionIds] 下标对应。
 * @property globalDirection 可选全局规划方向，例如 `x`。
 * @property forceReplan 是否忽略已有结果并强制重新规划。
 */
@Serializable
data class PathPlanData(
    val taskId: String,
    val mapId: String,
    val selectedWorkRegionIds: List<String> = emptyList(),
    val regionRepeats: List<Int> = emptyList(),
    val globalDirection: String? = null,
    val forceReplan: Boolean = false,
    val projectId: String = "",
)

/**
 * 保存机器人当前地图请求。
 *
 * @property token APP 登录 Token，供嵌入式同步清理/关联文件服务器数据。
 * @property projectId 地图所属项目 ID。
 * @property mapId 新地图的唯一标识。
 * @property mapName 展示给用户的地图名称。
 * @property floorId 地图所属楼层 ID，新版协议要求必填。
 * @property floorName 地图所属楼层名称。
 * @property sameNamePolicy 同名地图策略，默认为 "replace"。
 */
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class MapSaveData(
    val sessionId: String? = null,
    val token: String,
    val projectId: String,
    val mapId: String,
    val mapName: String,
    val floorId: String,
    val floorName: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val sameNamePolicy: String = "replace",
)

/** 将设备本地指定地图上传到文件服务器。 */
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class MapUploadData(
    val token: String,
    val projectId: String,
    val mapId: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val sameNamePolicy: String = "replace",
)

/** 按项目访问指定地图的通用请求。 */
@Serializable
data class MapIdData(val mapId: String, val projectId: String)

/**
 * 新建流程取消时删除设备侧基准地图。
 *
 * @property projectId 当前项目 ID。
 * @property mapId 待删除地图 ID。
 * @property token APP 登录 Token，供嵌入式同步清理文件服务器数据。
 */
@Serializable
data class MapDeleteData(val projectId: String, val mapId: String, val token: String)

/**
 * 设备本地地图列表中的单条元数据。
 *
 * @property createdAt Unix 毫秒时间戳字符串。
 * @property thumbnailBytes Base64 解码后的压缩图片字节数。
 */
@Serializable
data class LocalMapMetadataData(
    val mapId: String = "",
    val mapName: String = "",
    val floorId: String = "",
    val floorName: String = "",
    val createdAt: String = "",
    val thumbnailAvailable: Boolean = false,
    val thumbnailWidth: Int = 0,
    val thumbnailHeight: Int = 0,
    val thumbnailEncoding: String = "",
    val thumbnailBytes: Int = 0,
    val thumbnailBase64: String = "",
    val alignmentYawAvailable: Boolean = false,
    val alignmentYawDeg: Double? = null,
)

/** 查询设备本地地图列表的响应。 */
@Serializable
data class LocalMapListReplyData(
    val result: String = "",
    val message: String = "",
    val projectId: String = "",
    val count: Int = 0,
    val maps: List<LocalMapMetadataData> = emptyList(),
    /** Unix 毫秒时间戳字符串。 */
    val timestamp: String = "",
) {
    val isSuccess: Boolean get() = result == "success"
}

/** 只需要项目隔离键的通用请求。 */
@Serializable
data class ProjectIdData(val projectId: String)

/**
 * 无业务字段的请求体，序列化结果为 `{}`。
 *
 * @property unused 仅用于形成可序列化类型，调用方不应赋值。
 */
@Serializable
data class EmptyData(val unused: String? = null)

/**
 * 地图预览请求。
 *
 * @property mapId 要预览的历史地图 ID；为 null 时请求实时地图，响应会返回 `LIVE_MAP`。
 * @property format 图片格式，支持 `jpg` 或 `png`。
 * @property maxEdge 输出图片最长边像素，用于限制 Base64 消息大小。
 * @property includeOverlay 是否在底图上叠加地图覆盖层。
 */
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class PreviewRequestData(
    val sessionId: String? = null,
    val mapId: String? = null,
    val format: String = "jpg",
    val maxEdge: Int = 640,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val includeOverlay: Boolean = true,
    val projectId: String = "",
)

/**
 * 路径预览或任务结果图请求。
 *
 * @property taskId 对应任务 ID。
 * @property mapId 对应地图 ID。
 * @property format 图片格式，支持 `jpg` 或 `png`。
 * @property maxEdge 输出图片最长边像素。
 * @property includeOverlay 是否包含路径、工作区等覆盖层。
 */
@Serializable
data class TaskPreviewRequestData(
    val taskId: String,
    val mapId: String,
    val format: String = "jpg",
    val maxEdge: Int = 640,
    val includeOverlay: Boolean = true,
    val projectId: String = "",
)

/** 文件接口通用鉴权请求。 */
@Serializable
data class FileTokenData(val token: String)

/** 当前项目文件接口通用请求。 */
@Serializable
data class ProjectFileData(val projectId: String, val token: String)

/** 从文件服务器下载指定地图，并按需同步 `project_index.json`。 */
@Serializable
data class MapDownloadSelectedData(
    val token: String,
    val projectId: String,
    val mapIds: List<String>,
    val includeProjectIndex: Boolean,
)

/** @property projectId 数字建造平台项目 ID；为空时平台请求参数为 `null`。 */
@Serializable
data class FileTreeData(val projectId: String? = null, val token: String)

/**
 * 上传机器人本地文件请求。
 *
 * @property filePath 相对于嵌入式端允许上传根目录的文件路径。
 * @property regionId 文件在数字建造平台中关联的区域 ID。
 */
@Serializable
data class FileUploadData(
    val filePath: String,
    val regionId: String,
    val projectId: String? = null,
    val sameNamePolicy: String? = null,
    val token: String,
)

/** @property fileId 数字建造平台 `FileMain.Id`，删除操作为软删除。 */
@Serializable
data class FileDeleteData(val fileId: String, val token: String)

/** 新版文件夹创建请求；根目录的 [parentId] 可以为空。 */
@Serializable
data class FileFolderCreateData(
    val projectId: String,
    val parentId: String? = null,
    val name: String,
    val code: String,
    val orderNum: Int = 0,
    val token: String,
)

/** 分页查询指定平台文件夹中的文件。 */
@Serializable
data class FileFolderListData(
    val projectId: String,
    val regionId: String,
    val pageIndex: Int = 1,
    val pageSize: Int = 20,
    val fileFullName: String? = null,
    val token: String,
)

/** 在线读取文件内容或缩略图。 */
@Serializable
data class FileContentData(val code: String, val isThumbnail: Boolean = false, val token: String)

/**
 * PLC 整数控制请求。
 *
 * @property command 声光报警时允许 `0..65535`；照明控制时允许 `0..2`；旧油缸控制时
 * `1` 为伸出、`2` 为缩回。
 */
@Serializable
data class ChassisCommandData(val command: Int)

/** 新版手动油缸控制请求；command 为 `up`、`down` 或 `stop`。 */
@Serializable
data class CylinderControlData(val command: String)

/** @property position 制动推杆目标位置，由嵌入式端按配置比例转换为 PLC 寄存器值。 */
@Serializable
data class ChassisBrakeData(val position: Double)

/** 软件急停开关；解除后不会自动恢复已停止任务。 */
@Serializable
data class EmergencyStopData(val active: Boolean)

/** @property maxSpeed 发布给导航模块的最大速度，单位 m/s。 */
@Serializable
data class NavigationMaxSpeedData(val maxSpeed: Double)

/**
 * 机器人任务点位。坐标和航向均使用未经 App 旋转的原始 map 坐标系。
 *
 * @property pointId 点位全局唯一 ID；重复提交相同 ID 表示更新。
 * @property projectId 点位所属项目 ID，是点位唯一性的一级隔离键。
 * @property name 点位展示名称。
 * @property type 点位类型：`loading`、`unloading`、`elevator` 或 `parking`。
 * @property mapId 点位所属地图 ID。
 * @property x map 坐标系 X 坐标。
 * @property y map 坐标系 Y 坐标。
 * @property headingDeg 原始 map 航向角，单位度。
 * @property enabled 点位是否可被任务引用。
 */
@Serializable
data class TaskPointData(
    val pointId: String,
    val name: String,
    val type: String,
    val mapId: String,
    val x: Double,
    val y: Double,
    val headingDeg: Double,
    val enabled: Boolean = true,
    val projectId: String = "",
)

/**
 * 点位列表筛选条件，两个字段都为空时查询全部点位。
 *
 * @property mapId 可选地图 ID。
 * @property type 可选点位类型。
 */
@Serializable
data class PointListData(val projectId: String, val mapId: String? = null, val type: String? = null)

/** @property pointId 要查询或删除的点位 ID。 */
@Serializable
data class PointIdData(val pointId: String, val projectId: String)

/** 原始 map 坐标系中的二维或三维点。 */
@Serializable
data class MapCoordinateData(val x: Double, val y: Double, val z: Double = 0.0)

/**
 * 一张地图的封闭可通行路网。
 *
 * [points] 按多边形边界顺序排列，调用方无需重复首点；嵌入式端会把最后一个点自动连接回
 * 第一个点形成闭合区域。实时建图阶段 [RoadNetworkData.mapId] 使用 `LIVE_MAP`；保存地图成功后
 * 嵌入式端会将临时路网迁移到正式地图，并删除 `LIVE_MAP` 路网。
 */
@Serializable
data class RoadNetworkData(
    val projectId: String,
    val mapId: String,
    val points: List<MapCoordinateData>,
)

/** 按项目和地图查询或删除路网。 */
@Serializable
data class RoadNetworkIdData(val projectId: String, val mapId: String)

/**
 * 六类地图区域的统一请求模型。
 *
 * 字段要求：
 * - [projectId]：必填且非空，由 MQTT 项目上下文填写。
 * - [regionId]：必填且非空，与 [projectId] 共同构成区域唯一键；相同 ID 再次提交表示完整更新。
 * - [mapId]：字段必须提供。新建地图阶段允许传空字符串，修改已有地图时必须传目标地图 ID。
 * - [type]：必填，允许 `work`、`obstacle`、`erase`、`crop`、`slowdown` 或 `oneWay`。
 * - [points]：必填，包含 3～1000 个未经旋转的原始 map 坐标点，单位为米。
 * - [direction]：工作区可选，仅允许 `x` 或 `y`，设备默认使用 `x`。
 * - [startX]、[startY]、[startHeadingDeg]、[endX]、[endY]、[endHeadingDeg]：工作区可选的
 *   起终点及航向，坐标单位为米、角度单位为度。
 * - [speedLimit]：减速区必填，单位 m/s，取值范围为 `(0, 5]`。
 * - [headingDeg]：单向通行区必填，表示相对地图 X 正轴逆时针方向的角度，单位为度。
 * - [enabled]：可选，默认启用。
 * - [order]：可选，表示显示或规则优先级，默认值为 0。
 *
 * 障碍区、擦除区和裁剪区只需要通用字段，不需要填写速度、方向或工作区起终点字段。
 */
@Serializable
data class RegionData(
    val projectId: String,
    val regionId: String,
    val name: String? = null,
    val mapId: String,
    val type: String,
    val points: List<MapCoordinateData>,
    val direction: String? = null,
    val startX: Double? = null,
    val startY: Double? = null,
    val startHeadingDeg: Double? = null,
    val endX: Double? = null,
    val endY: Double? = null,
    val endHeadingDeg: Double? = null,
    val speedLimit: Double? = null,
    val headingDeg: Double? = null,
    val enabled: Boolean = true,
    val order: Int = 0,
)

/** 按项目查询或删除单个区域。 */
@Serializable
data class RegionIdData(val projectId: String, val regionId: String)

/** 区域列表筛选条件；地图和类型都可省略。 */
@Serializable
data class RegionListData(val projectId: String, val mapId: String? = null, val type: String? = null)

/** 完整项目上传请求。 */
@Serializable
data class ProjectUploadData(
    val projectId: String,
    val sameNamePolicy: String = "replace",
    val token: String,
)

/**
 * 设备在线或离线事件。
 *
 * @property message 状态原因或说明。
 * @property timestamp 嵌入式端上报的毫秒时间戳字符串。
 */
@Serializable
data class DeviceStateData(val message: String, val timestamp: String)

/**
 * 综合状态上报外层结构。
 *
 * @property reported 机器人实时状态字段。
 * @property timestamp 嵌入式端上报的毫秒时间戳字符串。
 */
@Serializable
data class DeviceStatusPayload(
    val reported: DeviceStatusData,
    val timestamp: String,
)

/**
 * 机器人综合状态。
 *
 * @property hasPose 是否已有有效位姿；为 false 时坐标字段不可视为真实位姿。
 * @property x 当前 map 坐标系 X 坐标。
 * @property y 当前 map 坐标系 Y 坐标。
 * @property headingDeg 由 `/odom` 四元数直接换算的原始航向角，单位度。
 * @property radarSystemStatusAvailable 是否已收到雷达系统状态。
 * @property radarSystemStatus 雷达系统状态原文。
 * @property radarLocalizationReady 雷达地图优化或重定位是否成功。
 * @property radarLocalizationMessage 雷达定位状态说明。
 * @property currentMapAlignmentYawAvailable 当前地图对齐角是否可用。
 * @property currentMapAlignmentYawDeg 当前地图对齐角，单位度。
 * @property currentAlignmentYawAvailable 当前实时对齐角是否可用。
 * @property currentAlignmentYawDeg 当前实时对齐角，单位度。
 * @property chassisConnected PLC/底盘是否在线。
 * @property vehicleState 面向页面的车辆状态英文编码。
 * @property emergencyStopActive 软件急停是否处于锁存状态。
 * @property navigationMaxSpeedMps 当前导航最大速度，单位 m/s。
 * @property lightEnabled 照明是否开启。
 * @property lightingStatus 实际照明状态，嵌入式来源 D846：0 关闭、1 近光灯、2 远光灯。
 * @property chassisStatusAvailable 是否已读取到完整底盘状态；为 false 时测量零值仅为占位。
 * @property batteryAvailable 电量寄存器是否已配置且数据可用。
 * @property batteryLevel 缩放后的底盘电量，仅在 [batteryAvailable] 为 true 时有效。
 * @property leftWheelSpeedMps 左轮速度，单位 m/s，嵌入式来源 D834。
 * @property rightWheelSpeedMps 右轮速度，单位 m/s，嵌入式来源 D836。
 * @property brakeActuatorPosition 制动推杆实际位置；当前 IO 表未定义，默认 0。
 * @property chassisSystemStatus 底盘系统状态，嵌入式来源 D831：1 正常、2 故障。
 * @property chassisRunStatus 背砖车运行状态，嵌入式来源 D832：1 行驶中、2 驻车。
 * @property chassisOperationMode 背砖车操作模式，嵌入式来源 D833：1 遥控模式、2 远程模式。
 * @property actualSteeringAngleDeg 前轮实际转向角，单位 rad，嵌入式来源 D838。
 * @property cylinderPosition 油缸伸缩长度，嵌入式来源 D840。
 * @property mapVersion 当前地图或覆盖层版本。
 * @property taskId 当前或最近一次规划任务 ID。
 * @property mapId 当前或最近一次规划地图 ID。
 * @property taskState 对外任务状态，例如 `loading`、`transporting`、`completed` 或 `error`。
 * @property taskProgressPercent 按已通过路径点计算的任务进度百分比。
 */
@Serializable
data class DeviceStatusData(
    val localizationProjectId: String = "",
    val localizationMapId: String = "",
    val localizationSessionId: String = "",
    val localizationAttemptId: String = "",
    val currentFloorName: String = "",
    val mappingProjectId: String = "",
    val mappingMapId: String = "",
    val mappingFloorId: String = "",
    val mappingSessionId: String = "",
    val simulatedElevatorDeviceCode: String = "",
    val hasPose: Boolean = false,
    @SerialName("odomX") val odomX: Double = 0.0,
    @SerialName("odomY") val odomY: Double = 0.0,
    @SerialName("x") val rawX: Double = 0.0,
    @SerialName("y") val rawY: Double = 0.0,
    val headingDeg: Double = 0.0,
    val radarSystemStatusAvailable: Boolean = false,
    val radarSystemStatus: String = "",
    val radarLocalizationReady: Boolean = false,
    val radarLocalizationMessage: String = "",
    val currentMapAlignmentYawAvailable: Boolean = false,
    val currentMapAlignmentYawDeg: Double = 0.0,
    val currentAlignmentYawAvailable: Boolean = false,
    val currentAlignmentYawDeg: Double = 0.0,
    val chassisConnected: Boolean = false,
    val vehicleState: String = "offline",
    val emergencyStopActive: Boolean = false,
    val navigationMaxSpeedMps: Double = 0.0,
    val lightEnabled: Boolean = false,
    val lightingStatus: Int? = null,
    val controlMode: String? = null,
    val controlModeValue: Int? = null,
    val chassisStatusAvailable: Boolean = false,
    val batteryAvailable: Boolean = false,
    val batteryLevel: Double = 0.0,
    val leftWheelSpeedMps: Double = 0.0,
    val rightWheelSpeedMps: Double = 0.0,
    val brakeActuatorPosition: Double = 0.0,
    val chassisSystemStatus: Int = 0,
    val chassisRunStatus: Int = 0,
    val chassisOperationMode: Int = 0,
    val actualSteeringAngleDeg: Double = 0.0,
    val cylinderPosition: Int = 0,
    val deviceEmergencyFault: Boolean = false,
    val remoteEmergencyFault: Boolean = false,
    val steeringWheelFault: Boolean = false,
    val leftWheelFault: Boolean = false,
    val rightWheelFault: Boolean = false,
    val cylinderSensorFault: Boolean = false,
    val collisionSensorTriggered: Boolean = false,
    val leftFrontObstacleTriggered: Boolean = false,
    val leftRearObstacleTriggered: Boolean = false,
    val rightFrontObstacleTriggered: Boolean = false,
    val rightRearObstacleTriggered: Boolean = false,
    val mapVersion: Int = 0,
    val mapHistoryDiskLow: Boolean = false,
    val taskId: String = "",
    val taskProjectId: String? = null,
    val mapId: String = "",
    val taskState: String = "idle",
    val taskContinueToken: String = "",
    val currentPathPointIndex: Int = 0,
    val totalPathPoints: Int = 0,
    val taskProgressPercent: Double = 0.0,
    val taskStartedAt: String = "0",
    val taskFinishedAt: String = "0",
    val taskReason: String = "",
    val currentPointId: String = "",
    val routePointId: String = "",
    val routePointType: String = "",
    val elevatorWorkflowState: String = "",
    val currentUnloadingPointId: String = "",
    val currentFloorId: String = "",
    val targetFloorId: String = "",
    val unloadingIndex: Int = 0,
    val unloadingCompletedCount: Int = 0,
    val unloadingTargetCount: Int = 0,
    val baseHeadingDeg: Double? = null,
) {
    val x: Double get() = if (odomX != 0.0) odomX else rawX
    val y: Double get() = if (odomY != 0.0) odomY else rawY
}

/**
 * 解析设备控制模式。字符串字段优先，缺失或非法时回退到数值字段；旧设备默认手动模式。
 */
fun DeviceStatusData.resolvedControlMode(): DeviceControlMode = when (controlMode?.lowercase()) {
    DeviceControlMode.MANUAL.wireValue -> DeviceControlMode.MANUAL
    DeviceControlMode.AUTOMATIC.wireValue -> DeviceControlMode.AUTOMATIC
    else -> when (controlModeValue) {
        0 -> DeviceControlMode.AUTOMATIC
        1 -> DeviceControlMode.MANUAL
        else -> DeviceControlMode.MANUAL
    }
}

/** 使用车体的地图坐标系航向。旧版调度只有 headingDeg 时兼容该字段。 */
fun DeviceStatusData.toDevicePosePayload() = DevicePosePayload(
    x = x.toFloat(),
    y = y.toFloat(),
    headingDeg = (baseHeadingDeg?.takeIf(Double::isFinite) ?: headingDeg).toFloat(),
    alignmentYawDeg = currentAlignmentYawDeg.toFloat(),
)

/** 地图预览原点在世界坐标系中的位姿。 */
@Serializable
data class MapPreviewOriginData(
    val x: Double,
    val y: Double,
    val headingDeg: Double,
)

@Serializable
data class MapPreviewRobotPose(
    val available: Boolean = false,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val headingDeg: Double = 0.0,
    val baseHeadingDeg: Double? = null,
)

/**
 * 所有 `deviceCtrl/.../reply` 消息的统一解析模型。
 *
 * 不同指令只会填充与自身相关的可选字段，调用方应先根据回复 Topic 判断业务类型。
 *
 * @property result `success` 或 `failed`。
 * @property message 嵌入式端返回的结果说明。
 * @property timestamp 嵌入式端响应的毫秒时间戳字符串。
 * @property projectId 回复所属的数字建造平台项目 ID。
 * @property taskId 路径、预览或任务结果对应的任务 ID。
 * @property mapId 路径、预览或任务结果对应的地图 ID。
 * @property pathPointCount 规划成功后生成的路径点数量。
 * @property frameId 地图使用的坐标系名称。
 * @property sourceWidth 原始地图栅格的像素宽度。
 * @property sourceHeight 原始地图栅格的像素高度。
 * @property width 返回预览图片的像素宽度。
 * @property height 返回预览图片的像素高度。
 * @property resolution 原始地图每个像素代表的实际距离，单位为米。
 * @property origin 原始地图在世界坐标系中的原点位姿。
 * @property previewScaleX 预览图片相对原始地图的横向缩放比例。
 * @property previewScaleY 预览图片相对原始地图的纵向缩放比例。
 * @property format 返回图片格式。
 * @property imageBytes Base64 编码前的原始图片字节数。
 * @property imageEncoding 图片编码方式，当前为 `base64`。
 * @property imageBase64 图片文件字节的 Base64 文本；未就绪时为空。
 * @property allCompleted 任务路径是否已全部执行完成。
 * @property chassisConnected 回复产生时 PLC/底盘是否在线。
 * @property enabled 视频推流开关的实际状态。
 * @property online 视频推流服务当前是否在线。
 * @property playUrl 视频推流服务返回的播放地址。
 * @property httpStatus 文件管理 HTTP 请求返回的状态码。
 * @property fileId 文件上传成功后返回的平台文件 ID。
 * @property affectedCount 文件替换或删除操作实际影响的记录数。
 * @property count 列表查询返回的记录总数。
 * @property contentType 在线文件内容的 MIME 类型。
 * @property contentBase64 在线文件或缩略图的 Base64 内容。
 * @property platformResponse 数字建造平台的完整原始响应。
 * @property point 单点查询结果。
 * @property points 点位列表查询结果。
 */
@Serializable
data class CommandReplyData(
    val sessionId: String? = null,
    val requestId: String? = null,
    val result: String,
    val message: String,
    /**
     * 嵌入式端响应的毫秒时间戳字符串。
     *
     * 允许为空以兼容部分老版本嵌入式设备不返回该字段的场景；缺省时统一序列化为 `""`，
     * 避免反序列化阶段出现 `MissingFieldException`。
     */
    val timestamp: String = "",
    val floorId: String? = null,
    val localizationReady: Boolean? = null,
    val projectId: String? = null,
    val taskId: String? = null,
    val mapId: String? = null,
    val pathPointCount: Int? = null,
    val frameId: String? = null,
    val sourceWidth: Int? = null,
    val sourceHeight: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val resolution: Double? = null,
    val origin: MapPreviewOriginData? = null,
    val previewScaleX: Double? = null,
    val previewScaleY: Double? = null,
    val format: String? = null,
    val imageBytes: Int? = null,
    val imageEncoding: String? = null,
    val imageBase64: String? = null,
    val allCompleted: Boolean? = null,
    val chassisConnected: Boolean? = null,
    val enabled: Boolean? = null,
    /** 电梯释放回复中，设备是否实际完成释放。 */
    val released: Boolean? = null,
    val elevatorControl: ElevatorPanelStatus? = null,
    val online: Boolean? = null,
    val playUrl: String? = null,
    val httpStatus: Int? = null,
    val fileId: String? = null,
    val affectedCount: Int? = null,
    val count: Int? = null,
    val contentType: String? = null,
    val contentBytes: Int? = null,
    val contentEncoding: String? = null,
    val contentBase64: String? = null,
    val platformResponse: JsonElement? = null,
    val point: TaskPointData? = null,
    val points: List<TaskPointData>? = null,
    val supportsWaypointStops: Boolean? = null,
    val region: JsonElement? = null,
    val regions: JsonElement? = null,
    val roadNetwork: JsonElement? = null,
    /** 路网设置或查询结果是否为自动闭合多边形。 */
    val closed: Boolean? = null,
    val version: Int? = null,
    val pointCount: Int? = null,
    val mapVersion: Int? = null,
    val robotPose: MapPreviewRobotPose? = null,
) {
    /** 该回复是否表示业务执行成功。 */
    val isSuccess: Boolean get() = result == "success"
}

@Serializable
data class ElevatorPanelStatus(
    val deviceCode: String,
    val manual: Boolean,
    val taskControlsElevator: Boolean,
    val currentFloor: Int,
    val targetFloor: Int,
    val moving: Boolean,
    val doorOpen: Boolean,
    val doorClosed: Boolean,
    val occupied: Boolean,
    val fault: Boolean,
)

enum class ElevatorPanelAction(val wireValue: String) {
    STATUS("status"),
    MANUAL("manual"),
    AUTOMATIC("automatic"),
    CALL("call"),
    OPEN("open"),
    CLOSE("close"),
}

@Serializable
internal data class ElevatorPanelRequest(
    val action: String,
    val floor: Int? = null,
)


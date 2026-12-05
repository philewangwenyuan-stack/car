package com.sinelynx.bricktransporter.feature.map.create.model

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import java.time.LocalTime
import java.util.UUID

/**
 * 道路录制状态枚举
 */
enum class RoadRecordingStatus(val label: String) {
    /** 未开始录制 */
    NOT_RECORDED("未录制"),
    /** 录制正在进行中 */
    RECORDING("录制中"),
    /** 录制已暂停 */
    PAUSED("已暂停")
}

/**
 * 建图过程中定义的位置点位类型枚举
 *
 * @property label 点位的人类可读标签名称
 * @property namePrefix 点位自动生成命名时的字母前缀
 * @property mqttType 发送至底盘/MQTT时的强类型契约字符
 */
enum class CreateMapPointType(val label: String, val namePrefix: String, val mqttType: String) {
    /** 装货/装载点 */
    BRICK_PICKUP("装货点", "A", "loading"),
    /** 卸货/卸载点 */
    BRICK_DROPOFF("卸货点", "B", "unloading"),
    /** 电梯出入口点 */
    ELEVATOR("梯内停车点", "D", "elevator"),
    /** 泊车/待机点 */
    PARKING("梯前泊车点", "C", "parking"),
    ELEVATOR_EXIT("出梯点", "E", "elevator_exit"),
    WAYPOINT("途经点", "W", "waypoint")
}

internal fun CreateMapPointType.createPointId(): String =
    "${mqttType}_point_${LocalTime.now().toSecondOfDay()}"

/**
 * 地图世界坐标点模型（单位：米）
 * 代表机器人在底盘物理世界坐标系下的二维坐标
 */
data class MapWorldPoint(val x: Float, val y: Float)

/**
 * 建图时可创建的控制区域类型枚举
 */
enum class CreateMapRegionType(val label: String) {
    /** 禁区，机器人不允许驶入 */
    FORBIDDEN("禁区"),
    /** 减速区，机器人驶入后需降速 */
    SLOW("减速区"),
    /** 单向道，只允许机器人往特定方向单向行驶 */
    ONE_WAY("单向道")
}

/**
 * 区域的几何形状枚举
 */
enum class CreateMapRegionShape {
    /** 矩形区域 */
    RECTANGLE,
    /** 圆形区域 */
    CIRCLE,
    /** 多边形区域 */
    POLYGON
}

/**
 * 矩形控制区域的几何参数定义（世界坐标系，单位：米）
 *
 * @property center 矩形中心点坐标
 * @property widthM 矩形宽度（米）
 * @property heightM 矩形高度（米）
 * @property rotationDeg 旋转角度（角度制值，如 0-360）
 */
data class CreateMapRectangleRegion(
    val center: MapWorldPoint,
    val widthM: Float,
    val heightM: Float,
    val rotationDeg: Float = 0f
)

/**
 * 圆形控制区域的几何参数定义（世界坐标系，单位：米）
 *
 * @property center 圆心坐标
 * @property radiusM 半径（米）
 */
data class CreateMapCircleRegion(
    val center: MapWorldPoint,
    val radiusM: Float
)

/**
 * 统一地图提交区域的密封接口。
 *
 * 所有在建图过程中需要提交固化到设备的区域结构都需要实现此接口，以便于统一管理。
 */
sealed interface CreateMapRegion {
    /**
     * 区域在所属项目内的唯一 ID。
     *
     * 设备以 `projectId + regionId` 识别区域；相同 ID 再次提交表示完整更新。该值必须在区域创建时
     * 生成，并在复制、撤销、页面传递和失败重试期间保持不变，不能在每次请求前重新生成。
     */
    val regionId: String
}

/**
 * Step3 绘制的路网边界，顶点使用地图世界坐标（米）。
 * 机器人只能在此多边形路网范围内移动。
 */
data class CreateMapRoadRegion(
    val points: List<MapWorldPoint>,
    override val regionId: String = UUID.randomUUID().toString()
) : CreateMapRegion

/**
 * Step3 固化后的控制区域模型（如禁区、减速区或单向通道），全部使用地图世界坐标（米）。
 *
 * @property id 本地临时自增 ID，便于在编辑列表里跟踪
 * @property type 控制区域类型（禁区/减速区/单向道）
 * @property shape 形状类型（矩形/圆形）
 * @property rectangle 若是矩形，对应的几何数据；否则为 null
 * @property circle 若是圆形，对应的几何数据；否则为 null
 * @property oneWayForward 若是单向道，是否为前进方向
 */
data class CreateMapControlRegion(
    val id: Long,
    val type: CreateMapRegionType,
    val shape: CreateMapRegionShape,
    val rectangle: CreateMapRectangleRegion? = null,
    val circle: CreateMapCircleRegion? = null,
    val oneWayForward: Boolean = true,
    override val regionId: String = createRegionId(type.regionIdPrefix)
) : CreateMapRegion

private val CreateMapRegionType.regionIdPrefix: String
    get() = when (this) {
        CreateMapRegionType.FORBIDDEN -> "obstacle"
        CreateMapRegionType.SLOW -> "slowdown"
        CreateMapRegionType.ONE_WAY -> "one_way"
    }

internal fun createRegionId(prefix: String): String =
    "${prefix}_region_${LocalTime.now().toSecondOfDay()}"

/**
 * Step2 在世界坐标中记录的擦除笔迹（已废弃或备用，用于自由笔迹擦除模式）
 *
 * @property points 擦除路径的点集
 * @property radiusM 笔迹半径（米）
 */
data class CreateMapEraseStroke(
    val points: List<MapWorldPoint>,
    val radiusM: Float
)

/**
 * Step2 确认的地图矩形清除区域，顶点使用地图世界坐标（米）。
 * 提交给底盘后，会将该区域内的障碍物图层强行清空。
 */
data class CreateMapClearRegion(
    val id: Long,
    val points: List<MapWorldPoint>,
    override val regionId: String = UUID.randomUUID().toString()
) : CreateMapRegion

/**
 * 地图的地理元数据，用于世界物理坐标与图像栅格像素坐标的换算关系。
 *
 * @property mapWidth 图像宽度像素值
 * @property mapHeight 图像高度像素值
 * @property resolution 分辨率（每个像素代表的实际距离，米/像素）
 * @property originX 原点在世界坐标系下的 X 坐标（米）
 * @property originY 原点在世界坐标系下的 Y 坐标（米）
 * @property headingDeg 地理偏航角/旋转角偏移（角度）
 */
data class CreateMapGeo(
    val mapWidth: Int,
    val mapHeight: Int,
    val resolution: Float,
    val originX: Double,
    val originY: Double,
    val headingDeg: Float
)

/**
 * 实时的扫描地图栅格数据载体。
 *
 * @property bytes 可由 Android 直接解码的 PNG/JPG 编辑图字节。
 * @property width 编辑 Bitmap 宽度，最长边不超过 2048px。
 * @property height 编辑 Bitmap 高度，最长边不超过 2048px。
 * @property geo 包含该地图的尺度与坐标系换算参数
 * @property rawGridWidth 原始 PGM 栅格宽度，所有业务坐标以此为准。
 * @property rawGridHeight 原始 PGM 栅格高度，所有业务坐标以此为准。
 * @property editScaleX 编辑 Bitmap 相对原始栅格的横向比例。
 * @property editScaleY 编辑 Bitmap 相对原始栅格的纵向比例。
 * @property pgmLocalPath 工作区 PGM 文件绝对路径；Step 1 实时预览时为空。
 * @property yamlLocalPath 工作区 YAML 文件绝对路径；Step 1 实时预览时为空。
 */
data class CreateMapRaster(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val geo: CreateMapGeo,
    val rawGridWidth: Int = geo.mapWidth,
    val rawGridHeight: Int = geo.mapHeight,
    val editScaleX: Float = width.toFloat() / rawGridWidth.coerceAtLeast(1),
    val editScaleY: Float = height.toFloat() / rawGridHeight.coerceAtLeast(1),
    val pgmLocalPath: String? = null,
    val yamlLocalPath: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CreateMapRaster) return false
        return bytes.contentEquals(other.bytes) &&
            width == other.width &&
            height == other.height &&
            geo == other.geo &&
            rawGridWidth == other.rawGridWidth &&
            rawGridHeight == other.rawGridHeight &&
            editScaleX == other.editScaleX &&
            editScaleY == other.editScaleY &&
            pgmLocalPath == other.pgmLocalPath &&
            yamlLocalPath == other.yamlLocalPath
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + geo.hashCode()
        result = 31 * result + rawGridWidth
        result = 31 * result + rawGridHeight
        result = 31 * result + editScaleX.hashCode()
        result = 31 * result + editScaleY.hashCode()
        result = 31 * result + (pgmLocalPath?.hashCode() ?: 0)
        result = 31 * result + (yamlLocalPath?.hashCode() ?: 0)
        return result
    }
}

/**
 * 建图时录制并标记的物理位置点模型。
 *
 * @property id 点位唯一标识，格式为“类型前缀_point_当天已过秒数”
 * @property sequence 该类型点位的自增序号（如装货点 A1, A2）
 * @property type 点位功能类型
 * @property pose 包含点位物理世界位置 (x, y) 和朝向角 (headingDeg) 的位姿载体
 */
data class CreateMapRecordedPoint(
    val id: String,
    val sequence: Int,
    val type: CreateMapPointType,
    val pose: DevicePosePayload,
    val elevatorDeviceCode: String = "",
    val elevatorPointId: String = "",
    val persistedName: String? = null,
    val enabled: Boolean = true,
    val isPersisted: Boolean = false,
) {
    /** 获取类似 A1, B2 的短代号 */
    val name: String get() = persistedName?.takeIf(String::isNotBlank) ?: "${type.namePrefix}$sequence"
    /** 获取在界面上显示的完整描述名称 */
    val displayName: String get() = if (persistedName.isNullOrBlank()) "$name ${type.label}" else name
}

/**
 * 整个建图流程在进程内的草稿快照。
 * 在每一步进入下一步时都会更新并保存在会话缓存中。
 *
 * @property raster 栅格地图实体数据
 * @property roadCenterLine 已记录的行驶路径轨迹世界坐标中心线点集
 * @property roadPolygon 已闭合的路网边界多边形世界坐标点集
 * @property recordedPoints 已在地图上定标生成的控制/任务目标点位列表
 * @property roadWidthM 路网总宽度（单位：米）
 * @property roadEraseStrokes Step2 手动擦除笔划的历史记录
 * @property mapClearRegions Step2 最终确认提交的矩形障碍物清除区域列表
 * @property controlRegions Step3 最终设置的控制区域（禁区/减速/单向）列表
 * @property roadRegionId 路网在设备上的唯一关联 ID
 */
data class CreateMapDraft(
    val raster: CreateMapRaster,
    val roadCenterLine: List<MapWorldPoint>,
    val roadPolygon: List<MapWorldPoint>,
    val recordedPoints: List<CreateMapRecordedPoint>,
    val roadWidthM: Float = DEFAULT_ROAD_WIDTH_M,
    val roadEraseStrokes: List<CreateMapEraseStroke> = emptyList(),
    val mapClearRegions: List<CreateMapClearRegion> = emptyList(),
    val controlRegions: List<CreateMapControlRegion> = emptyList(),
    val roadRegionId: String = UUID.randomUUID().toString()
)

/** 默认的路网总宽度（米）。生成边界时向中心线左右各扩展一半。 */
const val DEFAULT_ROAD_WIDTH_M = 1f

/**
 * Step1 页面中可能弹出的确认对话框类型
 */
sealed interface CreateMapStep1Dialog {
    /** 确认取消建图并丢弃所有数据的弹窗 */
    data object ConfirmCancel : CreateMapStep1Dialog
    data object ConfirmRestart : CreateMapStep1Dialog
    /** 确认下发车辆紧急刹车指令的强提示弹窗 */
    data object ConfirmEmergencyStop : CreateMapStep1Dialog
}

/** Step1 页面可下发的雷达控制指令。 */
enum class CreateMapRadarCommand(val displayName: String) {
    CLEAR_MAP("清除雷达地图"),
    SYNC_MAP("同步雷达地图"),
    ENTER_LOCALIZATION("进入定位模式"),
    ENTER_MAPPING("进入建图模式"),
}

/**
 * Step1（实时扫描建图）页面用到的状态数据类
 *
 * @property raster 实时扫描更新的地图栅格数据
 * @property robotPose 机器人当前的世界坐标系物理位姿
 * @property pendingDialog 当前需要挂起展示的对话框类型，为 null 时不展示
 * @property userMessage 显示给用户的临时 Snackbar 提示文本
 * @property isConnected 机器人底盘与 MQTT 通信连接是否畅通
 * @property isJoystickControlAllowed 当前设备是否允许手动遥控
 */
data class CreateMapStep1UiState(
    val raster: CreateMapRaster? = null,
    val robotPose: DevicePosePayload? = null,
    val pendingDialog: CreateMapStep1Dialog? = null,
    val userMessage: String? = null,
    val isConnected: Boolean = false,
    val isJoystickControlAllowed: Boolean = false,
    val hasControlStatus: Boolean = false,
    val isSaving: Boolean = false,
    val isCancelling: Boolean = false,
    val isAutomaticControl: Boolean = false,
    val isDeviceEmergencyStopped: Boolean = false,
    val isSwitchingToManual: Boolean = false,
    val mappingActive: Boolean = false,
    val mappingSessionId: String? = null,
    val radarCommandInFlight: CreateMapRadarCommand? = null,
    /**
     * 是否进入人工重定位编辑态。进入该状态时画布上会自动隐藏摇杆、显示重定位侧栏。
     */
    val isRelocalizationEditing: Boolean = false,
    /**
     * 当前人工选定的重定位世界坐标（米），由用户在地图上点选或手输 X/Y 确认。
     */
    val relocalizationPosition: MapWorldPoint? = null,
    /**
     * 当前人工选定的重定位航向角，单位度，约定范围 `-180f..180f`，超过会被裁剪。
     */
    val relocalizationHeadingDeg: Float = 0f,
    /**
     * 是否处于「等待地图点选下一次点击作为重定位位置」的中间态；
     * 为 true 时画布会拦截点击事件，并把世界坐标回写到 [relocalizationPosition]。
     */
    val isWaitingForRelocalizationPoint: Boolean = false,
    /**
     * 重定位 MQTT 请求是否正在等待设备回复；期间禁用保存/取消/编辑操作，
     * 避免用户修改与正在下发的请求语义不一致。
     */
    val isRelocalizationSubmitting: Boolean = false,
) {
    val isBusy: Boolean
        get() = isSaving || isCancelling || isSwitchingToManual || radarCommandInFlight != null

    /**
     * 「保存重定位」按钮可用的全部前置条件：
     * 1. 已进入编辑态（[isRelocalizationEditing]）；
     * 2. 当前没有正在下发的 MQTT 请求（避免重复发送）；
     * 3. 航向角必须是有限数（过滤 NaN/Infinity），并且落在 `-180°..180°` 合法范围内；
     * 4. 重定位点位必须落在当前 [raster] 的有效栅格范围内，避免嵌入式端报「初始位姿越界」。
     *
     * 任何一项不满足都返回 `false`，UI 会据此禁用「保存」按钮并阻止 ViewModel 发送请求。
     */
    val canSaveRelocalization: Boolean
        get() = isRelocalizationEditing &&
            !isRelocalizationSubmitting &&
            relocalizationHeadingDeg.isFinite() &&
            relocalizationHeadingDeg in -180f..180f &&
            relocalizationPosition?.let { point -> raster?.containsWorldPoint(point) == true } == true
}

/**
 * 判断世界坐标是否落在当前实时栅格的有效图片范围内。
 *
 * 实现流程：
 * 1. 校验坐标本身是有限数，避免 NaN/Infinity 通过比较运算得到意外结果；
 * 2. 通过 [MapCoordinateTransformer] 把世界坐标投影回原始栅格（PGM）坐标系；
 * 3. 检查投影点是否位于 `[0, rawGridWidth) × [0, rawGridHeight)` 矩形范围内。
 *
 * 该判定被 [CreateMapStep1UiState.canSaveRelocalization] 用于限制重定位位置，
 * 也可被 Step3 / 其它业务流程复用做边界校验。
 */
internal fun CreateMapRaster.containsWorldPoint(point: MapWorldPoint): Boolean {
    if (!point.x.isFinite() || !point.y.isFinite()) return false
    val rawGrid = runCatching { MapCoordinateTransformer(this).worldToRawGrid(point) }.getOrNull()
        ?: return false
    return rawGrid.x in 0f..rawGridWidth.toFloat() &&
        rawGrid.y in 0f..rawGridHeight.toFloat()
}

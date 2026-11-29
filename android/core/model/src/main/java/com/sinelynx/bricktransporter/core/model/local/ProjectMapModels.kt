package com.sinelynx.bricktransporter.core.model.local

/**
 * 项目文件索引解析后的不可变业务快照。
 *
 * @property projectId 文件内容声明的项目 ID。
 * @property updatedAt 项目索引更新时间，单位为毫秒。
 * @property maps 项目内按索引原始顺序排列的地图。
 * @property points 项目内全部业务点位。
 * @property regions 项目内全部区域。
 * @property roadNetworks 项目内全部路网。
 * @property rawTasks 尚未确定协议的任务原始 JSON；空字符串会转换为 null。
 */
data class ProjectMapIndex(
    val projectId: String,
    val updatedAt: Long,
    val maps: List<ProjectMapDefinition>,
    val points: List<ProjectPointDefinition>,
    val regions: List<ProjectRegionDefinition>,
    val roadNetworks: List<ProjectRoadNetworkDefinition>,
    val rawTasks: String?,
)

/**
 * 索引文件中的地图定义。
 *
 * @property mapId 项目内唯一地图 ID。
 * @property mapName 页面展示名称。
 * @property floorId 地图绑定的项目树楼层 ID。
 * @property floorName 索引携带的楼层名称，仅在项目树无匹配项时回退展示。
 * @property rawGridPath 相对项目根目录的栅格目录。
 * @property stcmPath 相对项目根目录的 PCD 文件路径；字段名为嵌入式协议历史命名。
 * @property order 地图在 maps 数组中的零基顺序，值越大代表越新。
 * @property alignmentYawDeg 地图对齐角，单位度。
 */
data class ProjectMapDefinition(
    val mapId: String,
    val mapName: String,
    val floorId: String,
    val floorName: String,
    val rawGridPath: String,
    val stcmPath: String,
    val order: Int,
    val alignmentYawDeg: Double = 0.0,
)

/**
 * 地图世界坐标点。
 *
 * @property x X 轴世界坐标，单位为米。
 * @property y Y 轴世界坐标，单位为米。
 * @property z Z 轴世界坐标，单位为米。
 */
data class ProjectCoordinate(val x: Double, val y: Double, val z: Double = 0.0)

/**
 * 项目地图点位定义。
 *
 * @property headingRad 航向角，单位为弧度。
 */
data class ProjectPointDefinition(
    val pointId: String,
    val name: String,
    val mapId: String,
    val type: String,
    val x: Double,
    val y: Double,
    val headingRad: Double,
    val elevatorDeviceCode: String,
    val enabled: Boolean,
    val elevatorPointId: String = "",
)

/** 区域起止位姿，坐标单位为米，航向单位为弧度。 */
data class ProjectPose(val x: Double, val y: Double, val headingRad: Double)

/** 项目地图区域定义。 */
data class ProjectRegionDefinition(
    val regionId: String,
    val name: String,
    val mapId: String,
    val type: String,
    val enabled: Boolean,
    val order: Int,
    val direction: String,
    val speedLimit: Double,
    val headingDeg: Double,
    val startPose: ProjectPose,
    val endPose: ProjectPose,
    val points: List<ProjectCoordinate>,
)

/** 项目地图路网定义。 */
data class ProjectRoadNetworkDefinition(
    val mapId: String,
    val version: Int,
    val updatedAt: Long,
    val closed: Boolean,
    val points: List<ProjectCoordinate>,
)

/**
 * ROS 栅格地图元数据。
 *
 * @property width 栅格宽度，单位为像素。
 * @property height 栅格高度，单位为像素。
 * @property resolution 单个栅格边长，单位为米/像素。
 * @property originX 栅格左下角 X 世界坐标，单位为米。
 * @property originY 栅格左下角 Y 世界坐标，单位为米。
 */
data class MapGridMetadata(
    val width: Int,
    val height: Int,
    val resolution: Double,
    val originX: Double,
    val originY: Double,
)

/** 本地缓存中的地图点位，始终保存米制世界坐标。 */
data class LocalMapPoint(
    val userId: String,
    val projectId: String,
    val pointId: String,
    val mapId: String,
    val name: String,
    val type: String,
    val worldX: Double,
    val worldY: Double,
    val headingRad: Double,
    val elevatorDeviceCode: String,
    val enabled: Boolean,
    val elevatorPointId: String = "",
)

/** 地图资源在项目目录中的本地文件记录。 */
data class LocalProjectFile(
    val userId: String,
    val projectId: String,
    val relativePath: String,
    val localPath: String,
    val fileId: String? = null,
    val code: String? = null,
    val sizeBytes: Long,
)

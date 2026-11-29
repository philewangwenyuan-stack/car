package com.sinelynx.bricktransporter.feature.map.create.step3

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.DEFAULT_ROAD_WIDTH_M
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint

/**
 * 步骤 3 编辑界面右侧面板展示的三种核心设置子模块
 */
enum class CreateMapStep3SettingType(val label: String) {
    /** 绘制小车行驶多边形边界路网 */
    ROAD_NETWORK("路网"),
    /** 绘制禁区、减速区或单向通道等控制区域 */
    FORBIDDEN("禁区"),
    /** 定标放置装货点、卸货点、电梯点、泊车点 */
    POINT("点位")
}

/** 路网设置内的两个编辑阶段。 */
enum class CreateMapRoadEditorStage {
    /** 查看自动生成的边界并拖拽左右锚点。 */
    OVERVIEW,
    /** 设置开放中心线路径点和米制总宽度。 */
    PATH_POINTS,
}

/**
 * 步骤 3 挂起呈现的二次确认弹窗类型
 */
sealed interface CreateMapStep3Dialog {
    /** 确认取消云端编辑并清空会话缓存的弹窗 */
    data object ConfirmCancel : CreateMapStep3Dialog
    /** 确认底盘紧急刹车的弹窗 */
    data object ConfirmEmergencyStop : CreateMapStep3Dialog
    /** 确认删除某定标任务点位的弹窗 */
    data class ConfirmDeletePoint(val pointId: String) : CreateMapStep3Dialog
}

/** 路网多边形顶点修改历史快照，用于 Undo/Redo */
data class CreateMapRoadHistorySnapshot(val points: List<MapWorldPoint>)
/** 路径点与总宽度的联合快照，用于路径编辑阶段 Undo/Redo 与重置。 */
data class CreateMapRoadPathHistorySnapshot(
    val points: List<MapWorldPoint>,
    val widthText: String,
)
/** 控制区域（禁区/减速/单向）列表修改历史快照，用于 Undo/Redo */
data class CreateMapForbiddenHistorySnapshot(val regions: List<CreateMapControlRegion>)
/** 定标点位列表修改历史快照，用于 Undo/Redo */
data class CreateMapPointHistorySnapshot(val points: List<CreateMapRecordedPoint>)

/**
 * 步骤 3（路网、控制区及定标点位设置）页面用到的状态数据类。
 *
 * @property draft 整个建图流程在进程内的草稿快照
 * @property robotPose 机器人当前位姿（用于 Canvas 上同步展现底盘车头航向）
 * @property regions 已确认并固化保存的所有控制区域列表
 * @property selectedSetting 当前点击展开编辑的子设置模块类型（路网/禁区/点位）。为 null 时处于主选择列表页
 * @property selectedRegionType 当前展开的控制区域二级类型（禁区/减速区/单向道）。仅在 selectedSetting == FORBIDDEN 时有值
 * @property selectedPointType 当前展开的定标点位二级类型（装货/卸货/电梯/泊车点）。仅在 selectedSetting == POINT 时有值
 * @property editingRoadPoints 当前正处于绘制/拖拽中、未正式点击“保存”的路网多边形顶点世界坐标集合
 * @property selectedShape 当前选中的控制区域绘制形状（矩形/圆形）
 * @property activeRegion 当前正处于拖拽位移、拉伸大小、旋转角度等活动编辑状态的单个控制区域；若没有则为 null
 * @property activeOriginal 如果 activeRegion 是对已有控制区的再次编辑，此处用于缓存该控制区原本未修改的初始备份，便于打叉废弃时回滚
 * @property roadUndoHistory 路网设置模块的撤销快照栈
 * @property roadRedoHistory 路网设置模块的重做快照栈
 * @property forbiddenUndoHistory 禁区设置模块的撤销快照栈
 * @property forbiddenRedoHistory 禁区设置模块的重做快照栈
 * @property pointUndoHistory 点位设置模块的撤销快照栈
 * @property pointRedoHistory 点位设置模块的重做快照栈
 * @property isSubmittingRegions 标识当前是否正在固化编辑草稿并进入保存页
 * @property pendingDialog 当前需要挂起展示的对话框类型
 * @property userMessage 显示给用户的临时 Snackbar 提示文本
 * @property loadError 地图数据加载失败的错误描述
 */
data class CreateMapStep3UiState(
    val draft: CreateMapDraft? = null,
    val robotPose: DevicePosePayload? = null,
    val regions: List<CreateMapControlRegion> = emptyList(),
    val selectedSetting: CreateMapStep3SettingType? = null,
    val selectedRegionType: CreateMapRegionType? = null,
    val selectedPointType: CreateMapPointType? = null,
    val pendingPointPosition: MapWorldPoint? = null,
    val pointHeadingDeg: Float = 0f,
    val isWaitingForPointSelection: Boolean = false,
    val selectedElevatorDeviceCode: String = "",
    val selectedElevatorPointId: String = "",
    val availableElevatorDeviceCodes: List<String> = emptyList(),
    val simulatedElevatorCodes: Set<String> = emptySet(),
    val isElevatorLoading: Boolean = false,
    val elevatorLoadError: String? = null,
    val roadEditorStage: CreateMapRoadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
    val editingRoadCenterLine: List<MapWorldPoint> = emptyList(),
    val editingRoadWidthText: String = DEFAULT_ROAD_WIDTH_M.toString(),
    val roadPathBaseline: CreateMapRoadPathHistorySnapshot? = null,
    val editingRoadPoints: List<MapWorldPoint> = emptyList(),
    val selectedShape: CreateMapRegionShape = CreateMapRegionShape.RECTANGLE,
    val activeRegion: CreateMapControlRegion? = null,
    val activeOriginal: CreateMapControlRegion? = null,
    val roadUndoHistory: List<CreateMapRoadHistorySnapshot> = emptyList(),
    val roadRedoHistory: List<CreateMapRoadHistorySnapshot> = emptyList(),
    val roadPathUndoHistory: List<CreateMapRoadPathHistorySnapshot> = emptyList(),
    val roadPathRedoHistory: List<CreateMapRoadPathHistorySnapshot> = emptyList(),
    val forbiddenUndoHistory: List<CreateMapForbiddenHistorySnapshot> = emptyList(),
    val forbiddenRedoHistory: List<CreateMapForbiddenHistorySnapshot> = emptyList(),
    val pointUndoHistory: List<CreateMapPointHistorySnapshot> = emptyList(),
    val pointRedoHistory: List<CreateMapPointHistorySnapshot> = emptyList(),
    val isSubmittingRegions: Boolean = false,
    val pendingDialog: CreateMapStep3Dialog? = null,
    val userMessage: String? = null,
    val loadError: String? = null
) {
    val isReady: Boolean get() = draft != null

    val isAddingPoint: Boolean
        get() = selectedSetting == CreateMapStep3SettingType.POINT && selectedPointType != null

    val canSavePendingPoint: Boolean
        get() {
            if (pendingPointPosition == null || pointHeadingDeg !in -180f..180f) return false
            return when (selectedPointType) {
                CreateMapPointType.ELEVATOR -> selectedElevatorDeviceCode.isNotBlank() &&
                    selectedElevatorDeviceCode in availableElevatorDeviceCodes
                CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT -> draft?.recordedPoints.orEmpty().any { point ->
                    point.id == selectedElevatorPointId && point.type == CreateMapPointType.ELEVATOR
                }
                CreateMapPointType.BRICK_PICKUP,
                CreateMapPointType.BRICK_DROPOFF,
                CreateMapPointType.WAYPOINT -> true
                null -> false
            }
        }

    val editingRoadWidthM: Float?
        get() = editingRoadWidthText.toFloatOrNull()?.takeIf { it > 0f }

    val canSaveRoadPath: Boolean
        get() = editingRoadCenterLine.size >= 2 && editingRoadWidthM != null

    /** 标识用户是否已经保存过合法的路网边界（多边形点数必须 >= 3） */
    val hasSavedRoadNetwork: Boolean get() = draft?.roadPolygon?.size?.let { it >= 3 } == true

    /** 标识用户是否已经设置了所有必需的点位（装货点、卸货点各至少一个） */
    val hasAllRequiredPoints: Boolean get() {
        val points = draft?.recordedPoints.orEmpty()
        val hasPickup = points.any { it.type == CreateMapPointType.BRICK_PICKUP }
        val hasDropoff = points.any { it.type == CreateMapPointType.BRICK_DROPOFF }
        return hasPickup && hasDropoff
    }

    /** 统计某种控制区域类型（如禁区）的当前已设数量 */
    fun regionCount(type: CreateMapRegionType): Int = regions.count { it.type == type }

    /**
     * 根据当前所选的 SettingType 自动判定撤销按钮的使能状态。
     * 需要注意，如果是禁区模块，且当前正在调整某一个选框（即 activeRegion != null），则不允许在此期间按撤销。
     */
    val canUndo: Boolean get() = when (selectedSetting) {
        CreateMapStep3SettingType.ROAD_NETWORK -> when (roadEditorStage) {
            CreateMapRoadEditorStage.OVERVIEW -> roadUndoHistory.isNotEmpty()
            CreateMapRoadEditorStage.PATH_POINTS -> roadPathUndoHistory.isNotEmpty()
        }
        CreateMapStep3SettingType.FORBIDDEN -> activeRegion == null && forbiddenUndoHistory.isNotEmpty()
        CreateMapStep3SettingType.POINT -> !isAddingPoint && pointUndoHistory.isNotEmpty()
        null -> false
    }

    /**
     * 根据当前所选的 SettingType 自动判定重做按钮的使能状态。
     */
    val canRedo: Boolean get() = when (selectedSetting) {
        CreateMapStep3SettingType.ROAD_NETWORK -> when (roadEditorStage) {
            CreateMapRoadEditorStage.OVERVIEW -> roadRedoHistory.isNotEmpty()
            CreateMapRoadEditorStage.PATH_POINTS -> roadPathRedoHistory.isNotEmpty()
        }
        CreateMapStep3SettingType.FORBIDDEN -> activeRegion == null && forbiddenRedoHistory.isNotEmpty()
        CreateMapStep3SettingType.POINT -> !isAddingPoint && pointRedoHistory.isNotEmpty()
        null -> false
    }
}

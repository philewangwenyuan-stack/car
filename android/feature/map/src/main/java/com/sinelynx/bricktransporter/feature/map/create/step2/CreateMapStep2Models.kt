package com.sinelynx.bricktransporter.feature.map.create.step2

import androidx.compose.ui.geometry.Offset
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.createRegionId

/**
 * 步骤 2 编辑地图时可选的交互工具枚举
 */
enum class CreateMapStep2Tool {
    /** 鼠标平移与缩放地图模式 */
    PAN,
    /** 地图清除/橡皮擦区域框编辑模式 */
    MAP_ERASE
}

/**
 * 屏幕局部擦除区域实例（基于栅格像素坐标系）
 *
 * 【注意】：为了在 UI 图层上进行手势缩放、边界把手拖拽和精准框定，
 * 该实体中存储的 top, left, bottom, right 均为**地图栅格图像的绝对像素坐标**。
 * 在最终点击下一步提交到物理底盘时，会被 ViewModel 统一转换为物理世界坐标（米）。
 *
 * @property id 擦除区域的自增主键标识
 * @property left 矩形左边界相对于图片左侧像素偏移
 * @property top 矩形上边界相对于图片顶部像素偏移
 * @property right 矩形右边界相对于图片左侧像素偏移
 * @property bottom 矩形下边界相对于图片顶部像素偏移
 * @property confirmed 用户是否已经点击“绿色打勾把手”固化确认了该擦除区域，未确认的擦除区是虚线边框并有控制手把
 * @property regionId 固化到设备侧所采用的区域 ID，规则与 MapScreenStep2 一致
 */
data class CreateMapEraseArea(
    val id: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confirmed: Boolean,
    val regionId: String = createRegionId("erase")
)

/**
 * 步骤 2 挂起展现的确认提示框类型
 */
sealed interface CreateMapStep2Dialog {
    /** 确认取消云端编辑并清空会话缓存的弹窗 */
    data object ConfirmCancel : CreateMapStep2Dialog
    /** 确认车辆紧急制动的强提醒弹窗 */
    data object ConfirmEmergencyStop : CreateMapStep2Dialog
}

/**
 * 地图擦除历史记录快照。
 * 用于实现 Undo (撤销) 和 Redo (重做) 操作。
 */
data class CreateMapEraseSnapshot(
    val mapEraseAreas: List<CreateMapEraseArea>
)

/**
 * 步骤 2（局部区域擦除）页面用到的状态数据类。
 *
 * @property draft 步骤 1 传入的建图草稿实体
 * @property mapEraseAreas 当前所有擦除区域的集合列表（包含已确认和正在编辑的虚线框）
 * @property activeAreaId 当前正处于激活编辑状态（可进行拖动、缩放、打勾、打叉）的擦除区 ID；若没有则为 null
 * @property selectedTool 当前选中的手势工具（平移模式/橡皮擦框模式）
 * @property robotPose 机器人当前位姿（用于在编辑擦除时，在 Canvas 上叠置显示机器人当前在图上的位置）
 * @property zoom 画布的当前双指缩放系数比例
 * @property pan 画布的当前平移 Offset 偏置量
 * @property undoHistory 撤销栈，记录之前的快照历史
 * @property redoHistory 重做栈，记录被撤销的历史快照
 * @property pendingDialog 当前需要挂起展示的对话框类型
 * @property userMessage 显示给用户的临时 Snackbar 提示文本
 * @property isLoading 是否正在加载本地地图数据
 * @property loadError 地图数据加载失败的错误描述，如果不为 null 代表无法编辑
 */
data class CreateMapStep2UiState(
    val draft: CreateMapDraft? = null,
    val mapEraseAreas: List<CreateMapEraseArea> = emptyList(),
    val activeAreaId: Long? = null,
    val selectedTool: CreateMapStep2Tool = CreateMapStep2Tool.PAN,
    val robotPose: DevicePosePayload? = null,
    val zoom: Float = 1f,
    val pan: Offset = Offset.Zero,
    val undoHistory: List<CreateMapEraseSnapshot> = emptyList(),
    val redoHistory: List<CreateMapEraseSnapshot> = emptyList(),
    val pendingDialog: CreateMapStep2Dialog? = null,
    val userMessage: String? = null,
    val isLoading: Boolean = false,
    val loadError: String? = null,
) {
    /** 是否可执行撤销 */
    val canUndo: Boolean get() = undoHistory.isNotEmpty()
    /** 是否可执行重做 */
    val canRedo: Boolean get() = redoHistory.isNotEmpty()
    /** 页面是否准备就绪，可以编辑 */
    val isReady: Boolean get() = draft != null

    /** 捕获当前的擦除列表数据状态生成一份快照对象 */
    fun snapshot(): CreateMapEraseSnapshot = CreateMapEraseSnapshot(
        mapEraseAreas = mapEraseAreas
    )
}

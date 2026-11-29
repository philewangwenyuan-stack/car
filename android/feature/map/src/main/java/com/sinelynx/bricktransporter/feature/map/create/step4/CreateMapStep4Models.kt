package com.sinelynx.bricktransporter.feature.map.create.step4

import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft

/**
 * 步骤 4 元数据设置页面挂起的对话框类型
 */
sealed interface CreateMapStep4Dialog {
    /** 确认取消并清空缓存草稿的二次确认窗 */
    data object ConfirmCancel : CreateMapStep4Dialog
    /** 机器人紧急刹车二次确认窗 */
    data object ConfirmEmergencyStop : CreateMapStep4Dialog
}

/**
 * 云端地图编辑最终保存页使用的状态数据类。
 *
 * @property draft 缓存的建图总草稿
 * @property mapName 用户手动输入的地图显示名
 * @property floorId 上传底图时已经固定的楼层 ID
 * @property floorName 上传底图时已经固定的楼层名称
 * @property isSaving 是否正在合并并发布云端项目索引
 * @property nameError 地图名称校验错误
 * @property loadError 地图背景或元数据加载失败的错误描述
 * @property userMessage 显示给用户的临时 Snackbar 气泡消息
 * @property pendingDialog 当前需要挂起的确认提示框
 */
data class CreateMapStep4UiState(
    val draft: CreateMapDraft? = null,
    val mapName: String = "",
    val floorId: String = "",
    val floorName: String = "",
    val isSaving: Boolean = false,
    val nameError: String? = null,
    val loadError: String? = null,
    val userMessage: String? = null,
    val pendingDialog: CreateMapStep4Dialog? = null,
) {
    val floorDisplayName: String get() = floorName.ifBlank { floorId }
    val canSave: Boolean get() = draft != null && floorId.isNotBlank() &&
        mapName.isNotBlank() && nameError == null && !isSaving
}

/** 地图显示名最大输入字符长度限制 */
const val CREATE_MAP_NAME_MAX_LENGTH = 20

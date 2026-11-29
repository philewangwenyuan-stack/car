package com.sinelynx.bricktransporter.feature.map.create.data

import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 新版建图向导的单例会话管理器（进程内草稿存储）。
 *
 * 【设计初衷】：
 * 用于在云端地图编辑步骤 2-4 之间缓存地图栅格、路网顶点和已录制点位等中介数据。
 * 这样能够有效避免通过 Jetpack Navigation 路由传递大字节数组（ByteArray）和大量坐标带来的
 * 内存溢出（TransactionTooLargeException）和路由传参性能开销问题。
 */
@Singleton
class CreateMapSession @Inject constructor() {
    
    // 整个建图流程核心草稿模型的状态流
    private val _draft = MutableStateFlow<CreateMapDraft?>(null)
    val draft: StateFlow<CreateMapDraft?> = _draft.asStateFlow()

    // 步骤 4（填写保存元数据表单）在回退或暂存时的草稿状态流
    private val _step4Form = MutableStateFlow(CreateMapStep4FormDraft())
    val step4Form: StateFlow<CreateMapStep4FormDraft> = _step4Form.asStateFlow()

    private val _editingMapId = MutableStateFlow<String?>(null)
    val editingMapId: StateFlow<String?> = _editingMapId.asStateFlow()

    private val _originalMapName = MutableStateFlow<String?>(null)
    val originalMapName: StateFlow<String?> = _originalMapName.asStateFlow()

    private val _userId = MutableStateFlow("")
    val userId: StateFlow<String> = _userId.asStateFlow()

    private val _projectId = MutableStateFlow("")
    val projectId: StateFlow<String> = _projectId.asStateFlow()

    private val _workspace = MutableStateFlow<File?>(null)
    val workspace: StateFlow<File?> = _workspace.asStateFlow()

    private val _editingBundle = MutableStateFlow<ProjectEditingBundle?>(null)
    val editingBundle: StateFlow<ProjectEditingBundle?> = _editingBundle.asStateFlow()

    /**
     * 初始化已有地图编辑会话。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 待编辑地图 ID。
     */
    fun startEdit(userId: String, projectId: String, mapId: String) {
        clear()
        _userId.value = userId
        _projectId.value = projectId
        _editingMapId.value = mapId
    }

    /**
     * 绑定已校验且已解码的编辑工作区；Step 2～4复用其中同一份栅格结果。
     *
     * @param bundle 项目索引编辑器的加载结果。
     */
    fun attachWorkspace(bundle: ProjectEditingBundle) {
        _workspace.value = bundle.workspaceRoot
        _editingBundle.value = bundle
        _draft.value = bundle.draft
        _originalMapName.value = bundle.mapName.ifBlank { _originalMapName.value }
        _step4Form.value = CreateMapStep4FormDraft(
            mapName = bundle.mapName,
        )
    }

    /**
     * 临时保存当前建图的草稿数据。
     */
    fun save(draft: CreateMapDraft) {
        _draft.value = draft
    }

    /** 临时暂存最终保存页填写的地图名称。 */
    fun saveStep4Form(form: CreateMapStep4FormDraft) {
        _step4Form.value = form
    }

    /**
     * 清理当前的建图会话，释放内存缓存。
     * 通常在建图取消、退出或者保存成功返回首页时调用。
     */
    fun clear() {
        _draft.value = null
        _step4Form.value = CreateMapStep4FormDraft()
        _editingMapId.value = null
        _originalMapName.value = null
        _userId.value = ""
        _projectId.value = ""
        _workspace.value = null
        _editingBundle.value = null
    }
}

/**
 * 步骤 4 地图元数据表单草稿实体
 *
 * @property mapName 用户修改后的地图名称
 */
data class CreateMapStep4FormDraft(val mapName: String = "")

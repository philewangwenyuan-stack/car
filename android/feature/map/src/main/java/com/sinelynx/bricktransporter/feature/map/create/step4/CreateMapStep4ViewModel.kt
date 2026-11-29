package com.sinelynx.bricktransporter.feature.map.create.step4

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleImporter
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.map.BuildConfig
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapSession
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapStep4FormDraft
import com.sinelynx.bricktransporter.feature.map.create.data.ProjectIndexEditor
import com.sinelynx.bricktransporter.feature.map.create.data.ProjectMapSetConflictException
import com.sinelynx.bricktransporter.feature.map.data.ProjectIndexMutationLock
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Step 4 最终元数据、文件服务器发布和本地 Room 提交协调器。
 *
 * 页面不订阅设备快照或实时位姿。服务器发布成功后，即使本地提交失败，重试也不会重复发布同一 JSON。
 */
@HiltViewModel
class CreateMapStep4ViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val session: CreateMapSession,
    private val messageGateway: CreateMapMessageGateway,
    private val projectIndexEditor: ProjectIndexEditor,
    private val projectIndexPublisher: ProjectIndexPublisher,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val projectBundleImporter: ProjectBundleImporter,
    private val mutationLock: ProjectIndexMutationLock,
) : BaseViewModel(navigator, appState) {
    private val savedForm = session.step4Form.value
    private val initialBundle = session.editingBundle.value
    private val _uiState = MutableStateFlow(
        CreateMapStep4UiState(
            draft = session.draft.value,
            mapName = savedForm.mapName.ifBlank { session.originalMapName.value.orEmpty() },
            floorId = initialBundle?.floorId.orEmpty(),
            floorName = initialBundle?.floorName.orEmpty(),
            loadError = when {
                session.draft.value == null -> "未找到前三步生成的地图数据"
                initialBundle?.floorId.isNullOrBlank() -> "云端地图缺少楼层信息，无法保存"
                else -> null
            },
        )
    )
    val uiState: StateFlow<CreateMapStep4UiState> = _uiState.asStateFlow()

    private var currentMapId: String = ""
    private var serverPublished = false
    private var finalIndexFile: File? = null
    private var promotedDirectory: File? = null
    private var publishingWorkspace: File? = null
    private var publishingProjectFolderId: String? = null
    private var publishingBundle: com.sinelynx.bricktransporter.feature.map.create.data.ProjectEditingBundle? = null

    /**
     * 绑定最终保存页面上下文。
     *
     * @param mapId 当前稳定地图 ID。
     */
    fun onEnter(mapId: String) {
        currentMapId = mapId
    }

    /** Step 4没有设备订阅，离开页面无需释放通信资源。 */
    fun onLeave() = Unit

    /**
     * 更新地图显示名称。允许中文、空格和符号，最终保存时仅去除首尾空格并校验非空。
     *
     * @param value 用户输入文本。
     */
    fun onMapNameChanged(value: String) {
        _uiState.update { it.copy(mapName = value.take(CREATE_MAP_NAME_MAX_LENGTH), nameError = null) }
        persistForm()
    }

    fun previousStep() {
        persistForm()
        navigateBack()
    }

    fun requestCancelBuild() = _uiState.update { it.copy(pendingDialog = CreateMapStep4Dialog.ConfirmCancel) }

    /** 取消只丢弃云端编辑工作区，不操作任何设备地图。 */
    fun confirmCancelBuild() {
        viewModelScope.launch {
            workspaceRepository.discard(session.workspace.value)
            workspaceRepository.discard(publishingWorkspace)
            session.clear()
            navigateBackTo(MapRoutes.Home)
        }
    }

    fun requestEmergencyStop() =
        _uiState.update { it.copy(pendingDialog = CreateMapStep4Dialog.ConfirmEmergencyStop) }

    /** 发送一次紧急制动指令。 */
    fun confirmEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = null) }
        viewModelScope.launch {
            val result = messageGateway.sendEmergencyStop()
            _uiState.update {
                it.copy(
                    userMessage = result.fold(
                        onSuccess = { "紧急制动指令已向全部设备发送" },
                        onFailure = { error -> error.message ?: "紧急制动指令发送失败" },
                    ),
                )
            }
        }
    }

    fun dismissDialog() = _uiState.update { it.copy(pendingDialog = null) }
    fun consumeMessage() = _uiState.update { it.copy(userMessage = null) }

    /**
     * 执行固定顺序的最终保存流程。
     *
     * 1. 合并并复验本地 JSON；2. 上传并回读服务器；3. 提升本地目录并导入 Room。
     * 上传成功后本地失败的再次调用会从第 3 步继续。
     */
    fun saveMap() {
        val state = _uiState.value
        if (state.isSaving) return
        val draft = state.draft ?: return showMessage("地图数据无效，请返回上一步重新生成")
        if (state.floorId.isBlank()) return showMessage("云端地图缺少楼层信息，无法保存")
        val mapName = state.mapName.trim()
        if (mapName.isEmpty()) {
            _uiState.update { it.copy(nameError = "地图名称不能为空") }
            return
        }
        val editingBundle = session.editingBundle.value
            ?: return showMessage("编辑工作区已失效，请重新进入")
        val sourceWorkspace = session.workspace.value
            ?: return showMessage("编辑工作区已失效，请重新进入")
        val token = appState.auth.value?.token.orEmpty().trim()
        val userId = session.userId.value
        val projectId = session.projectId.value
        viewModelScope.launch {
            val totalStartedAt = SystemClock.elapsedRealtime()
            _uiState.update { it.copy(isSaving = true, nameError = null) }
            val result = runCatching {
                mutationLock.withProjectLock(projectId) {
                    val bundle = publishingBundle ?: measureMapSaveStep("preparePublishWorkspace") {
                        workspaceRepository.prepareMapEditPublishWorkspace(
                            userId = userId,
                            token = token,
                            projectId = projectId,
                            mapId = currentMapId,
                            sourceWorkspace = sourceWorkspace,
                        ).getOrThrow()
                    }.let { prepared ->
                        val workspace = prepared.directory
                        publishingWorkspace = workspace
                        publishingProjectFolderId = prepared.projectFolderId
                        measureMapSaveStep("rebaseProjectIndex") {
                            projectIndexEditor.rebaseForPublish(
                                workspaceRoot = workspace,
                                editingBundle = editingBundle,
                            ).getOrThrow()
                        }.also { publishingBundle = it }
                    }
                    require(bundle.floorId.isNotBlank()) { "云端地图缺少楼层信息，无法保存" }
                    val indexFile = finalIndexFile ?: measureMapSaveStep("mergeProjectIndex") {
                        projectIndexEditor.mergeAndWrite(
                            bundle = bundle,
                            draft = draft,
                            mapName = mapName,
                        ).getOrThrow().also {
                            finalIndexFile = it
                        }
                    }
                    if (!serverPublished) {
                        measureMapSaveStep("publishProjectIndex") {
                            projectIndexPublisher.publish(
                                token = token,
                                projectId = projectId,
                                projectFolderId = requireNotNull(publishingProjectFolderId) {
                                    "项目发布目录已失效，请重试"
                                },
                                projectIndexFile = indexFile,
                            ).getOrThrow()
                        }
                        serverPublished = true
                    }
                    val officialDirectory = promotedDirectory ?: measureMapSaveStep("promoteWorkspace") {
                        workspaceRepository.promote(
                            userId = userId,
                            projectId = projectId,
                            workspace = bundle.workspaceRoot,
                        ).getOrThrow()
                    }.also { promotedDirectory = it }
                    measureMapSaveStep("importMapProjectBundle") {
                        projectBundleImporter.importMapProjectBundle(
                            userId = userId,
                            projectId = projectId,
                            rootDirectory = officialDirectory,
                        ).getOrThrow()
                    }
                    runCatching {
                        workspaceRepository.cleanupObsoleteFormalVersions(userId, projectId, officialDirectory)
                    }.onSuccess { warnings ->
                        if (warnings.isNotEmpty()) {
                            Log.w(TAG, "地图保存成功，但旧项目版本清理失败：${warnings.joinToString()}")
                        }
                    }.onFailure { cleanupError ->
                        if (cleanupError is CancellationException) throw cleanupError
                        Log.w(TAG, "地图保存成功，但旧项目版本清理异常", cleanupError)
                    }
                }
            }
            result.onSuccess {
                workspaceRepository.discard(session.workspace.value)
                workspaceRepository.discard(publishingWorkspace)
                session.clear()
                ToastUtils.show("地图保存成功")
                navigateBackTo(MapRoutes.Home)
                _uiState.update { it.copy(isSaving = false) }
            }.onFailure { error ->
                Log.w(TAG, "地图最终保存失败", error)
                if (!serverPublished) {
                    workspaceRepository.discard(publishingWorkspace)
                    publishingWorkspace = null
                    publishingProjectFolderId = null
                    publishingBundle = null
                    finalIndexFile = null
                }
                val detail = error.message?.takeIf(String::isNotBlank) ?: error.javaClass.simpleName
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        userMessage = when {
                            error is ProjectMapSetConflictException ->
                                ProjectMapSetConflictException.MESSAGE
                            serverPublished -> "服务器已保存，本地提交失败：$detail"
                            else -> "地图上传失败：$detail"
                        },
                    )
                }
            }
            if (BuildConfig.DEBUG) {
                Log.d(
                    TIMING_TAG,
                    "total cost=${SystemClock.elapsedRealtime() - totalStartedAt}ms success=${result.isSuccess}",
                )
            }
        }
    }

    /** 将当前地图名保存到进程内 Session，供步骤回退恢复。 */
    private fun persistForm() {
        session.saveStep4Form(CreateMapStep4FormDraft(mapName = _uiState.value.mapName))
    }

    private fun showMessage(message: String) = _uiState.update { it.copy(userMessage = message) }

    private companion object {
        const val TAG = "CreateMapStep4"
        const val TIMING_TAG = "MapSaveTiming"
    }
}

private suspend fun <T> measureMapSaveStep(step: String, block: suspend () -> T): T {
    val startedAt = SystemClock.elapsedRealtime()
    return try {
        block()
    } finally {
        if (BuildConfig.DEBUG) {
            Log.d(MAP_SAVE_LOG_TAG, "$step cost=${SystemClock.elapsedRealtime() - startedAt}ms")
        }
    }
}

private const val MAP_SAVE_LOG_TAG = "MapSaveTiming"

package com.sinelynx.bricktransporter.feature.map.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.data.filedata.ProjectFileSyncMode
import com.sinelynx.bricktransporter.core.data.filedata.UserDataSyncCoordinator
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.feature.map.data.ProjectMapDeletionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudMapManageUiState(
    val maps: List<MapHomeListItem> = emptyList(),
    val isLoading: Boolean = true,
    val projectTree: List<ProjectTreeNode> = emptyList(),
    val selectedFloorId: String? = null,
    val deletingMapId: String? = null,
    val isSyncDialogVisible: Boolean = false,
    val selectedSyncMode: ProjectFileSyncMode = ProjectFileSyncMode.INCREMENTAL,
    val isSyncing: Boolean = false,
) {
    val visibleMaps: List<MapHomeListItem>
        get() = filterManagedCloudMaps(maps, selectedFloorId)
}

@HiltViewModel
class CloudMapManageViewModel @Inject constructor(
    private val appState: AppState,
    localMapRepository: LocalMapRepository,
    private val mapDeletionCoordinator: ProjectMapDeletionCoordinator,
    private val userDataSyncCoordinator: UserDataSyncCoordinator,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CloudMapManageUiState())
    val uiState: StateFlow<CloudMapManageUiState> = _uiState.asStateFlow()
    private var projectTreeRefreshJob: Job? = null

    init {
        val maps = combine(
            appState.userId,
            appState.projectTree.map { it.projectId }.distinctUntilChanged(),
        ) { userId, projectId -> userId to projectId }
            .flatMapLatest { (userId, projectId) ->
                if (userId.isBlank() || projectId.isNullOrBlank()) flowOf(emptyList())
                else localMapRepository.observeMaps(userId, projectId)
            }

        viewModelScope.launch {
            combine(maps, appState.projectTree) { cloudMaps, tree ->
                cloudMaps.toManagedCloudMapItems(tree.roots) to tree.roots
            }.collect { (items, roots) ->
                _uiState.update { state ->
                    state.copy(
                        maps = items,
                        isLoading = false,
                        projectTree = roots,
                        selectedFloorId = state.selectedFloorId
                            ?.takeIf { roots.containsCloudFloor(it) },
                    )
                }
            }
        }
    }

    fun onEnter() {
        if (projectTreeRefreshJob?.isActive == true) return
        projectTreeRefreshJob = viewModelScope.launch {
            try {
                appState.refreshProjectTree()
            } finally {
                projectTreeRefreshJob = null
            }
        }
    }

    fun selectFloor(floorId: String) {
        _uiState.update { state ->
            state.copy(selectedFloorId = floorId.takeUnless { it == state.selectedFloorId })
        }
    }

    fun showSyncDialog() {
        if (_uiState.value.isSyncing) return
        _uiState.update {
            it.copy(
                isSyncDialogVisible = true,
                selectedSyncMode = ProjectFileSyncMode.INCREMENTAL,
            )
        }
    }

    fun dismissSyncDialog() {
        _uiState.update { it.copy(isSyncDialogVisible = false) }
    }

    fun selectSyncMode(mode: ProjectFileSyncMode) {
        _uiState.update { it.copy(selectedSyncMode = mode) }
    }

    fun syncToLocalDevice() {
        val state = _uiState.value
        if (state.isSyncing) return
        val userId = appState.userId.value.trim()
        val token = appState.auth.value?.token.orEmpty().trim()
        val projectId = appState.projectTree.value.projectId.orEmpty().trim()
        if (userId.isBlank() || token.isBlank() || projectId.isBlank()) {
            ToastUtils.show("用户或项目信息不完整，无法同步地图")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncDialogVisible = false, isSyncing = true) }
            try {
                userDataSyncCoordinator.sync(userId, token, projectId, state.selectedSyncMode)
                    .onSuccess { result ->
                        val message = when {
                            result.effectiveMode == ProjectFileSyncMode.FULL ->
                                "全量同步完成，共更新 ${result.mapCount} 张地图"
                            result.addedMapCount == 0 ->
                                "同步完成，本机地图已是最新"
                            else ->
                                "已同步到当前 Android 设备，新增 ${result.addedMapCount} 张地图"
                        }
                        ToastUtils.show(message)
                    }
                    .onFailure { error ->
                        ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "地图同步失败")
                    }
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun deleteMap(mapId: String) {
        if (_uiState.value.deletingMapId != null || _uiState.value.isSyncing) return
        viewModelScope.launch {
            val userId = appState.userId.value.trim()
            val token = appState.auth.value?.token.orEmpty().trim()
            val projectId = appState.projectTree.value.projectId.orEmpty().trim()
            if (userId.isBlank() || token.isBlank() || projectId.isBlank()) {
                ToastUtils.show("用户或项目信息不完整，无法删除地图")
                return@launch
            }
            _uiState.update { it.copy(deletingMapId = mapId) }
            try {
                mapDeletionCoordinator.deleteMap(userId, token, projectId, mapId)
                    .onSuccess { result ->
                        if (result.hasWarnings) {
                            LogUtils.w("ProjectMapDeletion", result.toLogMessage())
                        }
                        ToastUtils.show(result.toUserMessage())
                    }
                    .onFailure { error ->
                        ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "删除地图失败")
                    }
            } finally {
                _uiState.update { it.copy(deletingMapId = null) }
            }
        }
    }
}

internal fun filterManagedCloudMaps(
    maps: List<MapHomeListItem>,
    selectedFloorId: String?,
): List<MapHomeListItem> = selectedFloorId?.let { floorId ->
    maps.filter { it.floorId == floorId }
} ?: maps

internal fun List<LocalMap>.toManagedCloudMapItems(
    projectTree: List<ProjectTreeNode>,
): List<MapHomeListItem> {
    val floorNames = projectTree.toLeafPathNames()
    return map { localMap ->
        MapHomeListItem(
            mapId = localMap.mapId,
            mapName = localMap.mapName.ifBlank { "暂无名称" },
            createTime = localMap.updatedAt.takeIf { it > 0 }?.toString(),
            thumbnailPath = localMap.previewRawLocalPath,
            thumbnailVersion = localMap.updatedAt,
            floorId = localMap.floorId,
            floorName = floorNames[localMap.floorId] ?: localMap.floorId,
        )
    }
}

internal fun List<ProjectTreeNode>.containsCloudFloor(floorId: String): Boolean = any { node ->
    (node.no == floorId && node.children.isEmpty()) || node.children.containsCloudFloor(floorId)
}

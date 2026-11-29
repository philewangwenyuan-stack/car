package com.sinelynx.bricktransporter.feature.map.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.feature.map.data.MapHomeMessageGateway
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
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

data class CloudMapFloorOption(
    val id: String?,
    val label: String,
)

data class CloudMapListUiState(
    val targetDeviceId: String? = null,
    val maps: List<MapHomeListItem> = emptyList(),
    val floorOptions: List<CloudMapFloorOption> = listOf(CloudMapFloorOption(null, "全部")),
    val selectedFloorId: String? = null,
    val selectedMapIds: Set<String> = emptySet(),
    val isFloorMenuExpanded: Boolean = false,
    val isLoading: Boolean = true,
    val isDownloading: Boolean = false,
    val userMessage: String? = null,
) {
    val visibleMaps: List<MapHomeListItem>
        get() = filterCloudMaps(maps, selectedFloorId)

    val selectedFloorLabel: String
        get() = floorOptions.firstOrNull { it.id == selectedFloorId }?.label ?: "全部"

    val canDownload: Boolean
        get() = selectedMapIds.isNotEmpty() && !isDownloading
}

@HiltViewModel
class CloudMapListViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val localMapRepository: LocalMapRepository,
    private val messageGateway: MapHomeMessageGateway,
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(CloudMapListUiState())
    val uiState: StateFlow<CloudMapListUiState> = _uiState.asStateFlow()

    init {
        observeMaps()
        observeFloors()
    }

    fun toggleFloorMenu() {
        _uiState.update { it.copy(isFloorMenuExpanded = !it.isFloorMenuExpanded) }
    }

    fun bindDevice(deviceId: String) {
        _uiState.update { it.copy(targetDeviceId = deviceId.trim().takeIf(String::isNotEmpty)) }
    }

    fun dismissFloorMenu() {
        _uiState.update { it.copy(isFloorMenuExpanded = false) }
    }

    fun selectFloor(floorId: String?) {
        _uiState.update {
            it.copy(selectedFloorId = floorId, isFloorMenuExpanded = false)
        }
    }

    fun toggleMapSelection(mapId: String) {
        _uiState.update { state ->
            state.copy(selectedMapIds = toggleCloudMapSelection(state.selectedMapIds, mapId))
        }
    }

    fun requestDownload() {
        val state = _uiState.value
        if (!state.canDownload) return
        val deviceId = state.targetDeviceId ?: return
        val mapIds = state.selectedMapIds.toList()
        viewModelScope.launch {
            _uiState.update(CloudMapListUiState::downloadStarted)
            messageGateway.downloadSelectedMaps(
                deviceId = deviceId,
                mapIds = mapIds,
                includeProjectIndex = true,
            ).fold(
                onSuccess = {
                    _uiState.update(CloudMapListUiState::downloadSucceeded)
                },
                onFailure = { error ->
                    _uiState.update { it.downloadFailed(error) }
                },
            )
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun cancel() {
        navigateBack()
    }

    private fun observeMaps() {
        viewModelScope.launch {
            combine(
                appState.userId,
                appState.projectTree.map { it.projectId }.distinctUntilChanged(),
            ) { userId, projectId -> userId to projectId }
                .flatMapLatest { (userId, projectId) ->
                    if (userId.isBlank() || projectId.isNullOrBlank()) {
                        flowOf(emptyList())
                    } else {
                        localMapRepository.observeMaps(userId, projectId)
                    }
                }
                .combine(appState.projectTree.map { it.roots }.distinctUntilChanged()) { maps, roots ->
                    val floorPaths = roots.toCloudFloorPathNames()
                    maps.map { localMap ->
                        MapHomeListItem(
                            mapId = localMap.mapId,
                            mapName = localMap.mapName.ifBlank { "暂无名称" },
                            createTime = localMap.updatedAt.takeIf { it > 0 }?.toString(),
                            thumbnailPath = localMap.previewRawLocalPath,
                            thumbnailVersion = localMap.updatedAt,
                            floorId = localMap.floorId,
                            floorName = floorPaths[localMap.floorId] ?: localMap.floorId,
                        )
                    }
                }
                .collect { maps ->
                    _uiState.update { it.withCloudMaps(maps).copy(isLoading = false) }
                }
        }
    }

    private fun observeFloors() {
        viewModelScope.launch {
            appState.projectTree.map { it.roots }.distinctUntilChanged().collect { roots ->
                val options = roots.toCloudFloorOptions()
                _uiState.update { state ->
                    state.copy(
                        floorOptions = options,
                        selectedFloorId = state.selectedFloorId?.takeIf { selected ->
                            options.any { it.id == selected }
                        },
                    )
                }
            }
        }
    }
}

internal fun filterCloudMaps(
    maps: List<MapHomeListItem>,
    selectedFloorId: String?,
): List<MapHomeListItem> = selectedFloorId?.let { floorId ->
    maps.filter { it.floorId == floorId }
} ?: maps

internal fun toggleCloudMapSelection(selectedMapIds: Set<String>, mapId: String): Set<String> =
    if (mapId in selectedMapIds) selectedMapIds - mapId else selectedMapIds + mapId

internal fun CloudMapListUiState.withCloudMaps(maps: List<MapHomeListItem>): CloudMapListUiState =
    copy(
        maps = maps,
        selectedMapIds = selectedMapIds.intersect(maps.mapTo(mutableSetOf(), MapHomeListItem::mapId)),
    )

internal fun CloudMapListUiState.downloadStarted(): CloudMapListUiState =
    copy(isDownloading = true, userMessage = null)

internal fun CloudMapListUiState.downloadSucceeded(): CloudMapListUiState =
    copy(selectedMapIds = emptySet(), isDownloading = false, userMessage = "下载成功")

internal fun CloudMapListUiState.downloadFailed(error: Throwable): CloudMapListUiState =
    copy(
        isDownloading = false,
        userMessage = error.message?.takeIf(String::isNotBlank) ?: "下载失败",
    )

internal fun List<ProjectTreeNode>.toCloudFloorOptions(): List<CloudMapFloorOption> = buildList {
    add(CloudMapFloorOption(null, "全部"))
    fun collect(nodes: List<ProjectTreeNode>, path: List<String>) {
        nodes.forEach { node ->
            val currentPath = path + node.name
            if (node.children.isEmpty()) {
                add(CloudMapFloorOption(node.no, currentPath.joinToString(" - ")))
            } else {
                collect(node.children, currentPath)
            }
        }
    }
    collect(this@toCloudFloorOptions, emptyList())
}

private fun List<ProjectTreeNode>.toCloudFloorPathNames(): Map<String, String> =
    toCloudFloorOptions().mapNotNull { option -> option.id?.let { it to option.label } }.toMap()

package com.sinelynx.bricktransporter.feature.map.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.map.data.DeviceMapSummary
import com.sinelynx.bricktransporter.feature.map.data.DeviceMapUploadCoordinator
import com.sinelynx.bricktransporter.feature.map.data.MapBuildDevice
import com.sinelynx.bricktransporter.feature.map.data.MapHomeMessageGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CreateMapDialogStage { SOURCE, FLOOR }

data class MapHomeUiState(
    val devices: List<MapBuildDevice> = emptyList(),
    val selectedDeviceId: String? = null,
    val maps: List<MapHomeListItem> = emptyList(),
    val isMapCatalogLoading: Boolean = false,
    val catalogMessage: String? = null,
    val projectTree: List<ProjectTreeNode> = emptyList(),
    val selectedFloorId: String? = null,
    val isFloorMenuExpanded: Boolean = false,
    val createDialogStage: CreateMapDialogStage? = null,
    val deletingMapId: String? = null,
    val uploadingMapId: String? = null,
) {
    val selectedDevice: MapBuildDevice?
        get() = devices.firstOrNull { it.deviceCode == selectedDeviceId }

    val visibleMaps: List<MapHomeListItem>
        get() = selectedFloorId?.let { floor -> maps.filter { it.floorId == floor } } ?: maps
}

data class MapHomeListItem(
    val mapId: String,
    val mapName: String,
    val createTime: String?,
    val thumbnailPath: String?,
    val thumbnailVersion: Long,
    val thumbnailAvailable: Boolean = false,
    val thumbnailWidth: Int = 0,
    val thumbnailHeight: Int = 0,
    val thumbnailEncoding: String? = null,
    val thumbnailBytes: Int = 0,
    val thumbnailBase64: String? = null,
    val buildingName: String? = null,
    val floorId: String? = null,
    val floorName: String? = null,
    val alignmentYawAvailable: Boolean = false,
    val alignmentYawDeg: Double? = null,
)

@HiltViewModel
class MapHomeViewModel @Inject constructor(
    private val messageGateway: MapHomeMessageGateway,
    private val appState: AppState,
    private val uploadCoordinator: DeviceMapUploadCoordinator,
) : ViewModel() {
    private val _uiState = MutableStateFlow(MapHomeUiState())
    val uiState: StateFlow<MapHomeUiState> = _uiState.asStateFlow()

    private var statusUpdatesJob: Job? = null
    private var catalogJob: Job? = null
    private var projectTreeRefreshJob: Job? = null
    private var hasUserSelectedDevice = false

    init {
        viewModelScope.launch {
            messageGateway.buildDevices.collect { devices ->
                val previous = _uiState.value
                val selectedId = resolveSelectedDeviceId(
                    currentDeviceId = previous.selectedDeviceId.takeIf { hasUserSelectedDevice },
                    devices = devices,
                )
                val selected = devices.firstOrNull { it.deviceCode == selectedId }
                _uiState.update {
                    it.copy(
                        devices = devices,
                        selectedDeviceId = selectedId,
                        maps = if (selected?.isOnline == true) it.maps else emptyList(),
                        isMapCatalogLoading = if (selected?.isOnline == true) it.isMapCatalogLoading else false,
                        catalogMessage = if (selected != null && !selected.isOnline) "设备离线" else it.catalogMessage,
                    )
                }
                if (selected?.isOnline == true &&
                    (selectedId != previous.selectedDeviceId || previous.selectedDevice?.isOnline != true)
                ) {
                    loadDeviceCatalog(selected.deviceCode)
                } else if (selected?.isOnline != true) {
                    catalogJob?.cancel()
                }
            }
        }
        viewModelScope.launch {
            appState.projectTree.collect { tree ->
                _uiState.update { state ->
                    state.copy(
                        projectTree = tree.roots,
                        selectedFloorId = state.selectedFloorId?.takeIf { tree.roots.containsLeaf(it) },
                    )
                }
            }
        }
    }

    fun requestMapCatalogOnEnter() {
        startDeviceStatusUpdates()
        syncProjectTree()
        _uiState.value.selectedDevice?.takeIf(MapBuildDevice::isOnline)?.let {
            loadDeviceCatalog(it.deviceCode)
        }
    }

    fun onLeave() {
        catalogJob?.cancel()
        catalogJob = null
        statusUpdatesJob?.cancel()
        statusUpdatesJob = null
        _uiState.update {
            it.copy(isFloorMenuExpanded = false, createDialogStage = null, isMapCatalogLoading = false)
        }
    }

    fun selectDevice(deviceId: String) {
        val device = _uiState.value.devices.firstOrNull { it.deviceCode == deviceId } ?: return
        hasUserSelectedDevice = true
        _uiState.update {
            it.copy(
                selectedDeviceId = deviceId,
                selectedFloorId = null,
                isFloorMenuExpanded = false,
                maps = emptyList(),
                catalogMessage = if (device.isOnline) null else "设备离线",
            )
        }
        if (device.isOnline) loadDeviceCatalog(deviceId) else catalogJob?.cancel()
    }

    fun toggleFloorMenu() = _uiState.update { it.copy(isFloorMenuExpanded = !it.isFloorMenuExpanded) }
    fun dismissFloorMenu() = _uiState.update { it.copy(isFloorMenuExpanded = false) }
    fun selectFloor(floorId: String?) = _uiState.update {
        it.copy(selectedFloorId = floorId, isFloorMenuExpanded = false)
    }

    fun requestCreateMap() {
        if (!requireOnlineDevice()) return
        _uiState.update { it.copy(createDialogStage = CreateMapDialogStage.SOURCE) }
    }

    fun requestLocalCreate() = _uiState.update { state ->
        if (state.createDialogStage == CreateMapDialogStage.SOURCE) {
            state.copy(createDialogStage = CreateMapDialogStage.FLOOR)
        } else state
    }

    fun dismissCreateDialog() = _uiState.update { it.copy(createDialogStage = null) }

    fun consumeLocalCreateSelection(floorId: String): Pair<String, String>? {
        val state = _uiState.value
        val device = state.selectedDevice?.takeIf(MapBuildDevice::isOnline) ?: return null
        if (!state.projectTree.containsLeaf(floorId)) return null
        _uiState.update { it.copy(createDialogStage = null) }
        return floorId to device.deviceCode
    }

    fun uploadMapByMapId(mapId: String) {
        val state = _uiState.value
        if (state.uploadingMapId != null || state.deletingMapId != null) return
        val device = state.selectedDevice?.takeIf(MapBuildDevice::isOnline)
            ?: return ToastUtils.show("设备离线，无法上传地图")
        val map = state.maps.firstOrNull { it.mapId == mapId }
            ?: return ToastUtils.show("未找到要上传的设备地图")
        viewModelScope.launch {
            _uiState.update { it.copy(uploadingMapId = mapId) }
            try {
                uploadCoordinator.upload(device.deviceCode, map.toDeviceSummary())
                    .onSuccess { result ->
                        ToastUtils.show(if (result.hasWarnings) "上传成功，部分本地缓存清理失败" else "上传成功")
                    }
                    .onFailure { error ->
                        ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "地图上传失败")
                    }
            } finally {
                _uiState.update { it.copy(uploadingMapId = null) }
            }
        }
    }

    fun deleteMapByMapId(mapId: String) {
        val state = _uiState.value
        if (state.deletingMapId != null || state.uploadingMapId != null) return
        val device = state.selectedDevice?.takeIf(MapBuildDevice::isOnline)
            ?: return ToastUtils.show("设备离线，无法删除地图")
        viewModelScope.launch {
            _uiState.update { it.copy(deletingMapId = mapId) }
            try {
                val deviceDelete = messageGateway.deleteDeviceMap(device.deviceCode, mapId)
                if (deviceDelete.isFailure) {
                    ToastUtils.show(deviceDelete.exceptionOrNull()?.message ?: "设备地图删除失败")
                    return@launch
                }
                ToastUtils.show("删除成功")
                _uiState.update { it.withoutMap(mapId) }
            } finally {
                _uiState.update { it.copy(deletingMapId = null) }
            }
        }
    }

    private fun loadDeviceCatalog(deviceId: String) {
        catalogJob?.cancel()
        catalogJob = viewModelScope.launch {
            _uiState.update { it.copy(isMapCatalogLoading = true, catalogMessage = null, maps = emptyList()) }
            val result = messageGateway.requestDeviceMapCatalog(deviceId)
            val floorNames = _uiState.value.projectTree.toLeafPathNames()
            _uiState.update { it.withCatalogResult(deviceId, result, floorNames) }
        }
    }

    private fun startDeviceStatusUpdates() {
        if (statusUpdatesJob?.isActive == true) return
        statusUpdatesJob = viewModelScope.launch {
            messageGateway.startDeviceStatusUpdates().getOrElse {
                ToastUtils.show(it.message ?: "查询设备状态失败")
                return@launch
            }
            try { awaitCancellation() } finally { messageGateway.stopDeviceStatusUpdates() }
        }
    }

    private fun syncProjectTree() {
        if (projectTreeRefreshJob?.isActive == true) return
        projectTreeRefreshJob = viewModelScope.launch {
            try { appState.refreshProjectTree() } finally { projectTreeRefreshJob = null }
        }
    }

    private fun requireOnlineDevice(): Boolean {
        if (_uiState.value.selectedDevice?.isOnline == true) return true
        ToastUtils.show("请选择在线设备")
        return false
    }

    override fun onCleared() {
        onLeave()
        super.onCleared()
    }
}

internal fun resolveSelectedDeviceId(
    currentDeviceId: String?,
    devices: List<MapBuildDevice>,
): String? = currentDeviceId?.takeIf { current -> devices.any { it.deviceCode == current } }
    ?: devices.firstOrNull(MapBuildDevice::isOnline)?.deviceCode
    ?: devices.firstOrNull()?.deviceCode

internal fun MapHomeUiState.withCatalogResult(
    deviceId: String,
    result: Result<List<DeviceMapSummary>>,
    floorNames: Map<String, String>,
): MapHomeUiState {
    if (selectedDeviceId != deviceId) return this
    return result.fold(
        onSuccess = { summaries ->
            copy(
                maps = summaries.map { it.toListItem(floorNames) },
                isMapCatalogLoading = false,
                catalogMessage = null,
            )
        },
        onFailure = { error ->
            copy(
                maps = emptyList(),
                isMapCatalogLoading = false,
                catalogMessage = error.message?.takeIf(String::isNotBlank)
                    ?: "设备地图目录加载失败",
            )
        },
    )
}

internal fun MapHomeUiState.withoutMap(mapId: String): MapHomeUiState =
    copy(maps = maps.filterNot { it.mapId == mapId })

private fun DeviceMapSummary.toListItem(floorNames: Map<String, String>) = MapHomeListItem(
    mapId = mapId,
    mapName = name.ifBlank { "暂无名称" },
    createTime = createdAt,
    thumbnailPath = thumbnailPath,
    thumbnailVersion = thumbnailVersion,
    thumbnailAvailable = thumbnailAvailable,
    thumbnailWidth = thumbnailWidth,
    thumbnailHeight = thumbnailHeight,
    thumbnailEncoding = thumbnailEncoding,
    thumbnailBytes = thumbnailBytes,
    thumbnailBase64 = thumbnailBase64,
    floorId = floorId,
    floorName = floorName?.takeIf(String::isNotBlank) ?: floorId?.let(floorNames::get),
    alignmentYawAvailable = alignmentYawAvailable,
    alignmentYawDeg = alignmentYawDeg,
)

private fun MapHomeListItem.toDeviceSummary() = DeviceMapSummary(
    mapId = mapId,
    name = mapName,
    floorId = floorId,
    floorName = floorName,
    createdAt = createTime,
    thumbnailPath = thumbnailPath,
    thumbnailVersion = thumbnailVersion,
    thumbnailAvailable = thumbnailAvailable,
    thumbnailWidth = thumbnailWidth,
    thumbnailHeight = thumbnailHeight,
    thumbnailEncoding = thumbnailEncoding,
    thumbnailBytes = thumbnailBytes,
    thumbnailBase64 = thumbnailBase64,
    alignmentYawAvailable = alignmentYawAvailable,
    alignmentYawDeg = alignmentYawDeg,
)

private fun List<ProjectTreeNode>.containsLeaf(no: String): Boolean = any { node ->
    (node.no == no && node.children.isEmpty()) || node.children.containsLeaf(no)
}

internal fun List<ProjectTreeNode>.toLeafPathNames(): Map<String, String> = buildMap {
    fun collect(nodes: List<ProjectTreeNode>, path: List<String>) {
        nodes.forEach { node ->
            val current = path + node.name
            if (node.children.isEmpty()) put(node.no, current.joinToString(" - "))
            else collect(node.children, current)
        }
    }
    collect(this@toLeafPathNames, emptyList())
}

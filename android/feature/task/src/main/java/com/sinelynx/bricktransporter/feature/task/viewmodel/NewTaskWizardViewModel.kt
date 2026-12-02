package com.sinelynx.bricktransporter.feature.task.viewmodel

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleImporter
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.filedata.ProjectTaskIndexEditor
import com.sinelynx.bricktransporter.core.data.repository.CommonResourceRepository
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.repository.LocalTaskRepository
import com.sinelynx.bricktransporter.core.data.repository.toPreviewPixel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskItemDefinition
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import com.sinelynx.bricktransporter.core.model.local.ProjectRegionDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectRoadNetworkDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskLoadingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskParkingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskUnloadingPointDefinition
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceBatchException
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.task.BuildConfig
import com.sinelynx.bricktransporter.feature.task.data.NewTaskMessageGateway
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import javax.inject.Inject

enum class WizardStep {
    SelectPoints,
    SelectDevices,
    Preview
}

data class PointItem(
    val id: String,
    val name: String,
    val mapId: String,
    val mapName: String,
    val type: String,
    /** 任务下刷使用的 X 世界坐标，单位为米。 */
    val worldX: Double,
    /** 任务下刷使用的 Y 世界坐标，单位为米。 */
    val worldY: Double,
    /** 地图面板绘制使用的 X 像素坐标。 */
    val previewX: Float,
    /** 地图面板绘制使用的 Y 像素坐标。 */
    val previewY: Float,
    /** 建图时为电梯点绑定的电梯设备编码；非电梯点为空。 */
    val elevatorDeviceCode: String = "",
    /** 建图时为泊车点绑定的电梯点 ID；非泊车点为空。 */
    val elevatorPointId: String = "",
)

data class DestPointConfig(
    val id: String,
    val mapId: String = "",
    val pointId: String = "",
    val count: Int = 1,
    val outboundWaypointIds: List<String> = emptyList(),
    val returnWaypointIds: List<String> = emptyList(),
    val outboundStopWaypointIds: List<String> = emptyList(),
    val returnStopWaypointIds: List<String> = emptyList(),
)

enum class TaskSubmissionState { Idle, Submitting, Success, Failure }

sealed interface DeviceMapCheckState {
    data object Checking : DeviceMapCheckState
    data object Ready : DeviceMapCheckState
    data class Missing(val mapIds: Set<String>) : DeviceMapCheckState
    data class Failed(val message: String) : DeviceMapCheckState
}

data class MapDownloadSelectionState(
    val candidateDeviceIds: List<String>,
    val selectedDeviceIds: Set<String>,
)

data class MapDownloadProgressState(
    val completedItems: Int,
    val totalItems: Int,
    val overallPercent: Int?,
)

data class NewTaskWizardUiState(
    /** 本次向导实例唯一的任务 ID；页面重组和重复提交期间保持不变。 */
    val taskId: String,
    val currentStep: WizardStep = WizardStep.SelectPoints,
    
    // 地图与底图数据
    val maps: List<MapListItem> = emptyList(),
    val currentMapId: String? = null,
    val currentMap: LocalMap? = null,
    val mapPreviewBytes: ByteArray? = null,
    val currentRoadNetwork: ProjectRoadNetworkDefinition? = null,
    val currentControlRegions: List<ProjectRegionDefinition> = emptyList(),
    val isMapPreviewLoading: Boolean = false,
    val regionOptions: List<ProjectRegionOption> = emptyList(),
    val selectedRegionId: String? = null,
    
    // 第一步数据
    val availablePoints: List<PointItem> = emptyList(),
    /** 当前地图用于绘制的全部已启用任务点位。 */
    val mapPoints: List<PointItem> = emptyList(),
    val pointsByMapId: Map<String, List<PointItem>> = emptyMap(),
    val startMapId: String? = null,
    val startPointId: String? = null,
    val destPoints: List<DestPointConfig> = emptyList(),
    
    // 第二步：设备指派及跨楼层状态
    val availableDevices: List<DeviceInfo> = emptyList(),
    val assignedDeviceConfigs: List<DeviceAssignmentConfig> = emptyList(),
    val availableElevators: List<ElevatorInfo> = emptyList(),
    val autoAllocateElevator: Boolean = true,
    val selectedElevatorDeviceCode: String? = null,
    val isElevatorLoading: Boolean = false,
    val elevatorLoadError: String? = null,
    val isCrossFloor: Boolean = false,
    val deviceMapCheckStates: Map<String, DeviceMapCheckState> = emptyMap(),
    val mapDownloadSelection: MapDownloadSelectionState? = null,
    val mapDownloadProgress: MapDownloadProgressState? = null,
    
    // 第三步数据
    val taskName: String = "",
    val submissionState: TaskSubmissionState = TaskSubmissionState.Idle,
    val submissionError: String? = null,
)

data class DeviceAssignmentConfig(
    val instanceId: String,
    val deviceId: String,
    val floorId: String? = null,
)

data class DeviceInfo(
    val id: String,
    val name: String,
    val taskState: String? = null,
) {
    val isAvailableForAssignment: Boolean
        get() = isTaskStateAssignable(taskState)
}

data class ElevatorInfo(
    val deviceCode: String,
    val status: String? = null,
)

data class MapListItem(
    val mapId: String,
    val mapName: String
)

data class ProjectRegionOption(
    val id: String,
    val pathName: String,
)

@HiltViewModel
class NewTaskWizardViewModel @Inject constructor(
    navigator: AppNavigator,
    private val globalAppState: AppState,
    private val messageGateway: NewTaskMessageGateway,
    private val localMapRepository: LocalMapRepository,
    private val commonResourceRepository: CommonResourceRepository,
    private val mqttClient: PlatformMqttClient,
    private val projectIndexEditor: ProjectTaskIndexEditor,
    private val projectIndexPublisher: ProjectIndexPublisher,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val projectBundleImporter: ProjectBundleImporter,
    private val localTaskRepository: LocalTaskRepository,
    private val mutationLock: com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexMutationLock,
) : BaseViewModel(navigator, globalAppState) {

    /** 与 StartGrindingScreen 的 remember 语义一致：一次 ViewModel 生命周期只生成一次。 */
    private val taskId = createTaskId()
    private val _uiState = MutableStateFlow(
        NewTaskWizardUiState(
            taskId = taskId,
            destPoints = listOf(DestPointConfig(id = "dest_init_1")),
            taskName = "A栋-1区",
        )
    )
    val uiState: StateFlow<NewTaskWizardUiState> = _uiState.asStateFlow()
    private var localMapsById: Map<String, LocalMap> = emptyMap()
    private val deviceMapCheckJobs = mutableMapOf<String, Job>()
    private val deviceMapCheckGenerations = mutableMapOf<String, Long>()
    private var nextDeviceMapCheckGeneration = 0L
    private var mapDownloadJob: Job? = null

    init {
        viewModelScope.launch {
            val statusUpdatesStarted = messageGateway.startDeviceStatusUpdates().isSuccess
            try {
                combine(
                    globalAppState.brickForkliftDevices,
                    messageGateway.deviceStatuses,
                ) { deviceNodes, deviceStatuses ->
                    deviceNodes.mapNotNull { node ->
                        node.deviceId?.trim()?.takeIf(String::isNotEmpty)?.let { deviceId ->
                            DeviceInfo(
                                id = deviceId,
                                name = node.dictLabel.ifBlank { deviceId },
                                taskState = deviceStatuses[deviceId]?.taskState,
                            )
                        }
                    }.distinctBy(DeviceInfo::id)
                }.collect { devices ->
                    _uiState.update { state ->
                        val validIds = devices.map(DeviceInfo::id).toSet()
                        state.copy(
                            availableDevices = devices,
                            assignedDeviceConfigs = state.assignedDeviceConfigs
                                .filter { it.deviceId in validIds }
                                .distinctBy { it.deviceId },
                        )
                    }
                }
            } finally {
                if (statusUpdatesStarted) {
                    messageGateway.stopDeviceStatusUpdates()
                }
            }
        }

        viewModelScope.launch {
            globalAppState.projectTree.collect { treeState ->
                val options = treeState.roots.toLeafRegionOptions()
                _uiState.update { state ->
                    val filtered = options.filterWithMaps(localMapsById)
                    state.copy(
                        regionOptions = filtered,
                        selectedRegionId = state.selectedRegionId
                            ?.takeIf { selected -> filtered.any { it.id == selected } }
                            ?: state.currentMapId?.let { mapId -> localMapsById[mapId]?.floorId }
                            ?: filtered.firstOrNull()?.id,
                    )
                }
            }
        }
        observeLocalProjectMaps()
    }

    fun loadElevators() {
        if (_uiState.value.isElevatorLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isElevatorLoading = true, elevatorLoadError = null) }
            commonResourceRepository.getElevators(
                globalAppState.projectTree.value.projectId.orEmpty(),
                simulatedDeviceCodes = mqttClient.simulatedElevatorDeviceCodes(),
            ).fold(
                onSuccess = { resources ->
                    val elevators = resources.map {
                        ElevatorInfo(deviceCode = it.deviceCode, status = it.status)
                    }
                    _uiState.update { state ->
                        val selected = state.selectedElevatorDeviceCode
                            ?.takeIf { code -> elevators.any { it.deviceCode == code } }
                            ?: elevators.firstOrNull()?.deviceCode
                        state.copy(
                            availableElevators = elevators,
                            selectedElevatorDeviceCode = selected,
                            isElevatorLoading = false,
                            elevatorLoadError = null,
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            availableElevators = emptyList(),
                            selectedElevatorDeviceCode = null,
                            isElevatorLoading = false,
                            elevatorLoadError = error.message?.takeIf(String::isNotBlank)
                                ?: "电梯数据加载失败",
                        )
                    }
                },
            )
        }
    }

    fun setAutoAllocateElevator(autoAllocate: Boolean) {
        _uiState.update {
            it.copy(
                autoAllocateElevator = autoAllocate,
                submissionState = TaskSubmissionState.Idle,
                submissionError = null,
            )
        }
    }

    fun selectElevator(deviceCode: String) {
        _uiState.update { state ->
            if (state.availableElevators.none { it.deviceCode == deviceCode }) {
                state
            } else {
                state.copy(
                    selectedElevatorDeviceCode = deviceCode,
                    submissionState = TaskSubmissionState.Idle,
                    submissionError = null,
                )
            }
        }
    }

    /** 观察当前用户项目的地图和点位，并转换成向导使用的不可变 UI State。 */
    private fun observeLocalProjectMaps() {
        viewModelScope.launch {
            combine(globalAppState.userId, globalAppState.projectTree) { userId, tree ->
                userId to tree.projectId
            }.collectLatest { (userId, projectId) ->
                if (userId.isBlank() || projectId.isNullOrBlank()) {
                    localMapsById = emptyMap()
                    _uiState.update {
                        it.copy(
                            maps = emptyList(),
                            currentMapId = null,
                            currentMap = null,
                            regionOptions = emptyList(),
                            selectedRegionId = null,
                            startMapId = null,
                            startPointId = null,
                            pointsByMapId = emptyMap(),
                        )
                    }
                    return@collectLatest
                }
                localMapRepository.observeMaps(userId, projectId).collectLatest { maps ->
                    localMapsById = maps.associateBy(LocalMap::mapId)
                    if (maps.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                maps = emptyList(),
                                currentMapId = null,
                                currentMap = null,
                                regionOptions = emptyList(),
                                selectedRegionId = null,
                                availablePoints = emptyList(),
                                mapPoints = emptyList(),
                                startMapId = null,
                                startPointId = null,
                                pointsByMapId = emptyMap(),
                            )
                        }
                        return@collectLatest
                    }
                    val pointFlows = maps.map { map ->
                        localMapRepository.observePoints(userId, projectId, map.mapId)
                            .map { points -> map to points }
                    }
                    combine(pointFlows) { values -> values.toList() }.collectLatest { mapPoints ->
                        val pointsByMapId = withContext(Dispatchers.IO) {
                            mapPoints.associate { (map, points) ->
                                val (previewWidth, previewHeight) = map.previewSize()
                                map.mapId to points
                                    .filter { it.enabled && it.type in TASK_POINT_TYPES }
                                    .map { it.toPointItem(map, previewWidth, previewHeight) }
                            }
                        }
                        val currentMapId = _uiState.value.currentMapId
                            ?.takeIf(localMapsById::containsKey)
                            ?: maps.first().mapId
                        val shouldLoadPreview = currentMapId != _uiState.value.currentMapId ||
                            _uiState.value.mapPreviewBytes == null
                        val filteredRegionOptions = globalAppState.projectTree.value.roots.toLeafRegionOptions()
                            .filterWithMaps(localMapsById)
                        val targetRegionId = localMapsById[currentMapId]?.floorId
                            ?: filteredRegionOptions.firstOrNull()?.id

                        _uiState.update { state ->
                            val validStartMapId = state.startMapId?.takeIf(pointsByMapId::containsKey)
                            state.copy(
                                maps = maps.map { map -> MapListItem(map.mapId, map.mapName) },
                                regionOptions = filteredRegionOptions,
                                selectedRegionId = targetRegionId,
                                currentMapId = currentMapId,
                                currentMap = localMapsById[currentMapId],
                                pointsByMapId = pointsByMapId,
                                availablePoints = pointsByMapId[currentMapId].orEmpty()
                                    .filter { point -> point.type == POINT_TYPE_LOADING },
                                mapPoints = pointsByMapId[currentMapId].orEmpty(),
                                startMapId = validStartMapId,
                                startPointId = state.startPointId?.takeIf { id ->
                                    validStartMapId?.let(pointsByMapId::get).orEmpty().any { point ->
                                        point.id == id && point.type == POINT_TYPE_LOADING
                                    }
                                },
                                destPoints = state.destPoints.map { config ->
                                    when {
                                        config.mapId !in pointsByMapId -> config.copy(mapId = "", pointId = "")
                                        pointsByMapId[config.mapId].orEmpty().none { point ->
                                            point.id == config.pointId && point.type == POINT_TYPE_UNLOADING
                                        } -> config.copy(pointId = "")
                                        else -> config
                                    }
                                },
                            ).withRouteDerivedState()
                        }
                        if (shouldLoadPreview) loadMapPreview(currentMapId)
                    }
                }
            }
        }
    }

    /**
     * 切换当前装货点地图并从本地文件读取缩略图。
     *
     * @param mapId 需要展示的项目地图 ID。
     */
    fun selectMap(mapId: String) {
        selectMap(
            mapId = mapId,
            clearStartSelection = _uiState.value.currentStep == WizardStep.SelectPoints,
        )
    }

    private fun selectMap(mapId: String, clearStartSelection: Boolean) {
        if (_uiState.value.currentMapId == mapId) return
        val targetFloorId = localMapsById[mapId]?.floorId
        _uiState.update {
            it.copy(
                currentMapId = mapId,
                currentMap = localMapsById[mapId],
                selectedRegionId = targetFloorId ?: it.selectedRegionId,
                mapPreviewBytes = null,
                currentRoadNetwork = null,
                currentControlRegions = emptyList(),
                availablePoints = it.pointsByMapId[mapId].orEmpty().filter { point -> point.type == POINT_TYPE_LOADING },
                mapPoints = it.pointsByMapId[mapId].orEmpty(),
                startMapId = if (clearStartSelection) null else it.startMapId,
                startPointId = if (clearStartSelection) null else it.startPointId,
                isMapPreviewLoading = true,
                submissionState = TaskSubmissionState.Idle,
                submissionError = null,
            ).withRouteDerivedState()
        }
        loadMapPreview(mapId)
    }

    /**
     * 在 IO 线程读取地图缩略图，并只向仍选中该地图的状态写回结果。
     *
     * @param mapId 需要读取缩略图的地图 ID。
     */
    private fun loadMapPreview(mapId: String) {
        val userId = globalAppState.userId.value
        val projectId = globalAppState.projectTree.value.projectId
        viewModelScope.launch {
            val previewBytes = withContext(Dispatchers.IO) {
                localMapsById[mapId]?.previewRawLocalPath?.let { path ->
                    runCatching { File(path).takeIf(File::isFile)?.readBytes() }.getOrNull()
                }
            }
            val roadNetwork = if (!userId.isNullOrBlank() && !projectId.isNullOrBlank()) {
                localMapRepository.getRoadNetwork(userId, projectId, mapId)
            } else null
            val regions = if (!userId.isNullOrBlank() && !projectId.isNullOrBlank()) {
                localMapRepository.getRegions(userId, projectId, mapId)
            } else emptyList()

            _uiState.update {
                if (it.currentMapId == mapId) {
                    it.copy(
                        currentMap = localMapsById[mapId],
                        mapPreviewBytes = previewBytes,
                        currentRoadNetwork = roadNetwork,
                        currentControlRegions = regions,
                        isMapPreviewLoading = false
                    )
                } else it
            }
        }
    }

    fun selectRegion(regionId: String) {
        if (_uiState.value.regionOptions.none { it.id == regionId }) return
        val targetMap = localMapsById.values
            .filter { it.floorId == regionId }
            .minByOrNull { it.mapOrder }
        if (targetMap != null) {
            selectMap(targetMap.mapId)
        } else {
            _uiState.update { it.copy(selectedRegionId = regionId) }
        }
    }

    fun addDeviceAssignment() {
        if (_uiState.value.mapDownloadProgress != null) return
        var addedDeviceId: String? = null
        _uiState.update { state ->
            val assignedIds = state.assignedDeviceConfigs.map { it.deviceId }.toSet()
            val availableDev = state.availableDevices.firstOrNull {
                it.isAvailableForAssignment && it.id !in assignedIds
            }
                ?: return@update state
            val newConfig = DeviceAssignmentConfig(
                instanceId = UUID.randomUUID().toString(),
                deviceId = availableDev.id,
                floorId = null
            )
            addedDeviceId = newConfig.deviceId
            state.copy(assignedDeviceConfigs = state.assignedDeviceConfigs + newConfig)
        }
        addedDeviceId?.let(::checkDeviceMaps)
    }

    fun updateDeviceAssignmentDevice(instanceId: String, newDeviceId: String) {
        if (_uiState.value.mapDownloadProgress != null) return
        var oldDeviceId: String? = null
        var changed = false
        _uiState.update { state ->
            if (state.availableDevices.none { it.id == newDeviceId && it.isAvailableForAssignment }) {
                return@update state
            }
            if (state.assignedDeviceConfigs.any { it.instanceId != instanceId && it.deviceId == newDeviceId }) {
                return@update state
            }
            oldDeviceId = state.assignedDeviceConfigs.firstOrNull { it.instanceId == instanceId }?.deviceId
            if (oldDeviceId == null || oldDeviceId == newDeviceId) return@update state
            val updated = state.assignedDeviceConfigs.map { item ->
                if (item.instanceId == instanceId) item.copy(deviceId = newDeviceId) else item
            }
            changed = true
            state.copy(
                assignedDeviceConfigs = updated,
                deviceMapCheckStates = state.deviceMapCheckStates - oldDeviceId.orEmpty(),
            )
        }
        if (changed) {
            oldDeviceId?.let {
                deviceMapCheckJobs.remove(it)?.cancel()
                deviceMapCheckGenerations.remove(it)
            }
            checkDeviceMaps(newDeviceId)
        }
    }

    fun updateDeviceAssignmentFloor(instanceId: String, floorId: String?) {
        if (_uiState.value.mapDownloadProgress != null) return
        _uiState.update { state ->
            val updated = state.assignedDeviceConfigs.map { item ->
                if (item.instanceId == instanceId) item.copy(floorId = floorId) else item
            }
            state.copy(assignedDeviceConfigs = updated)
        }
    }

    fun removeDeviceAssignment(instanceId: String) {
        if (_uiState.value.mapDownloadProgress != null) return
        var removedDeviceId: String? = null
        _uiState.update { state ->
            removedDeviceId = state.assignedDeviceConfigs.firstOrNull { it.instanceId == instanceId }?.deviceId
            val updated = state.assignedDeviceConfigs.filterNot { it.instanceId == instanceId }
            state.copy(
                assignedDeviceConfigs = updated,
                deviceMapCheckStates = state.deviceMapCheckStates - removedDeviceId.orEmpty(),
                mapDownloadSelection = null,
            )
        }
        removedDeviceId?.let {
            deviceMapCheckJobs.remove(it)?.cancel()
            deviceMapCheckGenerations.remove(it)
        }
    }

    fun retryDeviceMapCheck(deviceId: String) {
        if (_uiState.value.mapDownloadProgress == null) checkDeviceMaps(deviceId)
    }

    fun requestDeviceMapDownload(deviceId: String) {
        val state = _uiState.value
        if (state.mapDownloadProgress != null) return
        if (state.deviceMapCheckStates[deviceId] !is DeviceMapCheckState.Missing) return
        val candidates = state.assignedDeviceConfigs.map(DeviceAssignmentConfig::deviceId)
            .filter { state.deviceMapCheckStates[it] is DeviceMapCheckState.Missing }
            .distinct()
        if (candidates.size <= 1) {
            startMapDownload(setOf(deviceId))
        } else {
            _uiState.update {
                it.copy(
                    mapDownloadSelection = MapDownloadSelectionState(
                        candidateDeviceIds = candidates,
                        selectedDeviceIds = candidates.toSet(),
                    ),
                )
            }
        }
    }

    fun toggleMapDownloadDevice(deviceId: String) {
        _uiState.update { state ->
            val selection = state.mapDownloadSelection ?: return@update state
            if (deviceId !in selection.candidateDeviceIds) return@update state
            val selected = if (deviceId in selection.selectedDeviceIds) {
                selection.selectedDeviceIds - deviceId
            } else {
                selection.selectedDeviceIds + deviceId
            }
            state.copy(mapDownloadSelection = selection.copy(selectedDeviceIds = selected))
        }
    }

    fun dismissMapDownloadSelection() {
        if (_uiState.value.mapDownloadProgress == null) {
            _uiState.update { it.copy(mapDownloadSelection = null) }
        }
    }

    fun confirmMapDownloadSelection() {
        val selected = _uiState.value.mapDownloadSelection?.selectedDeviceIds.orEmpty()
        if (selected.isNotEmpty()) startMapDownload(selected)
    }

    private fun refreshAssignedDeviceMapChecks() {
        _uiState.value.assignedDeviceConfigs
            .map(DeviceAssignmentConfig::deviceId)
            .distinct()
            .forEach(::checkDeviceMaps)
    }

    private fun checkDeviceMaps(deviceId: String) {
        val requiredMapIds = _uiState.value.requiredTaskMapIds()
        if (deviceId.isBlank() || requiredMapIds.isEmpty()) return
        deviceMapCheckJobs.remove(deviceId)?.cancel()
        val generation = ++nextDeviceMapCheckGeneration
        deviceMapCheckGenerations[deviceId] = generation
        _uiState.update { state ->
            if (state.assignedDeviceConfigs.none { it.deviceId == deviceId }) state
            else state.copy(
                deviceMapCheckStates = state.deviceMapCheckStates +
                    (deviceId to DeviceMapCheckState.Checking),
            )
        }
        deviceMapCheckJobs[deviceId] = viewModelScope.launch {
            val result = messageGateway.requestDeviceLocalMapIds(deviceId)
            if (
                deviceMapCheckGenerations[deviceId] != generation ||
                _uiState.value.assignedDeviceConfigs.none { it.deviceId == deviceId } ||
                _uiState.value.requiredTaskMapIds() != requiredMapIds
            ) return@launch
            _uiState.update { state ->
                val checkState = result.fold(
                    onSuccess = { localMapIds ->
                        val missing = requiredMapIds - localMapIds
                        if (missing.isEmpty()) DeviceMapCheckState.Ready
                        else DeviceMapCheckState.Missing(missing)
                    },
                    onFailure = { error ->
                        DeviceMapCheckState.Failed(error.message ?: "设备地图检测失败")
                    },
                )
                state.copy(deviceMapCheckStates = state.deviceMapCheckStates + (deviceId to checkState))
            }
            if (deviceMapCheckGenerations[deviceId] == generation) {
                deviceMapCheckJobs.remove(deviceId)
                deviceMapCheckGenerations.remove(deviceId)
            }
        }
    }

    private fun startMapDownload(deviceIds: Set<String>) {
        if (mapDownloadJob?.isActive == true) return
        val state = _uiState.value
        val queue = state.buildMapDownloadQueue(deviceIds)
        if (queue.isEmpty()) return

        _uiState.update {
            it.copy(
                mapDownloadSelection = null,
                mapDownloadProgress = MapDownloadProgressState(
                    completedItems = 0,
                    totalItems = queue.size,
                    overallPercent = null,
                ),
            )
        }
        mapDownloadJob = viewModelScope.launch {
            val failedDevices = linkedSetOf<String>()
            queue.forEachIndexed { index, (deviceId, mapIds) ->
                updateMapDownloadProgress(index, queue.size, 0)
                try {
                    messageGateway.downloadMapsToDevice(deviceId, mapIds).getOrThrow()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    failedDevices += deviceId
                }
                updateMapDownloadProgress(index + 1, queue.size, 0)
            }
            _uiState.update { it.copy(mapDownloadProgress = null) }
            deviceIds.forEach(::checkDeviceMaps)
            if (failedDevices.isNotEmpty()) {
                val names = _uiState.value.availableDevices
                    .filter { it.id in failedDevices }
                    .joinToString("、") { it.name }
                    .ifBlank { failedDevices.joinToString("、") }
                ToastUtils.show("$names：地图下载失败")
            }
            mapDownloadJob = null
        }
    }

    private fun updateMapDownloadProgress(completedItems: Int, totalItems: Int, itemPercent: Int) {
        val overall = calculateMapDownloadPercent(completedItems, totalItems, itemPercent)
        _uiState.update {
            it.copy(
                mapDownloadProgress = MapDownloadProgressState(
                    completedItems = completedItems.coerceAtMost(totalItems),
                    totalItems = totalItems,
                    overallPercent = overall,
                ),
            )
        }
    }

    fun setStartPoint(pointId: String?) {
        _uiState.update {
            val validPointId = pointId?.takeIf { id ->
                it.availablePoints.any { point -> point.id == id && point.type == POINT_TYPE_LOADING }
            }
            it.copy(
                startMapId = if (validPointId == null) null else it.currentMapId,
                startPointId = validPointId,
                submissionState = TaskSubmissionState.Idle,
                submissionError = null,
            ).withRouteDerivedState()
        }
    }

    fun addDestPoint() {
        val currentList = _uiState.value.destPoints.toMutableList()
        val newId = "dest_${System.currentTimeMillis()}"
        currentList.add(DestPointConfig(id = newId))
        _uiState.update { it.copy(destPoints = currentList).withRouteDerivedState() }
    }

    fun removeDestPoint(configId: String) {
        val currentList = _uiState.value.destPoints.filterNot { it.id == configId }
        _uiState.update { it.copy(destPoints = currentList).withRouteDerivedState() }
    }

    fun updateDestPointConfig(configId: String, mapId: String, pointId: String, count: Int) {
        val currentList = _uiState.value.destPoints.map { config ->
            if (config.id == configId) {
                if (mapId != config.mapId) DestPointConfig(config.id, mapId, pointId, count)
                else config.copy(pointId = pointId, count = count)
            } else {
                config
            }
        }
        _uiState.update {
            it.copy(
                destPoints = currentList,
                submissionState = TaskSubmissionState.Idle,
                submissionError = null,
            ).withRouteDerivedState()
        }
    }

    /**
     * 获取指定地图可作为任务终点的卸货点。
     *
     * @param mapId 目标地图 ID。
     */
    fun getPointsForMap(mapId: String): List<PointItem> =
        _uiState.value.pointsByMapId[mapId].orEmpty().filter { it.type == POINT_TYPE_UNLOADING }

    fun updateWaypoints(configId: String, returning: Boolean, ids: List<String>, stopIds: List<String>) {
        _uiState.update { state ->
            state.copy(destPoints = state.destPoints.map { item ->
                when {
                    item.id != configId -> item
                    returning -> item.copy(returnWaypointIds = ids, returnStopWaypointIds = ids.filter { it in stopIds })
                    else -> item.copy(outboundWaypointIds = ids, outboundStopWaypointIds = ids.filter { it in stopIds })
                }
            })
        }
    }

    fun updateTaskName(name: String) {
        _uiState.update { it.copy(taskName = name, submissionState = TaskSubmissionState.Idle, submissionError = null) }
    }

    fun toNextStep() {
        val state = _uiState.value
        when (state.currentStep) {
            WizardStep.SelectPoints -> {
                validatePointSelection(state)?.let {
                    ToastUtils.show(it)
                    return
                }
                _uiState.update { it.copy(currentStep = WizardStep.SelectDevices) }
                if (state.isCrossFloor) {
                    loadElevators()
                }
                refreshAssignedDeviceMapChecks()
            }
            WizardStep.SelectDevices -> {
                validateDeviceAssignmentSelection(state, requireExitPoints = true)?.let {
                    ToastUtils.show(it)
                    return
                }
                _uiState.update { it.copy(currentStep = WizardStep.Preview) }
            }
            WizardStep.Preview -> {
                // 已经在最后一步，应该点击“保存”
            }
        }
    }

    fun toPreviousStep() {
        val state = _uiState.value
        val prev = when (state.currentStep) {
            WizardStep.SelectPoints -> WizardStep.SelectPoints
            WizardStep.SelectDevices -> WizardStep.SelectPoints
            WizardStep.Preview -> WizardStep.SelectDevices
        }
        _uiState.update { it.copy(currentStep = prev) }
        if (state.currentStep == WizardStep.SelectDevices) {
            state.startMapId
                ?.takeIf { it != state.currentMapId }
                ?.let { selectMap(it, clearStartSelection = false) }
        }
    }

    fun saveAndPublishTask() {
        val state = _uiState.value
        if (state.submissionState == TaskSubmissionState.Submitting) return
        val validationMessage = validatePointSelection(state) ?: validateDeviceAssignmentSelection(state, requireExitPoints = true)
        if (validationMessage != null) {
            _uiState.update {
                it.copy(submissionState = TaskSubmissionState.Failure, submissionError = validationMessage)
            }
            ToastUtils.show(validationMessage)
            return
        }

        val startMapId = checkNotNull(state.startMapId)
        val loadingPointId = checkNotNull(state.startPointId)

        val loadingPointsDef = listOf(
            TaskLoadingPointDefinition(pointId = loadingPointId, mapId = startMapId)
        )
        val unloadingPointsDef = state.destPoints.map { config ->
            TaskUnloadingPointDefinition(
                pointId = config.pointId, mapId = config.mapId, repeat = config.count,
                outboundWaypointIds = config.outboundWaypointIds,
                returnWaypointIds = config.returnWaypointIds,
                outboundStopWaypointIds = config.outboundStopWaypointIds,
                returnStopWaypointIds = config.returnStopWaypointIds,
            )
        }
        val parkingPointsDef = resolveTaskParkingPoints(state, requireExitPoints = true).getOrThrow()

        val projectId = globalAppState.projectTree.value.projectId.orEmpty()
        val userId = globalAppState.userId.value
        val token = globalAppState.auth.value?.token.orEmpty()

        if (projectId.isBlank() || userId.isBlank()) {
            ToastUtils.show("当前未选择关联项目或未登录")
            return
        }

        val taskDef = ProjectTaskDefinition(
            projectId = projectId,
            taskId = taskId,
            loadingPoints = loadingPointsDef,
            unloadingPoints = unloadingPointsDef,
            parkingPoints = parkingPointsDef,
            runSpeed = 0.1,
        )

        val assignedDeviceIds = state.assignedDeviceConfigs.map { it.deviceId }.distinct()
        val deviceFloorAssignments = state.assignedDeviceConfigs.associate { config ->
            config.deviceId to checkNotNull(config.floorId)
        }

        val jsonInstance = Json { prettyPrint = true }
        val now = System.currentTimeMillis()
        val androidTaskItem = AndroidTaskItemDefinition(
            taskId = taskId,
            devices = assignedDeviceIds,
            startTime = now,
            endTime = 0L,
            status = "执行中",
        )
        val taskEntity = TaskEntity(
            userId = userId,
            projectId = projectId,
            taskId = taskId,
            devicesJson = jsonInstance.encodeToString(assignedDeviceIds),
            runSpeed = 0.1,
            loadingPointsJson = jsonInstance.encodeToString(loadingPointsDef),
            unloadingPointsJson = jsonInstance.encodeToString(unloadingPointsDef),
            parkingPointsJson = jsonInstance.encodeToString(parkingPointsDef),
            startTime = now,
            endTime = 0L,
            status = "执行中",
            createdAt = now,
        )

        viewModelScope.launch {
            val totalStartedAt = SystemClock.elapsedRealtime()
            _uiState.update {
                it.copy(submissionState = TaskSubmissionState.Submitting, submissionError = null)
            }
            var workspace: File? = null
            runCatching {
                require(token.isNotBlank()) { "登录凭证为空，无法同步最新任务索引" }
                // 任务创建与删除、日志回写、项目同步共用项目锁，保护完整的索引读改写流程。
                // 必须在 prepareTaskWorkspace 前获取：若两个操作都先读旧快照，即便上传串行，
                // 后上传的整份索引仍可能覆盖另一个操作刚新增或删除的任务。
                mutationLock.withProjectLock(projectId) {
                    // 使用独立工作区，并从云端刷新两个任务索引；本地包只作为其他资源的基线。
                    // 本次只合并当前 taskId，不能直接拿页面打开时的缓存重写整个任务集合。
                    val prepared = measureTaskSaveStep("prepareTaskWorkspace") {
                        workspaceRepository.prepareTaskWorkspace(
                            userId = userId,
                            token = token,
                            projectId = projectId,
                            workspaceKey = taskId,
                        ).getOrThrow()
                    }
                    workspace = prepared.directory
                    measureTaskSaveStep("preflightTaskRoutes") {
                        messageGateway.preflightTask(assignedDeviceIds.toSet(), taskDef).getOrThrow()
                    }
                    val indexFile = measureTaskSaveStep("mergeTaskIndex") {
                        projectIndexEditor.mergeTaskAndWrite(workspace!!, taskDef).getOrThrow()
                    }
                    val androidIndexFile = measureTaskSaveStep("mergeAndroidTaskIndex") {
                        projectIndexEditor.mergeAndroidTaskAndWrite(
                            workspaceRoot = workspace!!,
                            projectId = projectId,
                            androidTaskItem = androidTaskItem,
                        ).getOrThrow()
                    }
                    // 两份索引没有上传依赖：project_index 供嵌入式执行，Android/task_index 仅供
                    // Android 任务记录展示。并行覆盖上传并等待双方完成，缩短发布阶段耗时。
                    // 普通失败不会取消另一请求；两份索引不是服务端原子事务，任一失败都停止后续本地提交。
                    measureTaskSaveStep("publishTaskIndexes") {
                        publishTaskIndexesConcurrently(
                            publishAndroidTaskIndex = {
                                measureTaskSaveStep("publishAndroidTaskIndex") {
                                    projectIndexPublisher.publishAndroidTaskIndex(
                                        token,
                                        projectId,
                                        prepared.projectFolderId,
                                        prepared.androidFolderId,
                                        androidIndexFile,
                                    ).getOrThrow()
                                }
                            },
                            publishProjectIndex = {
                                measureTaskSaveStep("publishProjectIndex") {
                                    projectIndexPublisher.publish(
                                        token,
                                        projectId,
                                        prepared.projectFolderId,
                                        indexFile,
                                        verifyLegacyReceipt = true,
                                    ).getOrThrow()
                                }
                            },
                        )
                    }
                    // 两份索引都通过发布验证后，才复制为正式包并通过现有导入器更新本地数据。
                    // 导入失败时云端可能已提交，不能将“保存失败”理解为服务器完全没有这个任务。
                    val officialDir = measureTaskSaveStep("promoteWorkspace") {
                        workspaceRepository.promote(userId, projectId, workspace!!).getOrThrow()
                    }
                    measureTaskSaveStep("importProjectBundle") {
                        projectBundleImporter.importProjectBundle(userId, projectId, officialDir).getOrThrow()
                    }
                    // 旧版本回收属于提交后的维护，普通清理异常只记警告；
                    // 不因磁盘上多留一份旧缓存而撤销已经完成的索引发布和导入。
                    runCatching {
                        workspaceRepository.cleanupObsoleteFormalVersions(
                            userId = userId,
                            projectId = projectId,
                            activeRoot = officialDir,
                        )
                    }.onSuccess { warnings ->
                        if (warnings.isNotEmpty()) {
                            LogUtils.w(
                                "NewTaskWizardViewModel",
                                "任务保存成功，但旧项目版本清理失败：${warnings.joinToString()}",
                            )
                        }
                    }.onFailure { cleanupError ->
                        if (cleanupError is CancellationException) throw cleanupError
                        LogUtils.w(
                            "NewTaskWizardViewModel",
                            "任务保存成功，但旧项目版本清理异常：${cleanupError.message.orEmpty()}",
                        )
                    }
                    // 整包导入会合并已有任务元数据，这里再保存本次创建时组装的完整实体。
                    // 必须仍在同一个锁内：若先释放锁再保存，删除可能已经移除了它，
                    // 随后的单条保存就会把已删除记录重新插回 Room。
                    measureTaskSaveStep("saveLocalTask") {
                        localTaskRepository.saveTask(taskEntity).getOrThrow()
                    }
                }

                // 索引和本地记录提交完成后释放项目锁，再启动任务 ID 同步并后台投递设备楼层。
                // 保存流程只等待任务 ID 回复；楼层发布由应用级作用域继续执行，失败不影响保存结果。
                // 设备同步失败不会回滚已保存的任务记录；设备执行结果与索引提交是不同阶段。
                val synchronizeResult = measureTaskSaveStep("synchronizeDevices") {
                    synchronizeTaskAndDispatchDeviceFloors(
                        assignments = deviceFloorAssignments,
                        taskId = taskId,
                        synchronizeTask = messageGateway::synchronizeTask,
                        dispatchFloors = messageGateway::dispatchDeviceFloors,
                    )
                }
                check(synchronizeResult.isSuccess) {
                    synchronizeResult.exceptionOrNull()?.message?.takeIf(String::isNotBlank)
                        ?: "任务同步失败"
                }
            }.onSuccess {
                workspaceRepository.discard(workspace)
                _uiState.update { it.copy(submissionState = TaskSubmissionState.Success, submissionError = null) }
                ToastUtils.show("任务保存成功")

                navigator.navigateBack()
            }.onFailure { error ->
                workspaceRepository.discard(workspace)
                val isTimeout = error.isTimeoutException()
                val message = if (isTimeout) "任务保存超时" else (error.message?.takeIf(String::isNotBlank) ?: "任务保存失败")
                _uiState.update {
                    it.copy(submissionState = TaskSubmissionState.Failure, submissionError = message)
                }
                ToastUtils.show(if (isTimeout) "任务保存超时" else "任务保存失败：$message")
            }
            if (BuildConfig.DEBUG) {
                LogUtils.d(
                    TASK_SAVE_TAG,
                    "total cost=${SystemClock.elapsedRealtime() - totalStartedAt}ms " +
                        "success=${_uiState.value.submissionState == TaskSubmissionState.Success}",
                )
            }
        }
    }

    fun cancelAndExit() {
        viewModelScope.launch {
            navigator.navigateBack()
        }
    }

    fun setEmergencyStop() {
        viewModelScope.launch {
            messageGateway.emergencyStop().fold(
                onSuccess = { ToastUtils.show("急停命令已向全部设备下发") },
                onFailure = { error ->
                    ToastUtils.show(error.message?.takeIf(String::isNotBlank) ?: "急停命令发送失败")
                },
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
    }

    private companion object {
        const val TASK_SAVE_TAG = "TaskSaveTiming"
        const val POINT_TYPE_LOADING = "loading"
        const val POINT_TYPE_UNLOADING = "unloading"
        const val POINT_TYPE_ELEVATOR = "elevator"
        const val POINT_TYPE_PARKING = "parking"
        val TASK_POINT_TYPES = setOf(
            POINT_TYPE_LOADING,
            POINT_TYPE_UNLOADING,
            POINT_TYPE_ELEVATOR,
            POINT_TYPE_PARKING,
            "waypoint",
            "elevator_exit",
        )
    }
}

private suspend fun <T> measureTaskSaveStep(step: String, block: suspend () -> T): T {
    val startedAt = SystemClock.elapsedRealtime()
    return try {
        block()
    } finally {
        if (BuildConfig.DEBUG) {
            LogUtils.d(TASK_SAVE_LOG_TAG, "$step cost=${SystemClock.elapsedRealtime() - startedAt}ms")
        }
    }
}

private const val TASK_SAVE_LOG_TAG = "TaskSaveTiming"

private val ASSIGNABLE_TASK_STATES = setOf("idle", "stopped", "completed", "error")

internal fun isTaskStateAssignable(taskState: String?): Boolean =
    taskState in ASSIGNABLE_TASK_STATES

internal suspend fun synchronizeTaskAndDispatchDeviceFloors(
    assignments: Map<String, String>,
    taskId: String,
    synchronizeTask: suspend (Set<String>, String) -> Result<Unit>,
    dispatchFloors: (Map<String, String>) -> Unit,
): Result<Unit> = coroutineScope {
    val taskSynchronization = async(start = CoroutineStart.UNDISPATCHED) {
        synchronizeTask(assignments.keys, taskId)
    }
    dispatchFloors(assignments)
    taskSynchronization.await()
}

/**
 * 并行发布 Android 展示索引与嵌入式执行索引，并等待两个普通结果全部返回。
 *
 * 普通失败由子任务转换为 [Result]，避免提前取消另一份索引上传；外部取消仍立即传播。
 * 两边均失败时优先抛出影响嵌入式执行的 project_index 发布异常。
 */
internal suspend fun publishTaskIndexesConcurrently(
    publishAndroidTaskIndex: suspend () -> Unit,
    publishProjectIndex: suspend () -> Unit,
): Unit = supervisorScope {
    val androidResult = async {
        runCatching { publishAndroidTaskIndex() }
            .onFailure { if (it is CancellationException) throw it }
    }
    val projectResult = async {
        runCatching { publishProjectIndex() }
            .onFailure { if (it is CancellationException) throw it }
    }

    val androidPublication = androidResult.await()
    val projectPublication = projectResult.await()
    projectPublication.getOrThrow()
    androidPublication.getOrThrow()
}

/** 根据装货地图和卸货地图推导跨楼层状态。 */
internal fun NewTaskWizardUiState.withRouteDerivedState(): NewTaskWizardUiState {
    val involvedMapIds = requiredTaskMapIds()
    val crossFloor = startMapId != null && involvedMapIds.any { it != startMapId }
    return copy(isCrossFloor = crossFloor)
}

/** 任务涉及的起点和全部终点地图，保持首次出现顺序并去重。 */
internal fun NewTaskWizardUiState.requiredTaskMapIds(): Set<String> = buildSet {
    startMapId?.takeIf(String::isNotBlank)?.let(::add)
    destPoints.map(DestPointConfig::mapId).filter(String::isNotBlank).forEach(::add)
}

internal fun NewTaskWizardUiState.buildMapDownloadQueue(
    deviceIds: Set<String>,
): List<Pair<String, Set<String>>> = assignedDeviceConfigs
    .map(DeviceAssignmentConfig::deviceId)
    .filter(deviceIds::contains)
    .distinct()
    .mapNotNull { deviceId ->
        val missingMapIds = (deviceMapCheckStates[deviceId] as? DeviceMapCheckState.Missing)
            ?.mapIds.orEmpty()
        missingMapIds.takeIf { it.isNotEmpty() }?.let { deviceId to it }
    }

internal fun calculateMapDownloadPercent(
    completedItems: Int,
    totalItems: Int,
    itemPercent: Int,
): Int? = if (totalItems > 0) {
    ((completedItems * 100 + itemPercent.coerceIn(0, 100)) / totalItems).coerceIn(0, 100)
} else null

/** 校验装货点、卸货点和次数均来自当前已启用的本地点位快照。 */
private fun validatePointSelection(state: NewTaskWizardUiState): String? {
    val startMapId = state.startMapId ?: return "请选择起始地图"
    if (state.pointsByMapId[startMapId].orEmpty().none {
            it.id == state.startPointId && it.type == "loading"
        }
    ) return "请选择有效的装货点"
    if (state.destPoints.isEmpty()) return "请至少添加一个卸货点"
    state.destPoints.forEach { config ->
        if (config.count <= 0) return "卸货点循环次数必须大于 0"
        if (state.pointsByMapId[config.mapId].orEmpty().none {
                it.id == config.pointId && it.type == "unloading"
            }
        ) return "请完整配置每一个有效卸货点"
        val allowed = listOf(startMapId, config.mapId).distinct()
            .flatMap { state.pointsByMapId[it].orEmpty().filter { point -> point.type == "waypoint" } }
            .map { it.id }.toSet()
        if ((config.outboundWaypointIds + config.returnWaypointIds).any { it !in allowed }) {
            return "途经点已变更，请在路线中重新选择"
        }
    }
    return null
}

/** 检查第二步设备指派与楼层选择：必须指派至少 1 台设备，且所有指派设备必须指定有效楼层。 */
internal fun validateDeviceAssignmentSelection(
    state: NewTaskWizardUiState,
    requireExitPoints: Boolean = false,
): String? {
    if (state.assignedDeviceConfigs.isEmpty()) {
        return "请至少指派一台设备"
    }
    val availableIds = state.availableDevices.map(DeviceInfo::id).toSet()
    if (state.assignedDeviceConfigs.any { it.deviceId !in availableIds }) {
        return "指派设备已不属于当前项目"
    }
    if (state.assignedDeviceConfigs.map { it.deviceId }.distinct().size != state.assignedDeviceConfigs.size) {
        return "同一设备不能重复指派"
    }
    if (state.assignedDeviceConfigs.any { it.floorId.isNullOrBlank() }) {
        return "请为设备指定所处楼层"
    }
    if (state.isCrossFloor &&
        !state.autoAllocateElevator &&
        state.availableElevators.none { it.deviceCode == state.selectedElevatorDeviceCode }
    ) {
        return "请选择有效电梯"
    }
    if (state.mapDownloadProgress != null) return "设备地图正在下载，请稍候"
    state.assignedDeviceConfigs.forEach { assignment ->
        when (state.deviceMapCheckStates[assignment.deviceId]) {
            null, DeviceMapCheckState.Checking -> return "正在检测设备地图，请稍候"
            is DeviceMapCheckState.Failed -> return "设备地图检测失败，请重试"
            is DeviceMapCheckState.Missing -> return "请先为所选设备下载任务地图"
            DeviceMapCheckState.Ready -> Unit
        }
    }
    return resolveTaskParkingPoints(state, requireExitPoints).exceptionOrNull()?.message
}

/** 为本次路线涉及的每张地图解析泊车点→电梯点→电梯设备关系。 */
internal fun resolveTaskParkingPoints(
    state: NewTaskWizardUiState,
    requireExitPoints: Boolean = false,
): Result<List<TaskParkingPointDefinition>> = runCatching {
    if (!state.isCrossFloor) return@runCatching emptyList()

    val selectedElevatorDeviceCode = if (state.autoAllocateElevator) {
        null
    } else {
        state.selectedElevatorDeviceCode.also { selected ->
            require(state.availableElevators.any { it.deviceCode == selected }) {
                "请选择有效电梯"
            }
        }
    }

    if (requireExitPoints) {
        val maps = listOfNotNull(state.startMapId) +
            state.destPoints.map { it.mapId }.filter { it != state.startMapId }.distinct()
        val byMap = maps.associateWith { mapId ->
            val mapName = state.maps.firstOrNull { it.mapId == mapId }?.mapName ?: mapId
            val points = state.pointsByMapId[mapId].orEmpty()
            points.filter { it.type == "elevator" }.flatMap { cabin ->
                val parking = points.filter { it.type == "parking" && it.elevatorPointId == cabin.id }
                val exits = points.filter { it.type == "elevator_exit" && it.elevatorPointId == cabin.id }
                if (cabin.elevatorDeviceCode.isBlank() || parking.size != 1 || exits.size != 1) emptyList()
                else listOf(TaskParkingPointDefinition(mapId, parking.single().id, cabin.id,
                    cabin.elevatorDeviceCode, exits.single().id))
            }.filter { selectedElevatorDeviceCode == null || it.elevatorDeviceCode == selectedElevatorDeviceCode }
                .groupBy { it.elevatorDeviceCode }
                .mapNotNull { (code, bindings) -> bindings.singleOrNull()?.let { code to it } }
                .toMap()
                .also { require(it.isNotEmpty()) {
                    "$mapName 缺少一组完整的梯前、梯内、出梯点，或同一电梯有多组点"
                } }
        }
        val common = byMap.values.map { it.keys }.reduce { left, right -> left.intersect(right) }
        require(common.isNotEmpty()) { "去程与返程涉及的地图没有共同配置的电梯" }
        require(common.size == 1) { "有多台电梯可用，请关闭自动分配并选择一台" }
        return@runCatching byMap.values.map { it.getValue(common.single()) }
    }

    state.requiredTaskMapIds().flatMap { mapId ->
        val mapName = state.maps.firstOrNull { it.mapId == mapId }?.mapName ?: mapId
        val mapPoints = state.pointsByMapId[mapId].orEmpty()
        val parkingPoints = mapPoints.filter { it.type == "parking" }
        require(parkingPoints.isNotEmpty()) { "地图 $mapName 没有可用泊车点" }

        val resolvedParkingPoints = parkingPoints.map { parkingPoint ->
            require(parkingPoint.elevatorPointId.isNotBlank()) {
                "泊车点 ${parkingPoint.name} 未关联电梯点"
            }
            val elevatorPoint = mapPoints.firstOrNull { point ->
                point.id == parkingPoint.elevatorPointId
            } ?: run {
                val referencedPoint = state.pointsByMapId.values
                    .asSequence()
                    .flatten()
                    .firstOrNull { point -> point.id == parkingPoint.elevatorPointId }
                if (referencedPoint == null) {
                    error("泊车点 ${parkingPoint.name} 关联的电梯点不存在")
                }
                error("泊车点 ${parkingPoint.name} 不能关联其他地图的电梯点")
            }
            require(elevatorPoint.type == "elevator") {
                "泊车点 ${parkingPoint.name} 关联的目标不是电梯点"
            }
            require(elevatorPoint.elevatorDeviceCode.isNotBlank()) {
                "电梯点 ${elevatorPoint.name} 未关联电梯"
            }
            TaskParkingPointDefinition(
                mapId = parkingPoint.mapId,
                pointId = parkingPoint.id,
                elevatorPointId = elevatorPoint.id,
                elevatorDeviceCode = elevatorPoint.elevatorDeviceCode,
            )
        }

        if (selectedElevatorDeviceCode == null) {
            resolvedParkingPoints
        } else {
            resolvedParkingPoints.filter { it.elevatorDeviceCode == selectedElevatorDeviceCode }
                .also { matchedPoints ->
                    require(matchedPoints.isNotEmpty()) {
                        "地图 $mapName 没有所选电梯对应的泊车点"
                    }
                }
        }
    }
}

/** 读取实际缩略图尺寸；图片缺失或损坏时回退到 PGM 栅格尺寸。 */
private fun LocalMap.previewSize(): Pair<Int, Int> {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    previewRawLocalPath?.let { BitmapFactory.decodeFile(it, options) }
    return if (options.outWidth > 0 && options.outHeight > 0) {
        options.outWidth to options.outHeight
    } else {
        gridWidth to gridHeight
    }
}

/**
 * 将本地点位转换为 UI 点位，保留世界坐标并计算缩略图像素坐标。
 *
 * @param map 点位所属地图及其栅格元数据。
 * @param previewWidth 实际缩略图宽度，单位为像素。
 * @param previewHeight 实际缩略图高度，单位为像素。
 */
private fun LocalMapPoint.toPointItem(map: LocalMap, previewWidth: Int, previewHeight: Int): PointItem {
    val pixel = toPreviewPixel(map, previewWidth, previewHeight)
    return PointItem(
        id = pointId,
        name = name,
        mapId = mapId,
        mapName = map.mapName,
        type = type,
        worldX = worldX,
        worldY = worldY,
        previewX = pixel.x,
        previewY = pixel.y,
        elevatorDeviceCode = elevatorDeviceCode,
        elevatorPointId = elevatorPointId,
    )
}

private fun List<ProjectTreeNode>.toLeafRegionOptions(): List<ProjectRegionOption> {
    val result = mutableListOf<ProjectRegionOption>()

    fun collect(nodes: List<ProjectTreeNode>, path: List<String>) {
        nodes.forEach { node ->
            val currentPath = path + node.name
            if (node.children.isEmpty()) {
                result += ProjectRegionOption(node.no, currentPath.joinToString(" / "))
            } else {
                collect(node.children, currentPath)
            }
        }
    }

    collect(this, emptyList())
    return result
}

private fun List<ProjectRegionOption>.filterWithMaps(localMapsById: Map<String, LocalMap>): List<ProjectRegionOption> {
    if (localMapsById.isEmpty()) return emptyList()
    val availableFloorIds = localMapsById.values.mapTo(mutableSetOf()) { it.floorId }
    return this.filter { option -> option.id in availableFloorIds }
}

private fun Throwable.isTimeoutException(): Boolean {
    if (this is TimeoutCancellationException) return true
    if (this is DeviceBatchException && failures.values.any { it.isTimeoutException() }) return true
    val cause = cause
    if (cause != null && cause != this && cause.isTimeoutException()) return true
    return message?.contains("Timed out", ignoreCase = true) == true
}

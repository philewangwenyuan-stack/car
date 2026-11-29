package com.sinelynx.bricktransporter.feature.map.create.step3

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.repository.CommonResourceRepository
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapSession
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapCircleRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRectangleRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.DEFAULT_ROAD_WIDTH_M
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.buildRoadCoveragePolygon
import com.sinelynx.bricktransporter.feature.map.create.model.createPointId
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.MapCreateRoutes
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.hypot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * 步骤 3：路网边界、控制区域（禁区/减速/单向道）及目标任务点位（装货/卸货/电梯/泊车点）设置的 ViewModel。
 *
 * 核心逻辑：
 * 1. 本地状态维护：将地图草稿的 controlRegions 恢复到 uiState.regions 中。
 * 2. 多边形路网编辑：允许在画布上点按增加边界点（锚点）、在高频手势下平滑移动某一锚点（进行了 canPlaceAnchor 的间距限阻和 movedAnchorKeepsPolygonSimple 的增量防相交校验）。
 * 3. 关联完整性约束：当在 `saveRoadNetwork()` 保存路网多边形时，会利用 Ray-Casting 奇偶投射包含算法，
 *    强行校验是否包含超出多边形外包的“禁区”和“定标任务点”，如果有，拒绝保存并提示错误。
 * 4. 三套独立撤销重做栈：针对路网（editingRoadPoints）、控制区（regions列表）以及定标任务点，分别配备独立的 Undo/Redo 控制。
 */
@HiltViewModel
class CreateMapStep3ViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val messageGateway: CreateMapMessageGateway,
    private val session: CreateMapSession,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val commonResourceRepository: CommonResourceRepository,
    private val mqttClient: PlatformMqttClient,
) : BaseViewModel(navigator, appState) {

    private val initialDraft = session.draft.value
    private val _uiState = MutableStateFlow(
        initialDraft?.let { draft ->
            CreateMapStep3UiState(draft = draft, regions = draft.controlRegions)
        } ?: CreateMapStep3UiState(loadError = "未找到编辑后的地图数据，请返回上一步重新编辑")
    )
    val uiState: StateFlow<CreateMapStep3UiState> = _uiState.asStateFlow()
    private var elevatorListJob: Job? = null
    private var currentMapId: String? = null

    private var nextRegionId = (initialDraft?.controlRegions?.maxOfOrNull { it.id } ?: 0L) + 1L
    private var roadMoveBaseline: CreateMapRoadHistorySnapshot? = null
    private var roadWidthEditBaseline: CreateMapRoadPathHistorySnapshot? = null

    /**
     * 进入纯本地路网、区域和点位编辑页。
     *
     * @param mode 新建或编辑模式。
     * @param mapId 当前稳定地图 ID。
     */
    fun onEnter(mapId: String) {
        currentMapId = mapId
        if (_uiState.value.selectedPointType == CreateMapPointType.ELEVATOR) loadElevators()
    }

    /** 退出页面时自动释放轮询协程 */
    fun onLeave() {
        elevatorListJob?.cancel()
    }

    /**
     * 点击进入某一个特定的子设置模块（路网编辑/控制区放置/点位定标）。
     * 会进行前置阻断条件校验（例如必须先画好路网，才能去点缀禁区和任务点位）。
     */
    fun openEditor(setting: CreateMapStep3SettingType) {
        _uiState.update { state ->
            when (setting) {
                CreateMapStep3SettingType.ROAD_NETWORK -> state.copy(
                    selectedSetting = setting,
                    selectedRegionType = null,
                    roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
                    editingRoadCenterLine = state.draft?.roadCenterLine.orEmpty(),
                    editingRoadWidthText = state.draft?.roadWidthM.toRoadWidthText(),
                    editingRoadPoints = state.draft?.roadPolygon.orEmpty(),
                    roadPathBaseline = null,
                    activeRegion = null,
                    activeOriginal = null,
                    roadUndoHistory = emptyList(),
                    roadRedoHistory = emptyList(),
                    roadPathUndoHistory = emptyList(),
                    roadPathRedoHistory = emptyList(),
                )
                CreateMapStep3SettingType.FORBIDDEN -> {
                    if (!state.hasSavedRoadNetwork) {
                        state.copy(userMessage = "请先完成并保存路网设置")
                    } else {
                        state.copy(
                            selectedSetting = setting,
                            selectedRegionType = CreateMapRegionType.FORBIDDEN,
                            activeRegion = null,
                            activeOriginal = null,
                            forbiddenUndoHistory = emptyList(),
                            forbiddenRedoHistory = emptyList()
                        )
                    }
                }
                CreateMapStep3SettingType.POINT -> {
                    if (!state.hasSavedRoadNetwork) {
                        state.copy(userMessage = "请先完成并保存路网设置")
                    } else {
                        state.copy(
                            selectedSetting = setting,
                            selectedRegionType = null,
                            selectedPointType = null,
                            activeRegion = null,
                            activeOriginal = null,
                            pointUndoHistory = emptyList(),
                            pointRedoHistory = emptyList()
                        )
                    }
                }
            }
        }
    }

    /**
     * 关闭/退出当前展开的设置子模块。
     * 若当前有未保存的控制区改动，则会执行回滚。同时重置各自的撤销重做栈。
     */
    fun closeEditor() {
        _uiState.update { state ->
            if (state.isAddingPoint) {
                return@update state.copy(
                    selectedPointType = null,
                    pendingPointPosition = null,
                    pointHeadingDeg = 0f,
                    isWaitingForPointSelection = false,
                    selectedElevatorDeviceCode = "",
                    selectedElevatorPointId = "",
                    availableElevatorDeviceCodes = emptyList(),
                    isElevatorLoading = false,
                    elevatorLoadError = null,
                )
            }
            val restored = state.activeOriginal?.let { state.regions + it } ?: state.regions
            state.copy(
                regions = restored,
                selectedSetting = null,
                selectedRegionType = null,
                selectedPointType = null,
                pendingPointPosition = null,
                pointHeadingDeg = 0f,
                isWaitingForPointSelection = false,
                selectedElevatorDeviceCode = "",
                selectedElevatorPointId = "",
                availableElevatorDeviceCodes = emptyList(),
                isElevatorLoading = false,
                elevatorLoadError = null,
                roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
                editingRoadCenterLine = emptyList(),
                roadPathBaseline = null,
                editingRoadPoints = emptyList(),
                activeRegion = null,
                activeOriginal = null,
                roadUndoHistory = emptyList(),
                roadRedoHistory = emptyList(),
                roadPathUndoHistory = emptyList(),
                roadPathRedoHistory = emptyList(),
                forbiddenUndoHistory = emptyList(),
                forbiddenRedoHistory = emptyList(),
                pointUndoHistory = emptyList(),
                pointRedoHistory = emptyList()
            )
        }
        roadMoveBaseline = null
        roadWidthEditBaseline = null
    }

    /** 进入路径点编辑页，并记录返回/重置所需的进入时基线。 */
    fun openRoadPathEditor() {
        _uiState.update { state ->
            if (state.selectedSetting != CreateMapStep3SettingType.ROAD_NETWORK) return@update state
            val baseline = state.currentRoadPathSnapshot()
            state.copy(
                roadEditorStage = CreateMapRoadEditorStage.PATH_POINTS,
                roadPathBaseline = baseline,
                roadPathUndoHistory = emptyList(),
                roadPathRedoHistory = emptyList(),
            )
        }
    }

    /** 返回路网概览页，丢弃尚未保存的路径点和宽度修改。 */
    fun closeRoadPathEditor() {
        _uiState.update { state ->
            val baseline = state.roadPathBaseline ?: return@update state.copy(
                roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
            )
            state.copy(
                roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
                editingRoadCenterLine = baseline.points,
                editingRoadWidthText = baseline.widthText,
                roadPathBaseline = null,
                roadPathUndoHistory = emptyList(),
                roadPathRedoHistory = emptyList(),
            )
        }
        roadWidthEditBaseline = null
    }

    /** 往开放中心线中按顺序追加一个路径点。 */
    fun addRoadPathPoint(point: MapWorldPoint) {
        _uiState.update { state ->
            if (state.selectedSetting != CreateMapStep3SettingType.ROAD_NETWORK ||
                state.roadEditorStage != CreateMapRoadEditorStage.PATH_POINTS
            ) return@update state
            if (state.editingRoadCenterLine.any { existing -> distance(existing, point) < MIN_ANCHOR_DISTANCE_M }) {
                return@update state.copy(userMessage = "路径点距离过近，请选择更远的位置")
            }
            state.pushRoadPathHistory().copy(
                editingRoadCenterLine = state.editingRoadCenterLine + point,
            )
        }
    }

    fun beginRoadWidthEdit() {
        val state = _uiState.value
        if (state.roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS) {
            roadWidthEditBaseline = state.currentRoadPathSnapshot()
        }
    }

    fun updateRoadWidth(value: String) {
        if (!ROAD_WIDTH_INPUT.matches(value)) return
        _uiState.update { state ->
            if (state.roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS) {
                state.copy(editingRoadWidthText = value)
            } else state
        }
    }

    fun endRoadWidthEdit() {
        val baseline = roadWidthEditBaseline ?: return
        roadWidthEditBaseline = null
        _uiState.update { state ->
            if (state.roadEditorStage != CreateMapRoadEditorStage.PATH_POINTS) return@update state
            if (baseline == state.currentRoadPathSnapshot()) state
            else state.copy(
                roadPathUndoHistory = (state.roadPathUndoHistory + baseline).takeLast(MAX_HISTORY),
                roadPathRedoHistory = emptyList(),
            )
        }
    }

    fun resetRoadPath() {
        roadWidthEditBaseline = null
        _uiState.update { state ->
            if (state.roadEditorStage != CreateMapRoadEditorStage.PATH_POINTS) return@update state
            state.resetRoadPathState()
        }
    }

    /** 根据中心线和总宽度生成左右成对边界锚点，返回路网概览页。 */
    fun saveRoadPath() {
        _uiState.update { state ->
            val widthM = state.editingRoadWidthM
                ?: return@update state.copy(userMessage = "请输入大于 0 的路网宽度")
            if (state.editingRoadCenterLine.size < MIN_ROAD_PATH_POINT_COUNT) {
                return@update state.copy(userMessage = "路网路径至少需要 2 个点")
            }
            val boundary = buildRoadCoveragePolygon(state.editingRoadCenterLine, widthM)
            if (!isValidRoadPolygon(boundary)) {
                return@update state.copy(userMessage = "当前路径无法生成有效路网，请调整路径点或宽度")
            }
            state.copy(
                roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
                editingRoadPoints = boundary,
                roadPathBaseline = null,
                roadUndoHistory = emptyList(),
                roadRedoHistory = emptyList(),
                roadPathUndoHistory = emptyList(),
                roadPathRedoHistory = emptyList(),
            )
        }
        roadWidthEditBaseline = null
    }

    /** 当用户手指触碰并打算滑动某一个边界锚点节点时，缓存编辑前的顶点 */
    fun beginRoadAnchorMove() {
        val state = _uiState.value
        if (state.roadEditorStage != CreateMapRoadEditorStage.OVERVIEW) return
        roadMoveBaseline = CreateMapRoadHistorySnapshot(state.editingRoadPoints)
    }

    /** 拖拽手势高频触发下，移动折线图第 [index] 个节点的坐标至 [point] */
    fun moveRoadAnchor(index: Int, point: MapWorldPoint) {
        _uiState.update { state ->
            val points = state.editingRoadPoints
            if (state.roadEditorStage != CreateMapRoadEditorStage.OVERVIEW || index !in points.indices) {
                return@update state
            }
            val previousIndex = (index - 1 + points.size) % points.size
            val nextIndex = (index + 1) % points.size
            if (!canPlaceAnchor(points, point, previousIndex, nextIndex, MIN_ANCHOR_DISTANCE_M)) return@update state
            val updated = points.toMutableList().apply { this[index] = point }
            if (!movedAnchorKeepsPolygonSimple(updated, index)) return@update state
            state.copy(editingRoadPoints = updated)
        }
    }

    /** 当用户手指松开拖动节点时，代表移动锚点动作正式结束 */
    fun endRoadAnchorMove() {
        val baseline = roadMoveBaseline ?: return
        roadMoveBaseline = null
        _uiState.update { state ->
            if (baseline.points == state.editingRoadPoints) state
            else state.copy(
                roadUndoHistory = (state.roadUndoHistory + baseline).takeLast(MAX_HISTORY),
                roadRedoHistory = emptyList()
            )
        }
    }

    /**
     * 正式点击“保存路网”。
     *
     * 进行路网关联完整性约束校验。
     */
    fun saveRoadNetwork() {
        var draftToSave: CreateMapDraft? = null
        _uiState.update { state ->
            if (!isValidRoadPolygon(state.editingRoadPoints)) {
                return@update state.copy(userMessage = "路网至少需要 3 个点，且边界不能交叉")
            }
            if (state.regions.any { region ->
                    region.type == CreateMapRegionType.FORBIDDEN &&
                        !controlRegionInsideRoad(region, state.editingRoadPoints)
                }
            ) {
                return@update state.copy(userMessage = "路网调整后不能将已有禁区排除在外")
            }
            if (state.draft?.recordedPoints.orEmpty().any { point ->
                    !pointInsideRoad(MapWorldPoint(point.pose.x, point.pose.y), state.editingRoadPoints)
                }
            ) {
                return@update state.copy(userMessage = "路网调整后不能将已有点位排除在外")
            }
            val draft = state.draft ?: return@update state.copy(userMessage = "地图数据无效")
            val widthM = state.editingRoadWidthM
                ?: return@update state.copy(userMessage = "路网宽度无效，请重新设置路径点")
            val updatedDraft = draft.copy(
                roadCenterLine = state.editingRoadCenterLine,
                roadWidthM = widthM,
                roadPolygon = state.editingRoadPoints,
            )
            draftToSave = updatedDraft
            state.copy(
                draft = updatedDraft,
                selectedSetting = null,
                roadEditorStage = CreateMapRoadEditorStage.OVERVIEW,
                editingRoadCenterLine = emptyList(),
                editingRoadPoints = emptyList(),
                roadUndoHistory = emptyList(),
                roadRedoHistory = emptyList()
            )
        }
        draftToSave?.let(session::save)
    }

    /** 选择控制区域的绘制形状（矩形/圆形） */
    fun selectShape(shape: CreateMapRegionShape) {
        _uiState.update { state ->
            if (state.selectedSetting == CreateMapStep3SettingType.FORBIDDEN) {
                state.copy(selectedShape = shape)
            } else state
        }
    }

    /**
     * 点击画布时，如果处于禁区绘制/定标点放置模式，在 [point] 新增或选中相应元素。
     */
    fun onCanvasTap(point: MapWorldPoint) {
        val state = _uiState.value
        when (state.selectedSetting) {
            CreateMapStep3SettingType.ROAD_NETWORK -> {
                if (state.roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS) {
                    addRoadPathPoint(point)
                }
            }
            CreateMapStep3SettingType.FORBIDDEN -> {
                if (state.activeRegion == null) {
                    selectOrCreateRegionAt(point)
                }
            }
            CreateMapStep3SettingType.POINT -> {
                if (state.isWaitingForPointSelection && state.selectedPointType != null) {
                    selectPendingPointPosition(point)
                }
            }
            null -> {}
        }
    }

    private fun selectOrCreateRegionAt(point: MapWorldPoint) {
        val state = _uiState.value
        val regionType = state.selectedRegionType ?: return
        
        // 1. 优先尝试点击选中已有的控制区以进行再次编辑
        val clickedIndex = state.regions.indexOfLast { regionContainsPoint(it, point) }
        if (clickedIndex >= 0) {
            val clicked = state.regions[clickedIndex]
            _uiState.update {
                it.copy(
                    regions = state.regions.filterNot { r -> r.id == clicked.id },
                    activeRegion = clicked,
                    activeOriginal = clicked
                )
            }
            return
        }
        
        // 2. 如果点击了空白处，在点击中心新建一个默认大小的控制框
        val id = nextRegionId++
        val defaultRegion = createDefaultRegion(id, regionType, state.selectedShape, point)
        _uiState.update {
            it.copy(
                activeRegion = defaultRegion,
                activeOriginal = null
            )
        }
    }

    fun moveActiveRegion(delta: MapWorldPoint) {
        _uiState.update { state ->
            val active = state.activeRegion ?: return@update state
            state.copy(activeRegion = active.translate(delta))
        }
    }

    fun resizeActiveRegion(deltaWidthM: Float, deltaHeightM: Float) {
        _uiState.update { state ->
            val active = state.activeRegion ?: return@update state
            val geo = state.draft?.raster?.geo ?: return@update state
            val mapWidthM = geo.mapWidth * geo.resolution
            val mapHeightM = geo.mapHeight * geo.resolution
            val maxRegionExtentM = hypot(mapWidthM, mapHeightM)
                .coerceAtLeast(MIN_REGION_SIZE_M)
            val resized = when (active.shape) {
                CreateMapRegionShape.RECTANGLE -> active.copy(
                    rectangle = active.rectangle?.let { rectangle ->
                        rectangle.copy(
                            widthM = (rectangle.widthM + deltaWidthM)
                                .coerceIn(MIN_REGION_SIZE_M, maxRegionExtentM),
                            heightM = (rectangle.heightM + deltaHeightM)
                                .coerceIn(MIN_REGION_SIZE_M, maxRegionExtentM)
                        )
                    }
                )
                CreateMapRegionShape.CIRCLE -> active.copy(
                    circle = active.circle?.let { circle ->
                        circle.copy(
                            radiusM = (circle.radiusM + (deltaWidthM + deltaHeightM) / 4f)
                                .coerceIn(MIN_CIRCLE_RADIUS_M, maxRegionExtentM / 2f)
                        )
                    }
                )
                CreateMapRegionShape.POLYGON -> active
            }
            state.copy(activeRegion = resized)
        }
    }

    fun rotateActiveRegion(deltaDeg: Float) {
        _uiState.update { state ->
            val active = state.activeRegion ?: return@update state
            state.copy(
                activeRegion = active.copy(
                    rectangle = active.rectangle?.let { rectangle ->
                        rectangle.copy(
                            rotationDeg = normalizeRegionDegrees(rectangle.rotationDeg + deltaDeg)
                        )
                    }
                )
            )
        }
    }

    fun reverseActiveOneWay() {
        _uiState.update { state ->
            val active = state.activeRegion ?: return@update state
            if (active.type != CreateMapRegionType.ONE_WAY) state
            else state.copy(activeRegion = active.copy(oneWayForward = !active.oneWayForward))
        }
    }

    fun discardActiveRegion() {
        _uiState.update { state ->
            val original = state.activeOriginal
            if (original == null) {
                state.copy(activeRegion = null, activeOriginal = null)
            } else {
                state.copy(
                    regions = state.regions + original,
                    activeRegion = null,
                    activeOriginal = null
                )
            }
        }
    }

    fun confirmActiveRegion() {
        _uiState.update { state ->
            val active = state.activeRegion ?: return@update state
            val road = state.draft?.roadPolygon.orEmpty()
            if (active.type == CreateMapRegionType.FORBIDDEN && !controlRegionInsideRoad(active, road)) {
                return@update state.copy(userMessage = "禁区必须完整位于路网范围内，请调整后重试")
            }
            if (active.type == CreateMapRegionType.FORBIDDEN && forbiddenRegionConflicts(active, state)) {
                return@update state.copy(userMessage = "禁区不能覆盖装货点或卸货点，请调整后重试")
            }
            val baselineRegions = state.activeOriginal?.let { state.regions + it } ?: state.regions
            state.copy(
                regions = state.regions + active,
                activeRegion = null,
                activeOriginal = null,
                forbiddenUndoHistory = (
                    state.forbiddenUndoHistory + CreateMapForbiddenHistorySnapshot(baselineRegions)
                    ).takeLast(MAX_HISTORY),
                forbiddenRedoHistory = emptyList()
            )
        }
    }

    fun startAddingPoint(type: CreateMapPointType) {
        _uiState.update { state ->
            if (state.selectedSetting != CreateMapStep3SettingType.POINT) return@update state
            state.copy(
                selectedPointType = type,
                pendingPointPosition = null,
                pointHeadingDeg = 0f,
                isWaitingForPointSelection = false,
                selectedElevatorDeviceCode = "",
                selectedElevatorPointId = "",
                availableElevatorDeviceCodes = emptyList(),
                isElevatorLoading = type == CreateMapPointType.ELEVATOR,
                elevatorLoadError = null,
            )
        }
        if (type == CreateMapPointType.ELEVATOR) loadElevators() else elevatorListJob?.cancel()
    }

    fun beginPointSelection() {
        _uiState.update { state ->
            if (!state.isAddingPoint) state
            else state.copy(isWaitingForPointSelection = true)
        }
    }

    /** 更新尚未保存的任务点世界坐标；所有输入方式共用同一套路网与禁区校验。 */
    fun updatePendingPointPosition(point: MapWorldPoint) {
        _uiState.update { state ->
            if (!state.isAddingPoint) return@update state
            val draft = state.draft ?: return@update state
            val validationError = validatePendingPointPosition(
                point = point,
                roadPolygon = draft.roadPolygon,
                regions = state.regions,
            )
            if (validationError != null) {
                state.copy(userMessage = validationError.userMessage)
            } else {
                state.copy(
                    pendingPointPosition = point,
                    isWaitingForPointSelection = false,
                )
            }
        }
    }

    fun updatePointHeading(headingDeg: Float) {
        if (!headingDeg.isFinite()) return
        _uiState.update { state ->
            if (!state.isAddingPoint) state
            else state.copy(pointHeadingDeg = headingDeg.coerceIn(-180f, 180f))
        }
    }

    fun selectElevator(deviceCode: String) {
        _uiState.update { state ->
            if (
                state.selectedPointType != CreateMapPointType.ELEVATOR ||
                deviceCode !in state.availableElevatorDeviceCodes
            ) {
                state
            } else {
                state.copy(selectedElevatorDeviceCode = deviceCode)
            }
        }
    }

    fun selectElevatorPoint(pointId: String) {
        _uiState.update { state ->
            val isValidElevatorPoint = state.draft?.recordedPoints.orEmpty().any { point ->
                point.id == pointId && point.type == CreateMapPointType.ELEVATOR
            }
            if (state.selectedPointType !in setOf(CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT) || !isValidElevatorPoint) {
                state
            } else {
                state.copy(selectedElevatorPointId = pointId)
            }
        }
    }

    fun retryLoadElevators() {
        val state = _uiState.value
        if (state.selectedPointType != CreateMapPointType.ELEVATOR || state.isElevatorLoading) return
        _uiState.update {
            it.copy(
                isElevatorLoading = true,
                elevatorLoadError = null,
                availableElevatorDeviceCodes = emptyList(),
                selectedElevatorDeviceCode = "",
            )
        }
        loadElevators()
    }

    private fun loadElevators() {
        elevatorListJob?.cancel()
        elevatorListJob = viewModelScope.launch {
            val platform = flow<Result<List<String>>?> {
                emit(null)
                emit(commonResourceRepository.getElevators(session.projectId.value).map { resources ->
                    resources.map { it.deviceCode }
                })
            }
            val simulated = combine(mqttClient.deviceStatuses, mqttClient.deviceOnlineStates) { statuses, online ->
                statuses.mapNotNull { (id, status) ->
                    status.simulatedElevatorDeviceCode.takeIf { it.isNotBlank() && online[id] != false }
                }.distinct()
            }.distinctUntilChanged()
            platform.combine(simulated) { result, codes -> result to codes }.collect { (result, codes) ->
                val devices = (codes + result?.getOrNull().orEmpty()).distinct()
                _uiState.update { state ->
                    if (state.selectedPointType != CreateMapPointType.ELEVATOR) state
                    else state.copy(
                        availableElevatorDeviceCodes = devices,
                        simulatedElevatorCodes = codes.toSet(),
                        selectedElevatorDeviceCode = state.selectedElevatorDeviceCode.takeIf { it in devices }.orEmpty(),
                        isElevatorLoading = devices.isEmpty() && result == null,
                        elevatorLoadError = result?.exceptionOrNull()?.takeIf { devices.isEmpty() }
                            ?.let { it.message ?: "电梯数据加载失败" },
                    )
                }
            }
        }
    }

    private fun selectPendingPointPosition(point: MapWorldPoint) {
        updatePendingPointPosition(point)
    }

    fun savePendingPoint() {
        var draftToSave: CreateMapDraft? = null
        _uiState.update { state ->
            val type = state.selectedPointType ?: return@update state
            val draft = state.draft ?: return@update state
            val point = state.pendingPointPosition
                ?: return@update state.copy(userMessage = "请先在地图中设置点位")
            when (type) {
                CreateMapPointType.ELEVATOR -> if (
                    state.selectedElevatorDeviceCode.isBlank() ||
                    state.selectedElevatorDeviceCode !in state.availableElevatorDeviceCodes
                ) {
                    return@update state.copy(userMessage = "请选择有效的关联电梯")
                }
                CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT -> if (state.draft.recordedPoints.none { savedPoint ->
                        savedPoint.id == state.selectedElevatorPointId &&
                            savedPoint.type == CreateMapPointType.ELEVATOR
                    }
                ) {
                    return@update state.copy(userMessage = "请选择有效的关联电梯点")
                }
                CreateMapPointType.BRICK_PICKUP,
                CreateMapPointType.BRICK_DROPOFF,
                CreateMapPointType.WAYPOINT -> Unit
            }
            val previousPoints = draft.recordedPoints
            val sequence = previousPoints.filter { it.type == type }.maxOfOrNull { it.sequence }?.plus(1) ?: 1
            val recordedPoint = CreateMapRecordedPoint(
                id = type.createPointId(),
                sequence = sequence,
                type = type,
                pose = DevicePosePayload(point.x, point.y, state.pointHeadingDeg),
                elevatorDeviceCode = if (type == CreateMapPointType.ELEVATOR) {
                    state.selectedElevatorDeviceCode
                } else {
                    ""
                },
                elevatorPointId = if (type in setOf(CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT)) {
                    state.selectedElevatorPointId
                } else {
                    ""
                },
            )
            val updatedDraft = draft.copy(recordedPoints = previousPoints + recordedPoint)
            draftToSave = updatedDraft
            state.copy(
                draft = updatedDraft,
                pointUndoHistory = (
                    state.pointUndoHistory + CreateMapPointHistorySnapshot(previousPoints)
                    ).takeLast(MAX_HISTORY),
                pointRedoHistory = emptyList(),
                selectedPointType = null,
                pendingPointPosition = null,
                pointHeadingDeg = 0f,
                isWaitingForPointSelection = false,
                selectedElevatorDeviceCode = "",
                selectedElevatorPointId = "",
                availableElevatorDeviceCodes = emptyList(),
                isElevatorLoading = false,
                elevatorLoadError = null,
            )
        }
        draftToSave?.let(session::save)
    }

    fun requestDeletePoint(pointId: String) {
        _uiState.update { state ->
            if (isElevatorPointReferenced(state.draft?.recordedPoints.orEmpty(), pointId)) {
                state.copy(
                    pendingDialog = null,
                    userMessage = "该电梯点已被泊车点关联，请先删除关联泊车点",
                )
            } else {
                state.copy(pendingDialog = CreateMapStep3Dialog.ConfirmDeletePoint(pointId))
            }
        }
    }

    fun confirmDeletePoint(pointId: String) {
        _uiState.update { state ->
            val draft = state.draft ?: return@update state.copy(pendingDialog = null)
            val previousPoints = draft.recordedPoints
            if (isElevatorPointReferenced(previousPoints, pointId)) {
                return@update state.copy(
                    pendingDialog = null,
                    userMessage = "该电梯点已被泊车点关联，请先删除关联泊车点",
                )
            }
            val updatedDraft = draft.copy(recordedPoints = previousPoints.filterNot { it.id == pointId })
            session.save(updatedDraft)
            state.copy(
                draft = updatedDraft,
                pendingDialog = null,
                pointUndoHistory = (
                    state.pointUndoHistory + CreateMapPointHistorySnapshot(previousPoints)
                    ).takeLast(MAX_HISTORY),
                pointRedoHistory = emptyList(),
                userMessage = "点位已删除",
            )
        }
    }

    fun undo() = applyHistory(redo = false)

    fun redo() = applyHistory(redo = true)

    fun requestCancelBuild() {
        _uiState.update { it.copy(pendingDialog = CreateMapStep3Dialog.ConfirmCancel) }
    }

    fun confirmCancelBuild() {
        viewModelScope.launch {
            workspaceRepository.discard(session.workspace.value)
            session.clear()
            _uiState.update { it.copy(pendingDialog = null) }
            navigateBackTo(MapRoutes.Home)
        }
    }

    /** 回退到上一步 */
    fun requestPreviousStep() {
        saveDraft()
        navigateBack()
    }

    fun requestEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = CreateMapStep3Dialog.ConfirmEmergencyStop) }
    }

    fun confirmEmergencyStop() {
        viewModelScope.launch {
            Log.d(TAG, "MQTT sendEmergencyStop request")
            val result = messageGateway.sendEmergencyStop()
            logMqttResult("sendEmergencyStop", result)
            val sent = result.isSuccess
            _uiState.update {
                it.copy(
                    pendingDialog = null,
                    userMessage = if (sent) {
                        "紧急制动指令已向全部设备发送"
                    } else {
                        result.exceptionOrNull()?.message ?: "紧急制动指令发送失败"
                    }
                )
            }
        }
    }

    fun dismissDialog() {
        _uiState.update { it.copy(pendingDialog = null) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(userMessage = null) }
    }

    private fun forbiddenRegionConflicts(
        region: CreateMapControlRegion,
        state: CreateMapStep3UiState
    ): Boolean {
        val protectedPoints = state.draft?.recordedPoints.orEmpty()
            .map { MapWorldPoint(it.pose.x, it.pose.y) }
        return regionConflictsWithPoints(region, protectedPoints)
    }

    private fun applyHistory(redo: Boolean) {
        var draftToSave: CreateMapDraft? = null
        _uiState.update { state ->
            when (state.selectedSetting) {
                CreateMapStep3SettingType.ROAD_NETWORK -> {
                    if (state.roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS) {
                        val source = if (redo) state.roadPathRedoHistory else state.roadPathUndoHistory
                        val target = source.lastOrNull() ?: return@update state
                        val current = state.currentRoadPathSnapshot()
                        return@update state.copy(
                            editingRoadCenterLine = target.points,
                            editingRoadWidthText = target.widthText,
                            roadPathUndoHistory = if (redo) {
                                (state.roadPathUndoHistory + current).takeLast(MAX_HISTORY)
                            } else {
                                state.roadPathUndoHistory.dropLast(1)
                            },
                            roadPathRedoHistory = if (redo) {
                                state.roadPathRedoHistory.dropLast(1)
                            } else {
                                (state.roadPathRedoHistory + current).takeLast(MAX_HISTORY)
                            },
                        )
                    }
                    val source = if (redo) state.roadRedoHistory else state.roadUndoHistory
                    val target = source.lastOrNull() ?: return@update state
                    val current = CreateMapRoadHistorySnapshot(state.editingRoadPoints)
                    state.copy(
                        editingRoadPoints = target.points,
                        roadUndoHistory = if (redo) {
                            (state.roadUndoHistory + current).takeLast(MAX_HISTORY)
                        } else {
                            state.roadUndoHistory.dropLast(1)
                        },
                        roadRedoHistory = if (redo) {
                            state.roadRedoHistory.dropLast(1)
                        } else {
                            (state.roadRedoHistory + current).takeLast(MAX_HISTORY)
                        }
                    )
                }
                CreateMapStep3SettingType.FORBIDDEN -> {
                    val source = if (redo) state.forbiddenRedoHistory else state.forbiddenUndoHistory
                    val target = source.lastOrNull() ?: return@update state
                    val current = CreateMapForbiddenHistorySnapshot(state.regions)
                    state.copy(
                        regions = target.regions,
                        activeRegion = null,
                        activeOriginal = null,
                        forbiddenUndoHistory = if (redo) {
                            (state.forbiddenUndoHistory + current).takeLast(MAX_HISTORY)
                        } else {
                            state.forbiddenUndoHistory.dropLast(1)
                        },
                        forbiddenRedoHistory = if (redo) {
                            state.forbiddenRedoHistory.dropLast(1)
                        } else {
                            (state.forbiddenRedoHistory + current).takeLast(MAX_HISTORY)
                        }
                    )
                }
                CreateMapStep3SettingType.POINT -> {
                    val draft = state.draft ?: return@update state
                    val source = if (redo) state.pointRedoHistory else state.pointUndoHistory
                    val target = source.lastOrNull() ?: return@update state
                    val current = CreateMapPointHistorySnapshot(draft.recordedPoints)
                    val updatedDraft = draft.copy(recordedPoints = target.points)
                    draftToSave = updatedDraft
                    state.copy(
                        draft = updatedDraft,
                        pointUndoHistory = if (redo) {
                            (state.pointUndoHistory + current).takeLast(MAX_HISTORY)
                        } else {
                            state.pointUndoHistory.dropLast(1)
                        },
                        pointRedoHistory = if (redo) {
                            state.pointRedoHistory.dropLast(1)
                        } else {
                            (state.pointRedoHistory + current).takeLast(MAX_HISTORY)
                        }
                    )
                }
                null -> state
            }
        }
        draftToSave?.let(session::save)
    }

    private fun CreateMapStep3UiState.currentRoadPathSnapshot() = CreateMapRoadPathHistorySnapshot(
        points = editingRoadCenterLine,
        widthText = editingRoadWidthText,
    )

    private fun CreateMapStep3UiState.pushRoadPathHistory(): CreateMapStep3UiState = copy(
        roadPathUndoHistory = (roadPathUndoHistory + currentRoadPathSnapshot()).takeLast(MAX_HISTORY),
        roadPathRedoHistory = emptyList(),
    )

    private fun saveDraft() {
        val state = _uiState.value
        val draft = state.draft ?: return
        session.save(draft.copy(controlRegions = state.regions))
    }

    override fun onCleared() {
        onLeave()
        super.onCleared()
    }

    private fun logMqttResult(api: String, result: Result<*>) {
        result.fold(
            onSuccess = { Log.d(TAG, "MQTT $api success") },
            onFailure = { Log.w(TAG, "MQTT $api failed: ${it.message ?: it::class.java.simpleName}", it) },
        )
    }

    private fun createDefaultRegion(
        id: Long,
        type: CreateMapRegionType,
        shape: CreateMapRegionShape,
        center: MapWorldPoint
    ): CreateMapControlRegion = when (shape) {
        CreateMapRegionShape.RECTANGLE -> CreateMapControlRegion(
            id = id,
            type = type,
            shape = shape,
            rectangle = CreateMapRectangleRegion(
                center = center,
                widthM = if (type == CreateMapRegionType.ONE_WAY) 1.8f else 1.2f,
                heightM = if (type == CreateMapRegionType.ONE_WAY) 0.55f else 0.8f
            )
        )
        CreateMapRegionShape.CIRCLE -> CreateMapControlRegion(
            id = id,
            type = type,
            shape = shape,
            circle = CreateMapCircleRegion(center = center, radiusM = 0.55f)
        )
        CreateMapRegionShape.POLYGON -> CreateMapControlRegion(
            id = id,
            type = type,
            shape = shape,
        )
    }

    private fun CreateMapControlRegion.translate(delta: MapWorldPoint): CreateMapControlRegion = copy(
        rectangle = rectangle?.copy(
            center = MapWorldPoint(rectangle.center.x + delta.x, rectangle.center.y + delta.y)
        ),
        circle = circle?.copy(
            center = MapWorldPoint(circle.center.x + delta.x, circle.center.y + delta.y)
        )
    )

    /** 校验并仅在本地 Session 固化路网、区域和点位，然后进入 Step 4。 */
    fun onNextStep() {
        val state = _uiState.value
        if (state.isSubmittingRegions) return
        if (!state.isReady) {
            _uiState.update { it.copy(userMessage = "地图数据无效，请返回上一步重新编辑") }
            return
        }
        if (state.activeRegion != null) {
            _uiState.update { it.copy(userMessage = "请先确认或取消当前正在绘制的区域") }
            return
        }
        val road = state.draft?.roadPolygon.orEmpty()
        if (!isValidRoadPolygon(road)) {
            _uiState.update { it.copy(userMessage = "请先完成并保存有效路网") }
            return
        }
        if (!state.hasAllRequiredPoints) {
            _uiState.update { it.copy(userMessage = "请确保已设置装货点和卸货点") }
            return
        }
        validatePointAssociations(state.draft?.recordedPoints.orEmpty())?.let { error ->
            _uiState.update { it.copy(userMessage = error) }
            return
        }
        if (state.regions.any { region ->
                region.type == CreateMapRegionType.FORBIDDEN && !controlRegionInsideRoad(region, road)
            }
        ) {
            _uiState.update { it.copy(userMessage = "存在超出路网范围的禁区，请调整后重试") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingRegions = true) }
            val latestDraft = requireNotNull(state.draft).copy(controlRegions = state.regions)
            val mapId = requireNotNull(currentMapId)
            val submitResult = runCatching {
                session.save(latestDraft)
            }
            _uiState.update { it.copy(isSubmittingRegions = false) }
            submitResult.onSuccess {
                navigate(
                    MapCreateRoutes.Step4(
                        mapId = mapId,
                    ),
                )
            }.onFailure { error ->
                _uiState.update {
                    it.copy(userMessage = error.message ?: "地图配置保存失败，请重试")
                }
            }
        }
    }

    private companion object {
        const val TAG = "CreateMapStep3"
        const val MIN_REGION_SIZE_M = 0.2f
        const val MIN_CIRCLE_RADIUS_M = 0.1f
        const val MIN_ROAD_PATH_POINT_COUNT = 2
        const val MIN_ANCHOR_DISTANCE_M = 0.08f
        const val MAX_HISTORY = 20
        val ROAD_WIDTH_INPUT = Regex("^\\d*(?:\\.\\d*)?$")
    }
}

internal fun validatePointAssociations(points: List<CreateMapRecordedPoint>): String? {
    points.firstOrNull { point ->
        point.type == CreateMapPointType.ELEVATOR && point.elevatorDeviceCode.isBlank()
    }?.let { return "电梯点 ${it.name} 未关联电梯" }

    val pointsById = points.associateBy(CreateMapRecordedPoint::id)
    points.filter { it.type in setOf(CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT) }.forEach { parkingPoint ->
        if (parkingPoint.elevatorPointId.isBlank()) {
            return "泊车点 ${parkingPoint.name} 未关联电梯点"
        }
        val elevatorPoint = pointsById[parkingPoint.elevatorPointId]
            ?: return "泊车点 ${parkingPoint.name} 关联的电梯点不存在"
        if (elevatorPoint.type != CreateMapPointType.ELEVATOR) {
            return "泊车点 ${parkingPoint.name} 关联的目标不是电梯点"
        }
        if (elevatorPoint.elevatorDeviceCode.isBlank()) {
            return "泊车点 ${parkingPoint.name} 关联的电梯点未绑定电梯"
        }
    }
    return null
}

internal fun isElevatorPointReferenced(
    points: List<CreateMapRecordedPoint>,
    pointId: String,
): Boolean = points.any { point ->
    point.type in setOf(CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT) && point.elevatorPointId == pointId
}

private fun distance(first: MapWorldPoint, second: MapWorldPoint): Float =
    kotlin.math.hypot(second.x - first.x, second.y - first.y)

internal enum class PendingPointPositionError(val userMessage: String) {
    NON_FINITE("请输入有效的点位坐标"),
    OUTSIDE_ROAD("点位只能添加在路网内"),
    IN_FORBIDDEN_REGION("点位不能添加在禁区内"),
}

internal fun validatePendingPointPosition(
    point: MapWorldPoint,
    roadPolygon: List<MapWorldPoint>,
    regions: List<CreateMapControlRegion>,
): PendingPointPositionError? = when {
    !point.x.isFinite() || !point.y.isFinite() -> PendingPointPositionError.NON_FINITE
    !pointInsideRoad(point, roadPolygon) -> PendingPointPositionError.OUTSIDE_ROAD
    regions.any { region ->
        region.type == CreateMapRegionType.FORBIDDEN && regionContainsPoint(region, point)
    } -> PendingPointPositionError.IN_FORBIDDEN_REGION
    else -> null
}

private fun Float?.toRoadWidthText(): String = when {
    this == null -> "1.0"
    this % 1f == 0f -> "${toInt()}.0"
    else -> toString()
}

internal fun CreateMapStep3UiState.resetRoadPathState(
    maxHistory: Int = 20,
): CreateMapStep3UiState {
    val resetWidthText = DEFAULT_ROAD_WIDTH_M.toRoadWidthText()
    if (editingRoadCenterLine.isEmpty() && editingRoadWidthText == resetWidthText) {
        return copy(roadPathRedoHistory = emptyList())
    }
    val current = CreateMapRoadPathHistorySnapshot(
        points = editingRoadCenterLine,
        widthText = editingRoadWidthText,
    )
    return copy(
        editingRoadCenterLine = emptyList(),
        editingRoadWidthText = resetWidthText,
        roadPathUndoHistory = (roadPathUndoHistory + current).takeLast(maxHistory),
        roadPathRedoHistory = emptyList(),
    )
}

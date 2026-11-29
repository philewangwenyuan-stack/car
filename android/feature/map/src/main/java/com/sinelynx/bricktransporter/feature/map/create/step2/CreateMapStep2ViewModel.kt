package com.sinelynx.bricktransporter.feature.map.create.step2

import android.util.Log
import androidx.compose.ui.geometry.Offset
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapSession
import com.sinelynx.bricktransporter.feature.map.create.data.ProjectIndexEditor
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.MapCoordinateTransformer
import com.sinelynx.bricktransporter.feature.map.create.model.MapPixelPoint
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.MapCreateRoutes
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

/**
 * 步骤 2：地图局部清除/噪点擦除的 ViewModel。
 *
 * 核心逻辑：
 * 1. 恢复缓存：初始化时尝试从 [CreateMapSession] 取回 Draft 草稿。如果有之前的编辑擦除数据，反算为 UI 层绝对像素坐标。
 * 2. 撤销重做：内置 `undoHistory` 和 `redoHistory` 快照栈，在用户点勾确认 (confirm) 前后捕获快照，供撤销重做。
 * 3. 大小与坐标移动：暴露活动擦除框的平移位移、右下角拉伸大小改变的计算方法。
 * 4. 本地固化：点击下一步时，将确认的编辑 Bitmap 擦除框转换为米制世界坐标并只写入 Session，
 *    不向设备提交中间编辑结果。
 */
@HiltViewModel
class CreateMapStep2ViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val session: CreateMapSession,
    private val messageGateway: CreateMapMessageGateway,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val projectIndexEditor: ProjectIndexEditor,
) : BaseViewModel(navigator, appState) {

    // 缓存上一步的 Draft 数据
    private val initialDraft = session.draft.value
    
    // 初始化 UI 状态。如果拿到 Session 数据，将擦除区域实体 points 转换为 UI 栅格坐标 lists
    private val _uiState = MutableStateFlow(
        initialDraft?.let { draft ->
            CreateMapStep2UiState(
                draft = draft,
                mapEraseAreas = draft.mapClearRegions.mapNotNull { region ->
                    region.toEraseArea(draft.raster)
                }
            )
        } ?: CreateMapStep2UiState(isLoading = true)
    )
    val uiState: StateFlow<CreateMapStep2UiState> = _uiState.asStateFlow()
    
    private var currentMapId: String? = null
    // 异步逐个提交擦除区域到设备的 Job
    private var submitEraseRegionsJob: Job? = null

    /**
     * 进入本地地图擦除页；编辑模式首次进入时创建并加载工作区。
     *
     * @param mode 新建或编辑模式。
     * @param mapId 当前稳定地图 ID。
     */
    fun onEnter(mapId: String) {
        currentMapId = mapId
        if (session.draft.value != null && session.editingMapId.value == mapId) return
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch {
            val userId = appState.userId.value.trim()
            val projectId = appState.projectTree.value.projectId.orEmpty().trim()
            val token = appState.auth.value?.token.orEmpty().trim()
            session.startEdit(userId, projectId, mapId)
            val workspaceResult = workspaceRepository.prepareEditWorkspace(userId, projectId, mapId)
                .recoverCatching {
                    workspaceRepository.prepareCreateWorkspace(userId, token, projectId, mapId)
                        .getOrThrow().directory
                }
            workspaceResult.mapCatching { workspace ->
                projectIndexEditor.load(workspace, mapId).getOrThrow()
            }.onSuccess { bundle ->
                session.attachWorkspace(bundle)
                val draft = bundle.draft
                _uiState.value = CreateMapStep2UiState(
                    draft = draft,
                    mapEraseAreas = draft.mapClearRegions.mapNotNull { it.toEraseArea(draft.raster) },
                )
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadError = error.message ?: "本地地图加载失败",
                        userMessage = null,
                    )
                }
            }
        }
    }

    fun onLeave() {
        submitEraseRegionsJob?.cancel()
        submitEraseRegionsJob = null
    }

    // 缓存开始修改某一区域前的快照，用于打勾确认或打叉撤消时的回退基准线
    private var areaEditBaseline: CreateMapEraseSnapshot? = null

    /** 选择激活手势工具（平移/橡皮擦框） */
    fun selectTool(tool: CreateMapStep2Tool) {
        _uiState.update { it.copy(selectedTool = tool) }
    }

    /** 更新二维画布的当前双指 zoom 比与 pan 偏量 */
    fun updateTransform(zoom: Float, pan: Offset) {
        _uiState.update {
            it.copy(
                zoom = zoom.coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM),
                pan = pan
            )
        }
    }

    /**
     * 在触控的地图像素点位置 [pointInMapPx] 创建一个新的擦除区域。
     *
     * 默认宽度 120 像素，高度 80 像素。并将状态置为编辑状态（未 confirmed），暂存编辑前快照到 `areaEditBaseline`。
     */
    fun createAreaAt(pointInMapPx: Offset) {
        val state = _uiState.value
        val raster = state.draft?.raster ?: return
        if (state.selectedTool != CreateMapStep2Tool.MAP_ERASE) return
        
        val maxLeft = (raster.width.toFloat() - DEFAULT_AREA_WIDTH_PX).coerceAtLeast(0f)
        val maxTop = (raster.height.toFloat() - DEFAULT_AREA_HEIGHT_PX).coerceAtLeast(0f)
        val left = (pointInMapPx.x - DEFAULT_AREA_WIDTH_PX / 2f).coerceIn(0f, maxLeft)
        val top = (pointInMapPx.y - DEFAULT_AREA_HEIGHT_PX / 2f).coerceIn(0f, maxTop)
        
        val confirmedAreas = state.mapEraseAreas.filter(CreateMapEraseArea::confirmed)
        // 捕获仅包含 confirmed 状态擦除框的快照，作为当前修改动作的 undo 退栈回滚线
        areaEditBaseline = state.copy(mapEraseAreas = confirmedAreas, activeAreaId = null).snapshot()
        
        val area = CreateMapEraseArea(
            id = (state.mapEraseAreas.maxOfOrNull(CreateMapEraseArea::id) ?: 0L) + 1L,
            left = left,
            top = top,
            right = (left + DEFAULT_AREA_WIDTH_PX).coerceAtMost(raster.width.toFloat()),
            bottom = (top + DEFAULT_AREA_HEIGHT_PX).coerceAtMost(raster.height.toFloat()),
            confirmed = false
        )
        _uiState.update {
            it.copy(
                mapEraseAreas = confirmedAreas + area,
                activeAreaId = area.id
            )
        }
    }

    /**
     * 手指拖拉右下角拉伸把手时，改变当前活动擦除矩形的外廓尺寸。
     */
    fun resizeActiveAreaTo(pointInMapPx: Offset) {
        _uiState.update { state ->
            val raster = state.draft?.raster ?: return@update state
            val activeId = state.activeAreaId ?: return@update state
            val index = state.mapEraseAreas.indexOfFirst { it.id == activeId }
            if (index < 0) return@update state
            val area = state.mapEraseAreas[index]
            val mapWidth = raster.width.toFloat().coerceAtLeast(0f)
            val mapHeight = raster.height.toFloat().coerceAtLeast(0f)
            val left = area.left.coerceIn(0f, mapWidth)
            val top = area.top.coerceIn(0f, mapHeight)
            val updated = area.copy(
                left = left,
                top = top,
                // 小尺寸地图无法满足固定最小尺寸时，退化为使用剩余可用宽高。
                right = coerceResizeEnd(pointInMapPx.x, left, mapWidth, MIN_AREA_SIZE_PX),
                bottom = coerceResizeEnd(pointInMapPx.y, top, mapHeight, MIN_AREA_SIZE_PX)
            )
            state.copy(mapEraseAreas = state.mapEraseAreas.replaceAt(index, updated))
        }
    }

    /**
     * 手指在虚线选框中部滑动时，平移当前活动擦除区的外包络。
     */
    fun moveActiveAreaBy(deltaInMapPx: Offset) {
        _uiState.update { state ->
            val raster = state.draft?.raster ?: return@update state
            val activeId = state.activeAreaId ?: return@update state
            val index = state.mapEraseAreas.indexOfFirst { it.id == activeId }
            if (index < 0) return@update state
            val area = state.mapEraseAreas[index]
            val mapWidth = raster.width.toFloat().coerceAtLeast(0f)
            val mapHeight = raster.height.toFloat().coerceAtLeast(0f)
            val width = (area.right - area.left).coerceIn(0f, mapWidth)
            val height = (area.bottom - area.top).coerceIn(0f, mapHeight)
            // 平移，且限制擦除矩形不能滑出地图栅格之外
            val left = coerceMoveStart(area.left + deltaInMapPx.x, mapWidth, width)
            val top = coerceMoveStart(area.top + deltaInMapPx.y, mapHeight, height)
            state.copy(
                mapEraseAreas = state.mapEraseAreas.replaceAt(
                    index,
                    area.copy(left = left, top = top, right = left + width, bottom = top + height)
                )
            )
        }
    }

    /**
     * 用户点击绿色 ✓ 把手，固化确认当前的活动擦除区。
     * 将编辑前的 Baseline 保存进 `undoHistory` 快照历史以供回滚，并清空 redo history。
     */
    fun confirmActiveArea() {
        val baseline = areaEditBaseline ?: return
        areaEditBaseline = null
        _uiState.update { state ->
            val activeId = state.activeAreaId ?: return@update state
            val index = state.mapEraseAreas.indexOfFirst { it.id == activeId }
            if (index < 0) return@update state
            state.copy(
                mapEraseAreas = state.mapEraseAreas.replaceAt(
                    index,
                    state.mapEraseAreas[index].copy(confirmed = true)
                ),
                activeAreaId = null,
                undoHistory = (state.undoHistory + baseline).takeLast(MAX_HISTORY),
                redoHistory = emptyList()
            )
        }
    }

    /**
     * 点击红色 ✕ 把手，废弃当前的编辑状态并把该擦除框剔除。
     */
    fun removeActiveArea() {
        areaEditBaseline = null
        _uiState.update { state ->
            val activeId = state.activeAreaId ?: return@update state
            state.copy(
                mapEraseAreas = state.mapEraseAreas.filterNot { it.id == activeId },
                activeAreaId = null
            )
        }
    }

    /**
     * 撤销：推出 `undoHistory` 栈顶，应用之前的状态，并将当前状态压入 `redoHistory`。
     */
    fun undo() {
        _uiState.update { state ->
            val target = state.undoHistory.lastOrNull() ?: return@update state
            state.applySnapshot(target).copy(
                undoHistory = state.undoHistory.dropLast(1),
                redoHistory = (state.redoHistory + state.snapshot()).takeLast(MAX_HISTORY),
                activeAreaId = null
            )
        }
    }

    /**
     * 重做：推出 `redoHistory` 栈顶，应用快照，并将当前状态重新压入 `undoHistory`。
     */
    fun redo() {
        _uiState.update { state ->
            val target = state.redoHistory.lastOrNull() ?: return@update state
            state.applySnapshot(target).copy(
                undoHistory = (state.undoHistory + state.snapshot()).takeLast(MAX_HISTORY),
                redoHistory = state.redoHistory.dropLast(1),
                activeAreaId = null
            )
        }
    }

    fun requestCancelBuild() {
        _uiState.update { it.copy(pendingDialog = CreateMapStep2Dialog.ConfirmCancel) }
    }

    fun confirmCancelBuild() {
        viewModelScope.launch {
            workspaceRepository.discard(session.workspace.value)
            session.clear()
            _uiState.update { it.copy(pendingDialog = null) }
            navigateBackTo(MapRoutes.Home)
        }
    }

    fun requestEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = CreateMapStep2Dialog.ConfirmEmergencyStop) }
    }

    fun confirmEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = null) }
        viewModelScope.launch {
            Log.d(TAG, "MQTT sendEmergencyStop request")
            val result = messageGateway.sendEmergencyStop()
            logMqttResult("sendEmergencyStop", result)
            val sent = result.isSuccess
            _uiState.update {
                it.copy(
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

    /**
     * 点击下一步，保存擦除草稿并推进至第三步编辑页。
     *
     * 【坐标转换与本地保存】：
     * - 设备底层需要物理坐标（米）。我们将 confirmed 擦除框在地图网格上的四个像素点（左上、右上、右下、左下）
     *   通过 `toWorldCorners`（内部调用 `mapPixelToWorld` 结合 resolution/原点）转换到物理世界坐标系。
     * - 用 `CreateMapClearRegion` 构造，更新草稿模型 `mapClearRegions` 并跳转到 Step 3。
     */
    fun onNextStep() {
        if (submitEraseRegionsJob?.isActive == true) return
        val state = _uiState.value
        val draft = state.draft
        if (draft == null || !state.isReady) {
            _uiState.update { it.copy(userMessage = "地图数据无效，请返回上一步重新扫描") }
            return
        }
        
        // 构建物理角点序列的 Clear 区域列表
        val clearRegions = state.mapEraseAreas
            .filter(CreateMapEraseArea::confirmed)
            .map { area ->
                CreateMapClearRegion(
                    id = area.id,
                    points = area.toWorldCorners(draft.raster),
                    regionId = area.regionId,
                )
            }
            
        submitEraseRegionsJob = viewModelScope.launch {
            val latestDraft = _uiState.value.draft ?: draft
            session.save(latestDraft.copy(mapClearRegions = clearRegions))
            navigate(
                MapCreateRoutes.Step3(
                    mapId = requireNotNull(currentMapId),
                ),
            )
        }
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

    /** 辅助快照应用方法 */
    private fun CreateMapStep2UiState.applySnapshot(
        snapshot: CreateMapEraseSnapshot
    ): CreateMapStep2UiState = copy(
        mapEraseAreas = snapshot.mapEraseAreas,
        activeAreaId = null
    )

    /**
     * 将擦除矩形的四个角在地图栅格像素尺度下的坐标逆算回物理世界绝对坐标（米）。
     */
    private fun CreateMapEraseArea.toWorldCorners(
        raster: com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
    ): List<MapWorldPoint> = listOf(
        mapPixelToWorld(left, top, raster),
        mapPixelToWorld(right, top, raster),
        mapPixelToWorld(right, bottom, raster),
        mapPixelToWorld(left, bottom, raster)
    )

    /**
     * 恢复草稿逻辑：把底盘传回的世界坐标角点数据重新正算还原回 UI 显示所需的地图绝对像素坐标。
     */
    private fun CreateMapClearRegion.toEraseArea(
        raster: com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
    ): CreateMapEraseArea? {
        if (points.size < 4) return null
        val mapPixels = points.map { worldToMapPixel(it, raster) }
        return CreateMapEraseArea(
            id = id,
            left = mapPixels.minOf(Offset::x),
            top = mapPixels.minOf(Offset::y),
            right = mapPixels.maxOf(Offset::x),
            bottom = mapPixels.maxOf(Offset::y),
            confirmed = true,
            regionId = this.regionId,
        )
    }

    /**
     * 二维几何正算：将世界坐标 [world]（米）还原映射回基于 [raster] 的像素坐标位置。
     */
    private fun worldToMapPixel(
        world: MapWorldPoint,
        raster: com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
    ): Offset {
        return MapCoordinateTransformer(raster).worldToEdit(world).let { Offset(it.x, it.y) }
    }

    /**
     * 二维几何反算：将地图栅格中的绝对像素位置 [pixelX], [pixelY] 还原映射为物理世界中的 [MapWorldPoint]（米）。
     * 考虑了地图原点、偏角旋转以及分辨率缩放比例。
     */
    private fun mapPixelToWorld(
        pixelX: Float,
        pixelY: Float,
        raster: com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
    ): MapWorldPoint {
        return MapCoordinateTransformer(raster).editToWorld(MapPixelPoint(pixelX, pixelY))
    }

    private companion object {
        const val TAG = "CreateMapStep2"
        const val DEFAULT_AREA_WIDTH_PX = 120f
        const val DEFAULT_AREA_HEIGHT_PX = 80f
        const val MIN_AREA_SIZE_PX = 24f
        const val MAX_HISTORY = 20
        const val MIN_MAP_ZOOM = 0.5f
        const val MAX_MAP_ZOOM = 3f
    }
}

/**
 * 列表特定序号元素覆盖式替换的扩展函数。
 */
private fun <T> List<T>.replaceAt(index: Int, value: T): List<T> =
    toMutableList().also { it[index] = value }

/**
 * 将矩形右/下边界限制在地图范围内。
 *
 * 当地图剩余尺寸小于固定最小尺寸时，最小边界退化为地图边界，避免产生空的 `coerceIn` 区间。
 */
internal fun coerceResizeEnd(
    pointer: Float,
    start: Float,
    mapExtent: Float,
    minimumSize: Float,
): Float {
    val boundedExtent = mapExtent.coerceAtLeast(0f)
    val boundedStart = start.coerceIn(0f, boundedExtent)
    val minimumEnd = (boundedStart + minimumSize.coerceAtLeast(0f)).coerceAtMost(boundedExtent)
    return pointer.coerceIn(minimumEnd, boundedExtent)
}

/** 将矩形左/上边界限制在地图内，并兼容区域尺寸大于地图尺寸的异常输入。 */
internal fun coerceMoveStart(
    proposedStart: Float,
    mapExtent: Float,
    areaSize: Float,
): Float {
    val maximumStart = (mapExtent.coerceAtLeast(0f) - areaSize.coerceAtLeast(0f)).coerceAtLeast(0f)
    return proposedStart.coerceIn(0f, maximumStart)
}

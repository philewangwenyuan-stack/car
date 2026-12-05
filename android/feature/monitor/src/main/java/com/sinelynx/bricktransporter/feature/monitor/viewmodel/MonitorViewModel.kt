package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import android.graphics.BitmapFactory
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import com.sinelynx.bricktransporter.core.model.local.ProjectRoadNetworkDefinition
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeNode
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.common.component.JoystickPosition
import com.sinelynx.bricktransporter.feature.map.create.data.PgmMapDecoder
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.monitor.data.MonitorMessageGateway
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelAction
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathPointData
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapMetadataData
import com.sinelynx.bricktransporter.core.mqtt.client.resolvedControlMode
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds

data class DeviceDetailsUiState(
    val systemStatusText: String = STATUS_NOT_REPORTED,
    val runStatusText: String = STATUS_NOT_REPORTED,
    val operationModeText: String = STATUS_NOT_REPORTED,
    val leftWheelSpeedText: String = STATUS_NOT_REPORTED,
    val rightWheelSpeedText: String = STATUS_NOT_REPORTED,
    val steeringAngleText: String = STATUS_NOT_REPORTED,
    val cylinderPositionText: String = STATUS_NOT_REPORTED,
    val batteryText: String = STATUS_NOT_REPORTED,
    val faultTexts: List<String> = listOf(STATUS_NOT_REPORTED),
    val systemFault: Boolean = false,
    val hasActiveFaults: Boolean = false,
) {
    val chassisStatusAvailable: Boolean get() = systemStatusText != STATUS_NOT_REPORTED
    val batteryAvailable: Boolean get() = batteryText != STATUS_NOT_REPORTED

    companion object {
        const val STATUS_NOT_REPORTED = "未上报"
    }
}

data class DeviceItemUiState(
    val simulatedElevatorDeviceCode: String = "",
    /** MQTT 平台设备编码，来自当前项目的全局叉砖车设备列表。 */
    val id: String,
    /** 页面展示名称；文档未提供独立名称，因此当前与设备编码一致。 */
    val name: String,
    val online: Boolean,
    /** 综合状态上报中的地图 ID 对应的本地地图名。 */
    val currentMapName: String,
    /** 有效电量百分比；设备明确声明电量不可用时为 null。 */
    val battery: Int?,
    val speed: Float,
    val statusText: String,
    val details: DeviceDetailsUiState = DeviceDetailsUiState(),
    val controlMode: DeviceControlMode = DeviceControlMode.MANUAL,
    val pendingControlMode: DeviceControlMode? = null,
    /** 设备实际上报的照明状态：0 关闭、1 近光、2 远光。 */
    val lightingStatus: Int? = null,
    val pendingLightingStatus: Int? = null,
    /**
     * idle | 空闲，可开始任务
     * transporting | 运输中
     * returning_to_loading | 停止任务后返回装货/背砖点
     * loading | 已到装货点，等待装货
     * unloading | 已到卸货点，等待卸货
     * parking | 已到泊车点，等待操作
     * paused | 任务暂停
     * stopped | 任务已停止
     * completed | 任务已完成
     * error | 任务执行失败
     */
    val taskState: String = "idle",
) {
    val isManualMode: Boolean get() = controlMode == DeviceControlMode.MANUAL
    val joystickControlAllowed: Boolean
        get() = isManualMode && pendingControlMode != DeviceControlMode.AUTOMATIC
    val modeSwitchEnabled: Boolean
        get() = online && pendingControlMode == null
    val lightingControlEnabled: Boolean
        get() = online && lightingStatus?.let { it in 0..2 } == true && pendingLightingStatus == null
    val lightingButtonText: String
        get() = if (pendingLightingStatus != null) {
            "灯光：切换中…"
        } else {
            when (lightingStatus) {
                0 -> "灯光：关闭"
                1 -> "灯光：近光"
                2 -> "灯光：远光"
                null -> "灯光：未上报"
                else -> "灯光：状态异常"
            }
        }
}

data class FloorOptionUiState(
    val id: String,
    val name: String,
    val mapId: String,
)

data class GlobalPathSegmentUiState(
    val floorId: String,
    val pathVersion: String,
    val points: List<DevicePosePayload>,
)

data class DeviceGlobalPathUiState(
    val taskId: String,
    val segments: List<GlobalPathSegmentUiState>,
)

data class MonitorRoadNetworkUiState(
    val points: List<DevicePosePayload>,
    val closed: Boolean,
)

enum class MonitorMapPointType(val label: String, val namePrefix: String) {
    BRICK_PICKUP("装货点", "A"),
    BRICK_DROPOFF("卸货点", "B"),
    ELEVATOR("电梯点", "D"),
    PARKING("泊车点", "C"),
}

data class MonitorMapPointUiState(
    val id: String,
    val name: String,
    val type: MonitorMapPointType,
    val pose: DevicePosePayload,
)

data class MonitorUiState(
    val floorOptions: List<FloorOptionUiState> = emptyList(),
    val selectedFloorId: String? = null,
    /** 当前选中楼层在 project_index 中最后出现的地图 ID。 */
    val selectedMapId: String? = null,
    val roadNetwork: MonitorRoadNetworkUiState? = null,
    val mapPoints: List<MonitorMapPointUiState> = emptyList(),
    val devices: List<DeviceItemUiState> = emptyList(),
    val showJoystickDialog: Boolean = false,
    val activeControlDeviceId: String? = null,
    /** 是否展示「地图管理」弹窗（每个设备独立入口）。 */
    val showMapManagementDialog: Boolean = false,
    /** 地图管理弹窗当前绑定的设备编码；弹窗内所有操作都作用于该设备。 */
    val mapManagementDeviceId: String? = null,
    /** 地图管理弹窗内当前选中的楼层，用于展示对应地图快照。 */
    val mapManagementFloorId: String? = null,
    val mapManagementDeviceFloors: List<FloorOptionUiState>? = null,
    val mapManagementPreviewLoading: Boolean = false,
    val mapManagementPreviewError: String? = null,
    /** 楼层切换请求是否正在下发（用于禁用楼层下拉与其它控件）。 */
    val mapManagementFloorChangeInFlight: Boolean = false,
    val mapManagementInitialPoseAllowed: Boolean = false,
    val mapManagementSessionId: String? = null,
    val mapManagementLocatedFloor: String? = null,
    val mapManagementLocalizationStatus: String = "选择楼层后，设置车辆位置与朝向",
    /** 正在下发的雷达控制指令；非空表示一次雷达指令尚未结束。 */
    val mapManagementRadarCommandInFlight: CreateMapRadarCommand? = null,
    /** 地图管理弹窗绑定设备的实时位姿，用于地图上的机器人标记与重定位预填。 */
    val mapManagementRobotPose: DevicePosePayload? = null,
    /** 是否处于地图管理弹窗内的人工重定位编辑态。 */
    val isMapManagementRelocalizationEditing: Boolean = false,
    /** 弹窗内人工选定的重定位世界坐标（米）。 */
    val mapManagementRelocalizationPosition: MapWorldPoint? = null,
    /** 弹窗内人工选定的重定位航向角（度），约定范围 `-180f..180f`。 */
    val mapManagementRelocalizationHeadingDeg: Float = 0f,
    /** 是否处于「等待地图点选」中间态，为 true 时画布拦截点击作为重定位坐标。 */
    val isMapManagementWaitingForRelocalizationPoint: Boolean = false,
    /** 地图管理重定位请求是否正在等待设备回复。 */
    val isMapManagementRelocalizationSubmitting: Boolean = false,
    /** 正在等待设备确认开启视频推流的设备编码。 */
    val cameraPendingDeviceId: String? = null,
    val showCameraDialogForDeviceId: String? = null,
    /** 设备开启推流后返回的实际播放地址。 */
    val cameraStreamUrl: String? = null,
    val runSpeed: Float = 0.3f,
    val maxSpeedMpsLimit: Float = 0.8f,
    val lastPosition: JoystickPosition = JoystickPosition(0f, 0f, 0f, 0f, 0f),
    val mapImageBytes: ByteArray? = null,
    val mapImagePayload: MapImagePayload? = null,
    val robotPoses: Map<String, DevicePosePayload> = emptyMap(),
    val deviceFloorIds: Map<String, String> = emptyMap(),
    val globalPaths: Map<String, DeviceGlobalPathUiState> = emptyMap(),
    val joystickMapImagePayload: MapImagePayload? = null,
    val joystickRobotPose: DevicePosePayload? = null,
    val isConnected: Boolean = false
) {
    val mapManagementFloorOptions: List<FloorOptionUiState>
        get() = mapManagementDeviceFloors ?: floorOptions

    /**
     * 「保存重定位」按钮可用的全部前置条件（地图管理弹窗版本）。
     *
     * 与建图 Step1 的 `canSaveRelocalization` 语义一致，区别在于此处校验使用的
     * 是弹窗实时地图 [joystickMapImagePayload]：
     * 1. 已进入重定位编辑态；
     * 2. 当前没有正在下发的重定位请求；
     * 3. 航向角是有限数且在 `-180f..180f` 内；
     * 4. 选点必须落在实时地图有效栅格范围内。
     *
     * 任一项不满足即返回 `false`，UI 据此禁用「保存」按钮。
     */
    val canOpenMapManagementRelocalization: Boolean
        get() = showMapManagementDialog &&
            mapManagementInitialPoseAllowed && joystickMapImagePayload != null &&
            !mapManagementFloorChangeInFlight &&
            mapManagementRadarCommandInFlight == null &&
            !isMapManagementRelocalizationSubmitting

    val canSaveMapManagementRelocalization: Boolean
        get() = isMapManagementRelocalizationEditing &&
            !isMapManagementRelocalizationSubmitting &&
            mapManagementRelocalizationHeadingDeg.isFinite() &&
            mapManagementRelocalizationHeadingDeg in -180f..180f &&
            mapManagementRelocalizationPosition?.let { point ->
                joystickMapImagePayload?.containsWorldPoint(point) == true
            } == true
}

/**
 * 判断世界坐标是否落在 [MapImagePayload] 描述的地图有效栅格范围内。
 *
 * 与建图侧基于 `CreateMapRaster` 的判定不同，此处直接依据地图几何元数据做逆变换：
 * 1. 校验坐标、分辨率、栅格宽高均为有效值（过滤 NaN/Infinity 与非法元数据）；
 * 2. 先减去地图原点 (originX, originY) 得到相对位移 (dx, dy)；
 * 3. 用地图朝向角 (headingDeg) 的逆旋转把世界坐标投影到「本地栅格坐标系」；
 * 4. 注意栅格 Y 轴方向与世界 Y 轴相反，因此用 `sourceHeight - ...` 翻转；
 * 5. 最终判断投影点是否位于 `[0, sourceWidth] × [0, sourceHeight]` 内。
 *
 * 该函数被 [MonitorUiState.canSaveMapManagementRelocalization] 用于限制重定位点位，
 * 也被重定位编辑器的默认位姿预填逻辑复用。
 */
internal fun MapImagePayload.containsWorldPoint(point: MapWorldPoint): Boolean {
    if (!point.x.isFinite() || !point.y.isFinite() || resolution <= 0f) return false
    if (sourceWidth <= 0 || sourceHeight <= 0) return false
    val radians = Math.toRadians(headingDeg.toDouble())
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    val dx = point.x - originX.toFloat()
    val dy = point.y - originY.toFloat()
    val rawX = (cosine * dx + sine * dy) / resolution
    val rawY = sourceHeight - (-sine * dx + cosine * dy) / resolution
    return rawX in 0f..sourceWidth.toFloat() && rawY in 0f..sourceHeight.toFloat()
}

/**
 * 地图管理重定位编辑器全状态复位函数。
 *
 * 同时清空编辑开关、选点、航向、点选等待标志与提交中标志。抽成扩展函数以便在
 * 「取消」「保存成功」「弹窗关闭」等场景复用，避免维护多份重置逻辑。
 */
private fun MonitorUiState.resetMapManagementRelocalization() = copy(
    isMapManagementRelocalizationEditing = false,
    mapManagementRelocalizationPosition = null,
    mapManagementRelocalizationHeadingDeg = 0f,
    isMapManagementWaitingForRelocalizationPoint = false,
    isMapManagementRelocalizationSubmitting = false,
)

private data class DeviceRuntimeSnapshot(
    val devices: List<DeviceTreeNode>,
    val onlineStates: Map<String, Boolean>,
    val statuses: Map<String, DeviceStatusData>,
    val poses: Map<String, DevicePosePayload>,
    val selectedFloorId: String?,
    val mapNamesById: Map<String, String>,
)

private data class MonitorMapCatalog(
    val floorOptions: List<FloorOptionUiState> = emptyList(),
    val mapNamesById: Map<String, String> = emptyMap(),
)

@HiltViewModel
class MonitorViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val messageGateway: MonitorMessageGateway,
    private val localMapRepository: LocalMapRepository,
    private val pgmMapDecoder: PgmMapDecoder,
) : BaseViewModel(navigator, appState) {

    private val globalAppState = appState
    private val _uiState = MutableStateFlow(MonitorUiState())
    val uiState: StateFlow<MonitorUiState> = _uiState.asStateFlow()
    private val mapNamesById = MutableStateFlow<Map<String, String>>(emptyMap())

    private var currentTaskIds: Map<String, String> = emptyMap()
    private var statusUpdatesJob: Job? = null
    private var snapshotJob: Job? = null
    private var mapManagementPreviewJob: Job? = null
    private var mapManagementLoadJob: Job? = null
    private var latestRobotPoses: Map<String, DevicePosePayload> = emptyMap()
    private var latestDeviceStatuses: Map<String, DeviceStatusData> = emptyMap()
    // 摇杆处于非零位置或锁定状态时，定时循环补发遥控指令的协程 Job（200ms 周期喂狗防底盘超时制动）
    private var continuousJoystickSendJob: Job? = null
    private var cylinderControlJob: Job? = null
    private var cameraOpenJob: Job? = null
    private val cameraControlMutex = Mutex()
    private var cameraControlDeviceId: String? = null
    private val modeSwitchJobs = mutableMapOf<String, Job>()
    private val taskDispatchJobs = mutableMapOf<String, Job>()
    private val lightingControlJobs = mutableMapOf<String, Job>()
    private val elevatorReleaseInFlight = mutableSetOf<String>()
    private val globalPathJobs = mutableMapOf<String, Job>()
    private val globalPathRequestGenerations = mutableMapOf<String, Long>()
    private val lastAcceptedPathVersions = mutableMapOf<String, String>()
    private var activeCylinderCommand: String? = null
    private var latestJoystickPosition = JoystickPosition(0f, 0f, 0f, 0f, 0f)
    // 上一次发送遥控指令的时间戳（SystemClock.elapsedRealtime()），用于 100ms 滑动节流
    private var lastControlSentAtMs = 0L

    init {
        // 观察项目树和本地地图，仅保留拥有地图的楼层更新到下拉列表及默认选中项。
        viewModelScope.launch {
            combine(
                appState.userId,
                appState.projectTree,
            ) { userId, tree -> userId to tree }
                .flatMapLatest { (userId, tree) ->
                    val projectId = tree.projectId
                    if (userId.isBlank() || projectId.isNullOrBlank()) {
                        flowOf(MonitorMapCatalog())
                    } else {
                        localMapRepository.observeMaps(userId, projectId).map { maps ->
                            val latestMapsByFloor = maps
                                .filter { it.mapId.isNotBlank() }
                                .groupBy { it.floorId }
                                .mapValues { (_, floorMaps) -> floorMaps.maxBy { it.mapOrder } }
                            val allFloorOptions = tree.roots.toFloorOptions()
                            MonitorMapCatalog(
                                floorOptions = allFloorOptions.mapNotNull { floor ->
                                    latestMapsByFloor[floor.id]?.let { map ->
                                        floor.copy(mapId = map.mapId)
                                    }
                                },
                                mapNamesById = maps.associate { it.mapId to it.mapName },
                            )
                        }
                    }
                }.collectLatest { catalog ->
                    mapNamesById.value = catalog.mapNamesById
                    _uiState.update { current ->
                        val targetSelectedId = current.selectedFloorId
                            ?.takeIf { id -> catalog.floorOptions.any { it.id == id } }
                            ?: catalog.floorOptions.firstOrNull()?.id
                        current.copy(
                            floorOptions = catalog.floorOptions,
                            selectedFloorId = targetSelectedId,
                        )
                    }
                }
        }

        // 观察选中楼层的最新地图，从本地文件加载地图图片字节与几何元数据。
        viewModelScope.launch {
            combine(
                appState.userId,
                appState.projectTree.map { it.projectId }.distinctUntilChanged(),
                uiState.map { it.selectedFloorId }.distinctUntilChanged(),
            ) { userId, projectId, floorId -> Triple(userId, projectId, floorId) }
                .collectLatest { (userId, projectId, floorId) ->
                    if (userId.isBlank() || projectId.isNullOrBlank() || floorId.isNullOrBlank()) {
                        _uiState.update {
                            it.copy(
                                selectedMapId = null,
                                mapImageBytes = null,
                                mapImagePayload = null,
                                roadNetwork = null,
                                mapPoints = emptyList(),
                            )
                        }
                    } else {
                        // 切换楼层后先移除旧地图，避免新楼层的小车短暂叠加在旧楼层地图上。
                        _uiState.update { current ->
                            if (current.selectedFloorId == floorId) {
                                current.copy(
                                    selectedMapId = null,
                                    mapImageBytes = null,
                                    mapImagePayload = null,
                                    roadNetwork = null,
                                    mapPoints = emptyList(),
                                )
                            } else {
                                current
                            }
                        }
                        localMapRepository.observeLatestMapByFloor(userId, projectId, floorId)
                            .collectLatest { map ->
                                if (map == null) {
                                    _uiState.update {
                                        it.copy(
                                            selectedMapId = null,
                                            mapImageBytes = null,
                                            mapImagePayload = null,
                                            roadNetwork = null,
                                            mapPoints = emptyList(),
                                        )
                                    }
                                } else {
                                    val imageBytes = withContext(Dispatchers.IO) {
                                        map.previewRawLocalPath?.let { path ->
                                            runCatching {
                                                File(path).takeIf(File::isFile)?.readBytes()
                                            }.getOrNull()
                                        }
                                    }
                                    val payload = imageBytes?.let { bytes ->
                                        MapImagePayload(
                                            imageBytes = bytes,
                                            mapWidth = map.gridWidth,
                                            mapHeight = map.gridHeight,
                                            resolution = map.resolution.toFloat(),
                                            originX = map.originX,
                                            originY = map.originY,
                                            headingDeg = 0f
                                        )
                                    }
                                    combine(
                                        localMapRepository.observeRoadNetwork(
                                            userId = userId,
                                            projectId = projectId,
                                            mapId = map.mapId,
                                        ),
                                        localMapRepository.observePoints(
                                            userId = userId,
                                            projectId = projectId,
                                            mapId = map.mapId,
                                        ),
                                    ) { roadNetwork, mapPoints -> roadNetwork to mapPoints }
                                        .collectLatest { (roadNetwork, mapPoints) ->
                                            _uiState.update {
                                                it.copy(
                                                    selectedMapId = map.mapId,
                                                    mapImageBytes = imageBytes,
                                                    mapImagePayload = payload,
                                                    roadNetwork = roadNetwork
                                                        .toMonitorRoadNetworkUiState(map.mapId),
                                                    mapPoints = mapPoints
                                                        .toMonitorMapPointUiStates(map.mapId),
                                                )
                                            }
                                        }
                                }
                            }
                    }
                }
        }

        // 订阅设备通信连接状态，具体传输方式由数据层实现。
        viewModelScope.launch {
            messageGateway.connectionState.collect { connected ->
                if (!connected) {
                    stopJoystickContinuousSend(sendStop = false)
                    stopCylinderControl()
                    stopSnapshotLoop()
                    if (_uiState.value.showMapManagementDialog) closeMapManagementDialog()
                }
                _uiState.update { current ->
                    current.copy(
                        isConnected = connected,
                        devices = if (connected) current.devices else current.devices.map {
                            it.copy(online = false, statusText = "MQTT 未连接")
                        },
                        showJoystickDialog = current.showJoystickDialog && connected,
                        activeControlDeviceId = current.activeControlDeviceId?.takeIf { connected },
                        showMapManagementDialog = current.showMapManagementDialog && connected,
                        mapManagementDeviceId = current.mapManagementDeviceId?.takeIf { connected },
                        mapManagementFloorChangeInFlight = false,
                        mapManagementRadarCommandInFlight = null,
                        mapManagementRobotPose = current.mapManagementRobotPose?.takeIf { connected },
                        isMapManagementRelocalizationEditing =
                            current.isMapManagementRelocalizationEditing && connected,
                        mapManagementRelocalizationPosition =
                            current.mapManagementRelocalizationPosition?.takeIf { connected },
                        isMapManagementWaitingForRelocalizationPoint =
                            current.isMapManagementWaitingForRelocalizationPoint && connected,
                        isMapManagementRelocalizationSubmitting = false,
                        joystickMapImagePayload = current.joystickMapImagePayload?.takeIf { connected },
                        joystickRobotPose = current.joystickRobotPose?.takeIf { connected },
                    )
                }
            }
        }

        // 摇杆弹窗使用设备按需返回的实时地图快照，不影响主页面的本地楼层地图。
        viewModelScope.launch {
            messageGateway.mapImagePayload.collect { payload ->
                if (payload == null) return@collect
                _uiState.update { current ->
                    if (current.showJoystickDialog) {
                        current.copy(joystickMapImagePayload = payload)
                    } else {
                        current
                    }
                }
            }
        }

        viewModelScope.launch {
            combine(
                globalAppState.brickForkliftDevices,
                messageGateway.deviceOnlineStates,
                messageGateway.deviceStatuses,
                messageGateway.robotPoses,
                combine(
                    uiState.map { it.selectedFloorId }.distinctUntilChanged(),
                    mapNamesById,
                ) { selectedFloorId, namesById -> selectedFloorId to namesById },
            ) { devices, onlineStates, statuses, poses, floorContext ->
                DeviceRuntimeSnapshot(
                    devices = devices,
                    onlineStates = onlineStates,
                    statuses = statuses,
                    poses = poses,
                    selectedFloorId = floorContext.first,
                    mapNamesById = floorContext.second,
                )
            }.collect { snapshot ->
                latestRobotPoses = snapshot.poses
                latestDeviceStatuses = snapshot.statuses
                val validDeviceIds = snapshot.devices.mapNotNull { it.deviceId }.toSet()
                val currentState = _uiState.value
                val shouldCloseControl = currentState.activeControlDeviceId?.let { deviceId ->
                    deviceId !in validDeviceIds || snapshot.onlineStates[deviceId] != true
                } == true
                val shouldCloseMapManagement = currentState.mapManagementDeviceId?.let { deviceId ->
                    deviceId !in validDeviceIds || snapshot.onlineStates[deviceId] != true
                } == true
                if (shouldCloseControl || shouldCloseMapManagement) {
                    stopJoystickContinuousSend(sendStop = false)
                    stopSnapshotLoop()
                }
                val projectId = appState.projectTree.value.projectId
                val reportedTaskIds = snapshot.statuses.mapValues { (_, status) ->
                    status.taskId.trim()
                        .takeIf { status.taskProjectId == null || status.taskProjectId == projectId }
                        .orEmpty()
                }
                val changedTaskDeviceIds = staleGlobalPathDeviceIds(
                    previousTaskIds = currentTaskIds,
                    reportedTaskIds = reportedTaskIds,
                    globalPaths = currentState.globalPaths,
                )
                changedTaskDeviceIds.forEach(::invalidateGlobalPathRequest)
                currentTaskIds = (currentTaskIds + reportedTaskIds)
                    .filter { (deviceId, taskId) -> deviceId in validDeviceIds && taskId.isNotEmpty() }
                _uiState.update { current ->
                    val activeDeviceId = current.activeControlDeviceId?.takeIf {
                        it in validDeviceIds && snapshot.onlineStates[it] == true
                    }
                    val mapManagementDeviceId = current.mapManagementDeviceId?.takeIf {
                        it in validDeviceIds && snapshot.onlineStates[it] == true
                    }
                    val visiblePoses = filterRobotPosesForFloor(
                        selectedFloorId = snapshot.selectedFloorId,
                        statuses = snapshot.statuses,
                        poses = snapshot.poses,
                    )
                    current.copy(
                        devices = snapshot.devices.mapNotNull { node ->
                            val deviceId = node.deviceId?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                            val status = snapshot.statuses[deviceId]
                            val online = snapshot.onlineStates[deviceId] == true
                            val previous = current.devices.firstOrNull { it.id == deviceId }
                            DeviceItemUiState(
                                id = deviceId,
                                name = node.dictLabel.ifBlank { deviceId },
                                online = online,
                                simulatedElevatorDeviceCode = status?.simulatedElevatorDeviceCode.orEmpty(),
                                currentMapName = resolveCurrentMapName(
                                    mapId = status?.mapId,
                                    mapNamesById = snapshot.mapNamesById,
                                ),
                                battery = status?.takeIf { it.batteryAvailable }?.batteryLevel?.roundToInt(),
                                speed = status?.takeIf { it.chassisStatusAvailable }?.let {
                                    maxOf(abs(it.leftWheelSpeedMps), abs(it.rightWheelSpeedMps)).toFloat()
                                } ?: 0f,
                                statusText = when {
                                    !current.isConnected -> "MQTT 未连接"
                                    !online -> "离线"
                                    status == null -> "等待状态上报"
                                    else -> status.toMonitorStatusText()
                                },
                                details = status?.toDeviceDetailsUiState() ?: DeviceDetailsUiState(),
                                controlMode = resolveMonitorControlMode(
                                    status = status,
                                    previousMode = previous?.controlMode ?: DeviceControlMode.MANUAL,
                                ),
                                pendingControlMode = previous?.pendingControlMode?.takeIf { online },
                                lightingStatus = status?.lightingStatus,
                                pendingLightingStatus = previous?.pendingLightingStatus?.takeIf {
                                    online && status?.lightingStatus != it
                                },
                                taskState = status?.taskState ?: "idle",
                            )
                        },
                        activeControlDeviceId = activeDeviceId,
                        showJoystickDialog = current.showJoystickDialog && activeDeviceId != null,
                        robotPoses = visiblePoses,
                        deviceFloorIds = snapshot.statuses.mapNotNull { (deviceId, status) ->
                            status.currentFloorId.trim().takeIf(String::isNotEmpty)?.let { floorId ->
                                deviceId to floorId
                            }
                        }.toMap(),
                        globalPaths = current.globalPaths - changedTaskDeviceIds,
                        joystickMapImagePayload = if (
                            activeDeviceId != null || mapManagementDeviceId != null
                        ) {
                            current.joystickMapImagePayload
                        } else {
                            null
                        },
                        joystickRobotPose = resolveJoystickRobotPose(activeDeviceId, snapshot.poses),
                        mapManagementDeviceId = mapManagementDeviceId,
                        showMapManagementDialog = current.showMapManagementDialog &&
                            mapManagementDeviceId != null,
                        mapManagementLocatedFloor = mapManagementDeviceId?.let(snapshot.statuses::get)
                            ?.takeIf { it.radarLocalizationReady }?.let { status ->
                                current.floorOptions.firstOrNull { it.id == status.currentFloorId }?.name
                                    ?: status.currentFloorName.takeIf(String::isNotBlank)
                            },
                        mapManagementFloorChangeInFlight = current.mapManagementFloorChangeInFlight &&
                            mapManagementDeviceId != null,
                        mapManagementRadarCommandInFlight = current.mapManagementRadarCommandInFlight
                            ?.takeIf { mapManagementDeviceId != null },
                        mapManagementRobotPose = resolveMapManagementRobotPose(
                            mapManagementDeviceId?.takeIf {
                                val status = snapshot.statuses[it]
                                status?.radarLocalizationReady == true &&
                                    status.localizationMapId == resolveMapManagementFloorOption(
                                        current.mapManagementFloorId.orEmpty(), current.mapManagementFloorOptions,
                                    )?.mapId
                            },
                            snapshot.poses,
                        ),
                        mapManagementLocalizationStatus = if (current.mapManagementFloorChangeInFlight) {
                            current.mapManagementLocalizationStatus
                        } else {
                            val status = mapManagementDeviceId?.let(snapshot.statuses::get)
                            val selectedMap = resolveMapManagementFloorOption(
                                current.mapManagementFloorId.orEmpty(), current.mapManagementFloorOptions,
                            )?.mapId
                            val activeStatus = status?.takeIf {
                                it.localizationMapId == selectedMap &&
                                    it.localizationProjectId == appState.projectTree.value.projectId &&
                                    it.localizationSessionId.isNotBlank()
                            }
                            activeStatus?.toLocalizationStatusText()
                                ?: current.mapManagementLocalizationStatus
                        },
                        mapManagementInitialPoseAllowed = !current.mapManagementFloorChangeInFlight &&
                            current.mapManagementSessionId != null &&
                            mapManagementDeviceId?.let(snapshot.statuses::get)?.let { status ->
                                status.localizationSessionId == current.mapManagementSessionId &&
                                    status.radarSystemStatus != "LocalizationRunning" &&
                                    status.radarLocalizationMessage != "map_load_failed" &&
                                    status.radarLocalizationMessage != "map_not_available"
                            } == true,
                        isMapManagementRelocalizationEditing =
                            current.isMapManagementRelocalizationEditing && mapManagementDeviceId != null,
                        mapManagementRelocalizationPosition =
                            current.mapManagementRelocalizationPosition?.takeIf {
                                mapManagementDeviceId != null
                            },
                        isMapManagementWaitingForRelocalizationPoint =
                            current.isMapManagementWaitingForRelocalizationPoint &&
                                mapManagementDeviceId != null,
                        isMapManagementRelocalizationSubmitting =
                            current.isMapManagementRelocalizationSubmitting &&
                                mapManagementDeviceId != null,
                    )
                }
            }
        }

    }

    fun onEnter() {
        modeSwitchJobs.values.forEach(Job::cancel)
        modeSwitchJobs.clear()
        taskDispatchJobs.values.forEach(Job::cancel)
        taskDispatchJobs.clear()
        lightingControlJobs.values.forEach(Job::cancel)
        lightingControlJobs.clear()
        _uiState.update { current ->
            current.copy(
                devices = current.devices.map {
                    it.copy(pendingControlMode = null, pendingLightingStatus = null)
                },
            )
        }
        if (statusUpdatesJob?.isActive != true) {
            statusUpdatesJob = viewModelScope.launch {
                val result = messageGateway.startDeviceStatusUpdates()
                if (result.isFailure) {
                    _uiState.update { current ->
                        current.copy(
                            isConnected = false,
                            devices = current.devices.map {
                                it.copy(online = false, statusText = "设备状态订阅失败")
                            },
                        )
                    }
                    return@launch
                }
                try {
                    awaitCancellation()
                } finally {
                    messageGateway.stopDeviceStatusUpdates()
                }
            }
        }
    }

    /**
     * 监控 Tab 隐藏时停止页面级交互，但保留设备状态订阅。
     *
     * MonitorViewModel 与 Home 页面共享生命周期；保留订阅可以让设备状态在切回 Tab 时
     * 直接使用最新值，避免先显示默认离线状态再等待下一次状态上报。
     */
    fun onHidden() {
        mapManagementGeneration++
        stopJoystickContinuousSend(sendStop = true)
        stopCylinderControl()
        stopSnapshotLoop()
        closeCameraDialog()
        _uiState.update {
            it.copy(
                showJoystickDialog = false,
                activeControlDeviceId = null,
                showMapManagementDialog = false,
                mapManagementDeviceId = null,
                mapManagementFloorId = null,
                mapManagementFloorChangeInFlight = false,
                mapManagementInitialPoseAllowed = false,
                mapManagementSessionId = null,
                mapManagementLocalizationStatus = "选择楼层后，设置车辆位置与朝向",
                mapManagementRadarCommandInFlight = null,
                mapManagementRobotPose = null,
                cameraPendingDeviceId = null,
                showCameraDialogForDeviceId = null,
                cameraStreamUrl = null,
                joystickMapImagePayload = null,
                joystickRobotPose = null,
            )
        }
    }

    /** 打开实时地图弹窗后立即请求一次地图，并按 Step1 的周期持续刷新。 */
    private fun startSnapshotLoop(deviceId: String) {
        stopSnapshotLoop()
        snapshotJob = viewModelScope.launch {
            while (isActive) {
                val current = _uiState.value
                if (
                    ((current.showJoystickDialog && current.activeControlDeviceId == deviceId) ||
                        (current.showMapManagementDialog && current.mapManagementDeviceId == deviceId)) &&
                    messageGateway.isConnected()
                ) {
                    messageGateway.requestMapSnapshot(
                        deviceId = deviceId,
                        includeOverlay = false,
                    )
                }
                delay(MAP_SNAPSHOT_INTERVAL_MS)
            }
        }
    }

    /** 停止实时地图弹窗的周期请求。 */
    private fun stopSnapshotLoop() {
        snapshotJob?.cancel()
        snapshotJob = null
    }

    /**
     * 切换监控楼层；对应 mapId 由本地地图缓存数据流自动更新。
     *
     * @param floorId 项目树叶子节点 ID。
     */
    fun onFloorSelected(floorId: String) {
        _uiState.update { current ->
            if (current.floorOptions.any { it.id == floorId }) {
                current.copy(selectedFloorId = floorId)
            } else {
                current
            }
        }
    }

    /**
     * 打开指定在线设备的地图管理弹窗。
     *
     * 主要步骤：
     * 1. 仅允许对当前在线设备打开，否则直接忽略；
     * 2. 关闭摇杆相关交互与油缸控制，停止原有快照循环，避免与地图管理弹窗争用实时地图；
     * 3. 通过 [resolveMapManagementInitialFloorId] 确定初始楼层（优先设备上报 → 主页选中 → 首个有效楼层）；
     * 4. 重置弹窗状态（含重定位编辑相关字段）并启动快照循环周期性拉取该设备的实时地图。
     *
     * @param deviceId 目标设备编码。
     */
    fun openMapManagementDialog(deviceId: String) {
        val current = _uiState.value
        if (current.devices.none { it.id == deviceId && it.online }) return
        mapManagementGeneration++
        mapManagementPreviewJob?.cancel()
        mapManagementLoadJob?.cancel()
        stopJoystickContinuousSend(sendStop = true)
        stopCylinderControl()
        stopSnapshotLoop()
        val preferredFloor = appState.deviceLocationDialogState.value.devices
            .firstOrNull { it.devCode == deviceId }?.selectedFloorId
        val initialFloorId = resolveMapManagementFloorOption(preferredFloor.orEmpty(), current.floorOptions)?.id
            ?: resolveMapManagementInitialFloorId(
                deviceFloorId = latestDeviceStatuses[deviceId]?.currentFloorId,
                pageFloorId = current.selectedFloorId,
                floorOptions = current.floorOptions,
            )
        _uiState.update {
            it.copy(
                showJoystickDialog = false,
                activeControlDeviceId = null,
                showMapManagementDialog = true,
                mapManagementDeviceId = deviceId,
                mapManagementFloorId = initialFloorId,
                mapManagementDeviceFloors = null,
                mapManagementPreviewLoading = false,
                mapManagementPreviewError = null,
                mapManagementFloorChangeInFlight = false,
                mapManagementInitialPoseAllowed = false,
                mapManagementSessionId = null,
                mapManagementLocalizationStatus = "选择楼层后，设置车辆位置与朝向",
                mapManagementRadarCommandInFlight = null,
                joystickMapImagePayload = null,
                joystickRobotPose = null,
                mapManagementRobotPose = null,
                isMapManagementRelocalizationEditing = false,
                mapManagementRelocalizationPosition = null,
                mapManagementRelocalizationHeadingDeg = 0f,
                isMapManagementWaitingForRelocalizationPoint = false,
                isMapManagementRelocalizationSubmitting = false,
            )
        }
        if (initialFloorId != null) selectMapManagementFloor(initialFloorId)
        else retryMapManagementPreview()
    }

    /**
     * 关闭地图管理弹窗并停止实时地图刷新。
     *
     * 关闭后旧请求的回复不会更新新弹窗。已下发的设备操作由设备继续处理。
     */
    fun closeMapManagementDialog() {
        mapManagementGeneration++
        mapManagementPreviewJob?.cancel()
        mapManagementLoadJob?.cancel()
        stopSnapshotLoop()
        _uiState.update {
            it.copy(
                showMapManagementDialog = false,
                mapManagementDeviceId = null,
                mapManagementFloorId = null,
                mapManagementDeviceFloors = null,
                mapManagementPreviewLoading = false,
                mapManagementPreviewError = null,
                mapManagementFloorChangeInFlight = false,
                mapManagementInitialPoseAllowed = false,
                mapManagementSessionId = null,
                mapManagementLocalizationStatus = "选择楼层后，设置车辆位置与朝向",
                mapManagementRadarCommandInFlight = null,
                mapManagementRobotPose = null,
                joystickMapImagePayload = null,
                isMapManagementRelocalizationEditing = false,
                mapManagementRelocalizationPosition = null,
                mapManagementRelocalizationHeadingDeg = 0f,
                isMapManagementWaitingForRelocalizationPoint = false,
                isMapManagementRelocalizationSubmitting = false,
            )
        }
    }

    private var mapManagementGeneration = 0L

    fun selectMapManagementFloor(floorId: String) {
        val current = _uiState.value
        if (!current.showMapManagementDialog || current.mapManagementFloorChangeInFlight ||
            current.mapManagementRadarCommandInFlight != null || current.isMapManagementRelocalizationEditing
        ) return
        val deviceId = current.mapManagementDeviceId ?: return
        val floor = resolveMapManagementFloorOption(floorId, current.mapManagementFloorOptions) ?: return
        val projectId = appState.projectTree.value.projectId ?: return
        mapManagementGeneration++
        val status = latestDeviceStatuses[deviceId]?.takeIf {
            it.localizationProjectId == projectId && it.localizationMapId == floor.mapId &&
                it.localizationSessionId.isNotBlank()
        }
        val session = status?.takeIf {
            it.radarLocalizationMessage !in setOf("idle", "mapping", "map_loading",
                "waiting_for_map", "map_load_failed", "map_not_available")
        }?.localizationSessionId
        _uiState.update { it.copy(
            mapManagementFloorId = floor.id,
            mapManagementInitialPoseAllowed = session != null && status?.radarSystemStatus != "LocalizationRunning",
            mapManagementSessionId = session,
            joystickMapImagePayload = null,
            mapManagementLocalizationStatus = status?.toLocalizationStatusText() ?: "请选择「加载地图」",
        ) }
        retryMapManagementPreview()
    }

    fun retryMapManagementPreview(skipCachedPreview: Boolean = false) {
        val state = _uiState.value
        if (!state.showMapManagementDialog) return
        val deviceId = state.mapManagementDeviceId ?: return
        val tree = appState.projectTree.value
        val projectId = tree.projectId ?: run {
            _uiState.update {
                it.copy(mapManagementPreviewLoading = false, mapManagementPreviewError = "请先选择项目")
            }
            return
        }
        val floor = resolveMapManagementFloorOption(state.mapManagementFloorId.orEmpty(), state.mapManagementFloorOptions)
        val generation = mapManagementGeneration
        mapManagementPreviewJob?.cancel()
        _uiState.update { it.copy(mapManagementPreviewLoading = true, mapManagementPreviewError = null) }
        mapManagementPreviewJob = viewModelScope.launch {
            try {
                if (floor == null) {
                    val maps = messageGateway.requestSavedMaps(deviceId).getOrThrow()
                    val options = resolveDeviceMapManagementFloors(tree.roots.toFloorOptions(), maps)
                    val initial = resolveMapManagementInitialFloorId(
                        latestDeviceStatuses[deviceId]?.currentFloorId, state.selectedFloorId, options,
                    ) ?: error("当前项目没有可用于重定位的已保存地图")
                    if (generation != mapManagementGeneration || !_uiState.value.showMapManagementDialog ||
                        appState.projectTree.value.projectId != projectId) return@launch
                    _uiState.update {
                        it.copy(mapManagementDeviceFloors = options, mapManagementPreviewLoading = false)
                    }
                    selectMapManagementFloor(initial)
                } else {
                    val image = readMapManagementPreview(deviceId, projectId, floor.mapId, skipCachedPreview)
                    if (generation != mapManagementGeneration || !_uiState.value.showMapManagementDialog ||
                        appState.projectTree.value.projectId != projectId) return@launch
                    _uiState.update { it.copy(joystickMapImagePayload = image, mapManagementPreviewLoading = false) }
                }
            } catch (error: Exception) {
                if (!isActive || (error is CancellationException && error !is TimeoutCancellationException)) throw error
                if (generation == mapManagementGeneration && _uiState.value.showMapManagementDialog &&
                    appState.projectTree.value.projectId == projectId) {
                    val message = if (error is TimeoutCancellationException) {
                        "地图预览请求超时，请重试"
                    } else {
                        error.message ?: "地图预览加载失败"
                    }
                    _uiState.update {
                        it.copy(mapManagementPreviewLoading = false, mapManagementPreviewError = message)
                    }
                }
            }
        }
    }

    private suspend fun readMapManagementPreview(
        deviceId: String,
        projectId: String,
        mapId: String,
        skipCachedPreview: Boolean,
    ): MapImagePayload {
        val local = withContext(Dispatchers.IO) {
            val map = localMapRepository.getMap(appState.userId.value, projectId, mapId)
                ?: return@withContext null
            val bytes = map.previewRawLocalPath?.takeUnless { skipCachedPreview }?.let { path ->
                runCatching { File(path).readBytes() }.getOrNull()?.takeIf { it.hasMapImageDimensions() }
            } ?: run {
                val grid = File(map.rawGridLocalPath)
                pgmMapDecoder.decode(grid, File(grid, "map.yaml")).getOrNull()?.bytes
            }
            bytes?.let { createMonitorLocalMapImagePayload(map, it) }
        }
        if (local != null) return local
        val remote = messageGateway.requestSavedPreview(deviceId, mapId).getOrThrow()
        check(withContext(Dispatchers.Default) { remote.imageBytes.hasMapImageDimensions() }) { "设备返回的预览图片无法读取" }
        return remote
    }

    fun loadMapForLocalization() {
        val current = _uiState.value
        val deviceId = current.mapManagementDeviceId ?: return
        val projectId = appState.projectTree.value.projectId ?: return
        val floor = resolveMapManagementFloorOption(current.mapManagementFloorId.orEmpty(), current.mapManagementFloorOptions) ?: return
        if (current.mapManagementFloorChangeInFlight || current.isMapManagementRelocalizationEditing ||
            current.isMapManagementRelocalizationSubmitting ||
            current.mapManagementRadarCommandInFlight != null || !messageGateway.isConnected()
        ) return
        val generation = mapManagementGeneration
        _uiState.update { it.copy(
            mapManagementFloorChangeInFlight = true, mapManagementInitialPoseAllowed = false,
            mapManagementSessionId = null, mapManagementLocalizationStatus = "正在加载地图…",
        ) }
        mapManagementLoadJob = viewModelScope.launch {
            val result: Result<String> = try {
                withTimeoutOrNull(LOCALIZATION_MAP_LOAD_TIMEOUT_MS) {
                    val publishedMap = localMapRepository.getMap(appState.userId.value, projectId, floor.mapId)
                    messageGateway.prepareLocalizationMap(
                        deviceId, floor.mapId, java.util.UUID.randomUUID().toString(),
                        syncProjectIndex = publishedMap != null,
                    )
                } ?: Result.failure(IllegalStateException("等待设备超时，请确认设备状态后重试"))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (generation != mapManagementGeneration) return@launch
            _uiState.update { it.copy(
                mapManagementFloorChangeInFlight = false,
                mapManagementInitialPoseAllowed = result.isSuccess,
                mapManagementSessionId = result.getOrNull(),
                mapManagementLocalizationStatus = result.fold(
                    onSuccess = { "地图已加载，点击「开启重定位」" },
                    onFailure = { "地图加载失败：${it.message ?: "请重试"}" },
                ),
            ) }
            if (result.isSuccess && _uiState.value.joystickMapImagePayload == null &&
                !_uiState.value.mapManagementPreviewLoading) retryMapManagementPreview()
        }
    }

    fun sendMapManagementRadarCommand(command: CreateMapRadarCommand) {
        val current = _uiState.value
        if (command != CreateMapRadarCommand.ENTER_LOCALIZATION ||
            !current.canOpenMapManagementRelocalization || current.isMapManagementRelocalizationEditing
        ) return
        val deviceId = current.mapManagementDeviceId ?: return
        val session = current.mapManagementSessionId ?: return
        val floor = resolveMapManagementFloorOption(current.mapManagementFloorId.orEmpty(), current.mapManagementFloorOptions) ?: return
        val generation = mapManagementGeneration
        _uiState.update { it.copy(mapManagementRadarCommandInFlight = command) }
        viewModelScope.launch {
            val result = messageGateway.armRelocalization(deviceId, floor.mapId, session)
            if (generation != mapManagementGeneration) return@launch
            _uiState.update { it.copy(mapManagementRadarCommandInFlight = null) }
            result.onSuccess { openMapManagementRelocalizationEditor() }
                .onFailure { ToastUtils.showError(it.message ?: "开启重定位失败") }
        }
    }

    private fun openMapManagementRelocalizationEditor() {
        val current = _uiState.value
        if (!current.showMapManagementDialog || current.joystickMapImagePayload == null ||
            current.isMapManagementRelocalizationEditing
        ) return
        _uiState.update {
            it.copy(
                isMapManagementRelocalizationEditing = true,
                mapManagementRelocalizationPosition = null,
                mapManagementRelocalizationHeadingDeg = 0f,
                isMapManagementWaitingForRelocalizationPoint = true,
                isMapManagementRelocalizationSubmitting = false,
            )
        }
    }

    /**
     * 进入「等待地图点选」模式，让画布把下一次点击作为重定位坐标。
     *
     * 仅在编辑态且未提交时生效，避免与正在下发的请求冲突。
     */
    fun beginMapManagementRelocalizationPointSelection() {
        _uiState.update { state ->
            if (!state.isMapManagementRelocalizationEditing ||
                state.isMapManagementRelocalizationSubmitting
            ) {
                state
            } else {
                state.copy(isMapManagementWaitingForRelocalizationPoint = true)
            }
        }
    }

    /**
     * 更新地图管理重定位位置（地图点选与 X/Y 输入共用）。
     *
     * 非编辑态或提交中直接忽略；选点必须落在实时地图有效范围内，否则 Toast 报错并保持原值。
     * 校验通过时同步清除「等待点选」标志。
     *
     * 先做一次轻量前置校验以避免无谓的 Toast/状态更新，再在 `update` 内基于最新状态二次校验，
     * 保证并发情况下仍以最新状态为准。
     */
    fun updateMapManagementRelocalizationPosition(point: MapWorldPoint) {
        val current = _uiState.value
        if (!current.isMapManagementRelocalizationEditing ||
            current.isMapManagementRelocalizationSubmitting
        ) return
        if (current.joystickMapImagePayload?.containsWorldPoint(point) != true) {
            ToastUtils.showError("重定位点必须位于当前地图有效范围内")
            return
        }
        _uiState.update { state ->
            if (!state.isMapManagementRelocalizationEditing ||
                state.isMapManagementRelocalizationSubmitting
            ) return@update state
            if (state.joystickMapImagePayload?.containsWorldPoint(point) == true) {
                state.copy(
                    mapManagementRelocalizationPosition = point,
                    isMapManagementWaitingForRelocalizationPoint = false,
                )
            } else state
        }
    }

    /**
     * 更新地图管理重定位航向角（度）。
     *
     * 拒绝 NaN/Infinity 输入，并把合法值裁剪到 `-180f..180f`；非编辑态或提交中忽略。
     */
    fun updateMapManagementRelocalizationHeading(headingDeg: Float) {
        if (!headingDeg.isFinite()) return
        _uiState.update { state ->
            if (!state.isMapManagementRelocalizationEditing ||
                state.isMapManagementRelocalizationSubmitting
            ) {
                state
            } else {
                state.copy(
                    mapManagementRelocalizationHeadingDeg = headingDeg.coerceIn(-180f, 180f),
                )
            }
        }
    }

    /**
     * 取消地图管理重定位编辑，复位编辑相关状态。
     *
     * 先退出编辑，再通知设备解除待输入初始位姿的状态。
     */
    fun cancelMapManagementRelocalization() {
        val state = _uiState.value
        if (!state.isMapManagementRelocalizationEditing || state.isMapManagementRelocalizationSubmitting) return
        _uiState.update { it.resetMapManagementRelocalization() }
        val deviceId = state.mapManagementDeviceId ?: return
        val session = state.mapManagementSessionId ?: return
        val floor = resolveMapManagementFloorOption(
            state.mapManagementFloorId.orEmpty(), state.mapManagementFloorOptions,
        ) ?: return
        val generation = mapManagementGeneration
        _uiState.update { it.copy(isMapManagementRelocalizationSubmitting = true) }
        viewModelScope.launch {
            val result = messageGateway.armRelocalization(deviceId, floor.mapId, session, armed = false)
            if (generation != mapManagementGeneration) return@launch
            _uiState.update { it.copy(isMapManagementRelocalizationSubmitting = false) }
            result.onFailure { ToastUtils.showError("未确认设备已取消重定位：${it.message ?: "可关闭页面"}") }
        }
    }

    fun saveMapManagementRelocalization() {
        val state = _uiState.value
        val deviceId = state.mapManagementDeviceId ?: return
        val position = state.mapManagementRelocalizationPosition ?: return
        val session = state.mapManagementSessionId ?: return
        if (!state.canSaveMapManagementRelocalization || !messageGateway.isConnected()) {
            if (!messageGateway.isConnected()) ToastUtils.showError("设备未连接，无法请求重定位")
            return
        }
        _uiState.update { it.copy(isMapManagementRelocalizationSubmitting = true) }
        val generation = mapManagementGeneration
        viewModelScope.launch {
            val result = messageGateway.submitInitialPose(
                deviceId = deviceId,
                sessionId = session,
                pose = DevicePosePayload(
                    x = position.x,
                    y = position.y,
                    headingDeg = state.mapManagementRelocalizationHeadingDeg,
                ),
            )
            val outcome = result.mapCatching { attempt ->
                val status = kotlinx.coroutines.withTimeout(45_000L) {
                    messageGateway.deviceStatuses.first { statuses ->
                        val reply = statuses[deviceId]
                        reply?.localizationSessionId == session && reply.localizationAttemptId == attempt &&
                            (reply.radarLocalizationReady || reply.radarSystemStatus == "LocalizationFailed")
                    }.getValue(deviceId)
                }
                check(status.radarLocalizationReady) { status.toLocalizationStatusText() }
            }
            if (generation != mapManagementGeneration) return@launch
            _uiState.update { current ->
                if (generation != mapManagementGeneration || current.mapManagementDeviceId != deviceId ||
                    !current.isMapManagementRelocalizationEditing
                ) {
                    current
                } else {
                    outcome.fold(
                        onSuccess = { current.resetMapManagementRelocalization() },
                        onFailure = {
                            current.copy(isMapManagementRelocalizationSubmitting = false)
                        },
                    )
                }
            }
            outcome.fold(
                onSuccess = { ToastUtils.showSuccess("重定位成功") },
                onFailure = { error ->
                    ToastUtils.showError(error.message ?: "重定位未完成，请调整位姿后重试")
                },
            )
        }
    }

    /**
     * 向指定设备发送开始运输指令。
     *
     * 仅处理当前固定联调设备；发送前会校验 MQTT 连接状态及设备最近上报的任务 ID，
     * 指令结果通过 Toast 提示用户。
     *
     * @param deviceId 需要开始任务的设备编码。
     */
    fun startTaskForDevice(deviceId: String) {
        if (taskDispatchJobs[deviceId]?.isActive == true) return
        if (_uiState.value.devices.none { it.id == deviceId }) return
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法开始任务")
            return
        }
        val taskId = currentTaskIds[deviceId]
        if (taskId == null) {
            ToastUtils.showError("车辆未选定当前项目的任务，请先在任务管理中同步任务")
            return
        }
        val pathRequestGeneration = prepareGlobalPathRequest(deviceId, taskId)
        executeTaskAfterEnsuringAutomaticMode(
            deviceId = deviceId,
            taskId = taskId,
            successMessage = "开始运输指令发送成功",
            sendTask = { messageGateway.startTask(deviceId, taskId) },
            onTaskSuccess = { startGlobalPathPolling(deviceId, taskId, pathRequestGeneration) },
        )
    }

    /**
     * 向指定设备发送继续运输指令。
     *
     * @param deviceId 需要继续任务的设备编码。
     */
    fun continueTaskForDevice(deviceId: String) {
        if (taskDispatchJobs[deviceId]?.isActive == true) return
        if (_uiState.value.devices.none { it.id == deviceId }) return
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法继续任务")
            return
        }
        val taskId = currentTaskIds[deviceId]
        if (taskId == null) {
            ToastUtils.showError("设备尚未上报任务 ID，无法继续任务")
            return
        }
        val continueToken = latestDeviceStatuses[deviceId]
            ?.takeIf { it.taskId == taskId }?.taskContinueToken.orEmpty()
        val pathRequestGeneration = prepareGlobalPathRequest(deviceId, taskId)
        executeTaskAfterEnsuringAutomaticMode(
            deviceId = deviceId,
            taskId = taskId,
            successMessage = "继续运输指令发送成功",
            sendTask = { messageGateway.continueTask(deviceId, taskId, continueToken) },
            onTaskSuccess = { startGlobalPathPolling(deviceId, taskId, pathRequestGeneration) },
        )
    }

    /**
     * 向指定设备发送暂停运输指令。
     *
     * @param deviceId 需要暂停任务的设备编码。
     */
    fun pauseTaskForDevice(deviceId: String) {
        if (_uiState.value.devices.none { it.id == deviceId }) return
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法暂停任务")
            return
        }
        val taskId = currentTaskIds[deviceId]
        if (taskId == null) {
            ToastUtils.showError("设备尚未上报任务 ID，无法暂停任务")
            return
        }
        viewModelScope.launch {
            messageGateway.pauseTask(deviceId, taskId).fold(
                onSuccess = { ToastUtils.showSuccess("暂停运输指令发送成功") },
                onFailure = { ToastUtils.showError(it.message ?: "指令发送失败") },
            )
        }
    }

    /**
     * 向指定设备发送停止运输指令。
     *
     * 仅处理当前固定联调设备；发送前会校验 MQTT 连接状态及设备最近上报的任务 ID，
     * 指令结果通过 Toast 提示用户。
     *
     * @param deviceId 需要停止任务的设备编码。
     */
    fun stopTaskForDevice(deviceId: String) {
        if (_uiState.value.devices.none { it.id == deviceId }) return
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法结束任务")
            return
        }
        val taskId = currentTaskIds[deviceId]
        if (taskId == null) {
            ToastUtils.showError("设备尚未上报任务 ID，无法停止任务")
            return
        }
        viewModelScope.launch {
            messageGateway.stopTask(deviceId, taskId).fold(
                onSuccess = {
                    clearGlobalPath(deviceId)
                    ToastUtils.showSuccess("停止运输指令发送成功")
                },
                onFailure = { ToastUtils.showError(it.message ?: "指令发送失败") },
            )
        }
    }

    suspend fun controlElevatorPanel(deviceId: String, action: ElevatorPanelAction, floor: Int?) =
        messageGateway.controlElevator(deviceId, action, floor)

    /** 请求释放指定设备占用的电梯，按设备业务回复提示结果。 */
    fun releaseElevatorForDevice(deviceId: String) {
        if (_uiState.value.devices.none { it.id == deviceId }) return
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法释放电梯")
            return
        }
        if (!elevatorReleaseInFlight.add(deviceId)) return
        viewModelScope.launch {
            try {
                messageGateway.releaseElevator(deviceId).fold(
                    onSuccess = { reply ->
                        if (reply.isSuccess && reply.released == true) {
                            ToastUtils.showSuccess("电梯释放成功")
                        } else {
                            ToastUtils.showError("设备未确认释放电梯")
                        }
                    },
                    onFailure = { error ->
                        val message = if (error is TimeoutCancellationException) {
                            "等待设备释放电梯回复超时"
                        } else {
                            error.message?.takeIf(String::isNotBlank) ?: "电梯释放失败"
                        }
                        ToastUtils.showError(message)
                    },
                )
            } finally {
                elevatorReleaseInFlight.remove(deviceId)
            }
        }
    }

    /**
     * 显示或隐藏遥控摇杆弹窗。
     *
     * 隐藏弹窗时会停止摇杆按住/锁定状态下的周期发送，并向设备发送一次归零停止位置。
     *
     * @param show 是否显示遥控摇杆弹窗。
     */
    fun toggleJoystickDialog(deviceId: String?, show: Boolean) {
        val resolvedDeviceId = deviceId?.takeIf { target ->
            _uiState.value.devices.any { it.id == target && it.online }
        }
        val shouldShow = show && resolvedDeviceId != null
        if (!shouldShow) {
            stopJoystickContinuousSend(sendStop = true)
            stopCylinderControl()
            stopSnapshotLoop()
        }
        _uiState.update {
            it.copy(
                showJoystickDialog = shouldShow,
                activeControlDeviceId = if (shouldShow) resolvedDeviceId else null,
                joystickMapImagePayload = null,
                joystickRobotPose = if (shouldShow) {
                    resolveJoystickRobotPose(resolvedDeviceId, latestRobotPoses)
                } else {
                    null
                },
            )
        }
        if (shouldShow) {
            closeMapManagementDialog()
            startSnapshotLoop(checkNotNull(resolvedDeviceId))
        }
    }

    /** 开启推流成功后显示摄像头浮窗；隐藏时立即关闭 UI 并通知设备停止推流。 */
    fun toggleCameraDialog(deviceId: String?, show: Boolean) {
        val resolvedDeviceId = deviceId?.trim()?.takeIf(String::isNotEmpty)
        if (show && resolvedDeviceId != null) {
            openCameraDialog(resolvedDeviceId)
        } else {
            closeCameraDialog(resolvedDeviceId)
        }
    }

    private fun openCameraDialog(deviceId: String) {
        val currentState = _uiState.value
        if (
            cameraControlDeviceId == deviceId &&
            (currentState.cameraPendingDeviceId == deviceId ||
                currentState.showCameraDialogForDeviceId == deviceId)
        ) {
            return
        }

        val previousDeviceId = cameraControlDeviceId
        cameraControlDeviceId = deviceId
        cameraOpenJob?.cancel()
        _uiState.update {
            it.copy(
                cameraPendingDeviceId = deviceId,
                showCameraDialogForDeviceId = null,
                cameraStreamUrl = null,
            )
        }
        cameraOpenJob = viewModelScope.launch {
            cameraControlMutex.withLock {
                if (previousDeviceId != null && previousDeviceId != deviceId) {
                    disableVideoStream(previousDeviceId)
                }
                if (cameraControlDeviceId != deviceId) return@withLock

                messageGateway.setVideoStreamEnabled(deviceId, enabled = true).fold(
                    onSuccess = { reply ->
                        if (cameraControlDeviceId != deviceId) return@fold
                        val playUrl = reply.playUrl?.trim()?.takeIf(String::isNotEmpty)
                        if (playUrl != null) {
                            _uiState.update {
                                it.copy(
                                    cameraPendingDeviceId = null,
                                    showCameraDialogForDeviceId = deviceId,
                                    cameraStreamUrl = playUrl,
                                )
                            }
                        } else {
                            cameraControlDeviceId = null
                            _uiState.update {
                                it.copy(
                                    cameraPendingDeviceId = null,
                                    showCameraDialogForDeviceId = null,
                                    cameraStreamUrl = null,
                                )
                            }
                            disableVideoStream(deviceId, showFailure = false)
                            ToastUtils.showError("设备未返回可用的视频推流地址")
                        }
                    },
                    onFailure = { error ->
                        if (cameraControlDeviceId != deviceId) return@fold
                        cameraControlDeviceId = null
                        _uiState.update {
                            it.copy(
                                cameraPendingDeviceId = null,
                                showCameraDialogForDeviceId = null,
                                cameraStreamUrl = null,
                            )
                        }
                        ToastUtils.showError(error.message ?: "视频推流开启失败")
                    },
                )
            }
        }
    }

    private fun closeCameraDialog(deviceId: String? = null) {
        val targetDeviceId = cameraControlDeviceId
            ?: deviceId
            ?: _uiState.value.showCameraDialogForDeviceId
            ?: _uiState.value.cameraPendingDeviceId
        cameraControlDeviceId = null
        cameraOpenJob?.cancel()
        cameraOpenJob = null
        _uiState.update {
            it.copy(
                cameraPendingDeviceId = null,
                showCameraDialogForDeviceId = null,
                cameraStreamUrl = null,
            )
        }
        if (targetDeviceId != null) {
            viewModelScope.launch {
                cameraControlMutex.withLock {
                    disableVideoStream(targetDeviceId)
                }
            }
        }
    }

    private suspend fun disableVideoStream(
        deviceId: String,
        showFailure: Boolean = true,
    ) {
        messageGateway.setVideoStreamEnabled(deviceId, enabled = false)
            .fold(
                onSuccess = { reply ->
                    if (showFailure && reply.enabled != false) {
                        ToastUtils.showError("设备未确认关闭视频推流")
                    }
                },
                onFailure = { error ->
                    if (showFailure) {
                        ToastUtils.showError(error.message ?: "视频推流关闭失败，设备可能仍在推流")
                    }
                },
            )
    }

    /** 响应用户操作开关，发布设备模式切换；按钮状态只随设备上报变化。 */
    fun onManualModeSwitchClicked(deviceId: String, enabled: Boolean) {
        val device = _uiState.value.devices.firstOrNull { it.id == deviceId } ?: return
        val targetMode = if (enabled) DeviceControlMode.MANUAL else DeviceControlMode.AUTOMATIC
        if (!device.online || device.pendingControlMode != null || device.controlMode == targetMode) return

        modeSwitchJobs.remove(deviceId)?.cancel()
        prepareControlModeSwitch(deviceId, targetMode)
        modeSwitchJobs[deviceId] = viewModelScope.launch {
            val confirmation = publishControlModeAndAwaitConfirmation(deviceId, targetMode)
            clearPendingControlMode(deviceId)
            confirmation.fold(
                onSuccess = { confirmed ->
                    if (!confirmed) ToastUtils.showError("设备未在 5 秒内确认模式切换")
                },
                onFailure = { ToastUtils.showError(it.message ?: "模式切换指令发送失败") },
            )
            modeSwitchJobs.remove(deviceId)
        }
    }

    /** 按关闭、近光、远光顺序循环控制，并等待综合状态确认实际照明状态。 */
    fun onLightingControlClicked(deviceId: String) {
        val device = _uiState.value.devices.firstOrNull { it.id == deviceId } ?: return
        val targetStatus = nextLightingStatus(device.lightingStatus) ?: return
        if (!device.lightingControlEnabled) return

        lightingControlJobs.remove(deviceId)?.cancel()
        _uiState.update { current ->
            current.copy(
                devices = current.devices.map {
                    if (it.id == deviceId) it.copy(pendingLightingStatus = targetStatus) else it
                },
            )
        }
        lightingControlJobs[deviceId] = viewModelScope.launch {
            val result = publishLightingAndAwaitConfirmation(deviceId, targetStatus)
            clearPendingLightingStatus(deviceId)
            result.fold(
                onSuccess = { confirmed ->
                    if (!confirmed) ToastUtils.showError("设备未在 5 秒内确认灯光切换")
                },
                onFailure = { ToastUtils.showError(it.message ?: "灯光控制指令发送失败") },
            )
            lightingControlJobs.remove(deviceId)
        }
    }

    private suspend fun publishLightingAndAwaitConfirmation(
        deviceId: String,
        targetStatus: Int,
    ): Result<Boolean> {
        val publishResult = messageGateway.setLighting(deviceId, targetStatus)
        if (publishResult.isFailure) {
            return Result.failure(
                publishResult.exceptionOrNull() ?: IllegalStateException("灯光控制指令发送失败"),
            )
        }
        val confirmed = withTimeoutOrNull(LIGHTING_CONFIRM_TIMEOUT_MS) {
            messageGateway.deviceStatuses
                .map { statuses -> statuses[deviceId]?.lightingStatus }
                .first { status -> status == targetStatus }
        } != null
        return Result.success(confirmed)
    }

    private fun clearPendingLightingStatus(deviceId: String) {
        _uiState.update { current ->
            current.copy(
                devices = current.devices.map {
                    if (it.id == deviceId) it.copy(pendingLightingStatus = null) else it
                },
            )
        }
    }

    /** 开始/继续任务前确保自动模式；模式失败或超时仍按业务约定发送任务命令。 */
    private fun executeTaskAfterEnsuringAutomaticMode(
        deviceId: String,
        taskId: String,
        successMessage: String,
        sendTask: suspend () -> Result<Unit>,
        onTaskSuccess: () -> Unit,
    ) {
        if (latestDeviceStatuses[deviceId]?.radarLocalizationReady != true ||
            (_uiState.value.mapManagementDeviceId == deviceId && _uiState.value.mapManagementFloorChangeInFlight)
        ) {
            ToastUtils.showError("请先加载地图并完成车辆重定位")
            openMapManagementDialog(deviceId)
            return
        }
        val device = _uiState.value.devices.firstOrNull { it.id == deviceId } ?: return
        val dispatch: suspend () -> Unit = {
            if (currentTaskIds[deviceId] == taskId) {
                sendTaskWithToast(successMessage, sendTask, onTaskSuccess)
            } else {
                ToastUtils.showError("车辆任务已变化，请核对后再操作")
            }
        }
        if (device.controlMode == DeviceControlMode.AUTOMATIC) {
            taskDispatchJobs[deviceId] = viewModelScope.launch { dispatch() }
            return
        }

        modeSwitchJobs.remove(deviceId)?.cancel()
        prepareControlModeSwitch(deviceId, DeviceControlMode.AUTOMATIC)
        val job = viewModelScope.launch {
            val confirmation = publishControlModeAndAwaitConfirmation(
                deviceId = deviceId,
                targetMode = DeviceControlMode.AUTOMATIC,
            )
            clearPendingControlMode(deviceId)
            if (confirmation.getOrNull() != true) {
                ToastUtils.showError(confirmation.exceptionOrNull()?.message ?: "设备未确认自动模式，任务未启动")
                modeSwitchJobs.remove(deviceId)
                return@launch
            }
            modeSwitchJobs.remove(deviceId)
            dispatch()
        }
        modeSwitchJobs[deviceId] = job
        taskDispatchJobs[deviceId] = job
    }

    private fun prepareControlModeSwitch(deviceId: String, targetMode: DeviceControlMode) {
        if (targetMode == DeviceControlMode.AUTOMATIC && _uiState.value.activeControlDeviceId == deviceId) {
            stopJoystickContinuousSend(sendStop = false)
            latestJoystickPosition = JoystickPosition(0f, 0f, 0f, 0f, 0f)
            _uiState.update { it.copy(lastPosition = latestJoystickPosition) }
            sendJoystickPosition(latestJoystickPosition, force = true)
        }
        _uiState.update { current ->
            current.copy(devices = current.devices.map {
                if (it.id == deviceId) it.copy(pendingControlMode = targetMode) else it
            })
        }
    }

    private suspend fun publishControlModeAndAwaitConfirmation(
        deviceId: String,
        targetMode: DeviceControlMode,
    ): Result<Boolean> {
        val publishResult = messageGateway.setControlMode(deviceId, targetMode)
        if (publishResult.isFailure) {
            return Result.failure(
                publishResult.exceptionOrNull() ?: IllegalStateException("模式切换指令发送失败"),
            )
        }
        val confirmed = withTimeoutOrNull(CONTROL_MODE_CONFIRM_TIMEOUT_MS) {
            messageGateway.deviceStatuses
                .map { statuses -> statuses[deviceId]?.resolvedControlMode() }
                .first { mode -> mode == targetMode }
        } != null
        return Result.success(confirmed)
    }

    private suspend fun sendTaskWithToast(
        successMessage: String,
        sendTask: suspend () -> Result<Unit>,
        onTaskSuccess: () -> Unit,
    ) {
        sendTask().fold(
            onSuccess = {
                ToastUtils.showSuccess(successMessage)
                onTaskSuccess()
            },
            onFailure = {
                val message = if (it is TimeoutCancellationException) {
                    "未收到任务回执，请刷新车辆状态后再操作"
                } else {
                    it.message ?: "指令发送失败"
                }
                ToastUtils.showError(message)
            },
        )
    }

    /** 任务命令发出前取消旧查询；仅当任务 ID 不同时移除已展示路径。 */
    private fun prepareGlobalPathRequest(deviceId: String, taskId: String): Long {
        val generation = invalidateGlobalPathRequest(deviceId)
        _uiState.update { current ->
            val displayedPath = current.globalPaths[deviceId]
            if (displayedPath != null && displayedPath.taskId != taskId) {
                current.copy(globalPaths = current.globalPaths - deviceId)
            } else {
                current
            }
        }
        return generation
    }

    /** 任务命令成功后轮询设备全局路径，查询总时长不超过固定窗口。 */
    private fun startGlobalPathPolling(deviceId: String, taskId: String, generation: Long) {
        if (globalPathRequestGenerations[deviceId] != generation || currentTaskIds[deviceId] != taskId) {
            return
        }
        globalPathJobs.remove(deviceId)?.cancel()
        val previousPathVersion = lastAcceptedPathVersions[deviceId]
            ?: _uiState.value.globalPaths[deviceId]?.segments?.lastOrNull()?.pathVersion
        val job = viewModelScope.launch {
            var terminalError: String? = null
            var lastRequestError: Throwable? = null
            var navigationPathNotAvailable = false
            val resolvedSegment = withTimeoutOrNull(GLOBAL_PATH_FETCH_TIMEOUT_MS.milliseconds) {
                while (isActive) {
                    messageGateway.requestGlobalPath(
                        deviceId = deviceId,
                        timeoutMs = GLOBAL_PATH_REQUEST_TIMEOUT_MS,
                    ).fold(
                        onSuccess = { reply ->
                            lastRequestError = null
                            navigationPathNotAvailable = false
                            when (reply.toGlobalPathReplyState()) {
                                GlobalPathReplyState.NOT_AVAILABLE -> {
                                    navigationPathNotAvailable = true
                                    return@fold
                                }
                                GlobalPathReplyState.EMPTY -> {
                                    terminalError =
                                        "已收到规划结果，但路径为空，目标可能不在路网内、地图不可达或规划失败"
                                    return@withTimeoutOrNull null
                                }
                                GlobalPathReplyState.INVALID -> {
                                    terminalError = "设备返回的规划路径状态异常"
                                    return@withTimeoutOrNull null
                                }
                                GlobalPathReplyState.READY -> Unit
                            }
                            if (reply.frameId != GLOBAL_PATH_FRAME_ID) {
                                terminalError =
                                    "设备规划路径坐标系为 '${reply.frameId}'，期望为 map，无法显示"
                                return@withTimeoutOrNull null
                            }
                            val floorId = latestDeviceStatuses[deviceId]
                                ?.currentFloorId
                                ?.trim()
                                ?.takeIf(String::isNotEmpty)
                            if (floorId == null) {
                                terminalError = "设备尚未上报当前楼层，无法显示规划路径"
                                return@withTimeoutOrNull null
                            }
                            reply.toGlobalPathSegmentUiState(floorId)?.let { segment ->
                                if (segment.pathVersion != previousPathVersion) {
                                    return@withTimeoutOrNull segment
                                }
                            }
                        },
                        onFailure = { if (it !is kotlinx.coroutines.CancellationException) lastRequestError = it },
                    )
                    delay(GLOBAL_PATH_RETRY_INTERVAL_MS)
                }
                null
            }
            val isLatestRequest = globalPathRequestGenerations[deviceId] == generation &&
                currentTaskIds[deviceId] == taskId
            if (resolvedSegment != null && isLatestRequest) {
                var appended = false
                _uiState.update { current ->
                    if (
                        globalPathRequestGenerations[deviceId] != generation ||
                        currentTaskIds[deviceId] != taskId
                    ) {
                        return@update current
                    }
                    val existingPath = current.globalPaths[deviceId]
                    if (existingPath?.takeIf { it.taskId == taskId }?.segments?.any {
                            it.pathVersion == resolvedSegment.pathVersion
                        } == true
                    ) {
                        return@update current
                    }
                    appended = true
                    current.copy(
                        globalPaths = current.globalPaths + (
                            deviceId to appendGlobalPathSegment(existingPath, taskId, resolvedSegment)
                        ),
                    )
                }
                if (appended) {
                    lastAcceptedPathVersions[deviceId] = resolvedSegment.pathVersion
                }
            } else if (isActive && isLatestRequest) {
                ToastUtils.showError(
                    terminalError
                        ?: lastRequestError?.message
                        ?: if (navigationPathNotAvailable) "导航尚未发布规划路径" else null
                        ?: "规划路径暂未生成，请稍后重试",
                )
            }
        }
        globalPathJobs[deviceId] = job
        job.invokeOnCompletion {
            if (globalPathJobs[deviceId] === job) {
                globalPathJobs.remove(deviceId)
            }
        }
    }

    private fun invalidateGlobalPathRequest(deviceId: String): Long {
        globalPathJobs.remove(deviceId)?.cancel()
        return (globalPathRequestGenerations[deviceId] ?: 0L).inc().also { generation ->
            globalPathRequestGenerations[deviceId] = generation
        }
    }

    private fun clearGlobalPath(deviceId: String) {
        invalidateGlobalPathRequest(deviceId)
        lastAcceptedPathVersions.remove(deviceId)
        _uiState.update { current ->
            current.copy(globalPaths = current.globalPaths - deviceId)
        }
    }

    private fun clearPendingControlMode(deviceId: String) {
        _uiState.update { current ->
            current.copy(devices = current.devices.map {
                if (it.id == deviceId) it.copy(pendingControlMode = null) else it
            })
        }
    }

    /**
     * 处理摇杆位置变化并将最新控制量发送给设备（UI 交互事件入口）。
     *
     * 逻辑说明：
     * 1. 只要摇杆偏离零点 (`normalizedX != 0f || normalizedY != 0f`) 或处于边缘锁定状态 (`isLocked`)，即启动 200ms 周期补发任务（喂狗防底盘超时自动制动）。
     * 2. 当摇杆松开归零且未锁定，终止 200ms 周期补发，并强制下发归零刹车指令。
     *
     * @param position 最新的摇杆位置及锁定状态。
     */
    fun onJoystickPositionChanged(position: JoystickPosition) {
        val deviceId = _uiState.value.activeControlDeviceId ?: return
        if (!isJoystickControlAllowed(deviceId)) return
        latestJoystickPosition = position
        _uiState.update { it.copy(lastPosition = position) }
        val shouldKeepSending = position.isLocked || position.normalizedX != 0f || position.normalizedY != 0f
        if (shouldKeepSending) {
            startJoystickContinuousSend()
        } else {
            stopJoystickContinuousSend(sendStop = false)
        }
        sendJoystickPosition(
            position = position,
            force = position.normalizedX == 0f && position.normalizedY == 0f
        )
    }

    /**
     * 在 MQTT 已连接时发送一次机器人控制指令。
     *
     * 【节流防抖控制】：
     * 手势连续拖动时进行 100ms (`CONTROL_THROTTLE_MS`) 节流处理，避免过多微小的变动造成 MQTT 拥堵。
     * 当 `force = true` 时（如归零刹车、200ms 周期补发包），无视节流直接下发。
     *
     * @param position 用于生成归一化方向控制量的摇杆位置。
     * @param force 是否强制发送（绕过 100ms 节流限制）。
     */
    private fun sendJoystickPosition(position: JoystickPosition, force: Boolean = false) {
        if (!messageGateway.isConnected()) return
        val deviceId = _uiState.value.activeControlDeviceId ?: return
        if (!isJoystickControlAllowed(deviceId)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastControlSentAtMs < CONTROL_THROTTLE_MS) return
        lastControlSentAtMs = now

        viewModelScope.launch {
            val control = calculateMonitorManualControl(
                distanceRatio = position.distanceRatio,
                maxSpeedMps = _uiState.value.runSpeed,
            )
            messageGateway.sendRobotControl(
                deviceId,
                position.normalizedX,
                position.normalizedY,
                control.speedRatio,
                control.maxSpeedMps,
            )
        }
    }

    /**
     * 启动摇杆周期补发协程（喂狗机制）。
     *
     * 触发条件：摇杆偏离零点 (x != 0 || y != 0) 或处于边缘锁定状态 (isLocked = true)。
     * 补发周期：固定每 200ms (`CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS`) 重复发送当前最新遥控数据。
     * 作用：防止手指停在摇杆半路不动时停止发包，导致底盘触发遥控超时自动制动。
     */
    private fun startJoystickContinuousSend() {
        if (continuousJoystickSendJob?.isActive == true) return
        continuousJoystickSendJob = viewModelScope.launch {
            delay(CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS)
            while (isActive && (latestJoystickPosition.isLocked || latestJoystickPosition.normalizedX != 0f || latestJoystickPosition.normalizedY != 0f)) {
                sendJoystickPosition(latestJoystickPosition, force = true)
                delay(CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS)
            }
        }
    }

    /**
     * 停止摇杆周期补发协程。
     *
     * @param sendStop 是否同时重置摇杆位置并向设备发送一次停止控制量。
     */
    private fun stopJoystickContinuousSend(sendStop: Boolean) {
        val hadActiveJob = continuousJoystickSendJob?.isActive == true
        continuousJoystickSendJob?.cancel()
        continuousJoystickSendJob = null
        if (sendStop && (hadActiveJob || latestJoystickPosition.normalizedX != 0f || latestJoystickPosition.normalizedY != 0f)) {
            latestJoystickPosition = JoystickPosition(0f, 0f, 0f, 0f, 0f)
            _uiState.update { it.copy(lastPosition = latestJoystickPosition) }
            sendJoystickPosition(latestJoystickPosition, force = true)
        }
    }

    private fun isJoystickControlAllowed(deviceId: String): Boolean =
        _uiState.value.devices.firstOrNull { it.id == deviceId }?.joystickControlAllowed == true

    /**
     * 按住油缸按钮时立即发送一次命令，并以 200ms 周期持续补发。
     *
     * 同一时刻只允许一个油缸方向生效；按下另一方向会先取消前一方向。
     */
    fun startCylinderControl(command: String) {
        if (command !in CYLINDER_HOLD_COMMANDS) return
        if (activeCylinderCommand == command && cylinderControlJob?.isActive == true) return
        stopCylinderControl()
        activeCylinderCommand = command
        cylinderControlJob = viewModelScope.launch {
            while (isActive && activeCylinderCommand == command) {
                val deviceId = _uiState.value.activeControlDeviceId ?: break
                messageGateway.controlCylinder(deviceId, command)
                delay(CYLINDER_CONTROL_INTERVAL_MS)
            }
        }
    }

    /** 松开或取消对应油缸按钮时停止补发，不额外发送 `stop`。 */
    fun stopCylinderControl(command: String? = null) {
        if (command != null && activeCylinderCommand != command) return
        cylinderControlJob?.cancel()
        cylinderControlJob = null
        activeCylinderCommand = null
    }

    /** 点击异常复位后向当前遥控设备发送一次新版故障复位命令。 */
    fun resetActiveDeviceFault() {
        if (!messageGateway.isConnected()) {
            ToastUtils.showError("设备未连接，无法复位")
            return
        }
        val deviceId = _uiState.value.activeControlDeviceId ?: return
        viewModelScope.launch {
            messageGateway.resetFault(deviceId).fold(
                onSuccess = { ToastUtils.showSuccess("异常复位指令发送成功") },
                onFailure = { ToastUtils.showError(it.message ?: "异常复位指令发送失败") },
            )
        }
    }

    /**
     * 更新手动控制的最高直线速度。
     *
     * 输入值只保存在页面状态中；摇杆下发时作为 maxSpeedMps，不再单独写入设备设置。
     *
     * @param speed 期望的运行速度。
     */
    fun updateRunSpeed(speed: Float) {
        _uiState.update { it.copy(runSpeed = speed.coerceIn(0f, MAX_RUN_SPEED_MPS)) }
    }

    /** 保留暂时隐藏的转向幅度上限状态；当前不参与 manualControl 下发。 */
    fun updateMaxSpeedMpsLimit(limit: Float) {
        _uiState.update { it.copy(maxSpeedMpsLimit = limit.coerceIn(0f, MAX_TURN_VALUE)) }
    }

    /** ViewModel 销毁时停止页面交互并释放设备状态订阅。 */
    override fun onCleared() {
        onHidden()
        modeSwitchJobs.values.forEach(Job::cancel)
        modeSwitchJobs.clear()
        lightingControlJobs.values.forEach(Job::cancel)
        lightingControlJobs.clear()
        globalPathJobs.values.forEach(Job::cancel)
        globalPathJobs.clear()
        globalPathRequestGenerations.clear()
        lastAcceptedPathVersions.clear()
        statusUpdatesJob?.cancel()
        statusUpdatesJob = null
        snapshotJob?.cancel()
        snapshotJob = null
        super.onCleared()
    }

    private companion object {
        const val MAP_SNAPSHOT_INTERVAL_MS = 1_500L
        // 普通手势滑动发送频率节流限制：100ms (10Hz)
        const val CONTROL_THROTTLE_MS = 100L
        // 摇杆非零点按住或锁定状态下，底盘喂狗周期补发间隔：200ms (5Hz)
        const val CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS = 200L
        const val CYLINDER_CONTROL_INTERVAL_MS = 200L
        const val CONTROL_MODE_CONFIRM_TIMEOUT_MS = 5_000L
        const val LOCALIZATION_MAP_LOAD_TIMEOUT_MS = 90_000L
        const val LIGHTING_CONFIRM_TIMEOUT_MS = 5_000L
        const val GLOBAL_PATH_REQUEST_TIMEOUT_MS = 3_000L
        const val GLOBAL_PATH_RETRY_INTERVAL_MS = 1_000L
        const val GLOBAL_PATH_FETCH_TIMEOUT_MS = 15_000L
        const val GLOBAL_PATH_FRAME_ID = "map"
        const val MAX_RUN_SPEED_MPS = 0.6f
        const val MAX_TURN_VALUE = 0.8f
        val CYLINDER_HOLD_COMMANDS = setOf("up", "down")
    }
}

/**
 * 将本地 PGM/YAML 元数据适配为监控页地图几何信息。
 *
 * [LocalMap] 中的尺寸和分辨率描述原始 PGM 栅格；实际预览 Bitmap 的缩放尺寸由 UI
 * 解码后单独传给坐标转换函数。地图对齐角用于把设备世界位姿旋转到本地栅格坐标系。
 */
internal fun createMonitorLocalMapImagePayload(
    map: LocalMap,
    imageBytes: ByteArray,
): MapImagePayload = MapImagePayload(
    imageBytes = imageBytes,
    mapWidth = map.gridWidth,
    mapHeight = map.gridHeight,
    resolution = map.resolution.toFloat(),
    originX = map.originX,
    originY = map.originY,
    headingDeg = map.alignmentYawDeg.takeIf(Double::isFinite)?.toFloat() ?: 0f,
)

/** 根据设备实际上报值计算下一照明命令；未知值不下发。 */
internal fun nextLightingStatus(currentStatus: Int?): Int? = when (currentStatus) {
    0 -> 1
    1 -> 2
    2 -> 0
    else -> null
}

internal data class MonitorManualControlValues(
    val speedRatio: Float,
    val maxSpeedMps: Float,
)

/** 将摇杆径向比例和页面速度上限映射为 manualControl 字段。 */
internal fun calculateMonitorManualControl(
    distanceRatio: Float,
    maxSpeedMps: Float,
) = MonitorManualControlValues(
    speedRatio = distanceRatio.coerceIn(0f, 1f),
    maxSpeedMps = maxSpeedMps.coerceIn(0f, 0.6f),
)

/** Monitor 模式由设备综合状态驱动；尚未收到状态时保留上一状态。 */
internal fun resolveMonitorControlMode(
    status: DeviceStatusData?,
    previousMode: DeviceControlMode,
): DeviceControlMode = status?.resolvedControlMode() ?: previousMode

/** 将项目区域树中的楼层叶子节点转换为带完整路径的下拉选项。 */
private fun List<ProjectTreeNode>.toFloorOptions(): List<FloorOptionUiState> = buildList {
    fun collect(nodes: List<ProjectTreeNode>, path: List<String>) {
        nodes.forEach { node ->
            val currentPath = path + node.name
            if (node.children.isEmpty()) {
                add(
                    FloorOptionUiState(
                        id = node.no,
                        name = currentPath.joinToString(" - "),
                        mapId = "",
                    )
                )
            } else {
                collect(node.children, currentPath)
            }
        }
    }

    collect(this@toFloorOptions, emptyList())
}

/**
 * 仅保留当前楼层中已有有效位姿的小车。
 *
 * [poses] 由消息网关从 `hasPose = true` 的状态转换而来；楼层缺失时不使用 mapId 回退，
 * 避免将无法确定楼层的小车显示在错误地图上。
 */
internal fun filterRobotPosesForFloor(
    selectedFloorId: String?,
    statuses: Map<String, DeviceStatusData>,
    poses: Map<String, DevicePosePayload>,
): Map<String, DevicePosePayload> {
    val floorId = selectedFloorId?.trim()?.takeIf(String::isNotEmpty) ?: return emptyMap()
    return poses.filterKeys { deviceId ->
        statuses[deviceId]?.currentFloorId?.trim() == floorId
    }
}

/** 找出已上报新任务 ID、因而必须丢弃旧路径和旧查询的设备。 */
internal fun staleGlobalPathDeviceIds(
    previousTaskIds: Map<String, String>,
    reportedTaskIds: Map<String, String>,
    globalPaths: Map<String, DeviceGlobalPathUiState>,
): Set<String> = reportedTaskIds.mapNotNull { (deviceId, taskId) ->
    val previousTaskId = previousTaskIds[deviceId]
    val displayedTaskId = globalPaths[deviceId]?.taskId
    deviceId.takeIf {
        previousTaskId?.let { it != taskId } == true ||
            displayedTaskId?.let { it != taskId } == true
    }
}.toSet()

/** 同一任务追加新路径段；任务 ID 不同时从新任务的首段重新开始。 */
internal fun appendGlobalPathSegment(
    existing: DeviceGlobalPathUiState?,
    taskId: String,
    segment: GlobalPathSegmentUiState,
): DeviceGlobalPathUiState {
    val existingSegments = existing?.takeIf { it.taskId == taskId }?.segments.orEmpty()
    if (existingSegments.any { it.pathVersion == segment.pathVersion }) {
        return DeviceGlobalPathUiState(taskId = taskId, segments = existingSegments)
    }
    return DeviceGlobalPathUiState(taskId = taskId, segments = existingSegments + segment)
}

/** 将当前地图的有效路网转换为监控地图可直接投影的不可变 UI 数据。 */
internal fun ProjectRoadNetworkDefinition?.toMonitorRoadNetworkUiState(
    expectedMapId: String,
): MonitorRoadNetworkUiState? {
    val roadNetwork = this ?: return null
    if (roadNetwork.mapId != expectedMapId || roadNetwork.points.size < 2) return null
    val poses = roadNetwork.points.map { point ->
        val x = point.x.toFloat()
        val y = point.y.toFloat()
        if (!x.isFinite() || !y.isFinite()) return null
        DevicePosePayload(x = x, y = y, headingDeg = 0f)
    }
    return MonitorRoadNetworkUiState(points = poses, closed = roadNetwork.closed)
}

/** 将当前地图的本地点位转换为与 Step3 一致的监控标记数据。 */
internal fun List<LocalMapPoint>.toMonitorMapPointUiStates(
    expectedMapId: String,
): List<MonitorMapPointUiState> {
    val typeSequences = mutableMapOf<MonitorMapPointType, Int>()
    return mapNotNull { point ->
        if (point.mapId != expectedMapId) return@mapNotNull null
        val type = point.type.toMonitorMapPointType() ?: return@mapNotNull null
        val x = point.worldX.toFloat()
        val y = point.worldY.toFloat()
        val headingDeg = Math.toDegrees(point.headingRad).toFloat()
        if (!x.isFinite() || !y.isFinite() || !headingDeg.isFinite()) return@mapNotNull null
        val sequence = typeSequences.getOrDefault(type, 0) + 1
        typeSequences[type] = sequence
        MonitorMapPointUiState(
            id = point.pointId,
            name = point.name.trim().ifEmpty { "${type.namePrefix}$sequence" },
            type = type,
            pose = DevicePosePayload(x = x, y = y, headingDeg = headingDeg),
        )
    }
}

internal enum class GlobalPathReplyState {
    READY,
    EMPTY,
    NOT_AVAILABLE,
    INVALID,
}

/** 按 available 和 points 区分全局路径接口定义的三种有效响应状态。 */
internal fun GlobalPathReplyData.toGlobalPathReplyState(): GlobalPathReplyState = when {
    available && points.isNotEmpty() -> GlobalPathReplyState.READY
    available -> GlobalPathReplyState.EMPTY
    points.isEmpty() -> GlobalPathReplyState.NOT_AVAILABLE
    else -> GlobalPathReplyState.INVALID
}

internal fun String.toMonitorMapPointType(): MonitorMapPointType? = when (trim().lowercase()) {
    "loading" -> MonitorMapPointType.BRICK_PICKUP
    "unloading" -> MonitorMapPointType.BRICK_DROPOFF
    "elevator" -> MonitorMapPointType.ELEVATOR
    "parking" -> MonitorMapPointType.PARKING
    else -> null
}

/** 将可用的 MQTT 全局路径整理为监控地图使用的独立路径段。 */
internal fun GlobalPathReplyData.toGlobalPathSegmentUiState(
    floorId: String?,
): GlobalPathSegmentUiState? {
    val normalizedFloorId = floorId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (toGlobalPathReplyState() != GlobalPathReplyState.READY || frameId != "map") return null
    val orderedPathPoints = points.sortedBy { it.index }
    var validPointCount = 0
    val orderedPoints = orderedPathPoints
        .asSequence()
        .map { point ->
            val x = point.x.toFloat()
            val y = point.y.toFloat()
            val headingDeg = point.headingDeg.toFloat()
            if (!x.isFinite() || !y.isFinite() || !headingDeg.isFinite()) {
                DevicePosePayload(x = Float.NaN, y = Float.NaN, headingDeg = 0f)
            } else {
                validPointCount += 1
                DevicePosePayload(x = x, y = y, headingDeg = headingDeg)
            }
        }
        .toList()
    return orderedPoints.takeIf { validPointCount >= 2 }?.let { points ->
        GlobalPathSegmentUiState(
            floorId = normalizedFloorId,
            pathVersion = normalizedPathVersion(orderedPathPoints),
            points = points,
        )
    }
}

/** 优先使用设备规划时间戳；旧设备缺失时使用完整有序路径计算稳定内容指纹。 */
private fun GlobalPathReplyData.normalizedPathVersion(
    orderedPoints: List<GlobalPathPointData>,
): String {
    pathStampNs.trim().takeIf(String::isNotEmpty)?.let { return "stamp:$it" }
    var fingerprint = 1_125_899_906_842_597L
    fun mix(value: Long) {
        fingerprint = fingerprint * 31L + value
    }
    mix(totalPointCount.toLong())
    mix(returnedPointCount.toLong())
    orderedPoints.forEach { point ->
        mix(point.index.toLong())
        mix(point.x.toBits())
        mix(point.y.toBits())
        mix(point.z.toBits())
        mix(point.headingDeg.toBits())
    }
    return "content:$fingerprint"
}

/** 仅返回当前楼层且设备位姿也在该楼层可见的路径。 */
internal fun visibleGlobalPaths(
    selectedFloorId: String?,
    deviceFloorIds: Map<String, String>,
    globalPaths: Map<String, DeviceGlobalPathUiState>,
): Map<String, List<List<DevicePosePayload>>> {
    val floorId = selectedFloorId?.trim()?.takeIf(String::isNotEmpty) ?: return emptyMap()
    return globalPaths.mapNotNull { (deviceId, path) ->
        if (deviceFloorIds[deviceId] != floorId) return@mapNotNull null
        val visibleSegments = path.segments
            .filter { it.floorId == floorId }
            .map(GlobalPathSegmentUiState::points)
        deviceId.takeIf { visibleSegments.isNotEmpty() }?.let { it to visibleSegments }
    }.toMap()
}

/** 将设备上报的地图 ID 转为本地地图名；缓存缺失时保留原 ID，便于排查。 */
internal fun resolveCurrentMapName(
    mapId: String?,
    mapNamesById: Map<String, String>,
): String {
    val normalizedMapId = mapId?.trim()?.takeIf(String::isNotEmpty) ?: return "--"
    return mapNamesById[normalizedMapId]?.trim()?.takeIf(String::isNotEmpty) ?: normalizedMapId
}

/** 弹窗按当前遥控设备直接取实时位姿，不经过主地图楼层过滤。 */
internal fun resolveJoystickRobotPose(
    activeDeviceId: String?,
    poses: Map<String, DevicePosePayload>,
): DevicePosePayload? = activeDeviceId?.let(poses::get)

/**
 * 按嵌入式文档中的 `chassisSystemStatus` 数值转换为用户可读状态。
 *
 * 底盘未连接或未上报有效状态时优先返回对应提示。
 *
 * @return 用于监控页面展示的中文底盘状态。
 */
internal fun DeviceStatusData.toMonitorStatusText(): String {
    if (!chassisConnected) return "底盘未连接"
    if (emergencyStopActive) return "软件急停"
    if (taskState == "paused" && taskReason == "navigation_no_progress") return "导航无进展，任务已暂停"
    if (taskState in setOf("parking", "transporting", "returning_to_loading")) {
        if (taskState == "transporting" && routePointType == "waypoint") return "前往途经点"
        when (elevatorWorkflowState) {
            "calling_pickup_floor" -> return "梯前候梯"
            "opening_pickup_door" -> return "等待电梯开门"
            "entering" -> return "驶入电梯"
            "closing_door" -> return "等待电梯关门"
            "traveling" -> return "电梯换层中"
            "opening_target_door" -> return "等待目标楼层开门"
            "waiting_for_localization" -> return "目标楼层定位中"
            "exiting" -> return "前往出梯点"
        }
    }
    when (taskState) {
        "idle" -> return "空闲"
        "loading" -> return "装货"
        "unloading" -> return "卸货"
        "transporting" -> return "运输中"
        "returning_to_loading" -> return "返回装货点"
        "parking" -> return "泊车点等待"
        "paused" -> return "任务已暂停"
        "stopped" -> return "任务已停止"
        "completed" -> return "任务已完成"
        "error" -> return taskReason.takeIf(String::isNotBlank)?.let { "任务异常：$it" } ?: "任务异常"
    }
    if (!chassisStatusAvailable) return "底盘状态未上报"
    return when (chassisSystemStatus) {
        1 -> "正常"
        2 -> "故障"
        else -> "未知状态($chassisSystemStatus)"
    }
}

/**
 * 地图管理弹窗只展示其绑定设备的实时位姿。
 *
 * 与主页地图不同，弹窗不走楼层过滤：它只关心当前设备，因此直接按设备编码取值；
 * 设备未选中或位姿缺失时返回 `null`。
 */
internal fun resolveMapManagementRobotPose(
    deviceId: String?,
    poses: Map<String, DevicePosePayload>,
): DevicePosePayload? = deviceId?.let(poses::get)

/**
 * 按「设备上报楼层 → 主页选中楼层 → 首个有效楼层」的优先级选择地图管理弹窗初始楼层。
 *
 * 每个候选值都会先校验是否属于拥有有效地图 ID 的楼层集合，避免进入弹窗后立即因缺地图失败。
 * 全部候选都无效时返回 `null`。
 *
 * @param deviceFloorId 设备最近上报的当前楼层 ID。
 * @param pageFloorId 监控主页当前选中的楼层 ID。
 * @param floorOptions 全部楼层选项（内部会过滤出拥有地图 ID 的部分）。
 */
internal fun resolveMapManagementInitialFloorId(
    deviceFloorId: String?,
    pageFloorId: String?,
    floorOptions: List<FloorOptionUiState>,
): String? {
    val validIds = floorOptions.asSequence()
        .filter { it.mapId.isNotBlank() }
        .map(FloorOptionUiState::id)
        .toSet()
    return deviceFloorId?.takeIf(validIds::contains)
        ?: pageFloorId?.takeIf(validIds::contains)
        ?: floorOptions.firstOrNull { it.mapId.isNotBlank() }?.id
}

/** 仅允许向拥有有效地图 ID 的楼层下发设备当前楼层设置。 */
internal fun resolveMapManagementFloorOption(
    floorId: String,
    floorOptions: List<FloorOptionUiState>,
): FloorOptionUiState? = floorOptions.firstOrNull {
    it.id == floorId && it.mapId.isNotBlank()
}

/** 地图管理楼层下拉仅展示拥有有效地图 ID 的选项。 */
internal fun filterMapManagementFloorOptions(
    floorOptions: List<FloorOptionUiState>,
): List<FloorOptionUiState> = floorOptions.filter { it.mapId.isNotBlank() }

internal fun resolveDeviceMapManagementFloors(
    projectFloors: List<FloorOptionUiState>,
    maps: List<LocalMapMetadataData>,
): List<FloorOptionUiState> {
    val mapsByFloor = maps.filter { it.mapId.isNotBlank() }.groupBy { it.floorId }
    return projectFloors.mapNotNull { floor ->
        val map = mapsByFloor[floor.id]?.maxByOrNull { it.createdAt.toLongOrNull() ?: 0L }
        map?.let { floor.copy(mapId = it.mapId) }
    }
}

private fun ByteArray.hasMapImageDimensions(): Boolean {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(this, 0, size, options)
    return options.outWidth > 0 && options.outHeight > 0
}

internal fun DeviceStatusData.toDeviceDetailsUiState(): DeviceDetailsUiState {
    if (!chassisStatusAvailable) {
        return DeviceDetailsUiState(
            batteryText = batteryText(),
        )
    }

    val faults = buildList {
        if (deviceEmergencyFault) add("设备急停异常")
        if (remoteEmergencyFault) add("遥控急停异常")
        if (steeringWheelFault) add("转向轮故障")
        if (leftWheelFault) add("左轮故障")
        if (rightWheelFault) add("右轮故障")
        if (cylinderSensorFault) add("油缸传感器故障")
        if (collisionSensorTriggered) add("碰撞传感器触发")
        if (leftFrontObstacleTriggered) add("左前方避障传感器触发")
        if (leftRearObstacleTriggered) add("左后方避障传感器触发")
        if (rightFrontObstacleTriggered) add("右前方避障传感器触发")
        if (rightRearObstacleTriggered) add("右后方避障传感器触发")
    }
    val systemStatus = when (chassisSystemStatus) {
        1 -> "正常"
        2 -> "故障"
        else -> "未知状态($chassisSystemStatus)"
    }
    return DeviceDetailsUiState(
        systemStatusText = systemStatus,
        runStatusText = when (chassisRunStatus) {
            1 -> "行驶中"
            2 -> "驻车"
            else -> "未知状态($chassisRunStatus)"
        },
        operationModeText = when (chassisOperationMode) {
            1 -> "遥控模式"
            2 -> "远程模式"
            else -> "未知状态($chassisOperationMode)"
        },
        leftWheelSpeedText = formatDecimal(leftWheelSpeedMps, 2, " m/s"),
        rightWheelSpeedText = formatDecimal(rightWheelSpeedMps, 2, " m/s"),
        steeringAngleText = formatDecimal(Math.toDegrees(actualSteeringAngleDeg), 1, "°"),
        cylinderPositionText = cylinderPosition.toString(),
        batteryText = batteryText(),
        faultTexts = faults.ifEmpty { listOf("无异常") },
        systemFault = chassisSystemStatus == 2,
        hasActiveFaults = faults.isNotEmpty(),
    )
}

private fun DeviceStatusData.batteryText(): String = if (batteryAvailable) {
    "${batteryLevel.roundToInt()}%"
} else {
    DeviceDetailsUiState.STATUS_NOT_REPORTED
}

private fun formatDecimal(value: Double, decimals: Int, suffix: String): String =
    String.format(Locale.ROOT, "%.${decimals}f%s", value, suffix)

/** LocalizationReady is the LIO node's waiting state; only the boolean confirms a solution. */
internal fun DeviceStatusData.toLocalizationStatusText(): String = when {
    radarLocalizationMessage == "registration_stable_frames_pending" -> "匹配已完成，正在确认定位稳定性"
    radarLocalizationReady && radarLocalizationMessage.startsWith("registration_") ->
        "定位质量下降 · ${localizationProblemText(radarLocalizationMessage)}"
    radarLocalizationReady -> "定位成功，可以规划路径"
    radarSystemStatus == "LocalizationFailed" ->
        "定位失败：${localizationProblemText(radarLocalizationMessage)}，请重新选择楼层或设置位姿"
    radarSystemStatus == "LocalizationRunning" && radarLocalizationMessage.startsWith("registration_") ->
        "正在确认重定位 · ${localizationProblemText(radarLocalizationMessage)}"
    radarLocalizationMessage == "map_loaded" -> "地图已加载，点击「开启重定位」"
    radarLocalizationMessage == "waiting_for_initial_pose" -> "请点选车辆位置并设置朝向"
    radarSystemStatus == "LocalizationRunning" -> "正在重定位…"
    radarSystemStatus == "LocalizationMapLoading" -> "正在加载地图…"
    else -> "选择楼层后，设置车辆位置与朝向"
}

private fun localizationProblemText(reason: String): String = when (reason) {
    "registration_fitness_exceeded" -> "地图匹配误差过大"
    "registration_inliers_insufficient", "registration_correspondences_insufficient" -> "有效匹配点不足"
    "registration_covariance_exceeded" -> "定位不确定度过高"
    "registration_not_converged" -> "定位迭代未收敛"
    "registration_nonfinite_update" -> "定位计算异常"
    "registration_pose_jump" -> "检测到位姿跳变"
    "registration_diagnostics_stale" -> "配准质量数据中断"
    "localization_pose_stale" -> "定位数据超时"
    "localization_timeout" -> "重定位确认超时"
    else -> reason
}

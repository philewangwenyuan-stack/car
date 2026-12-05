package com.sinelynx.bricktransporter.feature.map.create.step1

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.resolvedControlMode
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.common.component.JoystickPosition
import com.sinelynx.bricktransporter.feature.map.create.data.CreateMapMessageGateway
import com.sinelynx.bricktransporter.feature.map.create.data.toCreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1Dialog
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1UiState
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.containsWorldPoint
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 步骤 1：实时遥控机器人扫图建图的 ViewModel。
 *
 * 核心逻辑：
 * 1. 订阅 MQTT 通信网关获取实时的栅格地图图像流和机器人位姿流，动态驱动 UI 画布。
 * 2. 页面进入（`onEnter`）时清理底盘的历史实时图缓存，并启动每 1.5 秒获取一次地图快照的轮询。
 * 3. 拦截虚拟遥控摇杆的交互：
 *    - 普通手势拖动发送：限频 100ms（`CONTROL_THROTTLE_MS`）节流防拥堵。
 *    - 静止保持或锁定发送：摇杆处于非零位置或锁定状态时，以 200ms（`CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS`）周期自动循环补发最新速度包（喂狗防底盘超时自动制动）。
 *    - 归零刹车发送：摇杆松开至中心点（且未锁定）时立即终止周期补发，并强制（`force = true`）发送刹车指令。
 * 4. 完成扫图后，仅将底图保存到设备本地并结束流程。
 */
@HiltViewModel
class CreateMapStep1ViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val messageGateway: CreateMapMessageGateway,
) : BaseViewModel(navigator, appState) {

    // 步骤 1 统一对外状态
    private val _uiState = MutableStateFlow(CreateMapStep1UiState())
    val uiState: StateFlow<CreateMapStep1UiState> = _uiState.asStateFlow()

    // 挂载轮询快照的协程 Job
    private var snapshotJob: Job? = null
    // 挂载设备基础遥测数据订阅的协程 Job
    private var statusUpdatesJob: Job? = null
    // 摇杆处于非零位置或边缘锁定时，定时循环补发遥控指令的协程 Job（200ms 周期喂狗防底盘超时制动）
    private var continuousJoystickSendJob: Job? = null
    // 缓存最近一次手势产生的摇杆坐标位置
    private var latestJoystickPosition = JoystickPosition(0f, 0f, 0f, 0f, 0f)
    // 缓存最新设备综合状态，用于在进入页面或状态重置时立即恢复模式门禁。
    private var latestDeviceStatuses: Map<String, DeviceStatusData> = emptyMap()
    private var statusBeforeMappingReply: DeviceStatusData? = null
    // 标识是否已经完成进入流程初始化
    private var initialized = false
    private var pageEntered = false
    private var currentDeviceId: String? = null
    private var currentMapId: String? = null
    private var currentFloorId: String? = null
    private var currentFloorName: String = ""
    private var currentMapName: String = ""
    // 记录上一次向底盘发送遥控控制指令的绝对系统时间，用于防抖节流
    private var lastControlSentAtMs = 0L

    init {
        // 2. 监听机器人世界位姿，动态刷新屏幕小三角形坐标
        viewModelScope.launch {
            messageGateway.robotPoses.collect { poses ->
                val pose = currentDeviceId?.let(poses::get)
                Log.d(TAG, "MQTT robotPose received: $pose")
                _uiState.update { state -> state.copy(robotPose = pose) }
            }
        }
        viewModelScope.launch {
            messageGateway.connectionUpdates.collect { connected ->
                _uiState.update { it.copy(isConnected = connected) }
                refreshJoystickControlPermission()
            }
        }
        // 用设备上报的模式控制摇杆；切换手动由用户操作触发。
        viewModelScope.launch {
            messageGateway.deviceStatuses.collect { statuses ->
                latestDeviceStatuses = statuses
                refreshJoystickControlPermission()
                restoreMappingSession()
            }
        }
    }

    /**
     * 当进入第一步建图页面时调用（由 Route 驱动）。
     */
    fun onEnter(deviceId: String, projectTreeNo: String?, mapId: String?, mapName: String?) {
        pageEntered = true
        currentDeviceId = deviceId.trim().takeIf(String::isNotEmpty)
        startDeviceStatusUpdates()
        if (!initialized) {
            initialized = true
            currentMapId = mapId?.trim()?.takeIf(String::isNotEmpty)
            currentFloorId = projectTreeNo?.trim()?.takeIf(String::isNotEmpty)
            currentFloorName = appState.projectTree.value.roots.findNodeName(currentFloorId).orEmpty()
            val projectId = appState.projectTree.value.projectId.orEmpty().trim()
            val resolvedMapId = currentMapId
            val resolvedFloorId = currentFloorId
            val resolvedDeviceId = currentDeviceId
            if (
                projectId.isEmpty() ||
                resolvedDeviceId == null ||
                resolvedMapId == null ||
                resolvedFloorId == null
            ) {
                showMessage("建图上下文无效，请返回地图首页重新选择楼层")
                return
            }
            currentMapName = mapName?.trim()?.takeIf(String::isNotEmpty) ?: currentFloorName
            _uiState.value = CreateMapStep1UiState(
                isConnected = messageGateway.isConnected(),
            )

        }
        refreshJoystickControlPermission()
        restoreMappingSession()
        if (_uiState.value.mappingSessionId != null) startSnapshotLoop()
    }

    /**
     * 当退出/切走当前扫图页面时调用。
     *
     * 自动回收定时器、下发归零速度包，防止机器人底盘惯性溜车。
     */
    fun onLeave() {
        pageEntered = false
        statusUpdatesJob?.cancel()
        statusUpdatesJob = null
        snapshotJob?.cancel()
        snapshotJob = null
        _uiState.update { it.resetRelocalizationEditor() }
        stopJoystick()
    }

    /** 申请弹出确认取消建图对话框 */
    fun requestCancelBuild() {
        val state = _uiState.value
        if (state.isBusy) return
        _uiState.update { it.copy(pendingDialog = CreateMapStep1Dialog.ConfirmCancel) }
    }

    fun confirmCancelBuild() {
        val state = _uiState.value
        if (state.isBusy) return
        val session = state.mappingSessionId
        val deviceId = currentDeviceId
        val statusBeforeCancel = deviceId?.let(latestDeviceStatuses::get)
        _uiState.update { it.copy(pendingDialog = null, isCancelling = true) }
        snapshotJob?.cancel()
        stopJoystick()
        viewModelScope.launch {
            val result = if (session == null) {
                Result.success(Unit)
            } else if (deviceId == null || !messageGateway.isConnected()) {
                Result.failure(IllegalStateException("设备未连接，重连后可重试取消建图"))
            } else {
                withTimeoutOrNull(CANCEL_BUILD_TIMEOUT_MS) {
                    messageGateway.cancelMapping(deviceId, session)
                } ?: Result.failure(IllegalStateException(CANCEL_BUILD_TIMEOUT_MESSAGE))
            }
            val latestStatus = deviceId?.let(latestDeviceStatuses::get)
            val deviceConfirmedIdle = session != null && statusBeforeCancel != latestStatus &&
                latestStatus?.mappingSessionId == "" && latestStatus.radarSystemStatus == "Idle"
            if (result.isSuccess || deviceConfirmedIdle) {
                snapshotJob?.cancel()
                _uiState.update {
                    it.copy(isCancelling = false, raster = null, mappingSessionId = null, mappingActive = false)
                }
                navigateBackTo(MapRoutes.Home)
            } else {
                val error = result.exceptionOrNull()
                _uiState.update { it.copy(
                    isCancelling = false,
                    userMessage = if (error is TimeoutCancellationException) CANCEL_BUILD_TIMEOUT_MESSAGE
                        else error?.message ?: "取消建图失败，请重试",
                ) }
                if (pageEntered && _uiState.value.mappingSessionId != null) startSnapshotLoop()
            }
        }
    }

    fun requestManualControl() {
        val state = _uiState.value
        val deviceId = currentDeviceId ?: return
        if (state.isBusy || !messageGateway.isConnected() ||
            !state.isAutomaticControl || state.isDeviceEmergencyStopped || !initialized ||
            (state.mappingActive && state.mappingSessionId == null)
        ) return
        _uiState.update { it.copy(isSwitchingToManual = true) }
        viewModelScope.launch {
            val error = withTimeoutOrNull(MANUAL_CONTROL_TIMEOUT_MS) {
                val result = messageGateway.switchToManualControl(deviceId)
                if (result.isSuccess) {
                    messageGateway.deviceStatuses.first { statuses ->
                        statuses[deviceId]?.resolvedControlMode() == DeviceControlMode.MANUAL
                    }
                }
                result
            }?.exceptionOrNull()
            refreshJoystickControlPermission()
            _uiState.update { it.copy(
                isSwitchingToManual = false,
                userMessage = when {
                    it.isJoystickControlAllowed -> it.userMessage
                    error == null || error is TimeoutCancellationException -> "设备未确认手动模式，请重试"
                    else -> error.message ?: "切换手动模式失败，请重试"
                },
            ) }
        }
    }

    private fun restoreMappingSession() {
        val state = _uiState.value
        if (!pageEntered || !initialized || state.isBusy) return
        val status = currentDeviceId?.let(latestDeviceStatuses::get) ?: return
        // 设备列表的其他状态更新可能重复带上开启建图前的旧状态。
        if (status == statusBeforeMappingReply) return
        statusBeforeMappingReply = null
        val active = status.mappingSessionId.isNotBlank()
        val session = status.mappingSessionId.takeIf {
            active && status.mappingMapId == currentMapId && status.mappingFloorId == currentFloorId &&
                status.mappingProjectId == appState.projectTree.value.projectId
        }
        _uiState.update { it.copy(mappingActive = active) }
        if (session != state.mappingSessionId) {
            _uiState.update { it.copy(mappingSessionId = session, raster = null, robotPose = null) }
            if (session == null) snapshotJob?.cancel() else startSnapshotLoop()
        }
    }

    /** 关闭当前弹出的对话框 */
    fun dismissDialog() {
        _uiState.update { it.copy(pendingDialog = null) }
    }

    /** 消息被 Snackbar 展现完毕，在此将其清空 */
    fun consumeMessage() {
        _uiState.update { it.copy(userMessage = null) }
    }

    fun onRadarCommandClick(command: CreateMapRadarCommand) {
        if (command != CreateMapRadarCommand.ENTER_MAPPING ||
            _uiState.value.isBusy) return
        if (_uiState.value.mappingActive && _uiState.value.pendingDialog != CreateMapStep1Dialog.ConfirmRestart) {
            _uiState.update { it.copy(pendingDialog = CreateMapStep1Dialog.ConfirmRestart) }
            return
        }
        val mapId = currentMapId ?: return
        val floorId = currentFloorId ?: return
        val deviceId = currentDeviceId ?: return
        val session = java.util.UUID.randomUUID().toString()
        stopJoystick()
        snapshotJob?.cancel()
        _uiState.update { it.copy(
            raster = null, robotPose = null, pendingDialog = null, radarCommandInFlight = command,
        ) }
        viewModelScope.launch {
            val result = messageGateway.startMapping(deviceId, mapId, floorId, session)
            if (result.isSuccess) {
                statusBeforeMappingReply = latestDeviceStatuses[deviceId]?.takeIf { it.mappingSessionId != session }
            }
            _uiState.update { it.copy(
                radarCommandInFlight = null,
                mappingActive = result.isSuccess || it.mappingActive,
                mappingSessionId = if (result.isSuccess) session else it.mappingSessionId,
            ) }
            result.onSuccess { if (pageEntered) startSnapshotLoop() }
                .onFailure {
                    restoreMappingSession()
                    if (pageEntered && _uiState.value.mappingSessionId != null) startSnapshotLoop()
                    showMessage(it.message ?: "开启建图失败，请重试")
                }
        }
    }

    /**
     * 进入「等待下一次地图点击作为重定位位置」模式。
     *
     * 条件判断：
     * - 必须已经进入编辑态（`isRelocalizationEditing` 为 true）；
     * - 不允许在请求提交中时再进入，否则点选结果会和正在下发的位姿冲突。
     *
     * 进入该模式后，画布的 `pointerInput` 会拦截下一次点击并把世界坐标回写到
     * [updateRelocalizationPosition]，同时由其负责退出等待态。
     */
    fun beginRelocalizationPointSelection() {
        _uiState.update { state ->
            if (!state.isRelocalizationEditing || state.isRelocalizationSubmitting) state
            else state.copy(isWaitingForRelocalizationPoint = true)
        }
    }

    /**
     * 更新人工重定位位置；手输和地图点选共用地图范围校验。
     *
     * 校验规则：
     * - 仅在编辑态接受更新，提交中或非编辑态直接忽略；
     * - 必须落在当前 [CreateMapRaster] 的有效图片范围内，否则把错误信息回写到
     *   `userMessage`，UI 会以 Snackbar 形式提示用户重新选择。
     *
     * 通过校验时同步清空「等待点选」标志位，结束画布点选模式。
     */
    fun updateRelocalizationPosition(point: MapWorldPoint) {
        _uiState.update { state ->
            if (!state.isRelocalizationEditing || state.isRelocalizationSubmitting) return@update state
            if (state.raster?.containsWorldPoint(point) != true) {
                state.copy(userMessage = "重定位点必须位于当前地图有效范围内")
            } else {
                state.copy(
                    relocalizationPosition = point,
                    isWaitingForRelocalizationPoint = false,
                )
            }
        }
    }

    /**
     * 重定位航向角更新。
     *
     * 清洗策略：
     * - 拒绝 NaN/Infinity 输入，避免后续范围比较误判；
     * - 其它合法输入由 `coerceIn(-180f, 180f)` 强制落进协议规定的角度区间；
     * - 不在编辑态或正在提交时一律忽略。
     *
     * 这里的清洗与 Screen 中滑块的 `coerceIn` 形成双保险，防止任何外部组件绕过 UI 写入越界值。
     */
    fun updateRelocalizationHeading(headingDeg: Float) {
        if (!headingDeg.isFinite()) return
        _uiState.update { state ->
            if (!state.isRelocalizationEditing || state.isRelocalizationSubmitting) state
            else state.copy(relocalizationHeadingDeg = headingDeg.coerceIn(-180f, 180f))
        }
    }

    /**
     * 取消人工重定位编辑。
     *
     * 通过 [CreateMapStep1UiState.resetRelocalizationEditor] 统一清空编辑相关状态。
     * 当 MQTT 请求正在下发时拒绝取消，避免半途丢弃请求造成设备/UI 状态不一致。
     */
    fun cancelRelocalization() {
        _uiState.update { state ->
            if (state.isRelocalizationSubmitting) state else state.resetRelocalizationEditor()
        }
    }

    /**
     * 提交人工初始位姿；失败时保留编辑内容供用户重试。
     *
     * 流程：
     * 1. 先用 [CreateMapStep1UiState.canSaveRelocalization] 做最后一道防御（按钮已经禁用，
     *    但仍要防止并发状态导致的非法请求）；
     * 2. 把 [CreateMapStep1UiState.isRelocalizationSubmitting] 置 true 关闭 UI 交互；
     * 3. 在 `viewModelScope` 中通过 [CreateMapMessageGateway.requestRadarRelocalization]
     *    异步下发，期间保留编辑态以便失败时回退；
     * 4. 成功时复位编辑态并通过 `userMessage` 提示用户；失败时仅复位提交中标志位并
     *    展示具体错误。
     *
     * 与 [logMqttResult] 配合确保该请求的可观测性，便于后续在 `adb logcat` 中排查。
     */
    fun saveRelocalization() {
        val state = _uiState.value
        val position = state.relocalizationPosition
        if (!state.canSaveRelocalization || position == null) return
        _uiState.update { it.copy(isRelocalizationSubmitting = true) }
        viewModelScope.launch {
            val result = runCatching { requireDeviceId() }.fold(
                onSuccess = { deviceId ->
                    messageGateway.requestRadarRelocalization(
                        deviceId,
                        DevicePosePayload(position.x, position.y, state.relocalizationHeadingDeg),
                    )
                },
                onFailure = { Result.failure(it) },
            )
            logMqttResult("requestRadarRelocalization", result)
            _uiState.update { current ->
                if (!current.isRelocalizationEditing) return@update current
                result.fold(
                    onSuccess = {
                        current.resetRelocalizationEditor().copy(userMessage = "重定位请求已受理")
                    },
                    onFailure = { error ->
                        current.copy(
                            isRelocalizationSubmitting = false,
                            userMessage = "重定位失败：${error.message ?: "MQTT 请求失败"}",
                        )
                    },
                )
            }
        }
    }

    /**
     * 当摇杆位置偏置改变时回调（UI 交互事件入口）。
     *
     * 逻辑说明：
     * 1. 只要摇杆偏离零点 (`normalizedX != 0f || normalizedY != 0f`) 或处于边缘锁定状态 (`isLocked`)，即启动 200ms 周期补发任务（喂狗防底盘超时自动制动）。
     * 2. 当摇杆松开归零且未锁定，终止 200ms 周期补发，并强制 (`force = true`) 下发刹车指令。
     */
    fun onJoystickChanged(position: JoystickPosition) {
        if (!canSendJoystickMotion()) return
        latestJoystickPosition = position
        val shouldKeepSending = position.isLocked || position.normalizedX != 0f || position.normalizedY != 0f
        if (shouldKeepSending) {
            startJoystickContinuousSend()
        } else {
            stopJoystickContinuousSend()
        }
        val control = calculateCreateMapManualControl(position.distanceRatio)
        sendJoystickCommand(
            // 归一化限制在 [-1, 1] 之间
            position.normalizedX.coerceIn(-1f, 1f),
            position.normalizedY.coerceIn(-1f, 1f),
            speedRatio = control.speedRatio,
            maxSpeedMps = control.maxSpeedMps,
            // 如果两个轴全部为 0，代表手松开了，必须强制发送(force = true)刹车包而不能被节流机制拦截
            force = position.normalizedX == 0f && position.normalizedY == 0f
        )
    }

    /** 申请弹出确认紧急制动对话框 */
    fun requestEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = CreateMapStep1Dialog.ConfirmEmergencyStop) }
    }

    /** 确认紧急刹车：下发整机刹车包并提示用户 */
    fun confirmEmergencyStop() {
        _uiState.update { it.copy(pendingDialog = null) }
        stopJoystick()
        viewModelScope.launch {
            Log.d(TAG, "MQTT sendEmergencyStop request")
            val result = messageGateway.sendEmergencyStop()
            logMqttResult("sendEmergencyStop", result)
            showMessage(result.fold(
                onSuccess = { "紧急制动指令已向全部设备发送" },
                onFailure = { it.message ?: "紧急制动指令发送失败" },
            ))
        }
    }

    /**
     * 扫图完成后仅保存到设备本地，成功即结束扫描流程。
     */
    fun saveMap() {
        val state = _uiState.value
        val session = state.mappingSessionId ?: return showMessage("请先开启建图")
        if (state.raster == null) return showMessage("尚未生成有效地图，请继续扫描")
        if (state.isBusy) return
        val mapId = currentMapId ?: return showMessage("地图 ID 无效")
        val floorId = currentFloorId ?: return showMessage("请返回并重新选择楼层")
        val floorName = currentFloorName.ifBlank { floorId }
        val mapName = currentMapName.ifBlank { floorName }
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            stopJoystick()
            snapshotJob?.cancel()
            val result = messageGateway.saveMapping(requireDeviceId(), mapId, mapName, floorId, floorName, session)
            _uiState.update { it.copy(isSaving = false) }
            result.onSuccess {
                _uiState.update { it.copy(mappingSessionId = null, mappingActive = false) }
                ToastUtils.show("地图已保存，建图已结束")
                navigateBackTo(MapRoutes.Home)
            }.onFailure { error ->
                showMessage(error.message ?: "设备地图保存失败，请重试")
                startSnapshotLoop()
            }
        }
    }

    /**
     * 启动轮询：定时向底盘发出请求，让底盘拍摄最新的局部地图并通知 MQTT 上报。
     */
    private fun startSnapshotLoop() {
        snapshotJob?.cancel()
        snapshotJob = viewModelScope.launch {
            while (isActive) {
                val connected = messageGateway.isConnected()
                _uiState.update { it.copy(isConnected = connected) }
                if (connected) {
                    val session = _uiState.value.mappingSessionId ?: break
                    messageGateway.requestMappingSnapshot(requireDeviceId(), session).onSuccess { snapshot ->
                        _uiState.update { state ->
                            if (state.mappingSessionId != session) state else state.copy(
                                raster = snapshot.raster,
                                robotPose = state.robotPose ?: snapshot.robotPose,
                            )
                        }
                    }
                }
                delay(MAP_SNAPSHOT_INTERVAL_MS)
            }
        }
    }

    /**
     * 开启长连接通信通道状态维护，在退出页面时通过 Finally 顺便告知底层注销监听。
     */
    private fun startDeviceStatusUpdates() {
        if (statusUpdatesJob?.isActive == true) return
        statusUpdatesJob = viewModelScope.launch {
            val result = messageGateway.startDeviceStatusUpdates()
            logMqttResult("startDeviceStatusUpdates", result)
            if (result.isFailure) return@launch
            try {
                awaitCancellation()
            } finally {
                logMqttResult("stopDeviceStatusUpdates", messageGateway.stopDeviceStatusUpdates())
            }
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
        if (!canSendJoystickMotion()) return
        if (continuousJoystickSendJob?.isActive == true) return
        continuousJoystickSendJob = viewModelScope.launch {
            delay(CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS)
            while (
                isActive &&
                canSendJoystickMotion() &&
                (latestJoystickPosition.isLocked || latestJoystickPosition.normalizedX != 0f || latestJoystickPosition.normalizedY != 0f)
            ) {
                val control = calculateCreateMapManualControl(latestJoystickPosition.distanceRatio)
                sendJoystickCommand(
                    latestJoystickPosition.normalizedX,
                    latestJoystickPosition.normalizedY,
                    speedRatio = control.speedRatio,
                    maxSpeedMps = control.maxSpeedMps,
                    force = true // 补发必须绕过时间差限频
                )
                delay(CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS)
            }
        }
    }

    /**
     * 停用摇杆周期补发协程。
     */
    private fun stopJoystickContinuousSend() {
        continuousJoystickSendJob?.cancel()
        continuousJoystickSendJob = null
    }

    private fun stopJoystick() {
        stopJoystickContinuousSend()
        latestJoystickPosition = ZERO_JOYSTICK_POSITION
        sendJoystickCommand(0f, 0f, force = true)
    }

    /**
     * 发送底盘摇杆控制速度包。
     *
     * 【节流防抖控制】：
     * 用户划动摇杆手势极度频繁（每秒可能会产生数十次微移动）。如果全量发往底盘，会造成底盘队列拥堵或者 MQTT 断连。
     * 因此，除非是 force = true 的指令（如刹车，或 200ms 定时补发包），所有普通手势滑动指令至少要间隔 100ms（`CONTROL_THROTTLE_MS`）才发送一次。
     */
    private fun sendJoystickCommand(
        x: Float,
        y: Float,
        speedRatio: Float = 0f,
        maxSpeedMps: Float = FIXED_MAX_SPEED_MPS,
        force: Boolean = false,
    ) {
        val deviceId = currentDeviceId ?: return
        val isStop = x == 0f && y == 0f
        if (!isStop && !canSendJoystickMotion()) return
        if (isStop && !isJoystickControlAllowed()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastControlSentAtMs < CONTROL_THROTTLE_MS) return
        lastControlSentAtMs = now
        viewModelScope.launch {
            if (!isStop && (deviceId != currentDeviceId || !canSendJoystickMotion())) return@launch
            Log.d(
                TAG,
                "MQTT sendRobotControl request: remoteX=$x, remoteY=$y, speedRatio=$speedRatio, " +
                    "maxSpeedMps=$maxSpeedMps",
            )
            val result = messageGateway.sendRobotControl(
                deviceId = deviceId,
                remoteX = x,
                remoteY = y,
                speedRatio = speedRatio.coerceIn(0f, MAX_SPEED_RATIO),
                maxSpeedMps = maxSpeedMps.coerceIn(0f, FIXED_MAX_SPEED_MPS),
            )
            logMqttResult("sendRobotControl", result)
        }
    }

    /** 将当前设备上报模式同步为 UI 和发送层的统一摇杆门禁。 */
    private fun refreshJoystickControlPermission() {
        val status = currentDeviceId?.let(latestDeviceStatuses::get)
        val connected = messageGateway.isConnected()
        val allowed = connected && currentDeviceId != null && isCreateMapJoystickControlAllowed(status)
        _uiState.update { it.copy(
            isConnected = connected,
            isJoystickControlAllowed = allowed,
            hasControlStatus = status != null,
            isAutomaticControl = status?.resolvedControlMode() == DeviceControlMode.AUTOMATIC,
            isDeviceEmergencyStopped = status?.emergencyStopActive == true,
        ) }
        if (!allowed) {
            stopJoystickContinuousSend()
            latestJoystickPosition = ZERO_JOYSTICK_POSITION
        }
    }

    private fun isJoystickControlAllowed(): Boolean =
        isCreateMapJoystickControlAllowed(currentDeviceId?.let(latestDeviceStatuses::get))

    private fun canSendJoystickMotion(): Boolean {
        val state = _uiState.value
        return pageEntered && !state.isBusy && messageGateway.isConnected() && isJoystickControlAllowed() &&
            (!state.mappingActive || state.mappingSessionId != null)
    }

    private fun logMqttResult(api: String, result: Result<*>) {
        result.fold(
            onSuccess = { Log.d(TAG, "MQTT $api success") },
            onFailure = { Log.w(TAG, "MQTT $api failed: ${it.message ?: it::class.java.simpleName}", it) },
        )
    }

    private fun showMessage(message: String) {
        _uiState.update { it.copy(userMessage = message) }
    }

    private fun requireDeviceId(): String =
        checkNotNull(currentDeviceId) { "建图目标设备无效" }

    override fun onCleared() {
        onLeave()
        super.onCleared()
    }

    private companion object {
        const val TAG = "CreateMapStep1"
        const val CANCEL_BUILD_TIMEOUT_MS = 25_000L
        const val CANCEL_BUILD_TIMEOUT_MESSAGE = "设备未确认退出建图，请重试"
        const val MANUAL_CONTROL_TIMEOUT_MS = 20_000L
        // 扫图快照轮询周期 1.5s
        const val MAP_SNAPSHOT_INTERVAL_MS = 1_500L
        // 普通手势滑动发送频率节流限制：100ms (10Hz)
        const val CONTROL_THROTTLE_MS = 100L
        // 摇杆非零点按住或锁定状态下，底盘喂狗周期补发间隔：200ms (5Hz)
        const val CONTINUOUS_JOYSTICK_SEND_INTERVAL_MS = 200L
        const val MAX_SPEED_RATIO = 1f
        const val FIXED_MAX_SPEED_MPS = 0.6f
        val ZERO_JOYSTICK_POSITION = JoystickPosition(0f, 0f, 0f, 0f, 0f)
    }
}

/** 等待目标车上报状态，再按协议识别其手动模式及急停状态。 */
internal fun isCreateMapJoystickControlAllowed(status: DeviceStatusData?): Boolean =
    status != null && !status.emergencyStopActive && status.resolvedControlMode() == DeviceControlMode.MANUAL

internal data class CreateMapManualControlValues(
    val speedRatio: Float,
    val maxSpeedMps: Float,
)

/** 建图摇杆使用径向拨动比例，最大直线速度固定为 0.6 m/s。 */
internal fun calculateCreateMapManualControl(distanceRatio: Float) = CreateMapManualControlValues(
    speedRatio = distanceRatio.coerceIn(0f, 1f),
    maxSpeedMps = 0.6f,
)

/**
 * 计算打开人工重定位编辑器时的默认预填位姿。
 *
 * 选取策略：
 * 1. 仅当机器人当前位姿的所有坐标都是有限数且落在当前栅格有效范围内时，才把它作为默认；
 * 2. 命中时再做一次 `coerceIn(-180f, 180f)` 清洗，避免底层上报 181.5° 这类越界值；
 * 3. 任何校验失败返回 `null`，调用方会回退到栅格中心 + 0° 作为默认位姿。
 *
 * 该函数有意保持纯函数性质，方便单元测试覆盖边界条件。
 */
internal fun initialRelocalizationPose(
    robotPose: DevicePosePayload?,
    raster: com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster?,
): DevicePosePayload? = robotPose?.takeIf { pose ->
    pose.x.isFinite() && pose.y.isFinite() && pose.headingDeg.isFinite() &&
        raster?.containsWorldPoint(MapWorldPoint(pose.x, pose.y)) == true
}?.let { pose -> pose.copy(headingDeg = pose.headingDeg.coerceIn(-180f, 180f)) }

/**
 * 重定位编辑器全状态复位函数。
 *
 * 同时清空：
 * - 编辑开关 [CreateMapStep1UiState.isRelocalizationEditing]
 * - 当前点位 [CreateMapStep1UiState.relocalizationPosition]
 * - 航向角 [CreateMapStep1UiState.relocalizationHeadingDeg]
 * - 点选等待 [CreateMapStep1UiState.isWaitingForRelocalizationPoint]
 * - 提交中标志位 [CreateMapStep1UiState.isRelocalizationSubmitting]
 *
 * 抽成扩展函数是为了在「取消」、「保存成功」等场景下复用，避免维护两份重置逻辑。
 */
private fun CreateMapStep1UiState.resetRelocalizationEditor() = copy(
    isRelocalizationEditing = false,
    relocalizationPosition = null,
    relocalizationHeadingDeg = 0f,
    isWaitingForRelocalizationPoint = false,
    isRelocalizationSubmitting = false,
)

/** 深度优先查找楼层节点显示名称。 */
private fun List<com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode>.findNodeName(id: String?): String? {
    if (id == null) return null
    forEach { node ->
        if (node.no == id) return node.name
        node.children.findNodeName(id)?.let { return it }
    }
    return null
}

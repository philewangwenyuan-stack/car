package com.sinelynx.bricktransporter.feature.monitor.ui

import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelAction
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelStatus
import com.sinelynx.bricktransporter.feature.common.component.CameraRtspOverlay
import com.sinelynx.bricktransporter.feature.common.component.JoystickPosition
import com.sinelynx.bricktransporter.feature.common.component.VirtualDirectionPad
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.ui.FittedMapPath
import com.sinelynx.bricktransporter.feature.map.ui.FittedMapRobotMarker
import com.sinelynx.bricktransporter.feature.map.ui.RadarRelocalizationPoseMarker
import com.sinelynx.bricktransporter.feature.map.ui.bitmapPointToViewportPoint
import com.sinelynx.bricktransporter.feature.map.ui.robotPoseToBitmapPoint
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapGeo
import com.sinelynx.bricktransporter.feature.monitor.R
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.DeviceDetailsUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.DeviceItemUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.FloorOptionUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorMapPointType
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorMapPointUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorRoadNetworkUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorUiState
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorViewModel
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.visibleGlobalPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import com.sinelynx.bricktransporter.feature.map.R as MapR

@Composable
fun MonitorRoute(
    viewModel: MonitorViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) {
        viewModel.onEnter()
        onDispose(viewModel::onHidden)
    }
    MonitorScreen(
        uiState = uiState,
        onStartTaskClick = viewModel::startTaskForDevice,
        onContinueTaskClick = viewModel::continueTaskForDevice,
        onPauseTaskClick = viewModel::pauseTaskForDevice,
        onStopTaskClick = viewModel::stopTaskForDevice,
        onReleaseElevatorClick = viewModel::releaseElevatorForDevice,
        onElevatorControl = viewModel::controlElevatorPanel,
        onJoystickClick = { deviceId -> viewModel.toggleJoystickDialog(deviceId, true) },
        onMapManagementClick = viewModel::openMapManagementDialog,
        onManualModeSwitchClick = viewModel::onManualModeSwitchClicked,
        onLightingControlClick = viewModel::onLightingControlClicked,
        onCameraClick = { deviceId, show -> viewModel.toggleCameraDialog(deviceId, show) },
        onJoystickPositionChanged = viewModel::onJoystickPositionChanged,
        onRunSpeedChange = viewModel::updateRunSpeed,
        onMaxSpeedMpsLimitChange = viewModel::updateMaxSpeedMpsLimit,
        onCylinderControlStart = viewModel::startCylinderControl,
        onCylinderControlStop = viewModel::stopCylinderControl,
        onFaultResetClick = viewModel::resetActiveDeviceFault,
        onFloorSelected = viewModel::onFloorSelected,
        onDismissJoystickDialog = { viewModel.toggleJoystickDialog(null, false) },
        // 地图管理弹窗相关事件统一透传给 ViewModel：楼层切换、雷达指令、人工重定位编辑
        // （开始点选/坐标变更/航向变更/取消/保存）以及关闭弹窗。
        onMapManagementFloorSelected = viewModel::selectMapManagementFloor,
        onLoadMapForLocalization = viewModel::loadMapForLocalization,
        onRetryMapManagementPreview = viewModel::retryMapManagementPreview,
        onMapManagementRadarCommandClick = viewModel::sendMapManagementRadarCommand,
        onBeginMapManagementRelocalizationPointSelection =
            viewModel::beginMapManagementRelocalizationPointSelection,
        onMapManagementRelocalizationPositionChanged =
            viewModel::updateMapManagementRelocalizationPosition,
        onMapManagementRelocalizationHeadingChanged =
            viewModel::updateMapManagementRelocalizationHeading,
        onCancelMapManagementRelocalization = viewModel::cancelMapManagementRelocalization,
        onSaveMapManagementRelocalization = viewModel::saveMapManagementRelocalization,
        onDismissMapManagementDialog = viewModel::closeMapManagementDialog,
        modifier = modifier
    )
}

@Composable
fun MonitorScreen(
    uiState: MonitorUiState,
    onStartTaskClick: (String) -> Unit,
    onContinueTaskClick: (String) -> Unit,
    onPauseTaskClick: (String) -> Unit,
    onStopTaskClick: (String) -> Unit,
    onReleaseElevatorClick: (String) -> Unit,
    onJoystickClick: (String) -> Unit,
    onMapManagementClick: (String) -> Unit,
    onManualModeSwitchClick: (String, Boolean) -> Unit,
    onLightingControlClick: (String) -> Unit,
    onCameraClick: (String, Boolean) -> Unit,
    onJoystickPositionChanged: (JoystickPosition) -> Unit,
    onRunSpeedChange: (Float) -> Unit,
    onMaxSpeedMpsLimitChange: (Float) -> Unit,
    onCylinderControlStart: (String) -> Unit,
    onCylinderControlStop: (String) -> Unit,
    onFaultResetClick: () -> Unit,
    onFloorSelected: (String) -> Unit,
    onDismissJoystickDialog: () -> Unit,
    onLoadMapForLocalization: () -> Unit = {},
    onRetryMapManagementPreview: (Boolean) -> Unit = {},
    onMapManagementFloorSelected: (String) -> Unit,
    onMapManagementRadarCommandClick: (CreateMapRadarCommand) -> Unit,
    onBeginMapManagementRelocalizationPointSelection: () -> Unit,
    onMapManagementRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
    onMapManagementRelocalizationHeadingChanged: (Float) -> Unit,
    onCancelMapManagementRelocalization: () -> Unit,
    onSaveMapManagementRelocalization: () -> Unit,
    onDismissMapManagementDialog: () -> Unit,
    onElevatorControl: suspend (String, ElevatorPanelAction, Int?) -> Result<ElevatorPanelStatus>,
    modifier: Modifier = Modifier
) {
    val decodedMap by rememberDecodedImageBitmap(uiState.mapImageBytes)
    val mapBitmap = decodedMap?.takeIf { it.bytes === uiState.mapImageBytes }?.bitmap
    val joystickMapBytes = uiState.joystickMapImagePayload?.imageBytes
    val decodedJoystickMap by rememberDecodedImageBitmap(joystickMapBytes)
    val joystickMap = decodedJoystickMap?.takeIf { it.bytes === joystickMapBytes }
    val joystickMapBitmap = joystickMap?.bitmap
    Box(modifier = modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            // 左侧设备列表栏
            LeftDeviceListPanel(
                devices = uiState.devices,
                onStartTaskClick = onStartTaskClick,
                onContinueTaskClick = onContinueTaskClick,
                onPauseTaskClick = onPauseTaskClick,
                onStopTaskClick = onStopTaskClick,
                onReleaseElevatorClick = onReleaseElevatorClick,
                onJoystickClick = onJoystickClick,
                onMapManagementClick = onMapManagementClick,
                onManualModeSwitchClick = onManualModeSwitchClick,
                onLightingControlClick = onLightingControlClick,
                onCameraClick = { deviceId ->
                    val isCurrentCameraActive =
                        uiState.showCameraDialogForDeviceId == deviceId ||
                            uiState.cameraPendingDeviceId == deviceId
                    onCameraClick(deviceId, !isCurrentCameraActive)
                },
                modifier = Modifier
                    .width(256.dp)
                    .fillMaxHeight()
                    .padding(end = 16.dp)
            )

            // 右侧大地图监控区
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                ZoomableMapPanel(
                    mapBitmap = mapBitmap,
                    mapImagePayload = uiState.mapImagePayload,
                    roadNetwork = uiState.roadNetwork,
                    mapPoints = uiState.mapPoints,
                    robotPoses = uiState.robotPoses.values,
                    devicePaths = visibleGlobalPaths(
                        selectedFloorId = uiState.selectedFloorId,
                        deviceFloorIds = uiState.deviceFloorIds,
                        globalPaths = uiState.globalPaths,
                    ),
                    modifier = Modifier.fillMaxSize()
                )

                FloorSelector(
                    floorOptions = uiState.floorOptions,
                    selectedFloorId = uiState.selectedFloorId,
                    onFloorSelected = onFloorSelected,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp)
                )

                if (mapBitmap != null) {
                    MonitorPointLegend(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = 16.dp),
                    )
                }
            }
            ElevatorControlPanel(
                devices = uiState.devices.filter { it.simulatedElevatorDeviceCode.isNotBlank() },
                connected = uiState.isConnected,
                request = onElevatorControl,
                modifier = Modifier.width(216.dp).fillMaxHeight(),
            )
        }

        // 摄像头浮窗 (定位在设备列表右侧，紧贴列表，且顶部与列表对齐)
        if (uiState.showCameraDialogForDeviceId != null) {
            Box(
                modifier = Modifier
                    .offset(x = 240.dp, y = 0.dp)
                    .zIndex(10f)
            ) {
                CameraRtspOverlay(
                    streamUrl = uiState.cameraStreamUrl,
                    onClose = { onCameraClick(uiState.showCameraDialogForDeviceId, false) })
            }
        }


        // 摇杆控制弹窗
        if (uiState.showJoystickDialog) {
            val activeDevice = uiState.devices.firstOrNull { it.id == uiState.activeControlDeviceId }
            JoystickDialog(
                runSpeed = uiState.runSpeed,
                maxSpeedMpsLimit = uiState.maxSpeedMpsLimit,
                mapBitmap = joystickMapBitmap,
                mapImagePayload = uiState.joystickMapImagePayload,
                robotPose = uiState.joystickRobotPose,
                showDirectionPad = activeDevice?.joystickControlAllowed == true,
                onPositionChanged = onJoystickPositionChanged,
                onRunSpeedChange = onRunSpeedChange,
                onMaxSpeedMpsLimitChange = onMaxSpeedMpsLimitChange,
                onCylinderControlStart = onCylinderControlStart,
                onCylinderControlStop = onCylinderControlStop,
                onFaultResetClick = onFaultResetClick,
                onDismissRequest = onDismissJoystickDialog
            )
        }

        // 地图管理弹窗：复用摇杆弹窗使用的实时地图快照（joystickMapBitmap / joystickMapImagePayload），
        // 因此二者共用同一份 mapImagePayload 数据流；controlsEnabled 汇总楼层切换、雷达指令
        // 与重定位提交三个「进行中」标志，任一为真即锁定控件。
        if (uiState.showMapManagementDialog) {
            MapManagementDialog(
                floorOptions = uiState.mapManagementFloorOptions,
                selectedFloorId = uiState.mapManagementFloorId,
                mapBitmap = joystickMapBitmap,
                mapImagePayload = uiState.joystickMapImagePayload,
                robotPose = uiState.mapManagementRobotPose,
                controlsEnabled = !uiState.mapManagementFloorChangeInFlight &&
                    uiState.mapManagementRadarCommandInFlight == null &&
                    !uiState.isMapManagementRelocalizationSubmitting,
                isRelocalizationEditing = uiState.isMapManagementRelocalizationEditing,
                relocalizationPosition = uiState.mapManagementRelocalizationPosition,
                relocalizationHeadingDeg = uiState.mapManagementRelocalizationHeadingDeg,
                isWaitingForRelocalizationPoint =
                    uiState.isMapManagementWaitingForRelocalizationPoint,
                isRelocalizationSubmitting = uiState.isMapManagementRelocalizationSubmitting,
                canSaveRelocalization = uiState.canSaveMapManagementRelocalization,
                initialPoseAllowed = uiState.mapManagementInitialPoseAllowed,
                localizationStatus = "车辆定位 · ${uiState.mapManagementLocatedFloor ?: "未定位"}\n" +
                    uiState.mapManagementLocalizationStatus,
                previewLoading = uiState.mapManagementPreviewLoading ||
                    (joystickMapBytes != null && joystickMap == null),
                previewError = uiState.mapManagementPreviewError
                    ?: "地图预览图片无法读取".takeIf { joystickMap != null && joystickMapBitmap == null },
                onRetryPreview = { onRetryMapManagementPreview(joystickMap != null && joystickMapBitmap == null) },
                onFloorSelected = onMapManagementFloorSelected,
                onLoadMap = onLoadMapForLocalization,
                onRadarCommandClick = onMapManagementRadarCommandClick,
                onBeginRelocalizationPointSelection =
                    onBeginMapManagementRelocalizationPointSelection,
                onRelocalizationPositionChanged =
                    onMapManagementRelocalizationPositionChanged,
                onRelocalizationHeadingChanged =
                    onMapManagementRelocalizationHeadingChanged,
                onCancelRelocalization = onCancelMapManagementRelocalization,
                onSaveRelocalization = onSaveMapManagementRelocalization,
                onDismissRequest = onDismissMapManagementDialog,
            )
        }
    }
}

private data class DecodedMapImage(val bytes: ByteArray, val bitmap: ImageBitmap?)

@Composable
private fun rememberDecodedImageBitmap(imageBytes: ByteArray?) = produceState<DecodedMapImage?>(
    initialValue = null,
    key1 = imageBytes,
) {
    value = null
    val bytes = imageBytes ?: return@produceState
    val bitmap = withContext(Dispatchers.Default) {
        runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
    value = DecodedMapImage(bytes, bitmap)
}

@Composable
private fun LeftDeviceListPanel(
    devices: List<DeviceItemUiState>,
    onStartTaskClick: (String) -> Unit,
    onContinueTaskClick: (String) -> Unit,
    onPauseTaskClick: (String) -> Unit,
    onStopTaskClick: (String) -> Unit,
    onReleaseElevatorClick: (String) -> Unit,
    onJoystickClick: (String) -> Unit,
    onMapManagementClick: (String) -> Unit,
    onManualModeSwitchClick: (String, Boolean) -> Unit,
    onLightingControlClick: (String) -> Unit,
    onCameraClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier
    ) {
        items(devices, key = DeviceItemUiState::id) { device ->
            DeviceItemCard(
                device = device,
                onStartTaskClick = { onStartTaskClick(device.id) },
                onContinueTaskClick = { onContinueTaskClick(device.id) },
                onPauseTaskClick = { onPauseTaskClick(device.id) },
                onStopTaskClick = { onStopTaskClick(device.id) },
                onReleaseElevatorClick = { onReleaseElevatorClick(device.id) },
                onJoystickClick = { onJoystickClick(device.id) },
                onMapManagementClick = { onMapManagementClick(device.id) },
                onManualModeSwitchClick = { enabled -> onManualModeSwitchClick(device.id, enabled) },
                onLightingControlClick = { onLightingControlClick(device.id) },
                onCameraClick = { onCameraClick(device.id) })
        }
    }
}

@Composable
private fun DeviceItemCard(
    device: DeviceItemUiState,
    onStartTaskClick: () -> Unit,
    onContinueTaskClick: () -> Unit,
    onPauseTaskClick: () -> Unit,
    onStopTaskClick: () -> Unit,
    onReleaseElevatorClick: () -> Unit,
    onJoystickClick: () -> Unit,
    onMapManagementClick: () -> Unit,
    onManualModeSwitchClick: (Boolean) -> Unit,
    onLightingControlClick: () -> Unit,
    onCameraClick: () -> Unit
) {
    var showConfirmDialog by remember { mutableStateOf(false) }
    var showDeviceDetailsDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }

    if (showConfirmDialog) {
        MonitorConfirmDialog(
            title = "开始运输",
            message = "请谨慎确定完成货物装卸，开启自动运输？",
            confirmText = "确定",
            cancelText = "取消",
            onConfirm = {
                showConfirmDialog = false
                onStartTaskClick()
            },
            onCancel = {
                showConfirmDialog = false
            }
        )
    }

    if (showDeviceDetailsDialog) {
        DeviceDetailsDialog(
            details = device.details,
            onDismissRequest = { showDeviceDetailsDialog = false }
        )
    }

    val cardShape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(268.dp)
            .shadow(
                elevation = 2.dp,
                shape = cardShape,
                spotColor = Color(0x0D000000),
                ambientColor = Color(0x0D000000)
            )
            .clip(cardShape)
            .background(Color(0xFFF6F8FB))
            .border(2.dp, Color.White, cardShape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(start = 16.dp, end = 16.dp, top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = MapR.drawable.ic_robot),
                    contentDescription = null,
                    modifier = Modifier
                        .size(12.dp, 16.dp)
                        .graphicsLayer(alpha = if (device.online) 1f else 0.5f)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = device.name,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = Color(0x80202937),
                    fontWeight = FontWeight.Medium
                )
            }

            Box(
                modifier = Modifier
                    .padding(top = 7.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (device.online) Color(0xFF33C461) else Color(0xFF9DA3AF))
            )
        }

        Box(
            modifier = Modifier
                .offset(x = 16.dp, y = 39.dp)
                .width(208.dp)
                .height(1.dp)
                .background(Color(0x14000000))
        )

        Column(
            modifier = Modifier
                .offset(x = 16.dp, y = 42.dp)
                .width(208.dp)
        ) {
            StatusRow("当前地图", device.currentMapName)
            StatusRow("电量", device.battery?.let { "$it%" } ?: "--")
            StatusRow("速度", "${device.speed}m/s")
            val statusText = if (device.online) {
                when (device.taskState) {
                    "idle" -> "空闲"
                    "transporting" -> "运输中"
                    "returning_to_loading" -> "返回装货点"
                    "loading" -> "装货"
                    "unloading" -> "卸货"
                    "parking" -> "泊车点等待"
                    "paused" -> "任务暂停"
                    "stopped" -> "任务停止"
                    "completed" -> "任务完成"
                    "error" -> "任务失败"
                    else -> device.statusText
                }
            } else {
                device.statusText
            }
            StatusRow(
                "状态",
                statusText,
                valueColor = if (device.online) Color(0xFF202937) else Color(0xFF9DA3AF)
            )
        }

        Row(
            modifier = Modifier
                .offset(x = 16.dp, y = 124.dp)
                .width(208.dp)
                .height(34.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (device.isManualMode) "手动模式" else "自动模式",
                color = Color(0x80202937),
                fontSize = 12.sp,
                lineHeight = 20.sp,
            )
            Switch(
                checked = device.isManualMode,
                onCheckedChange = onManualModeSwitchClick,
                enabled = device.modeSwitchEnabled,
            )
        }

        Button(
            onClick = onLightingControlClick,
            enabled = device.lightingControlEnabled,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0x1A00A0E9),
                contentColor = Color(0xFF00A0E9),
                disabledContainerColor = Color(0x0D202937),
                disabledContentColor = Color(0x66202937),
            ),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier
                .offset(x = 16.dp, y = 166.dp)
                .width(208.dp)
                .height(34.dp),
        ) {
            Text(
                text = device.lightingButtonText,
                fontSize = 12.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }

        if (device.online) {
            Row(
                modifier = Modifier
                    .offset(x = 16.dp, y = 208.dp)
                    .width(208.dp)
                    .height(48.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (buttonText, buttonColor, onButtonClick) = when (device.taskState) {
                    "idle","stopped", "completed", "error" -> Triple(
                        "开始运输",
                        Color(0xFF00A0E9),
                        { showConfirmDialog = true }
                    )
                    else -> Triple(
                        "开始运输",
                        Color(0x3300A0E9),
                        {  }
                    )
                }

                Button(
                    onClick = onButtonClick,
                    colors = ButtonDefaults.buttonColors(containerColor = buttonColor),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(96.dp, 48.dp)
                ) {
                    Text(
                        text = buttonText,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                DeviceActionButton(
                    iconRes = R.drawable.ic_remote_unchecked,
                    description = "遥控手柄",
                    onClick = onJoystickClick
                )

                DeviceMoreActionButton(
                    expanded = showMoreMenu,
                    taskState = device.taskState,
                    onExpandedChange = { showMoreMenu = it },
                    onDeviceDetailsClick = { showDeviceDetailsDialog = true },
                    onMapManagementClick = onMapManagementClick,
                    onVideoClick = onCameraClick,
                    onContinueTaskClick = onContinueTaskClick,
                    onPauseTaskClick = onPauseTaskClick,
                    onStopTaskClick = onStopTaskClick,
                    onReleaseElevatorClick = onReleaseElevatorClick
                )
            }
        }
    }
}

@Composable
private fun DeviceActionButton(
    iconRes: Int,
    description: String,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .size(48.dp)
            .shadow(
                elevation = 4.dp,
                shape = shape,
                spotColor = Color(0x1A000000),
                ambientColor = Color(0x1A000000)
            )
            .background(Color.White, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = description,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color(0xFF202937)),
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun DeviceMoreActionButton(
    expanded: Boolean,
    taskState: String,
    onExpandedChange: (Boolean) -> Unit,
    onDeviceDetailsClick: () -> Unit,
    onMapManagementClick: () -> Unit,
    onVideoClick: () -> Unit,
    onContinueTaskClick: () -> Unit,
    onPauseTaskClick: () -> Unit,
    onStopTaskClick: () -> Unit,
    onReleaseElevatorClick: () -> Unit
) {
    val buttonShape = RoundedCornerShape(16.dp)
    Box(modifier = Modifier.size(48.dp)) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .shadow(
                    elevation = 4.dp,
                    shape = buttonShape,
                    spotColor = Color(0x1A000000),
                    ambientColor = Color(0x1A000000)
                )
                .background(Color.White, buttonShape)
                .clickable { onExpandedChange(true) },
            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .background(Color(0xFF202937), CircleShape)
                )
            }
        }

        if (expanded) {
            val density = LocalDensity.current
            val yOffsetPx = with(density) { 52.dp.roundToPx() }
            Popup(
                alignment = Alignment.TopEnd,
                offset = IntOffset(0, yOffsetPx),
                onDismissRequest = { onExpandedChange(false) },
                properties = PopupProperties(focusable = true)
            ) {
                Column(
                    modifier = Modifier
                        .width(132.dp)
                        .shadow(
                            elevation = 2.dp,
                            shape = RoundedCornerShape(12.dp),
                            spotColor = Color(0x0D000000),
                            ambientColor = Color(0x0D000000)
                        )
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                ) {
                    DeviceMoreMenuItem(
                        text = "设备详情",
                        textColor = Color(0xFF202937),
                        onClick = {
                            onExpandedChange(false)
                            onDeviceDetailsClick()
                        }
                    )
                    DeviceMoreMenuDivider()
                    DeviceMoreMenuItem(
                        text = "地图管理",
                        textColor = Color(0xFF202937),
                        onClick = {
                            onExpandedChange(false)
                            onMapManagementClick()
                        }
                    )
                    DeviceMoreMenuDivider()
                    DeviceMoreMenuItem(
                        text = "释放电梯",
                        textColor = Color(0xFF202937),
                        onClick = {
                            onExpandedChange(false)
                            onReleaseElevatorClick()
                        }
                    )
                    DeviceMoreMenuDivider()
                    DeviceMoreMenuItem(
                        text = "视频",
                        textColor = Color(0xFF202937),
                        onClick = {
                            onExpandedChange(false)
                            onVideoClick()
                        }
                    )
                    DeviceMoreMenuDivider()
                    val isPaused = taskState in setOf(
                        "paused",
                        "loading",
                        "unloading"
                    )
                    val showPauseOrResume = isPaused || taskState in setOf(
                        "transporting",
                        "returning_to_loading",
                        "loading",
                        "unloading",
                        "parking",
                    )
                    if (showPauseOrResume) {
                        DeviceMoreMenuItem(
                            text = if (isPaused) "继续任务" else "暂停任务",
                            textColor = Color(0xFFFFB027),
                            onClick = {
                                onExpandedChange(false)
                                if (isPaused) {
                                    onContinueTaskClick()
                                } else {
                                    onPauseTaskClick()
                                }
                            }
                        )
                        DeviceMoreMenuDivider()
                    }
                    DeviceMoreMenuItem(
                        text = "结束任务",
                        textColor = Color(0xFFD82B2A),
                        onClick = {
                            onExpandedChange(false)
                            onStopTaskClick()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceDetailsDialog(
    details: DeviceDetailsUiState,
    onDismissRequest: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow) {
            dialogWindow?.setDimAmount(0.6f)
            onDispose { }
        }

        Surface(
            modifier = Modifier.size(width = 640.dp, height = 440.dp),
            shape = RoundedCornerShape(32.dp),
            color = Color.White
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Text(
                    text = "设备详情",
                    modifier = Modifier.offset(x = 48.dp, y = 24.dp),
                    color = Color.Black,
                    fontSize = 20.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Medium
                )

                Image(
                    painter = painterResource(id = MapR.drawable.ic_robot),
                    contentDescription = null,
                    modifier = Modifier
                        .offset(x = 101.dp, y = 119.dp)
                        .size(width = 120.dp, height = 160.dp)
                )

                Column(
                    modifier = Modifier
                        .offset(x = 311.dp, y = 92.dp)
                        .size(width = 285.dp, height = 300.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    DeviceDetailRow(
                        label = "系统状态:",
                        value = details.systemStatusText,
                        alert = details.systemFault,
                    )
                    DeviceDetailRow("背砖车运行状态:", details.runStatusText)
                    DeviceDetailRow("背砖车操作模式:", details.operationModeText)
                    DeviceDetailRow("左轮速度:", details.leftWheelSpeedText)
                    DeviceDetailRow("右轮速度:", details.rightWheelSpeedText)
                    DeviceDetailRow("前轮转向角度:", details.steeringAngleText)
                    DeviceDetailRow("油缸伸缩长度:", details.cylinderPositionText)
                    DeviceDetailRow("电池电量:", details.batteryText)
                    Row {
                        DeviceDetailTextLine(
                            text = "异常类型:",
                            color = Color(0xFF666666),
                            modifier = Modifier.width(166.dp),
                        )
                        Column {
                            details.faultTexts.forEach { fault ->
                                DeviceDetailTextLine(
                                    text = fault,
                                    color = deviceDetailValueColor(
                                        value = fault,
                                        alert = details.hasActiveFaults,
                                    ),
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }

                Image(
                    painter = painterResource(id = R.drawable.device_details_close),
                    contentDescription = "关闭设备详情",
                    modifier = Modifier
                        .offset(x = 582.dp, y = 32.dp)
                        .size(32.dp)
                        .clickable(onClick = onDismissRequest)
                )
            }
        }
    }
}

@Composable
private fun DeviceDetailTextLine(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
        maxLines = maxLines
    )
}

@Composable
private fun DeviceDetailRow(
    label: String,
    value: String,
    alert: Boolean = false,
) {
    Row {
        DeviceDetailTextLine(
            text = label,
            color = Color(0xFF666666),
            modifier = Modifier.width(166.dp),
        )
        DeviceDetailTextLine(
            text = value,
            color = deviceDetailValueColor(value, alert),
        )
    }
}

private fun deviceDetailValueColor(value: String, alert: Boolean): Color = when {
    alert -> Color(0xFFD82B2A)
    value == DeviceDetailsUiState.STATUS_NOT_REPORTED -> Color(0xFF9DA3AF)
    else -> Color(0xFF1A1A1A)
}

@Composable
private fun DeviceMoreMenuItem(
    text: String,
    textColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun DeviceMoreMenuDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 9.dp)
            .height(1.dp)
            .background(Color(0x14000000))
    )
}

@Composable
private fun StatusRow(label: String, value: String, valueColor: Color = Color(0xFF202937)) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$label：",
            color = Color(0x80202937),
            fontSize = 12.sp,
            lineHeight = 20.sp
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 12.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * 可缩放/平移的地图面板，被监控主页、摇杆弹窗与地图管理弹窗共用。
 *
 * 除常规的地图、路网、点位、机器人标记与全局路径渲染外，本组件还支持「重定位点选」模式：
 * - [pointSelectionEnabled] 为 true 时，画布改为拦截点击并把换算出的世界坐标通过
 *   [onRelocalizationPositionSelected] 回传，同时禁用缩放/平移手势；
 * - [relocalizationPosition] / [relocalizationHeadingDeg] 非空/非零时，在其位置绘制
 *   [RadarRelocalizationPoseMarker]，直观展示待提交位姿。
 *
 * @param mapBitmap 已解码的地图位图；为 `null` 时绘制占位渐变背景。
 * @param mapImagePayload 地图几何元数据，用于世界坐标与像素坐标互转。
 * @param roadNetwork 当前楼层路网，可选。
 * @param mapPoints 地图点位标记（装/卸/电梯/泊车点）。
 * @param robotPoses 需要绘制的机器人位姿集合。
 * @param devicePaths 各设备的全局路径分段。
 * @param relocalizationPosition 待提交的重定位世界坐标；为 `null` 时不绘制标记。
 * @param relocalizationHeadingDeg 待提交的重定位航向角。
 * @param pointSelectionEnabled 是否处于重定位点选模式（拦截点击）。
 * @param onRelocalizationPositionSelected 点选模式下选中世界坐标的回调。
 * @param shape 面板圆角；弹窗场景可传 0dp。
 * @param showBorder 是否绘制白色描边。
 */
@Composable
internal fun ZoomableMapPanel(
    mapBitmap: ImageBitmap?,
    mapImagePayload: MapImagePayload?,
    roadNetwork: MonitorRoadNetworkUiState? = null,
    mapPoints: List<MonitorMapPointUiState> = emptyList(),
    robotPoses: Collection<DevicePosePayload>,
    devicePaths: Map<String, List<List<DevicePosePayload>>> = emptyMap(),
    relocalizationPosition: MapWorldPoint? = null,
    relocalizationHeadingDeg: Float = 0f,
    pointSelectionEnabled: Boolean = false,
    onRelocalizationPositionSelected: (MapWorldPoint) -> Unit = {},
    shape: RoundedCornerShape = RoundedCornerShape(24.dp),
    showBorder: Boolean = true,
    modifier: Modifier = Modifier
) {
    var mapZoom by remember(mapBitmap) { mutableStateOf(1f) }
    var mapPan by remember(mapBitmap) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember(mapBitmap) { mutableStateOf(IntSize.Zero) }
    val mapGeo = remember(mapImagePayload) {
        mapImagePayload?.let { payload ->
            MapGeo(
                mapWidth = payload.sourceWidth,
                mapHeight = payload.sourceHeight,
                resolution = payload.resolution,
                originX = payload.originX,
                originY = payload.originY,
                headingDeg = payload.headingDeg,
                mapVersion = 0
            )
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xFFF6F8FB))
            .then(
                if (showBorder) Modifier.border(2.dp, Color.White, shape) else Modifier
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportSize = it }
                .pointerInput(
                    mapBitmap,
                    mapImagePayload,
                    viewportSize,
                    pointSelectionEnabled,
                ) {
                    val bitmap = mapBitmap ?: return@pointerInput
                    // 在重定位点选模式下只响应单击：把屏幕点击坐标反算成世界坐标后回调，
                    // 换算失败（点在图片之外）时静默忽略；其余情况保持原有的缩放/平移手势。
                    if (pointSelectionEnabled) {
                        detectTapGestures { viewportPoint ->
                            monitorViewportPointToWorld(
                                viewportPoint = viewportPoint,
                                viewportSize = viewportSize,
                                bitmapSize = bitmap.width to bitmap.height,
                                mapImagePayload = mapImagePayload,
                                viewportScale = mapZoom,
                                viewportOffset = mapPan,
                            )?.let(onRelocalizationPositionSelected)
                        }
                    } else {
                        var gestureZoom = mapZoom
                        var gesturePan = mapPan
                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                            val viewport = updateMonitorMapViewport(
                                zoom = gestureZoom,
                                pan = gesturePan,
                                centroid = centroid,
                                panChange = panChange,
                                zoomChange = zoomChange,
                                viewportSize = viewportSize,
                                bitmapWidth = bitmap.width,
                                bitmapHeight = bitmap.height,
                            )
                            gestureZoom = viewport.zoom
                            gesturePan = viewport.pan
                            mapZoom = viewport.zoom
                            mapPan = viewport.pan
                        }
                    }
                },
        ) {
            AnimatedContent(
                targetState = mapBitmap,
                transitionSpec = {
                    fadeIn(animationSpec = tween(durationMillis = 250)) togetherWith
                        fadeOut(animationSpec = tween(durationMillis = 250))
                },
                label = "MonitorMapTransition",
            ) { bitmap ->
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "运输监控地图",
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = mapZoom
                                scaleY = mapZoom
                                translationX = mapPan.x
                                translationY = mapPan.y
                            },
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        Color(0xFFE7EBF2), Color(0xFFADB6C2)
                                    ),
                                    radius = 900f,
                                )
                            )
                    )
                }
            }

            roadNetwork?.let {
                FittedRoadNetwork(
                    roadNetwork = it,
                    geo = mapGeo,
                    mapImageSize = mapImagePayload?.let { payload ->
                        payload.sourceWidth to payload.sourceHeight
                    },
                    bitmapSize = mapBitmap?.let { bitmap -> bitmap.width to bitmap.height },
                    viewportScale = mapZoom,
                    viewportOffset = mapPan,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            devicePaths.forEach { (deviceId, segments) ->
                val pathColor = GLOBAL_PATH_COLORS[
                    Math.floorMod(deviceId.hashCode(), GLOBAL_PATH_COLORS.size)
                ]
                segments.forEach { points ->
                    FittedMapPath(
                        points = points,
                        geo = mapGeo,
                        mapImageSize = mapImagePayload?.let { it.sourceWidth to it.sourceHeight },
                        bitmapSize = mapBitmap?.let { it.width to it.height },
                        color = pathColor,
                        strokeWidth = 4.dp,
                        viewportScale = mapZoom,
                        viewportOffset = mapPan,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            FittedMapPoints(
                points = mapPoints,
                geo = mapGeo,
                mapImageSize = mapImagePayload?.let { it.sourceWidth to it.sourceHeight },
                bitmapSize = mapBitmap?.let { it.width to it.height },
                viewportScale = mapZoom,
                viewportOffset = mapPan,
                modifier = Modifier.fillMaxSize(),
            )

            robotPoses.forEach { robotPose ->
                FittedMapRobotMarker(
                    pose = robotPose,
                    geo = mapGeo,
                    mapImageSize = mapImagePayload?.let { it.sourceWidth to it.sourceHeight },
                    bitmapSize = mapBitmap?.let { it.width to it.height },
                    viewportScale = mapZoom,
                    viewportOffset = mapPan
                )
            }

            // 待提交的重定位位姿标记：把世界坐标经「世界→位图→视口」两段换算得到屏幕位置，
            // 再绘制成与 Step1 一致的蓝色圆点 + 朝向线标记。
            relocalizationPosition?.let { point ->
                val bitmap = mapBitmap ?: return@let
                val pose = DevicePosePayload(point.x, point.y, relocalizationHeadingDeg)
                val center = robotPoseToBitmapPoint(
                    pose = pose,
                    geo = mapGeo,
                    mapImageSize = mapImagePayload?.let { it.sourceWidth to it.sourceHeight },
                    bitmapSize = bitmap.width to bitmap.height,
                )?.let { bitmapPoint ->
                    bitmapPointToViewportPoint(
                        bitmapPoint = bitmapPoint,
                        viewportSize = viewportSize,
                        bitmapSize = bitmap.width to bitmap.height,
                        viewportScale = mapZoom,
                        viewportOffset = mapPan,
                    )
                }
                if (center != null) {
                    RadarRelocalizationPoseMarker(center, relocalizationHeadingDeg)
                }
            }
        }
    }
}

/**
 * 把地图面板上的视口坐标（屏幕像素）反算为世界坐标（米）。
 *
 * 换算链路依次撤销三层变换：
 * 1. 视口变换：减去平移 [viewportOffset] 并除以缩放 [viewportScale]，得到「未变换」坐标；
 * 2. 自适应适配（Fit）：减去居中偏移 [fittedScale]（等比缩放后的黑边留白），还原为位图像素；
 * 3. 位图 → 栅格 → 世界：按 [MapImagePayload] 的 `sourceWidth/sourceHeight` 还原到原始栅格，
 *    再乘以分辨率 `resolution`；注意栅格 Y 轴方向与世界 Y 轴相反，需用 `sourceHeight - rawY` 翻转；
 * 4. 最后按地图朝向角 `headingDeg` 做正向旋转，叠加原点 `originX/originY` 得到世界坐标。
 *
 * 任一入参非法（尺寸/分辨率/缩放非正、payload 为空）或点击落在位图范围之外时返回 `null`，
 * 调用方据此忽略该次点击。
 */
internal fun monitorViewportPointToWorld(
    viewportPoint: Offset,
    viewportSize: IntSize,
    bitmapSize: Pair<Int, Int>,
    mapImagePayload: MapImagePayload?,
    viewportScale: Float,
    viewportOffset: Offset,
): MapWorldPoint? {
    val payload = mapImagePayload ?: return null
    if (viewportSize.width <= 0 || viewportSize.height <= 0 ||
        bitmapSize.first <= 0 || bitmapSize.second <= 0 ||
        payload.sourceWidth <= 0 || payload.sourceHeight <= 0 ||
        payload.resolution <= 0f || viewportScale <= 0f
    ) return null
    val fittedScale = minOf(
        viewportSize.width / bitmapSize.first.toFloat(),
        viewportSize.height / bitmapSize.second.toFloat(),
    )
    val imageOffset = Offset(
        x = (viewportSize.width - bitmapSize.first * fittedScale) / 2f,
        y = (viewportSize.height - bitmapSize.second * fittedScale) / 2f,
    )
    val untransformed = (viewportPoint - viewportOffset) / viewportScale
    val bitmapX = (untransformed.x - imageOffset.x) / fittedScale
    val bitmapY = (untransformed.y - imageOffset.y) / fittedScale
    if (bitmapX !in 0f..bitmapSize.first.toFloat() ||
        bitmapY !in 0f..bitmapSize.second.toFloat()
    ) return null
    val rawX = bitmapX * payload.sourceWidth / bitmapSize.first.toFloat()
    val rawY = bitmapY * payload.sourceHeight / bitmapSize.second.toFloat()
    val localX = rawX * payload.resolution
    val localY = (payload.sourceHeight - rawY) * payload.resolution
    val radians = Math.toRadians(payload.headingDeg.toDouble())
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    return MapWorldPoint(
        x = payload.originX.toFloat() + cosine * localX - sine * localY,
        y = payload.originY.toFloat() + sine * localX + cosine * localY,
    )
}

/** 地图面板的视口状态：缩放倍率与平移偏移量（均为纯计算值，便于测试）。 */
internal data class MonitorMapViewport(
    val zoom: Float,
    val pan: Offset,
)

/**
 * 根据一次缩放手势更新地图视口，保证缩放围绕手指焦点（[centroid]）进行且不越界。
 *
 * 计算步骤：
 * 1. 把当前缩放乘以 [zoomChange] 并裁剪到 `[MIN_MONITOR_MAP_ZOOM, MAX_MONITOR_MAP_ZOOM]`；
 * 2. 以 [centroid] 为不动点计算新的平移量（等价于「焦点位置在缩放前后保持一致」），
 *    再叠加手势平移 [panChange]；
 * 3. 通过 [clampMonitorMapPan] 限制平移范围，避免地图被拖出可视区域。
 *
 * @param zoom 当前缩放倍率。
 * @param pan 当前平移偏移。
 * @param centroid 手势焦点（视口坐标）。
 * @param panChange 本次手势产生的平移增量。
 * @param zoomChange 本次手势产生的缩放增量（倍率）。
 * @param viewportSize 视口尺寸。
 * @param bitmapWidth 位图宽度。
 * @param bitmapHeight 位图高度。
 */
internal fun updateMonitorMapViewport(
    zoom: Float,
    pan: Offset,
    centroid: Offset,
    panChange: Offset,
    zoomChange: Float,
    viewportSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
): MonitorMapViewport {
    val newZoom = (zoom * zoomChange).coerceIn(MIN_MONITOR_MAP_ZOOM, MAX_MONITOR_MAP_ZOOM)
    val zoomRatio = if (zoom == 0f) 1f else newZoom / zoom
    val proposedPan = centroid - (centroid - pan) * zoomRatio + panChange
    return MonitorMapViewport(
        zoom = newZoom,
        pan = clampMonitorMapPan(
            pan = proposedPan,
            zoom = newZoom,
            viewportSize = viewportSize,
            bitmapWidth = bitmapWidth,
            bitmapHeight = bitmapHeight,
        ),
    )
}

/**
 * 限制地图平移范围，保证地图边缘始终可达且不会完全拖出视口。
 *
 * 思路：先按「等比适配」计算基线与偏移，再求出横向/纵向允许的平移区间：
 * - 当缩放后的图片宽度小于视口宽度时，允许在两侧各留 [MONITOR_MAP_EDGE_MARGIN_PX] 的留白，
 *   因此区间取「左留白」到「右留白」；
 * - 当图片宽度大于视口宽度时，区间反转，保证图片至少铺满视口且边缘可短暂越界少许；
 * - 最终用 `coerceIn(min, max)`（并对区间取 min/max 兜底）把平移量夹在其中。
 *
 * 任一尺寸非法（视口或位图非正）时原样返回 [pan]，避免除零与错误裁剪。
 */
internal fun clampMonitorMapPan(
    pan: Offset,
    zoom: Float,
    viewportSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
): Offset {
    val canvasWidth = viewportSize.width.toFloat()
    val canvasHeight = viewportSize.height.toFloat()
    if (canvasWidth <= 0f || canvasHeight <= 0f || bitmapWidth <= 0 || bitmapHeight <= 0) {
        return pan
    }

    val baseScale = min(canvasWidth / bitmapWidth, canvasHeight / bitmapHeight)
    val baseOffset = Offset(
        x = (canvasWidth - bitmapWidth * baseScale) / 2f,
        y = (canvasHeight - bitmapHeight * baseScale) / 2f,
    )
    val imageWidth = bitmapWidth * baseScale * zoom
    val imageHeight = bitmapHeight * baseScale * zoom
    val minPanX: Float
    val maxPanX: Float
    val minPanY: Float
    val maxPanY: Float

    if (imageWidth <= canvasWidth - MONITOR_MAP_EDGE_MARGIN_PX * 2f) {
        minPanX = MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.x
        maxPanX = canvasWidth - MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.x - imageWidth
    } else {
        minPanX = canvasWidth - MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.x - imageWidth
        maxPanX = MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.x
    }
    if (imageHeight <= canvasHeight - MONITOR_MAP_EDGE_MARGIN_PX * 2f) {
        minPanY = MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.y
        maxPanY = canvasHeight - MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.y - imageHeight
    } else {
        minPanY = canvasHeight - MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.y - imageHeight
        maxPanY = MONITOR_MAP_EDGE_MARGIN_PX - zoom * baseOffset.y
    }
    return Offset(
        x = pan.x.coerceIn(minOf(minPanX, maxPanX), maxOf(minPanX, maxPanX)),
        y = pan.y.coerceIn(minOf(minPanY, maxPanY), maxOf(minPanY, maxPanY)),
    )
}

/** 地图最小缩放倍率（缩小到 0.5 倍）。 */
private const val MIN_MONITOR_MAP_ZOOM = 0.5f
/** 地图最大缩放倍率（放大到 3 倍）。 */
private const val MAX_MONITOR_MAP_ZOOM = 3f
/** 平移裁剪时允许地图边缘与视口边缘之间的留白（像素）。 */
private const val MONITOR_MAP_EDGE_MARGIN_PX = 32f

@Composable
private fun FittedMapPoints(
    points: List<MonitorMapPointUiState>,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?,
    viewportScale: Float,
    viewportOffset: Offset,
    modifier: Modifier = Modifier,
) {
    val resolvedBitmapSize = bitmapSize ?: mapImageSize
    val density = LocalDensity.current
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(32, 41, 55)
        }
    }.also { paint ->
        paint.textSize = with(density) { 12.sp.toPx() }
    }
    Canvas(modifier = modifier) {
        val bmpSize = resolvedBitmapSize ?: return@Canvas
        val viewportSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        points.forEach { point ->
            val bitmapPoint = robotPoseToBitmapPoint(
                pose = point.pose,
                geo = geo,
                mapImageSize = mapImageSize,
                bitmapSize = bitmapSize,
            ) ?: return@forEach
            val center = bitmapPointToViewportPoint(
                bitmapPoint = bitmapPoint,
                viewportSize = viewportSize,
                bitmapSize = bmpSize,
                viewportScale = viewportScale,
                viewportOffset = viewportOffset,
            ) ?: return@forEach
            drawMonitorPointMarker(
                center = center,
                headingDeg = point.pose.headingDeg,
                name = point.name,
                markerColor = point.type.markerColor(),
                labelPaint = labelPaint,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMonitorPointMarker(
    center: Offset,
    headingDeg: Float,
    name: String,
    markerColor: Color,
    labelPaint: Paint,
) {
    val headingRad = Math.toRadians(headingDeg.toDouble())
    val directionEnd = Offset(
        x = center.x + cos(headingRad).toFloat() * 22f,
        y = center.y - sin(headingRad).toFloat() * 22f,
    )
    val directionX = directionEnd.x - center.x
    val directionY = directionEnd.y - center.y
    val directionLength = hypot(directionX, directionY).coerceAtLeast(1f)
    val unitX = directionX / directionLength
    val unitY = directionY / directionLength
    val perpendicularX = -unitY
    val perpendicularY = unitX
    val arrowBase = Offset(directionEnd.x - unitX * 6f, directionEnd.y - unitY * 6f)
    val lineStart = Offset(center.x + unitX * 5f, center.y + unitY * 5f)
    val lineColor = Color(0xFF202937)

    drawLine(lineColor, lineStart, directionEnd, 1.5f, StrokeCap.Round)
    drawLine(
        lineColor,
        directionEnd,
        Offset(arrowBase.x + perpendicularX * 4f, arrowBase.y + perpendicularY * 4f),
        1.5f,
        StrokeCap.Round,
    )
    drawLine(
        lineColor,
        directionEnd,
        Offset(arrowBase.x - perpendicularX * 4f, arrowBase.y - perpendicularY * 4f),
        1.5f,
        StrokeCap.Round,
    )
    drawCircle(markerColor, 5f, center)
    drawCircle(lineColor, 5f, center, style = Stroke(1.5f))
    val labelWidth = labelPaint.measureText(name)
    drawContext.canvas.nativeCanvas.drawText(
        name,
        center.x - labelWidth / 2f,
        min(center.y, directionEnd.y) - 7f,
        labelPaint,
    )
}

private fun MonitorMapPointType.markerColor(): Color = when (this) {
    MonitorMapPointType.BRICK_PICKUP -> Color(0xFF00A0E9)
    MonitorMapPointType.BRICK_DROPOFF -> Color(0xFF00C853)
    MonitorMapPointType.ELEVATOR -> Color(0xFFFFB619)
    MonitorMapPointType.PARKING -> Color(0xFFE52A2A)
}

@Composable
private fun MonitorPointLegend(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .width(108.dp)
            .shadow(6.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF6F8FB))
            .border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MonitorPointLegendLine(MonitorMapPointType.BRICK_PICKUP)
        MonitorPointLegendLine(MonitorMapPointType.BRICK_DROPOFF)
        MonitorPointLegendLine(MonitorMapPointType.ELEVATOR)
        MonitorPointLegendLine(MonitorMapPointType.PARKING)
    }
}

@Composable
private fun MonitorPointLegendLine(type: MonitorMapPointType) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(type.markerColor(), CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(type.label, color = Color.Black, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun FittedRoadNetwork(
    roadNetwork: MonitorRoadNetworkUiState,
    geo: MapGeo?,
    mapImageSize: Pair<Int, Int>?,
    bitmapSize: Pair<Int, Int>?,
    viewportScale: Float,
    viewportOffset: Offset,
    modifier: Modifier = Modifier,
) {
    val resolvedBitmapSize = bitmapSize ?: mapImageSize
    val density = LocalDensity.current
    val strokeWidthPx = with(density) { 1.5.dp.toPx() }
    Canvas(modifier = modifier) {
        val bmpSize = resolvedBitmapSize ?: return@Canvas
        val viewportSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val points = roadNetwork.points.map { point ->
            val bitmapPoint = robotPoseToBitmapPoint(
                pose = point,
                geo = geo,
                mapImageSize = mapImageSize,
                bitmapSize = bitmapSize,
            ) ?: return@Canvas
            bitmapPointToViewportPoint(
                bitmapPoint = bitmapPoint,
                viewportSize = viewportSize,
                bitmapSize = bmpSize,
                viewportScale = viewportScale,
                viewportOffset = viewportOffset,
            ) ?: return@Canvas
        }
        if (points.size < 2) return@Canvas
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { point -> lineTo(point.x, point.y) }
            if (roadNetwork.closed && points.size >= 3) close()
        }
        if (roadNetwork.closed && points.size >= 3) {
            drawPath(path = path, color = Color(0x6633C461))
        }
        drawPath(
            path = path,
            color = Color(0xFF33C461),
            style = Stroke(
                width = strokeWidthPx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

private val GLOBAL_PATH_COLORS = listOf(
    Color(0xFF1677D2),
    Color(0xFF21B544),
    Color(0xFFE67E22),
    Color(0xFF8E44AD),
    Color(0xFF00A0E9),
    Color(0xFFD81B60),
)

@Composable
private fun CenterRobotMarker(
    zoom: Float, pan: Offset, modifier: Modifier = Modifier
) {
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val markerWidth = 36.dp
    val markerHeight = 48.dp
    val markerWidthPx = with(density) { markerWidth.toPx() }
    val markerHeightPx = with(density) { markerHeight.toPx() }

    Box(
        modifier = modifier.onSizeChanged { viewportSize = it }) {
        if (viewportSize.width <= 0 || viewportSize.height <= 0) return@Box
        val center = Offset(
            x = viewportSize.width / 2f, y = viewportSize.height / 2f
        )
        val transformedCenter = Offset(
            x = center.x * zoom + pan.x, y = center.y * zoom + pan.y
        )
        Image(
            painter = painterResource(MapR.drawable.ic_robot),
            contentDescription = "机器人坐标",
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (transformedCenter.x - markerWidthPx / 2f).roundToInt(),
                        y = (transformedCenter.y - markerHeightPx / 2f).roundToInt()
                    )
                }
                .size(width = markerWidth, height = markerHeight))
    }
}

/**
 * 楼层下拉选择器（自绘，非 Material 组件）。
 *
 * 默认态展示当前楼层名，点击后弹出可滚动的楼层列表；列表为空时展示「暂无地图数据」并禁用点击。
 *
 * @param floorOptions 可选楼层列表。
 * @param selectedFloorId 当前选中楼层 ID。
 * @param onFloorSelected 楼层选择回调。
 * @param width 选择器宽度；监控主页与地图管理弹窗使用不同宽度。
 * @param enabled 是否可交互；地图管理弹窗在重定位编辑态会置为 false。
 */
@Composable
internal fun FloorSelector(
    floorOptions: List<FloorOptionUiState>,
    selectedFloorId: String?,
    onFloorSelected: (String) -> Unit,
    width: androidx.compose.ui.unit.Dp = 240.dp,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedFloor = floorOptions.firstOrNull { it.id == selectedFloorId }

    Box(modifier = modifier.width(width)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .shadow(
                    elevation = 6.dp,
                    shape = RoundedCornerShape(12.dp),
                    spotColor = Color(0x0F000000),
                    ambientColor = Color(0x0F000000)
                )
                .background(Color.White, RoundedCornerShape(12.dp))
                .clickable(enabled = enabled && floorOptions.isNotEmpty()) { expanded = true }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = selectedFloor?.name
                    ?: if (floorOptions.isEmpty()) "暂无地图数据" else "请选择楼层",
                color = Color(0xFF202937),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(
                text = "▼",
                color = Color(0xFF202937),
                fontSize = 10.sp,
            )
        }

        if (expanded && enabled && floorOptions.isNotEmpty()) {
            val density = LocalDensity.current
            val yOffsetPx = with(density) { (48.dp + 4.dp).roundToPx() }
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, yOffsetPx),
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true)
            ) {
                Box(
                    modifier = Modifier
                        .width(width)
                        .height(200.dp)
                        .shadow(
                            elevation = 6.dp,
                            shape = RoundedCornerShape(12.dp),
                            spotColor = Color(0x0F000000),
                            ambientColor = Color(0x0F000000)
                        )
                        .background(Color.White, RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        items(floorOptions, key = { it.id }) { floor ->
                            val isSelected = floor.id == selectedFloorId
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .background(
                                        if (isSelected) Color(0xFF00A0E9) else Color.Transparent
                                    )
                                    .clickable {
                                        onFloorSelected(floor.id)
                                        expanded = false
                                    }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = floor.name,
                                    color = if (isSelected) Color.White else Color(0xFF202937),
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun JoystickDialog(
    runSpeed: Float,
    maxSpeedMpsLimit: Float,
    mapBitmap: ImageBitmap?,
    mapImagePayload: MapImagePayload?,
    robotPose: DevicePosePayload?,
    showDirectionPad: Boolean,
    onPositionChanged: (JoystickPosition) -> Unit,
    onRunSpeedChange: (Float) -> Unit,
    onMaxSpeedMpsLimitChange: (Float) -> Unit,
    onCylinderControlStart: (String) -> Unit,
    onCylinderControlStop: (String) -> Unit,
    onFaultResetClick: () -> Unit,
    onDismissRequest: () -> Unit
) {
    val dialogShape = RoundedCornerShape(32.dp)
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = dialogShape,
            color = Color.White,
            modifier = Modifier
                .fillMaxWidth(776f / 960f)
                .fillMaxHeight(534f / 600f)
                .clip(dialogShape)
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                // 左侧：地图与机器人位置
                Box(
                    modifier = Modifier
                        .weight(407f)
                        .fillMaxHeight()
                        .background(Color.Black)
                ) {
                    ZoomableMapPanel(
                        mapBitmap = mapBitmap,
                        mapImagePayload = mapImagePayload,
                        robotPoses = listOfNotNull(robotPose),
                        shape = RoundedCornerShape(
                            topStart = 32.dp,
                            bottomStart = 32.dp
                        ),
                        showBorder = false,
                        modifier = Modifier.fillMaxSize()
                    )

                    Text(
                        text = "遥控设备",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.Black,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 36.dp, top = 20.dp)
                    )
                }

                // 右侧：速度与方向控制
                Box(
                    modifier = Modifier
                        .weight(369f)
                        .fillMaxHeight()
                        .background(Color.White)
                ) {
                    // 关闭按钮
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 26.dp, end = 26.dp)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFB8B8B8))
                            .clickable(onClick = onDismissRequest),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "×",
                            color = Color.White,
                            fontSize = 24.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                   //转向幅度上限尚未确定新的协议字段，暂时隐藏但保留 UI 代码。
                    Row(
                        modifier = Modifier
                            .offset(x = 32.dp, y = 70.dp)
                            .width(306.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "直线速度(MAX)",
                            fontSize = 16.sp,
                            color = Color(0xFF6D737D),
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = String.format(Locale.getDefault(), "%.1fm/s", runSpeed),
                            fontSize = 16.sp,
                            color = Color(0xFF00A0E9),
                            fontWeight = FontWeight.Medium
                        )
                    }

                    JoystickDialogSlider(
                        value = runSpeed,
                        onValueChange = onRunSpeedChange,
                        valueRange = 0f..0.6f,
                        modifier = Modifier.offset(x = 32.dp, y = 93.dp)
                    )

                    /*Row(
                        modifier = Modifier
                            .offset(x = 32.dp, y = 132.dp)
                            .width(306.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "转向角弧度",
                            fontSize = 16.sp,
                            color = Color(0xFF6D737D),
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = String.format(Locale.getDefault(), "%.1f", maxSpeedMpsLimit),
                            fontSize = 16.sp,
                            color = Color(0xFF00A0E9),
                            fontWeight = FontWeight.Medium
                        )
                    }

                    JoystickDialogSlider(
                        value = maxSpeedMpsLimit,
                        onValueChange = onMaxSpeedMpsLimitChange,
                        valueRange = 0f..0.8f,
                        modifier = Modifier.offset(x = 32.dp, y = 156.dp)
                    )*/

                    Row(
                        modifier = Modifier
                            .offset(x = 32.dp, y = 136.dp)
                            .width(306.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        CylinderHoldButton(
                            text = "油缸上升",
                            command = "up",
                            onControlStart = onCylinderControlStart,
                            onControlStop = onCylinderControlStop,
                        )
                        CylinderHoldButton(
                            text = "油缸下降",
                            command = "down",
                            onControlStart = onCylinderControlStart,
                            onControlStop = onCylinderControlStop,
                        )
                    }

                    JoystickControlButton(
                        text = "异常复位",
                        onClick = onFaultResetClick,
                        modifier = Modifier
                            .offset(x = 32.dp, y = 200.dp)
                            .width(306.dp),
                    )

                    if (showDirectionPad) {
                        VirtualDirectionPad(
                            size = 200.dp,
                            modifier = Modifier
                                .offset(x = 95.dp, y = 275.dp)
                                .size(200.dp),
                            onPositionChanged = onPositionChanged
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CylinderHoldButton(
    text: String,
    command: String,
    onControlStart: (String) -> Unit,
    onControlStop: (String) -> Unit,
) {
    var isPressed by remember { mutableStateOf(false) }
    JoystickControlButton(
        text = text,
        onClick = {},
        pressed = isPressed,
        modifier = Modifier
            .width(145.dp)
            .pointerInput(command, onControlStart, onControlStop) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onControlStart(command)
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                            onControlStop(command)
                        }
                    },
                )
            },
        enableClick = false,
    )
}

@Composable
private fun JoystickControlButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enableClick: Boolean = true,
    pressed: Boolean = false,
) {
    val backgroundColor = if (pressed) Color(0xFF00A0E9) else Color(0x1A00A0E9)
    val borderColor = if (pressed) Color(0xFF00A0E9) else Color(0xFFE6E6E6)
    val textColor = if (pressed) Color.White else Color.Black
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(backgroundColor)
            .border(1.dp, borderColor, RoundedCornerShape(1000.dp))
            .then(if (enableClick) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun JoystickDialogSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier
) {
    val progress = ((value - valueRange.start) /
        (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
    val trackHeight = 12.dp
    val thumbRadius = 12.dp
    val transparentSliderColors = SliderDefaults.colors(
        thumbColor = Color.Transparent,
        activeTrackColor = Color.Transparent,
        inactiveTrackColor = Color.Transparent,
        activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent
    )

    Box(
        modifier = modifier
            .size(width = 306.dp, height = 24.dp)
            .drawBehind {
                val trackHeightPx = trackHeight.toPx()
                val trackTop = (size.height - trackHeightPx) / 2f
                val trackRadius = trackHeightPx / 2f
                val thumbRadiusPx = thumbRadius.toPx()
                val thumbCenterX = thumbRadiusPx +
                    (size.width - thumbRadiusPx * 2f) * progress

                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(0f, trackTop),
                    size = androidx.compose.ui.geometry.Size(size.width, trackHeightPx),
                    cornerRadius = CornerRadius(trackRadius, trackRadius)
                )
                drawRoundRect(
                    color = Color(0xFFE6E6E6),
                    topLeft = Offset(0f, trackTop),
                    size = androidx.compose.ui.geometry.Size(size.width, trackHeightPx),
                    cornerRadius = CornerRadius(trackRadius, trackRadius),
                    style = Stroke(width = 1.dp.toPx())
                )
                drawRoundRect(
                    color = Color(0xFF00A0E9),
                    topLeft = Offset(0f, trackTop),
                    size = androidx.compose.ui.geometry.Size(thumbCenterX, trackHeightPx),
                    cornerRadius = CornerRadius(trackRadius, trackRadius)
                )
                drawCircle(
                    color = Color(0xFF00A0E9),
                    radius = thumbRadiusPx,
                    center = Offset(thumbCenterX, size.height / 2f)
                )
            }
    ) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.fillMaxSize(),
            colors = transparentSliderColors
        )
    }
}

@Composable
private fun MonitorConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    cancelText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x4D000000)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .size(width = 480.dp, height = 400.dp)
                    .clip(RoundedCornerShape(48.dp))
                    .background(Color.White)
                    .padding(horizontal = 40.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(RoundedCornerShape(100.dp))
                        .background(Color(0xFFFFF2D9)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = MapR.drawable.ic_warning),
                        contentDescription = "警告",
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color(0xFFFDBA74)),
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = title,
                    color = Color(0xFF202937),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = message,
                    textAlign = TextAlign.Center,
                    color = Color(0x809DA3AF),
                    fontSize = 20.sp
                )

                Spacer(modifier = Modifier.weight(1f))

                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    MonitorConfirmDialogActionButton(
                        text = cancelText,
                        background = Color(0xFFE5E7EB),
                        textColor = Color(0x80202937),
                        onClick = onCancel
                    )
                    MonitorConfirmDialogActionButton(
                        text = confirmText,
                        background = Color(0xFF00A0E9),
                        textColor = Color.White,
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}

@Composable
private fun MonitorConfirmDialogActionButton(
    text: String,
    background: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(width = 180.dp, height = 64.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
    }
}

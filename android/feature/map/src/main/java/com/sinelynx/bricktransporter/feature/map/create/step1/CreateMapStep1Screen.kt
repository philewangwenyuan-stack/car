package com.sinelynx.bricktransporter.feature.map.create.step1

import androidx.activity.compose.BackHandler

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.sinelynx.bricktransporter.feature.map.ui.RasterMapRobotFootprint
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import com.sinelynx.bricktransporter.feature.map.create.rememberMapBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.common.component.JoystickPosition
import com.sinelynx.bricktransporter.feature.common.component.VirtualDirectionPad
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardBottomBar
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardTopBar
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapGeo
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.MapCoordinateTransformer
import com.sinelynx.bricktransporter.feature.map.create.model.MapPixelPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1Dialog
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapStep1UiState
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.ui.MapDataLoadingPage
import com.sinelynx.bricktransporter.feature.map.ui.RadarRelocalizationPanel
import com.sinelynx.bricktransporter.feature.map.ui.RadarRelocalizationPoseMarker
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 步骤 1 无状态屏幕渲染组件 (Screen)。
 *
 * 核心逻辑：
 * - 渲染扫图顶栏（包含紧急制动按钮及当前进度）和向导底栏（取消/下一步）。
 * - 承载实时地图渲染面板，并在右上角叠置虚拟摇杆（Joystick）供用户控制底盘小车移动以拓展建图面积。
 * - 根据 `pendingDialog` 弹出“取消建图”和“确认紧急制动”的浮层对话框。
 */
@Composable
fun CreateMapStep1Screen(
    uiState: CreateMapStep1UiState,
    onCancelClick: () -> Unit,
    onConfirmCancel: () -> Unit,
    onDismissDialog: () -> Unit,
    onJoystickChanged: (JoystickPosition) -> Unit,
    onRadarCommandClick: (CreateMapRadarCommand) -> Unit,
    /**
     * 用户点击「设置重定位位置」按钮后请求下一次地图点击作为点位。
     * ViewModel 收到回调后会把 `isWaitingForRelocalizationPoint` 置为 true，让画布进入点选模式。
     */
    onBeginRelocalizationPointSelection: () -> Unit,
    /**
     * 新的重定位世界坐标（含 X/Y 调整或地图点选），由 ViewModel 校验后写入状态。
     */
    onRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
    /** 重定位航向角调整（滑块或输入框），单位度，范围 `-180f..180f`。 */
    onRelocalizationHeadingChanged: (Float) -> Unit,
    /** 用户主动放弃重定位编辑，恢复默认 Step1 视图。 */
    onCancelRelocalization: () -> Unit,
    /** 用户提交人工重定位请求，由 ViewModel 校验后下发到 MQTT。 */
    onSaveRelocalization: () -> Unit,
    onEmergencyStopClick: () -> Unit,
    onConfirmEmergencyStop: () -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestManualControl: () -> Unit = {},
) {
    BackHandler(onBack = onCancelClick)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFFD1DBE8), Color(0xFFEBEEF2))
                )
            )
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        // 顶部建图向导标题与进度栏
        CreateMapWizardTopBar(
            currentStep = 1,
            onEmergencyStopClick = onEmergencyStopClick,
            steps = listOf("扫描地图"),
            showStepNumbers = false,
        )
        Spacer(Modifier.height(16.dp))
        
        // 中部核心地图面板，承载实时栅格和摇杆
        if (uiState.isRelocalizationEditing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CreateMapCanvasPanel(
                    uiState = uiState,
                    onJoystickChanged = onJoystickChanged,
                    onRequestManualControl = onRequestManualControl,
                    onRadarCommandClick = onRadarCommandClick,
                    onRelocalizationPositionChanged = onRelocalizationPositionChanged,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                // 复用与监控页「地图管理」共享的重定位面板组件，把 UI 状态映射为面板入参，
                // 并把面板事件转回 ViewModel 回调；抽取后两处入口的行为完全一致。
                RadarRelocalizationPanel(
                    position = uiState.relocalizationPosition,
                    headingDeg = uiState.relocalizationHeadingDeg,
                    isWaitingForPoint = uiState.isWaitingForRelocalizationPoint,
                    isSubmitting = uiState.isRelocalizationSubmitting,
                    saveEnabled = uiState.canSaveRelocalization,
                    onBeginPointSelection = onBeginRelocalizationPointSelection,
                    onPositionChanged = onRelocalizationPositionChanged,
                    onHeadingChanged = onRelocalizationHeadingChanged,
                    onCancel = onCancelRelocalization,
                    onSave = onSaveRelocalization,
                    modifier = Modifier.width(336.dp).fillMaxHeight(),
                )
            }
        } else {
            CreateMapCanvasPanel(
                uiState = uiState,
                onJoystickChanged = onJoystickChanged,
                onRequestManualControl = onRequestManualControl,
                onRadarCommandClick = onRadarCommandClick,
                onRelocalizationPositionChanged = onRelocalizationPositionChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
        Spacer(Modifier.height(24.dp))
        
        // 底部导向操作栏
        CreateMapWizardBottomBar(
            onCancelClick = onCancelClick,
            onNextClick = onNextClick,
            nextText = if (uiState.isSaving) "保存中..." else "保存",
            nextEnabled = !uiState.isBusy && uiState.raster != null && uiState.mappingSessionId != null,
            isLoading = uiState.isSaving,
            cancelText = if (uiState.isCancelling) "正在退出建图…" else "取消建图",
            cancelEnabled = !uiState.isBusy,
            cancelLoading = uiState.isCancelling,
        )
    }

    // 根据挂起状态决定是否弹出确认覆盖层
    when (uiState.pendingDialog) {
        CreateMapStep1Dialog.ConfirmCancel -> ConfirmOverlayDialog(
            title = "取消建图",
            message = "取消后将丢弃当前所有暂存数据，确定取消建图？",
            confirmText = "确定",
            cancelText = "取消",
            onConfirm = onConfirmCancel,
            onCancel = onDismissDialog
        )
        CreateMapStep1Dialog.ConfirmRestart -> ConfirmOverlayDialog(
            title = "重新建图",
            message = "重新开始会丢弃尚未保存的扫描，确定继续？",
            confirmText = "重新开始",
            cancelText = "取消",
            onConfirm = { onRadarCommandClick(CreateMapRadarCommand.ENTER_MAPPING) },
            onCancel = onDismissDialog,
        )
        CreateMapStep1Dialog.ConfirmEmergencyStop -> ConfirmOverlayDialog(
            title = "确定执行紧急制动？",
            message = "机器人将立即停止工作，请确认操作。",
            confirmText = "确定",
            cancelText = "取消",
            onConfirm = onConfirmEmergencyStop,
            onCancel = onDismissDialog
        )
        null -> Unit
    }
}

/**
 * 实时地图画板面板组件。
 *
 * 承载了实时栅格图层、遥控底盘所需的虚拟方向舵盘，以及断连状态下的安全警示文本。
 */
@Composable
private fun CreateMapCanvasPanel(
    uiState: CreateMapStep1UiState,
    onJoystickChanged: (JoystickPosition) -> Unit,
    onRequestManualControl: () -> Unit,
    onRadarCommandClick: (CreateMapRadarCommand) -> Unit,
    onRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFFF6F8FB))
            .border(2.dp, Color.White, RoundedCornerShape(24.dp))
            .shadow(2.dp, RoundedCornerShape(24.dp))
    ) {
        // 底层：渲染栅格和机器人小三角图标的画布
        CreateMapRasterLayer(
            uiState = uiState,
            onRelocalizationPositionChanged = onRelocalizationPositionChanged,
        )

        androidx.compose.material3.Button(
            onClick = { onRadarCommandClick(CreateMapRadarCommand.ENTER_MAPPING) },
            enabled = uiState.isConnected && !uiState.isBusy,
            modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
        ) {
            Text(when {
                uiState.radarCommandInFlight != null -> "正在启动…"
                uiState.mappingActive -> "重新建图"
                else -> "开启建图"
            })
        }
        if (uiState.raster == null) {
            Text(
                text = when {
                    uiState.isCancelling -> "正在等待设备退出建图"
                    uiState.radarCommandInFlight != null -> "正在启动建图"
                    uiState.mappingSessionId != null -> "等待本次建图的第一帧"
                    else -> "点击右上角开启建图"
                },
                modifier = Modifier.align(Alignment.Center),
            )
        }
        
        if (uiState.isConnected && !uiState.isRelocalizationEditing) {
            val controlModifier = Modifier.align(Alignment.BottomEnd).padding(24.dp)
            when {
                uiState.isDeviceEmergencyStopped -> Text("急停已触发，遥控不可用", modifier = controlModifier)
                uiState.mappingActive && uiState.mappingSessionId == null ->
                    Text("设备正在为其他地图建图", modifier = controlModifier)
                !uiState.hasControlStatus && !uiState.isBusy ->
                    Text("正在等待设备状态，暂不可遥控", modifier = controlModifier)
                uiState.isAutomaticControl || uiState.isSwitchingToManual -> {
                    androidx.compose.material3.Button(
                        onClick = onRequestManualControl,
                        enabled = !uiState.isBusy,
                        modifier = controlModifier,
                    ) {
                        Text(if (uiState.isSwitchingToManual) "正在切换手动模式…" else "切换手动遥控")
                    }
                }
                uiState.isJoystickControlAllowed && !uiState.isBusy -> VirtualDirectionPad(
                    size = 200.dp,
                    onPositionChanged = onJoystickChanged,
                    modifier = controlModifier,
                    allowBoundaryLock = false,
                )
            }
        }

        if (uiState.raster != null && uiState.mappingSessionId != null && uiState.robotPose == null) {
            Text(
                text = "等待 Super-LIO 发布建图位姿",
                modifier = Modifier.align(Alignment.TopStart)
                    .padding(16.dp)
                    .background(Color(0xE6F6F8FB), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        
        // 顶层左下角：连接异常状态阻断气泡
        if (!uiState.isConnected) {
            Text(
                text = "设备未连接：地图与遥控数据暂不可用",
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(18.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xCC202937))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                color = Color.White,
                fontSize = 13.sp
            )
        }
    }
}

/**
 * 人工雷达重定位编辑面板。
 *
 * 布局说明：
 * 1. 顶部标题「重定位」与分隔线；
 * 2. 位置选择行（点击坐标按钮进入「画布点选」模式，UI 显示「请点击地图」）；
 * 3. X / Y 数值行（±0.1m 微调 + 数值输入）；
 * 4. 方向（°）滑块行，支持拖拽与点击定位，右侧同步显示取整后的角度数值；
 * 5. 底部「取消」与「保存」两个主操作按钮，按钮可用性由 ViewModel 通过
 *    [CreateMapStep1UiState.canSaveRelocalization] 控制。
 *
 * 该面板仅在 [CreateMapStep1UiState.isRelocalizationEditing] 为 true 时由 Route 渲染，
 * 其余情况保持隐藏，以避免和 Step1 主视图争夺焦点。
 */
@Composable
private fun RelocalizationPanel(
    uiState: CreateMapStep1UiState,
    onBeginPointSelection: () -> Unit,
    onPositionChanged: (MapWorldPoint) -> Unit,
    onHeadingChanged: (Float) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFEFEFF))
            .border(2.dp, Color.White, RoundedCornerShape(16.dp))
            .shadow(2.dp, RoundedCornerShape(16.dp))
            .padding(24.dp),
    ) {
        Text("重定位", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14000000)))
        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("位置", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .width(80.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFF3F4F6)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        uiState.isWaitingForRelocalizationPoint -> "请点击地图"
                        uiState.relocalizationPosition != null -> "已设置"
                        else -> "未设置"
                    },
                    color = if (uiState.relocalizationPosition != null) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
                    fontSize = 14.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF00A0E9))
                    .clickable(
                        enabled = !uiState.isRelocalizationSubmitting,
                        onClick = onBeginPointSelection,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_create_map_record_point),
                    contentDescription = "设置重定位位置",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        val position = uiState.relocalizationPosition
        RelocalizationCoordinateRow(
            label = "X",
            value = position?.x,
            onValueChange = { x -> position?.let { onPositionChanged(it.copy(x = x)) } },
        )
        Spacer(Modifier.height(8.dp))
        RelocalizationCoordinateRow(
            label = "Y",
            value = position?.y,
            onValueChange = { y -> position?.let { onPositionChanged(it.copy(y = y)) } },
        )
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("方向（°）", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(100.dp))
            RelocalizationDirectionSlider(
                value = uiState.relocalizationHeadingDeg,
                onValueChange = onHeadingChanged,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(16.dp))
            Box(
                modifier = Modifier
                    .size(width = 52.dp, height = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicTextField(
                    value = uiState.relocalizationHeadingDeg.roundToInt().toString(),
                    onValueChange = { value -> value.toFloatOrNull()?.let(onHeadingChanged) },
                    enabled = !uiState.isRelocalizationSubmitting,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color(0xFF202937),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("注：请在地图有效范围内选择点位", color = Color(0xFF9DA3AF), fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            RelocalizationActionButton(
                text = "取消",
                enabled = !uiState.isRelocalizationSubmitting,
                primary = false,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            )
            RelocalizationActionButton(
                text = if (uiState.isRelocalizationSubmitting) "保存中..." else "保 存",
                enabled = uiState.canSaveRelocalization,
                primary = true,
                onClick = onSave,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 重定位坐标单行编辑器（X 或 Y）。
 *
 * 由三部分组成：左侧标签、±0.1m 微调按钮、只接受浮点数的输入框。
 *
 * 交互细节：
 * - 当外层尚未设置 [value]（即没有重定位位置）时，输入框和±按钮整体置灰；
 * - 输入框仅在失去焦点时回写状态，避免每次按键都触发 ViewModel 校验；
 * - 使用 [remember(value)] 在外部值变化时同步内部文本，避免与外层状态脱节。
 */
@Composable
private fun RelocalizationCoordinateRow(
    label: String,
    value: Float?,
    onValueChange: (Float) -> Unit,
) {
    val enabled = value != null
    val formattedValue = value?.let { String.format(Locale.US, "%.2f", it) }.orEmpty()
    var inputText by remember(value) { mutableStateOf(formattedValue) }
    val focusManager = LocalFocusManager.current

    fun commitInput() {
        inputText.toFloatOrNull()?.takeIf(Float::isFinite)?.let(onValueChange)
        inputText = formattedValue
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = Color(0xFF6D737D), fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RelocalizationAdjustButton("-", enabled) { value?.let { onValueChange(it - POSITION_STEP_M) } }
            Box(
                modifier = Modifier
                    .size(width = 84.dp, height = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    enabled = enabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    textStyle = TextStyle(
                        color = if (enabled) Color(0xFF202937) else Color(0xFF9DA3AF),
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                    ),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) commitInput() },
                )
            }
            RelocalizationAdjustButton("+", enabled) { value?.let { onValueChange(it + POSITION_STEP_M) } }
        }
    }
}

/**
 * 通用 ± 微调按钮控件，用于 [RelocalizationCoordinateRow] 中以固定步长（[POSITION_STEP_M]）
 * 调整坐标值。不可用时按钮背景变灰并禁用点击。
 */
@Composable
private fun RelocalizationAdjustButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) Color.White else Color(0xFFF3F4F6))
            .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (enabled) Color(0xFF202937) else Color(0xFF9DA3AF), fontSize = 20.sp)
    }
}

/**
 * 重定位方向滑块。
 *
 * 将滑轨像素位置 (x, width) 线性映射到 `-180°..180°` 角度范围：
 * - 滑轨最左侧对应 `-180°`；
 * - 滑轨正中央对应 `0°`（指向地图 +X 方向）；
 * - 滑轨最右侧对应 `180°`。
 *
 * 同时支持点击定位（[detectTapGestures]）和拖拽（[detectDragGestures]），两者都通过
 * [updateFromPosition] 完成坐标到角度的换算，并将结果 `coerceIn` 到合法范围，避免
 * 由于浮点误差出现 `181°` 这种越界值。
 */
@Composable
private fun RelocalizationDirectionSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val updateFromPosition: (Float, Float) -> Unit = { x, width ->
        if (width > 0f) currentOnValueChange((x / width * 360f - 180f).coerceIn(-180f, 180f))
    }
    Canvas(
        modifier = modifier
            .height(36.dp)
            .pointerInput(Unit) {
                detectTapGestures { updateFromPosition(it.x, size.width.toFloat()) }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { updateFromPosition(it.x, size.width.toFloat()) },
                    onDrag = { change, _ ->
                        change.consume()
                        updateFromPosition(change.position.x, size.width.toFloat())
                    },
                )
            },
    ) {
        val trackStart = 4.dp.toPx()
        val trackEnd = size.width - 4.dp.toPx()
        val trackY = size.height / 2f
        val thumbCenterX = trackStart +
            ((value.coerceIn(-180f, 180f) + 180f) / 360f) * (trackEnd - trackStart)
        drawLine(
            Color(0xFFD7D9DC),
            Offset(trackStart, trackY),
            Offset(trackEnd, trackY),
            strokeWidth = 4.dp.toPx(),
        )
        drawRoundRect(
            color = Color(0xFF202937),
            topLeft = Offset(thumbCenterX - 11.dp.toPx(), trackY - 7.dp.toPx()),
            size = Size(22.dp.toPx(), 14.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx()),
        )
    }
}

/**
 * 重定位面板底部主操作按钮（取消 / 保存）。
 *
 * 通过 [primary] 控制样式：
 * - `true`：填充品牌色（亮蓝），不可用时自动降低透明度，避免视觉上「假可点」；
 * - `false`：白底描边样式，用于次要操作（取消）。
 */
@Composable
private fun RelocalizationActionButton(
    text: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background = when {
        primary && enabled -> Color(0xFF00A0E9)
        primary -> Color(0x4D00A0E9)
        else -> Color.White
    }
    Box(
        modifier = modifier
            .height(52.dp)
            .shadow(4.dp, RoundedCornerShape(1000.dp))
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .then(if (!primary) Modifier.border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(1000.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) Color.White else Color(0xFF1F1F1F),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 在画布上绘制人工重定位位姿标记（蓝色圆点 + 黑色方向线 + 末端实心圆）。
 *
 * - 圆心用蓝色实心 + 白色内点，强调当前位置；
 * - 方向线从圆心指向 `(cos(rad), -sin(rad))` 计算得到的「上方」端点，
 *   屏幕 Y 轴向下为正，因此用 `-sin` 反转；
 * - 末端小黑点用于在低对比度地图上让用户更易识别朝向。
 */
@Composable
private fun RelocalizationPoseMarker(center: Offset, headingDeg: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val radians = Math.toRadians(headingDeg.toDouble())
        val direction = Offset(
            x = center.x + cos(radians).toFloat() * 22f,
            y = center.y - sin(radians).toFloat() * 22f,
        )
        drawCircle(Color(0xFF00A0E9), radius = 5f, center = center)
        drawCircle(Color.White, radius = 2f, center = center)
        drawLine(Color(0xFF202937), center, direction, strokeWidth = 2f)
        drawCircle(Color(0xFF202937), radius = 3f, center = direction)
    }
}

/**
 * 实时地图栅格图层。
 *
 * 读取实时图片字节，将其解码为 ImageBitmap 并进行居中适配渲染。
 * 随后，在其上层利用 Canvas 顺次算出机器人（底盘）的世界米制坐标映射到屏幕上的 Offset。
 * 最后根据偏航角 (headingDeg) 偏转并绘制机器人代表的小三角形及中心原点。
 */
@Composable
private fun CreateMapRasterLayer(
    uiState: CreateMapStep1UiState,
    onRelocalizationPositionChanged: (MapWorldPoint) -> Unit,
) {
    val frame = rememberRasterFrame(uiState.raster, uiState.mappingSessionId)
    
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val currentOnPositionChanged by rememberUpdatedState(onRelocalizationPositionChanged)
    val raster = frame?.raster
    val image = frame?.image
    // 仅当进入重定位编辑态且处于「等待地图点选」中间态时，挂载点击捕获 modifier，
    // 把点击像素坐标反算成世界坐标后回写到 ViewModel。其他状态下画布保持只读，避免误触。
    val pointSelectionModifier = if (
        uiState.isRelocalizationEditing &&
        uiState.isWaitingForRelocalizationPoint &&
        raster != null &&
        image != null
    ) {
        Modifier.pointerInput(raster, image, canvasSize) {
            detectTapGestures { position ->
                // 防御：画布尚未完成首次布局时点击坐标无意义，直接忽略。
                if (canvasSize.width <= 0 || canvasSize.height <= 0) return@detectTapGestures
                // 把屏幕点击坐标先换算回「图片内像素」，再由 MapCoordinateTransformer
                // 反推为世界坐标（米）。这里复用 fitTransform 的反向换算逻辑以保证一致性。
                val transform = fitTransform(
                    Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                    image.width,
                    image.height,
                )
                val imagePoint = (position - transform.offset) / transform.scale
                if (imagePoint.x !in 0f..image.width.toFloat() ||
                    imagePoint.y !in 0f..image.height.toFloat()
                ) {
                    // 点击落在图片之外（黑边/留白区域）时直接吞掉，不上报。
                    return@detectTapGestures
                }
                val world = runCatching {
                    MapCoordinateTransformer(raster).imageToWorld(
                        MapPixelPoint(imagePoint.x, imagePoint.y),
                        image.width,
                        image.height,
                    )
                }.getOrNull() ?: return@detectTapGestures
                currentOnPositionChanged(world)
            }
        }
    } else {
        Modifier
    }
    
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFDEE5EE))
            .then(pointSelectionModifier)
            .onSizeChanged { canvasSize = it }
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = "实时扫描地图",
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // 没有生成地图时，显示加载中波纹页
            MapDataLoadingPage()
        }

        if (image != null && raster != null) {
            RasterMapRobotFootprint(uiState.robotPose, raster, image.width to image.height)
        }

        if (image != null && raster != null && canvasSize.width > 0 && canvasSize.height > 0) {
            // 在重定位编辑态下，把用户已选定的位姿在世界坐标系上绘制成蓝色圆点+朝向线，
// 方便随时校对选点是否落在合适的位置。
            if (uiState.isRelocalizationEditing) {
                uiState.relocalizationPosition?.let { point ->
                    val transform = fitTransform(
                        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                        image.width,
                        image.height,
                    )
                    worldToScreen(point, raster, image.width, image.height, transform)?.let { center ->
                        RadarRelocalizationPoseMarker(
                            center = center,
                            headingDeg = uiState.relocalizationHeadingDeg,
                        )
                    }
                }
            }
        }
    }
}

private data class RasterFrame(val raster: CreateMapRaster, val image: ImageBitmap)

@Composable
private fun rememberRasterFrame(raster: CreateMapRaster?, sessionId: String?): RasterFrame? {
    if (raster == null) return null
    val image = rememberMapBitmap(raster.bytes)
    val decoded = image?.let { RasterFrame(raster, it) }
    if (sessionId == null) return decoded

    // Keep the last decoded image and its coordinates together during the next decode.
    var displayed by remember(sessionId) { mutableStateOf<RasterFrame?>(null) }
    if (decoded != null && displayed != decoded) {
        SideEffect { displayed = decoded }
    }
    return decoded ?: displayed
}

/**
 * 屏幕对齐矩阵缩放比和偏置量。
 */
private data class MapFitTransform(val scale: Float, val offset: Offset)

/**
 * 几何计算：计算如何使原始尺寸为 [bitmapWidth] * [bitmapHeight] 的图像，
 * 在保持原始长宽比例的原则下，自适应居中贴合放入尺寸为 [canvasSize] 的视口中。
 */
private fun fitTransform(canvasSize: Size, bitmapWidth: Int, bitmapHeight: Int): MapFitTransform {
    if (bitmapWidth <= 0 || bitmapHeight <= 0) return MapFitTransform(1f, Offset.Zero)
    // 选取宽/高缩放比例的较小值，以实现 Fit（包含）的排版效果
    val scale = min(canvasSize.width / bitmapWidth, canvasSize.height / bitmapHeight)
    return MapFitTransform(
        scale = scale,
        // 计算两侧或上下的空白偏置，达到居中效果
        offset = Offset(
            (canvasSize.width - bitmapWidth * scale) / 2f,
            (canvasSize.height - bitmapHeight * scale) / 2f
        )
    )
}

/**
 * 核心坐标换算逻辑：
 * 将物理世界二维米制坐标点 [world] 转换成当前 Compose Canvas 绘制区域上的实际像素 Offset。
 *
 * 【算法转换流程】：
 * 1. 利用地理信息中的地图偏转航向角 [CreateMapGeo.headingDeg]，将物理坐标差值投影旋转到地图局部网格局部坐标系。
 * 2. 局部坐标除以分辨率 [CreateMapGeo.resolution]，得到该点相对于地图左上角/左下角的栅格像素行/列数。
 * 3. 按照图片在当前的显示适配转换（缩放 [MapFitTransform.scale] 与居中偏移 [MapFitTransform.offset]）换算出 Canvas 下对应的绝对 Offset。
 */
private fun worldToScreen(
    world: MapWorldPoint,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    transform: MapFitTransform
): Offset? {
    val geo = raster.geo
    // 防御校验，确保分辨率与尺寸正确
    if (geo.resolution <= 0f || geo.mapWidth <= 0 || geo.mapHeight <= 0) return null
    
    val radians = Math.toRadians(geo.headingDeg.toDouble())
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    
    // 计算相对于原点的差值（米）
    val dx = world.x - geo.originX.toFloat()
    val dy = world.y - geo.originY.toFloat()
    
    // 平面逆时针旋转矩阵变换
    val localX = cosine * dx + sine * dy
    val localY = -sine * dx + cosine * dy
    
    // 米制距离转换为相对栅格地图的像素列行号
    val mapX = localX / geo.resolution
    // 地图栅格网格 Y 轴朝向和底盘坐标的朝向是反向的，做倒置换算
    val mapY = geo.mapHeight - localY / geo.resolution
    
    // 滤除越界点（不在栅格地图有效范围内的物理位置）
    if (mapX !in 0f..geo.mapWidth.toFloat() || mapY !in 0f..geo.mapHeight.toFloat()) return null
    
    // 按当前 Bitmap 原始高宽映射到缩放比例
    val bitmapX = mapX * bitmapWidth / geo.mapWidth.toFloat()
    val bitmapY = mapY * bitmapHeight / geo.mapHeight.toFloat()
    
    // 叠加居中偏置量与缩放比例
    return transform.offset + Offset(bitmapX * transform.scale, bitmapY * transform.scale)
}

private const val POSITION_STEP_M = 0.1f

@Preview(name = "Step1 默认态", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun CreateMapStep1ScreenPreview() {
    CreateMapStep1Screen(
        uiState = previewStep1UiState(),
        onCancelClick = {},
        onConfirmCancel = {},
        onDismissDialog = {},
        onJoystickChanged = {},
        onRadarCommandClick = {},
        onBeginRelocalizationPointSelection = {},
        onRelocalizationPositionChanged = {},
        onRelocalizationHeadingChanged = {},
        onCancelRelocalization = {},
        onSaveRelocalization = {},
        onEmergencyStopClick = {},
        onConfirmEmergencyStop = {},
        onNextClick = {},
    )
}

@Preview(name = "Step1 重定位编辑态", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun CreateMapStep1RelocalizationPreview() {
    CreateMapStep1Screen(
        uiState = previewStep1UiState().copy(
            isRelocalizationEditing = true,
            relocalizationPosition = MapWorldPoint(x = 2.4f, y = 3.2f),
            relocalizationHeadingDeg = 90f,
        ),
        onCancelClick = {},
        onConfirmCancel = {},
        onDismissDialog = {},
        onJoystickChanged = {},
        onRadarCommandClick = {},
        onBeginRelocalizationPointSelection = {},
        onRelocalizationPositionChanged = {},
        onRelocalizationHeadingChanged = {},
        onCancelRelocalization = {},
        onSaveRelocalization = {},
        onEmergencyStopClick = {},
        onConfirmEmergencyStop = {},
        onNextClick = {},
    )
}

private fun previewStep1UiState() = CreateMapStep1UiState(
    raster = CreateMapRaster(
        bytes = byteArrayOf(),
        width = 800,
        height = 600,
        geo = CreateMapGeo(
            mapWidth = 800,
            mapHeight = 600,
            resolution = 0.05f,
            originX = 0.0,
            originY = 0.0,
            headingDeg = 0f,
        ),
    ),
    isConnected = true,
)

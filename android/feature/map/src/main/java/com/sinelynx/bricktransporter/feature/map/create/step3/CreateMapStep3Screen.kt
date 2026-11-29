package com.sinelynx.bricktransporter.feature.map.create.step3

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.ui.RobotPoseIcon
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardBottomBar
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardTopBar
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.MapCoordinateTransformer
import com.sinelynx.bricktransporter.feature.map.create.model.MapPixelPoint
import com.sinelynx.bricktransporter.feature.map.create.model.buildRoadCoveragePolygon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 步骤 3 无状态区域与点位设置主屏幕 (Screen)。
 *
 * 核心逻辑：
 * 1. 控制右侧控制面板 [RegionSettingsPanel]：依据当前选中的设置类型（路网/禁区/定标任务点）展示三套完全不同的子交互面板，
 *    提供绘制形状选择、单向道方向反转、点位类型选择与删除等控制能力。
 * 2. 承载左侧核心交互画布 [CreateMapRegionCanvas]：绘制底图、机器人当前位置、已固化的控制区、当前正在编辑的路网多边形线段、
 *    当前被选中/可拉伸旋转的控制区轮廓，以及定标的任务点（装货点/卸货点/电梯点/泊车点）文字标识。
 * 3. 展现挂起的确认提示弹窗（如删除定标点的风险警告）。
 */
@Composable
fun CreateMapStep3Screen(
    uiState: CreateMapStep3UiState,
    onOpenEditor: (CreateMapStep3SettingType) -> Unit,
    onCloseEditor: () -> Unit,
    onShapeSelected: (CreateMapRegionShape) -> Unit,
    onCanvasTap: (MapWorldPoint) -> Unit,
    onOpenRoadPathEditor: () -> Unit,
    onCloseRoadPathEditor: () -> Unit,
    onRoadWidthChanged: (String) -> Unit,
    onRoadWidthEditStarted: () -> Unit,
    onRoadWidthEditFinished: () -> Unit,
    onResetRoadPath: () -> Unit,
    onSaveRoadPath: () -> Unit,
    onMoveRoadAnchor: (Int, MapWorldPoint) -> Unit,
    onBeginRoadAnchorMove: () -> Unit,
    onEndRoadAnchorMove: () -> Unit,
    onSaveRoadNetwork: () -> Unit,
    onMoveActive: (MapWorldPoint) -> Unit,
    onResizeActive: (Float, Float) -> Unit,
    onRotateActive: (Float) -> Unit,
    onReverseOneWay: () -> Unit,
    onDiscardActive: () -> Unit,
    onConfirmActive: () -> Unit,
    onStartAddingPoint: (CreateMapPointType) -> Unit,
    onBeginPointSelection: () -> Unit,
    onPointPositionChanged: (MapWorldPoint) -> Unit,
    onPointHeadingChanged: (Float) -> Unit,
    onElevatorSelected: (String) -> Unit,
    onElevatorPointSelected: (String) -> Unit,
    onRetryElevators: () -> Unit,
    onSavePoint: () -> Unit,
    onDeletePointClick: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onCancelClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    onEmergencyStopClick: () -> Unit,
    onConfirmCancel: () -> Unit,
    onConfirmEmergencyStop: () -> Unit,
    onConfirmDeletePoint: (String) -> Unit,
    onDismissDialog: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        val pageScale = min(maxWidth.value / DESIGN_WIDTH_DP, maxHeight.value / DESIGN_HEIGHT_DP)
        Box(
            modifier = Modifier
                .size(DESIGN_WIDTH_DP.dp, DESIGN_HEIGHT_DP.dp)
                .graphicsLayer(scaleX = pageScale, scaleY = pageScale)
                .clip(RoundedCornerShape(32.dp))
                .background(Color(0xFFE6E6E6))
        ) {
            // 顶部向导状态条
            CreateMapWizardTopBar(
                currentStep = 2,
                onEmergencyStopClick = onEmergencyStopClick,
                modifier = Modifier.offset(24.dp, 12.dp).size(912.dp, 42.dp)
            )

            val draft = uiState.draft
            if (draft != null) {
                // 左侧核心路网与控制区交互画布
                CreateMapRegionCanvas(
                    draft = draft,
                    robotPose = uiState.robotPose,
                    regions = uiState.regions,
                    activeRegion = uiState.activeRegion,
                    selectedSetting = uiState.selectedSetting,
                    pendingPointPosition = uiState.pendingPointPosition,
                    pendingPointType = uiState.selectedPointType,
                    pendingPointHeadingDeg = uiState.pointHeadingDeg,
                    showPointLegend = uiState.selectedSetting == CreateMapStep3SettingType.POINT &&
                        !uiState.isAddingPoint,
                    roadEditorStage = uiState.roadEditorStage,
                    editingRoadCenterLine = uiState.editingRoadCenterLine,
                    editingRoadWidthM = uiState.editingRoadWidthM,
                    editingRoadPoints = uiState.editingRoadPoints,
                    onCanvasTap = onCanvasTap,
                    onMoveRoadAnchor = onMoveRoadAnchor,
                    onBeginRoadAnchorMove = onBeginRoadAnchorMove,
                    onEndRoadAnchorMove = onEndRoadAnchorMove,
                    onMoveActive = onMoveActive,
                    onResizeActive = onResizeActive,
                    onRotateActive = onRotateActive,
                    onDiscardActive = onDiscardActive,
                    onConfirmActive = onConfirmActive,
                    modifier = Modifier.offset(24.dp, 70.dp).size(560.dp, 426.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .offset(24.dp, 70.dp)
                        .size(560.dp, 426.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFFF6F8FB)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(uiState.loadError ?: "地图数据加载失败", color = Color(0xFF6D737D), fontSize = 16.sp)
                }
            }

            // 右侧三套设置子面板聚合区
            RegionSettingsPanel(
                uiState = uiState,
                onOpenEditor = onOpenEditor,
                onCloseEditor = onCloseEditor,
                onShapeSelected = onShapeSelected,
                onReverseOneWay = onReverseOneWay,
                onOpenRoadPathEditor = onOpenRoadPathEditor,
                onCloseRoadPathEditor = onCloseRoadPathEditor,
                onRoadWidthChanged = onRoadWidthChanged,
                onRoadWidthEditStarted = onRoadWidthEditStarted,
                onRoadWidthEditFinished = onRoadWidthEditFinished,
                onResetRoadPath = onResetRoadPath,
                onSaveRoadPath = onSaveRoadPath,
                onSaveRoadNetwork = onSaveRoadNetwork,
                onStartAddingPoint = onStartAddingPoint,
                onBeginPointSelection = onBeginPointSelection,
                onPointPositionChanged = onPointPositionChanged,
                onPointHeadingChanged = onPointHeadingChanged,
                onElevatorSelected = onElevatorSelected,
                onElevatorPointSelected = onElevatorPointSelected,
                onRetryElevators = onRetryElevators,
                onSavePoint = onSavePoint,
                onDeletePointClick = onDeletePointClick,
                modifier = Modifier.offset(604.dp, 70.dp).size(336.dp, 426.dp)
            )

            // 当展开了某一个具体设置子模块时，左侧画布上方显示浮动 Undo/Redo 工具坞
            if (uiState.selectedSetting != null) {
                UndoRedoDock(
                    canUndo = uiState.canUndo,
                    canRedo = uiState.canRedo,
                    onUndo = onUndo,
                    onRedo = onRedo,
                    modifier = Modifier.offset(528.dp, 395.dp)
                )
            }

            // 底部向导导向按钮。只有保存了合法的路网边界且退出了编辑状态，下一步才可用
            CreateMapWizardBottomBar(
                onCancelClick = onCancelClick,
                onPreviousClick = onPreviousClick,
                onNextClick = onNextClick,
                nextText = if (uiState.isSubmittingRegions) "处理中" else "下一步",
                nextEnabled = uiState.isReady && uiState.hasSavedRoadNetwork && uiState.hasAllRequiredPoints &&
                    uiState.selectedSetting == null && uiState.activeRegion == null && !uiState.isSubmittingRegions,
                modifier = Modifier.offset(24.dp, 520.dp).size(912.dp, 56.dp)
            )
        }
    }

    when (uiState.pendingDialog) {
        CreateMapStep3Dialog.ConfirmCancel -> ConfirmOverlayDialog(
            title = "取消编辑？",
            message = "取消后将放弃未保存的编辑并返回云端地图管理。",
            confirmText = "确认取消",
            cancelText = "继续设置",
            onConfirm = onConfirmCancel,
            onCancel = onDismissDialog
        )
        CreateMapStep3Dialog.ConfirmEmergencyStop -> ConfirmOverlayDialog(
            title = "紧急制动",
            message = "车辆将立即停止运行，请确认周围环境安全。",
            confirmText = "确认制动",
            cancelText = "取消",
            onConfirm = onConfirmEmergencyStop,
            onCancel = onDismissDialog
        )
        is CreateMapStep3Dialog.ConfirmDeletePoint -> {
            val dialog = uiState.pendingDialog
            ConfirmOverlayDialog(
                title = "删除点位",
                message = "删除点位后不可恢复，请谨慎操作",
                confirmText = "确定 ",
                cancelText = "取消",
                onConfirm = { onConfirmDeletePoint(dialog.pointId) },
                onCancel = onDismissDialog
            )
        }
        null -> Unit
    }
}

@Composable
private fun RegionSettingsPanel(
    uiState: CreateMapStep3UiState,
    onOpenEditor: (CreateMapStep3SettingType) -> Unit,
    onCloseEditor: () -> Unit,
    onShapeSelected: (CreateMapRegionShape) -> Unit,
    onReverseOneWay: () -> Unit,
    onOpenRoadPathEditor: () -> Unit,
    onCloseRoadPathEditor: () -> Unit,
    onRoadWidthChanged: (String) -> Unit,
    onRoadWidthEditStarted: () -> Unit,
    onRoadWidthEditFinished: () -> Unit,
    onResetRoadPath: () -> Unit,
    onSaveRoadPath: () -> Unit,
    onSaveRoadNetwork: () -> Unit,
    onStartAddingPoint: (CreateMapPointType) -> Unit,
    onBeginPointSelection: () -> Unit,
    onPointPositionChanged: (MapWorldPoint) -> Unit,
    onPointHeadingChanged: (Float) -> Unit,
    onElevatorSelected: (String) -> Unit,
    onElevatorPointSelected: (String) -> Unit,
    onRetryElevators: () -> Unit,
    onSavePoint: () -> Unit,
    onDeletePointClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFEFEFF))
            .border(2.dp, Color.White, RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 14.dp)
    ) {
        val selectedSetting = uiState.selectedSetting
        val selectedType = uiState.selectedRegionType
        if (selectedSetting == null) {
            Text("区域设置", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            PanelDivider()
            Spacer(Modifier.height(15.dp))
            listOf(
                CreateMapStep3SettingType.ROAD_NETWORK,
                // CreateMapStep3SettingType.FORBIDDEN, // 甲方当前不需要禁区设置，保留代码便于后续恢复。
                CreateMapStep3SettingType.POINT,
            ).forEach { setting ->
                SettingTypeRow(
                    setting = setting,
                    status = when (setting) {
                        CreateMapStep3SettingType.ROAD_NETWORK -> if (uiState.hasSavedRoadNetwork) "已设置" else "未设置"
                        CreateMapStep3SettingType.FORBIDDEN -> uiState.regionCount(CreateMapRegionType.FORBIDDEN)
                            .takeIf { it > 0 }?.let { "已设置 $it 个" } ?: "未设置"
                        CreateMapStep3SettingType.POINT -> uiState.draft?.recordedPoints?.size
                            ?.takeIf { it > 0 }?.let { "已设置 $it 个" } ?: "未设置"
                    },
                    enabled = true,
                    onClick = { onOpenEditor(setting) }
                )
                Spacer(Modifier.height(8.dp))
            }
        } else if (selectedSetting == CreateMapStep3SettingType.ROAD_NETWORK) {
            if (uiState.roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS) {
                RoadPathSettingsPanel(
                    uiState = uiState,
                    onBack = onCloseRoadPathEditor,
                    onWidthChanged = onRoadWidthChanged,
                    onWidthEditStarted = onRoadWidthEditStarted,
                    onWidthEditFinished = onRoadWidthEditFinished,
                    onReset = onResetRoadPath,
                    onSave = onSaveRoadPath,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "‹",
                        color = Color(0xFF202937),
                        fontSize = 32.sp,
                        modifier = Modifier.clickable(onClick = onCloseEditor),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("路网", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                PanelDivider()
                Spacer(Modifier.height(22.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("路径点", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF00A0E9))
                            .clickable(onClick = onOpenRoadPathEditor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("›", color = Color.White, fontSize = 28.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                val canSaveBoundary = isValidRoadPolygon(uiState.editingRoadPoints)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(1000.dp))
                        .background(if (canSaveBoundary) Color(0xFF00A0E9) else Color(0x4D00A0E9))
                        .clickable(enabled = canSaveBoundary, onClick = onSaveRoadNetwork),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("保 存", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (selectedSetting == CreateMapStep3SettingType.POINT) {
            PointSettingsPanel(
                uiState = uiState,
                onCloseEditor = onCloseEditor,
                onStartAddingPoint = onStartAddingPoint,
                onBeginPointSelection = onBeginPointSelection,
                onPointPositionChanged = onPointPositionChanged,
                onPointHeadingChanged = onPointHeadingChanged,
                onElevatorSelected = onElevatorSelected,
                onElevatorPointSelected = onElevatorPointSelected,
                onRetryElevators = onRetryElevators,
                onSavePoint = onSavePoint,
                onDeletePointClick = onDeletePointClick
            )
        } else if (selectedType != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", color = Color(0xFF202937), fontSize = 32.sp, modifier = Modifier.clickable(onClick = onCloseEditor))
                Spacer(Modifier.width(8.dp))
                Text(selectedType.label, color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            PanelDivider()
            Spacer(Modifier.height(7.dp))
            Text("绘制方式", color = Color(0xFF9DA3AF), fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            if (selectedType == CreateMapRegionType.ONE_WAY) {
                ShapeCard(
                    label = "单向通道",
                    shape = CreateMapRegionShape.RECTANGLE,
                    selected = true,
                    enabled = uiState.activeRegion == null,
                    onClick = {}
                )
                Spacer(Modifier.height(14.dp))
                Text("点击地图放置通道，箭头表示允许行驶方向。", color = Color(0xFF9DA3AF), fontSize = 12.sp)
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (uiState.activeRegion != null) Color(0xFF00A0E9) else Color(0xFFE5EAF1))
                        .clickable(enabled = uiState.activeRegion != null, onClick = onReverseOneWay),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⇄ 反转行驶方向", color = if (uiState.activeRegion != null) Color.White else Color(0xFF9DA3AF), fontSize = 14.sp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ShapeCard(
                        label = "虚拟墙",
                        shape = CreateMapRegionShape.RECTANGLE,
                        selected = uiState.selectedShape == CreateMapRegionShape.RECTANGLE,
                        enabled = uiState.activeRegion == null,
                        onClick = { onShapeSelected(CreateMapRegionShape.RECTANGLE) }
                    )
                    ShapeCard(
                        label = "圆形${selectedType.label}",
                        shape = CreateMapRegionShape.CIRCLE,
                        selected = uiState.selectedShape == CreateMapRegionShape.CIRCLE,
                        enabled = uiState.activeRegion == null,
                        onClick = { onShapeSelected(CreateMapRegionShape.CIRCLE) }
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text("点击地图空白处放置；点击同类已设置区域可再次编辑。", color = Color(0xFF9DA3AF), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ColumnScope.RoadPathSettingsPanel(
    uiState: CreateMapStep3UiState,
    onBack: () -> Unit,
    onWidthChanged: (String) -> Unit,
    onWidthEditStarted: () -> Unit,
    onWidthEditFinished: () -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "‹",
            color = Color(0xFF202937),
            fontSize = 32.sp,
            modifier = Modifier.clickable(onClick = onBack),
        )
        Spacer(Modifier.width(8.dp))
        Text("设置路径点", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(10.dp))
    PanelDivider()
    Spacer(Modifier.height(15.dp))

    if (uiState.editingRoadCenterLine.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("路网宽度", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .width(136.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = uiState.editingRoadWidthText,
                    onValueChange = onWidthChanged,
                    singleLine = true,
                    textStyle = TextStyle(color = Color(0xFF404040), fontSize = 14.sp),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focus ->
                            if (focus.isFocused) onWidthEditStarted() else onWidthEditFinished()
                        },
                )
                Text("m", color = Color(0xFF6D737D), fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
    Text("注：点击地图选择路网路径", color = Color(0xFF9DA3AF), fontSize = 14.sp)
    Spacer(Modifier.weight(1f))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .clip(RoundedCornerShape(1000.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(1000.dp))
                .clickable(onClick = onReset),
            contentAlignment = Alignment.Center,
        ) {
            Text("重 置", color = Color(0xFF1F1F1F), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .clip(RoundedCornerShape(1000.dp))
                .background(if (uiState.canSaveRoadPath) Color(0xFF00A0E9) else Color(0x4D00A0E9))
                .clickable(enabled = uiState.canSaveRoadPath, onClick = onSave),
            contentAlignment = Alignment.Center,
        ) {
            Text("保 存", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SettingTypeRow(
    setting: CreateMapStep3SettingType,
    status: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(setting.label, color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(width = 92.dp, height = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFFF3F4F6)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                status,
                color = if (status == "未设置" || status == "待开放") Color(0xFF9DA3AF) else Color(0xFF00A0E9),
                fontSize = 13.sp
            )
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (enabled) Color(0xFF00A0E9) else Color(0xFFE5EAF1))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text("›", color = Color.White, fontSize = 28.sp)
        }
    }
}

@Composable
private fun ColumnScope.PointSettingsPanel(
    uiState: CreateMapStep3UiState,
    onCloseEditor: () -> Unit,
    onStartAddingPoint: (CreateMapPointType) -> Unit,
    onBeginPointSelection: () -> Unit,
    onPointPositionChanged: (MapWorldPoint) -> Unit,
    onPointHeadingChanged: (Float) -> Unit,
    onElevatorSelected: (String) -> Unit,
    onElevatorPointSelected: (String) -> Unit,
    onRetryElevators: () -> Unit,
    onSavePoint: () -> Unit,
    onDeletePointClick: (String) -> Unit
) {
    val pointType = uiState.selectedPointType
    if (pointType != null) {
         AddPointPanel(
            uiState = uiState,
            pointType = pointType,
            onBack = onCloseEditor,
            onBeginPointSelection = onBeginPointSelection,
            onPointPositionChanged = onPointPositionChanged,
            onPointHeadingChanged = onPointHeadingChanged,
            onElevatorSelected = onElevatorSelected,
            onElevatorPointSelected = onElevatorPointSelected,
            onRetryElevators = onRetryElevators,
            onSavePoint = onSavePoint,
        )
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("‹", color = Color(0xFF202937), fontSize = 32.sp, modifier = Modifier.clickable(onClick = onCloseEditor))
        Spacer(Modifier.width(8.dp))
        Text("添加点位", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(10.dp))
    PanelDivider()
    Spacer(Modifier.height(6.dp))
    Column(
        modifier = Modifier.fillMaxWidth().height(300.dp).verticalScroll(rememberScrollState())
    ) {
        CreateMapPointType.entries.forEach { type ->
            PointTypeSection(
                type = type,
                points = uiState.draft?.recordedPoints.orEmpty().filter { it.type == type },
                onAdd = { onStartAddingPoint(type) },
                onDeletePointClick = onDeletePointClick
            )
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun PointTypeSection(
    type: CreateMapPointType,
    points: List<com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint>,
    onAdd: () -> Unit,
    onDeletePointClick: (String) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(type.label, color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF00A0E9))
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center
        ) {
            Text("›", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Medium)
        }
    }
    points.forEach { point ->
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFFF3F4F6))
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(point.name, color = Color(0xFF202937), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(32.dp).clickable { onDeletePointClick(point.id) },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_workspace_del),
                    contentDescription = "删除${point.name}",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.AddPointPanel(
    uiState: CreateMapStep3UiState,
    pointType: CreateMapPointType,
    onBack: () -> Unit,
    onBeginPointSelection: () -> Unit,
    onPointPositionChanged: (MapWorldPoint) -> Unit,
    onPointHeadingChanged: (Float) -> Unit,
    onElevatorSelected: (String) -> Unit,
    onElevatorPointSelected: (String) -> Unit,
    onRetryElevators: () -> Unit,
    onSavePoint: () -> Unit,
) {
    var elevatorMenuExpanded by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("‹", color = Color(0xFF202937), fontSize = 32.sp, modifier = Modifier.clickable(onClick = onBack))
        Spacer(Modifier.width(8.dp))
        Text("添加${pointType.label}", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(10.dp))
    PanelDivider()
    Spacer(Modifier.height(15.dp))

    if (pointType == CreateMapPointType.ELEVATOR) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("关联电梯", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(108.dp))
            Box {
                val elevatorText = when {
                    uiState.isElevatorLoading -> "加载中..."
                    uiState.elevatorLoadError != null -> "加载失败，重试"
                    uiState.availableElevatorDeviceCodes.isEmpty() -> "暂无可用电梯"
                    uiState.selectedElevatorDeviceCode.isBlank() -> "请选择电梯"
                    uiState.selectedElevatorDeviceCode in uiState.simulatedElevatorCodes -> "仿真施工电梯"
                    else -> uiState.selectedElevatorDeviceCode
                }
                val canOpenMenu = !uiState.isElevatorLoading &&
                    uiState.elevatorLoadError == null &&
                    uiState.availableElevatorDeviceCodes.isNotEmpty()
                Row(
                    modifier = Modifier
                        .width(180.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
                        .clickable {
                            if (uiState.elevatorLoadError != null) onRetryElevators()
                            else if (canOpenMenu) elevatorMenuExpanded = true
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        elevatorText,
                        color = if (uiState.selectedElevatorDeviceCode.isBlank()) Color(0xFF9DA3AF) else Color(0xFF202937),
                        fontSize = 14.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                        contentDescription = "选择关联电梯",
                        tint = Color(0xFF5F6368),
                        modifier = Modifier.size(width = 12.dp, height = 7.dp),
                    )
                }
                DropdownMenu(
                    expanded = elevatorMenuExpanded,
                    onDismissRequest = { elevatorMenuExpanded = false },
                    modifier = Modifier.width(180.dp),
                ) {
                    uiState.availableElevatorDeviceCodes.forEach { deviceCode ->
                        DropdownMenuItem(
                            text = {
                                val label = if (deviceCode in uiState.simulatedElevatorCodes) "仿真施工电梯（${deviceCode}）" else deviceCode
                                Text(label, fontSize = 14.sp)
                            },
                            onClick = {
                                onElevatorSelected(deviceCode)
                                elevatorMenuExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    } else if (pointType in setOf(CreateMapPointType.PARKING, CreateMapPointType.ELEVATOR_EXIT)) {
        val elevatorPoints = uiState.draft?.recordedPoints.orEmpty()
            .filter { point -> point.type == CreateMapPointType.ELEVATOR }
        val selectedElevatorPoint = elevatorPoints.firstOrNull { point ->
            point.id == uiState.selectedElevatorPointId
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("关联电梯点", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(108.dp))
            Box {
                val elevatorPointText = when {
                    elevatorPoints.isEmpty() -> "请先添加电梯点"
                    selectedElevatorPoint == null -> "请选择电梯点"
                    else -> selectedElevatorPoint.name
                }
                Row(
                    modifier = Modifier
                        .width(180.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White)
                        .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
                        .clickable(enabled = elevatorPoints.isNotEmpty()) {
                            elevatorMenuExpanded = true
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        elevatorPointText,
                        color = if (selectedElevatorPoint == null) Color(0xFF9DA3AF) else Color(0xFF202937),
                        fontSize = 14.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                        contentDescription = "选择关联电梯点",
                        tint = Color(0xFF5F6368),
                        modifier = Modifier.size(width = 12.dp, height = 7.dp),
                    )
                }
                DropdownMenu(
                    expanded = elevatorMenuExpanded,
                    onDismissRequest = { elevatorMenuExpanded = false },
                    modifier = Modifier.width(180.dp),
                ) {
                    elevatorPoints.forEach { elevatorPoint ->
                        DropdownMenuItem(
                            text = { Text(elevatorPoint.name, fontSize = 14.sp) },
                            onClick = {
                                onElevatorPointSelected(elevatorPoint.id)
                                elevatorMenuExpanded = false
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("位置", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(160.dp))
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
                    uiState.isWaitingForPointSelection -> "请点击地图"
                    uiState.pendingPointPosition != null -> "已设置"
                    else -> "未设置"
                },
                color = if (uiState.pendingPointPosition != null) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
                fontSize = 14.sp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF00A0E9))
                .clickable(onClick = onBeginPointSelection),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_create_map_record_point),
                contentDescription = "设置${pointType.label}位置",
                modifier = Modifier.size(18.dp),
            )
        }
    }
    Spacer(Modifier.height(9.dp))

    val pendingPosition = uiState.pendingPointPosition
    CoordinateAdjustRow(
        label = "X",
        value = pendingPosition?.x,
        onValueChange = { x ->
            pendingPosition?.let { onPointPositionChanged(it.copy(x = x)) }
        },
    )
    Spacer(Modifier.height(8.dp))
    CoordinateAdjustRow(
        label = "Y",
        value = pendingPosition?.y,
        onValueChange = { y ->
            pendingPosition?.let { onPointPositionChanged(it.copy(y = y)) }
        },
    )
    Spacer(Modifier.height(9.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("方向（°）", color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(100.dp))
        DirectionSlider(
            value = uiState.pointHeadingDeg,
            onValueChange = onPointHeadingChanged,
            modifier = Modifier.width(120.dp),
        )
        Spacer(Modifier.width(16.dp))
        Box(
            modifier = Modifier
                .size(52.dp, 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            BasicTextField(
                value = uiState.pointHeadingDeg.roundToInt().toString(),
                onValueChange = { value ->
                    value.toFloatOrNull()?.let(onPointHeadingChanged)
                },
                singleLine = true,
                textStyle = TextStyle(
                    color = Color(0xFF202937),
                    fontSize = 16.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    Spacer(Modifier.height(11.dp))
    Text("注：请在路网范围内选择点位", color = Color(0xFF9DA3AF), fontSize = 14.sp)
    Spacer(Modifier.weight(1f))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(if (uiState.canSavePendingPoint) Color(0xFF00A0E9) else Color(0x4D00A0E9))
            .clickable(enabled = uiState.canSavePendingPoint, onClick = onSavePoint),
        contentAlignment = Alignment.Center,
    ) {
        Text("保 存", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CoordinateAdjustRow(
    label: String,
    value: Float?,
    onValueChange: (Float) -> Unit,
) {
    val enabled = value != null
    val formattedValue = value?.toCoordinateText().orEmpty()
    var inputText by remember(value) { mutableStateOf(formattedValue) }
    val focusManager = LocalFocusManager.current

    fun commitInput() {
        inputText.toFloatOrNull()
            ?.takeIf(Float::isFinite)
            ?.let(onValueChange)
        inputText = formattedValue
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF6D737D),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RoundedCornerTextButton(
                text = "-",
                enabled = enabled,
                onClick = { value?.let { onValueChange(it - POINT_POSITION_STEP_M) } },
            )
            Box(
                modifier = Modifier
                    .size(width = 80.dp, height = 36.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White)
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(4.dp)),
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
                        fontSize = 19.sp,
                        color = if (enabled) Color(0xFF202937) else Color(0xFF9DA3AF),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            if (!focusState.isFocused) commitInput()
                        },
                )
            }
            RoundedCornerTextButton(
                text = "+",
                enabled = enabled,
                onClick = { value?.let { onValueChange(it + POINT_POSITION_STEP_M) } },
            )
        }
    }
}

@Composable
private fun RoundedCornerTextButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) Color(0xFF00A0E9) else Color(0x4D00A0E9))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
    }
}

private fun Float.toCoordinateText(): String = String.format(Locale.US, "%.2f", this)

@Composable
private fun DirectionSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val updateFromPosition: (Float, Float) -> Unit = { x, width ->
        if (width > 0f) {
            currentOnValueChange(sliderPositionToHeading(x, width))
        }
    }
    Canvas(
        modifier = modifier
            .height(36.dp)
            .pointerInput(Unit) {
                detectTapGestures { position ->
                    updateFromPosition(position.x, size.width.toFloat())
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { position ->
                        updateFromPosition(position.x, size.width.toFloat())
                    },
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
        val thumbWidth = 22.dp.toPx()
        val thumbHeight = 14.dp.toPx()
        val thumbCenterX = trackStart +
            ((value.coerceIn(-180f, 180f) + 180f) / 360f) * (trackEnd - trackStart)

        drawLine(
            color = Color(0xFFD7D9DC),
            start = Offset(trackStart, trackY),
            end = Offset(trackEnd, trackY),
            strokeWidth = 4.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawRoundRect(
            color = Color(0xFF202937),
            topLeft = Offset(thumbCenterX - thumbWidth / 2f, trackY - thumbHeight / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = CornerRadius(3.dp.toPx()),
        )
        val gripHeight = 7.dp.toPx()
        (-1..1).forEach { index ->
            val gripX = thumbCenterX + index * 3.dp.toPx()
            drawLine(
                color = Color(0xFFD6DAE0),
                start = Offset(gripX, trackY - gripHeight / 2f),
                end = Offset(gripX, trackY + gripHeight / 2f),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

internal fun sliderPositionToHeading(positionX: Float, width: Float): Float {
    if (width <= 0f) return 0f
    return ((positionX / width).coerceIn(0f, 1f) * 360f - 180f).roundToInt().toFloat()
}

/*private fun CreateMapPointType.pointAddButtonColor(): Color = when (this) {
    CreateMapPointType.BRICK_PICKUP -> Color(0xFF00A0E9)
    CreateMapPointType.BRICK_DROPOFF -> Color(0xFFFFA928)
    CreateMapPointType.PARKING -> Color(0xFF00A0E9)
}*/

@Composable
private fun UndoRedoDock(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(48.dp)
            .height(92.dp)
            .shadow(2.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "↪",
            color = if (canRedo) Color(0xFF202937) else Color(0xFFD0D4DA),
            fontSize = 24.sp,
            modifier = Modifier.height(45.dp).clickable(enabled = canRedo, onClick = onRedo).padding(top = 7.dp)
        )
        Box(Modifier.fillMaxWidth().height(1.dp).padding(horizontal = 8.dp).background(Color(0x14000000)))
        Text(
            "↩",
            color = if (canUndo) Color(0xFF202937) else Color(0xFFD0D4DA),
            fontSize = 24.sp,
            modifier = Modifier.height(45.dp).clickable(enabled = canUndo, onClick = onUndo).padding(top = 5.dp)
        )
    }
}

@Composable
private fun ShapeCard(
    label: String,
    shape: CreateMapRegionShape,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .size(136.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF00A0E9) else Color.White)
            .border(1.dp, if (selected) Color(0xFF00A0E9) else Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(top = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(Modifier.size(42.dp)) {
            val color = if (selected) Color.White else Color(0xFF6D737D)
            when (shape) {
                CreateMapRegionShape.CIRCLE -> {
                    drawCircle(color, radius = 15.dp.toPx(), style = Stroke(width = 2.dp.toPx()))
                }
                CreateMapRegionShape.POLYGON -> {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val radius = 15.dp.toPx()
                    val path = Path()
                    val vertices = (0 until 5).map { i ->
                        val angle = (-Math.PI / 2 + i * 2 * Math.PI / 5).toFloat()
                        Offset(
                            x = cx + radius * kotlin.math.cos(angle),
                            y = cy + radius * kotlin.math.sin(angle)
                        )
                    }
                    vertices.forEachIndexed { index, pt ->
                        if (index == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                    }
                    path.close()
                    drawPath(path, color = color, style = Stroke(width = 2.dp.toPx()))
                    val handleSize = 6.dp.toPx()
                    val handleOffset = 3.dp.toPx()
                    vertices.forEach { pt ->
                        drawRect(
                            color = color,
                            topLeft = Offset(pt.x - handleOffset, pt.y - handleOffset),
                            size = Size(handleSize, handleSize)
                        )
                    }
                }
                else -> {
                    drawRect(
                        color,
                        topLeft = Offset(5.dp.toPx(), 5.dp.toPx()),
                        size = Size(32.dp.toPx(), 32.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    listOf(5f to 5f, 37f to 5f, 37f to 37f, 5f to 37f).forEach { (x, y) ->
                        drawRect(color, Offset((x - 3).dp.toPx(), (y - 3).dp.toPx()), Size(6.dp.toPx(), 6.dp.toPx()))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(label, color = if (selected) Color.White else Color(0xFF9DA3AF), fontSize = 14.sp)
    }
}

@Composable
private fun PanelDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14000000)))
}

@Composable
private fun CreateMapRegionCanvas(
    draft: CreateMapDraft,
    robotPose: DevicePosePayload?,
    regions: List<CreateMapControlRegion>,
    activeRegion: CreateMapControlRegion?,
    selectedSetting: CreateMapStep3SettingType?,
    pendingPointPosition: MapWorldPoint?,
    pendingPointType: CreateMapPointType?,
    pendingPointHeadingDeg: Float,
    showPointLegend: Boolean,
    roadEditorStage: CreateMapRoadEditorStage,
    editingRoadCenterLine: List<MapWorldPoint>,
    editingRoadWidthM: Float?,
    editingRoadPoints: List<MapWorldPoint>,
    onCanvasTap: (MapWorldPoint) -> Unit,
    onMoveRoadAnchor: (Int, MapWorldPoint) -> Unit,
    onBeginRoadAnchorMove: () -> Unit,
    onEndRoadAnchorMove: () -> Unit,
    onMoveActive: (MapWorldPoint) -> Unit,
    onResizeActive: (Float, Float) -> Unit,
    onRotateActive: (Float) -> Unit,
    onDiscardActive: () -> Unit,
    onConfirmActive: () -> Unit,
    modifier: Modifier = Modifier
) {
    val raster = draft.raster
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = raster.bytes) {
        val imageBytes = raster.bytes
        value = withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)?.asImageBitmap()
        }
    }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var mapZoom by remember(raster.bytes) { mutableStateOf(1f) }
    var mapPan by remember(raster.bytes) { mutableStateOf(Offset.Zero) }
    val image = bitmap
    val pointLabelPaint = remember {
        android.graphics.Paint().apply {
            color = android.graphics.Color.rgb(38, 38, 38)
            textSize = 16f
            isAntiAlias = true
        }
    }
    val currentOnCanvasTap by rememberUpdatedState(onCanvasTap)
    val currentOnMoveActive by rememberUpdatedState(onMoveActive)
    val currentOnMoveRoadAnchor by rememberUpdatedState(onMoveRoadAnchor)
    val currentOnBeginRoadAnchorMove by rememberUpdatedState(onBeginRoadAnchorMove)
    val currentOnEndRoadAnchorMove by rememberUpdatedState(onEndRoadAnchorMove)
    val currentEditingRoadPoints by rememberUpdatedState(editingRoadPoints)
    val currentRaster by rememberUpdatedState(raster)
    val currentImage by rememberUpdatedState(image)
    val currentMapZoom by rememberUpdatedState(mapZoom)
    val currentMapPan by rememberUpdatedState(mapPan)
    val roadEditing = selectedSetting == CreateMapStep3SettingType.ROAD_NETWORK
    val roadPathEditing = roadEditing && roadEditorStage == CreateMapRoadEditorStage.PATH_POINTS
    val transformModifier = if (image == null) {
        Modifier
    } else {
        Modifier.pointerInput(image, canvasSize) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var gestureZoom = currentMapZoom
                var gesturePan = currentMapPan
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.count { it.pressed } >= 2) {
                        val gestureImage = currentImage ?: continue
                        val viewport = updateStep3Viewport(
                            zoom = gestureZoom,
                            pan = gesturePan,
                            centroid = event.calculateCentroid(useCurrent = true),
                            panChange = event.calculatePan(),
                            zoomChange = event.calculateZoom(),
                            viewportSize = canvasSize,
                            bitmapWidth = gestureImage.width,
                            bitmapHeight = gestureImage.height,
                        )
                        gestureZoom = viewport.zoom
                        gesturePan = viewport.pan
                        mapZoom = viewport.zoom
                        mapPan = viewport.pan
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
    }
    val pointerModifier = if (image == null || selectedSetting == null) {
        Modifier
    } else if (roadPathEditing) {
        Modifier.pointerInput(canvasSize) {
            detectTapGestures { position ->
                val gestureRaster = currentRaster
                val gestureImage = currentImage ?: return@detectTapGestures
                screenToWorld(
                    position,
                    gestureRaster,
                    gestureImage.width,
                    gestureImage.height,
                    canvasSize,
                    currentMapZoom,
                    currentMapPan,
                )?.let(currentOnCanvasTap)
            }
        }
    } else if (roadEditing) {
        Modifier.pointerInput(canvasSize) {
            val dragStartSlopPx = ROAD_DRAG_START_SLOP_DP.dp.toPx()
            val anchorHitRadiusPx = ROAD_ANCHOR_HIT_RADIUS_DP.dp.toPx()
            val minimumAnchorSpacingPx = ROAD_MIN_ANCHOR_SPACING_DP.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val downPosition = down.position
                val downRaster = currentRaster
                val downImage = currentImage ?: return@awaitEachGesture
                val downPoints = currentEditingRoadPoints
                val downFit = fitTransform(
                    Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                    downImage.width,
                    downImage.height,
                    currentMapZoom,
                    currentMapPan,
                )
                val selectedAnchorIndex = downPoints.mapIndexedNotNull { index, point ->
                    worldToScreen(point, downRaster, downImage.width, downImage.height, downFit)
                        ?.let { index to it }
                }.minByOrNull { (_, anchor) ->
                    hypot(anchor.x - downPosition.x, anchor.y - downPosition.y)
                }?.takeIf { (_, anchor) ->
                    hypot(anchor.x - downPosition.x, anchor.y - downPosition.y) <= anchorHitRadiusPx
                }?.first

                var maximumDistanceFromDown = 0f
                var dragging = false
                var multiTouch = false
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.count { it.pressed } >= 2) {
                        multiTouch = true
                        if (dragging) {
                            currentOnEndRoadAnchorMove()
                            dragging = false
                        }
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        break
                    }
                    maximumDistanceFromDown = max(
                        maximumDistanceFromDown,
                        hypot(
                            change.position.x - downPosition.x,
                            change.position.y - downPosition.y
                        )
                    )
                    if (!multiTouch && !dragging && selectedAnchorIndex != null && maximumDistanceFromDown >= dragStartSlopPx) {
                        dragging = true
                        currentOnBeginRoadAnchorMove()
                    }
                    if (dragging) {
                        val anchorIndex = selectedAnchorIndex ?: continue
                        val gestureRaster = currentRaster
                        val gestureImage = currentImage ?: continue
                        val point = screenToWorldClamped(
                            change.position,
                            gestureRaster,
                            gestureImage.width,
                            gestureImage.height,
                            canvasSize,
                            currentMapZoom,
                            currentMapPan,
                        ) ?: continue
                        change.consume()
                        val points = currentEditingRoadPoints
                        if (anchorSpacingValid(
                                anchorIndex,
                                change.position,
                                points,
                                gestureRaster,
                                gestureImage.width,
                                gestureImage.height,
                                canvasSize,
                                minimumAnchorSpacingPx,
                                currentMapZoom,
                                currentMapPan,
                            )
                        ) {
                            currentOnMoveRoadAnchor(anchorIndex, point)
                        }
                    }
                }

                if (dragging) currentOnEndRoadAnchorMove()

            }
        }
    } else if (activeRegion == null) {
        Modifier.pointerInput(canvasSize) {
            detectTapGestures { position ->
                val gestureRaster = currentRaster
                val gestureImage = currentImage ?: return@detectTapGestures
                screenToWorld(
                    position,
                    gestureRaster,
                    gestureImage.width,
                    gestureImage.height,
                    canvasSize,
                    currentMapZoom,
                    currentMapPan,
                )
                    ?.let(currentOnCanvasTap)
            }
        }
    } else {
        Modifier.pointerInput(canvasSize) {
            detectDragGestures { change, dragAmount ->
                change.consume()
                val gestureRaster = currentRaster
                val gestureImage = currentImage ?: return@detectDragGestures
                screenDeltaToWorld(
                    dragAmount,
                    gestureRaster,
                    gestureImage.width,
                    gestureImage.height,
                    canvasSize,
                    currentMapZoom,
                )
                    ?.let(currentOnMoveActive)
            }
        }
    }

    Box(
        modifier = modifier
            .shadow(2.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFB6C0CC))
            .then(transformModifier)
            .then(pointerModifier)
    ) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { canvasSize = it }) {
            val mapImage = image ?: return@Canvas
            val fit = fitTransform(size, mapImage.width, mapImage.height, mapZoom, mapPan)
            drawImage(
                image = mapImage,
                dstOffset = IntOffset(fit.offset.x.roundToInt(), fit.offset.y.roundToInt()),
                dstSize = IntSize((mapImage.width * fit.scale).roundToInt(), (mapImage.height * fit.scale).roundToInt())
            )
            drawClearRegions(draft.mapClearRegions, raster, mapImage.width, mapImage.height, fit)
            if (roadPathEditing) {
                drawRoadPathEditor(
                    centerLine = editingRoadCenterLine,
                    widthM = editingRoadWidthM,
                    raster = raster,
                    bitmapWidth = mapImage.width,
                    bitmapHeight = mapImage.height,
                    fit = fit,
                )
            } else if (roadEditing) {
                drawRoadEditor(editingRoadPoints, raster, mapImage.width, mapImage.height, fit)
            } else {
                drawRoadNetwork(draft, mapImage.width, mapImage.height, fit)
            }
            regions.forEach { drawControlRegion(it, raster, mapImage.width, mapImage.height, fit, false) }
            activeRegion?.let { drawControlRegion(it, raster, mapImage.width, mapImage.height, fit, true) }
            draft.recordedPoints.forEach { point ->
                val center = worldToScreen(MapWorldPoint(point.pose.x, point.pose.y), raster, mapImage.width, mapImage.height, fit)
                    ?: return@forEach
                drawPointDirectionMarker(
                    center = center,
                    headingDeg = point.pose.headingDeg,
                    name = point.name,
                    markerColor = point.type.step3MarkerColor(),
                    labelPaint = pointLabelPaint,
                )
            }
            if (pendingPointPosition != null && pendingPointType != null) {
                val center = worldToScreen(
                    pendingPointPosition,
                    raster,
                    mapImage.width,
                    mapImage.height,
                    fit,
                )
                if (center != null) {
                    val nextSequence = draft.recordedPoints.count { it.type == pendingPointType } + 1
                    drawPointDirectionMarker(
                        center = center,
                        headingDeg = pendingPointHeadingDeg,
                        name = "${pendingPointType.namePrefix}$nextSequence",
                        markerColor = pendingPointType.step3MarkerColor(),
                        labelPaint = pointLabelPaint,
                    )
                }
            }
        }

        // 绘制机器人最新位置指示器，使用 ic_robot 图标
        val image = bitmap
        if (image != null && canvasSize.width > 0 && canvasSize.height > 0) {
            robotPose?.let { pose ->
                val fit = fitTransform(
                    Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                    image.width,
                    image.height,
                    mapZoom,
                    mapPan,
                )
                val center = worldToScreen(
                    MapWorldPoint(pose.x, pose.y),
                    raster,
                    image.width,
                    image.height,
                    fit
                )
                if (center != null) {
                    RobotPoseIcon(
                        center = center,
                        headingDeg = pose.headingDeg,
                        markerSize = 40.dp
                    )
                }
            }
        }
        if (image != null && activeRegion != null && canvasSize.width > 0) {
            RegionHandles(
                region = activeRegion,
                raster = raster,
                bitmapWidth = image.width,
                bitmapHeight = image.height,
                canvasSize = canvasSize,
                zoom = mapZoom,
                pan = mapPan,
                onDiscard = onDiscardActive,
                onConfirm = onConfirmActive,
                onResize = onResizeActive,
                onRotate = onRotateActive
            )
        }
        if (showPointLegend) {
            PointLegend(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun RegionHandles(
    region: CreateMapControlRegion,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float,
    pan: Offset,
    onDiscard: () -> Unit,
    onConfirm: () -> Unit,
    onResize: (Float, Float) -> Unit,
    onRotate: (Float) -> Unit
) {
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
        pan,
    )
    val centers = regionHandleCenters(region, raster, bitmapWidth, bitmapHeight, fit)
    if (centers.size != 4) return
    RegionHandle("✕", Color(0xFFD82B2A), centers[0], onClick = onDiscard)
    RegionHandle("✓", Color(0xFF2BC466), centers[1], onClick = onConfirm)
    RegionHandle(
        "⟳",
        Color(0xFFEDA02D),
        centers[3],
        onDrag = { drag ->
            onRotate((drag.x + drag.y) * 0.8f)
        }
    )
    RegionHandle(
        "↔",
        Color(0xFF00A0E9),
        centers[2],
        onDrag = { drag ->
            val metersPerPixel = raster.geo.resolution * raster.geo.mapWidth / bitmapWidth.toFloat() / fit.scale
            onResize(drag.x * metersPerPixel * 2f, drag.y * metersPerPixel * 2f)
        }
    )
}

@Composable
private fun RegionHandle(
    symbol: String,
    color: Color,
    center: Offset,
    onClick: (() -> Unit)? = null,
    onDrag: ((Offset) -> Unit)? = null
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    var modifier = Modifier
        .offset { IntOffset((center.x - 16f).roundToInt(), (center.y - 16f).roundToInt()) }
        .size(32.dp)
        .clip(CircleShape)
        .background(color)
    if (onClick != null) modifier = modifier.clickable(onClick = onClick)
    if (onDrag != null) {
        modifier = modifier.pointerInput(Unit) {
            detectDragGestures { change, dragAmount ->
                change.consume()
                currentOnDrag?.invoke(dragAmount)
            }
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(symbol, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

private fun regionHandleCenters(
    region: CreateMapControlRegion,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
): List<Offset> {
    return when (region.shape) {
        CreateMapRegionShape.RECTANGLE -> {
            val projected = rotatedRectangleCorners(region).mapNotNull {
                worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit)
            }
            if (projected.size != 4) {
                emptyList()
            } else {
                listOf(
                    projected[3], // 左上：删除
                    projected[2], // 右上：确认
                    projected[1], // 右下：缩放
                    projected[0]  // 左下：旋转
                )
            }
        }
        CreateMapRegionShape.CIRCLE -> {
            val circle = region.circle ?: return emptyList()
            val center = worldToScreen(circle.center, raster, bitmapWidth, bitmapHeight, fit) ?: return emptyList()
            val radius = circle.radiusM / raster.geo.resolution * bitmapWidth / raster.geo.mapWidth.toFloat() * fit.scale
            listOf(
                Offset(center.x - radius, center.y - radius),
                Offset(center.x + radius, center.y - radius),
                Offset(center.x + radius, center.y + radius),
                Offset(center.x - radius, center.y + radius)
            )
        }
        CreateMapRegionShape.POLYGON -> emptyList()
    }
}

private fun DrawScope.drawClearRegions(
    regions: List<CreateMapClearRegion>,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
) {
    regions.forEach { region ->
        if (region.points.size >= 3) {
            val points = region.points.mapNotNull { worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit) }
            if (points.size >= 3) {
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (i in 1 until points.size) {
                        lineTo(points[i].x, points[i].y)
                    }
                    close()
                }
                drawPath(path, Color.White)
            }
        }
    }
}

private fun DrawScope.drawRoadNetwork(
    draft: CreateMapDraft,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
) {
    val roadPath = draft.roadPolygon.toScreenPath(draft.raster, bitmapWidth, bitmapHeight, fit) ?: return
    if (draft.roadEraseStrokes.isEmpty()) {
        drawPath(roadPath, Color(0x6633C461))
        drawPath(roadPath, Color(0xFF33C461), style = Stroke(1.5f))
        return
    }
    drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
    drawPath(roadPath, Color(0x6633C461))
    drawPath(roadPath, Color(0xFF33C461), style = Stroke(1.5f))
    draft.roadEraseStrokes.forEach { stroke ->
        val points = stroke.points.mapNotNull {
            worldToScreen(it, draft.raster, bitmapWidth, bitmapHeight, fit)
        }
        val widthPx = stroke.radiusM * 2f / draft.raster.geo.resolution * bitmapWidth /
            draft.raster.geo.mapWidth.toFloat() * fit.scale
        points.zipWithNext().forEach { (start, end) ->
            drawLine(Color.Transparent, start, end, widthPx, StrokeCap.Round, blendMode = BlendMode.Clear)
        }
        points.firstOrNull()?.let { drawCircle(Color.Transparent, widthPx / 2f, it, blendMode = BlendMode.Clear) }
    }
    drawContext.canvas.restore()
}

private fun DrawScope.drawRoadEditor(
    points: List<MapWorldPoint>,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
) {
    val projected = points.mapNotNull { worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit) }
    if (projected.size >= 3) {
        val path = Path().apply {
            moveTo(projected.first().x, projected.first().y)
            for (index in 1 until projected.size) {
                lineTo(projected[index].x, projected[index].y)
            }
            close()
        }
        drawPath(path, Color(0x3833C461))
        drawPath(
            path,
            Color(0xFF21B544),
            style = Stroke(width = 2.dp.toPx(), pathEffect = ROAD_DASH_EFFECT)
        )
    } else {
        projected.zipWithNext().forEach { (start, end) ->
            drawLine(
                Color(0xFF21B544),
                start,
                end,
                strokeWidth = 2.dp.toPx(),
                pathEffect = ROAD_DASH_EFFECT
            )
        }
    }
    projected.forEach { anchor ->
        drawCircle(Color(0xFF33C461), radius = 7.dp.toPx(), center = anchor)
        drawCircle(Color(0xFF202937), radius = 7.dp.toPx(), center = anchor, style = Stroke(1.dp.toPx()))
    }
}

private fun DrawScope.drawControlRegion(
    region: CreateMapControlRegion,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform,
    active: Boolean
) {
    val color = region.type.regionColor()
    val fill = color.copy(alpha = if (active) 0.28f else 0.20f)
    val stroke = Stroke(
        width = if (active) 2.5f else 1.5f,
        pathEffect = if (active) ROAD_DASH_EFFECT else null
    )
    when (region.shape) {
        CreateMapRegionShape.RECTANGLE -> {
            val points = rotatedRectangleCorners(region).mapNotNull {
                worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit)
            }
            if (points.size != 4) return
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (index in 1 until points.size) {
                    lineTo(points[index].x, points[index].y)
                }
                close()
            }
            drawPath(path, fill)
            drawPath(path, color, style = stroke)
            if (region.type == CreateMapRegionType.SLOW) {
                val bounds = path.getBounds()
                clipPath(path) {
                    var x = bounds.left - bounds.height
                    while (x < bounds.right) {
                        drawLine(Color(0xAAEDA02D), Offset(x, bounds.bottom), Offset(x + bounds.height, bounds.top), 1.2f)
                        x += 10f
                    }
                }
            }
            if (region.type == CreateMapRegionType.ONE_WAY) {
                val rectangle = region.rectangle ?: return
                val center = worldToScreen(rectangle.center, raster, bitmapWidth, bitmapHeight, fit) ?: return
                val angle = -rectangle.rotationDeg + if (region.oneWayForward) 0f else 180f
                rotate(angle, center) {
                    val length = max(24f, hypot(points[1].x - points[0].x, points[1].y - points[0].y) * 0.55f)
                    drawLine(Color(0xFF00A0E9), Offset(center.x - length / 2f, center.y), Offset(center.x + length / 2f, center.y), 4f, StrokeCap.Round)
                    val arrow = Path().apply {
                        moveTo(center.x + length / 2f, center.y)
                        lineTo(center.x + length / 2f - 10f, center.y - 7f)
                        lineTo(center.x + length / 2f - 10f, center.y + 7f)
                        close()
                    }
                    drawPath(arrow, Color(0xFF00A0E9))
                }
            }
        }
        CreateMapRegionShape.CIRCLE -> {
            val circle = region.circle ?: return
            val center = worldToScreen(circle.center, raster, bitmapWidth, bitmapHeight, fit) ?: return
            val radius = circle.radiusM / raster.geo.resolution * bitmapWidth / raster.geo.mapWidth.toFloat() * fit.scale
            drawCircle(fill, radius, center)
            drawCircle(color, radius, center, style = stroke)
            if (region.type == CreateMapRegionType.SLOW) {
                val circlePath = Path().apply {
                    addOval(
                        Rect(
                            left = center.x - radius,
                            top = center.y - radius,
                            right = center.x + radius,
                            bottom = center.y + radius
                        )
                    )
                }
                clipPath(circlePath) {
                    var x = center.x - radius * 2f
                    while (x < center.x + radius) {
                        drawLine(
                            Color(0xAAEDA02D),
                            Offset(x, center.y + radius),
                            Offset(x + radius * 2f, center.y - radius),
                            1.2f
                        )
                        x += 10f
                    }
                }
            }
        }
        CreateMapRegionShape.POLYGON -> {}
    }
}

private fun anchorSpacingValid(
    index: Int,
    position: Offset,
    points: List<MapWorldPoint>,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    minimumSpacingPx: Float,
    zoom: Float,
    pan: Offset,
): Boolean {
    if (points.size < 3 || index !in points.indices) return false
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
        pan,
    )
    val previous = worldToScreen(
        points[(index - 1 + points.size) % points.size],
        raster,
        bitmapWidth,
        bitmapHeight,
        fit
    ) ?: return false
    val next = worldToScreen(
        points[(index + 1) % points.size],
        raster,
        bitmapWidth,
        bitmapHeight,
        fit
    ) ?: return false
    return hypot(position.x - previous.x, position.y - previous.y) >= minimumSpacingPx &&
        hypot(position.x - next.x, position.y - next.y) >= minimumSpacingPx
}

@Composable
private fun PointLegend(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .width(108.dp)
            .shadow(6.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF6F8FB))
            .border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        LegendLine(Color(0xFF00A0E9), "装货点")
        LegendLine(Color(0xFF00C853), "卸货点")
        LegendLine(Color(0xFFFFB619), "电梯点")
        LegendLine(Color(0xFFE52A2A), "泊车点")
    }
}

@Composable
private fun LegendLine(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.Black, fontSize = 13.sp, maxLines = 1)
    }
}

internal data class MapFitTransform(val scale: Float, val offset: Offset)

internal fun fitTransform(
    size: Size,
    bitmapWidth: Int,
    bitmapHeight: Int,
    zoom: Float = 1f,
    pan: Offset = Offset.Zero,
): MapFitTransform {
    val baseScale = min(size.width / bitmapWidth, size.height / bitmapHeight)
    val baseOffset = Offset(
        (size.width - bitmapWidth * baseScale) / 2f,
        (size.height - bitmapHeight * baseScale) / 2f,
    )
    return MapFitTransform(
        scale = baseScale * zoom,
        offset = baseOffset * zoom + pan,
    )
}

private fun DrawScope.drawRoadPathEditor(
    centerLine: List<MapWorldPoint>,
    widthM: Float?,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform,
) {
    val projectedCenter = centerLine.mapNotNull {
        worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit)
    }
    if (widthM != null && projectedCenter.size >= 2) {
        val boundary = buildRoadCoveragePolygon(centerLine, widthM).mapNotNull {
            worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit)
        }
        if (boundary.size >= 3) {
            val path = Path().apply {
                moveTo(boundary.first().x, boundary.first().y)
                boundary.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            drawPath(path, Color(0x3833C461))
            drawPath(path, Color(0xFF21B544), style = Stroke(width = 2.dp.toPx()))
        }
    }
    projectedCenter.zipWithNext().forEach { (start, end) ->
        drawLine(
            color = Color(0xFF21B544),
            start = start,
            end = end,
            strokeWidth = 2.dp.toPx(),
            pathEffect = ROAD_DASH_EFFECT,
        )
    }
    projectedCenter.forEach { point ->
        drawCircle(Color(0xFF33C461), radius = 7.dp.toPx(), center = point)
        drawCircle(Color(0xFF000000), radius = 7.dp.toPx(), center = point, style = Stroke(1.dp.toPx()))
    }
}

internal data class Step3MapViewport(
    val zoom: Float,
    val pan: Offset,
)

internal fun updateStep3Viewport(
    zoom: Float,
    pan: Offset,
    centroid: Offset,
    panChange: Offset,
    zoomChange: Float,
    viewportSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
): Step3MapViewport {
    val newZoom = (zoom * zoomChange).coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM)
    val zoomRatio = if (zoom == 0f) 1f else newZoom / zoom
    val proposedPan = centroid - (centroid - pan) * zoomRatio + panChange
    return Step3MapViewport(
        zoom = newZoom,
        pan = clampStep3MapPan(
            pan = proposedPan,
            zoom = newZoom,
            viewportSize = viewportSize,
            bitmapWidth = bitmapWidth,
            bitmapHeight = bitmapHeight,
        ),
    )
}

internal fun clampStep3MapPan(
    pan: Offset,
    zoom: Float,
    viewportSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
): Offset {
    val canvasWidth = viewportSize.width.toFloat()
    val canvasHeight = viewportSize.height.toFloat()
    if (canvasWidth <= 0f || canvasHeight <= 0f || bitmapWidth <= 0 || bitmapHeight <= 0) return pan

    val baseScale = min(canvasWidth / bitmapWidth, canvasHeight / bitmapHeight)
    val baseOffset = Offset(
        (canvasWidth - bitmapWidth * baseScale) / 2f,
        (canvasHeight - bitmapHeight * baseScale) / 2f,
    )
    val imageWidth = bitmapWidth * baseScale * zoom
    val imageHeight = bitmapHeight * baseScale * zoom
    val minPanX: Float
    val maxPanX: Float
    val minPanY: Float
    val maxPanY: Float

    if (imageWidth <= canvasWidth - MAP_EDGE_MARGIN_PX * 2f) {
        minPanX = MAP_EDGE_MARGIN_PX - zoom * baseOffset.x
        maxPanX = canvasWidth - MAP_EDGE_MARGIN_PX - zoom * baseOffset.x - imageWidth
    } else {
        minPanX = canvasWidth - MAP_EDGE_MARGIN_PX - zoom * baseOffset.x - imageWidth
        maxPanX = MAP_EDGE_MARGIN_PX - zoom * baseOffset.x
    }
    if (imageHeight <= canvasHeight - MAP_EDGE_MARGIN_PX * 2f) {
        minPanY = MAP_EDGE_MARGIN_PX - zoom * baseOffset.y
        maxPanY = canvasHeight - MAP_EDGE_MARGIN_PX - zoom * baseOffset.y - imageHeight
    } else {
        minPanY = canvasHeight - MAP_EDGE_MARGIN_PX - zoom * baseOffset.y - imageHeight
        maxPanY = MAP_EDGE_MARGIN_PX - zoom * baseOffset.y
    }
    return Offset(
        x = pan.x.coerceIn(min(minPanX, maxPanX), max(minPanX, maxPanX)),
        y = pan.y.coerceIn(min(minPanY, maxPanY), max(minPanY, maxPanY)),
    )
}

private fun List<MapWorldPoint>.toScreenPath(
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
): Path? {
    val points = mapNotNull { worldToScreen(it, raster, bitmapWidth, bitmapHeight, fit) }
    if (points.size < 3) return null
    return Path().apply {
        moveTo(points[0].x, points[0].y)
        for (index in 1 until points.size) {
            lineTo(points[index].x, points[index].y)
        }
        close()
    }
}

private fun worldToScreen(
    world: MapWorldPoint,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
): Offset? {
    val imagePoint = runCatching {
        MapCoordinateTransformer(raster).worldToImage(world, bitmapWidth, bitmapHeight)
    }.getOrNull() ?: return null
    return fit.offset + Offset(imagePoint.x * fit.scale, imagePoint.y * fit.scale)
}

private fun screenToWorld(
    screen: Offset,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float,
    pan: Offset,
): MapWorldPoint? {
    val imagePoint = screenToImage(screen, bitmapWidth, bitmapHeight, canvasSize, zoom, pan) ?: return null
    return MapCoordinateTransformer(raster).imageToWorld(
        image = MapPixelPoint(imagePoint.x, imagePoint.y),
        imageWidth = bitmapWidth,
        imageHeight = bitmapHeight,
    )
}

private fun screenToWorldClamped(
    screen: Offset,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float,
    pan: Offset,
): MapWorldPoint? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
        pan,
    )
    val imagePoint = (screen - fit.offset) / fit.scale
    return MapCoordinateTransformer(raster).imageToWorld(
        image = MapPixelPoint(
            x = imagePoint.x.coerceIn(0f, bitmapWidth.toFloat()),
            y = imagePoint.y.coerceIn(0f, bitmapHeight.toFloat()),
        ),
        imageWidth = bitmapWidth,
        imageHeight = bitmapHeight,
    )
}

private fun screenDeltaToWorld(
    delta: Offset,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float,
): MapWorldPoint? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
    )
    val transformer = MapCoordinateTransformer(raster)
    val start = transformer.imageToWorld(MapPixelPoint(0f, 0f), bitmapWidth, bitmapHeight)
    val imageDelta = delta / fit.scale
    val end = transformer.imageToWorld(
        MapPixelPoint(imageDelta.x, imageDelta.y),
        bitmapWidth,
        bitmapHeight,
    )
    return MapWorldPoint(end.x - start.x, end.y - start.y)
}

/** 将 APP Canvas 点去除居中留白和显示缩放，还原为缩放前图片点。 */
internal fun screenToImage(
    screen: Offset,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float = 1f,
    pan: Offset = Offset.Zero,
): Offset? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) return null
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
        pan,
    )
    val imagePoint = (screen - fit.offset) / fit.scale
    if (imagePoint.x !in 0f..bitmapWidth.toFloat() || imagePoint.y !in 0f..bitmapHeight.toFloat()) return null
    return imagePoint
}

internal fun pointDirectionEnd(
    center: Offset,
    headingDeg: Float,
    length: Float = 22f,
): Offset {
    val headingRad = Math.toRadians(headingDeg.toDouble())
    return Offset(
        x = center.x + cos(headingRad).toFloat() * length,
        y = center.y - sin(headingRad).toFloat() * length,
    )
}

private fun DrawScope.drawPointDirectionMarker(
    center: Offset,
    headingDeg: Float,
    name: String,
    markerColor: Color,
    labelPaint: android.graphics.Paint,
) {
    val directionEnd = pointDirectionEnd(center, headingDeg)
    val directionX = directionEnd.x - center.x
    val directionY = directionEnd.y - center.y
    val directionLength = hypot(directionX, directionY).coerceAtLeast(1f)
    val unitX = directionX / directionLength
    val unitY = directionY / directionLength
    val perpendicularX = -unitY
    val perpendicularY = unitX
    val arrowBase = Offset(
        x = directionEnd.x - unitX * 6f,
        y = directionEnd.y - unitY * 6f,
    )
    val arrowHalfWidth = 4f
    val lineStart = Offset(
        x = center.x + unitX * 5f,
        y = center.y + unitY * 5f,
    )

    drawLine(
        color = Color(0xFF202937),
        start = lineStart,
        end = directionEnd,
        strokeWidth = 1.5f,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = Color(0xFF202937),
        start = directionEnd,
        end = Offset(
            x = arrowBase.x + perpendicularX * arrowHalfWidth,
            y = arrowBase.y + perpendicularY * arrowHalfWidth,
        ),
        strokeWidth = 1.5f,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = Color(0xFF202937),
        start = directionEnd,
        end = Offset(
            x = arrowBase.x - perpendicularX * arrowHalfWidth,
            y = arrowBase.y - perpendicularY * arrowHalfWidth,
        ),
        strokeWidth = 1.5f,
        cap = StrokeCap.Round,
    )
    drawCircle(markerColor, 5f, center)
    drawCircle(Color(0xFF202937), 5f, center, style = Stroke(1.5f))

    val labelWidth = labelPaint.measureText(name)
    drawContext.canvas.nativeCanvas.drawText(
        name,
        center.x - labelWidth / 2f,
        min(center.y, directionEnd.y) - 7f,
        labelPaint,
    )
}

private fun CreateMapPointType.step3MarkerColor(): Color = when (this) {
    CreateMapPointType.BRICK_PICKUP -> Color(0xFF00A0E9)
    CreateMapPointType.BRICK_DROPOFF -> Color(0xFF00C853)
    CreateMapPointType.ELEVATOR -> Color(0xFFFFB619)
    CreateMapPointType.ELEVATOR_EXIT -> Color(0xFF8B5CF6)
    CreateMapPointType.WAYPOINT -> Color(0xFF0891B2)
    CreateMapPointType.PARKING -> Color(0xFFE52A2A)
}

private fun CreateMapRegionType.regionColor(): Color = when (this) {
    CreateMapRegionType.FORBIDDEN -> Color(0xFFD82B2A)
    CreateMapRegionType.SLOW -> Color(0xFFEDA02D)
    CreateMapRegionType.ONE_WAY -> Color(0xFF00A0E9)
}

private const val DESIGN_WIDTH_DP = 960f
private const val DESIGN_HEIGHT_DP = 600f
private const val POINT_POSITION_STEP_M = 0.1f
private const val ROAD_ANCHOR_HIT_RADIUS_DP = 24f
private const val ROAD_MIN_ANCHOR_SPACING_DP = 28f
private const val ROAD_DRAG_START_SLOP_DP = 6f
private const val MIN_MAP_ZOOM = 0.5f
private const val MAX_MAP_ZOOM = 3f
private const val MAP_EDGE_MARGIN_PX = 32f
private val ROAD_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(9f, 7f))

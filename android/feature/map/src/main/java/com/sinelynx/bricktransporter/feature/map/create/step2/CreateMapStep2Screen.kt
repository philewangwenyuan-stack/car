package com.sinelynx.bricktransporter.feature.map.create.step2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import com.sinelynx.bricktransporter.feature.map.create.rememberMapBitmap
import com.sinelynx.bricktransporter.feature.map.create.mapBitmapSampleSize
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.ui.RobotPoseIcon
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardBottomBar
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardTopBar
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.MapCoordinateTransformer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 步骤 2 无状态擦除编辑页屏幕组件 (Screen)。
 *
 * 核心逻辑：
 * 1. 采用缩放比自适应算法将页面自适应缩放（pageScale）在目标物理显示比例下（960dp * 600dp）。
 * 2. 叠置渲染顶部向导栏、侧边橡皮擦工具栏、左侧撤销重做浮置栏、底部操作向导栏。
 * 3. 承载地图局部擦除画板 [CreateMapEditingCanvas]。
 * 4. 显示各项确认、回退与制动的二次确认弹窗。
 */
@Composable
fun CreateMapStep2Screen(
    uiState: CreateMapStep2UiState,
    onToolSelected: (CreateMapStep2Tool) -> Unit,
    onTransform: (Float, Offset) -> Unit,
    onCreateArea: (Offset) -> Unit,
    onResizeActiveArea: (Offset) -> Unit,
    onMoveActiveAreaBy: (Offset) -> Unit,
    onConfirmArea: () -> Unit,
    onRemoveArea: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onCancelClick: () -> Unit,
    onNextClick: () -> Unit,
    onEmergencyStopClick: () -> Unit,
    onConfirmCancel: () -> Unit,
    onConfirmEmergencyStop: () -> Unit,
    onDismissDialog: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        // 自适应排版缩放因子计算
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
                currentStep = 1,
                onEmergencyStopClick = onEmergencyStopClick,
                modifier = Modifier.offset(24.dp, 12.dp).size(912.dp, 42.dp)
            )

            val draft = uiState.draft
            if (draft != null) {
                // 中部核心地图擦除编辑层
                CreateMapEditingCanvas(
                    raster = draft.raster,
                    mapEraseAreas = uiState.mapEraseAreas,
                    activeAreaId = uiState.activeAreaId,
                    robotPose = uiState.robotPose,
                    selectedTool = uiState.selectedTool,
                    zoom = uiState.zoom,
                    pan = uiState.pan,
                    onTransform = onTransform,
                    onCreateArea = onCreateArea,
                    onResizeActiveArea = onResizeActiveArea,
                    onMoveActiveAreaBy = onMoveActiveAreaBy,
                    onConfirmArea = onConfirmArea,
                    onRemoveArea = onRemoveArea,
                    modifier = Modifier.offset(24.dp, 70.dp).size(912.dp, 426.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .offset(24.dp, 70.dp)
                        .size(912.dp, 426.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFFF6F8FB)),
                    contentAlignment = Alignment.Center
                ) {
                    if (uiState.isLoading) {
                        CircularProgressIndicator(color = Color(0xFF333333))
                    } else {
                        Text(
                            text = uiState.loadError ?: "地图数据加载失败",
                            color = Color(0xFF6D737D),
                            fontSize = 18.sp
                        )
                    }
                }
            }

            // 侧边交互工具栏（平移模式/橡皮擦区域选择）
            CreateMapToolBar(
                selectedTool = uiState.selectedTool,
                onToolSelected = onToolSelected,
                modifier = Modifier.offset(x = 424.dp, y = 86.dp)
            )
            
            // 右下角撤销与重做（Undo/Redo）悬浮操作面板
            UndoRedoDock(
                canUndo = uiState.canUndo,
                canRedo = uiState.canRedo,
                onUndo = onUndo,
                onRedo = onRedo,
                modifier = Modifier.offset(x = 878.dp, y = 395.dp)
            )
            
            // 底部操作按钮导向
            CreateMapWizardBottomBar(
                onCancelClick = onCancelClick,
                onNextClick = onNextClick,
                modifier = Modifier.offset(24.dp, 520.dp).size(912.dp, 56.dp)
            )
        }
    }

    // 处理各类确认弹窗
    when (uiState.pendingDialog) {
        CreateMapStep2Dialog.ConfirmCancel -> ConfirmOverlayDialog(
            title = "取消编辑？",
            message = "取消后将放弃未保存的编辑并返回云端地图管理。",
            confirmText = "确认取消",
            cancelText = "继续编辑",
            onConfirm = onConfirmCancel,
            onCancel = onDismissDialog
        )
        CreateMapStep2Dialog.ConfirmEmergencyStop -> ConfirmOverlayDialog(
            title = "确认紧急制动？",
            message = "车辆将立即停止运行，请确认周围环境安全。",
            confirmText = "确认制动",
            cancelText = "取消",
            onConfirm = onConfirmEmergencyStop,
            onCancel = onDismissDialog
        )
        null -> Unit
    }
}

/**
 * 侧边工具栏。
 *
 * 提供两种交互工具的切换按钮。
 */
@Composable
private fun CreateMapToolBar(
    selectedTool: CreateMapStep2Tool,
    onToolSelected: (CreateMapStep2Tool) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        // 平移与双指缩放操作键
        MapToolButton(
            selectedIcon = R.drawable.ic_gesture_selected,
            unselectedIcon = R.drawable.ic_gesture_unselcted,
            description = "平移和缩放地图",
            selected = selectedTool == CreateMapStep2Tool.PAN
        ) {
            onToolSelected(CreateMapStep2Tool.PAN)
        }
        // 矩形擦除模式选择键
        MapToolButton(
            selectedIcon = R.drawable.ic_eraser_selected,
            unselectedIcon = R.drawable.ic_eraser_unselected,
            description = "橡皮擦模式",
            selected = selectedTool == CreateMapStep2Tool.MAP_ERASE
        ) {
            onToolSelected(CreateMapStep2Tool.MAP_ERASE)
        }
    }
}

@Composable
private fun MapToolButton(
    selectedIcon: Int,
    unselectedIcon: Int,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFF00A0E9) else Color.White)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(if (selected) selectedIcon else unselectedIcon),
            contentDescription = description,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 撤销重做工具坞。
 * 允许用户撤销擦除历史。
 */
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
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .border(1.dp, Color(0x14000000), RoundedCornerShape(16.dp)),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 恢复重做按钮
        DockIconButton(
            icon = "↪",
            enabled = canRedo,
            onClick = onRedo,
            modifier = Modifier.padding(top = 8.dp)
        )
        Box(
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .height(1.dp)
                .fillMaxWidth()
                .background(Color(0x14000000))
        )
        // 回退撤销按钮
        DockIconButton(
            icon = "↩",
            enabled = canUndo,
            onClick = onUndo,
            modifier = Modifier.padding(bottom = 8.dp)
        )
    }
}

@Composable
private fun DockIconButton(
    icon: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = icon,
            fontSize = 22.sp,
            textAlign = TextAlign.Center,
            color = if (enabled) Color(0xFF202937) else Color(0xFFBCC3CF),
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 地图擦除编辑核心交互画布组件。
 *
 * 核心功能：
 * 1. 拦截交互手势：
 *    - 当处于 [CreateMapStep2Tool.PAN]（平移缩放）工具模式时，侦测双指缩放和单指拖地手势，对画布缩放（zoom）和平移偏量（pan）做双向计算，并调用 [clampMapPan] 控制地图溢出边缘。
 *    - 当处于 [CreateMapStep2Tool.MAP_ERASE]（擦除）模式时，侦测单击手势，算出对应的地图物理像素坐标，创建一个未固化的激活擦除框。
 * 2. 图像绘制与橡皮擦实现：
 *    - 为了实现“擦除区在图上抠洞，露出下方纯灰色底面”的实时视觉体验，此处先利用 `drawContext.canvas.saveLayer` 保存一个离屏缓存层。
 *    - 正常绘制原始地图预览图。
 *    - 对所有已 confirmed 的擦除矩形区域，利用 `blendMode = BlendMode.Clear` 进行挖空绘制。
 *    - 最后 `restore` 合成，从而在 Canvas 上实现干净高效的实时橡皮擦穿透剪裁效果。
 * 3. 擦除选框编辑器把手绘制：
 *    - 如果当前有正处于激活编辑的擦除框（虚线框），在其三个角点渲染红色的“删除 ✕”、绿色的“打勾确认 ✓”、以及蓝色的“拖拽拉伸 ↘”操作把手。
 *    - 为整个活动矩形范围以及右下角拉伸把手绑定高频拖动拦截手势，实现擦除框位置拖拽位移与右下角拖动拉伸尺寸的平滑反馈。
 */
@Composable
private fun CreateMapEditingCanvas(
    raster: CreateMapRaster,
    mapEraseAreas: List<CreateMapEraseArea>,
    activeAreaId: Long?,
    robotPose: DevicePosePayload?,
    selectedTool: CreateMapStep2Tool,
    zoom: Float,
    pan: Offset,
    onTransform: (Float, Offset) -> Unit,
    onCreateArea: (Offset) -> Unit,
    onResizeActiveArea: (Offset) -> Unit,
    onMoveActiveAreaBy: (Offset) -> Unit,
    onConfirmArea: () -> Unit,
    onRemoveArea: () -> Unit,
    modifier: Modifier = Modifier
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val sampleSize = mapBitmapSampleSize(raster.width, raster.height, canvasSize.width, canvasSize.height, zoom)
    val bitmap = rememberMapBitmap(raster.bytes, sampleSize)
    val imageReady = bitmap != null
    val confirmedEraseAreas = remember(mapEraseAreas) { mapEraseAreas.filter(CreateMapEraseArea::confirmed) }
    
    // 动态根据所选的交互工具，切换绑定在 Canvas 面板上的指针输入手势处理器
    val interactionModifier = when (selectedTool) {
        CreateMapStep2Tool.PAN -> Modifier.pointerInput(raster, imageReady, selectedTool, canvasSize) {
                if (!imageReady) return@pointerInput
                var gestureZoom = zoom
                var gesturePan = pan
                // 双指手势捕捉
                detectTransformGestures { centroid, panChange, zoomChange, _ ->
                    if (canvasSize.width <= 0 || canvasSize.height <= 0) return@detectTransformGestures
                    val oldZoom = gestureZoom
                    val newZoom = (oldZoom * zoomChange).coerceIn(MIN_MAP_ZOOM, MAX_MAP_ZOOM)
                    val zoomRatio = if (oldZoom == 0f) 1f else newZoom / oldZoom
                    // 计算以手势两指中心 centroid 为基准缩放后的最新平移距离
                    val proposedPan = centroid - (centroid - gesturePan) * zoomRatio + panChange
                    // 施加溢出反弹阻尼限制
                    val clampedPan = clampMapPan(
                        pan = proposedPan,
                        zoom = newZoom,
                        viewportSize = canvasSize,
                        bitmapWidth = raster.width,
                        bitmapHeight = raster.height
                    )
                    gestureZoom = newZoom
                    gesturePan = clampedPan
                    onTransform(newZoom, clampedPan)
                }
            }
        CreateMapStep2Tool.MAP_ERASE -> Modifier.pointerInput(raster, imageReady, selectedTool, zoom, pan, canvasSize) {
            if (!imageReady) return@pointerInput
            // 橡皮擦模式下单击，获取手势点击坐标，转换成地图绝对像素位置创建新的区域
            detectTapGestures { position ->
                screenToMapPixel(position, raster, raster.width, raster.height, canvasSize, zoom, pan)
                    ?.let(onCreateArea)
            }
        }
    }

    Box(
        modifier = modifier
            .shadow(2.dp, RoundedCornerShape(24.dp))
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFFB6C0CC)) // Canvas 纯灰背景底面
            .then(interactionModifier)
    ) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { canvasSize = it }.graphicsLayer()) {
            val image = bitmap ?: return@Canvas
            // 计算将地图居中适配并附加用户手势缩放和平移之后的最终映射矩阵
            val fit = fitTransform(size, raster.width, raster.height, zoom, pan)
            
            if (confirmedEraseAreas.isNotEmpty()) {
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
            }
            
            // 1. 渲染扫描原始地图图片
            drawImage(
                image = image,
                dstOffset = IntOffset(fit.offset.x.roundToInt(), fit.offset.y.roundToInt()),
                dstSize = IntSize((raster.width * fit.scale).roundToInt(), (raster.height * fit.scale).roundToInt())
            )
            
            // 2. 使用 BlendMode.Clear 实时擦除已 confirmed 的擦除框覆盖的像素
            confirmedEraseAreas.forEach { area ->
                val rect = mapAreaToScreenRect(area, raster, raster.width, raster.height, fit)
                drawRect(
                    color = Color.Transparent,
                    topLeft = rect.topLeft,
                    size = rect.size,
                    blendMode = BlendMode.Clear
                )
            }
            
            if (confirmedEraseAreas.isNotEmpty()) drawContext.canvas.restore()

            // 3. 如果当前处于擦除编辑模式，绘制处于活动编辑状态（未 confirmed）的虚线选择框
            val activeArea = mapEraseAreas.lastOrNull { it.id == activeAreaId }
            if (selectedTool == CreateMapStep2Tool.MAP_ERASE && activeArea != null) {
                val rect = mapAreaToScreenRect(activeArea, raster, raster.width, raster.height, fit)
                // 绘制一层绿色半透明填充层
                drawRect(Color(0x5539B54A), rect.topLeft, rect.size)
                // 绘制虚线框边界
                drawRect(
                    color = Color(0xFF3AB54A),
                    topLeft = rect.topLeft,
                    size = rect.size,
                    style = Stroke(
                        width = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f))
                    )
                )
            }

        }

        // 绘制机器人最新位置指示器，使用 ic_robot 图标
        if (bitmap != null && canvasSize.width > 0 && canvasSize.height > 0) {
            robotPose?.let { pose ->
                val fit = fitTransform(
                    Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                    raster.width,
                    raster.height,
                    zoom,
                    pan
                )
                val center = worldToScreen(
                    MapWorldPoint(pose.x, pose.y),
                    raster,
                    raster.width,
                    raster.height,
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
        
        // 5. 单独以 Compose 浮层组件的形式绘制当前活动选框的边缘把手，以便更精准、独立地处理高频滑动拖拽事件
        val image = bitmap
        val activeArea = mapEraseAreas.lastOrNull { it.id == activeAreaId }
        if (
            selectedTool == CreateMapStep2Tool.MAP_ERASE &&
            image != null &&
            activeArea != null &&
            canvasSize.width > 0 &&
            canvasSize.height > 0
        ) {
            val fit = fitTransform(
                Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
                raster.width,
                raster.height,
                zoom,
                pan
            )
            // 计算当前活动选框在当前屏幕投影下的 Rect 尺寸
            val rect = mapAreaToScreenRect(activeArea, raster, raster.width, raster.height, fit)
            val density = LocalDensity.current
            
            // 放置一个不可见的热区盒子覆盖整个选区范围，绑定 Drag 手势从而支持拖拽整个矩形框移动位置
            Box(
                modifier = Modifier
                    .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                    .size(
                        width = with(density) { rect.width.toDp() },
                        height = with(density) { rect.height.toDp() }
                    )
                    .pointerInput(activeArea.id, fit.scale) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            // 将拖动的手势像素位移反向换算为地图的栅格绝对像素位移，更新 activeArea 坐标
                            onMoveActiveAreaBy(
                                Offset(
                                    dragAmount.x / fit.scale,
                                    dragAmount.y / fit.scale
                                )
                            )
                        }
                    }
            )
            
            // 左上角：“红色打叉把手”，点击取消编辑并移除当前未确认的擦除区
            AreaHandle(
                symbol = "✕",
                color = Color(0xFFE53935),
                onClick = onRemoveArea,
                modifier = Modifier.offset {
                    IntOffset((rect.left - 16f).roundToInt(), (rect.top - 16f).roundToInt())
                }
            )
            
            // 右上角：“绿色打勾把手”，点击保存 confirmed 并固化该矩形擦除区域
            AreaHandle(
                symbol = "✓",
                color = Color(0xFF3AB54A),
                onClick = onConfirmArea,
                modifier = Modifier.offset {
                    IntOffset((rect.right - 16f).roundToInt(), (rect.top - 16f).roundToInt())
                }
            )
            
            // 右下角：“蓝色拉伸箭头把手”，绑定手势用于拖拽拉伸擦除矩形选框的尺寸
            AreaHandle(
                symbol = "↘",
                color = Color(0xFF2D9CDB),
                onClick = {},
                modifier = Modifier
                    .offset {
                        IntOffset((rect.right - 16f).roundToInt(), (rect.bottom - 16f).roundToInt())
                    }
                    .pointerInput(activeArea.id, zoom, pan, canvasSize) {
                        var screenPosition = rect.bottomRight
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            screenPosition += dragAmount
                            // 拖动过程中，实时计算右下角对应在地图栅格下的行/列像素坐标，回调通知调整边界
                            screenToMapPixel(
                                screenPosition,
                                raster,
                                raster.width,
                                raster.height,
                                canvasSize,
                                zoom,
                                pan
                            )?.let(onResizeActiveArea)
                        }
                    }
            )
        }
    }
}

/**
 * 擦除选框的角点操作按钮把手组件。
 */
@Composable
private fun AreaHandle(
    symbol: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(color)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

private data class MapFitTransform(val scale: Float, val offset: Offset)

/**
 * 计算将底图尺寸 [bitmapWidth] * [bitmapHeight] 叠加缩放比 [zoom] 与平移向量 [pan] 后的复合对齐参数。
 */
private fun fitTransform(
    size: Size,
    bitmapWidth: Int,
    bitmapHeight: Int,
    zoom: Float,
    pan: Offset
): MapFitTransform {
    val baseScale = min(size.width / bitmapWidth, size.height / bitmapHeight)
    val baseOffset = Offset(
        (size.width - bitmapWidth * baseScale) / 2f,
        (size.height - bitmapHeight * baseScale) / 2f
    )
    return MapFitTransform(
        scale = baseScale * zoom,
        offset = baseOffset * zoom + pan
    )
}

/**
 * 几何计算：将地图栅格绝对像素尺度下的擦除范围 [area]（保存了 left, top, right, bottom 像素列号），
 * 变换转换为当前屏幕视口 Canvas 下相对应的矩形物理区间 [Rect]。
 */
private fun mapAreaToScreenRect(
    area: CreateMapEraseArea,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
): Rect {
    val left = fit.offset.x + area.left * bitmapWidth / raster.width.toFloat() * fit.scale
    val top = fit.offset.y + area.top * bitmapHeight / raster.height.toFloat() * fit.scale
    val right = fit.offset.x + area.right * bitmapWidth / raster.width.toFloat() * fit.scale
    val bottom = fit.offset.y + area.bottom * bitmapHeight / raster.height.toFloat() * fit.scale
    return Rect(left, top, right, bottom)
}

/**
 * 核心坐标换算逻辑：
 * 将屏幕 Canvas 上的绝对像素触控点 [screen] 反算转化回原始地图栅格图像上的对应像素列行位置坐标。
 * 主要用于手势点击时在点击物理位置创建对应大小选区，以及拖动边界拉伸把手时对齐擦除框宽度和高度。
 */
private fun screenToMapPixel(
    screen: Offset,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    canvasSize: IntSize,
    zoom: Float,
    pan: Offset
): Offset? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val fit = fitTransform(
        Size(canvasSize.width.toFloat(), canvasSize.height.toFloat()),
        bitmapWidth,
        bitmapHeight,
        zoom,
        pan
    )
    // 逆算去除缩放和平移矩阵得到相对于 Bitmap 原始分辨率的坐标
    val bitmapPoint = (screen - fit.offset) / fit.scale
    // 边界安全防御，防止超出底图边界
    if (bitmapPoint.x !in 0f..bitmapWidth.toFloat() || bitmapPoint.y !in 0f..bitmapHeight.toFloat()) {
        return null
    }
    // 换算成地图原始尺寸下的像素位置
    return Offset(
        x = bitmapPoint.x * raster.width / bitmapWidth.toFloat(),
        y = bitmapPoint.y * raster.height / bitmapHeight.toFloat()
    )
}

/**
 * 视口边缘回弹限制与滑动阻尼边界控制。
 *
 * 防止用户在单指滑动地图平移时用力过度，把地图彻底滑到屏幕可视区域之外，导致无法移回。
 * 通过设置 `MAP_EDGE_MARGIN_PX` 裕量限制 X 与 Y 方向最大平移 Pan 范围，确保图的边缘始终有一块贴在屏幕边缘。
 */
private fun clampMapPan(
    pan: Offset,
    zoom: Float,
    viewportSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int
): Offset {
    val canvasWidth = viewportSize.width.toFloat()
    val canvasHeight = viewportSize.height.toFloat()
    if (canvasWidth <= 0f || canvasHeight <= 0f || bitmapWidth <= 0 || bitmapHeight <= 0) return pan

    val baseScale = min(canvasWidth / bitmapWidth, canvasHeight / bitmapHeight)
    val baseOffset = Offset(
        (canvasWidth - bitmapWidth * baseScale) / 2f,
        (canvasHeight - bitmapHeight * baseScale) / 2f
    )
    val imageWidth = bitmapWidth * baseScale * zoom
    val imageHeight = bitmapHeight * baseScale * zoom
    val minPanX: Float
    val maxPanX: Float
    val minPanY: Float
    val maxPanY: Float

    // 针对水平与垂直方向做边缘阻隔限制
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
        y = pan.y.coerceIn(min(minPanY, maxPanY), max(minPanY, maxPanY))
    )
}

/**
 * 转换物理世界坐标系（米）点到当前屏幕视口像素坐标系位置。
 */
private fun worldToScreen(
    world: MapWorldPoint,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: MapFitTransform
): Offset? {
    val edit = runCatching { MapCoordinateTransformer(raster).worldToEdit(world) }.getOrNull() ?: return null
    val bitmapX = edit.x * bitmapWidth / raster.width
    val bitmapY = edit.y * bitmapHeight / raster.height
    return fit.offset + Offset(bitmapX * fit.scale, bitmapY * fit.scale)
}

private const val DESIGN_WIDTH_DP = 960f
private const val DESIGN_HEIGHT_DP = 600f
private const val MIN_MAP_ZOOM = 0.5f
private const val MAX_MAP_ZOOM = 3f
private const val MAP_EDGE_MARGIN_PX = 32f

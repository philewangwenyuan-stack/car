package com.sinelynx.bricktransporter.feature.map.create.step4

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.map.create.mapBitmapSampleSize
import com.sinelynx.bricktransporter.feature.map.create.rememberMapBitmap
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardBottomBar
import com.sinelynx.bricktransporter.feature.map.create.component.CreateMapWizardTopBar
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRaster
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.MapCoordinateTransformer
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 步骤 4 无状态地图命名与保存主屏幕 (Screen)。
 *
 * 核心逻辑：
 * 1. 终期静态预览 [CreateMapFinalPreview]：展示已编辑的路网、区域和点位。
 * 2. 属性面板 [CreateMapMetadataPanel]：允许修改地图名称，楼层保持设备上传时的固定值。
 * 3. 底部底盘控制：提供“上一步”、“保存（进入提交中）”和“取消”按钮。
 */
@Composable
fun CreateMapStep4Screen(
    uiState: CreateMapStep4UiState,
    onMapNameChanged: (String) -> Unit,
    onCancelClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onSaveClick: () -> Unit,
    onEmergencyStopClick: () -> Unit,
    onConfirmCancel: () -> Unit,
    onConfirmEmergencyStop: () -> Unit,
    onDismissDialog: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val pageScale = min(maxWidth.value / DESIGN_WIDTH_DP, maxHeight.value / DESIGN_HEIGHT_DP)
        Box(
            Modifier
                .size(DESIGN_WIDTH_DP.dp, DESIGN_HEIGHT_DP.dp)
                .graphicsLayer(scaleX = pageScale, scaleY = pageScale)
                .clip(RoundedCornerShape(32.dp))
                .background(Color(0xFFE6E6E6)),
        ) {
            // 顶部条
            CreateMapWizardTopBar(
                currentStep = 3,
                onEmergencyStopClick = onEmergencyStopClick,
                modifier = Modifier.offset(24.dp, 12.dp).size(912.dp, 42.dp),
            )
            uiState.draft?.let { draft ->
                // 左侧静态只读预览画布
                CreateMapFinalPreview(
                    draft = draft,
                    modifier = Modifier.offset(24.dp, 70.dp).size(560.dp, 426.dp),
                )
            } ?: Box(
                Modifier.offset(24.dp, 70.dp).size(560.dp, 426.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Color(0xFFF6F8FB)),
                contentAlignment = Alignment.Center,
            ) {
                Text(uiState.loadError ?: "地图数据加载失败", color = Color(0xFF6D737D), fontSize = 16.sp)
            }
            
            // 右侧关联元数据表单卡片
            CreateMapMetadataPanel(
                uiState = uiState,
                onMapNameChanged = onMapNameChanged,
                modifier = Modifier.offset(600.dp, 68.dp).size(336.dp, 428.dp),
            )
            
            // 底部操作按钮。只有 canSave 时保存按钮才可用
            CreateMapWizardBottomBar(
                onCancelClick = onCancelClick,
                onPreviousClick = onPreviousClick,
                onNextClick = onSaveClick,
                nextText = if (uiState.isSaving) "保存中" else "保存",
                nextEnabled = uiState.canSave,
                modifier = Modifier.offset(24.dp, 520.dp).size(912.dp, 56.dp),
            )
        }
    }
    when (uiState.pendingDialog) {
        CreateMapStep4Dialog.ConfirmCancel -> ConfirmOverlayDialog(
            title = "取消编辑？",
            message = "取消后将放弃未保存的编辑并返回云端地图管理。",
            confirmText = "确认取消",
            cancelText = "继续保存",
            onConfirm = onConfirmCancel,
            onCancel = onDismissDialog,
        )
        CreateMapStep4Dialog.ConfirmEmergencyStop -> ConfirmOverlayDialog(
            title = "确认紧急制动？",
            message = "车辆将立即停止运行，请确认周围环境安全。",
            confirmText = "确认制动",
            cancelText = "取消",
            onConfirm = onConfirmEmergencyStop,
            onCancel = onDismissDialog,
        )
        null -> Unit
    }
}

@Composable
private fun CreateMapMetadataPanel(
    uiState: CreateMapStep4UiState,
    onMapNameChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.shadow(4.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFEFEFF)).border(2.dp, Color.White, RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Text("保存地图", color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14000000)))
        Spacer(Modifier.height(15.dp))
        MetadataRow("地图名称") {
            Column {
                BasicTextField(
                    value = uiState.mapName,
                    onValueChange = onMapNameChanged,
                    singleLine = true,
                    textStyle = TextStyle(Color(0xFF202937), fontSize = 14.sp),
                    modifier = Modifier.size(216.dp, 40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background( Color.White)
                        .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    decorationBox = { input ->
                        if (uiState.mapName.isEmpty()) Text("请输入地图名称", color = Color(0xFF9DA3AF), fontSize = 14.sp)
                        input()
                    },
                )
                uiState.nameError?.let {
                    Text(it, color = Color(0xFFE52A2A), fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        Spacer(Modifier.height(if (uiState.nameError == null) 24.dp else 10.dp))
        MetadataRow("楼层") {
            Box(
                modifier = Modifier.size(216.dp, 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFF5F6F8))
                    .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = uiState.floorDisplayName,
                    color = Color(0xFF6D737D),
                    fontSize = 14.sp,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            "楼层由建图时的选择确定，保存时不可修改",
            color = Color(0xFF9DA3AF),
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun MetadataRow(label: String, content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Text(label, color = Color(0xFF6D737D), fontSize = 14.sp, modifier = Modifier.width(72.dp).padding(top = 11.dp))
        content()
    }
}

@Composable
private fun CreateMapFinalPreview(
    draft: CreateMapDraft,
    modifier: Modifier = Modifier,
) {
    val raster = draft.raster
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val sampleSize = mapBitmapSampleSize(raster.width, raster.height, canvasSize.width, canvasSize.height)
    val bitmap = rememberMapBitmap(raster.bytes, sampleSize)
    Box(modifier.shadow(2.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(Color(0xFFB6C0CC))) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { canvasSize = it }) {
            val image = bitmap ?: return@Canvas
            val fit = finalFit(size, raster.width, raster.height)
            drawImage(
                image,
                dstOffset = IntOffset(fit.offset.x.roundToInt(), fit.offset.y.roundToInt()),
                dstSize = IntSize((raster.width * fit.scale).roundToInt(), (raster.height * fit.scale).roundToInt()),
            )
            draft.mapClearRegions.forEach { drawFinalClearRegion(it, raster, raster.width, raster.height, fit) }
            draft.roadPolygon.toFinalPath(raster, raster.width, raster.height, fit)?.let { path ->
                drawPath(path, Color(0x5533C461))
                drawPath(path, Color(0xFF33C461), style = Stroke(1.5f))
            }
            draft.controlRegions.forEach { drawFinalRegion(it, raster, raster.width, raster.height, fit) }
            draft.recordedPoints.forEach { point ->
                val center = finalWorldToScreen(MapWorldPoint(point.pose.x, point.pose.y), raster, raster.width, raster.height, fit)
                drawCircle(point.type.finalMarkerColor(), 6f, center)
                drawCircle(Color(0xFF202937), 6f, center, style = Stroke(1.2f))
            }
        }

        //FinalLegend(Modifier.offset(20.dp, 314.dp))
    }
}

@Composable
private fun FinalLegend(modifier: Modifier) {
    Column(
        modifier.size(104.dp, 110.dp).shadow(6.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF6F8FB)).border(1.dp, Color(0xFFE3E3E3), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
        Box(Modifier.size(14.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.Black, fontSize = 14.sp)
    }
}

private data class FinalFit(val scale: Float, val offset: Offset)

private fun finalFit(size: Size, width: Int, height: Int): FinalFit {
    val scale = min(size.width / width, size.height / height)
    return FinalFit(scale, Offset((size.width - width * scale) / 2f, (size.height - height * scale) / 2f))
}

private fun finalWorldToScreen(
    world: MapWorldPoint,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: FinalFit,
): Offset {
    val edit = MapCoordinateTransformer(raster).worldToEdit(world)
    val bitmapX = edit.x * bitmapWidth / raster.width
    val bitmapY = edit.y * bitmapHeight / raster.height
    return fit.offset + Offset(bitmapX * fit.scale, bitmapY * fit.scale)
}

private fun List<MapWorldPoint>.toFinalPath(
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: FinalFit,
): Path? {
    if (size < 3) return null
    val screen = map { finalWorldToScreen(it, raster, bitmapWidth, bitmapHeight, fit) }
    return Path().apply {
        moveTo(screen.first().x, screen.first().y)
        screen.drop(1).forEach { lineTo(it.x, it.y) }
        close()
    }
}

private fun DrawScope.drawFinalClearRegion(
    region: CreateMapClearRegion,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: FinalFit,
) {
    if (region.points.size >= 3) {
        val screenPoints = region.points.map { finalWorldToScreen(it, raster, bitmapWidth, bitmapHeight, fit) }
        val path = Path().apply {
            moveTo(screenPoints.first().x, screenPoints.first().y)
            screenPoints.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, Color.White)
    }
}

private fun DrawScope.drawFinalRegion(
    region: CreateMapControlRegion,
    raster: CreateMapRaster,
    bitmapWidth: Int,
    bitmapHeight: Int,
    fit: FinalFit,
) {
    val color = when (region.type) {
        CreateMapRegionType.FORBIDDEN -> Color(0x99E52A2A)
        CreateMapRegionType.SLOW -> Color(0x88FFC107)
        CreateMapRegionType.ONE_WAY -> Color(0x884A90E2)
    }
    when (region.shape) {
        CreateMapRegionShape.RECTANGLE -> region.rectangle?.let { rectangle ->
            val center = finalWorldToScreen(rectangle.center, raster, bitmapWidth, bitmapHeight, fit)
            val pixelsPerMeter = bitmapWidth / raster.geo.mapWidth.toFloat() / raster.geo.resolution * fit.scale
            val regionSize = Size(rectangle.widthM * pixelsPerMeter, rectangle.heightM * pixelsPerMeter)
            rotate(-(rectangle.rotationDeg - raster.geo.headingDeg), center) {
                drawRect(color, center - Offset(regionSize.width / 2f, regionSize.height / 2f), regionSize)
                drawRect(color.copy(alpha = 1f), center - Offset(regionSize.width / 2f, regionSize.height / 2f), regionSize, style = Stroke(1.5f))
                if (region.type == CreateMapRegionType.ONE_WAY) drawOneWayArrow(center, regionSize.width, region.oneWayForward)
            }
        }
        CreateMapRegionShape.CIRCLE -> region.circle?.let { circle ->
            val center = finalWorldToScreen(circle.center, raster, bitmapWidth, bitmapHeight, fit)
            val pixelsPerMeter = bitmapWidth / raster.geo.mapWidth.toFloat() / raster.geo.resolution * fit.scale
            drawCircle(color, circle.radiusM * pixelsPerMeter, center)
            drawCircle(color.copy(alpha = 1f), circle.radiusM * pixelsPerMeter, center, style = Stroke(1.5f))
        }
        CreateMapRegionShape.POLYGON -> {}
    }
}

private fun DrawScope.drawOneWayArrow(center: Offset, width: Float, forward: Boolean) {
    val direction = if (forward) 1f else -1f
    val half = (width * 0.28f).coerceAtLeast(10f)
    val start = center - Offset(half * direction, 0f)
    val end = center + Offset(half * direction, 0f)
    drawLine(Color(0xFF1677D2), start, end, strokeWidth = 3f)
    val arrow = Path().apply {
        moveTo(end.x, end.y)
        lineTo(end.x - 8f * direction, end.y - 6f)
        lineTo(end.x - 8f * direction, end.y + 6f)
        close()
    }
    drawPath(arrow, Color(0xFF1677D2))
}

private fun CreateMapPointType.finalMarkerColor(): Color = when (this) {
    CreateMapPointType.BRICK_PICKUP -> Color(0xFF00A0E9)
    CreateMapPointType.BRICK_DROPOFF -> Color(0xFF00C853)
    CreateMapPointType.ELEVATOR -> Color(0xFFFFB619)
    CreateMapPointType.ELEVATOR_EXIT -> Color(0xFF8B5CF6)
    CreateMapPointType.WAYPOINT -> Color(0xFF0891B2)
    CreateMapPointType.PARKING -> Color(0xFFE52A2A)
}

private const val DESIGN_WIDTH_DP = 960f
private const val DESIGN_HEIGHT_DP = 600f

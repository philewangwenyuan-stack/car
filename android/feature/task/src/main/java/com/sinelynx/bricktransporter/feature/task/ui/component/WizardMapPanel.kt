package com.sinelynx.bricktransporter.feature.task.ui.component

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.task.R
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardUiState

// 左侧常驻栅格地图面板
@Composable
internal fun WizardMapPanel(
    uiState: NewTaskWizardUiState,
    onRegionSelect: (String) -> Unit,
    regionSelectionEnabled: Boolean = true,
) {
    var regionDropdownExpanded by remember { mutableStateOf(false) }
    val currentRegionName = uiState.regionOptions
        .find { it.id == uiState.selectedRegionId }
        ?.pathName
        ?: "请选择项目区域"

    val mapBitmap = remember(uiState.mapPreviewBytes) {
        uiState.mapPreviewBytes?.let {
            runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFFF6F8FB))
            .border(2.dp, Color.White, RoundedCornerShape(24.dp))
    ) {
        // 画布绘制
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            val canvasW = size.width
            val canvasH = size.height
            var mapScale = 1f
            var mapOffsetX = 0f
            var mapOffsetY = 0f
            var bitmapW = 0f
            var bitmapH = 0f

            if (mapBitmap != null) {
                // 绘制真实的栅格图片
                bitmapW = mapBitmap.width.toFloat()
                bitmapH = mapBitmap.height.toFloat()
                mapScale = Math.min(canvasW / bitmapW, canvasH / bitmapH)
                val fitW = bitmapW * mapScale
                val fitH = bitmapH * mapScale
                mapOffsetX = (canvasW - fitW) / 2f
                mapOffsetY = (canvasH - fitH) / 2f

                drawContext.canvas.nativeCanvas.drawBitmap(
                    mapBitmap,
                    null,
                    android.graphics.RectF(mapOffsetX, mapOffsetY, mapOffsetX + fitW, mapOffsetY + fitH),
                    null
                )
            } else {
                // 无底图时绘制标准网格背景线
                drawRect(Color.White)

                val gridSize = 30f
                val strokeColor = Color(0xFFF1F5F9)
                for (x in 0..(canvasW / gridSize).toInt()) {
                    drawLine(strokeColor, Offset(x * gridSize, 0f), Offset(x * gridSize, canvasH))
                }
                for (y in 0..(canvasH / gridSize).toInt()) {
                    drawLine(strokeColor, Offset(0f, y * gridSize), Offset(canvasW, y * gridSize))
                }
            }

            val currentMap = uiState.currentMap

            // 分离擦除区与控制区域
            val eraseRegions = uiState.currentControlRegions.filter { it.type.contains("erase", ignoreCase = true) }
            val controlRegions = uiState.currentControlRegions.filter { !it.type.contains("erase", ignoreCase = true) }

            // Layer 1: 绘制擦除区 (纯白色多边形，无边框)
            if (currentMap != null && bitmapW > 0f && bitmapH > 0f) {
                eraseRegions.forEach { region ->
                    if (region.points.size >= 3) {
                        val erasePath = Path().apply {
                            val first = worldToCanvasOffset(
                                region.points.first().x, region.points.first().y,
                                currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                            )
                            moveTo(first.x, first.y)
                            region.points.drop(1).forEach { pt ->
                                val off = worldToCanvasOffset(
                                    pt.x, pt.y,
                                    currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                                )
                                lineTo(off.x, off.y)
                            }
                            close()
                        }
                        drawPath(erasePath, Color.White)
                    }
                }
            }

            // Layer 2: 绘制路网 (Road Network) 多边形
            uiState.currentRoadNetwork?.let { roadNetwork ->
                if (currentMap != null && bitmapW > 0f && bitmapH > 0f && roadNetwork.points.size >= 3) {
                    val roadPath = Path().apply {
                        val first = worldToCanvasOffset(
                            roadNetwork.points.first().x, roadNetwork.points.first().y,
                            currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                        )
                        moveTo(first.x, first.y)
                        roadNetwork.points.drop(1).forEach { pt ->
                            val off = worldToCanvasOffset(
                                pt.x, pt.y,
                                currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                            )
                            lineTo(off.x, off.y)
                        }
                        close()
                    }
                    drawPath(roadPath, Color(0x5533C461))
                    drawPath(roadPath, Color(0xFF33C461), style = Stroke(width = 1.5f))
                }
            }

            // Layer 3: 绘制控制区域 / 禁区 (Control Regions)
            if (currentMap != null && bitmapW > 0f && bitmapH > 0f) {
                controlRegions.forEach { region ->
                    val regionColor = when {
                        region.type.contains("forbidden", ignoreCase = true) || region.type.contains("obstacle", ignoreCase = true) -> Color(0x99E52A2A) // 禁区红色
                        region.type.contains("slow", ignoreCase = true) || region.type.contains("slowdown", ignoreCase = true) -> Color(0x88FFC107)      // 减速区黄/橙色
                        region.type.contains("one_way", ignoreCase = true) || region.type.contains("oneWay", ignoreCase = true) -> Color(0x884A90E2)   // 单向区蓝色
                        else -> Color(0x8894A3B8)
                    }

                    if (region.points.size >= 3) {
                        val regionPath = Path().apply {
                            val first = worldToCanvasOffset(
                                region.points.first().x, region.points.first().y,
                                currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                            )
                            moveTo(first.x, first.y)
                            region.points.drop(1).forEach { pt ->
                                val off = worldToCanvasOffset(
                                    pt.x, pt.y,
                                    currentMap, bitmapW, bitmapH, mapScale, mapOffsetX, mapOffsetY
                                )
                                lineTo(off.x, off.y)
                            }
                            close()
                        }
                        drawPath(regionPath, regionColor)
                        drawPath(regionPath, regionColor.copy(alpha = 1f), style = Stroke(width = 1.5f))
                    }
                }
            }

            // 绘制点位 (基础颜色依点位类型：装货蓝 0xFF00A0E9、卸货绿 0xFF00C853、泊车红 0xFFE52A2A；选中态增加外环)
            uiState.mapPoints.forEach { pt ->
                val isStart = pt.id == uiState.startPointId
                val isDest = uiState.destPoints.any { it.pointId == pt.id }
                val isSelected = isStart || isDest

                val baseColor = when (pt.type) {
                    "loading", "BRICK_PICKUP" -> Color(0xFF00A0E9)   // 装货点蓝色
                    "unloading", "BRICK_DROPOFF" -> Color(0xFF00C853) // 卸货点绿色
                    "elevator", "ELEVATOR" -> Color(0xFFFFB619)     // 电梯点黄色
                    "parking", "PARKING" -> Color(0xFFE52A2A)       // 泊车点红色
                    else -> Color(0xFF94A3B8)                         // 默认灰色
                }
                val dotRadius = if (isSelected) 10f else 6f
                val center = Offset(
                    x = mapOffsetX + pt.previewX * mapScale,
                    y = mapOffsetY + pt.previewY * mapScale,
                )

                // 绘制选中高亮外环
                if (isSelected) {
                    drawCircle(
                        color = baseColor.copy(alpha = 0.25f),
                        radius = dotRadius * 2.2f,
                        center = center
                    )
                }

                // 绘制圆心
                drawCircle(
                    color = baseColor,
                    radius = dotRadius,
                    center = center
                )

                // 绘制点位文字标签
                drawContext.canvas.nativeCanvas.drawText(
                    pt.name,
                    center.x - 10f,
                    center.y - 15f,
                    android.graphics.Paint().apply {
                        isAntiAlias = true
                        textSize = 13.sp.toPx()
                        color = android.graphics.Color.rgb(30, 41, 59)
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }
                )
            }
        }

        // 左上角项目区域下拉组件
        Box(
            modifier = Modifier
                .padding(16.dp)
                .width(260.dp)
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(10.dp))
                .clickable(enabled = regionSelectionEnabled) { regionDropdownExpanded = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentRegionName,
                    color = Color(0xFF202937),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                    contentDescription = "选择项目区域",
                    tint = if (regionSelectionEnabled) Color(0xFF94A3B8) else Color(0xFFD1D5DB),
                    modifier = Modifier.size(12.dp),
                )
            }

            CustomDropdownMenu(
                expanded = regionDropdownExpanded && regionSelectionEnabled,
                onDismissRequest = { regionDropdownExpanded = false },
                modifier = Modifier.width(260.dp)
            ) {
                for (region in uiState.regionOptions) {
                    CustomDropdownMenuItem(
                        text = region.pathName,
                        onClick = {
                            onRegionSelect(region.id)
                            regionDropdownExpanded = false
                        }
                    )
                }
            }
        }



        // 加载动画
        if (uiState.isMapPreviewLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x80F6F8FB)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color(0xFF00A0E9))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = "加载底图与点位中...", color = Color(0xFF94A3B8), fontSize = 14.sp)
                }
            }
        }
    }
}

private fun worldToCanvasOffset(
    worldX: Double,
    worldY: Double,
    map: com.sinelynx.bricktransporter.core.model.local.LocalMap,
    bitmapW: Float,
    bitmapH: Float,
    mapScale: Float,
    mapOffsetX: Float,
    mapOffsetY: Float
): Offset {
    if (map.resolution <= 0.0 || map.gridWidth <= 0 || map.gridHeight <= 0) return Offset.Zero
    val gridX = (worldX - map.originX) / map.resolution
    val gridY = map.gridHeight - (worldY - map.originY) / map.resolution
    val bitmapX = (gridX * bitmapW / map.gridWidth).toFloat()
    val bitmapY = (gridY * bitmapH / map.gridHeight).toFloat()
    return Offset(mapOffsetX + bitmapX * mapScale, mapOffsetY + bitmapY * mapScale)
}

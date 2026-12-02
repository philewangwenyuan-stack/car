package com.sinelynx.bricktransporter.feature.task.ui.component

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.sinelynx.bricktransporter.feature.task.viewmodel.resolveTaskParkingPoints
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardUiState
import com.sinelynx.bricktransporter.feature.task.viewmodel.PointItem

private val PreviewLabelColor = Color(0xFF6D737D)
private val PreviewTextColor = Color(0xFF202937)
private val PreviewFieldColor = Color(0xFFF3F4F6)
private val PreviewFieldShape = RoundedCornerShape(8.dp)

// ------------------- 第三步配置面板 -------------------
@Composable
internal fun StepTotalPreviewPanel(
    uiState: NewTaskWizardUiState,
    onUpdateTaskName: (String) -> Unit,
    getPointsForMap: (String) -> List<PointItem>
) {
    val selectedStartPoint = uiState.pointsByMapId[uiState.startMapId]
        .orEmpty()
        .find { it.id == uiState.startPointId }

    val bindings = remember(uiState) {
        resolveTaskParkingPoints(uiState, requireExitPoints = true).getOrDefault(emptyList()).associateBy { it.mapId }
    }
    var showCabinDetails by remember { mutableStateOf(false) }
    fun point(mapId: String, id: String): String {
        val item = uiState.pointsByMapId[mapId].orEmpty().firstOrNull { it.id == id }
        return item?.let { "${it.mapName} · ${it.name}" } ?: id
    }
    fun waypoint(mapId: String, id: String, stops: List<String>): String =
        point(mapId, id) + if (id in stops) "（定姿停车）" else "（经过）"
    fun route(from: PointItem, to: PointItem, ids: List<String>, stops: List<String>): String = buildList {
        add(point(from.mapId, from.id))
        addAll(ids.filter { id -> uiState.pointsByMapId[from.mapId].orEmpty().any { it.id == id } }
            .map { waypoint(from.mapId, it, stops) })
        val source = bindings[from.mapId]
        val target = bindings[to.mapId]
        if (from.mapId != to.mapId && source != null && target != null) {
            add(point(from.mapId, source.pointId))
            add(point(from.mapId, source.elevatorPointId))
            add("乘梯 ${source.elevatorDeviceCode} → ${to.mapName}")
            if (showCabinDetails) add("轿厢内定位 · ${point(to.mapId, target.elevatorPointId)}")
            add(point(to.mapId, target.exitPointId))
            addAll(ids.filter { id -> uiState.pointsByMapId[to.mapId].orEmpty().any { it.id == id } }
                .map { waypoint(to.mapId, it, stops) })
        }
        add(point(to.mapId, to.id))
    }.joinToString(" → ")

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 24.dp)
        ) {
            Text(
                text = "总览",
                color = PreviewTextColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterStart)
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0xFFE6E6E6))
                    .align(Alignment.BottomCenter)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            PreviewRow(label = "任务名称", height = 40.dp) {
                BasicTextField(
                    value = uiState.taskName,
                    onValueChange = onUpdateTaskName,
                    modifier = Modifier
                        .width(216.dp)
                        .height(40.dp)
                        .clip(PreviewFieldShape)
                        .border(1.dp, Color(0xFFE6E6E6), PreviewFieldShape)
                        .background(Color.White)
                        .padding(horizontal = 16.dp),
                    singleLine = true,
                    textStyle = TextStyle(
                        color = PreviewTextColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    cursorBrush = SolidColor(Color(0xFF00A0E9)),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (uiState.taskName.isEmpty()) {
                                Text(
                                    text = "请输入任务别名",
                                    color = PreviewLabelColor,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            innerTextField()
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            PreviewRow(label = "装货点", height = 36.dp) {
                PreviewInfoBox(
                    text = selectedStartPoint?.name.orEmpty(),
                    modifier = Modifier.width(216.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                PreviewLabel(text = "卸货点", modifier = Modifier.height(36.dp))

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    uiState.destPoints.forEach { config ->
                        val point = getPointsForMap(config.mapId).find { it.id == config.pointId }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PreviewInfoBox(
                                text = point?.name.orEmpty(),
                                modifier = Modifier.width(145.dp)
                            )
                            PreviewInfoBox(
                                text = "${config.count} 趟",
                                modifier = Modifier.width(64.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (uiState.isCrossFloor) {
                Text(if (showCabinDetails) "收起换层定位步骤" else "展开换层定位步骤",
                    modifier = Modifier.clickable { showCabinDetails = !showCabinDetails }.padding(vertical = 8.dp),
                    color = Color(0xFF006DA8), fontSize = 13.sp)
            }
            if (selectedStartPoint != null) {
                uiState.destPoints.forEach { config ->
                    val destination = getPointsForMap(config.mapId).firstOrNull { it.id == config.pointId }
                        ?: return@forEach
                    Text("去程  ${route(selectedStartPoint, destination, config.outboundWaypointIds, config.outboundStopWaypointIds)}",
                        color = PreviewTextColor, fontSize = 13.sp)
                    Text("返程  ${route(destination, selectedStartPoint, config.returnWaypointIds, config.returnStopWaypointIds)}",
                        color = PreviewTextColor, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            uiState.submissionError?.let { message ->
                Text(text = message, color = Color(0xFFD82B2A), fontSize = 12.sp)
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun PreviewRow(
    label: String,
    height: androidx.compose.ui.unit.Dp,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PreviewLabel(text = label, modifier = Modifier.height(height))
        content()
    }
}

@Composable
private fun PreviewLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.width(72.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = text,
            color = PreviewLabelColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun PreviewInfoBox(
    text: String,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start
) {
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(PreviewFieldShape)
            .background(PreviewFieldColor)
            .padding(horizontal = 16.dp),
        contentAlignment = if (textAlign == TextAlign.Center) Alignment.Center else Alignment.CenterStart
    ) {
        Text(
            text = text,
            color = PreviewTextColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = textAlign,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

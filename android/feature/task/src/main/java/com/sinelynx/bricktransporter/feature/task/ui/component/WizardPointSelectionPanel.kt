package com.sinelynx.bricktransporter.feature.task.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.task.R
import com.sinelynx.bricktransporter.feature.task.viewmodel.DestPointConfig
import com.sinelynx.bricktransporter.feature.task.viewmodel.MapListItem
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardUiState
import com.sinelynx.bricktransporter.feature.task.viewmodel.PointItem

// ------------------- 第一步配置面板 -------------------
@Composable
internal fun StepSelectPointsPanel(
    uiState: NewTaskWizardUiState,
    onStartPointSelect: (String?) -> Unit,
    onAddDestPoint: () -> Unit,
    onRemoveDestPoint: (String) -> Unit,
    onUpdateDestConfig: (String, String, String, Int) -> Unit,
    onUpdateWaypoints: (String, Boolean, List<String>, List<String>) -> Unit,
    getPointsForMap: (String) -> List<PointItem>
) {
    var startPointExpanded by remember { mutableStateOf(false) }
    var buttonWidth by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    val selectedStartPt = uiState.availablePoints.find { it.id == uiState.startPointId }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "选择点位",
            color = Color(0xFF202937),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14000000)))
        Spacer(Modifier.height(15.dp))
        // 装货点选择
        Text(
            text = "装货点",
            color = Color(0xFF6D737D),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, Color(0xFFC4C4C4), RoundedCornerShape(8.dp))
                .clickable { startPointExpanded = true }
                .onGloballyPositioned { coordinates ->
                    buttonWidth = with(density) { coordinates.size.width.toDp() }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selectedStartPt?.name ?: "请选择装货点",
                    color = if (selectedStartPt != null) Color(0xFF202937) else Color(0xFF9DA3AF),
                    fontSize = 14.sp
                )
                Icon(
                    painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                    contentDescription = null,
                    tint = Color(0xFF9DA3AF),
                    modifier = Modifier.size(12.dp)
                )
            }

            CustomDropdownMenu(
                expanded = startPointExpanded,
                onDismissRequest = { startPointExpanded = false },
                modifier = Modifier.width(buttonWidth)
            ) {
                for (pt in uiState.availablePoints) {
                    CustomDropdownMenuItem(
                        text = pt.name,
                        onClick = {
                            onStartPointSelect(pt.id)
                            startPointExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // 卸货点配置行 (支持横向/纵向滚动)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "卸货点",
                color = Color(0xFF6D737D),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )

            // 蓝色 + 按钮
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF00A0E9))
                    .clickable { onAddDestPoint() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "新增卸货点",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(uiState.destPoints, key = { it.id }) { config ->
                Column {
                    DestPointConfigRow(
                        config = config,
                        maps = uiState.maps,
                        onDelete = { onRemoveDestPoint(config.id) },
                        onUpdate = { mapId, pointId, count ->
                            onUpdateDestConfig(config.id, mapId, pointId, count)
                        },
                        getPointsForMap = getPointsForMap
                    )
                    val startMapId = uiState.startMapId
                    if (startMapId != null && config.pointId.isNotBlank()) {
                        WaypointEditor("去程", listOf(startMapId, config.mapId), uiState,
                            config.outboundWaypointIds, config.outboundStopWaypointIds) { ids, stops ->
                            onUpdateWaypoints(config.id, false, ids, stops)
                        }
                        WaypointEditor("返程", listOf(config.mapId, startMapId), uiState,
                            config.returnWaypointIds, config.returnStopWaypointIds) { ids, stops ->
                            onUpdateWaypoints(config.id, true, ids, stops)
                        }
                    }
                }
            }
        }
    }
}

// 卸货点单行配置组件
@Composable
private fun DestPointConfigRow(
    config: DestPointConfig,
    maps: List<MapListItem>,
    onDelete: () -> Unit,
    onUpdate: (String, String, Int) -> Unit,
    getPointsForMap: (String) -> List<PointItem>
) {
    var mapExpanded by remember { mutableStateOf(false) }
    var pointExpanded by remember { mutableStateOf(false) }
    var countExpanded by remember { mutableStateOf(false) }

    val currentMapName = maps.find { it.mapId == config.mapId }?.mapName ?: "选择地图"
    val availablePoints = getPointsForMap(config.mapId)
    val currentPointName = availablePoints.find { it.id == config.pointId }?.name ?: "选择点位"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. 选择楼层地图下拉框 (100dp)
        Box(
            modifier = Modifier
                .width(82.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, Color(0xFFC4C4C4), RoundedCornerShape(8.dp))
                .clickable { mapExpanded = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentMapName,
                    color = if (config.mapId.isNotBlank()) Color(0xFF202937) else Color(0xFF9DA3AF),
                    fontSize = 12.sp,
                    maxLines = 1
                )
                Icon(
                    painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                    contentDescription = null,
                    tint = Color(0xFF9DA3AF),
                    modifier = Modifier.size(12.dp)
                )
            }

            CustomDropdownMenu(
                expanded = mapExpanded,
                onDismissRequest = { mapExpanded = false },
                modifier = Modifier.width(82.dp)
            ) {
                for (map in maps) {
                    CustomDropdownMenuItem(
                        text = map.mapName,
                        onClick = {
                            onUpdate(map.mapId, "", config.count)
                            mapExpanded = false
                        }
                    )
                }
            }
        }

        // 2. 选择点位下拉框 (80dp)
        Box(
            modifier = Modifier
                .width(70.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, Color(0xFFC4C4C4), RoundedCornerShape(8.dp))
                .clickable { if (config.mapId.isNotBlank()) pointExpanded = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentPointName,
                    color = if (config.pointId.isNotBlank()) Color(0xFF202937) else Color(0xFF9DA3AF),
                    fontSize = 12.sp,
                    maxLines = 1
                )
                Icon(
                    painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                    contentDescription = null,
                    tint = Color(0xFF9DA3AF),
                    modifier = Modifier.size(12.dp)
                )
            }

            CustomDropdownMenu(
                expanded = pointExpanded,
                onDismissRequest = { pointExpanded = false },
                modifier = Modifier.width(70.dp)
            ) {
                for (pt in availablePoints) {
                    CustomDropdownMenuItem(
                        text = pt.name,
                        onClick = {
                            onUpdate(config.mapId, pt.id, config.count)
                            pointExpanded = false
                        }
                    )
                }
            }
        }

        // 3. 配送趟数
        Box(
            modifier = Modifier
                .width(84.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, Color(0xFFC4C4C4), RoundedCornerShape(8.dp))
                .clickable { countExpanded = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "配送 ${config.count} 趟",
                    color = Color(0xFF202937),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                    contentDescription = null,
                    tint = Color(0xFF9DA3AF),
                    modifier = Modifier.size(12.dp)
                )
            }

            CustomDropdownMenu(
                expanded = countExpanded,
                onDismissRequest = { countExpanded = false },
                modifier = Modifier.width(60.dp)
            ) {
                for (i in 1..9) {
                    CustomDropdownMenuItem(
                        text = "$i 趟",
                        onClick = {
                            onUpdate(config.mapId, config.pointId, i)
                            countExpanded = false
                        }
                    )
                }
            }
        }

        // 4. 删除按钮
        Box(
            modifier = Modifier
                .size(24.dp)
                .clickable { onDelete() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "删除行",
                tint = Color(0xFF9DA3AF),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun WaypointEditor(
    label: String,
    mapIds: List<String>,
    state: NewTaskWizardUiState,
    selectedIds: List<String>,
    stopIds: List<String>,
    onChange: (List<String>, List<String>) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val candidates = mapIds.distinct().flatMap { mapId ->
        state.pointsByMapId[mapId].orEmpty().filter { it.type == "waypoint" }
    }
    Column {
        Box {
            TextButton(onClick = { expanded = true }, enabled = candidates.any { it.id !in selectedIds }) {
                Text("$label ＋途经点")
            }
            CustomDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                candidates.filter { it.id !in selectedIds }.forEach { point ->
                    CustomDropdownMenuItem(text = "${point.mapName} · ${point.name}", onClick = {
                        val added = selectedIds + point.id
                        onChange(added.sortedBy { id ->
                            mapIds.indexOf(candidates.firstOrNull { it.id == id }?.mapId)
                        }, stopIds)
                        expanded = false
                    })
                }
            }
        }
        selectedIds.forEachIndexed { index, id ->
            val point = candidates.firstOrNull { it.id == id }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1}. ${point?.mapName.orEmpty()} · ${point?.name ?: id}",
                    modifier = Modifier.weight(1f), fontSize = 12.sp)
                TextButton(onClick = {
                    onChange(selectedIds, if (id in stopIds) stopIds - id else stopIds + id)
                }) {
                    Text(if (id in stopIds) "定姿停车" else "经过", fontSize = 12.sp)
                }
                if (index > 0 && point?.mapId == candidates.firstOrNull { it.id == selectedIds[index - 1] }?.mapId) {
                    Text("上移", modifier = Modifier.clickable {
                        onChange(selectedIds.toMutableList().apply { add(index - 1, removeAt(index)) }, stopIds)
                    }.padding(8.dp), fontSize = 12.sp)
                }
                Text("移除", modifier = Modifier.clickable { onChange(selectedIds - id, stopIds - id) }.padding(8.dp),
                    fontSize = 12.sp)
            }
        }
    }
}

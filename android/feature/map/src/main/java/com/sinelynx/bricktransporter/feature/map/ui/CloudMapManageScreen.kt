package com.sinelynx.bricktransporter.feature.map.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.data.filedata.ProjectFileSyncMode
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapManageUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeListItem
import java.io.File

@Composable
fun CloudMapManageScreen(
    uiState: CloudMapManageUiState,
    onFloorSelect: (String) -> Unit,
    onEnter: () -> Unit,
    onEditMap: (String, String, String?) -> Unit,
    onDeleteMap: (String) -> Unit,
    onShowSyncDialog: () -> Unit,
    onDismissSyncDialog: () -> Unit,
    onSyncModeSelect: (ProjectFileSyncMode) -> Unit,
    onConfirmSync: () -> Unit,
    isAdmin: Boolean,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        onEnter()
        onDispose { }
    }
    var pendingDeleteMap by remember { mutableStateOf<MapHomeListItem?>(null) }

    Row(
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        CloudProjectTreePanel(
            projectTree = uiState.projectTree,
            selectedFloorId = uiState.selectedFloorId,
            onFloorSelect = onFloorSelect,
        )
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "云端地图",
                    color = Color(0xFF202937),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("cloud_manage_title"),
                )
                CloudSyncTextButton(
                    isSyncing = uiState.isSyncing,
                    onClick = onShowSyncDialog,
                )
            }
            Spacer(Modifier.height(24.dp))
            when {
                uiState.isLoading -> CloudManageLoading(Modifier.weight(1f))
                uiState.visibleMaps.isEmpty() -> CloudManageEmpty(Modifier.weight(1f))
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(uiState.visibleMaps, key = MapHomeListItem::mapId) { map ->
                        CloudManageMapRow(
                            map = map,
                            isAdmin = isAdmin,
                            isDeleting = uiState.deletingMapId == map.mapId,
                            actionsEnabled = uiState.deletingMapId == null && !uiState.isSyncing,
                            onEditClick = { onEditMap(map.mapId, map.mapName, map.floorId) },
                            onDeleteClick = { pendingDeleteMap = map },
                        )
                    }
                }
            }
        }
    }

    if (uiState.isSyncDialogVisible) {
        CloudMapSyncDialog(
            selectedMode = uiState.selectedSyncMode,
            onModeSelect = onSyncModeSelect,
            onDismiss = onDismissSyncDialog,
            onConfirm = onConfirmSync,
        )
    }

    pendingDeleteMap?.let { map ->
        CloudDeleteConfirmDialog(
            mapName = map.mapName,
            onDismiss = { pendingDeleteMap = null },
            onConfirm = {
                pendingDeleteMap = null
                onDeleteMap(map.mapId)
            },
        )
    }
}

@Composable
private fun CloudSyncTextButton(
    isSyncing: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = !isSyncing, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("cloud_sync_button"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isSyncing) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = Color(0xFF00A0E9),
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = if (isSyncing) "同步中…" else "同步到本机",
            color = if (isSyncing) Color(0xFF9DA3AF) else Color(0xFF00A0E9),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun CloudProjectTreePanel(
    projectTree: List<ProjectTreeNode>,
    selectedFloorId: String?,
    onFloorSelect: (String) -> Unit,
) {
    val expandedStates = remember { mutableStateMapOf<String, Boolean>() }
    val visibleNodes = buildList {
        fun append(nodes: List<ProjectTreeNode>, depth: Int) {
            nodes.forEach { node ->
                add(VisibleCloudTreeNode(node, depth))
                if (node.children.isNotEmpty() && (expandedStates[node.no] ?: true)) {
                    append(node.children, depth + 1)
                }
            }
        }
        append(projectTree, 0)
    }
    LazyColumn(
        modifier = Modifier
            .width(254.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFFF6F8FB))
            .border(2.dp, Color.White, RoundedCornerShape(24.dp))
            .padding(16.dp)
            .testTag("cloud_manage_floor_tree"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(visibleNodes, key = { it.node.no }) { item ->
            val expanded = expandedStates[item.node.no] ?: true
            CloudProjectTreeRow(
                node = item.node,
                depth = item.depth,
                selected = item.node.no == selectedFloorId,
                expanded = expanded,
                onClick = {
                    if (item.node.children.isEmpty()) onFloorSelect(item.node.no)
                    else expandedStates[item.node.no] = !expanded
                },
            )
        }
    }
}

private data class VisibleCloudTreeNode(val node: ProjectTreeNode, val depth: Int)

@Composable
private fun CloudProjectTreeRow(
    node: ProjectTreeNode,
    depth: Int,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val contentColor = when {
        selected -> Color.White
        node.children.isEmpty() -> Color(0xFF6D737D)
        else -> Color(0xFF202937)
    }
    val arrowRotation by animateFloatAsState(if (expanded) 90f else 0f, label = "cloud-tree-arrow")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF00A0E9) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = (12 + depth * 18).dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
            .testTag("cloud_floor_${node.no}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (node.children.isNotEmpty()) {
            Icon(
                painterResource(R.drawable.ic_right),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(12.dp).graphicsLayer(rotationZ = arrowRotation),
            )
        } else {
            Spacer(Modifier.size(12.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = node.name,
            color = contentColor,
            fontSize = if (depth == 0) 16.sp else 14.sp,
            fontWeight = if (node.children.isNotEmpty() || selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CloudManageMapRow(
    map: MapHomeListItem,
    isAdmin: Boolean,
    isDeleting: Boolean,
    actionsEnabled: Boolean,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(98.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFF6F8FB))
            .padding(16.dp)
            .testTag("cloud_manage_map_${map.mapId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CloudManageThumbnail(map)
        Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                text = map.mapName.ifBlank { "暂无名称" },
                color = Color(0xFF202937),
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                CloudManageMetric(R.drawable.ic_home_map_time, formatMapCreateDateYmd(map.createTime))
                map.floorName?.takeIf(String::isNotBlank)?.let {
                    CloudManageMetric(R.drawable.ic_home_map_location, it)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isAdmin) {
                if (isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = Color(0xFF00A0E9),
                        strokeWidth = 3.dp,
                    )
                } else {
                    CloudManageAction(
                        iconRes = R.drawable.ic_workspace_del,
                        description = "删除云端地图",
                        enabled = actionsEnabled,
                        onClick = onDeleteClick,
                    )
                }
            }
            CloudManageAction(
                iconRes = R.drawable.ic_workspace_edit,
                description = "编辑云端地图",
                enabled = actionsEnabled,
                onClick = onEditClick,
            )
        }
    }
}

@Composable
private fun CloudMapSyncDialog(
    selectedMode: ProjectFileSyncMode,
    onModeSelect: (ProjectFileSyncMode) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(560.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(Color.White)
                .padding(horizontal = 36.dp, vertical = 32.dp)
                .testTag("cloud_sync_dialog"),
        ) {
            Text(
                text = "同步云端地图到本机",
                color = Color(0xFF202937),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "此操作更新当前 Android 控制终端的地图缓存，不会向运输设备下发地图。",
                color = Color(0xFF6D737D),
                fontSize = 15.sp,
                lineHeight = 22.sp,
            )
            Spacer(Modifier.height(24.dp))
            CloudSyncModeOption(
                title = "增量同步",
                description = "仅下载本机缺少的地图数据，已有地图不会重新下载。如云端已有地图被修改或删除，请使用全量同步。",
                selected = selectedMode == ProjectFileSyncMode.INCREMENTAL,
                onClick = { onModeSelect(ProjectFileSyncMode.INCREMENTAL) },
            )
            Spacer(Modifier.height(12.dp))
            CloudSyncModeOption(
                title = "全量同步",
                description = "重新下载全部云端地图，替换本机已有地图缓存。",
                selected = selectedMode == ProjectFileSyncMode.FULL,
                onClick = { onModeSelect(ProjectFileSyncMode.FULL) },
            )
            Spacer(Modifier.height(28.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CloudDialogButton("取消", Color(0xFFF3F4F6), Color(0xFF6D737D), onDismiss, Modifier.weight(1f))
                CloudDialogButton("开始同步", Color(0xFF00A0E9), Color.White, onConfirm, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CloudSyncModeOption(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFFEAF7FD) else Color(0xFFF6F8FB))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) Color(0xFF00A0E9) else Color(0xFFE2E7EE),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color(0xFF202937), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(description, color = Color(0xFF6D737D), fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
private fun CloudManageThumbnail(map: MapHomeListItem) {
    val context = LocalContext.current
    val path = map.thumbnailPath?.takeIf(String::isNotBlank)
    var failed by remember(path, map.thumbnailVersion) { mutableStateOf(path == null) }
    val request = remember(map.mapId, path, map.thumbnailVersion) {
        path?.let {
            ImageRequest.Builder(context)
                .data(File(it))
                .memoryCacheKey("cloud-manage:${map.mapId}:$it:${map.thumbnailVersion}")
                .diskCacheKey("cloud-manage:${map.mapId}:$it:${map.thumbnailVersion}")
                .crossfade(false)
                .build()
        }
    }
    Box(
        modifier = Modifier.size(68.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFEDEDF0)),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null && !failed) {
            AsyncImage(
                model = request,
                contentDescription = "云端地图缩略图",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onError = { failed = true },
            )
        } else {
            Image(
                painterResource(R.drawable.ic_workspace_empty),
                contentDescription = "云端地图缩略图占位",
                colorFilter = ColorFilter.tint(Color(0xFFE2E7EE)),
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

@Composable
private fun CloudManageMetric(iconRes: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(iconRes), null, tint = Color(0xFF9DA3AF), modifier = Modifier.size(12.dp))
        Text(text, color = Color(0xFF9DA3AF), fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
private fun CloudManageAction(
    iconRes: Int,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Icon(
        painterResource(iconRes),
        contentDescription = description,
        tint = if (enabled) Color(0xFF9DA3AF) else Color(0x409DA3AF),
        modifier = Modifier.size(36.dp).clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun CloudManageLoading(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Color(0xFF00A0E9))
    }
}

@Composable
private fun CloudManageEmpty(modifier: Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painterResource(R.drawable.ic_workspace_empty),
            contentDescription = "暂无云端地图",
            colorFilter = ColorFilter.tint(Color(0xFFAFB8C4)),
            modifier = Modifier.size(90.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text("暂无数据", color = Color(0xFF9DA3AF), fontSize = 16.sp)
    }
}

@Composable
private fun CloudDeleteConfirmDialog(
    mapName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .size(width = 480.dp, height = 400.dp)
                .clip(RoundedCornerShape(48.dp))
                .background(Color.White)
                .padding(horizontal = 40.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(80.dp).clip(RoundedCornerShape(100.dp)).background(Color(0xFFFFE2E2)),
                contentAlignment = Alignment.Center,
            ) {
                Image(painterResource(R.drawable.ic_warning), "警告", modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.height(22.dp))
            Text("确定删除地图？", color = Color(0xFF202937), fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(15.dp))
            Text(
                text = buildAnnotatedString {
                    append("确定要永久删除地图\"")
                    withStyle(SpanStyle(color = Color(0xFF00A0E9))) { append(mapName.ifBlank { "暂无名称" }) }
                    append("\"吗？此操作无法撤销。")
                },
                color = Color(0xFF9DA3AF),
                fontSize = 20.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                CloudDialogButton("取消", Color(0xFFF3F4F6), Color(0xFF6D737D), onDismiss, Modifier.weight(1f))
                CloudDialogButton("确认删除", Color(0xFFD82B2A), Color.White, onConfirm, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CloudDialogButton(
    text: String,
    background: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Box(
        modifier = modifier.height(56.dp).clip(RoundedCornerShape(16.dp)).background(background).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = content, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

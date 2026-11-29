package com.sinelynx.bricktransporter.feature.map.ui

import android.util.Base64
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.data.MapBuildDevice
import com.sinelynx.bricktransporter.feature.map.viewmodel.CreateMapDialogStage
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeListItem
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.toLeafPathNames
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MapHomeScreen(
    uiState: MapHomeUiState,
    onDeviceSelect: (String) -> Unit,
    onToggleFloorMenu: () -> Unit,
    onDismissFloorMenu: () -> Unit,
    onFloorSelect: (String?) -> Unit,
    onEnter: () -> Unit,
    onLeave: () -> Unit,
    onRequestCreateMap: () -> Unit,
    onRequestLocalCreate: () -> Unit,
    onCloudDownload: (String) -> Unit,
    onDismissCreateDialog: () -> Unit,
    onCreateFloorSelected: (String) -> Unit,
    onSyncMap: (String) -> Unit,
    onDeleteMap: (String) -> Unit,
    isAdmin: Boolean = false,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        onEnter()
        onDispose(onLeave)
    }
    var pendingDeleteMap by remember { mutableStateOf<MapHomeListItem?>(null) }

    Row(
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DevicePanel(
            devices = uiState.devices,
            selectedDeviceId = uiState.selectedDeviceId,
            onDeviceSelect = onDeviceSelect,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            MapHeader(
                isAdmin = isAdmin,
                createEnabled = uiState.selectedDevice?.isOnline == true,
                onAddMap = onRequestCreateMap,
            )
            Spacer(Modifier.height(16.dp))
            FloorFilter(
                projectTree = uiState.projectTree,
                selectedFloorId = uiState.selectedFloorId,
                expanded = uiState.isFloorMenuExpanded,
                enabled = uiState.selectedDevice?.isOnline == true,
                onToggle = onToggleFloorMenu,
                onDismiss = onDismissFloorMenu,
                onSelected = onFloorSelect,
            )
            Spacer(Modifier.height(16.dp))
            when {
                uiState.isMapCatalogLoading -> LoadingState(Modifier.weight(1f))
                uiState.catalogMessage != null -> MessageState(uiState.catalogMessage, Modifier.weight(1f))
                uiState.visibleMaps.isEmpty() -> MessageState("暂无数据", Modifier.weight(1f))
                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(uiState.visibleMaps, key = MapHomeListItem::mapId) { map ->
                        MapItemRow(
                            map = map,
                            isAdmin = isAdmin,
                            isDeleting = uiState.deletingMapId == map.mapId,
                            isUploading = uiState.uploadingMapId == map.mapId,
                            actionsEnabled = uiState.selectedDevice?.isOnline == true &&
                                uiState.deletingMapId == null && uiState.uploadingMapId == null,
                            onSyncClick = { onSyncMap(map.mapId) },
                            onDeleteClick = { pendingDeleteMap = map },
                        )
                    }
                }
            }
        }
    }

    when (uiState.createDialogStage) {
        CreateMapDialogStage.SOURCE -> CreateSourceDialog(
            onLocalCreate = onRequestLocalCreate,
            onCloudDownload = {
                uiState.selectedDeviceId?.let(onCloudDownload)
                onDismissCreateDialog()
            },
            onDismiss = onDismissCreateDialog,
        )
        CreateMapDialogStage.FLOOR -> CreateFloorDialog(
            projectTree = uiState.projectTree,
            onFloorSelected = onCreateFloorSelected,
            onDismiss = onDismissCreateDialog,
        )
        null -> Unit
    }
    pendingDeleteMap?.let { map ->
        DeleteMapConfirmDialog(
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
private fun DevicePanel(
    devices: List<MapBuildDevice>,
    selectedDeviceId: String?,
    onDeviceSelect: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .width(254.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFFF6F8FB))
            .border(2.dp, Color.White, RoundedCornerShape(24.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (devices.isEmpty()) {
            item {
                Text("暂无设备", color = Color(0xFF9DA3AF), fontSize = 14.sp)
            }
        } else {
            items(devices, key = MapBuildDevice::deviceCode) { device ->
                val selected = device.deviceCode == selectedDeviceId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) Color(0xFF00A0E9) else Color.White)
                        .clickable { onDeviceSelect(device.deviceCode) }
                        .padding(horizontal = 16.dp)
                        .testTag("map_device_${device.deviceCode}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = device.displayName,
                        modifier = Modifier.weight(1f),
                        color = if (selected) Color.White else Color(0xFF202937),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!device.isOnline) {
                        Text(
                            text = "离线",
                            color = if (selected) Color.White.copy(alpha = .75f) else Color(0xFF9DA3AF),
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MapHeader(isAdmin: Boolean, createEnabled: Boolean, onAddMap: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("地图列表", color = Color(0xFF202937), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (isAdmin) {
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (createEnabled) Color(0xFF00A0E9) else Color(0x6600A0E9))
                    .clickable(enabled = createEnabled, onClick = onAddMap)
                    .testTag("map_create"),
                contentAlignment = Alignment.Center,
            ) {
                Text("+", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FloorFilter(
    projectTree: List<ProjectTreeNode>,
    selectedFloorId: String?,
    expanded: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    onSelected: (String?) -> Unit,
) {
    val options = remember(projectTree) {
        listOf<String?>(null) + projectTree.toLeafPathNames().keys
    }
    val names = remember(projectTree) { projectTree.toLeafPathNames() }
    Box {
        Row(
            modifier = Modifier
                .width(198.dp)
                .height(48.dp)
                .shadow(2.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFFF6F8FB))
                .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                .clickable(enabled = enabled, onClick = onToggle)
                .padding(horizontal = 16.dp)
                .testTag("map_floor_filter")
                .alpha(if (enabled) 1f else .5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = selectedFloorId?.let(names::get) ?: "全部楼层",
                modifier = Modifier.weight(1f),
                color = Color(0xFF2C2C2C),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                painter = painterResource(R.drawable.ic_dropdown_arrow),
                contentDescription = "选择楼层",
                tint = Color(0xFF9DA3AF),
                modifier = Modifier.size(width = 12.dp, height = 7.dp),
            )
        }
        if (expanded) {
            val offset = with(LocalDensity.current) { IntOffset(0, 52.dp.roundToPx()) }
            Popup(
                alignment = Alignment.TopStart,
                offset = offset,
                onDismissRequest = onDismiss,
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    modifier = Modifier.width(198.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White,
                    shadowElevation = 4.dp,
                    border = BorderStroke(1.dp, Color(0xFFE6E6E6)),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .height(240.dp)
                            .padding(vertical = 4.dp),
                    ) {
                        items(
                            items = options,
                            key = { id -> id ?: "__all__" },
                        ) { id ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clickable { onSelected(id) }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(id?.let(names::get) ?: "全部楼层", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapItemRow(
    map: MapHomeListItem,
    isAdmin: Boolean,
    isDeleting: Boolean,
    isUploading: Boolean,
    actionsEnabled: Boolean,
    onSyncClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(98.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(16.dp)
            .testTag("device_map_${map.mapId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MapThumbnail(map)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp),
        ) {
            Text(
                map.mapName.ifBlank { "暂无名称" },
                color = Color(0xFF202937),
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                InfoMetric(R.drawable.ic_home_map_time, formatMapCreateDateYmd(map.createTime))
                map.floorName?.takeIf(String::isNotBlank)?.let {
                    InfoMetric(R.drawable.ic_home_map_location, it)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isAdmin) {
                if (isUploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp).testTag("uploading_${map.mapId}"),
                        color = Color(0xFF00A0E9),
                        strokeWidth = 3.dp,
                    )
                } else {
                    ActionIcon(
                        R.drawable.ic_cloud_upload,
                        "上传地图",
                        actionsEnabled,
                        onSyncClick,
                    )
                }
                if (isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = Color(0xFF00A0E9),
                        strokeWidth = 3.dp,
                    )
                } else {
                    ActionIcon(R.drawable.ic_workspace_del, "删除地图", actionsEnabled, onDeleteClick)
                }
            }
        }
    }
}

@Composable
private fun MapThumbnail(map: MapHomeListItem) {
    val context = LocalContext.current
    val path = map.thumbnailPath?.takeIf(String::isNotBlank)
    val encodedThumbnail = map.thumbnailBase64?.takeIf {
        map.thumbnailAvailable && map.thumbnailEncoding.equals("base64", ignoreCase = true)
    }
    val thumbnailSignature = remember(encodedThumbnail) { encodedThumbnail?.hashCode() }
    val thumbnailData = remember(encodedThumbnail) {
        encodedThumbnail?.let { encoded ->
            runCatching { Base64.decode(encoded, Base64.DEFAULT) }
                .getOrNull()
                ?.takeIf(ByteArray::isNotEmpty)
        }
    }
    var failed by remember(path, map.thumbnailVersion, thumbnailSignature) {
        mutableStateOf(path == null && thumbnailData == null)
    }
    val request = remember(
        path,
        map.thumbnailVersion,
        thumbnailData,
        thumbnailSignature,
        map.createTime,
        map.thumbnailBytes,
    ) {
        when {
            path != null -> ImageRequest.Builder(context)
                    .data(File(path))
                    .memoryCacheKey("device-map:${map.mapId}:$path:${map.thumbnailVersion}")
                    .diskCacheKey("device-map:${map.mapId}:$path:${map.thumbnailVersion}")
                    .crossfade(false)
                    .build()
            thumbnailData != null -> ImageRequest.Builder(context)
                .data(thumbnailData)
                .memoryCacheKey(
                    "device-map-base64:${map.mapId}:${map.createTime}:${map.thumbnailBytes}:$thumbnailSignature",
                )
                .diskCachePolicy(CachePolicy.DISABLED)
                .crossfade(false)
                .build()
            else -> null
        }
    }
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFFEDEDF0)),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null && !failed) {
            AsyncImage(
                model = request,
                contentDescription = "地图缩略图",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onError = { failed = true },
            )
        } else {
            Image(
                painter = painterResource(R.drawable.ic_workspace_empty),
                contentDescription = "地图缩略图占位",
                colorFilter = ColorFilter.tint(Color(0xFFE2E7EE)),
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

@Composable
private fun InfoMetric(iconRes: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = Color(0xFF9DA3AF),
            modifier = Modifier.size(12.dp),
        )
        Text(text, color = Color(0xFF9DA3AF), fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
private fun ActionIcon(
    iconRes: Int,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Icon(
        painter = painterResource(iconRes),
        contentDescription = description,
        tint = if (enabled) Color(0xFF9DA3AF) else Color(0x409DA3AF),
        modifier = Modifier
            .size(36.dp)
            .clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Color(0xFF00A0E9))
    }
}

@Composable
private fun MessageState(message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painterResource(R.drawable.ic_workspace_empty),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color(0xFFAFB8C4)),
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(message, color = Color(0xFF9DA3AF), fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CreateSourceDialog(
    onLocalCreate: () -> Unit,
    onCloudDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(480.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(Color.White)
                .padding(36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("新建地图", color = Color(0xFF202937), fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(32.dp))
            DialogChoice("本地新建", onLocalCreate, "create_local")
            Spacer(Modifier.height(16.dp))
            DialogChoice("云端下载", onCloudDownload, "create_cloud")
        }
    }
}

@Composable
private fun DialogChoice(text: String, onClick: () -> Unit, tag: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFF6F8FB))
            .border(1.dp, Color(0xFFE2E7EE), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color(0xFF202937), fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun CreateFloorDialog(
    projectTree: List<ProjectTreeNode>,
    onFloorSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val floors = remember(projectTree) { projectTree.toLeafPathNames() }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .size(width = 480.dp, height = 440.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(Color.White)
                .padding(32.dp),
        ) {
            Text("选择新建楼层", color = Color(0xFF202937), fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(24.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(floors.entries.toList(), key = { it.key }) { floor ->
                    DialogChoice(floor.value, { onFloorSelected(floor.key) }, "create_floor_${floor.key}")
                }
            }
        }
    }
}

@Composable
private fun DeleteMapConfirmDialog(mapName: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(480.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(Color.White)
                .padding(36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("确定删除地图？", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color(0xFF202937))
            Spacer(Modifier.height(16.dp))
            Text(
                "将从设备删除“$mapName”，并清理云端关联数据。",
                color = Color(0xFF9DA3AF),
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                DialogButton("取消", Color(0xFFE5E7EB), Color(0xFF606266), onDismiss)
                DialogButton("删除", Color(0xFFD82B2A), Color.White, onConfirm)
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, background: Color, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(170.dp)
            .height(56.dp)
            .clip(RoundedCornerShape(100.dp))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

internal fun formatMapCreateDateYmd(raw: String?): String {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return "-"
    value.toLongOrNull()?.takeIf { it > 0 }?.let { timestamp ->
        val millis = if (timestamp < 10_000_000_000L) timestamp * 1000 else timestamp
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(millis))
        }.getOrDefault("-")
    }
    val date = value.substringBefore(' ').substringBefore('T').replace('/', '-')
    val parts = date.split('-')
    return if (parts.size == 3 && parts[0].length == 4) {
        "${parts[0]}-${parts[1].padStart(2, '0')}-${parts[2].padStart(2, '0')}"
    } else date.ifBlank { "-" }
}

@Preview(widthDp = 860, heightDp = 500, showBackground = true)
@Composable
private fun MapHomeScreenPreview() {
    MapHomeScreen(
        uiState = MapHomeUiState(
            devices = listOf(
                MapBuildDevice("device-1", "设备名称-1", true),
                MapBuildDevice("device-2", "设备名称-2", false),
            ),
            selectedDeviceId = "device-1",
            maps = listOf(
                MapHomeListItem(
                    mapId = "map-1",
                    mapName = "A区-1楼 - 施工图",
                    createTime = "2026-01-16",
                    thumbnailPath = null,
                    thumbnailVersion = 0,
                    floorId = "floor-1",
                    floorName = "A栋-1F",
                ),
            ),
        ),
        onDeviceSelect = {},
        onToggleFloorMenu = {},
        onDismissFloorMenu = {},
        onFloorSelect = {},
        onEnter = {},
        onLeave = {},
        onRequestCreateMap = {},
        onRequestLocalCreate = {},
        onCloudDownload = {},
        onDismissCreateDialog = {},
        onCreateFloorSelected = {},
        onSyncMap = {},
        onDeleteMap = {},
        isAdmin = true,
    )
}

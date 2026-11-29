package com.sinelynx.bricktransporter.feature.map.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sinelynx.bricktransporter.feature.map.R
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapFloorOption
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapListUiState
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeListItem
import java.io.File

/** 与 Figma “云端下载”节点对应的无状态页面。 */
@Composable
fun CloudMapListScreen(
    uiState: CloudMapListUiState,
    onToggleFloorMenu: () -> Unit,
    onDismissFloorMenu: () -> Unit,
    onFloorSelected: (String?) -> Unit,
    onMapSelectionChanged: (String) -> Unit,
    onCancel: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFFE6E6E6))
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Text(
            text = "云端下载",
            color = Color(0xFF202937),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )

        Spacer(Modifier.height(26.dp))

        FloorFilter(
            options = uiState.floorOptions,
            selectedLabel = uiState.selectedFloorLabel,
            expanded = uiState.isFloorMenuExpanded,
            onToggle = onToggleFloorMenu,
            onDismiss = onDismissFloorMenu,
            onSelected = onFloorSelected,
            modifier = Modifier.padding(start = 8.dp),
        )

        Spacer(Modifier.height(15.dp))

        when {
            uiState.isLoading -> CloudMapLoading(Modifier.weight(1f))
            uiState.visibleMaps.isEmpty() -> CloudMapEmpty(Modifier.weight(1f))
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(uiState.visibleMaps, key = MapHomeListItem::mapId) { map ->
                    CloudMapRow(
                        map = map,
                        selected = map.mapId in uiState.selectedMapIds,
                        onToggle = { onMapSelectionChanged(map.mapId) },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CloudMapActionButton(
                text = "取消",
                iconRes = R.drawable.ic_cloud_download_cancel,
                background = Color(0xFFD82B2A),
                enabled = true,
                onClick = onCancel,
                contentDescription = "取消云端下载",
            )
            CloudMapActionButton(
                text = if (uiState.isDownloading) "下载中" else "下载",
                iconRes = R.drawable.ic_cloud_download_start,
                background = if (uiState.canDownload) Color(0xFF00A0E9) else Color(0x6600A0E9),
                enabled = uiState.canDownload,
                loading = uiState.isDownloading,
                onClick = onDownload,
                contentDescription = "下载所选地图",
            )
        }
    }
}

@Composable
private fun FloorFilter(
    options: List<CloudMapFloorOption>,
    selectedLabel: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    onSelected: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .width(198.dp)
                .height(48.dp)
                .shadow(2.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFFF6F8FB))
                .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp)
                .testTag("cloud_floor_filter"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = selectedLabel,
                modifier = Modifier.weight(1f),
                color = Color(0xFF2C2C2C),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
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
            val density = LocalDensity.current
            val popupOffset = with(density) { IntOffset(0, 52.dp.roundToPx()) }
            Popup(
                alignment = Alignment.TopStart,
                offset = popupOffset,
                onDismissRequest = onDismiss,
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    modifier = Modifier
                        .width(198.dp)
                        .height(200.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White,
                    shadowElevation = 4.dp,
                    border = BorderStroke(1.dp, Color(0xFFE6E6E6)),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 4.dp),
                    ) {
                        items(
                            items = options,
                            key = { option -> option.id ?: "__all__" },
                        ) { option ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clickable { onSelected(option.id) }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = option.label,
                                    color = Color(0xFF202937),
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
private fun CloudMapRow(
    map: MapHomeListItem,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(98.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .clickable(onClick = onToggle)
            .padding(16.dp)
            .testTag("cloud_map_${map.mapId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CloudMapThumbnail(map)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp),
        ) {
            Text(
                text = map.mapName.ifBlank { "暂无名称" },
                color = Color(0xFF202937),
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                CloudMapMetric(R.drawable.ic_home_map_time, formatMapCreateDateYmd(map.createTime))
                map.floorName?.takeIf(String::isNotBlank)?.let { floorName ->
                    CloudMapMetric(R.drawable.ic_home_map_location, floorName)
                }
            }
        }
        CloudMapCheckbox(selected = selected)
    }
}

@Composable
private fun CloudMapThumbnail(map: MapHomeListItem) {
    val context = LocalContext.current
    val thumbnailPath = map.thumbnailPath?.takeIf(String::isNotBlank)
    var loadFailed by remember(thumbnailPath, map.thumbnailVersion) {
        mutableStateOf(thumbnailPath == null)
    }
    val request = remember(map.mapId, thumbnailPath, map.thumbnailVersion) {
        thumbnailPath?.let { path ->
            val cacheKey = "cloud-map-thumbnail:${map.mapId}:$path:${map.thumbnailVersion}"
            ImageRequest.Builder(context)
                .data(File(path))
                .memoryCacheKey(cacheKey)
                .diskCacheKey(cacheKey)
                .crossfade(false)
                .build()
        }
    }
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFFEDEDF0)),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null && !loadFailed) {
            AsyncImage(
                model = request,
                contentDescription = "${map.mapName}地图缩略图",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onError = { loadFailed = true },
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
private fun CloudMapMetric(iconRes: Int, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = Color(0xFF9DA3AF),
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = text,
            color = Color(0xFF9DA3AF),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CloudMapCheckbox(selected: Boolean) {
    if (selected) {
        Image(
            painter = painterResource(R.drawable.ic_cloud_map_checked),
            contentDescription = "已选择",
            modifier = Modifier.size(24.dp),
        )
    } else {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFE6E6E6), RoundedCornerShape(8.dp)),
        )
    }
}

@Composable
private fun CloudMapActionButton(
    text: String,
    iconRes: Int,
    background: Color,
    enabled: Boolean,
    loading: Boolean = false,
    onClick: () -> Unit,
    contentDescription: String,
) {
    Row(
        modifier = Modifier
            .width(200.dp)
            .height(56.dp)
            .shadow(4.dp, RoundedCornerShape(1000.dp))
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(contentDescription),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun CloudMapLoading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Color(0xFF00A0E9))
    }
}

@Composable
private fun CloudMapEmpty(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_workspace_empty),
            contentDescription = "暂无云端地图",
            colorFilter = ColorFilter.tint(Color(0xFFAFB8C4)),
            modifier = Modifier.size(90.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text("暂无数据", color = Color(0xFF9DA3AF), fontSize = 16.sp)
    }
}

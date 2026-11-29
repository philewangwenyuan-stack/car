package com.sinelynx.bricktransporter.feature.debug.ui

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.feature.debug.R
import com.sinelynx.bricktransporter.feature.debug.data.DebugDirection
import com.sinelynx.bricktransporter.feature.debug.data.DebugEvent
import com.sinelynx.bricktransporter.feature.debug.data.DebugEventResult
import com.sinelynx.bricktransporter.feature.debug.data.DebugEventType
import com.sinelynx.bricktransporter.feature.debug.data.DeviceStatusSnapshot
import com.sinelynx.bricktransporter.feature.debug.viewmodel.MqttDebugUiState
import com.sinelynx.bricktransporter.feature.debug.viewmodel.MqttDebugViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DebugModeSettingEntry(
    modifier: Modifier = Modifier,
    viewModel: MqttDebugViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    DebugModeSettingContent(
        enabled = uiState.enabled,
        isCleaningOrphanMaps = uiState.isCleaningOrphanMaps,
        onEnabledChange = viewModel::setEnabled,
        onCleanupClick = viewModel::showCleanupDialog,
        modifier = modifier,
    )
    if (uiState.isCleanupDialogVisible) {
        OrphanMapCleanupDialog(
            cleanProjectIndex = uiState.cleanProjectIndex,
            cleanTaskIndex = uiState.cleanTaskIndex,
            onCleanProjectIndexChange = viewModel::setCleanProjectIndex,
            onCleanTaskIndexChange = viewModel::setCleanTaskIndex,
            onDismiss = viewModel::dismissCleanupDialog,
            onConfirm = viewModel::cleanOrphanRemoteMaps,
        )
    }
}

@Composable
fun DebugModeSettingContent(
    enabled: Boolean,
    isCleaningOrphanMaps: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onCleanupClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White)
            .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(18.dp))
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.BugReport,
                contentDescription = null,
                tint = Color(0xFF0091FF),
                modifier = Modifier.size(30.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.debug_mode_title),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1E293B),
                )
                Text(
                    text = stringResource(R.string.debug_mode_description),
                    fontSize = 14.sp,
                    color = Color(0xFF64748B),
                )
            }
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
        }
        Text(
            text = stringResource(R.string.debug_mode_warning),
            fontSize = 13.sp,
            color = Color(0xFFB45309),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFFFF7ED))
                .padding(12.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.debug_cleanup_title),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1E293B),
                )
                Text(
                    text = stringResource(R.string.debug_cleanup_description),
                    fontSize = 13.sp,
                    color = Color(0xFF64748B),
                )
            }
            OutlinedButton(
                onClick = onCleanupClick,
                enabled = !isCleaningOrphanMaps,
            ) {
                if (isCleaningOrphanMaps) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = stringResource(
                        if (isCleaningOrphanMaps) R.string.debug_cleanup_running
                        else R.string.debug_cleanup_action,
                    ),
                    color = if (isCleaningOrphanMaps) Color(0xFF94A3B8) else Color(0xFFDC2626),
                )
            }
        }
    }
}

@Composable
private fun OrphanMapCleanupDialog(
    cleanProjectIndex: Boolean,
    cleanTaskIndex: Boolean,
    onCleanProjectIndexChange: (Boolean) -> Unit,
    onCleanTaskIndexChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.debug_cleanup_dialog_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.debug_cleanup_dialog_description),
                    color = Color(0xFF475569),
                )
                Text(
                    text = stringResource(R.string.debug_cleanup_dialog_warning),
                    color = Color(0xFFB45309),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFFF7ED))
                        .padding(12.dp),
                )
               /* CleanupOption(
                    text = stringResource(R.string.debug_cleanup_project_index),
                    checked = cleanProjectIndex,
                    onCheckedChange = onCleanProjectIndexChange,
                )
                CleanupOption(
                    text = stringResource(R.string.debug_cleanup_task_index),
                    checked = cleanTaskIndex,
                    onCheckedChange = onCleanTaskIndexChange,
                )*/
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.debug_cleanup_confirm), color = Color(0xFFDC2626))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.debug_cleanup_cancel))
            }
        },
        shape = RoundedCornerShape(18.dp),
        containerColor = Color.White,
    )
}

@Composable
private fun CleanupOption(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(text = text, color = Color(0xFF334155), fontSize = 14.sp)
    }
}

@Composable
fun DebugModeTopBarEntry(
    isAdmin: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MqttDebugViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    if (!isAdmin || !uiState.enabled) return
    val (label, statusColor) = connectionPresentation(uiState.connectionState)
    Button(
        onClick = onOpen,
        modifier = modifier.height(36.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(statusColor),
        )
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text("调试 · $label", fontSize = 12.sp)
    }
}

@Composable
fun MqttDebugPanelRoute(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MqttDebugViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(visible, uiState.enabled) {
        if (visible && !uiState.enabled) onDismiss()
    }
    if (!visible || !uiState.enabled) return
    MqttDebugPanel(
        uiState = uiState,
        onDismiss = onDismiss,
        onPauseChange = viewModel::setPaused,
        onClear = viewModel::clear,
        onDirectionFilter = viewModel::setDirectionFilter,
        onTypeFilter = viewModel::setTypeFilter,
        onDeviceFilter = viewModel::setDeviceFilter,
        onTopicQueryChange = viewModel::setTopicQuery,
        onToggleFiltersExpanded = viewModel::toggleFiltersExpanded,
        onToggleExpanded = viewModel::toggleEventExpanded,
        modifier = modifier,
    )
}

@Composable
fun MqttDebugPanel(
    uiState: MqttDebugUiState,
    onDismiss: () -> Unit,
    onPauseChange: (Boolean) -> Unit,
    onClear: () -> Unit,
    onDirectionFilter: (DebugDirection) -> Unit,
    onTypeFilter: (DebugEventType?) -> Unit,
    onDeviceFilter: (String?) -> Unit,
    onTopicQueryChange: (String) -> Unit,
    onToggleFiltersExpanded: () -> Unit,
    onToggleExpanded: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .width(620.dp)
            .fillMaxHeight(),
        shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
        color = Color(0xFFF8FAFC),
        shadowElevation = 16.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            DebugPanelHeader(
                uiState = uiState,
                onDismiss = onDismiss,
                onPauseChange = onPauseChange,
                onClear = onClear,
            )
            DebugFilters(
                uiState = uiState,
                onDirectionFilter = onDirectionFilter,
                onTypeFilter = onTypeFilter,
                onDeviceFilter = onDeviceFilter,
                onTopicQueryChange = onTopicQueryChange,
                onToggleExpanded = onToggleFiltersExpanded,
            )
            DebugContent(
                uiState = uiState,
                onToggleExpanded = onToggleExpanded,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DebugPanelHeader(
    uiState: MqttDebugUiState,
    onDismiss: () -> Unit,
    onPauseChange: (Boolean) -> Unit,
    onClear: () -> Unit,
) {
    val (connectionLabel, connectionColor) = connectionPresentation(uiState.connectionState)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0F172A))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.BugReport, contentDescription = null, tint = Color(0xFF38BDF8))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.debug_panel_title),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(connectionColor),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "$connectionLabel · ${uiState.events.size} 条事件",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                )
            }
        }
        IconButton(onClick = { onPauseChange(!uiState.paused) }) {
            Icon(
                imageVector = if (uiState.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                contentDescription = if (uiState.paused) "继续刷新" else "暂停刷新",
                tint = Color.White,
            )
        }
        IconButton(onClick = onClear) {
            Icon(Icons.Default.DeleteSweep, contentDescription = "清空", tint = Color.White)
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White)
        }
    }
}

@Composable
private fun DebugFilters(
    uiState: MqttDebugUiState,
    onDirectionFilter: (DebugDirection) -> Unit,
    onTypeFilter: (DebugEventType?) -> Unit,
    onDeviceFilter: (String?) -> Unit,
    onTopicQueryChange: (String) -> Unit,
    onToggleExpanded: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "筛选条件",
                modifier = Modifier.weight(1f),
                color = Color(0xFF334155),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (uiState.activeFilterCount == 0) {
                    "未启用筛选"
                } else {
                    "已启用 ${uiState.activeFilterCount} 项"
                },
                color = if (uiState.activeFilterCount == 0) {
                    Color(0xFF94A3B8)
                } else {
                    Color(0xFF2563EB)
                },
                fontSize = 12.sp,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (uiState.filtersExpanded) {
                    Icons.Default.ExpandLess
                } else {
                    Icons.Default.ExpandMore
                },
                contentDescription = if (uiState.filtersExpanded) "收起筛选条件" else "展开筛选条件",
                tint = Color(0xFF64748B),
            )
        }
        if (uiState.filtersExpanded) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(DebugDirection.entries) { direction ->
                    FilterChip(
                        selected = uiState.directionFilter == direction,
                        onClick = { onDirectionFilter(direction) },
                        label = { Text(direction.label, fontSize = 12.sp) },
                    )
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = uiState.typeFilter == null,
                        onClick = { onTypeFilter(null) },
                        label = { Text("全部类型", fontSize = 12.sp) },
                    )
                }
                items(DebugEventType.entries) { type ->
                    FilterChip(
                        selected = uiState.typeFilter == type,
                        onClick = { onTypeFilter(type) },
                        label = { Text(type.label, fontSize = 12.sp) },
                    )
                }
            }
            if (uiState.availableDeviceIds.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = uiState.deviceFilter == null,
                            onClick = { onDeviceFilter(null) },
                            label = { Text("全部设备", fontSize = 12.sp) },
                        )
                    }
                    items(uiState.availableDeviceIds) { deviceId ->
                        FilterChip(
                            selected = uiState.deviceFilter == deviceId,
                            onClick = { onDeviceFilter(deviceId) },
                            label = { Text(deviceId, fontSize = 12.sp) },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = uiState.topicQuery,
                onValueChange = onTopicQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                singleLine = true,
                label = { Text("搜索 Topic 或错误信息") },
            )
        }
    }
}

@Composable
private fun DebugContent(
    uiState: MqttDebugUiState,
    onToggleExpanded: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (uiState.deviceStatuses.isNotEmpty()) {
            item {
                Text(
                    "实时状态（每台设备最多每秒刷新一次）",
                    modifier = Modifier.padding(top = 10.dp),
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF334155),
                )
            }
            items(uiState.deviceStatuses, key = DeviceStatusSnapshot::deviceId) { status ->
                DeviceStatusCard(status)
            }
        }
        item {
            Text(
                "通信事件（${uiState.visibleEvents.size}）",
                modifier = Modifier.padding(top = 10.dp),
                fontWeight = FontWeight.Bold,
                color = Color(0xFF334155),
            )
        }
        if (uiState.visibleEvents.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (uiState.paused) "界面刷新已暂停" else "等待 MQTT 通信数据…",
                        color = Color(0xFF94A3B8),
                    )
                }
            }
        } else {
            items(uiState.visibleEvents, key = DebugEvent::id) { event ->
                DebugEventCard(
                    event = event,
                    expanded = event.id in uiState.expandedEventIds,
                    onToggleExpanded = { onToggleExpanded(event.id) },
                )
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun DeviceStatusCard(status: DeviceStatusSnapshot) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFEFF6FF))
            .border(1.dp, Color(0xFFBFDBFE), RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                status.deviceId,
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.Bold,
                color = Color(0xFF1D4ED8),
            )
            Text(formatTime(status.timestampMillis), fontSize = 11.sp, color = Color(0xFF64748B))
        }
        Text(
            status.topic,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 11.sp,
            color = Color(0xFF475569),
        )
        Text(
            status.payloadPreview,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = Color(0xFF0F172A),
        )
    }
}

@Composable
private fun DebugEventCard(
    event: DebugEvent,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
) {
    val directionColor = when (event.direction) {
        DebugDirection.OUTBOUND -> Color(0xFF2563EB)
        DebugDirection.INBOUND -> Color(0xFF059669)
        DebugDirection.SYSTEM -> Color(0xFF7C3AED)
        DebugDirection.ALL -> Color(0xFF64748B)
    }
    val resultColor = when (event.result) {
        DebugEventResult.FAILED -> Color(0xFFDC2626)
        DebugEventResult.SUCCEEDED -> Color(0xFF059669)
        DebugEventResult.STARTED -> Color(0xFFD97706)
        DebugEventResult.INFO -> Color(0xFF64748B)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
            .clickable(onClick = onToggleExpanded)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                event.direction.label,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(directionColor)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(event.type.label, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Text(event.result.label, fontSize = 11.sp, color = resultColor)
            Spacer(Modifier.weight(1f))
            Text(formatTime(event.timestampMillis), fontSize = 11.sp, color = Color(0xFF64748B))
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = Color(0xFF64748B),
            )
        }
        if (!event.deviceId.isNullOrBlank()) {
            Text("设备：${event.deviceId}", fontSize = 11.sp, color = Color(0xFF475569))
        }
        event.topic?.let {
            Text(
                it,
                maxLines = if (expanded) 3 else 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF1E293B),
            )
        }
        if (expanded) {
            if (event.qos != null) {
                Text(
                    "QoS ${event.qos} · ${event.payloadSize} bytes" +
                        if (event.payloadTruncated) " · 已截断" else "",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B),
                )
            }
            event.detail?.takeIf(String::isNotBlank)?.let {
                Text(it, fontSize = 12.sp, color = resultColor)
            }
            event.payloadPreview?.let {
                Text(
                    it,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F172A))
                        .padding(10.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = Color(0xFFE2E8F0),
                )
            }
        }
    }
}

private fun connectionPresentation(state: MqttConnectionState): Pair<String, Color> = when (state) {
    is MqttConnectionState.Connected -> "已连接" to Color(0xFF22C55E)
    MqttConnectionState.Connecting -> "连接中" to Color(0xFFF59E0B)
    MqttConnectionState.Reconnecting -> "重连中" to Color(0xFF38BDF8)
    MqttConnectionState.Disconnected -> "未连接" to Color(0xFF94A3B8)
    is MqttConnectionState.Failed -> "连接失败" to Color(0xFFEF4444)
}

private fun formatTime(timestampMillis: Long): String =
    SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(timestampMillis))

package com.sinelynx.bricktransporter.feature.task.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.model.entity.TaskItem
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.task.R
import com.sinelynx.bricktransporter.feature.task.viewmodel.TaskUiState
import com.sinelynx.bricktransporter.feature.task.viewmodel.TaskViewModel
import java.util.Calendar
import java.util.Locale

private val TaskBlue = Color(0xFF00A0E9)
private val TaskText = Color(0xFF262626)
private val SelectionWidth = 60.dp
private val TaskIdWidth = 220.dp
private val DevicesWidth = 76.dp
private val StatusWidth = 120.dp
private val ActionsWidth = 72.dp

@Composable
fun TaskRoute(viewModel: TaskViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        withFrameNanos { }
        viewModel.onEnter()
    }
    DisposableEffect(viewModel) { onDispose(viewModel::onLeave) }
    TaskScreen(
        state,
        viewModel::updateStartDate,
        viewModel::updateEndDate,
        viewModel::navigateToNewTaskWizard,
        viewModel::toggleTask,
        viewModel::toggleAllTasks,
        viewModel::toggleDevices,
        viewModel::dismissDevices,
        viewModel::requestReissue,
        viewModel::confirmReissue,
        viewModel::dismissReissue,
        viewModel::requestDelete,
        viewModel::confirmDelete,
        viewModel::dismissDelete,
        modifier
    )
}

@Composable
fun TaskScreen(
    uiState: TaskUiState,
    onStartDateSelected: (String?) -> Unit,
    onEndDateSelected: (String?) -> Unit,
    onNewTaskClick: () -> Unit,
    onTaskToggle: (String) -> Unit,
    onToggleAll: () -> Unit,
    onDevicesClick: (String) -> Unit,
    onDevicesDismiss: () -> Unit,
    onReissueClick: (String) -> Unit,
    onReissueConfirm: () -> Unit,
    onReissueDismiss: () -> Unit,
    onDeleteClick: () -> Unit,
    onDeleteConfirm: () -> Unit,
    onDeleteDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(
        listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset
    ) { onDevicesDismiss() }
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TaskDateField(
                uiState.startDate,
                stringResource(R.string.task_start_date),
                !uiState.isDeleting,
                onStartDateSelected,
                Modifier.weight(1f)
            )
            Spacer(Modifier.width(16.dp))
            TaskDateField(
                uiState.endDate,
                stringResource(R.string.task_end_date),
                !uiState.isDeleting,
                onEndDateSelected,
                Modifier.weight(1f)
            )
            Spacer(Modifier.width(48.dp))
            TaskToolbarButton(
                stringResource(if (uiState.isDeleting) R.string.task_deleting else R.string.task_batch_delete),
                Color(0xFFEB4848),
                uiState.selectedTaskIds.isNotEmpty() && !uiState.isDeleting,
                onDeleteClick
            ) {
                Icon(
                    painterResource(R.drawable.ic_task_delete),
                    null,
                    Modifier.size(14.dp),
                    tint = Color.Unspecified
                )
            }
            Spacer(Modifier.width(19.dp))
            TaskToolbarButton(
                stringResource(R.string.task_new), TaskBlue, !uiState.isDeleting, onNewTaskClick
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(20.dp), tint = Color.White)
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFFF6F8FB))
                .border(2.dp, Color.White, RoundedCornerShape(24.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFE8ECF1)), verticalAlignment = Alignment.CenterVertically
            ) {
                TaskCheckbox(
                    when {
                        uiState.allSelected -> ToggleableState.On
                        uiState.selectedTaskIds.isNotEmpty() -> ToggleableState.Indeterminate
                        else -> ToggleableState.Off
                    },
                    uiState.tasks.isNotEmpty() && !uiState.isDeleting,
                    stringResource(R.string.task_select_all),
                    onToggleAll
                )
                TaskCell(stringResource(R.string.task_id), Modifier.width(TaskIdWidth))
                TaskCell(stringResource(R.string.task_devices), Modifier.width(DevicesWidth))
                TaskCell(stringResource(R.string.task_time), Modifier.weight(1f))
                TaskCell(stringResource(R.string.task_status), Modifier.width(StatusWidth))
                Box(Modifier.width(ActionsWidth), contentAlignment = Alignment.Center) {
                    TaskCell(stringResource(R.string.task_actions))
                }
            }
            if (uiState.tasks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.task_empty),
                        color = Color(0xFF94A3B8),
                        fontSize = 16.sp
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(uiState.tasks, key = TaskItem::id) { task ->
                        TaskRowItem(
                            task,
                            task.id in uiState.selectedTaskIds,
                            !uiState.isDeleting,
                            uiState.expandedDeviceTaskId == task.id,
                            { onTaskToggle(task.id) },
                            { onDevicesClick(task.id) },
                            onDevicesDismiss,
                            !uiState.isDeleting && uiState.reissueTaskId == null && !uiState.isReissuing,
                            { onReissueClick(task.id) },
                        )
                    }
                }
            }
        }
    }
    uiState.reissueTaskId?.let { taskId ->
        val deviceCount = uiState.tasks.firstOrNull { it.id == taskId }?.devices?.size ?: 0
        ConfirmOverlayDialog(
            title = stringResource(R.string.task_reissue_title),
            message = stringResource(R.string.task_reissue_warning, taskId, deviceCount),
            confirmText = stringResource(if (uiState.isReissuing) R.string.task_reissuing else R.string.task_confirm_reissue),
            cancelText = stringResource(R.string.task_cancel),
            onConfirm = onReissueConfirm,
            onCancel = onReissueDismiss,
            confirmEnabled = !uiState.isReissuing,
            cancelEnabled = !uiState.isReissuing,
            errorMessage = uiState.reissueError,
        )
    }
    if (uiState.isDeleteConfirmationVisible) {
        ConfirmOverlayDialog(
            title = stringResource(R.string.task_delete_title),
            message = stringResource(R.string.task_delete_warning, uiState.deletionTaskIds.size),
            confirmText = stringResource(
                when {
                    uiState.isDeleting -> R.string.task_deleting
                    uiState.deletionError != null -> R.string.task_retry
                    else -> R.string.task_confirm_delete
                }
            ),
            cancelText = stringResource(R.string.task_cancel),
            onConfirm = onDeleteConfirm,
            onCancel = onDeleteDismiss,
            confirmEnabled = !uiState.isDeleting,
            cancelEnabled = !uiState.isDeleting,
            errorMessage = uiState.deletionError,
        )
    }
}

@Composable
private fun TaskDateField(
    date: String?,
    placeholder: String,
    enabled: Boolean,
    onDateSelected: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Row(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White)
            .clickable(enabled = enabled) {
                val calendar = Calendar.getInstance()
                date?.split('-')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 3 }?.let {
                    calendar.set(it[0], it[1] - 1, it[2])
                }
                DatePickerDialog(
                    context,
                    { _, year, month, day ->
                        onDateSelected(
                            String.format(
                                Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day
                            )
                        )
                    },
                    calendar.get(Calendar.YEAR),
                    calendar.get(Calendar.MONTH),
                    calendar.get(Calendar.DAY_OF_MONTH)
                ).show()
            }
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            date ?: placeholder,
            Modifier.weight(1f),
            color = if (date == null) Color(0xFFB3B3B3) else TaskText,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Icon(
            painterResource(R.drawable.ic_dropdown_arrow),
            null,
            Modifier.size(16.dp),
            tint = Color(0xFF999999)
        )
    }
}

@Composable
private fun TaskToolbarButton(
    text: String, color: Color, enabled: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit
) {
    Row(
        Modifier
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(8.dp))
            .background(color)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        icon()
        Text(
            text,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun TaskCheckbox(
    state: ToggleableState, enabled: Boolean, description: String, onClick: () -> Unit
) {
    Box(
        Modifier
            .width(SelectionWidth)
            .height(48.dp), contentAlignment = Alignment.Center
    ) {
        TriStateCheckbox(
            state,
            onClick,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = description },
            colors = CheckboxDefaults.colors(
                checkedColor = TaskBlue, uncheckedColor = Color(0xFFCCCCCC)
            )
        )
    }
}

@Composable
private fun TaskCell(text: String, modifier: Modifier = Modifier, color: Color = TaskText) {
    Text(
        text,
        modifier.padding(end = 8.dp),
        color = color,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun TaskRowItem(
    task: TaskItem,
    selected: Boolean,
    enabled: Boolean,
    devicesExpanded: Boolean,
    onToggle: () -> Unit,
    onDevicesClick: () -> Unit,
    onDevicesDismiss: () -> Unit,
    actionEnabled: Boolean,
    onReissueClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        TaskCheckbox(
            if (selected) ToggleableState.On else ToggleableState.Off,
            enabled,
            stringResource(R.string.task_select, task.id),
            onToggle
        )
        TaskCell(task.id, Modifier.width(TaskIdWidth))
        Box(Modifier.width(DevicesWidth)) {
            DeviceCountButton(task.devices, devicesExpanded, onDevicesClick, onDevicesDismiss)
        }
        TaskCell(task.startTime + " ~ " + task.endTime, Modifier.weight(1f))
        TaskCell(
            task.status, Modifier.width(StatusWidth), when (task.status) {
                "进行中", "运行中", "执行中", "待发" -> Color(0xFFEDA02D)
                "已完成" -> Color(0xFF10B981)
                else -> TaskText
            }
        )
        Box(Modifier.width(ActionsWidth), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(40.dp)
                    .alpha(if (actionEnabled) 1f else 0.45f)
                    .clickable(enabled = actionEnabled, onClick = onReissueClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_task_history),
                    stringResource(R.string.task_reissue_action, task.id),
                    Modifier.size(24.dp),
                    tint = Color.Unspecified
                )
            }
        }
    }
}

@Composable
private fun DeviceCountButton(
    devices: List<String>, expanded: Boolean, onClick: () -> Unit, onDismiss: () -> Unit
) {
    val density = LocalDensity.current
    var anchorTop by remember { mutableIntStateOf(0) }
    val gap = with(density) { 4.dp.roundToPx() }
    val positionProvider = remember(gap) { AboveTaskButtonPositionProvider(gap) }
    Box(Modifier.onGloballyPositioned { anchorTop = it.boundsInWindow().top.toInt() }) {
        Box(
            Modifier
                .height(32.dp)
                .widthIn(min = 30.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(TaskBlue.copy(alpha = 0.1f))
                .clickable(enabled = devices.isNotEmpty(), onClick = onClick)
                .padding(horizontal = 10.dp), contentAlignment = Alignment.Center
        ) {
            Text(devices.size.toString(), color = TaskBlue, fontSize = 16.sp)
        }
        if (expanded && devices.isNotEmpty()) {
            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = onDismiss,
                properties = PopupProperties(focusable = true)
            ) {
                Column(
                    Modifier
                        .widthIn(min = 180.dp, max = 400.dp)
                        .heightIn(max = with(density) { (anchorTop - gap).coerceAtLeast(1).toDp() })
                        .background(Color.Black.copy(alpha = 0.6f))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    devices.forEach {
                        Text(
                            it, color = Color.White, fontSize = 18.sp, lineHeight = 28.sp
                        )
                    }
                }
            }
        }
    }
}

internal class AboveTaskButtonPositionProvider(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset = IntOffset(
        x = anchorBounds.left.coerceIn(
            0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        ),
        y = (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0),
    )
}

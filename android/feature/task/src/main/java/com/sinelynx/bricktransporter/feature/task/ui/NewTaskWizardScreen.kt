package com.sinelynx.bricktransporter.feature.task.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.feature.common.component.DeviceStatusBar
import com.sinelynx.bricktransporter.feature.common.component.OctagonIcon
import com.sinelynx.bricktransporter.feature.task.ui.component.StepSelectDevicesPanel
import com.sinelynx.bricktransporter.feature.task.ui.component.DeviceMapDownloadProgressDialog
import com.sinelynx.bricktransporter.feature.task.ui.component.DeviceMapDownloadSelectionDialog
import com.sinelynx.bricktransporter.feature.task.ui.component.StepSelectPointsPanel
import com.sinelynx.bricktransporter.feature.task.ui.component.StepTotalPreviewPanel
import com.sinelynx.bricktransporter.feature.task.ui.component.WizardCancelConfirmDialog
import com.sinelynx.bricktransporter.feature.task.ui.component.WizardMapPanel
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardUiState
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardViewModel
import com.sinelynx.bricktransporter.feature.task.viewmodel.PointItem
import com.sinelynx.bricktransporter.feature.task.viewmodel.WizardStep

@Composable
fun NewTaskWizardRoute(
    viewModel: NewTaskWizardViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    NewTaskWizardScreen(
        uiState = uiState,
        onRegionSelect = viewModel::selectRegion,
        onMapSelect = viewModel::selectMap,
        onStartPointSelect = viewModel::setStartPoint,
        onAddDestPoint = viewModel::addDestPoint,
        onRemoveDestPoint = viewModel::removeDestPoint,
        onUpdateDestConfig = viewModel::updateDestPointConfig,
        onUpdateWaypoints = viewModel::updateWaypoints,
        onAddDeviceAssignment = viewModel::addDeviceAssignment,
        onUpdateDeviceAssignmentDevice = viewModel::updateDeviceAssignmentDevice,
        onUpdateDeviceAssignmentFloor = viewModel::updateDeviceAssignmentFloor,
        onRemoveDeviceAssignment = viewModel::removeDeviceAssignment,
        onRetryDeviceMapCheck = viewModel::retryDeviceMapCheck,
        onRequestDeviceMapDownload = viewModel::requestDeviceMapDownload,
        onSetAutoElevator = viewModel::setAutoAllocateElevator,
        onSelectElevator = viewModel::selectElevator,
        onRetryElevators = viewModel::loadElevators,
        onToggleMapDownloadDevice = viewModel::toggleMapDownloadDevice,
        onDismissMapDownloadSelection = viewModel::dismissMapDownloadSelection,
        onConfirmMapDownloadSelection = viewModel::confirmMapDownloadSelection,
        onUpdateTaskName = viewModel::updateTaskName,
        onPrevious = viewModel::toPreviousStep,
        onNext = viewModel::toNextStep,
        onSave = viewModel::saveAndPublishTask,
        onCancel = viewModel::cancelAndExit,
        getPointsForMap = viewModel::getPointsForMap,
        onEmergencyStop = viewModel::setEmergencyStop,
        modifier = modifier
    )
}

@Composable
fun NewTaskWizardScreen(
    uiState: NewTaskWizardUiState,
    onRegionSelect: (String) -> Unit,
    onMapSelect: (String) -> Unit,
    onStartPointSelect: (String?) -> Unit,
    onAddDestPoint: () -> Unit,
    onRemoveDestPoint: (String) -> Unit,
    onUpdateDestConfig: (String, String, String, Int) -> Unit,
    onUpdateWaypoints: (String, Boolean, List<String>, List<String>) -> Unit,
    onAddDeviceAssignment: () -> Unit = {},
    onUpdateDeviceAssignmentDevice: (String, String) -> Unit = { _, _ -> },
    onUpdateDeviceAssignmentFloor: (String, String?) -> Unit = { _, _ -> },
    onRemoveDeviceAssignment: (String) -> Unit = {},
    onRetryDeviceMapCheck: (String) -> Unit = {},
    onRequestDeviceMapDownload: (String) -> Unit = {},
    onSetAutoElevator: (Boolean) -> Unit = {},
    onSelectElevator: (String) -> Unit = {},
    onRetryElevators: () -> Unit = {},
    onToggleMapDownloadDevice: (String) -> Unit = {},
    onDismissMapDownloadSelection: () -> Unit = {},
    onConfirmMapDownloadSelection: () -> Unit = {},
    onUpdateTaskName: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    getPointsForMap: (String) -> List<PointItem>,
    onEmergencyStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCancelConfirm by remember { mutableStateOf(false) }
    var showEmergencyConfirm by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { showCancelConfirm = true },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFFD1DBE8), Color(0xFFEBEEF2))
                    )
                )
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            // 顶部面包屑进度丸子与状态栏
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Box(
                    modifier = Modifier.align(Alignment.CenterStart)
                ) {
                    WizardStepBreadcrumbs(step = uiState.currentStep)
                }

                EmergencyPill(
                    onClick = { showEmergencyConfirm = true },
                    modifier = Modifier.align(Alignment.Center)
                )

                Box(
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    DeviceStatusBar()
                }
            }

            // 中部大面板 (左右分栏)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 58.dp, bottom = 78.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 左侧常驻地图区域 (560dp x 426dp)
                Box(
                    modifier = Modifier
                        .size(width = 560.dp, height = 426.dp)
                ) {
                    WizardMapPanel(
                        uiState = uiState,
                        onRegionSelect = onRegionSelect,
                        regionSelectionEnabled = uiState.currentStep != WizardStep.Preview,
                    )
                }

                // 右侧配置区域 (336dp x 428dp)
                val usesDesignPanel = uiState.currentStep != WizardStep.SelectPoints
                val panelShape = RoundedCornerShape(if (usesDesignPanel) 16.dp else 24.dp)
                Box(
                    modifier = Modifier
                        .size(width = 336.dp, height = 428.dp)
                        .then(
                            if (usesDesignPanel) {
                                Modifier.shadow(2.dp, panelShape, clip = false)
                            } else {
                                Modifier
                            }
                        )
                        .clip(panelShape)
                        .background(Color.White)
                        .then(
                            if (usesDesignPanel) {
                                Modifier.border(2.dp, Color.White, panelShape)
                            } else {
                                Modifier.padding(20.dp)
                            }
                        )
                ) {
                    when (uiState.currentStep) {
                        WizardStep.SelectPoints -> {
                            StepSelectPointsPanel(
                                uiState = uiState,
                                onStartPointSelect = onStartPointSelect,
                                onAddDestPoint = onAddDestPoint,
                                onRemoveDestPoint = onRemoveDestPoint,
                                onUpdateDestConfig = onUpdateDestConfig,
                                onUpdateWaypoints = onUpdateWaypoints,
                                getPointsForMap = getPointsForMap
                            )
                        }
                        WizardStep.SelectDevices -> {
                            StepSelectDevicesPanel(
                                uiState = uiState,
                                onAddDeviceAssignment = onAddDeviceAssignment,
                                onUpdateDeviceAssignmentDevice = onUpdateDeviceAssignmentDevice,
                                onUpdateDeviceAssignmentFloor = onUpdateDeviceAssignmentFloor,
                                onRemoveDeviceAssignment = onRemoveDeviceAssignment,
                                onRetryDeviceMapCheck = onRetryDeviceMapCheck,
                                onRequestDeviceMapDownload = onRequestDeviceMapDownload,
                                onSetAutoElevator = onSetAutoElevator,
                                onSelectElevator = onSelectElevator,
                                onRetryElevators = onRetryElevators,
                            )
                        }
                        WizardStep.Preview -> {
                            StepTotalPreviewPanel(
                                uiState = uiState,
                                onUpdateTaskName = onUpdateTaskName,
                                getPointsForMap = getPointsForMap
                            )
                        }
                    }
                }
            }

            // 底部操作区 (左下角取消，右下角上一步/下一步/保存)
            WizardBottomActions(
                step = uiState.currentStep,
                isSubmitting = uiState.submissionState == com.sinelynx.bricktransporter.feature.task.viewmodel.TaskSubmissionState.Submitting,
                onCancel = { showCancelConfirm = true },
                onPrevious = onPrevious,
                onNext = onNext,
                onSave = onSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(bottom = 12.dp)
            )

            if (showCancelConfirm) {
                WizardCancelConfirmDialog(
                    onConfirm = {
                        showCancelConfirm = false
                        onCancel()
                    },
                    onCancel = { showCancelConfirm = false }
                )
            }

            if (showEmergencyConfirm) {
                WizardEmergencyConfirmDialog(
                    onConfirm = {
                        showEmergencyConfirm = false
                        onEmergencyStop()
                    },
                    onCancel = { showEmergencyConfirm = false }
                )
            }

            uiState.mapDownloadSelection?.let { selection ->
                DeviceMapDownloadSelectionDialog(
                    selection = selection,
                    devices = uiState.availableDevices,
                    onToggleDevice = onToggleMapDownloadDevice,
                    onDismiss = onDismissMapDownloadSelection,
                    onConfirm = onConfirmMapDownloadSelection,
                )
            }

            if (uiState.mapDownloadProgress != null) {
                DeviceMapDownloadProgressDialog()
            }
        }
    }
}

// 顶部步骤面包屑组件
@Composable
private fun WizardStepBreadcrumbs(
    step: WizardStep,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .shadow(2.dp, RoundedCornerShape(1000.dp))
            .clip(RoundedCornerShape(1000.dp))
            .background(Color(0xFFE5EAF1))
            .border(1.dp, Color(0x80FFFFFF), RoundedCornerShape(1000.dp))
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(Color(0xFF00A0E9), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = com.sinelynx.bricktransporter.feature.common.R.drawable.ic_task_start),
                contentDescription = null,
                modifier = Modifier.size(12.dp)
            )
        }
        StepPillText("1.选择点位", active = true)
        StepPillText(">", active = step != WizardStep.SelectPoints)
        StepPillText("2.选择设备", active = step != WizardStep.SelectPoints)
        StepPillText(">", active = step == WizardStep.Preview)
        StepPillText("3.总览", active = step == WizardStep.Preview)
    }
}

@Composable
private fun StepPillText(text: String, active: Boolean) {
    Text(
        text = text,
        fontSize = 14.sp,
        color = if (active) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun WizardBottomActions(
    step: WizardStep,
    isSubmitting: Boolean,
    onCancel: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        WizardActionButton(
            text = "✕  取消",
            background = Color(0xFFD82B2A),
            textColor = Color.White,
            onClick = onCancel
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (step != WizardStep.SelectPoints) {
                WizardActionButton(
                    text = "◀  上一步",
                    background = Color(0xFFF6F8FB),
                    textColor = Color(0xFF202937),
                    onClick = onPrevious
                )
            }
            WizardActionButton(
                text = if (step == WizardStep.Preview && isSubmitting) "正在发送..." else if (step == WizardStep.Preview) "▶  保存" else "▶  下一步",
                background = Color(0xFF00A0E9),
                textColor = Color.White,
                enabled = !isSubmitting,
                onClick = if (step == WizardStep.Preview) onSave else onNext,
            )
        }
    }
}

@Composable
private fun WizardActionButton(
    text: String,
    background: Color,
    textColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(width = 200.dp, height = 56.dp)
            .shadow(4.dp, RoundedCornerShape(1000.dp))
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun EmergencyPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(1000.dp))
            .background(Color(0x1AD82B2A))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OctagonIcon(
            modifier = Modifier.size(14.dp),
            color = Color(0xFFD82B2A)
        )
        Text(
            text = "紧急制动",
            color = Color(0xFFD82B2A),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun WizardEmergencyConfirmDialog(
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x4D000000)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .size(width = 480.dp, height = 400.dp)
                    .clip(RoundedCornerShape(48.dp))
                    .background(Color.White)
                    .padding(horizontal = 40.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 红色警告圆圈图标
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(RoundedCornerShape(100.dp))
                        .background(Color(0xFFFFE2E2)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "!",
                        color = Color(0xFFD82B2A),
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "确定执行紧急制动？",
                    color = Color(0xFF202937),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "点击确定将立即发送紧急制动命令给设备，\n所有设备的运行将被迫停止！",
                    textAlign = TextAlign.Center,
                    color = Color(0x809DA3AF),
                    fontSize = 18.sp,
                    lineHeight = 24.sp
                )

                Spacer(modifier = Modifier.weight(1f))

                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    WizardConfirmButton(
                        text = "取 消",
                        background = Color(0xFFE5E7EB),
                        textColor = Color(0x80202937),
                        onClick = onCancel
                    )
                    WizardConfirmButton(
                        text = "确 定",
                        background = Color(0xFFD82B2A),
                        textColor = Color.White,
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardConfirmButton(
    text: String,
    background: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(width = 180.dp, height = 64.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(background)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
    }
}

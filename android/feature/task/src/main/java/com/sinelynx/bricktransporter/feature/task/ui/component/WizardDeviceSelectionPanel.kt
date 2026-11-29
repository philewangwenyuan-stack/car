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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinelynx.bricktransporter.feature.task.R
import com.sinelynx.bricktransporter.feature.task.viewmodel.DeviceAssignmentConfig
import com.sinelynx.bricktransporter.feature.task.viewmodel.DeviceInfo
import com.sinelynx.bricktransporter.feature.task.viewmodel.DeviceMapCheckState
import com.sinelynx.bricktransporter.feature.task.viewmodel.MapDownloadSelectionState
import com.sinelynx.bricktransporter.feature.task.viewmodel.NewTaskWizardUiState
import com.sinelynx.bricktransporter.feature.task.viewmodel.ProjectRegionOption

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val DevicePanelTextColor = Color(0xFF202937)
private val DevicePanelLabelColor = Color(0xFF6D737D)
private val DeviceFieldShape = RoundedCornerShape(8.dp)

/** 第二步展示设备指派、楼层设置及跨楼层电梯分配方式。 */
@Composable
internal fun StepSelectDevicesPanel(
    uiState: NewTaskWizardUiState,
    onAddDeviceAssignment: () -> Unit = {},
    onUpdateDeviceAssignmentDevice: (String, String) -> Unit = { _, _ -> },
    onUpdateDeviceAssignmentFloor: (String, String?) -> Unit = { _, _ -> },
    onRemoveDeviceAssignment: (String) -> Unit = {},
    onRetryDeviceMapCheck: (String) -> Unit = {},
    onRequestDeviceMapDownload: (String) -> Unit = {},
    onSetAutoElevator: (Boolean) -> Unit = {},
    onSelectElevator: (String) -> Unit = {},
    onRetryElevators: () -> Unit = {},
) {
    val density = LocalDensity.current
    var elevatorMenuExpanded by remember { mutableStateOf(false) }
    var elevatorBoxWidth by remember { mutableStateOf(0.dp) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 24.dp),
        ) {
            Text(
                text = "选择设备",
                color = DevicePanelTextColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Box(
                modifier = Modifier.fillMaxWidth().height(1.dp)
                    .background(Color(0xFFE6E6E6)).align(Alignment.BottomCenter),
            )
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // 指派设备标头及 + 按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "设备",
                    color = DevicePanelLabelColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )

                // 蓝色 + 按钮
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF00A0E9))
                        .clickable { onAddDeviceAssignment() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "新增指派设备",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 已指派设备与楼层卡片列表
            if (uiState.assignedDeviceConfigs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF8FAFC)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "未指派设备，请点击右上角新增", color = Color(0xFF94A3B8), fontSize = 13.sp)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    uiState.assignedDeviceConfigs.forEach { config ->
                        val assignedOtherDeviceIds = uiState.assignedDeviceConfigs
                            .filter { it.instanceId != config.instanceId }
                            .map { it.deviceId }
                            .toSet()
                        val availableForThisCard = uiState.availableDevices
                            .filter {
                                (it.isAvailableForAssignment || it.id == config.deviceId) &&
                                    (it.id !in assignedOtherDeviceIds || it.id == config.deviceId)
                            }

                        DeviceAssignmentCard(
                            config = config,
                            availableDevices = availableForThisCard,
                            regionOptions = uiState.regionOptions,
                            onUpdateDevice = { newDevId -> onUpdateDeviceAssignmentDevice(config.instanceId, newDevId) },
                            onUpdateFloor = { newFloorId -> onUpdateDeviceAssignmentFloor(config.instanceId, newFloorId) },
                            mapCheckState = uiState.deviceMapCheckStates[config.deviceId],
                            operationsEnabled = uiState.mapDownloadProgress == null,
                            onRetryMapCheck = { onRetryDeviceMapCheck(config.deviceId) },
                            onDownloadMap = { onRequestDeviceMapDownload(config.deviceId) },
                            onRemove = { onRemoveDeviceAssignment(config.instanceId) },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            if (uiState.isCrossFloor) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "电梯",
                        color = DevicePanelLabelColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(20.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (uiState.autoAllocateElevator) Color(0xFF00A0E9) else Color.White)
                                .border(
                                    1.dp,
                                    if (uiState.autoAllocateElevator) Color(0xFF00A0E9) else Color(0xFFC4C4C4),
                                    RoundedCornerShape(2.dp),
                                )
                                .clickable { onSetAutoElevator(!uiState.autoAllocateElevator) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (uiState.autoAllocateElevator) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "自动分配电梯",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = "自动分配",
                            color = DevicePanelTextColor,
                            fontSize = 13.sp,
                        )
                    }
                }

                if (!uiState.autoAllocateElevator) {
                    Spacer(modifier = Modifier.height(10.dp))
                    val selectedElevator = uiState.availableElevators
                        .firstOrNull { it.deviceCode == uiState.selectedElevatorDeviceCode }
                    val elevatorText = when {
                        uiState.isElevatorLoading -> "正在加载电梯..."
                        uiState.elevatorLoadError != null -> "加载失败，点击重试"
                        uiState.availableElevators.isEmpty() -> "暂无可用电梯"
                        else -> selectedElevator?.deviceCode ?: "请选择电梯"
                    }
                    val canOpenElevatorMenu = !uiState.isElevatorLoading &&
                        uiState.elevatorLoadError == null &&
                        uiState.availableElevators.isNotEmpty()

                    Box(
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                            .clip(DeviceFieldShape)
                            .border(1.dp, Color(0xFFC4C4C4), DeviceFieldShape)
                            .clickable {
                                if (uiState.elevatorLoadError != null) {
                                    onRetryElevators()
                                } else if (canOpenElevatorMenu) {
                                    elevatorMenuExpanded = true
                                }
                            }
                            .onGloballyPositioned { coordinates ->
                                elevatorBoxWidth = with(density) { coordinates.size.width.toDp() }
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = elevatorText,
                                color = if (selectedElevator == null) Color(0xFF9DA3AF) else DevicePanelTextColor,
                                fontSize = 14.sp,
                            )
                            Icon(
                                painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                                contentDescription = "选择电梯",
                                tint = Color(0xFFC4C4C4),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        CustomDropdownMenu(
                            expanded = elevatorMenuExpanded,
                            onDismissRequest = { elevatorMenuExpanded = false },
                            modifier = Modifier.width(elevatorBoxWidth),
                        ) {
                            uiState.availableElevators.forEach { elevator ->
                                CustomDropdownMenuItem(
                                    text = elevator.deviceCode,
                                    onClick = {
                                        onSelectElevator(elevator.deviceCode)
                                        elevatorMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DeviceAssignmentCard(
    config: DeviceAssignmentConfig,
    availableDevices: List<com.sinelynx.bricktransporter.feature.task.viewmodel.DeviceInfo>,
    regionOptions: List<ProjectRegionOption>,
    onUpdateDevice: (String) -> Unit,
    onUpdateFloor: (String?) -> Unit,
    onRemove: () -> Unit,
    mapCheckState: DeviceMapCheckState?,
    operationsEnabled: Boolean,
    onRetryMapCheck: () -> Unit,
    onDownloadMap: () -> Unit,
) {
    val density = LocalDensity.current
    var deviceMenuExpanded by remember { mutableStateOf(false) }
    var floorMenuExpanded by remember { mutableStateOf(false) }
    var deviceBoxWidth by remember { mutableStateOf(0.dp) }
    var floorBoxWidth by remember { mutableStateOf(0.dp) }

    val currentDeviceName = availableDevices.find { it.id == config.deviceId }?.name ?: config.deviceId
    val currentFloorName = regionOptions.find { it.id == config.floorId }?.pathName

    Row(
        modifier = Modifier
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 第 1 行：设备选择框
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(DeviceFieldShape)
                    .border(1.dp, Color(0xFFC4C4C4), DeviceFieldShape)
                    .clickable(enabled = operationsEnabled) { deviceMenuExpanded = true }
                    .onGloballyPositioned { coordinates ->
                        deviceBoxWidth = with(density) { coordinates.size.width.toDp() }
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = currentDeviceName,
                        color = DevicePanelTextColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Icon(
                        painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                        contentDescription = "选择设备",
                        tint = Color(0xFFC4C4C4),
                        modifier = Modifier.size(12.dp)
                    )
                }

                CustomDropdownMenu(
                    expanded = deviceMenuExpanded,
                    onDismissRequest = { deviceMenuExpanded = false },
                    modifier = Modifier.width(deviceBoxWidth)
                ) {
                    availableDevices.forEach { dev ->
                        CustomDropdownMenuItem(
                            text = dev.name,
                            onClick = {
                                onUpdateDevice(dev.id)
                                deviceMenuExpanded = false
                            }
                        )
                    }
                }
            }

            // 第 2 行：楼层选择框
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(DeviceFieldShape)
                    .border(1.dp, Color(0xFFC4C4C4), DeviceFieldShape)
                    .clickable(enabled = operationsEnabled) { floorMenuExpanded = true }
                    .onGloballyPositioned { coordinates ->
                        floorBoxWidth = with(density) { coordinates.size.width.toDp() }
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = currentFloorName ?: "请选择",
                        color = if (currentFloorName == null) Color(0xFF9DA3AF) else DevicePanelTextColor,
                        fontSize = 14.sp,
                        fontWeight = if (currentFloorName == null) FontWeight.Normal else FontWeight.Medium
                    )
                    Icon(
                        painter = painterResource(id = R.drawable.ic_dropdown_arrow),
                        contentDescription = "选择楼层",
                        tint = Color(0xFFC4C4C4),
                        modifier = Modifier.size(12.dp)
                    )
                }

                CustomDropdownMenu(
                    expanded = floorMenuExpanded,
                    onDismissRequest = { floorMenuExpanded = false },
                    modifier = Modifier.width(floorBoxWidth)
                ) {
                    if (regionOptions.isEmpty()) {
                        CustomDropdownMenuItem(
                            text = "暂无项目楼层",
                            onClick = { floorMenuExpanded = false }
                        )
                    } else {
                        regionOptions.forEach { region ->
                            CustomDropdownMenuItem(
                                text = region.pathName,
                                onClick = {
                                    onUpdateFloor(region.id)
                                    floorMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            DeviceMapCheckHint(
                state = mapCheckState,
                enabled = operationsEnabled,
                onRetry = onRetryMapCheck,
                onDownload = onDownloadMap,
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        // 右侧删除图标
        Box(
            modifier = Modifier
                .size(36.dp)
                .clickable(enabled = operationsEnabled, onClick = onRemove),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "删除指派",
                tint = Color(0xFFA5ACB9),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun DeviceMapCheckHint(
    state: DeviceMapCheckState?,
    enabled: Boolean,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
) {
    when (state) {
        null, DeviceMapCheckState.Checking -> {
            Text(
                text = "正在检测设备地图...",
                color = Color(0xFF9DA3AF),
                fontSize = 12.sp,
            )
        }
        DeviceMapCheckState.Ready -> Unit
        is DeviceMapCheckState.Missing -> {
            DeviceMapNotice(
                message = "检测到设备无地图",
                action = "去下载",
                enabled = enabled,
                onAction = onDownload,
            )
        }
        is DeviceMapCheckState.Failed -> {
            DeviceMapNotice(
                message = "地图检测失败",
                action = "重试",
                enabled = enabled,
                onAction = onRetry,
            )
        }
    }
}

@Composable
private fun DeviceMapNotice(
    message: String,
    action: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFFFFE3E3))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = message, color = Color(0xFF606875), fontSize = 12.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = action,
            color = if (enabled) Color(0xFF00A0E9) else Color(0xFF9DA3AF),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(enabled = enabled, onClick = onAction),
        )
    }
}

@Composable
internal fun DeviceMapDownloadSelectionDialog(
    selection: MapDownloadSelectionState,
    devices: List<DeviceInfo>,
    onToggleDevice: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0x99000000)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .size(width = 640.dp, height = 450.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Color.White)
                    .padding(horizontal = 48.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("地图下载", color = DevicePanelTextColor, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("请选择无地图设备下载地图", color = Color(0xFF999999), fontSize = 16.sp)
                Spacer(Modifier.height(20.dp))
                Text(
                    text = "设备列表",
                    color = DevicePanelTextColor,
                    fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    selection.candidateDeviceIds.forEach { deviceId ->
                        val selected = deviceId in selection.selectedDeviceIds
                        val name = devices.firstOrNull { it.id == deviceId }?.name ?: deviceId
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) Color(0xFF00A0E9) else Color.White)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) Color(0xFF00A0E9) else Color(0xFFE6E6E6),
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable { onToggleDevice(deviceId) }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = name,
                                color = if (selected) Color.White else DevicePanelTextColor,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    DeviceMapDialogButton(
                        text = "取 消",
                        background = Color(0xFFE5E7EB),
                        textColor = Color(0x80202937),
                        enabled = true,
                        onClick = onDismiss,
                    )
                    DeviceMapDialogButton(
                        text = "确 定",
                        background = Color(0xFF00A0E9),
                        textColor = Color.White,
                        enabled = selection.selectedDeviceIds.isNotEmpty(),
                        onClick = onConfirm,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DeviceMapDownloadProgressDialog() {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0x99000000)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(480.dp)
                    .clip(RoundedCornerShape(48.dp))
                    .background(Color.White)
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                CircularProgressIndicator(
                    color = Color(0xFF00A0E9),
                    modifier = Modifier.size(64.dp),
                )
                Text(
                    text = "地图下载中...",
                    color = DevicePanelTextColor,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "请保持屏幕亮起，不要关机、断开网络或关闭应用",
                    color = Color(0xFF999999),
                    fontSize = 20.sp,
                    lineHeight = 28.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun DeviceMapDialogButton(
    text: String,
    background: Color,
    textColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 180.dp, height = 64.dp)
            .clip(RoundedCornerShape(1000.dp))
            .background(if (enabled) background else Color(0xFFBFDCE9))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = textColor, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

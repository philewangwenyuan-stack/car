package com.sinelynx.bricktransporter.feature.main.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.sinelynx.bricktransporter.core.designsystem.theme.LogoIcon
import com.sinelynx.bricktransporter.core.util.`package`.PackageUtils
import com.sinelynx.bricktransporter.feature.common.component.DeviceStatusBar
import com.sinelynx.bricktransporter.feature.common.component.ConfirmOverlayDialog
import com.sinelynx.bricktransporter.feature.common.component.EmergencyStopTopBar
import com.sinelynx.bricktransporter.feature.main.R
import com.sinelynx.bricktransporter.feature.main.viewmodel.HomeModuleTab
import com.sinelynx.bricktransporter.feature.main.viewmodel.HomeViewModel
import com.sinelynx.bricktransporter.feature.map.ui.MapHomeScreen
import com.sinelynx.bricktransporter.feature.map.ui.CloudMapManageScreen
import com.sinelynx.bricktransporter.feature.map.viewmodel.CloudMapManageViewModel
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapHomeViewModel
import com.sinelynx.bricktransporter.feature.monitor.ui.MonitorRoute
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.MonitorViewModel
import com.sinelynx.bricktransporter.feature.setting.ui.SettingScreen
import com.sinelynx.bricktransporter.feature.setting.viewmodel.SettingViewModel
import com.sinelynx.bricktransporter.feature.task.ui.TaskRoute
import com.sinelynx.bricktransporter.feature.task.viewmodel.TaskViewModel
import com.sinelynx.bricktransporter.feature.common.R as CommonR
import com.sinelynx.bricktransporter.feature.main.ui.component.DeviceLocationDialog
import com.sinelynx.bricktransporter.feature.debug.ui.DebugModeTopBarEntry
import com.sinelynx.bricktransporter.feature.debug.ui.MqttDebugPanelRoute

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onCloudDownload: (String) -> Unit,
    onAddMap: (String, String) -> Unit,
    onEditMap: (String, String, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val homeState by viewModel.uiState.collectAsState()
    val deviceLocationDialogState by viewModel.deviceLocationDialogState.collectAsState()
    val floorOptions by viewModel.floorOptions.collectAsState()
    val mapHomeViewModel: MapHomeViewModel = hiltViewModel()
    val mapState by mapHomeViewModel.uiState.collectAsState()
    var showEmergencyConfirmDialog by remember { mutableStateOf(false) }
    // MQTT_DEBUG_MODE - 上线前与下面两个调试 UI 插槽一并删除。
    var showMqttDebugPanel by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFD1DBE8), Color(0xFFEBEEF2))
                )
            )
            .padding(horizontal = 24.dp, vertical = 14.dp)
    ) {
        DeviceLocationDialog(
            visible = deviceLocationDialogState.visible,
            devices = deviceLocationDialogState.devices,
            floorOptions = floorOptions,
            isSubmitting = deviceLocationDialogState.isSubmitting,
            onToggleExpand = viewModel::toggleDeviceLocationItemExpanded,
            onSelectFloor = viewModel::selectDeviceFloor,
            onConfirm = viewModel::confirmDeviceLocations,
            onDismiss = viewModel::dismissDeviceLocationDialog,
        )

        HomeTopBar(
            accountName = homeState.accountName,
            onCloseClick = {},
            onEmergencyClick = { showEmergencyConfirmDialog = true },
            debugContent = {
                DebugModeTopBarEntry(
                    isAdmin = homeState.isAdmin,
                    onOpen = { showMqttDebugPanel = true },
                )
            },
        )

        LeftRail(
            selectedTab = homeState.selectedTab,
            onTabSelected = viewModel::onTabSelected,
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(y = 62.dp)
        )

        when (homeState.selectedTab) {
            HomeModuleTab.CloudMap -> {
                val cloudMapManageViewModel: CloudMapManageViewModel = hiltViewModel()
                val cloudMapState by cloudMapManageViewModel.uiState.collectAsState()
                CloudMapManageScreen(
                    uiState = cloudMapState,
                    onFloorSelect = cloudMapManageViewModel::selectFloor,
                    onEnter = cloudMapManageViewModel::onEnter,
                    onEditMap = onEditMap,
                    onDeleteMap = cloudMapManageViewModel::deleteMap,
                    onShowSyncDialog = cloudMapManageViewModel::showSyncDialog,
                    onDismissSyncDialog = cloudMapManageViewModel::dismissSyncDialog,
                    onSyncModeSelect = cloudMapManageViewModel::selectSyncMode,
                    onConfirmSync = cloudMapManageViewModel::syncToLocalDevice,
                    isAdmin = homeState.isAdmin,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .padding(start = 80.dp, top = 64.dp, end = 10.dp),
                )
            }

            HomeModuleTab.Map -> {
                MapHomeScreen(
                    uiState = mapState,
                    onDeviceSelect = mapHomeViewModel::selectDevice,
                    onToggleFloorMenu = mapHomeViewModel::toggleFloorMenu,
                    onDismissFloorMenu = mapHomeViewModel::dismissFloorMenu,
                    onCloudDownload = onCloudDownload,
                    onFloorSelect = mapHomeViewModel::selectFloor,
                    onEnter = mapHomeViewModel::requestMapCatalogOnEnter,
                    onLeave = mapHomeViewModel::onLeave,
                    onRequestCreateMap = mapHomeViewModel::requestCreateMap,
                    onRequestLocalCreate = mapHomeViewModel::requestLocalCreate,
                    onDismissCreateDialog = mapHomeViewModel::dismissCreateDialog,
                    onCreateFloorSelected = { floorId ->
                        mapHomeViewModel.consumeLocalCreateSelection(floorId)?.let { (floor, device) ->
                            onAddMap(floor, device)
                        }
                    },
                    onSyncMap = mapHomeViewModel::uploadMapByMapId,
                    onDeleteMap = mapHomeViewModel::deleteMapByMapId,
                    isAdmin = homeState.isAdmin,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .padding(start = 80.dp, top = 64.dp, end = 10.dp)
                )
            }

            HomeModuleTab.DeviceHome -> {
                val monitorViewModel: MonitorViewModel = hiltViewModel()
                MonitorRoute(
                    viewModel = monitorViewModel,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .padding(start = 80.dp, top = 64.dp, end = 10.dp)
                )
            }

            HomeModuleTab.Task -> {
                val taskViewModel: TaskViewModel = hiltViewModel()
                TaskRoute(
                    viewModel = taskViewModel,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .padding(start = 80.dp, top = 64.dp, end = 10.dp)
                )
            }

            HomeModuleTab.Robot -> {
                val settingViewModel: SettingViewModel = hiltViewModel()
                SettingScreen(
                    viewModel = settingViewModel,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .padding(start = 80.dp, top = 64.dp, end = 10.dp)
                )
            }

        }

        if (showEmergencyConfirmDialog) {
            ConfirmOverlayDialog(
                title = stringResource(R.string.home_emergency_confirm_title),
                message = stringResource(R.string.home_emergency_confirm_message),
                confirmText = stringResource(R.string.common_confirm),
                cancelText = stringResource(R.string.common_cancel),
                onConfirm = {
                    showEmergencyConfirmDialog = false
                    //发送紧急制动命令
                    viewModel.setEmergencyStop()
                },
                onCancel = { showEmergencyConfirmDialog = false }
            )
        }

        // MQTT_DEBUG_MODE - 独立右侧观测面板，不参与现有业务状态。
        MqttDebugPanelRoute(
            visible = showMqttDebugPanel,
            onDismiss = { showMqttDebugPanel = false },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .padding(top = 54.dp),
        )
    }
}

@Composable
private fun HomeTopBar(
    accountName: String,
    onCloseClick: () -> Unit,
    onEmergencyClick: () -> Unit,
    debugContent: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val versionName = remember(context) {
        PackageUtils.getCurrentVersionName(context)
    }

    EmergencyStopTopBar(
        onEmergencyStopClick = onEmergencyClick,
        emergencyStopText = stringResource(R.string.home_emergency_stop),
        startContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    LogoIcon(size = 32.dp, res = CommonR.drawable.ic_topabr_logo)
                }
                Text(
                    text = stringResource(R.string.home_app_title),
                    fontSize = 20.sp,
                    color = Color(0xFF202937),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 12.dp)
                )
                if (versionName.isNotBlank()) {
                    Text(
                        text = "v ${versionName.removePrefix("v")}",
                        fontSize = 12.sp,
                        color = Color(0xFF64748B),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        },
        endContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                debugContent()
                DeviceStatusBar()
                if (accountName.isNotBlank()) {
                    Text(
                        text = accountName,
                        fontSize = 14.sp,
                        color = Color(0xFF202937),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                /*Box(
                    modifier = Modifier.clip(CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_home_close),
                        contentDescription = stringResource(R.string.home_close_content_description),
                        tint = Color.Unspecified,
                        modifier = Modifier
                            .size(36.dp)
                            .clickable(onClick = onCloseClick)
                    )
                }*/
            }
        },
    )
}

@Composable
private fun LeftRail(
    selectedTab: HomeModuleTab,
    onTabSelected: (HomeModuleTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        HomeModuleTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) Color(0xFF00A0E9) else Color.Transparent)
                    .clickable { onTabSelected(tab) },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = tab.iconRes()),
                    contentDescription = tab.label,
                    colorFilter = if (selected) {
                        ColorFilter.tint(Color.White)
                    } else {
                        ColorFilter.tint(Color(0xFF9DA3AF))
                    },
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

private fun HomeModuleTab.iconRes(): Int = when (this) {
    HomeModuleTab.DeviceHome -> R.drawable.ic_device_unchecked
    HomeModuleTab.CloudMap,
    HomeModuleTab.Map -> R.drawable.ic_map_unchecked
    HomeModuleTab.Task -> R.drawable.ic_task_unchecked
    HomeModuleTab.Robot -> R.drawable.ic_setting_unchecked
}

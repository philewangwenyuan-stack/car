package com.sinelynx.bricktransporter.feature.setting.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sinelynx.bricktransporter.feature.setting.ui.component.AddDeviceScanDialog
import com.sinelynx.bricktransporter.feature.setting.ui.component.AddOrEditAccountDialog
import com.sinelynx.bricktransporter.feature.setting.ui.component.ConfigDispatchDialog
import com.sinelynx.bricktransporter.feature.setting.ui.component.DeviceConfigProgressDialog
import com.sinelynx.bricktransporter.feature.setting.viewmodel.DeviceItem
import com.sinelynx.bricktransporter.feature.setting.viewmodel.SettingTab
import com.sinelynx.bricktransporter.feature.setting.viewmodel.SettingViewModel
import com.sinelynx.bricktransporter.feature.setting.viewmodel.ConfigSession
import com.sinelynx.bricktransporter.feature.setting.viewmodel.ConfigState
import com.sinelynx.bricktransporter.feature.setting.viewmodel.DiscoveredDevice
import com.sinelynx.bricktransporter.feature.debug.ui.DebugModeSettingEntry
import com.sinelynx.bricktransporter.core.model.entity.Account
import com.sinelynx.bricktransporter.core.model.entity.User
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

@Composable
fun SettingScreen(
    viewModel: SettingViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()

    var showAddDeviceScanDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val permissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (showAddDeviceScanDialog) {
            if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
                viewModel.startDeviceScan()
            } else {
                viewModel.onScanPermissionDenied()
            }
        }
    }
    val requestScan = {
        if (permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            viewModel.startDeviceScan()
        } else {
            permissionLauncher.launch(permissions)
        }
    }
    var selectedNewDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var showBatchEditDialog by remember { mutableStateOf(false) }
    var configuringDevice by remember { mutableStateOf<DeviceItem?>(null) }
    var deletingDevice by remember { mutableStateOf<DeviceItem?>(null) }

    Row(
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // 左侧导航栏卡片
        Column(
            modifier = Modifier
                .width(220.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFFF6F8FB))
                .border(2.dp, Color.White, RoundedCornerShape(24.dp))
                .padding(vertical = 24.dp, horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingTab.entries
                .filter { tab -> tab != SettingTab.DebugMode || uiState.isAdmin }
                .forEach { tab ->
                val isSelected = tab == uiState.selectedTab
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) Color(0xFF0091FF) else Color.Transparent)
                        .clickable { viewModel.selectTab(tab) }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = tab.label,
                        color = if (isSelected) Color.White else Color(0xFF262626),
                        fontSize = 15.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }

        }

        // 右侧主内容区卡片
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFFF6F8FB))
                .border(2.dp, Color.White, RoundedCornerShape(24.dp))
                .padding(vertical = 20.dp, horizontal = 24.dp)
        ) {
            when (uiState.selectedTab) {
                SettingTab.DeviceManagement -> {
                    DeviceManagementContent(
                        devices = uiState.devices,
                        isAllSelected = uiState.isAllSelected,
                        onAddClick = {
                            showAddDeviceScanDialog = true
                            requestScan()
                        },
                        onEditClick = { configuringDevice = it },
                        onDeleteClick = { deletingDevice = it },
                        onToggleCheck = viewModel::toggleDeviceCheck,
                        onToggleAll = viewModel::toggleAllCheck,
                        onBatchEdit = { showBatchEditDialog = true },
                        isAdmin = uiState.isAdmin
                    )
                }
                SettingTab.AccountInfo -> {
                    AccountInfoContent(
                        currentUser = uiState.currentUser,
                        accounts = uiState.accounts,
                        isAdmin = uiState.isAdmin,
                        isLoggingOut = uiState.isLoggingOut,
                        onLogout = { viewModel.logout() },
                        onAddAccount = { viewModel.addAccount(it) },
                        onEditAccount = { viewModel.updateAccount(it) },
                        onDeleteAccount = { viewModel.deleteAccount(it) }
                    )
                }
                // MQTT_DEBUG_MODE - 上线前删除该设置入口。
                SettingTab.DebugMode -> {
                    DebugModeSettingEntry(modifier = Modifier.fillMaxSize())
                }
            }
        }
    }

    // 1级弹窗：添加设备扫描发现列表 Dialog
    if (showAddDeviceScanDialog) {
        AddDeviceScanDialog(
            scanState = uiState.scanState,
            discoveredDevices = uiState.discoveredDevices,
            onDismiss = {
                viewModel.stopDeviceScan()
                showAddDeviceScanDialog = false
            },
            onDeviceSelect = { device ->
                viewModel.stopDeviceScan()
                selectedNewDevice = device
                showAddDeviceScanDialog = false
            },
            onRescan = requestScan
        )
    }

    // 2级弹窗：下发配置并入网引导 Dialog
    selectedNewDevice?.let { device ->
        val subtitle = buildAnnotatedString {
            append("已连接蓝牙设备")
            withStyle(style = SpanStyle(color = Color(0xFF0091FF), fontWeight = FontWeight.Bold)) {
                append(device.name)
            }
        }
        ConfigDispatchDialog(
            title = "下发配置",
            subtitle = subtitle,
            onDismiss = { selectedNewDevice = null },
            onConfirm = { ssid, pass, ip, port ->
                viewModel.startConfiguring(
                    device.name,
                    ssid,
                    pass,
                    ip,
                    port,
                    ConfigSession(
                        isNewDevice = true,
                        deviceSn = device.name,
                        deviceAddress = device.address,
                    ),
                )
            }
        )
    }

    // 批量修改配置 Dialog
    val checkedCount = uiState.devices.count { it.isChecked }
    if (showBatchEditDialog) {
        val subtitle = buildAnnotatedString {
            append("已选择")
            withStyle(style = SpanStyle(color = Color(0xFF0091FF), fontWeight = FontWeight.Bold)) {
                append(checkedCount.toString())
            }
            append("台设备进行统一下发")
        }
        ConfigDispatchDialog(
            title = "批量修改配置",
            subtitle = subtitle,
            onDismiss = { showBatchEditDialog = false },
            onConfirm = { ssid, pass, ip, port ->
                viewModel.startConfiguring("", ssid, pass, ip, port, ConfigSession(isBatch = true))
            }
        )
    }

    // 单个编辑设备配置 Dialog
    configuringDevice?.let { device ->
        val subtitle = buildAnnotatedString {
            append("向设备 ")
            withStyle(style = SpanStyle(color = Color(0xFF0091FF), fontWeight = FontWeight.Bold)) {
                append(device.name)
            }
            append(" 下发配置")
        }
        ConfigDispatchDialog(
            title = "修改设备配置",
            subtitle = subtitle,
            onDismiss = { configuringDevice = null },
            onConfirm = { ssid, pass, ip, port ->
                viewModel.startConfiguring(device.name, ssid, pass, ip, port, ConfigSession(deviceId = device.id))
            }
        )
    }

    // 删除设备确认 Dialog
    deletingDevice?.let { device ->
        AlertDialog(
            onDismissRequest = { deletingDevice = null },
            title = { Text(text = "删除设备确认", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = { Text(text = "确定要删除设备 ${device.name}(MAC:${device.mac}) 吗？此操作无法撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteDevice(device.id)
                        deletingDevice = null
                    }
                ) {
                    Text(text = "确认", color = Color(0xFFD82B2A), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingDevice = null }) {
                    Text(text = "取消", color = Color(0xFF64748B))
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = Color.White
        )
    }

    if (uiState.configState != ConfigState.Idle) {
        DeviceConfigProgressDialog(
            configState = uiState.configState,
            logs = uiState.configLogs,
            onDismiss = {
                viewModel.resetConfigState()
            }
        )
    }
}

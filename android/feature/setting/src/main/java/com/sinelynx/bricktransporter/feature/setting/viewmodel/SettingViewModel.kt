package com.sinelynx.bricktransporter.feature.setting.viewmodel

import android.annotation.SuppressLint
import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.bluetooth.BluetoothHelper
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.entity.Account
import com.sinelynx.bricktransporter.core.model.entity.User
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.feature.setting.data.DeviceConfigurationPublisher
import com.sinelynx.bricktransporter.feature.setting.data.DeviceConfigurationRequest
import com.sinelynx.bricktransporter.feature.setting.data.DeviceConfigurationTopics
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.LaunchRoutes
import com.sinelynx.bricktransporter.navigation.routes.MapRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

enum class SettingTab(val label: String) {
    DeviceManagement("设备管理"),
    AccountInfo("账号信息"),
    // MQTT_DEBUG_MODE - 上线前与 feature:debug 一并删除。
    DebugMode("调试模式"),
}

data class SettingUiState(
    val selectedTab: SettingTab = SettingTab.DeviceManagement,
    val devices: List<DeviceItem> = emptyList(),
    val discoveredDevices: List<DiscoveredDevice> = emptyList(),
    val scanState: DeviceScanState = DeviceScanState.Idle,
    val configState: ConfigState = ConfigState.Idle,
    val configLogs: List<String> = emptyList(),
    val currentConfiguringSsid: String = "",
    val configSession: ConfigSession? = null,
    val currentUser: User? = null,
    val isAdmin: Boolean = false,
    val isLoggingOut: Boolean = false,
    val accounts: List<Account> = emptyList(),
) {
    val isAllSelected: Boolean
        get() = devices.isNotEmpty() && devices.all { it.isChecked }
}

@HiltViewModel
class SettingViewModel @Inject constructor(
    private val configurationPublisher: DeviceConfigurationPublisher,
    private val bluetoothHelper: BluetoothHelper,
    navigator: AppNavigator,
    appState: AppState,
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(SettingUiState())
    val uiState: StateFlow<SettingUiState> = _uiState.asStateFlow()
    private var scanJob: Job? = null
    private var configJob: Job? = null

    init {
        viewModelScope.launch {
            appState.userInfo.collect { user ->
                _uiState.update { state ->
                    if (state.isLoggingOut && user == null) {
                        state
                    } else {
                        val isAdmin = user?.role == "admin"
                        state.copy(
                            currentUser = user,
                            isAdmin = isAdmin,
                            accounts = appState.getAccountList(),
                            selectedTab = if (!isAdmin && state.selectedTab == SettingTab.DebugMode) {
                                SettingTab.DeviceManagement
                            } else {
                                state.selectedTab
                            },
                        )
                    }
                }
            }
        }
    }

    fun refreshAccounts() {
        _uiState.update { it.copy(accounts = appState.getAccountList()) }
    }

    fun addAccount(account: Account): Boolean = appState.addAccount(account).also {
        if (it) refreshAccounts()
    }

    fun updateAccount(account: Account): Boolean = appState.updateAccount(account).also {
        if (it) refreshAccounts()
    }

    fun deleteAccount(username: String) {
        if (appState.deleteAccount(username)) refreshAccounts()
    }

    fun logout() {
        if (_uiState.value.isLoggingOut) return
        _uiState.update { it.copy(isLoggingOut = true) }
        viewModelScope.launch {
            appState.logout()
                .onSuccess {
                    navigateAndCloseCurrent(
                        route = LaunchRoutes.Login,
                        currentRoute = MapRoutes.Home,
                    )
                }
                .onFailure {
                    _uiState.update { it.copy(isLoggingOut = false) }
                    ToastUtils.showError("退出登录失败，请重试")
                }
        }
    }

    fun selectTab(tab: SettingTab) {
        _uiState.update { state ->
            if (tab == SettingTab.DebugMode && !state.isAdmin) state else state.copy(selectedTab = tab)
        }
    }

    fun toggleDeviceCheck(deviceId: String) {
        _uiState.update { state ->
            state.copy(devices = state.devices.map {
                if (it.id == deviceId) it.copy(isChecked = !it.isChecked) else it
            })
        }
    }

    fun toggleAllCheck(checked: Boolean) {
        _uiState.update { state ->
            state.copy(devices = state.devices.map { it.copy(isChecked = checked) })
        }
    }

    fun onScanPermissionDenied() {
        _uiState.update {
            it.copy(scanState = DeviceScanState.Failed("请在系统应用权限中允许附近设备（Android 11 及以下允许位置），然后重新扫描"))
        }
    }

    @SuppressLint("MissingPermission")
    fun startDeviceScan() {
        stopDeviceScan(resetState = false)
        when {
            !bluetoothHelper.isBluetoothSupported() -> {
                _uiState.update {
                    it.copy(scanState = DeviceScanState.Failed("当前设备不支持蓝牙"))
                }
                return
            }
            !bluetoothHelper.isBluetoothEnabled() -> {
                _uiState.update {
                    it.copy(scanState = DeviceScanState.Failed("蓝牙未开启，请开启后重试"))
                }
                return
            }
        }

        _uiState.update {
            it.copy(
                scanState = DeviceScanState.Scanning,
                discoveredDevices = emptyList(),
            )
        }
        scanJob = viewModelScope.launch {
            val result = runCatching {
                withTimeoutOrNull(SCAN_TIMEOUT_MS) {
                    bluetoothHelper.startScanWithRssiFlow().collect { scanResult ->
                        val name = scanResult.device.name.orEmpty().trim()
                        if (!isSupportedDeviceName(name)) return@collect
                        val discovered = DiscoveredDevice(
                            name = name,
                            address = scanResult.device.address,
                            rssi = scanResult.rssi,
                        )
                        _uiState.update { state ->
                            val devices = state.discoveredDevices
                                .filterNot { it.address == discovered.address } + discovered
                            state.copy(devicesSortedBySignal = devices)
                        }
                    }
                }
            }
            bluetoothHelper.stopScan()
            result.exceptionOrNull()?.let { error ->
                if (error is CancellationException) throw error
            }
            result.onSuccess {
                _uiState.update { state ->
                    if (state.scanState is DeviceScanState.Scanning) {
                        state.copy(scanState = DeviceScanState.Completed)
                    } else state
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        scanState = DeviceScanState.Failed(
                            error.message?.takeIf(String::isNotBlank) ?: "蓝牙扫描失败",
                        ),
                    )
                }
            }
        }
    }

    fun stopDeviceScan(resetState: Boolean = true) {
        scanJob?.cancel()
        scanJob = null
        bluetoothHelper.stopScan()
        bluetoothHelper.clearOnDeviceFoundListener()
        if (resetState) {
            _uiState.update { it.copy(scanState = DeviceScanState.Idle) }
        }
    }

    fun startConfiguring(
        deviceSn: String,
        wifiSsid: String,
        wifiPass: String,
        serverIp: String,
        serverPort: String,
        session: ConfigSession,
    ) {
        configJob?.cancel()
        configJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    configState = ConfigState.Configuring,
                    currentConfiguringSsid = wifiSsid,
                    configLogs = listOf("正在向中控服务器发送设备配置…"),
                    configSession = session,
                )
            }

            val requestResult = runCatching {
                DeviceConfigurationRequest(
                    wifiSsid = wifiSsid,
                    wifiPassword = wifiPass,
                    serverIp = serverIp,
                    serverPort = serverPort.toIntOrNull()
                        ?: error("服务器端口格式不正确"),
                    topics = resolveTopics(session, deviceSn),
                )
            }.mapCatching { request ->
                configurationPublisher.publish(request).getOrThrow()
            }

            requestResult.onFailure { error ->
                if (error is CancellationException) throw error
                val message = error.message?.takeIf(String::isNotBlank) ?: "MQTT 配置下发失败"
                _uiState.update {
                    it.copy(
                        configState = ConfigState.Failed(message),
                        configLogs = listOf("配置请求发送失败：$message"),
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(
                    configState = ConfigState.AwaitingAcknowledgement,
                    configLogs = listOf(
                        "✓ 配置请求已发送至中控服务器",
                        "正在等待设备配置回执…",
                    ),
                )
            }

            delay(ACK_TIMEOUT_MS)
            _uiState.update { state ->
                if (state.configState is ConfigState.AwaitingAcknowledgement) {
                    state.copy(
                        configState = ConfigState.Failed("未收到设备配置回执"),
                        configLogs = state.configLogs + "✕ 等待设备配置回执超时",
                    )
                } else state
            }
        }
    }

    fun resetConfigState() {
        configJob?.cancel()
        configJob = null
        _uiState.update {
            it.copy(
                configState = ConfigState.Idle,
                configLogs = emptyList(),
                configSession = null,
            )
        }
    }

    fun deleteDevice(@Suppress("UNUSED_PARAMETER") deviceId: String) {
        ToastUtils.show("设备删除协议尚未接入")
    }

    override fun onCleared() {
        stopDeviceScan()
        configJob?.cancel()
        super.onCleared()
    }

    private fun resolveTopics(session: ConfigSession, fallbackDeviceSn: String): List<String> {
        return when {
            session.isNewDevice -> DeviceConfigurationTopics.forNewDevice(
                session.deviceSn ?: fallbackDeviceSn,
            )
            session.isBatch -> _uiState.value.devices
                .filter(DeviceItem::isChecked)
                .map { DeviceConfigurationTopics.forExistingDevice(it.mac) }
                .also { require(it.isNotEmpty()) { "未选择需要配置的设备" } }
            session.deviceId != null -> {
                val device = _uiState.value.devices.find { it.id == session.deviceId }
                    ?: error("未找到需要配置的设备")
                listOf(DeviceConfigurationTopics.forExistingDevice(device.mac))
            }
            else -> error("设备配置会话无效")
        }
    }

    private fun isSupportedDeviceName(name: String): Boolean {
        return name.startsWith("SC", ignoreCase = true) ||
            name.startsWith("SL", ignoreCase = true) ||
            name.contains("ESP", ignoreCase = true) ||
            name.contains("Robot", ignoreCase = true)
    }

    private fun SettingUiState.copy(devicesSortedBySignal: List<DiscoveredDevice>): SettingUiState {
        return copy(discoveredDevices = devicesSortedBySignal.sortedByDescending { it.rssi })
    }

    private companion object {
        const val SCAN_TIMEOUT_MS = 10_000L
        const val ACK_TIMEOUT_MS = 10_000L
    }
}

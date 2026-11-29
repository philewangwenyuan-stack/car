package com.sinelynx.bricktransporter.feature.setting.viewmodel

data class DeviceItem(
    val id: String,
    val name: String,
    val mac: String,
    val isChecked: Boolean = false,
    val isOnline: Boolean? = null,
)

data class DiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
)

sealed interface DeviceScanState {
    data object Idle : DeviceScanState
    data object Scanning : DeviceScanState
    data object Completed : DeviceScanState
    data class Failed(val message: String) : DeviceScanState
}

sealed interface ConfigState {
    data object Idle : ConfigState
    data object Configuring : ConfigState
    data object AwaitingAcknowledgement : ConfigState
    data class Failed(val errorMsg: String) : ConfigState
}

data class ConfigSession(
    val isNewDevice: Boolean = false,
    val deviceSn: String? = null,
    val deviceAddress: String? = null,
    val deviceId: String? = null,
    val isBatch: Boolean = false,
)

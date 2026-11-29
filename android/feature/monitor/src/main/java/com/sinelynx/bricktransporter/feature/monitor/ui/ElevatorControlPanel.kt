package com.sinelynx.bricktransporter.feature.monitor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelAction
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelStatus
import com.sinelynx.bricktransporter.feature.monitor.viewmodel.DeviceItemUiState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ElevatorControlPanel(
    devices: List<DeviceItemUiState>,
    connected: Boolean,
    request: suspend (String, ElevatorPanelAction, Int?) -> Result<ElevatorPanelStatus>,
    modifier: Modifier = Modifier,
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDevices by remember { mutableStateOf(false) }
    val device = devices.firstOrNull { it.id == selectedId }
        ?: devices.firstOrNull { it.online }
        ?: devices.firstOrNull()
    Surface(modifier = modifier, tonalElevation = 2.dp) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("电梯控制", style = MaterialTheme.typography.titleMedium)
            if (device == null) {
                Text("等待车辆上报仿真电梯", style = MaterialTheme.typography.bodySmall)
            } else {
                if (devices.size > 1) {
                    TextButton(onClick = { showDevices = true }) {
                        Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(expanded = showDevices, onDismissRequest = { showDevices = false }) {
                        devices.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.name) },
                                onClick = {
                                    selectedId = option.id
                                    showDevices = false
                                },
                            )
                        }
                    }
                }
                key(device.id, device.simulatedElevatorDeviceCode) {
                    ElevatorControls(device.id, connected && device.online, request)
                }
            }
        }
    }
}

@Composable
private fun ElevatorControls(
    deviceId: String,
    online: Boolean,
    request: suspend (String, ElevatorPanelAction, Int?) -> Result<ElevatorPanelStatus>,
) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember { mutableStateOf<ElevatorPanelStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var queryError by remember { mutableStateOf<String?>(null) }
    var commandMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(deviceId, online, busy, lifecycle) {
        if (!online) {
            status = null
            queryError = null
            commandMessage = null
        } else if (!busy) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val result = request(deviceId, ElevatorPanelAction.STATUS, null)
                    currentCoroutineContext().ensureActive()
                    status = result.getOrNull()
                    queryError = result.exceptionOrNull()?.message
                    delay(1500)
                }
            }
        }
    }

    fun send(action: ElevatorPanelAction, floor: Int? = null) {
        if (busy || !online || status == null) return
        busy = true
        commandMessage = null
        scope.launch {
            try {
                val result = request(deviceId, action, floor)
                currentCoroutineContext().ensureActive()
                // Wait for a fresh query after every action, including timeouts.
                status = null
                commandMessage = result.exceptionOrNull()?.message ?: "指令已受理"
            } finally {
                busy = false
            }
        }
    }

    Text("仿真施工电梯", style = MaterialTheme.typography.bodyMedium)
    val current = status
    val modeChangeAllowed = online && !busy && current != null && !current.taskControlsElevator &&
        !current.moving && (current.doorOpen || current.doorClosed)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = current?.manual == true,
            enabled = modeChangeAllowed && current?.manual == false,
            onClick = { send(ElevatorPanelAction.MANUAL) },
            label = { Text("手动") },
        )
        FilterChip(
            selected = current?.manual == false,
            enabled = modeChangeAllowed && current?.let { it.manual && !it.occupied && !it.fault && it.currentFloor > 0 } == true,
            onClick = { send(ElevatorPanelAction.AUTOMATIC) },
            label = { Text("自动") },
        )
    }
    if (current != null) {
        val floor = current.currentFloor.takeIf { it > 0 }?.let { "${it} 层" } ?: "楼层之间"
        val door = when {
            current.doorOpen -> "已开"
            current.doorClosed -> "已关"
            else -> "动作中"
        }
        Text("轿厢 ${if (current.moving) "运行中，目标 ${current.targetFloor} 层" else floor}")
        Text("梯门 $door · ${if (current.occupied) "轿厢有车" else "轿厢空闲"}")
        if (current.taskControlsElevator) Text("运输任务控制中")
        if (current.fault) Text("电梯故障或门口遇阻", color = MaterialTheme.colorScheme.error)
    }
    val manual = online && !busy && current?.manual == true && !current.taskControlsElevator && !current.moving
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (floor in 1..2) {
            Button(
                modifier = Modifier.weight(1f),
                enabled = manual && current?.doorClosed == true && !current.fault,
                onClick = { send(ElevatorPanelAction.CALL, floor) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
            ) { Text("呼叫${floor}层") }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            modifier = Modifier.weight(1f),
            enabled = manual && current != null && current.currentFloor > 0 && !current.doorOpen && !current.fault,
            onClick = { send(ElevatorPanelAction.OPEN) },
        ) { Text("开门") }
        OutlinedButton(
            modifier = Modifier.weight(1f),
            enabled = manual && current?.doorClosed == false,
            onClick = { send(ElevatorPanelAction.CLOSE) },
        ) { Text("关门") }
    }
    val feedback = when {
        !online -> "车辆离线"
        busy -> "正在发送指令"
        queryError != null -> queryError
        commandMessage != null -> commandMessage
        current == null -> "正在查询电梯"
        current.manual && current.doorOpen -> "呼梯前请先关门"
        else -> null
    }
    if (feedback != null) Text(feedback, style = MaterialTheme.typography.bodySmall)
}

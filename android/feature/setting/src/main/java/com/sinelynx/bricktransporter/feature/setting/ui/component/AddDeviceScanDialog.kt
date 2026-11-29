package com.sinelynx.bricktransporter.feature.setting.ui.component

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sinelynx.bricktransporter.feature.setting.viewmodel.DeviceScanState
import com.sinelynx.bricktransporter.feature.setting.viewmodel.DiscoveredDevice

@Composable
fun AddDeviceScanDialog(
    scanState: DeviceScanState,
    discoveredDevices: List<DiscoveredDevice>,
    onDismiss: () -> Unit,
    onDeviceSelect: (DiscoveredDevice) -> Unit,
    onRescan: () -> Unit,
) {
    val isScanning = scanState is DeviceScanState.Scanning
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(640f / 960f)
                .fillMaxHeight(440f / 600f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .padding(24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("添加新设备", color = Color(0xFF1E293B), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("请确保设备已开机，并处于蓝牙可配对状态", color = Color(0xFF94A3B8), fontSize = 13.sp)
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "发现的设备 (${discoveredDevices.size})",
                        color = Color(0xFF334155),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )

                    when {
                        scanState is DeviceScanState.Failed -> StatusMessage(scanState.message, Color(0xFFF44336))
                        isScanning && discoveredDevices.isEmpty() -> StatusMessage("正在扫描设备…")
                        discoveredDevices.isEmpty() -> StatusMessage("未发现可用设备，请重新扫描")
                        else -> Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            discoveredDevices.forEach { device ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(68.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White)
                                        .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                                        .clickable { onDeviceSelect(device) }
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(device.name, color = Color(0xFF1E293B), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                        Text(device.address, color = Color(0xFF64748B), fontSize = 12.sp)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("RSSI ${device.rssi} dBm", color = Color(0xFF64748B), fontSize = 12.sp)
                                        Spacer(Modifier.width(12.dp))
                                        Text(">", color = Color(0xFF94A3B8), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = if (isScanning) "正在扫描…" else "重新扫描",
                    color = if (isScanning) Color(0xFF94A3B8) else Color(0xFF0091FF),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable(enabled = !isScanning) { onRescan() }
                        .padding(vertical = 4.dp),
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFCBD5E1))
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun StatusMessage(message: String, color: Color = Color(0xFF64748B)) {
    Box(
        modifier = Modifier.fillMaxWidth().height(160.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(message, color = color, fontSize = 14.sp)
    }
}

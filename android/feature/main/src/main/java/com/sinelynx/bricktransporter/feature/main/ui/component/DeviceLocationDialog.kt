package com.sinelynx.bricktransporter.feature.main.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sinelynx.bricktransporter.core.data.state.AppState.DeviceLocationItemState

data class FloorOptionUiState(
    val id: String,
    val name: String,
    val mapId: String,
)

/**
 * 设备定位弹窗组件（Stateless Screen/Component）。
 *
 * 当 APP 冷启动或收到设备上线 MQTT 消息时弹出，供用户点击设备选择所处楼层并提交通知。
 */
@Composable
fun DeviceLocationDialog(
    visible: Boolean,
    devices: List<DeviceLocationItemState>,
    floorOptions: List<FloorOptionUiState>,
    isSubmitting: Boolean,
    onToggleExpand: (devCode: String) -> Unit,
    onSelectFloor: (devCode: String, floorId: String, floorName: String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.White,
            shadowElevation = 8.dp,
            modifier = modifier
                .fillMaxWidth(0.7f)
                .fillMaxHeight(0.85f)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 24.dp)
            ) {
                Text(
                    text = "选择设备和查看楼层",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1D2129),
                    modifier = Modifier.padding(bottom = 20.dp)
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    items(devices, key = { it.devCode }) { device ->
                        DeviceLocationCard(
                            device = device,
                            floorOptions = floorOptions,
                            onToggleExpand = { onToggleExpand(device.devCode) },
                            onSelectFloor = { floorId, floorName ->
                                onSelectFloor(device.devCode, floorId, floorName)
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = onConfirm,
                    enabled = !isSubmitting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0099E6),
                        disabledContainerColor = Color(0xFF94D5F8)
                    ),
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(48.dp)
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                    } else {
                        Text(
                            text = "确定",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceLocationCard(
    device: DeviceLocationItemState,
    floorOptions: List<FloorOptionUiState>,
    onToggleExpand: () -> Unit,
    onSelectFloor: (floorId: String, floorName: String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = Color(0xFFE5E6EB),
                shape = RoundedCornerShape(12.dp)
            )
            .background(Color(0xFFFCFCFD), shape = RoundedCornerShape(12.dp))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleExpand() }
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                text = device.devName,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF1D2129)
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = device.selectedFloorName ?: "请选择",
                    fontSize = 14.sp,
                    color = if (device.selectedFloorName != null) Color(0xFF1D2129) else Color(0xFF86909C),
                    modifier = Modifier.padding(end = 4.dp)
                )
                Icon(
                    imageVector = if (device.isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowRight,
                    contentDescription = "Expand floors",
                    tint = Color(0xFF86909C),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        AnimatedVisibility(visible = device.isExpanded) {
            if (floorOptions.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp)
                        .background(Color(0xFFF7F8FA))
                ) {
                    Text(
                        text = "暂无可用楼层",
                        fontSize = 14.sp,
                        color = Color(0xFF86909C)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .background(Color(0xFFF7F8FA))
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    items(floorOptions, key = { it.id }) { floor ->
                        val isSelected = floor.id == device.selectedFloorId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectFloor(floor.id, floor.name) }
                                .padding(vertical = 10.dp)
                        ) {
                            Text(
                                text = floor.name,
                                fontSize = 14.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) Color(0xFF0099E6) else Color(0xFF4E5969)
                            )
                        }
                    }
                }
            }
        }
    }
}

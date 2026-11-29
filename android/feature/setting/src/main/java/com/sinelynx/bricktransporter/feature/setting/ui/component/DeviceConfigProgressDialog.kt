package com.sinelynx.bricktransporter.feature.setting.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import com.sinelynx.bricktransporter.feature.setting.viewmodel.ConfigState

@Composable
fun DeviceConfigProgressDialog(
    configState: ConfigState,
    logs: List<String>,
    onDismiss: () -> Unit,
) {
    val isInProgress = configState is ConfigState.Configuring ||
        configState is ConfigState.AwaitingAcknowledgement
    Dialog(
        onDismissRequest = { if (!isInProgress) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isInProgress,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .width(420.dp)
                .wrapContentHeight()
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .padding(24.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (configState is ConfigState.Failed) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "失败",
                        tint = Color(0xFFF44336),
                        modifier = Modifier.size(80.dp),
                    )
                } else {
                    Box(modifier = Modifier.size(80.dp).padding(8.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(64.dp),
                            color = Color(0xFF0091FF),
                            strokeWidth = 5.dp,
                        )
                    }
                }

                Text(
                    text = when (configState) {
                        ConfigState.Configuring -> "正在发送设备配置"
                        ConfigState.AwaitingAcknowledgement -> "等待设备配置回执"
                        is ConfigState.Failed -> "设备配置未完成"
                        ConfigState.Idle -> ""
                    },
                    color = Color(0xFF1E293B),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(1.dp, Color(0xFFF1F5F9), RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (configState is ConfigState.Failed) {
                        Text(
                            text = "失败原因：${configState.errorMsg}",
                            color = Color(0xFFF44336),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    logs.forEach { log ->
                        Text(
                            text = log,
                            color = when {
                                log.startsWith("✓") -> Color(0xFF4CAF50)
                                log.startsWith("✕") -> Color(0xFFF44336)
                                else -> Color(0xFF64748B)
                            },
                            fontSize = 13.sp,
                        )
                    }
                }

                if (configState is ConfigState.Failed) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(100.dp))
                            .background(Color(0xFF0091FF))
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("关闭", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (!isInProgress) {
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
}

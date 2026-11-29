package com.sinelynx.bricktransporter.feature.main.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.feature.main.viewmodel.MqttMessageItem
import com.sinelynx.bricktransporter.feature.main.viewmodel.MqttTestUiState
import com.sinelynx.bricktransporter.feature.main.viewmodel.MqttTestViewModel

@Composable
fun MqttTestRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MqttTestViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    MqttTestScreen(
        uiState = uiState,
        onBack = onBack,
        onBrokerUriChanged = viewModel::updateBrokerUri,
        onClientIdChanged = viewModel::updateClientId,
        onUsernameChanged = viewModel::updateUsername,
        onPasswordChanged = viewModel::updatePassword,
        onTopicToSubscribeChanged = viewModel::updateTopicToSubscribe,
        onPublishTopicChanged = viewModel::updatePublishTopic,
        onPublishPayloadChanged = viewModel::updatePublishPayload,
        onConnectClick = viewModel::connect,
        onDisconnectClick = viewModel::disconnect,
        onSubscribeClick = viewModel::subscribe,
        onUnsubscribeClick = viewModel::unsubscribe,
        onPublishClick = viewModel::publish,
        onClearMessages = viewModel::clearMessages,
        onClearLogs = viewModel::clearLogs,
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MqttTestScreen(
    uiState: MqttTestUiState,
    onBack: () -> Unit,
    onBrokerUriChanged: (String) -> Unit,
    onClientIdChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTopicToSubscribeChanged: (String) -> Unit,
    onPublishTopicChanged: (String) -> Unit,
    onPublishPayloadChanged: (String) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onSubscribeClick: () -> Unit,
    onUnsubscribeClick: (String) -> Unit,
    onPublishClick: () -> Unit,
    onClearMessages: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MQTT 物联网接入与订阅测试页", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(id = com.sinelynx.bricktransporter.feature.common.R.drawable.ic_back),
                            contentDescription = "返回",
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1E293B),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                )
            )
        },
        containerColor = Color(0xFF0F172A),
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 左栏：连接与订阅控制 (权重 4)
            Column(
                modifier = Modifier
                    .weight(4f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. 连接配置卡片
                ConnectionConfigCard(
                    uiState = uiState,
                    onBrokerUriChanged = onBrokerUriChanged,
                    onClientIdChanged = onClientIdChanged,
                    onUsernameChanged = onUsernameChanged,
                    onPasswordChanged = onPasswordChanged,
                    onConnectClick = onConnectClick,
                    onDisconnectClick = onDisconnectClick
                )

                // 2. 订阅配置卡片
                SubscriptionConfigCard(
                    uiState = uiState,
                    onTopicToSubscribeChanged = onTopicToSubscribeChanged,
                    onSubscribeClick = onSubscribeClick,
                    onUnsubscribeClick = onUnsubscribeClick
                )
            }

            // 右栏：发布与消息/日志展示 (权重 6)
            Column(
                modifier = Modifier
                    .weight(6f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. 发布面板
                PublishPanelCard(
                    uiState = uiState,
                    onPublishTopicChanged = onPublishTopicChanged,
                    onPublishPayloadChanged = onPublishPayloadChanged,
                    onPublishClick = onPublishClick
                )

                // Tab 分栏：消息列表 vs 日志终端
                var selectedTab by remember { mutableStateOf(0) }
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        TabRow(
                            selectedTabIndex = selectedTab,
                            containerColor = Color(0xFF1E293B),
                            contentColor = Color.White
                        ) {
                            Tab(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                text = { Text("接收消息历史 (${uiState.receivedMessages.size})", color = Color.White) }
                            )
                            Tab(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                text = { Text("系统日志终端", color = Color.White) }
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(12.dp)
                        ) {
                            if (selectedTab == 0) {
                                MessageListPanel(
                                    messages = uiState.receivedMessages,
                                    onClear = onClearMessages
                                )
                            } else {
                                LogTerminalPanel(
                                    logs = uiState.logs,
                                    onClear = onClearLogs
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionConfigCard(
    uiState: MqttTestUiState,
    onBrokerUriChanged: (String) -> Unit,
    onClientIdChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit
) {
    val isConnected = uiState.connectionState is MqttConnectionState.Connected
    val isConnecting = uiState.connectionState is MqttConnectionState.Connecting

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 标题及状态灯
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("MQTT 连接配置", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                ConnectionStatusIndicator(state = uiState.connectionState)
            }

            // 字段输入
            OutlinedTextField(
                value = uiState.brokerUri,
                onValueChange = onBrokerUriChanged,
                label = { Text("Broker URI", color = Color.LightGray) },
                singleLine = true,
                enabled = !isConnected && !isConnecting,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.Gray
                ),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = uiState.clientId,
                onValueChange = onClientIdChanged,
                label = { Text("Client ID", color = Color.LightGray) },
                singleLine = true,
                enabled = !isConnected && !isConnecting,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.Gray
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = uiState.username,
                    onValueChange = onUsernameChanged,
                    label = { Text("用户名", color = Color.LightGray) },
                    singleLine = true,
                    enabled = !isConnected && !isConnecting,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.Gray
                    ),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = uiState.password,
                    onValueChange = onPasswordChanged,
                    label = { Text("密码", color = Color.LightGray) },
                    singleLine = true,
                    enabled = !isConnected && !isConnecting,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.Gray
                    ),
                    modifier = Modifier.weight(1f)
                )
            }

            // 按钮操作
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            ) {
                Button(
                    onClick = onConnectClick,
                    enabled = !isConnected && !isConnecting,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isConnecting) "连接中..." else "连 接", fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = onDisconnectClick,
                    enabled = isConnected || isConnecting,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("断 开", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusIndicator(state: MqttConnectionState) {
    val (text, color) = when (state) {
        is MqttConnectionState.Connected -> "已连接" to Color(0xFF10B981)
        is MqttConnectionState.Connecting -> "连接中" to Color(0xFFF59E0B)
        is MqttConnectionState.Reconnecting -> "重连中" to Color(0xFF3B82F6)
        is MqttConnectionState.Disconnected -> "未连接" to Color(0xFF6B7280)
        is MqttConnectionState.Failed -> "失败" to Color(0xFFEF4444)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(text = text, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SubscriptionConfigCard(
    uiState: MqttTestUiState,
    onTopicToSubscribeChanged: (String) -> Unit,
    onSubscribeClick: () -> Unit,
    onUnsubscribeClick: (String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().height(260.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("MQTT 订阅配置", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = uiState.topicToSubscribe,
                    onValueChange = onTopicToSubscribeChanged,
                    label = { Text("订阅 Topic", color = Color.LightGray) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.Gray
                    ),
                    modifier = Modifier.weight(1f)
                )

                Button(
                    onClick = onSubscribeClick,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                    modifier = Modifier.height(56.dp)
                ) {
                    Text("订 阅", fontWeight = FontWeight.Bold)
                }
            }

            Text("当前已订阅列表:", color = Color.LightGray, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))

            if (uiState.subscribedTopics.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().weight(1f)
                ) {
                    Text("暂无订阅主题", color = Color.Gray, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize().weight(1f)
                ) {
                    items(uiState.subscribedTopics) { topic ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF0F172A))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(text = topic, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(
                                text = "退订",
                                color = Color(0xFFEF4444),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable { onUnsubscribeClick(topic) }
                                    .padding(4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PublishPanelCard(
    uiState: MqttTestUiState,
    onPublishTopicChanged: (String) -> Unit,
    onPublishPayloadChanged: (String) -> Unit,
    onPublishClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("消息模拟发布", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)

            OutlinedTextField(
                value = uiState.publishTopic,
                onValueChange = onPublishTopicChanged,
                label = { Text("发布 Topic", color = Color.LightGray) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.Gray
                ),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = uiState.publishPayload,
                onValueChange = onPublishPayloadChanged,
                label = { Text("JSON Payload", color = Color.LightGray) },
                minLines = 2,
                maxLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.Gray
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = onPublishClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("发布消息", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MessageListPanel(
    messages: List<MqttMessageItem>,
    onClear: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
        ) {
            Text("消息接收面板", color = Color.LightGray, fontSize = 14.sp)
            TextButton(onClick = onClear) {
                Text("清空列表", color = Color(0xFFEF4444))
            }
        }

        if (messages.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().weight(1f)
            ) {
                Text("暂未收到任何订阅消息，请尝试在上方发布或通过Broker发送", color = Color.Gray, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().weight(1f)
            ) {
                items(messages, key = { it.id }) { item ->
                    var isExpanded by remember { mutableStateOf(false) }
                    val timeStr = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(item.timestamp))

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isExpanded = !isExpanded }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Topic: ${item.topic}",
                                    color = Color(0xFF60A5FA),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(text = timeStr, color = Color.Gray, fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = item.payload,
                                color = Color.LightGray,
                                fontSize = 12.sp,
                                maxLines = if (isExpanded) Int.MAX_VALUE else 1,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogTerminalPanel(
    logs: List<String>,
    onClear: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
        ) {
            Text("本地运行日志", color = Color.LightGray, fontSize = 14.sp)
            TextButton(onClick = onClear) {
                Text("清除日志", color = Color(0xFFEF4444))
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF020617))
                .padding(8.dp)
        ) {
            items(logs) { log ->
                Text(
                    text = log,
                    color = when {
                        log.contains("成功") -> Color(0xFF10B981)
                        log.contains("失败") || log.contains("错误") -> Color(0xFFEF4444)
                        log.contains("收到消息") -> Color(0xFF60A5FA)
                        else -> Color(0xFF94A3B8)
                    },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}

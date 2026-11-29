package com.sinelynx.bricktransporter.feature.login.view

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.core.designsystem.theme.LogoIcon
import com.sinelynx.bricktransporter.feature.common.R as CommonR
import com.sinelynx.bricktransporter.feature.login.viewmodel.LoginUiState
import com.sinelynx.bricktransporter.feature.login.viewmodel.LoginViewModel
import kotlinx.coroutines.delay
import java.util.Calendar

@Composable
fun LoginRoute(
    viewModel: LoginViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // 每次重新可见时检查锁定及账号回填
    LaunchedEffect(Unit) {
        viewModel.onResumeCheck()
    }

    LoginScreen(
        uiState = uiState,
        onAccountChange = viewModel::onAccountChange,
        onLogin = viewModel::performLogin
    )
}

@Composable
fun LoginScreen(
    uiState: LoginUiState,
    onAccountChange: (String) -> Unit,
    onLogin: (String, String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    // 获焦状态控制，用于绘制亮蓝色边框
    var accountFocused by remember { mutableStateOf(false) }
    var passwordFocused by remember { mutableStateOf(false) }

    // 倒计时时间自动格式化 (MM:SS)
    fun formatRemainingTime(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format("%02d:%02d", m, s)
    }

    // 错误状态判定：如果是账号错误、密码错误或者处于锁定状态，算作 Error 态
    val hasError = uiState.isLocked || uiState.accountError != null || uiState.passwordError != null

    // 13:23 系统时钟
    var currentTime by remember { mutableStateOf("12:00") }
    LaunchedEffect(Unit) {
        while (true) {
            val cal = Calendar.getInstance()
            val hour = String.format("%02d", cal.get(Calendar.HOUR_OF_DAY))
            val minute = String.format("%02d", cal.get(Calendar.MINUTE))
            currentTime = "$hour:$minute"
            delay(1000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFD1DBE8), Color(0xFFEBEEF2))
                )
            )
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        // 顶部 Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左侧机器人标题与 Logo
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                    text = "建筑物料运输机器人",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1E3046)
                )
            }

            // 右侧系统时钟
            Text(
                text = currentTime,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF1E3046)
            )
        }

        // 中间主输入区域 (固定宽度，居中)
        Column(
            modifier = Modifier
                .width(420.dp)
                .verticalScroll(rememberScrollState())
                .align(Alignment.Center),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. 用户名输入框
            val accountBorderColor = when {
                hasError -> Color(0xFFF05D5D)
                accountFocused -> Color(0xFF2988FF)
                else -> Color(0xFFDDE2EB)
            }
            val accountBorderWidth = if (accountFocused || hasError) 1.5.dp else 1.dp

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(accountBorderWidth, accountBorderColor, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                TextField(
                    value = uiState.account,
                    onValueChange = onAccountChange,
                    enabled = !uiState.isLocked,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { accountFocused = it.isFocused },
                    placeholder = {
                        Text(
                            text = "用户名",
                            fontSize = 16.sp,
                            color = Color(0xFFB3B3B3)
                        )
                    },
                    textStyle = TextStyle(fontSize = 16.sp, color = Color(0xFF1E3046)),
                    leadingIcon = {
                        Icon(
                            painter = painterResource(id = com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_user_line),
                            contentDescription = null,
                            tint = if (accountFocused) Color(0xFF2988FF) else Color(0xFF9DA5AF),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        unfocusedContainerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        cursorColor = Color(0xFF2988FF)
                    )
                )
            }

            // 2. 密码输入框
            val pwdBorderColor = when {
                hasError -> Color(0xFFF05D5D)
                passwordFocused -> Color(0xFF2988FF)
                else -> Color(0xFFDDE2EB)
            }
            val pwdBorderWidth = if (passwordFocused || hasError) 1.5.dp else 1.dp

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(pwdBorderWidth, pwdBorderColor, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                TextField(
                    value = password,
                    onValueChange = { password = it },
                    enabled = !uiState.isLocked,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { passwordFocused = it.isFocused },
                    placeholder = {
                        Text(
                            text = "密码",
                            fontSize = 16.sp,
                            color = Color(0xFFB3B3B3)
                        )
                    },
                    textStyle = TextStyle(fontSize = 16.sp, color = Color(0xFF1E3046)),
                    leadingIcon = {
                        Icon(
                            painter = painterResource(id = com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_lock_line),
                            contentDescription = null,
                            tint = if (passwordFocused) Color(0xFF2988FF) else Color(0xFF9DA5AF),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { showPassword = !showPassword },
                            enabled = !uiState.isLocked
                        ) {
                            Icon(
                                painter = painterResource(
                                    id = if (showPassword) {
                                        com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_eye_open
                                    } else {
                                        com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_eye_close
                                    }
                                ),
                                contentDescription = null,
                                tint = Color(0xFF9DA5AF),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        unfocusedContainerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        cursorColor = Color(0xFF2988FF)
                    ),
                    visualTransformation = if (showPassword) {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    } else {
                        androidx.compose.ui.text.input.PasswordVisualTransformation()
                    }
                )
            }

            // 3. 错误信息与安全锁定倒计时提醒 (密码框正下方)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (uiState.isLocked) {
                    Text(
                        text = "账号已被锁定，请在 ${formatRemainingTime(uiState.lockRemainingSeconds)} 后重试",
                        fontSize = 14.sp,
                        color = Color(0xFFF05D5D)
                    )
                } else if (hasError) {
                    Text(
                        text = uiState.passwordError
                            ?: uiState.accountError
                            ?: "登录失败，请重试",
                        fontSize = 14.sp,
                        color = Color(0xFFF05D5D)
                    )
                }
            }

            // 4. 登录按钮
            val isButtonEnabled =
                uiState.account.isNotBlank() && password.isNotBlank() &&
                    !uiState.isLocked && !uiState.isLoggingIn
            Button(
                onClick = { onLogin(uiState.account, password) },
                enabled = isButtonEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF84C3FB), // Figma 浅蓝色
                    contentColor = Color.White,
                    disabledContainerColor = Color(0xFF84C3FB).copy(alpha = 0.5f),
                    disabledContentColor = Color.White.copy(alpha = 0.8f)
                )
            ) {
                Text(
                    text = if (uiState.isLoggingIn) "登录中…" else "登录",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

        }
    }
}

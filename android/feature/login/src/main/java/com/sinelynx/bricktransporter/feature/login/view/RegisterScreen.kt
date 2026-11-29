package com.sinelynx.bricktransporter.feature.login.view

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.sinelynx.bricktransporter.feature.login.viewmodel.RegisterUiState
import com.sinelynx.bricktransporter.feature.login.viewmodel.RegisterViewModel
import kotlinx.coroutines.delay
import java.util.Calendar

@Composable
fun RegisterRoute(
    viewModel: RegisterViewModel = hiltViewModel(),
    onGoLogin: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    AuthFormScreen(
        title = "注册账号",
        buttonText = "注册",
        account = uiState.account,
        code = uiState.code,
        countdownSeconds = uiState.countdownSeconds,
        password = uiState.password,
        confirmPassword = uiState.confirmPassword,
        showPassword = uiState.showPassword,
        showConfirmPassword = uiState.showConfirmPassword,
        passwordError = uiState.passwordError,
        accountError = uiState.accountError,
        onAccountChange = viewModel::onAccountChange,
        onCodeChange = viewModel::onCodeChange,
        onPasswordChange = viewModel::onPasswordChange,
        onConfirmPasswordChange = viewModel::onConfirmPasswordChange,
        onTogglePassword = viewModel::toggleShowPassword,
        onToggleConfirmPassword = viewModel::toggleShowConfirmPassword,
        onSendCode = viewModel::onSendCodeClick,
        onSubmit = viewModel::onRegisterClick,
        onBack = viewModel::onBackClick,
        onGoLogin = onGoLogin
    )
}

/**
 * 统一的授权流程页（注册页与修改密码页通用）
 */
@Composable
fun AuthFormScreen(
    title: String,
    buttonText: String,
    account: String,
    code: String,
    countdownSeconds: Int,
    password: String,
    confirmPassword: String,
    showPassword: Boolean,
    showConfirmPassword: Boolean,
    passwordError: String?,
    accountError: String?,
    onAccountChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmPasswordChange: (String) -> Unit,
    onTogglePassword: () -> Unit,
    onToggleConfirmPassword: () -> Unit,
    onSendCode: () -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    onGoLogin: () -> Unit
) {
    // 焦点捕获，控制输入框及密码合并卡片的边框高亮
    var accountFocused by remember { mutableStateOf(false) }
    var codeFocused by remember { mutableStateOf(false) }
    var passwordFocused by remember { mutableStateOf(false) }
    var confirmFocused by remember { mutableStateOf(false) }

    val hasAccountError = accountError != null
    val hasPasswordError = passwordError != null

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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(Color(0xFF2988FF), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "NT",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "建筑物料运输机器人",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1E3046)
                )
            }

            Text(
                text = currentTime,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF1E3046)
            )
        }

        // 中间大内容区 (卡片宽度 420.dp)
        Column(
            modifier = Modifier
                .width(420.dp)
                .align(Alignment.Center),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 返回箭头 + 标题 ("< 注册账号" / "< 修改密码")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onBack() }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start
            ) {
                Text(
                    text = "<  $title",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF202937)
                )
            }

            // 1. 用户名/手机号输入框
            val accountBorderColor = when {
                hasAccountError -> Color(0xFFF05D5D)
                accountFocused -> Color(0xFF2988FF)
                else -> Color(0xFFDDE2EB)
            }
            val accountBorderWidth = if (accountFocused || hasAccountError) 1.5.dp else 1.dp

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
                    value = account,
                    onValueChange = onAccountChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { accountFocused = it.isFocused },
                    placeholder = { Text(text = "用户名/手机号", fontSize = 16.sp, color = Color(0xFFB3B3B3)) },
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
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        cursorColor = Color(0xFF2988FF)
                    )
                )
            }

            // 2. 验证码输入框 (带 "发送验证码" 按钮)
            val codeBorderColor = when {
                codeFocused -> Color(0xFF2988FF)
                else -> Color(0xFFDDE2EB)
            }
            val codeBorderWidth = if (codeFocused) 1.5.dp else 1.dp

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(codeBorderWidth, codeBorderColor, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextField(
                        value = code,
                        onValueChange = onCodeChange,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { codeFocused = it.isFocused },
                        placeholder = { Text(text = "验证码", fontSize = 16.sp, color = Color(0xFFB3B3B3)) },
                        textStyle = TextStyle(fontSize = 16.sp, color = Color(0xFF1E3046)),
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_lock_line),
                                contentDescription = null,
                                tint = if (codeFocused) Color(0xFF2988FF) else Color(0xFF9DA5AF),
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            unfocusedContainerColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            cursorColor = Color(0xFF2988FF)
                        )
                    )

                    // 竖直细分线
                    Box(
                        modifier = Modifier
                            .height(24.dp)
                            .width(1.dp)
                            .background(Color(0xFFE5E5E5))
                            .padding(horizontal = 4.dp)
                    )

                    // 发送验证码文字按钮
                    if (countdownSeconds > 0) {
                        Text(
                            text = "${countdownSeconds}s",
                            fontSize = 15.sp,
                            color = Color(0xFF999999),
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    } else {
                        Text(
                            text = "发送验证码",
                            fontSize = 15.sp,
                            color = Color(0xFF2988FF),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clickable { onSendCode() }
                                .padding(start = 12.dp)
                        )
                    }
                }
            }

            // 3. 密码 + 确认密码 组合卡片 (合并在一个容器中，中间灰色细线分割)
            val pwdContainerBorderColor = when {
                hasPasswordError -> Color(0xFFF05D5D)
                passwordFocused || confirmFocused -> Color(0xFF2988FF)
                else -> Color(0xFFDDE2EB)
            }
            val pwdContainerBorderWidth = if (passwordFocused || confirmFocused || hasPasswordError) 1.5.dp else 1.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(pwdContainerBorderWidth, pwdContainerBorderColor, RoundedCornerShape(12.dp))
            ) {
                // 上部分：请输入密码
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    TextField(
                        value = password,
                        onValueChange = onPasswordChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { passwordFocused = it.isFocused },
                        placeholder = { Text(text = "请输入密码", fontSize = 16.sp, color = Color(0xFFB3B3B3)) },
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
                            IconButton(onClick = onTogglePassword) {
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
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            cursorColor = Color(0xFF2988FF)
                        ),
                        visualTransformation = if (showPassword) {
                            androidx.compose.ui.text.input.VisualTransformation.None
                        } else {
                            androidx.compose.ui.text.input.PasswordVisualTransformation()
                        }
                    )
                }

                // 中间水平线分割
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color(0xFFF0F2F5))
                )

                // 下部分：再次输入密码
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    TextField(
                        value = confirmPassword,
                        onValueChange = onConfirmPasswordChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { confirmFocused = it.isFocused },
                        placeholder = { Text(text = "再次输入密码", fontSize = 16.sp, color = Color(0xFFB3B3B3)) },
                        textStyle = TextStyle(fontSize = 16.sp, color = Color(0xFF1E3046)),
                        leadingIcon = {
                            Icon(
                                painter = painterResource(id = com.sinelynx.bricktransporter.core.designsystem.R.drawable.ic_lock_line),
                                contentDescription = null,
                                tint = if (confirmFocused) Color(0xFF2988FF) else Color(0xFF9DA5AF),
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = onToggleConfirmPassword) {
                                Icon(
                                    painter = painterResource(
                                        id = if (showConfirmPassword) {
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
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            cursorColor = Color(0xFF2988FF)
                        ),
                        visualTransformation = if (showConfirmPassword) {
                            androidx.compose.ui.text.input.VisualTransformation.None
                        } else {
                            androidx.compose.ui.text.input.PasswordVisualTransformation()
                        }
                    )
                }
            }

            // 4. 红色错误信息展示
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                val errorMsg = accountError ?: passwordError
                if (errorMsg != null) {
                    Text(
                        text = errorMsg,
                        fontSize = 14.sp,
                        color = Color(0xFFF05D5D)
                    )
                }
            }

            // 5. 提交按钮
            val isButtonEnabled = account.isNotBlank() &&
                    code.isNotBlank() &&
                    password.isNotBlank() &&
                    confirmPassword.isNotBlank() &&
                    passwordError == null &&
                    accountError == null

            Button(
                onClick = onSubmit,
                enabled = isButtonEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF84C3FB),
                    contentColor = Color.White,
                    disabledContainerColor = Color(0xFF84C3FB).copy(alpha = 0.5f),
                    disabledContentColor = Color.White.copy(alpha = 0.8f)
                )
            ) {
                Text(
                    text = buttonText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // 6. 底部返回链接
            Text(
                text = "已有账号？去登录",
                fontSize = 14.sp,
                color = Color(0xFF666666),
                modifier = Modifier.clickable { onGoLogin() }
            )
        }
    }
}

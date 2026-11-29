package com.sinelynx.bricktransporter.feature.login.view

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sinelynx.bricktransporter.feature.login.viewmodel.ForgetViewModel

@Composable
fun ForgetRoute(
    viewModel: ForgetViewModel = hiltViewModel(),
    onGoLogin: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    AuthFormScreen(
        title = "修改密码",
        buttonText = "确定",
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
        onSubmit = viewModel::onConfirmClick,
        onBack = viewModel::onBackClick,
        onGoLogin = onGoLogin
    )
}

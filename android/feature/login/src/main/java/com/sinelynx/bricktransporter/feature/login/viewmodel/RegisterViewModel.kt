package com.sinelynx.bricktransporter.feature.login.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.navigation.AppNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 注册页 UI 状态 */
data class RegisterUiState(
    val account: String = "",
    val code: String = "",
    val countdownSeconds: Int = 0,
    val password: String = "",
    val confirmPassword: String = "",
    val showPassword: Boolean = false,
    val showConfirmPassword: Boolean = false,
    val passwordError: String? = null,
    val accountError: String? = null
)

@HiltViewModel
class RegisterViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(RegisterUiState())
    val uiState: StateFlow<RegisterUiState> = _uiState.asStateFlow()

    private var countdownJob: Job? = null

    fun onBackClick() {
        navigateBack()
    }

    fun onAccountChange(value: String) {
        val normalized = value.trim()
        val error = if (normalized.isBlank()) "用户名/手机号不能为空" else null
        _uiState.update { it.copy(account = normalized, accountError = error) }
    }

    fun onCodeChange(value: String) {
        val normalized = value.trim()
        _uiState.update { it.copy(code = normalized, accountError = null) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value) }
        recomputePasswordError()
    }

    fun onConfirmPasswordChange(value: String) {
        _uiState.update { it.copy(confirmPassword = value) }
        recomputePasswordError()
    }

    fun toggleShowPassword() {
        _uiState.update { it.copy(showPassword = !it.showPassword) }
    }

    fun toggleShowConfirmPassword() {
        _uiState.update { it.copy(showConfirmPassword = !it.showConfirmPassword) }
    }

    /**
     * 发送验证码倒计时逻辑 (Mock)
     */
    fun onSendCodeClick() {
        val account = _uiState.value.account
        if (account.isBlank()) {
            _uiState.update { it.copy(accountError = "请输入用户名/手机号") }
            return
        }

        countdownJob?.cancel()
        _uiState.update { it.copy(countdownSeconds = 60) }
        ToastUtils.show("验证码发送成功")

        countdownJob = viewModelScope.launch {
            var seconds = 60
            while (seconds > 0) {
                delay(1000)
                seconds--
                _uiState.update { it.copy(countdownSeconds = seconds) }
            }
        }
    }

    fun onRegisterClick() {
        val state = _uiState.value
        if (state.account.isBlank()) {
            _uiState.update { it.copy(accountError = "用户名/手机号不能为空") }
            return
        }
        if (state.code.isBlank()) {
            _uiState.update { it.copy(accountError = "验证码不能为空") }
            return
        }
        if (state.password.isBlank()) {
            _uiState.update { it.copy(passwordError = "密码不能为空") }
            return
        }
        if (state.password != state.confirmPassword) {
            _uiState.update { it.copy(passwordError = "两次密码输入不一致") }
            return
        }
        if (!PASSWORD_REGEX.matches(state.password)) {
            _uiState.update { it.copy(passwordError = "密码至少8位，需含大小写字母、数字和特殊字符") }
            return
        }

        viewModelScope.launch {
            // Mock 注册并自动填入登录页
            MMKVUtils.putString("registered_account", state.account)
            ToastUtils.show("注册成功，正在跳转登录页...")
            delay(1500)
            navigateBack()
        }
    }

    private fun recomputePasswordError() {
        val state = _uiState.value
        val password = state.password
        val confirm = state.confirmPassword
        val basicRuleOk = PASSWORD_REGEX.matches(password)
        val mismatch = password.isNotBlank() && confirm.isNotBlank() && password != confirm
        val errorMsg = when {
            password.isBlank() && confirm.isBlank() -> null
            !basicRuleOk -> "密码至少8位，需含大小写字母、数字和特殊字符"
            mismatch -> "两次密码输入不一致"
            else -> null
        }
        _uiState.update { it.copy(passwordError = errorMsg) }
    }

    override fun onCleared() {
        super.onCleared()
        countdownJob?.cancel()
    }

    companion object {
        private val PASSWORD_REGEX = Regex("^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[!@#\\$%^&*()_+\\-=`~\\[\\]{}|;':\\\",./<>?]).{8,}$")
    }
}

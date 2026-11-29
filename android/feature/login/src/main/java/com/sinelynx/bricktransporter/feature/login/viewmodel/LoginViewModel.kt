package com.sinelynx.bricktransporter.feature.login.viewmodel

import androidx.lifecycle.viewModelScope
import com.sinelynx.bricktransporter.core.common.base.viewmodel.BaseViewModel
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.datastore.datasource.auth.AuthStoreDataSource
import com.sinelynx.bricktransporter.core.model.entity.Auth
import com.sinelynx.bricktransporter.core.model.entity.User
import com.sinelynx.bricktransporter.core.model.request.auth.LoginRequest
import com.sinelynx.bricktransporter.core.network.datasource.auth.AuthNetworkDataSource
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.core.util.toast.ToastUtils
import com.sinelynx.bricktransporter.navigation.AppNavigator
import com.sinelynx.bricktransporter.navigation.routes.LaunchRoutes
import com.sinelynx.bricktransporter.navigation.routes.MainRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 登录页 UI 状态 */
data class LoginUiState(
    val account: String = "",
    val isLoggingIn: Boolean = false,
    val isLocked: Boolean = false,
    val lockRemainingSeconds: Int = 0,
    val accountError: String? = null,
    val passwordError: String? = null
)

@HiltViewModel
class LoginViewModel @Inject constructor(
    navigator: AppNavigator,
    appState: AppState,
    private val authNetworkDataSource: AuthNetworkDataSource,
    private val authStoreDataSource: AuthStoreDataSource,
) : BaseViewModel(navigator, appState) {

    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private var lockTimerJob: Job? = null
    private var errorCount = 0

    init {
        checkLockState()
        checkRegisteredAccount()
    }

    /**
     * 每次页面重新获焦时检测回填与锁定状态
     */
    fun onResumeCheck() {
        checkLockState()
        checkRegisteredAccount()
    }

    private fun checkRegisteredAccount() {
        val registeredAccount = MMKVUtils.getString("registered_account", "")
        if (!registeredAccount.isNullOrEmpty()) {
            _uiState.update { it.copy(account = registeredAccount) }
            MMKVUtils.putString("registered_account", "") // 回填后清除
        }
    }

    private fun checkLockState() {
        val lockTimestamp = MMKVUtils.getLong("login_lock_timestamp", 0L)
        val now = System.currentTimeMillis()
        if (now < lockTimestamp) {
            val remaining = ((lockTimestamp - now) / 1000).toInt()
            startLockCountdown(remaining)
        } else {
            MMKVUtils.putLong("login_lock_timestamp", 0L)
            _uiState.update { it.copy(isLocked = false, lockRemainingSeconds = 0) }
            errorCount = 0
        }
    }

    fun onAccountChange(value: String) {
        _uiState.update { it.copy(account = value, accountError = null) }
    }

    fun onForgotPasswordClick() {
        navigate(LaunchRoutes.Forget)
    }

    fun onRegisterClick() {
        navigate(LaunchRoutes.Register)
    }

    /**
     * 登录行为
     */
    fun performLogin(accountInput: String, passwordInput: String) {
        if (_uiState.value.isLoggingIn) return

        if (_uiState.value.isLocked) {
            ToastUtils.show("账号已被锁定，请稍后重试")
            return
        }

        val acc = accountInput.trim()
        if (acc.isBlank() || passwordInput.isBlank()) {
            ToastUtils.show("账号或密码不能为空")
            return
        }

        _uiState.update {
            it.copy(
                isLoggingIn = true,
                accountError = null,
                passwordError = null,
            )
        }

        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val response = authNetworkDataSource.login(
                        LoginRequest(
                            userName = acc,
                            password = passwordInput,
                        )
                    )
                    val token = response.data?.token.orEmpty().trim()
                    if (!response.isSucceeded || token.isEmpty()) {
                        throw LoginFailedException(
                            response.message?.takeIf { it.isNotBlank() } ?: "账号或密码错误"
                        )
                    }

                    val auth = Auth(token = token)
                    val user = User(
                        userName = acc,
                        name = acc,
                    )
                    authStoreDataSource.saveAuth(auth)
                    val authorizationResponse = try {
                        authNetworkDataSource.authorizeToken(token)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (throwable: Throwable) {
                        authStoreDataSource.clearAuth()
                        throw throwable
                    }
                    if (!authorizationResponse.isSucceeded) {
                        authStoreDataSource.clearAuth()
                        throw SessionAuthorizationException(
                            authorizationResponse.message
                                ?.takeIf { it.isNotBlank() }
                                ?: "登录凭证校验失败"
                        )
                    }
                    appState.updateUserState(auth, user)
                    appState.refreshCurrentUserInfo().onFailure { throwable ->
                        LogUtils.w(
                            "LoginViewModel",
                            "登录后刷新账号信息失败，已按普通操作员处理: ${throwable.message.orEmpty()}",
                        )
                    }
                }
            }.onSuccess {
                errorCount = 0
                MMKVUtils.putLong("login_lock_timestamp", 0L)
                ToastUtils.show("登录成功")
                navigateAndCloseCurrent(MainRoutes.Main, LaunchRoutes.Login)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                handleLoginFailure(
                    message = when (throwable) {
                        is LoginFailedException,
                        is SessionAuthorizationException -> throwable.message.orEmpty()
                        else -> "网络请求失败，请检查网络后重试"
                    },
                    countAsCredentialFailure = throwable is LoginFailedException,
                )
            }
            _uiState.update { it.copy(isLoggingIn = false) }
        }
    }

    private fun handleLoginFailure(message: String, countAsCredentialFailure: Boolean) {
        if (!countAsCredentialFailure) {
            ToastUtils.show(message)
            return
        }

        errorCount++
        _uiState.update {
            it.copy(
                accountError = message,
                passwordError = message,
            )
        }
        if (errorCount >= MAX_LOGIN_ATTEMPTS) {
            val expireTime = System.currentTimeMillis() + LOCK_SECONDS * 1000L
            MMKVUtils.putLong("login_lock_timestamp", expireTime)
            startLockCountdown(LOCK_SECONDS)
            ToastUtils.show("密码输入错误5次，账号已锁定15分钟")
        } else {
            val remainingTrials = MAX_LOGIN_ATTEMPTS - errorCount
            ToastUtils.show("$message，还可尝试 ${remainingTrials} 次")
        }
    }

    private fun startLockCountdown(seconds: Int) {
        lockTimerJob?.cancel()
        _uiState.update { it.copy(isLocked = true, lockRemainingSeconds = seconds) }
        lockTimerJob = viewModelScope.launch {
            var currentSec = seconds
            while (currentSec > 0) {
                delay(1000)
                currentSec--
                _uiState.update { it.copy(lockRemainingSeconds = currentSec) }
            }
            _uiState.update { it.copy(isLocked = false, lockRemainingSeconds = 0) }
            errorCount = 0
            MMKVUtils.putLong("login_lock_timestamp", 0L)
        }
    }

    override fun onCleared() {
        super.onCleared()
        lockTimerJob?.cancel()
    }

    private class LoginFailedException(message: String) : Exception(message)
    private class SessionAuthorizationException(message: String) : Exception(message)

    private companion object {
        const val MAX_LOGIN_ATTEMPTS = 5
        const val LOCK_SECONDS = 15 * 60
    }
}

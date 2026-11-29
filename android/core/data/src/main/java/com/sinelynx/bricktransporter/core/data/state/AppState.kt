package com.sinelynx.bricktransporter.core.data.state

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.sinelynx.bricktransporter.core.data.di.ApplicationScope
import com.sinelynx.bricktransporter.core.data.filedata.UserDataSyncCoordinator
import com.sinelynx.bricktransporter.core.data.repository.UserInfoStoreRepository
import com.sinelynx.bricktransporter.core.datastore.datasource.auth.AuthStoreDataSource
import com.sinelynx.bricktransporter.core.model.entity.Account
import com.sinelynx.bricktransporter.core.model.entity.Auth
import com.sinelynx.bricktransporter.core.model.entity.ProjectTreeNode
import com.sinelynx.bricktransporter.core.model.entity.User
import com.sinelynx.bricktransporter.core.model.entity.toProjectTree
import com.sinelynx.bricktransporter.core.model.request.auth.GetAppUserInfoRequest
import com.sinelynx.bricktransporter.core.model.request.project.DeviceTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.BRICK_FORKLIFT_DICT_VALUE
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.containsDeviceType
import com.sinelynx.bricktransporter.core.model.response.project.findBrickForkliftDevices
import com.sinelynx.bricktransporter.core.model.state.DeviceStatusStream
import com.sinelynx.bricktransporter.core.model.state.TaskSchedulerStream
import com.sinelynx.bricktransporter.core.network.datasource.auth.AuthNetworkDataSource
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.core.util.storage.MMKVKey
import com.sinelynx.bricktransporter.core.util.storage.MMKVUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局应用状态管理类
 *
 * 该类负责管理整个应用的全局状态，包括：
 * - 用户登录状态
 * - 用户认证信息（token等）
 * - 用户个人信息
 *
 * 通过StateFlow提供响应式的状态管理，任何组件都可以订阅状态变化
 *
 * @param userInfoRepository 用户信息网络仓库
 * @param mmkvUtils MMKV工具类
 * @param applicationScope 应用级协程作用域
 * @author Dreamj
 */
@Singleton
class AppState @Inject constructor(
    private val userInfoStoreRepository: UserInfoStoreRepository,
    private val authStoreDataSource: AuthStoreDataSource,
    private val authNetworkDataSource: AuthNetworkDataSource,
    private val projectNetworkDataSource: ProjectNetworkDataSource,
    private val userDataSyncCoordinator: UserDataSyncCoordinator,
    private val mmkvUtils: MMKVUtils,
    @param:ApplicationScope private val applicationScope: CoroutineScope
) {
    data class RuntimeTaskState(
        val leftWheelSpeedMps: Float = 0f,
        val discSpeedRpm: Int = 0,
    )

    data class TcpEndpoint(
        val host: String,
        val port: Int
    ) {
        val address: String
            get() = "$host:$port"
    }

    data class ProjectTreeState(
        val projectId: String? = null,
        val roots: List<ProjectTreeNode> = emptyList(),
        val isLoading: Boolean = false,
        val errorMessage: String? = null,
    )

    data class DeviceLocationItemState(
        val devCode: String,
        val devName: String,
        val productCode: String = "002",
        val selectedFloorId: String? = null,
        val selectedFloorName: String? = null,
        val isExpanded: Boolean = false,
    )

    data class DeviceLocationDialogState(
        val visible: Boolean = false,
        val devices: List<DeviceLocationItemState> = emptyList(),
        val isSubmitting: Boolean = false,
    )

    private val _deviceLocationDialogState = MutableStateFlow(DeviceLocationDialogState())
    val deviceLocationDialogState: StateFlow<DeviceLocationDialogState> = _deviceLocationDialogState.asStateFlow()

    fun triggerDeviceOnline(devCode: String, productCode: String = "002") {
        val trimmedDevCode = devCode.trim()
        if (trimmedDevCode.isEmpty()) return
        val devName = _brickForkliftDevices.value
            .firstOrNull { it.deviceId == trimmedDevCode }
            ?.dictLabel
            ?.takeIf(String::isNotBlank)
            ?: trimmedDevCode
        val current = _deviceLocationDialogState.value
        val existingIndex = current.devices.indexOfFirst { it.devCode == trimmedDevCode }
        val updatedDevices = if (existingIndex >= 0) {
            current.devices.map { item ->
                if (item.devCode == trimmedDevCode) item.copy(devName = devName) else item
            }
        } else {
            current.devices + DeviceLocationItemState(
                devCode = trimmedDevCode,
                devName = devName,
                productCode = productCode,
            )
        }
        _deviceLocationDialogState.value = current.copy(
            visible = true,
            devices = updatedDevices,
        )
    }

    private fun triggerColdStartDeviceLocationDialog() {
        _brickForkliftDevices.value
            .mapNotNull { it.deviceId?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
            .forEach(::triggerDeviceOnline)
    }

    fun toggleDeviceLocationItemExpanded(devCode: String) {
        val current = _deviceLocationDialogState.value
        val updatedDevices = current.devices.map { item ->
            if (item.devCode == devCode) item.copy(isExpanded = !item.isExpanded) else item
        }
        _deviceLocationDialogState.value = current.copy(devices = updatedDevices)
    }

    fun selectDeviceFloor(devCode: String, floorId: String, floorName: String) {
        val current = _deviceLocationDialogState.value
        val updatedDevices = current.devices.map { item ->
            if (item.devCode == devCode) {
                item.copy(
                    selectedFloorId = floorId,
                    selectedFloorName = floorName,
                    isExpanded = false,
                )
            } else {
                item
            }
        }
        _deviceLocationDialogState.value = current.copy(devices = updatedDevices)
    }

    fun dismissDeviceLocationDialog() {
        _deviceLocationDialogState.value = _deviceLocationDialogState.value.copy(visible = false)
    }

    fun confirmDeviceLocations() {
        dismissDeviceLocationDialog()
    }

    // 用户登录状态
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    // 本地认证状态是否已完成恢复
    private val _isSessionInitialized = MutableStateFlow(false)
    val isSessionInitialized: StateFlow<Boolean> = _isSessionInitialized.asStateFlow()

    private var initializationStarted = false

    // 服务端用户 UUID，用于隔离本地文件和 Room 缓存。
    private val _userId = MutableStateFlow("")
    val userId: StateFlow<String> = _userId.asStateFlow()

    // 用户授权信息
    private val _auth = MutableStateFlow<Auth?>(null)
    val auth: StateFlow<Auth?> = _auth.asStateFlow()

    // 用户信息
    private val _userInfo = MutableStateFlow<User?>(null)
    val userInfo: StateFlow<User?> = _userInfo.asStateFlow()

    private val _projectTree = MutableStateFlow(ProjectTreeState())
    val projectTree: StateFlow<ProjectTreeState> = _projectTree.asStateFlow()

    private val _brickForkliftDevices = MutableStateFlow<List<DeviceTreeNode>>(emptyList())
    val brickForkliftDevices: StateFlow<List<DeviceTreeNode>> = _brickForkliftDevices.asStateFlow()

    private var brickForkliftProjectId: String? = null
    private val brickForkliftRefreshGeneration = AtomicLong(0)
    private val projectScopedRefreshGeneration = AtomicLong(0)

    private var projectFileSyncJob: Job? = null
    private var syncingProjectKey: String? = null
    private var hasCompletedColdStartFileSync = false

    /** TCP 连接使用的 IP 地址，默认空，优先从 MMKV 加载 */
    private val _tcpIpAddress = MutableStateFlow("")
    val tcpIpAddress: StateFlow<String> = _tcpIpAddress.asStateFlow()

    // 运行时任务状态（来自 SDK DeviceStatusReport）
    private val _runtimeTaskState = MutableStateFlow(RuntimeTaskState())
    val runtimeTaskState: StateFlow<RuntimeTaskState> = _runtimeTaskState.asStateFlow()

    private val _videoStreamUrl = MutableStateFlow<String?>(null)
    val videoStreamUrl: StateFlow<String?> = _videoStreamUrl.asStateFlow()

    fun updateVideoStreamUrl(streamUrl: String) {
        _videoStreamUrl.value = streamUrl.takeIf(String::isNotBlank)
    }

    /** 关闭摄像头浮窗等场景：清空流地址，避免 UI 与播放器残留上次会话 */
    fun clearVideoStreamInfo() {
        _videoStreamUrl.value = null
    }

    /**
     * 设置ip地址和端口
     */
    fun setTcpIpAddress(ip: String, port: String) {
        val trimmedIp = ip.trim()
        val trimmedPort = port.trim()
        val trimmed = if (trimmedIp.isNotBlank() && trimmedPort.isNotBlank()) {
            "$trimmedIp:$trimmedPort"
        } else {
            ""
        }
        _tcpIpAddress.value = trimmed
        if (trimmed.isNotEmpty()) {
            mmkvUtils.putString(MMKVKey.TCP_IP_ADDRESS, trimmed)
        } else {
            mmkvUtils.remove(MMKVKey.TCP_IP_ADDRESS)
        }
    }

    fun setTcpEndpoint(endpoint: TcpEndpoint) {
        setTcpIpAddress(endpoint.host, endpoint.port.toString())
    }

    fun resolveTcpEndpoint(): TcpEndpoint {
        return parseTcpEndpoint(_tcpIpAddress.value)
    }

    fun parseTcpEndpoint(address: String): TcpEndpoint {
        val trimmed = address.trim()
        if (trimmed.isBlank()) {
            return TcpEndpoint(DEFAULT_TCP_HOST, MAP_PORT)
        }

        val separatorIndex = trimmed.lastIndexOf(':')
        if (separatorIndex <= 0 || separatorIndex == trimmed.lastIndex) {
            return TcpEndpoint(trimmed, MAP_PORT)
        }

        val host = trimmed.substring(0, separatorIndex).trim()
        val port = trimmed.substring(separatorIndex + 1).trim().toIntOrNull()
        return TcpEndpoint(
            host = host.ifBlank { DEFAULT_TCP_HOST },
            port = port?.takeIf { it in 1..65535 } ?: MAP_PORT
        )
    }

    /**
     * 初始化应用状态
     * 由外部调用而不是自动初始化
     *
     * @author Dreamj
     */
    fun initialize() {
        if (initializationStarted) return
        initializationStarted = true

        applicationScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val storedAuth = authStoreDataSource.getAuth()
                        ?.takeIf { it.token.isNotBlank() && !it.isExpired() }
                    val isAuthorized = storedAuth?.let { auth ->
                        runCatching {
                            authNetworkDataSource.authorizeToken(auth.token).isSucceeded
                        }.getOrDefault(false)
                    } ?: false
                    val auth = storedAuth?.takeIf { isAuthorized }
                    if (auth == null) {
                        authStoreDataSource.clearAll()
                        userInfoStoreRepository.clearUserInfo()
                        clearProjectTree()
                    }
                    val user = auth?.let { userInfoStoreRepository.getUserInfo() }
                    val savedTcpIp = mmkvUtils.getString(MMKVKey.TCP_IP_ADDRESS, "").orEmpty()
                    Triple(auth, user, savedTcpIp)
                }
            }.onSuccess { (auth, user, savedTcpIp) ->
                _auth.value = auth
                _userInfo.value = user
                _userId.value = user?.id.orEmpty()
                _isLoggedIn.value = auth != null
                if (savedTcpIp.isNotBlank()) {
                    LogUtils.d("AppState: load tcp ip from MMKV: $savedTcpIp")
                    _tcpIpAddress.value = savedTcpIp
                }
                if (auth != null) {
                    refreshCurrentUserInfo()
                        .onSuccess { triggerColdStartDeviceLocationDialog() }
                        .onFailure { throwable ->
                            LogUtils.w(
                                "AppState",
                                "恢复会话后刷新账号信息失败，已按普通操作员处理: ${throwable.message.orEmpty()}",
                            )
                        }
                }
            }.onFailure {
                _auth.value = null
                _userInfo.value = null
                _userId.value = ""
                _isLoggedIn.value = false
                clearProjectTree()
            }
            _isSessionInitialized.value = true
        }
    }



    /**
     * 更新用户登录状态
     *
     * @param auth 认证信息
     * @param user 用户信息
     * @author Dreamj
     */
    suspend fun updateUserState(auth: Auth, user: User) {
        // 保存到本地存储
        userInfoStoreRepository.saveUserInfo(user)

        // 更新内存中的状态
        _auth.value = auth
        _userInfo.value = user
        _userId.value = user.id
        _isLoggedIn.value = true
    }

    /**
     * 更新用户信息
     *
     * @param user 新的用户信息
     * @author Dreamj
     */
    suspend fun updateUserInfo(user: User) {
        // 保存到本地存储
        userInfoStoreRepository.saveUserInfo(user)

        // 更新内存中的状态
        _userInfo.value = user
        _userId.value = user.id
    }

    /**
     * 从服务端刷新当前登录用户资料与角色。失败时保留用户身份信息，但强制降级为普通操作员。
     */
    suspend fun refreshCurrentUserInfo(): Result<User> {
        val currentUser = _userInfo.value
        var refreshedProjectId: String? = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val token = _auth.value?.token.orEmpty().trim()
                check(token.isNotEmpty()) { "登录凭证为空" }
                val response = authNetworkDataSource.getAppUserInfo(
                    token = token,
                    request = GetAppUserInfoRequest(),
                )
                check(response.isSucceeded) {
                    response.message?.takeIf { it.isNotBlank() } ?: "账号信息查询失败"
                }
                val data = requireNotNull(response.data) { "账号信息为空" }
                val profile = requireNotNull(data.user) { "账号资料为空" }
                val userId = profile.id.orEmpty().trim()
                require(userId.isNotEmpty()) { "账号 ID 为空" }
                refreshedProjectId = profile.projectId?.trim()?.takeIf { it.isNotEmpty() }
                User(
                    id = userId,
                    userName = profile.userName.orEmpty().trim().ifEmpty {
                        currentUser?.userName.orEmpty()
                    },
                    name = profile.name.orEmpty().trim().ifEmpty {
                        currentUser?.name.orEmpty().ifEmpty { profile.userName.orEmpty().trim() }
                    },
                    role = resolveAuthenticatedUserRole(data.roles.map { it.roleName }),
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }

        result.onSuccess { user ->
            updateUserInfo(user)
            val projectId = refreshedProjectId
            if (projectId == null) {
                clearProjectTree()
                _projectTree.value = ProjectTreeState(errorMessage = "当前账号未关联项目")
            } else {
                refreshProjectScopedData(projectId)
            }
        }.onFailure {
            currentUser?.let { user ->
                updateUserInfo(user.copy(role = OPERATOR_ROLE))
            }
        }
        return result
    }

    private suspend fun refreshProjectScopedData(projectId: String) {
        val normalizedProjectId = projectId.trim()
        val requestGeneration = projectScopedRefreshGeneration.incrementAndGet()
        prepareBrickForkliftProject(normalizedProjectId)

        refreshProjectTree(projectId).onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            LogUtils.w(
                "AppState",
                "项目树加载失败: ${throwable.message.orEmpty()}",
            )
        }
        if (projectScopedRefreshGeneration.get() != requestGeneration) return

        refreshBrickForkliftDevices(projectId).onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            LogUtils.w(
                "AppState",
                "叉砖车设备列表加载失败: ${throwable.message.orEmpty()}",
            )
        }
    }

    /**
     * 刷新当前项目的叉砖车设备列表。
     *
     * 设备树完整拉取后根据稳定字典编码过滤；失败时清空当前请求所属项目的列表。
     */
    suspend fun refreshBrickForkliftDevices(
        projectId: String,
    ): Result<List<DeviceTreeNode>> {
        val normalizedProjectId = projectId.trim()
        val token = _auth.value?.token.orEmpty().trim()
        if (normalizedProjectId.isEmpty()) {
            clearBrickForkliftDevices()
            return Result.failure(IllegalStateException("项目 ID 为空"))
        }
        if (token.isEmpty()) {
            clearBrickForkliftDevices()
            return Result.failure(IllegalStateException("登录凭证为空"))
        }

        val requestGeneration = brickForkliftRefreshGeneration.incrementAndGet()
        prepareBrickForkliftProject(normalizedProjectId)

        val result = withContext(Dispatchers.IO) {
            runCatching {
                val response = projectNetworkDataSource.getDeviceTreeByType(
                    token = token,
                    request = DeviceTreeRequest(projectId = normalizedProjectId),
                )
                check(response.isSucceeded) {
                    response.message?.takeIf { it.isNotBlank() } ?: "设备树查询失败"
                }
                check(response.data.containsDeviceType(BRICK_FORKLIFT_DICT_VALUE)) {
                    "未找到叉砖车设备类型"
                }
                response.data.findBrickForkliftDevices()
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }

        if (
            brickForkliftProjectId == normalizedProjectId &&
            brickForkliftRefreshGeneration.get() == requestGeneration
        ) {
            _brickForkliftDevices.value = result.getOrElse { emptyList() }
        }
        return result
    }

    suspend fun refreshProjectTree(
        projectId: String = _projectTree.value.projectId.orEmpty(),
    ): Result<List<ProjectTreeNode>> {
        val normalizedProjectId = projectId.trim()
        val token = _auth.value?.token.orEmpty().trim()
        if (normalizedProjectId.isEmpty()) {
            val error = IllegalStateException("项目 ID 为空")
            _projectTree.value = ProjectTreeState(errorMessage = error.message)
            return Result.failure(error)
        }
        if (token.isEmpty()) {
            val error = IllegalStateException("登录凭证为空")
            _projectTree.value = ProjectTreeState(
                projectId = normalizedProjectId,
                errorMessage = error.message,
            )
            return Result.failure(error)
        }

        _projectTree.value = _projectTree.value.copy(
            projectId = normalizedProjectId,
            isLoading = true,
            errorMessage = null,
        )
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val response = projectNetworkDataSource.getRegionTree(
                    token = token,
                    projectId = normalizedProjectId,
                )
                check(response.isSucceeded) {
                    response.message?.takeIf { it.isNotBlank() } ?: "项目树查询失败"
                }
                response.data.toProjectTree()
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }
        result.onSuccess { roots ->
            _projectTree.value = ProjectTreeState(
                projectId = normalizedProjectId,
                roots = roots,
            )
            if (!hasCompletedColdStartFileSync) {
                hasCompletedColdStartFileSync = true
                startProjectFileSync(
                    userId = _userId.value,
                    token = token,
                    projectId = normalizedProjectId,
                )
            }
        }.onFailure { throwable ->
            _projectTree.value = _projectTree.value.copy(
                isLoading = false,
                errorMessage = throwable.message?.takeIf { it.isNotBlank() } ?: "项目树查询失败",
            )
        }
        return result
    }

    private fun clearProjectTree() {
        projectScopedRefreshGeneration.incrementAndGet()
        projectFileSyncJob?.cancel()
        projectFileSyncJob = null
        syncingProjectKey = null
        hasCompletedColdStartFileSync = false
        _projectTree.value = ProjectTreeState()
        clearBrickForkliftDevices()
    }

    private fun prepareBrickForkliftProject(projectId: String) {
        if (brickForkliftProjectId != projectId) {
            brickForkliftProjectId = projectId
            _brickForkliftDevices.value = emptyList()
        }
    }

    private fun clearBrickForkliftDevices() {
        brickForkliftRefreshGeneration.incrementAndGet()
        brickForkliftProjectId = null
        _brickForkliftDevices.value = emptyList()
    }

    /**
     * 在项目树加载成功后异步同步文件服务器快照，不阻塞项目树和页面展示。
     *
     * 同一用户、同一项目已有同步任务时不会重复启动；切换用户或项目时会取消旧任务。
     * 同步失败时保留上一份可用缓存。
     *
     * @param userId GetAppUserInfo 返回的用户 UUID。
     * @param token 当前登录 Token，仅传递给文件元数据接口。
     * @param projectId 当前用户关联的项目 ID。
     */
    private fun startProjectFileSync(
        userId: String,
        token: String,
        projectId: String,
    ) {
        val syncKey = "$userId:$projectId"
        if (syncingProjectKey == syncKey && projectFileSyncJob?.isActive == true) return
        projectFileSyncJob?.cancel()
        syncingProjectKey = syncKey
        projectFileSyncJob = applicationScope.launch {
            userDataSyncCoordinator.sync(
                userId = userId,
                token = token,
                projectId = projectId,
            ).onSuccess { result ->
                LogUtils.d(
                    "项目文件同步成功：projectId=${result.projectId}, files=${result.fileCount}, maps=${result.mapCount}",
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                LogUtils.w(
                    "AppState",
                    "项目文件同步失败，继续使用本地缓存: ${throwable.message.orEmpty()}",
                )
            }
        }
    }


    /**
     * 用户登出
     *
     * @author Dreamj
     */
    suspend fun logout(): Result<Unit> {
        val localLogoutResult = withContext(Dispatchers.IO) {
            val token = _auth.value?.token.orEmpty().trim()
            if (token.isNotEmpty()) {
                runCatching {
                    val response = authNetworkDataSource.logout(token)
                    check(response.isSucceeded) {
                        response.message?.takeIf { it.isNotBlank() } ?: "服务端退出登录失败"
                    }
                }.onFailure { throwable ->
                    LogUtils.w(
                        "AppState",
                        "服务端退出登录失败，继续清理本地登录状态: ${throwable.message.orEmpty()}",
                    )
                }
            }

            runCatching {
                authStoreDataSource.clearAll()
                userInfoStoreRepository.clearUserInfo()
            }
        }

        if (localLogoutResult.isSuccess) {
            // 本地信息清理成功后再重置内存登录态。
            _isLoggedIn.value = false
            _auth.value = null
            _userInfo.value = null
            _userId.value = ""
            clearProjectTree()
        }
        return localLogoutResult
    }


    /**
     * 清除设备状态
     * 当TCP连接断开时调用，重置所有设备状态为未连接状态
     *
     * @author Dreamj
     */
    fun clearDeviceStatus() {
        LogUtils.d("clearDeviceStatus")
        _runtimeTaskState.value = RuntimeTaskState()
        DeviceStatusStream.reset()
        TaskSchedulerStream.reset()
        _videoStreamUrl.value = null
    }

    fun updateRuntimeTaskState(
        leftWheelSpeedMps: Float,
        discSpeedRpm: Int,
    ) {
        _runtimeTaskState.value = RuntimeTaskState(
            leftWheelSpeedMps = leftWheelSpeedMps,
            discSpeedRpm = discSpeedRpm,
        )
    }

    // ==================== 账号管理模块接口 ====================

    /** 获取所有本地账号列表。首次使用时为空，并一次性清理历史版本内置的测试账号。 */
    fun getAccountList(): List<Account> {
        val json = mmkvUtils.getString("account_list", "")
        if (json.isNullOrEmpty()) {
            mmkvUtils.putBoolean(ACCOUNT_TEST_DATA_MIGRATED_KEY, true)
            return emptyList()
        }
        val type = object : TypeToken<List<Account>>() {}.type
        val accounts = try {
            Gson().fromJson<List<Account>>(json, type).orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        if (mmkvUtils.getBoolean(ACCOUNT_TEST_DATA_MIGRATED_KEY)) return accounts

        val migratedAccounts = removeBuiltInTestAccounts(accounts)
        saveAccountList(migratedAccounts)
        mmkvUtils.putBoolean(ACCOUNT_TEST_DATA_MIGRATED_KEY, true)
        return migratedAccounts
    }

    /**
     * 保存账号列表
     */
    fun saveAccountList(accounts: List<Account>) {
        val json = Gson().toJson(accounts)
        mmkvUtils.putString("account_list", json)
    }

    /**
     * 新增账号，如果用户名冲突则返回 false
     */
    fun addAccount(account: Account): Boolean {
        val list = getAccountList().toMutableList()
        if (list.any { it.username == account.username }) {
            return false
        }
        list.add(account)
        saveAccountList(list)
        return true
    }

    /**
     * 编辑/更新已有账号
     */
    fun updateAccount(account: Account): Boolean {
        val list = getAccountList().toMutableList()
        val index = list.indexOfFirst { it.username == account.username }
        if (index == -1) return false
        list[index] = account
        saveAccountList(list)
        return true
    }

    /**
     * 删除已有账号
     */
    fun deleteAccount(username: String): Boolean {
        val list = getAccountList().toMutableList()
        val removed = list.removeAll { it.username == username }
        if (removed) {
            saveAccountList(list)
        }
        return removed
    }

    companion object {
        const val MAP_PORT = 8002
        const val DEFAULT_TCP_HOST = "192.168.11.2"
        private const val ACCOUNT_TEST_DATA_MIGRATED_KEY = "account_test_data_migrated_v1"
        private const val OPERATOR_ROLE = "operator"
    }
}

internal fun resolveAuthenticatedUserRole(roleNames: List<String?>): String {
    val isAdmin = roleNames.any { roleName ->
        val normalized = roleName?.trim()?.lowercase().orEmpty()
        normalized == "admin" ||
            normalized.contains("administrator") ||
            normalized.contains("管理员")
    }
    return if (isAdmin) "admin" else "operator"
}

internal fun removeBuiltInTestAccounts(accounts: List<Account>): List<Account> {
    return accounts.filterNot { account ->
        account.role == "admin" && account.password == "123456" &&
            (
                account.username == "张三" && account.nickName == "张三" ||
                    account.username == "admin" && account.nickName == "管理员"
                )
    }
}

package com.sinelynx.bricktransporter.core.mqtt.client

import android.annotation.SuppressLint
import android.content.Context
import com.sinelynx.bricktransporter.core.data.di.ApplicationScope
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.mqtt.BuildConfig
import com.sinelynx.bricktransporter.core.mqtt.MqttBrokerConfig
import com.sinelynx.bricktransporter.core.mqtt.MqttConnectionState
import com.sinelynx.bricktransporter.core.mqtt.MqttManager
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * App 访问 TileCarrier 的唯一 MQTT 业务入口。
 *
 * 职责包括：跟随登录状态连接/断开 Broker、订阅目标设备状态、发布设备命令、等待命令回复，
 * 并通过 [events] 向其他业务模块分发状态和回复。页面不应直接拼接 Topic 或调用 [MqttManager]。
 */
@Singleton
class PlatformMqttClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val appState: AppState,
    private val mqttManager: MqttManager,
    private val protocol: MqttProtocol,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /** 防止多个页面首次发送命令时并发创建 MQTT 连接。 */
    private val connectionMutex = Mutex()
    /** 页面级状态订阅采用引用计数，最后一个页面离开后才真正取消 Broker 订阅。 */
    private val deviceStatusSubscriptionMutex = Mutex()
    @Volatile
    private var deviceStatusSubscriberCount = 0
    private val deviceOfflineJobs = mutableMapOf<String, Job>()
    @Volatile
    private var knownDeviceIds: Set<String> = emptySet()
    @Volatile
    private var knownProjectId: String? = null
    private var subscribedDeviceIds: Set<String> = emptySet()
    private val deviceRegistryGeneration = AtomicLong(0L)
    /** 防止嵌入式重复上报上传成功回复时并发刷新同一项目。 */
    private var projectUploadRefreshJob: Job? = null
    /** Step 1 基准包上传回复由向导自行下载工作区时，跳过一次全局 Room 同步。 */
    private val suppressNextProjectUploadRefresh = AtomicBoolean(false)
    /** 保护 [start] 的一次性初始化状态。 */
    private val startLock = Any()
    private var started = false

    /** 当前物联网平台产品编码，由构建变体统一配置。 */
    private val productCode: String get() = BuildConfig.MQTT_PRODUCT_CODE

    private val _events = MutableSharedFlow<MqttEvent>(extraBufferCapacity = 64)
    /** 已解析的设备状态、在线状态和命令回复事件流。 */
    val events: SharedFlow<MqttEvent> = _events.asSharedFlow()

    /** MQTT Broker 的实时连接状态，供业务网关判断命令是否具备发送条件。 */
    val connectionState: StateFlow<MqttConnectionState> = mqttManager.connectionState

    private val _deviceStatuses = MutableStateFlow<Map<String, DeviceStatusData>>(emptyMap())
    val deviceStatuses: StateFlow<Map<String, DeviceStatusData>> = _deviceStatuses.asStateFlow()

    private val _deviceStates = MutableStateFlow<Map<String, DeviceStateData>>(emptyMap())
    val deviceStates: StateFlow<Map<String, DeviceStateData>> = _deviceStates.asStateFlow()

    private val _deviceOnlineStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val deviceOnlineStates: StateFlow<Map<String, Boolean>> = _deviceOnlineStates.asStateFlow()

    /** 当前是否已经与 MQTT Broker 建立连接。 */
    fun isConnected(): Boolean = connectionState.value is MqttConnectionState.Connected

    /**
     * 订阅指定设备的综合状态 Topic，并以超时窗口内是否收到正常上报判断设备在线。
     *
     * 当指定设备已经由页面级状态订阅持有时复用现有订阅，避免探测结束后误取消实时状态流。
     */
    suspend fun checkDeviceOnline(
        deviceId: String,
        timeoutMs: Long = DEVICE_STATUS_TIMEOUT_MS,
    ): Result<Boolean> = runCatching {
        val resolvedDeviceId = deviceId.trim().takeIf(String::isNotEmpty)
            ?: throw IllegalArgumentException("设备编码不能为空")
        require(timeoutMs > 0) { "设备在线检测超时时间必须大于 0" }
        requireKnownDevice(resolvedDeviceId)
        ensureConnected()
        if (_deviceOnlineStates.value[resolvedDeviceId] == true) {
            return@runCatching true
        }

        coroutineScope {
            val statusTopic = MqttTopics.status(productCode, resolvedDeviceId)
            val statusWaiter = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(timeoutMs) {
                    mqttManager.incomingMessages.first { message -> message.topic == statusTopic }
                } != null
            }
            var subscribedByProbe = false
            try {
                val sharedSubscription = deviceStatusSubscriptionMutex.withLock {
                    resolvedDeviceId in subscribedDeviceIds && deviceStatusSubscriberCount > 0
                }
                if (!sharedSubscription) {
                    mqttManager.subscribe(statusTopic, qos = 0)
                    subscribedByProbe = true
                }
                statusWaiter.await()
            } finally {
                statusWaiter.cancel()
                if (subscribedByProbe) {
                    runCatching { mqttManager.unsubscribe(statusTopic) }
                        .onFailure { LogUtils.e(TAG, "unsubscribe device probe failed: ${it.message}") }
                }
            }
        }
    }

    /** 页面显示时注册综合状态消费者；首个消费者负责订阅设备 `status` Topic。 */
    suspend fun acquireDeviceStatusUpdates(): Result<Unit> = runCatching {
        withContext(NonCancellable) {
            deviceStatusSubscriptionMutex.withLock {
                if (deviceStatusSubscriberCount == 0) {
                    ensureConnected()
                    knownDeviceIds.forEach { deviceId ->
                        mqttManager.subscribe(MqttTopics.status(productCode, deviceId), qos = 0)
                    }
                    _deviceOnlineStates.value = knownDeviceIds.associateWith { false }
                }
                deviceStatusSubscriberCount++
            }
        }
    }

    /** 页面隐藏时注销消费者；最后一个消费者离开后取消订阅并清除过期状态。 */
    suspend fun releaseDeviceStatusUpdates(): Result<Unit> = runCatching {
        withContext(NonCancellable) {
            deviceStatusSubscriptionMutex.withLock {
                if (deviceStatusSubscriberCount > 0) deviceStatusSubscriberCount--
                if (deviceStatusSubscriberCount == 0) {
                    subscribedDeviceIds.forEach { deviceId ->
                        mqttManager.unsubscribe(MqttTopics.status(productCode, deviceId))
                    }
                    deviceOfflineJobs.values.forEach(Job::cancel)
                    deviceOfflineJobs.clear()
                    _deviceStatuses.value = emptyMap()
                    _deviceOnlineStates.value = emptyMap()
                }
            }
        }
    }

    /**
     * 启动全局 MQTT 观察任务。可重复调用，但只会初始化一次。
     *
     * 登录成功时建立连接；退出登录时断开连接，避免继续接收或控制设备。
     */
    fun start() {
        synchronized(startLock) {
            if (started) return
            started = true
        }
        observeIncomingMessages()
        observeDeviceRegistry()
    }

    /** 发布手动摇杆控制；只等待 Broker 接收发布，不等待设备业务回复。 */
    suspend fun manualControl(
        deviceId: String,
        remoteX: Double,
        remoteY: Double,
        speedRatio: Double,
        maxSpeedMps: Double? = null,
    ): Result<Unit> = publishToDevice(
        deviceId,
        MqttTopics::manualControl,
        MqttPayloadFactory.manualControl(remoteX, remoteY, speedRatio, maxSpeedMps),
    )

    /** 发布设备控制模式切换；最终结果由综合状态上报确认。 */
    suspend fun setControlMode(deviceId: String, mode: DeviceControlMode): Result<Unit> =
        publishToDevice(
            deviceId,
            MqttTopics::controlMode,
            MqttPayloadFactory.controlMode(mode),
        )

    /** 发布照明控制；最终结果由综合状态中的 lightingStatus 确认。 */
    suspend fun setLighting(deviceId: String, command: Int): Result<Unit> =
        publishToDevice(
            deviceId,
            MqttTopics::controlLighting,
            MqttPayloadFactory.lightingControl(command),
        )

    /** 写入手动运行速度上限；只确认 MQTT 发布完成。 */
    suspend fun writeSettings(deviceId: String, runSpeed: Double): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::settingsWrite, MqttPayloadFactory.settings(runSpeed))

    /** 通过新版控制 Topic 写入 PLC 声光报警命令；只确认 MQTT 发布完成。 */
    suspend fun setIndicator(deviceId: String, command: Int): Result<Unit> =
        publishToDevice(
            deviceId,
            MqttTopics::controlIndicator,
            MqttPayloadFactory.indicatorControl(command),
        )

    /** 通过新版控制 Topic 触发一次故障复位流程；只确认 MQTT 发布完成。 */
    suspend fun resetFault(deviceId: String): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::controlFaultReset, EmptyData())

    /** 通过新版控制 Topic 手动控制油缸；只确认 MQTT 发布完成，不等待业务回复。 */
    suspend fun controlCylinder(deviceId: String, command: String): Result<Unit> =
        publishToDevice(
            deviceId,
            MqttTopics::controlCylinder,
            MqttPayloadFactory.cylinderControl(command),
        )

    /** 下发楼层设置；兼容主页和任务批量投递的发布语义。 */
    suspend fun sendDeviceFloorCurrent(
        deviceId: String,
        mapId: String,
        floorId: String,
    ): Result<Unit> = runCatching {
        require(mapId.isNotBlank() && floorId.isNotBlank()) { "请选择拥有有效地图的楼层" }
        requireProjectId() to requireKnownDevice(deviceId)
    }.fold(
        onSuccess = { (projectId, resolvedDeviceId) ->
            publish(MqttTopics.floorSetCurrent(resolvedDeviceId),
                MqttPayloadFactory.floorSetCurrent(projectId, mapId, floorId))
        },
        onFailure = { Result.failure(it) },
    )

    /** 地图管理专用：等待设备完成重定位后的最终业务回复。 */
    suspend fun setDeviceFloorAndAwaitLocalization(
        deviceId: String,
        mapId: String,
        floorId: String,
    ): Result<Unit> = runCatching {
        require(mapId.isNotBlank() && floorId.isNotBlank()) { "请选择拥有有效地图的楼层" }
        requireKnownDevice(deviceId) to MqttPayloadFactory.floorSetCurrent(requireProjectId(), mapId, floorId)
    }.fold(
        onSuccess = { (resolvedDeviceId, data) ->
            request(MqttTopics.floorSetCurrent(resolvedDeviceId), data, 180_000L).mapCatching { reply ->
                check(reply.mapId == data.mapId && reply.projectId == data.projectId &&
                    reply.floorId == data.floorId && reply.localizationReady == true) {
                    "楼层回复与当前地图不匹配，请重试"
                }
                Unit
            }
        },
        onFailure = { Result.failure(it) },
    )

    fun simulatedElevatorDeviceCodes(): Set<String> =
        deviceStatuses.value.mapNotNull { (deviceId, status) ->
            status.simulatedElevatorDeviceCode.takeIf {
                it.isNotBlank() && deviceOnlineStates.value[deviceId] != false
            }
        }.toSet()

    suspend fun controlElevator(
        deviceId: String,
        action: ElevatorPanelAction,
        floor: Int?,
    ): Result<ElevatorPanelStatus> =
        request(MqttTopics.elevatorControl(deviceId), ElevatorPanelRequest(action.wireValue, floor), 3000L)
            .mapCatching { requireNotNull(it.elevatorControl) { "车辆未返回电梯状态" } }

    /** 发送空请求体并等待设备确认电梯释放结果。 */
    suspend fun releaseElevator(deviceId: String): Result<CommandReplyData> =
        runCatching { MqttTopics.elevatorRelease(deviceId) }.fold(
            onSuccess = { request(it, EmptyData()) },
            onFailure = { Result.failure(it) },
        )

    /** 下发完整任务配置；只确认 MQTT 发布完成。 */
    suspend fun configureTask(deviceId: String, data: TaskConfigData): Result<Unit> =
        publishForProject(deviceTopic(deviceId, MqttTopics::taskConfig)) { data.copy(projectId = it) }

    suspend fun preflightTask(deviceId: String, task: ProjectTaskDefinition): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::taskPreflight), task, 15000L).mapCatching { reply ->
            val hasStops = task.unloadingPoints.any {
                it.outboundStopWaypointIds.isNotEmpty() || it.returnStopWaypointIds.isNotEmpty()
            }
            check(!hasStops || reply.supportsWaypointStops == true) {
                "车辆版本不支持定姿停车点，请先更新板端"
            }
            reply
        }

    /** 开始指定任务；只确认 MQTT 发布完成。 */
    suspend fun startTask(deviceId: String, taskId: String): Result<Unit> =
        requestForProject(deviceTopic(deviceId, MqttTopics::taskStart)) { TaskStartData(taskId, it) }.map { Unit }

    /** 继续在装货、卸货或电梯换层节点等待的任务。 */
    suspend fun continueTask(deviceId: String, taskId: String, taskContinueToken: String): Result<Unit> {
        if (taskContinueToken.isBlank()) {
            return Result.failure(IllegalStateException("请刷新车辆状态，确认当前等待阶段后再继续"))
        }
        return requestForProject(deviceTopic(deviceId, MqttTopics::taskContinue)) {
            TaskContinueData(taskId, it, taskContinueToken)
        }.map { Unit }
    }

    /** 暂停运行中的任务。 */
    suspend fun pauseTask(deviceId: String, taskId: String, reason: String = "platform_pause"): Result<Unit> =
        publishForProject(deviceTopic(deviceId, MqttTopics::taskPause)) { TaskPauseData(taskId, it, reason) }

    /** 停止指定任务；该方法不是整机急停，只确认 MQTT 发布完成。 */
    suspend fun stopTask(deviceId: String, taskId: String, reason: String = "platform_stop"): Result<Unit> =
        publishForProject(deviceTopic(deviceId, MqttTopics::taskStop)) { TaskStopData(taskId, it, reason) }

    /** 人工确认装货、卸货或泊车等现场业务已经完成。 */
    suspend fun setTaskOperation(deviceId: String, operationState: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::taskStateSet)) {
            MqttPayloadFactory.taskOperation(it, operationState)
        }

    /** 请求路径规划，并等待同一 Topic 的 `/reply` 业务结果。 */
    suspend fun planPath(deviceId: String, data: PathPlanData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pathPlan)) { data.copy(projectId = it) }

    /** 查询导航当前发布的全局路径；无可用路径时仍返回设备的完整结构化回复。 */
    suspend fun requestGlobalPath(
        deviceId: String,
        maxPoints: Int = DEFAULT_GLOBAL_PATH_MAX_POINTS,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): Result<GlobalPathReplyData> = runCatching {
        val resolvedDeviceId = requireKnownDevice(deviceId)
        require(maxPoints > 0) { "maxPoints 必须大于 0" }
        requestCustom(
            topic = MqttTopics.globalPathGet(resolvedDeviceId),
            data = GlobalPathRequestData(maxPoints),
            timeoutMs = timeoutMs,
        )
    }

    /** 要求嵌入式端保存当前地图，并等待保存结果。 */
    @JvmOverloads
    suspend fun saveMap(
        deviceId: String,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        sameNamePolicy: String = "replace",
        timeoutMs: Long = MAP_SAVE_TIMEOUT_MS,
        sessionId: String? = null,
    ): Result<CommandReplyData> =
        requestForProjectFile(
            topic = deviceTopic(deviceId, MqttTopics::mapSave),
            timeoutMs = timeoutMs,
        ) { projectId, token ->
            MqttPayloadFactory.mapSave(
                projectId = projectId,
                token = token,
                mapId = mapId,
                mapName = mapName,
                floorId = floorId,
                floorName = floorName,
                sameNamePolicy = sameNamePolicy,
            ).copy(sessionId = sessionId)
        }

    /** 上传设备本地指定地图文件；project_index 由 APP 在成功后单独合并发布。 */
    @JvmOverloads
    suspend fun uploadMap(
        deviceId: String,
        mapId: String,
        sameNamePolicy: String = "replace",
        timeoutMs: Long = MAP_SAVE_TIMEOUT_MS,
    ): Result<CommandReplyData> =
        requestForProjectFile(
            topic = deviceTopic(deviceId, MqttTopics::mapUpload),
            timeoutMs = timeoutMs,
        ) { projectId, token ->
            MapUploadData(
                token = token,
                projectId = projectId,
                mapId = mapId.trim().also { require(it.isNotEmpty()) { "地图 ID 不能为空" } },
                sameNamePolicy = sameNamePolicy,
            )
        }

    /**
     * 从文件服务器下载指定地图，并可选同步 `project_index.json`；等待设备返回最终结果。
     * 空地图列表仅在同步项目索引时合法。
     */
    suspend fun downloadSelectedMaps(
        deviceId: String,
        mapIds: Collection<String>,
        includeProjectIndex: Boolean,
        timeoutMs: Long = MAP_DOWNLOAD_TIMEOUT_MS,
    ): Result<CommandReplyData> = validateSelectedMapDownload(mapIds, includeProjectIndex).fold(
        onSuccess = { normalizedMapIds ->
            requestForProjectFile(
                topic = deviceTopic(deviceId, MqttTopics::mapDownloadSelected),
                timeoutMs = timeoutMs,
            ) { projectId, token ->
                MapDownloadSelectedData(
                    token = token,
                    projectId = projectId,
                    mapIds = normalizedMapIds,
                    includeProjectIndex = includeProjectIndex,
                )
            }
        },
        onFailure = { Result.failure(it) },
    )

    /** 删除指定地图及其关联点位，并等待操作结果。 */
    suspend fun deleteMap(deviceId: String, mapId: String): Result<CommandReplyData> =
        requestForProjectFile(deviceTopic(deviceId, MqttTopics::mapDelete)) { projectId, token ->
            MapDeleteData(projectId = projectId, mapId = mapId, token = token)
        }

    /** 将指定地图导入雷达，并等待操作结果。 */
    suspend fun importMapToRadar(deviceId: String, mapId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::mapImportToRadar)) { MapIdData(mapId, it) }

    suspend fun prepareLocalizationMap(deviceId: String, mapId: String, sessionId: String): Result<String> =
        request(
            deviceTopic(deviceId, MqttTopics::mapImportToRadar),
            MapSessionData(sessionId, requireProjectId(), mapId),
            MAP_SAVE_TIMEOUT_MS,
        ).mapCatching { reply ->
            check(reply.mapId == mapId) { "设备加载的地图与选择不一致" }
            checkNotNull(reply.sessionId?.takeIf(String::isNotBlank)) { "设备未回报地图会话" }
        }

    suspend fun startMapping(deviceId: String, mapId: String, floorId: String, sessionId: String): Result<Unit> =
        request(
            deviceTopic(deviceId, MqttTopics::radarModeMapping),
            MapSessionData(sessionId, requireProjectId(), mapId, floorId),
            MAPPING_START_TIMEOUT_MS,
        ).map { Unit }

    suspend fun cancelMapping(deviceId: String, sessionId: String): Result<Unit> =
        request(
            deviceTopic(deviceId, MqttTopics::radarModeIdle),
            MapSessionData(sessionId, requireProjectId()),
            MAPPING_CANCEL_TIMEOUT_MS,
        ).map { Unit }

    suspend fun armRelocalization(
        deviceId: String, mapId: String, sessionId: String, armed: Boolean,
    ): Result<Unit> =
        request(
            deviceTopic(deviceId, MqttTopics::radarModeLocalization),
            MapSessionData(sessionId, requireProjectId(), mapId, armed = armed),
        ).map { Unit }

    /** 清除调度程序 LIVE_MAP 缓存，并等待操作结果。 */
    suspend fun clearLiveMap(deviceId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::mapClearLive), ::ProjectIdData)

    /** 清除雷达地图缓存，并等待操作结果。 */
    suspend fun clearRadarMap(deviceId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::mapClearRadar), ::ProjectIdData)

    /** 清除雷达当前地图；只确认 MQTT 发布完成，不等待业务回复。 */
    suspend fun sendRadarMapClear(deviceId: String): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::radarMapClear, EmptyData())

    /** 同步雷达当前地图；只确认 MQTT 发布完成，不等待业务回复。 */
    suspend fun sendRadarMapSync(deviceId: String): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::radarMapSync, EmptyData())

    /** 让雷达进入定位模式；只确认 MQTT 发布完成，不等待业务回复。 */
    suspend fun sendRadarLocalizationMode(deviceId: String): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::radarModeLocalization, EmptyData())

    /** 让雷达进入建图模式；只确认 MQTT 发布完成，不等待业务回复。 */
    suspend fun sendRadarMappingMode(deviceId: String): Result<Unit> =
        publishToDevice(deviceId, MqttTopics::radarModeMapping, EmptyData())

    /**
     * 使用人工初始位姿请求雷达重新定位，并等待设备受理回复。
     *
     * 调用流程：
     * 1. 通过 [deviceTopic] 校验设备 ID 合法性，并保证设备 ID 属于当前项目已注册设备集合。
     * 2. 通过通用请求模板 [request] 同步发送 JSON 请求体 [RadarRelocalizationData] 到
     *    `deviceCtrl/{productCode}/{deviceId}/radar/relocalization` Topic，并以 QoS 1 等待
     *    同 Topic 的 `/reply` 业务回复。
     * 3. 若设备在 [REQUEST_TIMEOUT_MS] 内未返回成功结果，则视为设备未受理，调用方应让用户重新
     *    选择点位或检查设备端 SLAM 状态。
     *
     * 设备的实际重新定位过程可能耗时较长，因此本方法只确认「设备已接受请求」，并不代表雷达已经
     * 完成全局定位。后续定位状态由 [DeviceStatusData.radarLocalizationReady] 与
     * [DeviceStatusData.radarLocalizationMessage] 持续上报。
     *
     * @param deviceId 目标设备编码，必须属于当前项目叉砖车列表。
     * @param data 人工指定的初始位姿请求体，包含地图坐标 (x, y) 和航向角。
     * @return 成功时返回设备业务回复 [CommandReplyData]；连接、参数校验或超时失败时返回
     *   [Result.failure]。
     */
    suspend fun requestRadarRelocalization(
        deviceId: String,
        data: RadarRelocalizationData,
    ): Result<CommandReplyData> = request(
        deviceTopic(deviceId, MqttTopics::radarRelocalization),
        data,
    )

    /** 请求地图预览；成功回复中的 [CommandReplyData.imageBase64] 为图片内容。 */
    suspend fun requestMapPreview(deviceId: String, data: PreviewRequestData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::mapPreview)) { data.copy(projectId = it) }

    /** 请求路径预览图，并等待包含 Base64 图片的回复。 */
    suspend fun requestPathPreview(deviceId: String, data: TaskPreviewRequestData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pathPreview)) { data.copy(projectId = it) }

    /** 请求任务结果图，并等待包含完成状态和 Base64 图片的回复。 */
    suspend fun requestTaskResult(deviceId: String, data: TaskPreviewRequestData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::taskResult)) { data.copy(projectId = it) }

    /** 查询指定设备当前项目下的本地地图元数据列表。 */
    suspend fun requestLocalMapList(
        deviceId: String,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): Result<LocalMapListReplyData> = runCatching {
        requireKnownDevice(deviceId)
        val projectId = requireProjectId()
        val topic = MqttTopics.mapList(productCode, deviceId)
        requestCustom<ProjectIdData, LocalMapListReplyData>(
            topic = topic,
            data = ProjectIdData(projectId),
            timeoutMs = timeoutMs,
        ).also { reply ->
            check(reply.isSuccess) { reply.message.ifBlank { "设备地图目录加载失败" } }
            check(reply.projectId == projectId) { "设备地图目录响应的 projectId 不匹配" }
        }
    }

    /** 查询地图面积和工区统计的预留入口，等待嵌入式端补充对应 MQTT Topic。 */
    suspend fun requestMapMetrics(mapId: String): Result<CommandReplyData> {
        require(mapId.isNotBlank()) { "mapId 不能为空" }
        return unsupported("地图指标 MQTT Topic 尚未定义")
    }

    /**
     * 请求实时建图栅格快照的预留入口。
     *
     * 该能力不同于已保存地图的预览，不能错误复用 `/map/preview`。
     */
    suspend fun requestLiveMapSnapshot(): Result<CommandReplyData> =
        unsupported("实时建图栅格 MQTT Topic 尚未定义")

    /** 触发软件急停；该远程指令不能替代硬接线急停和 PLC 安全回路。 */
    suspend fun emergencyStop(deviceId: String): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisEmergencyStop), EmergencyStopData(active = true))

    /** 向当前项目全部合法设备并行发送软件急停，并保留每台失败设备的原始原因。 */
    suspend fun emergencyStopAllDevices(): Result<Unit> = runCatching {
        executeDeviceBatchOrThrow(
            deviceIds = knownDeviceIds.toSet(),
            emptyMessage = "当前没有可急停设备",
        ) { deviceId ->
            emergencyStop(deviceId).getOrThrow()
        }
    }

    /** 解除软件急停锁存；设备仍保持停止，不会自动恢复之前的任务。 */
    suspend fun releaseEmergencyStop(deviceId: String): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisEmergencyStop), EmergencyStopData(active = false))

    /** 设置导航最大速度；嵌入式端会继续校验其配置上限。 */
    suspend fun setNavigationMaxSpeed(deviceId: String, maxSpeed: Double): Result<CommandReplyData> =
        request(
            deviceTopic(deviceId, MqttTopics::navigationMaxSpeed),
            NavigationMaxSpeedData(maxSpeed.also { require(it.isFinite() && it > 0.0) }),
        )

    /** 临时开启或关闭设备视频推流，并等待设备返回实际开关、在线状态和播放地址。 */
    suspend fun setVideoStreamEnabled(
        deviceId: String,
        enabled: Boolean,
    ): Result<CommandReplyData> = request(
        MqttTopics.videoStream(deviceId),
        VideoStreamControlData(enabled),
    )

    /** 查询数字建造平台文件树；完整平台响应位于 `platformResponse`。 */
    suspend fun queryFileTree(deviceId: String, projectId: String?): Result<CommandReplyData> =
        requestForFile(deviceTopic(deviceId, MqttTopics::fileTree)) { FileTreeData(projectId, it) }

    /** 查询新版项目文件夹树；结果完整保存在 `platformResponse`。 */
    suspend fun queryFileFolderTree(deviceId: String): Result<CommandReplyData> =
        requestForProjectFile(deviceTopic(deviceId, MqttTopics::fileFolderTree), ::ProjectFileData)

    /** 在当前项目中创建根文件夹或子文件夹。 */
    suspend fun createFileFolder(
        deviceId: String,
        name: String,
        code: String,
        parentId: String? = null,
        orderNum: Int = 0,
    ): Result<CommandReplyData> = requestForProjectFile(deviceTopic(deviceId, MqttTopics::fileFolderCreate)) { projectId, token ->
        FileFolderCreateData(projectId, parentId, name, code, orderNum, token)
    }

    /** 分页查询当前项目指定文件夹中的文件。 */
    suspend fun listFolderFiles(
        deviceId: String,
        regionId: String,
        pageIndex: Int = 1,
        pageSize: Int = 20,
        fileFullName: String? = null,
    ): Result<CommandReplyData> = requestForProjectFile(deviceTopic(deviceId, MqttTopics::fileFolderList)) { projectId, token ->
        FileFolderListData(projectId, regionId, pageIndex, pageSize, fileFullName, token)
    }

    /** 通过平台文件编码读取文件内容或缩略图，适用于体积较小的文件。 */
    suspend fun getFileContent(deviceId: String, code: String, isThumbnail: Boolean = false): Result<CommandReplyData> =
        requestForFile(deviceTopic(deviceId, MqttTopics::fileContent)) { FileContentData(code, isThumbnail, it) }

    /** 获取平台文件下载地址，大文件应优先使用该接口而不是 MQTT Base64。 */
    suspend fun getFileDownloadUrl(deviceId: String, fileId: String): Result<CommandReplyData> =
        requestForFile(deviceTopic(deviceId, MqttTopics::fileDownloadUrl)) { FileDeleteData(fileId, it) }

    /** 上传嵌入式允许目录中的本地文件；成功时回复包含 `fileId`。 */
    suspend fun uploadFile(
        deviceId: String,
        filePath: String,
        regionId: String,
        sameNamePolicy: String = "replace",
    ): Result<CommandReplyData> = requestForProjectFile(deviceTopic(deviceId, MqttTopics::fileUpload)) { projectId, token ->
        FileUploadData(
            filePath = filePath,
            regionId = regionId,
            projectId = projectId,
            sameNamePolicy = MqttPayloadFactory.sameNamePolicy(sameNamePolicy),
            token = token,
        )
    }

    /** 软删除数字建造平台文件。 */
    suspend fun deleteFile(deviceId: String, fileId: String): Result<CommandReplyData> =
        requestForFile(deviceTopic(deviceId, MqttTopics::fileDelete)) { FileDeleteData(fileId, it) }

    /** 要求嵌入式端刷新文件管理 HTTP 接口 JWT。 */
    suspend fun refreshFileToken(deviceId: String): Result<CommandReplyData> =
        requestForFile(deviceTopic(deviceId, MqttTopics::fileTokenRefresh), ::FileTokenData)

    /** 写入 PLC 声光报警命令，通常 `0` 表示关闭。 */
    suspend fun setAlarm(deviceId: String, command: Int): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisAlarm), ChassisCommandData(command))

    /** 向 PLC 发送一次故障复位脉冲；离线期间由嵌入式端保留待发送状态。 */
    suspend fun resetChassisFault(deviceId: String): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisFaultReset), EmptyData())

    /** 控制油缸：`1` 伸出、`2` 缩回。 */
    suspend fun setCylinder(deviceId: String, command: Int): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisCylinder), ChassisCommandData(command))

    /** 设置制动推杆目标位置；比例缩放和寄存器范围由嵌入式端校验。 */
    suspend fun setBrakePosition(deviceId: String, position: Double): Result<CommandReplyData> =
        request(deviceTopic(deviceId, MqttTopics::chassisBrake), ChassisBrakeData(position))

    /** 新增或更新任务点位；相同 `pointId` 表示更新。 */
    suspend fun upsertPoint(deviceId: String, data: TaskPointData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pointUpsert)) {
            MqttPayloadFactory.point(data.copy(projectId = it))
        }

    /** 查询点位列表；两个筛选条件都为空时返回全部点位。 */
    suspend fun listPoints(deviceId: String, mapId: String? = null, type: String? = null): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pointList)) { PointListData(it, mapId, type) }

    /** 查询当前项目全部点位，不按地图、类型或启用状态过滤。 */
    suspend fun listAllPoints(deviceId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pointListAll), ::ProjectIdData)

    /** 按 `pointId` 查询单个点位。 */
    suspend fun getPoint(deviceId: String, pointId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pointGet)) { PointIdData(pointId, it) }

    /** 按 `pointId` 删除点位。 */
    suspend fun deletePoint(deviceId: String, pointId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::pointDelete)) { PointIdData(pointId, it) }

    /** 设置并完整覆盖当前项目指定地图的路网。 */
    suspend fun setRoadNetwork(deviceId: String, data: RoadNetworkData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::roadNetworkSet)) {
            MqttPayloadFactory.roadNetwork(data.copy(projectId = it))
        }

    /** 查询当前项目指定地图的路网。 */
    suspend fun getRoadNetwork(deviceId: String, mapId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::roadNetworkGet)) { RoadNetworkIdData(it, mapId) }

    /** 删除当前项目指定地图的路网。 */
    suspend fun deleteRoadNetwork(deviceId: String, mapId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::roadNetworkDelete)) { RoadNetworkIdData(it, mapId) }

    /** 设置任务 ID 通知嵌入式端（60 秒超时）。 */
    suspend fun setTaskId(
        deviceId: String,
        taskId: String,
        timeoutMs: Long = TASK_SET_ID_TIMEOUT_MS,
    ): Result<CommandReplyData> =
        requestForProjectFile(deviceTopic(deviceId, MqttTopics::taskSetId), timeoutMs) { projectId, token ->
            TaskSetIdData(projectId = projectId, taskId = taskId, token = token)
        }

    /** 新增或完整更新六类地图区域之一。 */
    suspend fun upsertRegion(deviceId: String, data: RegionData): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::regionUpsert)) {
            MqttPayloadFactory.region(data.copy(projectId = it))
        }

    /** 查询当前项目下的单个地图区域。 */
    suspend fun getRegion(deviceId: String, regionId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::regionGet)) { RegionIdData(it, regionId) }

    /** 按可选地图和类型查询当前项目区域列表。 */
    suspend fun listRegions(deviceId: String, mapId: String? = null, type: String? = null): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::regionList)) { RegionListData(it, mapId, type) }

    /** 删除当前项目下的单个地图区域。 */
    suspend fun deleteRegion(deviceId: String, regionId: String): Result<CommandReplyData> =
        requestForProject(deviceTopic(deviceId, MqttTopics::regionDelete)) { RegionIdData(it, regionId) }

    /** 启动完整项目上传后台任务；等待嵌入式 `project/upload/reply` 消息回复（超时时间由 [timeoutMs] 确定）。 */
    suspend fun uploadProject(
        deviceId: String,
        sameNamePolicy: String = "replace",
        suppressAutomaticLocalSync: Boolean = false,
        timeoutMs: Long = PROJECT_UPLOAD_TIMEOUT_MS,
    ): Result<CommandReplyData> {
        if (suppressAutomaticLocalSync) suppressNextProjectUploadRefresh.set(true)
        return requestForProjectFile(
            topic = deviceTopic(deviceId, MqttTopics::projectUpload),
            timeoutMs = timeoutMs,
        ) { projectId, token ->
            ProjectUploadData(projectId, MqttPayloadFactory.sameNamePolicy(sameNamePolicy), token)
        }.also { result ->
            if (result.isFailure && suppressAutomaticLocalSync) {
                suppressNextProjectUploadRefresh.compareAndSet(true, false)
            }
        }
    }

    /** 启动完整项目下载后台任务；最终结果由 [events] 主动上报。 */
    suspend fun downloadProject(deviceId: String): Result<CommandReplyData> =
        requestForProjectFile(deviceTopic(deviceId, MqttTopics::projectDownload), ::ProjectFileData)

    /** 持续解析 MQTT 原始消息；未知 Topic 忽略，解析失败记录日志，其余事件对外分发。 */
    private fun observeIncomingMessages() {
        scope.launch {
            mqttManager.incomingMessages.collect { message ->
                val event = protocol.decode(message.topic, message.payload, productCode)
                when (event) {
                    is MqttEvent.DecodeFailure -> {
                        // MQTT_DEBUG_MODE - 只旁路报告解析失败，不改变原消息处理结果。
                        mqttManager.reportDecodeFailure(event.topic, event.reason)
                        LogUtils.w(TAG, "MQTT decode failed: ${event.reason}")
                    }
                    is MqttEvent.Unknown -> Unit
                    is MqttEvent.Status -> {
                        if (deviceStatusSubscriberCount == 0 || event.deviceId !in knownDeviceIds) {
                            return@collect
                        }
                        _deviceStatuses.update { it + (event.deviceId to event.data.reported) }
                        _deviceOnlineStates.update { it + (event.deviceId to true) }
                        deviceOfflineJobs.remove(event.deviceId)?.cancel()
                        deviceOfflineJobs[event.deviceId] = scope.launch {
                            delay(DEVICE_STATUS_TIMEOUT_MS)
                            if (
                                event.deviceId in knownDeviceIds &&
                                deviceStatusSubscriberCount > 0
                            ) {
                                _deviceOnlineStates.update { it + (event.deviceId to false) }
                            }
                        }
                        _events.tryEmit(event)
                    }
                    is MqttEvent.DeviceState -> {
                        if (event.deviceId !in knownDeviceIds) return@collect
                        _deviceStates.update { it + (event.deviceId to event.data) }
                        _deviceOnlineStates.update { it + (event.deviceId to event.online) }
                        _events.tryEmit(event)
                        if (event.online) {
                            appState.triggerDeviceOnline(event.deviceId, event.productCode)
                        }
                    }
                    is MqttEvent.CommandReply -> {
                        if (event.deviceId !in knownDeviceIds) return@collect
                        _events.tryEmit(event)
                        if (
                            event.data.isSuccess &&
                            MqttTopics.isProjectUploadReply(event.topic, productCode, event.deviceId) &&
                            !suppressNextProjectUploadRefresh.compareAndSet(true, false)
                        ) {
                            refreshProjectFilesAfterUpload()
                        }
                    }
                    is MqttEvent.GlobalPathReply -> {
                        if (event.deviceId !in knownDeviceIds) return@collect
                        _events.tryEmit(event)
                    }
                    is MqttEvent.ProjectTransferResult -> {
                        if (event.deviceId !in knownDeviceIds) return@collect
                        _events.tryEmit(event)
                    }
                }
            }
        }
    }

    /**
     * 在嵌入式确认项目文件上传完成后刷新项目树，并由 AppState 启动文件下载与 Room 导入。
     *
     * MQTT 收包协程不等待网络同步完成；已有刷新任务仍在执行时忽略重复成功回复。
     * 刷新或后续文件同步失败时，AppState 会继续保留上一份可用缓存。
     */
    private fun refreshProjectFilesAfterUpload() {
        if (projectUploadRefreshJob?.isActive == true) return
        projectUploadRefreshJob = scope.launch {
            appState.refreshProjectTree().onFailure { throwable ->
                if (throwable is kotlinx.coroutines.CancellationException) throw throwable
                LogUtils.w(
                    TAG,
                    "项目上传完成后刷新文件同步失败: ${throwable.message.orEmpty()}",
                )
            }
        }
    }

    /** 确保连接后编码并以 QoS 1 发布，不等待设备 `/reply`。 */
    private suspend inline fun <reified T> publish(
        topic: String,
        data: T,
        validateTarget: Boolean = true,
    ): Result<Unit> = runCatching {
        val registryGeneration = if (validateTarget) validateTopicDeviceIfPresent(topic) else null
        ensureConnected()
        ensureDeviceRegistryUnchanged(registryGeneration)
        mqttManager.publish(topic, protocol.encode(data), qos = 1)
    }

    /** 在发送前安全取得当前项目 ID；项目尚未加载时以 [Result.failure] 返回给页面。 */
    private suspend inline fun <reified T> publishForProject(
        topic: String,
        crossinline dataFactory: (String) -> T,
    ): Result<Unit> = runCatching { dataFactory(requireProjectId()) }.fold(
        onSuccess = { publish(topic, it) },
        onFailure = { Result.failure(it) },
    )

    /** 项目资源请求模板，集中保证所有新版资源请求都携带非空 `projectId`。 */
    private suspend inline fun <reified T> requestForProject(
        topic: String,
        crossinline dataFactory: (String) -> T,
    ): Result<CommandReplyData> = runCatching { dataFactory(requireProjectId()) }.fold(
        onSuccess = { request(topic, it) },
        onFailure = { Result.failure(it) },
    )

    /** 文件请求模板，集中保证嵌入式文件接口携带当前登录 Token。 */
    private suspend inline fun <reified T> requestForFile(
        topic: String,
        crossinline dataFactory: (String) -> T,
    ): Result<CommandReplyData> = runCatching { dataFactory(requireAuthToken()) }.fold(
        onSuccess = { request(topic, it) },
        onFailure = { Result.failure(it) },
    )

    /** 项目文件请求模板，集中保证请求同时携带非空 `projectId` 和 `token`。 */
    private suspend inline fun <reified T> requestForProjectFile(
        topic: String,
        crossinline dataFactory: (String, String) -> T,
    ): Result<CommandReplyData> = requestForProjectFile(topic, REQUEST_TIMEOUT_MS, dataFactory)

    private suspend inline fun <reified T> requestForProjectFile(
        topic: String,
        timeoutMs: Long,
        crossinline dataFactory: (String, String) -> T,
    ): Result<CommandReplyData> = runCatching { dataFactory(requireProjectId(), requireAuthToken()) }.fold(
        onSuccess = { request(topic, it, timeoutMs) },
        onFailure = { Result.failure(it) },
    )

    /**
     * 设备请求/响应模板：先订阅并启动回复收集，再发布请求，避免快速回复丢失。
     *
     * 回复 Topic 为请求 Topic 加 `/reply`。超时或 `result != success` 时返回失败 [Result]。
     */
    private suspend inline fun <reified T> request(
        topic: String,
        data: T,
        timeoutMs: Long = REQUEST_TIMEOUT_MS,
    ): Result<CommandReplyData> = runCatching {
        val registryGeneration = validateTopicDeviceIfPresent(topic)
        ensureConnected()
        ensureDeviceRegistryUnchanged(registryGeneration)
        val correlated = listOf(
            "/floor/setCurrent", "/radar/relocalization", "/task/start", "/task/continue",
            "/elevator/control", "/radar/mode/mapping", "/radar/mode/localization",
            "/radar/mode/idle", "/map/importToRadar", "/map/save", "/map/preview", "/task/preflight",
        ).any { topic.endsWith(it) }
        val requestId = java.util.UUID.randomUUID().toString()
        val encoded = protocol.encode(data)
        val wirePayload = if (correlated) {
            val obj = protocol.json.parseToJsonElement(encoded.toString(Charsets.UTF_8)) as kotlinx.serialization.json.JsonObject
            kotlinx.serialization.json.JsonObject(obj + ("requestId" to kotlinx.serialization.json.JsonPrimitive(requestId))).toString().toByteArray()
        } else encoded
        val replyTopic = MqttTopics.reply(topic)
        mqttManager.subscribe(replyTopic, qos = 1)
        val response = CompletableDeferred<CommandReplyData>()
        val registration = mqttManager.addMessageListener { receivedTopic, bytes ->
            if (receivedTopic == replyTopic && !response.isCompleted) {
                val reply = (protocol.decode(receivedTopic, bytes, productCode) as? MqttEvent.CommandReply)?.data
                if (reply != null && (!correlated || reply.requestId == requestId)) response.complete(reply)
            }
        }
        try {
            ensureDeviceRegistryUnchanged(registryGeneration)
            withTimeout(timeoutMs) {
                mqttManager.publish(topic, wirePayload, qos = 1)
                response.await()
            }.also {
                ensureDeviceRegistryUnchanged(registryGeneration)
                check(it.isSuccess) { it.message }
            }
        } finally {
            registration.close()
        }
    }

    /** 查询指定设备的本地任务执行日志历史记录。 */
    suspend fun requestTaskLogList(
        deviceId: String,
        timeoutMs: Long = 3000L,
    ): Result<TaskLogListReplyData> = runCatching {
        requireKnownDevice(deviceId)
        val projectId = requireProjectId()
        val topic = MqttTopics.taskLogList(productCode, deviceId)
        requestCustom(topic, TaskLogListRequestData(projectId), timeoutMs)
    }

    private suspend inline fun <reified REQ, reified RESP> requestCustom(
        topic: String,
        data: REQ,
        timeoutMs: Long,
    ): RESP {
        ensureConnected()
        val replyTopic = MqttTopics.reply(topic)
        mqttManager.subscribe(replyTopic, qos = 1)
        return coroutineScope {
            val response = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(timeoutMs) {
                    mqttManager.incomingMessages.mapNotNull { message ->
                        if (message.topic != replyTopic) return@mapNotNull null
                        runCatching {
                            protocol.json.decodeFromString<RESP>(message.payload.toString(java.nio.charset.StandardCharsets.UTF_8))
                        }.getOrNull()
                    }.first()
                }
            }
            mqttManager.publish(topic, protocol.encode(data), qos = 1)
            response.await()
        }
    }

    /** 为协议尚未定义的能力返回可识别失败，防止 UI 将空实现误判为发送成功。 */
    private fun <T> unsupported(message: String): Result<T> =
        Result.failure(UnsupportedOperationException(message))

    /**
     * 读取当前登录用户所属项目，作为新版 MQTT 资源请求的一级隔离键。
     *
     * 项目树尚未加载或用户未绑定项目时拒绝发送，避免设备把空项目请求写入错误目录。
     */
    private fun requireProjectId(): String = appState.projectTree.value.projectId
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: throw IllegalStateException("当前用户尚未加载有效 projectId")

    /** 文件操作必须使用当前登录 Token，避免嵌入式代调用平台接口时缺少鉴权信息。 */
    private fun requireAuthToken(): String = appState.auth.value?.token
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: throw IllegalStateException("当前登录 Token 为空")

    private fun requireKnownDevice(deviceId: String): String {
        val resolved = deviceId.trim().takeIf(String::isNotEmpty)
            ?: throw IllegalArgumentException("设备编码不能为空")
        require(resolved.isValidTopicSegment() && resolved != INVALID_DEVICE_ID) {
            "设备编码包含非法 MQTT Topic 字符"
        }
        check(resolved in knownDeviceIds) {
            "设备 $resolved 不属于当前项目叉砖车列表"
        }
        return resolved
    }

    private fun deviceTopic(
        deviceId: String,
        factory: (String, String) -> String,
    ): String {
        val safeDeviceId = deviceId.trim()
            .takeIf(String::isValidTopicSegment)
            ?: INVALID_DEVICE_ID
        return factory(productCode, safeDeviceId)
    }

    private fun validateTopicDeviceIfPresent(topic: String): Long? {
        val target = MqttTopics.parseTarget(topic) ?: return null
        requireKnownDevice(target.deviceId)
        return deviceRegistryGeneration.get()
    }

    private fun ensureDeviceRegistryUnchanged(expectedGeneration: Long?) {
        if (expectedGeneration == null) return
        check(deviceRegistryGeneration.get() == expectedGeneration) {
            "项目或设备列表已变化，本次 MQTT 操作已取消"
        }
    }

    private suspend inline fun <reified T> publishToDevice(
        deviceId: String,
        noinline topicFactory: (String, String) -> String,
        data: T,
    ): Result<Unit> = runCatching {
        deviceTopic(deviceId, topicFactory)
    }.fold(
        onSuccess = { topic -> publish(topic, data) },
        onFailure = { Result.failure(it) },
    )

    private fun observeDeviceRegistry() {
        scope.launch {
            combine(
                appState.isLoggedIn,
                appState.projectTree,
                appState.brickForkliftDevices,
            ) { loggedIn, projectTree, devices ->
                Triple(
                    loggedIn,
                    projectTree.projectId?.trim()?.takeIf(String::isNotEmpty),
                    devices.mapNotNull { it.deviceId?.trim()?.takeIf(String::isNotEmpty) }.toSet(),
                )
            }.distinctUntilChanged().collect { (loggedIn, projectId, deviceIds) ->
                val activeDeviceIds = if (loggedIn && projectId != null) deviceIds else emptySet()
                val projectChanged = knownProjectId != projectId
                val registryChanged = projectChanged || knownDeviceIds != activeDeviceIds
                if (registryChanged) deviceRegistryGeneration.incrementAndGet()
                if (projectChanged) {
                    runCatching { reconcileDeviceSubscriptions(emptySet()) }
                    clearDeviceData()
                }
                knownProjectId = if (loggedIn) projectId else null
                knownDeviceIds = activeDeviceIds
                if (loggedIn) {
                    runCatching {
                        ensureConnected()
                        reconcileDeviceSubscriptions(activeDeviceIds)
                    }.onFailure {
                        LogUtils.e(TAG, "更新 MQTT 设备订阅失败: ${it.message}")
                    }
                } else {
                    runCatching { reconcileDeviceSubscriptions(emptySet()) }
                    clearDeviceRuntimeState()
                }
            }
        }
    }

    private suspend fun reconcileDeviceSubscriptions(targetDeviceIds: Set<String>) {
        deviceStatusSubscriptionMutex.withLock {
            val removed = subscribedDeviceIds - targetDeviceIds
            val added = targetDeviceIds - subscribedDeviceIds
            removed.forEach { deviceId ->
                mqttManager.unsubscribe(MqttTopics.deviceStateSubscription(productCode, deviceId))
                mqttManager.unsubscribe(MqttTopics.commandSubscription(productCode, deviceId))
                mqttManager.unsubscribe(MqttTopics.projectTransferResultSubscription(productCode, deviceId))
                if (deviceStatusSubscriberCount > 0) {
                    mqttManager.unsubscribe(MqttTopics.status(productCode, deviceId))
                }
                deviceOfflineJobs.remove(deviceId)?.cancel()
            }
            added.forEach { deviceId ->
                mqttManager.subscribe(MqttTopics.deviceStateSubscription(productCode, deviceId), qos = 1)
                mqttManager.subscribe(MqttTopics.commandSubscription(productCode, deviceId), qos = 1)
                mqttManager.subscribe(MqttTopics.projectTransferResultSubscription(productCode, deviceId), qos = 1)
                if (deviceStatusSubscriberCount > 0) {
                    mqttManager.subscribe(MqttTopics.status(productCode, deviceId), qos = 0)
                }
            }
            subscribedDeviceIds = targetDeviceIds
            _deviceStatuses.update { statuses ->
                statuses.filterKeys { it in targetDeviceIds }
            }
            _deviceStates.update { states ->
                states.filterKeys { it in targetDeviceIds }
            }
            _deviceOnlineStates.update { onlineStates ->
                if (deviceStatusSubscriberCount > 0) {
                    targetDeviceIds.associateWith { onlineStates[it] ?: false }
                } else {
                    emptyMap()
                }
            }
        }
    }

    private fun clearDeviceRuntimeState() {
        deviceRegistryGeneration.incrementAndGet()
        knownProjectId = null
        knownDeviceIds = emptySet()
        subscribedDeviceIds = emptySet()
        deviceStatusSubscriberCount = 0
        clearDeviceData()
    }

    private fun clearDeviceData() {
        deviceOfflineJobs.values.forEach(Job::cancel)
        deviceOfflineJobs.clear()
        _deviceStatuses.value = emptyMap()
        _deviceStates.value = emptyMap()
        _deviceOnlineStates.value = emptyMap()
    }

    /**
     * 按需连接 Broker，并注册目标设备的综合状态、在线状态和命令根 Topic。
     *
     * 持久会话和 QoS 1 用于在短时断网重连后恢复下行消息。
     */
    @SuppressLint("MissingPermission")
    private suspend fun ensureConnected() {
        if (mqttManager.connectionState.value is MqttConnectionState.Connected) return
        connectionMutex.withLock {
            if (mqttManager.connectionState.value is MqttConnectionState.Connected) return
            check(BuildConfig.MQTT_ENABLED && BuildConfig.MQTT_HOST.isNotBlank()) { "MQTT 未配置" }
            val scheme = if (BuildConfig.MQTT_SSL) "ssl" else "tcp"
            val clientId = "tc_app_${DeviceIdentity.resolveSn(context)}"
            mqttManager.connect(
                MqttBrokerConfig(
                    serverUri = "$scheme://${BuildConfig.MQTT_HOST}:${BuildConfig.MQTT_PORT}",
                    clientId = clientId,
                    username = BuildConfig.MQTT_USERNAME.takeIf(String::isNotBlank),
                    password = BuildConfig.MQTT_PASSWORD.takeIf(String::isNotBlank),
                    keepAliveSeconds = 60,
                    cleanSession = false,
                    persistenceDirectory = File(context.filesDir, "mqtt/$clientId").absolutePath,
                    automaticReconnect = true,
                )
            ).getOrThrow()
        }
    }

    companion object {
        private const val TAG = "PlatformMqtt"
        /** 等待嵌入式普通命令回复的最长时间。 */
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val DEFAULT_GLOBAL_PATH_MAX_POINTS = 500
        /** 等待嵌入式保存地图回复的最长时间（600 秒）。 */
        const val MAP_SAVE_TIMEOUT_MS = 600_000L
        const val MAPPING_START_TIMEOUT_MS = 115_000L
        const val MAPPING_CANCEL_TIMEOUT_MS = 22_000L
        /** 等待嵌入式下载指定地图和项目索引的最长时间（600 秒）。 */
        const val MAP_DOWNLOAD_TIMEOUT_MS = 600_000L
        /** 等待嵌入式设置任务 ID 回复的最长时间（60 秒）。 */
        const val TASK_SET_ID_TIMEOUT_MS = 60_000L
        /** 等待嵌入式项目上传（并传完 HTTP 文件）完成回复的最长时间（60 秒）。 */
        const val PROJECT_UPLOAD_TIMEOUT_MS = 60_000L
        /** 状态实测约每 3 秒上报；连续丢失三个周期后判定设备离线。 */
        const val DEVICE_STATUS_TIMEOUT_MS = 10_000L
        private const val INVALID_DEVICE_ID = "__invalid_device_id__"
    }
}

private fun String.isValidTopicSegment(): Boolean =
    isNotEmpty() && none { it == '/' || it == '+' || it == '#' }

internal fun validateSelectedMapDownload(
    mapIds: Collection<String>,
    includeProjectIndex: Boolean,
): Result<List<String>> = runCatching {
    val normalizedMapIds = mapIds.map { it.trim() }
    require(normalizedMapIds.all(String::isNotEmpty)) { "mapIds 不能包含空值" }
    require(normalizedMapIds.isNotEmpty() || includeProjectIndex) {
        "mapIds 为空时必须下载 project_index.json"
    }
    normalizedMapIds.distinct()
}

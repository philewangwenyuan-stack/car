package com.sinelynx.bricktransporter.feature.monitor.data

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.mqtt.client.CommandReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelAction
import com.sinelynx.bricktransporter.core.mqtt.client.ElevatorPanelStatus
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapMetadataData
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRadarCommand
import kotlinx.coroutines.flow.Flow

/**
 * 监控页面与设备通信之间的边界。
 *
 * ViewModel 只依赖该接口，所有设备控制和状态均由 MQTT 提供。
 */
interface MonitorMessageGateway {
    val connectionState: Flow<Boolean>
    val deviceOnlineStates: Flow<Map<String, Boolean>>
    val deviceStatuses: Flow<Map<String, DeviceStatusData>>
    val mapImageBytes: Flow<ByteArray?>
    val mapImagePayload: Flow<MapImagePayload?>
    val robotPoses: Flow<Map<String, DevicePosePayload>>
    fun isConnected(): Boolean
    suspend fun startDeviceStatusUpdates(): Result<Unit>
    suspend fun stopDeviceStatusUpdates(): Result<Unit>

    /** 主动请求设备生成并返回当前地图快照。 */
    suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean = false): Result<Unit>

    /** 查询当前项目在设备上保存的地图。 */
    suspend fun requestSavedMaps(deviceId: String): Result<List<LocalMapMetadataData>> =
        Result.failure(UnsupportedOperationException("设备地图目录不可用"))

    /** 获取已保存地图的预览。 */
    suspend fun requestSavedPreview(deviceId: String, mapId: String): Result<MapImagePayload> =
        Result.failure(UnsupportedOperationException("地图预览不可用"))

    suspend fun prepareLocalizationMap(
        deviceId: String,
        mapId: String,
        sessionId: String,
        syncProjectIndex: Boolean = false,
    ): Result<String> =
        Result.failure(UnsupportedOperationException("设备不支持独立加载地图"))

    suspend fun armRelocalization(
        deviceId: String, mapId: String, sessionId: String, armed: Boolean = true,
    ): Result<Unit> =
        Result.failure(UnsupportedOperationException("设备不支持手动开启重定位"))

    suspend fun submitInitialPose(
        deviceId: String, pose: DevicePosePayload, sessionId: String,
    ): Result<String> = Result.failure(UnsupportedOperationException("设备不支持本次位姿提交"))

    suspend fun setCurrentFloor(
        deviceId: String,
        mapId: String,
        floorId: String,
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("当前通信通道不支持设置设备楼层"),
    )

    /** 下发与建图 Step1 一致的雷达地图或模式控制指令。 */
    suspend fun sendRadarCommand(
        deviceId: String,
        command: CreateMapRadarCommand,
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("当前通信通道不支持雷达控制"),
    )

    /**
     * 使用人工初始位姿请求雷达重新定位。
     *
     * 由监控页「地图管理」弹窗在用户点选地图并确认朝向角后调用。语义与建图 Step1 的同名能力一致：
     * 把用户选定的世界坐标 (x, y) 与航向角下发给设备，引导雷达以该先验重新完成全局定位。
     *
     * 默认实现返回失败（不支持的传输通道），由 MQTT 实现覆盖；TCP 备用实现显式返回不支持，
     * 以保证在无 MQTT 能力时 UI 能收到明确错误提示而非静默成功。
     *
     * @param deviceId 目标设备编码（地图管理弹窗当前绑定的设备）。
     * @param pose 用户选定的初始位姿，使用业务层通用的 [DevicePosePayload]。
     * @return 设备确认受理为成功；通道不支持或通信失败时为 [Result.failure]。
     */
    suspend fun requestRadarRelocalization(
        deviceId: String,
        pose: DevicePosePayload,
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("当前通信通道不支持雷达重定位"),
    )

    /** 发布指定任务的启动命令。 */
    suspend fun startTask(deviceId: String, taskId: String): Result<Unit>

    /** 发布指定任务的继续命令。 */
    suspend fun continueTask(deviceId: String, taskId: String, taskContinueToken: String): Result<Unit>

    /** 发布指定任务的暂停命令。 */
    suspend fun pauseTask(deviceId: String, taskId: String): Result<Unit>

    /** 发布指定任务的停止命令；该操作不等同于整机急停。 */
    suspend fun stopTask(deviceId: String, taskId: String): Result<Unit>

    /** 请求释放设备当前占用的电梯，并等待设备业务回复。 */
    suspend fun releaseElevator(deviceId: String): Result<CommandReplyData>

    suspend fun controlElevator(
        deviceId: String,
        action: ElevatorPanelAction,
        floor: Int?,
    ): Result<ElevatorPanelStatus> = Result.failure(
        UnsupportedOperationException("当前通信通道不支持电梯控制"),
    )

    /** 查询设备导航当前发布的全局路径。 */
    suspend fun requestGlobalPath(
        deviceId: String,
        timeoutMs: Long,
    ): Result<GlobalPathReplyData> = Result.failure(
        UnsupportedOperationException("当前通信通道不支持查询全局路径"),
    )

    /** 发布摇杆方向、径向拨动比例和最大直线速度。 */
    suspend fun sendRobotControl(
        deviceId: String,
        remoteX: Float,
        remoteY: Float,
        speedRatio: Float,
        maxSpeedMps: Float,
    ): Result<Unit>

    /** 发布设备控制模式；最终是否生效由综合状态上报确认。 */
    suspend fun setControlMode(deviceId: String, mode: DeviceControlMode): Result<Unit>

    /** 发布照明控制；command 为 0 关闭、1 近光、2 远光。 */
    suspend fun setLighting(deviceId: String, command: Int): Result<Unit>

    /** 通过新版 MQTT 控制 Topic 发送一次故障复位。 */
    suspend fun resetFault(deviceId: String): Result<Unit>

    /** 通过新版 MQTT 控制 Topic 发送油缸控制命令。 */
    suspend fun controlCylinder(deviceId: String, command: String): Result<Unit>

    /** 临时开启或关闭设备视频推流，并返回设备实际推流状态。 */
    suspend fun setVideoStreamEnabled(deviceId: String, enabled: Boolean): Result<CommandReplyData>
}

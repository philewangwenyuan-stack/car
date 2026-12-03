package com.sinelynx.bricktransporter.feature.monitor.data

import com.sinelynx.bricktransporter.core.model.state.MapImageStream
import com.sinelynx.bricktransporter.core.mqtt.client.CommandReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceStatusData
import com.sinelynx.bricktransporter.core.mqtt.client.DeviceControlMode
import com.sinelynx.bricktransporter.core.tcp.TcpManager
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import sl_link.SlLink

/**
 * 监控页面的 TCP 备用实现。
 *
 * 当前 Hilt 默认绑定为 MQTT；本实现保留给未来断网后一对一直连模式使用。
 */
class TcpMonitorMessageGateway @Inject constructor(
    private val tcpManager: TcpManager,
) : MonitorMessageGateway {
    override val connectionState = flow {
        while (currentCoroutineContext().isActive) {
            emit(tcpManager.isConnected())
            delay(CONNECTION_POLL_INTERVAL_MS)
        }
    }.distinctUntilChanged()

    /** TCP 协议没有独立上下线事件，备用实现以连接状态表达设备在线状态。 */
    override val deviceOnlineStates = flowOf<Map<String, Boolean>>(emptyMap())
    override val deviceStatuses = flowOf<Map<String, DeviceStatusData>>(emptyMap())
    override val mapImageBytes = MapImageStream.mapImageBytes
    override val mapImagePayload = MapImageStream.payload
    override val robotPoses = flowOf<Map<String, com.sinelynx.bricktransporter.core.model.state.DevicePosePayload>>(emptyMap())
    override fun isConnected(): Boolean = tcpManager.isConnected()

    override suspend fun startDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)

    override suspend fun stopDeviceStatusUpdates(): Result<Unit> = Result.success(Unit)

    override suspend fun requestMapSnapshot(deviceId: String, includeOverlay: Boolean): Result<Unit> = send {
        tcpManager.requestMapSnapshot()
    }

    /**
     * TCP 备用通道不支持雷达重定位。
     *
     * 旧 TCP 协议未定义带初始位姿的重定位指令，因此显式返回
     * `UnsupportedOperationException`；监控页会据此向用户展示「TCP 备用通道不支持雷达重定位」，
     * 而不是静默失败或误以为请求已下发。
     */
    override suspend fun requestRadarRelocalization(
        deviceId: String,
        pose: com.sinelynx.bricktransporter.core.model.state.DevicePosePayload,
    ): Result<Unit> = unsupportedMqttControl("雷达重定位")

    override suspend fun startTask(deviceId: String, taskId: String): Result<Unit> = send {
        tcpManager.sendTaskCommand(SlLink.TaskCommandType.TASK_CMD_START, taskId)
    }

    override suspend fun continueTask(deviceId: String, taskId: String, taskContinueToken: String): Result<Unit> = send {
        tcpManager.sendTaskCommand(SlLink.TaskCommandType.TASK_CMD_RESUME, taskId)
    }

    override suspend fun pauseTask(deviceId: String, taskId: String): Result<Unit> = send {
        tcpManager.sendTaskCommand(SlLink.TaskCommandType.TASK_CMD_PAUSE, taskId)
    }

    override suspend fun stopTask(deviceId: String, taskId: String): Result<Unit> = send {
        tcpManager.sendTaskCommand(SlLink.TaskCommandType.TASK_CMD_STOP, taskId)
    }

    override suspend fun releaseElevator(deviceId: String): Result<CommandReplyData> =
        unsupportedMqttControl("释放电梯")

    override suspend fun sendRobotControl(
        deviceId: String,
        remoteX: Float,
        remoteY: Float,
        speedRatio: Float,
        maxSpeedMps: Float,
    ): Result<Unit> = send {
        tcpManager.sendRobotControlCommand(remoteX, remoteY, speedRatio, maxSpeedMps)
    }

    override suspend fun setControlMode(deviceId: String, mode: DeviceControlMode): Result<Unit> =
        unsupportedMqttControl("模式切换")

    override suspend fun setLighting(deviceId: String, command: Int): Result<Unit> =
        unsupportedMqttControl("灯光控制")

    override suspend fun resetFault(deviceId: String): Result<Unit> =
        unsupportedMqttControl("故障复位")

    override suspend fun controlCylinder(deviceId: String, command: String): Result<Unit> =
        unsupportedMqttControl("油缸控制")

    override suspend fun setVideoStreamEnabled(
        deviceId: String,
        enabled: Boolean,
    ): Result<CommandReplyData> = unsupportedMqttControl("视频推流控制")

    private fun <T> unsupportedMqttControl(name: String): Result<T> =
        Result.failure(UnsupportedOperationException("TCP 备用通道不支持$name"))

    /** 发送前检查直连状态，并把 TCP 布尔返回值转换成统一 [Result]。 */
    private inline fun send(block: () -> Boolean): Result<Unit> = runCatching {
        check(isConnected()) { "设备未连接" }
        check(block()) { "消息发送失败" }
    }

    private companion object {
        /** TCP 没有连接状态流，因此备用实现按固定周期轮询连接状态。 */
        const val CONNECTION_POLL_INTERVAL_MS = 1_000L
    }
}

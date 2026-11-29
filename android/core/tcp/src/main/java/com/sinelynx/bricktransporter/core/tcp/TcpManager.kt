package com.sinelynx.bricktransporter.core.tcp

import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.state.TaskRegionRepeatConfig
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import sl_link.SlLink
import sl_link.SlLink.ControlCommand
import sl_link.SlLink.MapEditCommand
import java.time.LocalTime
import java.util.Calendar
import javax.inject.Inject

/**
 * TCP管理器
 * 提供给上层应用使用的TCP连接管理封装
 * 集成SL-Link协议解析，处理粘包、拆包等问题
 *
 * @param tcpService TCP服务
 * @param slLinkManager SL-Link协议管理器
 * @param appState 应用全局状态
 * @author Dreamj
 */
class TcpManager @Inject constructor(
    private val tcpService: TcpService,
    private val slLinkManager: SlLinkManager,
    private val appState: AppState
) {
    // 协程作用域
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    // 重连任务Job
    private var reconnectJob: Job? = null
    
    // 重连延迟时间（5秒）
    private val reconnectDelayMs = 5000L
    
    // 记录最后一次连接参数
    private var lastHost: String? = null
    private var lastPort: Int? = null
    private var skipNextReconnect = false

    init {
        // 设置回调
        tcpService.setCallback(object : TcpService.TcpCallback {
            override fun onConnected() {
                LogUtils.d("TCP连接已建立")
                // 连接成功，取消重连任务
                cancelReconnect()
            }

            override fun onDataReceived(data: ByteArray, arrivalMonotonicS: Double) {
                val hexString = data.joinToString("") { "%02x".format(it) }
//                LogUtils.d("APP收到Hex: $hexString")
                // 使用SlLinkManager解析数据，自动处理粘包拆包
                try {
                    val frames = slLinkManager.handleReceivedData(data, arrivalMonotonicS)
//                    LogUtils.d("APP解析到 ${frames.size} 个完整帧")
                } catch (e: Exception) {
                    LogUtils.e("解析数据帧失败: ${e.message}")
                }
            }

            override fun onDisconnected(reason: String) {
                LogUtils.d("TCP连接已断开: $reason")
                // 清除设备状态，更新系统状态为连接错误
                appState.clearDeviceStatus()
                // 断开后启动重连任务
                if (skipReconnectOnce()) {
                    return
                }
                scheduleReconnect()
            }

            override fun onFailure(error: Throwable) {
                LogUtils.d("TCP连接失败: ${error.message}")
                // 清除设备状态，更新系统状态为连接错误
                appState.clearDeviceStatus()
                // 失败后启动重连任务
                scheduleReconnect()
            }

            override fun onHeartbeatSent() {
//                LogUtils.d("心跳已发送")
            }
        })
    }

    /**
     * 连接到TCP服务器
     *
     * @param host 服务器地址
     * @param port 服务器端口
     */
    fun connect(host: String, port: Int) {
        // 记录连接参数
        lastHost = host
        lastPort = port
        // 取消之前的重连任务
        cancelReconnect()
        // 连接
        tcpService.connect(host, port)
    }
    
    /**
     * 异步连接TCP服务器
     * 
     * @param host 服务器地址
     * @param port 服务器端口
     * @return 连接是否成功
     */
    suspend fun connectAsync(host: String, port: Int): Boolean {
        // 记录连接参数
        lastHost = host
        lastPort = port
        // 取消之前的重连任务
        cancelReconnect()

//        setHeartbeatData(slLinkManager.buildTestFrame(0xFFu)) 心跳由嵌入式主动发送
        return tcpService.connectAsync(host, port)
    }

    suspend fun connectConfiguredEndpoint(forceReconnect: Boolean = true): Boolean {
        return connectEndpoint(appState.resolveTcpEndpoint(), forceReconnect)
    }

    suspend fun switchTcpEndpoint(host: String, port: Int): Boolean {
        return switchTcpEndpoint(AppState.TcpEndpoint(host, port))
    }

    suspend fun switchTcpEndpoint(endpoint: AppState.TcpEndpoint): Boolean {
        appState.setTcpEndpoint(endpoint)
        return connectEndpoint(appState.resolveTcpEndpoint(), forceReconnect = true)
    }

    suspend fun connectEndpoint(
        endpoint: AppState.TcpEndpoint,
        forceReconnect: Boolean = true
    ): Boolean {
        val host = endpoint.host.trim()
        val port = endpoint.port
        val isSameEndpoint = lastHost == host && lastPort == port
        if (!forceReconnect && isSameEndpoint && tcpService.isConnected()) {
            return true
        }

        cancelReconnect()
        lastHost = host
        lastPort = port

        if (tcpService.isConnected() || forceReconnect) {
            skipNextReconnect = true
            tcpService.disconnect()
        }

        return tcpService.connectAsync(host, port)
    }
    
    /**
     * 获取连接状态Flow
     */
    fun getConnectionStateFlow(): StateFlow<ConnectionState> {
        return tcpService.connectionState
    }

    /**
     * 发送数据
     *
     * @param data 要发送的数据
     * @return 发送是否成功
     */
    fun sendData(data: ByteArray): Boolean {
        return if (tcpService.isConnected()) {
            val success = tcpService.sendData(data)
            if (success) {
                val hex = data.joinToString(separator = " ") { byte -> "%02X".format(byte) }
                LogUtils.d("数据发送成功: $hex")
            } else {
                LogUtils.d("数据发送失败")
            }
            success
        } else {
            LogUtils.d("TCP未连接，无法发送数据")
            false
        }
    }

    /**
     * 发送文本消息
     *
     * @param message 文本消息
     * @return 发送是否成功
     */
    fun sendText(message: String): Boolean {
        return sendData(message.toByteArray(Charsets.UTF_8))
    }

    /**
     * 设置心跳数据
     *
     * @param data 心跳数据
     */
    fun setHeartbeatData(data: ByteArray) {
        tcpService.setHeartbeatData(data)
    }

    /**
     * 设置心跳文本
     *
     * @param message 心跳文本
     */
    fun setHeartbeatText(message: String) {
        setHeartbeatData(message.toByteArray(Charsets.UTF_8))
    }

    /**
     * 断开连接
     */
    fun disconnect() {
        tcpService.disconnect()
    }

    /**
     * 获取连接状态
     *
     * @return 连接状态描述
     */
    fun getConnectionStatus(): String {
        return tcpService.getConnectionStatus()
    }

    /**
     * 检查是否已连接
     *
     * @return 是否已连接
     */
    fun isConnected(): Boolean {
        return tcpService.isConnected()
    }

    /**
     * 手动重连
     */
    fun reconnect() {
        tcpService.reconnect()
    }

    /**
     * 设置自定义回调
     *
     * @param callback 回调接口
     */
    fun setCallback(callback: TcpService.TcpCallback) {
        tcpService.setCallback(callback)
    }

    /**
     * 释放资源
     */
    fun release() {
        // 取消重连任务
        cancelReconnect()
        // 取消协程作用域
        scope.cancel()
        // 释放TCP服务
        tcpService.release()
    }

    /**
     * 请求地图快照
     */
    fun requestMapSnapshot(mapId: String? = null, dstId: UByte = 0x10u): Boolean {
        val builder = SlLink.MapRequest.newBuilder()
        if (!mapId.isNullOrBlank()) {
            builder.mapId = mapId
        }
        val frameData = slLinkManager.requestMap(builder.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 擦除地图点云（清除障碍物）
     */
    fun sendMapEditClearRegion(editId: String, mapId: String? = null,points: List<Pair<Float, Float>>, dstId: UByte = 0x10u): Boolean {
        val time = secondsElapsedToday()
        val polygonRegion = SlLink.PolygonRegion.newBuilder()
            .setRegionId("erase_region_$time")
            .setName("erase_region_$time")
            .setRegionType(SlLink.RegionType.REGION_TYPE_ERASE)
            .setEnabled(true)
            .setClosed(true)
            .setPriority(10)

        for (point in points) {
            polygonRegion.addPoints(SlLink.PolygonPoint.newBuilder().setX(point.first).setY(point.second))
        }
        val cmd = MapEditCommand.newBuilder()
            .setEditId("edit_$time")
            .setMapId(mapId?: "")
            .setOperation(SlLink.MapEditOperation.MAP_EDIT_OP_UPSERT_ERASE_REGION)
            .setRegionName("erase_region_$time")
            .setRegion(
                polygonRegion.build()
            )
            .build()

        // 通过你的 SL-LinkA 发送接口发出去：MSG_ID_MAP_EDIT_COMMAND (0x0509)
        val data = slLinkManager.sendMapEditCommand(cmd.toByteArray(), dstId)
        return sendData(data)
    }

    /**
     * 添加工作区
     */
    fun sendMapEditAddWorkspace(
        editId: String,
        areaCode: String,
        mapId: String? = null,
        points: List<Pair<Float, Float>>,
        startPose: Pair<Float, Float>? = null,
        endPose: Pair<Float, Float>? = null,
        globalDirection: String = "X",
        dstId: UByte = 0x10u
    ): Boolean {
        val time = secondsElapsedToday()
        val normalizedAreaCode = areaCode.ifBlank { "wr_$time" }
        val normalizedGlobalDirection = if (globalDirection.uppercase() == "Y") "Y" else "X"
        val polygonRegion = SlLink.PolygonRegion.newBuilder()
            .setRegionId("work_region_$time")
            .setName("wr_$normalizedAreaCode")
            .setRegionType(SlLink.RegionType.REGION_TYPE_WORK)
            .setEnabled(true)
            .setClosed(true)
            .setPriority(10)
            .setGlobalDirection(normalizedGlobalDirection)

        for (point in points) {
            polygonRegion.addPoints(SlLink.PolygonPoint.newBuilder().setX(point.first).setY(point.second))
        }
        val cmdBuilder = MapEditCommand.newBuilder()
            .setEditId("edit_$time")
            .setOperation(SlLink.MapEditOperation.MAP_EDIT_OP_UPSERT_WORK_REGION)
            .setRegionName("wr_$normalizedAreaCode")
            .setRegion(
                polygonRegion.build()
            )
            .setMapId(mapId?: "")

        startPose?.let { (x, y) ->
            cmdBuilder.setStartPose(
                SlLink.Pose2D.newBuilder()
                    .setX(x)
                    .setY(y)
                    .setHeadingDeg(0f)
                    .build()
            )
        }
        endPose?.let { (x, y) ->
            cmdBuilder.setEndPose(
                SlLink.Pose2D.newBuilder()
                    .setX(x)
                    .setY(y)
                    .setHeadingDeg(0f)
                    .build()
            )
        }
        val cmd = cmdBuilder.build()


    // 通过你的 SL-LinkA 发送接口发出去：MSG_ID_MAP_EDIT_COMMAND (0x0509)
        val data = slLinkManager.sendMapEditCommand(cmd.toByteArray(), dstId)
        return sendData(data)
    }

    /**
     * 删除工作区
     */
    private fun secondsElapsedToday(): Long {
//        val calendar = Calendar.getInstance()
//        return calendar.get(Calendar.HOUR_OF_DAY) * 3600L +
//            calendar.get(Calendar.MINUTE) * 60L +
//            calendar.get(Calendar.SECOND)
        val now = LocalTime.now()
        return now.toSecondOfDay().toLong()
    }

    fun sendMapEditDeleteWorkspace(mapId: String?, regionId: String, dstId: UByte = 0x10u): Boolean {
        val time = secondsElapsedToday()
        val del = MapEditCommand.newBuilder()
            .setEditId("edit_$time")
            .setMapId(mapId?: "") //为空则表示操作当前地图
            .setOperation(SlLink.MapEditOperation.MAP_EDIT_OP_DELETE_REGION)
            .setTargetRegionId(regionId)
            .setTargetRegionType(SlLink.RegionType.REGION_TYPE_WORK)
            .build()

        val data = slLinkManager.sendMapEditCommand(del.toByteArray(), dstId)
        return sendData(data)
    }

    /**
     * 添加禁区
     */
    fun sendMapEditAddObstacle(editId: String, points: List<Pair<Float, Float>>, dstId: UByte = 0x10u): Boolean {
        val time = secondsElapsedToday()
        val polygonRegion = SlLink.PolygonRegion.newBuilder()
            .setRegionId("obstacle_region_$time")
            .setName("obstacle_region_$time")
            .setRegionType(SlLink.RegionType.REGION_TYPE_OBSTACLE)
            .setEnabled(true)
            .setClosed(true)
            .setPriority(10)

        for (point in points) {
            polygonRegion.addPoints(SlLink.PolygonPoint.newBuilder().setX(point.first).setY(point.second))
        }
        val cmd = MapEditCommand.newBuilder()
            .setEditId("edit_$time")
            .setOperation(SlLink.MapEditOperation.MAP_EDIT_OP_UPSERT_OBSTACLE_REGION)
            .setRegionName("obstacle_region_$time")
            .setRegion(
                polygonRegion.build()
            )
            .build()


        // 通过你的 SL-LinkA 发送接口发出去：MSG_ID_MAP_EDIT_COMMAND (0x0509)
        val data = slLinkManager.sendMapEditCommand(cmd.toByteArray(), dstId)
        return sendData(data)
    }

    /**
     * 删除禁区
     */
    fun sendMapEditDeleteObstacle(editId: String, points: List<Pair<Float, Float>>, dstId: UByte = 0x10u): Boolean {
        val frameData = sendMapEditCommand(editId, SlLink.RegionType.REGION_TYPE_OBSTACLE,
            SlLink.MapEditOperation.MAP_EDIT_OP_DELETE_REGION, points)
        return frameData
    }



    /**
     * 发送地图编辑数据
     */
    fun sendMapEditCommand(editId: String, targetType: SlLink.RegionType, option: SlLink.MapEditOperation, points: List<Pair<Float, Float>>, dstId: UByte = 0x10u): Boolean {
        val mapEditCommand = SlLink.MapEditCommand.newBuilder()
        mapEditCommand.setEditId(editId)
        mapEditCommand.setRegionName(if (targetType == SlLink.RegionType.REGION_TYPE_WORK) "workspace" else "obstacle")
        mapEditCommand.setTargetRegionType(targetType)
        mapEditCommand.setOperation(option)
        val list = mutableListOf<SlLink.PolygonPoint>()
        for ((index,point) in list.withIndex()) {
            list.add(SlLink.PolygonPoint.newBuilder().setX(point.x).setY(point.y).build())
            mapEditCommand.setRegion(SlLink.PolygonRegion.newBuilder().setPoints(index, list[index]).build())
        }

        val data = slLinkManager.sendMapEditCommand(mapEditCommand.build().toByteArray(), dstId)
        return sendData(data)
    }

    /**
     * 开始任务，请求工作区列表和预计耗时
     */
    fun requestMapMetrics(mapId: String, dstId: UByte = 0x10u): Boolean {
        val build = SlLink.MapMetricsRequest.newBuilder()
        build.setMapId(mapId)
        val frameData = slLinkManager.requestMapMetrics(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 请求上次任务执行结果，可按 mapId/taskId 过滤。
     */
    fun requestTaskResult(
        mapId: String? = null,
        taskId: String? = null,
        dstId: UByte = 0x10u
    ): Boolean {
        val build = SlLink.TaskResultRequest.newBuilder()
        mapId?.takeIf { it.isNotBlank() }?.let { build.setMapId(it) }
        taskId?.takeIf { it.isNotBlank() }?.let { build.setTaskId(it) }
        val frameData = slLinkManager.requestTaskResult(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 清除地图缓存和雷达图缓存
     */
    fun requestLiveMapCacheClear(dstId: UByte = 0x10u): Boolean {
        val liveMapPayload = SlLink.LiveMapCacheClearRequest.newBuilder().build().toByteArray()
        val liveMapFrameData = slLinkManager.requestLiveMapCacheClear(liveMapPayload, dstId)
        val liveMapSent = sendData(liveMapFrameData)
        val radarMapSent = requestRadarMapCacheClear(dstId)
        return liveMapSent
    }

    fun requestRadarMapCacheClear(dstId: UByte = 0x10u): Boolean {
        val payload = SlLink.RadarMapCacheClearRequest.newBuilder().build().toByteArray()
        val frameData = slLinkManager.requestRadarMapCacheClear(payload, dstId)
        return sendData(frameData)
    }

    /**
     * 按 map_id 将本地保存地图导入雷达（先清雷达地图缓存，导入后进入建图模式）
     */
    fun requestMapImportToRadar(mapId: String, dstId: UByte = 0x10u): Boolean {
        val payload = SlLink.MapImportToRadarRequest.newBuilder()
            .setMapId(mapId)
            .build()
            .toByteArray()
        val frameData = slLinkManager.requestMapImportToRadar(payload, dstId)
        return sendData(frameData)
    }

    fun requestMapPreview(mapId: String? = null, dstId: UByte = 0x10u): Boolean {
        val payload = mapId?.let {
            SlLink.MapPreviewRequest.newBuilder()
                .setMapId(it)
                .setIncludeOverlay(true)
                .build()
                .toByteArray()
        } ?: byteArrayOf()

        val frameData = slLinkManager.requestMapPreview(payload, dstId)

        return sendData(frameData)
    }

    /**
     * 请求立即执行路径规划
     */
    fun requestPathPlan(mapId: String? = null, dstId: UByte = 0x10u): Boolean {
        val build = SlLink.PathPlanRequest.newBuilder()
        if (!mapId.isNullOrEmpty()) {
            build.setMapId(mapId)
        }
        val frameData = slLinkManager.requestPathPlan(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 任务显示规划路径（首页任务专用）
     */
    fun requestTaskPathPlan(taskId: String, dstId: UByte = 0x10u): Boolean {
        val build = SlLink.PathPlanRequest.newBuilder()
        build.setTaskId(taskId)
        val frameData = slLinkManager.requestPathPlan(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 请求保存地图
     */
    fun requestSaveMap(mapId: String, mapName: String, dstId: UByte = 0x10u): Boolean {
        val builder = SlLink.MapSaveRequest.newBuilder()
        builder.setMapId(mapId).setMapName(mapName)
        val frameData = slLinkManager.requestMapSave(builder.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 删除已保存的地图,根据mapId
     */
    fun requestDeleteMap(mapId: String,dstId: UByte = 0x10u): Boolean {
        val builder = SlLink.MapDeleteRequest.newBuilder()
        builder.setMapId(mapId)
        val frameData = slLinkManager.requestMapDelete(builder.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 请求任务地图列表
     */
    fun requestMapCatalog(dstId: UByte = 0x10u): Boolean {
        val frameData = slLinkManager.requestMapCatalog(byteArrayOf(), dstId)
        return sendData(frameData)
    }

    /**
     * 发送任务配置
     */
    fun requestTaskConfig(
        taskId: String? = "",
        mapId: String,
        regionRepeats: List<TaskRegionRepeatConfig> = emptyList(),
        dstId: UByte = 0x10u
    ): Boolean {
        val build = SlLink.TaskConfig.newBuilder()
        build.setTaskId(taskId.orEmpty())
        build.setMapId(mapId)
        regionRepeats
            .filter { it.regionId.isNotBlank() }
            .forEach { region ->
                build.addSelectedWorkRegionIds(region.regionId)
                build.addRegionRepeats(
                    SlLink.RegionRepeatItem.newBuilder()
                        .setRegionId(region.regionId)
                        .setRepeat(region.repeat.coerceAtLeast(1))
                        .build()
                )
            }
        val frameData = slLinkManager.requestTaskConfig(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 发送任务控制指令（序列化 [sl_link.SlLink.TaskCommand]）
     */
    fun sendTaskCommand(taskType: SlLink.TaskCommandType, taskId: String? = "", dstId: UByte = 0x10u): Boolean {
        val build = SlLink.TaskCommand.newBuilder()
        build.setCommand(taskType)
        build.setTaskId(taskId)
        val frameData = slLinkManager.requestTaskCommand(build.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 发送机器人控制命令
     * @param remoteX x方向坐标
     * @param remoteY y方向坐标
     * @param speed 速度
     * @param steeringSpeed 转向速度（正常速度百分比）
     */
    fun sendRobotControlCommand(remoteX: Float, remoteY: Float, speed: Float, steeringSpeed: Float): Boolean {
        val build = SlLink.ControlCommand.newBuilder()
        val manualBuild = build.manualDriveBuilder
        manualBuild.remoteX = remoteX
        manualBuild.remoteY = remoteY
        manualBuild.speedRatio = speed
        val data = slLinkManager.sendControlCommand(build.build().toByteArray())
        return sendData(data)
    }

    /**
     * 发送紧急停止命令
     */
    fun sendEmergencyStop(dstId: UByte = 0x10u): Boolean {
        val estopOnCmd = ControlCommand.newBuilder()
            .setEmergencyStop(
                SlLink.EmergencyStopControl.newBuilder()
                    .setEnabled(true) // true=急停
                    .build()
            )
            .build()

        val frameData = slLinkManager.sendControlCommand(estopOnCmd.toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 请求视频流
     */
    fun requestVideoStreamInfo(dstId: UByte = 0x10u): Boolean {
        val frameData = slLinkManager.requestVideoStreamInfo(byteArrayOf(), dstId)
        return sendData(frameData)
    }

    /**
     * 读取参数设置
     * @param readChassis 是否读取底盘参数
     * @param readMap 是否读取地图参数
     */
    fun requestSettingRead(readChassis: Boolean?, readMap: Boolean?, dstId: UByte = 0x10u): Boolean {
        LogUtils.d("请求参数设置")
        val builder = SlLink.SettingsReadRequest.newBuilder()
        readChassis?.let {
            builder.setReadChassis(it)
        }
        readMap?.let {
            builder.setReadMap(it)
        }
        val frameData = slLinkManager.requestSettingRead(builder.build().toByteArray(), dstId)
        return sendData(frameData)
    }

    /**
     * 写入参数设置
     */
    fun requestSettingWrite(chassisSettings: SlLink.ChassisSettings? = null, mapSettings: SlLink.MapSettings ? = null, dstId: UByte = 0x10u): Boolean {
        val request = SlLink.SettingsWriteRequest.newBuilder()
        chassisSettings?.let { request.setChassis(it) }
        mapSettings?.let { request.setMap(it) }
        val serializedData = request.build().toByteArray()
        val frameData = slLinkManager.requestSettingWrite(serializedData, dstId)
        return sendData(frameData)
    }

    /**
     * 构建WiFi配置数据
     * 用于通过蓝牙发送WiFi配置
     *
     * @param ssid WiFi名称
     * @param password WiFi密码
     * @return 构建的数据包
     * @author Dreamj
     */
    fun buildWifiConfigData(ssid: String, password: String): ByteArray {
        return slLinkManager.sendWifiConfig(ssid, password)
    }

    /**
     * 获取链路质量统计
     *
     * @author Dreamj
     */
    fun logLinkStats() {
        slLinkManager.logLinkStats()
    }
    
    /**
     * 计划重连任务
     * 在连接失败或断开后，延迟5秒重新连接
     *
     * @author Dreamj
     */
    private fun scheduleReconnect() {
        // 先取消之前的重连任务
        cancelReconnect()
        
        // 检查是否有连接参数
        val host = lastHost
        val port = lastPort
        if (host == null || port == null) {
            LogUtils.w("没有保存的连接参数，无法重连")
            return
        }
        
        LogUtils.d("创建重连任务，将在${reconnectDelayMs / 1000}秒后重连到 $host:$port")
        
        reconnectJob = scope.launch {
            try {
                LogUtils.d("重连任务开始等待${reconnectDelayMs / 1000}秒...")
                delay(reconnectDelayMs)
                LogUtils.d("开始重连到 $host:$port")
                tcpService.connect(host, port)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    LogUtils.e("TCP重连异常: ${e.message}")
                }
            }
        }
        
        LogUtils.d("重连任务已创建: ${reconnectJob != null}")
    }
    
    /**
     * 取消重连任务
     *
     * @author Dreamj
     */
    private fun cancelReconnect() {
        reconnectJob?.let {
            it.cancel()
            LogUtils.d("取消重连任务")
        }
        reconnectJob = null
    }

    private fun skipReconnectOnce(): Boolean {
        if (!skipNextReconnect) return false
        skipNextReconnect = false
        LogUtils.d("TCP endpoint switch in progress, skip reconnect once")
        return true
    }
}

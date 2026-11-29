package com.sinelynx.bricktransporter.core.tcp

import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.model.state.DeviceStatusStream
import com.sinelynx.bricktransporter.core.model.state.LiveMapCacheClearPayload
import com.sinelynx.bricktransporter.core.model.state.LiveMapCacheClearStream
import com.sinelynx.bricktransporter.core.model.state.MapImageStream
import com.sinelynx.bricktransporter.core.model.state.MapImagePayload
import com.sinelynx.bricktransporter.core.model.state.MapDeletePayload
import com.sinelynx.bricktransporter.core.model.state.MapDeleteStream
import com.sinelynx.bricktransporter.core.model.state.MapEditPayload
import com.sinelynx.bricktransporter.core.model.state.MapEditStream
import com.sinelynx.bricktransporter.core.model.state.MapMetricsPayload
import com.sinelynx.bricktransporter.core.model.state.MapMetricsStream
import com.sinelynx.bricktransporter.core.model.state.MapRegionMetricsPayload
import com.sinelynx.bricktransporter.core.model.state.MapCatalogItemPayload
import com.sinelynx.bricktransporter.core.model.state.MapCatalogPayload
import com.sinelynx.bricktransporter.core.model.state.MapCatalogStream
import com.sinelynx.bricktransporter.core.model.state.MapPreviewPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewPointPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewRegionPayload
import com.sinelynx.bricktransporter.core.model.state.MapPreviewStream
import com.sinelynx.bricktransporter.core.model.state.MapSavePayload
import com.sinelynx.bricktransporter.core.model.state.MapSaveStream
import com.sinelynx.bricktransporter.core.model.state.PathPlanPayload
import com.sinelynx.bricktransporter.core.model.state.PathPlanStream
import com.sinelynx.bricktransporter.core.model.state.TaskCommandResponsePayload
import com.sinelynx.bricktransporter.core.model.state.TaskConfigResponsePayload
import com.sinelynx.bricktransporter.core.model.state.TaskResultRegionPayload
import com.sinelynx.bricktransporter.core.model.state.TaskResultResponsePayload
import com.sinelynx.bricktransporter.core.model.state.TaskSchedulerStream
import com.sinelynx.bricktransporter.core.model.state.TaskStatusReportPayload
import com.sinelynx.bricktransporter.core.model.state.MapImportToRadarPayload
import com.sinelynx.bricktransporter.core.model.state.MapImportToRadarStream
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import sl_link.SlFrame
import sl_link.SlFrameParser
import sl_link.SlLink
import sl_link.SlLinkMonitor
import sl_link.SlMessageBuilder
import java.io.ByteArrayOutputStream
import java.util.TreeMap
import javax.inject.Inject
import org.json.JSONArray
import org.json.JSONObject

/**
 * SL-Link 协议管理??
 * 提供 SL-Link 协议的发送、接收和解析功能
 *
 * @param appState 全局应用状态管理器
 * @author Dreamj
 */
class SlLinkManager @Inject constructor(
    private val appState: AppState,
) {
    
    private val parser = SlFrameParser()
    private val monitor = SlLinkMonitor()
    private val mapChunkAssembler = mutableMapOf<Int, MapChunkAssembly>()
    
    init {
        // 设置本设备的源ID (APP)
        SlMessageBuilder.setSourceId(0x01u)
    }




    /**
     * 发送WiFi配置到ESP32
     *
     * @param ssid WiFi名称
     * @param password WiFi密码
     * @return 构建的帧数据
     * @author Dreamj
     */
    fun sendWifiConfig(ssid: String, password: String): ByteArray {
        // 待实?? 使用protobuf生成的类
        val builder = SlLink.WifiConfig.newBuilder()
        builder.setSsid(ssid)
        builder.setPassword(password)
        return SlMessageBuilder.buildWifiConfigRaw(builder.build().toByteArray(), 0x20u)
    }

    /**
     * 请求相机画面快照
     * @param serializedData 序列化数??
     * @param dstId 目标设备ID
     */
    fun requestCameraFrame(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildCameraFrameRequestRaw(serializedData, dstId)
    }

    /**
     * 请求地图快照
     * @param serializedData 序列化数??
     * @param dstId 目标设备ID
     */
    fun requestMap(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapRequestRaw(serializedData, dstId)
    }

    /**
     * 发送控制指??包含急停
     * @param serializedData 序列化数??
     * @param dstId 目标设备ID
     */
    fun sendControlCommand(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildControlCommandRaw(serializedData, dstId)
    }

    /**
     * 下发地图编辑操作
     * @param serializedData 序列化数??
     * @param dstId 目标设备ID
     */
    fun sendMapEditCommand(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapEditCommandRaw(serializedData, dstId)
    }

    /**
     * 请求地图工作区域数据
     */
    fun requestMapMetrics(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapMetricsRequestRaw(serializedData, dstId)
    }

    /**
     * 请求上次任务执行结果
     */
    fun requestTaskResult(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildTaskResultRequestRaw(serializedData, dstId)
    }

    /**
     * 请求清除 LIVE_MAP 缓存（区域缓存/原始地图缓存）
     */
    fun requestLiveMapCacheClear(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildLiveMapCacheClearRequestRaw(serializedData, dstId)
    }

    /**
     * 请求清除雷达侧地图缓存/地图数据
     */
    fun requestRadarMapCacheClear(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildRadarMapCacheClearRequestRaw(serializedData, dstId)
    }

    /**
     * 按 map_id 将本地保存地图导入雷达
     */
    fun requestMapImportToRadar(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapImportToRadarRequestRaw(serializedData, dstId)
    }

    /**
     * 请求地图缩略图、元数据和编辑层
     * @param serializedData 序列化数据
     * @param dstId 目标设备ID
     */
    fun requestMapPreview(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapPreviewRequestRaw(serializedData, dstId)
    }

    /**
     * 请求路径规划
     * @param serializedData 序列化数据
     * @param dstId 目标设备ID
     */
    fun requestPathPlan(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildPathPlanRequestRaw(serializedData, dstId)
    }

    /**
     * 请求保存地图
     */
    fun requestMapSave(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapSaveRequestRaw(serializedData, dstId)
    }

    /**
     * 请求删除地图
     */
    fun requestMapDelete(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapDeleteRequestRaw(serializedData, dstId)
    }

    /**
     * 请求地图列表
     */
    fun requestMapCatalog(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildMapCatalogRequestRaw(serializedData, dstId)
    }

    /**
     * 发送任务配置指令（APP -> LOWER）
     */
    fun requestTaskConfig(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildTaskConfigRaw(serializedData, dstId)
    }

    /**
     * 下发任务控制指令（APP -> LOWER，与 0x0503 TaskCommandResponse 对应数据
     */
    fun requestTaskCommand(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildTaskCommandRaw(serializedData, dstId)
    }

    /**
     * 参数读取 （APP -> LOWER)
     */
    fun requestSettingRead(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildSettingsReadRequestRaw(serializedData, dstId)
    }


    /**
     * 参数写入 （APP -> LOWER)
     */
    fun requestSettingWrite(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildSettingsWriteRequestRaw(serializedData, dstId)
    }

    /**
     * 请求视频流信息
     * @param serializedData 序列化数据
     * @param dstId 目标设备ID
     */
    fun requestVideoStreamInfo(serializedData: ByteArray, dstId: UByte = 0x10u): ByteArray {
        return SlMessageBuilder.buildVideoStreamInfoRequestRaw(serializedData, dstId)
    }


    /**
     * 处理从串口接收到的数据
     *
     * @param data 接收到的原始数据
      * @return 解析出的帧列表
     * @author Dreamj
     */
    fun handleReceivedData(
        data: ByteArray,
        arrivalMonotonicS: Double = -1.0
    ): List<SlFrame> {
//        val hex = data.joinToString(separator = " ") { byte -> "%02X".format(byte) }
//        LogUtils.d("handleReceivedData: $hex")
        val frames = parser.parse(data)
        for (frame in frames) {
            processFrame(frame, arrivalMonotonicS)
        }
        return frames
    }
    
    /**
     * 处理单个帧
     *
     * @param frame 解析出的帧
     * @author Dreamj
     */
    private fun processFrame(frame: SlFrame, arrivalMonotonicS: Double) {
        // 更新链路监控
        val lost = monitor.update(frame.srcId, frame.seq)
        if (lost > 0) {
            LogUtils.d("检测到 $lost 个丢失的数据包，来源设备: 0x${frame.srcId.toString(16)}")
        }
        when (frame.msgId.toInt()) {
            MSG_ID_WIFI_STATUS_REPORT -> handleWifiStatusReport(frame)
            MSG_ID_SETTINGS_READ_RESPONSE -> handleSettingsReadResponse(frame)
            MSG_ID_SETTINGS_WRITE_RESPONSE -> handleSettingsWriteResponse(frame)
            MSG_ID_DEVICE_STATUS_REPORT -> handleDeviceStatusReport(frame, arrivalMonotonicS)
            MSG_ID_CAMERA_FRAME_CHUNK -> handleCameraFrame(frame)
            MSG_ID_MAP_CHUNK -> handleMapChunk(frame)
            MSG_ID_CONTROL_COMMAND_RESPONSE -> handleControlCommandResponse(frame)
            MSG_ID_MAP_PREVIEW_RESPONSE -> handleMapPreviewResponse(frame)
            MSG_ID_MAP_EDIT_RESPONSE -> handleMapEditResponse(frame)
            MSG_ID_MAP_CATALOG_RESPONSE -> handleMapCatalogResponse(frame)
            MSG_ID_VIDEO_STREAM_INFO_RESPONSE -> handleVideoStreamInfoResponse(frame)
            MSG_ID_PATH_PLAN_RESPONSE -> handlePathPlanResponse(frame)
            MSG_ID_MAP_SAVE_RESPONSE -> handleMapSaveResponse(frame)
            MSG_ID_MAP_DELETE_RESPONSE -> handleMapDeleteResponse(frame)
            MSG_ID_TASK_CONFIG_RESPONSE -> handleTaskConfigResponse(frame)
            MSG_ID_TASK_COMMAND_RESPONSE -> handleTaskCommandResponse(frame)
            MSG_ID_TASK_STATUS_REPORT -> handleTaskStatusReport(frame)
            MSG_ID_MAP_METRICS_RESPONSE -> handleMapMetricsResponse(frame)
            MSG_ID_TASK_RESULT_RESPONSE -> handleTaskResultResponse(frame)
            MSG_ID_LIVE_MAP_CACHE_CLEAR_RESPONSE -> handleLiveMapCacheClearResponse(frame)
            MSG_ID_RADAR_MAP_CACHE_CLEAR_RESPONSE -> handleRadarMapCacheClearResponse(frame)
            MSG_ID_MAP_IMPORT_TO_RADAR_RESPONSE -> handleMapImportToRadarResponse(frame)
        }
    }

    private fun handleCameraFrame(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("相机分片payload为空")
                return
            }
            val chunk = SlLink.CameraFrameChunk.parseFrom(payload)
            LogUtils.d(
                "相机分片: " +
                    "frameId=${chunk.frameId}, " +
                    "chunk=${chunk.chunkIndex}/${chunk.totalChunks}, " +
                    "size=${chunk.data.size()}, " +
                    "width=${chunk.width}, " +
                    "height=${chunk.height}, " +
                    "codec=${chunk.codec}"
            )
        } catch (e: Exception) {
            LogUtils.e("解析相机分片失败: ${e.message}")
        }
    }

    /**
     * 处理地图分片
     *
     * 协议定义 (MSG_ID: 0x0305):
     * - mapId/utcTime/encoding/width/height/resolution/chunkIndex/totalChunks/data
     *
     * @param frame 解析出的帧
     */
    private fun handleMapChunk(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图分片payload为空")
                return
            }
            val chunk = SlLink.MapChunk.parseFrom(payload)
//            val byteArray = chunk.data.map { it.toByte() }.toByteArray()
//            MapImageStream.publish(byteArray)
            val mergedBytes = appendMapChunk(chunk)
            if (mergedBytes != null) {
                val origin = chunk.origin
                MapImageStream.publish(
                    MapImagePayload(
                        imageBytes = mergedBytes,
                        mapWidth = chunk.width,
                        mapHeight = chunk.height,
                        resolution = chunk.resolution,
                        originX = origin.x.toDouble(),
                        originY = origin.y.toDouble(),
                        headingDeg = origin.headingDeg
                    )
                )
                LogUtils.d("地图快照组包完成: mapId=${chunk.mapId}, totalBytes=${mergedBytes.size}")
            }
            LogUtils.d(
                "地图分片: " +
                    "mapId=${chunk.mapId}, " +
                    "chunk=${chunk.chunkIndex}/${chunk.totalChunks}, " +
                    "orgin=${chunk.origin}, ",
                    "encoding=${chunk.encoding}, " +
                    "width=${chunk.width}, " +
                    "height=${chunk.height}, " +
                    "resolution=${chunk.resolution}"
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图分片失败: ${e.message}")
        }
    }

    private fun appendMapChunk(chunk: SlLink.MapChunk): ByteArray? {
        val mapId = chunk.mapId
        val chunkIndex = chunk.chunkIndex
        val totalChunks = chunk.totalChunks
        if (totalChunks <= 0) return null

        val assembly = mapChunkAssembler.getOrPut(mapId) {
            MapChunkAssembly(totalChunks = totalChunks)
        }

        // 设备若更换了总分片数，重置当前组包上下文
        if (assembly.totalChunks != totalChunks) {
            mapChunkAssembler[mapId] = MapChunkAssembly(totalChunks = totalChunks).also {
                it.chunks[chunkIndex] = chunk.data.toByteArray()
            }
            return tryBuildMapImage(mapId)
        }

        assembly.chunks[chunkIndex] = chunk.data.toByteArray()
        return tryBuildMapImage(mapId)
    }

    private fun tryBuildMapImage(mapId: Int): ByteArray? {
        val assembly = mapChunkAssembler[mapId] ?: return null
        if (assembly.chunks.size < assembly.totalChunks) return null

        val output = ByteArrayOutputStream()
        for (index in 0 until assembly.totalChunks) {
            val bytes = assembly.chunks[index] ?: return null
            output.write(bytes)
        }
        mapChunkAssembler.remove(mapId)
        return output.toByteArray()
    }

    /**
     * 处理控制指令响应
     *
     * 协议定义 (MSG_ID: 0x0402):
     * - result: 控制结果 (ResultCode)
     * - message: 结果描述
     *
     * @param frame 解析出的帧
     */
    private fun handleControlCommandResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("控制指令响应payload为空")
                return
            }

            val response = SlLink.ControlCommandResponse.parseFrom(payload)
            LogUtils.d(
                "控制指令响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}"
            )
        } catch (e: Exception) {
            LogUtils.e("解析控制指令响应失败: ${e.message}")
        }
    }

    /**
     * 处理地图缩略图响应
     *
     * 协议定义 (MSG_ID: 0x0508):
     * - result/message/mapVersion/width/height/resolution/origin/frameId/imageData/overlayJson
     *
     * @param frame 解析出的帧
     */
    private fun handleMapPreviewResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图缩略图响应payload为空")
                return
            }

            val response = SlLink.MapPreviewResponse.parseFrom(payload)
            LogUtils.d(
                "地图缩略图响应 ${response.overlayJson}"
            )

            val origin = response.origin
            val isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS
            MapPreviewStream.publish(
                MapPreviewPayload(
                    imageBytes = if (isSuccess) response.imageData.toByteArray() else ByteArray(0),
                    mapWidth = response.width,
                    mapHeight = response.height,
                    resolution = response.resolution,
                    originX = origin.x.toDouble(),
                    originY = origin.y.toDouble(),
                    headingDeg = origin.headingDeg,
                    mapVersion = response.mapVersion,
                    previewScaleX = response.previewScaleX,
                    previewScaleY = response.previewScaleY,
                    workRegions = if (isSuccess) parsePreviewWorkRegions(response.overlayJson) else emptyList(),
                    isSuccess = isSuccess,
                    message = response.message
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图缩略图响应失败 ${e.message}")
        }
    }

    private fun parsePreviewWorkRegions(overlayJson: String): List<MapPreviewRegionPayload> {
        if (overlayJson.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(overlayJson)
            val regions = root.optJSONObject("regions") ?: root
            val workRegions = regions.optJSONArray("work_regions")
                ?: regions.optJSONArray("workRegions")
                ?: JSONArray()
            buildList {
                for (index in 0 until workRegions.length()) {
                    val region = workRegions.optJSONObject(index) ?: continue
                    val regionId = region.optString("region_id", region.optString("regionId", ""))
                    val regionName = region.optString("name", region.optString("regionName", ""))
                    val points = region.optJSONArray("points") ?: JSONArray()
                    add(
                        MapPreviewRegionPayload(
                            regionId = regionId,
                            regionName = regionName,
                            points = buildList {
                                for (pointIndex in 0 until points.length()) {
                                    val point = points.optJSONObject(pointIndex) ?: continue
                                    add(
                                        MapPreviewPointPayload(
                                            x = point.optDouble("x").toFloat(),
                                            y = point.optDouble("y").toFloat()
                                        )
                                    )
                                }
                            }
                        )
                    )
                }
            }
        }.getOrElse { e ->
            LogUtils.e("解析地图预览工作区失败: ${e.message}")
            emptyList()
        }
    }

    /**
     * 处理地图编辑响应
     *
     * 协议定义 (MSG_ID: 0x050A):
     * - result/message/mapVersion
     *
     * @param frame 解析出的帧
     */
    private fun handleMapEditResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图编辑响应payload为空")
                return
            }

            val response = SlLink.MapEditResponse.parseFrom(payload)
            LogUtils.d(
                "地图编辑响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "mapVersion=${response.mapVersion}"
            )
            MapEditStream.publish(
                MapEditPayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    mapVersion = response.mapVersion
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图编辑响应失败: ${e.message}")
        }
    }

    /**
     * 处理视频流信息响应
     *
     * 协议定义 (MSG_ID: 0x050D):
     * - result/message/streamUrl/codec/width/height/online/utcTime
     *
     * @param frame 解析出的帧
     */
    private fun handleVideoStreamInfoResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("视频流信息响应payload为空")
                return
            }

            val response = SlLink.VideoStreamInfoResponse.parseFrom(payload)
            LogUtils.d(
                "视频流信息响应 " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "streamUrl=${response.streamUrl}, " +
                    "codec=${response.codec}, " +
                    "width=${response.width}, " +
                    "height=${response.height}, " +
                    "online=${response.online}, " +
                    "utcTime=${response.utcTime}"
            )
            appState.updateVideoStreamUrl(response.streamUrl)
        } catch (e: Exception) {
            LogUtils.e("解析视频流信息响应失败 ${e.message}")
        }
    }

    /**
     * 处理路径规划响应
     *
     * 协议定义 (MSG_ID: 0x050F):
     * - result/message/requestId/taskId/mapVersion/pathVersion/pathPointCount/pathLengthM/planned/pathChunked/previewImage/previewFormat
     *
     * @param frame 解析出的帧
     */
    private fun handlePathPlanResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("路径规划响应payload为空")
                return
            }

            val response = SlLink.PathPlanResponse.parseFrom(payload)
            LogUtils.d(
                "路径规划响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "requestId=${response.requestId}, " +
                    "taskId=${response.taskId}, " +
                    "total_work_area_m2=${response.totalWorkAreaM2}, " +
                    "estimated_time_s=${response.estimatedTimeS}, " +
                    "mapVersion=${response.mapVersion}, " +
                    "pathVersion=${response.pathVersion}, " +
                    "pathPointCount=${response.pathPointCount}, " +
                    "pathLengthM=${response.pathLengthM}, " +
                    "planned=${response.planned}, " +
                    "pathChunked=${response.pathChunked}, " +
                    "previewImageSize=${response.previewImage.size()}, " +
                    "previewFormat=${response.previewFormat}"
            )
            val origin = if (response.hasOrigin()) response.origin else null
            PathPlanStream.publish(
                PathPlanPayload(
                    resultValue = response.resultValue,
                    message = response.message,
                    requestId = response.requestId,
                    taskId = response.taskId,
                    totalWorkAreaM2 = response.totalWorkAreaM2,
                    estimatedTimeS = response.estimatedTimeS,
                    mapVersion = response.mapVersion,
                    pathVersion = response.pathVersion,
                    pathPointCount = response.pathPointCount,
                    pathLengthM = response.pathLengthM,
                    planned = response.planned,
                    pathChunked = response.pathChunked,
                    previewImageBytes = response.previewImage.toByteArray().takeIf { it.isNotEmpty() },
                    previewFormat = response.previewFormat,
                    width = response.width,
                    height = response.height,
                    resolution = response.resolution,
                    originX = origin?.x?.toDouble(),
                    originY = origin?.y?.toDouble(),
                    headingDeg = origin?.headingDeg,
                    frameId = response.frameId,
                    previewScaleX = response.previewScaleX,
                    previewScaleY = response.previewScaleY
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析路径规划响应失败: ${e.message}")
        }
    }

    /**
     * 处理任务控制结果（LOWER -> APP）
     *
     * 协议定义 (MSG_ID: 0x0503):
     * - result/message/task_id
     */
    private fun handleMapSaveResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图保存响应payload为空")
                return
            }
            val response = SlLink.MapSaveResponse.parseFrom(payload)
            LogUtils.d(
                "地图保存响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "mapId=${response.mapId}, " +
                    "mapYamlPath=${response.mapYamlPath}, " +
                    "mapImagePath=${response.mapImagePath}, " +
                    "navigationMapReloaded=${response.navigationMapReloaded}"
            )
            MapSaveStream.publish(
                MapSavePayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    mapId = response.mapId,
                    mapYamlPath = response.mapYamlPath,
                    mapImagePath = response.mapImagePath,
                    navigationMapReloaded = response.navigationMapReloaded
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图保存响应失败: ${e.message}")
        }
    }

    /**
     * 获取地图列表
     */
    private fun handleMapCatalogResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图目录响应payload为空")
                return
            }
            val response = SlLink.MapCatalogResponse.parseFrom(payload)
            LogUtils.d(
                "地图目录响应: " + response.itemsList
            )
            MapCatalogStream.publish(
                MapCatalogPayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    totalCount = response.totalCount,
                    items = response.itemsList.map {
                        MapCatalogItemPayload(
                            mapId = it.mapId,
                            name = it.name,
                            sizeBytes = it.sizeBytes,
                            createdAt = it.createdAt,
                            totalWorkAreaM2 = it.totalWorkAreaM2,
                            estimatedTimeS = it.estimatedTimeS,
                            base64Image = it.thumbnailImageB64 ?: "",
                            saveAt = it.savedAt
                        )
                    }
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图目录响应失败: ${e.message}")
        }
    }

    private fun handleMapDeleteResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图删除响应payload为空")
                return
            }
            val response = SlLink.MapDeleteResponse.parseFrom(payload)
            LogUtils.d(
                "地图删除响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "deleted=${response.deleted}"
            )
            MapDeleteStream.publish(
                MapDeletePayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS && response.deleted,
                    message = response.message,
                    deleted = response.deleted,
                    mapId = response.mapId
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图删除响应失败: ${e.message}")
        }
    }

    private fun handleTaskConfigResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("任务配置响应payload为空")
                return
            }

            val response = SlLink.TaskConfigResponse.parseFrom(payload)
            LogUtils.d(
                "任务配置响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "taskId=${response.taskId}"
            )
            TaskSchedulerStream.publishTaskConfigResponse(
                TaskConfigResponsePayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    taskId = response.taskId
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析任务配置响应失败: ${e.message}")
        }
    }

    /**
     * 处理地图统计响应
     *
     * 协议定义 (MSG_ID: 0x051B):
     * - result/message/map_id/map_name/region_metrics
     */
    private fun handleMapMetricsResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图响应payload为空")
                return
            }

            val response = SlLink.MapMetricsResponse.parseFrom(payload)
            LogUtils.d(
                "地图统计响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "mapId=${response.mapId}, " +
                    "mapName=${response.mapName}, " +
                    "regionMetrics=${response.regionMetricsList}"
            )

            if (response.regionMetricsCount > 0) {
                response.regionMetricsList.forEachIndexed { index, region ->
                    LogUtils.d(
                        "地图统计分区[$index]: " +
                            "regionId=${region.regionId}, " +
                            "regionName=${region.regionName}, " +
                            "repeat=${region.repeat}, " +
                            "areaM2=${region.areaM2}, " +
                            "estimatedTimeH=${region.estimatedTimeH}"
                    )
                }
            }

            MapMetricsStream.publish(
                MapMetricsPayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    mapId = response.mapId,
                    mapName = response.mapName,
                    regions = response.regionMetricsList.map { region ->
                        MapRegionMetricsPayload(
                            regionId = region.regionId,
                            regionName = region.regionName,
                            repeat = region.repeat,
                            areaM2 = region.areaM2,
                            estimatedTimeH = region.estimatedTimeH
                        )
                    }
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图统计响应失败: ${e.message}")
        }
    }

    /**
     * 处理任务执行结果响应
     *
     * 协议定义 (MSG_ID: 0x051D): 主要用于展示地图预览区域，用于展示该地图上次执行的结果
     * - result/message/map_id/task_id/final_state/all_completed/stop_reason/path_version
     * - image_format/image_data/image_width/image_height/finished_at
     * - selected_work_region_ids/region_results
     */
    private fun handleTaskResultResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("任务结果响应payload为空")
                return
            }

            val response = SlLink.TaskResultResponse.parseFrom(payload)
            LogUtils.d(
                "任务结果响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "mapId=${response.mapId}, " +
                    "taskId=${response.taskId}, " +
                    "finalState=${response.finalState}, " +
                    "allCompleted=${response.allCompleted}, " +
                    "stopReason=${response.stopReason}, " +
                    "pathVersion=${response.pathVersion}, " +
                    "imageFormat=${response.imageFormat}, " +
                    "imageSize=${response.imageData.size()}, " +
                    "imageWidth=${response.imageWidth}, " +
                    "imageHeight=${response.imageHeight}, " +
                    "finishedAt=${response.finishedAt}, " +
                    "selectedWorkRegionIds=${response.selectedWorkRegionIdsList}, " +
                    "regionResults=${response.regionResultsList}"
            )

            TaskSchedulerStream.publishTaskResultResponse(
                TaskResultResponsePayload(
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message,
                    mapId = response.mapId,
                    taskId = response.taskId,
                    finalStateValue = response.finalStateValue,
                    allCompleted = response.allCompleted,
                    stopReason = response.stopReason,
                    pathVersion = response.pathVersion,
                    imageFormat = response.imageFormat,
                    imageBytes = response.imageData.takeIf { it.size() > 0 }?.toByteArray(),
                    imageWidth = response.imageWidth,
                    imageHeight = response.imageHeight,
                    finishedAt = response.finishedAt,
                    selectedWorkRegionIds = response.selectedWorkRegionIdsList,
                    regionResults = response.regionResultsList.map { region ->
                        TaskResultRegionPayload(
                            regionId = region.regionId,
                            regionName = region.regionName,
                            targetRepeat = region.targetRepeat,
                            executedRepeat = region.executedRepeat,
                            completed = region.completed,
                            unfinishedReason = region.unfinishedReason
                        )
                    }
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析任务结果响应失败: ${e.message}")
        }
    }

    /**
     * 处理 LIVE_MAP 缓存清理响应
     *
     * 协议定义 (MSG_ID: 0x051F):
     * - result/message
     */
    private fun handleLiveMapCacheClearResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("LIVE_MAP缓存清理响应payload为空")
                return
            }

            val response = SlLink.LiveMapCacheClearResponse.parseFrom(payload)
            LogUtils.d(
                "LIVE_MAP缓存清理响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}"
            )

            LiveMapCacheClearStream.publish(
                LiveMapCacheClearPayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析LIVE_MAP缓存清理响应失败: ${e.message}")
        }
    }

    /**
     * 处理雷达侧地图缓存/地图数据清理响应
     *
     * 协议定义 (MSG_ID: 0x0521):
     * - result/message
     */
    private fun handleRadarMapCacheClearResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("雷达地图缓存清理响应payload为空")
                return
            }

            val response = SlLink.RadarMapCacheClearResponse.parseFrom(payload)
            LogUtils.d(
                "雷达地图缓存清理响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}"
            )
        } catch (e: Exception) {
            LogUtils.e("解析雷达地图缓存清理响应失败: ${e.message}")
        }
    }

    /**
     * 处理地图导入雷达响应
     * 协议定义 (MSG_ID: 0x0523):
     * - result/message
     */
    private fun handleMapImportToRadarResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("地图导入雷达响应payload为空")
                return
            }

            val response = SlLink.MapImportToRadarResponse.parseFrom(payload)
            LogUtils.d(
                "地图导入雷达响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}"
            )

            MapImportToRadarStream.publish(
                MapImportToRadarPayload(
                    resultValue = response.resultValue,
                    isSuccess = response.result == SlLink.ResultCode.RESULT_SUCCESS,
                    message = response.message
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析地图导入雷达响应失败: ${e.message}")
        }
    }

    private fun handleTaskCommandResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("任务控制响应payload为空")
                return
            }
            val response = SlLink.TaskCommandResponse.parseFrom(payload)
            LogUtils.d(
                "任务控制响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "taskId=${response.taskId}"
            )
            TaskSchedulerStream.publishTaskCommandResponse(
                TaskCommandResponsePayload(
                    resultValue = response.resultValue,
                    message = response.message,
                    taskId = response.taskId
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析任务控制响应失败: ${e.message}")
        }
    }

    /**
     * 处理任务状态上报（LOWER -> APP）
     *
     * 协议定义 (MSG_ID: 0x0504):
     * - task_id/state/progress/map_version/message/position/replan_requested/path_point_count/path_version
     */
    private fun handleTaskStatusReport(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("任务状态上报payload为空")
                return
            }
            val report = SlLink.TaskStatusReport.parseFrom(payload)
            val pos = if (report.hasPosition()) report.position else null
//            LogUtils.d("任务状态上报 state=${report.state}")
            report.currentRegionId
            TaskSchedulerStream.publishTaskStatusReport(
                TaskStatusReportPayload(
                    taskId = report.taskId,
                    stateValue = report.stateValue,
                    progress = report.progress,
                    mapVersion = report.mapVersion,
                    message = report.message,
                    positionX = pos?.x,
                    positionY = pos?.y,
                    headingDeg = pos?.headingDeg,
                    replanRequested = report.replanRequested,
                    pathPointCount = report.pathPointCount,
                    pathVersion = report.pathVersion,
                    remainWorkArea = report.remainingWorkAreaM2,
                    totalWorkArea = report.totalWorkAreaM2,
                    remainTimeS = report.remainingTimeS,
                    currentRegionId = report.currentRegionId,
                    currentRegionRepeatIndex = report.currentRegionRepeatIndex,
                    currentRegionRepeatTotal = report.currentRegionRepeatTotal
                )
            )
        } catch (e: Exception) {
            LogUtils.e("解析任务状态上报失败 ${e.message}")
        }
    }

    /**
     * 处理读取参数响应
     *
     * 协议定义 (MSG_ID: 0x0204):
     * - result/chassis/map/message
     *
     * @param frame 解析出的帧
     */
    private fun handleSettingsReadResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("读取参数响应payload为空")
                return
            }
            val response = SlLink.SettingsReadResponse.parseFrom(payload)
            LogUtils.d("读取参数响应: " +
                "result=${response.result}, " +
                "message=${response.message}, " +
                "hasChassis=${response.hasChassis()}, " +
                "hasMap=${response.hasMap()}," +
                "Chassis=${response.chassis}, " +
                "Map=${response.map}")
        } catch (e: Exception) {
            LogUtils.e("解析读取参数响应失败: ${e.message}")
        }
    }

    /**
     * 处理写入参数响应
     *
     * 协议定义 (MSG_ID: 0x0206):
     * - result/message/chassis/map
     *
     * @param frame 解析出的帧
     */
    private fun handleSettingsWriteResponse(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("写入参数响应payload为空")
                return
            }
            val response = SlLink.SettingsWriteResponse.parseFrom(payload)
            LogUtils.d(
                "写入参数响应: " +
                    "result=${response.result}, " +
                    "message=${response.message}, " +
                    "hasChassis=${response.hasChassis()}, " +
                    "hasMap=${response.hasMap()}"
            )
        } catch (e: Exception) {
            LogUtils.e("解析写入参数响应失败: ${e.message}")
        }
    }

    /**
     * 处理设备状态上报
     *
     * 协议定义 (MSG_ID: 0x0301):
     * - 1Hz运行状态上报
     *
     * @param frame 解析出的帧数据
     */
    private fun handleDeviceStatusReport(frame: SlFrame, arrivalMonotonicS: Double) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("设备状态上报payload为空")
                return
            }
            val report = SlLink.DeviceStatusReport.parseFrom(payload)
//            LogUtils.d(
//                "设备状态上报 " +
//                    "location=${report.position}, "
//            )
            appState.updateRuntimeTaskState(
                leftWheelSpeedMps = report.leftWheelSpeed,
                discSpeedRpm = report.discSpeedRpm,
            )
            if (report.hasPosition()) {
                val position = report.position
                DeviceStatusStream.publishPose(
                    DevicePosePayload(
                        x = position.x,
                        y = position.y,
                        headingDeg = position.headingDeg
                    )
                )
            }
        } catch (e: Exception) {
            LogUtils.e("解析设备状态上报失?? ${e.message}")
        }
    }


    
    /**
     * 处理WiFi状态报告
     *
     * 协议定义 (MSG_ID: 0x0202):
     * - result: WiFi连接结果 (WifiResult)
     * - message: 状态消息
     *
     * @param frame 解析出的帧
     * @author Dreamj
     */
    private fun handleWifiStatusReport(frame: SlFrame) {
        try {
            val payload = frame.payload
            if (payload.isEmpty()) {
                LogUtils.w("WiFi状态报告payload为空")
                return
            }
            
            // 使用protobuf解析
            val response = SlLink.WifiStatusReport.parseFrom(payload)

            val result = response.result
            val message = response.message

            LogUtils.d("WiFi状态报告 " +
                "result=$result, " +
                "message=$message")

        } catch (e: Exception) {
            LogUtils.e("解析WiFi状态报告失败 ${e.message}")
        }
    }



    /**
     * 获取链路质量统计信息
     *
     * @author Dreamj
     */
    fun logLinkStats() {
        monitor.logStats()
    }
    
    /**
     * 获取解析器实例
     *
     * @return SlFrameParser实例
     * @author Dreamj
     */
    fun getParser(): SlFrameParser = parser
    
    /**
     * 获取链路监控器
     *
     * @return SlLinkMonitor实例
     * @author Dreamj
     */
    fun getMonitor(): SlLinkMonitor = monitor
    
    companion object {
        //下发WiFi配网 APP -> LOWER
        private const val MSG_ID_WIFI_CONFIG = 0x0201
        //返回配网结果
        private const val MSG_ID_WIFI_STATUS_REPORT = 0x0202
        //读取底盘、地图参??APP -> LOWER
        private const val MSG_ID_SETTINGS_READ_REQUEST = 0x0203
        //返回底盘/地图参数 LOWER -> APP
        private const val MSG_ID_SETTINGS_READ_RESPONSE = 0x0204
        //写入底盘/地图参数 APP -> LOWER
        private const val MSG_ID_SETTINGS_WRITE_REQUEST = 0x0205
        //返回写入结果 LOWER -> APP
        private const val MSG_ID_SETTINGS_WRITE_RESPONSE = 0x0206
        //上报运行状??LOWER -> APP
        private const val MSG_ID_DEVICE_STATUS_REPORT = 0x0301
        //请求相机画面快照 APP -> LOWER
        private const val MSG_ID_CAMERA_FRAME_REQUEST = 0x0302
        //返回相机画面分片 LOWER -> APP
        private const val MSG_ID_CAMERA_FRAME_CHUNK = 0x0303
        //请求地图快照 APP -> LOWER
        private const val MSG_ID_MAP_REQUEST = 0x0304
        //返回地图分片 LOWER -> APP
        private const val MSG_ID_MAP_CHUNK = 0x0305
        //下发控制指令 APP -> LOWER
        private const val MSG_ID_CONTROL_COMMAND = 0x0401
        //返回控制结果 LOWER -> APP
        private const val MSG_ID_CONTROL_COMMAND_RESPONSE = 0x0402

        //返回任务配置结果
        private const val MSG_ID_TASK_CONFIG_RESPONSE = 0x0501

        //请求地图缩略图、元数据和编辑层 APP -> LOWER
        private const val MSG_ID_MAP_PREVIEW_REQUEST = 0x0507
        //返回地图缩略图与编辑??LOWER -> APP
        private const val MSG_ID_MAP_PREVIEW_RESPONSE = 0x0508
        //下发地图编辑操作 APP -> LOWER
        private const val MSG_ID_MAP_EDIT_COMMAND = 0x0509
        //返回地图编辑结果 LOWER -> APP
        private const val MSG_ID_MAP_EDIT_RESPONSE = 0x050A
        //请求视频流信息APP -> LOWER
        private const val MSG_ID_VIDEO_STREAM_INFO_REQUEST = 0x050C
        //返回视频流地址和在线状??LOWER -> APP
        private const val MSG_ID_VIDEO_STREAM_INFO_RESPONSE = 0x050D
        //请求立即执行路径规划 APP -> LOWER
        private const val MSG_ID_PATH_PLAN_REQUEST = 0x050E
        //返回规划结果摘要 LOWER -> APP
        private const val MSG_ID_PATH_PLAN_RESPONSE = 0x050F
        //返回地图保存结果 LOWER -> APP
        private const val MSG_ID_MAP_SAVE_RESPONSE = 0x0519
        //返回本地地图列表 LOWER -> APP
        private const val MSG_ID_MAP_CATALOG_RESPONSE = 0x0515
        //返回地图删除结果 LOWER -> APP
        private const val MSG_ID_MAP_DELETE_RESPONSE = 0x0517
        //返回任务控制结果 LOWER -> APP
        private const val MSG_ID_TASK_COMMAND_RESPONSE = 0x0503
        //上报任务状态、进度与当前位置 LOWER -> APP
        private const val MSG_ID_TASK_STATUS_REPORT = 0x0504

        //  返回 map_id/name + 工作区域面积/耗时明细
        private const val MSG_ID_MAP_METRICS_RESPONSE = 0x051B
        // 返回任务结果图与区域执行结果明细 LOWER -> APP
        private const val MSG_ID_TASK_RESULT_RESPONSE = 0x051D
        // 请求清除 LIVE_MAP 缓存 APP -> LOWER
        private const val MSG_ID_LIVE_MAP_CACHE_CLEAR_REQUEST = 0x051E
        // 返回 LIVE_MAP 缓存清理结果 LOWER -> APP
        private const val MSG_ID_LIVE_MAP_CACHE_CLEAR_RESPONSE = 0x051F
        // 请求清除雷达侧地图缓存/地图数据 APP -> LOWER
        private const val MSG_ID_RADAR_MAP_CACHE_CLEAR_REQUEST = 0x0520
        // 返回雷达清图指令下发结果 LOWER -> APP
        private const val MSG_ID_RADAR_MAP_CACHE_CLEAR_RESPONSE = 0x0521
        // 按 map_id 将本地保存地图导入雷达 APP -> LOWER
        private const val MSG_ID_MAP_IMPORT_TO_RADAR_REQUEST = 0x0522
        // 返回地图导入雷达结果 LOWER -> APP
        private const val MSG_ID_MAP_IMPORT_TO_RADAR_RESPONSE = 0x0523

    }
}

private data class MapChunkAssembly(
    val totalChunks: Int,
    val chunks: MutableMap<Int, ByteArray> = TreeMap()
)


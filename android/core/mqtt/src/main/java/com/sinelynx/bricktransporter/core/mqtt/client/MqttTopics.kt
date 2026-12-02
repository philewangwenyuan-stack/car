package com.sinelynx.bricktransporter.core.mqtt.client

internal enum class MqttTopicKind { STATUS, DEVICE_STATE, COMMAND }

internal data class MqttTopicTarget(
    val kind: MqttTopicKind,
    val deviceId: String,
    val productCode: String = "",
)

/**
 * TileCarrier MQTT 主题的唯一构造入口。
 *
 * 所有方法中的 `productCode` 表示物联网平台产品编码（当前为 `002`），`devCode`
 * 表示嵌入式调度程序最终解析出的设备编码。调用方不应手工拼接 Topic。
 */
object MqttTopics {
    internal fun parseTarget(topic: String): MqttTopicTarget? {
        val parts = topic.split('/')
        if (parts.size < 4 || parts[0] != "rg" || parts[1] != "cloud") return null
        return when (parts[2]) {
            "deviceData" -> parts.takeIf { it.size == 5 }
                ?.let { MqttTopicTarget(MqttTopicKind.STATUS, it[4], it[3]) }
            "deviceState" -> parts.takeIf { it.size >= 6 }
                ?.let { MqttTopicTarget(MqttTopicKind.DEVICE_STATE, it[4], it[3]) }
            "deviceCtrl" -> parts.takeIf { it.size >= 5 }
                ?.let { MqttTopicTarget(MqttTopicKind.COMMAND, it[3]) }
            else -> null
        }?.takeIf { target ->
            target.deviceId.isNotBlank() &&
                target.deviceId.none { it == '+' || it == '#' } &&
                (target.productCode.isEmpty() ||
                    target.productCode.none { it == '+' || it == '#' })
        }
    }

    /** 设备主动上线事件 Topic。 */
    fun online(productCode: String, devCode: String) = deviceState(productCode, devCode, "online")
    /** 设备正常退出或 Broker 遗嘱触发的离线事件 Topic。 */
    fun offline(productCode: String, devCode: String) = deviceState(productCode, devCode, "offline")
    /** 设备周期上报综合状态的 Topic。 */
    fun status(productCode: String, devCode: String) = deviceData(productCode, devCode)

    /** 订阅目标设备全部在线/离线状态；`+` 仅匹配最后一级状态名。 */
    fun deviceStateSubscription(productCode: String, devCode: String) =
        deviceState(productCode, devCode, "+")

    /** 订阅目标设备命令根路径下的全部请求和回复；业务层只解析以 `/reply` 结尾的消息。 */
    fun commandSubscription(productCode: String, devCode: String) =
        command(productCode, devCode, "#")

    /** 下发手动摇杆控制。 */
    fun manualControl(productCode: String, devCode: String) = command(productCode, devCode, "control/manual")
    /** 切换设备手动/自动控制模式。 */
    fun controlMode(productCode: String, devCode: String) = command(productCode, devCode, "control/mode")
    /** 控制设备照明：0 关闭、1 近光、2 远光。 */
    fun controlLighting(productCode: String, devCode: String) = command(productCode, devCode, "control/lighting")
    /** 写入机器人运行参数。 */
    fun settingsWrite(productCode: String, devCode: String) = command(productCode, devCode, "settings/write")
    /** 写入 PLC 声光报警寄存器的新控制 Topic。 */
    fun controlIndicator(productCode: String, devCode: String) = command(productCode, devCode, "control/indicator")
    /** 向 PLC 发送一次故障复位流程的新控制 Topic。 */
    fun controlFaultReset(productCode: String, devCode: String) = command(productCode, devCode, "control/faultReset")
    /** 手动控制油缸伸出、缩回或停止的新控制 Topic。 */
    fun controlCylinder(productCode: String, devCode: String) = command(productCode, devCode, "control/cylinder")
    /** 下发设备当前楼层设置 Topic。 */
    fun floorSetCurrent(devCode: String) =
        "rg/cloud/deviceCtrl/${segment(devCode)}/floor/setCurrent"
    /** 请求设备释放当前占用的电梯。 */
    fun elevatorControl(devCode: String): String =
        "rg/cloud/deviceCtrl/${segment(devCode)}/elevator/control"

    fun elevatorRelease(devCode: String) =
        "rg/cloud/deviceCtrl/${segment(devCode)}/elevator/release"
    /** 临时开启或关闭设备视频推流；该开关不写入设备配置。 */
    fun videoStream(devCode: String) =
        "rg/cloud/deviceCtrl/${segment(devCode)}/video/stream"
    /** 配置任务、工作区、起终点和运行速度。 */
    fun taskConfig(productCode: String, devCode: String) = command(productCode, devCode, "task/config")
    fun taskPreflight(productCode: String, devCode: String) = command(productCode, devCode, "task/preflight")
    /** 设置任务 ID 通知嵌入式。 */
    fun taskSetId(productCode: String, devCode: String) = command(productCode, devCode, "task/setId")
    /** 开始指定任务。 */
    fun taskStart(productCode: String, devCode: String) = command(productCode, devCode, "task/start")
    /** 继续等待装货、卸货或电梯换层确认的任务。 */
    fun taskContinue(productCode: String, devCode: String) = command(productCode, devCode, "task/continue")
    /** 暂停运行中的任务。 */
    fun taskPause(productCode: String, devCode: String) = command(productCode, devCode, "task/pause")
    /** 停止指定任务，不代表整机急停。 */
    fun taskStop(productCode: String, devCode: String) = command(productCode, devCode, "task/stop")
    /** 人工确认当前装卸货或泊车业务状态。 */
    fun taskStateSet(productCode: String, devCode: String) = command(productCode, devCode, "task/state/set")
    /** 查询任务执行日志历史记录。 */
    fun taskLogList(productCode: String, devCode: String) = command(productCode, devCode, "task/log/list")
    /** 请求生成任务路径。 */
    fun pathPlan(productCode: String, devCode: String) = command(productCode, devCode, "path/plan")
    /** 查询导航当前发布的全局路径。 */
    fun globalPathGet(devCode: String) =
        "rg/cloud/deviceCtrl/${segment(devCode)}/path/global/get"
    /** 要求机器人保存当前地图。 */
    fun mapSave(productCode: String, devCode: String) = command(productCode, devCode, "map/save")
    /** 查询当前项目在设备上的本地地图元数据列表。 */
    fun mapList(productCode: String, devCode: String) = command(productCode, devCode, "map/list")
    /** 删除指定地图及其关联点位。 */
    fun mapDelete(productCode: String, devCode: String) = command(productCode, devCode, "map/delete")
    /** 删除当前项目在设备上的全部本地地图。 */
    fun mapDeleteAll(productCode: String, devCode: String) = command(productCode, devCode, "map/deleteAll")
    /** 将设备上的指定本地地图上传至文件服务器。 */
    fun mapUpload(productCode: String, devCode: String) = command(productCode, devCode, "map/upload")
    /** 从文件服务器下载指定地图，并可选同步项目索引。 */
    fun mapDownloadSelected(productCode: String, devCode: String) =
        command(productCode, devCode, "map/downloadSelected")
    /** 将指定地图导入雷达。 */
    fun mapImportToRadar(productCode: String, devCode: String) = command(productCode, devCode, "map/importToRadar")
    /** 清除调度程序的 LIVE_MAP 缓存。 */
    fun mapClearLive(productCode: String, devCode: String) = command(productCode, devCode, "map/clearLive")
    /** 同步雷达地图到 ROS。 */
    fun mapSync(productCode: String, devCode: String) = command(productCode, devCode, "map/sync")
    /** 清除雷达地图缓存。 */
    fun mapClearRadar(productCode: String, devCode: String) = command(productCode, devCode, "map/clearRadar")
    /** 清除雷达当前地图。 */
    fun radarMapClear(productCode: String, devCode: String) = command(productCode, devCode, "radar/map/clear")
    /** 同步雷达当前地图。 */
    fun radarMapSync(productCode: String, devCode: String) = command(productCode, devCode, "radar/map/sync")
    /** 让雷达进入定位模式。 */
    fun radarModeLocalization(productCode: String, devCode: String) =
        command(productCode, devCode, "radar/mode/localization")
    /** 让雷达进入建图模式。 */
    fun radarModeIdle(productCode: String, devCode: String) = command(productCode, devCode, "radar/mode/idle")

    fun radarModeMapping(productCode: String, devCode: String) = command(productCode, devCode, "radar/mode/mapping")
    /** 使用人工指定的初始位置和朝向请求雷达重新定位。 */
    fun radarRelocalization(productCode: String, devCode: String) =
        command(productCode, devCode, "radar/relocalization")
    /** 请求地图缩略预览图。 */
    fun mapPreview(productCode: String, devCode: String) = command(productCode, devCode, "map/preview")
    /** 请求规划路径预览图。 */
    fun pathPreview(productCode: String, devCode: String) = command(productCode, devCode, "path/preview")
    /** 请求指定任务的最终结果图。 */
    fun taskResult(productCode: String, devCode: String) = command(productCode, devCode, "task/result")
    /** 查询数字建造平台项目文件树。 */
    fun fileTree(productCode: String, devCode: String) = command(productCode, devCode, "file/tree")
    /** 在数字建造平台项目下创建文件夹。 */
    fun fileFolderCreate(productCode: String, devCode: String) = command(productCode, devCode, "file/folder/create")
    /** 查询包含文件节点的新版项目文件夹树。 */
    fun fileFolderTree(productCode: String, devCode: String) = command(productCode, devCode, "file/folder/tree")
    /** 分页查询指定文件夹中的文件。 */
    fun fileFolderList(productCode: String, devCode: String) = command(productCode, devCode, "file/folder/list")
    /** 通过文件编码获取文件内容或缩略图。 */
    fun fileContent(productCode: String, devCode: String) = command(productCode, devCode, "file/content")
    /** 获取平台文件的临时下载地址。 */
    fun fileDownloadUrl(productCode: String, devCode: String) = command(productCode, devCode, "file/download/url")
    /** 将嵌入式端允许目录内的本地文件上传至平台。 */
    fun fileUpload(productCode: String, devCode: String) = command(productCode, devCode, "file/upload")
    /** 软删除数字建造平台文件。 */
    fun fileDelete(productCode: String, devCode: String) = command(productCode, devCode, "file/delete")
    /** 刷新嵌入式端调用文件管理接口所用的 JWT。 */
    fun fileTokenRefresh(productCode: String, devCode: String) = command(productCode, devCode, "file/token/refresh")
    /** 写入 PLC 声光报警寄存器。 */
    fun chassisAlarm(productCode: String, devCode: String) = command(productCode, devCode, "chassis/alarm")
    /** 向 PLC 发送一次故障复位脉冲。 */
    fun chassisFaultReset(productCode: String, devCode: String) = command(productCode, devCode, "chassis/faultReset")
    /** 控制油缸伸出或缩回。 */
    fun chassisCylinder(productCode: String, devCode: String) = command(productCode, devCode, "chassis/cylinder")
    /** 设置制动推杆目标位置。 */
    fun chassisBrake(productCode: String, devCode: String) = command(productCode, devCode, "chassis/brake")
    /** 触发或解除 MQTT 软件急停。 */
    fun chassisEmergencyStop(productCode: String, devCode: String) = command(productCode, devCode, "chassis/emergencyStop")
    /** 设置导航模块允许的最大速度。 */
    fun navigationMaxSpeed(productCode: String, devCode: String) = command(productCode, devCode, "navigation/maxSpeed")
    /** 新增或更新一个任务点位。 */
    fun pointUpsert(productCode: String, devCode: String) = command(productCode, devCode, "point/upsert")
    /** 按可选条件查询任务点位列表。 */
    fun pointList(productCode: String, devCode: String) = command(productCode, devCode, "point/list")
    /** 查询当前项目下的全部任务点位，不应用地图或类型筛选。 */
    fun pointListAll(productCode: String, devCode: String) = command(productCode, devCode, "point/listAll")
    /** 查询一个任务点位。 */
    fun pointGet(productCode: String, devCode: String) = command(productCode, devCode, "point/get")
    /** 删除一个任务点位。 */
    fun pointDelete(productCode: String, devCode: String) = command(productCode, devCode, "point/delete")
    /** 设置指定地图的完整路网。 */
    fun roadNetworkSet(productCode: String, devCode: String) = command(productCode, devCode, "roadNetwork/set")
    /** 查询指定地图的路网。 */
    fun roadNetworkGet(productCode: String, devCode: String) = command(productCode, devCode, "roadNetwork/get")
    /** 删除指定地图的路网。 */
    fun roadNetworkDelete(productCode: String, devCode: String) = command(productCode, devCode, "roadNetwork/delete")
    /** 新增或完整更新一个地图区域。 */
    fun regionUpsert(productCode: String, devCode: String) = command(productCode, devCode, "region/upsert")
    /** 查询单个地图区域。 */
    fun regionGet(productCode: String, devCode: String) = command(productCode, devCode, "region/get")
    /** 按地图或类型查询区域列表。 */
    fun regionList(productCode: String, devCode: String) = command(productCode, devCode, "region/list")
    /** 删除单个地图区域。 */
    fun regionDelete(productCode: String, devCode: String) = command(productCode, devCode, "region/delete")
    /** 异步上传当前项目的完整设备侧目录。 */
    fun projectUpload(productCode: String, devCode: String) = command(productCode, devCode, "project/upload")
    /** 异步下载并原子恢复当前项目的完整目录。 */
    fun projectDownload(productCode: String, devCode: String) = command(productCode, devCode, "project/download")
    /** 项目上传后台任务的最终主动上报 Topic。 */
    fun projectUploadResult(productCode: String, devCode: String) = deviceState(productCode, devCode, "project/upload/result")
    /** 项目下载后台任务的最终主动上报 Topic。 */
    fun projectDownloadResult(productCode: String, devCode: String) = deviceState(productCode, devCode, "project/download/result")
    /** 订阅项目上传和下载后台任务的最终结果。 */
    fun projectTransferResultSubscription(productCode: String, devCode: String) =
        deviceState(productCode, devCode, "project/+/result")

    /** 根据请求 Topic 构造设备响应 Topic。 */
    fun reply(commandTopic: String): String = "${commandTopic.trimEnd('/')}/reply"

    /**
     * 判断消息是否为目标设备完成项目上传后的回复。
     *
     * @param topic MQTT 实际消息 Topic。
     * @param productCode 目标产品编码。
     * @param devCode 目标嵌入式设备编码。
     * @return Topic 精确等于该设备 `project/upload/reply` 时返回 true。
     */
    fun isProjectUploadReply(topic: String, productCode: String, devCode: String): Boolean =
        topic == reply(projectUpload(productCode, devCode))

    /**
     * 判断消息是否为目标设备保存地图后的回复。
     *
     * @param topic MQTT 实际消息 Topic。
     * @param productCode 目标产品编码。
     * @param devCode 目标嵌入式设备编码。
     * @return Topic 精确等于该设备 `map/save/reply` 时返回 true。
     */
    fun isMapSaveReply(topic: String, productCode: String, devCode: String): Boolean =
        topic == reply(mapSave(productCode, devCode))

    /** 判断消息是否为目标产品、目标设备的命令回复。 */
    fun isReply(topic: String, productCode: String, devCode: String): Boolean =
        topic.startsWith("${commandRoot(productCode, devCode)}/") && topic.endsWith("/reply")

    private fun deviceState(productCode: String, devCode: String, suffix: String) =
        "rg/cloud/deviceState/${segment(productCode)}/${segment(devCode)}/$suffix"

    private fun deviceData(productCode: String, devCode: String) =
        "rg/cloud/deviceData/${segment(productCode)}/${segment(devCode)}"

    private fun command(productCode: String, devCode: String, suffix: String) =
        "${commandRoot(productCode, devCode)}/$suffix"

    private fun commandRoot(productCode: String, devCode: String) =
        "rg/cloud/deviceCtrl/${segment(devCode)}"

    /** 校验动态 Topic 段，避免设备编码意外扩展层级或注入 MQTT 通配符。 */
    private fun segment(value: String): String {
        val result = value.trim()
        require(result.isNotEmpty() && result.none { it == '/' || it == '+' || it == '#' }) {
            "Invalid MQTT topic segment: $value"
        }
        return result
    }
}

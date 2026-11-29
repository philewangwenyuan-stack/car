package com.sinelynx.bricktransporter.core.mqtt.client

/** 新 MQTT 协议请求模型的校验与构造入口。 */
object MqttPayloadFactory {
    /** 构造设备控制模式切换请求。 */
    fun controlMode(mode: DeviceControlMode) = ControlModeData(mode.wireValue)

    /**
     * 构造手动控制请求，并校验摇杆方向、径向拨动比例和最大直线速度。
     *
     * @throws IllegalArgumentException 任一数值不是有限数，或超出协议允许范围。
     */
    fun manualControl(
        remoteX: Double,
        remoteY: Double,
        speedRatio: Double,
        maxSpeedMps: Double? = null,
    ) = ManualControlData(
        remoteX = remoteX.requireIn("remoteX", -1.0, 1.0),
        remoteY = remoteY.requireIn("remoteY", -1.0, 1.0),
        speedRatio = speedRatio.requireIn("speedRatio", 0.0, 1.0),
        maxSpeedMps = maxSpeedMps?.requireIn("maxSpeedMps", 0.0, 0.6),
    )

    /** 构造运行参数写入请求；[runSpeed] 单位为 m/s，范围为 `0.0..0.6`。 */
    fun settings(runSpeed: Double) = SettingsWriteData(runSpeed.requireIn("runSpeed", 0.0, 0.6))

    /** 构造新版手动油缸控制请求，并拒绝协议之外的命令。 */
    fun cylinderControl(command: String) = CylinderControlData(
        command = command.also {
            require(it in CYLINDER_COMMANDS) { "Unsupported cylinder command: $it" }
        },
    )

    /** 构造新版声光报警控制请求；协议仅允许关闭、三色灯和蜂鸣器。 */
    fun indicatorControl(command: Int) = ChassisCommandData(
        command = command.also {
            require(it in 0..4) { "indicator command must be in 0..4" }
        },
    )

    /** 构造照明控制请求；协议仅允许关闭、近光和远光。 */
    fun lightingControl(command: Int) = ChassisCommandData(
        command = command.also {
            require(it in 0..2) { "lighting command must be in 0..2" }
        },
    )

    /** 构造设备当前楼层设置请求；mapId 允许为空，projectId 和 floorId 不能为空。 */
    fun floorSetCurrent(projectId: String, mapId: String, floorId: String) = FloorSetCurrentData(
        projectId = projectId.requireNotBlank("projectId"),
        mapId = mapId,
        floorId = floorId.requireNotBlank("floorId"),
    )

    /**
     * 构造任务配置，并检查任务、地图、工作区重复次数、跨楼层泊车点和运行速度的基本约束。
     *
     * @throws IllegalArgumentException ID 为空、速度无效、重复次数非正数，或工作区与重复次数
     * 列表长度不一致。
     */
    fun taskConfig(
        projectId: String,
        taskId: String,
        mapId: String,
        selectedWorkRegionIds: List<String>,
        regionRepeats: List<Int>,
        startPointId: String?,
        endPointId: String?,
        runSpeed: Double,
        loadingPointId: String? = null,
        unloadingPoints: List<UnloadingPointData> = emptyList(),
        parkingPoints: List<ParkingPointData> = emptyList(),
    ): TaskConfigData {
        require(selectedWorkRegionIds.size == regionRepeats.size) {
            "selectedWorkRegionIds and regionRepeats must have the same size"
        }
        require(regionRepeats.all { it > 0 }) { "regionRepeats must be positive" }
        require(unloadingPoints.all { it.pointId.isNotBlank() && it.repeat > 0 }) {
            "unloadingPoints must contain a pointId and positive repeat"
        }
        require(parkingPoints.all {
            it.mapId.isNotBlank() &&
                it.pointId.isNotBlank() &&
                it.elevatorPointId.isNotBlank() &&
                it.elevatorDeviceCode.isNotBlank()
        }) {
            "parkingPoints must contain mapId, pointId, elevatorPointId and elevatorDeviceCode"
        }
        return TaskConfigData(
            projectId = projectId.requireNotBlank("projectId"),
            taskId = taskId.requireNotBlank("taskId"),
            mapId = mapId.requireNotBlank("mapId"),
            selectedWorkRegionIds = selectedWorkRegionIds,
            regionRepeats = regionRepeats,
            startPointId = startPointId?.takeIf(String::isNotBlank),
            endPointId = endPointId?.takeIf(String::isNotBlank),
            loadingPointId = loadingPointId?.takeIf(String::isNotBlank),
            unloadingPoints = unloadingPoints,
            parkingPoints = parkingPoints,
            runSpeed = runSpeed.requirePositive("runSpeed"),
        )
    }

    /** 构造地图保存请求，并拒绝空 Token、项目、地图、名称、楼层 ID 或楼层名称。 */
    fun mapSave(
        projectId: String,
        token: String,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        sameNamePolicy: String = "replace",
    ) = MapSaveData(
        token = token.requireNotBlank("token"),
        projectId = projectId.requireNotBlank("projectId"),
        mapId = mapId.requireNotBlank("mapId"),
        mapName = mapName.requireNotBlank("mapName"),
        floorId = floorId.requireNotBlank("floorId"),
        floorName = floorName.requireNotBlank("floorName"),
        sameNamePolicy = sameNamePolicy(sameNamePolicy),
    )

    /**
     * 构造地图预览请求。
     *
     * [mapId] 为空或只含空白时省略该字段，由嵌入式端返回实时 `LIVE_MAP` 预览。
     *
     * @throws IllegalArgumentException 格式不是 `jpg`/`png`、最长边非正数或项目 ID 为空。
     */
    fun preview(
        projectId: String,
        mapId: String?,
        format: String,
        maxEdge: Int,
        includeOverlay: Boolean,
    ): PreviewRequestData {
        require(format == "jpg" || format == "png") { "format must be jpg or png" }
        require(maxEdge > 0) { "maxEdge must be positive" }
        return PreviewRequestData(
            mapId = mapId?.trim()?.takeIf(String::isNotEmpty),
            format = format,
            maxEdge = maxEdge,
            includeOverlay = includeOverlay,
            projectId = projectId.requireNotBlank("projectId"),
        )
    }

    /**
     * 校验新增或更新的点位。坐标范围由地图业务决定，此处只检查标识和协议点位类型。
     */
    fun point(data: TaskPointData): TaskPointData {
        data.projectId.requireNotBlank("projectId")
        data.pointId.requireNotBlank("pointId")
        data.name.requireNotBlank("name")
        data.mapId.requireNotBlank("mapId")
        require(data.type in POINT_TYPES) { "Unsupported point type: ${data.type}" }
        return data
    }

    /**
     * 校验封闭可通行路网。
     *
     * 多边形至少需要 3 个有限坐标点，最多允许 10000 个；首点无需在列表末尾重复，闭合操作
     * 由嵌入式端完成。
     */
    fun roadNetwork(data: RoadNetworkData): RoadNetworkData {
        data.projectId.requireNotBlank("projectId")
        data.mapId.requireNotBlank("mapId")
        require(data.points.size in 3..10_000) { "road network polygon must contain 3..10000 points" }
        require(data.points.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }) {
            "road network coordinates must be finite"
        }
        return data
    }

    /** 校验六类统一地图区域及类型专属字段。 */
    fun region(data: RegionData): RegionData {
        data.projectId.requireNotBlank("projectId")
        data.regionId.requireNotBlank("regionId")
        // 新建地图阶段使用 LIVE_MAP，修改已有地图时使用真实 mapId；具体取值由业务入口负责。
        require(data.type in REGION_TYPES) { "Unsupported region type: ${data.type}" }
        require(data.points.size in 3..1_000) { "region must contain 3..1000 points" }
        require(data.points.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }) {
            "region coordinates must be finite"
        }
        if (data.type == "slowdown") {
            require(data.speedLimit != null && data.speedLimit.isFinite() && data.speedLimit > 0.0 && data.speedLimit <= 5.0) {
                "slowdown region speedLimit must be in (0, 5]"
            }
        }
        if (data.type == "oneWay") {
            require(data.headingDeg?.isFinite() == true) { "oneWay region headingDeg is required" }
        }
        data.direction?.let { require(it == "x" || it == "y") { "direction must be x or y" } }
        return data
    }

    /** 校验平台允许的人工业务状态。 */
    fun taskOperation(projectId: String, operationState: String): TaskOperationData {
        require(operationState in OPERATION_STATES) { "Unsupported operationState: $operationState" }
        return TaskOperationData(operationState, projectId.requireNotBlank("projectId"))
    }

    /** 校验项目或文件上传使用的同名文件策略。 */
    fun sameNamePolicy(value: String): String = value.also {
        require(it in SAME_NAME_POLICIES) { "Unsupported sameNamePolicy: $it" }
    }

    /** 去除首尾空白并保证字符串字段具有有效业务值。 */
    private fun String.requireNotBlank(name: String): String = trim().also {
        require(it.isNotEmpty()) { "$name must not be blank" }
    }

    /** 保证数值有限且严格大于 0。 */
    private fun Double.requirePositive(name: String): Double = also {
        require(it.isFinite() && it > 0.0) { "$name must be positive" }
    }

    /** 保证数值有限且位于闭区间。 */
    private fun Double.requireIn(name: String, min: Double, max: Double): Double = also {
        require(it.isFinite() && it in min..max) { "$name must be in $min..$max" }
    }

    /** 嵌入式点位库支持的标准英文类型编码。 */
    private val POINT_TYPES = setOf("loading", "unloading", "parking", "elevator", "elevator_exit", "waypoint")
    private val REGION_TYPES = setOf("work", "obstacle", "erase", "crop", "slowdown", "oneWay")
    private val OPERATION_STATES = setOf("idle", "loading", "unloading", "parking")
    private val SAME_NAME_POLICIES = setOf("replace", "reject", "keep")
    private val CYLINDER_COMMANDS = setOf("up", "down", "stop")
}

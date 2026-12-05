# TileCarrier MQTT 协议说明

本文档定义 `tile_scheduler_cpp` 使用的 MQTT 接口。协议语义参考 SL-LinkA 的 `MSG_ID_*`，但 MQTT 侧采用 topic + JSON payload，便于物联网平台对接。

最后按当前 C++ 实现核对日期：`2026-09-22`。接口行为以
`src/mqtt_bridge.cpp` 和 `config/scheduler_cpp.yaml` 为准。

文件服务器、单文件和完整 Project 传输的操作流程及故障排查见
[`文件上传下载说明.md`](文件上传下载说明.md)。

当前 C++ 工程内置 MQTT 3.1.1 客户端，不依赖 `paho` / `mosquitto` 三方库。登录方式参考 `docs/robotdogMQTT.py`：

- broker：`14.18.91.10`
- port：`1883`
- client_id：设备唯一客户端 ID
- username：平台创建 MQTT 账号的 `accessKey`
- password：平台创建 MQTT 账号的 `accessSecret`
- protocol：MQTT v3.1.1

如需兼容外部 MQTT 网关，也可以设置 `mqtt_use_ros_transport=true`，继续使用 ROS String topic 做 transport 适配。

## 1. 基础信息

默认平台参数：

| 字段 | 默认值 | 说明 |
|------|--------|------|
| `projectId` | 由业务请求提供 | 项目业务数据标识，不参与 MQTT Topic 拼接 |
| `devCode` | `XM00013326072415543179801` | 平台设备编码；当前使用固定默认值 |
| `timestamp` | 毫秒时间戳字符串 | 设备上报时间 |

配置文件：

`TileCarrier/src/tile_scheduler_cpp/config/scheduler_cpp.yaml`

```yaml
mqtt_enabled: true
device_code: XM00013326072415543179801
mqtt_dev_code_prefix: TC_
mqtt_broker_host: 14.18.91.10
mqtt_broker_port: 1883
mqtt_client_id: auto
mqtt_username: ""
mqtt_password: ""
mqtt_keepalive_sec: 60
mqtt_qos: 1
mqtt_use_ros_transport: false
mqtt_sub_topics: []
mqtt_incoming_ros_topic: /tile_scheduler/mqtt/incoming
mqtt_outgoing_ros_topic: /tile_scheduler/mqtt/outgoing
mqtt_status_period_sec: 3.0
mqtt_status_log_period_sec: 10.0
mqtt_network_latency_enabled: true
mqtt_network_latency_period_sec: 5.0
mqtt_network_latency_timeout_ms: 1000
elevator_enabled: true
elevator_base_url: "https://cloud.dev.pkpm.cn/bimserver/map/v3"
elevator_device_code: "XM00013326070810172541240"
elevator_poll_period_sec: 2.0
elevator_apply_timeout_sec: 300.0
elevator_travel_timeout_sec: 300.0
elevator_retry_count: 5
elevator_retry_interval_sec: 10.0
```

当前主题路径：

```text
设备数据：rg/cloud/deviceData/002/{devCode}
在线状态：rg/cloud/deviceState/002/{devCode}/online
离线状态：rg/cloud/deviceState/002/{devCode}/offline
控制命令：rg/cloud/deviceCtrl/{devCode}/
```

控制命令的回复发布到原命令路径追加 `/reply`。程序只订阅
`rg/cloud/deviceCtrl/{devCode}/#`。
电梯请求与文件上传下载共用 MQTT 操作指令携带的平台 `token`。程序在收到
`/task/setId`、地图/项目上传下载或 `/file/*` 指令后更新运行时 Token，并以 `0600`
权限覆盖保存到 `<persist_state_dir>/platform_token`。节点重启后自动恢复最近一次 Token，
供没有重新设置任务 ID 时的任务和电梯操作备用；新请求携带的 Token 始终覆盖旧值并立即生效。
电梯请求使用 `Authorization: Bearer <token>`，Token 不写入配置文件，也不会在日志中打印明文。

当前默认使用固定设备编码 `XM00013326072415543179801`。如将 `device_code` 改为 `auto`，程序按以下顺序读取设备标识：

1. `/proc/device-tree/serial-number`（RK3588 设备树序列号）
2. `/sys/devices/soc0/serial_number`（SoC 序列号）
3. `/etc/machine-id`（系统标识兜底）

最终编码格式为 `mqtt_dev_code_prefix + 唯一码`，例如 `TC_0123456789ABCDEF`。启动日志会打印：

```text
MQTT devCode resolved: dev_code=TC_0123456789ABCDEF source=device_tree_serial
```

物联网平台必须使用该最终 `dev_code` 创建设备，并将设备授权给当前 MQTT 账户。需要固定平台编码时，可直接配置 `device_code`，此时不会读取硬件唯一码。兼容旧配置时，仅当 `device_code` 为空才回退读取 `mqtt_dev_code`。

启动示例：

```bash
cd /home/chersxir/work/Grinder/TileCarrier
source devel/setup.bash
roslaunch tile_scheduler_cpp scheduler_cpp.launch \
  mqtt_enabled:=true \
  mqtt_username:=你的accessKey \
  mqtt_password:=你的accessSecret
```

如果 `mqtt_enabled=true` 且 `mqtt_use_ros_transport=false`，调度程序会在 C++ 进程内直接登录 MQTT 平台，成功后日志会出现：

```text
MQTT bridge enabled via direct MQTT
MQTT login success
MQTT subscribed
```

## 2. 在线/离线状态

### 2.1 在线上报

Topic:

`rg/cloud/deviceState/002/{devCode}/online`

Payload:

```json
{
  "message": "设备在线",
  "timestamp": "1783664442000"
}
```

### 2.2 离线上报

Topic:

`rg/cloud/deviceState/002/{devCode}/offline`

Payload:

```json
{
  "message": "调度程序退出",
  "timestamp": "1783664442000"
}
```

## 3. 综合状态上报

对应 SL-LinkA：

- `DeviceStatusReport`
- `TaskStatusReport` 的关键状态字段

Topic:

`rg/cloud/deviceData/002/{devCode}`

Payload:

```json
{
  "reported": {
    "hasPose": true,
    "odomX": 1.23,
    "odomY": -0.45,
    "headingDeg": 90.0,
    "chassisConnected": true,
    "vehicleState": "moving",
    "radarSystemStatusAvailable": true,
    "radarSystemStatus": "DeviceRunning",
    "radarLocalizationReady": true,
    "radarLocalizationMessage": "localization_succeed",
    "localizationQualityAvailable": true,
    "localizationQuality": 92,
    "currentMapAlignmentYawAvailable": true,
    "currentMapAlignmentYawDeg": -72.48,
    "currentAlignmentYawAvailable": true,
    "currentAlignmentYawDeg": -72.51,
    "emergencyStopActive": false,
    "controlMode": "manual",
    "controlModeValue": 1,
    "navigationMaxSpeedMps": 1.0,
    "serverVideoStreaming": false,
    "mqttBrokerLatencyAvailable": true,
    "mqttBrokerLatencyMs": 12.6,
    "lightingStatus": 0,
    "chassisStatusAvailable": true,
    "batteryAvailable": true,
    "batteryLevel": 86,
    "leftWheelSpeedMps": 0.82,
    "rightWheelSpeedMps": 0.80,
    "brakeActuatorPosition": 0.0,
    "chassisSystemStatus": 1,
    "chassisRunStatus": 1,
    "chassisOperationMode": 2,
    "actualSteeringAngleDeg": -7,
    "cylinderPosition": 12,
    "deviceEmergencyFault": false,
    "remoteEmergencyFault": false,
    "steeringWheelFault": false,
    "leftWheelFault": false,
    "rightWheelFault": false,
    "cylinderSensorFault": false,
    "collisionSensorTriggered": false,
    "leftFrontObstacleTriggered": false,
    "leftRearObstacleTriggered": false,
    "rightFrontObstacleTriggered": false,
    "rightRearObstacleTriggered": false,
    "mapVersion": 12,
    "projectId": "project_001",
    "mapId": "map_001",
    "taskId": "task_001",
    "taskProjectId": "project_001",
    "taskMapId": "map_001",
    "taskState": "transporting",
    "elevatorWorkflowState": "calling_pickup_floor",
    "elevatorWorkflowMessage": "calling elevator to pickup floor",
    "elevatorTaskId": 50,
    "elevatorDeviceCode": "BH026050539B",
    "currentPathPointIndex": 125,
    "totalPathPoints": 500,
    "taskProgressPercent": 25.0,
    "taskStartedAt": "1783664400000",
    "taskFinishedAt": "0",
    "taskReason": "",
    "currentPointId": "loading_point_001",
    "currentUnloadingPointId": "unloading_point_001",
    "currentFloorId": "floor_b1",
    "currentFloorName": "地下一层",
    "targetFloorId": "floor_b2",
    "unloadingIndex": 0,
    "unloadingCompletedCount": 1,
    "unloadingTargetCount": 3
  },
  "timestamp": "1783664442000"
}
```

`reported.projectId` 与 `reported.mapId` 标识设备当前作业地图。建图中使用建图会话的 ID，保存成功后继续上报保存的地图。定位地图加载成功后更新为已加载地图，包括等待初始位姿阶段。未选择地图或当前地图被删除时，两字段为空。任务自身的项目及地图见 `taskProjectId`、`taskMapId`。

字段说明：

| 字段 | 类型 | 说明 |
|------|------|------|
| `reported.hasPose` | bool | 是否已有有效机器人位姿 |
| `reported.odomX` | number | 当前 X 坐标，地图坐标系 |
| `reported.odomY` | number | 当前 Y 坐标，地图坐标系 |
| `reported.headingDeg` | number | 当前车头角度，单位度 |

TileCarrier 不执行地图对齐或 APP 旋转。`headingDeg` 是 `/lio/odom` 四元数直接换算的原始 `map` 航向角，不叠加 `alignment_yaw_deg`、`app_rotation_deg` 或其他偏移。
| `reported.chassisConnected` | bool | 底盘是否连接 |
| `reported.vehicleState` | string | 小车状态：`offline`、`stopped`、`moving`、`emergency_stop` 或 `fault`。底盘连接断开为 `offline`；软件急停为 `emergency_stop`；`D831=2` 为 `fault`；`D832=1` 或任一轮速非零为 `moving`；`D832=2` 为 `stopped` |
| `reported.radarSystemStatusAvailable` | bool | 是否已获得 Super-LIO 模式或定位状态 |
| `reported.radarSystemStatus` | string | Super-LIO 聚合状态：`Mapping`、`LocalizationReady`、`LocalizationMapLoading`、`LocalizationRunning`、`LocalizationSucceeded`、`LocalizationFailed` |
| `reported.radarLocalizationReady` | bool | 发布 `/initialpose` 后收到新的 `/lio/odom` 时置为 `true` |
| `reported.radarLocalizationMessage` | string | `mapping`、`waiting_for_map`、`waiting_for_initial_pose`、`map_loading`、`localization_running`、`localization_succeed`、`localization_timeout`、`floor_localization_wait_timeout`、`target_floor_localization_wait_timeout`、`map_load_failed` 或 `initial_pose_publish_failed` |
| `reported.localizationQualityAvailable` | bool | `/odom.pose.covariance` 是否包含有效的位姿协方差；旧固件不提供时为 `false` |
| `reported.localizationQuality` | number | 定位质量，范围 `0`～`100`，数值越大表示定位越稳定；不可用时为 `0`。默认按平面位置标准差和航向标准差计算：`round(100 / (1 + positionStd/0.1m + headingStd/10deg))`，基准可在配置文件调整 |
| `reported.currentMapAlignmentYawAvailable` | bool | 当前地图保存时是否记录了雷达上电对齐 yaw |
| `reported.currentMapAlignmentYawDeg` | number | 当前地图保存时记录的雷达上电对齐 yaw，单位度，方向取 TF `map_aligned -> map` |
| `reported.currentAlignmentYawAvailable` | bool | 当前是否能从 TF 读取实时雷达上电对齐 yaw |
| `reported.currentAlignmentYawDeg` | number | 当前实时雷达上电对齐 yaw，单位度，方向取 TF `map_aligned -> map` |
| `reported.emergencyStopActive` | bool | 调度程序的软件急停锁存是否激活 |
| `reported.controlMode` | string | 当前调度控制模式：`automatic` 自动、`manual` 手动 |
| `reported.controlModeValue` | number | 当前调度控制模式数值：`0` 自动、`1` 手动；不同于 PLC 的 `chassisOperationMode` |
| `reported.navigationMaxSpeedMps` | number | 当前发布给导航的最大速度，单位 m/s |
| `reported.serverVideoStreaming` | boolean | 是否已启动编码进程并正在向服务器推流；上电默认为 `false` |
| `reported.mqttBrokerLatencyAvailable` | bool | 是否成功测得工控机到 MQTT broker 的 ICMP 往返延迟；服务器禁用 ICMP 或网络不可达时为 `false` |
| `reported.mqttBrokerLatencyMs` | number | 工控机到 `mqtt_broker_host` 的最近一次 `ping` 往返延迟，单位 ms；不可用时为 `0` |
| `reported.lightingStatus` | number | 实际照明状态，来源 `D846`：`0` 关闭、`1` 近光灯、`2` 远光灯 |
| `reported.chassisStatusAvailable` | bool | 是否已读取到完整的底盘状态寄存器 |
| `reported.batteryAvailable` | bool | PLC 电量寄存器是否已配置且数据可用，当前来源 `D842` |
| `reported.batteryLevel` | number | 底盘电量值，来源 `D842`；仅在 `batteryAvailable=true` 时有效 |
| `reported.leftWheelSpeedMps` | number | 左轮速度，单位 m/s，来源 `D834` |
| `reported.rightWheelSpeedMps` | number | 右轮速度，单位 m/s，来源 `D836` |
| `reported.brakeActuatorPosition` | number | 制动推杆实际位置；20260806 IO 表未定义该状态，默认 `0` |
| `reported.chassisSystemStatus` | number | 底盘系统状态，来源 `D831`：`1` 正常、`2` 故障 |
| `reported.chassisRunStatus` | number | 背砖车运行状态，来源 `D832`：`1` 行驶中、`2` 驻车 |
| `reported.chassisOperationMode` | number | 背砖车操作模式，来源 `D833`：`1` 遥控模式、`2` 远程模式 |
| `reported.actualSteeringAngleDeg` | number | 前轮实际转向角，单位度；直接返回 `D838` 的有符号整数值，不做缩放或弧度转换 |
| `reported.cylinderPosition` | number | 油缸伸缩长度，来源 `D840` |
| `reported.deviceEmergencyFault` | bool | 设备急停异常，来源 `D848`，寄存器值为 `1` 时 true |
| `reported.remoteEmergencyFault` | bool | 遥控急停异常，来源 `D849`，寄存器值为 `1` 时 true |
| `reported.steeringWheelFault` | bool | 转向轮故障，来源 `D850`，寄存器值为 `1` 时 true |
| `reported.leftWheelFault` | bool | 左轮故障，来源 `D851`，寄存器值为 `1` 时 true |
| `reported.rightWheelFault` | bool | 右轮故障，来源 `D852`，寄存器值为 `1` 时 true |
| `reported.cylinderSensorFault` | bool | 油缸传感器故障，来源 `D853`，寄存器值为 `1` 时 true |
| `reported.collisionSensorTriggered` | bool | 碰撞传感器触发，来源 `D854`，寄存器值为 `1` 时 true |
| `reported.leftFrontObstacleTriggered` | bool | 左前方避障传感器触发，来源 `D855`，寄存器值为 `1` 时 true |
| `reported.leftRearObstacleTriggered` | bool | 左后方避障传感器触发，来源 `D856`，寄存器值为 `1` 时 true |
| `reported.rightFrontObstacleTriggered` | bool | 右前方避障传感器触发，来源 `D857`，寄存器值为 `1` 时 true |
| `reported.rightRearObstacleTriggered` | bool | 右后方避障传感器触发，来源 `D858`，寄存器值为 `1` 时 true |
| `reported.mapVersion` | number | 当前地图/覆盖层版本 |
| `reported.taskId` | string | 当前任务 ID |
| `reported.mapId` | string | 当前目标点所属地图 ID |
| `reported.taskState` | string | 任务状态：`idle` 空闲、`loading` 装货、`unloading` 卸货、`transporting` 运输、`parking` 泊车点等待、`paused` 暂停、`stopped` 停止、`completed` 完成、`error` 失败。内部建图、规划和待执行阶段统一对外上报 `idle` |
| `reported.elevatorWorkflowState` | string | 独立电梯流程状态，不修改 `taskState`。可能为 `idle`、`approaching_parking`、`checking_status`、`reserving`、`calling_pickup_floor`、`opening_pickup_door`、`entering`、`closing_door`、`traveling`、`opening_target_door`、`exiting`、`waiting_for_localization`、`completed`、`failed`、`cancelled` |
| `reported.elevatorWorkflowMessage` | string | 当前电梯流程说明；失败时保留具体失败原因，便于排查 |
| `reported.elevatorTaskId` | number | 平台电梯预约任务 ID；尚未预约或已释放时为 `0` |
| `reported.elevatorDeviceCode` | string | 当前或最近一次电梯流程使用的电梯设备编码 |
| `reported.currentPathPointIndex` | number | 当前目标点完成标记，未到达为 `0`，到达为 `1` |
| `reported.totalPathPoints` | number | 点位驱动任务固定为 `1` |
| `reported.taskProgressPercent` | number | 当前目标点到达进度，未到达为 `0`，到达为 `100` |
| `reported.taskStartedAt` | string | 任务开始毫秒时间戳；未开始时为 `"0"` |
| `reported.taskFinishedAt` | string | 完成、停止或失败毫秒时间戳；尚未结束时为 `"0"` |
| `reported.taskReason` | string | 完成、停止或失败原因；正常运行时为空字符串 |
| `reported.currentPointId` | string | 当前到达或正在处理的业务点位 ID |
| `reported.currentUnloadingPointId` | string | 当前循环对应的卸货点 ID |
| `reported.currentFloorId` | string | 当前活动地图对应楼层 |
| `reported.currentFloorName` | string | 当前活动地图保存的楼层名称 `floorName`；当前地图或楼层名称不可用时为空字符串 |
| `reported.targetFloorId` | string | 当前卸货目标对应楼层 |
| `reported.unloadingIndex` | number | 当前卸货点在配置列表中的下标 |
| `reported.unloadingCompletedCount` | number | 当前卸货点已经完成的次数 |
| `reported.unloadingTargetCount` | number | 当前卸货点要求完成的次数 |

业务状态就是任务状态。设备状态只通过 `taskState`、当前点位和装卸次数表示任务执行阶段，不再上报 `operationState`。
到达当前目标点时，调度程序自动向底盘发送零速度并关闭任务驱动，随后切换相应任务状态。

任务状态根据执行阶段和目标点类型自动切换：

```text
任务开始                  -> transporting
到达 loading 类型任务点   -> loading
到达 unloading 类型任务点 -> unloading
到达 parking 类型任务点   -> parking
到达其他终点              -> idle
运输中手动暂停            -> paused
任务停止（原地停车）      -> stopped
全部任务完成              -> completed
任务失败                  -> error
```

任务停止后立即原地停车并上报 `stopped`。失败上报 `error`，全部任务完成上报 `completed`，运输中手动暂停上报 `paused`。

### 3.1 手动确认任务状态

装货、卸货完成时间无法仅靠位置信息判断，平台完成现场动作后可发送：

Topic：

```text
rg/cloud/deviceCtrl/{devCode}/task/state/set
```

Payload：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "taskState": "idle"
}
```

平台可设置 `idle`、`loading`、`unloading`、`parking`。`transporting` 只能由任务开始自动进入；任务正在运行时不允许手动切换成装货、卸货或泊车状态。

背砖机没有磨盘，综合状态中不包含 `discEnabled`。当 `chassisStatusAvailable=false` 时，底盘测量字段中的零值是占位值，平台不得将其解释为真实测量结果。`batteryLevel` 等于电量寄存器原始值除以 `chassis_modbus_battery_scale`。

### 3.2 立即请求设备状态

周期状态之外，平台可要求设备立即发布一次最新综合状态。

请求 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/status/get
```

Payload：

```json
{}
```

调用后设备会依次发布：

1. 最新完整状态到 `rg/cloud/deviceData/002/{devCode}`。
2. 确认回复到 `rg/cloud/deviceCtrl/{devCode}/status/get/reply`。

确认回复：

```json
{
  "result": "success",
  "message": "ok",
  "timestamp": "1783664442000"
}
```

## 4. 平台指令通用格式

平台直接下发时，topic 使用下面定义的指令 topic，payload 为 JSON。只有 `mqtt_use_ros_transport=true` 时，外部网关写入 ROS bridge 才需要使用 envelope：

```json
{
  "topic": "rg/cloud/deviceCtrl/XM00013326072415543179801/path/plan",
  "payload": {
    "taskId": "task_001",
    "mapId": "map_001"
  }
}
```

设备响应也使用 envelope：

```json
{
  "topic": "rg/cloud/deviceCtrl/XM00013326072415543179801/path/plan/reply",
  "payload": {
    "result": "success",
    "message": "planning_ok",
    "timestamp": "1783664442000"
  }
}
```

通用响应字段：

| 字段 | 类型 | 说明 |
|------|------|------|
| `result` | string | `success` 或 `failed` |
| `message` | string | 结果说明 |
| `timestamp` | string | 设备响应毫秒时间戳 |

### 4.1 项目隔离字段

地图、区域、点位、路网、路径和任务相关 MQTT 请求都必须携带非空 `projectId`。`projectId`
是一级数据隔离键，`mapId`、`regionId`、`pointId`、`taskId` 仅在所属项目内解释：

- 地图保存、删除、导入、清缓存和预览均校验 `projectId`。
- 点位、区域和路网按 `projectId + ID` 保存、查询和删除，不会读取其他项目同名对象。
- 任务配置和路径规划引用的地图、点位、区域必须属于同一 `projectId`。
- 任务开始、继续、停止、业务状态修改、路径预览和任务结果请求必须匹配当前任务的 `projectId`；跨项目请求返回 `failed`。
- 地图原始栅格、定位 PCD 和规划 PCD 保存到
  `persist_state_dir/projects/<projectId>/map_states/<mapId>/`。
- 本地 JSON 中地图、点位、区域和路网记录均持久化 `projectId`。升级前没有
  `projectId` 的旧记录不会被新的 MQTT 多项目接口读取，需要重新保存到指定项目。

每个项目还会自动维护资源索引：

```text
persist_state_dir/projects/<projectId>/project_index.json
```

地图、区域、点位、路网或任务配置保存成功后，调度程序会立即新增或更新对应索引项；删除资源
时同步删除索引。删除地图会级联清理该地图关联的区域、点位和路网索引。索引采用临时文件加
原子重命名写入，不接受 MQTT 客户端直接修改。

索引包含 `maps`、`regions`、`points`、`roadNetworks` 和 `tasks` 五组映射。地图项还记录
`floorId` 和原始栅格目录；任务项记录工作区、装货点、卸货点和按地图配置的泊车点绑定。

通用请求示例：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001"
}
```

## 5. 指令 topic

### 5.1 手动/自动模式切换

Topic：

```text
rg/cloud/deviceCtrl/{devCode}/control/mode
```

使用名称设置：

```json
{
  "mode": "manual"
}
```

也可使用数值设置，`0` 为自动模式，`1` 为手动模式：

```json
{
  "mode": 0
}
```

切换到手动模式时立即向 `/handle_data` 发布 `1`、向 `/stop` 发布 `3` 并停止底盘；
运行中的任务会进入暂停状态。切换到自动模式仅向 `/handle_data` 发布 `0`，不会自动开始
或继续任务，仍需调用 `/task/start` 或 `/task/continue`。

回复 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/control/mode/reply
```

### 5.2 手动摇杆控制

对应 SL-LinkA：

- `MSG_ID_CONTROL_COMMAND`
- `ControlCommand.manual_drive`

Topic:

`rg/cloud/deviceCtrl/{devCode}/control/manual`

仅 `controlMode=manual` 时接受摇杆指令。摇杆指令不会切换手动/自动模式；自动模式下调用
返回 `manual control mode is required`。

最后一条摇杆指令后，底盘看门狗在 `1s` 时写入零速度和零转向；达到 `2s` 后停止周期写入
`D804/D806`。收到新的摇杆指令时自动恢复写入。

Payload:

```json
{
  "remoteX": 0.0,
  "remoteY": 1.0,
  "speedRatio": 0.3,
  "maxSpeedMps": 0.2
}
```

字段说明：

| 字段 | 类型 | 说明 |
|------|------|------|
| `remoteX` | number | 摇杆 X，范围建议 `-1.0~1.0` |
| `remoteY` | number | 摇杆 Y，范围建议 `-1.0~1.0` |
| `speedRatio` | number | 速度比例，范围建议 `0.0~1.0` |
| `maxSpeedMps` | number | 可选，本次手动控制最大速度，单位 m/s；不传则使用配置 `manual_speed_limit_mps` |
| `speed` | number | 可选，`maxSpeedMps` 的兼容别名；同时传入时优先使用 `maxSpeedMps` |

### 5.2.1 指定位置控制

当前 MPC 配置下，独立指令需要自动模式、定位有效且无其他运输流程占用导航。调度向 `/in_elevator/goal` 发布
`geometry_msgs/PoseStamped`，控制器把目标送到 `move_base` 并以 0.10 m/s 限速执行。现场操作者负责确认电梯门完全开启。MQTT 回复确认目标已转发，动作完成以现场状态为准。

站点配置启用 `elevator_door_gate` 后，此独立指令会返回失败。使用自动跨层运输流程，由调度确认开门、测量门框并放行。请求和响应结构沿用本节定义。

Topic:

`rg/cloud/deviceCtrl/{devCode}/navigation/in_elevator/goal`

Payload:

```json
{
  "frameId": "odom",
  "x": 0.0,
  "y": 0.0,
  "z": 0.0,
  "headingDeg": 0.0
}
```

也可以直接传四元数：

```json
{
  "frameId": "odom",
  "x": 0.0,
  "y": 0.0,
  "z": 0.0,
  "qx": 0.0,
  "qy": 0.0,
  "qz": 0.0,
  "qw": 1.0
}
```

字段说明：

| 字段 | 类型 | 说明 |
|------|------|------|
| `frameId` | string | ROS 坐标系，默认 `odom` |
| `x` | number | 目标点 X，默认 `0.0` |
| `y` | number | 目标点 Y，默认 `0.0` |
| `z` | number | 目标点 Z，默认 `0.0` |
| `headingDeg` | number | 航向角，单位度；传该字段时自动生成 yaw 四元数 |
| `qx/qy/qz/qw` | number | 目标姿态四元数；未传 `headingDeg` 时使用，默认 `0/0/0/1` |

对应 ROS 发布示例：

```bash
rostopic pub /in_elevator/goal geometry_msgs/PoseStamped "{header: {stamp: now, frame_id: 'odom'}, pose: {position: {x: 0.0, y: 0.0, z: 0.0}, orientation: {x: 0.0, y: 0.0, z: 0.0, w: 1.0}}}"
```

### 5.2.2 导航目标点控制

该接口向配置的 `navigation_goal_topic` 发布 `geometry_msgs/PoseStamped`。启用路网约束时，
调度先检查定位和目标点，并等待代价地图应用当前路网，然后发给 `/tile_scheduler/navigation/validated_goal`。
调度在发布前将导航切换为自动模式、发布 `/stop=0`、使能导航控制链路。它用于非任务状态下控制小车
运行到指定坐标，不创建或修改任务记录。

Topic:

`rg/cloud/deviceCtrl/{devCode}/navigation/goal`

Payload（角度方式）：

```json
{
  "frameId": "map",
  "x": 1.0,
  "y": 2.0,
  "z": 0.0,
  "headingDeg": 90.0
}
```

Payload（四元数方式）：

```json
{
  "frameId": "map",
  "x": 1.0,
  "y": 2.0,
  "z": 0.0,
  "qx": 0.0,
  "qy": 0.0,
  "qz": 0.0,
  "qw": 1.0
}
```

`x`、`y` 为必填数字，`frameId` 默认 `map`，`z` 默认 `0.0`。传入 `headingDeg`
时优先按角度生成四元数，否则读取 `qx/qy/qz/qw`。急停有效、建图中、路径规划中、
任务运行中或任务暂停中会拒绝该指令；导航目标话题没有订阅者时也会返回失败。

成功回复：

```json
{
  "result": "success",
  "message": "published",
  "timestamp": "1780000000000"
}
```

Reply Topic:

`rg/cloud/deviceCtrl/{devCode}/navigation/goal/reply`

### 5.3 参数写入

对应 SL-LinkA：

- `MSG_ID_SETTINGS_WRITE_REQUEST`
- `SettingsWrite.chassis.run_speed`

Topic:

`rg/cloud/deviceCtrl/{devCode}/settings/write`

Payload:

```json
{
  "runSpeed": 0.15
}
```

字段说明：

| 字段 | 类型 | 说明 |
|------|------|------|
| `runSpeed` | number | 手动控制线速度上限，单位 m/s |

### 5.4 任务配置

对应 SL-LinkA：

- `MSG_ID_TASK_CONFIG`
- `TaskConfig`

Topic:

`rg/cloud/deviceCtrl/{devCode}/task/config`

保存运输任务前，客户端可向 `rg/cloud/deviceCtrl/{devCode}/task/preflight` 发送同样的运输定义和唯一 `requestId`。回复在该话题加 `/reply`，返回 `result`、`message`、`requestId`、`projectId` 和 `taskId`。校验失败时，`message` 包含无法通过的地图、路段及原因，客户端保留编辑内容并停止发布任务索引。

运输定义在每个卸货点下通过 `outboundWaypointIds`、`returnWaypointIds` 指定经过顺序，可通过 `outboundStopWaypointIds`、`returnStopWaypointIds` 指定其中的定姿停车点。旧任务省略停车列表时全部按经过点处理。经过点按位置顺序并入同一条全局路径，规划器选择连接朝向。定姿停车点沿用地图点位朝向，满足位置、朝向、轮速和连续停稳时间后自动开始下一段。支持此行为的板端在预检回复携带 `supportsWaypointStops: true`。

预检使用车辆已同步的静态栅格和路网，按点位原始朝向检查车身包络以及同层往返、途经点和跨层的候梯与出梯后路线。不切换活动地图，不下发导航或电梯指令。动态障碍、开门联锁、轿厢内运动和现场重定位仍由执行时处理。

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "mapId": "map_001",
  "selectedWorkRegionIds": ["work_region_1", "work_region_2"],
  "regionRepeats": [2, 1],
  "startPointId": "loading_01",
  "endPointId": "unloading_01",
  "loadingPointId": "loading_01",
  "unloadingPoints": [
    {"pointId": "unloading_01", "repeat": 2},
    {"pointId": "unloading_02", "repeat": 1}
  ],
  "parkingPoints": [
    {
      "mapId": "map_floor_1",
      "pointId": "parking_A_floor_1",
      "elevatorFloor": "1",
      "elevatorDeviceCode": "ELEVATOR_FLOOR_1",
      "enterGoal": {"frameId": "odom", "x": 0.0, "y": 0.8, "headingDeg": 90.0},
      "exitGoal": {"frameId": "odom", "x": 0.0, "y": -1.0, "headingDeg": -90.0}
    },
    {
      "mapId": "map_floor_2",
      "pointId": "parking_A_floor_2",
      "elevatorFloor": "2",
      "elevatorDeviceCode": "ELEVATOR_FLOOR_2",
      "enterGoal": {"frameId": "odom", "x": 0.0, "y": 0.8, "headingDeg": 90.0},
      "exitGoal": {"frameId": "odom", "x": 0.0, "y": -1.0, "headingDeg": -90.0}
    }
  ],
  "runSpeed": 0.1
}
```

字段说明：

| 字段 | 类型 | 说明 |
|------|------|------|
| `taskId` | string | 任务 ID |
| `mapId` | string | 地图 ID |
| `selectedWorkRegionIds` | string[] | 选中的工作区 ID，顺序即执行顺序 |
| `regionRepeats` | number[] | 每个工作区的执行遍数，与 `selectedWorkRegionIds` 下标对应 |
| `startPointId` | string | 可选，任务起始关联点位 ID |
| `endPointId` | string | 可选，任务结束关联点位 ID |
| `loadingPointId` | string | 循环运输任务的装货点 ID |
| `unloadingPoints` | object[] | 按顺序执行的卸货点；`repeat` 是该卸货点需要完成的装卸循环次数 |
| `parkingPoints` | object[] | 电梯泊车绑定；同一 `mapId` 可配置多台电梯，每条必须提供 `mapId` 和 `pointId`；`elevatorFloor` 优先取对应地图的 `floorName`，`enterGoal` 可由关联电梯点自动补全 |
| `parkingPoints[].elevatorPointId` | string | 对应地图中的电梯点 ID，用于生成 `/in_elevator/goal`；未传时读取泊车点自身保存的 `elevatorPointId` |
| `parkingPoints[].elevatorDeviceCode` | string | 当前楼层泊车点对应的电梯设备编码；源地图和目标地图可填写相同编码，也可分别填写不同的楼层端点编码 |
| `parkingPoints[].elevatorFloor` | string | 可选兼容字段；对应地图存在 `floorName` 时以 `floorName` 为准，仅在地图缺少 `floorName` 时使用本字段。发送电梯楼层指令时，`F1`/`F2` 转换为 `1`/`2`，`B1`/`B2` 转换为 `-1`/`-2`（大小写均支持） |
| `parkingPoints[].enterGoal` | object | 可选进梯目标，发布到 `/in_elevator/goal`；未传时使用泊车点关联的 `elevatorPointId` 对应电梯点 |
| `elevatorDeviceCode` | string | 旧的任务级电梯编码，可作为单电梯绑定的兜底；多电梯任务应在每条 `parkingPoints` 中配置 |
| `runSpeed` | number | 任务速度，单位 m/s |

任务可采用“起点 → 工作区 → 终点”，也可不选择工作区，仅执行“起点 → 终点”的搬运路径。引用点位必须存在、已启用，并与任务属于同一个 `mapId`。

提供 `loadingPointId + unloadingPoints` 时启用循环运输状态机。调度程序不再预先生成运输路径，
而是将装货点、卸货点或泊车点作为 `geometry_msgs/PoseStamped` 直接发布到
`navigation_goal_topic`（启用路网约束时为 `/tile_scheduler/navigation/validated_goal`），由导航系统内部规划并执行。包含经过点的
同层段使用 `/move_base_simple/route`（`nav_msgs/Path`），最后一个位姿为本段停车目标。
首次开始先去装货点；到达装货点、卸货点或跨楼层泊车点后停车等待平台发送 `/task/continue`。
卸货点达到配置次数后自动切换下一个，全部卸货次数完成且返回装货点后任务结束。

跨楼层准备前往泊车点时，调度程序会组合源地图和目标地图配置的电梯绑定，并查询源楼层电梯。
源楼层电梯必须在线、无故障，并且 `resourceStatus=0`（空闲）或已被当前机器人占用；在可用
组合中选择当前小车到源楼层泊车点距离最短的一组。程序只使用源楼层的
`elevatorDeviceCode` 创建资源任务并等待 `APPLIED`，同时小车前往所选泊车点。目标楼层绑定
中的 `elevatorDeviceCode` 不参与本次行程控制，仅在车辆以后从该楼层发起新行程时使用。

电梯与小车可以并行前往源楼层泊车点。小车到达泊车点并切换电梯机器人模式后，调度程序
先查询电梯状态；若当前楼层已经等于源楼层且 `moveStatus=1`（静止）或 `moveStatus=5`
（已到站），则跳过 `floorCall` 和到站等待，直接进入开门流程。否则呼叫当前
`elevatorFloor`，电梯到达后发送开门指令，并持续轮询实时状态直到 `doorStatus=3`
（已打开）。随后将源楼层关联的电梯点发布到 `/in_elevator/goal`，小车自动进入电梯。

呼叫楼层和判断到站使用同一套楼层标准化规则：`F1` 转换为 `1`、`B1` 转换为
`-1`。到站必须同时满足实时状态 `serviceStatus=1`、`moveStatus=1`（静止）或
`moveStatus=5`（已到站），并且
`cageCurrentFloor` 标准化后与目标楼层一致。每轮查询会同时读取 `/realtimeStatus` 和
`/runtimeData`：前者提供门、服务、资源占用和持有者状态，后者提供当前楼层、目标楼层、
运行模式及原始运动状态。两个接口都成功才认为本轮状态有效；任一接口失败时按
`elevator_retry_interval_sec`（默认 10 秒）间隔重试，最多
`elevator_retry_count`（默认 5 次），超过次数后电梯流程失败。实时状态轮询会
记录当前楼层、目标楼层、门状态、聚合/原始运动状态、服务状态、资源状态、运行模式及资源持有者；
电梯任务轮询会记录任务 `status/statusDesc`。

模式切换、呼梯、开门、关门、预约和释放同样采用最多 5 次、间隔 10 秒的补偿策略。
控制请求失败或响应超时时，程序先重新查询电梯当前状态；目标状态已经达到时按成功处理，
电梯正在运行或门正在动作时只继续等待，确认命令未生效后才重新下发。预约超时会先查询
当前机器人已有的 `QUEUED/APPLIED` 电梯任务并复用，避免网络延迟造成重复预约。释放电梯
不能仅以完成接口 HTTP 200 为依据，必须由完成响应或后续任务查询确认 `status=4`
才判定释放成功。状态查询失败按连续次数计数，中间任意一次完整状态查询成功都会将该失败
计数清零；控制命令的下发次数单独计数，状态接口恢复不会导致控制命令无限重发。
开门或关门阶段只要门尚未达到目标状态，程序就会继续下发对应控制指令并按上述策略重试，
不因当前 `doorStatus` 为未知、动作中、受阻或故障而提前结束。达到重试上限后，开门仍未变为
`doorStatus=3` 或关门仍未变为 `doorStatus=1` 才判定失败。

前往泊车点期间不访问电梯接口，只根据任务配置和泊车点距离选择绑定关系。小车确认到达
泊车点后，才首次查询电梯状态，并依次执行占用电梯、切换机器人模式、呼叫当前楼层、
等待到站和开门。

进梯目标到达后，调度程序继续使用本次行程的源楼层电梯编码关门并等待 `doorStatus=1`
（已关闭）、呼叫目标楼层并等待电梯到站、开门并等待 `doorStatus=3`，然后调用
`std_srvs/Trigger` 服务 `/out_elevator/trigger`。服务返回 `success=true` 后，程序释放本次
电梯资源并导入目标 `mapId` 的定位与规划 PCD。随后流程进入
`elevatorWorkflowState=waiting_for_localization`，等待操作人员手动发布 `/initialpose`；只有
`radarLocalizationReady=true` 后才切换当前地图，并把目标楼层的卸货点或装货点发送给导航。
等待超过 `lio_localization_wait_timeout_sec`（默认 120 秒）或定位失败时，电梯运输任务失败并
保持停车。自动电梯流程不需要平台发送
`/task/continue`；该指令仅用于装货完成、卸货完成和电梯功能禁用时的人工换层流程。

### 5.3.1 设置当前任务 ID

Topic:

`rg/cloud/deviceCtrl/{devCode}/task/setId`

Payload:

```json
{
  "token": "<JWT>",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001"
}
```

响应 Topic:

`rg/cloud/deviceCtrl/{devCode}/task/setId/reply`

该接口保留 `token + projectId + taskId` 入参格式，其中三个字段均为必填。收到请求后程序使用该 Token
从文件服务器只下载并重新加载该项目的 `project_index.json`，不会下载任何地图文件。索引下载后，程序会
识别本地已登记的地图，并恢复这些地图对应的点位、区域和路网到运行时存储，不再检查地图文件完整性。
索引下载和解析成功后，
才会在本地设置并持久化当前 `projectId + taskId`；该 Token 同时缓存供后续文件服务器和电梯请求共用。
Token 还会覆盖保存到 `<persist_state_dir>/platform_token`，节点重启后自动恢复；再次调用本接口或
其他携带 Token 的文件服务器 MQTT 接口时，会以新 Token 覆盖旧值。
回复在下载流程结束后发送，`result=success` 表示项目索引下载、解析和任务 ID 设置均已成功。
任务处于 `planning`、`running` 或 `paused` 状态时禁止修改当前任务。需要服务器数据时，先单独调用
`/map/downloadSelected`。

设置成功后同时持久化到：

```text
<persist_state_dir>/active_task.json
```

文件记录 `projectId` 和 `taskId`，程序重启时自动恢复。装货点、卸货点、泊车点和循环次数等完整任务配置
来自本地 `project_index.json`。调用 `/task/setId` 会自动刷新项目索引；地图仍需按需调用
`/map/downloadSelected` 下载，之后再调用 `/task/start`。调度程序会按 `projectId + taskId` 从本地索引
加载完整配置，并直接生成第一个装货点目标发送给导航。
找不到任务配置或点位失效时，启动回复的 `message` 返回具体失败原因。

项目索引中的任务配置兼容两种持久化字段：本地字段 `loadingPointId/unloadingTargets`，以及文件服务器
项目字段 `loadingPoints/unloadingPoints`。下载其他设备上传的项目后，调度程序会读取数组中的装货点、
卸货点和次数，恢复成当前可重复执行任务。

### 5.4 开始任务

对应 SL-LinkA：

- `MSG_ID_TASK_COMMAND`
- `TASK_CMD_START`

Topic:

`rg/cloud/deviceCtrl/{devCode}/task/start`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001"
}
```

### 5.4.1 人工继续任务

Topic：`rg/cloud/deviceCtrl/{devCode}/task/continue`

`task/start` 和 `task/continue` 支持应用提供 `requestId`。同一设备、同一指令的重投须复用原 ID。板端在调度前持久记录设备、请求 ID、动作、项目和任务，完成后记录回执。即使板端重启，重投也会返回已经记录的回执。同一个 ID 用在其他动作、项目或任务会被拒绝。若重启时仅有请求记录、尚无结果，板端提示刷新车辆状态并等待人工核对。未提供请求 ID 的旧客户端无法使用跨重启去重。

继续任务必须携带用户点击时从车辆状态 `reported.taskContinueToken` 读取的令牌。令牌与本次启动后的任务执行和当前等待阶段关联，同一令牌仅能占用一次。车辆转入下一阶段、再次进入同名等待阶段或重启后，旧令牌都会失效，即使请求 ID 不同。应用收到阶段变化或缺少令牌的提示时应刷新车辆状态，由操作员重新确认。

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "taskContinueToken": "<本次车辆状态中的令牌>",
  "requestId": "<本次指令的唯一 ID>"
}
```

仅在 `loading`、`unloading` 或 `parking` 等待状态下接受。泊车点等待状态继续时会先同步目标楼层地图至雷达，地图同步失败则保持等待且不会驱动车辆。
任务一旦收到 `/task/stop`，本次执行立即结束，后续 `/task/continue` 不再有效。

### 5.4.2 释放电梯

请求 Topic：

`rg/cloud/deviceCtrl/{devCode}/elevator/release`

Payload：

```json
{}
```

回复 Topic：

`rg/cloud/deviceCtrl/{devCode}/elevator/release/reply`

成功示例：

```json
{
  "result": "success",
  "message": "elevator released by MQTT command",
  "elevatorTaskId": 1001,
  "released": true,
  "taskStopped": true,
  "timestamp": "1789000000000"
}
```

收到请求后，调度程序先取消当前电梯流程，确保后台线程不再发送呼梯、开关门等控制，
再调用平台 `PUT /elevatorTasks/{id}/complete`。完成接口沿用电梯客户端的最多 5 次、
间隔 10 秒重试，并且必须确认任务 `status=4` 才返回成功。释放失败时保留
`elevatorTaskId`，允许再次请求。只要存在活动电梯流程，接口会立即向导航发布 `/stop=3`、
切换为手动控制、向底盘发送停车并关闭任务驱动，随后清理运输阶段，将任务置为
`taskState=stopped`，停止原因为 `manual_elevator_release`；这些停车动作不等待平台释放请求完成。
回复中的 `taskStopped` 表示本次是否同步停止了任务。当前没有活动电梯流程时按幂等成功返回，
不会停止普通任务，`elevatorTaskId=0`，消息为 `no active elevator task`。

### 两层仿真电梯控制

设备状态的 `reported.simulatedElevatorDeviceCode` 上报仿真电梯编码。APP 的地图定点和任务向导将该编码加入项目电梯列表。

请求主题为 `rg/cloud/deviceCtrl/{devCode}/elevator/control`，回复主题在其末尾追加 `/reply`。

```json
{"requestId":"<UUID>","action":"call","floor":2}
```

可用动作包括 `status`、`manual`、`automatic`、`call`、`open` 和 `close`。只有 `call` 需要 `floor`，取值为 1 或 2。回复回传 `requestId`，并在 `elevatorControl` 中返回当前楼层、目标楼层、门状态、轿厢占用、故障和任务控制权。动作回复表示受理，随后查询获得到层或门到位反馈。

调度启动时默认为自动。切到手动后各动作独立执行，呼梯前须等门关到位。运输任务占用电梯时只允许查询，切回自动前须确认电梯已平层且轿厢空闲。

### 5.4.3 暂停任务

对应 SL-LinkA：

- `MSG_ID_TASK_COMMAND`
- `TASK_CMD_PAUSE`

Topic：`rg/cloud/deviceCtrl/{devCode}/task/pause`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "reason": "platform_pause"
}
```

仅运行中的任务可以暂停。暂停成功后调度程序向导航发布 `/stop=3`、向 `/handle_data`
发布 `1`（手动模式），同时向底盘发送零速并关闭任务驱动；
任务配置和当前进度保留，设备状态通过 `taskState=paused` 表示暂停。

### 5.5 停止任务

对应 SL-LinkA：

- `MSG_ID_TASK_COMMAND`
- `TASK_CMD_STOP`

Topic:

`rg/cloud/deviceCtrl/{devCode}/task/stop`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "reason": "platform_stop"
}
```

循环运输任务收到停止指令后立即向导航发布 `/stop=3`、向 `/handle_data` 发布 `1`
（手动模式），向底盘发送零速并关闭任务驱动，清除当前运输流程，
小车停在原地且不会返回装货点，也不会继续发送任何业务目标点。任务状态立即变为 `stopped`，本次任务记录写入结束时间和停止原因。

### 5.5.1 任务执行记录

每次真正开始任务时生成独立的 `executionId` 并立即创建一条记录。任务状态变化时按
`executionId` 更新本次执行的同一条记录，不追加重复行；进入最终状态时继续更新该记录的结束时间、
最终状态和原因。同一个 `taskId` 可以执行多次，每次执行形成一条独立记录。

记录文件：

```text
TileCarrier/temp/tile_scheduler_state/projects/<projectId>/task_logs/task_execution_history.jsonl
```

最终状态包括：

- `completed`：正常完成。
- `manual_stopped`：平台手动停止，循环运输任务返回装货点后落盘。
- `emergency_stopped`：软件急停。
- `failed`：执行期间发生错误。
- `interrupted`：程序正常退出时任务仍未结束。

每条记录包含 `projectId`、`taskId`、`executionId`、地图 ID、开始时间、结束时间、当前任务状态、
最终状态、结束原因、完成进度和当前点位。运行中的记录 `endTime=0`、`finalStatus=""`；
`taskState` 会随 `transporting/returning_to_loading/loading/unloading/parking/paused/stopped/completed/error` 等状态变化而更新。配置项：

```yaml
task_execution_log_enabled: true
task_execution_log_file_name: task_execution_history.jsonl
```

任务执行日志查询 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/task/log/list
```

请求只需要 `projectId`：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2"
}
```

响应 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/task/log/list/reply
```

响应示例：

```json
{
  "result": "success",
  "message": "ok",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "count": 1,
  "records": [
    {
      "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
      "taskId": "task_001",
      "executionId": "task_001_1780000000000_0",
      "mapId": "map_001",
      "finalMapId": "map_001",
      "startTime": 1780000000000,
      "endTime": 1780000060000,
      "durationMs": 60000,
      "taskState": "completed",
      "finalStatus": "completed",
      "reason": "",
      "progressPercent": 100.0,
      "currentPointId": "loading_01",
      "currentUnloadingPointId": "unloading_01"
    }
  ],
  "timestamp": "1780000061000"
}
```

项目尚未产生任务执行日志时仍返回成功，`count=0` 且 `records=[]`。

### 5.6 路径规划

对应 SL-LinkA：

- `MSG_ID_PATH_PLAN_REQUEST`
- `PathPlanRequest`

Topic:

`rg/cloud/deviceCtrl/{devCode}/path/plan`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "taskId": "task_001",
  "mapId": "map_001",
  "selectedWorkRegionIds": ["work_region_1"],
  "regionRepeats": [1],
  "globalDirection": "x",
  "forceReplan": true
}
```

响应 Payload 示例：

```json
{
  "result": "success",
  "message": "planning_ok",
  "taskId": "task_001",
  "mapId": "map_001",
  "pathPointCount": 4901,
  "timestamp": "1783664442000"
}
```

#### 5.6.1 查询导航全局路径

TileCarrier 订阅并缓存 ROS 话题 `/move_base/GlobalPlanner/plan`（可通过
`mqtt_global_path_topic` 修改），MQTT 查询 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/global/get`

请求 Payload 可为空；`maxPoints` 可限制本次返回点数，且不会超过配置项
`mqtt_global_path_max_points`。路径过长时会等距抽样并保留首尾点。

```json
{
  "maxPoints": 500
}
```

响应 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/global/get/reply`

```json
{
  "result": "success",
  "message": "global_path_ready",
  "topic": "/move_base/GlobalPlanner/plan",
  "available": true,
  "frameId": "map",
  "pathStampNs": "1780000000000000000",
  "receivedAtNs": "1780000000100000000",
  "totalPointCount": 1200,
  "returnedPointCount": 500,
  "truncated": true,
  "points": [
    {"index": 0, "x": 1.2, "y": 2.3, "z": 0.0, "headingDeg": 45.0},
    {"index": 1199, "x": 8.6, "y": 9.1, "z": 0.0, "headingDeg": 90.0}
  ],
  "timestamp": "1780000000200"
}
```

导航尚未发布过路径时返回 `result=failed`、`message=global_path_not_available`、
`available=false` 和空的 `points`。已经收到规划消息但点数为 `0` 时返回
`result=failed`、`message=global_path_empty`、`available=true`，用于区分规划器尚未
发布与规划失败/无可用路径；此时仍返回规划消息中的实际 `frameId`。

#### 5.6.2 查询历史运行轨迹

TileCarrier 按 `nav_msgs/Path` 订阅并缓存 ROS 话题 `/moved_path`。MQTT 请求 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/moved/get`

```json
{
  "maxPoints": 2000
}
```

响应 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/moved/get/reply`

#### 5.6.3 查询间接引导点

TileCarrier 按 `sensor_msgs/PointCloud2` 订阅并缓存 ROS 话题 `/free_points`，读取
`x/y/z` 字段并转换为点位数组；没有 `z` 字段时按 `0` 返回。MQTT 请求 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/points/get`

```json
{
  "maxPoints": 500
}
```

响应 Topic：

`rg/cloud/deviceCtrl/{devCode}/path/points/get/reply`

两个接口使用相同的响应结构：

```json
{
  "result": "success",
  "message": "moved_path_ready",
  "sourceTopic": "/moved_path",
  "available": true,
  "frameId": "map",
  "pathStampNs": "1780000000000000000",
  "receivedAtNs": "1780000000100000000",
  "totalPointCount": 1200,
  "returnedPointCount": 500,
  "truncated": true,
  "points": [
    {"index": 0, "x": 1.2, "y": 2.3, "z": 0.0, "headingDeg": 45.0},
    {"index": 1199, "x": 8.6, "y": 9.1, "z": 0.0, "headingDeg": 90.0}
  ],
  "timestamp": "1780000000200"
}
```

`maxPoints` 可省略，且不会超过 `mqtt_auxiliary_path_max_points`，默认 `5000`。路径超过上限时等距抽样
并保留首尾点。尚未收到对应 ROS 数据时分别返回 `moved_path_not_available` 或
`path_points_not_available`；已收到但没有有效点时分别返回 `moved_path_empty` 或
`path_points_empty`，同时返回实际 `frameId` 和空的 `points`。

### 5.7 保存地图

对应 SL-LinkA：

- `MSG_ID_MAP_SAVE_REQUEST`

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/save`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "mapName": "地下车库一区",
  "floorId": "floor_b1",
  "floorName": "地下一层"
}
```

`projectId` 和 `floorId` 为 MQTT 保存地图的必填字段。`mapName` 未传时默认使用 `mapId`，
`floorName` 未传时默认使用 `floorId`。保存地图不需要 `token`。

收到请求后在后台严格按以下顺序执行：

1. 使用请求参数在本地保存本次地图。
2. 生成并保存该地图的本地预览图。

正常请求不会先返回 `accepted`。本地保存完成后通过 `/map/save/reply` 返回最终结果。保存流程不会访问
文件服务器；需要上传时单独调用 `/map/upload`。保存流程执行期间拒绝其他项目上传、下载及地图保存请求。

调度先冻结 Super-LIO 点云和累积栅格，只使用与冻结服务返回时间戳完全一致的 `/map`。每次保存都重新生成两份 PCD，并把栅格、元数据和预览图一起写入暂存目录。文件准备完成后原子发布地图目录，原有地图的文件布局和上传接口沿用现有协议。

若同一地图目录已有旧版，替换成功后会把旧版留在板端状态目录的 `map_save_history/`，供现场回溯。暂存数据和历史版本都位于项目上传目录之外。保存期间允许在原有会话中重试，地图文件准备失败时保留上一版。板端状态盘需支持 Linux 目录原子交换。地图清单继续登记在 `map_registry.json`，重启时可从已发布的本地地图元数据补回未落盘的登记项。

保存成功时还会在 `projects/<projectId>/map_states/<mapId>/` 生成两份 PCD、`preview_raw.jpg`、
`preview_overlay.jpg`、`preview_thumbnail.jpg` 和 `map_metadata.json`。前两张图分别为原始栅格
预览和叠层预览，最长边默认 `640` 像素；`preview_thumbnail.jpg` 等比例缩放并居中填充为
严格 `128x128`。描述文件包含 `projectId`、`mapId`、`mapName`、楼层信息、首次创建时间
`createdAt`、地图对齐角和缩略图文件名。同一 `mapId` 重复保存时保留原 `createdAt`。
保存地图只写本地文件，不上传 `project_index.json` 或任何地图文件，也不调用文件服务器接口。

成功响应示例：

```json
{
  "result": "success",
  "message": "map_saved",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "step": "save_map"
}
```

### 5.8 查询本地地图列表

Topic：

`rg/cloud/deviceCtrl/{devCode}/map/list`

请求：

```json
{
  "projectId": "project_001"
}
```

响应不返回 PCD 路径或大预览图，但会返回创建时间和 `128x128` JPEG 缩略图的 Base64：

```json
{
  "result": "success",
  "message": "local_maps_ready",
  "projectId": "project_001",
  "count": 1,
  "maps": [
    {
      "mapId": "map_001",
      "mapName": "B1",
      "floorId": "floor_b1",
      "floorName": "地下一层",
      "createdAt": "1780000000000",
      "thumbnailAvailable": true,
      "thumbnailWidth": 128,
      "thumbnailHeight": 128,
      "thumbnailEncoding": "base64",
      "thumbnailBytes": 3210,
      "thumbnailBase64": "/9j/4AAQSk...",
      "alignmentYawAvailable": true,
      "alignmentYawDeg": 91.8732
    }
  ],
  "timestamp": "1780000000000"
}
```

### 5.9 删除地图

对应 SL-LinkA：

- `MSG_ID_MAP_DELETE_REQUEST`

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/delete`

Payload:

```json
{
  "token": "<JWT>",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "syncFileServer": false
}
```

删除会清理本地地图目录、地图注册、项目索引及关联区域、点位、路网和任务引用。
`syncFileServer` 未传时使用 `map_delete_sync_file_server_enabled`，默认 `false`，只执行本地删除且不需要 token。
若显式传 `syncFileServer=true`，会通过项目目录同步软删除服务器上的旧地图文件，此时 `token` 必填。
平台没有文件夹删除接口，因此服务器可能保留空的地图文件夹。

### 5.10 删除项目下全部本地地图

Topic：

`rg/cloud/deviceCtrl/{devCode}/map/deleteAll`

```json
{
  "projectId": "project_001"
}
```

该接口只删除本地数据，不操作文件服务器。每张地图均执行与 `/map/delete` 相同的级联清理，响应返回
成功删除数量和失败地图 ID。项目没有本地地图时也返回成功，`deletedCount=0`。

### 5.11 上传指定地图

Topic：

`rg/cloud/deviceCtrl/{devCode}/map/upload`

```json
{
  "token": "<JWT>",
  "projectId": "project_001",
  "mapId": "map_001",
  "sameNamePolicy": "replace"
}
```

程序校验本地地图存在后，仅上传
`projects/<projectId>/map_states/<mapId>/`，不会上传其他地图或 `project_index.json`。
平台保存降采样定位点云 `loc_<mapId>.pcd`。栅格、预览和元数据文件的远端名称以地图目录 ID 加下划线开头，例如 `map_001_map.yaml` 引用 `map_001_map.pgm`。单图和整项目上传结果的 `downloadFiles` 列出本地相对路径 `path`、平台文件名 `fileName`、`fileId`、`projectId`，地图文件另含 `mapId`。
`token`、`projectId`、`mapId` 必填，`sameNamePolicy` 默认 `replace`。上传完成后才通过
`/map/upload/reply` 返回最终结果，并向 `rg/cloud/deviceState/002/{devCode}/map/upload/result` 上报同一结果。

所有文件均使用 `Overwrite=true`。小于 10MB 的文件使用 `UploadFileToFolder` 直接上传；达到
10MB 的文件（通常为 PCD）自动使用 `InitChunkUpload`、`UploadChunk`、
`GetChunkUploadStatus`、`CompleteChunkUpload` 分片上传。默认分片大小 5MB，各 HTTP 步骤失败最多
尝试 3 次、间隔 2 秒。分片会话保存在
`<file_management_allowed_root>/.chunk_upload_sessions/`，网络中断或节点重启后会查询服务端已上传分片，
只补传缺失部分；`CompleteChunkUpload` 成功且返回 `fileId` 后才删除本地会话并回复上传成功。

### 5.11.1 选择性下载地图

Topic：

`rg/cloud/deviceCtrl/{devCode}/map/downloadSelected`

```json
{
  "token": "<JWT>",
  "projectId": "project_001",
  "mapIds": ["map_001", "map_002"],
  "includeProjectIndex": true
}
```

参数说明：

| 字段 | 必填 | 说明 |
|------|------|------|
| `token` | 是 | 文件服务器授权 token |
| `projectId` | 是 | 项目 ID |
| `mapIds` | 条件必填 | 需要下载的地图 ID 数组；`includeProjectIndex=false` 时至少包含一个 |
| `includeProjectIndex` | 否 | 是否同时下载并激活 `project_index.json`，默认 `false` |

选择下载和任务下载以 `map_states/<mapId>/` 为单位。已登记的地图整套复用，包括定位 PCD、栅格、元数据和预览。新地图先暂存校验，再整目录发布。整项目更新先校验索引中引用的地图，再原子交换项目目录并在 `map_save_history/` 保留上一版。已加载该项目定位时需先退出定位，避免运行中的旧点云和新栅格混用。

新上传的 MID-360 地图会在最后提交包含 SHA-256 的 `map_bundle.json`。下载发现清单和文件不一致时会拒绝发布。历史地图没有清单时检查核心资产、元数据身份和栅格可读性。地图历史目录所在分区默认在可用空间低于 2048 MiB 或 10% 时告警，设备状态字段为 `reported.mapHistoryDiskLow`。

下载完成后通过
`/map/downloadSelected/reply` 返回最终结果，而不是先返回 `accepted`。任务处于 `planning`、`running`
或 `paused` 状态时拒绝下载，防止覆盖任务正在使用的地图。

当 `includeProjectIndex=true` 时，程序会加载最新索引，并恢复所选地图对应的点位、区域和路网；
当其为 `false` 时，只下载并注册所选地图，保留已有本地索引。`mapIds=[]` 且
`includeProjectIndex=true` 可用于仅下载和激活 `project_index.json`；此时不下载地图文件，但会把索引中
本地已登记地图对应的点位、区域和路网恢复到运行时存储。

成功响应示例：

```json
{
  "result": "success",
  "message": "selected_maps_downloaded",
  "projectId": "project_001",
  "mapIds": "map_001,map_002",
  "mapCount": 2,
  "includeProjectIndex": true,
  "affectedFiles": 9,
  "timestamp": "1780000000000"
}
```

### App 建图与重定位会话

App 使用带 `requestId` 的请求关联业务回复。每次新建或重新建图使用新的 `sessionId`。MQTT 重发保留原请求 ID。

| 指令 | 关键参数 | 完成条件 |
|------|----------|----------|
| `radar/mode/mapping` | `projectId`、`mapId`、`floorId`、`sessionId` | 重启 Super-LIO 建图和二维栅格节点。点云和栅格从零开始，已保存地图文件保留。 |
| `map/preview` | `projectId`、`mapId=LIVE_MAP`、`sessionId` | 返回属于本次建图的有效栅格，回复带相同 `sessionId`。传已保存的 `mapId` 可以预览对应栅格。预览不切换活动地图。 |

Super-LIO 初始配准结束后，调度按相同 ROS 时间戳配对位姿和配准诊断。默认连续 5 帧通过残差、内点、有效对应点、协方差和收敛检查后才设置 `radarLocalizationReady`。连续坏帧、诊断中断、非有限更新或位姿跳变会撤销放行。板端复用 `radarLocalizationMessage` 上报 `registration_*` 原因。初始配准的迭代次数和耗时见 `/super_lio/registration_diagnostics` 的 `super_lio_initial_registration` 项。
| `map/save` | 原地图参数和 `sessionId` | 冻结点云与栅格后保存，成功时停止建图节点。保存失败保留当前会话供重试。 |
| `radar/mode/idle` | `sessionId` | 取消指定建图会话，停止建图节点。 |
| `map/importToRadar` | `projectId`、`mapId`、新的 `sessionId` | 加载定位图和规划图，回报 `map_loaded` 和车端实际使用的 `sessionId`。已加载的同版本地图可以复用现有会话。 |
| `radar/mode/localization` | 已加载地图的 `projectId`、`mapId`、`sessionId` | 进入 `waiting_for_initial_pose`。使用 `armed=false` 取消选点，回到 `map_loaded`。 |
| `radar/relocalization` | `sessionId`、`hasInitialPose=true`、`x`、`y`、`headingDeg` | 回复确认位姿已受理。以状态上报中对应的 `localizationAttemptId` 和 `radarLocalizationReady` 判断匹配结果。 |

车端通过 `mappingProjectId`、`mappingFloorId`、`mappingMapId` 和 `mappingSessionId` 上报当前建图会话，通过 `localizationProjectId`、`localizationMapId` 和 `localizationSessionId` 上报定位地图。加载期间和等待人工选点期间不启动匹配计时。调度首页设备和楼层选择只保存 App 的查看范围。

### 5.12 导入地图到雷达

对应 SL-LinkA：

- `MSG_ID_MAP_IMPORT_TO_RADAR_REQUEST`

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/importToRadar`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001"
}
```

导入时先确认定位点云和二维地图来源，再停止
`super_lio_node` 并启动 `relocation_node`。定位 PCD 通过 `/lio/set_loc_map` 加载，`/pcd2pgm/get_pgm` 优先加载保存的 PGM/YAML，旧图可从规划 PCD 生成栅格，发布到 `/map`。地图加载完成后进入
`waiting_for_initial_pose` 状态，程序不会自动计算或填充 `/initialpose`。定位点云缺失、无可用二维地图来源
或服务调用失败都会返回失败。

调用方也可以在导入请求中手动传入明确的初始位姿，调度程序只负责将该值转发到
`/initialpose`：

```json
{
  "projectId": "project_001",
  "mapId": "map_001",
  "initialPose": {"x": 1.2, "y": 3.4, "headingDeg": 90.0}
}
```

未传 `initialPose` 时不会发布 `/initialpose`，需要操作人员通过 RViz 或其他上位机手动输入。
人工给出的初始位置和朝向应接近车辆真实位姿，现场建议将位置误差控制在约 `2 m` 范围内。
收到手动 `/initialpose` 后进入定位中状态，首次收到新的 `/lio/odom` 即聚合为定位成功；默认
30 秒没有新里程计则聚合为 `localization_timeout`。Super-LIO 在输出 `/lio/odom` 的同一处理
周期发布 `map -> odom` 和 `odom -> base_laser_link` TF；`/lio/path` 仅在轨迹点移动超过约
`0.1 m` 时发布，因此不将 `/lio/path` 作为静止状态下定位成功的必要条件。

### 5.10 清除 LIVE_MAP 缓存

对应 SL-LinkA：

- `MSG_ID_LIVE_MAP_CACHE_CLEAR_REQUEST`

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/clearLive`

Payload：`{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2"}`

```json
{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2"}
```

### 5.10.1 设置当前楼层

根据项目和已保存地图设置车辆当前楼层。调度程序从地图元数据读取 `floorId`，将该地图的
定位 PCD 和规划 PCD 导入 Super-LIO 并切换到定位模式，然后等待操作人员手动提供
`/initialpose`。只有 `radarLocalizationReady=true` 后才更新设备状态中的 `projectId`、
`mapId` 和 `currentFloorId`，并发送最终 MQTT 回复。

Topic:

`rg/cloud/deviceCtrl/{devCode}/floor/setCurrent`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_floor_2",
  "floorId": "floor_2"
}
```

响应 Topic:

`rg/cloud/deviceCtrl/{devCode}/floor/setCurrent/reply`

成功响应：

```json
{
  "result": "success",
  "message": "ok",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_floor_2",
  "floorId": "floor_2",
  "localizationReady": true,
  "timestamp": "1783664442000"
}
```

请求由后台线程执行，不阻塞后续 `/radar/relocalization` MQTT 指令。等待期间不会提前发送
成功回复，可通过设备状态中的 `radarLocalizationMessage=waiting_for_initial_pose` 或
`localization_running` 查看进度。超过 `lio_localization_wait_timeout_sec`（默认 120 秒）仍未
定位成功时回复失败，`localizationReady=false`。

`projectId`、`mapId` 和 `floorId` 均为必填字段。`projectId` 必须与 MQTT Topic 中的
项目一致，`floorId` 必须与该 `mapId` 保存时绑定的楼层一致，且地图必须具有有效的定位 PCD
和规划 PCD 文件。`LIVE_MAP` 不能用于设置当前楼层；任务处于规划、运行或暂停状态时拒绝
手动设置楼层，避免与任务内的跨楼层定位流程冲突。

### 5.10.2 雷达单次控制接口

以下接口供 APP 手动单次调用，Payload 均为空 JSON：

```json
{}
```

| 操作 | 请求 Topic | 回复 Topic | 雷达 ROS 动作 |
|---|---|---|---|
| 清除雷达地图 | `rg/cloud/deviceCtrl/{devCode}/radar/map/clear` | `rg/cloud/deviceCtrl/{devCode}/radar/map/clear/reply` | 暂不执行地图操作，只回复 `executed=false` |
| 同步雷达地图 | `rg/cloud/deviceCtrl/{devCode}/radar/map/sync` | `rg/cloud/deviceCtrl/{devCode}/radar/map/sync/reply` | 暂不执行地图操作，只回复 `executed=false` |
| 进入建图模式 | `rg/cloud/deviceCtrl/{devCode}/radar/mode/mapping` | `rg/cloud/deviceCtrl/{devCode}/radar/mode/mapping/reply` | 停止 `relocation_node`，启动 `super_lio_node` |
| 进入定位模式 | `rg/cloud/deviceCtrl/{devCode}/radar/mode/localization` | `rg/cloud/deviceCtrl/{devCode}/radar/mode/localization/reply` | 停止 `super_lio_node`，启动 `relocation_node` |
| 发起重定位 | `rg/cloud/deviceCtrl/{devCode}/radar/relocalization` | `rg/cloud/deviceCtrl/{devCode}/radar/relocalization/reply` | 发布一次 `geometry_msgs/PoseWithCovarianceStamped` 到 `/initialpose` |

地图切换或设置楼层时，程序通过模式管理器启动 `relocation_node`，再加载定位 PCD 和规划 PCD。

重定位请求必须携带操作人员输入的初值，程序不会使用当前 `/lio/odom` 或其他点位自动填充：

```json
{"hasInitialPose":true,"x":1.2,"y":3.4,"headingDeg":90.0}
```

清除和同步请求当前不会检查雷达 ROS Topic，也不会发布任何消息，固定回复：

```json
{
  "result": "success",
  "message": "disabled_no_action",
  "executed": false,
  "timestamp": "1780000000000"
}
```

新建地图时可直接调用“进入建图模式”；加载历史地图后调用“进入定位模式”。清除和同步接口
当前仅用于兼容上位机，不参与业务流程。

### 5.10.3 兼容同步雷达地图接口

该兼容接口当前保留 Topic，但暂不向雷达 ROS 节点发送任何操作。

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/sync`

Payload:

```json
{}
```

响应 Topic:

`rg/cloud/deviceCtrl/{devCode}/map/sync/reply`

固定返回：

```json
{"result":"success","message":"disabled_no_action","executed":false}
```

### 5.11 清除雷达地图缓存（兼容接口）

该接口当前不执行清图、模式切换或其他操作，只固定回复
`{"result":"success","message":"disabled_no_action","executed":false}`。

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/clearRadar`

Payload:

```json
{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2"}
```

### 5.12 请求地图预览

对应 SL-LinkA：

- `MSG_ID_MAP_PREVIEW_REQUEST`

Topic:

`rg/cloud/deviceCtrl/{devCode}/map/preview`

Payload:

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "format": "jpg",
  "maxEdge": 640,
  "includeOverlay": true
}
```

响应主题：

```text
rg/cloud/deviceCtrl/{devCode}/map/preview/reply
```

成功响应：

```json
{
  "result": "success",
  "message": "preview_ready",
  "frameId": "map",
  "sourceWidth": 1280,
  "sourceHeight": 960,
  "width": 640,
  "height": 480,
  "resolution": 0.05,
  "origin": {"x": -12.4, "y": -8.1, "headingDeg": 0.0},
  "previewScaleX": 0.5,
  "previewScaleY": 0.5,
  "metersPerPreviewPixelX": 0.1,
  "metersPerPreviewPixelY": 0.1,
  "robotPose": {
    "available": true,
    "x": 2.35,
    "y": -1.42,
    "headingDeg": 87.6
  },
  "format": "jpg",
  "imageBytes": 32768,
  "imageEncoding": "base64",
  "imageBase64": "/9j/4AAQSkZJRgABAQ...",
  "timestamp": "1783664442000"
}
```

`imageBase64` 是编码后 JPG/PNG 文件字节的标准 Base64，可直接解码保存或显示。Base64
载荷通常比原图片增加约三分之一，客户端应优先使用 `maxEdge` 控制响应大小。
当 `includeOverlay=true` 时，预览图会绘制当前地图的路网、工作区、障碍区、擦除区、
裁剪区、减速区、单向通行区，以及启用的装货点、卸货点和泊车点；路网多边形内保留原始
地图并使用半透明蓝色填充与蓝色边框，路网外保持原始栅格地图正常显示，工作区使用绿色
边框。点位按当前 `projectId + mapId` 过滤，装货点显示为绿色 `L`，卸货点显示为橙色 `U`，
泊车点显示为蓝色 `P`。
`sourceWidth/sourceHeight` 是原始栅格尺寸，`width/height` 是预览图尺寸；
`previewScaleX/Y` 分别等于预览尺寸除以原始栅格尺寸，
`metersPerPreviewPixelX/Y = resolution / previewScaleX/Y`。
`robotPose` 是请求时最新的 `/lio/odom` 位置和车头角度；尚未收到里程计时
`available=false`，其余数值仅为占位值。TileCarrier 当前不裁剪、不旋转地图，
地图坐标 `(x,y)` 对应预览像素可按以下方式计算：

```text
pixelX = (x - origin.x) / resolution * previewScaleX
pixelY = (sourceHeight - 1 - (y - origin.y) / resolution) * previewScaleY
```

请求未提供 `mapId` 时，优先使用当前任务或 `/floor/setCurrent` 设置的当前地图，并按该
`projectId + mapId` 查询和绘制区域、路网；尚未设置当前地图或当前地图不属于请求项目时，
回退到 `LIVE_MAP`。显式提供 `mapId` 时严格使用指定地图，响应中的 `mapId` 返回实际加载的地图。

调度程序尚未收到 `/map` 时返回 `message=map_not_ready`，图片尺寸、`imageBytes`
均为 0，`imageBase64` 为空字符串。

### 5.13 文件管理接口

启用 `file_management_enabled` 后，TileCarrier 可通过 MQTT 指令调用数字建造平台文件管理 HTTP 接口。
HTTP Base URL 和上传目录配置见 `config/scheduler_cpp.yaml`。所有 `/file/*`、`/project/upload`、
`/project/download` 请求必须在 Payload 中携带 `token`。调度程序不会自动获取 token，
但会持久化最近一次请求携带的 Token，并将其转换为 `Authorization: <token>`。文件操作本身
仍要求显式携带 Token；缺少 token 时返回
`result=failed, message=token is required`；MQTT 流量日志会将该字段脱敏。

#### 5.13.1 创建文件夹

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/folder/create
```

请求：

```json
{
  "token": "<JWT>",
  "projectId": "8a7d6f5b-1234-5678-9abc-def012345678",
  "parentId": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "name": "二层施工资料",
  "code": "floor-2-docs",
  "orderNum": 10
}
```

调用平台 `POST /api/app/AddFileFolder`，调度程序固定发送 `type=3`。`parentId`
为空时创建项目根文件夹，非空时在指定父文件夹下创建子文件夹。创建多级目录时按父级到子级依次调用，
平台成功响应的顶层 `data` 就是新建文件夹 ID。调度程序直接使用该 ID 作为下一层的 `parentId`，
无需再次查询目录树来确认新文件夹。MQTT 回复示例：

```json
{
  "result": "success",
  "message": "操作成功",
  "httpStatus": 200,
  "folderId": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "affectedCount": 0,
  "platformResponse": {
    "code": 0,
    "message": "操作成功",
    "data": "9b1b1831-1958-4f2b-bf45-30174d808661"
  },
  "timestamp": "1788400000000"
}
```

#### 5.13.2 查询项目文件夹树（包含文件）

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/folder/tree
```

请求：

```json
{
  "token": "<JWT>",
  "projectId": "8a7d6f5b-1234-5678-9abc-def012345678"
}
```

调用平台 `POST /api/app/GetAllFileFloderTreeList`。平台返回嵌套的文件夹和文件节点，完整结果位于
回复的 `platformResponse`。当前生产服务实际使用 `platformResponse.data` 保存节点数组，文件夹主键
使用节点的 `key`；若后续平台按 Swagger 返回 `result/id`，客户端也应兼容这两组字段。

#### 5.13.3 查询指定文件夹的文件列表

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/folder/list
```

请求：

```json
{
  "token": "<JWT>",
  "projectId": "8a7d6f5b-1234-5678-9abc-def012345678",
  "regionId": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "pageIndex": 1,
  "pageSize": 20,
  "fileFullName": "地图"
}
```

调用平台 `POST /api/app/GetFileListByFloder`。`projectId` 和 `regionId` 必填；`fileFullName`
可为空，`pageSize` 在调度程序中限制为 `1..200`。

#### 5.13.4 在线获取文件内容或缩略图

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/content
```

请求：

```json
{
  "token": "<JWT>",
  "code": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "isThumbnail": true
}
```

调用平台 `GET /api/app/file/{code}/{isThumbnail}`。回复包含 `contentType`、`contentBytes`、
`contentEncoding=base64` 和 `contentBase64`。Android 可将 Base64 解码后按 `contentType` 显示；
大文件建议使用下载 URL 接口，避免 MQTT Base64 载荷过大。

#### 5.13.5 获取文件下载 URL

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/download/url
```

请求：

```json
{
  "token": "<JWT>",
  "fileId": "9b1b1831-1958-4f2b-bf45-30174d808661"
}
```

调用平台 `POST /api/app/GetFileDownloadUrl`，将 `fileId` 作为平台 DTO 的 `id`。当前生产环境该接口
可能返回 `code=-1`；新客户端应优先调用 `/file/folder/list`，直接使用文件节点中的 `downloadUrl`。

#### 5.13.6 查询旧版项目文档树（兼容接口）

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/tree
```

请求：

```json
{
  "token": "<JWT>",
  "projectId": "8a7d6f5b-1234-5678-9abc-def012345678",
  "parentId": "9b1b1831-1958-4f2b-bf45-30174d808661"
}
```

`projectId` 为空时向平台发送 `null`。`parentId` 可选；为空时查询项目完整目录树，非空时只查询该父文件夹下的目录和文件。响应主题为原请求主题加 `/reply`，`platformResponse` 保存平台完整响应。

TileCarrier 的上传和下载流程会把 `code=tilecarrier-project-root` 的小车根文件夹 ID 持久缓存到
`<file_management_allowed_root>/.file_management_folder_cache/`。后续优先把缓存 ID 作为 `parentId`
查询局部目录；缓存查询或相关目录操作失败时，自动执行一次完整目录树查询并更新缓存。

该兼容指令调用旧接口 `POST /api/app/GetAllFileDocumentTree`，调度程序使用 Payload 中的 token 并携带
`Authorization: <token>`。文件服务器后端必须同时关闭该接口的匿名访问。新客户端应优先使用
`/file/folder/tree`。

#### 5.13.7 上传本地文件

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/upload
```

请求：

```json
{
  "token": "<JWT>",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "filePath": "temp/path_preview/latest.jpg",
  "regionId": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "sameNamePolicy": "replace"
}
```

`filePath` 必须是 `file_management_allowed_root` 目录内已经存在的普通文件。上传成功后，回复中的
`fileId` 是平台 `FileMain.Id`。当前生产环境 `/GetFileDownloadUrl` 可能不可用，因此
`downloadUrlReady=false` 不表示上传失败；客户端应查询 `/file/folder/list` 并使用节点中的
`downloadUrl`。

`sameNamePolicy` 仅为兼容旧请求保留，当前上传统一向 `UploadFileToFolder` 传递
`Overwrite=true`，由服务器直接覆盖同名文件。程序不再提前调用 `GetFileListByFloder`
查询同名文件，也不再在上传成功后软删除同名旧记录。

#### 5.13.8 软删除平台文件

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/file/delete
```

请求：

```json
{
  "token": "<JWT>",
  "fileId": "9b1b1831-1958-4f2b-bf45-30174d808661"
}
```

#### 5.13.9 Token 获取方式

Token 由 APP/平台登录流程取得，并放入每条文件操作的 Payload。TileCarrier 不调用
`GetAuthToken`，也不会把 token 写入配置文件；最近一次 Token 保存在权限为 `0600` 的
`<persist_state_dir>/platform_token` 中，用于节点重启后的任务和电梯操作备用。

统一回复示例：

```json
{
  "result": "success",
  "message": "上传成功",
  "httpStatus": 200,
  "fileId": "9b1b1831-1958-4f2b-bf45-30174d808661",
  "platformResponse": {
    "success": true,
    "code": 200,
    "message": "上传成功",
    "result": "9b1b1831-1958-4f2b-bf45-30174d808661"
  },
  "timestamp": "1782365617370"
}
```

### 5.14 请求路径预览

对应 SL-LinkA：

- `MSG_ID_PATH_PLAN_RESPONSE.preview_image`

Topic:

`rg/cloud/deviceCtrl/{devCode}/path/preview`

Payload:

```json
{
  "taskId": "task_001",
  "mapId": "map_001",
  "format": "jpg",
  "maxEdge": 640,
  "includeOverlay": true
}
```

响应主题为 `/path/preview/reply`，响应图片字段与地图预览一致：`imageBytes`、
`imageEncoding=base64` 和 `imageBase64`。

#### 5.14.1 请求任务结果图

对应 SL-LinkA：

- `MSG_ID_TASK_RESULT_REQUEST`
- `MSG_ID_TASK_RESULT_RESPONSE.image_data`

请求主题：

```text
rg/cloud/deviceCtrl/{devCode}/task/result
```

请求：

```json
{
  "taskId": "task_001",
  "mapId": "map_001",
  "format": "jpg",
  "maxEdge": 640,
  "includeOverlay": true
}
```

响应主题：

```text
rg/cloud/deviceCtrl/{devCode}/task/result/reply
```

响应包含 `taskId`、`mapId`、`allCompleted`、图片尺寸、格式、原始图片字节数和
`imageBase64`。尚无任务路径或地图未就绪时，返回 `task_result_image_not_ready`，
且 `imageBase64` 为空字符串。

### 5.15 底盘辅助控制

以下指令由 TileCarrier 直接写入 PLC Modbus TCP，不经过独立底盘驱动包。回复中的 `result=success` 表示参数有效且命令已进入 Modbus 发送状态；`chassisConnected` 表示回复时 PLC 是否在线。

#### 5.15.1 照明控制

Topic：`rg/cloud/deviceCtrl/{devCode}/control/lighting`

```json
{
  "command": 1
}
```

`command` 单寄存器写入 `D811`：`0` 关闭、`1` 前照明近光灯、`2` 前照明远光灯。
PLC 实际照明状态由 `D846` 返回到设备状态的 `lightingStatus`。
旧的 `/control/indicator`、`/chassis/alarm` 声光报警接口不再支持。

#### 5.15.2 故障复位

Topic：`rg/cloud/deviceCtrl/{devCode}/control/faultReset`

```json
{}
```

每收到一次指令，程序先向 `D809` 写入一次 `1`，保持1秒后再写入一次 `0`，完成一次
复位流程。保持期间 Modbus 状态轮询和运动控制不会被阻塞。`D809=0` 写入成功后才清除
待处理命令；随后持续检查状态区 `D848`，确认设备急停异常恢复为 `0` 后清除软件急停锁存，但任务继续
保持 `stopped`，不会自动恢复运动。`D809=1` 在2秒有效期内未能写入则丢弃。原
`rg/cloud/deviceCtrl/{devCode}/chassis/faultReset` Topic 继续支持相同语义。

#### 5.15.3 油缸控制

手动控制 Topic：`rg/cloud/deviceCtrl/{devCode}/control/cylinder`

上升（伸出）：

```json
{
  "command": "up"
}
```

下降（缩回）：

```json
{
  "command": "down"
}
```

主动停止也可发送：

```json
{
  "command": "stop"
}
```

按住上升或下降期间，客户端应以不低于 `2Hz` 的频率重复发送对应指令。程序以 `5Hz`
向 `D810` 写入当前命令；超过 `1s` 没有收到新油缸指令时自动写入 `0` 停止，超过 `2s`
后停止写 D810。字符串
`up/down/stop` 分别对应数值 `1/2/0`，也可直接发送数值。原
`rg/cloud/deviceCtrl/{devCode}/chassis/cylinder` Topic 继续支持相同语义。

#### 5.15.4 制动位置

Topic：`rg/cloud/deviceCtrl/{devCode}/chassis/brake`

```json
{
  "position": 12.5
}
```

位置写入 `40013`，编码为 `position × chassis_modbus_brake_scale`。结果必须处于有符号 16 位正数范围，否则拒绝该指令。

统一回复示例：

```json
{
  "result": "success",
  "message": "accepted",
  "chassisConnected": true,
  "timestamp": "1782365617370"
}
```

#### 5.15.5 紧急停车

MQTT Topic：

```text
rg/cloud/deviceCtrl/{devCode}/chassis/emergencyStop
```

触发急停：

```json
{}
```

调度程序立即执行：

1. 向导航 `/stop` 发布 `std_msgs/Int8`，`data=3`。
2. 向 PLC `D818` 单寄存器写入 `1`；首次失败后最多再重试2次，总计最多3次，成功后停止重复写。
3. 将底盘目标速度和转向归零。
4. 禁止底盘继续接受任务 `/cmd_vel` 和手动摇杆命令。
5. 当前任务进入 `stopped`，`taskReason=emergency_stop`。

该接口只有触发操作，不接受 `active=false`，也不会向 `D818` 写入 `0`。急停触发后，
当前进程内保持锁存，任务和手动控制均不能恢复。

> MQTT 急停依赖网络、broker 和应用程序，不能替代硬接线急停、安全继电器或 PLC
> 安全回路。它属于远程软件停车功能，不应作为唯一的人身安全保护措施。

#### 5.15.6 导航最大速度

MQTT Topic：

```text
rg/cloud/deviceCtrl/{devCode}/navigation/maxSpeed
```

Payload：

```json
{
  "maxSpeed": 0.8
}
```

接受后调度程序向 `/max_speed` 发布 latched `std_msgs/Float32`，单位 m/s。允许范围为 `(0, navigation_max_speed_limit_mps]`，默认上限 `3.0m/s`；启动时会自动发布配置项 `navigation_max_speed_mps`。

### 5.16 任务点位管理

点位使用未经旋转的原始 `map` 坐标，按 `projectId + mapId` 归属地图，并持久化保存到 `persist_state_dir/task_points.json`。`pointId` 在项目内唯一，相同项目下同一 ID 再次提交表示更新。建图尚未保存时 `mapId` 使用 `LIVE_MAP`；保存地图后，临时点位会自动迁移到正式 `mapId`，但保存地图流程不会更新项目索引。清除实时地图缓存时会同步删除临时点位。

支持的点位类型：

| `type` | 含义 |
|---|---|
| `loading` | 装货点 |
| `unloading` | 卸货点 |
| `parking` | 泊车点 |
| `elevator` | 电梯内目标点 |

中文类型名称也可作为输入，保存时统一转换为上述英文编码。

泊车点通过 `elevatorPointId` 关联同项目内的电梯点；实际电梯编码保存在电梯点的
`elevatorDeviceCode`。任务未直接配置电梯编码时，调度程序按“泊车点 -> 电梯点 ->
电梯编码”解析。任务的 `enterGoal` 未配置时，使用关联电梯点作为 `/in_elevator/goal`
的进入目标；出电梯不发送坐标目标，而调用 `/out_elevator/trigger`。任务中显式配置的
`enterGoal` 优先。示例：

```json
[
  {
    "pointId": "elevator_point_52286",
    "type": "elevator",
    "mapId": "map_1787281027450",
    "x": 2.7280354,
    "y": 2.359677,
    "headingRad": -1.7976891295541593,
    "elevatorDeviceCode": "BH026050539A",
    "elevatorPointId": "",
    "enabled": true
  },
  {
    "pointId": "parking_point_52306",
    "type": "parking",
    "mapId": "map_1787281027450",
    "x": 2.9344363,
    "y": 1.8317826,
    "headingRad": 1.3962634015954636,
    "elevatorDeviceCode": "",
    "elevatorPointId": "elevator_point_52286",
    "enabled": true
  }
]
```

#### 5.16.1 新增或更新点位

Topic：`rg/cloud/deviceCtrl/{devCode}/point/upsert`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "pointId": "loading_01",
  "name": "一层装货点",
  "type": "loading",
  "mapId": "map_001",
  "x": 12.35,
  "y": -3.42,
  "headingDeg": 90.0,
  "enabled": true
}
```

朝向可传 `headingDeg` 或 `headingRad`；两者同时存在时优先使用 `headingRad`。
`elevatorDeviceCode` 和 `elevatorPointId` 对普通装货点、卸货点可省略。

#### 5.16.2 查询点位列表

Topic：`rg/cloud/deviceCtrl/{devCode}/point/list`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "type": "loading"
}
```

`mapId` 和 `type` 均可省略。省略后返回全部点位。

#### 5.16.3 查询全部点位

Topic：`rg/cloud/deviceCtrl/{devCode}/point/listAll`

Payload 只需提供项目：

```json
{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2"}
```

该接口不按 `mapId`、`type` 或 `enabled` 过滤，返回设备保存的所有点位。响应示例：

```json
{
  "result": "success",
  "message": "ok",
  "count": 2,
  "points": [
    {
      "pointId": "loading_01",
      "name": "一层装货点",
      "type": "loading",
      "mapId": "map_001",
      "x": 12.35,
      "y": -3.42,
      "headingDeg": 90.0,
      "enabled": true
    }
  ]
}
```

#### 5.16.4 查询单个点位

Topic：`rg/cloud/deviceCtrl/{devCode}/point/get`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "pointId": "loading_01"
}
```

#### 5.16.5 删除点位

Topic：`rg/cloud/deviceCtrl/{devCode}/point/delete`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "pointId": "loading_01"
}
```

删除地图时会同步删除该 `mapId` 关联的全部任务点位。

### 5.17 路网管理

路网使用未经旋转的原始 `map` 坐标，由一组按边界顺序排列的多边形顶点组成。最后一个点由调度程序自动连接回第一个点，形成封闭可通行区域，不再对中心线做宽度膨胀。每个 `projectId + mapId` 只保存一套路网；同项目重复设置同一 `mapId` 会完整覆盖旧路网并递增 `version`。

路网持久化文件为：

```text
persist_state_dir/road_networks.json
```

#### 5.17.1 设置路网

请求 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/roadNetwork/set
```

Payload：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "points": [
    {"x": 1.2, "y": 2.5},
    {"x": 4.8, "y": 2.5},
    {"x": 7.1, "y": 5.2},
    {"x": 1.2, "y": 5.2}
  ]
}
```

字段说明：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `projectId` | string | 是 | 项目 ID，路网只能引用该项目下的地图 |
| `mapId` | string | 是 | 路网所属地图；建图尚未保存时传 `LIVE_MAP`，历史地图传正式地图 ID |
| `points` | object[] | 是 | 按多边形边界顺序排列的顶点，最少 3 个、最多 10000 个；无需重复首点，程序自动闭合 |
| `points[].x` | number | 是 | 原始 `map` 坐标系 X，单位 m |
| `points[].y` | number | 是 | 原始 `map` 坐标系 Y，单位 m |
| `points[].z` | number | 否 | 高度，单位 m，默认 `0`；当前二维规划不使用该值 |

建图阶段使用 `LIVE_MAP` 设置的路网会立即参与实时地图预览，但不会写入项目历史地图索引。
保存地图成功后，调度程序自动将该路网迁移到新地图的正式 `mapId`，随后删除临时
`LIVE_MAP` 路网，但保存地图流程不会更新项目索引。清除实时地图缓存时也会删除该项目的临时路网。

响应 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/roadNetwork/set/reply
```

成功响应：

```json
{
  "result": "success",
  "message": "saved",
  "mapId": "map_001",
  "closed": true,
  "version": 1,
  "pointCount": 4,
  "timestamp": "1783664442000"
}
```

#### 5.17.2 查询路网

请求 Topic：`rg/cloud/deviceCtrl/{devCode}/roadNetwork/get`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001"
}
```

响应 Topic 为 `/roadNetwork/get/reply`，成功时 `roadNetwork` 字段返回完整的 `mapId`、`closed`、`version`、`updatedAt`、`pointCount` 和 `points`。

#### 5.17.3 删除路网

请求 Topic：`rg/cloud/deviceCtrl/{devCode}/roadNetwork/delete`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001"
}
```

响应 Topic 为 `/roadNetwork/delete/reply`。删除地图时也会同步删除该 `mapId` 的路网。

任务向导航发送目标点前，调度程序使用原始栅格地图、路网、障碍区、擦除区和裁剪区生成
`nav_msgs/OccupancyGrid` 类型的 `/tile_navigation_map`：

- 路网内保留原始占用和未知栅格，显式擦除区域按其配置处理。
- MPC 实车和仿真入口的全局与局部静态层均使用 `/tile_navigation_map`。任务和 MQTT 单点导航在两层都确认应用该版本后才下发目标。切图期间使用封闭栅格。
- 启用的擦除区内部将原始墙体和未知栅格清为可通行值 `0`。
- 路网外写为占用值 `100`。
- 启用的障碍区内部写为占用值 `100`。
- 存在启用的裁剪区时，裁剪区外写为占用值 `100`。
- 障碍区、路网外和裁剪区外的限制优先于擦除区，擦除区不会将这些位置改为可通行。
- 切换路网内部处理模式不会禁用障碍区、擦除区或裁剪区。
- 导航约束地图暂不处理车辆安全边距、减速区和单向通行区。

该话题采用 latched 发布。历史地图在每段导航开始前发布一次；`LIVE_MAP` 任务运行期间
默认按 `1 Hz` 刷新。任务地图未配置路网、路网不与地图重叠或目标点不在可通行栅格时，
调度程序拒绝发送导航目标点。

减速区不写入 `/tile_navigation_map`。任务运行期间，调度程序将车辆位姿通过 TF 转换到
原始 `map` 坐标系，并按调度周期判断启用的减速区：

- 进入减速区后向 `/max_speed` 发布 `min(runSpeed, speedLimit)`。
- 多个减速区重叠时使用最低的 `speedLimit`。
- 离开全部减速区后恢复当前任务的 `runSpeed`。
- 默认连续 3 个调度周期结果相同后才切换，避免边界抖动。
- TF 或车辆位姿暂时不可用时保持上一次速度限制，不会自动提速。

### 5.18 统一区域编辑

工作区、障碍区、擦除区、裁剪区、减速区和单向通行区统一使用本节接口。所有区域使用未经旋转的原始 `map` 坐标：

- 工作区在预览图中显示为绿色轮廓，并参与当前工作区路径规划。
- 障碍区在预览图中显示为红色轮廓。
- 擦除区用于地图覆盖层擦除显示。
- 裁剪区在预览图中显示为蓝色轮廓。
- 减速区在预览图中显示为黄色半透明斜线区域，保存该区域内允许的最大速度。
- 单向通行区在预览图中显示为蓝色半透明区域，并按指定角度绘制通行方向箭头。
- 区域按 `projectId + regionId` 唯一；同项目相同 ID 再次提交表示完整更新。
- 全部区域统一持久化在 `persist_state_dir/regions.json`，删除所属地图时同步删除。

区域类型：

| `type` | 含义 |
|---|---|
| `work` | 工作区 |
| `obstacle` | 障碍区 |
| `erase` | 擦除区 |
| `crop` | 裁剪区 |
| `slowdown` | 减速区 |
| `oneWay` | 单向通行区 |

#### 5.18.1 新增或更新区域

请求 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/region/upsert
```

工作区示例：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "regionId": "work_001",
  "name": "一号工作区",
  "mapId": "map_001",
  "type": "work",
  "direction": "x",
  "startX": 1.0,
  "startY": 2.0,
  "startHeadingDeg": 0.0,
  "endX": 6.0,
  "endY": 5.0,
  "endHeadingDeg": 0.0,
  "enabled": true,
  "order": 1,
  "points": [
    {"x": 1.0, "y": 2.0},
    {"x": 6.0, "y": 2.0},
    {"x": 6.0, "y": 5.0},
    {"x": 1.0, "y": 5.0}
  ]
}
```

障碍区、擦除区和裁剪区使用相同结构，只需分别设置 `type=obstacle`、`type=erase` 或 `type=crop`；这些类型不需要填写速度和方向参数。

减速区示例：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "regionId": "slowdown_001",
  "name": "路口减速区",
  "mapId": "map_001",
  "type": "slowdown",
  "speedLimit": 0.3,
  "enabled": true,
  "order": 10,
  "points": [
    {"x": 4.0, "y": 3.0},
    {"x": 6.0, "y": 3.0},
    {"x": 6.0, "y": 5.0},
    {"x": 4.0, "y": 5.0}
  ]
}
```

单向通行区示例：

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "regionId": "one_way_001",
  "name": "东向单行区",
  "mapId": "map_001",
  "type": "oneWay",
  "headingDeg": 35.0,
  "enabled": true,
  "order": 20,
  "points": [
    {"x": 8.0, "y": 3.0},
    {"x": 10.5, "y": 3.8},
    {"x": 10.0, "y": 5.2},
    {"x": 7.5, "y": 4.4}
  ]
}
```

字段说明：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `projectId` | string | 是 | 项目 ID，区域只能归属该项目地图 |
| `regionId` | string | 是 | 区域唯一 ID |
| `name` | string | 否 | 区域显示名称，默认等于 `regionId` |
| `mapId` | string | 是 | 所属地图 ID |
| `type` | string | 是 | `work`、`obstacle`、`erase`、`crop`、`slowdown` 或 `oneWay` |
| `points` | object[] | 是 | 区域多边形顶点，至少 3 个、最多 1000 个，原始 `map` 坐标，单位 m |
| `direction` | string | 工作区可选 | 工作区规划方向，`x` 或 `y`，默认 `x` |
| `startX/startY/startHeadingDeg` | number | 工作区可选 | 工作区起点及航向角，单位 m/度 |
| `endX/endY/endHeadingDeg` | number | 工作区可选 | 工作区终点及航向角，单位 m/度 |
| `speedLimit` | number | 减速区必填 | 最大速度，单位 m/s，范围 `(0, 5]` |
| `headingDeg` | number | 单向区必填 | 允许通行方向相对地图 X 正轴的角度，逆时针为正，单位度 |
| `enabled` | bool | 否 | 是否启用，默认 `true` |
| `order` | number | 否 | 显示或规则优先级，默认 `0` |

成功响应 Topic 为 `/region/upsert/reply`，包含 `regionId`、`mapId` 和更新后的 `mapVersion`。

#### 5.18.2 查询区域

查询单个区域 Topic：`rg/cloud/deviceCtrl/{devCode}/region/get`

```json
{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2","regionId":"slowdown_001"}
```

查询区域列表 Topic：`rg/cloud/deviceCtrl/{devCode}/region/list`

```json
{
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "mapId": "map_001",
  "type": "slowdown"
}
```

`mapId` 和 `type` 可以省略。省略后返回全部六种区域。

#### 5.18.3 删除区域

请求 Topic：`rg/cloud/deviceCtrl/{devCode}/region/delete`

```json
{"projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2","regionId":"slowdown_001"}
```

响应 Topic 为 `/region/delete/reply`。

当前版本已完成六种区域的统一编辑、持久化、查询、删除和预览绘制。工作区参与现有简化路径规划；现有规划器及导航速度控制尚未消费减速和单向规则，因此当前不能将区域显示成功解释为车辆已经自动限速或禁止逆行；接入路网规划与导航速度控制后再启用运行约束。

### 5.19 项目上传与下载

项目传输按原始目录逐文件进行，不生成 ZIP/TAR 压缩包。请求需提供 `token + projectId`，调度程序会查询
项目文件树，自动取得或创建文件夹 `regionId`，并从文档树自动取得文件 `fileId/code`。

上传请求 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/project/upload
```

```json
{
  "token": "<JWT>",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "sameNamePolicy": "replace"
}
```

下载请求 Topic：

```text
rg/cloud/deviceCtrl/{devCode}/project/download
```

```json
{"token":"<JWT>","projectId":"232d2644-928b-67b4-8252-3a1b8a819ba2"}
```

命令响应 Topic 分别为 `/project/upload/reply` 和 `/project/download/reply`。

`/project/upload/reply` 在全部文件上传处理结束后才返回，`result=success` 表示上传成功，
`result=failed` 表示上传失败；参数错误或已有项目传输任务时会立即返回失败。上传期间不会先返回
`accepted`。`/project/download/reply` 仍立即返回 `accepted`，表示后台下载任务已经启动。
上传和下载的最终结果也会通过以下 Topic 主动上报：

```text
rg/cloud/deviceState/002/{devCode}/project/upload/result
rg/cloud/deviceState/002/{devCode}/project/download/result
```

上传内容来自 `persist_state_dir/projects/<projectId>/`，包括 `project_index.json`、每张地图的原始栅格、
降采样定位 PCD 及该项目的其他持久化文件。每个文件均使用 `Overwrite=true` 直接覆盖同名文件；目录同步仍会软删除
上传清单以外的远端旧文件（含旧名称及原始规划 PCD）。平台没有文件夹删除接口，因此空文件夹可以保留。上传完成后不调用
`GetFileDownloadUrl`，回复和结果通过 `downloadFiles` 上报文件关联信息，下载地址可通过文件 ID 单独查询。下载会先预检服务器文件列表和全部下载 URL，
预检通过后删除本地 Project，再写入临时下载目录并切换为正式目录；预检失败时保留本地 Project，正式下载
失败时不会恢复已经删除的本地 Project。

完整 Project 下载会自行按文件夹调用 `GetFileListByFloder`，使用其中的 `downloadUrl` 恢复目录，不要求客户端
提供 `regionId`、`fileId` 或 URL。

## 6. 与 SL-LinkA 的映射关系

| MQTT topic 后缀 | SL-LinkA 消息 |
|----------------|---------------|
| `/status/get` | MQTT 专用，立即发布一次综合设备状态并回复确认 |
| `/control/mode` | MQTT 专用，切换调度手动/自动控制模式并发布 `/handle_data` |
| `/control/manual` | `ControlCommand.manual_drive`；仅手动模式接受，不负责切换模式 |
| `/settings/write` | `SettingsWriteRequest` |
| `/task/config` | `TaskConfig` |
| `/task/setId` | 暂无，设置当前任务 ID |
| `/task/start` | `TaskCommand(TASK_CMD_START)` |
| `/task/pause` | `TaskCommand(TASK_CMD_PAUSE)` |
| `/task/continue` | 暂无，继续装货、卸货或电梯等待中的循环运输任务 |
| `/task/stop` | `TaskCommand(TASK_CMD_STOP)` |
| `/task/state/set` | 暂无，平台确认装货、卸货、泊车等任务状态 |
| `/path/plan` | `PathPlanRequest` |
| `/path/moved/get` | 暂无，查询 ROS `/moved_path` 历史运行轨迹 |
| `/path/points/get` | 暂无，查询 ROS `/free_points`（`sensor_msgs/PointCloud2`）间接引导点 |
| `/map/save` | `MapSaveRequest` |
| `/map/list` | 暂无，仅 MQTT 本地地图列表查询 |
| `/map/delete` | `MapDeleteRequest` |
| `/map/deleteAll` | 暂无，仅 MQTT 批量删除本地地图 |
| `/map/upload` | 暂无，仅 MQTT 上传指定地图目录 |
| `/map/downloadSelected` | 暂无，仅 MQTT 选择性下载地图及可选项目索引 |
| `/map/importToRadar` | `MapImportToRadarRequest` |
| `/map/clearLive` | `LiveMapCacheClearRequest` |
| `/map/sync` | 兼容保留，当前不执行操作 |
| `/map/clearRadar` | 兼容保留，当前不执行操作 |
| `/map/preview` | `MapPreviewRequest` |
| `/path/preview` | `PathPlanResponse.preview_image` / `TaskResultResponse.image_data` |
| `/task/result` | `TaskResultRequest` / `TaskResultResponse.image_data` |
| `/control/lighting` | 暂无，直接写 Modbus `D811` |
| `/chassis/faultReset` | 暂无，直接写 Modbus `40009` |
| `/chassis/cylinder` | 暂无，直接写 Modbus `40010` |
| `/chassis/brake` | 暂无，直接写 Modbus `40013` |
| `/chassis/emergencyStop` | 暂无，同时控制导航 `/stop` 和底盘零速 |
| `/navigation/maxSpeed` | 暂无，向导航 `/max_speed` 发布最大速度 |
| `/navigation/goal` | 暂无，切换自动导航并通过配置的 `navigation_goal_topic` 发布指定目标点 |
| `/navigation/in_elevator/goal` | 暂无，向导航 `/in_elevator/goal` 发布指定位置目标 |
| `/point/upsert` | 暂无，写入 TileCarrier 本地点位库 |
| `/point/list` | 暂无，查询 TileCarrier 本地点位库 |
| `/point/listAll` | 暂无，查询 TileCarrier 本地点位库中的全部点位 |
| `/point/get` | 暂无，查询 TileCarrier 本地点位库 |
| `/point/delete` | 暂无，删除 TileCarrier 本地点位库记录 |
| `/roadNetwork/set` | 暂无，设置 TileCarrier 地图路网 |
| `/roadNetwork/get` | 暂无，查询 TileCarrier 地图路网 |
| `/roadNetwork/delete` | 暂无，删除 TileCarrier 地图路网 |
| `/region/upsert` | `MapEditCommand` 语义扩展，新增或更新六种区域 |
| `/region/get` | 暂无，查询区域 |
| `/region/list` | 暂无，查询区域列表 |
| `/region/delete` | `MapEditCommand(MAP_EDIT_OP_DELETE_REGION)` 语义，删除区域 |
| `/project/upload` | 暂无，逐文件上传完整项目目录到文件平台 |
| `/project/download` | 暂无，从文件平台逐文件恢复完整项目目录 |

## 7. 当前实现状态

`MqttBridge` 已完整接入 `tile_scheduler_cpp`。当前配置默认
`mqtt_enabled=true`、`mqtt_use_ros_transport=false`，由 C++ 进程内置的 MQTT 3.1.1
客户端直接连接 broker，不依赖 paho 或 mosquitto：

- 连接成功后订阅 `rg/cloud/deviceCtrl/{devCode}/#`，并立即发布一次 `/online`。
- 网络中断后客户端自动重连；每次重新连接并订阅成功后再次发布 `/online`。
- 按 `mqtt_status_period_sec` 周期发布 `rg/cloud/deviceData/002/{devCode}`。
- 节点正常退出时发布 `/offline`。
- 设置 `mqtt_use_ros_transport=true` 时，才改用 `/tile_scheduler/mqtt/incoming` 和
  `/tile_scheduler/mqtt/outgoing` 两个 ROS `std_msgs/String` 话题作为外部网关适配层。

## 8. MQTT 独立通信日志

默认配置如下：

```yaml
mqtt_traffic_log_enabled: true
mqtt_traffic_log_file: temp/logs/mqtt.log
```

通过 `scheduler_cpp.launch` 启动时，启动文件会把相对配置覆盖为 TileCarrier 工作空间中的确定路径：
`TileCarrier/temp/logs/mqtt.log`。Modbus 和 SRS 日志分别保存为同目录下的
`modbus_tcp.log`、`srs_video.log`，避免 `roslaunch` 将相对路径解析到 `~/.ros`。

每条到达调度程序的 MQTT 消息还会在 ROS 终端打印 `MQTT RX command`，包含 Topic、
Payload 字节数和脱敏后的参数摘要；超过 2048 字节的终端摘要会截断，完整内容仍保存在
`mqtt.log`。地图、路径和任务结果预览中的 `imageBase64` 不写入终端或 `mqtt.log`，
统一显示为 `<omitted>`；该规则只影响日志，实际 MQTT 响应仍携带完整图片。

启用后，所有 MQTT 接收和发送都会记录毫秒时间戳、方向、topic 和脱敏后的 payload。
`token`、`authorization` 会替换为 `***REDACTED***`，`imageBase64` 会替换为
`<omitted>`，不会把凭据和大图片写入日志。日志使用固定文件名，每次调度程序启动时清空
旧内容，运行期间持续追加，只保留本次启动的最新日志。

设备状态仍按 `mqtt_status_period_sec` 上报，日志则按 `mqtt_status_log_period_sec` 限频，默认每
10 秒只记录一条状态。该限频不影响 MQTT 实际上报，也不影响命令、响应和其他数据日志；设置为
`0` 时记录每一次设备状态上报。

# SRS 视频流

## 运行时推流控制

控制设备是否向外网 SRS 服务器推流：

```text
rg/cloud/deviceCtrl/{devCode}/video/stream
```

请求：

```json
{
  "enabled": true
}
```

回复话题：

```text
rg/cloud/deviceCtrl/{devCode}/video/stream/reply
```

回复示例：

```json
{
  "result": "success",
  "message": "video streaming enabled",
  "enabled": true,
  "online": false,
  "playUrl": "http://219.135.183.242:8088/live/XM00013326072415543179801.flv",
  "timestamp": "1780000000000"
}
```

- `enabled=true`：订阅相机图像并启动服务器推流。
- `enabled=false`：停止编码子进程并取消相机订阅，不再向服务器推流。
- `online` 在收到相机帧并成功启动编码进程后才会变为 `true`，所以启用命令的即时回复中可能仍为 `false`。
- 开关只在当前程序进程内生效；程序每次上电或重启后固定为关闭状态。

TileCarrier 默认订阅雷达左相机话题并向 SRS 进行 WHIP 推流。流名称默认与设备编码一致：`XM00013326072415543179801`。

| 用途 | 地址 |
|---|---|
| WHIP 推流 | `http://219.135.183.242:1985/rtc/v1/whip/?app=live&stream=XM00013326072415543179801` |
| HTTP-FLV 播放 | `http://219.135.183.242:8088/live/XM00013326072415543179801.flv` |

主要配置位于 `config/scheduler_cpp.yaml`：

| 配置项 | 说明 |
|---|---|
| `srs_video_image_topic` | 雷达摄像头 ROS 图像话题 |
| `srs_video_stream_name` | SRS 流名称，默认 `XM00013326072415543179801` |
| `srs_video_whip_url` | WHIP 推流地址，支持 `{stream}` 占位符 |
| `srs_video_play_url` | HTTP-FLV 播放地址，支持 `{stream}` 占位符 |
| `srs_video_ffmpeg_path` | 支持 WHIP muxer 的 FFmpeg 可执行文件 |
| `srs_video_rtmp_fallback_enabled` | WHIP FFmpeg 不存在时是否自动改用 RTMP |
| `srs_video_rtmp_fallback_url` | RTMP 回退地址，支持 `{stream}` 占位符 |
| `srs_video_rtmp_backend` | RTMP 后端；RK3588 默认 `gstreamer_mpp`，使用 `mpph264enc` 硬件编码 |
| `srs_video_gstreamer_path` | GStreamer 启动程序路径 |
| `srs_video_fps` | 推流帧率 |
| `srs_video_max_width` | 编码最大宽度，默认 `640`，保持宽高比 |
| `srs_video_bitrate_kbps` | H.264 视频码率，单位 kbps |
| `srs_video_codec` | FFmpeg H.264 编码器，默认 `libx264`；RK3588 可按实际 FFmpeg 能力配置硬件编码器 |
| `srs_video_ffmpeg_log` | FFmpeg 独立日志文件 |

> Ubuntu 20.04 默认 FFmpeg 4.2 不支持 `-f whip`。程序会优先使用支持 WHIP 的
> FFmpeg；该文件不存在时自动使用系统 FFmpeg 向 SRS 的 RTMP `1935` 端口推送，
> 两种方式对应同一个 HTTP-FLV 播放地址。可用 `ffmpeg -muxers | grep whip` 验证
> WHIP 支持。

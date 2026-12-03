# 两层混凝土场景与施工电梯

2026-11-18，运输车仿真第二阶段。

## 启动

在工程根目录执行。先用离线模式查看场景，连接平板时使用常规入口。

```bash
bash scripts/local_sim.sh --offline
bash scripts/local_sim.sh
```

任选一个命令启动，同一时间运行一个实例。离线模式走本地 ROS 测试通道。常规入口仍使用配置中的设备编码和 MQTT 配置，对接平板时需由该实例独占相同设备的 MQTT 会话。两个入口均使用模拟 PLC `127.0.0.1:1502`。无桌面时加 `--headless`，调试旧任务、点位或地图时加 `--scene single_floor`。

```bash
# 从指定楼层开始独立采图，每层分别启动
bash scripts/local_sim.sh mapping --spawn-floor 1 --map-name site_f1
bash scripts/local_sim.sh mapping --spawn-floor 2 --map-name site_f2

# 有 loc_site_f2.pcd 和 plan_site_f2.pcd 后，从 F2 重定位
bash scripts/local_sim.sh navigation --spawn-floor 2 --map-name site_f2
```

两层场景用 `maps/two_floor`、`runtime/two_floor/state`、`logs/two_floor/runtime`。单层入口继续用原 `local` 目录，原地图与点位保留。APP 项目图通过原调度地图管理创建、保存和加载。两层应各自保存定位图与规划图，并记录对应的 APP 楼层。Gazebo 中 F2 地面高 3.6 m，每层的地图高度以该层建图起点为基准。现有离线 PCD 转栅格按地图坐标 z=0.5–1.0 m 过滤，以排除楼板和天花板。保存前应检查本层栅格与障碍物位置。

默认视角从南侧开口斜看两层车道和施工电梯。Gazebo 左侧的 **Layers** 页可切换顶板、顶层梁和轿厢顶的显示。可见性仅改变视图，碰撞几何和模拟激光射线检测继续使用完整结构。

## 场景参数

每层 24 × 18 m，层高 3.6 m。两层的南侧外墙均改为敞开面，沿边保留 0.30 m 高的混凝土挡坎。楼板、两层天花板、梁柱、隔墙和方块都有碰撞几何。每层保留柱体和托盘，另设两块位置、尺寸不同的混凝土方块，供雷达提取几何特征。两层世界的建图应使用改动后的几何，旧版封闭场景的点云和栅格图需重新采集。

外置施工电梯门洞宽 2.6 m，轿厢长 4.4 m、宽 3.0 m、高 2.7 m，楼板到轿厢平台留出 5 cm 缝隙。一层布置装货、泊车及候梯点，二层布置候梯、出梯缓冲及卸货点。标记坐标以 Gazebo world 为基准，APP 点位应在各自地图坐标系内录入。

尺寸和标记来自 `two_floor.yaml`。`open_sides` 支持 `south` 和 `north`，需要南北通透时可填写 `[south, north]`。修改后运行生成器并检查新几何。若改变层高，也要传入对应的 `runtime.launch storey_height` 以同步改变车辆出生高度。 [场景参数](../ros/simulation/src/transcar_sim/config/two_floor.yaml)

```bash
python3 ros/simulation/src/transcar_sim/scripts/generate_two_floor.py
```

原始 `施工电梯-人货梯35.rfa` 已保留。当前环境缺少可用的 Revit 族导出工具，现阶段用参数化轿厢、层门、导架和护栏做功能仿真，尺寸为仿真设计值。获得可用导出后，再将静态外观和轿厢、门的独立视觉部件替换成网格，并按源模型或实测值复核包络。

## 贯通门和坡道

室外候梯区及坡道为露天，绕行区域外围设 2 m 高的实体围挡，西侧留有出入口。围挡参与 Gazebo 碰撞和激光射线检测。

一层车辆从南侧中央 4 m 宽的出口下坡，沿室外空地绕至电梯东侧，从东向西上候梯平台、进轿厢。二层从建筑侧向西驶出。F1 呼梯只开启室外侧轿门与 F1 层门，F2 只开启建筑侧轿门与 F2 层门。两侧轿门和所有层门均参与闭门联锁。

本版按仿真设计值设置室外地坪低于楼板 0.40 m，两段坡道水平长度均为 5 m（8%）。室外候梯平台长 6 m、宽 5 m，与 F1 轿厢平齐。F1 候梯参考点为 Gazebo 世界坐标 (20, 0)，车头朝西。这些坐标需通过现场建图标定后再录入平板。重采 F1 地图时请覆盖下坡、绕行空地、上坡、候梯区和门槛，以便规划器取得连续可通行栅格。

## 电梯控制

两层仿真的调度 `ElevatorClient` 使用本地 ROS 服务 `/sim/elevator/control`，服务类型为 `tile_scheduler_cpp/SimElevator`。调度的申请、呼叫、到层、门控及释放接口保持原有调用方式。轿厢停在其他楼层且门打开时，调度以实际闭门反馈为准，再发出升降指令。单层用进程内信号仿真，实车使用原电梯接口。

以下是用于 Gazebo 独立调试的服务命令值。调试时由一端控制电梯，调度运输期间由调度控制。

| 命令 | 编号 | 参数或条件 |
| --- | --- | --- |
| 查询 | 0 | floor=0，返回当前楼层、目标楼层、门状态、轿厢高度、速度、占用及故障 |
| 呼叫 | 1 | floor 为 1 或 2，关门到位且门槛净空，载车时车辆须完全进入轿厢并停车 |
| 开门 | 2 | 停稳且平层，打开轿门及当前层层门 |
| 关门 | 3 | 门槛净空，进出梯途中拒绝关门 |
| 停止 | 4 | 停止升降、锁存故障，复位前禁止再次移动 |
| 复位 | 5 | 停梯且闭门后清除施工电梯故障 |

```bash
source scripts/env.sh
export ROS_MASTER_URI=http://127.0.0.1:11311
rosservice call /sim/elevator/control "{command: 0, floor: 0}"
rosservice call /sim/elevator/control "{command: 1, floor: 2}"
```

轿厢和八扇门板采用 Gazebo 滑动关节。车辆靠轮胎与轿厢地板接触随梯升降。移动时 `current_floor=0`，停稳并进入平层公差后才报告到层。联锁检查当前 `transcar` 的包围盒及速度，车辆占用轿厢时调度保留电梯预约。Gazebo 暂停导致反馈过期时禁止控制，运行中的轿厢恢复物理后停车并锁存故障。

## MID-360 门框引导

自动跨层运输可在开门后使用 Super-LIO 的实时 `/scan`（由 MID-360 点云投影生成），从每层已标定的门洞附近检测左右固定门框。连续 3 帧一致后，调度检查后轴位姿和整车通过门槛的预计两侧净空，再用实测门洞中心线修正轿厢目标。进梯仍由现有单向 MPC 对接执行，限速 0.10 m/s。通过门槛期间监控门框一致性、车辆净空和扫描新鲜度。停车后须确认整车已越过门槛，才能进入关门及升降流程。门区保护与真实电梯联锁按现场安全链路验收。

功能默认关闭，先用现场录包和离线检测验证。实车启动用 `override_config`，仿真用 `scheduler_config` 加载站点配置。下列数值仅为格式示例。每个参与自动进梯的泊车点都需要一条对应标定，`yaw` 指向轿厢内部，单位 rad，坐标和净宽单位 m。轿厢内目标采用该楼层的 `map` 坐标系。

```yaml
elevator_door_gate: true
elevator_door_scan_topic: /scan
elevator_door_min_clearance_m: 0.10
elevator_doors:
  - {project_id: example, map_id: floor_1, parking_point_id: f1_park, x: 12.0, y: -3.0, yaw: 1.57, width: 1.50}
```

录制 `/livox/lidar`、`/scan`、`/tf` 和 `/tf_static`，覆盖开门、门外偏角、反光、行人或货物遮挡及整车越过门槛前的雷达近场。将门框检出率、与卷尺净宽的最大测量差及停车时剩余净空作为现场启用依据。缺边、遮挡、净空不足或丢帧时进梯失败。现有仿真传感器的视场与实车不同，现场点云覆盖需分开验证。

## 复测

```bash
source scripts/env.sh
python3 scripts/two_floor_smoke.py
python3 scripts/elevator_sim_check.py
```

两层脚本使用独立的本机 ROS/Gazebo 端口和模拟 PLC。先关闭占用本机 1502 的其他仿真实例。首次编译测试可执行文件时，在调度工作空间的 CMake 配置中启用 `TRANSCAR_BUILD_SIM_CHECKS=ON`。每次测试把结果写入 `logs/two-floor-smoke/<起始时间>/results.json`。验证项涵盖空梯、停梯和复位、门槛联锁、调度电梯适配、模拟 PLC 进出梯、载车中的关节与传感器反馈，以及旧单层信号模式。

2026-11-18 本机离线联调通过。测试车经模拟 PLC 驶入一层轿厢，随轿厢实际升高约 3.600 m，再驶出至二层。载车升降采到 64 组高度样本，并收到 46 帧非空点云和 979 帧 IMU。出梯释放后，一层重新预约和呼梯成功。空梯、门槛联锁、中途停梯复位和暂停故障恢复也通过。单层信号模式的 9 项兼容检查通过，电梯 HTTP 请求为 0。详见 [物理联调结果](../logs/two-floor-smoke/20261118-152020/results.json)和[单层回归结果](../logs/elevator-sim/results.json)。

改为南侧敞开后，载车进出梯、雷达和 IMU、再次呼梯、暂停和复位回归均通过。Gazebo 默认窗口可同时看到上下两层和一层车辆。 [敞开场景回归](../logs/two-floor-smoke/20261118-153913/results.json) · [Gazebo 实际画面](../logs/two-floor-open-view.png)

本轮覆盖调度电梯接口与模拟 PLC，第三阶段继续验证平板自动跨层任务、切图重定位和叉卸货动作。

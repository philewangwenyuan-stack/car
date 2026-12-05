# 运输车板端维护约定

本文件按项目约定命名为小写 `agents.md`。修改前显式阅读本文件。所有相对路径以板端项目根目录为基准。部署和验证记录以各文档的日期、当前源码和生效参数为准。

## 调度与设备接入

调度包在 [ros/scheduler/src/tile_scheduler_cpp](ros/scheduler/src/tile_scheduler_cpp/)。下表中的 C++ 文件在包内 [src/](ros/scheduler/src/tile_scheduler_cpp/src/)，对应头文件在 [include/tile_scheduler_cpp/](ros/scheduler/src/tile_scheduler_cpp/include/tile_scheduler_cpp/)。

| 要修改的功能 | 先看这里 |
| --- | --- |
| 节点启动、ROS 接线和运行状态 | `main.cpp` 进入调度节点，`scheduler_node.cpp` 连接 ROS 与设备后端，`scheduler_runtime.cpp` 处理运行状态和任务收尾。公共声明见 `scheduler_node.hpp`。 |
| MQTT 收发、命令分发、设备 TCP 接入 | `mqtt_bridge.cpp` 的 `MqttBridge::handleCommand` 和 [MQTT 协议](ros/scheduler/src/tile_scheduler_cpp/docs/mqtt_protocol.md)。TCP 入口是 `sl_link_server.cpp`，共享 SL Linka 与 nanopb 在 [ros/third_party/sl_linka](ros/third_party/sl_linka/)。同步核对[安卓通信入口](../android/agents.md#设备通信)。 |
| 地图保存、选图、切层、重定位请求 | `scheduler_map.cpp` 的 `saveMap`、`selectMap`、`setCurrentFloor`、`requestRadarRelocalization`。地图服务、雷达控制和 LIO 桥接分别在 `map_service.cpp`、`radar_controller.cpp`、`lio_bridge.cpp`。 |
| 文件上传下载、项目索引、路网与点位 | `scheduler_file.cpp` 和 `file_management_client.cpp` 处理文件操作，`project_index_store.cpp` 管理项目索引，`road_network_store.cpp` 与 `task_point_store.cpp` 管理路网和点位。 |
| 任务规划请求、启停、暂停恢复、执行记录 | `scheduler_task.cpp` 的 `requestPlan`、`startTask`、`pauseTask`、`continueTask`、`stopTask`。任务数据与持久化见 `task_manager.cpp`、`task_command_journal.cpp`、`task_execution_logger.cpp`。 |
| 导航目标、路径接入、限速、手动驾驶和急停 | `scheduler_navigation.cpp` 的 `publishNavigationGoal`、`publishPath`、`applyManualDrive`、`triggerEmergencyStop`。规划器接口适配见 `planner_adapter.cpp`。 |
| 底盘 PLC、反馈与执行器 | `chassis_controller.cpp` 负责底盘控制，`modbus_tcp_client.cpp` 负责 Modbus TCP 读写；从 `scheduler_node.cpp` 和包内启动参数追踪设备接线。 |
| 跨层运输、门联锁、电梯接入 | `scheduler_transport.cpp` 的 `configureTransportTask`、`startElevatorPickup`、`triggerElevatorExit`、`handleElevatorFailure`。门检测见 `scheduler_elevator_door.cpp` 和 `elevator_door.cpp`，电梯接口和仿真后端见 `elevator_client.cpp`、`elevator_simulation.cpp`。 |

## 定位与导航

| 要修改的功能 | 先看这里 |
| --- | --- |
| 点云建图、定位节点、地图服务 | [Super-LIO](ros/navigation/src/3dLocAndMap/Super-LIO/src/super_lio/) 的 `src/apps/super_lio_node.cpp`、`src/apps/relocation_node.cpp`、`src/apps/relocation.cpp`，服务定义在 `srv/GetMap.srv`、`srv/SetMap.srv`。调度侧进程切换和启动参数见 [lio_mode_manager.cpp](ros/scheduler/src/tile_scheduler_cpp/src/lio_mode_manager.cpp)、[tile_3d_lio.launch](ros/scheduler/src/tile_scheduler_cpp/launch/tile_3d_lio.launch)。 |
| 点云转二维栅格、Livox 雷达 | 投影代码在 [pcd2pgm.cpp](ros/navigation/src/3dLocAndMap/pcd2pgm/src/pcd2pgm.cpp)，实车雷达驱动在 [livox_ros_driver2](ros/navigation/src/livox_ros_driver2/)，实车 LIO 标定入口为 [rk3588_lio.yaml](ros/scheduler/src/tile_scheduler_cpp/config/rk3588_lio.yaml)。 |
| 全局规划、局部规划、costmap 和车式参数 | 从 [robot_carlike_drive.launch](ros/navigation/src/2dnavigation/teb_local_planner_tutorials/launch/robot_carlike_drive.launch) 确认实际选用的插件和参数，`robot_car_drive_like.launch` 是兼容入口。参数在 [cfg/carlike](ros/navigation/src/2dnavigation/teb_local_planner_tutorials/cfg/carlike/)，全局姿态规划在 [pose_planner.cpp](ros/navigation/src/2dnavigation/hybrid_astar_planner/src/pose_planner.cpp)。MPC 插件的源码准备入口为 [prepare_mpc_source.sh](scripts/prepare_mpc_source.sh)，补丁在 [scripts/patches](scripts/patches/)。可选 TEB 实现见 [teb_local_planner/src](ros/navigation/src/2dnavigation/teb_local_planner/src/)。 |
| RViz 工具和显示配置 | 车式导航配置在 [teb_local_planner_tutorials/cfg](ros/navigation/src/2dnavigation/teb_local_planner_tutorials/cfg/)，独立配置和启动说明见 [ros/rviz](ros/rviz/)。RViz 目标回调可查调度的 `scheduler_navigation.cpp` 中的 `handleRvizNavigationGoal`。 |

## 仿真与部署

| 要修改的功能 | 先看这里 |
| --- | --- |
| Gazebo 启动、场景、车体与楼层几何 | [transcar_sim](ros/simulation/src/transcar_sim/) 的 `launch/local.launch`、`launch/runtime.launch`、`config/geometry.yaml`、`config/vehicle.yaml`、`config/two_floor.yaml`。派生资产位于 `worlds/`、`models/`，生成入口为 `scripts/generate_assets.py` 和 `scripts/generate_two_floor.py`。改几何时同步更新配置、生成脚本和派生资产。 |
| 仿真车辆、雷达、电梯与 PLC 后端 | [transcar_sim](ros/simulation/src/transcar_sim/) 的 `src/vehicle_plugin.cpp`、`src/gpu_lidar_plugin.cpp`、`src/elevator_plugin.cpp`，以及 `scripts/plc_server.py` 和 `config/local_scheduler.yaml`。 |
| 实车和本机启动、构建与部署 | 实车入口为 [real_robot.sh](scripts/real_robot.sh) 和 [real_robot.launch](ros/scheduler/src/tile_scheduler_cpp/launch/real_robot.launch)，通用调度参数见 [scheduler_cpp.launch](ros/scheduler/src/tile_scheduler_cpp/launch/scheduler_cpp.launch) 与 [scheduler_cpp.yaml](ros/scheduler/src/tile_scheduler_cpp/config/scheduler_cpp.yaml)。本机仿真入口为 [local_sim.sh](scripts/local_sim.sh)，构建入口为 [build.sh](scripts/build.sh)。部署和目录迁移见 [RK3588 部署](docs/RK3588_DEPLOYMENT.md)、[目录迁移](docs/PROJECT_LAYOUT.md)。 |
| 回归检查 | 仓库检查和本机单测在 [scripts/check_static.py](scripts/check_static.py) 与 [tests](tests/)，调度包测试在 [tile_scheduler_cpp/tests](ros/scheduler/src/tile_scheduler_cpp/tests/)，流程烟雾测试在 [scripts](scripts/)。 |

## 构建和设备边界

- 板端生产运行逻辑使用 C++，包括 ROS 节点、生命周期管理、调度和设备接入。Python 仅用于离线测试、仿真工具、构建期生成和开发辅助。

- 从根目录运行 `bash scripts/build.sh`。脚本依次构建导航、调度、仿真。仿真在新终端加载 `scripts/env.sh`。RK3588 使用目标架构构建 `bash scripts/build.sh --robot-only`，实车环境入口为 `scripts/env_real.sh`。构建目录包含绝对路径，迁移后需要重新生成。
- 仿真使用 ROS 仿真时钟，实车使用实际时钟。维护用户确认的 PLC 和雷达配置，按运行入口核对设备地址、标定、时钟、传感器发布者和电梯后端。同一 MQTT 设备身份只运行一个调度实例。审计、文档及纯离线测试期间禁止发送实车或真实电梯控制指令。
- 仿真和实车共享 APP、业务协议、调度、定位和导航。设备后端、标定和启动参数负责环境差异。当前车式链路的 `/cmd_vel.angular.z` 是前轮转角，单位 rad，底盘写入由调度统一负责。
- 保留地图、日志、运行状态和备份。地图文件由服务所在主机读写，使用绝对路径。凭据禁止写入文档、测试输出与新日志。历史记录中的设备参数需重新核对后使用。

## 地图、定位与任务

- 复用现有 APP 控件、MQTT 请求和 `/initialpose`。地图加载完成后应允许手工输入车体位置与朝向。切图阶段和定位结果按设备、项目、地图、楼层和请求关联。取消、重试、旧回复及掉线重连必须保持当前请求一致。
- APP 使用米制 x/y 和 `headingDeg`，ROS 使用弧度及四元数。屏幕反变换须使用地图分辨率、原点和原点旋转，并处理缩放、平移和 Y 轴。图标显示角补偿独立处理。
- 调度在允许规划前验证当前地图、定位结果、TF 和位姿新鲜度。运行中重定位先停车并进入可恢复状态。终点完成同时满足位置、朝向、有效轮速和稳定时间。
- `GetMap.srv` 使用 `map_dir`，`SetMap.srv` 使用 `map_path`。建图和定位实例互斥。每层独立维护 `loc_*.pcd`、`plan_*.pcd` 和身份元数据。二维地图发布为 `nav_msgs/OccupancyGrid`，持久化文件以实际输出为准。

## 跨层运输与仿真

- 保留单层信号回归和两层物理电梯两条互斥路径。物理路径以轿厢位置、速度、门联锁和载车反馈为准，车辆依靠碰撞接触随梯升降。保留上下层物理天花板，二维投影按本层高度裁剪。原始 RFA 作为源资产保留，网格转换需独立验证。
- 两层按独立地图与电梯连接点分段导航。跨层时暂停全局导航，切图时清理旧目标和 costmap，保持单一 TF 权威。优先用目标层已标定的轿厢停车位重定位。受控出梯若使用局部参考系，应单独验证其参考系和停止边界。
- `/sim/ground_truth` 仅用于评估。取消、失联、故障和定位失败时进入明确的停车恢复状态，车辆仍占用轿厢时保留电梯占用。装卸动作与载荷需要独立反馈或明确的操作员确认。

## 验证和交付

- 先运行 `python3 -m unittest discover -s tests -q` 与 `python3 scripts/check_static.py`。运行烟雾脚本前读取其连接、启动和清理行为。用离线入口验证仿真，再在授权环境验证真实 APP 和实车。
- 地图流程至少覆盖无历史姿态起步、错误初值、重复或切图、重连、超时、规划与停车。跨层流程覆盖空梯、载车、到层停稳、出梯定位、去回程、取消和故障恢复。
- 交付说明改动、实际运行的检查及剩余验证项。构建、离线脚本、真实 APK、物理仿真和实车验收分别记录。已有阶段记录见 [两层仿真](docs/TWO_FLOOR_SIMULATION.md)、[终点朝向](docs/TRANSPORT_HEADING_FIX.md)。

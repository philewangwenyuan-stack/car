# 运输车板端维护约定

本文件按项目约定命名为小写 `agents.md`。修改前显式阅读本文件。所有相对路径以板端项目根目录为基准。部署和验证记录以各文档的日期、当前源码和生效参数为准。

## 从哪里开始

| 领域 | 源码与入口 |
| --- | --- |
| 建图、定位和导航 | `ros/navigation/src/`。Super-LIO 位于 `3dLocAndMap/Super-LIO/src/super_lio`，重定位入口为 `src/apps/relocation.cpp`。二维栅格由 `3dLocAndMap/pcd2pgm` 生成。车式导航入口为 `teb_local_planner_tutorials/launch/robot_carlike_drive.launch`，`robot_car_drive_like.launch` 是兼容入口。 |
| 调度、MQTT、PLC 和电梯 | `ros/scheduler/src/tile_scheduler_cpp/`。查阅 `mqtt_bridge.cpp`、`scheduler_map.cpp`、`radar_controller.cpp`、`lio_bridge.cpp`、`scheduler_navigation.cpp`、`scheduler_transport.cpp`、`chassis_controller.cpp`、`elevator_client.cpp` 和 `elevator_simulation.cpp`。实车入口是 `launch/real_robot.launch`。 |
| 传感器与共享协议 | 实车雷达使用导航工作空间中的 Livox ROS Driver 2，定位使用 Super-LIO。SL Linka 和 nanopb 在 `ros/third_party/sl_linka/`。 |
| Gazebo | `ros/simulation/src/transcar_sim/`。运行入口为 `launch/local.launch` 与 `launch/runtime.launch`，场景参数在 `config/`，运动与传感器插件在 `src/`。改车辆或建筑几何时同步更新配置、生成脚本和派生资产。 |
| 运行与验证 | `scripts/` 提供环境、构建、启动和烟雾测试，`tests/` 提供本机单元测试。目录迁移与旧路径对照见 [目录迁移](docs/PROJECT_LAYOUT.md)。 |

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

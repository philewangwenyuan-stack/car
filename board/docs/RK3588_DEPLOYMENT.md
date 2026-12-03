# RK3588 实车部署

以下命令从板端项目根目录执行。系统为 Ubuntu 20.04 / ROS Noetic / ARM64。
实车构建仅包含 `ros/navigation` 和 `ros/scheduler`，不构建 `ros/simulation`、Gazebo 插件或 Android。
旧版 `/home/linaro/transCar`、`/home/linaro/work` 和历史地图保留。
已有部署的 `.bashrc` 若加载 ROS 环境脚本，入口应指向当前板端工程的 `scripts/env_real.sh`。
修改前备份：`backups/rk3588-deploy-20261127_142548/bashrc.before`。新开终端即可加载；已有终端执行下方 source 命令。

## 编译与环境

当前 ROS Noetic 工作区使用 TU Dortmund MPC。依赖可通过
`sudo apt-get install ros-noetic-mpc-local-planner libsqlite3-dev libssl-dev` 安装。`build.sh` 会拉取固定版本源码，
在本工作区里与自带 TEB 一起编译。发布版二进制在这套工作区的 WSL 动态测试中首次求解时崩溃。
离线构建可提前把固定版本归档放入 `.tools/downloads/`，文件名和 SHA-256 见 `scripts/prepare_mpc_source.sh`。

```bash
bash scripts/build.sh --robot-only
bash scripts/build_acados.sh
source scripts/env_real.sh
rospack find super_lio
rospack find mpc_local_planner
rospack find tile_scheduler_cpp
```

产物分别位于 `ros/navigation/devel_real` 和 `ros/scheduler/devel_real`，构建缓存为
`build_real`。实车定位链路为 MID360 → Livox ROS Driver 2 → Super-LIO。
Livox SDK 使用包内源码本机编译，安装在工程 `.tools/build-deps/usr/local`，不覆盖系统 SDK。
ARM64 实车构建使用系统已有 GNU gold 链接器：默认 BFD 在 LIO/PCL 链接阶段持续占用 CPU 而不完成，
同一对象文件与依赖使用 gold 可正常完成链接。
不要使用 Livox 厂家的 `build.sh`，其脚本会删除工作空间既有 build/devel/install。

RK3588 可在 x86_64 构建主机生成求解器代码，再把 `.tools/acados-build-x86_64/model/generated` 复制到板端。执行板端构建时，用 `TRANSCAR_ACADOS_GENERATED` 指向复制后的目录。共享库由板端编译，默认启动前会检查库能否加载。

## 运输和电梯导航

- 平时运输使用 `hybrid_astar_planner/PosePlanner` 全局规划和 `mpc_local_planner/MpcLocalPlannerROS` 局部跟踪。实车默认与已验证的离线仿真使用同一套 acados SQP-RTI、部分凝聚 HPIPM、20 Hz 及分段换向配置。MPC 使用 1.2 m 轴距、后轴参考点、车辆多边形和代价地图碰撞检查。底盘接口继续接收 m/s 和前轮转角 rad。
- 自动电梯流程在门开启后向 `/in_elevator/goal` 派发进梯动作。配置了出梯点时，目标层定位就绪后复用同一动作入口。进出梯底盘速度限幅为 0.10 m/s。手动接管、停止和里程计中断会取消该动作。自动流程仍以位姿、朝向、有效轮速和稳定时间判定到点。未配置出梯点的旧项目继续走原有出梯流程。
- 平台的 `navigation/in_elevator/goal` 独立操作需要显式自动模式、新鲜定位且无进行中的运输任务。这条独立指令由现场操作者确认门已完全开启，自动跨层任务则沿用调度的门联锁。
- 普通目标入口和全局轨迹话题分别为 `/move_base_simple/goal` 和 `/move_base/GlobalPlanner/plan`。MPC 局部轨迹通过 `/move_base/MpcLocalPlannerROS/local_plan` 查看。

## 设备配置及来源

| 项目 | 配置 | 依据 |
| --- | --- | --- |
| ROS 主控 | `192.168.8.192:11311` | 板子 eth0 与原 ROS 配置 |
| 雷达接收网卡 | eth1 `192.168.1.5/24` | 板子现有配置 |
| MID360s | `192.168.1.136` | `livox-config-backups/MID360s_config.before-20261119.json`、`transCar.zip`，现场 ping 可达 |
| PLC 网卡 | eth2 `192.168.6.102/24` | 板子现有配置 |
| PLC | `192.168.6.6:502` | 原调度配置，现场 ping 可达 |

只更新新工程的 `ros/navigation/src/livox_ros_driver2/config/MID360s_config.json`，不修改雷达固件 IP。
MQTT 身份和底盘寄存器协议沿用本次导入包，配置内的认证信息不复制到本文。

2026-11-30 卷尺手测，轴距约 1.20 m，尺寸和外参待现场复测验收。`base_link` 是后轴中心的地面投影点，
+X 指向前单轮，+Y 向左，+Z 向上。车辆行驶参考点、导航目标点和 footprint 均使用这个原点。
车体外缘为 X ∈ [−0.65, 1.57] m、Y ∈ [−0.555, 0.555] m，总长 2.22 m、总宽 1.11 m，几何中心 X = 0.46 m。

雷达外参配置见 `ros/scheduler/src/tile_scheduler_cpp/config/rk3588_lio.yaml`。
`base_link → base_laser_link` 平移为 (1.54, 0, 0.247) m，roll、pitch、yaw 沿用 0 rad。
MID360 底部安装面离地 0.20 m。雷达坐标原点高度 0.247 m 用于静态 TF 与 Super-LIO 外参。
旧标定下保存的进出梯点位，应在新标定下重新核对停车参考点。

实车默认采用 `map → odom → base_link → base_laser_link`。

- Super-LIO 用 MID360 点云和 IMU 的 ESKF 状态同步发布 `/lio/odom` 和动态 `odom → base_link`。导航用的 `/odom` 转发同一份消息。调度位姿和平台历史轨迹经 TF 转到 `map`。
- 固定地图模式下，实车入口发布静态单位变换 `map → odom`，并按标定发布静态 `base_link → base_laser_link`。切图或重定位可以重置 Super-LIO 状态，`odom` 可能跳变。时间参数为 `/use_sim_time=false`。
- PLC 轮速融合默认关闭。确认 D834/D836 两路有符号轮速、量程和故障位后，可用 `lio_wheel_fusion_localization:=true` 启用。Super-LIO 仅在重定位模式融合 `/chassis/wheel_twist` 的纵向速度。调度按两个后轮反馈的平均值发布该观测，方差由 `lio_wheel_linear_variance` 配置，默认 0.04 (m/s)²。
- 调度从相同的 PLC 反馈独立发布 `/chassis/navigation_wheels`。acados 取两个后轮的平均速度，`move_base` 要求双轮同时停稳才能换向。读数缺失、过期或 PLC 报相关故障时不能据此放行。D838 的定义尚待现场复核，控制器继续以上一周期舵角指令为基准。

平台的普通地图目标默认使用 `frameId: "map"`。已经保存的进出梯点位应核对其坐标系，再用于跨层联调。`odom` 表示本次启动的局部里程计坐标，适用于在该坐标系内取得的短程目标。

## 启动

默认启动真实雷达、调度和导航，LIO 等待 APP 发起建图或选择定位地图。

```bash
bash scripts/real_robot.sh
```

也可使用新工程的 `ros/scheduler/start.sh`。按 Ctrl+C 退出整套节点。
启动会连接实际 PLC 和 MQTT，先确认现场允许接管，且没有其他使用同一 MQTT 身份的调度进程。
视频推流需独立发布 `sensor_msgs/Image`，并在调度覆盖配置中设置 `srs_video_image_topic`。

实车与仿真的 MPC 控制、底盘指令转发均以 20 Hz（50 ms 周期）为目标。实车 Modbus 底盘线程也按
20 Hz 轮询，在有效运动期间每周期写入速度和转角并读取反馈。指令超时停车逻辑保持生效。
验收时测量行驶期间的 `/cmd_control`、`/cmd_vel` 及 PLC 速度和转角写入周期。
PLC 写入周期可用 `velocity_trace_*.csv` 中 `event=write` 的相邻 `wall_ns` 时间戳计算。
`Slow navigation command` 分别记录代价地图锁等待时间和局部规划耗时，供排查超出 50 ms 预算的周期。
实车默认按单字写入，自动前进 `+0.10 m/s` 对应 D804 `+10`。此前现场两次自动任务
使用 D804 `-10` 时，车辆实际后退。后续试跑中，自动正转角写成 D806 负值时车体右转，
因此实车默认也按原符号写自动转角。`automatic_speed_sign`、`automatic_steering_sign`
分别控制自动指令的符号，手动指令继续沿用既有映射。`motion_register_words` 决定两个模式使用的字宽，
取值 1 或 2。双字采用有符号 32 位低字在前，避免切换模式时留下上一次指令的高字。
现场确认 PLC 按旧自动导航的双字格式和正号读取后，可使用以下配置启动。

```bash
bash scripts/real_robot.sh \
  automatic_speed_sign:=1 automatic_steering_sign:=1 motion_register_words:=2
```

回查历史编码可传 `automatic_speed_sign:=-1 automatic_steering_sign:=-1`。
转向方向和单位通过前轮实际动作独立确认。最近试跑中 D838 始终为零，需要核实反馈地址及定义。

直接进入建图（不启动导航）：

```bash
bash scripts/real_robot.sh lio_mode:=mapping navigation:=false
```

指定已有地图进入定位（`map_name` 不带 loc_/plan_ 前缀及扩展名）：

```bash
bash scripts/real_robot.sh \
  lio_mode:=relocation map_dir:=/absolute/path/to/maps map_name:=site_f1
```

地图目录需同时有 `loc_site_f1.pcd` 与 `plan_site_f1.pcd`。加载后通过 APP 或 RViz
给定 `/initialpose`，等待本次定位成功，再执行导航任务。切换建图/定位由既有模式管理器完成。
业务状态、地图和日志默认位于 `ros/scheduler/temp/real/`。已有部署的路径选择见 [目录迁移](PROJECT_LAYOUT.md)。

## 开机自启

在 RK3588 上完成实车构建后，从板端项目根目录注册 `transcar-robot.service`。
先停掉同一 MQTT 身份的手动启动进程，并禁用对应的旧自启入口。服务使用运行 `sudo`
的板端账号，可在命令末尾显式指定另一个具有项目访问权限的非 root 账号。

```bash
sudo bash scripts/install_autostart.sh
systemctl is-enabled transcar-robot.service
```

注册后从下一次开机生效。服务在网络就绪后调用现有实车入口，启动雷达、调度和导航，LIO 以 `idle`
等待 APP。异常退出后由 systemd 重启。手动启动与自启共用同一项目的实例锁。
如 ROS 主控地址与默认部署不同，可在 `/etc/default/transcar-robot` 设置
`TRANSCAR_ROS_MASTER_URI` 和 `TRANSCAR_ROS_IP`。

```bash
sudo systemctl start transcar-robot.service
systemctl status transcar-robot.service
journalctl -u transcar-robot.service -b
sudo systemctl disable --now transcar-robot.service
```

以上命令依次用于立即启动、查看状态、查看本次开机的日志和停用。启用后实车服务会连接现场设备，
请在允许接管时立即启动或重启板端。

## 验证入口与范围

```bash
source scripts/env_real.sh
/usr/bin/python3 scripts/check_real_deployment.py
```

该脚本使用独立 `127.0.0.1:11321` ROS master，接收真实雷达/IMU，并关闭调度 PLC 通信和
外部 MQTT、电梯及文件服务。检查 LIO、LaserScan、静止 PCD 保存、模式切换与地图重载。
该静态检查关闭 PLC 通信和轮速融合，验证 MID360 与 Super-LIO 的定位链路。
测试地图和结果写入 `logs/deploy/stationary_*/`，不发送行驶目标、不覆盖业务地图。
测试时不要同时运行另一套雷达驱动。该静止检查不等于 APP 联调、移动建图或实际导航验收。

正常实车模式下，双轮反馈就绪且完成定位后，可用下列只读命令核对 TF 和里程计。

```bash
rosrun tf tf_echo odom base_link
rosrun tf tf_echo map odom
rosrun tf tf_echo base_link base_laser_link
rostopic echo -n 1 /odom
```

实车验收应检查直行、倒车和转弯时的轮速符号，核对切图停车、重定位及恢复导航时的位姿。

可选 `super_lio_loop` 在此板子缺少 GTSAM 4.2，使用轻量后端；APP 当前启动的
`tile_3d_lio.launch` 建图/重定位主链未启用该回环后端。

## 2026-11-27 验证结果

- ARM64 Release 构建成功，`transCar` 与 `work/TileCarrier` 均完成，`sim_ws` 无构建产物。
- 10 个关键可执行文件/插件库均为 ARM64，动态依赖完整，未加载旧工作空间的库。
  记录：`logs/deploy/artifact_check.json`。
- 四项既有 Super-LIO 测试通过：激光过滤、轮速计算、轮速 ESKF 与车体坐标变换。
  记录：`logs/deploy/lio_ctest.log`。
- 实车启动入口及建图/定位两种 LIO 配置解析通过，`ros/scheduler/start.sh` 使用同一入口。
- 真实 MID360s 静态测试通过：按确认的 +1.25 m 安装外参测试，一帧 20,064 点，收到 94 帧点云、1,794 帧 IMU、56 帧 LIO 里程计和
  71 帧 LaserScan；里程计为 `map/base_link`。导航插件加载并提供 `/move_base/make_plan` 服务，
  静止 PCD 保存、切换定位模式、定位图和二维栅格重载成功。
  记录：`logs/deploy/stationary_20261127_142654/results.json`；保存地图也在该目录。
- 测试期间 PLC 通信关闭，不发送行驶目标。测试结束所有节点退出，未留下运行中的实车调度。

尚未验收：人工初值后的持续定位质量、移动建图、真实 APP 完整流程、底盘指令/轮速反馈和行驶导航。
PLC 的本次验证仅为 ping 连通，未读写其 Modbus 寄存器。


## 同事版导航实车对照

同事版导航需要单独提供的源码目录 `ros/original_navigation/` 及兼容当前 Livox/Super-LIO 链路的依赖。旧源码若仍引用 Slamware，需先移除该依赖。2026-11-29 的源码副本缺少该目录。补齐后，首次构建或已有实车构建不可用时先运行 `bash scripts/build.sh --robot-only`。

```bash
bash scripts/build.sh --original-navigation
bash scripts/real_robot.sh navigation_profile:=original
```

同事版 LIO 发布 `map → odom → base_laser_link`，实车入口再发布雷达到 `base_link` 的零变换。原版路径跟随器输出前轮转角，实车入口把它接入调度的 `/cmd_vel`，并禁用原版直写 PLC 的控制器。APP 选图、建图及保存继续使用一体包的地图栅格适配，当前调度负责停车和底盘超时保护。

两种模式共用 `ros/scheduler/temp/real/state/` 中的 APP 项目和已保存地图。同事版的运行日志和建图工作目录保存在 `ros/scheduler/temp/real_original/`。切换模式前停车并退出当前进程。执行 `bash scripts/real_robot.sh` 即可回到默认导航。

只解析启动节点时可用：

```bash
bash scripts/real_robot.sh navigation_profile:=original offline:=true start_lidar:=false --nodes
```

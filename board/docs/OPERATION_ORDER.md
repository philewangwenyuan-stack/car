> 当前采用 WSL 单机部署，请先按 [LOCAL_WSL.md](LOCAL_WSL.md) 操作。下文双机流程保留供历史参考。

# 仿真联调操作顺序

工程根目录以 `/path/to/board` 为准。先读 `BUILD_AND_TEST.md` 的实际验证结果；编译通过不等于双机/真实APP/避障验收通过。

## 1. 先在笔记本复现离线测试

ROS终端保持conda环境未激活，`python3`应为系统Python3.8。

```bash
cd /path/to/board
source scripts/env.sh
python3 scripts/smoke_test.py
# 上一步成功生成PCD后，再验证重定位和导航
python3 scripts/navigation_smoke.py
```

测试自建独立ROS/Gazebo Master，使用127.0.0.1模拟PLC和独立状态目录；结束会关闭自己启动的进程。不连接云端MQTT、文件平台、电梯或真实PLC。
第一个脚本经原MQTT JSON解析器的ROS传输入口测试手动、使能、急停和地图保存。这个入口是现有源码已有的兼容传输口，不代表真实平板或云MQTT已通过。
第二个脚本读取第一个脚本保存的两张PCD，启动原重定位/导航，用人为粗略初值做重定位。Gazebo真值仅做运动评估，没有发布到定位TF或里程计。

## 2. 两机部署与重新编译

当前生成的是笔记本x86_64二进制，不能直接复制给RK3588运行。
RK3588部署源码时排除：所有 `build*`、`devel*`、`install*`、`.tools`、`logs`、`backups`、旧地图运行状态。保留并另行备份RK3588已有地图和temp状态。
RK3588使用原Noetic环境，安装其本机架构的缺失依赖后，在工程根目录运行：

```bash
./scripts/build.sh --robot-only
```

`--robot-only`仍构建原调度、Super-LIO和导航，并生成统一入口；不编译Gazebo插件，RK3588不运行Gazebo。
笔记本完整构建用 `./scripts/build.sh`。构建日志见 `logs/build-full.log`；原build/devel不作为本版验证产物使用。
本次本地补充依赖的包名/版本在 `logs/local-build-dependencies.txt`，RK3588需要安装对应ARM64版本。不得复制 `.tools/build-deps` 中的x86库。
两机每个终端均先运行 `source scripts/env.sh`，确认 `rospack find tile_scheduler_cpp` 与 `rospack find super_lio` 指向本工程。

## 3. 配置双机网络

本次读到WSL使用NAT：172.22.80.209/20，到192.168.8.192经172.22.80.1。这是检测结果，不是已验收的RK可回连地址。
ROS1不仅使用11311，还会让两机按节点通告地址动态回连；仅转发11311不足以保证通信。

建议在支持镜像网络的Windows11/WSL上配置mirrored，使RK能访问笔记本有线侧地址；或者由网络管理员配置明确的双向路由。停止所有仿真后再做WSL重启操作，不在构建/建图过程中执行 `wsl --shutdown`。
Windows/Hyper-V防火墙需允许来自RK3588地址的ROS TCP回连及模拟PLC端口1502；不要将真实PLC端口502作为模拟端口。

在Windows/WSL核对实际接口后确定 `SIM_IP`。两机均用同一个SIM_IP值，且它必须能被RK访问；下面不能直接照填当前NAT地址。

先在RK开ROS Master：

```bash
source /opt/ros/noetic/setup.bash
export ROS_MASTER_URI=http://192.168.8.192:11311
export ROS_IP=192.168.8.192
roscore
```

其他终端设置同一个ROS_MASTER_URI；RK的ROS_IP为192.168.8.192，WSL的ROS_IP为SIM_IP，并 `unset ROS_HOSTNAME`。
先双向发布/订阅一个std_msgs/String小话题，再互换发布端；同时验证服务调用与 `rosnode info` 回连。通过后才传点云。
地图和业务状态由RK调度/LIO服务管理，文件在RK；WSL不需要复制这些地图供算法使用。

## 4. 启动仿真主机

笔记本终端：

```bash
cd /path/to/board
source scripts/env.sh
# 在本终端输入已核实的SIM_IP；read后粘贴地址并回车
read -r SIM_IP
python3 scripts/transcar.py --mode sim --role simulator --plc-host "$SIM_IP" --ros-ip "$SIM_IP"
```

没有图形环境时加 `--headless`。该进程运行Gazebo、车辆、模拟雷达/IMU和模拟PLC。
此时应出现 `/clock`、`/livox/lidar`、`/livox/imu`、`/sim/joint_states`、`/sim/ground_truth`。只有Gazebo发布clock。
模拟参数不得与真实雷达驱动同时发布到相同topic，Gazebo真值不接入最终定位链。

## 5. 启动RK调度和建图

RK另一个终端（不重复启动roscore）：

```bash
cd /path/to/board
source scripts/env.sh
read -r SIM_IP
python3 scripts/transcar.py --mode sim --role robot --plc-host "$SIM_IP" --ros-ip 192.168.8.192 --lio-mode mapping
```

正常连接真实APP时不要加 `--offline`；MQTT继续使用原配置和原设备编码，确保没有另一份同设备编码调度同时运行。
核对：

```bash
rosparam get /use_sim_time
rosparam get /tile_scheduler_cpp/chassis_modbus_tcp_host
rosparam get /tile_scheduler_cpp/chassis_modbus_tcp_port
rostopic echo -n 1 /tile_chassis/modbus_connected
rostopic hz /livox/lidar
rostopic hz /livox/imu
rostopic hz /lio/odom
```

预期：use_sim_time=true；PLC主机为SIM_IP、端口1502、连接状态true。不得显示192.168.6.6或502。

## 6. 平板手动驾驶与状态

1. 平板连接原设备，确认调度在线；在 `ros/scheduler/temp/logs/mqtt.log` 检查请求/回复。
2. 选择手动模式，低速0.15m/s测试前、后、左、右，观察Gazebo实际运动和左右轮速/转角反馈。
3. 松开摇杆，应超时停车；断开操控通信也应停车。
4. 触发APP急停，车辆停车后持续摇杆不能恢复运动。
5. APP异常复位，确认PLC急停状态清除后再显式选择模式和重新下发命令。

源码中的控制模式对应 `/control/mode`（manual/automatic或1/0）。手动对应 `/control/manual`；急停 `/chassis/emergencyStop`；复位 `/chassis/faultReset`。完整前缀为 `rg/cloud/deviceCtrl/{devCode}/`。
这一版把自动模式作为接收导航命令的使能；手动模式拒绝导航命令，任务停止/暂停与急停可以再次关闭导航入口。启动默认手动，切到自动不会凭空生成运动指令。
如果APP界面的“使能”实际发送的是其他topic，以mqtt.log实际收包为准，不能仅凭按钮名称认为已使能。

## 7. 原程序建图、保存和重定位

手动驾驶覆盖整个测试区域，建议完成闭环并覆盖准备导航的起点/终点。雷达在车前缘、后方不可见，不能只在原地采几帧就认为车后方也已建图。
通过平板保存地图，确认 `plan_名称.pcd` 和 `loc_名称.pcd` 实际生成且非空；平板保存还需要有效projectId、floorId等原业务字段。
地图位置以RK实际persist_state_dir项目目录和服务返回值为准。

若用命令单独验证原服务，在RK执行，先选定实际目录并创建：

```bash
mkdir -p $PWD/maps/sim_floor
rosservice call /lio/get_3dmap "{cmd_id: 0, enable_filter: false, map_dir: '$PWD/maps/sim_floor', map_name: 'test_map'}"
```

切换到重定位可以用平板已有流程或 `/tile_lio_mode_manager/enter_localization` 服务。要进入导航阶段，停止RK robot角色进程，保持Gazebo与roscore运行，再以 `--lio-mode relocation --navigation` 启动同一入口。
**关键顺序：重定位节点启动 → 设置定位地图 → 设置二维图 → 给初始位姿 → 等待重定位输出 → 导航。仅给launch的地图名不会自动加载loc地图。**

```bash
rosservice call /lio/set_loc_map "{map_path: '$PWD/maps/sim_floor', map_name: 'test_map', create_dir: false}"
rosservice call /pcd2pgm/get_pgm "{map_path: '$PWD/maps/sim_floor', map_name: 'test_map', create_dir: false}"
```

平板选择当前楼层/地图时，原 `floor/setCurrent`、`map/importToRadar` 流程负责加载项目地图；可以继续使用，不必另外复制业务实现。
初始位姿用平板重定位操作或RViz的2D Pose Estimate，粗略指到地图中的当前位置。不要订阅Gazebo真值来自动填写位置。
检查 `/lio/odom` 连续更新、`map→odom→base_laser_link→base_link` TF 连通、`/map`有有效宽高；查看日志确认ICP成功。质量、轨迹误差和多初值重定位仍须单独验收。

## 8. 原导航目标与任务

RK使用统一入口开启导航：

```bash
python3 scripts/transcar.py --mode sim --role robot --plc-host "$SIM_IP" --ros-ip 192.168.8.192 --lio-mode relocation --map-name test_map --map-dir $PWD/maps/sim_floor --navigation
```

执行上一节的实际地图加载与初始位姿步骤（APP项目图优先走原APP流程）。
等待move_base的action server就绪，确认 `/move_base/make_plan` 服务和 `/move_base/status` 已出现；不能只看 `/move_base_simple/goal` 有订阅者就立即发送，启动早期目标可能丢失。
先由平板发送近距离、空旷且在已建图范围内的 `/navigation/goal`，frameId明确为map。该命令会设置自动模式、解除普通停车并使能导航入口。
随后检查 `/move_base/GlobalPlanner/plan` → `/local_path` → `/cmd_control` → `/cmd_vel` → PLC D804/D806 → 关节实际反馈。
angular.z在该链路为转角rad，不是rad/s。
先验证单点，再测试原APP任务创建/启动/暂停/继续/停止。最后验证障碍物、急停、断网和失去定位；这些项目必须记录实测停止距离、碰撞状态与任务结果。

## 9. 停止与实车切换

先在APP停车，再退出RK robot角色，最后退出Gazebo；不再使用时关闭roscore。
实车切换需停止仿真传感器、use_sim_time=false、恢复真实雷达/IMU和正确PLC地址，并使用已核验实车外参。当前机械临时值和仿真标定不构成实车验收；sim测试通过后不自动运行real模式。

## 到点判定和速度回溯

普通运输途经点在 0.30 m 内切换到下一目标。装卸和泊车使用 0.15 m、10° 的调度容差，左右轮均需低于或等于 0.02 m/s，定位在 0.4 s 窗口内保持稳定。车辆在导航期间连续 30 s 没有明显位移或转向时，调度向同一目标重新规划一次，再次无进展则暂停任务。通过地图和现场确认目标、航向及通道可通行后，可继续当前任务。参数在 `scheduler_cpp.yaml`。

每次启动在当前场景的 logs 运行目录创建 `velocity_trace_<启动时间>_<进程号>_<分卷>.csv`，每卷约 20 MiB。按 `task_id`、`floor_id` 和 `point_id` 筛选，以 `ros_ns`（仿真时间或 ROS 系统时间）作横轴。各行的 `event` 区分导航请求、成功写入底盘的指令、底盘轮速反馈和任务状态变化。画速度跟踪图时分别使用 `navigation_request.requested_mps`、`write.written_mps`、`feedback.left_mps` 和 `feedback.right_mps`，保留正负号。`body_speed_mps` 是按定位位移估算的车体纵向速度，同一 `pose_ns` 的定位样本只计算一次。空值表示该项没有有效样本。终端行驶摘要每 10 s 一次，空闲每 60 s 一次，启停和故障变化即时显示。`modbus_tcp.log` 保留完整报文，`mqtt.log` 可按请求或任务标识回溯，两个文件各保留最多 5 个历史分卷。

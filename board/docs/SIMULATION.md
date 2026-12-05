# 运输车仿真实施与验证记录

两层混凝土场景和施工电梯的入口、参数及验收记录见 [TWO_FLOOR_SIMULATION.md](TWO_FLOOR_SIMULATION.md)。

## MPC 多点换向

离线 Gazebo 导航启用 `carlike_maneuvers`。短距离位姿调整可以选择经过整车轮廓检查的 Reeds–Shepp 路径，
前进跟踪卡住时先确认停车，再比较不同曲率的倒车接入路线。候选须能到达原目标，
每段换向路径至少 0.45 m，并通过整车轮廓检查。MPC 每次只跟踪一个行驶方向，揉车限速 0.10 m/s。
换向前由 Gazebo 左右后轮转速确认停稳 0.30 s，控制时复核局部代价地图内整车即将扫过的范围。
换向点允许位置误差 0.05 m、航向误差 0.06 rad。终点沿用原导航目标的位置、航向和到点容差。
进梯动作单独启用对接模式，行驶中只允许单一方向的接驳路径。该动作完成或取消后解除对接模式。
RK3588 的开关默认关闭，需现场验证车尾和两侧的障碍覆盖及停稳反馈。

日期：2026-11-12。工程根目录 `/home/zhang/transcar_gazebo`。
更新：三个工程现已编译通过并进行了本机离线仿真。最新结果见 [BUILD_AND_TEST.md](BUILD_AND_TEST.md)，实际操作顺序见 [OPERATION_ORDER.md](OPERATION_ORDER.md)。下文中“缺少环境/未编译”的段落保留为首版实施历史，不代表当前状态。双机与真实APP仍未验收。

## 备份与改动

原始 work、transCar 完整备份：`backups/original-work-transCar-20261112.tar.gz`，校验见 `backups/SHA256SUMS`。
恢复时先解压到另一个空目录进行对比，不要覆盖正在运行的工程。
未改动原有 build/devel；后续必须使用重新构建的 devel_sim，旧二进制仍有旧的硬编码 PLC 出口。

- 导航 controller.cpp 已移除所有直接 PLC 连接/写寄存器，发布 `/cmd_vel`，其中 angular.z 是前轮转角 rad。
- 调度统一接收导航命令，要求任务使能且非手动、非急停；手动/自动共用 Modbus 编码。新增急停锁存与非法数值停车。
- sim 参数要求显式 IPv4、模拟 PLC 端口 1502，拒绝已知真实地址 192.168.6.6，无真实端点回退。
- 调度 launch 允许覆盖 PLC 地址；LIO 模式切换沿用原模式管理器，并传递统一标定。
- 修正路径跟踪器倒车角速度到转向角的换算；轴距读取 `/vehicle/wheelbase`。
- 修正 LIO `/scan` 的零时间戳；局部规划将扫描由雷达坐标变换到 base_link。机器人里程计速度转换到车体坐标并计入传感器杠杆臂。
- 新增 Gazebo 插件、SDF 模型、单层场景、模拟 PLC、统一入口、参数生成器。
- MID360S JSON 中雷达地址按用户确认修改为 192.168.1.10；接收主机仍是原配置 192.168.1.5，必须核验 RK3588 对应网口，不能用 192.168.8.192 直接替代。

## 实测与临时参数

仿真几何配置及测量来源见 `ros/simulation/src/transcar_sim/config/vehicle.yaml`。
2026-11-30 实测外廓为 X ∈ [−0.65, 1.57] m、Y ∈ [−0.555, 0.555] m。轴距约 1.20 m，
后轮轮距 0.80 m、轮径 0.50 m 沿用既有测量。两只后轮接受驱动扭矩，中央单前轮绕立轴转向，行驶时随地面滚动。
`base_link` 为后轴中心地面投影。雷达坐标原点为 (1.54, 0, 0.247) m，安装底面离地 0.20 m。
车体高度 0.65 m、车体质量 180 kg、轮质量 5 kg、轮宽 0.12 m、转向上限 0.8 rad 为仿真假设。
质量惯量、摩擦、驱动力、转向响应及光学采样均未标定。临时前向180°扫描与-7°~52°俯仰采样不代表厂家指标。
模拟 IMU 与雷达共置，标定为单位外参；实车保留原雷达/IMU 外参，必须单独核验。临时模拟电量100，不代表测量结果；油缸和辅助避障探头尚未建立物理模型，其反馈保持默认值，不宣称已验证。

修改参数后执行：

```bash
python3 ros/simulation/src/transcar_sim/scripts/generate_assets.py
python3 scripts/check_static.py
```

生成模型、规划轮廓、仿真标定和静态 TF。MPC 与代价地图用同一后轴基准的非对称轮廓。
可选 CMU 只支持居中矩形，使用能覆盖实测前后外缘的 3.14 × 1.11 m 包络。

## 构建和启动

当前环境 Ubuntu20.04 WSL，缺 ROS Noetic、Gazebo11、C++工具链；`sudo -n true` 返回需密码。构建记录见 `logs/build.log`，没有编译成功的产物。
需要具备 ROS Noetic、Gazebo11/gazebo_ros、catkin、Livox驱动及原工程依赖（PCL/Eigen/OpenCV/CURL/libmodbus等）；安装需要主机系统权限。准备后执行：

```bash
./scripts/build.sh
source /opt/ros/noetic/setup.bash
source scripts/env.sh
```

构建顺序为 ros/navigation → ros/scheduler → ros/simulation。新建 build_sim/devel_sim，避免沿用原机器绝对路径缓存。C++编译失败应先处理依赖和API差异，再运行仿真。
两机均需部署同版本工程，并按上述构建/加载相应包。RK3588 运行 `roscore`，ROS Master 为 `http://192.168.8.192:11311`。

以下 `SIM_IP` 是待填写的可从 RK3588 访问的 WSL 地址，不是已检测值：

```bash
# WSL：Gazebo、雷达/IMU、PLC；有GUI时省略 --headless
python3 scripts/transcar.py --role simulator --plc-host SIM_IP --ros-ip SIM_IP --headless
# RK3588：调度、Super-LIO；此阶段先建图，不开启导航
python3 scripts/transcar.py --role robot --plc-host SIM_IP --ros-ip 192.168.8.192 --lio-mode mapping
```

APP 仍使用原设备编码和 MQTT 业务协议。接入平台前确认当前设备会话由这一份 RK3588 调度独占，避免相同设备编码会话相互顶掉。
先完成 APP 与手动驾驶阶段，再由 APP 保存地图；地图文件保留在 RK3588 调度 persist_state_dir 下。服务请求中的路径属于服务端文件系统，不使用 `~`。
随后重定位启动并启用导航：

```bash
python3 scripts/transcar.py --role robot --plc-host SIM_IP --ros-ip 192.168.8.192 --lio-mode relocation --map-name MAP_BASE --navigation
```

MAP_BASE 对应 `loc_MAP_BASE.pcd` / `plan_MAP_BASE.pcd`；APP 项目地图仍按原调度目录和服务加载，不要求复制到 WSL。
real 模式只在 RK3588 启动，要求显式提供已核验的标定 YAML：

```bash
python3 scripts/transcar.py --mode real --role robot --plc-host 192.168.6.6 --ros-ip 192.168.8.192 --calibration /absolute/checked-real-lio.yaml --lio-mode relocation --map-name MAP_BASE --navigation
```

real 标定是 `/lio` 参数结构，至少包含正确的 lidar_imu 与 odom_robo；不能把 sim_lio.yaml 当实车标定。
统一入口对 real 模式不自动认可临时标定。雷达安装尚未核验，因此实车运行未获验收。

## ROS、多机和时钟

- 选择能双向访问的 ROS_IP，ROS_HOSTNAME 由入口清除；禁止将 WSL 内部 NAT 地址当作 RK3588 可达地址。
- 同时检查节点XMLRPC/TCPROS回连，不只测试11311。先做双向小话题和服务调用，再做点云吞吐。
- Windows双网卡应确认到192.168.8.192的路由走有线；WSL镜像网络/防火墙须在Windows侧配置，当前未访问该设置。
- sim 全局 use_sim_time=true，只有 Gazebo 发布 /clock；real=false。禁止同一 ROS Master 混跑 sim 和真实传感器。
- 暂停 Gazebo 时，PLC的墙上时间反馈看门狗停车；恢复时需新鲜反馈及新命令。
- LIO拥有 map→odom→base_laser_link，统一入口发布 base_laser_link→base_link。模型插件不发布定位TF。
- `/sim/ground_truth` 只评估，导航 `/odom` 来自 `/lio/robo/odom`，不接真值。
- 若停止 LIO 或重置 Gazebo，应停止导航并重新初始化 LIO，当前不支持无缝时间倒跳恢复。
- 部署时还应以主机防火墙阻断仿真控制进程访问真实PLC地址；目前只完成源码移除直连和入口防护，未修改Windows/RK防火墙。

## 雷达和IMU兼容边界

插件在每5ms采样时刻执行射线检测，每批48点，组帧约10Hz；不同批次随车运动产生不同采样姿态。每点offset_time为相对header.stamp的纳秒，点坐标是采样时的传感器坐标。并非瞬时点云伪造点时间。
IMU在相同时间轴输出含重力的比力m/s²和角速度rad/s，位置与雷达共置。暂不模拟噪声、偏置、传输延迟、真实Livox扫描花纹。
旧版嵌入CustomMsg与driver2 CustomMsg经规范化消息定义计算，MD5同为 e4d6829bdfe657cb6c21a746c86b21a6。消息负载一致；仍须实际验证ROS订阅连接及Super-LIO同步/初始化/去畸变，不能仅凭MD5判定建图兼容验收通过。

## 分阶段结果

| 阶段 | 实际结果 | 证据/阻塞 |
|---|---|---|
| 基线 | 完整备份、参数来源、启动关系审计完成 | backups/SHA256SUMS、INTERFACE_AUDIT.md |
| APP通信 | MQTT保持原实现；模拟PLC协议已测试；真实APP未联调 | logs/plc-tests.log；无RK/APP运行会话 |
| 手动驾驶 | 控制出口和反馈代码落地；未进行Gazebo驾驶 | C++未编译，缺ROS/Gazebo及免密安装权限 |
| 建图重定位 | 传感器插件和模式管理配置已准备；未建图 | 无运行rosbag/PCD，不报告误差 |
| 自动导航 | 原导航接统一出口；坐标/转向修正；未验收 | 依赖前面各阶段，不报告目标点成功 |

协议9项通过：正反向、驻车、命令超时、反馈超时、急停锁存、实际反馈不回显命令、异常码、真实TCP分包与事务号。
静态检查通过：XML/Python语法、实测尺寸、移除导航直连、sim防护、独立真值、Livox负载MD5。该检查不是C++编译或物理验证。
下一轮运行验收必须记录：APP请求/回复；正反向转弯轨迹及左右轮速；急停停止时间/距离；点时间与IMU覆盖；PCD真实落盘/重新加载；不同初值重定位误差；目标点/动态障碍/停车/急停/断网测试。

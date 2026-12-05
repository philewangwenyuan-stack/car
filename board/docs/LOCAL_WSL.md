# WSL 单机仿真操作

当前部署：Gazebo、模拟 Livox/IMU、模拟 PLC、work 调度、Super-LIO 和原导航全部运行在 WSL。RK3588 无需参与。

APP ⇄ 原 MQTT Broker ⇄ WSL 调度 → 本机 Modbus PLC → Gazebo；Gazebo 雷达/IMU → Super-LIO → 原导航 → 调度使能 → PLC。

## 1. 平板准备

WSL 已实测能连接原 Broker `14.18.91.10:1883`。账号沿用原工程，本文不重复密钥。平板和 WSL 都能访问该 Broker 即可，无需同一 Wi-Fi、WSL 入站端口映射或 ROS 多机配置。

仿真直接继承 `ros/scheduler/src/tile_scheduler_cpp/config/scheduler_cpp.yaml` 中的设备编号、Broker、客户端 ID 和账号密钥，当前设备编号为 **`XM00013326072415543179801`**。`local_scheduler.yaml` 仅配置仿真 APP 入口兼容，不覆盖或复制账号密钥；以后修改原配置，仿真也会使用对应值。APP 继续选择已有运输车，无需添加或重新绑定设备。

**实机调度与仿真调度只能运行一个。** 启动仿真前先停止 RK3588 上原调度进程及其自动重启服务（如有）；使用实车前先在 WSL 仿真终端按 Ctrl+C 并等调度退出。仅关闭 APP 或切换手动模式不会断开另一个调度的 MQTT。相同设备编号会共用控制主题；相同自动客户端 ID 还可能使连接互相挤下线。

沿用原协议：

| 方向 | 主题 |
|---|---|
| APP→调度 | `rg/cloud/deviceCtrl/XM00013326072415543179801/<命令>` |
| 调度→APP 状态 | `rg/cloud/deviceData/002/XM00013326072415543179801` |
| 在线状态 | `rg/cloud/deviceState/002/XM00013326072415543179801/online` |
| 命令回复 | `rg/cloud/deviceCtrl/XM00013326072415543179801/<命令>/reply` |

## 2. 电脑只启动一次

在 WSL 终端运行（ROS 使用系统 Python；先退出已激活的 conda 环境）：

```bash
cd /path/to/board
bash scripts/local_sim.sh
```

在线 APP 模式默认从 HNLBZF 三层启动，包含车辆、雷达、IMU、模拟 PLC、调度和导航节点。Super-LIO 初始待命，由 APP 下发建图或定位指令后启动。无图形窗口时加 `--headless`。两层物理电梯用 `--scene two_floor`，单层场景用 `--scene single_floor`。两层场景详情见 [TWO_FLOOR_SIMULATION.md](TWO_FLOOR_SIMULATION.md)。

本机默认使用 Gazebo GPU 雷达（`gpu_ray`）。即使加了 `--headless`，Gazebo 服务端仍需可用的 OpenGL。本机入口检测到 WSLg X11 套接字后会让服务端使用 WSLg 的 `:0` 显示。要指定其他服务端显示，可设置 `TRANSCAR_GAZEBO_SERVER_DISPLAY`，需要认证时一并设置 `TRANSCAR_GAZEBO_SERVER_XAUTHORITY`。没有可用的渲染显示时，用 `--headless --lidar-backend cpu` 启动。

无界面 CPU 模式默认不使用 SSH 转发的显示，也关闭间接 GL。Gazebo 服务端退出时，启动器会关闭本次仿真。排查缺少 `/map` 时先检查 `/clock`，再确认 `/tile_lio_mode` 已进入 `mapping` 或 `relocation`。

本机入口设置 `ROS_MASTER_URI=http://127.0.0.1:11311`、`ROS_IP=127.0.0.1`，使用 Gazebo `/clock`。PLC 仅监听 `127.0.0.1:1502`。两层模式通过 Gazebo 关节反馈驱动电梯，单层模式使用本机模拟信号。常规入口启用 MQTT 和原文件服务，文件服务的本地目录为 `runtime/two_floor/state`（单层为 `runtime/local/state`）。离线测试模式关闭外部文件服务。导航节点需要地图和有效定位才能接收目标。

### MPC 离线跟踪回归

仿真导航和跟踪回归默认使用 acados。首次在本机运行时，先用 `bash scripts/build_acados.sh` 构建本机架构的求解器库，再用 `bash scripts/build.sh` 构建项目。用 `--mpc-solver ipopt` 可运行对照。如需重复同一组回归，
为每次测试指定不同的名称。脚本自启独立 ROS master、Gazebo 和模拟 PLC，通过本地 ROS 模拟 APP 请求。

```bash
source scripts/env.sh
python3 scripts/heading_workflow_smoke.py --tracking-run mpc-check-01
```

记录保存在 `logs/mpc-tracking/mpc-check-01/`，包括实际生效限速、横向误差、终点误差和转向变化。
低速进梯目标在单层开阔区域执行，用于校验 MPC 入口与限速。门槛和升降流程需结合两层场景验证。

2026-11-30 在 WSL 用实际 MPC 插件、合成代价地图和车式运动学反馈对比参数。调整后转向速率上限为
0.38 rad/s，加速上限为 0.25 m/s²。最终配置的终点容差为 0.12 m 和 0.10 rad。
普通仿真速度默认 0.25 m/s，与实车 MPC 配置一致。

| 用例 | 横向误差 P95，原参数 → 调整后 | 转向指令速率 P95，原参数 → 调整后 |
| --- | ---: | ---: |
| 90° 转弯 | 4.7 → 6.4 cm | 0.507 → 0.385 rad/s |
| 窄通道 | 0.7 → 1.0 cm | 0.225 → 0.234 rad/s |
| 倒车 | 6.3 → 6.6 cm | 0.494 → 0.357 rad/s |

对比用例中，两组参数各完成三条目标。表中的横向误差以对应全局规划线为参考。
局部求解失败时，当前导航会按实际当前位置重新规划同一目标。另一次 WSL 复跑中，
150 次求解的 CPU 耗时 P95 为 28.5 ms，最大值为 71.7 ms。

Gazebo 使用真实流程的 Super-LIO 定位和模拟 PLC。重规划修复后，运输弯道测试横向误差
P95 为 5.2 cm，终点误差约 3.9 cm、0.44°，停稳轮速约 0.004 m/s。
随后发送的第二个运输点被代价地图判定为占用，规划拒绝该目标。
单层开阔区域的低速进梯目标收到成功回执，底盘指令峰值为 0.10 m/s。
横向误差 P95 为 3.3 mm，停稳后的终点误差约 8.8 cm、2.15°。
约 0.65 m 的目标耗时 47.2 个仿真秒，统计到 5 次超过死区后的转向方向切换。
两层门槛、完整跨层运输和实车尚未验收。

## 3. 平板操作顺序

1. 选择原来的运输车设备，确认上线和状态刷新。
2. 用原建图入口下发建图指令（实测现有 APP 使用 `map/clearLive`，仿真已兼容并启动 Super-LIO）；等待建图模式就绪，再切手动、低速驾驶采图。雷达只看前方，要实际行驶覆盖工作区域；原地扫描可能使车体当前位置落在生成地图之外，导致导航失败。
3. 停车后在 APP 中保存地图，保留原有项目/楼层/地图信息，等待 `map/save` 最终成功回复。
4. 用 APP 选择已保存地图并加载/切换楼层。由原调度切换定位节点、加载定位 PCD 和导航栅格；不需要重启仿真。
5. 通过 APP 重定位入口给定粗略位置和朝向，等定位成功后打开导航使能、发送目标或任务。
6. 在 APP 中测试手动接管、停车、急停和复位。

具体按钮名称以现有 APP 为准；代码原有协议如下，未新增必需的 APP 指令：

| 功能 | 原命令后缀 / 必要字段 |
|---|---|
| 开始建图 | 现有 APP：`map/clearLive`，带 `projectId`；也保留 `radar/mode/mapping` |
| 保存地图 | `map/save`：`projectId`、`mapId`、`floorId`，可带 `mapName`、`floorName` |
| 加载地图 | `map/importToRadar`：`projectId`、`mapId`，可带 `initialPose:{x,y,headingDeg}` |
| 切换楼层 | `floor/setCurrent`：`projectId`、`mapId`、`floorId`；等待重定位完成 |
| 切换定位模式 | `radar/mode/localization`；仅切模式，不能替代地图加载 |
| 手动重定位 | `radar/relocalization`：`hasInitialPose:true`、`x`、`y`、`headingDeg` |
| 目标点 | `navigation/goal`：`frameId`、`x`、`y`、`headingDeg` |

重定位初值必须由 APP 操作人员提供；不会读取 Gazebo 真值进行定位。仅发送“不带初值的重定位请求”会被原调度拒绝。平板原有按钮是否实际发送上述字段，需要现场确认。

APP 保存的 PCD 和地图元数据进入当前场景的 `state/projects/<项目>/map_states/<地图>/`。APP 云上传和下载依赖平台服务可达、APP token 有效以及项目权限。

## 4. 可选的电脑调试入口

独立建图、导航和离线 APP 模式默认使用两层场景。用 `--scene hnlbzf` 可进入 HNLBZF 三层。车辆从三层出发，施工电梯为静态模型，调度状态存放在 `runtime/hnlbzf/state`。

电脑可用 `bash scripts/local_sim.sh mapping --map-name my_map` 和 `navigation --map-name my_map` 独立调试，建图和导航时选择同一个场景。备用服务工具 `scripts/local_map.py` 根据当前场景使用 `maps/two_floor`、`maps/hnlbzf` 或 `maps/local`。APP 项目地图通过平板地图管理保存。

## 5. 日志与重复验证

无需连接云端的 APP 指令流程验证（经原 ROS 测试传输入口）：

```bash
cd /path/to/board
source scripts/env.sh
/usr/bin/python3 scripts/app_workflow_smoke.py
```

该测试在同一次启动内依次执行待命、APP 开始建图、手动驾驶采图、项目地图保存、加载重定位、目标点和停车；不调用电脑地图准备工具，不连接真实 MQTT，也不会向实车发送指令。结果位于 `logs/app-workflow/results.json`。真实平板 UI 仍需现场验证。

以下两个历史测试会真实连接 Broker，仅在确认实机调度停止后使用：

```bash
cd /path/to/board
source scripts/env.sh
/usr/bin/python3 scripts/local_mqtt_smoke.py
/usr/bin/python3 scripts/local_navigation_smoke.py
```

测试会真实连接现有 Broker，使用原设备编号；先停止实机调度，也不要与手动运行的本机仿真同时执行。结束会关闭其启动的节点。第一个覆盖同名 `mqtt_test` 测试地图，但不覆盖 `my_map`。测试使用独立 ROS 端口，保留运行日志与 JSON 结果：

- `logs/local-mqtt-smoke/results.json`：传感器、真实 MQTT、手动驾驶、使能、急停、地图保存。
- `logs/local-navigation-smoke/results.json`：原地图加载、重定位、真实 MQTT 目标点、实际停车。
- 正常操作日志：`logs/local/runtime/mqtt.log`、`modbus_tcp.log`，ROS 日志在 `~/.ros/log`。
- 本地调度状态：`runtime/local/state`；清理或更换状态前先备份。

新增入口复用已有二进制，本轮修改是启动配置和 Python 工具，无需再次编译 C++。历史双机入口保留在 `scripts/transcar.py`，现阶段使用 `local_sim.sh`。

仿真不需要启动 `livox_ros_driver2/launch_ROS1/msg_MID360s.launch`。实物驱动与 Gazebo 可能使用相同雷达/IMU 话题，混用会干扰定位。Gazebo 窗口显示物理场景；地图应在 APP 预览或 RViz 的 `/map` 中查看。

## 已知边界

无参数启动后的真实平板 UI、长时间运行、复杂障碍绕行尚需实测。此前真实 MQTT 测试使用独立仿真编号；本次修改验证了最终配置与原 YAML 一致，未向原设备主题发送测试驾驶命令。雷达视场/采样、雷达高度、车身高度与质量等仍为集中管理的临时值，见 `config/vehicle.yaml`，不能视作实车标定结果。没有实物摄像头图像；电量为模拟值。全局定位来自 Super-LIO，Gazebo 真值仅评估。

## 车头、摇杆与退出说明（2026-11-13 修复）

车体 `+X` 始终指向单前轮。后轴中心地面投影为原点，单前轮 x≈1.20 m，车体外廓为 2.22 × 1.11 m。
雷达坐标原点为 (1.54, 0, 0.247) m，安装底面离地 0.20 m。绿色车头和顶面箭头指向 +X，红色标记车尾，青色圆柱标记雷达位置。

现有 APP 前推摇杆使用屏幕坐标 `remoteY<0`，本机仿真配置 `sim_app_manual_forward_sign: -1` 将它转换为车体前进。导航 `/cmd_vel.linear.x>0` 仍沿车体 +X，PLC 寄存器符号与缩放不变。

现有平板车头图标反向，因此仅对 MQTT 状态 `reported.headingDeg` 和预览 `robotPose.headingDeg` 设置 `sim_app_robot_marker_heading_offset_deg: 180`；新增 `baseHeadingDeg` 保留真实车体角。该补偿不修改 TF、LIO、地图原点、路径、目标点、重定位和任务点的物理角度。平板图标的视觉效果需现场确认；未来修复 APP 图标素材后可将显示补偿改回 0。调度的位姿订阅改用 `/lio/robo/odom`，显示车体基准点而非雷达位置。两项适配都集中在 `config/local_scheduler.yaml`，并且只在仿真模式生效，实车保留原逻辑。

`[SuperLIO]: Exit` 和 `shutting down processing monitor ... complete` 是正常退出提示。`escalating to SIGTERM` 表示进程没有在 SIGINT 等待期内退出。调度 SL-Link 的 accept/recv 已改为可中断轮询，避免无人连接或连接后不发送完整数据时卡住；GUI 使用受控进程组，WSLg 不响应 SIGINT 时有界终止并回收，避免残留。

验证日志：`logs/app-workflow/results.json`（前推 +X、地图预览角度/车体位置、原导航、空闲 SL-Link 退出）；`logs/gui-shutdown.json`（真实 Gazebo GUI/世界启动与退出）。测试传输在本机，不向共享实车 MQTT 主题发送控制命令。

## 单层电梯信号回归（2026-11-16）

以下记录适用于 `local_sim.sh --scene single_floor`。电梯客户端检查本节点和全局的仿真标志后进入进程内模拟。实车模式仍使用原启用开关和 API。

模拟复用原调度工作流，提供申请、占用、机器人模式、呼梯、移动后到层、开关门和释放反馈。默认信号行程约 1 秒，可通过 `sim_elevator_travel_sec` 调整。支持 `F2`、`B1` 等原楼层命名。状态通过原 `elevatorWorkflowState`、`elevatorWorkflowMessage`、`elevatorTaskId` 返回，新增 `elevatorSimulated:true` 标记。日志为 `Elevator SIM signal ... external_http=false`。

这只是电梯信号模拟：场景仍为单层，没有可移动轿厢，也不会自动生成其他楼层地图。调度任务仍需原有电梯编号、停靠点、楼层与地图配置。定位和进出轿厢导航不以假成功代替。

**用户已确认当前 APP 的电梯交互指令最终均经调度执行，因此适用上述本地模拟。** 拦截范围是 WSL 调度发出的电梯请求。若以后平板 APP 的独立“呼梯/开门”按钮直接访问云端 API（接口文档中存在这条路径），请求绕过 WSL，本地仿真无法拦截。该按钮必须由 APP/后台接入测试环境或禁用真实控制，不能仅凭 WSL 仿真启动就认定安全。

本机验证：`source scripts/env.sh` 后运行 `python3 scripts/elevator_sim_check.py`，结果在 `logs/elevator-sim/results.json`。测试链接时拦截 `curl_easy_perform`，即使代码错误也不发送电梯 HTTP；验证申请、到层、门状态、释放、取消和模拟边界。

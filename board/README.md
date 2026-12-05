# 运输车板端

本项目运行在 RK3588 或 Linux 仿真主机。实车定位使用 MID360 → Livox ROS Driver 2 → Super-LIO，C++ 调度通过 MQTT 接收平板请求，并统一控制底盘和电梯。以下命令从本项目根目录执行。

## 目录

| 目录 | 内容 |
| --- | --- |
| `ros/navigation/` | ROS 定位、建图、二维地图、导航和 Livox 驱动 |
| `ros/scheduler/` | 调度、MQTT、PLC 和电梯适配 |
| `ros/simulation/` | Gazebo 场景、车辆和传感器插件、模拟 PLC |
| `ros/third_party/`、`ros/rviz/` | SL Linka、规划参考源码和 RViz 配置 |
| `scripts/`、`tests/`、`docs/` | 构建、启动、离线回归和操作记录 |

## 本机仿真

使用 Ubuntu 20.04、ROS Noetic、Gazebo 11 和系统 Python 3。可用原生 Linux 或 WSL2。

```bash
# 首次安装依赖
sudo bash scripts/install_ros_gazebo.sh
sudo apt-get install -y libsdl1.2-dev libsdl-image1.2-dev

bash scripts/build.sh
bash scripts/build_acados.sh
bash scripts/local_sim.sh --offline
```

以上命令在两层建筑的一层启动 ROS 本地测试通道、模拟 PLC 和 GPU 雷达。额外终端运行 ROS 工具前执行 `source scripts/env.sh`。单层回归用 `--scene single_floor`，两层从二层出发用 `--spawn-floor 2`。用 `--headless` 关闭 Gazebo 窗口，服务端仍需 OpenGL。无可用显示时用 `--headless --lidar-backend cpu`。场景与地图操作见 [本机仿真](docs/LOCAL_WSL.md) 和 [操作顺序](docs/OPERATION_ORDER.md)。

接入平板时使用 `bash scripts/local_sim.sh`，默认从 HNLBZF 三层启动。要测试两层物理电梯，显式指定 `--scene two_floor`。启动前停止使用同一 MQTT 身份的其他调度实例。

启动图形界面或连接现有仿真时，见 [Gazebo 启动说明](ros/simulation/README.md) 和 [RViz 启动说明](ros/rviz/README.md)。

### acados 车式 MPC

实车和仿真默认使用 acados 的 SQP-RTI 和部分凝聚 HPIPM。局部规划可使用 `--mpc-solver ipopt` 做对照。车辆模型以后轴为参考点，执行周期为 50 ms，共 20 个预测区间。全局 `PosePlanner` 生成包含行驶方向的路径，`move_base` 在确认车辆停稳后换向。MPC 跟踪当前段，求解结束后沿车体足迹复核轨迹。指定库缺失、求解超时或轨迹复核失败时，规划器拒绝输出本周期控制量。仿真位姿取自 Super-LIO，纵向速度取自 `/sim/joint_states`，舵角指令变化率以上一周期指令为基准。

```bash
sudo apt-get install -y git curl cmake build-essential python3-venv
bash scripts/build_acados.sh
bash scripts/build.sh
bash scripts/local_sim.sh --offline --headless
```

可用 `python3 scripts/verify_acados.py .tools/acados-runtime-$(uname -m)/lib/libtranscar_acados_backend.so logs/mpc-tracking/acados-bicycle` 重跑运动学闭环。ROS/Gazebo 跟踪用 `source scripts/env.sh`，再运行 `python3 scripts/heading_workflow_smoke.py --tracking-run acados-01`。每次使用新的运行名。配置说明见 [车式 MPC 参数](ros/navigation/src/2dnavigation/teb_local_planner_tutorials/cfg/carlike/mpc_local_planner_params.yaml)。

## RK3588 实车

在板端目标架构环境中安装 `ros-noetic-mpc-local-planner` 并重新构建。全局规划使用 `hybrid_astar_planner/PosePlanner`，通过 Dubins 和 Reeds–Shepp 生成车式路径。TU Dortmund MPC 作为局部规划入口，负责运输、进梯和有地图点位的出梯动作。设备、标定和现场接管条件确认后启动实车链路。

```bash
bash scripts/build.sh --robot-only
bash scripts/build_acados.sh
bash scripts/real_robot.sh
```

板端开机自启使用 `sudo bash scripts/install_autostart.sh` 注册。配置、日志和验证流程见 [RK3588 部署](docs/RK3588_DEPLOYMENT.md#开机自启)。旧目录迁移见 [工程迁移](docs/PROJECT_LAYOUT.md)。

实车及自启默认使用 acados、20 Hz 和车式分段换向。车体位姿由 Super-LIO 提供，MPC 速度反馈与换向停稳判定都使用 PLC 双后轮反馈。舵角指令变化率以上一周期指令为基准。acados 库应在目标架构上构建。如果板端没有代码生成环境，可从构建主机复制生成的 `model/generated` 目录，并通过 `TRANSCAR_ACADOS_GENERATED` 指向它，再运行 `scripts/build_acados.sh`。现场验收需确认双轮反馈、换向停稳和进出梯时的安全间距。

## 检查

```bash
python3 -m unittest discover -s tests -q
python3 scripts/check_static.py
```

离线烟雾测试和历史验证范围见 [构建与测试](docs/BUILD_AND_TEST.md)。维护约定见 [agents.md](agents.md)。

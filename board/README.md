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
bash scripts/local_sim.sh --offline
```

默认启动两层建筑的一层，使用 ROS 本地测试通道和模拟 PLC。额外终端运行 ROS 工具前执行 `source scripts/env.sh`。单层回归用 `--scene single_floor`，两层从二层出发用 `--spawn-floor 2`，无 GPU 显示用 `--headless --lidar-backend cpu`。场景与地图操作见 [本机仿真](docs/LOCAL_WSL.md) 和 [操作顺序](docs/OPERATION_ORDER.md)。

接入平板时使用 `bash scripts/local_sim.sh`。启动前停止使用同一 MQTT 身份的其他调度实例。

## RK3588 实车

在板端目标架构环境中安装 `ros-noetic-mpc-local-planner` 并重新构建。当前导航由 Hybrid A* 生成全局路径，TU Dortmund MPC 负责运输、进梯和有地图点位的出梯动作。设备、标定和现场接管条件确认后启动实车链路。

```bash
bash scripts/build.sh --robot-only
bash scripts/real_robot.sh
```

板端开机自启使用 `sudo bash scripts/install_autostart.sh` 注册。配置、日志和验证流程见 [RK3588 部署](docs/RK3588_DEPLOYMENT.md#开机自启)。旧目录迁移见 [工程迁移](docs/PROJECT_LAYOUT.md)。

## 检查

```bash
python3 -m unittest discover -s tests -q
python3 scripts/check_static.py
```

离线烟雾测试和历史验证范围见 [构建与测试](docs/BUILD_AND_TEST.md)。维护约定见 [agents.md](agents.md)。

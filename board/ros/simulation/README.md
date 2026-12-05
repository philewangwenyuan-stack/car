# Gazebo 仿真启动

在 WSL Ubuntu 20.04 或原生 Linux 的终端进入仓库的 `board/` 目录。首次使用按 [板端 README](../../README.md#本机仿真) 安装和构建。开启 Gazebo 窗口需要可用的图形会话，例如 WSLg。

## 启动仿真和 Gazebo 窗口

本机离线测试使用两层场景，通过 ROS 测试通道连接调度。

```bash
bash scripts/local_sim.sh --offline --scene two_floor
```

需要用 Android APP 联调时，启动两层在线仿真。启动前确认没有其他调度使用同一个 MQTT 身份。省略 `--scene two_floor` 时，在线模式默认使用 HNLBZF 三层场景。

```bash
bash scripts/local_sim.sh --scene two_floor
```

只运行服务端时加 `--headless`。默认 GPU 雷达仍需要 OpenGL。没有可用图形环境时，使用 CPU 雷达。

```bash
bash scripts/local_sim.sh --offline --scene two_floor --headless --lidar-backend cpu
```

## 给运行中的仿真打开窗口

仿真以 `--headless` 启动后，在另一个有图形环境的终端进入 `board/`，连接现有 Gazebo 服务端。

```bash
source scripts/env.sh
export GAZEBO_MASTER_URI=http://127.0.0.1:11345
gzclient
```

关闭 `gzclient` 窗口后仿真继续运行。结束仿真时，在启动 `local_sim.sh` 的终端按 `Ctrl+C`。地图和场景操作见 [WSL 本机仿真](../../docs/LOCAL_WSL.md)，ROS 可视化见 [RViz 启动说明](../rviz/README.md)。

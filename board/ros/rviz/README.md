# RViz 启动

先用 [Gazebo 启动说明](../simulation/README.md) 启动本机仿真，无窗口运行的仿真也可以连接 RViz。然后在同一个 WSL 发行版中另开一个有图形环境的终端，进入仓库的 `board/` 目录。

```bash
source scripts/env.sh
export ROS_MASTER_URI=http://127.0.0.1:11311
export ROS_IP=127.0.0.1
unset ROS_HOSTNAME
rviz -d ros/rviz/2d.rviz
```



cd /mnt/e/car/board
source scripts/env.sh
DISPLAY=127.0.0.1:0 QT_QPA_PLATFORM=xcb \
LIBGL_ALWAYS_INDIRECT=0 LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe \
DISABLE_ROS1_EOL_WARNINGS=1 ROS_MASTER_URI=http://127.0.0.1:11311 \
rviz -d ros/rviz/2d.rviz

配置使用 `map` 坐标系。可查看地图、激光扫描、车辆位姿和导航路径。若地图或车位姿还没显示，先用 `rostopic list` 检查是否连上仿真的 ROS master。建图或定位启动后，相应的话题和坐标变换才会更新。

## 单点导航

重定位成功后，车辆处于自动模式且没有在执行运输任务时，可使用 **2D Nav Goal**。启用路网约束时，`/move_base_simple/goal` 由调度接收。仿真中如果当前地图没有路网，RViz 单点导航使用应用了裁剪、擦除和障碍区的地图栅格。运输任务和实车路网模式仍要求配置路网。调度确认定位、目标点和代价地图后再将目标交给 `move_base`。全局路径显示订阅 `/move_base/GlobalPlanner/plan`，导航用的栅格为 `/tile_navigation_map`。

# 接口审计依据

以下相对路径均相对工程根目录。原始文件可从 backups/original-work-transCar-20261112.tar.gz 核对；本目录记录的是原始审计结论及实施差异。

| 接口/参数 | 来源 | 原始结论/处理 |
|---|---|---|
| MQTT | ros/scheduler/src/tile_scheduler_cpp/src/mqtt_bridge.cpp；docs/mqtt_protocol.md | 设备命令 rg/cloud/deviceCtrl/{devCode}/#，回复追加/reply，状态rg/cloud/deviceData/002/{devCode}；原协议共用，凭据不复制到文档 |
| 调度参数 | ros/scheduler/src/tile_scheduler_cpp/launch/scheduler_cpp.launch；config/scheduler_cpp.yaml | YAML在节点私有空间加载，后续param覆盖；新增PLC/simulation参数覆盖 |
| 手动控制 | chassis_controller.cpp::publishManualDrive | remoteY乘速度比例/上限，remoteX乘转角上限，单位m/s与rad |
| Modbus地址/编码 | chassis_controller.cpp；docs/底盘控制IO表20260806更新.xlsx，MODBUSTCP表 | plc地址800/830；06单INT16写，03读29寄存器。D804=-v*100，D806=-delta*100；原表正号方向与现场适配相反 |
| PLC反馈 | chassis_controller.cpp::latestTelemetry | D834/D836除100；D838原始有符号整数度；保留空寄存器，不拼32位 |
| 导航PLC冲突 | ros/navigation/src/2dnavigation/mpc_d_cbf/local_planner/src/controller.cpp | 原硬编码192.168.6.6且双寄存器INT32写，现移除；只允许调度控制PLC |
| 角速度/转角 | local_planner/src/pathFollower.cpp | angular.z为转角rad；轴距原硬编码1.2，与实测一致；现集中配置，修正倒车除abs(v) |
| 导航入口 | teb_local_planner_tutorials/launch/robot_carlike_drive.launch | 文件名与操作手册不同；未选TEB局部规划器；use_sim_time原硬编码false已移交统一入口 |
| 生效局部导航 | local_planner/launch/local_planner.launch；CMakeLists.txt | 默认CMU，编译localPlanner.cpp/pathFollower.cpp/controller.cpp；MPC脚本非默认，不用其示例轴距作为实车参数 |
| 轮廓冲突 | teb_local_planner_tutorials/cfg/carlike/*.yaml | 原costmap2.5×.8，CMU2.5×1.2，TEB轴距.8且line；现由统一几何生成器覆盖，CMU暂保守外包 |
| 雷达输入 | Super-LIO/src/super_lio/src/lio/ROSWrapper.cpp::livoxHandler | header.stamp+offset_time(ns)；有效tag00/10，范围过滤，至少10点；原盲区建图1.5、定位.3，sim统一.3 |
| IMU | ROSWrapper.cpp::imuHandler | 直接读取m/s²与rad/s；乘重力代码是注释，不按imu_type自动转换 |
| Livox类型 | Super-LIO/src/super_lio/3rdparty/livox_ros_driver/CustomMsg.h；livox_ros_driver2/msg | 类型名不同、负载MD5相同，已计算；仍待实际ROS连接验收 |
| 保存服务 | super_lio/srv/GetMap.srv；ROSWrapper.cpp::Get3DMapCallback | map_dir/map_name，生成plan_/loc_；不接受手册中的map_path/create_dir；保存返回值需检查真实文件 |
| 加载服务 | super_lio/srv/SetMap.srv；src/apps/relocation.cpp | map_path/map_name/create_dir，拼loc_名称.pcd |
| 二维图 | pcd2pgm/src/pcd2pgm.cpp | /pcd2pgm/get_pgm，读取plan_名称.pcd，发布nav_msgs/OccupancyGrid而非grid_map消息 |
| 地图主机 | tile_scheduler_cpp/src/scheduler_map.cpp；launch/tile_3d_lio.launch | 调度创建本机persist_state_dir项目目录并调用本机LIO/pcd2pgm，均保留RK3588 |
| TF | ROSWrapper.cpp::pub_odom | map→odom→base_laser_link；原后段单位变换，新增sensor→base，插件真值不进入定位链 |
| 雷达硬件 | livox_ros_driver2/config/MID360s_config.json | 原雷达.136与用户确认.10冲突，按用户更新；host_ip .5未确认 |

操作手册解决了流程顺序和plan/loc地图用途，不能代替当前源码服务字段与运行包路径核验。RK3588实际生效配置仍需从运行节点和新编译日志确认。

本轮运行追加发现与修复：

- `super_lio/CMakeLists.txt`：补齐lio库对消息生成的构建依赖，避免干净构建GetMap.h缺失。
- `chassis_controller.cpp::workerLoop`：最终寄存器写出条件原来仍只允许手动，现与使能逻辑一致，已通过实际仿真轮速验证。
- `relocation.cpp::reloc_initialization`：补齐ESKF init_，否则ICP虽成功但没有高频车体里程计。
- `relocation.cpp::initialpose_callback`：移除硬编码高度，初值按base_link位姿及统一外参换算到IMU；APP坐标参考点需在实车复核。
- 重定位图由`/lio/set_loc_map`服务加载，不是launch地图名自动加载。测试先加载loc图再给粗略初值，成功产生ICP和后续里程计。

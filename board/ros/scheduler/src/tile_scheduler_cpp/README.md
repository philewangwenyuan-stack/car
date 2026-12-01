# tile_scheduler_cpp

`tile_scheduler_cpp` 是放在 `TileCarrier` 工作空间下的 C++ 调度程序骨架，目标是逐步替换当前 Python 版 `grinder_scheduler`，并保持功能边界一致。

当前拆分：

- `LioBridge`：订阅地图、里程计、定位模式和状态。
- `MapService`：维护实时地图、工作区、地图保存目录；已支持将 OccupancyGrid 保存为 `raw_grid/map.yaml + map.pgm`。
- `PlannerAdapter`：路径规划适配层；当前实现为简化牛耕路径 + 区域间直线连接，后续可替换为 `mst25 + hybrid_planner_adaptive` 的 C++ 实现。
- `TaskManager`：任务状态机、目标点推进、任务结束判断。
- `ChassisController`：直接将导航速度、任务使能和手动摇杆指令转换为 PLC Modbus TCP 寄存器。
- `ModbusTcpClient`：依据 `docs/底盘控制.xlsx` 与 PLC 进行底盘控制和状态读取。
- `FileManagementClient`：对接数字建造平台多级文件夹、目录树、文件列表、内容/缩略图、下载 URL、上传和软删除 HTTP 接口。
- `RadarController`：建图/定位模式切换、清图服务入口。
- `SlLinkServer`：SL-LinkA 接入层占位；后续接入 nanopb 解析和请求分发。
- `MqttBridge`：参考 SL-LinkA 语义实现的 MQTT 协议桥接层；当前通过 ROS String 适配 MQTT transport，默认关闭。
- `SchedulerNode`：只负责装配各模块和调度 tick。

## 构建

在项目根目录执行统一构建。脚本先构建 `ros/navigation`，再构建调度工作空间。

```bash
bash scripts/build.sh --robot-only
source scripts/env_real.sh
```

仿真使用 `bash scripts/build.sh` 和 `source scripts/env.sh`。

2026-11-11 已更新委托方 `third_party.rar` 内的完整 `sl_linka` 目录，
协议源码与生成的 `.h/.c` 已包含 `RadarSystemStatusResponse`、
`RadarRelocalizationResponse`、`RadarRelocalizationStatusResponse`。
先前跳过这三个接口的临时兼容处理已撤销，恢复原交付代码完整编译。
旧协议目录备份在 `/home/linaro/work-backups/20261111-sl-linka-update/sl_linka-original`。
协议编译通过不代表安卓端和硬件链路已完成联调。

2026-11-11 已将委托方 `3dLocAndMap20260924A.rar` 替换到 `transCar/src/3dLocAndMap`，
其中包含 `cloud_to_occupancy_grid`。原目录备份在
`/home/linaro/transCar-backups/20261111-navigation-update/3dLocAndMap-original`。
编译验证与硬件联调分开进行，实际建图、定位和底盘运行仍需联调。

实车由 Livox ROS Driver 2 提供 MID360 点云和 IMU。Super-LIO 和 pcd2pgm 提供定位、里程计和地图。

切换到 3D 建图模式（建图与定位不会同时启动）：

```bash
roslaunch tile_scheduler_cpp scheduler_cpp.launch lio_mode:=mapping
```

恢复 3D 定位模式：

```bash
roslaunch tile_scheduler_cpp scheduler_cpp.launch lio_mode:=relocation
```

运行中通过现有 MQTT 模式接口切换时，C++ 节点 `tile_lio_mode_manager` 串行管理
建图与定位 launch。切换期间发布 `idle`，确认旧节点退出后才启动新模式。新模式的
Super-LIO 和栅格服务就绪、点云与 IMU 由同一个 Livox 节点发布后，才发布目标模式。
受管节点异常退出后回到 `idle`，可通过 `/tile_lio_mode_manager/get_status` 查看原因。
旧 SL-Link 清图请求重新启动建图，并根据切换结果回复。

Super-LIO 输入依赖 `/livox/lidar` 和 `/livox/imu`。第三方源码位于
`src/3dLocAndMap`，TileCarrier 通过自己的 wrapper launch 接入，不修改 Super-LIO
或 pcd2pgm 源码。默认定位地图为 `loc_map.pcd`，pcd2pgm 启动后由适配脚本调用
`/pcd2pgm/get_pgm` 加载同目录的 `plan_map.pcd` 并发布到 `/map`。

视频推流需在覆盖配置中设置 `srs_video_image_topic`，并接入独立 ROS 图像发布者。

## 当前状态

这是第一版 C++ 化框架，不是完整等价替换。它已经把核心层次和 ROS 边界搭好，但以下能力还需要继续迁移：

- SL-LinkA TCP 帧解析、protobuf/nanopb 编解码、所有 `MSG_ID_*` 请求响应。
- 与 Python 版完全一致的地图编辑、擦除区、缩略图、预览图生成。
- 与 `mst25.py`、`hybrid_planner_adaptive.py` 完全一致的覆盖路径和两点规划算法。
- 任务结果图、地图目录、STCM 导入/导出等持久化细节。

## MQTT 协议

MQTT 协议说明见：

`docs/mqtt_protocol.md`

当前实现为 transport-neutral 桥接，默认关闭。打开 `config/scheduler_cpp.yaml` 中的 `mqtt_enabled` 后：

- 外部 MQTT 网关向 `/tile_scheduler/mqtt/incoming` 写入 `{"topic":"...","payload":{...}}`
- 调度程序向 `/tile_scheduler/mqtt/outgoing` 输出 `{"topic":"...","payload":{...}}`
- 后续可以把 paho/mosquitto 客户端接到这一层，不影响调度业务逻辑。

建议迁移顺序：

1. 先接入 SL-LinkA nanopb，完成 `SettingsRead/Write`、`ControlCommand`、`DeviceStatusReport`。
2. 再迁移 `MapService` 的区域编辑、离线 raw grid、预览图。
3. 再迁移路径规划算法和任务路径拼接。
4. 最后迁移任务结果、视频、雷达 STCM 同步。

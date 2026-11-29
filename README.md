# 建筑物料运输车

仓库包含两个独立项目。分别进入对应目录构建和部署。

| 项目 | 用途 | 入口 |
| --- | --- | --- |
| `board/` | RK3588 板端。包含 MID360、Super-LIO、ROS 导航、任务调度、PLC、电梯与 Gazebo 仿真 | [板端工程说明](board/README.md) |
| `android/` | Android 平板端。包含设备监控、地图管理、重定位、运输任务和 APK 构建 | [安卓工程说明](android/README.md) |

平板通过 MQTT 与板端调度联调。旧目录和运行数据的迁移方式见 [工程迁移](board/docs/PROJECT_LAYOUT.md)。`backups/` 保存工作区本地备份。

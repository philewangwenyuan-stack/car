# 板端与安卓工程迁移

2026-11-29，工作区拆为 `board/` 和 `android/`。各自的构建、测试、工具链、日志和产物均以自己的项目根目录解析。

| 拆分前 | 拆分后 |
| --- | --- |
| 根目录的 `ros/`、板端 `scripts/`、板端 `tests/` | `board/ros/`、`board/scripts/`、`board/tests/` |
| 根目录的部署、现场操作和仿真文档 | `board/docs/` |
| `android/` Gradle 工程 | `android/` |
| 根目录的 Android 构建和 APK 导出工具 | `android/scripts/` |
| 根目录的 APP 操作和稳定性记录 | `android/docs/` |

## 已运行环境的迁移

1. 停止旧调度、仿真和雷达驱动。板端部署可以直接使用 `board/` 的内容，启动入口以该目录为工作路径。已有终端初始化和服务配置中的脚本路径也应指向板端工程。
2. 地图、仿真状态和日志分别位于板端的 `maps/`、`runtime/` 和 `logs/`。旧根目录已有数据时，保留源副本并按相同相对路径整理到板端目录。实车调度缺省仍在其 Catkin 工作空间的 `ros/scheduler/temp/real/` 读写，已有部署也可以显式传入 `state_dir:=...`、`log_dir:=...`、`map_dir:=...`。
3. 在板端新位置重新生成 Catkin 构建和 setup 文件。安装或部署时保留设备标定。外部可选导航源码放在板端的 `ros/original_navigation/`。
4. Android Studio 打开 `android/`。原共用的 `.tools/android/` 可单独整理到安卓工程的 `.tools/`。该工程也支持系统 JDK 和 Android SDK。新导出默认写入安卓工程的 `artifacts/`，构建日志在 `logs/build-final.log`。

历史记录可能使用拆分前的路径。拆分前的根文档保存在共享工作区的 `backups/board-android-split-20261129/`。

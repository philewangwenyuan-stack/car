# 补齐 work 后的仓库复审

> 本文保留测试当时的路径和结果。当前目录见 [目录迁移](PROJECT_LAYOUT.md)。

2026-11-29，核查范围为 `E:\car` 源码副本。`work/TileCarrier` 中已找到调度主包、Slamware ROS 包及 Aurora SDK。调度依赖的 SL Linka 和 nanopb 源码位于 `work/third_party/sl_linka`，CMake 中实际引用的路径均存在。导航、定位、Gazebo 和 Android 主入口的源文件也已找到。

## 清理与修复

- Catkin 使用 `work/TileCarrier/src/2-dnavigation-package/slamware_ros_sdk`。修正了安装清单中不存在的 RViz launch 文件名，补齐 angles、cv_bridge 和 OpenCV 依赖。`transCar/src/slamware_ros_sdk` 用 `CATKIN_IGNORE` 退出活动构建，其中的独立转发工具、定位实现和测试地图仍在原位。仿真与实车继续由原来的统一脚本构建，共享消息由 `work/TileCarrier/devel_bootstrap` 提供。
- 移除了现用导航节点中无调用的 Modbus 头文件和链接依赖。`work/TileCarrier/start.sh` 统一转到实车入口。实车入口使用调度工作空间中的 Aurora 动态库。
- Android 的 `:feature:map` 只登记一次，删除了未启用且缺少密钥库的示例签名配置。Gradle Wrapper 与现有构建脚本统一为 8.13，Linux Wrapper 使用 LF。调试包继续使用默认调试签名。
- 19 个文件已按原相对路径移入 `backups/repository-audit-20261129/`，包括旧导航副本、独立 Modbus RTU 试验代码、旧规划脚本副本、Office/macOS 临时文件和空跑的 CTest 记录。该目录已被根目录的 Git 忽略规则覆盖。

## 当前副本的缺项

- 根目录缺少 `.git`，因此无法核对上游提交、分支和子模块版本，也无法只凭这份副本给出 Git 仓库完整性结论。
- 可选的同事版导航缺少 `transCar_original/`。默认导航仍使用 `transCar/`。选择同事版时，入口会明确提示缺少源码。
- `fast_gicp` 的上游子模块目录缺失，其中 Eigen 和 nvbio 用于默认关闭的 CUDA 构建。单独提供的 `mst27` 参考实现也缺少其文档所列的 C++ 扩展构建入口。
- 根目录没有现场地图、历史运行日志或构建产物。仓内已有样例地图、原始 RFA 和接口资料均保留。RFA 的 Gazebo 资产转换仍待完成。

## 本次验证

- Python 测试 12 项通过，覆盖 9 项模拟 PLC 行为和 3 项目录回归。
- 核查了 34 个活动 ROS 包、55 个 launch、7 个 SDF/world 文件、27 个入口 Python 源文件、26 个 Android 模块、Gradle Wrapper JAR，以及两种 Linux 架构的 Aurora 库文件。活动 ROS 包名无重复，检查范围内可静态解析的本地源码与启动文件引用均存在。
- 11 个 Shell 入口通过语法检查。实车默认构建与同事版构建分别在缺 ROS Noetic 和缺同事版源码时按预期退出。
- 本机没有可用的 WSL Linux 发行版、ROS Noetic、JDK 和 Android SDK。ROS/C++ 构建、APK 构建、Gazebo 运行及真机联调尚待在配置好的环境中验证。原 `scripts/check_static.py` 因本机 Python 缺少 PyYAML 未运行，结构检查使用标准库另行完成。

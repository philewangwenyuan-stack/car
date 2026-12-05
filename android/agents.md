# 运输车安卓端维护约定

构建和测试从本项目根目录执行。Android Studio、Gradle Wrapper、模块、APK 导出工具和配置均位于本目录。保持现有应用变体、包名和签名行为，除非任务明确要求改变它们。

以下链接以 `android/` 为基准。表里的 Kotlin 文件名和子目录相对于对应模块的 Java 包根目录，通常位于 `src/main/java/com/sinelynx/bricktransporter/<模块路径>/`。单元测试在模块的 `src/test/`，设备和 Compose 界面测试在 `src/androidTest/`。

## 页面与构建

| 要修改的功能 | 先看这里 |
| --- | --- |
| 应用入口、登录跳转、全局路由 | [应用 Kotlin 根目录](app/src/main/java/com/sinelynx/bricktransporter/)的 `MainActivity.kt`、`Application.kt`、`navigation/AppNavHost.kt`。登录、注册和找回密码见 [feature/login](feature/login/) 的 `navigation/LoginNavigation.kt` 与 `view/`。 |
| 首页、模块切换、设备和楼层选择 | [feature/main](feature/main/) 的 `navigation/MainHomeNavigation.kt`、`ui/HomeScreen.kt`、`ui/component/DeviceLocationDialog.kt`、`viewmodel/HomeViewModel.kt`。 |
| 设置、账号、设备管理和配置下发 | [feature/setting](feature/setting/) 的 `ui/SettingScreen.kt`、`ui/DeviceManagementContent.kt`、`viewmodel/SettingViewModel.kt`、`data/DeviceConfigurationPublisher.kt`。账号会话和接口分别见 [core/datastore](core/datastore/) 与 [core/network](core/network/)。 |
| 紧急制动顶栏、状态条、确认弹窗、方向盘 | [feature/common](feature/common/) 的 `component/EmergencyStopButton.kt`（`EmergencyStopTopBar`）、`DeviceStatusBar.kt`、`ConfirmOverlayDialog.kt`、`VirtualDirectionPad.kt`。主题与资源见 [core/designsystem](core/designsystem/)，通用 UI 见 [core/ui](core/ui/)。 |
| Gradle、应用变体、签名、APK 导出 | 模块清单在 [settings.gradle.kts](settings.gradle.kts)，依赖版本在 [gradle/libs.versions.toml](gradle/libs.versions.toml)，应用变体与签名入口在 [app/build.gradle.kts](app/build.gradle.kts)。公共 Gradle 规则见 [build-logic](build-logic/)，导出入口见 [export_android_apk.py](scripts/export_android_apk.py)，命令见 [README](README.md#测试与-apk-导出)。 |

## 地图与任务

| 要修改的功能 | 先看这里 |
| --- | --- |
| 监控地图、实时位姿、路径叠加、切图 | [feature/monitor](feature/monitor/) 的 `ui/MonitorScreen.kt`、`ui/MapManagementDialog.kt`、`viewmodel/MonitorViewModel.kt`。坐标、路径、图层和旧位姿过滤的回归检查在该模块的单元测试中。 |
| 地图主页、重定位面板、车体图标和坐标换算 | [feature/map](feature/map/) 的 `ui/MapHomeScreen.kt`、`ui/RadarRelocalizationPanel.kt`、`ui/MapRobotMarker.kt`、`viewmodel/MapHomeViewModel.kt`、`viewmodel/MapGeo.kt`。建图向导的坐标换算另见 `create/model/MapCoordinateTransformer.kt`。 |
| 建图向导、地图预览、项目地图列表 | [feature/map](feature/map/) 的 `create/navigation/CreateMapNavigation.kt` 和 `create/step1/` 至 `create/step4/`，每步有对应的 Screen 和 ViewModel。地图文件解码见 `create/data/PgmMapDecoder.kt`，云端列表和管理见 `ui/CloudMapListScreen.kt`、`ui/CloudMapManageScreen.kt` 及对应 ViewModel。 |
| 任务列表、新建向导、设备分配、执行记录 | [feature/task](feature/task/) 的 `ui/TaskScreen.kt`、`viewmodel/TaskViewModel.kt`、`ui/NewTaskWizardScreen.kt`、`viewmodel/NewTaskWizardViewModel.kt`、`viewmodel/NewTaskConfigMapper.kt`。执行记录同步见 `data/TaskExecutionLogSyncRepository.kt`。 |
| 项目文件、地图和任务缓存、云端同步 | [core/data](core/data/) 的 `filedata/FileDataExchange.kt`、`ProjectBundleImporter.kt`、`UserDataSyncCoordinator.kt`，以及 `repository/LocalMapRepository.kt`、`repository/LocalTaskRepository.kt`。Room 表和 DAO 见 [core/database](core/database/) 的 `entity/` 和 `dao/`。 |

## 设备通信

| 要修改的功能 | 先看这里 |
| --- | --- |
| MQTT 连接、重连、主题、消息结构和设备身份 | [core/mqtt](core/mqtt/) 的 `MqttManager.kt`、`client/MqttTopics.kt`、`client/MqttProtocol.kt`、`client/MqttPayloads.kt`、`client/MqttPayloadFactory.kt` 和 `client/DeviceIdentity.kt`。板端处理入口见 [调度与设备接入](../board/agents.md#调度与设备接入)。 |
| 地图、监控与任务的传输适配 | 分别在 [feature/map](feature/map/) 的 `data/`、`create/data/`，[feature/monitor](feature/monitor/) 的 `data/`，以及 [feature/task](feature/task/) 的 `data/DefaultNewTaskMessageGateway.kt`。地图和监控的 MQTT 与 TCP 实现可按同一功能的 `MessageGateway` 查找。底层 TCP 和 SL Link 分别见 [core/tcp](core/tcp/) 与 [core/sllink](core/sllink/)。 |
| 急停与手动驾驶调用、电梯面板 | 从 [feature/main](feature/main/) 的 `ui/HomeScreen.kt`、`viewmodel/HomeViewModel.kt`，以及 [feature/monitor](feature/monitor/) 的 `ui/MonitorScreen.kt`、`ui/ElevatorControlPanel.kt`、`viewmodel/MonitorViewModel.kt` 追到对应通信入口。 |
| 跨页面状态、共享模型和 MQTT 调试 | 状态入口为 [core/data](core/data/) 的 `state/AppState.kt`，模型见 [core/model](core/model/)。MQTT 观察工具见 [feature/debug](feature/debug/) 的 `ui/MqttDebugUi.kt` 与 `data/MqttDebugRepository.kt`。 |

## 地图与通信维护约定

- APP 地图和重定位从 `feature/monitor` 与 `feature/map` 进入。协议和状态模型在 `core/mqtt` 与 `core/data`。保持设备、项目、地图、楼层及请求身份关联，防止旧回复覆盖新状态。
- 重定位使用米和角度。计算地图点击坐标时处理分辨率、原点旋转、缩放和平移。图标显示朝向的补偿独立于实际航向。
- 协议变更要与板端配套验证。使用模块测试和离线调度检查覆盖切图、初值、超时、重连和旧回复。真实平板、MQTT 与实车验证分别记录。
- 测试与文档期间使用干净的本地数据或离线传输。禁止向现用设备发送控制指令，禁止输出认证信息。

## 页面风格与布局

- 新增和修改页面时，以同类现有页面为基准，复用 `core/designsystem` 的主题及 `core/ui`、`feature/common` 的公共组件。保持顶栏、间距、字体字号、配色、圆角、按钮和确认弹窗一致。
- 首页和向导等带「紧急制动」的页面统一使用 `EmergencyStopTopBar`。按钮固定在整条顶栏的水平中心，左侧显示标题或步骤，右侧显示设备状态及其他入口。保留现有二次确认，复用 `ConfirmOverlayDialog`。
- 新增页面交付前，以现有同类页面为对照检查平板布局，确认顶栏两侧内容和紧急制动按钮互不遮挡。

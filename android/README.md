# 运输车安卓端

BrickTransporter 是建筑物料运输车的 Android 平板客户端，负责设备监控、地图管理、人工重定位、手动操作和运输任务。客户端使用 Kotlin、Jetpack Compose、Hilt 和 Gradle，多模块代码在此目录内。

## 开发与构建

用 Android Studio 打开本项目目录。命令行构建使用 JDK 17、Android SDK 36 和项目的 Gradle Wrapper。

```bash
./gradlew :app:assembleProdDebug
```

Windows 使用 `gradlew.bat :app:assembleProdDebug`。APK 位于 `app/build/outputs/apk/`。Bash 环境可通过 `bash scripts/android_build.sh :app:assembleProdDebug` 构建。可选本地工具链放在 `.tools/`，其中 `sdk/`、`jdk-17.0.21+9/` 和 `gradle-8.13/` 分别用于 SDK、JDK 和 Gradle。

| 模块 | 内容 |
| --- | --- |
| `app/`、`navigation/` | 应用入口和 Compose 路由 |
| `feature/monitor/`、`feature/map/` | 车辆监控、地图管理和重定位 |
| `feature/task/`、`feature/setting/` | 运输任务与设置 |
| `core/mqtt/`、`core/data/`、`core/sllink/` | 业务协议、数据和设备连接 |

## 测试与 APK 导出

模块结构检查使用 `python3 -m unittest discover -s tests -q`。在 Bash 中可运行测试、构建并保存导出所需的日志。

建图预览的大图基准使用本地合成的 4096×3072 地图，不连接车辆或 MQTT。连接独立的 Android 模拟器或测试平板后运行以下命令。日志分别记录全量解码、冷缓存采样和缓存命中三种情况的 Canvas 首绘时间、位图分配量，以及采样得到的 Java 和 Native 堆峰值增量。

```bash
bash scripts/android_build.sh :feature:map:connectedProdDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.sinelynx.bricktransporter.feature.map.create.MapBitmapPreviewBenchmarkTest
adb logcat -d -s MapBitmapPreview
```

```bash
set -o pipefail
mkdir -p logs
bash scripts/android_build.sh :core:mqtt:testProdDebugUnitTest \
  :feature:monitor:testProdDebugUnitTest :feature:task:testProdDebugUnitTest \
  :app:assembleProdDebug 2>&1 | tee logs/build-final.log
python3 scripts/export_android_apk.py
```

导出使用 Android SDK Build Tools 35.0.0，将 APK、签名检查和摘要写入 `artifacts/`。

## 联调

平板选定车辆后，按建图保存、选择楼层和地图、输入车体位置与朝向、等待定位成功的顺序操作。只让一个板端调度实例使用同一设备身份。已有流程和配套部署要求见 [重定位](docs/APP_RELOCALIZATION.md) 和 [稳定性联调](docs/APP_STABILITY_V2.md)。维护约定见 [agents.md](agents.md)。

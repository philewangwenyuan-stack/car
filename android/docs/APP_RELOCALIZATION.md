# APP 第一阶段：人工初始位姿

此为首版历史记录。后续稳定性修复及必须配套更新的调度/LIO见 [APP_STABILITY_V2.md](APP_STABILITY_V2.md)。

日期：2026-11-17。

## 操作

1. 安装导出的 `transporter-relocalization-universal.apk`。该产物为 prodDebug 签名测试包，包名带 `.relocalization`，可与原正式包并存，需要在新安装包中登录。
2. 车辆卡片的更多菜单 → 地图管理 → 选择实际所在楼层和地图。
3. 地图加载后自动显示人工重定位面板，点选车辆车体基准位置并设置朝向，也可输入坐标。
4. 保存后的“请求已受理”代表初值已下发；等待“定位成功，可以规划路径”后再启动任务。
5. 重试可点击“设置初始位姿”；楼层设置失败时重新选择楼层。主页已下发楼层时，进入地图管理也会检查等待初值状态。
6. 关闭页面不会取消设备端已受理流程。当前调度等待超时默认 120 秒，APP 最终回复等待 180 秒。上一请求结束前不能再次从地图管理发起楼层切换。

## 修改范围

地图管理单独等待最终回复，主页与任务批量下发保留原发布语义。收到等待初值状态后开放人工输入，切图不预填历史位姿；未收到地图或点位越界时不能保存。区分等待初值、定位中、成功及失败；`LocalizationReady` 节点状态并不代表匹配成功。

最终回复校验 projectId/mapId/floorId 和 localizationReady；本地会话代号防止关闭重开后的旧结果修改新页面。地图快照请求串行，保留定时刷新。开始/继续运输前校验定位就绪，地图管理切换中禁止启动。保留既有坐标换算与 ROS 初值发布链，无需更新当前工作区调度二进制。

## 构建

以下保留当时的构建记录。当前命令和导出路径见 [安卓工程说明](../README.md)。

工具与缓存安装在工程 `.tools/android`，`local.properties` 使用本机 SDK 路径。

```bash
bash scripts/android_build.sh :core:mqtt:testProdDebugUnitTest :feature:monitor:testProdDebugUnitTest :app:assembleProdDebug
```

使用 Gradle 8.13、JDK 17、SDK 36、Build Tools 35。

构建成功后执行 `python3 scripts/export_android_apk.py`，导出 APK、签名检查结果、包信息和 SHA256SUMS。

## 本次结果

- 最终构建通过，日志：`logs/android/build-final.log`。
- 监控模块 56 项通过；MQTT 模块 55 项通过，1 项真实 Broker 测试跳过，共 111 项通过。
- 三个 APK 的签名验证通过，独立包名为 `com.sinelynx.bricktransporter.relocalization`，显示名称为“运输车·定位修复测试”。
- 通用包同时包含 ARM64 和 ARM32，约 87.5 MiB；另提供两个架构各自的安装包。
- 同步修正了旧测试中的转角字段、停车点字段、旧 MQTT 主题和显示航向断言；真实 Broker 测试改为显式开启并保证跳过时可正常清理。

## 验证边界

结果见 `artifacts/android/verification.json`。未连接实际平板，编译与单元测试不代表真实 UI、MQTT 或实车导航验收。没有通过云端发送车辆控制命令。本阶段没有修改定位算法、仿真场景或跨层状态机。

设备协议尚无逐请求定位会话标识；采用单请求限制和地图身份检查，多客户端同时操作同设备仍需避免。定位质量判断继续使用现有调度实现。

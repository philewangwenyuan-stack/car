# 运输车协作入口

本文件按项目约定命名为小写 `agents.md`。按修改范围读取项目内的维护规则。

## 按功能找代码

| 要修改的功能 | 安卓入口 | 板端入口 |
| --- | --- | --- |
| 首页、登录、设置和公共顶栏 | [页面与构建索引](android/agents.md#页面与构建) | 涉及设备状态或控制时，查调度与设备接入 |
| 地图显示、切图、建图、重定位 | [地图与任务索引](android/agents.md#地图与任务) | [调度与设备接入](board/agents.md#调度与设备接入)中的地图处理、[定位与导航](board/agents.md#定位与导航)中的 Super-LIO |
| 运输任务、路径规划、到点判定 | [地图与任务索引](android/agents.md#地图与任务) | [调度与设备接入](board/agents.md#调度与设备接入)中的任务和导航、[定位与导航](board/agents.md#定位与导航)中的规划器 |
| 手动驾驶、急停、PLC、电梯 | [设备通信索引](android/agents.md#设备通信) | [调度与设备接入](board/agents.md#调度与设备接入)中的底盘、运输和电梯 |
| MQTT、TCP、地图与任务消息 | [设备通信索引](android/agents.md#设备通信) | [MQTT 协议](board/ros/scheduler/src/tile_scheduler_cpp/docs/mqtt_protocol.md)及[调度与设备接入](board/agents.md#调度与设备接入)中的协议分发 |
| 构建、APK、Gazebo、实车部署 | [页面与构建索引](android/agents.md#页面与构建) | [仿真与部署索引](board/agents.md#仿真与部署) |

## 维护规则

- 板端源码、构建、仿真、PLC 与部署在 `board/`。见 [板端维护规则](board/agents.md)。
- 板端生产运行逻辑使用 C++，禁止用 Python 实现生产节点或运行期管理器。
- Android 客户端、Gradle 和 APK 导出在 `android/`。见 [安卓维护规则](android/agents.md)。
- 安卓页面沿用现有视觉与布局规范。所有显示「紧急制动」的页面统一使用公共顶栏并将按钮水平居中。
- MQTT、地图及任务协议变更要同步核对客户端和调度端。一次只允许一个调度实例使用同一 MQTT 身份。文档、审计和离线验证期间禁止发送真实车辆或电梯控制命令。
- 保留现场地图、运行数据、设备标定和历史备份。凭据禁止写入文档或验证输出。交付时分别说明本机测试、实机联调和未验证项。

> 本文保留测试当时的路径和结果。当前目录见 [目录迁移](PROJECT_LAYOUT.md)。

> 2026-11-16 增加仅进程内电梯信号模拟：任意仿真标记为真时，所有 ElevatorClient 请求在 HTTP 执行前转入本地状态，无网络回退。复用原申请/到层/开关门/释放工作流，MQTT 上报 `elevatorSimulated`。独立 C++ 测试覆盖申请、到层、门状态、跨楼层信号、释放、取消、多电梯隔离、全局仿真强制路由和真实模式禁用，拦截 `curl_easy_perform` 验证 HTTP 执行次数为 0；结果在 `logs/elevator-sim/results.json`。这不代表多层 Gazebo 轿厢或完整跨楼层导航验收。

> 2026-11-13 前向与退出修复已编译验证：APP `remoteY=-1` 前推，LIO 车体 x 增至约 3.004 m；地图预览机器人使用车体位置，图标角补偿 180°，TF/导航角不变。项目地图保存、重定位、目标点停车继续通过。SL-Link 接入不完整帧后停止，整组约 1.317 s 退出且调度无 SIGTERM 升级；真实 Gazebo GUI/世界约 2.624 s 退出、无活跃子进程残留。平板图标视觉效果仍需现场确认。详见 `logs/app-workflow/results.json` 和 `logs/gui-shutdown.json`。

> APP 上传的 `file management is disabled` 已定位为仿真 launch 强制关闭文件服务。单机在线入口已恢复文件服务并将允许目录设为 WSL `state_dir`；在线启用/离线关闭的最终参数检查通过，尚未代替用户执行真实云上传。修改只涉及 launch，无需重编译，需重启调度生效。

> 已按真实 APP 日志修复建图入口：APP 实际发送 `map/clearLive` 而未发送 `radar/mode/mapping`。新增仅仿真启用的 `app_clear_live_starts_mapping` 兼容配置，调度已重新编译通过。原协议解析入口复测建图、640×640 地图预览、项目保存、重定位、导航停车全部通过，见 `logs/app-workflow/results.json`。之前仅测试独立模式指令不足以覆盖实际 APP 按钮，此处以实测指令为准。

> 无参数入口已改为 APP 控制模式：电脑启动一次，LIO 待命，原导航常驻等待地图/定位。`logs/app-workflow/results.json` 已验证同次启动内经原指令解析器执行建图、手动采图、项目地图保存、加载重定位及目标点停车；目标残差约 0.0422 m，停车轮速约 0.00442 m/s。此轮使用本机 ROS 测试传输，未向共享实车 MQTT 主题发控制命令。

> 当前 MQTT 身份已改为继承原 `scheduler_cpp.yaml`，平板无需添加设备。最终参数对比已通过，见 `logs/local-effective-config.json`；下列已完成的真实 MQTT 驾驶测试使用的是修改前的独立仿真编号。启动当前仿真前须停止实机调度。

> 2026-11-13 已增加并验证 WSL 单机真实 MQTT 方案，操作见 [LOCAL_WSL.md](LOCAL_WSL.md)。
> `logs/local-mqtt-smoke/results.json`：真实 Broker 登录、状态接收、26 条回复、手动驾驶/超时停车、导航使能、急停、原地图保存通过。
> `logs/local-navigation-smoke/results.json`：原地图加载、重定位、地图准备工具、真实 MQTT 目标点导航及停车通过。目标残差 0.0347 m（LIO 坐标系内），停车轮速最大 0.00458 m/s；不是绝对定位精度指标。
> APP 设备注册/UI、完整避障及 GUI 显示尚未验证。测试脚本曾残留离线订阅等待导致退出，已修正，失败日志保留在 `logs/local-navigation-test-transport-failure.log`。

# 本轮构建与验证（2026-11-12）

## 构建范围

当前主机Ubuntu20.04 x86_64、ROS Noetic、Gazebo11。三个catkin工作空间使用新的build_sim/devel_sim，未替换原build/devel。

- transCar：包含Super-LIO建图/重定位、Livox驱动、导航各包、共享消息等全部默认目标。
- work/TileCarrier：包含调度节点及其共享SDK/消息。
- sim_ws：包含Gazebo车辆/传感器插件、模拟PLC和启动配置。

完整构建命令 `./scripts/build.sh`，日志 `logs/build-full.log`。RK3588须本机重新构建，不能使用x86_64二进制；`--robot-only`关闭Gazebo插件构建。
系统缺失的依赖已下载到 `.tools/build-deps`，没有获得sudo免密权限，也没有修改系统包。所用包及版本见 `logs/local-build-dependencies.txt`，环境统一由 `scripts/env.sh` 加载。
LivoxSDK本轮补建版本为官方仓库提交c0796f04c143143899c87a773d9f6b7136453c0b；复现脚本在没有SDK时可编译工程自带的SDK。工程内SDK版本与本轮外部SDK应在后续实车驱动验证时核对，仿真传感器不调用硬件SDK。

## 本轮修复

1. Super-LIO库缺少生成消息/服务头文件的构建依赖，首次干净编译会报GetMap.h不存在；补齐生成依赖和PCL依赖。
2. 调度导航入口接收后，最终D804/D806写出仍被原代码限定为手动模式；修正为使能的手动或导航均可写，保留超时归零。
3. APP自动/手动切换明确控制导航命令接收开关，启动默认手动；任务停止/急停仍有更高优先级。
4. 原重定位ICP完成后未设置ESKF初始化标志，导致IMU频率的车体里程计不发布；补齐与建图一致的初始化步骤。
5. 原重定位初始位姿硬编码z=.2并混用传感器位置；统一将map中的base_link初始位姿按现有外参转换到IMU。此项改变坐标语义，后续实车需核对APP提供的参考点。
6. 新增离线测试入口，使用原MQTT JSON解析器已有ROS传输模式；测试不会连接云端broker、文件平台、电梯或真实PLC。

## 实际运行证据

第一阶段离线仿真结果：`logs/smoke/results.json`、`logs/smoke-run.log`。

- 模拟雷达CustomMsg实际收到，采样时间跨度约100ms，点时间有序；旧/新Livox负载MD5一致且Super-LIO实际订阅处理。
- 车辆静止稳定后IMU加速度均值模长约9.7946m/s²。
- 调度连接模拟PLC成功。
- 原JSON手动指令经调度与Modbus驱动车轮，实际左轮速度约0.154m/s。
- 手动指令超时后实际轮速低于0.005m/s。
- 自动模式接受导航/cmd_vel，实测左轮速度约0.140m/s；切手动后同样导航命令被拒绝，实际轮速降至约0.0046m/s。
- 急停锁存后继续摇杆无运动恢复，实际轮速约0.0013m/s。
- 原Super-LIO产生里程计；原保存服务生成plan_smoke.pcd(212604字节)、loc_smoke.pcd(45178字节)，位于logs/smoke/maps。

保留的失败证据：首次生成落地冲击导致单帧IMU静止断言失败，已改为检查稳定后的样本均值；自动写出分支限制经实测定位并修复；重定位首次测试缺少先加载定位图的步骤，以及后续ESKF标志问题。没有把这些失败记录作为通过结果。

第二阶段已实际完成定位地图加载、原ICP重定位、高频车体里程计输出、二维栅格发布、原全局路径和局部控制；单目标接近/停车细节见 `logs/navigation-smoke/results.json` 和 `logs/navigation-smoke-run.log`，以最终记录为准。

## 验证范围限制

本机离线结果不代表真实平板、云端MQTT、RK3588性能/带宽或双机链路已经通过。没有向真实PLC发送命令。
单个测试目标不能证明完整避障、动态障碍、碰撞、停车距离或多初值重定位精度验收通过。雷达扫描使用临时采样花纹，几何/动力学中的预设值仍需替换实测。
操作步骤见 `OPERATION_ORDER.md`。

## 最终结果

本机三个工作空间全量构建返回0，关键10个ELF产物的运行库均可解析，见logs/build-artifacts.json。
两个离线测试脚本最终均返回0。第二阶段实际加载loc图、完成两次原ICP重定位、发布177×199二维图，并通过原导航执行0.6m近距离目标。
最终LIO目标残差约0.02748m，实际最大轮速约0.00438m/s（低于0.01m/s后一秒复查），Gazebo真值记录的位移约0.62119m。
这里的“目标残差”是LIO坐标中的目标误差，不是已对齐真值后的绝对定位精度。仍未完成动态避障、碰撞、实车或真实APP双机验收。
最终机器可读汇总：logs/final-validation-summary.json。

启动顺序补充：move_base早期已有goal订阅，但action server尚未就绪时目标可能丢失；测试已改为先等待action server和make_plan服务就绪。对应失败记录为logs/navigation-startup-readiness-failure.log。

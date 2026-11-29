# 运输点位朝向修复与演示链路核查

日期：2026-11-17。当前 APP 0.0.10-stability 可继续使用，本次主要更新导航、调度和仿真标定参数。

## 文档与工程的对应关系

同事提供的建图/定位流程对应 Super-LIO、pcd2pgm 和 `/initialpose`。当前 `/map` 类型是 nav_msgs/OccupancyGrid。

工程和原始备份中实际文件名为 `robot_carlike_drive.launch`，原文的 `robot_car_drive_like.launch` 不存在；本次补充后者作为前者的兼容入口。

原文件指定 GlobalPlanner 全局规划器，加载 TEB 参数文件，但选择 TebLocalPlannerROS 的语句被注释。当前运行日志曾实际创建 TrajectoryPlannerROS。`local_planner.launch` 原默认启用 CMU 的 localPlanner、pathFollower 和控制转发节点，MPC 默认关闭。仅凭包名和加载的参数文件，不能认定当时运行 TEB；同事实车当时的参数快照和最终误差记录未提供。

## 已确认的朝向断点

- APP 点位朝向通过调度转换成四元数，包含在 `/move_base_simple/goal` 中。
- CMU 普通目标回调主要取 x/y，跟踪器的独立目标姿态回调只接 `/in_elevator/goal`；普通目标不保证终点朝向。
- 调度原只按距离判定任务段完成，随后停车并关闭使能，可能提前结束姿态调整。

## 修复后的普通目标链路

`APP/RViz PoseStamped → PosePlanner → 车式 TEB → /cmd_control → controller → 调度 → PLC`

PosePlanner 位于已有 hybrid_astar_planner 包，使用已有 OMPL 依赖。先尝试前进 Dubins 连接，不能通行时尝试 Reeds-Shepp 连接和限时 RRTConnect 搜索；保留目标朝向，按约 5cm 间隔输出路径。运动有效性检查使用更密的采样和完整车体栅格检查，未知区及障碍均拒绝，不以直线假成功回退。

普通目标启用车式 TEB，明确输出 angular.z 为转向角；CMU 执行器默认关闭，避免双指令源。全局路径保持原 `/move_base/GlobalPlanner/plan` 对外话题，APP 查询协议不变。

轴距按 1.2m，转弯半径采用约 1.22m 的保守值；统一入口继续从 vehicle.yaml 生成几何覆盖。车体轮廓使用后轴基准 x=[-0.45,1.65]、y=[-0.6,0.6]。controller 保留任务速度上限、超时停车、急停和使能检查。

调度最终点完成条件为位置误差 ≤0.1m、朝向误差 ≤5°、定位有效、底盘反馈有效、两侧轮速均 ≤0.02m/s，并持续满足约 0.4 秒。中间路径点仍按位置推进。朝向跨 ±180° 正确归一化；错误朝向、缺少轮速反馈或仍运动均不能完成任务。

仿真中雷达高 0.2m，旧扫描下界 -0.2m 会混入地面。增加可配置 `/lio/scan_min_z`；实车默认保留 -0.2m，仿真显式设为 -0.1m。没有禁用实时障碍层。

绿色区域的接入和清障语义本次没有修改。两层场景及跨楼层、进出电梯控制权切换本轮未验收。

## 验证

脚本：`scripts/heading_workflow_smoke.py`。独立 ROS/Gazebo、offline 传输，经原调度 JSON 解析器完成建图、保存、重定位、运输任务下发以及 RViz 同款目标消息。不会发送真实云端运动指令。

检查程序：`heading_goal_check`，覆盖仅位置到达、错误角度、跨 ±180°、轮速未归零、反馈缺失、稳定时间重置和非法角度。使用显式检查，Release 构建不会将检查优化掉。

本次过程中保留了失败记录：只启用局部规划不足、地面误障碍、目标姿态覆盖未建图区、测试状态缓存等均在 heading-workflow 系列日志中。最终结果与部署说明以本文件后续的实测结果为准。

## 启用

用 `bash scripts/local_sim.sh --scene single_floor` 启动原单层地图与点位，并加载本次已构建的 devel_sim。两层场景独立保存地图和点位。

按同事文档手工启动时，可使用新增的 `robot_car_drive_like.launch` 兼容入口，然后启动 `local_planner.launch` 的默认配置。不要在普通 TEB 控制时再手动开启 CMU 速度输出。

实车需部署配套源码、参数并在 ARM 架构重新构建。位姿目标必须在完整车体可放置且有转弯空间的位置；车式底盘通过可行曲线完成朝向，不能原地旋转。仿真目标残差不代表实车绝对定位精度。

## 最终实测结果

`logs/heading-workflow-complete/results.json` 的全部检查通过，摘要及二进制摘要见 `logs/heading-verification.json`。

| 入口 | 目标朝向 | 位置残差 | 朝向残差 | 实际轮速 |
| --- | --- | --- | --- | --- |
| 运输 A1 | -90° | 0.0600m | 1.09° | 0.00455m/s |
| 运输 B1 | 180° | 0.0470m | 1.25° | 0.00456m/s |
| RViz 同款独立目标 | 90° | 0.0436m | 0.70° | 0.01989m/s |

上述均为 LIO 坐标中的仿真残差。运输两段均确认进入对应装卸状态前位置、朝向、轮速符合要求。角度跨界、错误朝向、运动中和反馈缺失的完成判定检查通过；静态检查通过；插件可安装至独立临时目录。

编译记录：`logs/heading-transcar-build.log`、`logs/heading-scheduler-build.log`、`logs/heading-scan-build.log`、`logs/heading-plugin-final-build.log`。运行前结束旧进程，并重新加载本工程环境，避免混用原 build/devel 的旧程序。

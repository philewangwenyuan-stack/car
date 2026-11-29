# 电梯控制 ROS 节点实现总结

## 已创建的文件

### 核心文件

1. **`scripts/elevator_server.py`** - 主节点
   - 实现 HTTP 客户端，负责与电梯平台通信
   - 实现 RSA 签名算法
   - 提供 3 个 ROS 服务接口
   - 发布电梯状态话题

2. **`msg/ElevatorStatus.msg`** - 电梯状态消息
   ```
   Header header
   string device_name
   int32 run_mode
   string message
   ```

3. **`srv/ElevatorControl.srv`** - 电梯控制服务
   ```
   int32 command
   ---
   bool success
   string message
   int32 command
   ```

### 配置文件

4. **`launch/elevator_server.launch`** - 启动文件
   - 配置服务器 URL
   - 配置认证参数（remoteSysCode, RSA 私钥）
   - 配置设备编号

5. **`package.xml`** - 包描述文件
   - 添加 message_generation 和 message_runtime 依赖

6. **`CMakeLists.txt`** - 编译配置
   - 配置消息和服务生成

### 示例和文档

7. **`scripts/test_client.py`** - 测试客户端
   - 测试所有服务接口
   - 订阅状态话题

8. **`scripts/elevator_navigation_example.py`** - 导航集成示例
   - 演示如何与 move_base 集成
   - 完整的楼层导航流程

9. **`README.md`** - 使用文档
   - 详细的使用说明
   - 配置指南
   - 故障排查

10. **`data/机器人联动 http 数据对接 (2).xlsx`** - 协议文档

## 系统架构

```
┌─────────────────────────────────────────────────────┐
│                 用户/上层系统                        │
└──────────────────┬──────────────────────────────────┘
                   │ rosservice call
                   │ rostopic echo
┌──────────────────▼──────────────────────────────────┐
│           elevator_server.py (ROS 节点)              │
│  ┌────────────────────────────────────────────┐     │
│  │ 服务接口                                    │     │
│  │  - /elevator/mode_switch                   │     │
│  │  - /elevator/floor_call                    │     │
│  │  - /elevator/interval_mod                  │     │
│  └────────────────────────────────────────────┘     │
│  ┌────────────────────────────────────────────┐     │
│  │ 发布者                                      │     │
│  │  - /elevator/status                        │     │
│  │  - /elevator/mode_status                   │     │
│  └────────────────────────────────────────────┘     │
│  ┌────────────────────────────────────────────┐     │
│  │ ElevatorHTTPClient                         │     │
│  │  - RSA 签名                                 │     │
│  │  - HTTP 请求                                │     │
│  └────────────────────────────────────────────┘     │
└──────────────────┬──────────────────────────────────┘
                   │ HTTPS POST
                   │ JSON + RSA 签名
┌──────────────────▼──────────────────────────────────┐
│        恒邦电梯平台                                  │
│  https://sjj.ywhengbang.cn                          │
└─────────────────────────────────────────────────────┘
```

## 功能特性

### ✅ 已实现

1. **梯笼模式切换**
   - 切换到机器人模式 (command=1)
   - 退出机器人模式 (command=2)
   - 自动发布状态更新

2. **楼层呼叫**
   - 支持任意楼层呼叫
   - 异步响应处理

3. **上报频率修改**
   - 可配置上报间隔（最小 3 秒）
   - 半小时后自动恢复 20 秒

4. **状态监控**
   - 实时发布电梯运行模式
   - 发布设备状态信息

5. **安全机制**
   - RSA-SHA256 签名验证
   - 超时处理
   - 错误重试机制

### 🔧 可扩展

1. **远程控制** - 开关门操作（需补充服务定义）
2. **实时数据订阅** - 订阅电梯传感器数据
3. **多梯笼管理** - 支持多个设备编号
4. **状态机** - 实现更复杂的状态管理

## 使用流程

### 1. 准备工作

```bash
# 安装依赖
pip3 install requests pycryptodome

# 编译
cd /home/hyq/hyq-ros-wrapper/aurora_ros
catkin_make

# 配置参数
# 编辑 launch/elevator_server.launch
# 填入 remote_sys_code, rsa_private_key, device_name
```

### 2. 启动节点

```bash
roslaunch elevator_control elevator_server.launch
```

### 3. 测试功能

```bash
# 方式 1：使用命令行
rosservice call /elevator/mode_switch "command: 1"
rosservice call /elevator/floor_call "command: 5"

# 方式 2：使用测试脚本
rosrun elevator_control test_client.py

# 方式 3：查看状态
rostopic echo /elevator/status
```

### 4. 集成到导航

```bash
# 运行集成示例
rosrun elevator_control elevator_navigation_example.py
```

## 配置参数说明

| 参数名 | 类型 | 说明 | 示例 |
|--------|------|------|------|
| `server_url` | string | 电梯平台 URL | https://sjj.ywhengbang.cn/... |
| `remote_sys_code` | string | 外部系统代码 | SYS001 |
| `rsa_private_key` | string | RSA 私钥 | -----BEGIN... |
| `device_name` | string | 设备编号 | BH0123456789 |

## 服务接口详情

### /elevator/mode_switch

**功能**: 切换电梯运行模式

**请求**:
```yaml
command: int32  # 1=机器人模式，2=退出机器人模式
```

**响应**:
```yaml
success: bool
message: string
command: int32
```

### /elevator/floor_call

**功能**: 呼叫电梯到指定楼层

**请求**:
```yaml
command: int32  # 目标楼层
```

**响应**:
```yaml
success: bool
message: string
command: int32
```

### /elevator/interval_mod

**功能**: 修改数据上报频率

**请求**:
```yaml
command: int32  # 上报间隔（秒），最小 3 秒
```

**响应**:
```yaml
success: bool
message: string
command: int32
```

## 话题详情

### /elevator/status

**消息类型**: elevator_control/ElevatorStatus

**内容**:
```yaml
header: 
  seq: 0
  stamp: {secs: 0, nsecs: 0}
  frame_id: ''
device_name: string
run_mode: int32  # 1-13
message: string
```

### /elevator/mode_status

**消息类型**: std_msgs/Int32

**内容**:
```yaml
data: int32  # 当前运行模式
```

## 运行模式编码表

| 编码 | 模式 | 说明 |
|------|------|------|
| 1 | 手柄模式 | 手动操作模式 |
| 2 | 笼顶操作 | 检修模式 |
| 3 | 防坠模式 | 安全保护模式 |
| 4 | 货运模式 | 货物运输模式 |
| 5 | 载人模式 | 人员乘坐模式 |
| 6 | 遥控模式 | 远程控制模式 |
| 7 | 自动测试 | 自动测试模式 |
| 8 | 刹车检测 | 刹车系统检测 |
| 9 | 电机自学习 | 电机参数学习 |
| 10 | 平层自学习 | 平层精度学习 |
| 11 | 楼层标定模式 | 楼层位置标定 |
| 12 | 停电模式 | 停电应急模式 |
| **13** | **机器人模式** | **机器人专用模式** |

## 安全注意事项

⚠️ **重要提醒**:

1. **密钥安全**: 不要将 RSA 私钥提交到 Git 仓库
2. **权限控制**: 使用 ROS 权限系统限制服务调用
3. **异常处理**: 确保电梯不会进入危险状态
4. **日志审计**: 记录所有控制操作
5. **急停机制**: 保留物理急停按钮的优先级

## 故障排查

### 问题 1: 签名验证失败

**原因**: RSA 私钥格式错误

**解决**:
```bash
# 检查私钥格式
cat your_key.pem
# 应该包含 BEGIN 和 END 标记
```

### 问题 2: 服务调用超时

**原因**: 网络问题或服务器无响应

**解决**:
```bash
# 检查网络连接
ping sjj.ywhengbang.cn

# 检查服务是否运行
rosservice list | grep elevator
```

### 问题 3: 设备编号错误

**原因**: 设备未注册或编号错误

**解决**:
- 联系管理员确认设备编号
- 检查设备是否在线

## 下一步计划

1. ✅ 基础 HTTP 通信
2. ✅ ROS 服务接口
3. ✅ 状态发布
4. ⬜ 实时数据订阅
5. ⬜ 多梯笼协同
6. ⬜ Web 监控界面
7. ⬜ 数据记录与分析

## 联系方式

如有问题，请查阅：
- 协议文档：`data/机器人联动 http 数据对接 (2).xlsx`
- 使用手册：`README.md`
- 平台技术支持

---

**编译状态**: ✅ 编译成功
**测试状态**: ⬜ 待现场测试
**版本**: v1.0.0
**创建日期**: 2026-06-09

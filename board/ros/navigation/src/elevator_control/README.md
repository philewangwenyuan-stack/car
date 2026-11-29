# 电梯交互协议 ROS 节点

本包实现了与恒邦电梯平台的 HTTP 数据对接，提供 ROS 服务接口供机器人系统调用。

## 功能特性

1. **梯笼模式切换** - 切换机器人模式/退出机器人模式
2. **楼层呼叫** - 呼叫梯笼到指定楼层
3. **上报频率修改** - 修改实时数据上报频率
4. **状态发布** - 实时发布电梯运行状态

## 依赖安装

```bash
# 安装 Python 依赖
sudo apt-get install python3-pip
pip3 install requests pycryptodome

# 或使用 rosdep
rosdep install --from-paths src --ignore-src -r -y
```

## 配置说明

### 1. 获取必要参数

使用前需要联系电梯平台管理员获取以下信息：
- **外部系统代码** (`remote_sys_code`)
- **RSA 私钥** (`rsa_private_key`)
- **设备编号** (`device_name`) - 12 位设备变频编号

### 2. 修改 launch 文件

编辑 `launch/elevator_server.launch`，填入您的配置：

```xml
<param name="remote_sys_code" value="YOUR_SYSTEM_CODE"/>
<param name="rsa_private_key" value="-----BEGIN RSA PRIVATE KEY-----\nYOUR_KEY\n-----END RSA PRIVATE KEY-----"/>
<param name="device_name" value="BH0123456789"/>
```

**安全提示**：实际部署时建议使用环境变量或加密文件管理密钥，不要直接写在 launch 文件中。

## 使用方法

### 启动节点

```bash
roslaunch elevator_control elevator_server.launch
```

### 调用服务

#### 1. 模式切换

```bash
# 切换到机器人模式
rosservice call /elevator/mode_switch "command: 1"

# 退出机器人模式
rosservice call /elevator/mode_switch "command: 2"
```

#### 2. 楼层呼叫

```bash
# 呼叫到 5 楼
rosservice call /elevator/floor_call "command: 5"
```

#### 3. 修改上报频率

```bash
# 修改为 5 秒上报一次（最小 3 秒）
rosservice call /elevator/interval_mod "command: 5"
```

### 查看状态

```bash
# 查看电梯状态话题
rostopic echo /elevator/status

# 查看模式状态
rostopic echo /elevator/mode_status
```

### 使用测试客户端

```bash
# 运行测试客户端
rosrun elevator_control test_client_gui.py
```

## 运行模式编码

| 编码 | 模式名称 |
|------|----------|
| 1 | 手柄模式 |
| 2 | 笼顶操作 |
| 3 | 防坠模式 |
| 4 | 货运模式 |
| 5 | 载人模式 |
| 6 | 遥控模式 |
| 7 | 自动测试 |
| 8 | 刹车检测 |
| 9 | 电机自学习 |
| 10 | 平层自学习 |
| 11 | 楼层标定模式 |
| 12 | 停电模式 |
| 13 | **机器人模式** |

## 消息类型

### ElevatorStatus.msg

```
Header header           # 消息头
string device_name      # 设备编号
int32 run_mode          # 运行模式（1-13）
string message          # 状态消息
```

### ElevatorControl.srv

```
# 请求
int32 command           # 控制命令

# 响应
bool success            # 是否成功
string message          # 响应消息
int32 command           # 返回执行的命令
```

## 服务列表

- `/elevator/mode_switch` - 模式切换服务
- `/elevator/floor_call` - 楼层呼叫服务
- `/elevator/interval_mod` - 上报频率修改服务

## 话题列表

- `/elevator/status` - 电梯详细状态 (ElevatorStatus)
- `/elevator/mode_status` - 电梯模式状态 (Int32)

## 协议说明

### HTTP 请求格式

**URL**: `https://sjj.ywhengbang.cn/SjjPublic4Control/devControl.pub`

**请求头**:
```
Content-Type: application/json
remoteSysCode: YOUR_SYSTEM_CODE
RSASIGN: <RSA 签名>
ptype: json
```

**请求体示例**:
```json
{
    "id": "1234567890",
    "version": "1.0",
    "method": "thing.service.modSwitch",
    "params": {
        "deviceName": "BH0123456789",
        "transtime": "2024-01-01 12:22:22",
        "switch": "1"
    }
}
```

### RSA 签名算法

1. 将 HTTP 体内容进行 SHA256 摘要
2. 使用 RSA 私钥对摘要进行签名
3. 将二进制签名结果进行 Base64 编码

详细实现参考 `elevator_server.py` 中的 `_generate_signature` 方法。

## 故障排查

### 常见问题

1. **签名验证失败**
   - 检查 RSA 私钥格式是否正确
   - 确保私钥包含完整的 BEGIN/END 标记
   - 检查 remote_sys_code 是否正确

2. **设备编号错误**
   - 确认设备编号为 12 位
   - 检查设备是否已注册到平台

3. **超时错误**
   - 检查网络连接
   - 确认服务器地址是否正确
   - 增加 timeout 参数值

### 日志查看

```bash
# 查看节点日志
rosrun rqt_console rqt_console

# 或查看终端输出
```

## 开发说明

### 添加新功能

1. 在 `ElevatorHTTPClient` 类中添加新的请求方法
2. 在 `ElevatorServerNode` 类中创建对应的服务回调
3. 在 `__init__` 中注册新服务
4. 更新消息/服务定义（如需要）

### 测试

```bash
# 从项目根目录构建并检查独立 launch 的节点声明
bash scripts/build.sh --robot-only
source scripts/env_real.sh
roslaunch --nodes elevator_control elevator_server.launch
```

## 安全注意事项

1. **密钥管理**：不要将私钥提交到版本控制系统
2. **访问控制**：限制谁能调用电梯控制服务
3. **错误处理**：确保在异常情况下电梯不会进入危险状态
4. **日志记录**：记录所有控制操作以便审计

## 联系方式

如有问题，请联系技术支持或查看平台文档。

# TileCarrier 底盘 Modbus TCP 接口

本接口依据 `docs/底盘控制IO表20260806更新.xlsx` 的 `MODBUSTCP` 工作表实现。上位机作为 Modbus TCP Client，PLC 作为 Server。

## 1. 连接配置

```yaml
chassis_modbus_tcp_enabled: true
chassis_modbus_tcp_host: 192.168.6.6
chassis_modbus_tcp_port: 502
chassis_modbus_tcp_unit_id: 1
chassis_modbus_tcp_timeout_ms: 200
chassis_modbus_tcp_poll_hz: 20.0
chassis_modbus_raw_log_enabled: true
chassis_modbus_raw_log_file: temp/logs/modbus_tcp.log
chassis_modbus_command_timeout_sec: 1.0
chassis_modbus_manual_zero_write_duration_sec: 2.0
chassis_modbus_auxiliary_command_expiry_sec: 2.0
chassis_modbus_fault_reset_hold_sec: 1.0
chassis_modbus_heartbeat_period_sec: 0.1
chassis_modbus_address_mode: plc
chassis_modbus_command_start_address: 800
chassis_modbus_status_start_address: 830
chassis_modbus_system_status_offset: 1
chassis_modbus_run_status_offset: 2
chassis_modbus_operation_mode_offset: 3
chassis_modbus_brake_status_offset: -1
chassis_modbus_left_wheel_speed_status_offset: 4
chassis_modbus_right_wheel_speed_status_offset: 6
chassis_modbus_steering_status_offset: 8
chassis_modbus_cylinder_status_offset: 10
chassis_modbus_battery_status_offset: 12
chassis_modbus_lighting_status_offset: 16
chassis_modbus_battery_scale: 1.0
```

TileCarrier 默认启用此接口，并直接控制 PLC，不再通过独立底盘驱动包转发。实车启动前必须确认 PLC IP、Unit ID 和寄存器缩放；需要进行无底盘联调时，可临时将 `chassis_modbus_tcp_enabled` 设为 `false`。

导航仍向 `/cmd_vel` 发布速度，`ChassisController` 仅订阅该话题并转换为 Modbus 寄存器，不会向 `/chassis/wheel_speed_cmd`、`/chassis/task_enable` 或 `/chassis/manual_speed_limit` 发布数据。

## 2. 地址规则

配置支持三种地址模式：

```yaml
chassis_modbus_address_mode: plc
```

`plc` 表示按 PLC 地址发送，`D800` 就发送 Modbus 起始地址 `800`，`D830` 就发送 `830`。当前默认使用该模式。

`document` 表示按表格 `MODBUS 地址` 直写，`40001` 就发送 Modbus 起始地址 `40001`，`40030` 就发送 `40030`。

`zero_based` 表示采用标准 Modbus PDU 零基地址：

| PLC地址 | MODBUS地址 | zero_based地址 |
|---|---:|---:|
| `D800` | `40001` | `0` |
| `D830` | `40030` | `29` |

程序每 200ms 使用单寄存器写入命令区，随后使用 `0x03` 读取状态区。当前配置下周期写
`D804` 目标速度、`D806` 目标转向角和 `D810` 油缸控制；`D802` 控制模式仅在首次连接或数值变化时写入。
照明命令到达时单次写入 `D811`。
暂不写 `D800` 心跳、`D801` 空字段、`D803` 空字段、`D805` 空字段、`D807` 空字段、
`D808` 空字段和 `D812-D817` 空字段。
状态读取地址为 `D830–D858`。

## 3. WCS 写 PLC

| PLC 地址 | 偏移 | 字段 | 程序行为 |
|---|---:|---|---|
| `D800` | 0 | 心跳检测 | 不写 |
| `D801` | 1 | 空字段 | 不写 |
| `D802` | 2 | 控制模式 | `1` 行走，`2` 驻车；首次连接或变化时写入 |
| `D804` | 4 | 目标速度 | 按现场方向适配后写入 `-speed × 100`，上位机前进写负值、后退写正值 |
| `D806` | 6 | 目标转向角 | 按现场方向适配后写入 `-steering × 100`，上位机左转写负值、右转写正值 |
| `D809` | 9 | 异常复位 | 写入一次 `1` 并保持1秒，然后写入一次 `0` |
| `D810` | 10 | 油缸控制 | `0` 停止、`1` 上升/伸出、`2` 下降/缩回；1s 未收到新指令自动写 `0` |
| `D811` | 11 | 前照明灯 | `0` 关闭、`1` 近光灯、`2` 远光灯；命令到达时单次写入 |
| `D818` | 18 | 操作屏幕急停 | 软件急停只写 `1`；首次失败后最多重试2次，成功后不重复写 |

超过 1s 未收到有效控制指令时，自动下发零速度并将 `D802` 切为驻车。手动摇杆最后一条
指令超过 2s 后停止周期写入 `D804/D806`；PLC 状态读取及其他辅助命令继续运行。收到新的
摇杆指令后自动恢复速度和转向写入。

油缸最后一条命令超过 1s 时先写 `D810=0`，超过 2s 后停止写 D810。照明和异常复位为
事件型单次写入；如果 PLC 离线导致命令在 2s 内未能写入，则丢弃过期命令，不在后续重连时
补写。新的指令到达后恢复对应寄存器写入。

## 4. PLC 状态读取

`D830–D858` 原始值发布到：

```text
/tile_chassis/status_registers    std_msgs/Int16MultiArray
/tile_chassis/modbus_connected    std_msgs/Bool
```

主要状态：

| PLC 地址 | 状态 |
|---|---|
| `D830` | 心跳 |
| `D831` | 系统状态：1正常、2故障 |
| `D832` | 背砖车运行状态：1行驶中、2驻车 |
| `D833` | 背砖车操作模式：1遥控模式、2远程模式 |
| `D834` | 左轮速度 |
| `D836` | 右轮轮速 |
| `D838` | 前轮转向角度 |
| `D840` | 油缸伸缩长度 |
| `D842` | 电池电量 |
| `D846` | 照明状态：0关闭、1近光、2远光 |
| `D848` | 1，设备急停异常 |
| `D849` | 1，遥控急停异常 |
| `D850` | 1，转向轮故障 |
| `D851` | 1，左轮故障 |
| `D852` | 1，右轮故障 |
| `D853` | 1，油缸传感器故障 |
| `D854` | 1，碰撞传感器触发 |
| `D855` | 1，左前方避障传感器触发 |
| `D856` | 1，左后方避障传感器触发 |
| `D857` | 1，右前方避障传感器触发 |
| `D858` | 1，右后方避障传感器触发 |

20260806 表中 `D834`、`D836`、`D838`、`D840`、`D842` 均为单个 `INT16`
寄存器，分别只读取对应偶数地址；`D835`、`D837`、`D839`、`D841`、`D843`
为空，不再作为前一字段的高位寄存器。

调度程序会将 `D831`、`D832`、`D833`、`D834`、`D836`、`D838`、`D840`、
`D842`、`D846` 和 `D848-D858` 解码后加入 MQTT 综合状态。左、右轮速度分别
上报，不做平均。状态 offset 均以 `D830` 为 0，可通过 YAML 调整。

设备信息中的主要底盘字段：

| MQTT 字段 | 来源 | 含义 |
|---|---|---|
| `chassisSystemStatus` | `D831` | 1正常、2故障 |
| `chassisRunStatus` | `D832` | 1行驶中、2驻车 |
| `chassisOperationMode` | `D833` | 1遥控模式、2远程模式 |
| `leftWheelSpeedMps` | `D834` | 左轮速度 |
| `rightWheelSpeedMps` | `D836` | 右轮速度 |
| `actualSteeringAngleDeg` | `D838` | PLC 实际转向角，单位度，直接返回原始有符号整数值 |
| `cylinderPosition` | `D840` | 油缸伸缩长度 |
| `batteryLevel` | `D842` | 电池电量 |
| `lightingStatus` | `D846` | 0关闭、1近光、2远光 |
| `deviceEmergencyFault` | `D848` | 设备急停异常 |
| `remoteEmergencyFault` | `D849` | 遥控急停异常 |
| `steeringWheelFault` | `D850` | 转向轮故障 |
| `leftWheelFault` | `D851` | 左轮故障 |
| `rightWheelFault` | `D852` | 右轮故障 |
| `cylinderSensorFault` | `D853` | 油缸传感器故障 |
| `collisionSensorTriggered` | `D854` | 碰撞传感器触发 |
| `leftFrontObstacleTriggered` | `D855` | 左前方避障传感器触发 |
| `leftRearObstacleTriggered` | `D856` | 左后方避障传感器触发 |
| `rightFrontObstacleTriggered` | `D857` | 右前方避障传感器触发 |
| `rightRearObstacleTriggered` | `D858` | 右后方避障传感器触发 |

## 5. 数值编码

目标速度和目标转向角按 PLC 程序约定采用有符号 16 位整数：

```text
register = physical_value × scale
```

对应配置：

```yaml
chassis_modbus_speed_scale: 100.0
chassis_modbus_steering_scale: 100.0
chassis_modbus_brake_scale: 1000.0
chassis_modbus_battery_scale: 1.0
```

目标速度写入 `D804`，目标转向角写入 `D806`。20260806 IO 表文字为正值前进、正值左转，但现场实测前后左右均相反，因此程序在写 PLC 前统一取反：

```text
D804 = -speed * 100
D806 = -steering * 100
```

`D838` 是 PLC 返回的整数角度，反馈不做缩放或弧度转换：

```text
actualSteeringAngleDeg = int16(D838)
```

## 6. 独立通信日志

启用 `chassis_modbus_raw_log_enabled` 后，每个 Modbus TCP 请求和响应都会写入
`temp/logs/modbus_tcp.log`，内容包含毫秒时间戳、方向、事务号、字节数和完整十六进制帧。
文件名固定，每次调度程序启动时清空旧内容，运行期间持续追加，因此只保留本次启动的最新日志。

5Hz 轮询每周期包含一次写请求和一次读请求，正常情况下约产生 20 行日志/秒。实车长期运行且
不需要抓取原始通信时，可将 `chassis_modbus_raw_log_enabled` 设置为 `false`。
# Modbus TCP 独立日志

启用 `chassis_modbus_raw_log_enabled` 后，`modbus_tcp.log` 会记录：

- `CONNECT_OK`：TCP 连接建立成功。
- `CONNECT_ERROR`：DNS 解析、连接拒绝或连接超时，包含目标地址和超时配置。
- `TX` / `RX`：完整 Modbus TCP 帧及事务号。
- `ERROR`：发送、接收、协议校验或 Modbus 异常。

因此即使底盘从未连接成功，也会生成连接失败记录。

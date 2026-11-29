# 「完成电梯任务（按机器人设备编码）」接口文档

> 面向前后端联调使用。对应的后端控制器方法：[ElevatorTaskController.completeElevatorTaskByUserDeviceCode](file:///d:\yaokaicheng\code\ideaWorkspace\service-map\map-service\src\main\java\com\bimbox\bimserver\service\map\controller\ElevatorTaskController.java#L168-L178)，核心逻辑在 [ElevatorTaskServiceImpl.completeElevatorTaskByUserDeviceCode](file:///d:\yaokaicheng\code\ideaWorkspace\service-map\map-service\src\main\java\com\bimbox\bimserver\service\map\service\impl\ElevatorTaskServiceImpl.java#L153-L172)。

---

## 一、接口说明

- **用途**：按**机器人设备编码（申请者机器码）**完成该机器人当前正在使用的电梯任务。适用于**机器人不知道任务 ID** 的场景。
- **HTTP 方法**：`PUT`
- **完整路径**：`/bimserver/map/v3/elevatorTasks/complete`
- **数据格式**：JSON，UTF-8
- **鉴权**：需已授权（未授权返回 401，无权限返回 403）

> 备注：另一接口 `PUT /bimserver/map/v3/elevatorTasks/{id}/complete` 为「按任务 ID 完成」，本接口不依赖任务 ID，二者二选一使用。

---

## 二、请求参数

### Query（查询字符串）参数

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `userDeviceCode` | query | String | **是** | 申请者机器码（机器人设备编码），用于定位该机器人「使用中」的电梯任务 |

### 请求路径示例

```
PUT /bimserver/map/v3/elevatorTasks/complete?userDeviceCode=ROBOT_001
```

---

## 三、业务逻辑说明

1. 根据 `userDeviceCode` 查询该机器人当前**状态为「使用中（APPLIED）」**的电梯任务（按创建时间倒序）。
2. 若不存在使用中的电梯任务，则返回 `400`，错误信息为「该机器人当前没有使用中的电梯任务」。
3. 若存在，则**循环完成所有**匹配的使用中任务：
   - 任务状态置为「已完成（FINISHED）」；
   - 记录结束时间 `endAt`；
   - 释放对应电梯：按任务的 `elevatorDeviceCode` 找到电梯设备，将其复位为空闲（IDLE）、清空占用信息（占用机器人、占用起始时间）。若电梯设备记录缺失，则跳过释放并打印告警日志。
4. 返回**最新完成**的任务模型（正常情况下同一机器人对同一电梯仅一条使用中任务；存在多条时全部完成，返回其中最新一条）。

---

## 四、响应

### 成功响应（HTTP 200，`ElevatorTaskModel`）

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | Long | 电梯任务 ID |
| `userDeviceCode` | String | 申请者机器码（机器人设备编码） |
| `elevatorDeviceCode` | String | 目标电梯设备编码 |
| `status` | String | 任务状态码：`1`-错误, `2`-排队中, `3`-使用中, `4`-已完成 |
| `statusDesc` | String | 状态说明 |
| `startAt` | Timestamp(String) | 开始时间 |
| `endAt` | Timestamp(String) | 结束时间 |
| `createAt` | Timestamp(String) | 创建时间 |
| `updateAt` | Timestamp(String) | 更新时间 |

#### 响应示例

```json
{
  "id": 108,
  "userDeviceCode": "ROBOT_001",
  "elevatorDeviceCode": "ELV_002",
  "status": "4",
  "statusDesc": "已完成",
  "startAt": "2026-09-14 09:30:00.0",
  "endAt": "2026-09-14 09:42:15.0",
  "createAt": "2026-09-14 09:29:58.0",
  "updateAt": "2026-09-14 09:42:15.0"
}
```

---

## 五、错误返回（`ExceptionModel`）

所有接口出错时经统一异常处理器返回统一错误结构：

| HTTP 状态码 | 含义 |
|---|---|
| 200 | 成功 |
| 400 | 参数/业务校验失败（如该机器人当前没有使用中的电梯任务） |
| 401 | 未授权 |
| 403 | 无权限 |
| 404 | 资源不存在 |
| 500 | 服务器内部错误 |

#### 错误响应示例

```json
{
  "code": "VALIDATION_FAILED",
  "message": "该机器人当前没有使用中的电梯任务"
}
```

> 具体字段名以全局 `ExceptionModel` 为准，联调时以实际返回为准。

---

## 六、调用示例（curl）

```bash
curl -X PUT \
  '/bimserver/map/v3/elevatorTasks/complete?userDeviceCode=ROBOT_001' \
  -H 'Authorization: <token>' \
  -H 'Accept: application/json'
```
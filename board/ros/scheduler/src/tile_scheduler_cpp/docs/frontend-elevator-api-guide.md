# 前端电梯控制接口文档

- 版本：v1.0
- 日期：2026-08-21

> 本文档覆盖 map 服务 `ModelDeviceController` / `ElevatorTaskController` / `CommonResourceController` 的全部相关接口，并以"查询电梯编号 → 申请使用 → 控制电梯"为主线串联，供前端开发使用。

---

## 一、流程主线总览（deviceCode 串联）

机器人使用电梯的完整流程由三步显式调用 + 一个服务端隐式调度步骤组成。核心是同一个 `deviceCode`（电梯编号 / 变频器编号）贯穿全程。

### 1.1 三步时序图

```
[步骤1 查询电梯编号]            [步骤2 申请使用]               [服务端隐式调度]                  [步骤3 控制电梯]
POST /modelDevices          →  POST /elevatorTasks        →  ElevatorTaskScheduled(1s轮询)  →  POST /common/resource/elevator/devControl
  /projects/{projectId}/page      创建任务 status=QUEUED(2)     电梯空闲→自动占用→APPLIED(3)        floorCall/modSwitch 等
按类型+项目ID 查 deviceCode       elevatorDeviceCode=          前端无需主动占用                  params.deviceName=deviceCode
                                 步骤1 的 deviceCode                                             GET .../realtimeStatus 轮询 moveStatus=ARRIVED
                                                                                                PUT /elevatorTasks/{id}/complete 释放
```

### 1.2 deviceCode 关键映射说明（三步同一值）

| 出现位置 | 字段名 | 取值来源 | 说明 |
|---------|--------|---------|------|
| 步骤1 响应 | `ModelDeviceModel.deviceCode` | 服务端返回 | 电梯编号 / 变频器编号，流程起点 |
| 步骤2 请求 | `ElevatorTaskMetadata.elevatorDeviceCode` | 步骤1 的 `deviceCode` | 指明要申请使用的目标电梯 |
| 步骤3 请求 | `RobotControlRequest.params.deviceName` | 步骤1 的 `deviceCode` | devControl 时定位电梯 |
| 步骤3 查询 | `realtimeStatus` 的 `deviceNumber` 查询参数 | 步骤1 的 `deviceCode` | 查询电梯实时状态 |

> **三者是同一个值（电梯编号 / 变频器编号），前端需全程透传，不可混淆。**

### 1.3 服务端定时调度器（隐式步骤）

- 服务端存在 `ElevatorTaskScheduled` 调度器，每 **1 秒** 轮询一次。
- 步骤2 创建任务后 `status=QUEUED`（排队中）；调度器在目标电梯空闲时自动占用电梯并推进任务为 `APPLIED`（使用中，即"申请到了"）。
- **前端无需主动调用任何"占用"接口**，只需轮询任务状态或实时状态判定是否已获得使用权。
- 排队超过 **60 分钟** 的 `QUEUED` 任务会自动置为 `ERROR`（`status=1`），需重新申请。

---

## 二、流程步骤详解

### 步骤1：查询电梯编号

通过模型注册表类型和项目ID 分页查询设备，获取电梯的 `deviceCode`。

- HTTP：`POST /modelDevices/projects/{projectId}/page`
- Content-Type：`application/json`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| projectId | String | 是 | 项目ID |

**Query 参数：**

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|------|------|------|--------|------|
| pageNumber | int | 否 | 0 | 页码（从 0 开始） |
| pageSize | int | 否 | 0 | 每页条数（0 表示不限制） |

**Body 参数：** `List<String> types`（模型注册表类型列表，JSON 数组）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| types | List&lt;String&gt; | 是 | 模型注册表类型列表，如 `["elevator"]` |

**请求示例：**

```
POST /modelDevices/projects/232d2644-928b-67b4-8252-3a1b8a819ba2/page?pageNumber=0&pageSize=0
Content-Type: application/json

["elevator"]
```

**响应：** `ModelDevicePaging`（分页，元素为 `ModelDeviceModel`）

`ModelDevicePaging` 字段（继承通用 `PageModel<ModelDeviceModel>`，包含元素列表与分页信息，元素类型为 `ModelDeviceModel`）：

`ModelDeviceModel` 字段表：

| 字段 | 类型 | 说明 |
|------|------|------|
| id | String | 设备ID |
| deviceCode | String | 设备编码（电梯编号 / 变频器编号，后续步骤的关键值） |
| projectId | String | 项目ID |
| modelRegistryId | String | 所属模型注册表ID（标量，不嵌套父级对象） |
| status | String | 状态：0-空闲, 1-占用, 2-故障维护 |
| currentUserDeviceCode | String | 当前占用者机器码（空闲时为 null） |
| useStartAt | Timestamp | 使用开始时间（空闲时为 null） |
| createAt | Timestamp | 创建时间 |
| updateAt | Timestamp | 更新时间 |

**响应示例：**

```json
{
  "content": [
    {
      "id": "device-uuid-xxx",
      "deviceCode": "ELEV-001",
      "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
      "modelRegistryId": "registry-uuid-xxx",
      "status": "0",
      "currentUserDeviceCode": null,
      "useStartAt": null,
      "createAt": "2026-08-21T10:00:00.000+0800",
      "updateAt": "2026-08-21T10:00:00.000+0800"
    }
  ],
  "totalElements": 1,
  "totalPages": 1,
  "pageNumber": 0,
  "pageSize": 0
}
```

**说明：**
- 返回的 `deviceCode` 即后续步骤所需的电梯编号，请保存备用。
- `status` 字段：`0`-空闲 / `1`-占用 / `2`-故障维护，可用于判断电梯是否可用。
- 分页包装具体字段以服务端通用 `PageModel` 序列化结果为准，核心数据在元素列表 `content` 中。

---

### 步骤2：申请使用电梯

创建电梯任务，申请使用步骤1 查到的电梯。

- HTTP：`POST /elevatorTasks`
- Content-Type：`application/json`

**Body 参数：** `ElevatorTaskMetadata`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| userDeviceCode | String | 是 | 申请者机器码（机器人设备编号） |
| elevatorDeviceCode | String | 是 | 目标电梯设备编码（取自步骤1 的 `deviceCode`） |

**请求示例：**

```
POST /elevatorTasks
Content-Type: application/json

{
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "ELEV-001"
}
```

**响应：** `ElevatorTaskModel`

| 字段 | 类型 | 说明 |
|------|------|------|
| id | Long | 任务ID（后续步骤需用到） |
| userDeviceCode | String | 申请者机器码 |
| elevatorDeviceCode | String | 目标电梯设备编码 |
| status | String | 任务状态值：1-错误, 2-排队中, 3-使用中, 4-已完成 |
| statusDesc | String | 状态说明（错误 / 排队中 / 使用中 / 已完成） |
| startAt | Timestamp | 开始使用时间（APPLIED 时赋值） |
| endAt | Timestamp | 结束时间（FINISHED 时赋值） |
| createAt | Timestamp | 创建时间 |
| updateAt | Timestamp | 更新时间 |

> `ElevatorTaskPaging` 为分页查询时的响应包装，继承通用 `PageModel<ElevatorTaskModel>`，元素类型为 `ElevatorTaskModel`，字段同上。

**响应示例（创建后 status=2 排队中）：**

```json
{
  "id": 1001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "ELEV-001",
  "status": "2",
  "statusDesc": "排队中",
  "startAt": null,
  "endAt": null,
  "createAt": "2026-08-21T10:00:05.000+0800",
  "updateAt": "2026-08-21T10:00:05.000+0800"
}
```

**状态枚举说明：** `QUEUED(2)` 排队中 → `APPLIED(3)` 使用中 → `FINISHED(4)` 已完成；异常为 `ERROR(1)`。详见第六章。

**"申请到了"的判定方式（二选一）：**

1. **轮询任务状态**：调用 `GET /elevatorTasks/{id}`，当 `status` 变为 `3`（APPLIED）即已获得使用权。
2. **轮询实时状态**：调用 `GET /common/resource/elevator/realtimeStatus?deviceNumber={deviceCode}`，当 `currentHolder` 等于本机器人 `userDeviceCode` 且 `resourceStatus=1`（占用）时即已获得使用权。

> 建议轮询间隔 **1~2 秒**。前端无需主动调用占用接口，服务端调度器会自动推进。

---

### 步骤3：控制电梯

任务进入 `APPLIED` 后，通过机器人联动控制接口操作电梯（呼叫楼层、切换模式等）。

- HTTP：`POST /common/resource/elevator/devControl`
- Content-Type：`application/json`

**Query 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| userDeviceCode | String | 否 | 使用者设备编号（机器人码）。不传时仅校验电梯是否被占用；传了则校验是否匹配当前占用者 |

**Body 参数：** `RobotControlRequest`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | String | 是 | 流水号 |
| version | String | 否 | 版本号，默认 "1.0" |
| method | String | 是 | 操作方法（见下表） |
| params | Map&lt;String,String&gt; | 是 | 参数：`deviceName`（电梯编码）、`transtime`（时间戳）及各功能号特有字段 |

**method 功能号列表：**

| method 值 | 功能 | params 特有字段 |
|-----------|------|------------------|
| thing.service.modSwitch | 梯笼模式切换 | switch |
| thing.service.floorCall | 楼层呼叫 | floor |
| thing.service.intervalMod | 上报频率修改 | interval |
| thing.service.remoteControl | 远程控制 | command |
| thing.service.stateSwitch | 梯笼状态切换 | state |

**字段映射说明：**
- `params.deviceName` = 步骤1 的 `deviceCode`（电梯编号）
- `params.transtime` = 时间戳（如 "2026-08-21 10:00:10"）

**请求示例（楼层呼叫 floorCall，deviceName 用步骤1 的 deviceCode，userDeviceCode 用机器人码）：**

```
POST /common/resource/elevator/devControl?userDeviceCode=ROBOT-001
Content-Type: application/json

{
  "id": "req-001",
  "version": "1.0",
  "method": "thing.service.floorCall",
  "params": {
    "deviceName": "ELEV-001",
    "transtime": "2026-08-21 10:00:10",
    "floor": "3"
  }
}
```

**响应：** `HengbangResult<Map<String, String>>`

| 字段 | 类型 | 说明 |
|------|------|------|
| code | String | 编码，如 SUCCESS-0001 |
| message | String | 查询结果描述 |
| result | Map&lt;String,String&gt; | 业务数据 |
| successful | String | 查询结果英文描述，如 true/false |

**响应示例：**

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {},
  "successful": "true"
}
```

**devControl 校验规则（服务端，前端需注意）：**
- 服务端从 `params.deviceName` 取电梯编码，查找 `ModelDevice`。
- 电梯不存在 → 400。
- 电梯故障（`status=2`）→ 400。
- 不传 `userDeviceCode` 且电梯已被占用 → 400「电梯已被占用」。
- 传了 `userDeviceCode` 但不等于电梯的 `currentUserDeviceCode` → 400「仅当排到首位时，才允许调用电梯」。

**控制期间衔接：**
- 调用 `GET /common/resource/elevator/realtimeStatus` 轮询，`moveStatus=5`（ARRIVED 已到站）表示到达目标楼层，可观察 `doorStatus`（3-已打开）判断门状态以便机器人进出。
- 使用完毕后调用 `PUT /elevatorTasks/{id}/complete` 释放电梯（任务 `APPLIED`→`FINISHED`，电梯复位 `IDLE`）。

`realtimeStatus` 响应字段表（`ElevatorRealtimeStatusModel`，详见第五章）：

| 字段 | 类型 | 说明 |
|------|------|------|
| deviceNumber | String | 设备编号 |
| doorStatus | String | 门状态：0-未知, 1-已关闭, 2-开启中, 3-已打开, 4-关闭中, 5-受阻, 6-故障 |
| moveStatus | String | 运动状态：0-未知, 1-静止, 2-上行, 3-下行, 4-平层中, 5-已到站 |
| serviceStatus | String | 服务状态：0-未知, 1-在线, 2-离线, 3-故障 |
| resourceStatus | String | 资源状态：0-空闲, 1-占用, 2-故障 |
| currentHolder | String | 当前持有者（机器人设备编号，空闲时为 null） |
| useStartAt | Long | 使用开始时间（epoch 毫秒，空闲时为 null） |
| waitingRobotQueue | List&lt;String&gt; | 等待机器人队列（按排队先后升序） |

`complete` 接口简述：`PUT /elevatorTasks/{id}/complete`，响应 `ElevatorTaskModel`，任务 `APPLIED`→`FINISHED`，电梯复位 `IDLE`。详见第四章 4.6。

---

## 三、ModelDeviceController 接口参考

路径前缀：`/modelDevices`

> 说明：本章节不包含 `GET /modelDevices`（分页查询设备）接口，按需求不纳入。如需按 `modelRegistryIds` / `deviceCode` 分页查询，请使用步骤1 的 `POST /modelDevices/projects/{projectId}/page`。

### 3.1 按模型注册表类型和项目ID分页查询设备

- HTTP：`POST /modelDevices/projects/{projectId}/page`
- 详见 **步骤1**，此处保留参数表。

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| projectId | String | 是 | 项目ID |

**Query 参数：**

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|------|------|------|--------|------|
| pageNumber | int | 否 | 0 | 页码 |
| pageSize | int | 否 | 0 | 每页条数 |

**Body 参数：** `List<String> types`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| types | List&lt;String&gt; | 是 | 模型注册表类型列表，JSON 数组，如 `["elevator"]` |

**响应：** `ModelDevicePaging`（元素为 `ModelDeviceModel`，字段表见步骤1）

---

### 3.2 创建设备

- HTTP：`POST /modelDevices`
- Content-Type：`application/json`

**Body 参数：** `ModelDeviceMetadata`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| deviceCode | String | 是 | 设备编码（电梯/升降机的唯一标识） |
| projectId | String | 是 | 项目ID |
| modelRegistryId | String | 是 | 所属模型注册表ID（前端维护关系） |
| status | String | 否 | 状态：0-空闲, 1-占用, 2-故障维护；为空时创建默认空闲(0) |

**请求示例：**

```json
{
  "deviceCode": "ELEV-001",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "modelRegistryId": "registry-uuid-xxx",
  "status": "0"
}
```

**响应：** `ModelDeviceModel`（字段表见步骤1）

**响应示例：**

```json
{
  "id": "device-uuid-xxx",
  "deviceCode": "ELEV-001",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "modelRegistryId": "registry-uuid-xxx",
  "status": "0",
  "currentUserDeviceCode": null,
  "useStartAt": null,
  "createAt": "2026-08-21T10:00:00.000+0800",
  "updateAt": "2026-08-21T10:00:00.000+0800"
}
```

---

### 3.3 批量创建设备

- HTTP：`POST /modelDevices/batch`
- Content-Type：`application/json`

**Body 参数：** `List<ModelDeviceMetadata>`（JSON 数组，元素字段同 3.2）

**请求示例：**

```json
[
  {
    "deviceCode": "ELEV-001",
    "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
    "modelRegistryId": "registry-uuid-xxx",
    "status": "0"
  },
  {
    "deviceCode": "ELEV-002",
    "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
    "modelRegistryId": "registry-uuid-xxx",
    "status": "0"
  }
]
```

**响应：** `List<ModelDeviceModel>`（字段表见步骤1）

---

### 3.4 更新设备

- HTTP：`PUT /modelDevices/{id}`
- Content-Type：`application/json`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | String | 是 | 设备ID |

**Body 参数：** `ModelDeviceMetadata`（字段同 3.2）

**请求示例：**

```
PUT /modelDevices/device-uuid-xxx
Content-Type: application/json

{
  "deviceCode": "ELEV-001",
  "projectId": "232d2644-928b-67b4-8252-3a1b8a819ba2",
  "modelRegistryId": "registry-uuid-xxx",
  "status": "2"
}
```

**响应：** `ModelDeviceModel`（字段表见步骤1）

---

### 3.5 批量删除设备

- HTTP：`DELETE /modelDevices/batch`
- Content-Type：`application/json`

**Body 参数：** `List<String>`（设备ID列表，JSON 数组）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| （数组元素） | String | 是 | 设备ID |

**请求示例：**

```json
["device-uuid-xxx", "device-uuid-yyy"]
```

**响应：** Void（无响应体）

---

## 四、ElevatorTaskController 接口参考

路径前缀：`/elevatorTasks`，共 7 个接口。

### 4.1 分页查询电梯任务

- HTTP：`GET /elevatorTasks`

**Query 参数：**

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|------|------|------|--------|------|
| userDeviceCode | String | 否 | - | 申请者机器码 |
| status | String | 否 | - | 任务状态值（1/2/3/4） |
| pageNumber | int | 否 | 0 | 页码 |
| pageSize | int | 否 | 0 | 每页条数 |

**请求示例：**

```
GET /elevatorTasks?userDeviceCode=ROBOT-001&status=2&pageNumber=0&pageSize=10
```

**响应：** `ElevatorTaskPaging`（元素为 `ElevatorTaskModel`，字段表见步骤2）

---

### 4.2 根据ID查询电梯任务

- HTTP：`GET /elevatorTasks/{id}`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | Long | 是 | 电梯任务ID |

**请求示例：**

```
GET /elevatorTasks/1001
```

**响应：** `ElevatorTaskModel`（字段表见步骤2）

**响应示例（APPLIED 使用中）：**

```json
{
  "id": 1001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "ELEV-001",
  "status": "3",
  "statusDesc": "使用中",
  "startAt": "2026-08-21T10:00:10.000+0800",
  "endAt": null,
  "createAt": "2026-08-21T10:00:05.000+0800",
  "updateAt": "2026-08-21T10:00:10.000+0800"
}
```

---

### 4.3 创建电梯任务

- HTTP：`POST /elevatorTasks`
- 详见 **步骤2**，此处保留参数表。

**Body 参数：** `ElevatorTaskMetadata`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| userDeviceCode | String | 是 | 申请者机器码 |
| elevatorDeviceCode | String | 是 | 目标电梯设备编码（步骤1 的 deviceCode） |

**响应：** `ElevatorTaskModel`（字段表见步骤2）

---

### 4.4 更新电梯任务

- HTTP：`PUT /elevatorTasks/{id}`
- Content-Type：`application/json`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | Long | 是 | 电梯任务ID |

**Body 参数：** `ElevatorTaskMetadata`（字段同 4.3）

**请求示例：**

```
PUT /elevatorTasks/1001
Content-Type: application/json

{
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "ELEV-001"
}
```

**响应：** `ElevatorTaskModel`（字段表见步骤2）

**约束：** `status=3`（APPLIED 使用中）的任务不可修改。

---

### 4.5 删除电梯任务

- HTTP：`DELETE /elevatorTasks/{id}`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | Long | 是 | 电梯任务ID |

**请求示例：**

```
DELETE /elevatorTasks/1001
```

**响应：** Void（无响应体）

**约束：** `status=3`（APPLIED 使用中）的任务不可删除。适用于取消 `QUEUED` 状态的排队任务。

---

### 4.6 完成电梯任务

- HTTP：`PUT /elevatorTasks/{id}/complete`

**Path 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | Long | 是 | 电梯任务ID（步骤2 创建时返回的 id） |

**请求示例：**

```
PUT /elevatorTasks/1001/complete
```

**响应：** `ElevatorTaskModel`（字段表见步骤2）

**响应示例（status 变为 4 已完成）：**

```json
{
  "id": 1001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "ELEV-001",
  "status": "4",
  "statusDesc": "已完成",
  "startAt": "2026-08-21T10:00:10.000+0800",
  "endAt": "2026-08-21T10:05:00.000+0800",
  "createAt": "2026-08-21T10:00:05.000+0800",
  "updateAt": "2026-08-21T10:05:00.000+0800"
}
```

**状态流转说明：**
- 任务 `status`：`3`（APPLIED 使用中）→ `4`（FINISHED 已完成）
- 电梯 `ModelDevice`：`status` `1`（OCCUPIED 占用）→ `0`（IDLE 空闲），`currentUserDeviceCode` 置空，`useStartAt` 置空
- 完成后，下一个排队任务（如有）将在下一次 1s 轮询中被自动占用

---

### 4.7 批量删除电梯任务

- HTTP：`DELETE /elevatorTasks/batch`
- Content-Type：`application/json`

**Body 参数：** `List<Long>`（任务ID列表，JSON 数组）

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| （数组元素） | Long | 是 | 电梯任务ID |

**请求示例：**

```json
[1001, 1002, 1003]
```

**响应：** Void（无响应体）

---

## 五、CommonResourceController 接口参考

路径前缀：`/common/resource`，共 4 个接口。

### 5.1 升降机在线数据帧

- HTTP：`GET /common/resource/elevator/online`

**Query 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| deviceNumberArray | String | 是 | 变频器编号，多个参数逗号分隔 |

**请求示例：**

```
GET /common/resource/elevator/online?deviceNumberArray=ELEV-001,ELEV-002
```

**响应：** `HengbangResult<Map<String, String>>`（key=设备编号，value=online/offline）

| 字段 | 类型 | 说明 |
|------|------|------|
| code | String | 编码，如 SUCCESS-0001 |
| message | String | 查询结果描述 |
| result | Map&lt;String,String&gt; | 业务数据，key=设备编号，value=online/offline |
| successful | String | 查询结果英文描述，如 true/false |

**响应示例：**

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "ELEV-001": "online",
    "ELEV-002": "offline"
  },
  "successful": "true"
}
```

---

### 5.2 升降机实时数据帧

- HTTP：`GET /common/resource/elevator/runtimeData`

**Query 参数：**

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|------|------|------|--------|------|
| deviceNumberArray | String | 是 | - | 变频器编号，多个参数逗号分隔 |
| dataType | String | 否 | SjjRuntimeData | 数据类型，固定值 SjjRuntimeData |

**请求示例：**

```
GET /common/resource/elevator/runtimeData?deviceNumberArray=ELEV-001&dataType=SjjRuntimeData
```

**响应：** `HengbangResult<List<ElevatorRuntimeDataModel>>`

| 字段 | 类型 | 说明 |
|------|------|------|
| code | String | 编码，如 SUCCESS-0001 |
| message | String | 查询结果描述 |
| result | List&lt;ElevatorRuntimeDataModel&gt; | 业务数据，恒邦原始实时数据帧列表 |
| successful | String | 查询结果英文描述，如 true/false |

**说明：** 返回恒邦原始实时数据帧，字段众多（如 `runMode` 运行模式、`moveStatus` 运行方向、`cageCurrentFloor` 当前楼层、`targetFloor` 目标楼层、`weight` 载重、`byte4Bit2` 自动进料门关到位等位状态）。如需核心状态聚合，推荐使用 5.3 的 `realtimeStatus` 接口。

**响应示例（节选）：**

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": [
    {
      "deviceId": "xxx",
      "devicenumber": "ELEV-001",
      "runMode": "13",
      "moveStatus": "0x0f",
      "cageCurrentFloor": "3",
      "targetFloor": "3",
      "weight": "0",
      "byte4Bit2": "1"
    }
  ],
  "successful": "true"
}
```

---

### 5.3 升降机实时状态

- HTTP：`GET /common/resource/elevator/realtimeStatus`

**Query 参数：**

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|------|------|------|--------|------|
| deviceNumber | String | 是 | - | 变频器编号（步骤1 的 deviceCode） |
| dataType | String | 否 | SjjRuntimeData | 数据类型，固定值 SjjRuntimeData |

**请求示例：**

```
GET /common/resource/elevator/realtimeStatus?deviceNumber=ELEV-001&dataType=SjjRuntimeData
```

**响应：** `ElevatorRealtimeStatusModel`

| 字段 | 类型 | 说明 |
|------|------|------|
| deviceNumber | String | 设备编号 |
| doorStatus | String | 门状态：0-未知, 1-已关闭, 2-开启中, 3-已打开, 4-关闭中, 5-受阻, 6-故障 |
| moveStatus | String | 运动状态：0-未知, 1-静止, 2-上行, 3-下行, 4-平层中, 5-已到站 |
| serviceStatus | String | 服务状态：0-未知, 1-在线, 2-离线, 3-故障 |
| resourceStatus | String | 资源状态：0-空闲, 1-占用, 2-故障 |
| currentHolder | String | 当前持有者（机器人设备编号，空闲时为 null） |
| useStartAt | Long | 使用开始时间（epoch 毫秒，空闲时为 null） |
| waitingRobotQueue | List&lt;String&gt; | 等待机器人队列（机器人设备编号列表，按排队先后升序） |

**响应示例：**

```json
{
  "deviceNumber": "ELEV-001",
  "doorStatus": "1",
  "moveStatus": "5",
  "serviceStatus": "1",
  "resourceStatus": "1",
  "currentHolder": "ROBOT-001",
  "useStartAt": 1756040410000,
  "waitingRobotQueue": ["ROBOT-002", "ROBOT-003"]
}
```

**关键说明：**
- `waitingRobotQueue` 来自任务表中 `status=QUEUED` 的任务，按 `createAt` 升序排列，前端可用于展示排队情况。
- 当 `currentHolder` 等于本机器人 `userDeviceCode` 且 `resourceStatus=1`（占用）时，说明本机器人已获得电梯使用权，可进行步骤3。
- `moveStatus=5`（ARRIVED 已到站）用于判断电梯已到达目标楼层。

---

### 5.4 机器人联动控制

- HTTP：`POST /common/resource/elevator/devControl`
- 详见 **步骤3**，此处保留参数表。

**Query 参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| userDeviceCode | String | 否 | 使用者设备编号（机器人码）。不传时仅校验电梯是否被占用；传了则校验是否匹配当前占用者 |

**Body 参数：** `RobotControlRequest`

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| id | String | 是 | 流水号 |
| version | String | 否 | 版本号，默认 "1.0" |
| method | String | 是 | 操作方法（见步骤3 功能号列表） |
| params | Map&lt;String,String&gt; | 是 | 参数：deviceName（步骤1 的 deviceCode）、transtime（时间戳）及各功能号特有字段 |

**响应：** `HengbangResult<Map<String, String>>`（字段表见步骤3）

---

## 六、状态枚举对照表

### 6.1 电梯任务状态 ElevatorTaskStatusEnum

| 枚举名 | value | 说明 |
|--------|-------|------|
| ERROR | 1 | 错误 |
| QUEUED | 2 | 排队中 |
| APPLIED | 3 | 使用中 |
| FINISHED | 4 | 已完成 |

### 6.2 电梯设备资源状态 ModelDeviceStatusEnum

| 枚举名 | value | 说明 |
|--------|-------|------|
| IDLE | 0 | 空闲 |
| OCCUPIED | 1 | 占用 |
| MAINTENANCE | 2 | 故障 |

### 6.3 升降机门状态 ElevatorDoorStatusEnum

| 枚举名 | value | 说明 |
|--------|-------|------|
| UNKNOWN | 0 | 未知 |
| CLOSED | 1 | 已关闭 |
| OPENING | 2 | 开启中 |
| OPENED | 3 | 已打开 |
| CLOSING | 4 | 关闭中 |
| BLOCKED | 5 | 受阻 |
| FAULT | 6 | 故障 |

### 6.4 升降机运动状态 ElevatorMoveStatusEnum

| 枚举名 | value | 说明 |
|--------|-------|------|
| UNKNOWN | 0 | 未知 |
| STATIC | 1 | 静止 |
| UP | 2 | 上行 |
| DOWN | 3 | 下行 |
| LEVELING | 4 | 平层中 |
| ARRIVED | 5 | 已到站 |

### 6.5 升降机服务状态 ElevatorServiceStatusEnum

| 枚举名 | value | 说明 |
|--------|-------|------|
| UNKNOWN | 0 | 未知 |
| ONLINE | 1 | 在线 |
| OFFLINE | 2 | 离线 |
| FAULT | 3 | 故障 |

---

## 七、前端注意事项

1. **deviceCode vs userDeviceCode**：`deviceCode` 是电梯 / 设备自身的编码（步骤1 查询得到）；`userDeviceCode` 是机器人（使用者）的机器码（步骤2 申请时传入）。两者不可混淆。
2. **deviceCode 三步一致性**：步骤1 查询得到 `deviceCode` → 步骤2 作为 `elevatorDeviceCode` → 步骤3 作为 `params.deviceName` 与 `realtimeStatus` 的 `deviceNumber`，全程同一值，需透传保持一致。
3. **devControl 校验**：调用步骤3 前，必须确保任务已 `APPLIED`、`currentHolder` 等于本机器人 `userDeviceCode`，否则会返回 400「仅当排到首位时，才允许调用电梯」。
4. **排队超时**：`QUEUED` 状态超过 60 分钟未被调度占用，将自动置为 `ERROR`（`status=1`）。前端应提示用户重新申请。
5. **APPLIED 不可删改**：`status=3`（使用中）的任务不能调用更新（`PUT /elevatorTasks/{id}`）或删除（`DELETE /elevatorTasks/{id}`）接口。如需中断，应先调用完成接口（`PUT /elevatorTasks/{id}/complete`）。
6. **轮询建议**：`realtimeStatus` 与任务状态查询建议轮询间隔 1~2 秒。
7. **完成时机**：机器人完成电梯使用后应及时调用 `PUT /elevatorTasks/{id}/complete` 释放电梯，供后续排队任务使用。

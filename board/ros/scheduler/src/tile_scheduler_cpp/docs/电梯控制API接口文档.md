# BIMserver Map Service API 接口文档

> **版本**：v1.0
> **服务名**：`bimserver-map-service`
> **生成日期**：2026-07-21
> **适用范围**：公共资源、电梯任务、升降机实时状态、机器人联动控制四大类接口

---

## 1. 文档说明

### 1.1 文档目的

本手册旨在为调用 `bimserver-map-service` 的下游系统（含机器人控制端、Web 前端、运维平台等）提供统一、标准、可落地的接口规范，确保接入方在无需阅读源码的情况下即可正确完成对接。

### 1.2 适用范围

| 模块 | 范围 |
|---|---|
| 公共资源 | 公共资源的创建、查询、更新、删除（含批量） |
| 电梯任务 | 任务的创建、查询、更新、删除、完成（状态推进） |
| 升降机实时状态 | 在线状态、实时数据帧、聚合状态查询 |
| 机器人联动控制 | 梯笼模式切换、楼层呼叫、上报频率修改、远程控制、梯笼状态切换 |

### 1.3 术语表

| 术语 | 说明 |
|---|---|
| `deviceCode` | BIMserver 内部公共资源设备编码，存储于 `CommonResource.deviceCode` 字段 |
| `deviceNumber` | 恒邦变频器编号，与 `deviceCode` 在本系统中为同一概念（数据库中 `CommonResource.deviceCode` 实际存储恒邦变频器编号） |
| `userDeviceCode` | 申请者（机器人）的机器码，用于电梯任务排队与权限校验 |
| `elevatorDeviceCode` | 电梯任务中指定的目标电梯设备编码，须等于已创建公共资源的 `deviceCode` |
| `deviceName` | `RobotControlRequest.params.deviceName` 字段，取值等于目标电梯的 `deviceCode` |
| `method` | 机器人联动控制的功能号，如 `thing.service.modSwitch` |
| `QUEUED / APPLIED / FINISHED` | 电梯任务状态枚举，值依次为 `2 / 3 / 4` |
| `IDLE / OCCUPIED / MAINTENANCE` | 公共资源状态枚举，值依次为 `0 / 1 / 2` |

### 1.4 通用约定

#### 1.4.1 基础 URL

```
http://{host}:{port}/bimserver/map/v3
```

- **默认端口**：`18021`
- **上下文路径**：`/bimserver/map/v3`（由 `${bimserverServicePrefix:/bimserver}/map${bimserverVersion:/v3}` 组合而成）
- 本文档所有接口的"请求 URL"均包含此前缀

#### 1.4.2 统一错误响应结构（ExceptionModel）

所有非 2xx 响应均返回如下结构：

| 字段 | 类型 | 说明 |
|---|---|---|
| code | String | 错误码 |
| message | String | 错误信息描述 |
| (扩展字段) | - | 由 `ExceptionModelFactory` 决定，如 `timestamp`、`details` 等 |

#### 1.4.3 统一分页响应结构（PageModel\<T\>）

| 字段 | 类型 | 说明 |
|---|---|---|
| content | List\<T\> | 当前页数据列表 |
| totalPages | int | 总页数 |
| totalElements | long | 总记录数 |
| pageNumber | int | 当前页码（从 0 开始） |
| pageSize | int | 每页数量 |
| (扩展字段) | - | 由基类决定 |

#### 1.4.4 通用 HTTP 状态码

| 状态码 | 含义 | 响应类型 |
|---|---|---|
| 200 | OK | 各接口具体返回类型 |
| 401 | UNAUTHORIZED | `ExceptionModel` |
| 403 | FORBIDDEN | `ExceptionModel` |
| 404 | NOT_FOUND | `ExceptionModel` |
| 500 | INTERNAL_ERROR | `ExceptionModel` |

#### 1.4.5 通用错误码表

业务层抛出的 `BadRequestException` 统一映射为 HTTP 400，错误信息（中文）如下表（按模块归类，详见各接口的"错误码说明"小节）：

| 模块 | 错误信息 | 触发场景 |
|---|---|---|
| 公共资源 | 公共资源参数不能为空 | 创建/更新时 `metadata` 为 null |
| 公共资源 | 设备编码不能为空 | `deviceCode` 为空 |
| 公共资源 | 资源类型不能为空 | `type` 为空 |
| 公共资源 | 资源状态无效 | `status` 非 `0/1/2` |
| 公共资源 | 设备编码已存在 | `deviceCode` 重复 |
| 公共资源 | 公共资源不存在 | 按 ID 查询/更新/删除时未找到 |
| 公共资源 | 公共资源使用中,不允许更新 | 资源处于 `OCCUPIED(1)` 时更新 |
| 公共资源 | 公共资源使用中,不允许删除 | 资源处于 `OCCUPIED(1)` 时删除 |
| 电梯任务 | 电梯任务不存在 | 按 ID 查询/更新/删除/完成时未找到 |
| 电梯任务 | 任务已申请，不可修改 | 任务处于 `APPLIED(3)` 时更新 |
| 电梯任务 | 任务已申请，不可删除 | 任务处于 `APPLIED(3)` 时删除 |
| 机器人控制 | 仅当排到首位时，才允许调用电梯 | `CommonResource.currentUserDeviceCode != userDeviceCode` |
| 升降机状态 | 查询升降机实时状态失败: ... | 实时数据帧 JSON 反序列化失败 |

#### 1.4.6 鉴权说明

代码层面以 HTTP 401/403 响应码声明鉴权场景，具体鉴权拦截器由网关或上层框架统一实现，调用方应携带平台要求的认证头（如 `Authorization`、`Cookie` 等）。本文档不规定具体鉴权字段。

### 1.5 HengbangResult 上游包装说明

恒邦（zjsj）升降机相关接口（在线数据帧、实时数据帧、设备控制）返回统一包装结构 `HengbangResult<T>`：

| 字段 | 类型 | 说明 |
|---|---|---|
| code | String | 编码，如 `SUCCESS-0001` |
| message | String | 查询结果描述 |
| result | T | 业务数据 |
| successful | String | 查询结果英文描述，`true` / `false` |

> **注意**：仅"升降机实时状态聚合"接口（4.3）已剥外层包装，直接返回 `List<ElevatorRealtimeStatusModel>`；其余恒邦相关接口均返回完整 `HengbangResult`。

---

## 2. 公共资源接口

> **Controller**：`CommonResourceController`
> **类级 `@RequestMapping`**：`/common/resource`
> **完整前缀**：`/bimserver/map/v3/common/resource`

### 2.1 创建公共资源

**接口名称**：创建公共资源

**请求 URL**：`POST /bimserver/map/v3/common/resource`

**请求方法**：`POST`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| metadata | Body | CommonResourceMetadata | 是 | 公共资源信息 | - |

`CommonResourceMetadata` 字段：

| 字段 | 类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|
| deviceCode | String | 是 | 设备编码（恒邦变频器编号） | 任意非空字符串，且全局唯一 |
| type | String | 是 | 公共资源类型 | `0`-电梯 |
| status | String | 否 | 状态；未传时默认 `0` | `0`-空闲, `1`-占用, `2`-故障维护 |
| currentUserDeviceCode | String | 否 | 当前占用设备编码 | `status=1` 时有意义 |
| useStartAt | Timestamp | 否 | 使用开始时间 | `status=1` 时有意义，ISO-8601 时间字符串 |

**响应数据结构**：`CommonResourceModel`

| 字段 | 类型 | 说明 | 取值范围 |
|---|---|---|---|
| id | Long | 公共资源 ID | 正整数 |
| deviceCode | String | 设备编码 | - |
| type | String | 公共资源类型 | `0`-电梯 |
| status | String | 状态 | `0`/`1`/`2` |
| currentUserDeviceCode | String | 当前占用设备编码 | - |
| useStartAt | Timestamp | 使用开始时间 | - |
| createAt | Timestamp | 创建时间 | - |
| updateAt | Timestamp | 更新时间 | - |

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 公共资源参数不能为空 | 检查请求体是否为 null |
| 400 | 设备编码不能为空 | 补全 `deviceCode` |
| 400 | 资源类型不能为空 | 补全 `type` |
| 400 | 资源状态无效 | `status` 传 `0/1/2` 之一或不传 |
| 400 | 设备编码已存在 | 更换 `deviceCode` 或改用更新接口 |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "deviceCode": "HB-LIFT-001",
  "type": "0",
  "status": "0"
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 1001,
  "deviceCode": "HB-LIFT-001",
  "type": "0",
  "status": "0",
  "currentUserDeviceCode": null,
  "useStartAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:00:00.000+08:00"
}
```

失败（HTTP 400，设备编码重复）：

```json
{
  "code": "BAD_REQUEST",
  "message": "设备编码已存在"
}
```

---

### 2.2 分页查询公共资源

**接口名称**：分页查询公共资源

**请求 URL**：`GET /bimserver/map/v3/common/resource`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| deviceCode | Query | String | 否 | 设备编码 | - |
| type | Query | String | 否 | 资源类型 | `0`-电梯 |
| pageNumber | Query | int | 否 | 页码，默认 `0` | ≥0 |
| pageSize | Query | int | 否 | 每页数量，默认 `10` | ≥1 |

**响应数据结构**：`CommonResourcePaging`（继承 `PageModel<CommonResourceModel>`）

| 字段 | 类型 | 说明 |
|---|---|---|
| content | List\<CommonResourceModel\> | 当前页数据列表 |
| totalPages | int | 总页数 |
| totalElements | long | 总记录数 |
| pageNumber | int | 当前页码 |
| pageSize | int | 每页数量 |

`CommonResourceModel` 字段同 [2.1 响应数据结构](#21-创建公共资源)。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查数据库连接与查询条件 |

**示例请求**：

```http
GET /bimserver/map/v3/common/resource?type=0&pageNumber=0&pageSize=10 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "content": [
    {
      "id": 1001,
      "deviceCode": "HB-LIFT-001",
      "type": "0",
      "status": "0",
      "currentUserDeviceCode": null,
      "useStartAt": null,
      "createAt": "2026-07-21T10:00:00.000+08:00",
      "updateAt": "2026-07-21T10:00:00.000+08:00"
    }
  ],
  "totalPages": 1,
  "totalElements": 1,
  "pageNumber": 0,
  "pageSize": 10
}
```

失败（HTTP 500）：

```json
{
  "code": "INTERNAL_ERROR",
  "message": "internal error"
}
```

---

### 2.3 根据 ID 查询公共资源

**接口名称**：根据 ID 查询公共资源

**请求 URL**：`GET /bimserver/map/v3/common/resource/{id}`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 公共资源 ID | 正整数 |

**响应数据结构**：`CommonResourceModel`（同 [2.1 响应数据结构](#21-创建公共资源)）

> **注意**：若资源不存在，Service 返回 `null`，响应体为 `null`（HTTP 仍为 200）。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查 ID 格式与数据库连接 |

**示例请求**：

```http
GET /bimserver/map/v3/common/resource/1001 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 1001,
  "deviceCode": "HB-LIFT-001",
  "type": "0",
  "status": "0",
  "currentUserDeviceCode": null,
  "useStartAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:00:00.000+08:00"
}
```

失败（HTTP 200，资源不存在时返回 null）：

```
null
```

---

### 2.4 更新公共资源

**接口名称**：更新公共资源

**请求 URL**：`PUT /bimserver/map/v3/common/resource/{id}`

**请求方法**：`PUT`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 公共资源 ID | 正整数 |
| metadata | Body | CommonResourceMetadata | 是 | 公共资源信息 | 同 [2.1](#21-创建公共资源) |

> **重要语义**：Service 使用 `BeanUtils.copyProperties(metadata, existingEntity)` 覆盖实体，`metadata` 中传 `null` 的字段也会覆盖原值。调用方必须传完整字段，不要局部更新。

**响应数据结构**：`CommonResourceModel`（同 [2.1 响应数据结构](#21-创建公共资源)）

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 公共资源不存在 | 校验 `id` 是否正确 |
| 400 | 公共资源使用中,不允许更新 | 资源处于占用状态，待释放后重试 |
| 400 | 设备编码不能为空 | 补全 `deviceCode` |
| 400 | 资源类型不能为空 | 补全 `type` |
| 400 | 资源状态无效 | `status` 传 `0/1/2` 之一或不传 |
| 400 | 设备编码已存在 | 更换 `deviceCode` 或保持原值 |

**示例请求**：

```http
PUT /bimserver/map/v3/common/resource/1001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "deviceCode": "HB-LIFT-001",
  "type": "0",
  "status": "2"
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 1001,
  "deviceCode": "HB-LIFT-001",
  "type": "0",
  "status": "2",
  "currentUserDeviceCode": null,
  "useStartAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T11:00:00.000+08:00"
}
```

失败（HTTP 400，资源使用中）：

```json
{
  "code": "BAD_REQUEST",
  "message": "公共资源使用中,不允许更新"
}
```

---

### 2.5 删除公共资源

**接口名称**：删除公共资源（软删除）

**请求 URL**：`DELETE /bimserver/map/v3/common/resource/{id}`

**请求方法**：`DELETE`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 公共资源 ID | 正整数 |

**响应数据结构**：无响应体（HTTP 200 + 空 body）

> **说明**：软删除实现为 `active = false`，查询接口均不返回已删除记录。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 公共资源不存在 | 校验 `id` 是否正确 |
| 400 | 公共资源使用中,不允许删除 | 资源处于占用状态，待释放后重试 |

**示例请求**：

```http
DELETE /bimserver/map/v3/common/resource/1001 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200，无响应体）

失败（HTTP 400，资源使用中）：

```json
{
  "code": "BAD_REQUEST",
  "message": "公共资源使用中,不允许删除"
}
```

---

### 2.6 批量删除公共资源

**接口名称**：批量删除公共资源（软删除）

**请求 URL**：`DELETE /bimserver/map/v3/common/resource/batch`

**请求方法**：`DELETE`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| ids | Body | List\<Long\> | 是 | 公共资源 ID 列表 | 正整数列表 |

**响应数据结构**：无响应体（HTTP 200 + 空 body）

> **重要语义**：逐个调用 `deleteCommonResource(id)`，任一 ID 不满足删除条件会立即抛出异常并终止整个批量操作（非原子事务，已删除的记录不会回滚）。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 公共资源不存在 | 检查列表中是否存在无效 ID |
| 400 | 公共资源使用中,不允许删除 | 移除占用中的 ID 后重试 |

**示例请求**：

```http
DELETE /bimserver/map/v3/common/resource/batch HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

[1001, 1002, 1003]
```

**示例响应**：

成功（HTTP 200，无响应体）

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "公共资源使用中,不允许删除"
}
```

---

### 2.7 公共资源状态枚举说明

#### CommonResourceTypeEnum

| 名称 | des | value |
|---|---|---|
| Elevator | 电梯 | `0` |

#### CommonResourceStatusEnum

| 名称 | des | value |
|---|---|---|
| IDLE | 空闲 | `0` |
| OCCUPIED | 占用 | `1` |
| MAINTENANCE | 故障 | `2` |

---

## 3. 电梯任务接口

> **Controller**：`ElevatorTaskController`
> **类级 `@RequestMapping`**：`/elevatorTasks`
> **完整前缀**：`/bimserver/map/v3/elevatorTasks`

### 3.1 创建电梯任务

**接口名称**：创建电梯任务

**请求 URL**：`POST /bimserver/map/v3/elevatorTasks`

**请求方法**：`POST`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| metadata | Body | ElevatorTaskMetadata | 是 | 电梯任务信息 | - |

`ElevatorTaskMetadata` 字段：

| 字段 | 类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|
| userDeviceCode | String | 是 | 申请者机器码 | 任意非空字符串 |
| elevatorDeviceCode | String | 是 | 目标电梯设备编码 | 须等于已创建公共资源的 `deviceCode` |

> **业务逻辑**：Service 强制将 `status` 初始化为 `QUEUED("2")`、`statusDesc` 设为"排队中"，使任务可被 `ElevatorTaskScheduled` 调度器拾取。

**响应数据结构**：`ElevatorTaskModel`

| 字段 | 类型 | 说明 | 取值范围 |
|---|---|---|---|
| id | Long | 任务 ID | 正整数 |
| userDeviceCode | String | 申请者机器码 | - |
| elevatorDeviceCode | String | 目标电梯设备编码 | - |
| status | String | 任务状态 | `1`-错误, `2`-排队中, `3`-使用中, `4`-已完成 |
| statusDesc | String | 状态说明 | - |
| startAt | Timestamp | 开始时间（进入 `APPLIED` 时设置） | - |
| endAt | Timestamp | 结束时间（进入 `FINISHED` 时设置） | - |
| createAt | Timestamp | 创建时间 | - |
| updateAt | Timestamp | 更新时间 | - |

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查请求体格式与数据库连接 |

**示例请求**：

```http
POST /bimserver/map/v3/elevatorTasks HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "HB-LIFT-001"
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 2001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "HB-LIFT-001",
  "status": "2",
  "statusDesc": "排队中",
  "startAt": null,
  "endAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:00:00.000+08:00"
}
```

失败（HTTP 500）：

```json
{
  "code": "INTERNAL_ERROR",
  "message": "internal error"
}
```

---

### 3.2 分页查询电梯任务

**接口名称**：分页查询电梯任务

**请求 URL**：`GET /bimserver/map/v3/elevatorTasks`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| userDeviceCode | Query | String | 否 | 申请者机器码 | - |
| status | Query | String | 否 | 任务状态 | `1`/`2`/`3`/`4` |
| pageNumber | Query | int | 否 | 页码，默认 `0` | ≥0 |
| pageSize | Query | int | 否 | 每页数量，默认 `10` | ≥1 |

**响应数据结构**：`ElevatorTaskPaging`（继承 `PageModel<ElevatorTaskModel>`）

| 字段 | 类型 | 说明 |
|---|---|---|
| content | List\<ElevatorTaskModel\> | 当前页数据列表 |
| totalPages | int | 总页数 |
| totalElements | long | 总记录数 |
| pageNumber | int | 当前页码 |
| pageSize | int | 每页数量 |

`ElevatorTaskModel` 字段同 [3.1 响应数据结构](#31-创建电梯任务)。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查数据库连接与查询条件 |

**示例请求**：

```http
GET /bimserver/map/v3/elevatorTasks?userDeviceCode=ROBOT-001&status=2&pageNumber=0&pageSize=10 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "content": [
    {
      "id": 2001,
      "userDeviceCode": "ROBOT-001",
      "elevatorDeviceCode": "HB-LIFT-001",
      "status": "2",
      "statusDesc": "排队中",
      "startAt": null,
      "endAt": null,
      "createAt": "2026-07-21T10:00:00.000+08:00",
      "updateAt": "2026-07-21T10:00:00.000+08:00"
    }
  ],
  "totalPages": 1,
  "totalElements": 1,
  "pageNumber": 0,
  "pageSize": 10
}
```

---

### 3.3 根据 ID 查询电梯任务

**接口名称**：根据 ID 查询电梯任务

**请求 URL**：`GET /bimserver/map/v3/elevatorTasks/{id}`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 电梯任务 ID | 正整数 |

**响应数据结构**：`ElevatorTaskModel`（同 [3.1 响应数据结构](#31-创建电梯任务)）

> **注意**：若任务不存在，Service 返回 `null`，响应体为 `null`（HTTP 仍为 200）。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查 ID 格式与数据库连接 |

**示例请求**：

```http
GET /bimserver/map/v3/elevatorTasks/2001 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 2001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "HB-LIFT-001",
  "status": "3",
  "statusDesc": "使用中",
  "startAt": "2026-07-21T10:00:05.000+08:00",
  "endAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:00:05.000+08:00"
}
```

---

### 3.4 更新电梯任务

**接口名称**：更新电梯任务

**请求 URL**：`PUT /bimserver/map/v3/elevatorTasks/{id}`

**请求方法**：`PUT`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 电梯任务 ID | 正整数 |
| metadata | Body | ElevatorTaskMetadata | 是 | 电梯任务信息 | 同 [3.1](#31-创建电梯任务) |

> **重要语义**：Service 使用 `BeanUtils.copyProperties(metadata, existingEntity)` 覆盖实体，**仅覆盖 `userDeviceCode`、`elevatorDeviceCode`**；状态字段（`status`、`statusDesc`、`startAt`、`endAt` 等）由调度器独占维护，原样保留。任务处于 `APPLIED(3)` 时禁止更新。

**响应数据结构**：`ElevatorTaskModel`（同 [3.1 响应数据结构](#31-创建电梯任务)）

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 电梯任务不存在 | 校验 `id` 是否正确 |
| 400 | 任务已申请，不可修改 | 任务处于使用中，待完成后才能修改 |

**示例请求**：

```http
PUT /bimserver/map/v3/elevatorTasks/2001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "userDeviceCode": "ROBOT-002",
  "elevatorDeviceCode": "HB-LIFT-001"
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 2001,
  "userDeviceCode": "ROBOT-002",
  "elevatorDeviceCode": "HB-LIFT-001",
  "status": "2",
  "statusDesc": "排队中",
  "startAt": null,
  "endAt": null,
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:01:00.000+08:00"
}
```

失败（HTTP 400，任务使用中）：

```json
{
  "code": "BAD_REQUEST",
  "message": "任务已申请，不可修改"
}
```

---

### 3.5 完成电梯任务（状态推进）

**接口名称**：完成电梯任务

**请求 URL**：`PUT /bimserver/map/v3/elevatorTasks/{id}/complete`

**请求方法**：`PUT`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 电梯任务 ID | 正整数 |

**响应数据结构**：`ElevatorTaskModel`（同 [3.1 响应数据结构](#31-创建电梯任务)）

> **业务逻辑**：
> 1. 将任务状态置为 `FINISHED("4")`，`statusDesc` 置为"已完成"，`endAt` 设为当前时间。
> 2. 联动更新对应的 `CommonResource`：状态置为 `IDLE("0")`、清空 `currentUserDeviceCode`、清空 `useStartAt`。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 电梯任务不存在 | 校验 `id` 是否正确 |

**示例请求**：

```http
PUT /bimserver/map/v3/elevatorTasks/2001/complete HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "id": 2001,
  "userDeviceCode": "ROBOT-001",
  "elevatorDeviceCode": "HB-LIFT-001",
  "status": "4",
  "statusDesc": "已完成",
  "startAt": "2026-07-21T10:00:05.000+08:00",
  "endAt": "2026-07-21T10:05:00.000+08:00",
  "createAt": "2026-07-21T10:00:00.000+08:00",
  "updateAt": "2026-07-21T10:05:00.000+08:00"
}
```

失败（HTTP 400，任务不存在）：

```json
{
  "code": "BAD_REQUEST",
  "message": "电梯任务不存在"
}
```

---

### 3.6 删除电梯任务

**接口名称**：删除电梯任务（软删除）

**请求 URL**：`DELETE /bimserver/map/v3/elevatorTasks/{id}`

**请求方法**：`DELETE`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| id | Path | Long | 是 | 电梯任务 ID | 正整数 |

**响应数据结构**：无响应体（HTTP 200 + 空 body）

> **说明**：任务处于 `APPLIED(3)` 时禁止删除；软删除实现为 `active = false`。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 电梯任务不存在 | 校验 `id` 是否正确 |
| 400 | 任务已申请，不可删除 | 任务处于使用中，待完成后才能删除 |

**示例请求**：

```http
DELETE /bimserver/map/v3/elevatorTasks/2001 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200，无响应体）

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "任务已申请，不可删除"
}
```

---

### 3.7 批量删除电梯任务

**接口名称**：批量删除电梯任务（软删除）

**请求 URL**：`DELETE /bimserver/map/v3/elevatorTasks/batch`

**请求方法**：`DELETE`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| ids | Body | List\<Long\> | 是 | 电梯任务 ID 列表 | 正整数列表 |

**响应数据结构**：无响应体（HTTP 200 + 空 body）

> **重要语义**：逐个调用 `deleteElevatorTask(id)`，任一 ID 不满足删除条件会立即抛出异常并终止整个批量操作（非原子事务，已删除的记录不会回滚）。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 400 | 电梯任务不存在 | 检查列表中是否存在无效 ID |
| 400 | 任务已申请，不可删除 | 移除使用中的任务 ID 后重试 |

**示例请求**：

```http
DELETE /bimserver/map/v3/elevatorTasks/batch HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

[2001, 2002, 2003]
```

**示例响应**：

成功（HTTP 200，无响应体）

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "任务已申请，不可删除"
}
```

---

### 3.8 电梯任务状态枚举说明与状态机图

#### ElevatorTaskStatusEnum

| 名称 | des | value |
|---|---|---|
| ERROR | 错误 | `1` |
| QUEUED | 排队中 | `2` |
| APPLIED | 使用中 | `3` |
| FINISHED | 已完成 | `4` |

#### 任务状态机

```mermaid
stateDiagram-v2
    [*] --> QUEUED: 创建任务
    QUEUED --> APPLIED: 调度器拾取\n(电梯空闲且为机器人模式)
    QUEUED --> ERROR: 排队超过 60 分钟\n/ 未指定电梯 / 电梯资源不存在
    APPLIED --> FINISHED: 调用 completeElevatorTask
    FINISHED --> [*]
    ERROR --> [*]
```

#### 调度器（ElevatorTaskScheduled）说明

- **调度周期**：`fixedRate = 1000ms`（每秒一次）
- **拾取规则**：取最早的 `QUEUED` 任务（按 `createAt` 升序）
- **进入 `APPLIED` 的条件**：
  1. 任务排队时长未超过 60 分钟
  2. `elevatorDeviceCode` 非空
  3. 对应 `CommonResource` 存在且状态为 `IDLE`
  4. 恒邦实时数据查询成功且 `successful=true`
  5. 电梯满足空闲判定：
     - `runMode=13`（机器人模式）
     - `moveStatus=0` 或 `00`（停止）
     - `byte4Bit2=1` 且 `byte4Bit6=1`（自动进料门关到位 + 自动出料门关到位）
     - `targetFloor` 为空或 `-`
- **进入 `APPLIED` 时的副作用**：
  - `CommonResource.status` 置为 `OCCUPIED("1")`
  - `CommonResource.currentUserDeviceCode` 置为任务的 `userDeviceCode`
  - `CommonResource.useStartAt` 置为当前时间
  - `ElevatorTask.startAt` 置为当前时间

---

## 4. 升降机实时状态接口

> **Controller**：`CommonResourceController`（同公共资源接口共用）
> **路径前缀**：`/bimserver/map/v3/common/resource/elevator`
> **Service**：`ElevatorServiceImpl`（通过 Feign 调用恒邦上游）

### 4.1 升降机在线数据帧

**接口名称**：升降机在线数据帧

**请求 URL**：`GET /bimserver/map/v3/common/resource/elevator/online`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| deviceNumberArray | Query | String | 是 | 变频器编号，多个参数逗号分隔 | 已部署的恒邦变频器编号 |

**响应数据结构**：`HengbangResult<Map<String, String>>`

| 字段 | 类型 | 说明 | 取值范围 |
|---|---|---|---|
| code | String | 编码 | 如 `SUCCESS-0001` |
| message | String | 查询结果描述 | - |
| result | Map\<String, String\> | 业务数据 | key=设备编号，value=`online`/`offline` |
| successful | String | 查询结果英文描述 | `true` / `false` |

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查恒邦上游服务可用性、`zjsj.elevator.url` 配置 |

**示例请求**：

```http
GET /bimserver/map/v3/common/resource/elevator/online?deviceNumberArray=HB-LIFT-001,HB-LIFT-002 HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "查询成功",
  "result": {
    "HB-LIFT-001": "online",
    "HB-LIFT-002": "offline"
  },
  "successful": "true"
}
```

失败（HTTP 500，恒邦上游不可达）：

```json
{
  "code": "INTERNAL_ERROR",
  "message": "internal error"
}
```

---

### 4.2 升降机实时数据帧

**接口名称**：升降机实时数据帧

**请求 URL**：`GET /bimserver/map/v3/common/resource/elevator/runtimeData`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| deviceNumberArray | Query | String | 是 | 变频器编号，多个参数逗号分隔 | 已部署的恒邦变频器编号 |
| dataType | Query | String | 是 | 数据类型 | 固定值 `SjjRuntimeData` |

**响应数据结构**：`HengbangResult<List<ElevatorRuntimeDataModel>>`

外层 `HengbangResult` 同 [4.1](#41-升降机在线数据帧)；`result` 为 `List<ElevatorRuntimeDataModel>`，字段详见 [4.4 实时数据帧字段字典](#44-实时数据帧字段字典elevatorruntimedatamodel-关键字段分组)。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | INTERNAL_ERROR | 检查 `dataType` 是否为 `SjjRuntimeData`、恒邦上游可用性 |

**示例请求**：

```http
GET /bimserver/map/v3/common/resource/elevator/runtimeData?deviceNumberArray=HB-LIFT-001&dataType=SjjRuntimeData HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应（节选，完整字段见 4.4）**：

```json
{
  "code": "SUCCESS-0001",
  "message": "查询成功",
  "result": [
    {
      "deviceId": "10001",
      "devicenumber": "HB-LIFT-001",
      "posType": "1",
      "runMode": "13",
      "moveStatus": "0",
      "cageCurrentFloor": "5",
      "maxFloor": "10",
      "minFloor": "1",
      "targetFloor": "-",
      "weight": "0.500",
      "cageHeight": "15.00",
      "speed": "0",
      "cagePersonNum": "0",
      "byte4Bit2": "1",
      "byte4Bit6": "1"
    }
  ],
  "successful": "true"
}
```

---

### 4.3 升降机实时状态聚合

**接口名称**：升降机实时状态聚合

**请求 URL**：`GET /bimserver/map/v3/common/resource/elevator/realtimeStatus`

**请求方法**：`GET`

**请求参数**：

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| deviceNumberArray | Query | String | 是 | 变频器编号，多个参数逗号分隔 | 已部署的恒邦变频器编号 |
| dataType | Query | String | 是 | 数据类型 | 固定值 `SjjRuntimeData` |

**响应数据结构**：`List<ElevatorRealtimeStatusModel>`（**直接返回 List，未包装 HengbangResult**）

`ElevatorRealtimeStatusModel` 字段：

| 字段 | 类型 | 说明 | 取值范围 |
|---|---|---|---|
| deviceNumber | String | 设备编号 | - |
| doorStatus | String | 门状态 | `0`-未知, `1`-已关闭, `2`-开启中, `3`-已打开, `4`-关闭中, `5`-受阻, `6`-故障 |
| moveStatus | String | 运动状态 | `0`-未知, `1`-静止, `2`-上行, `3`-下行, `4`-平层中, `5`-已到站 |
| serviceStatus | String | 服务状态 | `0`-未知, `1`-在线, `2`-离线, `3`-故障 |
| resourceStatus | String | 资源状态 | `0`-空闲, `1`-占用, `2`-故障维护 |
| currentFloor | String | 当前楼层 | `0xff`-无效 |
| targetFloor | String | 目标楼层 | `0xff`-无效 |
| occupyDeviceCode | String | 占用机器人 Code | - |
| reserveId | String | 预约 ID | 当前版本恒为 null |
| occupyTimeout | String | 占用超时时间 | 当前版本恒为 null |
| faultCode | String | 故障码（多个故障以分号 `;` 分隔） | 无故障时为 null |
| heartbeatTime | String | 心跳更新时间 | - |
| resourceLock | ResourceLock | 资源锁信息 | 当前版本恒为 null |

`ResourceLock` 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| holder | String | 当前持有者（机器人ID 或 预约ID） |
| reserveTaskNo | String | 预约/任务编号 |
| occupyTimeout | String | 占用超时时间 |
| waitingRobotQueue | List\<String\> | 等待机器人队列 |

> **聚合逻辑**：
> 1. 调用 `queryDeviceData` 获取实时数据帧。若为空，对每个设备构造 `serviceStatus=OFFLINE` 的默认模型。
> 2. 调用 `queryDeviceOnline` 获取在线状态 Map（失败时降级使用 `idevice.deviceOnline`，不阻断主流程）。
> 3. 通过 `commonResourceRepository.findByDeviceCodeIn(deviceCodes)` 查询 `CommonResource`，构造 `deviceCode → CommonResource` 映射。
> 4. 聚合四类状态及附加字段。
>
> **已知约束**：`convertToStatus` 中 `deviceCodeToCommonResourceMap.get(data.getDevicenumber())` 未做 null 判断，调用前**必须保证 DB 中已存在对应 `deviceCode` 的 `CommonResource` 记录**，否则会 NPE。

**错误码说明**：

| 错误码 | 错误信息 | 解决建议 |
|---|---|---|
| 500 | 查询升降机实时状态失败: ... | 检查 `dataType`、恒邦上游可用性 |
| 500 | INTERNAL_ERROR | 调用前确保 DB 中已存在对应 `deviceCode` 的公共资源记录 |

**示例请求**：

```http
GET /bimserver/map/v3/common/resource/elevator/realtimeStatus?deviceNumberArray=HB-LIFT-001&dataType=SjjRuntimeData HTTP/1.1
Host: 127.0.0.1:18021
```

**示例响应**：

成功（HTTP 200）：

```json
[
  {
    "deviceNumber": "HB-LIFT-001",
    "doorStatus": "1",
    "moveStatus": "1",
    "serviceStatus": "1",
    "resourceStatus": "1",
    "currentFloor": "5",
    "targetFloor": "-",
    "occupyDeviceCode": "ROBOT-001",
    "reserveId": null,
    "occupyTimeout": null,
    "faultCode": null,
    "heartbeatTime": null,
    "resourceLock": null
  }
]
```

失败（HTTP 500，反序列化失败）：

```json
{
  "code": "INTERNAL_ERROR",
  "message": "查询升降机实时状态失败: ..."
}
```

---

### 4.4 实时数据帧字段字典（ElevatorRuntimeDataModel 关键字段分组）

> **说明**：`ElevatorRuntimeDataModel` 共有近百个字段，此处按业务分组列出关键字段。所有字段类型均为 `String`（恒邦远程 JSON 中数值/布尔均以字符串形式返回）。完整字段定义参见源码：`map-common/.../dto/commonResource/elevator/ElevatorRuntimeDataModel.java`。

#### 4.4.1 设备基础

| 字段 | 说明 | 取值范围 |
|---|---|---|
| deviceId | 设备 ID | - |
| devicenumber | 设备编号（即 deviceCode） | - |
| posType | 左右笼 | - |
| neighbourhoodDeviceNumber | 隔壁笼编号 | - |
| x / y | 经度 / 纬度 | - |
| ratedLoad | 额定载重 | 单位 kg |

#### 4.4.2 运行信息（业务关键字段）

| 字段 | 说明 | 取值范围 |
|---|---|---|
| runMode | 运行模式 | `1`-手柄, `2`-笼顶, `3`-防坠, `4`-货运, `5`-载人, `6`-遥控, `7`-自动测试, `8`-刹车检测, `9`-电机自学习, `10`-平层自学习, `11`-楼层标定, `12`-停电, `13`-机器人模式 |
| moveStatus | 运行方向 | `0`-停止, `0x0f`-上升, `0xf0`-下降 |
| cageCurrentFloor | 当前楼层 | `0xff`-无效 |
| maxFloor | 最高楼层 | `0xff`-无效 |
| minFloor | 最低楼层 | `0xff`-无效 |
| targetFloor | 目标楼层 | `0xff`-无效，`-` 表示无目标 |
| weight | 载重 | 单位 0.001T |
| cageHeight | 高度 | 单位 0.01m |
| speed | 速度 | 单位 0.1m/min |
| cagePersonNum | 笼内人数 | - |
| openDoorFloor | 打开层门的楼层 | `0xff`-无效 |
| pressStopBtnFloor | 按下急停的楼层 | `0xff`-无效 |
| emergencyStop | 急停状态 | `0`-无效, `1`-有效 |

#### 4.4.3 关键状态位（用于门状态/故障判定，均为 `0`-无效 / `1`-有效）

| 字段 | 说明 |
|---|---|
| byte0Bit3 | 半空断电 |
| byte0Bit4 | 平层异常 |
| byte0Bit5 | 急停状态 |
| byte0Bit6 | 自动门通讯异常 |
| byte0Bit7 | 底层分机通讯异常 |
| byte1Bit0 | 键盘通讯异常 |
| byte1Bit1 | 进料门光幕 |
| byte1Bit2 | 进料门防夹 |
| byte1Bit4 | 出料门光幕 |
| byte1Bit5 | 出料门防夹 |
| byte1Bit7 | 笼位重复 |
| byte2Bit0 | 超载预警 |
| byte2Bit1 | 平层未到位 |
| byte2Bit2 | 软上限动作 |
| byte2Bit4 | 软下限动作 |
| byte2Bit6 | 防坠动作 |
| byte2Bit7 | 电流检测板通讯异常 |
| byte3Bit0 | 溜笼动作 |
| byte3Bit1 | 鉴权无效 |
| byte3Bit2 | 编码器反向 |
| byte3Bit3 | 操作台通讯异常 |
| byte3Bit4 | SD 卡异常 |
| byte4Bit1 | 自动进料门开到位 |
| byte4Bit2 | 自动进料门关到位 |
| byte4Bit3 | 自动进料门开门中 |
| byte4Bit4 | 自动进料门关门中 |
| byte4Bit5 | 自动出料门开到位 |
| byte4Bit6 | 自动出料门关到位 |
| byte4Bit7 | 自动出料门开门中 |
| byte5Bit0 | 自动出料门关门中 |
| byte5Bit1 | 自动进料门异常 |
| byte5Bit2 | 自动出料门异常 |

#### 4.4.4 电气参数

| 字段 | 说明 | 单位 |
|---|---|---|
| presetFrequency | 给定频率 | 0.1Hz |
| outputFrequency | 输出频率 | 0.1Hz |
| feedbackSpeed | 反馈速度 | 0.1m/s |
| outputCurrent | 输出电流 | 0.1A |
| outputVoltage | 输出电压 | 1V |
| outputPower | 输出功率 | 0.1kW |
| outputTorque | 输出转矩 | 1% |
| busVoltage | 母线电压 | 1V |
| temperature | 模块温度 | 1℃ |
| powerGridFrequency | 电网频率 | 0.1Hz |
| powerConsumption | 用电量 | 0.1kWh |
| onGridFrequency | 并网功率 | 0.1kW |
| contravariantTemperature | 逆变温度 | 1℃ |
| brakeCurrent | 刹车电流 | 0.1A |
| emCurrent1/2/3 | 电机电流 1/2/3 | 0.1A |
| brakeCurrent1/2 | 刹车电流 1/2 | 0.1A |

#### 4.4.5 自动门参数

| 字段 | 说明 | 单位 |
|---|---|---|
| autoDoorPresetFrequency | 自动门给定频率 | 0.1Hz |
| autoDoorOutputFrequency | 自动门输出频率 | 0.1Hz |
| autoDoorOutputCurrent | 自动门输出电流 | 0.1A |
| autoDoorOutputVoltage | 自动门输出电压 | 1V |
| autoDoorOutputPower | 自动门输出功率 | 1kW |
| autoDoorOutputTorque | 自动门输出转矩 | 1% |
| autoDoorBusVoltage | 自动门母线电压 | 1V |
| autoDoorTemperature | 自动门模块温度 | 1℃ |

#### 4.4.6 统计与元数据

| 字段 | 说明 |
|---|---|
| maxHeight | 最大高度（单位 1 米） |
| runningTimes | 总上电时长（单位 1 分钟） |
| cycleCount | 循环次数（单位 1 次） |
| openTime | 单次上电时长（单位 1 分钟） |
| totalRuntime | 总运行时长（单位 1 分钟） |
| singleRuntime | 单次运行时长（单位 1 分钟） |
| signalStrength | 4G 信号 |
| seq / createTime / msgDate / lastModifiedDate / tenantId / rowVersion / currentCode / windSpeed / syn2bak | 元数据 |

#### 4.4.7 嵌套对象 idevice（IDeviceModel）

设备元数据，含 `id`、`tenantId`、`tenantName`、`deviceName`、`deviceNumber`、`deviceVender`、`deviceVersion`、`deviceStatus`、`deviceOnline`（Boolean）、`posType`、`x`、`y`、`ip`、`port`、`simCardNumber`、`lastConnDate` 等字段。

---

### 4.5 状态枚举说明

#### ElevatorDoorStatusEnum

| 名称 | des | value |
|---|---|---|
| UNKNOWN | 未知 | `0` |
| CLOSED | 已关闭 | `1` |
| OPENING | 开启中 | `2` |
| OPENED | 已打开 | `3` |
| CLOSING | 关闭中 | `4` |
| BLOCKED | 受阻 | `5` |
| FAULT | 故障 | `6` |

#### ElevatorMoveStatusEnum

| 名称 | des | value |
|---|---|---|
| UNKNOWN | 未知 | `0` |
| STATIC | 静止 | `1` |
| UP | 上行 | `2` |
| DOWN | 下行 | `3` |
| LEVELING | 平层中 | `4` |
| ARRIVED | 已到站 | `5` |

#### ElevatorServiceStatusEnum

| 名称 | des | value |
|---|---|---|
| UNKNOWN | 未知 | `0` |
| ONLINE | 在线 | `1` |
| OFFLINE | 离线 | `2` |
| FAULT | 故障 | `3` |

---

## 5. 机器人联动控制接口

> **Controller**：`CommonResourceController.devControl`
> **Service**：`ElevatorServiceImpl.devControl`
> **Feign 上游**：`POST ${zjsj.deviceControl.url}/SjjPublic4Control/devControl.pub`

### 5.1 接口总览

机器人联动控制为**统一入口**接口，5 个功能号共用同一 URL，通过请求体 `method` 字段区分：

| 功能 | method 值 | params 特有字段 |
|---|---|---|
| 梯笼模式切换 | `thing.service.modSwitch` | `switch` |
| 楼层呼叫 | `thing.service.floorCall` | `floor` |
| 上报频率修改 | `thing.service.intervalMod` | `interval` |
| 远程控制 | `thing.service.remoteControl` | `command` |
| 梯笼状态切换 | `thing.service.stateSwitch` | `state` |

**请求 URL**：`POST /bimserver/map/v3/common/resource/elevator/devControl`

**请求方法**：`POST`

### 5.2 通用请求/响应结构

#### 请求参数

| 参数名 | 位置 | 数据类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|---|
| userDeviceCode | Query | String | 是 | 使用者设备编号 | 须等于 `CommonResource.currentUserDeviceCode` |
| request | Body | RobotControlRequest | 是 | 请求体 | 见下表 |

`RobotControlRequest` 字段：

| 字段 | 类型 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|---|
| id | String | 否 | 流水号 | - |
| version | String | 否 | 版本号 | 默认 `1.0` |
| method | String | 是 | 操作方法 | 5 个功能号之一 |
| params | Map\<String, String\> | 是 | 参数 | 见下表 |

`params` 公共字段：

| 字段 | 是否必填 | 说明 | 取值范围 |
|---|---|---|---|
| deviceName | 是 | 设备名/设备编号，对应 `CommonResource.deviceCode` | 已创建公共资源的 `deviceCode` |
| transtime | 否 | 事务时间 | ISO-8601 时间字符串 |

`params` 各功能号特有字段：

| 功能号 | 字段 | 是否必填 | 说明 |
|---|---|---|---|
| modSwitch | switch | 是 | 切换梯笼运行模式（如切换到机器人模式） |
| floorCall | floor | 是 | 呼叫指定楼层 |
| intervalMod | interval | 是 | 修改数据上报频率 |
| remoteControl | command | 是 | 远程控制指令（如开门/关门） |
| stateSwitch | state | 是 | 切换梯笼状态 |

#### 响应数据结构

`HengbangResult<Map<String, String>>`（同 [4.1 响应数据结构](#41-升降机在线数据帧)）

### 5.3 签名机制说明

`devControl` 调用恒邦上游时需携带签名，由 BIMserver 服务端自动完成，**调用方无需关心**。机制如下：

1. 将 `RobotControlRequest` 序列化为 JSON body
2. 计算 `hash = SHA256(body)`
3. 用 RSA 私钥对 `hash` 签名，得到 `rsaSign = RSA.signToBase64(hash.getBytes(), privateKey)`（私钥来自配置 `zjsj.elevator.privateKey`）
4. 调用 Feign 时携带 HTTP Header：
   - `remoteSysCode`：外部系统代码（来自配置 `zjsj.elevator.remoteSysCode`）
   - `RSASIGN`：上述 `rsaSign`
   - `ptype`：固定 `json`
   - `Content-Type`：`application/json`

### 5.4 权限校验说明

调用 `devControl` 时，Service 会执行权限校验：

1. 从 `request.params.deviceName` 取 `deviceCode`
2. 查询 `CommonResource`（按 `deviceCode`）
3. 校验 `CommonResource` 存在且 `currentUserDeviceCode == userDeviceCode`
4. 校验失败抛 `BadRequestException("仅当排到首位时，才允许调用电梯")`

> **含义**：机器人必须先通过电梯任务排队，由调度器将自己设为 `currentUserDeviceCode`（排到首位）后，才能调用电梯控制接口。

### 5.5 梯笼模式切换

**method**：`thing.service.modSwitch`

**params 特有字段**：

| 字段 | 类型 | 是否必填 | 说明 |
|---|---|---|---|
| switch | String | 是 | 切换的目标模式（如机器人模式） |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource/elevator/devControl?userDeviceCode=ROBOT-001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "id": "REQ-20260721-001",
  "version": "1.0",
  "method": "thing.service.modSwitch",
  "params": {
    "deviceName": "HB-LIFT-001",
    "transtime": "2026-07-21T10:05:00.000+08:00",
    "switch": "13"
  }
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "HB-LIFT-001": "success"
  },
  "successful": "true"
}
```

失败（HTTP 400，权限校验失败）：

```json
{
  "code": "BAD_REQUEST",
  "message": "仅当排到首位时，才允许调用电梯"
}
```

### 5.6 楼层呼叫

**method**：`thing.service.floorCall`

**params 特有字段**：

| 字段 | 类型 | 是否必填 | 说明 |
|---|---|---|---|
| floor | String | 是 | 目标楼层 |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource/elevator/devControl?userDeviceCode=ROBOT-001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "id": "REQ-20260721-002",
  "version": "1.0",
  "method": "thing.service.floorCall",
  "params": {
    "deviceName": "HB-LIFT-001",
    "transtime": "2026-07-21T10:06:00.000+08:00",
    "floor": "5"
  }
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "HB-LIFT-001": "success"
  },
  "successful": "true"
}
```

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "仅当排到首位时，才允许调用电梯"
}
```

### 5.7 上报频率修改

**method**：`thing.service.intervalMod`

**params 特有字段**：

| 字段 | 类型 | 是否必填 | 说明 |
|---|---|---|---|
| interval | String | 是 | 数据上报频率 |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource/elevator/devControl?userDeviceCode=ROBOT-001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "id": "REQ-20260721-003",
  "version": "1.0",
  "method": "thing.service.intervalMod",
  "params": {
    "deviceName": "HB-LIFT-001",
    "transtime": "2026-07-21T10:07:00.000+08:00",
    "interval": "1000"
  }
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "HB-LIFT-001": "success"
  },
  "successful": "true"
}
```

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "仅当排到首位时，才允许调用电梯"
}
```

### 5.8 远程控制

**method**：`thing.service.remoteControl`

**params 特有字段**：

| 字段 | 类型 | 是否必填 | 说明 |
|---|---|---|---|
| command | String | 是 | 远程控制指令（如开门/关门） |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource/elevator/devControl?userDeviceCode=ROBOT-001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "id": "REQ-20260721-004",
  "version": "1.0",
  "method": "thing.service.remoteControl",
  "params": {
    "deviceName": "HB-LIFT-001",
    "transtime": "2026-07-21T10:08:00.000+08:00",
    "command": "openDoor"
  }
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "HB-LIFT-001": "success"
  },
  "successful": "true"
}
```

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "仅当排到首位时，才允许调用电梯"
}
```

### 5.9 梯笼状态切换

**method**：`thing.service.stateSwitch`

**params 特有字段**：

| 字段 | 类型 | 是否必填 | 说明 |
|---|---|---|---|
| state | String | 是 | 切换的梯笼状态 |

**示例请求**：

```http
POST /bimserver/map/v3/common/resource/elevator/devControl?userDeviceCode=ROBOT-001 HTTP/1.1
Host: 127.0.0.1:18021
Content-Type: application/json

{
  "id": "REQ-20260721-005",
  "version": "1.0",
  "method": "thing.service.stateSwitch",
  "params": {
    "deviceName": "HB-LIFT-001",
    "transtime": "2026-07-21T10:09:00.000+08:00",
    "state": "running"
  }
}
```

**示例响应**：

成功（HTTP 200）：

```json
{
  "code": "SUCCESS-0001",
  "message": "操作成功",
  "result": {
    "HB-LIFT-001": "success"
  },
  "successful": "true"
}
```

失败（HTTP 400）：

```json
{
  "code": "BAD_REQUEST",
  "message": "仅当排到首位时，才允许调用电梯"
}
```

---

## 6. 附录

### 6.1 配置项说明

| 配置项 | 用途 | 示例 |
|---|---|---|
| `zjsj.elevator.url` | 恒邦升降机数据查询基础 URL（`ElevatorClient` 的 `@FeignClient url`） | `http://hengbang.example.com/` |
| `zjsj.deviceControl.url` | 恒邦设备控制基础 URL（`DeviceControlClient` 的 `@FeignClient url`） | `http://hengbang.example.com/` |
| `zjsj.elevator.remoteSysCode` | 外部系统代码（HTTP Header `remoteSysCode`） | `BIMSERVER` |
| `zjsj.elevator.privateKey` | RSA 私钥（用于 `devControl` 签名） | Base64 编码的 PKCS#8 私钥 |
| `server.servlet.context-path` | 服务上下文路径 | `/bimserver/map/v3` |
| `bimserverServicePrefix` | 服务前缀（用于组合上下文路径） | `/bimserver` |
| `bimserverVersion` | 版本号（用于组合上下文路径） | `/v3` |

### 6.2 已知约束与注意事项

1. **字段覆盖语义**：`updateCommonResource` 与 `updateElevatorTask` 均使用 `BeanUtils.copyProperties`，`metadata` 中传 `null` 的字段会覆盖原值。调用方必须传完整字段，不要局部更新。
2. **软删除约定**：`CommonResource` 与 `ElevatorTask` 均通过 `@Where(active = true)` + `active = false` 实现软删除，所有查询接口均不返回已删除记录。
3. **批量删除非原子**：`batchDeleteCommonResources` 与 `batchDeleteElevatorTasks` 逐个调用单删除方法，任一失败立即抛出，已删除记录不会回滚。
4. **实时状态接口 NPE 风险**：调用 `realtimeStatus` 接口前，必须保证 DB 中已存在对应 `deviceCode` 的 `CommonResource` 记录，否则 `convertToStatus` 会 NPE。
5. **任务调度超时**：`QUEUED` 状态任务排队超过 60 分钟会被调度器自动置为 `ERROR`，`statusDesc` 为"排队超过60分钟，默认已失败"。
6. **任务调度前置条件**：调度器要求电梯满足 `runMode=13`（机器人模式）、`moveStatus=0/00`（停止）、`byte4Bit2=1 && byte4Bit6=1`（关到位）、`targetFloor` 为空或 `-` 才会推进任务到 `APPLIED`。
7. **机器人控制权限**：仅当 `CommonResource.currentUserDeviceCode == userDeviceCode`（排到首位）时才允许调用 `devControl`，否则返回 `仅当排到首位时，才允许调用电梯`。
8. **设备编码一致性**：`CommonResource.deviceCode` = 恒邦 `deviceNumber` = `RobotControlRequest.params.deviceName`，三者指向同一台设备。

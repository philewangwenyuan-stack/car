#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
电梯交互协议 ROS 节点
对接 PKPM map 服务，实现文档三步流程闭环（全部接口统一走 map_base_url）

按接口文档 frontend-elevator-api-guide.md v1.0 修改：

流程闭环（deviceCode 三步同一值）：
  步骤1 查询电梯编号   POST /modelDevices/projects/{projectId}/page      Body: ["elevator"]
  步骤2 申请使用电梯   POST /elevatorTasks -> 轮询任务状态至 APPLIED(3)
  步骤3 控制电梯       POST /common/resource/elevator/devControl         params.deviceName + transtime + 功能号字段
  释放                 PUT /elevatorTasks/{id}/complete

功能号列表（method -> params 特有字段）：
  thing.service.modSwitch       梯笼模式切换   switch
  thing.service.floorCall       楼层呼叫       floor
  thing.service.intervalMod     上报频率修改   interval
  thing.service.remoteControl   远程控制       command（openDoor / closeDoor）
  thing.service.stateSwitch     梯笼状态切换   state

状态轮询：
  GET /common/resource/elevator/realtimeStatus?deviceNumber={code}&dataType=SjjRuntimeData
  moveStatus=5(已到站) / serviceStatus=3(故障) / doorStatus=5(受阻) 6(故障)

鉴权（实测 2026-08-27 服务端强制要求）：
  所有 map 接口（含查梯）不带 token 返回 401 {"code":"TokenInvalid","message":"Token无效或已过期"}。
  前端通过 OAuth2 client_credentials 换取 access token，请求头带 Authorization: Bearer <token>。
  本节点支持两种取 token 方式（任选其一）：
    1) 直接配置 ~request_token（浏览器 F12 复制 / 平台下发，默认 12h 有效）；
    2) 配置 ~oauth_client_id + ~oauth_client_secret，节点启动时自动调
       POST /bimserver/auth/oauth/token 换取，401 时自动刷新重试一次。

说明：原直连恒邦（sjj.ywhengbang.cn + RSA 签名）的逻辑已删除，
devControl 同样是 map 服务接口，与其它步骤共用同一 base 与鉴权。
"""

import rospy
import requests
import json
import os
import time
import threading
from datetime import datetime, timezone
from urllib.parse import urlencode

# ROS 消息类型（ElevatorStatus 为 msg，服务 ElevatorControl 为 srv）
from std_msgs.msg import String, Bool, Int32
from elevator_control.msg import ElevatorStatus
from elevator_control.srv import ElevatorControl, ElevatorControlResponse

# 状态枚举（接口文档第六章）
TASK_ERROR = '1'      # 任务错误
TASK_QUEUED = '2'     # 排队中
TASK_APPLIED = '3'    # 使用中（申请成功）
TASK_FINISHED = '4'   # 已完成

MOVE_ARRIVED = '5'    # 已到站
SERVICE_ONLINE = '1'  # 在线
SERVICE_FAULT = '3'   # 故障
DOOR_BLOCKED = '5'    # 受阻
DOOR_FAULT = '6'      # 故障


class ElevatorHTTPClient:
    """电梯 HTTP 通信客户端（统一走 map 服务，带 OAuth2 Bearer 鉴权）"""

    def __init__(self, map_base_url, request_token='', token_refresher=None):
        """
        Args:
            map_base_url: map 服务地址（步骤1/2/3、realtimeStatus、complete）
            request_token: OAuth2 access token（Bearer 鉴权；为空则不带头）
            token_refresher: 可调用对象，401 时调用以刷新 token，返回新 token 或 None
        """
        self.map_base_url = (map_base_url or '').rstrip('/')
        self.request_token = request_token or ''
        self.token_refresher = token_refresher
        self.session = requests.Session()

    # ---------- 步骤3 devControl（文档：POST /common/resource/elevator/devControl） ----------

    def send_request(self, method, device_name, params, user_device_code=None):
        """
        发送步骤3 控制请求（devControl 挂在 map 服务下，与其它接口同 base 同鉴权）

        Args:
            method: 接口方法名（功能号）
            device_name: 设备编号（步骤1 的 deviceCode）
            params: 功能号特有字段（switch/floor/interval/command/state）
            user_device_code: 机器人码（query 参数，用于占用者校验）

        Returns:
            (success, response_data) 元组
        """
        path = '/common/resource/elevator/devControl'
        if user_device_code:
            path = path + '?' + urlencode({'userDeviceCode': user_device_code})

        # 构建请求体（文档步骤3：id/version/method/params{deviceName,transtime,...}）
        control_params = {
            'deviceName': device_name,
            'transtime': datetime.now().strftime('%Y-%m-%d %H:%M:%S'),
        }
        control_params.update(params)
        request_body = {
            'id': str(int(time.time() * 1000)),  # 流水号
            'version': '1.0',
            'method': method,
            'params': control_params,
        }
        body_json = json.dumps(request_body, separators=(',', ':'))
        return self.send_map_request('POST', path, body=body_json)

    # ---------- map 服务通用请求 ----------

    def send_map_request(self, method, path, body=None, _retried=False):
        """
        发送 map 服务请求（步骤1/2、devControl、realtimeStatus、complete）

        Args:
            method: 'GET' / 'POST' / 'PUT' / 'DELETE'
            path: 接口路径，如 /modelDevices/projects/xxx/page
            body: 可选 JSON 字符串
            _retried: 内部重试标记（401 刷新 token 后重试一次）

        Returns:
            (success, response_data) 元组，失败时 response_data 为 {'error': ...}
        """
        if not self.map_base_url:
            return False, {'error': 'map 服务 base_url 未配置'}

        url = self.map_base_url + path
        headers = {
            'Accept': 'application/json',
            'Content-Type': 'application/json',
        }
        if self.request_token:
            headers['authorization'] = 'Bearer {}'.format(self.request_token)
        try:
            response = self.session.request(
                method, url, headers=headers,
                data=body if body is not None else None, timeout=10)
            # 401：token 无效或过期 -> 尝试刷新后重试一次
            if response.status_code == 401 and not _retried and self.token_refresher:
                new_token = self.token_refresher()
                if new_token:
                    self.request_token = new_token
                    return self.send_map_request(method, path, body=body, _retried=True)
            if response.status_code == 200:
                return True, response.json()
            rospy.logerr('map 请求失败：{} {} -> {} {}'.format(
                method, path, response.status_code, response.text[:200]))
            return False, {'error': 'HTTP {}'.format(response.status_code)}
        except requests.exceptions.RequestException as e:
            rospy.logerr('map 请求异常：{}'.format(str(e)))
            return False, {'error': str(e)}
        except (json.JSONDecodeError, ValueError) as e:
            rospy.logerr('map JSON 解析失败：{}'.format(str(e)))
            return False, {'error': 'JSON decode error: {}'.format(str(e))}


class ElevatorServerNode:
    """电梯服务 ROS 节点"""

    def __init__(self):
        """初始化节点"""
        # map 服务配置（全部接口：步骤1/2/3、realtimeStatus、complete 均走此地址）
        self.map_base_url = rospy.get_param(
            '~map_base_url', 'https://cloud.dev.pkpm.cn/bimserver/map/v3')

        # OAuth2 鉴权（实测服务端强制要求，不带 token 全部接口 401 TokenInvalid）
        # 方式一：直接配置 token（平台下发 / 浏览器 F12 复制，默认 12h 有效）
        self.request_token = rospy.get_param('~request_token', '')
        # 方式二：配置 client_id + client_secret，节点自动调 oauth/token 换取并自动刷新
        self.oauth_client_id = rospy.get_param('~oauth_client_id', '')
        self.oauth_client_secret = rospy.get_param('~oauth_client_secret', '')
        self.oauth_token_url = rospy.get_param(
            '~oauth_token_url',
            'https://cloud.dev.pkpm.cn/bimserver/auth/oauth/token')

        # 设备与身份配置（文档：deviceCode=电梯编码，userDeviceCode=机器人码）
        self.device_name = rospy.get_param('~device_name', '')          # 步骤1 得到的电梯编码
        # 步骤1 所需项目ID（实际环境：232d2644-928b-67b4-8252-3a1b8a819ba2）
        self.project_id = rospy.get_param(
            '~project_id', '232d2644-928b-67b4-8252-3a1b8a819ba2')
        self.user_device_code = rospy.get_param('~user_device_code', '')
        if not self.user_device_code:
            self.user_device_code = rospy.get_param('~device_code', '')
        if not self.user_device_code:
            self.user_device_code = 'XM00013326072415543179801'

        # 轮询/等待参数（文档建议轮询间隔 1~2s）
        self.poll_period_sec = max(0.2, rospy.get_param('~poll_period_sec', 1.5))
        self.apply_timeout_sec = max(self.poll_period_sec,
                                     rospy.get_param('~apply_timeout_sec', 300.0))
        self.travel_timeout_sec = max(self.poll_period_sec,
                                      rospy.get_param('~travel_timeout_sec', 300.0))

        # 未直接配置 token 时，尝试用 client_id/client_secret 自动换取
        if not self.request_token and self.oauth_client_id and self.oauth_client_secret:
            self.request_token = self._fetch_oauth_token() or ''

        self.http_client = ElevatorHTTPClient(
            self.map_base_url,
            request_token=self.request_token,
            token_refresher=self._fetch_oauth_token)

        # 当前运行状态（任务级）
        self.current_task_id = None      # 步骤2 创建的任务ID（APPLIED 后有效）
        self.current_elevator_code = self.device_name or ''  # 当前电梯编码
        self.task_lock = threading.Lock()
        self.current_mode = None         # 当前运行模式
        self.is_robot_mode = False       # 是否机器人模式

        # 创建发布者
        self.status_pub = rospy.Publisher('elevator/status', ElevatorStatus, queue_size=10)
        self.mode_pub = rospy.Publisher('elevator/mode_status', Int32, queue_size=10)
        self.rt_status_pub = rospy.Publisher('elevator/rt_status', String, queue_size=10)

        # 订阅设置电梯编号话题（运行时修改 device_name）
        rospy.Subscriber('elevator/set_device_name', String, self._set_device_name_callback)

        # 创建服务（原有 3 个 + 新增 remoteControl/stateSwitch/release）
        self.mode_switch_srv = rospy.Service(
            'elevator/mode_switch', ElevatorControl, self.mode_switch_callback)
        self.floor_call_srv = rospy.Service(
            'elevator/floor_call', ElevatorControl, self.floor_call_callback)
        self.interval_mod_srv = rospy.Service(
            'elevator/interval_mod', ElevatorControl, self.interval_mod_callback)
        self.remote_control_srv = rospy.Service(
            'elevator/remote_control', ElevatorControl, self.remote_control_callback)
        self.state_switch_srv = rospy.Service(
            'elevator/state_switch', ElevatorControl, self.state_switch_callback)
        self.release_srv = rospy.Service(
            'elevator/release', ElevatorControl, self.release_callback)
        self.acquire_srv = rospy.Service(
            'elevator/acquire', ElevatorControl, self.acquire_callback)

        rospy.loginfo(
            '电梯服务节点初始化完成：device_name=%s project_id=%s user_device_code=%s auth=%s',
            self.device_name or '<auto-query>', self.project_id or '<unset>',
            self.user_device_code,
            'request_token' if self.request_token
            else ('oauth client_credentials' if self.oauth_client_id else '无（服务端将返回 401）'))

        # 服务启动时创建一次任务（步骤1+2 闭环），后续控制请求直接复用此任务
        # ok, err = self._ensure_applied()
        # if not ok:
        #     rospy.logerr('启动时创建电梯任务失败：%s（控制请求将被拒绝，请检查配置后重启节点）', err)
        # else:
        #     rospy.loginfo('启动时已创建电梯任务：task_id=%s', self.current_task_id)

        # 注册关闭钩子：节点退出时自动释放任务，避免电梯被占用
        # rospy.on_shutdown(self._on_shutdown)

    # ================== 工具方法 ==================

    def _on_shutdown(self):
        """节点关闭钩子：自动释放当前持有的电梯任务"""
        if self.current_task_id is not None:
            rospy.loginfo('节点关闭，自动释放电梯任务：task_id=%s', self.current_task_id)
            try:
                self._release_task()
            except Exception as e:
                rospy.logerr('节点关闭时释放电梯任务异常：%s', str(e))

    def _set_device_name_callback(self, msg):
        """运行时修改电梯编号（device_name），同时清空当前任务以便重新申请"""
        new_name = msg.data.strip()
        if not new_name:
            rospy.logwarn('收到空的电梯编号，忽略')
            return
        old_name = self.device_name
        self.device_name = new_name
        self.current_elevator_code = new_name
        # 编号变更后，旧任务不再适用，清空以便重新申请
        self.current_task_id = None
        self.is_robot_mode = False
        self.current_mode = None
        rospy.loginfo('电梯编号已修改：%s -> %s', old_name or '<空>', new_name)
        self._publish_status()

    def _fetch_oauth_token(self):
        """
        OAuth2 client_credentials 换取 access token（与前端同机制，实测必要）

        POST {oauth_token_url}
        Body (form): grant_type=client_credentials&client_id=...&client_secret=...
        响应: {access_token, token_type, expires_in, ...}
        """
        if not (self.oauth_client_id and self.oauth_client_secret):
            return None
        try:
            resp = requests.post(self.oauth_token_url, data={
                'grant_type': 'client_credentials',
                'client_id': self.oauth_client_id,
                'client_secret': self.oauth_client_secret,
            }, timeout=10)
            data = resp.json() if resp.content else {}
            if isinstance(data, dict) and data.get('access_token'):
                rospy.loginfo('OAuth2 client_credentials 换取 token 成功（%ss 有效）',
                              data.get('expires_in', '?'))
                return data['access_token']
            rospy.logerr('OAuth2 换取 token 失败：HTTP %s %s',
                         resp.status_code,
                         data.get('error_description', data.get('error', data)))
        except requests.exceptions.RequestException as e:
            rospy.logerr('OAuth2 换取 token 异常：{}'.format(str(e)))
        except (json.JSONDecodeError, ValueError) as e:
            rospy.logerr('OAuth2 响应解析失败：{}'.format(str(e)))
        return None

    @staticmethod
    def _parse_hengbang(data):
        """
        解析恒邦 HengbangResult 包装（code/message/result/successful）
        Returns: (ok, result, message)
        """
        if not isinstance(data, dict):
            return False, {}, '响应格式异常'
        successful = str(data.get('successful', '')).lower()
        code = str(data.get('code', ''))
        result = data.get('result', {})
        if isinstance(result, list):
            result = result[0] if result else {}
        ok = successful == 'true' or code.startswith('SUCCESS')
        return ok, result, data.get('message', '')

    @staticmethod
    def _unwrap_result(data):
        """兼容 map 服务返回：可能直接是对象，也可能带 HengbangResult 包装"""
        if isinstance(data, dict) and 'result' in data and (
                'successful' in data or 'code' in data):
            data = data.get('result', {})
        if isinstance(data, list):
            data = data[0] if data else {}
        return data

    # ---------- 步骤1：查询电梯编号 ----------

    def _query_elevator_device_code(self):
        """
        POST /modelDevices/projects/{projectId}/page?pageNumber=0&pageSize=0
        Body: ["elevator"]
        pageNumber 从 0 开始，pageSize=0 表示不限制（返回全部）
        返回项目内第一个空闲(status=0)电梯的 deviceCode
        """
        if not self.project_id:
            return False, '', '未配置 project_id，无法自动查询电梯'
        path = '/modelDevices/projects/{}/page?pageNumber=0&pageSize=0'.format(self.project_id)
        # 步骤1 与其它接口同 base（map_base_url）；
        # 根路径 https://cloud.dev.pkpm.cn/modelDevices/... 是浏览器前端地址，非 API。
        ok, data = self.http_client.send_map_request('POST', path, body='["elevator"]')
        if not ok:
            return False, '', '查询电梯编号失败：{}'.format(data.get('error', 'unknown'))
        content = data.get('content', []) if isinstance(data, dict) else []
        if not isinstance(content, list) or not content:
            return False, '', '项目 {} 中未找到电梯设备'.format(self.project_id)
        first_code = ''
        for device in content:
            if not isinstance(device, dict):
                continue
            code = device.get('deviceCode', '')
            if not code:
                continue
            if not first_code:
                first_code = code
            if str(device.get('status', '0')) == '0':  # 0-空闲
                rospy.loginfo('步骤1查梯成功：deviceCode=%s', code)
                return True, code, ''
        return False, '', '项目 {} 内无空闲电梯（首个设备：{}）'.format(self.project_id, first_code)

    # ---------- 步骤2：申请使用电梯 ----------

    def _save_task_record(self, task_id):
        """
        创建任务成功后将当次任务记录到本地 json 文件，
        内容包含：task_id、世界时间(UTC)、设备id(user_device_code)、
        电梯编号(elevator_device_code)、项目编号(project_id)。
        文件路径：~/.elevator_task_record.json
        """
        record = {
            'task_id': task_id,
            'utc_time': datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'),
            'user_device_code': self.user_device_code,
            'elevator_device_code': self.current_elevator_code,
            'project_id': self.project_id,
        }
        try:
            save_path = os.path.expanduser('/home/linaro/transCar/src/elevator_control/data/elevator_task_record.json')
            with open(save_path, 'w') as f:
                json.dump(record, f, ensure_ascii=False, indent=2)
            rospy.loginfo('任务记录已保存：%s -> %s', task_id, save_path)
        except (IOError, OSError) as e:
            rospy.logwarn('保存任务记录失败：%s', str(e))

    def _load_task_record(self):
        """
        从本地 json 文件加载上次保存的任务记录，
        返回 task_id（int），文件不存在或解析失败返回 None。
        """
        try:
            load_path = os.path.expanduser('/home/linaro/transCar/src/elevator_control/data/elevator_task_record.json')
            with open(load_path, 'r') as f:
                record = json.load(f)
            task_id = int(record.get('task_id', 0))
            if task_id > 0:
                rospy.loginfo('从本地 JSON 加载任务记录：task_id=%s', task_id)
                return task_id
        except (IOError, OSError) as e:
            rospy.logwarn('读取任务记录文件失败：%s', str(e))
        except (json.JSONDecodeError, ValueError, TypeError) as e:
            rospy.logwarn('解析任务记录 JSON 失败：%s', str(e))
        return None

    def _create_task(self):
        """POST /elevatorTasks 创建新任务，Body: {userDeviceCode, elevatorDeviceCode}"""
        body = json.dumps({
            'userDeviceCode': self.user_device_code,
            'elevatorDeviceCode': self.current_elevator_code,
        }, separators=(',', ':'))
        ok, data = self.http_client.send_map_request('POST', '/elevatorTasks', body=body)
        if not ok:
            return False, 0, '创建电梯任务失败：{}'.format(data.get('error', 'unknown'))
        try:
            task_id = int(data.get('id', 0))
        except (TypeError, ValueError):
            task_id = 0
        if task_id <= 0:
            return False, 0, '电梯任务响应无有效 id'
        # 创建成功后记录任务到本地 json
        self._save_task_record(task_id)
        return True, task_id, ''

    def _get_task_status(self, task_id):
        """GET /elevatorTasks/{id}，返回 (ok, status, statusDesc, error)"""
        ok, data = self.http_client.send_map_request('GET', '/elevatorTasks/{}'.format(task_id))
        if not ok:
            return False, '', '', data.get('error', 'unknown')
        return True, str(data.get('status', '')), str(data.get('statusDesc', '')), ''

    def _wait_applied(self, task_id):
        """
        轮询任务状态直至 APPLIED(3)（服务端 1s 调度器自动占用，前端无需主动占用）
        QUEUED 超时（默认 300s）或 ERROR(1)/FINISHED(4) 均视为失败
        """
        deadline = time.monotonic() + self.apply_timeout_sec
        while time.monotonic() < deadline:
            ok, status, desc, err = self._get_task_status(task_id)
            if not ok:
                return False, '查询任务状态失败：{}'.format(err)
            if status == TASK_APPLIED:
                return True, ''
            if status == TASK_ERROR:
                return False, '电梯任务错误（排队超时或被取消）：status={} {}'.format(status, desc)
            if status == TASK_FINISHED:
                return False, '电梯任务已结束，需重新申请：status={} {}'.format(status, desc)
            rospy.sleep(self.poll_period_sec)
        return False, '等待电梯任务 APPLIED 超时（{:.0f}s）'.format(self.apply_timeout_sec)

    def _ensure_applied(self):
        """
        确保当前持有电梯使用权（步骤1+步骤2 闭环）：
        - 已有 APPLIED 任务 -> 直接复用
        - 未配置 device_name 且配置了 project_id -> 自动查梯（步骤1）
        - 创建新任务并轮询至 APPLIED（步骤2），创建成功后记录到本地 json
        """
        with self.task_lock:
            if self.current_task_id is not None:
                return True, ''
            if not self.current_elevator_code:
                if not self.project_id:
                    return False, '未配置 device_name 且未配置 project_id，无法定位电梯'
                ok, code, err = self._query_elevator_device_code()
                if not ok:
                    return False, err
                self.current_elevator_code = code
            ok, task_id, err = self._create_task()
            if not ok:
                return False, err
            ok, err = self._wait_applied(task_id)
            if not ok:
                return False, err
            self.current_task_id = task_id
            rospy.loginfo('电梯申请成功：task_id=%s elevator=%s', task_id, self.current_elevator_code)
            return True, ''

    def _release_task(self):
        """PUT /elevatorTasks/{id}/complete 释放电梯，任务 APPLIED->FINISHED，电梯复位 IDLE"""
        with self.task_lock:
            task_id = self.current_task_id
            self.current_task_id = None
        if task_id is None:
            return True, ''
        ok, data = self.http_client.send_map_request(
            'PUT', '/elevatorTasks/{}/complete'.format(task_id))
        if not ok:
            return False, '释放电梯失败：{}'.format(data.get('error', 'unknown'))
        rospy.loginfo('电梯任务完成释放：task_id=%s', task_id)
        return True, ''

    # ---------- 步骤3：控制电梯 ----------

    def _dev_control(self, method, field, value):
        """
        POST /common/resource/elevator/devControl?userDeviceCode={机器人码}
        Body: {id, version, method, params:{deviceName, transtime, field:value}}
        """
        ok, resp = self.http_client.send_request(
            method, self.current_elevator_code, {field: value},
            user_device_code=self.user_device_code)
        if not ok:
            return False, {}, '请求失败：{}'.format(resp.get('error', '未知错误'))
        ctrl_ok, result, message = self._parse_hengbang(resp)
        if not ctrl_ok:
            rospy.logwarn('电梯控制被拒：%s %s -> %s', method, field, message)
            return False, result, message or '电梯控制被拒绝'
        return True, result, message

    # ---------- 实时状态查询与发布 ----------

    def _query_realtime(self):
        """
        GET /common/resource/elevator/realtimeStatus?deviceNumber={code}&dataType=SjjRuntimeData
        响应为单对象（兼容 HengbangResult 包装 / 列表），字段见文档 5.3
        """
        if not self.current_elevator_code:
            return False, {}, '未指定电梯编码'
        path = '/common/resource/elevator/realtimeStatus?deviceNumber={}&dataType=SjjRuntimeData'.format(
            self.current_elevator_code)
        ok, data = self.http_client.send_map_request('GET', path)
        if not ok:
            return False, {}, data.get('error', 'unknown')
        status = self._unwrap_result(data)
        if not isinstance(status, dict):
            return False, {}, 'realtimeStatus 响应格式异常'
        return True, status, ''

    def _publish_status(self):
        """查询并发布实时状态（elevator/status、elevator/mode_status、elevator/rt_status）"""
        ok, status, err = self._query_realtime()
        if not ok:
            rospy.logwarn('实时状态查询失败：%s', err)
            return

        status_msg = ElevatorStatus()
        status_msg.header.stamp = rospy.Time.now()
        status_msg.device_name = str(status.get('deviceNumber', self.current_elevator_code))
        try:
            status_msg.run_mode = int(status.get('runMode', 0))
        except (TypeError, ValueError):
            status_msg.run_mode = 0
        # 结构化实时字段（对应扩展后的 ElevatorStatus.msg，GUI 直接读取无需 JSON 解析）
        status_msg.door_status = str(status.get('doorStatus', ''))
        status_msg.move_status = str(status.get('moveStatus', ''))
        status_msg.service_status = str(status.get('serviceStatus', ''))
        status_msg.resource_status = str(status.get('resourceStatus', ''))
        status_msg.current_holder = str(status.get('currentHolder') or '')
        status_msg.use_start_at = str(status.get('useStartAt', ''))
        queue = status.get('waitingRobotQueue') or []
        status_msg.waiting_robot_queue = [
            str(item.get('deviceCode', '')) if isinstance(item, dict) else str(item)
            for item in queue if item is not None
        ]
        status_msg.message = (
            'door={} move={} service={} resource={} holder={} queue={}'.format(
                status_msg.door_status, status_msg.move_status,
                status_msg.service_status, status_msg.resource_status,
                status_msg.current_holder or 'null', len(status_msg.waiting_robot_queue)))
        self.status_pub.publish(status_msg)

        mode_msg = Int32()
        mode_msg.data = status_msg.run_mode
        self.mode_pub.publish(mode_msg)

        detail = {k: status.get(k) for k in (
            'deviceNumber', 'doorStatus', 'moveStatus', 'serviceStatus',
            'resourceStatus', 'currentHolder', 'useStartAt', 'waitingRobotQueue')}
        self.rt_status_pub.publish(String(data=json.dumps(detail, ensure_ascii=False)))

    # ---------- 等待辅助（文档 5.3/7：moveStatus=5 到站，doorStatus 判门） ----------

    def _wait_for_floor(self, floor):
        """轮询 realtimeStatus 直至 moveStatus=5(ARRIVED)；故障立即返回失败"""
        deadline = time.monotonic() + self.travel_timeout_sec
        while time.monotonic() < deadline:
            ok, status, err = self._query_realtime()
            if not ok:
                rospy.sleep(self.poll_period_sec)
                continue
            if str(status.get('serviceStatus', '')) == SERVICE_FAULT or \
                    str(status.get('doorStatus', '')) == DOOR_FAULT:
                return False, '电梯故障：service={} door={}'.format(
                    status.get('serviceStatus'), status.get('doorStatus'))
            if str(status.get('serviceStatus', '')) == SERVICE_ONLINE and \
                    str(status.get('moveStatus', '')) == MOVE_ARRIVED:
                return True, ''
            rospy.sleep(self.poll_period_sec)
        return False, '等待电梯到达楼层 {} 超时（{:.0f}s）'.format(floor, self.travel_timeout_sec)

    def _wait_for_door(self, expected_status):
        """轮询 realtimeStatus 直至 doorStatus=期望值；受阻(5)/故障(6)立即失败"""
        deadline = time.monotonic() + self.travel_timeout_sec
        while time.monotonic() < deadline:
            ok, status, err = self._query_realtime()
            if not ok:
                rospy.sleep(self.poll_period_sec)
                continue
            if str(status.get('serviceStatus', '')) == SERVICE_FAULT or \
                    str(status.get('doorStatus', '')) in (DOOR_BLOCKED, DOOR_FAULT):
                return False, '电梯门受阻或故障：service={} door={}'.format(
                    status.get('serviceStatus'), status.get('doorStatus'))
            if str(status.get('serviceStatus', '')) == SERVICE_ONLINE and \
                    str(status.get('doorStatus', '')) == expected_status:
                return True, ''
            rospy.sleep(self.poll_period_sec)
        return False, '等待电梯门状态 {} 超时（{:.0f}s）'.format(expected_status, self.travel_timeout_sec)

    # ================== 服务回调 ==================

    def _control_wrapper(self, req, method, field, success_hint):
        """通用控制回调：复用启动时创建的任务，执行 devControl（步骤3）"""
        if self.current_task_id is None:
            rospy.logerr('%s 失败：电梯任务未申请（启动失败或已释放）', success_hint)
            return ElevatorControlResponse(
                success=False, message='电梯任务未申请（启动失败或已释放），请重启节点',
                command=req.command)
        ok, result, message = self._dev_control(method, field, str(req.command))
        if not ok:
            return ElevatorControlResponse(success=False, message=message, command=req.command)
        self._publish_status()
        return ElevatorControlResponse(success=True, message=message or '操作成功', command=req.command)

    def mode_switch_callback(self, req):
        """
        模式切换服务回调（thing.service.modSwitch，params.switch）
        command=1: 切换机器人模式；command=2: 退出机器人模式
        """
        rospy.loginfo('收到模式切换请求：%s', req.command)
        resp = self._control_wrapper(req, 'thing.service.modSwitch', 'switch', '模式切换')
        if resp.success:
            self.current_mode = '13' if str(req.command) == '13' else str(req.command)
            self.is_robot_mode = (self.current_mode == '13')
        return resp

    def floor_call_callback(self, req):
        """楼层呼叫服务回调（thing.service.floorCall，params.floor = 目标楼层）"""
        rospy.loginfo('收到楼层呼叫请求：楼层 %s', req.command)
        return self._control_wrapper(req, 'thing.service.floorCall', 'floor', '楼层呼叫')

    def interval_mod_callback(self, req):
        """上报频率修改服务回调（thing.service.intervalMod，params.interval = 秒）"""
        rospy.loginfo('收到上报频率修改请求：%s秒', req.command)
        return self._control_wrapper(req, 'thing.service.intervalMod', 'interval', '上报频率修改')

    def remote_control_callback(self, req):
        """
        远程控制服务回调（thing.service.remoteControl，params.command）
        command 如 openDoor / closeDoor（文档步骤3 功能号列表）
        """
        rospy.loginfo('收到远程控制请求：%s', req.command)
        return self._control_wrapper(req, 'thing.service.remoteControl', 'command', '远程控制')

    def state_switch_callback(self, req):
        """梯笼状态切换服务回调（thing.service.stateSwitch，params.state）"""
        rospy.loginfo('收到梯笼状态切换请求：%s', req.command)
        return self._control_wrapper(req, 'thing.service.stateSwitch', 'state', '梯笼状态切换')

    def release_callback(self, req):
        """释放电梯服务回调（PUT /elevatorTasks/{id}/complete，任务 APPLIED->FINISHED）"""
        rospy.loginfo('收到释放电梯请求')
        ok, err = self._release_task()
        self._publish_status()
        return ElevatorControlResponse(success=ok, message='' if ok else err, command=req.command)

    def acquire_callback(self, req):
        """
        占用电梯服务回调（步骤1+2 闭环）：
        创建新任务并轮询至 APPLIED，创建成功后将任务记录到本地 json。
        若已持有任务则直接返回成功。
        新建失败时（如同一设备重复占用），从本地 json 加载历史 task_id 复用。
        """
        rospy.loginfo('收到占用电梯请求')
        # self.current_task_id = 56
        if self.current_task_id is not None:
            msg = '已持有电梯任务：task_id={}'.format(self.current_task_id)
            rospy.loginfo(msg)
            return ElevatorControlResponse(success=True, message=msg, command=req.command)
        ok, err = self._ensure_applied()
        if not ok:
            # 新建失败（可能是同一设备重复占用），尝试从本地 JSON 复用历史任务
            rospy.logwarn('新建电梯任务失败：%s，尝试从本地 JSON 加载历史 task_id', err)
            task_id = self._load_task_record()
            if task_id is not None:
                self.current_task_id = task_id
                self._publish_status()
                msg = '从本地 JSON 复用电梯任务：task_id={}'.format(task_id)
                rospy.loginfo(msg)
                return ElevatorControlResponse(success=True, message=msg, command=req.command)
            self._publish_status()
            return ElevatorControlResponse(success=False, message=err, command=req.command)
        self._publish_status()
        msg = '电梯占用成功：task_id={}'.format(self.current_task_id)
        return ElevatorControlResponse(success=True, message=msg, command=req.command)


def main():
    """主函数"""
    rospy.init_node('elevator_server', anonymous=False)

    try:
        node = ElevatorServerNode()
        rospy.spin()
    except rospy.ROSInterruptException:
        pass
    except Exception as e:
        rospy.logerr('节点运行异常：{}'.format(str(e)))


if __name__ == '__main__':
    main()

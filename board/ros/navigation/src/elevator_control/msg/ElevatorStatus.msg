# 电梯状态消息
Header header                    # 消息头
string device_name               # 设备编号
int32 run_mode                   # 运行模式（1-13，参考协议定义）
string message                   # 状态消息（可读摘要）

# 以下为 realtimeStatus 接口返回的结构化字段（恒邦 SjjRuntimeData）
string door_status               # 门状态：5-受阻 6-故障
string move_status               # 运行状态：5-已到站
string service_status            # 服务状态：1-在线 3-故障
string resource_status           # 资源状态
string current_holder            # 当前占用者（机器人码，无则空）
string use_start_at              # 使用开始时间
string[] waiting_robot_queue     # 等待机器人队列（设备码列表）

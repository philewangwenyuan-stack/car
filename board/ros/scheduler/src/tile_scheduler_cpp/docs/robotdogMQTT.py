import paho.mqtt.client as mqtt
import json  

BROKER = "14.18.91.10"
PORT = 1883
CLIENT_ID = "robotdog-001"
# 注意：这里的 topic 必须与服务器实际发布指令的 topic 一致
SUB_TOPIC = "rg/cloud/deviceCtrl/+/XM00013325120208552674925" 

def on_connect(client, userdata, flags, rc, properties=None):
    print(f"Connected with result code: {rc}")
    client.subscribe(SUB_TOPIC, qos=1)

def on_message(client, userdata, msg):
    # 1. 基础信息提取
    topic = msg.topic
    payload_str = msg.payload.decode("utf-8", errors="ignore")
    
    print(f"\n[Received] Topic: {topic}")
    # print(f"Raw Payload: {payload_str}") # 调试时可取消注释

    # 2. [核心逻辑] JSON 解析与数据提取
    try:
        # 将字符串反序列化为 Python 字典
        data_dict = json.loads(payload_str)
        
        # 尝试提取 pointJson 对象（如果不存在则返回空字典，防止报错）
        point_json = data_dict.get("control", {})
        
        # 从 pointJson 中提取 PathPlanning
        path_planning_url = point_json.get("Action")

        # 3. 验证并输出结果
        if path_planning_url:
            print(">>> 成功提取 PathPlanning URL <<<")
            print(f"URL: {path_planning_url}")
            
            # 在此处添加你的业务逻辑，例如下载文件：
            # download_path_file(path_planning_url)
            
        else:
            print("提示：本次消息中未包含 PathPlanning 参数")
            
    except json.JSONDecodeError:
        print("错误：接收到的 Payload 不是有效的 JSON 格式，无法解析。")
    except Exception as e:
        print(f"发生未知错误: {e}")

# 初始化客户端
# client_id 必须唯一，clean_session=True (默认) 表示每次连接都是新的会话
client = mqtt.Client(client_id=CLIENT_ID, protocol=mqtt.MQTTv311)

# 鉴权设置
client.username_pw_set("3QS3U8AEEBALU0HMRLUH0M4V", "9DF087FC61510D1BACF60B974174882DD36A07FB")

# 绑定回调函数
client.on_connect = on_connect
client.on_message = on_message

# 连接与循环
print(f"Connecting to broker {BROKER}...")
client.connect(BROKER, PORT, keepalive=60)

try:
    client.loop_forever()
except KeyboardInterrupt:
    print("\n断开连接...")
    client.disconnect()

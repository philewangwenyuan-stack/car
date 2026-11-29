#!/usr/bin/env python3
"""Offline end-to-end smoke test, isolated ROS/Gazebo masters; never real MQTT/PLC."""
import json
import math
import os
from pathlib import Path
import signal
import subprocess
import time
import traceback
from project_paths import SUPER_LIO

r=Path(__file__).resolve().parents[1]
logs=r/'logs/smoke';logs.mkdir(parents=True,exist_ok=True)
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11321',ROS_IP='127.0.0.1',
                  ROS_HOME=str(logs/'ros-home'),GAZEBO_MASTER_URI='http://127.0.0.1:11346',
                  GAZEBO_MODEL_DATABASE_URI='')
os.environ.pop('ROS_HOSTNAME',None)
processes=[];handles=[];results=[]
def start(name, command):
 f=(logs/(name+'.log')).open('w');handles.append(f)
 p=subprocess.Popen(command,stdout=f,stderr=subprocess.STDOUT,start_new_session=True,env=os.environ)
 processes.append(p);return p

def record(name, **values):
 result=dict(test=name,**values);results.append(result);print(json.dumps(result),flush=True)
 (logs/'results.json').write_text(json.dumps(results,indent=2))

def wait(check,seconds=30):
 deadline=time.monotonic()+seconds
 while time.monotonic()<deadline:
  if check():return
  time.sleep(.1)
 raise TimeoutError('condition not met within '+str(seconds)+'s')

try:
 start('master',['roscore','-p','11321'])
 import rosgraph
 wait(lambda:rosgraph.is_master_online(),20)
 start('simulator',['roslaunch','transcar_sim','runtime.launch','role:=simulator','plc_host:=127.0.0.1','gui:=false'])
 import rospy
 from livox_ros_driver2.msg import CustomMsg
 from sensor_msgs.msg import Imu, JointState
 from nav_msgs.msg import Odometry
 from std_msgs.msg import String, Bool
 from geometry_msgs.msg import Twist
 rospy.init_node('offline_smoke',disable_signals=True)
 cloud=rospy.wait_for_message('/livox/lidar',CustomMsg,timeout=60)
 samples=[]
 imu_sub=rospy.Subscriber('/livox/imu',Imu,lambda m:samples.append(m),queue_size=1000)
 wait(lambda:len(samples)>=400,20)
 stable=samples[-200:]
 acceleration=[sum(getattr(m.linear_acceleration,k) for m in stable)/len(stable) for k in ('x','y','z')]
 sample=stable[-1]
 assert cloud.point_num==len(cloud.points) and cloud.point_num>10
 offsets=[p.offset_time for p in cloud.points]
 assert max(offsets)>0 and offsets==sorted(offsets)
 magnitude=math.sqrt(sum(x*x for x in acceleration))
 assert 8<magnitude<12, magnitude
 record('sensors',passed=True,points=cloud.point_num,span_ns=max(offsets),imu_acc_norm=magnitude)
 maps=logs/'maps';maps.mkdir(exist_ok=True)
 relative_maps=os.path.relpath(maps,SUPER_LIO)
 start('robot',['roslaunch','transcar_sim','runtime.launch','role:=robot','plc_host:=127.0.0.1',
                'offline:=true','sl_linka_port:=18002','lio_mode:=mapping','state_dir:='+str(logs/'state'),'log_dir:='+str(logs/'runtime'),'map_name:=smoke','map_directory:='+str(maps),'map_relative_dir:='+relative_maps])
 connected=[];js=[];poses=[];odom=[];replies=[]
 rospy.Subscriber('/tile_chassis/modbus_connected',Bool,lambda m:connected.append(m.data),queue_size=1)
 rospy.Subscriber('/sim/joint_states',JointState,lambda m:js.append(m),queue_size=1)
 rospy.Subscriber('/sim/ground_truth',Odometry,lambda m:poses.append(m),queue_size=1)
 rospy.Subscriber('/lio/odom',Odometry,lambda m:odom.append(m),queue_size=1)
 rospy.Subscriber('/tile_scheduler/mqtt/outgoing',String,lambda m:replies.append(m.data),queue_size=20)
 incoming=rospy.Publisher('/tile_scheduler/mqtt/incoming',String,queue_size=10)
 velocity=rospy.Publisher('/cmd_vel',Twist,queue_size=1)
 wait(lambda:connected and connected[-1] and incoming.get_num_connections()>0,60)
 record('scheduler_plc_connected',passed=True)
 code=rospy.get_param('/tile_scheduler_cpp/device_code')
 def send(suffix,payload):
  incoming.publish(String(data=json.dumps({'topic':'rg/cloud/deviceCtrl/'+code+'/'+suffix,'payload':payload})))
  time.sleep(.2)
 def speed():
  if not js:return 0.
  msg=js[-1];i=msg.name.index('rear_left_joint');return abs(msg.velocity[i])*.25
 send('control/mode',{'mode':'manual'})
 begin=poses[-1].pose.pose.position if poses else None
 until=time.monotonic()+4
 while time.monotonic()<until:
  send('control/manual',{'remoteX':0.,'remoteY':1.,'speedRatio':1.,'maxSpeedMps':.15})
 assert speed()>.04,speed()
 record('manual_via_original_json_and_plc',passed=True,left_mps=speed())
 time.sleep(3)
 assert speed()<.035,speed()
 record('manual_timeout',passed=True,left_mps=speed())
 send('control/mode',{'mode':'automatic'})
 command=Twist();command.linear.x=.15;command.angular.z=.15
 until=time.monotonic()+3
 while time.monotonic()<until:velocity.publish(command);time.sleep(.05)
 assert speed()>.03,speed()
 record('app_automatic_enable_accepts_navigation',passed=True,left_mps=speed())
 send('control/mode',{'mode':'manual'})
 until=time.monotonic()+2
 while time.monotonic()<until:velocity.publish(command);time.sleep(.05)
 assert speed()<.035,speed()
 record('app_manual_mode_rejects_navigation',passed=True,left_mps=speed())
 send('control/manual',{'remoteX':0.,'remoteY':1.,'maxSpeedMps':.15})
 send('chassis/emergencyStop',{})
 time.sleep(2)
 send('control/manual',{'remoteY':1.,'maxSpeedMps':.15})
 assert speed()<.035,speed()
 record('emergency_stop_latched',passed=True,left_mps=speed())
 wait(lambda:len(odom)>5,90)
 record('lio_actual_odometry',passed=True,messages=len(odom),note='initialization smoke only, not mapping/relocalization acceptance')
 from super_lio.srv import GetMap
 rospy.wait_for_service('/lio/get_3dmap',timeout=15)
 saved=rospy.ServiceProxy('/lio/get_3dmap',GetMap)(cmd_id=0,enable_filter=False,map_dir=str(maps),map_name='smoke')
 sizes={name:(maps/name).stat().st_size for name in ('plan_smoke.pcd','loc_smoke.pcd')}
 assert saved.success and min(sizes.values())>1000,sizes
 record('original_lio_map_save',passed=True,files=sizes)
 record('overall',passed=True,note='offline ROS transport; no real APP/broker/RK3588 or goal navigation tested')
except Exception as error:
 record('overall',passed=False,error=str(error));traceback.print_exc();raise
finally:
 for p in reversed(processes):
  if p.poll() is None:
   os.killpg(p.pid,signal.SIGINT)
 for p in reversed(processes):
  try:p.wait(timeout=10)
  except subprocess.TimeoutExpired:
   os.killpg(p.pid,signal.SIGTERM)
 for f in handles:f.close()

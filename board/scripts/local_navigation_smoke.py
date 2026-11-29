#!/usr/bin/env python3
"""Load a map made by smoke_test.py; use original relocation + navigation, no truth localization."""
import json,math,os,signal,subprocess,time,traceback
from pathlib import Path
from project_paths import SCHEDULER, SIMULATION, SUPER_LIO
r=Path(__file__).resolve().parents[1];logs=r/'logs/local-navigation-smoke';logs.mkdir(parents=True,exist_ok=True)
maps=r/'maps/local'
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11322',ROS_IP='127.0.0.1',ROS_HOME=str(logs/'ros-home'),GAZEBO_MASTER_URI='http://127.0.0.1:11347',GAZEBO_MODEL_DATABASE_URI='')
os.environ.pop('ROS_HOSTNAME',None)
processes=[];files=[];results=[];mqtt=None
def start(name,args):
 f=(logs/(name+'.log')).open('w');files.append(f)
 p=subprocess.Popen(args,stdout=f,stderr=subprocess.STDOUT,env=os.environ,start_new_session=True);processes.append(p)
 return p

def wait(condition,seconds=30):
 end=time.monotonic()+seconds
 while time.monotonic()<end:
  if condition():return
  time.sleep(.1)
 raise TimeoutError('condition not met within '+str(seconds)+'s')

def record(name,**values):
 item=dict(test=name,**values);results.append(item);print(json.dumps(item),flush=True)
 (logs/'results.json').write_text(json.dumps(results,indent=2))
try:
 assert (maps/'loc_mqtt_test.pcd').exists()
 start('master',['roscore','-p','11322'])
 import rosgraph
 wait(rosgraph.is_master_online,20)
 relative=os.path.relpath(maps,SUPER_LIO)
 start('local',['roslaunch','transcar_sim','local.launch','gui:=false','spawn_x:=3',
                'lio_mode:=relocation','navigation:=true','map_name:=mqtt_test','map_directory:='+str(maps),
                'map_relative_dir:='+relative,'state_dir:='+str(logs/'state'),'log_dir:='+str(logs/'runtime')])
 import rospy
 from livox_ros_driver2.msg import CustomMsg
 from nav_msgs.msg import Odometry,OccupancyGrid,Path as NavPath
 from sensor_msgs.msg import JointState
 from geometry_msgs.msg import PoseWithCovarianceStamped,Twist
 from std_msgs.msg import String
 from super_lio.srv import SetMap
 rospy.init_node('navigation_smoke',disable_signals=True)
 rospy.wait_for_message('/livox/lidar',CustomMsg,timeout=60);time.sleep(3)
 odom=[];paths=[];commands=[];replies=[];truth=[];joints=[]
 rospy.Subscriber('/sim/joint_states',JointState,lambda m:joints.append(m),queue_size=1)
 rospy.Subscriber('/odom',Odometry,lambda m:odom.append(m),queue_size=1)
 rospy.Subscriber('/sim/ground_truth',Odometry,lambda m:truth.append(m),queue_size=1)
 rospy.Subscriber('/move_base/GlobalPlanner/plan',NavPath,lambda m:paths.append(m),queue_size=1)
 rospy.Subscriber('/cmd_vel',Twist,lambda m:commands.append(m),queue_size=1)
 rospy.Subscriber('/tile_scheduler/mqtt/outgoing',String,lambda m:replies.append(m.data),queue_size=30)
 initial=rospy.Publisher('/initialpose',PoseWithCovarianceStamped,queue_size=1,latch=True)
 wait(lambda:initial.get_num_connections()>0,45)
 rospy.wait_for_service('/lio/set_loc_map',timeout=30)
 loaded=rospy.ServiceProxy('/lio/set_loc_map',SetMap)(map_path=str(maps),map_name='mqtt_test',create_dir=False)
 assert loaded.success
 record('original_localization_map_loaded_before_seed',passed=True,path=loaded.full_path)
 pose=PoseWithCovarianceStamped();pose.header.frame_id='map';pose.header.stamp=rospy.Time.now()
 # Deliberately approximate user seed (0.2m error); NOT obtained from Gazebo truth.
 pose.pose.pose.position.x=3.2;pose.pose.pose.orientation.w=1.;initial.publish(pose)
 wait(lambda:len(odom)>10,90)
 record('original_relocation_output',passed=True,base_x=odom[-1].pose.pose.position.x,base_y=odom[-1].pose.pose.position.y,
        note='coarse initial guess supplied; no truth TF or pose used by localization')
 rospy.wait_for_service('/lio/set_loc_map',timeout=15)
 reply=rospy.ServiceProxy('/lio/set_loc_map',SetMap)(map_path=str(maps),map_name='mqtt_test',create_dir=False)
 assert reply.success and 'loc_mqtt_test.pcd' in reply.full_path
 # Reload resets internal localization; seed again and wait for new messages.
 before=len(odom);initial.publish(pose);wait(lambda:len(odom)>before+10,90)
 grid=rospy.wait_for_message('/map',OccupancyGrid,timeout=30)
 assert grid.info.width>0 and grid.info.height>0
 record('original_map_load_and_grid',passed=True,path=reply.full_path,grid=[grid.info.width,grid.info.height])
 subprocess.check_call(['/usr/bin/python3',str(r/'scripts/local_map.py'),'prepare-navigation','--map-name','mqtt_test','--master-port','11322','--x','3.2'])
 record('operator_map_preparation_tool',passed=True)
 import actionlib
 from move_base_msgs.msg import MoveBaseAction
 client=actionlib.SimpleActionClient('/move_base',MoveBaseAction)
 assert client.wait_for_server(rospy.Duration(30)), 'move_base action server not ready'
 rospy.wait_for_service('/move_base/make_plan',timeout=30)
 record('navigation_server_ready',passed=True)
 code=rospy.get_param('/tile_scheduler_cpp/device_code')
 target=odom[-1].pose.pose.position
 goalx,goaly=target.x+.6,target.y
 origin=(truth[-1].pose.pose.position.x,truth[-1].pose.pose.position.y) if truth else None
 message={'topic':'rg/cloud/deviceCtrl/'+code+'/navigation/goal','payload':{'frameId':'map','x':goalx,'y':goaly,'headingDeg':0}}
 import yaml
 from mqtt_test_client import Client
 config=yaml.safe_load((SCHEDULER / 'config/scheduler_cpp.yaml').read_text())
 config.update(yaml.safe_load((SIMULATION / 'config/local_scheduler.yaml').read_text()))
 assert code==config['device_code']
 mqtt=Client(config['mqtt_broker_host'],config['mqtt_broker_port'],config['mqtt_username'],config['mqtt_password'],'transcar-nav-verifier')
 mqtt.publish(message['topic'],message['payload'])
 wait(lambda:any(len(p.poses)>0 for p in paths),30)
 record('original_global_path',passed=True,poses=len(paths[-1].poses),goal=[goalx,goaly])
 wait(lambda:any(abs(c.linear.x)>.02 for c in commands),30)
 record('original_navigation_commands',passed=True)
 wait(lambda:math.hypot(odom[-1].pose.pose.position.x-goalx,odom[-1].pose.pose.position.y-goaly)<.25,45)
 error=math.hypot(odom[-1].pose.pose.position.x-goalx,odom[-1].pose.pose.position.y-goaly)
 movement=math.hypot(truth[-1].pose.pose.position.x-origin[0],truth[-1].pose.pose.position.y-origin[1]) if origin else None
 record('goal_approach',passed=True,lio_goal_error_m=error,truth_movement_m=movement)
 wait(lambda:math.hypot(odom[-1].pose.pose.position.x-goalx,odom[-1].pose.pose.position.y-goaly)<.12,45)
 def actual_speed():
  msg=joints[-1]
  return max(abs(msg.velocity[msg.name.index(n)])*.25 for n in ('rear_left_joint','rear_right_joint'))
 wait(lambda:joints and actual_speed()<.01,20)
 time.sleep(1.0)
 assert actual_speed()<.01,actual_speed()
 error=math.hypot(odom[-1].pose.pose.position.x-goalx,odom[-1].pose.pose.position.y-goaly)
 movement=math.hypot(truth[-1].pose.pose.position.x-origin[0],truth[-1].pose.pose.position.y-origin[1])
 assert movement>.3,movement
 record('goal_stop',passed=True,lio_goal_error_m=error,max_actual_wheel_mps=actual_speed(),truth_movement_m=movement)
 record('overall',passed=True,note='single-host actual MQTT target; tablet UI and obstacle avoidance not acceptance-tested')
except Exception as exc:
 record('overall',passed=False,error=str(exc));traceback.print_exc();raise
finally:
 if mqtt:mqtt.close()
 for p in reversed(processes):
  if p.poll() is None:os.killpg(p.pid,signal.SIGINT)
 for p in reversed(processes):
  try:p.wait(timeout=12)
  except subprocess.TimeoutExpired:os.killpg(p.pid,signal.SIGTERM)
 for f in files:f.close()

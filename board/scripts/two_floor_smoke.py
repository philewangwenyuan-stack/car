#!/usr/bin/env python3
"""Run the two-floor hoist with its real Gazebo joints and isolated scheduler."""
from concurrent.futures import ThreadPoolExecutor
import json
import math
import os
from pathlib import Path
import signal
import socket
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
LOG = ROOT / 'logs/two-floor-smoke'
LOG.mkdir(parents=True, exist_ok=True)
RUN = LOG / time.strftime('%Y%m%d-%H%M%S')
RUN.mkdir()
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11339', ROS_IP='127.0.0.1',
                  ROS_HOME=str(RUN/'ros-home'), GAZEBO_MASTER_URI='http://127.0.0.1:11359',
                  GAZEBO_MODEL_DATABASE_URI='')
os.environ.pop('ROS_HOSTNAME', None)

import rospy
import rosgraph
from gazebo_msgs.srv import GetJointProperties, GetModelState
from livox_ros_driver2.msg import CustomMsg
from sensor_msgs.msg import Imu, JointState
from std_msgs.msg import String
from std_srvs.srv import Empty, Trigger
from tile_scheduler_cpp.srv import SimElevator, SimElevatorRequest
from project_paths import SIMULATION

processes, results = [], []


def start(label, args):
    with (RUN/(label+'.log')).open('w') as output:
        processes.append(subprocess.Popen(args, stdout=output, stderr=subprocess.STDOUT,
                                          start_new_session=True))


def wait(predicate, seconds=30):
    deadline = time.monotonic()+seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(.08)
    raise AssertionError(f'Condition timed out after {seconds}s')


def record(name, **data):
    result = dict(check=name, **data)
    results.append(result)
    print(json.dumps(result), flush=True)
    (RUN/'results.json').write_text(json.dumps(results, indent=2)+'\n')


def run():
    # Refuse to attach to an existing local master or PLC.
    plc_host = '127.0.0.2'
    for host, port in [('127.0.0.1', port) for port in (11339, 11359, 18039)] + [(plc_host, 1502)]:
        with socket.socket() as probe:
            probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            probe.bind((host, port))
    start('master', ['roscore','-p','11339'])
    wait(rosgraph.is_master_online, 15)
    start('scene', ['roslaunch','transcar_sim','runtime.launch','scene:=two_floor','role:=all',
                    'lidar_backend:=cpu','plc_host:='+plc_host,'plc_bind:='+plc_host,
                    'scheduler_config:='+str(SIMULATION / 'config/local_scheduler.yaml'),
                    'gui:=false','offline:=true','navigation:=false','lio_mode:=idle',
                    'spawn_x:=29','spawn_yaw:=3.14159265','sl_linka_port:=18039','map_directory:='+str(RUN),
                    'map_relative_dir:=map','state_dir:='+str(RUN/'state'),
                    'log_dir:='+str(RUN/'runtime')])
    rospy.init_node('two_floor_smoke',disable_signals=True)
    rospy.wait_for_service('/sim/elevator/control',30)
    lift = rospy.ServiceProxy('/sim/elevator/control',SimElevator)
    model = rospy.ServiceProxy('/gazebo/get_model_state',GetModelState)
    status = lambda: lift(SimElevatorRequest.STATUS,0)
    R = SimElevatorRequest
    joint, frames, imu = [], [], []
    subscriptions = [
        rospy.Subscriber('/sim/joint_states',JointState, lambda m: joint.append(m),queue_size=1),
        rospy.Subscriber('/livox/lidar',CustomMsg,lambda m: frames.append((m.header.stamp.to_sec(),m.point_num)),queue_size=20),
        rospy.Subscriber('/livox/imu',Imu,lambda m: imu.append(m.header.stamp.to_sec()),queue_size=400)]
    wait(lambda: joint and status().current_floor==1 and status().door_closed)
    assert rospy.get_param('/tile_scheduler_cpp/sim_elevator_physical')
    code = rospy.get_param('/tile_scheduler_cpp/device_code')
    incoming = rospy.Publisher('/tile_scheduler/mqtt/incoming', String, queue_size=10)
    control_topic = 'rg/cloud/deviceCtrl/'+code+'/elevator/control'
    status_topic = 'rg/cloud/deviceData/002/'+code
    discovered, replies = [], {}

    def receive(message):
        envelope = json.loads(message.data)
        payload = envelope['payload']
        if isinstance(payload, str):
            payload = json.loads(payload)
        if envelope['topic'] == status_topic:
            discovered.append(payload.get('reported', {}).get('simulatedElevatorDeviceCode'))
        elif envelope['topic'] == control_topic+'/reply':
            replies[payload['requestId']] = payload

    subscriptions.append(rospy.Subscriber(
        '/tile_scheduler/mqtt/outgoing', String, receive, queue_size=100))
    wait(lambda: incoming.get_num_connections() and 'construction_elevator_proxy' in discovered)

    def panel(action, success=True, **payload):
        request_id = str(uuid.uuid4())
        incoming.publish(String(data=json.dumps({
            'topic': control_topic,
            'payload': dict(action=action, requestId=request_id, **payload),
        })))
        wait(lambda: request_id in replies, 5)
        reply = replies.pop(request_id)
        assert (reply['result'] == 'success') == success, reply
        return reply['elevatorControl']

    assert not panel('status')['manual']
    panel('open', success=False)
    assert panel('manual')['manual']
    panel('open')
    wait(lambda: status().door_open)
    panel('call', floor=2, success=False)
    time.sleep(4)
    assert panel('status')['doorOpen'] and status().current_floor == 1
    panel('close')
    wait(lambda: status().door_closed)
    time.sleep(4)
    assert panel('status')['doorClosed'] and status().current_floor == 1
    panel('call', floor=2)
    wait(lambda: status().current_floor == 2 and not status().moving)
    assert panel('status')['doorClosed']
    panel('call', floor=1)
    wait(lambda: status().current_floor == 1 and not status().moving)
    assert not panel('automatic')['manual']
    record('mqtt_panel_discovery_and_manual_door_hold', elevator='construction_elevator_proxy')
    assert not lift(R.CALL,3).success
    assert lift(R.CALL,2).success
    wait(lambda: status().height>.55 and status().moving)
    assert status().current_floor==0 and not lift(R.OPEN,0).success
    wait(lambda: status().current_floor==2 and not status().moving)
    empty_height = status().height
    assert abs(empty_height-3.6)<.02
    assert lift(R.OPEN,0).success
    wait(lambda: status().door_open)
    assert not lift(R.CALL,1).success
    assert lift(R.CLOSE,0).success
    wait(lambda: status().door_closed)
    assert lift(R.CALL,1).success
    wait(lambda: status().height<2.7 and status().moving)
    assert lift(R.STOP,0).success
    stopped = wait(lambda: not status().moving and status().fault and status())
    assert stopped.current_floor==0 and not lift(R.OPEN,0).success
    assert lift(R.RESET,0).success and lift(R.CALL,1).success
    wait(lambda: status().current_floor==1 and status().door_closed)
    record('empty_cage_and_interlocks',height_f2=empty_height,stop_height=stopped.height)

    start('elevator-client', ['rosrun','tile_scheduler_cpp','elevator_physics_check'])
    def workflow(name, success=True):
        endpoint='/elevator_physics_check/'+name
        rospy.wait_for_service(endpoint,15)
        msg=rospy.ServiceProxy(endpoint,Trigger)()
        assert msg.success==success,msg
        return msg
    try:
        workflow('prepare_f1')
    except AssertionError:
        joint_properties = rospy.ServiceProxy('/gazebo/get_joint_properties', GetJointProperties)
        names = ['hoist'] + [f'{door}_door_{panel}_slide'
                             for door in ('cage', 'f1', 'f2') for panel in ('left', 'right')]
        readings = {}
        for name in names:
            response = joint_properties('construction_elevator_proxy::'+name)
            readings[name] = [response.position, response.rate]
        record('door_joints_at_failure', readings=readings)
        raise
    assert status().door_open

    def send(suffix, payload):
        incoming.publish(String(data=json.dumps(dict(topic='rg/cloud/deviceCtrl/'+code+'/'+suffix,payload=payload))))

    def car():
        msg=model('transcar','world')
        assert msg.success,msg
        return msg.pose.position

    steering_sign = rospy.get_param('/tile_scheduler_cpp/sim_app_manual_steering_sign')

    def drive(x, forward):
        deadline=time.monotonic()+90
        while time.monotonic()<deadline:
            response = model('transcar', 'world')
            assert response.success, response
            position, orientation = response.pose.position, response.pose.orientation
            if (position.x<=x if forward else position.x>=x):
                break
            yaw = math.atan2(2*(orientation.w*orientation.z + orientation.x*orientation.y),
                             1-2*(orientation.y**2 + orientation.z**2))
            # Correct the approach to the centre of the door using test-only Gazebo pose.
            dx = -2. if forward else 2.
            dy = -position.y
            lateral = -math.sin(yaw)*dx + math.cos(yaw)*dy
            steering = math.atan2(2*1.2*lateral, dx**2 + dy**2)
            send('control/manual',dict(remoteX=steering_sign*max(-.4, min(.4, steering/.8)),
                                       remoteY=-1. if forward else 1.,
                                       speedRatio=1.,maxSpeedMps=.22))
            time.sleep(.10)
        else:
            raise AssertionError(('vehicle failed to reach sill target',x,car()))
        send('control/manual',dict(remoteX=0.,remoteY=0.,speedRatio=0.,maxSpeedMps=.22))
        time.sleep(.7)

    send('control/mode',dict(mode='manual'))
    drive(18.0,True)
    assert not lift(R.CLOSE,0).success, 'door must reject vehicle on sill'
    drive(15.3,True)
    assert status().occupied and status().door_open
    workflow('release',False)

    origin=car()
    samples=[]
    first_moving_stamp = None
    last_moving_stamp = None
    with ThreadPoolExecutor(max_workers=1) as pool:
        travel=pool.submit(workflow,'travel_f2')
        deadline=time.monotonic()+37
        while not travel.done() and time.monotonic()<deadline:
            s=status()
            p=car()
            if s.moving and .2<s.height<3.45:
                assert s.door_closed and s.occupied and s.current_floor==0,s
                samples.append((s.height,p.z))
                # Use the same Gazebo clock as the sensor messages, even if
                # this test node started before /use_sim_time was set.
                last_moving_stamp = joint[-1].header.stamp.to_sec()
                if first_moving_stamp is None:
                    first_moving_stamp = last_moving_stamp
            time.sleep(.075)
        travel.result(timeout=5)
    assert len(samples)>15,samples
    arrival=car()
    assert abs(arrival.z-origin.z-3.6)<.035,(arrival,origin)
    assert max(abs(car_z-height-origin.z) for height,car_z in samples)<.035
    assert math.hypot(arrival.x-origin.x,arrival.y-origin.y)<.08
    assert status().current_floor==2 and status().door_open
    travel_clouds = [stamp for stamp, count in frames
                     if first_moving_stamp < stamp < last_moving_stamp and count > 0]
    travel_imu = [stamp for stamp in imu if first_moving_stamp < stamp < last_moving_stamp]
    duration = last_moving_stamp - first_moving_stamp
    for name, stream, rate in (('LiDAR', travel_clouds, 9.5), ('IMU', travel_imu, 200)):
        gaps = [right-left for left, right in zip(
            [first_moving_stamp]+stream, stream+[last_moving_stamp])]
        assert len(stream) >= duration * rate * .8 and 0 <= min(gaps) <= max(gaps) < .315, (
            name, 'frames', len(stream), 'duration', duration, 'longest_gap', max(gaps))
    record('scheduler_call_carried_vehicle',height_change=arrival.z-origin.z,
           moving_samples=len(samples), lidar_frames=len(travel_clouds),imu_frames=len(travel_imu))

    drive(9.65,True)
    assert not status().occupied and abs(car().z-3.6)<.055
    workflow('release')
    record('vehicle_entered_and_exited_through_doors', vehicle_world_z=car().z)

    workflow('prepare_f1')
    assert status().current_floor == 1 and status().door_open
    workflow('release')
    record('new_reservation_recalled_cage_after_exit')

    assert lift(R.CLOSE, 0).success
    wait(lambda: status().door_closed)
    assert lift(R.CALL, 2).success
    wait(lambda: status().moving and status().height > .55)
    rospy.ServiceProxy('/gazebo/pause_physics',Empty)()
    try:
        time.sleep(1.1)
        reply=lift(R.CALL,1)
        assert not reply.success and reply.fault and not reply.current_floor,reply
    finally:
        rospy.ServiceProxy('/gazebo/unpause_physics',Empty)()
    interrupted = wait(lambda: status().fault and not status().moving and status())
    assert interrupted.current_floor == 0 and .4 < interrupted.height < 1.5
    assert lift(R.RESET, 0).success and lift(R.CALL, 2).success
    wait(lambda: status().current_floor == 2 and not status().moving)
    record('paused_feedback_is_not_arrival', interrupted_height=interrupted.height)

    assert panel('manual')['manual']
    panel('open')
    wait(lambda: status().door_open)
    drive(15.3, False)
    assert panel('status')['occupied']
    panel('automatic', success=False)
    panel('close')
    wait(lambda: status().door_closed)
    panel('call', floor=1)
    wait(lambda: status().current_floor == 1 and not status().moving)
    assert abs(car().z) < .055 and panel('status')['doorClosed']
    panel('open')
    wait(lambda: status().door_open)
    drive(20.1, False)
    assert not panel('status')['occupied']
    assert not panel('automatic')['manual']
    record('mqtt_panel_manual_vehicle_transfer_and_safe_handover')
    assert subscriptions


try:
    run()
    record('overall',passed=True)
except BaseException as failure:
    record('overall',passed=False,error=str(failure))
    raise
finally:
    for process in reversed(processes):
        if process.poll() is None:
            os.killpg(process.pid,signal.SIGINT)
        try:
            process.wait(timeout=12)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid,signal.SIGTERM)
            process.wait(timeout=5)

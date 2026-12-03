#!/usr/bin/env python3
"""Exercise APP JSON through the original ROS test transport; no cloud commands."""
import json
import math
import os
from pathlib import Path
import signal
import socket
import subprocess
import time
import traceback

root = Path(__file__).resolve().parents[1]
logs = root/'logs/stability-workflow-final-pass'
logs.mkdir(parents=True, exist_ok=True)
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11323', ROS_IP='127.0.0.1',
                  ROS_HOME=str(logs/'ros-home'), GAZEBO_MASTER_URI='http://127.0.0.1:11348',
                  GAZEBO_MODEL_DATABASE_URI='')
os.environ.pop('ROS_HOSTNAME', None)
processes, handles, results = [], [], []
idle_client = None

def start(name, args):
    handle = (logs/(name+'.log')).open('w')
    handles.append(handle)
    process = subprocess.Popen(args, stdout=handle, stderr=subprocess.STDOUT, start_new_session=True)
    processes.append(process)

def wait(condition, seconds=60):
    deadline = time.monotonic()+seconds
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(.1)
    raise TimeoutError('condition timed out after '+str(seconds)+'s')

def record(name, **values):
    results.append(dict(test=name, passed=True, **values))
    print(json.dumps(results[-1]), flush=True)
    (logs/'results.json').write_text(json.dumps(results, indent=2))

try:
    start('master', ['roscore', '-p', '11323'])
    import rosgraph
    wait(rosgraph.is_master_online, 20)
    start('local', ['roslaunch', 'transcar_sim', 'local.launch', 'gui:=false', 'offline:=true',
                    'sl_linka_port:=18004', 'lio_mode:=idle', 'navigation:=true', 'map_directory:='+str(logs),
                    'map_relative_dir:=map', 'state_dir:='+str(logs/'state'), 'log_dir:='+str(logs/'runtime')])
    import rospy
    from std_msgs.msg import String
    from nav_msgs.msg import Odometry, Path as NavPath
    from sensor_msgs.msg import JointState
    rospy.init_node('app_workflow_test', disable_signals=True)
    modes, replies, poses, joints, paths = [], [], [], [], []
    statuses = []
    rospy.Subscriber('/tile_lio_mode', String, lambda m: modes.append(m.data))
    def response(message):
        envelope = json.loads(message.data)
        payload = envelope['payload']
        if isinstance(payload, str):
            payload = json.loads(payload)
        replies.append((envelope['topic'], payload))
        if '/deviceData/' in envelope['topic']: statuses.append(payload.get('reported', payload))
    rospy.Subscriber('/tile_scheduler/mqtt/outgoing', String, response, queue_size=100)
    rospy.Subscriber('/lio/robo/odom', Odometry, lambda m: poses.append(m))
    rospy.Subscriber('/sim/joint_states', JointState, lambda m: joints.append(m))
    rospy.Subscriber('/move_base/GlobalPlanner/plan', NavPath, lambda m: paths.append(m))
    incoming = rospy.Publisher('/tile_scheduler/mqtt/incoming', String, queue_size=10)
    wait(lambda: incoming.get_num_connections()>0 and modes and modes[-1]=='idle')
    record('startup_waits_for_app')
    code = rospy.get_param('/tile_scheduler_cpp/device_code')
    def send(command, payload):
        incoming.publish(String(data=json.dumps(dict(topic='rg/cloud/deviceCtrl/'+code+'/'+command, payload=payload))))
    def command(command, payload, timeout=60):
        before = len(replies)
        send(command, payload)
        wait(lambda: any(t.endswith('/'+command+'/reply') for t,p in replies[before:]), timeout)
        reply = next(p for t,p in reversed(replies[before:]) if t.endswith('/'+command+'/reply'))
        assert reply.get('result') == 'success', reply
        return reply
    command('map/clearLive', dict(projectId='app_test'))
    wait(lambda: modes[-1]=='mapping' and len(poses)>30, 100)
    record('actual_app_clear_live_starts_mapping')
    # Front-only lidar requires driving through the area so the base is inside
    # the saved map. A stationary cloud alone leaves the base outside its bounds.
    command('control/mode', dict(mode='manual'))
    deadline = time.monotonic()+10
    while time.monotonic()<deadline:
        send('control/manual', dict(remoteX=0., remoteY=-1., speedRatio=1., maxSpeedMps=.3))
        time.sleep(.2)
    send('control/manual', dict(remoteX=0., remoteY=0., maxSpeedMps=.3))
    time.sleep(3)
    seed = poses[-1].pose.pose.position
    seed_x, seed_y = seed.x+.2, seed.y
    assert seed.x>2., 'APP forward must move toward single front wheel (+X)'
    record('app_manual_mapping_drive', estimated_base_x=seed.x, estimated_base_y=seed.y, remote_y=-1., forward_is_positive_x=True)
    preview = command('map/preview', dict(projectId='app_test', mapId='LIVE_MAP', includeOverlay=False))
    assert preview['width']>0 and preview['height']>0 and preview['imageBytes']>0
    marker=preview['robotPose']
    physical=poses[-1].pose.pose
    assert math.hypot(marker['x']-physical.position.x,marker['y']-physical.position.y)<.15
    assert abs(abs(math.remainder(marker['headingDeg']-marker['baseHeadingDeg'],360.))-180.)<.01
    record('app_live_map_preview', width=preview['width'], height=preview['height'], image_bytes=preview['imageBytes'], marker_heading_deg=marker['headingDeg'], physical_heading_deg=marker['baseHeadingDeg'], robot_pose_is_base=True)
    project = 'app_test'
    map_id = 'map_'+str(int(time.time()))
    command('map/save', dict(projectId=project, mapId=map_id, mapName='APP test', floorId='floor1'), 60)
    directory = logs/'state/projects'/project/'map_states'/map_id
    sizes = {prefix: (directory/(prefix+map_id+'.pcd')).stat().st_size for prefix in ('loc_', 'plan_')}
    assert min(sizes.values())>1000
    record('app_saves_project_map', directory=str(directory), sizes=sizes)
    before = len(replies)
    send('radar/relocalization', dict(hasInitialPose=True,x=seed_x,y=seed_y,headingDeg=0,requestId='mapping-rejected'))
    wait(lambda: any(p.get('requestId')=='mapping-rejected' for t,p in replies[before:]))
    assert next(p for t,p in replies[before:] if p.get('requestId')=='mapping-rejected')['result']=='failed'
    assert not statuses[-1]['radarLocalizationReady']
    record('mapping_odometry_cannot_confirm_localization')
    send('floor/setCurrent',dict(projectId=project,mapId=map_id,floorId='floor1',requestId='floor-session'))
    wait(lambda: statuses and statuses[-1].get('radarLocalizationMessage')=='waiting_for_initial_pose',90)
    command('radar/relocalization',dict(hasInitialPose=True,x=seed_x,y=seed_y,headingDeg=0,requestId='seed-session'))
    wait(lambda: any(p.get('requestId')=='floor-session' for t,p in replies),100)
    floor_reply=next(p for t,p in replies if p.get('requestId')=='floor-session')
    assert floor_reply['result']=='success' and floor_reply['localizationReady']
    assert floor_reply['mapId']==map_id
    record('correlated_floor_load_and_real_lio_match', reply=floor_reply)
    # Discard mapping odometry and require fresh relocation output.
    count = len(poses)
    wait(lambda: len(poses)>count+30, 100)
    record('app_loads_map_and_relocalizes')
    import actionlib
    from move_base_msgs.msg import MoveBaseAction
    client = actionlib.SimpleActionClient('/move_base', MoveBaseAction)
    assert client.wait_for_server(rospy.Duration(60))
    rospy.wait_for_service('/move_base/make_plan', timeout=30)
    point = poses[-1].pose.pose.position
    gx, gy = point.x+.6, point.y
    for point_id,typ,x in [('load','loading',gx),('unload','unloading',gx-.7)]:
        command('point/upsert',dict(projectId=project,mapId=map_id,pointId=point_id,type=typ,x=x,y=gy,headingDeg=0))
    command('roadNetwork/set',dict(projectId=project,mapId=map_id,points=[dict(x=x,y=y) for x,y in [(-2,-3),(8,-3),(8,3),(-2,3)]]))
    command('task/config',dict(projectId=project,taskId='stable_task',mapId=map_id,
        loadingPointId='load',unloadingPoints=[dict(pointId='unload',repeat=1)],runSpeed=.2))
    before_mode=len(modes)
    command('task/start',dict(projectId=project,taskId='stable_task',requestId='start-session'))
    before_duplicate = len(replies)
    send('task/start',dict(projectId=project,taskId='stable_task',requestId='start-session'))
    wait(lambda: any(p.get('requestId')=='start-session' for t,p in replies[before_duplicate:]))
    assert next(p for t,p in replies[before_duplicate:] if p.get('requestId')=='start-session')['result']=='success'
    before_double_click = len(replies)
    send('task/start',dict(projectId=project,taskId='stable_task',requestId='second-click'))
    wait(lambda: any(p.get('requestId')=='second-click' for t,p in replies[before_double_click:]))
    assert next(p for t,p in replies[before_double_click:] if p.get('requestId')=='second-click')['result']=='failed'
    record('task_start_accepted_without_localization_restart_and_duplicate_replayed')
    wait(lambda: any(len(p.poses)>0 for p in paths), 30)
    def error():
        point = poses[-1].pose.pose.position
        return math.hypot(point.x-gx, point.y-gy)
    def speed():
        msg = joints[-1]
        return max(abs(msg.velocity[msg.name.index(name)])*.25 for name in ('rear_left_joint','rear_right_joint'))
    wait(lambda: error()<.12, 60)
    wait(lambda: joints and speed()<.01, 30)
    time.sleep(1)
    assert speed()<.01
    record('app_goal_and_stop', lio_goal_error_m=error(), max_wheel_mps=speed())
    assert all(m=='relocation' for m in modes[before_mode:])
    assert statuses[-1]['radarLocalizationReady']
    record('localization_remains_ready_after_task_start')
    wait(lambda: statuses and statuses[-1].get('taskContinueToken'), 20)
    command('task/continue',dict(projectId=project,taskId='stable_task',requestId='continue-session',
                                 taskContinueToken=statuses[-1]['taskContinueToken']))
    import rosnode
    killed, failed = rosnode.kill_nodes(['/relocation_node'])
    assert killed and not failed, (killed, failed)
    wait(lambda: statuses[-1].get('taskState')=='paused' and not statuses[-1].get('radarLocalizationReady'),15)
    wait(lambda: speed()<.01,10)
    record('lost_localization_pauses_task_and_stops_vehicle')
    idle_client=socket.create_connection(('127.0.0.1',18004),timeout=3)
    idle_client.sendall(b'\xaa')  # deliberately incomplete SL-Link frame
    time.sleep(.3)
    record('sl_link_idle_partial_client_connected')
    record('overall', note='original APP protocol parser via ROS transport; no real tablet/cloud control sent')
except Exception as exc:
    results.append(dict(test='overall', passed=False, error=str(exc)))
    (logs/'results.json').write_text(json.dumps(results, indent=2))
    traceback.print_exc()
    raise
finally:
    shutdown_started=time.monotonic()
    for process in reversed(processes):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGINT)
    for process in reversed(processes):
        try:
            process.wait(timeout=12)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGTERM)
    if idle_client: idle_client.close()
    for handle in handles:
        handle.close()
    local_text=(logs/'local.log').read_text(errors='replace')
    scheduler_escalated=bool(__import__('re').search(r'tile_scheduler_cpp[^\n]*escalating',local_text))
    record('shutdown', seconds=time.monotonic()-shutdown_started, scheduler_escalated=scheduler_escalated)
    assert not scheduler_escalated, 'scheduler did not stop on SIGINT'

#!/usr/bin/env python3
"""Exercise APP JSON through the original ROS test transport; no cloud commands."""
import argparse
import json
import math
import os
import re
from pathlib import Path
import signal
import shutil
import socket
import subprocess
import time
import traceback

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--tracking-run", help="save a named MPC tracking run below logs/mpc-tracking")
parser.add_argument("--reuse-tracking-map", help="reuse the synthetic map of a previous named tracking run")
parser.add_argument("--tracking-case", choices=("all", "elevator", "transport"), default="all")
parser.add_argument("--tracking-speed", type=float, default=0.25, help="simulation forward speed limit in m/s")
parser.add_argument("--tracking-unload-goal", nargs=3, type=float, metavar=("X", "Y", "HEADING_DEG"),
                    help="override the synthetic unloading pose in the map frame")
parser.add_argument("--mpc-solver", choices=("acados", "ipopt"), default="acados")
options = parser.parse_args()
if (options.reuse_tracking_map or options.tracking_case != "all") and not options.tracking_run:
    parser.error("tracked case selection and map reuse require --tracking-run")
if not math.isfinite(options.tracking_speed) or not 0.03 <= options.tracking_speed <= 0.7:
    parser.error("--tracking-speed must be between 0.03 and 0.7 m/s")
if options.tracking_unload_goal and (not options.tracking_run or options.tracking_case == "elevator"
                                    or not all(map(math.isfinite, options.tracking_unload_goal))):
    parser.error("--tracking-unload-goal requires a tracked transport run and finite coordinates")
if options.reuse_tracking_map and not options.reuse_tracking_map.replace("-", "").isalnum():
    parser.error("--reuse-tracking-map must contain letters, digits, or hyphens")
if options.tracking_run and not options.tracking_run.replace("-", "").isalnum():
    parser.error("--tracking-run must contain letters, digits, or hyphens")
logs = (root / "logs/mpc-tracking" / options.tracking_run if options.tracking_run else
        root / "logs/heading-workflow-complete")
logs.mkdir(parents=True, exist_ok=not options.tracking_run)
reused_map = None
if options.reuse_tracking_map:
    source_logs = root / "logs/mpc-tracking" / options.reuse_tracking_map
    source_state = source_logs / "state"
    source_maps = list((source_state / "projects/app_test/map_states").glob("map_*"))
    if len(source_maps) != 1:
        parser.error("the previous run must have saved exactly one synthetic app_test map")
    reused_map = source_maps[0].name
    shutil.copytree(source_state, logs / "state")
    for metadata in (logs / "state").rglob("*.json"):
        contents = metadata.read_text(encoding="utf-8")
        if str(source_state) in contents:
            metadata.write_text(contents.replace(str(source_state), str(logs / "state")), encoding="utf-8")
if options.tracking_run:
    config = root / ("ros/navigation/src/2dnavigation/teb_local_planner_tutorials/"
                     "cfg/carlike/mpc_local_planner_params.yaml")
    (logs / "mpc_config.yaml").write_bytes(config.read_bytes())
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11323', ROS_IP='127.0.0.1',
                  ROS_HOME=str(logs/'ros-home'), GAZEBO_MASTER_URI='http://127.0.0.1:11348',
                  GAZEBO_MODEL_DATABASE_URI='')
os.environ.pop('ROS_HOSTNAME', None)
processes, handles, results = [], [], []
idle_client = None
active_trial = None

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
    import yaml
    wait(rosgraph.is_master_online, 60)
    scheduler_config = root / 'ros/simulation/src/transcar_sim/config/local_scheduler.yaml'
    offline_config = yaml.safe_load(scheduler_config.read_text(encoding="utf-8"))
    offline_config.update(mqtt_username='', mqtt_password='')
    offline_config_path = logs / 'offline_scheduler.yaml'
    offline_config_path.write_text(yaml.safe_dump(offline_config), encoding="utf-8")
    launch = ['roslaunch', 'transcar_sim', 'local.launch', 'gui:=false', 'offline:=true',
              'sl_linka_port:=18004', 'lio_mode:=idle', 'navigation:=true', 'map_directory:='+str(logs),
              'map_relative_dir:=map', 'state_dir:='+str(logs/'state'), 'log_dir:='+str(logs/'runtime'),
              'scheduler_config:='+str(offline_config_path), 'mpc_solver:='+options.mpc_solver]
    if options.tracking_run:
        launch.extend(('lidar_backend:=cpu', 'mpc_timing:=true', 'sim_max_forward_speed_mps:='+str(options.tracking_speed)))
    if reused_map:
        launch.append('spawn_x:=3.0')
    start('local', launch)
    import rospy
    from std_msgs.msg import String
    from nav_msgs.msg import Odometry, Path as NavPath
    from geometry_msgs.msg import Twist
    from sensor_msgs.msg import JointState
    rospy.init_node('app_workflow_test', disable_signals=True)
    modes, replies, poses, joints, paths = [], [], [], [], []
    statuses = []
    truth, planner_commands, chassis_commands = [], [], []
    nav_status, nav_results = [], []
    from actionlib_msgs.msg import GoalStatus, GoalStatusArray
    from move_base_msgs.msg import MoveBaseActionResult
    rospy.Subscriber('/move_base/status',GoalStatusArray,lambda m: nav_status.append(m))
    rospy.Subscriber('/move_base/result', MoveBaseActionResult, nav_results.append, queue_size=5)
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
    if options.tracking_run:
        rospy.Subscriber('/sim/ground_truth', Odometry, truth.append, queue_size=10)
        rospy.Subscriber('/cmd_control', Twist,
                         lambda msg: planner_commands.append((rospy.get_time(), msg)), queue_size=10)
        rospy.Subscriber('/cmd_vel', Twist,
                         lambda msg: chassis_commands.append((rospy.get_time(), msg)), queue_size=10)
    incoming = rospy.Publisher('/tile_scheduler/mqtt/incoming', String, queue_size=10)
    wait(lambda: incoming.get_num_connections()>0 and modes and modes[-1]=='idle',
         150 if options.tracking_run else 60)
    if not options.tracking_run:
        subprocess.run(['rosrun','tile_scheduler_cpp','heading_goal_check'],check=True)
        record('heading_completion_unit_checks')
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
    if reused_map:
        project, map_id = 'app_test', reused_map
        seed_x, seed_y = 3.2, 0.0
        record('reused_simulation_map', map_id=map_id)
    else:
        command('map/clearLive', dict(projectId='app_test'), 120)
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
    wait(lambda: statuses and statuses[-1].get('radarLocalizationMessage')=='waiting_for_initial_pose',120)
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
    assert rospy.get_param('/move_base/base_local_planner') == 'mpc_local_planner/MpcLocalPlannerROS'
    assert '/cmu/pathFollower' not in __import__('rosnode').get_node_names()
    from sensor_msgs.msg import LaserScan
    scan=rospy.wait_for_message('/scan',LaserScan,timeout=5)
    record('one_carlike_mpc_controller_for_pose_goals',scan_min_m=min(r for r in scan.ranges if math.isfinite(r)))
    if options.tracking_run:
        backend = rospy.get_param('/move_base/MpcLocalPlannerROS/solver/backend')
        assert backend == options.mpc_solver
        record('active_limits',
               mpc_solver=backend,
               mpc_max_velocity_mps=rospy.get_param('/move_base/MpcLocalPlannerROS/robot/simple_car/max_vel_x'),
               controller_frequency_hz=rospy.get_param('/move_base/controller_frequency'),
               chassis_max_velocity_mps=rospy.get_param('/controller/max_forward_speed_mps'))
    from tf.transformations import euler_from_quaternion
    def yaw_of(pose):
        q = pose.orientation
        return euler_from_quaternion([q.x, q.y, q.z, q.w])[2]

    def yaw():
        return yaw_of(poses[-1].pose.pose)

    def begin_tracking():
        if not options.tracking_run:
            return None
        wait(lambda: truth and poses, 10)
        return (len(paths), len(truth), len(planner_commands), len(chassis_commands),
                len(joints), poses[-1], truth[-1])

    def finish_tracking(name, start, x, y, heading):
        if start is None:
            return {}
        path_idx, truth_idx, planner_idx, command_idx, joint_idx, estimated_start, truth_start = start
        path = next((msg for msg in paths[path_idx:] if len(msg.poses) >= 2), None)
        commands = planner_commands[planner_idx:]
        applied = chassis_commands[command_idx:]
        samples = truth[truth_idx:]
        if not path or not commands or not samples:
            return {"tracking_samples": len(samples), "tracking_error": "path, commands, or truth unavailable"}
        p_est = estimated_start.pose.pose
        p_true = truth_start.pose.pose
        angle = yaw_of(p_est) - yaw_of(p_true)
        cos_a, sin_a = math.cos(angle), math.sin(angle)

        def truth_to_map(pose):
            dx = pose.position.x - p_true.position.x
            dy = pose.position.y - p_true.position.y
            return (p_est.position.x + cos_a * dx - sin_a * dy,
                    p_est.position.y + sin_a * dx + cos_a * dy)

        vertices = [(m.pose.position.x, m.pose.position.y) for m in path.poses]
        segments = []
        for (ax, ay), (bx, by) in zip(vertices, vertices[1:]):
            sx, sy = bx - ax, by - ay
            length_sq = sx * sx + sy * sy
            if length_sq > 1e-10:
                segments.append((ax, ay, sx, sy, length_sq))

        def cross_track(px, py):
            errors = []
            for ax, ay, sx, sy, length_sq in segments:
                fraction = min(1, max(0, ((px - ax) * sx + (py - ay) * sy) / length_sq))
                errors.append(math.hypot(px - ax - fraction * sx, py - ay - fraction * sy))
            return min(errors)

        def p95(values):
            return sorted(values)[math.ceil(len(values) * 0.95) - 1] if values else None

        def moving_command_periods(messages):
            return [tb - ta for (ta, a), (tb, b) in zip(messages, messages[1:])
                    if tb > ta and abs(a.linear.x) > 0.025 and abs(b.linear.x) > 0.025]

        planner_periods = moving_command_periods(commands)
        chassis_periods = moving_command_periods(applied)
        trace = []
        previous = truth_start
        for current in samples:
            dt = (current.header.stamp - previous.header.stamp).to_sec()
            a, b = previous.pose.pose.position, current.pose.pose.position
            moving = dt > 0 and math.hypot(b.x - a.x, b.y - a.y) > 0.025 * dt
            pose = current.pose.pose
            px, py = truth_to_map(pose)
            trace.append({
                "time_s": (current.header.stamp - truth_start.header.stamp).to_sec(),
                "x": px, "y": py, "yaw_rad": math.remainder(yaw_of(pose) + angle, 2 * math.pi),
                "cross_track_m": cross_track(px, py) if segments else None, "moving": moving,
            })
            previous = current
        (logs / (name + '_trajectory.json')).write_text(json.dumps({
            "frame": path.header.frame_id,
            "path_reference": "first global plan of this leg",
            "truth_alignment": "initial map-to-Gazebo pose of each leg",
            "start": {"x": p_est.position.x, "y": p_est.position.y, "yaw_rad": yaw_of(p_est)},
            "goal": {"x": x, "y": y, "yaw_rad": heading},
            "global_path_xy": vertices, "ground_truth": trace,
        }), encoding="utf-8")
        errors = [sample["cross_track_m"] for sample in trace[1:]
                  if sample["moving"] and sample["cross_track_m"] is not None]
        rates = [abs(b.angular.z - a.angular.z) / (tb - ta)
                 for (ta, a), (tb, b) in zip(commands, commands[1:])
                 if tb - ta > 0.02 and abs(a.linear.x) > 0.025 and abs(b.linear.x) > 0.025]
        turn_signs = [math.copysign(1, msg.angular.z) for _, msg in commands
                      if abs(msg.linear.x) > 0.025 and abs(msg.angular.z) > 0.08]
        actual_steering_rates = []
        for sample in joints[joint_idx:]:
            velocities = {name: sample.velocity[i] for i, name in enumerate(sample.name)
                         if i < len(sample.velocity)}
            if (abs(velocities.get("rear_left_joint", 0)) > 0.1 or
                    abs(velocities.get("rear_right_joint", 0)) > 0.1):
                if "steering_joint" in velocities:
                    actual_steering_rates.append(abs(velocities["steering_joint"]))
        final_sample = trace[-1]
        return {
            "tracking_samples": len(errors),
            "truth_alignment": "initial map-to-Gazebo pose of each leg",
            "cross_track_rmse_m": math.sqrt(sum(e*e for e in errors) / len(errors)) if errors else None,
            "cross_track_p95_m": p95(errors),
            "estimated_final_error_m": math.hypot(poses[-1].pose.pose.position.x - x,
                                                   poses[-1].pose.pose.position.y - y),
            "estimated_final_yaw_error_deg": math.degrees(abs(math.remainder(yaw() - heading, 2*math.pi))),
            "truth_final_error_m": math.hypot(final_sample["x"] - x, final_sample["y"] - y),
            "truth_final_yaw_error_deg": math.degrees(abs(math.remainder(final_sample["yaw_rad"] - heading, 2*math.pi))),
            "steering_command_rate_p95_rad_s": p95(rates),
            "actual_steering_rate_p95_rad_s": p95(actual_steering_rates),
            "steering_sign_changes": sum(a != b for a, b in zip(turn_signs, turn_signs[1:])),
            "mpc_moving_command_hz": len(planner_periods) / sum(planner_periods) if planner_periods else None,
            "mpc_moving_period_p95_ms": p95([1000 * dt for dt in planner_periods]),
            "chassis_moving_command_hz": len(chassis_periods) / sum(chassis_periods) if chassis_periods else None,
            "chassis_moving_period_p95_ms": p95([1000 * dt for dt in chassis_periods]),
            "chassis_max_speed_mps": max((abs(msg.linear.x) for _, msg in applied), default=0),
        }
    def mark_trial(name, x, y, heading):
        start = begin_tracking()
        return (name, start, x, y, heading) if start else None

    def trial_metrics(trial):
        return finish_tracking(*trial) if trial else {}

    def pose_error(x,y,heading):
        p=poses[-1].pose.pose.position
        return math.hypot(p.x-x,p.y-y), abs(math.remainder(yaw()-heading,2*math.pi))
    def speed():
        msg=joints[-1]
        return max(abs(msg.velocity[msg.name.index(n)])*.25 for n in ('rear_left_joint','rear_right_joint'))
    if options.tracking_run and options.tracking_case != "transport":
        command('control/mode', dict(mode='automatic'))
        heading = 0.0 if reused_map else yaw()
        base = poses[-1].pose.pose.position
        x = 3.65 if reused_map else base.x + 0.55 * math.cos(heading)
        y = 0.0 if reused_map else base.y + 0.55 * math.sin(heading)
        active_trial = mark_trial('elevator_low_speed_goal_in_open_area', x, y, heading)
        prior_results = len(nav_results)
        command('navigation/in_elevator/goal', dict(frameId='map', x=x, y=y, headingDeg=math.degrees(heading)))

        def elevator_reached():
            if len(nav_results) <= prior_results:
                return False
            result = nav_results[-1].status
            assert result.status == GoalStatus.SUCCEEDED, (result.text, pose_error(x, y, heading))
            distance, angle = pose_error(x, y, heading)
            return distance < .12 and angle < .14 and speed() < .025

        wait(elevator_reached, 80)
        metrics = trial_metrics(active_trial)
        assert 0.03 < metrics['chassis_max_speed_mps'] <= 0.101, metrics
        record(active_trial[0], **metrics)
        active_trial = None

    if options.tracking_case != "elevator":
        base=poses[-1].pose.pose.position
        unload = options.tracking_unload_goal or (base.x+4.0, base.y-4.0, 180.)
        goals=[('load','loading',base.x+2.0,base.y-2.0,-90.),
               ('unload','unloading',*unload)]
        if options.tracking_run:
            record('transport_goal_poses',
                   poses={pid: dict(x=x, y=y, heading_deg=h) for pid, _, x, y, h in goals})
        for pid,typ,x,y,h in goals:
            command('point/upsert',dict(projectId=project,mapId=map_id,pointId=pid,type=typ,x=x,y=y,headingDeg=h))
        command('roadNetwork/set',dict(projectId=project,mapId=map_id,points=[dict(x=x,y=y) for x,y in [(-4,-7),(10,-7),(10,4),(-4,4)]]))
        command('task/config',dict(projectId=project,taskId='heading_task',mapId=map_id,
            loadingPointId='load',unloadingPoints=[dict(pointId='unload',repeat=1)],runSpeed=.2))
        for idx,(pid,typ,x,y,h) in enumerate(goals):
            active_trial = mark_trial('transport_pose_goal_'+pid, x, y, math.radians(h))
            if idx:
                wait(lambda: statuses and statuses[-1].get('taskContinueToken'), 20)
                command('task/continue',dict(projectId=project,taskId='heading_task',
                                            requestId='heading-continue',
                                            taskContinueToken=statuses[-1]['taskContinueToken']))
            else:
                command('task/start',dict(projectId=project,taskId='heading_task',requestId='heading-start'))
            deadline=time.monotonic()+180
            while time.monotonic()<deadline:
                distance,angle=pose_error(x,y,math.radians(h))
                state=statuses[-1].get('taskState')
                if nav_status and nav_status[-1].status_list and nav_status[-1].status_list[-1].status==4:
                    raise AssertionError(('navigation aborted',nav_status[-1].status_list[-1].text,pose_error(x,y,math.radians(h))))
                if state == typ:
                    assert distance<.12 and angle<math.radians(6) and speed()<.025, (pid,distance,angle,speed(),state)
                    break
                if state in ('error','paused'): raise AssertionError((state,statuses[-1].get('taskReason')))
                time.sleep(.1)
            else: raise TimeoutError((pid,pose_error(x,y,math.radians(h)),statuses[-1].get('taskState')))
            record('transport_pose_goal_'+pid,position_error_m=distance,yaw_error_deg=math.degrees(angle),
                   wheel_speed_mps=speed(), **trial_metrics(active_trial))
            active_trial = None
        command('task/stop',dict(projectId=project,taskId='heading_task'))
        # Emulate RViz 2D Nav Goal through the same PoseStamped topic, outside task lifecycle.
        from geometry_msgs.msg import PoseStamped
        from std_msgs.msg import Int8
        publisher=rospy.Publisher('/move_base_simple/goal',PoseStamped,queue_size=1)
        stop_pub=rospy.Publisher('/stop',Int8,queue_size=1)
        wait(lambda: publisher.get_num_connections()>0 and stop_pub.get_num_connections()>0)
        command('control/mode',dict(mode='automatic'))
        stop_pub.publish(Int8(data=0))
        x,y,h=base.x+1.,base.y+.5,90.
        g=PoseStamped();g.header.frame_id='map';g.header.stamp=rospy.Time.now()
        g.pose.position.x=x;g.pose.position.y=y;g.pose.orientation.z=math.sin(math.radians(h)/2);g.pose.orientation.w=math.cos(math.radians(h)/2)
        active_trial = mark_trial('rviz_pose_goal_same_controller', x, y, math.radians(h))
        publisher.publish(g)
        wait(lambda: pose_error(x,y,math.radians(h))[0]<.12 and pose_error(x,y,math.radians(h))[1]<math.radians(6) and speed()<.025,180)
        distance,angle=pose_error(x,y,math.radians(h))
        record('rviz_pose_goal_same_controller',position_error_m=distance,yaw_error_deg=math.degrees(angle),
               wheel_speed_mps=speed(), **trial_metrics(active_trial))
        active_trial = None
    idle_client=socket.create_connection(('127.0.0.1',18004),timeout=3)
    idle_client.sendall(b'\xaa')  # deliberately incomplete SL-Link frame
    time.sleep(.3)
    record('sl_link_idle_partial_client_connected')
    from std_srvs.srv import Trigger
    status = rospy.ServiceProxy('/tile_lio_mode_manager/get_status', Trigger)()
    assert status.success and status.message.startswith('relocation:'), status.message
    record('lio_manager_confirms_relocation')
    record('overall', note='original APP protocol parser via ROS transport; no real tablet/cloud control sent')
except Exception as exc:
    if active_trial:
        results.append(dict(test=active_trial[0], passed=False, **trial_metrics(active_trial)))
    results.append(dict(test='overall', passed=False, error=str(exc)))
    (logs/'results.json').write_text(json.dumps(results, indent=2))
    traceback.print_exc()
    raise
finally:
    shutdown_started=time.monotonic()
    for process in reversed(processes):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGINT)
        try:
            process.wait(timeout=12)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGTERM)
    if idle_client: idle_client.close()
    for handle in handles:
        handle.close()
    local_log = logs / 'local.log'
    local_text = local_log.read_text(errors='replace') if local_log.exists() else ''
    if options.tracking_run:
        pattern = (r'acados ms: prepare=[\deE.+-]+ feedback=[\deE.+-]+ cycle=([\deE.+-]+) status=(-?\d+)'
                   if options.mpc_solver == 'acados' else r'Cpu time: ([\deE.+-]+) ms\.')
        values = re.findall(pattern, local_text)
        samples = sorted(float(v[0] if isinstance(v, tuple) else v) for v in values)
        if samples:
            record('mpc_timing', samples=len(samples), median_ms=samples[(len(samples)-1)//2],
                   p95_ms=samples[math.ceil(0.95*len(samples))-1], max_ms=samples[-1],
                   over_50ms=sum(ms > 50 for ms in samples),
                   **({'nonzero_solver_status': sum(v[1] != '0' for v in values)}
                      if options.mpc_solver == 'acados' else {}))
    scheduler_escalated=bool(re.search(r'tile_scheduler_cpp[^\n]*escalating',local_text))
    lio_manager_escalated = bool(re.search(r'tile_lio_mode_manager[^\n]*escalating', local_text))
    record('shutdown', seconds=time.monotonic()-shutdown_started, scheduler_escalated=scheduler_escalated,
           lio_manager_escalated=lio_manager_escalated)
    assert not scheduler_escalated, 'scheduler did not stop on SIGINT'
    assert not lio_manager_escalated, 'Super-LIO manager did not stop on SIGINT'

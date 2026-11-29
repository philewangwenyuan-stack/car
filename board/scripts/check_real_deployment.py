#!/usr/bin/env python3
"""Stationary real-lidar check on a separate ROS master; PLC writes disabled.

Run after sourcing env_real.sh. No navigation goals or chassis commands are sent.
The live point cloud is saved only below logs/deploy; existing maps are untouched.
"""
import json
import os
from pathlib import Path
import time

os.environ['ROS_MASTER_URI'] = 'http://127.0.0.1:11321'
os.environ['ROS_IP'] = '127.0.0.1'
os.environ.pop('ROS_HOSTNAME', None)
import roslaunch
import rospy
import tf2_ros
from livox_ros_driver2.msg import CustomMsg
from nav_msgs.msg import OccupancyGrid, Odometry
from sensor_msgs.msg import Imu, LaserScan
from std_srvs.srv import Trigger
from super_lio.srv import GetMap, SetMap
import yaml
from project_paths import SCHEDULER

root = Path(__file__).resolve().parents[1]
output = root / 'logs/deploy' / time.strftime('stationary_%Y%m%d_%H%M%S')
output.mkdir(parents=True)
override = output / 'scheduler.yaml'
override.write_text(yaml.safe_dump({
    'chassis_modbus_tcp_enabled': False,
    'mqtt_traffic_log_enabled': False,
    'mqtt_username': '',
    'mqtt_password': '',
}))
uuid = roslaunch.rlutil.get_or_generate_uuid(None, False)
roslaunch.configure_logging(uuid)
launch_file = str(SCHEDULER / 'launch/real_robot.launch')
args = ['offline:=true', 'lio_mode:=mapping',
        'navigation:=true', 'override_config:=' + str(override),
        'state_dir:=' + str(output / 'state'), 'log_dir:=' + str(output),
        'map_dir:=' + str(output), 'map_name:=stationary']
mount = yaml.safe_load((SCHEDULER / 'config/rk3588_lio.yaml').read_text())['lio']['extrinsic']
args.extend(key + ':=' + str(value) for key, value in mount.items() if key.startswith('base_to_laser_'))
launch = roslaunch.parent.ROSLaunchParent(uuid, [(launch_file, args)], port=11321)
results = {'output': str(output), 'plc_writes_enabled': False, 'mount': mount}
counts = {}
last = {}


def receive(msg, topic):
    counts[topic] = counts.get(topic, 0) + 1
    last[topic] = msg


def wait_for(predicate, timeout, label):
    end = time.monotonic() + timeout
    while time.monotonic() < end and not rospy.is_shutdown():
        if predicate():
            print('PASS: ' + label, flush=True)
            return
        time.sleep(0.2)
    raise RuntimeError('Timeout: ' + label)


try:
    launch.start()
    rospy.init_node('deployment_stationary_check', anonymous=True)
    assert rospy.get_param('/tile_scheduler_cpp/chassis_modbus_tcp_enabled') is False
    assert rospy.get_param('/tile_scheduler_cpp/mqtt_use_ros_transport') is True
    assert rospy.get_param('/use_sim_time') is False
    tf_buffer = tf2_ros.Buffer()
    tf_listener = tf2_ros.TransformListener(tf_buffer)
    subscribers = [rospy.Subscriber(topic, cls, receive, topic, queue_size=5)
                   for topic, cls in [('/livox/lidar', CustomMsg), ('/livox/imu', Imu),
                                      ('/lio/odom', Odometry), ('/scan', LaserScan),
                                      ('/map', OccupancyGrid)]]
    wait_for(lambda: all(counts.get(t, 0) >= 5 for t in
                        ('/livox/lidar', '/livox/imu', '/lio/odom', '/scan')),
             60, 'real lidar, IMU, LIO odometry and scan')
    time.sleep(5)
    results['lidar_points'] = last['/livox/lidar'].point_num
    results['odom_frame'] = last['/lio/odom'].header.frame_id
    results['base_frame'] = last['/lio/odom'].child_frame_id
    assert (results['odom_frame'], results['base_frame']) == ('odom', 'base_link')
    lio_stamp = last['/lio/odom'].header.stamp
    for target, source in (('map', 'odom'), ('odom', 'base_link'), ('base_link', 'base_laser_link')):
        tf_buffer.lookup_transform(target, source, lio_stamp, rospy.Duration(5))
    assert rospy.get_param('/lio/wheel/enabled') is False
    results['tf_chain_available'] = True
    rospy.wait_for_service('/move_base/make_plan', timeout=30)
    assert rospy.get_param('/move_base/base_local_planner') == 'mpc_local_planner/MpcLocalPlannerROS'
    results['navigation_plugins_loaded'] = True
    rospy.wait_for_service('/lio/get_3dmap', timeout=10)
    saved = rospy.ServiceProxy('/lio/get_3dmap', GetMap)(0, False, str(output), 'stationary')
    assert saved.success, 'map saving rejected'
    assert (output / 'loc_stationary.pcd').is_file()
    assert (output / 'plan_stationary.pcd').is_file()
    results['map_save'] = True
    print('PASS: stationary PCD save', flush=True)
    # Exercise the same mode manager and map services used by the APP.
    rospy.wait_for_service('/tile_lio_mode_manager/enter_localization', timeout=10)
    switched = rospy.ServiceProxy('/tile_lio_mode_manager/enter_localization', Trigger)()
    assert switched.success, switched.message
    rospy.wait_for_service('/lio/set_loc_map', timeout=30)
    loaded = rospy.ServiceProxy('/lio/set_loc_map', SetMap)(str(output), 'stationary', False)
    assert loaded.success, loaded.message
    rospy.wait_for_service('/pcd2pgm/get_pgm', timeout=20)
    grid = rospy.ServiceProxy('/pcd2pgm/get_pgm', SetMap)(str(output), 'stationary', False)
    assert grid.success, grid.message
    results['map_reload'] = True
    wait_for(lambda: '/map' in last and last['/map'].info.width > 0,
             15, 'loaded occupancy grid')
    results['message_counts'] = counts
    results['passed'] = True
except Exception as error:
    results['passed'] = False
    results['error'] = str(error)
    raise
finally:
    launch.shutdown()
    (output / 'results.json').write_text(json.dumps(results, indent=2) + '\n')
    print(json.dumps(results, indent=2), flush=True)

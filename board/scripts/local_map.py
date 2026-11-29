#!/usr/bin/env python3
"""Save/load the original LIO maps; seed is supplied by the operator, never truth."""
import argparse
import math
import os
from pathlib import Path
import re
import time
from sim_scenes import local_profile

p = argparse.ArgumentParser()
p.add_argument('operation', choices=['save', 'prepare-navigation'])
p.add_argument('--map-name', default='map')
p.add_argument('--master-port', type=int, default=11311)
p.add_argument('--x', type=float, default=0.)
p.add_argument('--y', type=float, default=0.)
p.add_argument('--yaw-deg', type=float, default=0.)
a = p.parse_args()
if not re.fullmatch(r'[A-Za-z0-9_-]+', a.map_name):
    p.error('invalid map name')
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:'+str(a.master_port), ROS_IP='127.0.0.1')
os.environ.pop('ROS_HOSTNAME', None)
import rospy
from super_lio.srv import GetMap, SetMap
rospy.init_node('local_map_tool', anonymous=True)
root = Path(__file__).resolve().parents[1]
scene = rospy.get_param('/transcar/sim_scene', 'single_floor')
maps = root/'maps'/local_profile(scene)
if a.operation == 'save':
    maps.mkdir(parents=True, exist_ok=True)
    rospy.wait_for_service('/lio/get_3dmap', timeout=45)
    reply = rospy.ServiceProxy('/lio/get_3dmap', GetMap)(
        cmd_id=0, enable_filter=False, map_dir=str(maps), map_name=a.map_name)
    if not reply.success:
        raise SystemExit('map save failed: '+str(reply))
    print('Saved:', maps/('plan_'+a.map_name+'.pcd'), maps/('loc_'+a.map_name+'.pcd'))
else:
    from geometry_msgs.msg import PoseWithCovarianceStamped
    from nav_msgs.msg import Odometry, OccupancyGrid
    import actionlib
    from move_base_msgs.msg import MoveBaseAction
    for service in ('/lio/set_loc_map', '/pcd2pgm/get_pgm'):
        rospy.wait_for_service(service, timeout=60)
        reply = rospy.ServiceProxy(service, SetMap)(
            map_path=str(maps), map_name=a.map_name, create_dir=False)
        if not reply.success:
            raise SystemExit(service+' failed: '+str(reply))
    pub = rospy.Publisher('/initialpose', PoseWithCovarianceStamped, queue_size=1, latch=True)
    deadline = time.monotonic()+20
    while not pub.get_num_connections():
        if time.monotonic()>deadline:
            raise SystemExit('initialpose subscriber not ready')
        time.sleep(.1)
    pose = PoseWithCovarianceStamped()
    pose.header.frame_id = 'map'
    pose.header.stamp = rospy.Time.now()
    pose.pose.pose.position.x, pose.pose.pose.position.y = a.x, a.y
    pose.pose.pose.orientation.z = math.sin(math.radians(a.yaw_deg)/2)
    pose.pose.pose.orientation.w = math.cos(math.radians(a.yaw_deg)/2)
    pub.publish(pose)
    rospy.wait_for_message('/lio/robo/odom', Odometry, timeout=90)
    rospy.wait_for_message('/map', OccupancyGrid, timeout=30)
    client = actionlib.SimpleActionClient('/move_base', MoveBaseAction)
    if not client.wait_for_server(rospy.Duration(60)):
        raise SystemExit('move_base not ready')
    rospy.wait_for_service('/move_base/make_plan', timeout=30)
    print('Localization, map and navigation ready; APP may send a goal.')

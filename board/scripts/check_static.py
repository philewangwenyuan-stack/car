#!/usr/bin/env python3
import ast
import hashlib
import xml.etree.ElementTree as ET
import yaml
from project_paths import NAVIGATION_WORKSPACE, ROOT, SCHEDULER, SIMULATION, SUPER_LIO

paths=list((SIMULATION).rglob('*.launch'))+list((SIMULATION).rglob('*.sdf'))+list((SIMULATION).rglob('*.world'))
paths += [SCHEDULER / 'launch'/f for f in ('scheduler_cpp.launch','tile_3d_lio.launch')]
for p in paths:ET.parse(p)
for p in list((ROOT / "scripts").glob('*.py'))+list((SIMULATION).rglob('*.py')):ast.parse(p.read_text(encoding="utf-8"))
v=yaml.safe_load((SIMULATION / 'config/vehicle.yaml').read_text(encoding="utf-8"))['vehicle']
assert (v['wheelbase'],v['rear_track'],v['wheel_radius'],v['front_overhang'])==(1.2,.8,.25,.45)
assert abs(v['lidar_x']-(v['wheelbase']+v['front_overhang']))<1e-9
controller=(NAVIGATION_WORKSPACE / 'src/2dnavigation/mpc_d_cbf/local_planner/src/controller.cpp').read_text(encoding="utf-8")
assert 'modbus_' not in controller and '192.168.6.6' not in controller
assert 'pubChassisCommand.publish(cmd_vel)' in controller
s=(SCHEDULER / 'src/chassis_controller.cpp').read_text(encoding="utf-8")
assert 'modbus_port_ != 1502' in s and 'emergency_stop_latched_.load()' in s
plugin=(SIMULATION / 'src/vehicle_plugin.cpp').read_text(encoding="utf-8")
assert 'sendTransform' not in plugin and '/sim/ground_truth' in plugin
assert 'offset_time' in plugin and 'GetIntersection' in plugin
# Message payload compatibility: old embedded and driver2 schemas have the same MD5.
msgdir=NAVIGATION_WORKSPACE / 'src/livox_ros_driver2/msg'
def lines(path):
 return '\n'.join(' '.join(l.split('#')[0].split()) for l in path.read_text(encoding="utf-8").splitlines() if l.split('#')[0].strip())
point_md5=hashlib.md5(lines(msgdir/'CustomPoint.msg').encode()).hexdigest()
custom=lines(msgdir/'CustomMsg.msg').replace('std_msgs/Header','2176decaecbce78abc3b96ef049fabed').replace('CustomPoint[]',point_md5)
md5=hashlib.md5(custom.encode()).hexdigest()
old=(SUPER_LIO / '3rdparty/livox_ros_driver/CustomMsg.h').read_text(encoding="utf-8")
assert md5 in old, (md5,'payload differs: adapter required')
print('PASS: XML/Python syntax, measured geometry, removed direct navigation PLC, simulation guards, independent truth, Livox payload MD5='+md5)
print('NOT CHECKED BY THIS STATIC SCRIPT: C++ and runtime results are recorded separately in build/smoke/navigation logs')

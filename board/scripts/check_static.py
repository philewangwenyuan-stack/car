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
assert (v['wheelbase'], v['rear_track'], v['wheel_radius']) == (1.2, .8, .25)
assert (round(v['wheelbase'] + v['front_overhang'], 6), v['rear_overhang'], v['body_width']) == (1.57, .65, 1.11)

for model_name in ('vehicle.sdf', 'vehicle_gpu.sdf'):
    model = ET.parse(SIMULATION / 'models' / model_name).find('model')
    for wheel, x, y in (('rear_left', 0, v['rear_track'] / 2),
                        ('rear_right', 0, -v['rear_track'] / 2),
                        ('front', v['wheelbase'], 0)):
        link = model.find(f"link[@name='{wheel}']")
        assert list(map(float, link.findtext('pose').split()[:3])) == [x, y, v['wheel_radius']]
        tire = link.find('collision/geometry/cylinder')
        assert float(tire.findtext('radius')) == v['wheel_radius']
        assert float(tire.findtext('length')) == v['tire_width']
    assert model.findtext("joint[@name='rear_left_joint']/parent") == 'body'
    assert model.findtext("joint[@name='rear_right_joint']/parent") == 'body'
    assert model.findtext("joint[@name='front_roll_joint']/parent") == 'knuckle'
    steer = model.find("joint[@name='steering_joint']")
    assert steer.findtext('child') == 'knuckle' and steer.findtext('axis/xyz') == '0 0 1'
    assert float(steer.findtext('axis/limit/upper')) == v['max_steering']
    assert float(steer.findtext('axis/limit/lower')) == -v['max_steering']

def read_yaml(path):
    return yaml.safe_load(path.read_text(encoding="utf-8"))

carlike = NAVIGATION_WORKSPACE / 'src/2dnavigation/teb_local_planner_tutorials/cfg/carlike'
footprint = [[1.57, -.555], [-.65, -.555], [-.65, .555], [1.57, .555]]
assert read_yaml(carlike / 'costmap_common_params.yaml')['footprint'] == footprint
for file_name, planner in [('mpc_local_planner_params.yaml', 'MpcLocalPlannerROS'),
                           ('teb_local_planner_params.yaml', 'TebLocalPlannerROS')]:
    assert read_yaml(carlike / file_name)[planner]['footprint_model']['vertices'] == footprint
sim_geometry = read_yaml(SIMULATION / 'config/geometry.yaml')['move_base']
assert sim_geometry['MpcLocalPlannerROS']['footprint_model']['vertices'] == footprint
for name in ('global_costmap', 'local_costmap'):
    assert sim_geometry[name]['footprint'] == footprint

mount = [1.54, 0.0, .247, 0.0, 0.0, 0.0]
axes = ('x', 'y', 'z', 'roll', 'pitch', 'yaw')
real_calibration = read_yaml(SCHEDULER / 'config/rk3588_lio.yaml')['lio']['extrinsic']
real_launch = ET.parse(SCHEDULER / 'launch/real_robot.launch')
assert float(real_launch.find("./arg[@name='controller_frequency']").get('default')) == 20.0
assert real_launch.find("./arg[@name='mpc_solver']").get('default') == 'acados'
for name in ('local.launch', 'runtime.launch'):
    sim_launch = ET.parse(SIMULATION / 'launch' / name)
    assert sim_launch.find("./arg[@name='mpc_solver']").get('default') == 'acados'
    assert sim_launch.find("./arg[@name='lidar_backend']").get('default') == 'cpu'
    assert any(arg.get('value') == '$(arg mpc_solver)'
               for arg in sim_launch.findall(".//include/arg[@name='mpc_solver']"))
gazebo = sim_launch.find(".//include[@file='$(find gazebo_ros)/launch/empty_world.launch']")
assert gazebo.find("./arg[@name='server_required']").get('value') == 'true'
assert real_launch.find("./arg[@name='carlike_maneuvers']").get('default') == 'true'
assert float(real_launch.find("./arg[@name='wheel_radius']").get('default')) == v['wheel_radius']
real_planner = real_launch.find("./group/include[@unless]/arg[@name='wheel_feedback_topic']")
assert real_planner.get('value') == '/chassis/navigation_wheels'
carlike_launch = ET.parse(carlike.parents[1] / 'launch/robot_carlike_drive.launch')
assert float(carlike_launch.find("./arg[@name='controller_frequency']").get('default')) == 20.0
assert read_yaml(SCHEDULER / 'config/scheduler_cpp.yaml')['chassis_modbus_tcp_poll_hz'] == 20.0
bridge_launch = ET.parse(NAVIGATION_WORKSPACE / 'src/2dnavigation/mpc_d_cbf/local_planner/launch/local_planner.launch')
assert bridge_launch.find("./node[@name='controller']/param[@name='pubSkipNum']").get('value') == '4'
assert [real_calibration['base_to_laser_' + axis] for axis in axes] == mount
assert [float(real_launch.find(f"./arg[@name='base_to_laser_{axis}']").get('default'))
        for axis in axes] == mount
assert read_yaml(SIMULATION / 'config/sim_lio.yaml')['lio']['extrinsic']['odom_robo'] == mount
sim_tf = ET.parse(SIMULATION / 'launch/geometry.launch').find("./node[@name='sensor_to_base']").get('args').split()
assert sim_tf[-2:] == ['base_laser_link', 'base_link']
assert [float(value) for value in sim_tf[:6]] == [-value for value in mount]
assert [v['lidar_x'], v['lidar_z']] == [mount[0], mount[2]]
for model_name in ('vehicle.sdf', 'vehicle_gpu.sdf'):
    body = ET.parse(SIMULATION / 'models' / model_name).find("./model/link[@name='body']")
    assert float(body.findtext('pose').split()[0]) == .46
    assert [float(value) for value in body.findtext('./collision/geometry/box/size').split()[:2]] == [2.22, 1.11]
    sensor = body.find('./sensor/pose')
    if sensor is not None:
        body_xyz = [float(value) for value in body.findtext('pose').split()[:3]]
        sensor_xyz = [float(value) for value in sensor.text.split()[:3]]
        assert [round(a + b, 6) for a, b in zip(body_xyz, sensor_xyz)] == mount[:3]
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

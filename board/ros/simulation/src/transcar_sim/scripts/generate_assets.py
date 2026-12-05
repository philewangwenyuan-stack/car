#!/usr/bin/env python3
"""Regenerate simulator model and planning geometry from the single parameter file."""
from pathlib import Path
from math import radians
import yaml
root = Path(__file__).resolve().parents[1]
v = yaml.safe_load((root/'config/vehicle.yaml').read_text())['vehicle']
L,T,R = v['wheelbase'],v['rear_track'],v['wheel_radius']
tire_width = v['tire_width']
front,rear,width = round(L + v['front_overhang'], 6),v['rear_overhang'],v['body_width']
def link(name, xyz, mass, shape, inertia):
    return f'''<link name="{name}"><pose>{xyz} 0 0 0</pose><inertial><mass>{mass}</mass><inertia><ixx>{inertia}</ixx><iyy>{inertia}</iyy><izz>{inertia}</izz></inertia></inertial><collision name="collision"><geometry>{shape}</geometry><surface><friction><ode><mu>1</mu><mu2>1</mu2></ode></friction></surface></collision><visual name="visual"><geometry>{shape}</geometry></visual></link>'''
body_length = round(front + rear, 6)
body_cx = round((front - rear) / 2, 6)
bodyshape=f'<box><size>{body_length} {width} {v["body_height"]}</size></box>'
body=link('body',f'{body_cx} 0 {R+v["body_height"]/2}',v['mass'],bodyshape,30)
# Visual markers are illustrative, not additional measured geometry.
body_cz=R+v['body_height']/2
def visual(name,x,y,z,geometry,color,yaw=0):
    return f'<visual name="{name}"><pose>{x-body_cx} {y} {z-body_cz} 0 0 {yaw}</pose><geometry>{geometry}</geometry><material><ambient>{color} 1</ambient><diffuse>{color} 1</diffuse></material></visual>'
markers=visual('lidar_front',v['lidar_x'],0,v['lidar_z'],'<cylinder><radius>.045</radius><length>.06</length></cylinder>','0 0.9 0.9')
# Put the green strip above the body and behind the sensor's forward scan.
markers+=visual('nose',front-.06,0,body_cz+v['body_height']/2+.01,
               '<box><size>.05 .9 .02</size></box>','0.1 0.9 0.2')
markers+=visual('tail',-rear,0,body_cz,'<box><size>.025 .9 .12</size></box>','0.9 0.1 0.1')
markers+=visual('rear_axle',0,0,R,f'<box><size>.08 {T} .08</size></box>','0.16 0.19 0.21')
for name,x,y,length,yaw in [('forward_shaft',.6,0,.6,0),('forward_left',.83,.105,.3,-.785398),('forward_right',.83,-.105,.3,.785398)]:
    markers+=visual(name,x,y,R+v['body_height']+.015,f'<box><size>{length} .055 .025</size></box>','0.1 0.9 0.2',yaw)
body=body.replace('</link>',markers+'</link>')
# Model frame is at the rear axle ground projection; body pose is not model origin.
wheels=''
for name,x,y in [('rear_left',0,T/2),('rear_right',0,-T/2),('front',L,0)]:
    # Cylinder local Z is along the wheel's rolling axis.
    tire=f'<cylinder><radius>{R}</radius><length>{tire_width}</length></cylinder>'
    hub_color='1 .45 0' if name=='front' else '.34 .39 .45'
    wheels+=f'''<link name="{name}"><pose>{x} {y} {R} 1.57079632679 0 0</pose>
<inertial><mass>5</mass><inertia><ixx>.1</ixx><iyy>.1</iyy><izz>.1</izz></inertia></inertial>
<collision name="wheel"><geometry>{tire}</geometry><surface><friction><ode><mu>1</mu><mu2>1</mu2></ode></friction></surface></collision>
<visual name="tire"><geometry>{tire}</geometry><material><ambient>.08 .08 .08 1</ambient><diffuse>.08 .08 .08 1</diffuse></material></visual>
<visual name="hub"><geometry><cylinder><radius>{R * .48}</radius><length>{tire_width + .012}</length></cylinder></geometry><material><ambient>{hub_color} 1</ambient><diffuse>{hub_color} 1</diffuse></material></visual>
</link>'''
    parent='knuckle' if name=='front' else 'body' 
    jointname='front_roll_joint' if name=='front' else name+'_joint'
    axis = '<xyz>0 0 -1</xyz>' if name=='front' else '<xyz expressed_in="__model__">0 1 0</xyz>'
    wheels+=f'<joint name="{jointname}" type="revolute"><parent>{parent}</parent><child>{name}</child><axis>{axis}<limit><lower>-1e16</lower><upper>1e16</upper><effort>200</effort><velocity>30</velocity></limit><dynamics><damping>.1</damping></dynamics></axis></joint>'
knuckle=f'''<link name="knuckle"><pose>{L} 0 {R} 0 0 0</pose><inertial><mass>1</mass><inertia><ixx>.01</ixx><iyy>.01</iyy><izz>.01</izz></inertia></inertial>
<visual name="steering_pivot"><pose>0 0 {R} 0 0 0</pose><geometry><cylinder><radius>.055</radius><length>.14</length></cylinder></geometry><material><ambient>1 .45 0 1</ambient><diffuse>1 .45 0 1</diffuse></material></visual>
</link><joint name="steering_joint" type="revolute"><parent>body</parent><child>knuckle</child><axis><xyz>0 0 1</xyz><limit><lower>-{v['max_steering']}</lower><upper>{v['max_steering']}</upper><effort>150</effort><velocity>1</velocity></limit></axis></joint>'''
def write_vehicle(filename, chassis, vehicle_plugin_settings=''):
    (root/'models'/filename).write_text(
        f'<sdf version="1.7"><model name="transcar">{chassis}{knuckle}{wheels}'
        f'<plugin name="transcar_vehicle" filename="libtranscar_vehicle.so">{vehicle_plugin_settings}</plugin>'
        '</model></sdf>')

write_vehicle('vehicle.sdf', body)
gpu = v['lidar_gpu']
half_fov = radians(v['lidar_hfov']) / 2
gpu_sensor = f'''
<sensor name="livox_gpu" type="gpu_ray">
  <pose>{v['lidar_x']-body_cx} 0 {v['lidar_z']-body_cz} 0 0 0</pose>
  <always_on>true</always_on>
  <update_rate>{gpu['scan_hz']}</update_rate>
  <visualize>false</visualize>
  <ray>
    <scan>
      <horizontal>
        <samples>{gpu['horizontal_samples']}</samples><resolution>1</resolution>
        <min_angle>{-half_fov}</min_angle><max_angle>{half_fov}</max_angle>
      </horizontal>
      <vertical>
        <samples>{gpu['vertical_samples']}</samples><resolution>1</resolution>
        <min_angle>{radians(-7)}</min_angle><max_angle>{radians(52)}</max_angle>
      </vertical>
    </scan>
    <range><min>0.3</min><max>60</max><resolution>0.01</resolution></range>
  </ray>
  <plugin name="transcar_gpu_lidar" filename="libtranscar_gpu_lidar.so">
    <scans_per_message>{gpu['scans_per_message']}</scans_per_message>
  </plugin>
</sensor>
'''
write_vehicle('vehicle_gpu.sdf', body.replace('</link>', gpu_sensor + '</link>'),
              '<cpu_lidar>false</cpu_lidar>')
footprint=[[front,-width/2],[-rear,-width/2],[-rear,width/2],[front,width/2]]
config = {
    'cmu': {'localPlanner': {'vehicleLength': 2 * max(front, rear),
                             'vehicleWidth': width, 'sensorOffsetX': 0., 'sensorOffsetY': 0.}},
    'move_base': {
        'global_costmap': {'footprint': footprint},
        'local_costmap': {'footprint': footprint},
        'MpcLocalPlannerROS': {
            'robot': {'simple_car': {'wheelbase': L}},
            'footprint_model': {'type': 'polygon', 'vertices': footprint},
        },
    },
}
(root/'config/geometry.yaml').write_text(yaml.safe_dump(config))
(root/'config/sim_lio.yaml').write_text(yaml.safe_dump({'lio':{'scan_min_z':max(-.1,.1-v['lidar_z']),'extrinsic':{'lidar_imu':[0.,0.,0.,1.,0.,0.,0.,1.,0.,0.,0.,1.], 'odom_robo':[v['lidar_x'],0.,v['lidar_z'],0.,0.,0.]},'sensor':{'gravity_norm':v['gravity'],'blind':.3},'hash_map':{'hash_capacity':2000000}}}))
(root/'launch/geometry.launch').write_text(f'''<launch><rosparam command="load" file="$(find transcar_sim)/config/vehicle.yaml"/><node pkg="tf2_ros" type="static_transform_publisher" name="sensor_to_base" args="{-v['lidar_x']} 0 {-v['lidar_z']} 0 0 0 base_laser_link base_link"/></launch>''')
world='''<sdf version="1.7"><world name="single_floor"><gravity>0 0 -GRAVITY</gravity><physics type="ode"><max_step_size>0.001</max_step_size><real_time_update_rate>1000</real_time_update_rate></physics><include><uri>model://sun</uri></include><model name="ground"><static>true</static><link name="floor"><collision name="collision"><geometry><plane><normal>0 0 1</normal><size>60 40</size></plane></geometry></collision><visual name="visual"><geometry><plane><normal>0 0 1</normal><size>60 40</size></plane></geometry></visual></link></model>'''.replace('GRAVITY',str(v['gravity']))
for name,x,y,sx,sy in [('north',0,10,40,.2),('south',0,-10,40,.2),('east',20,0,.2,20),('west',-20,0,.2,20),('obstacle',7,1,1,2),('partition',12,-4,.2,5)]:
    world+=f'<model name="{name}"><static>true</static><pose>{x} {y} 1 0 0 0</pose>{link("wall","0 0 0",1,f"<box><size>{sx} {sy} 2</size></box>",1)}</model>'
(root/'worlds/single_floor.world').write_text(world+'</world></sdf>')

#!/usr/bin/env python3
"""Unified sim/real entry; run after sourcing the three freshly built workspaces."""
import argparse
import ipaddress
import os
from pathlib import Path
import shutil
import subprocess
import sys
from sim_scenes import add_scene_arguments, resolve_spawn_floor
from project_paths import SIMULATION

p=argparse.ArgumentParser()
p.add_argument('--mode',choices=['sim','real'],default='sim')
p.add_argument('--role',choices=['robot','simulator'],required=True)
p.add_argument('--plc-host',required=True,help='explicit simulator IPv4 in sim; actual PLC IPv4 in real')
p.add_argument('--master',default='192.168.8.192')
p.add_argument('--ros-ip',required=True,help='this host address reachable from the other ROS host')
p.add_argument('--lio-mode',choices=['idle','mapping','relocation'],default='idle')
p.add_argument('--map-dir',help='absolute map directory on the robot host')
p.add_argument('--map-name',default='map')
add_scene_arguments(p, 'single_floor')
p.add_argument('--navigation',action='store_true')
p.add_argument('--offline',action='store_true',help='local MQTT ROS transport; no external broker, elevator HTTP or file server')
p.add_argument('--state-dir')
p.add_argument('--log-dir')
p.add_argument('--headless',action='store_true')
p.add_argument('--lidar-backend', choices=['gpu_ray', 'cpu'], default='gpu_ray')
p.add_argument('--calibration',help='real mode requires an explicit checked LIO calibration YAML')
p.add_argument('--dry-run',action='store_true')
a=p.parse_args()
for value in (a.plc_host,a.master,a.ros_ip): ipaddress.IPv4Address(value)
if a.mode=='sim' and a.plc_host=='192.168.6.6': p.error('sim refuses the real PLC address')
if a.mode=='real' and a.role!='robot': p.error('real mode has no simulator role')
if a.mode=='real' and not a.calibration: p.error('real mode requires --calibration; sensor mount is still provisional')
spawn_floor = resolve_spawn_floor(p, a)
if a.mode == 'real' and spawn_floor != 1: p.error('spawn floor selection requires simulation mode')
if a.navigation and a.lio_mode=='mapping': p.error('navigation requires idle or relocation mode')
calibration=Path(a.calibration).resolve() if a.calibration else SIMULATION / 'config/sim_lio.yaml'
if not calibration.is_file():p.error('calibration does not exist')
command=['roslaunch','transcar_sim','runtime.launch','mode:='+a.mode,'role:='+a.role,'plc_host:='+a.plc_host,
         'scene:='+a.scene,'spawn_floor:='+str(spawn_floor),'lio_mode:='+a.lio_mode,'map_name:='+a.map_name,'navigation:='+str(a.navigation).lower(),
         'lidar_backend:='+a.lidar_backend,
         'gui:='+str(not a.headless).lower(),'calibration_file:='+str(calibration)]
if a.map_dir:
 import rospkg
 directory=Path(a.map_dir).resolve()
 relative=os.path.relpath(directory,rospkg.RosPack().get_path('super_lio'))
 command += ['map_directory:='+str(directory),'map_relative_dir:='+relative]
command += ['offline:='+str(a.offline).lower()]
if a.state_dir:command.append('state_dir:='+str(Path(a.state_dir).resolve()))
if a.log_dir:command.append('log_dir:='+str(Path(a.log_dir).resolve()))
env=os.environ.copy();env['ROS_MASTER_URI']='http://'+a.master+':11311';env['ROS_IP']=a.ros_ip;env.pop('ROS_HOSTNAME',None)
print('ROS_MASTER_URI='+env['ROS_MASTER_URI']);print('ROS_IP='+env['ROS_IP']);print(' '.join(command),flush=True)
if a.dry_run:sys.exit(0)
if not shutil.which('roslaunch'):sys.exit('ROS Noetic not installed/sourced: see docs/SIMULATION.md')
os.execvpe(command[0],command,env)

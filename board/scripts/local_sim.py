#!/usr/bin/env python3
"""All ROS nodes and Gazebo in WSL; only MQTT leaves the host."""
import argparse
import os
from pathlib import Path
import re
import socket
from sim_scenes import add_scene_arguments, local_profile, resolve_spawn_floor
from project_paths import SIMULATION, SUPER_LIO

root = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser()
p.add_argument('stage', nargs='?', default='app', choices=['app', 'mapping', 'navigation'],
               help='default app: wait for APP mapping/localization commands')
p.add_argument('--map-name', default='map')
add_scene_arguments(p, None)
p.add_argument('--headless', action='store_true')
p.add_argument('--lidar-backend', choices=['gpu_ray', 'cpu'], default='gpu_ray',
               help='GPU by default (requires Gazebo OpenGL); select cpu for display-free headless use')
p.add_argument('--offline', action='store_true', help='ROS test transport instead of MQTT')
p.add_argument('--mpc-solver', choices=['acados', 'ipopt'], default='acados',
               help='MPC solver (default: acados)')
p.add_argument('--scheduler-config', default=str(SIMULATION / 'config/local_scheduler.yaml'))
p.add_argument('--dry-run', action='store_true')
a = p.parse_args()
if a.scene is None:
    a.scene = 'hnlbzf' if a.stage == 'app' and not a.offline else 'two_floor'
if not re.fullmatch(r'[A-Za-z0-9_-]+', a.map_name):
    p.error('map name must contain only letters, digits, underscore or hyphen')
spawn_floor = resolve_spawn_floor(p, a)
profile = local_profile(a.scene)
maps = root/'maps'/profile
state_dir = root/'runtime'/profile/'state'
log_dir = root/'logs'/profile/'runtime'
config = Path(a.scheduler_config).resolve()
if not config.is_file():
    p.error('scheduler configuration does not exist')
if a.stage == 'navigation':
    for prefix in ('loc_', 'plan_'):
        if not (maps/(prefix+a.map_name+'.pcd')).is_file():
            p.error('missing saved map: '+str(maps/(prefix+a.map_name+'.pcd')))
env = os.environ.copy()
env.update(ROS_MASTER_URI='http://127.0.0.1:11311', ROS_IP='127.0.0.1',
           GAZEBO_MASTER_URI='http://127.0.0.1:11345', GAZEBO_MODEL_DATABASE_URI='')
env.pop('ROS_HOSTNAME', None)
if (a.lidar_backend == 'gpu_ray' and 'TRANSCAR_GAZEBO_SERVER_DISPLAY' not in env
        and Path('/mnt/wslg/.X11-unix/X0').is_socket()):
    # Gazebo renders the GPU sensor on WSLg even if this shell uses SSH X11 forwarding.
    env['TRANSCAR_GAZEBO_SERVER_DISPLAY'] = ':0'
    env.setdefault('TRANSCAR_GAZEBO_SERVER_XAUTHORITY', '/dev/null')
    env.setdefault('TRANSCAR_GAZEBO_SERVER_LIBGL_ALWAYS_INDIRECT', '0')
command = ['roslaunch', 'transcar_sim', 'local.launch',
           'scene:='+a.scene, 'spawn_floor:='+str(spawn_floor),
           'lidar_backend:='+a.lidar_backend,
           'gui:='+str(not a.headless).lower(), 'offline:='+str(a.offline).lower(),
           'lio_mode:='+('idle' if a.stage == 'app' else 'mapping' if a.stage == 'mapping' else 'relocation'),
           'navigation:='+str(a.stage in ('app', 'navigation')).lower(),
           'mpc_solver:='+a.mpc_solver,
           'map_name:='+a.map_name, 'map_directory:='+str(maps),
           'map_relative_dir:='+Path(os.path.relpath(maps, SUPER_LIO)).as_posix(),
           'scheduler_config:='+str(config),
           'state_dir:='+str(state_dir),
           'log_dir:='+str(log_dir)]
print('WSL local ROS: '+env['ROS_MASTER_URI'], flush=True)
print(' '.join(command), flush=True)
if not a.dry_run:
    import fcntl

    runtime = root/'runtime'
    runtime.mkdir(exist_ok=True)
    lock = (runtime/'local_sim.lock').open('a')
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        p.exit(1, '本项目的仿真已在运行。请使用现有窗口，或先在原终端按 Ctrl+C。\n')
    os.set_inheritable(lock.fileno(), True)
    for port, service in ((1502, '模拟 PLC'), (11345, 'Gazebo')):
        with socket.socket() as probe:
            probe.settimeout(0.3)
            if probe.connect_ex(('127.0.0.1', port)) == 0:
                p.exit(1, f'{service} 端口 {port} 已被占用，请先检查已有实例。\n')
    for directory in (maps, state_dir, log_dir):
        directory.mkdir(parents=True, exist_ok=True)
    os.execvpe(command[0], command, env)

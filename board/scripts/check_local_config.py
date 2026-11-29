#!/usr/bin/env python3
"""Resolve effective launch parameters without displaying credentials."""
import json
import os
from pathlib import Path
import subprocess
import yaml
from project_paths import SCHEDULER, SUPER_LIO

root = Path(__file__).resolve().parents[1]
command = ['roslaunch', '--dump-params', 'transcar_sim', 'local.launch',
           'gui:=false', 'lio_mode:=idle', 'navigation:=true', 'map_directory:='+str(root/'maps/local'),
           'map_relative_dir:=' + Path(os.path.relpath(root / 'maps/local', SUPER_LIO)).as_posix(),
           'state_dir:='+str(root/'runtime/local/state'),
           'log_dir:='+str(root/'logs/local/runtime')]
params = yaml.safe_load(subprocess.check_output(command, text=True))
expected = {
    '/use_sim_time': True,
    '/transcar/simulation': True,
    '/tile_scheduler_cpp/chassis_modbus_tcp_host': '127.0.0.1',
    '/tile_scheduler_cpp/chassis_modbus_tcp_port': 1502,
    '/tile_scheduler_cpp/mqtt_enabled': True,
    '/tile_scheduler_cpp/sim_app_manual_forward_sign': -1.0,
    '/tile_scheduler_cpp/sim_app_robot_marker_heading_offset_deg': 180.0,
    '/tile_scheduler_cpp/odom_topic': '/lio/robo/odom',
    '/tile_scheduler_cpp/mqtt_use_ros_transport': False,
    '/tile_scheduler_cpp/elevator_enabled': False,  # real HTTP transport stays disabled
    '/tile_scheduler_cpp/sim_elevator_travel_sec': 1.0,
    '/tile_scheduler_cpp/file_management_enabled': True,
    '/tile_scheduler_cpp/file_management_allowed_root': str(root/'runtime/local/state'),
}
source = yaml.safe_load((SCHEDULER / 'config/scheduler_cpp.yaml').read_text())
identity_keys = ('device_code', 'mqtt_broker_host', 'mqtt_broker_port',
                 'mqtt_client_id', 'mqtt_dev_code_prefix', 'mqtt_username', 'mqtt_password',
                 'mqtt_sub_topics', 'mqtt_qos', 'mqtt_keepalive_sec', 'mqtt_status_period_sec')
for key in identity_keys:
    assert params.get('/tile_scheduler_cpp/'+key) == source[key], key+' differs from scheduler_cpp.yaml'
for key, value in expected.items():
    assert params.get(key) == value, key
offline_params = yaml.safe_load(subprocess.check_output(command+['offline:=true'], text=True))
assert offline_params['/tile_scheduler_cpp/file_management_enabled'] is False
assert offline_params['/tile_scheduler_cpp/mqtt_use_ros_transport'] is True
print(json.dumps(dict(passed=True, effective_parameters=expected, mqtt_identity_matches_source=True, checked_identity_keys=list(identity_keys)), indent=2))

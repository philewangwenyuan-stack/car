#!/usr/bin/env python3
"""Start an isolated real Gazebo GUI/world and check bounded process cleanup."""
import json
import os
from pathlib import Path
import signal
import subprocess
import time

root = Path(__file__).resolve().parents[1]
log = root/'logs/gui-shutdown.log'
env = os.environ.copy()
env.update(ROS_MASTER_URI='http://127.0.0.1:11324', ROS_IP='127.0.0.1',
           ROS_HOME=str(root/'logs/gui-shutdown-home'),
           GAZEBO_MASTER_URI='http://127.0.0.1:11349', GAZEBO_MODEL_DATABASE_URI='')
env.pop('ROS_HOSTNAME', None)
os.environ.update(env)
def process_table():
    output = subprocess.check_output(['ps','-eo','pid,ppid,pgid,stat,comm'],text=True)
    return [line.split(None,4) for line in output.splitlines()[1:]]

def descendants(pid):
    rows=process_table(); owned={pid}
    for _ in rows:
        added={int(r[0]) for r in rows if int(r[1]) in owned}
        if added.issubset(owned): break
        owned.update(added)
    return [r for r in rows if int(r[0]) in owned]

with log.open('w') as output:
    process = subprocess.Popen(['roslaunch','transcar_sim','runtime.launch','role:=simulator',
                                'plc_host:=127.0.0.1','gui:=true'],
                               env=env, stdout=output, stderr=subprocess.STDOUT,start_new_session=True)
    groups = set()
    try:
        import rosgraph
        deadline=time.monotonic()+45
        while not rosgraph.is_master_online():
            assert process.poll() is None
            if time.monotonic()>deadline: raise TimeoutError('ROS master not ready')
            time.sleep(.2)
        import rospy
        from gazebo_msgs.msg import ModelStates
        rospy.init_node('gui_shutdown_test',anonymous=True,disable_signals=True)
        rospy.wait_for_message('/gazebo/model_states',ModelStates,timeout=45)
        time.sleep(5)
        children=descendants(process.pid)
        assert any(row[4]=='gzclient' for row in children), 'native Gazebo GUI not running'
        groups={int(row[2]) for row in children}
        started = time.monotonic()
        os.killpg(process.pid,signal.SIGINT)
        code = process.wait(timeout=14)
        remaining=[row for row in process_table() if int(row[2]) in groups and not row[3].startswith('Z')]
        result=dict(passed=code==0 and not remaining,exit_code=code,
                    shutdown_seconds=time.monotonic()-started,remaining=remaining,
                    scope='real Gazebo world and native GUI startup/cleanup; visual orientation not manually inspected')
        (root/'logs/gui-shutdown.json').write_text(json.dumps(result,indent=2))
        print(json.dumps(result))
        assert result['passed']
    finally:
        if process.poll() is None:
            os.killpg(process.pid,signal.SIGINT)
            process.wait(timeout=20)

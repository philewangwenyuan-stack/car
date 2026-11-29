#!/usr/bin/env python3
"""Run the real C++ elevator client against local signal state, with HTTP blocked."""
import json
import os
from pathlib import Path
import signal
import subprocess
import time
from project_paths import SCHEDULER_WORKSPACE

root = Path(__file__).resolve().parents[1]
logs = root/'logs/elevator-sim'
logs.mkdir(parents=True, exist_ok=True)
os.environ.update(ROS_MASTER_URI='http://127.0.0.1:11326', ROS_IP='127.0.0.1',
                  ROS_HOME=str(logs/'ros-home'))
os.environ.pop('ROS_HOSTNAME', None)
with (logs/'master.log').open('w') as output:
    process = subprocess.Popen(['roscore','-p','11326'],stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
    try:
        import rosgraph
        deadline = time.monotonic()+12
        while not rosgraph.is_master_online():
            if process.poll() is not None or time.monotonic()>deadline:
                raise RuntimeError('isolated ROS master failed; inspect logs/elevator-sim/master.log')
            time.sleep(.2)
        command = [str(SCHEDULER_WORKSPACE / 'devel_sim/lib/tile_scheduler_cpp/elevator_sim_check')]
        result = subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=25)
        (logs/'client.log').write_text(result.stdout)
        if result.returncode:
            raise RuntimeError('elevator check failed; inspect logs/elevator-sim/client.log')
        summary = json.loads(result.stdout.strip().splitlines()[-1])
        (logs/'results.json').write_text(json.dumps(summary,indent=2))
        print(json.dumps(summary))
    finally:
        if process.poll() is None:
            os.killpg(process.pid,signal.SIGINT)
        process.wait(timeout=12)

#!/usr/bin/env python3
"""Own the Gazebo Qt process group so WSLg cannot hold up ROS shutdown."""
import os
import signal
import subprocess
import sys
import threading
import time

stopping = threading.Event()
for signum in (signal.SIGINT, signal.SIGTERM):
    signal.signal(signum, lambda *_: stopping.set())
process = subprocess.Popen(['rosrun', 'gazebo_ros', 'gzclient']+sys.argv[1:], start_new_session=True)
try:
    while process.poll() is None and not stopping.wait(.1):
        pass
finally:
    # Qt/WSLg sometimes ignores SIGINT. Bound each step and reap the group.
    for signum, timeout in ((signal.SIGINT, 2), (signal.SIGTERM, 3), (signal.SIGKILL, 2)):
        try:
            os.killpg(process.pid, signum)
        except ProcessLookupError:
            break
        deadline = time.monotonic()+timeout
        group_alive = True
        while time.monotonic()<deadline:
            process.poll()  # reap the direct child, including an exited shell
            try:
                os.killpg(process.pid, 0)
            except ProcessLookupError:
                group_alive = False
                break
            time.sleep(.05)
        if not group_alive:
            break
    process.wait(timeout=2)
sys.exit(0 if stopping.is_set() else process.returncode or 0)

#!/usr/bin/env python3
"""Verify MQTT task handling across scheduler restart on an isolated ROS master."""
import json
import os
from pathlib import Path
import signal
import socket
import sqlite3
import subprocess
import tempfile

import rosgraph
import rospy
from std_msgs.msg import String

from road_network_navigation_smoke import wait


def main():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    with tempfile.TemporaryDirectory(prefix="transcar-task-journal-") as directory:
        os.environ.update(ROS_MASTER_URI=f"http://127.0.0.1:{port}", ROS_IP="127.0.0.1",
                          ROS_LOG_DIR=directory)
        os.environ.pop("ROS_HOSTNAME", None)
        board = Path(__file__).resolve().parents[5]
        binary = board / "ros/scheduler/devel_sim/lib/tile_scheduler_cpp/tile_scheduler_node"
        processes = []
        database = Path(directory) / "mqtt_task_commands.sqlite3"

        with (Path(directory) / "fixture.log").open("w+") as log:
            def start(*args):
                process = subprocess.Popen(args, start_new_session=True, stdout=log, stderr=subprocess.STDOUT)
                processes.append(process)
                return process

            def stop(process):
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGINT)
                process.wait(timeout=15)

            try:
                start("roscore", "-p", str(port))
                wait(rosgraph.is_master_online, 20)
                rospy.init_node("task_command_journal_fixture", disable_signals=True)
                heading_check = binary.with_name("heading_goal_check")
                subprocess.run([str(heading_check)], check=True, timeout=30, stdout=log, stderr=subprocess.STDOUT)
                replies = []
                statuses = []
                incoming = rospy.Publisher("/tile_scheduler/mqtt/incoming", String, queue_size=2)

                def receive(message):
                    envelope = json.loads(message.data)
                    if envelope["topic"].endswith("/reply"):
                        replies.append(envelope)
                    if isinstance(envelope["payload"], dict) and "reported" in envelope["payload"]:
                        statuses.append(envelope["payload"]["reported"])

                subscription = rospy.Subscriber("/tile_scheduler/mqtt/outgoing", String, receive)
                rospy.set_param("/tile_scheduler_cpp", dict(
                    persist_state_dir=directory, device_code="LOCAL_TASK_JOURNAL",
                    mqtt_enabled=True, mqtt_use_ros_transport=True,
                    mqtt_network_latency_enabled=False, mqtt_traffic_log_enabled=False,
                    mqtt_username="", mqtt_password="", file_management_enabled=False,
                    chassis_modbus_tcp_enabled=False, elevator_enabled=False, sl_linka_port=0,
                    map_history_warn_free_percent=101, mqtt_status_period_sec=.3,
                ))

                def start_scheduler():
                    process = start(str(binary))
                    wait(lambda: incoming.get_num_connections() and subscription.get_num_connections())
                    return process

                def stop_scheduler(process):
                    stop(process)
                    wait(lambda: incoming.get_num_connections() == 0 and subscription.get_num_connections() == 0)

                def send(action, request_id, task="test-task"):
                    topic = f"rg/cloud/deviceCtrl/LOCAL_TASK_JOURNAL/{action}"
                    payload = dict(projectId="test-project", taskId=task, requestId=request_id)
                    before = len(replies)
                    incoming.publish(String(data=json.dumps(dict(topic=topic, payload=payload))))
                    return wait(lambda: next((r["payload"] for r in replies[before:]
                        if r["topic"] == topic + "/reply" and r["payload"].get("requestId") == request_id), None))

                scheduler = start_scheduler()
                wait(lambda: any(status.get("mapHistoryDiskLow") is True for status in statuses))
                first = send("task/start", "start-1")
                assert first["result"] == "failed" and "active task" in first["message"], first
                assert send("task/start", "start-1") == first
                assert "already belongs" in send("task/start", "start-1", task="different")["message"]
                assert "already belongs" in send("task/continue", "start-1")["message"]

                stop_scheduler(scheduler)
                # Simulate a crash after recording a claim and before recording its result.
                with sqlite3.connect(database) as connection:
                    connection.execute(
                        "INSERT INTO commands(device, request, action, project, task) VALUES(?,?,?,?,?)",
                        ("LOCAL_TASK_JOURNAL", "interrupted", "task/continue", "test-project", "test-task"),
                    )
                scheduler = start_scheduler()
                assert send("task/start", "start-1") == first
                pending = send("task/continue", "interrupted")
                assert pending["result"] == "failed" and "无法确认" in pending["message"], pending
                assert "active task" in send("task/continue", "new-1")["message"]

                stop_scheduler(scheduler)
                with sqlite3.connect(database) as connection:
                    persisted, = connection.execute(
                        "SELECT reply FROM commands WHERE request='interrupted'"
                    ).fetchone()
                    assert persisted is None
                database.rename(database.with_suffix(".backup"))
                database.mkdir()
                start_scheduler()
                unavailable = send("task/start", "db-offline")
                assert unavailable["result"] == "failed" and "未执行" in unavailable["message"], unavailable
                print("PASS: MQTT task replay, request conflict, restart, interrupted claim and storage fault")
            except Exception:
                log.seek(0)
                print("".join(log.readlines()[-30:]))
                raise
            finally:
                for process in reversed(processes):
                    stop(process)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Exercise the C++ map save through local ROS and fake mapping services."""
import json
import os
from pathlib import Path
import random
import signal
import socket
import subprocess
import tempfile
from threading import Event
import time

import rosgraph
import rospy
from geometry_msgs.msg import Twist
from nav_msgs.msg import OccupancyGrid, Odometry
from sensor_msgs.msg import JointState
from std_msgs.msg import String
from std_srvs.srv import Trigger, TriggerResponse
from super_lio.srv import GetMap, GetMapResponse


def wait(condition, seconds=20):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        result = condition()
        if result:
            return result
        time.sleep(.05)
    raise AssertionError("timed out waiting for isolated ROS fixture")


def local_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def main():
    port = local_port()
    with tempfile.TemporaryDirectory(prefix="transcar-map-save-") as directory:
        state = Path(directory)
        os.environ.update(ROS_MASTER_URI=f"http://127.0.0.1:{port}", ROS_IP="127.0.0.1",
                          ROS_LOG_DIR=directory)
        os.environ.pop("ROS_HOSTNAME", None)
        board = Path(__file__).resolve().parents[5]
        binary = board / "ros/scheduler/devel_sim/lib/tile_scheduler_cpp/tile_scheduler_node"
        processes = []
        with (state / "fixture.log").open("w+") as log:
            def start(*args):
                process = subprocess.Popen(
                    args, cwd=state, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
                processes.append(process)
                return process

            def stop(process):
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGINT)
                process.wait(timeout=15)

            try:
                start("roscore", "-p", str(port))
                wait(rosgraph.is_master_online, seconds=60)
                rospy.init_node("map_save_snapshot_fixture", disable_signals=True)
                publisher = rospy.Publisher("/map", OccupancyGrid, queue_size=1, latch=True)
                odometry = rospy.Publisher("/odom", Odometry, queue_size=1)
                joint_feedback = rospy.Publisher("/sim/joint_states", JointState, queue_size=1)
                def publish_joint_feedback(_):
                    joints = JointState(
                        name=["rear_left_joint", "rear_right_joint", "steering_joint"],
                        position=[0.0, 0.0, 0.0], velocity=[0.0, 0.0, 0.0])
                    joint_feedback.publish(joints)
                feedback_timer = rospy.Timer(rospy.Duration(.1), publish_joint_feedback)
                speeds = []
                drive_feedback = rospy.Subscriber(
                    "/sim/actuator_command", Twist, lambda msg: speeds.append(msg.linear.x))
                incoming = rospy.Publisher("/tile_scheduler/mqtt/incoming", String, queue_size=2)
                replies = {}
                latest_status = {}

                def receive(message):
                    envelope = json.loads(message.data)
                    payload = envelope["payload"]
                    if isinstance(payload, dict) and payload.get("requestId"):
                        replies[payload["requestId"]] = payload
                    elif isinstance(payload, dict) and "reported" in payload:
                        latest_status.update(payload["reported"])

                subscription = rospy.Subscriber("/tile_scheduler/mqtt/outgoing", String, receive)
                fixture = {"generation": 1, "partial": False, "wrong_stamp": False,
                           "mode": "idle", "allow_idle": True}
                mapping_started = Event()
                release_mapping = Event()

                def enter_mode(mode):
                    if mode == "idle" and not fixture["allow_idle"]:
                        return TriggerResponse(False, "fixture blocks idle")
                    if mode == "mapping":
                        mapping_started.set()
                        if not release_mapping.wait(timeout=12):
                            return TriggerResponse(False, "fixture did not release mapping startup")
                    fixture["mode"] = mode
                    return TriggerResponse(True, mode)

                def freeze_grid(_):
                    stamp = rospy.Time.now()
                    grid = OccupancyGrid()
                    grid.header.stamp = stamp + rospy.Duration(.01) if fixture["wrong_stamp"] else stamp
                    grid.info.map_load_time = stamp
                    grid.info.resolution, grid.info.width, grid.info.height = .10, 2, 2
                    grid.info.origin.orientation.w = 1
                    grid.data = [0, 0, 100 if fixture["generation"] == 1 else 0, -1]
                    publisher.publish(grid)
                    return TriggerResponse(True, str(stamp.to_nsec()))

                def save_pcd(request):
                    path = Path(request.map_dir)
                    tag = str(fixture["generation"])
                    (path / ("loc_" + request.map_name + ".pcd")).write_text("localization " + tag)
                    if not fixture["partial"]:
                        (path / ("plan_" + request.map_name + ".pcd")).write_text("planning " + tag)
                    return GetMapResponse(success=True)

                services = [
                    rospy.Service("/lio/freeze_mapping", Trigger, lambda _: TriggerResponse(True, "1")),
                    rospy.Service("/tile_lio_mode_manager/enter_idle", Trigger,
                                  lambda _: enter_mode("idle")),
                    rospy.Service("/tile_lio_mode_manager/enter_mapping", Trigger,
                                  lambda _: enter_mode("mapping")),
                    rospy.Service("/cloud_to_occupancy_grid/freeze_map", Trigger, freeze_grid),
                    rospy.Service("/lio/get_3dmap", GetMap, save_pcd),
                ]
                plc_port = local_port()
                rospy.set_param("/vehicle/wheel_radius", .25)
                start("python3", str(board / "ros/simulation/src/transcar_sim/scripts/plc_server.py"),
                      "--bind", "127.0.0.1", "--port", str(plc_port))
                rospy.set_param("/tile_scheduler_cpp", dict(
                    persist_state_dir=directory, device_code="LOCAL_MAP_SAVE",
                    mqtt_enabled=True, mqtt_use_ros_transport=True,
                    mqtt_network_latency_enabled=False, mqtt_traffic_log_enabled=False,
                    mqtt_username="", mqtt_password="", file_management_enabled=False,
                    chassis_modbus_tcp_enabled=True, chassis_modbus_tcp_host="127.0.0.1",
                    chassis_modbus_tcp_port=plc_port, chassis_modbus_tcp_poll_hz=20,
                    chassis_modbus_address_mode="plc",
                    chassis_modbus_raw_log_file=str(state / "modbus_tcp.log"),
                    elevator_enabled=False, sl_linka_port=0,
                ))
                node = start(str(binary))
                wait(lambda: incoming.get_num_connections() and subscription.get_num_connections()
                     and publisher.get_num_connections() and odometry.get_num_connections() and speeds
                     and latest_status.get("chassisConnected") and joint_feedback.get_num_connections(),
                     seconds=60)

                def publish_command(action, request_id, **payload):
                    topic = "rg/cloud/deviceCtrl/LOCAL_MAP_SAVE/" + action
                    payload.update(projectId="project", requestId=request_id)
                    incoming.publish(String(data=json.dumps(dict(topic=topic, payload=payload))))

                def command(action, request_id, **payload):
                    publish_command(action, request_id, **payload)
                    return wait(lambda: replies.get(request_id))

                def save(request_id, **options):
                    return command("map/save", request_id, mapId="floor", floorId="f1",
                                   mapName=f"version {fixture['generation']}", **options)

                current = state / "projects/project/map_states/floor"
                assert command("control/mode", "auto", mode="automatic")["result"] == "success"
                publish_command("radar/mode/mapping", "start-cancel-scan", sessionId="scan-cancel",
                                mapId="floor", floorId="f1")
                assert mapping_started.wait(10)
                publish_command("control/manual", "during-start", remoteY=-1, speedRatio=1)
                assert wait(lambda: replies.get("during-start"), seconds=3)["result"] == "failed"
                assert "start-cancel-scan" not in replies
                release_mapping.set()
                assert wait(lambda: replies.get("start-cancel-scan"))["result"] == "success"
                assert fixture["mode"] == "mapping"
                assert command("control/mode", "auto-while-mapping", mode="automatic")["result"] == "failed"
                assert command("control/manual", "drive", remoteY=-1, speedRatio=.5,
                               maxSpeedMps=.6)["result"] == "success"
                wait(lambda: speeds and abs(speeds[-1]) > .25, seconds=3)
                wait(lambda: speeds and abs(speeds[-1]) < .001, seconds=3)
                pose = Odometry()
                pose.header.stamp = rospy.Time.now()
                pose.header.frame_id, pose.child_frame_id = "map", "base_link"
                pose.pose.pose.position.x = -0.4
                pose.pose.pose.position.y = -0.4
                pose.pose.pose.orientation.w = 1.0
                odometry.publish(pose)
                freeze_grid(None)
                def preview_including_base():
                    preview = command("map/preview", str(time.monotonic_ns()), mapId="LIVE_MAP",
                                      sessionId="scan-cancel", includeOverlay=False)
                    if preview.get("robotPose", {}).get("available") and preview.get("sourceWidth", 0) > 2:
                        return preview
                preview = wait(preview_including_base, seconds=2)
                assert preview["origin"]["x"] < -0.4 and preview["origin"]["y"] < -0.4, preview["origin"]

                detailed_grid = OccupancyGrid()
                detailed_grid.header.stamp = detailed_grid.info.map_load_time = rospy.Time.now()
                detailed_grid.info.resolution = .05
                detailed_grid.info.width = detailed_grid.info.height = 512
                detailed_grid.info.origin.position.x = detailed_grid.info.origin.position.y = -8.
                detailed_grid.info.origin.orientation.w = 1.
                rng = random.Random(18)
                detailed_grid.data = rng.choices([-1, 0, 100], k=512 * 512)
                publisher.publish(detailed_grid)

                def detailed_preview():
                    reply = command("map/preview", str(time.monotonic_ns()), mapId="LIVE_MAP",
                                    sessionId="scan-cancel", includeOverlay=False, maxEdge=640)
                    if reply.get("sourceWidth") == 512:
                        return reply

                preview = wait(detailed_preview, seconds=4)
                assert preview["result"] == "success"
                assert preview["imageBytes"] > 0
                assert (preview["width"], preview["height"]) == (512, 512)
                assert command("control/manual", "drive-after-preview", remoteY=-1, speedRatio=.5,
                               maxSpeedMps=.6)["result"] == "success"
                wait(lambda: speeds and abs(speeds[-1]) > .25, seconds=3)
                assert command("control/manual", "release-after-preview", remoteY=0,
                               speedRatio=0)["result"] == "success"
                wait(lambda: speeds and abs(speeds[-1]) < .001, seconds=3)
                assert command("radar/mode/idle", "stale-cancel", sessionId="old")["result"] == "failed"
                fixture["allow_idle"] = False
                assert command("radar/mode/idle", "failed-cancel", sessionId="scan-cancel")["result"] == "failed"
                assert fixture["mode"] == "mapping"
                fixture["allow_idle"] = True
                assert command("radar/mode/idle", "cancel", sessionId="scan-cancel")["result"] == "success"
                assert fixture["mode"] == "idle"

                assert command("radar/mode/mapping", "start", sessionId="scan-1", mapId="floor",
                               floorId="f1")["result"] == "success"
                assert save("first", sessionId="scan-1")["result"] == "success"
                assert fixture["mode"] == "idle"
                old_grid = (current / "raw_grid/map.pgm").read_bytes()
                assert old_grid.endswith(bytes([0, 205, 254, 254]))
                (current / "site.txt").write_text("preserve existing asset")

                fixture.update(generation=2, partial=True)
                assert save("partial")["result"] == "failed"
                assert (current / "loc_floor.pcd").read_text() == "localization 1"
                assert (current / "raw_grid/map.pgm").read_bytes() == old_grid
                fixture.update(partial=False, wrong_stamp=True)
                assert save("stale-grid")["result"] == "failed"
                assert (current / "plan_floor.pcd").read_text() == "planning 1"

                fixture["wrong_stamp"] = False
                blocked_registry = state / "map_registry.json.tmp"
                blocked_registry.mkdir()
                assert save("registry-failure")["result"] == "failed"
                blocked_registry.rmdir()
                assert (current / "loc_floor.pcd").read_text() == "localization 1"
                assert (current / "raw_grid/map.pgm").read_bytes() == old_grid

                assert save("replace")["result"] == "success"
                assert (current / "loc_floor.pcd").read_text() == "localization 2"
                assert (current / "plan_floor.pcd").read_text() == "planning 2"
                assert (current / "raw_grid/map.pgm").read_bytes().endswith(bytes([254, 205, 254, 254]))
                assert json.loads((current / "map_metadata.json").read_text())["mapName"] == "version 2"
                assert (current / "site.txt").read_text() == "preserve existing asset"
                assert all((current / f"preview_{name}.jpg").stat().st_size > 0
                           for name in ("raw", "overlay", "thumbnail"))
                backups = list((state / "map_save_history").glob("*/snapshot"))
                assert len(backups) == 1
                assert (backups[0] / "raw_grid/map.pgm").read_bytes() == old_grid
                assert (backups[0] / "plan_floor.pcd").read_text() == "planning 1"

                stop(node)
                (state / "map_registry.json").rename(state / "registry-interrupted.json")
                start(str(binary))
                wait(lambda: incoming.get_num_connections() and subscription.get_num_connections())
                reply = command("map/list", "recovered")
                assert reply["result"] == "success" and "version 2" in json.dumps(reply), reply
                print("PASS: concurrent mapping startup, simulated PLC drive and watchdog, preview footprint, "
                      "mapping exit, same-ID replacement, partial PCD refusal, "
                      "frozen timestamp check, rollback and restart recovery")
            except Exception:
                log.seek(0)
                print("".join(log.readlines()[-35:]))
                raise
            finally:
                for process in reversed(processes):
                    stop(process)


if __name__ == "__main__":
    main()

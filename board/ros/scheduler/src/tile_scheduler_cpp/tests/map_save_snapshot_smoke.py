#!/usr/bin/env python3
"""Exercise the C++ map save through local ROS and fake mapping services."""
import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import tempfile
import time

import rosgraph
import rospy
from nav_msgs.msg import OccupancyGrid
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


def main():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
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
                process = subprocess.Popen(args, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
                processes.append(process)
                return process

            def stop(process):
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGINT)
                process.wait(timeout=15)

            try:
                start("roscore", "-p", str(port))
                wait(rosgraph.is_master_online)
                rospy.init_node("map_save_snapshot_fixture", disable_signals=True)
                publisher = rospy.Publisher("/map", OccupancyGrid, queue_size=1, latch=True)
                incoming = rospy.Publisher("/tile_scheduler/mqtt/incoming", String, queue_size=2)
                replies = {}

                def receive(message):
                    envelope = json.loads(message.data)
                    payload = envelope["payload"]
                    if isinstance(payload, dict) and payload.get("requestId"):
                        replies[payload["requestId"]] = payload

                subscription = rospy.Subscriber("/tile_scheduler/mqtt/outgoing", String, receive)
                fixture = {"generation": 1, "partial": False, "wrong_stamp": False}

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
                                  lambda _: TriggerResponse(True, "")),
                    rospy.Service("/tile_lio_mode_manager/enter_mapping", Trigger,
                                  lambda _: TriggerResponse(True, "")),
                    rospy.Service("/cloud_to_occupancy_grid/freeze_map", Trigger, freeze_grid),
                    rospy.Service("/lio/get_3dmap", GetMap, save_pcd),
                ]
                rospy.set_param("/tile_scheduler_cpp", dict(
                    persist_state_dir=directory, device_code="LOCAL_MAP_SAVE",
                    mqtt_enabled=True, mqtt_use_ros_transport=True,
                    mqtt_network_latency_enabled=False, mqtt_traffic_log_enabled=False,
                    mqtt_username="", mqtt_password="", file_management_enabled=False,
                    chassis_modbus_tcp_enabled=False, elevator_enabled=False, sl_linka_port=0,
                ))
                node = start(str(binary))
                wait(lambda: incoming.get_num_connections() and subscription.get_num_connections()
                     and publisher.get_num_connections())

                def command(action, request_id, **payload):
                    topic = "rg/cloud/deviceCtrl/LOCAL_MAP_SAVE/" + action
                    payload.update(projectId="project", requestId=request_id)
                    incoming.publish(String(data=json.dumps(dict(topic=topic, payload=payload))))
                    return wait(lambda: replies.get(request_id))

                def save(request_id, **options):
                    return command("map/save", request_id, mapId="floor", floorId="f1",
                                   mapName=f"version {fixture['generation']}", **options)

                current = state / "projects/project/map_states/floor"
                assert command("radar/mode/mapping", "start", sessionId="scan-1", mapId="floor",
                               floorId="f1")["result"] == "success"
                assert save("first", sessionId="scan-1")["result"] == "success"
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
                print("PASS: same-ID replacement, partial PCD refusal, frozen timestamp check, rollback and restart recovery")
            except Exception:
                log.seek(0)
                print("".join(log.readlines()[-35:]))
                raise
            finally:
                for process in reversed(processes):
                    stop(process)


if __name__ == "__main__":
    main()

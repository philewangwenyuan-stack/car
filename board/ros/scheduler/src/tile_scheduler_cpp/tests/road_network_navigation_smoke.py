#!/usr/bin/env python3
"""Validate road constraints against real ROS costmaps using a private master and synthetic maps."""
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
import tf2_ros
from diagnostic_msgs.msg import DiagnosticArray, DiagnosticStatus, KeyValue
from geometry_msgs.msg import PoseStamped, PoseWithCovarianceStamped, TransformStamped
from nav_msgs.msg import OccupancyGrid, Odometry, Path as RosPath
from nav_msgs.srv import GetPlan
from std_msgs.msg import Header, String, Time
from std_srvs.srv import Trigger, TriggerResponse
from super_lio.srv import SetMap, SetMapResponse


def wait(condition, seconds=15):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(.05)
    raise AssertionError("timed out waiting for isolated ROS fixture")


def pose(x, y):
    result = PoseStamped()
    result.header.frame_id = "map"
    result.pose.position.x, result.pose.position.y = x, y
    result.pose.orientation.w = 1
    return result


def main():
    with socket.socket() as port_socket:
        port_socket.bind(("127.0.0.1", 0))
        port = port_socket.getsockname()[1]
    os.environ.update(ROS_MASTER_URI=f"http://127.0.0.1:{port}", ROS_IP="127.0.0.1")
    os.environ.pop("ROS_HOSTNAME", None)
    board = Path(__file__).resolve().parents[5]
    move_base = board / "ros/navigation/devel_sim/lib/move_base/move_base"
    scheduler = board / "ros/scheduler/devel_sim/lib/tile_scheduler_cpp/tile_scheduler_node"
    processes = []
    grids, replies, goals, plans = [], {}, [], []
    applied = {"global": [], "local": []}
    with tempfile.TemporaryDirectory(prefix="road-network-ros-") as workdir:
        os.environ["ROS_LOG_DIR"] = workdir
        root = Path(workdir)
        state = root / "state"
        maps = []
        for floor in ("f1", "f2"):
            directory = state / "projects/road_test/map_states" / floor
            grid = directory / "raw_grid"
            grid.mkdir(parents=True)
            (directory / f"loc_{floor}.pcd").write_bytes(b"synthetic service fixture")
            (grid / "map.yaml").write_text("image: map.pgm\nresolution: 0.1\norigin: [0, 0, 0]\n")
            pixel = bytearray([254] * 8000)
            pixel[(79 - 47) * 100 + 52] = 0
            pixel[(79 - 48) * 100 + 52] = 205
            (grid / "map.pgm").write_bytes(b"P5\n100 80\n255\n" + pixel)
            maps.append(dict(projectId="road_test", mapId=floor, floorId=floor))
        (state / "map_registry.json").write_text(json.dumps(dict(maps=maps)))
        with (root / "ros.log").open("w") as log:
            def start(*args):
                processes.append(subprocess.Popen(args, stdout=log, stderr=log, start_new_session=True))

            try:
                start("roscore", "-p", str(port))
                wait(rosgraph.is_master_online, 25)
                rospy.init_node("road_network_fixture", disable_signals=True)
                mode = rospy.Publisher("/tile_lio_mode", String, queue_size=1, latch=True)
                match = rospy.Publisher("/lio/localization_result", Header, queue_size=4)
                registration = rospy.Publisher("/super_lio/registration_diagnostics", DiagnosticArray, queue_size=4)
                odom = rospy.Publisher("/lio/robo/odom", Odometry, queue_size=4)
                tf = tf2_ros.TransformBroadcaster()
                seeds = []
                fixture = {"quality": "mismatched", "x": 2.0}

                def publish_pose(_):
                    transform = TransformStamped()
                    transform.header.stamp = rospy.Time.now()
                    transform.header.frame_id = "map"
                    transform.child_frame_id = "base_link"
                    x = fixture["x"]
                    transform.transform.translation.x, transform.transform.translation.y = x, 3
                    transform.transform.rotation.w = 1
                    tf.sendTransform(transform)
                    if seeds and time.monotonic() - seeds[0][1] >= .2:
                        match.publish(Header(stamp=seeds.pop(0)[0]))
                    message = Odometry()
                    message.header = transform.header
                    message.child_frame_id = "base_link"
                    message.pose.pose = pose(x, 3).pose
                    odom.publish(message)
                    quality = fixture["quality"]
                    if quality != "missing":
                        values = dict(fitness_m2="0.08" if quality == "bad" else "0.01",
                                      inlier_ratio="0.8", valid_correspondences="500",
                                      converged="true", kf_updates_finite="true")
                        stamp = transform.header.stamp
                        if quality == "mismatched":
                            stamp += rospy.Duration(.001)
                        diagnostic = DiagnosticStatus(
                            name="super_lio_registration",
                            values=[KeyValue(key=key, value=value) for key, value in values.items()],
                        )
                        registration.publish(DiagnosticArray(header=Header(stamp=stamp), status=[diagnostic]))

                initial = rospy.Subscriber("/initialpose", PoseWithCovarianceStamped,
                                           lambda msg: seeds.append((msg.header.stamp, time.monotonic())))
                timer = rospy.Timer(rospy.Duration(.05), publish_pose)
                mode.publish(String(data="relocation"))
                services = [
                    rospy.Service("/tile_lio_mode_manager/enter_localization", Trigger,
                                  lambda _: TriggerResponse(success=True)),
                    rospy.Service("/lio/set_loc_map", SetMap, lambda _: SetMapResponse(success=True)),
                    rospy.Service("/pcd2pgm/get_pgm", SetMap, lambda _: SetMapResponse(success=True)),
                ]
                rospy.set_param("/tile_scheduler_cpp", dict(
                    persist_state_dir=str(state), device_code="LOCAL_ROAD_TEST",
                    odom_topic="/lio/robo/odom",
                    lio_registration_gate_enabled=True,
                    mpc_elevator_navigation=True, elevator_door_gate=True,
                    mqtt_status_period_sec=.20,
                    require_road_network_costmap=True, mqtt_enabled=True,
                    mqtt_use_ros_transport=True, mqtt_network_latency_enabled=False,
                    mqtt_username="", mqtt_password="", mqtt_traffic_log_enabled=False,
                    file_management_enabled=False, chassis_modbus_tcp_enabled=False,
                    elevator_enabled=False, sl_linka_port=0,
                ))
                footprint = [[1.57, -.555], [-.65, -.555], [-.65, .555], [1.57, .555]]
                def costmap(rolling):
                    return dict(global_frame="map", robot_base_frame="base_link", footprint=footprint,
                                update_frequency=10., publish_frequency=2., rolling_window=rolling,
                                width=10., height=10., resolution=.1,
                                plugins=[dict(name="static_layer", type="costmap_2d::StaticLayer")],
                                static_layer=dict(map_topic="/tile_navigation_map",
                                                  report_applied_map=True, block_outside_map=rolling))
                rospy.set_param("/move_base", dict(
                    base_global_planner="hybrid_astar_planner/PosePlanner",
                    base_local_planner="dwa_local_planner/DWAPlannerROS",
                    global_costmap=costmap(False), local_costmap=costmap(True),
                    recovery_behavior_enabled=False, make_plan_clear_costmap=False,
                    make_plan_add_unreachable_goal=False,
                ))
                health = []
                direct_elevator_replies, elevator_goals = [], []

                def reply(message):
                    data = json.loads(message.data)
                    payload = data["payload"]
                    if not isinstance(payload, dict):
                        return
                    reported = payload.get("reported", {})
                    if "radarLocalizationMessage" in reported:
                        health.append(reported)
                    if data["topic"].endswith("/navigation/in_elevator/goal/reply"):
                        direct_elevator_replies.append(payload)
                    if data["topic"].endswith("/reply"):
                        if payload.get("requestId"):
                            replies[payload["requestId"]] = payload
                subscribers = [
                    rospy.Subscriber("/tile_navigation_map", OccupancyGrid, grids.append),
                    rospy.Subscriber("/tile_scheduler/mqtt/outgoing", String, reply),
                    rospy.Subscriber("/move_base_simple/goal", PoseStamped, goals.append),
                    rospy.Subscriber("/in_elevator/goal", PoseStamped, elevator_goals.append),
                    rospy.Subscriber("/move_base/PosePlanner/plan", RosPath, plans.append),
                ] + [
                    rospy.Subscriber(f"/move_base/{layer}_costmap/static_layer/applied_map", Time,
                                     lambda msg, layer=layer: applied[layer].append(msg.data))
                    for layer in applied
                ]
                requests = rospy.Publisher("/tile_scheduler/mqtt/incoming", String, queue_size=5)
                start(str(scheduler))
                start(str(move_base), "__name:=move_base", "cmd_vel_origin:=/road_network_fixture/unused_cmd")
                wait(lambda: requests.get_num_connections() and subscribers[1].get_num_connections())
                rospy.wait_for_service("/move_base/make_plan", timeout=55)
                assert list(grids[-1].data) == [100]

                def send(command, request_id, **payload):
                    topic = "rg/cloud/deviceCtrl/LOCAL_ROAD_TEST/" + command
                    payload.update(projectId="road_test", requestId=request_id)
                    requests.publish(String(data=json.dumps(dict(topic=topic, payload=payload))))

                def completed(request_id):
                    return wait(lambda: replies.get(request_id))

                def select_floor(floor, request_id, verify_pairing=False):
                    count = len(grids)
                    send("floor/setCurrent", request_id, mapId=floor, floorId=floor)
                    wait(lambda: any(len(grid.data) == 1 and grid.data[0] == 100 for grid in grids[count:]))
                    time.sleep(.3)
                    seed = "seed-" + request_id
                    send("radar/relocalization", seed, hasInitialPose=True, x=2, y=3, headingDeg=0)
                    assert completed(seed)["result"] == "success", replies[seed]
                    if verify_pairing:
                        time.sleep(.65)
                        assert request_id not in replies, "unpaired diagnostics released navigation"
                        fixture["quality"] = "good"
                    assert completed(request_id)["result"] == "success", replies[request_id]

                select_floor("f1", "floor-one", verify_pairing=True)
                send("navigation/in_elevator/goal", "unverified-entry", frameId="map",
                     x=7, y=3, headingDeg=0)
                wait(lambda: direct_elevator_replies)
                assert direct_elevator_replies[-1]["result"] == "failed"
                assert "automatic elevator workflow" in direct_elevator_replies[-1]["message"]
                assert not elevator_goals
                send("navigation/goal", "no-road", x=7, y=3, headingDeg=0)
                assert completed("no-road")["result"] != "success"
                assert not goals
                polygon = [dict(x=x, y=y) for x, y in [(.1, 1), (9.9, 1), (9.9, 5.5), (.1, 5.5)]]
                send("roadNetwork/set", "road", mapId="f1", points=polygon)
                assert completed("road")["result"] == "success"
                select_floor("f1", "floor-one-with-road")
                wait(lambda: len(grids[-1].data) == 8000 and
                     all(grids[-1].header.stamp in stamps for stamps in applied.values()))
                make_plan = rospy.ServiceProxy("/move_base/make_plan", GetPlan)
                assert not make_plan(pose(2, 3), pose(7, 7), 0.).plan.poses
                assert not make_plan(pose(2, 3), pose(7, 1.1), 0.).plan.poses
                planned_paths = len(plans)
                send("navigation/goal", "outside", x=7, y=7, headingDeg=0)
                assert completed("outside")["result"] != "success"
                assert not goals
                send("navigation/goal", "inside", x=7, y=3, headingDeg=0)
                assert completed("inside")["result"] == "success", replies["inside"]
                wait(lambda: goals and all(grids[-1].header.stamp in stamps for stamps in applied.values()))
                plan = wait(lambda: plans[-1] if len(plans) > planned_paths else None)
                assert all(1 <= path_pose.pose.position.y <= 5.5 for path_pose in plan.poses)
                grid = grids[-1]
                assert (grid.data[47 * 100 + 52], grid.data[48 * 100 + 52], grid.data[70 * 100 + 70]) == (100, -1, 100)

                fixture["quality"] = "bad"
                wait(lambda: health and health[-1].get("radarLocalizationMessage") == "registration_fitness_exceeded"
                     and not health[-1].get("radarLocalizationReady"))
                wait(lambda: len(grids[-1].data) == 1 and grids[-1].data[0] == 100)
                send("navigation/goal", "bad-quality", x=7, y=3, headingDeg=0)
                assert completed("bad-quality")["result"] != "success"
                assert len(goals) == 1

                fixture["quality"] = "good"
                select_floor("f1", "floor-one-before-jump")
                fixture["x"] = 4.0
                wait(lambda: health and health[-1].get("radarLocalizationMessage") == "registration_pose_jump"
                     and not health[-1].get("radarLocalizationReady"))
                fixture["x"] = 2.0
                select_floor("f1", "floor-one-before-dropout")
                fixture["quality"] = "missing"
                wait(lambda: health and health[-1].get("radarLocalizationMessage") == "registration_diagnostics_stale"
                     and not health[-1].get("radarLocalizationReady"))
                fixture["quality"] = "good"
                select_floor("f2", "floor-two")
                assert list(grids[-1].data) == [100]
                send("navigation/goal", "wrong-floor", x=7, y=3, headingDeg=0)
                assert completed("wrong-floor")["result"] != "success"
                assert len(goals) == 1
                print("PASS: both costmaps applied the road raster, walls/unknown kept, outside and stale-floor goals blocked")
                print("PASS: exact diagnostic pairing, stable localization, sustained bad quality, jump, dropout and fresh relocalization")
                print("PASS: the standalone elevator command cannot bypass verified entry")
            except Exception:
                print("isolated process status:", [process.poll() for process in processes])
                print("fixture map and acknowledgement counts:", len(grids), {layer: len(stamps) for layer, stamps in applied.items()})
                raise
            finally:
                for process in reversed(processes):
                    if process.poll() is None:
                        os.killpg(process.pid, signal.SIGINT)
                    process.wait(timeout=15)


if __name__ == "__main__":
    main()

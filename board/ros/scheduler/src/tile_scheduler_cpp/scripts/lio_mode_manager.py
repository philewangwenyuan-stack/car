#!/usr/bin/env python3

import argparse
import os
import signal
import subprocess
import sys
import threading
import time

import rospy
from std_msgs.msg import String
from std_srvs.srv import Trigger, TriggerResponse


class LioModeManager:
    def __init__(self, args):
        self._args = args
        self._lock = threading.Lock()
        self._process = None
        self._mode = ""
        self._mode_pub = rospy.Publisher("/tile_lio_mode", String, queue_size=1, latch=True)
        self._mapping_service = rospy.Service(
            "/tile_lio_mode_manager/enter_mapping", Trigger, self._enter_mapping
        )
        self._localization_service = rospy.Service(
            "/tile_lio_mode_manager/enter_localization", Trigger, self._enter_localization
        )
        self._idle_service = rospy.Service(
            "/tile_lio_mode_manager/enter_idle", Trigger, self._enter_idle
        )
        rospy.on_shutdown(self.stop)

    def start_initial_mode(self):
        if self._args.initial_mode == "idle":
            self._mode = "idle"
            self._mode_pub.publish(String(data="idle"))
            rospy.loginfo("Waiting for APP mapping/localization command")
            return True
        if self._args.initial_mode not in ("mapping", "relocation"):
            rospy.logerr("Unsupported initial LIO mode: %s", self._args.initial_mode)
            return False
        return self.switch(self._args.initial_mode, initialize_grid=True)[0]

    def _command(self, mode, initialize_grid):
        base_link_tf = rospy.get_param("/transcar/lio_base_link_tf", False)
        wheel_fusion = (base_link_tf and mode == "relocation"
                        and rospy.get_param("/transcar/lio_wheel_fusion_localization", False))
        return [
            "roslaunch",
            "tile_scheduler_cpp",
            "tile_3d_lio.launch",
            "mode:=" + mode,
            "auto_initialize_grid:=" + str(initialize_grid).lower(),
            "calibration_file:=" + rospy.get_param("/transcar/calibration_file", ""),
            "simulation:=" + str(rospy.get_param("/transcar/simulation", False)).lower(),
            "base_link_tf:=" + str(base_link_tf).lower(),
            "wheel_fusion_enabled:=" + str(wheel_fusion).lower(),
            "rviz:=" + str(self._args.rviz).lower(),
            "binary_map:=" + str(self._args.binary_map).lower(),
            "map_relative_dir:=" + self._args.map_relative_dir,
            "relocation_map_name:=" + self._args.relocation_map_name,
            "map_directory:=" + self._args.map_directory,
            "binary_map_base_name:=" + self._args.binary_map_base_name,
            "binary_map_resolution:=" + str(self._args.binary_map_resolution),
            "map_topic:=" + self._args.map_topic,
        ]

    def _stop_locked(self):
        process = self._process
        self._process = None
        if process is None or process.poll() is not None:
            return
        try:
            os.killpg(os.getpgid(process.pid), signal.SIGINT)
            process.wait(timeout=8.0)
        except subprocess.TimeoutExpired:
            rospy.logwarn("LIO mode process did not stop after SIGINT; sending SIGTERM")
            os.killpg(os.getpgid(process.pid), signal.SIGTERM)
            try:
                process.wait(timeout=3.0)
            except subprocess.TimeoutExpired:
                rospy.logerr("LIO mode process did not stop after SIGTERM; sending SIGKILL")
                os.killpg(os.getpgid(process.pid), signal.SIGKILL)
                process.wait(timeout=2.0)
        except ProcessLookupError:
            pass

    def switch(self, mode, initialize_grid=False):
        with self._lock:
            if mode == "relocation" and mode == self._mode and self._process is not None and self._process.poll() is None:
                try:
                    rospy.wait_for_service("/lio/set_loc_map", timeout=0.5)
                    return True, "already in " + mode + " mode"
                except rospy.ROSException:
                    rospy.logwarn("Localization service is unavailable; restarting its nodes")

            previous_mode = self._mode
            self._stop_locked()
            self._mode = "idle"
            self._mode_pub.publish(String(data="idle"))
            if mode == "idle":
                return True, "entered idle mode"
            rospy.loginfo("Starting LIO mode: %s (previous=%s)", mode, previous_mode or "none")
            try:
                self._process = subprocess.Popen(
                    self._command(mode, initialize_grid),
                    start_new_session=True,
                )
            except OSError as exc:
                self._mode = ""
                return False, "failed to start %s mode: %s" % (mode, exc)

            time.sleep(1.0)
            return_code = self._process.poll()
            if return_code is not None:
                self._process = None
                self._mode = ""
                return False, "%s mode exited immediately with code %d" % (mode, return_code)

            required_service = "/lio/get_3dmap" if mode == "mapping" else "/lio/set_loc_map"
            try:
                # WSL can spend longer resolving ROS packages on a mounted Windows workspace.
                ready_timeout = 90.0 if rospy.get_param("/transcar/simulation", False) else 15.0
                rospy.wait_for_service(required_service, timeout=ready_timeout)
            except (rospy.ROSException, rospy.ROSInterruptException) as exc:
                self._stop_locked()
                return False, "%s did not become ready: %s" % (mode, exc)

            self._mode = mode
            self._mode_pub.publish(String(data=mode))
            return True, "entered " + mode + " mode"

    def _enter_mapping(self, _request):
        success, message = self.switch("mapping")
        return TriggerResponse(success=success, message=message)

    def _enter_localization(self, _request):
        success, message = self.switch("relocation")
        return TriggerResponse(success=success, message=message)

    def _enter_idle(self, _request):
        success, message = self.switch("idle")
        return TriggerResponse(success=success, message=message)

    def stop(self):
        with self._lock:
            self._stop_locked()
            self._mode = ""


def parse_args():
    parser = argparse.ArgumentParser(description="Switch Super-LIO mapping/localization nodes")
    parser.add_argument("--initial-mode", default="relocation")
    parser.add_argument("--rviz", default="false")
    parser.add_argument("--binary-map", default="true")
    parser.add_argument("--map-relative-dir", default="map")
    parser.add_argument("--relocation-map-name", default="loc_map.pcd")
    parser.add_argument("--map-directory", required=True)
    parser.add_argument("--binary-map-base-name", default="map")
    parser.add_argument("--binary-map-resolution", type=float, default=0.1)
    parser.add_argument("--map-topic", default="/map")
    parsed, _ = parser.parse_known_args(rospy.myargv(argv=sys.argv)[1:])
    parsed.rviz = str(parsed.rviz).lower() in ("1", "true", "yes", "on")
    parsed.binary_map = str(parsed.binary_map).lower() in ("1", "true", "yes", "on")
    return parsed


def main():
    rospy.init_node("tile_lio_mode_manager", anonymous=False)
    manager = LioModeManager(parse_args())
    if not manager.start_initial_mode():
        return 1
    rospy.loginfo("LIO mode manager ready")
    rospy.spin()
    return 0


if __name__ == "__main__":
    sys.exit(main())

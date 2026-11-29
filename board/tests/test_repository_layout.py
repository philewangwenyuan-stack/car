from collections import defaultdict
import os
from pathlib import Path
import re
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
SCHEDULER = ROOT / "ros/scheduler/src"


class RepositoryLayoutTests(unittest.TestCase):
    def test_active_ros_packages_are_present_and_unique(self):
        packages = defaultdict(list)
        for workspace in (ROOT / "ros/navigation/src", SCHEDULER, ROOT / "ros/simulation/src"):
            self.assertTrue((workspace / "CMakeLists.txt").is_file(), workspace)
            for path, children, files in os.walk(workspace):
                if "CATKIN_IGNORE" in files:
                    children.clear()
                    continue
                directory = Path(path)
                manifest = directory / "package.xml"
                if directory.name == "livox_ros_driver2" and not manifest.exists():
                    manifest = directory / "package_ROS1.xml"
                if manifest.is_file():
                    package = ET.parse(manifest).getroot()
                    self.assertNotIn("slamware_ros_sdk", [element.text for element in package], manifest)
                    packages[package.findtext("name")].append(directory)
                    children.clear()

        duplicates = {name: paths for name, paths in packages.items() if len(paths) > 1}
        self.assertFalse(duplicates)
        for name in ("livox_ros_driver2", "local_planner", "pcd2pgm", "super_lio",
                     "tile_scheduler_cpp", "transcar_sim"):
            self.assertIn(name, packages)

    def test_real_launch_uses_livox_and_super_lio(self):
        launches = SCHEDULER / "tile_scheduler_cpp/launch"
        robot = ET.parse(launches / "real_robot.launch")
        self.assertIsNotNone(robot.find(".//node[@pkg='livox_ros_driver2']"))
        self.assertIsNotNone(robot.find(".//include[@file='$(find tile_scheduler_cpp)/launch/scheduler_cpp.launch']"))
        scheduler = ET.parse(launches / "scheduler_cpp.launch")
        self.assertIsNotNone(scheduler.find(".//node[@type='lio_mode_manager.py']"))
        for launch in (robot, scheduler):
            self.assertIsNone(launch.find(".//node[@pkg='slamware_ros_sdk']"))

    def test_local_sim_dry_run_resolves_moved_configuration_and_maps(self):
        command = [sys.executable, str(ROOT / "scripts/local_sim.py"),
                   "--dry-run", "--offline", "--scene", "two_floor"]
        output = subprocess.check_output(command, cwd=ROOT / "ros", text=True)
        configuration = ROOT / "ros/simulation/src/transcar_sim/config/local_scheduler.yaml"
        lio = ROOT / "ros/navigation/src/3dLocAndMap/Super-LIO/src/super_lio"
        relative = re.search(r"map_relative_dir:=(\S+)", output)[1]
        self.assertIn(f"scheduler_config:={configuration}", output)
        self.assertTrue(configuration.is_file())
        self.assertEqual((lio / relative).resolve(), ROOT / "maps/two_floor")

    def test_real_launch_gives_wheel_odometry_exclusive_default_ownership(self):
        launches = SCHEDULER / "tile_scheduler_cpp/launch"
        robot = ET.parse(launches / "real_robot.launch")
        self.assertEqual(robot.find("./arg[@name='continuous_odom_tf']").get("default"), "true")
        relay = robot.find("./node[@name='navigation_odom']")
        self.assertEqual(relay.get("if"), "$(eval arg('original_navigation') or not arg('continuous_odom_tf'))")
        include = robot.find("./include[@file='$(find tile_scheduler_cpp)/launch/scheduler_cpp.launch']")
        self.assertEqual(include.find("./arg[@name='continuous_odom_tf']").get("value"),
                         "$(eval arg('continuous_odom_tf') and not arg('original_navigation'))")
        scheduler = ET.parse(launches / "scheduler_cpp.launch")
        self.assertEqual(scheduler.find("./param[@name='/transcar/continuous_odom_tf']").get("value"),
                         "$(arg continuous_odom_tf)")
        lio = ET.parse(launches / "tile_3d_lio.launch")
        self.assertEqual(lio.find("./param[@name='/lio/ros/publish_tf']").get("value"),
                         "$(arg publish_tf)")


if __name__ == "__main__":
    unittest.main()

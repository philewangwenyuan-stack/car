"""Paths shared by board build and launch helpers."""

from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
NAVIGATION_WORKSPACE = ROOT / "ros/navigation"
SCHEDULER_WORKSPACE = ROOT / "ros/scheduler"
SIMULATION_WORKSPACE = ROOT / "ros/simulation"

SUPER_LIO = NAVIGATION_WORKSPACE / "src/3dLocAndMap/Super-LIO/src/super_lio"
SCHEDULER = SCHEDULER_WORKSPACE / "src/tile_scheduler_cpp"
SIMULATION = SIMULATION_WORKSPACE / "src/transcar_sim"

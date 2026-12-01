#!/usr/bin/env python3
"""Run a 20 Hz rear-axle closed loop against the compiled acados backend."""
import argparse
import csv
import ctypes as ct
import json
import math
from pathlib import Path
import statistics


def fields(names):
    return [(name, ct.c_double) for name in names.split()]


class Pose(ct.Structure):
    _fields_ = fields("x y yaw")


class State(ct.Structure):
    _fields_ = Pose._fields_ + fields("speed steering")


class Obstacle(ct.Structure):
    _fields_ = fields("x y")


class Config(ct.Structure):
    _fields_ = fields("wheelbase max_forward max_reverse max_steering acceleration deceleration "
                      "steering_rate rear front right left clearance")


class Result(ct.Structure):
    _fields_ = [("samples", State * 21)] + fields("preparation_ms feedback_ms") + [("status", ct.c_int)]


def bind(library):
    backend = ct.CDLL(str(library))
    backend.transcar_acados_abi.restype = ct.c_int
    if backend.transcar_acados_abi() != 1:
        raise ValueError("Unexpected solver ABI")
    backend.transcar_acados_create.argtypes = [ct.POINTER(Config)]
    backend.transcar_acados_create.restype = ct.c_void_p
    backend.transcar_acados_destroy.argtypes = [ct.c_void_p]
    backend.transcar_acados_destroy.restype = None
    backend.transcar_acados_reset.argtypes = [ct.c_void_p]
    backend.transcar_acados_reset.restype = None
    backend.transcar_acados_solve.argtypes = [ct.c_void_p, ct.POINTER(State), ct.POINTER(Pose), ct.c_size_t,
                                            ct.POINTER(Obstacle), ct.c_size_t, ct.c_int, ct.POINTER(Result)]
    backend.transcar_acados_solve.restype = ct.c_bool
    return backend


def arc(origin, length, curvature, direction):
    poses = []
    for index in range(1, 81):
        travel = direction * length * index / 80
        yaw = origin.yaw + travel * curvature
        poses.append(Pose(origin.x + (math.sin(yaw)-math.sin(origin.yaw))/curvature,
                          origin.y + (math.cos(origin.yaw)-math.cos(yaw))/curvature, yaw))
    return poses


def run(backend, solver, config, motion, obstacles, initial, output, corridor_half_width=None):
    state = initial
    samples, cycles, rejected_status, elapsed = [], [], None, 0.0
    min_wall_clearance = None
    for direction, length, curvature in motion:
        backend.transcar_acados_reset(solver)
        path = arc(state, length, curvature, direction or 1)
        target = path[-1]
        cursor = 0
        for _ in range(1200):
            error = math.hypot(state.x-target.x, state.y-target.y)
            heading = abs(math.remainder(state.yaw-target.yaw, math.tau))
            if error < 0.035 and heading < 0.045 and abs(state.speed) < 0.024:
                break
            cursor = min(range(cursor, len(path)), key=lambda i: math.hypot(state.x-path[i].x, state.y-path[i].y))
            cursor = min(cursor, len(path)-1)
            plan = (Pose * (len(path)-cursor+1))(Pose(state.x, state.y, state.yaw), *path[cursor:])
            result = Result()
            if not backend.transcar_acados_solve(solver, state, plan, len(plan), obstacles, len(obstacles), direction, result):
                rejected_status = result.status
                break
            command = result.samples[1]
            cycles.append(result.preparation_ms + result.feedback_ms)
            assert -config.deceleration*0.05-1e-4 <= command.speed-state.speed <= config.acceleration*0.05+1e-4
            assert abs(command.steering-state.steering) <= config.steering_rate*0.05+1e-4
            for substep in range(10):
                fraction = (substep+0.5)/10
                velocity = state.speed + (command.speed-state.speed)*fraction
                steering = state.steering + (command.steering-state.steering)*fraction
                state.x += velocity*math.cos(state.yaw)*0.005
                state.y += velocity*math.sin(state.yaw)*0.005
                state.yaw += velocity*math.tan(steering)*0.005/config.wheelbase
                if corridor_half_width:
                    furthest = max(abs(state.y + x*math.sin(state.yaw) + y*math.cos(state.yaw))
                                   for x in (config.rear, config.front) for y in (config.right, config.left))
                    clearance = corridor_half_width-furthest
                    min_wall_clearance = clearance if min_wall_clearance is None else min(clearance, min_wall_clearance)
            state.speed, state.steering = command.speed, command.steering
            elapsed += 0.05
            samples.append((elapsed, state.x, state.y, state.yaw, state.speed, state.steering,
                            path[cursor].x, path[cursor].y, direction, cycles[-1]))
        if rejected_status is not None or error >= 0.035 or heading >= 0.045 or abs(state.speed) >= 0.024:
            break
        state.speed = 0.0  # Match the stop confirmation required before a gear change.
    with output.open("w", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(("time_s", "x_m", "y_m", "yaw_rad", "speed_mps", "steering_rad",
                         "reference_x_m", "reference_y_m", "gear", "solve_ms"))
        writer.writerows(samples)
    clear = min_wall_clearance is None or min_wall_clearance >= config.clearance
    return dict(passed=clear and rejected_status is None and error < 0.035 and heading < 0.045 and abs(state.speed) < 0.024,
                cycles=len(cycles), rejected_status=rejected_status, final_error_m=error, final_yaw_deg=math.degrees(heading),
                median_ms=statistics.median(cycles) if cycles else None,
                p95_ms=sorted(cycles)[math.ceil(0.95*len(cycles))-1] if cycles else None,
                max_ms=max(cycles) if cycles else None, over_50ms=sum(t > 50 for t in cycles),
                min_wall_clearance_m=min_wall_clearance)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("library", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    backend = bind(args.library)
    config = Config(1.2, 0.25, 0.20, 0.78, 0.25, 0.30, 0.38, -0.65, 1.57, -0.555, 0.555, 0.025)
    solver = backend.transcar_acados_create(config)
    if not solver:
        raise RuntimeError("Could not initialize solver")
    try:
        wall = (Obstacle * 60)(*(Obstacle(-2.0 + i*0.12, y) for i in range(30) for y in (-0.93, 0.93)))
        results = {
            "transport": run(backend, solver, config, [(0, 1.4, 0.38)], (Obstacle * 0)(),
                             State(), args.output/"transport.csv"),
            "reverse_forward_corridor": run(backend, solver, config, [(-1, 0.7, 0.30), (1, 0.9, 0.43)],
                                            wall, State(), args.output/"reverse-forward.csv", corridor_half_width=0.93),
        }
        backend.transcar_acados_reset(solver)
        blocking_wall = (Obstacle * 13)(*(Obstacle(1.49, i*0.10) for i in range(-6, 7)))
        plan = (Pose * 3)(Pose(0, 0, 0), Pose(0.2, 0, 0), Pose(0.4, 0, 0))
        accepted = backend.transcar_acados_solve(solver, State(), plan, len(plan), blocking_wall,
                                                len(blocking_wall), 1, Result())
        results["blocked_footprint"] = {"passed": not accepted}
        moving_in_reverse = State(0, 0, 0, -0.10, 0)
        accepted = backend.transcar_acados_solve(solver, moving_in_reverse, plan, len(plan), None, 0, 1, Result())
        results["reject_direction_change_while_moving"] = {"passed": not accepted}
        recovery = Result()
        accepted = backend.transcar_acados_solve(solver, State(), plan, len(plan), None, 0, 1, recovery)
        results["recovery_after_rejection"] = {"passed": accepted and recovery.samples[1].speed > 0}
    finally:
        backend.transcar_acados_destroy(solver)
    summary = json.dumps(results, indent=2)
    (args.output/"results.json").write_text(summary+"\n")
    print(summary)
    return 0 if all(entry["passed"] for entry in results.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())

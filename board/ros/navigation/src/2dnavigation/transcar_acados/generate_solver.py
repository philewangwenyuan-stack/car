#!/usr/bin/env python3
"""Generate the acados C solver for the rear-axle car model."""
import sys
from pathlib import Path

import casadi as ca
import future_fstrings
import numpy as np

# acados 0.4.4 uses this source encoding. Register explicitly for offline
# dependencies on PYTHONPATH, where Python does not process .pth files.
future_fstrings.register()
from acados_template import AcadosModel, AcadosOcp, AcadosOcpSolver


def generate(directory):
    model = AcadosModel()
    model.name = "transcar_bicycle"
    model.x = ca.SX.sym("x", 5)
    model.xdot = ca.SX.sym("xdot", 5)
    model.u = ca.SX.sym("u", 2)
    model.p = ca.SX.sym("p", 21)
    x, y, yaw, speed, steering = (model.x[i] for i in range(5))
    model.f_expl_expr = ca.vertcat(
        speed * ca.cos(yaw), speed * ca.sin(yaw),
        speed * ca.tan(steering) / model.p[0], model.u[0], model.u[1],
    )
    model.f_impl_expr = model.xdot - model.f_expl_expr
    # In each stage, keep the padded footprint in the free half-plane of
    # the nearest occupied cell on each side of the reference pose.
    rows = []
    for side in range(4):
        k = 5 + side * 4
        nx, ny, boundary, active = (model.p[k + j] for j in range(4))
        for px in (model.p[1], model.p[2]):
            for py in (model.p[3], model.p[4]):
                wx = x + px * ca.cos(yaw) - py * ca.sin(yaw)
                wy = y + px * ca.sin(yaw) + py * ca.cos(yaw)
                rows.append(1 + active * (boundary - nx * wx - ny * wy - 1))
    model.con_h_expr = ca.vertcat(*rows)
    model.con_h_expr_e = model.con_h_expr

    ocp = AcadosOcp()
    ocp.model = model
    ocp.solver_options.N_horizon = 20
    ocp.parameter_values = np.r_[1.2, -0.65, 1.57, -0.555, 0.555, np.zeros(16)]
    ocp.cost.cost_type = "LINEAR_LS"
    ocp.cost.cost_type_e = "LINEAR_LS"
    ocp.cost.Vx = np.vstack((np.eye(5), np.zeros((2, 5))))
    ocp.cost.Vu = np.vstack((np.zeros((5, 2)), np.eye(2)))
    ocp.cost.Vx_e = np.eye(5)
    # Tracking weight order: x and y [m], yaw [rad], speed [m/s], steer [rad],
    # acceleration [m/s²], steer rate [rad/s]. The terminal weights bring
    # the car to the reference heading and down to the reference speed.
    ocp.cost.W = np.diag([80.0, 80.0, 30.0, 12.0, 0.8, 0.3, 0.6])
    ocp.cost.W_e = np.diag([180.0, 180.0, 110.0, 22.0, 0.8])
    ocp.cost.yref = np.zeros(7)
    ocp.cost.yref_e = np.zeros(5)
    ocp.constraints.x0 = np.zeros(5)
    ocp.constraints.idxbx = np.array([3, 4])
    ocp.constraints.idxbx_e = np.array([3, 4])
    # Safe defaults for the generated solver. Runtime sets each stage from
    # the active ROS vehicle limits and the direction of the path segment.
    ocp.constraints.lbx = ocp.constraints.lbx_e = np.array([-0.20, -0.78])
    ocp.constraints.ubx = ocp.constraints.ubx_e = np.array([0.25, 0.78])
    ocp.constraints.idxbu = np.array([0, 1])
    ocp.constraints.lbu = np.array([-0.30, -0.38])
    ocp.constraints.ubu = np.array([0.25, 0.38])
    ocp.constraints.lh = ocp.constraints.lh_e = np.zeros(len(rows))
    ocp.constraints.uh = ocp.constraints.uh_e = np.full(len(rows), 50.0)
    # These planes approximate the occupied cells. Slack lets RTI move
    # around a corner without getting trapped by a change of separating side.
    # The runtime checks the exact oriented rectangle against occupied cells.
    ocp.constraints.idxsh = ocp.constraints.idxsh_e = np.arange(len(rows))
    ocp.cost.zl = ocp.cost.zu = ocp.cost.zl_e = ocp.cost.zu_e = np.full(len(rows), 30.0)
    ocp.cost.Zl = ocp.cost.Zu = ocp.cost.Zl_e = ocp.cost.Zu_e = np.full(len(rows), 300.0)
    # The first interval matches the command period. Coarser intervals extend
    # the preview to 4.80 s with only 20 shooting intervals.
    ocp.solver_options.time_steps = np.r_[0.05, np.full(19, 0.25)]
    ocp.solver_options.tf = float(sum(ocp.solver_options.time_steps))
    ocp.solver_options.integrator_type = "ERK"
    ocp.solver_options.nlp_solver_type = "SQP_RTI"
    ocp.solver_options.qp_solver = "PARTIAL_CONDENSING_HPIPM"
    ocp.solver_options.qp_solver_cond_N = 10
    ocp.solver_options.hpipm_mode = "ROBUST"
    ocp.solver_options.hessian_approx = "GAUSS_NEWTON"
    ocp.solver_options.print_level = 0
    ocp.code_export_directory = str(directory / "generated")
    AcadosOcpSolver.generate(ocp, json_file=str(directory / "ocp.json"))


if __name__ == "__main__":
    generate(Path(sys.argv[1]).resolve())

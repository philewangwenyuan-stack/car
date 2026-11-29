#!/usr/bin/env python3

from pickle import TRUE

import rospy
from std_msgs.msg import Bool, Float32MultiArray, ColorRGBA
from geometry_msgs.msg import PoseStamped, Point
from nav_msgs.msg import Path, OccupancyGrid
import threading
import time
import numpy as np
from visualization_msgs.msg import Marker, MarkerArray
from tf.transformations import quaternion_from_euler
import casadi as ca


def distance_global(c1, c2):
    return np.sqrt((c1[0] - c2[0]) * (c1[0] - c2[0]) + (c1[1] - c2[1]) * (c1[1] - c2[1]))


class Local_Planner():
    def __init__(self):
        self.replan_period = rospy.get_param('/local_planner/replan_period', 0.05)

        self.chassis_type = rospy.get_param('/local_planner/chassis_type', 'ackermann')
        rospy.loginfo("[Local Planner] Using %s chassis type", self.chassis_type)

        self.wheelbase = rospy.get_param('/local_planner/wheelbase', 1.2)
        self.car_width = rospy.get_param('/local_planner/car_width', 0.94)
        self.car_length = rospy.get_param('/local_planner/car_length', 1.6)
        self.z = rospy.get_param('/local_planner/z', 0.0)
        self.N = rospy.get_param('/local_planner/N', 25)
        self.base_max_speed = rospy.get_param('/local_planner/max_speed', 0.6)
        self.base_min_speed = rospy.get_param('/local_planner/min_speed', 0.2)
        self.max_steer_angle = rospy.get_param('/local_planner/max_steer_angle', 0.8)
        self.max_steer_rate = rospy.get_param('/local_planner/max_steer_rate', 3.14)
        self.max_acceleration = rospy.get_param('/local_planner/max_acceleration', 0.2)
        self.publish_vis = rospy.get_param('/local_planner/publish_vis', True)

        self.T = 0.15
        self.min_speed = self.base_min_speed
        self.max_speed = self.base_max_speed

        self.goal_state = np.zeros([self.N, 3])
        self.curr_state = None
        self.global_path = None

        self.weight = [0.5, 0.5]
        self.weight_delta = [0.5, 1.0]
        self.position_weight = 6.0
        self.angle_weight = 8.0
        self.steering_smooth_weight = 1.0
        self.continuity_weight = [0.0, 0.0]   # 重规划间首步控制连续性权重 [v, delta]，抑制速度跳变

        self.adaptive_gain_enabled = False
        self.cross_track_error_threshold = 0.5
        self.gain_increase_factor = 1.0

        self.last_input = []
        self.last_state = []
        self.mpc_success = None

        self.curr_pose_lock = threading.Lock()
        self.global_path_lock = threading.Lock()

        self.goal_pos = []

        self.__timer_replan = rospy.Timer(rospy.Duration(self.replan_period), self.__replan_cb)

        self.__sub_goal_pos = rospy.Subscriber('/move_base_simple/goal', PoseStamped, self.__goal_goal_cb, queue_size=10)

        self.__sub_curr_state = rospy.Subscriber('/curr_state', Float32MultiArray, self.__curr_pose_cb, queue_size=10)

        self.__sub_goal = rospy.Subscriber('/move_base/GlobalPlanner/plan', Path, self.__global_path_cb, queue_size=10)

        self.__pub_local_path_vis = rospy.Publisher('/pub_path_vis', Marker, queue_size=10)

        self.__pub_local_path = rospy.Publisher('/local_path', Path, queue_size=10)

        self.__pub_local_plan = rospy.Publisher('/local_plan', Float32MultiArray, queue_size=10)

        self.__pub_start = rospy.Publisher('/cmd_move', Bool, queue_size=10)

    def __goal_goal_cb(self, msg):
        self.goal_pos.append(msg.pose.position)

    def __curr_pose_cb(self, data):
        self.curr_pose_lock.acquire()
        self.curr_state = np.zeros(3)
        self.curr_state[0] = data.data[0]
        self.curr_state[1] = data.data[1]
        self.curr_state[2] = data.data[2]
        self.curr_pose_lock.release()

    def __replan_cb(self, event=None):
        self.curr_pose_lock.acquire()
        self.global_path_lock.acquire()

        goal_point = None
        reached_goal = False
        dist_to_goal = float('inf')

        if len(self.goal_pos) > 0:
            latest_goal = self.goal_pos[-1]
            goal_point = np.array([latest_goal.x, latest_goal.y, 0.0])
        elif self.global_path is not None and self.global_path.shape[0] > 0:
            goal_point = self.global_path[-1, :3]

        if self.curr_state is not None and goal_point is not None:
            dist_to_goal = distance_global(self.curr_state, goal_point)
            if dist_to_goal <= 0.05:
                reached_goal = True
                rospy.loginfo_throttle(1.0, "[Local Planner] Reached goal, distance: %.3f m", dist_to_goal)

        self.curr_pose_lock.release()
        self.global_path_lock.release()

        if reached_goal:
            cmd_move = Bool()
            cmd_move.data = False
            self.__pub_start.publish(cmd_move)
            return

        self.global_path_lock.acquire()
        path_exists = self.global_path is not None
        self.global_path_lock.release()

        if not path_exists:
            rospy.logwarn_throttle(1.0, "[Local Planner] No global path available")
            return

        if self.choose_goal_state():
            states_sol, input_sol = self.MPC_cbf()

            cmd_move = Bool()
            self.curr_pose_lock.acquire()
            if goal_point is not None and self.curr_state is not None:
                cmd_move.data = distance_global(self.curr_state, goal_point) > 0.05
            else:
                cmd_move.data = True
            self.curr_pose_lock.release()
            self.__pub_start.publish(cmd_move)
            self.__publish_local_plan(input_sol, states_sol)
        else:
            rospy.logwarn_throttle(1.0, "[Local Planner] Failed to choose goal state")

    def __global_path_cb(self, path):
        self.global_path_lock.acquire()
        size = len(path.poses)
        if size > 0:
            self.global_path = np.zeros([size, 3])
            for i in range(size):
                self.global_path[i, 0] = path.poses[i].pose.position.x
                self.global_path[i, 1] = path.poses[i].pose.position.y
                if i < size - 1:
                    dx = path.poses[i+1].pose.position.x - path.poses[i].pose.position.x
                    dy = path.poses[i+1].pose.position.y - path.poses[i].pose.position.y
                    self.global_path[i, 2] = np.arctan2(dy, dx)
                else:
                    self.global_path[i, 2] = self.global_path[i-1, 2] if i > 0 else 0
        self.global_path_lock.release()

    def __publish_local_plan(self, input_sol, state_sol):
        local_path = Path()
        local_plan = Float32MultiArray()
        local_path_vis = Marker()

        local_path_vis.header.stamp = rospy.Time.now()
        local_path.header.stamp = rospy.Time.now()

        local_path.header.frame_id = "map"

        n_controls = input_sol.shape[0] if input_sol is not None else 0
        n_states = state_sol.shape[0] if state_sol is not None else 0

        for i in range(self.N):
            if i < n_states:
                this_pose_stamped = PoseStamped()
                this_pose_stamped.pose.position.x = state_sol[i, 0]
                this_pose_stamped.pose.position.y = state_sol[i, 1]
                this_pose_stamped.pose.position.z = self.z
                this_pose_stamped.pose.orientation.x = 0
                this_pose_stamped.pose.orientation.y = 0
                this_pose_stamped.pose.orientation.z = 0
                this_pose_stamped.pose.orientation.w = 1
                this_pose_stamped.header.seq = i
                this_pose_stamped.header.stamp = rospy.Time.now()
                this_pose_stamped.header.frame_id = "map"
                local_path.poses.append(this_pose_stamped)

            if i < n_controls:
                local_plan.data.append(float(input_sol[i, 0]))
                local_plan.data.append(float(input_sol[i, 1]))

        self.__pub_local_path.publish(local_path)
        self.__pub_local_plan.publish(local_plan)

        if self.publish_vis:
            self.__publish_visualization(state_sol)

    def __publish_visualization(self, state_sol):
        local_path_vis = Marker()
        local_path_vis.type = Marker.LINE_LIST
        local_path_vis.scale.x = 0.05
        local_path_vis.color.g = local_path_vis.color.b = local_path_vis.color.a = 1.0
        local_path_vis.header.stamp = rospy.Time.now()
        local_path_vis.header.frame_id = "map"

        color = ColorRGBA()
        color.r = 1
        color.g = 0.82
        color.b = 0.1
        color.a = 1
        w = self.car_width
        l = self.car_length

        for i in range(self.N - 1):
            pt = Point()
            pt.x = state_sol[i, 0]
            pt.y = state_sol[i, 1]
            pt.z = self.z

            x_diff = state_sol[i+1, 0] - state_sol[i, 0]
            y_diff = state_sol[i+1, 1] - state_sol[i, 1]
            theta = np.arctan2(y_diff, x_diff) if (x_diff != 0 or y_diff != 0) else 0

            p1 = Point(); p1.z = pt.z - 0.01
            p1.x = 0.5 * (l * np.cos(theta) - w * np.sin(theta)) + pt.x
            p1.y = 0.5 * (l * np.sin(theta) + w * np.cos(theta)) + pt.y

            p2 = Point(); p2.z = pt.z - 0.01
            p2.x = 0.5 * (-l * np.cos(theta) - w * np.sin(theta)) + pt.x
            p2.y = 0.5 * (-l * np.sin(theta) + w * np.cos(theta)) + pt.y

            p3 = Point(); p3.z = pt.z - 0.01
            p3.x = 0.5 * (-l * np.cos(theta) + w * np.sin(theta)) + pt.x
            p3.y = 0.5 * (-l * np.sin(theta) - w * np.cos(theta)) + pt.y

            p4 = Point(); p4.z = pt.z - 0.01
            p4.x = 0.5 * (l * np.cos(theta) + w * np.sin(theta)) + pt.x
            p4.y = 0.5 * (l * np.sin(theta) - w * np.cos(theta)) + pt.y

            for p in [p1, p2, p2, p3, p3, p4, p4, p1]:
                local_path_vis.points.append(p)
                local_path_vis.colors.append(color)

        self.__pub_local_path_vis.publish(local_path_vis)

    def choose_goal_state(self):
        self.curr_pose_lock.acquire()
        self.global_path_lock.acquire()
        if self.global_path is None or self.curr_state is None:
            self.curr_pose_lock.release()
            self.global_path_lock.release()
            return False

        waypoint_num = self.global_path.shape[0]

        distances = np.array([distance_global(self.curr_state, self.global_path[i]) for i in range(waypoint_num)])
        closest_idx = int(np.argmin(distances))

        cross_track_error = distances[closest_idx]
        self.adjust_gains_based_on_error(cross_track_error)

        max_path_curvature = self.calculate_max_path_curvature(closest_idx, waypoint_num)
        self.adjust_speed_based_on_curvature(max_path_curvature)

        # 弧长均匀采样：对密集样条路径更鲁棒
        cumul_dist = np.zeros(waypoint_num)
        for i in range(1, waypoint_num):
            cumul_dist[i] = cumul_dist[i-1] + distance_global(self.global_path[i-1, :2], self.global_path[i, :2])

        remaining_arc = cumul_dist[closest_idx:] - cumul_dist[closest_idx]
        total_remaining = remaining_arc[-1] if len(remaining_arc) > 0 else 0.0

        step_dist = self.max_speed * self.T

        num_list = []
        for i in range(self.N):
            target_dist = (i + 1) * step_dist
            if target_dist >= total_remaining or total_remaining < 1e-6:
                num_list.append(waypoint_num - 1)
            else:
                local_idx = int(np.searchsorted(remaining_arc, target_dist))
                global_idx = min(closest_idx + local_idx, waypoint_num - 1)
                num_list.append(global_idx)

        for k in range(self.N):
            self.goal_state[k, :2] = self.global_path[num_list[k], :2]

        self.smooth_goal_orientations(num_list)

        # 路径剩余太短时，从当前位置线性插值到终点
        if total_remaining < step_dist * 2:
            end_point = self.global_path[-1, :]
            for i in range(self.N):
                alpha = float(i + 1) / self.N
                self.goal_state[i, 0] = self.curr_state[0] + alpha * (end_point[0] - self.curr_state[0])
                self.goal_state[i, 1] = self.curr_state[1] + alpha * (end_point[1] - self.curr_state[1])
                if i < self.N - 1:
                    dx = self.goal_state[i+1, 0] - self.goal_state[i, 0]
                    dy = self.goal_state[i+1, 1] - self.goal_state[i, 1]
                    if dx != 0 or dy != 0:
                        self.goal_state[i, 2] = np.arctan2(dy, dx)
                    else:
                        self.goal_state[i, 2] = self.curr_state[2]

        self.curr_pose_lock.release()
        self.global_path_lock.release()
        return True

    def calculate_max_path_curvature(self, start_idx, waypoint_num):
        max_curvature = 0.0
        look_ahead_steps = min(self.N, waypoint_num - start_idx)

        for i in range(look_ahead_steps):
            idx = min(start_idx + i, waypoint_num - 1)
            curvature = self.calculate_curvature(idx, waypoint_num)
            if curvature > max_curvature:
                max_curvature = curvature

        return max_curvature

    def adjust_speed_based_on_curvature(self, max_curvature):
        if max_curvature > 0.5:
            self.max_speed = self.base_max_speed * 0.4
        elif max_curvature > 0.2:
            self.max_speed = self.base_max_speed * 0.6
        elif max_curvature > 0.1:
            self.max_speed = self.base_max_speed * 0.8
        else:
            self.max_speed = self.base_max_speed

        self.min_speed = self.base_min_speed * (self.max_speed / self.base_max_speed)

        rospy.logdebug_throttle(1.0, "[Local Planner] Max curvature: %.3f, Speed: %.2f m/s",
                               max_curvature, self.max_speed)

    def adjust_gains_based_on_error(self, cross_track_error):
        if not self.adaptive_gain_enabled:
            return

        if cross_track_error > self.cross_track_error_threshold:
            self.position_weight = 12.0 * self.gain_increase_factor
            self.angle_weight = 8.0 * self.gain_increase_factor
        else:
            self.position_weight = 12.0
            self.angle_weight = 8.0

    def calculate_curvature(self, idx, waypoint_num):
        # 使用间隔步长而非相邻点，避免密集样条路径曲率计算过于敏感
        step = max(1, waypoint_num // 50)
        i_prev = max(0, idx - step)
        i_next = min(waypoint_num - 1, idx + step)
        if i_prev == idx or i_next == idx:
            return 0.0

        x_prev, y_prev = self.global_path[i_prev, :2]
        x_curr, y_curr = self.global_path[idx, :2]
        x_next, y_next = self.global_path[i_next, :2]

        dx1 = x_curr - x_prev
        dy1 = y_curr - y_prev
        dx2 = x_next - x_curr
        dy2 = y_next - y_curr

        dot = dx1 * dx2 + dy1 * dy2
        mag1 = np.sqrt(dx1**2 + dy1**2)
        mag2 = np.sqrt(dx2**2 + dy2**2)

        if mag1 < 0.001 or mag2 < 0.001:
            return 0.0

        cos_theta = dot / (mag1 * mag2)
        cos_theta = max(-1.0, min(1.0, cos_theta))
        theta = np.arccos(cos_theta)

        return theta / max(mag1, mag2)

    def smooth_goal_orientations(self, num_list):
        waypoint_num = self.global_path.shape[0]

        path_orientations = np.zeros(waypoint_num)
        for i in range(waypoint_num):
            if i < waypoint_num - 1:
                dx = self.global_path[i+1, 0] - self.global_path[i, 0]
                dy = self.global_path[i+1, 1] - self.global_path[i, 1]
                if dx != 0 or dy != 0:
                    path_orientations[i] = np.arctan2(dy, dx)
                else:
                    path_orientations[i] = path_orientations[max(0, i-1)]
            else:
                path_orientations[i] = path_orientations[max(0, i-1)]

        # 自适应窗口大小：根据路径点密度调整，覆盖约0.5m弧长
        if waypoint_num > 1:
            total_len = sum(distance_global(self.global_path[i, :2], self.global_path[i+1, :2])
                           for i in range(waypoint_num - 1))
            avg_pt_dist = total_len / (waypoint_num - 1)
            window_size = max(3, int(round(0.5 / max(avg_pt_dist, 0.01))))
            window_size = min(window_size, 15)  # 上限避免过度平滑
        else:
            window_size = 3

        smoothed_orientations = np.zeros(len(num_list))

        for i in range(len(num_list)):
            idx = num_list[i]
            start = max(0, idx - window_size // 2)
            end = min(waypoint_num, idx + window_size // 2 + 1)

            window_angles = path_orientations[start:end]
            avg_cos = np.mean(np.cos(window_angles))
            avg_sin = np.mean(np.sin(window_angles))

            smoothed_orientations[i] = np.arctan2(avg_sin, avg_cos)

        self.goal_state[:, 2] = smoothed_orientations

    def MPC_cbf(self):
        self.curr_pose_lock.acquire()
        self.global_path_lock.acquire()

        opti = ca.Opti()

        v_max = self.max_speed
        v_min = self.min_speed
        delta_max = self.max_steer_angle
        ddelta_max = 1.5

        opt_x0 = opti.parameter(3)
        opt_states = opti.variable(self.N + 1, 3)
        opt_controls = opti.variable(self.N, 2)
        v = opt_controls[:, 0]
        delta = opt_controls[:, 1]

        L = self.wheelbase

        def f(x_, u_):
            v_val = u_[0]
            delta_val = u_[1]
            return ca.vertcat(
                v_val * ca.cos(x_[2]),
                v_val * ca.sin(x_[2]),
                v_val / L * ca.tan(delta_val)
            )

        def quadratic(x, A):
            return ca.mtimes([x, A, x.T])

        opti.subject_to(opt_states[0, :] == opt_x0.T)

        dist_to_goal = distance_global(self.curr_state, self.global_path[-1, :2])

        # 接近终点时平滑减速，避免速度边界在 1.0m 处硬切换导致速度跳变
        goal_decel_dist = 1.5    # 开始减速的距离（米）
        goal_reach_thre = 0.05   # 视为到达的距离（米）
        if dist_to_goal >= goal_decel_dist:
            v_ub = v_max
            v_lb = v_min
        else:
            ratio = max(0.0, (dist_to_goal - goal_reach_thre)
                        / max(1e-6, (goal_decel_dist - goal_reach_thre)))
            v_ub = v_max * ratio
            v_lb = v_min * ratio
        opti.subject_to(opti.bounded(v_lb, v, v_ub))

        opti.subject_to(opti.bounded(-delta_max, delta, delta_max))

        for i in range(self.N):
            x_next = opt_states[i, :] + self.T * f(opt_states[i, :], opt_controls[i, :]).T
            opti.subject_to(opt_states[i + 1, :] == x_next)

        dv_max = self.max_acceleration
        for i in range(self.N - 1):
            opti.subject_to(opti.bounded(-dv_max, opt_controls[i+1, 0] - opt_controls[i, 0], dv_max))
            opti.subject_to(opti.bounded(-ddelta_max, opt_controls[i+1, 1] - opt_controls[i, 1], ddelta_max))

        obj = 0
        R = np.diag(self.weight)
        delta_R = np.diag(self.weight_delta)

        for i in range(self.N):
            decay = max(0.3, 1.0 - 0.5 * i / self.N)
            pos_weight = self.position_weight * decay
            angle_w = self.angle_weight * decay
            Q = np.diag([pos_weight, pos_weight, angle_w])

            goal_slice = self.goal_state[i:i+1, :]

            if i < self.N-1:
                obj += quadratic(opt_states[i:i+1, :] - goal_slice, Q)
                obj += quadratic(opt_controls[i:i+1, :], R)
                obj += quadratic(opt_controls[i+1:i+2, :] - opt_controls[i:i+1, :], delta_R)
            else:
                obj += quadratic(opt_states[i:i+1, :] - goal_slice, Q)

        Q_final = np.diag([20.0, 20.0, 8.0])
        obj += quadratic(opt_states[self.N-1:self.N, :] - self.goal_state[self.N-1:self.N, :], Q_final)

        # 重规划间连续性：锚定首步控制量与上次求解首步一致，抑制速度/转向跳变
        if len(self.last_input) > 0:
            last_u0 = np.asarray(self.last_input[0]).flatten()
            obj += (opt_controls[0, 0] - float(last_u0[0]))**2
            obj += (opt_controls[0, 1] - float(last_u0[1]))**2

        opti.minimize(obj)
        opt_setting = {
            'ipopt.max_iter': 200,
            'ipopt.print_level': 0,
            'print_time': 0,
            'ipopt.acceptable_tol': 1e-2,
            'ipopt.acceptable_obj_change_tol': 1e-3,
            'ipopt.warm_start_init_point': 'yes',
            'ipopt.mu_strategy': 'adaptive',
            'ipopt.mu_init': 1e-2,
            'ipopt.nlp_scaling_method': 'gradient-based',
            'ipopt.linear_solver': 'mumps',
            'ipopt.hessian_approximation': 'limited-memory',
            'ipopt.acceptable_iter': 10
        }
        opti.solver('ipopt', opt_setting)

        t_start = time.time()

        if self.curr_state is None:
            rospy.logerr("[Local Planner] curr_state is None, cannot run MPC")
            self.curr_pose_lock.release()
            self.global_path_lock.release()
            u_res = np.zeros([self.N, 2])
            state_res = np.zeros([self.N + 1, 3])
            return state_res, u_res

        if np.any(np.isnan(self.curr_state)) or np.any(np.isinf(self.curr_state)):
            rospy.logerr("[Local Planner] curr_state contains NaN or Inf: %s", str(self.curr_state))
            self.curr_pose_lock.release()
            self.global_path_lock.release()
            u_res = np.zeros([self.N, 2])
            state_res = np.zeros([self.N + 1, 3])
            return state_res, u_res

        opti.set_value(opt_x0, self.curr_state)

        if len(self.last_input) > 0:
            opti.set_initial(opt_controls, self.last_input)
            opti.set_initial(opt_states, self.last_state)

        try:
            sol = opti.solve()
            solve_time = time.time() - t_start
            if solve_time > 0.1:
                rospy.logwarn("[Local Planner] MPC solve took %.3f s (N=%d, max_iter=500)", solve_time, self.N)

            u_res = sol.value(opt_controls)
            state_res = sol.value(opt_states)

            if u_res is None or state_res is None:
                raise ValueError("Solver returned None solution")

            if np.any(np.isnan(u_res)) or np.any(np.isinf(u_res)):
                raise ValueError("Solution contains NaN or Inf")

            if np.any(np.abs(u_res[:, 1]) > delta_max * 1.5):
                rospy.logwarn("MPC solution has large steering angle, clamping")
                u_res[:, 1] = np.clip(u_res[:, 1], -delta_max, delta_max)

            self.last_input = u_res
            self.last_state = state_res
            self.mpc_success = True

        except Exception as e:
            rospy.logerr("MPC optimization failed: %s", str(e))

            if self.mpc_success is None or not self.mpc_success:
                if len(self.last_input) > 0:
                    for i in range(self.N-1):
                        self.last_input[i] = self.last_input[i+1]
                        self.last_state[i] = self.last_state[i+1]
                    self.last_input[self.N-1] = np.zeros([1, 2])
                else:
                    u_res = np.zeros([self.N, 2])
                    state_res = np.zeros([self.N + 1, 3])
                    state_res[0, :] = self.curr_state
                    self.last_input = u_res
                    self.last_state = state_res
                    self.mpc_success = False
                    self.curr_pose_lock.release()
                    self.global_path_lock.release()
                    return state_res, u_res

            u_res = self.last_input
            state_res = self.last_state

        self.curr_pose_lock.release()
        self.global_path_lock.release()

        u_output = np.zeros([self.N, 2])
        for i in range(self.N):
            v_val = u_res[i, 0]
            delta_val = u_res[i, 1]
            if abs(v_val) > 0.01:
                omega_val = v_val / L * np.tan(delta_val)
            else:
                omega_val = 0.0
            u_output[i, 0] = v_val
            u_output[i, 1] = omega_val

        return state_res, u_output


if __name__ == '__main__':
    rospy.init_node("phri_planner")
    phri_planner = Local_Planner()
    rospy.spin()
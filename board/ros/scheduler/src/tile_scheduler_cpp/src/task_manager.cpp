#include "tile_scheduler_cpp/task_manager.hpp"

#include <boost/uuid/random_generator.hpp>
#include <boost/uuid/uuid_io.hpp>
#include <cmath>
#include <ctime>

namespace tile_scheduler_cpp {

namespace {
uint64_t nowMs() {
  return static_cast<uint64_t>(std::time(nullptr)) * 1000ULL;
}
}  // namespace

TaskManager::TaskManager(ros::NodeHandle& nh)
    : continue_epoch_(boost::uuids::to_string(boost::uuids::random_generator()())) {
  nh.param("path_waypoint_radius", waypoint_radius_, 0.30);
  nh.param("navigation_stall_timeout_sec", stall_timeout_, 30.0);
  nh.param<double>("path_goal_reach_dist", goal_reach_dist_, 0.15);
  nh.param<double>("path_goal_yaw_tolerance", goal_yaw_tolerance_, 0.1745329252);
  nh.param<double>("path_goal_stopped_speed", goal_stopped_speed_, 0.02);
  nh.param<double>("path_goal_settle_sec", goal_settle_sec_, 0.4);
}

void TaskManager::setTaskConfig(const TaskConfig& task) {
  std::lock_guard<std::mutex> lock(mutex_);
  task_ = task;
}

bool TaskManager::setTaskIdentity(const std::string& project_id,
                                  const std::string& task_id,
                                  std::string& error) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (project_id.empty() || task_id.empty()) {
    error = project_id.empty() ? "projectId is required" : "taskId is required";
    return false;
  }
  if (state_ == SchedulerState::Planning ||
      state_ == SchedulerState::Running ||
      state_ == SchedulerState::Paused) {
    error = "cannot change taskId while task is active";
    return false;
  }
  task_.project_id = project_id;
  task_.task_id = task_id;
  active_path_.project_id = project_id;
  active_path_.task_id = task_id;
  error = "ok";
  return true;
}

void TaskManager::beginPlanning(const TaskConfig& task) {
  std::lock_guard<std::mutex> lock(mutex_);
  task_ = task;
  active_path_.points.clear();
  current_goal_index_ = 0;
  goal_settle_started_ = ros::Time();
  started_at_ms_ = 0;
  finished_at_ms_ = 0;
  stop_reason_.clear();
  state_ = SchedulerState::Planning;
}

void TaskManager::setPlannedPath(const PlannedPath& path) {
  std::lock_guard<std::mutex> lock(mutex_);
  active_path_ = path;
  current_goal_index_ = 0;
  goal_settle_started_ = ros::Time();
  stop_reason_.clear();
  state_ = path.points.empty() ? SchedulerState::Error : SchedulerState::Ready;
  if (path.points.empty()) stop_reason_ = "planned path is empty";
}

void TaskManager::planningFailed(const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  active_path_.points.clear();
  current_goal_index_ = 0;
  goal_settle_started_ = ros::Time();
  state_ = SchedulerState::Error;
  stop_reason_ = reason;
  finished_at_ms_ = nowMs();
  operation_state_ = OperationState::Idle;
}

TaskConfig TaskManager::taskConfig() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return task_;
}

bool TaskManager::hasTask() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return !task_.selected_region_ids.empty() || !task_.start_point_id.empty() || !task_.end_point_id.empty();
}

void TaskManager::start(const PlannedPath& path, bool pass_through) {
  std::lock_guard<std::mutex> lock(mutex_);
  pass_through_ = pass_through;
  progress_stamp_ = ros::Time();
  active_path_ = path;
  current_goal_index_ = 0;
  goal_settle_started_ = ros::Time();
  state_ = path.points.empty() ? SchedulerState::Error : SchedulerState::Running;
  operation_state_ = path.points.empty() ? OperationState::Idle : OperationState::Transporting;
  stop_reason_ = path.points.empty() ? "planned path is empty" : "";
  started_at_ms_ = path.points.empty() ? 0 : nowMs();
  finished_at_ms_ = path.points.empty() ? nowMs() : 0;
}

void TaskManager::pause() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (state_ == SchedulerState::Running) {
    state_ = SchedulerState::Paused;
    ++pause_revision_;
  }
}

void TaskManager::pauseFor(OperationState state, const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  state_ = SchedulerState::Paused;
  ++pause_revision_;
  operation_state_ = state;
  stop_reason_ = reason;
}

void TaskManager::resumeRunning(OperationState state, const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (state_ == SchedulerState::Paused) {
    progress_stamp_ = goal_settle_started_ = ros::Time();
    state_ = SchedulerState::Running;
    operation_state_ = state;
    stop_reason_ = reason;
    finished_at_ms_ = 0;
  }
}

void TaskManager::complete(const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  state_ = SchedulerState::Completed;
  operation_state_ = OperationState::Idle;
  stop_reason_ = reason;
  finished_at_ms_ = nowMs();
}

void TaskManager::stop(const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  stop_reason_ = reason;
  state_ = SchedulerState::Stopped;
  operation_state_ = OperationState::Idle;
  finished_at_ms_ = nowMs();
}

void TaskManager::setOperationState(OperationState state) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (state_ == SchedulerState::Paused && operation_state_ != state) ++pause_revision_;
  operation_state_ = state;
}

std::string TaskManager::continueTokenLocked() const {
  if (state_ != SchedulerState::Paused || task_.project_id.empty() || task_.task_id.empty() ||
      (operation_state_ != OperationState::Loading && operation_state_ != OperationState::Unloading &&
       operation_state_ != OperationState::Parking && operation_state_ != OperationState::Transporting &&
       operation_state_ != OperationState::ReturningToLoading)) return {};
  return continue_epoch_ + ":" + std::to_string(started_at_ms_) + ":" + std::to_string(pause_revision_);
}

bool TaskManager::claimContinue(const std::string& project, const std::string& task,
                                const std::string& token) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (token.empty() || task_.project_id != project || task_.task_id != task ||
      token != continueTokenLocked()) return false;
  ++pause_revision_;
  return true;
}

void TaskManager::setCurrentMapContext(const std::string& project_id,
                                       const std::string& map_id,
                                       const std::string& floor_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  task_.project_id = project_id;
  task_.map_id = map_id;
  current_floor_id_ = floor_id;
}

void TaskManager::setWorkflowStatus(const std::string& current_point_id,
                                    const std::string& route_point_id,
                                    const std::string& route_point_type,
                                    const std::string& unloading_point_id,
                                    const std::string& current_floor_id,
                                    const std::string& target_floor_id,
                                    std::size_t unloading_index,
                                    int completed_count,
                                    int target_count) {
  std::lock_guard<std::mutex> lock(mutex_);
  current_point_id_ = current_point_id;
  route_point_id_ = route_point_id;
  route_point_type_ = route_point_type;
  current_unloading_point_id_ = unloading_point_id;
  current_floor_id_ = current_floor_id;
  target_floor_id_ = target_floor_id;
  unloading_index_ = unloading_index;
  unloading_completed_count_ = completed_count;
  unloading_target_count_ = target_count;
}

bool TaskManager::tick(const RobotStatus& robot) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (state_ != SchedulerState::Running || !robot.has_pose || active_path_.points.empty()) {
    goal_settle_started_ = ros::Time();
    return false;
  }
  if (current_goal_index_ >= active_path_.points.size()) {
    state_ = SchedulerState::Completed;
    stop_reason_ = "completed";
    finished_at_ms_ = nowMs();
    return false;
  }
  const auto& goal = active_path_.points[current_goal_index_].pose.position;
  const double dist = std::hypot(goal.x - robot.pose.x, goal.y - robot.pose.y);
  const bool final_goal = current_goal_index_ + 1 == active_path_.points.size();
  const bool transit = pass_through_ || (active_path_.continuous_waypoints && !final_goal);
  bool pose_ready = std::isfinite(dist) && dist <= (transit ? waypoint_radius_ : goal_reach_dist_);
  const ros::Time now = ros::Time::now();
  const double heading_change = robot.pose.theta - progress_pose_.theta;
  if (progress_stamp_.isZero() || now < progress_stamp_ ||
      std::hypot(robot.pose.x-progress_pose_.x, robot.pose.y-progress_pose_.y) >= 0.10 ||
      std::abs(std::atan2(std::sin(heading_change), std::cos(heading_change))) >= 0.15) {
    progress_stamp_ = now;
    progress_pose_ = robot.pose;
  }
  const bool stalled = stall_timeout_ > 0 && (now-progress_stamp_).toSec() >= stall_timeout_ &&
      (operation_state_ == OperationState::Transporting ||
       operation_state_ == OperationState::ReturningToLoading || operation_state_ == OperationState::Parking);
  if (stalled) progress_stamp_ = now;
  if (final_goal && !pass_through_) {
    const auto& q = active_path_.points.back().pose.orientation;
    const double target_yaw = std::atan2(2*(q.w*q.z+q.x*q.y), 1-2*(q.y*q.y+q.z*q.z));
    const double yaw_error = std::atan2(std::sin(target_yaw-robot.pose.theta), std::cos(target_yaw-robot.pose.theta));
    pose_ready = pose_ready && std::isfinite(yaw_error) && std::abs(yaw_error) <= goal_yaw_tolerance_ &&
        robot.radar_localization_ready && robot.chassis_connected && robot.chassis.valid &&
        std::isfinite(robot.chassis.left_wheel_speed_mps) && std::isfinite(robot.chassis.right_wheel_speed_mps) &&
        std::abs(robot.chassis.left_wheel_speed_mps) <= goal_stopped_speed_ &&
        std::abs(robot.chassis.right_wheel_speed_mps) <= goal_stopped_speed_;
    if (!pose_ready) {
      goal_settle_started_ = ros::Time();
      if (stalled) ROS_WARN_STREAM("Navigation stalled: distance_m=" << dist << " yaw_error_rad=" << yaw_error
          << " wheel_mps=" << robot.chassis.left_wheel_speed_mps << "," << robot.chassis.right_wheel_speed_mps);
      return stalled;
    }
    if (robot.stamp.isZero() || (now-robot.stamp).toSec() > 1.0 || (robot.stamp-now).toSec() > 0.1) {
      goal_settle_started_ = ros::Time();
      return stalled;
    }
    if (goal_settle_started_.isZero() || now < goal_settle_started_ ||
        std::hypot(robot.pose.x-settle_pose_.x, robot.pose.y-settle_pose_.y) > 0.025) {
      goal_settle_started_ = now;
      settle_pose_ = robot.pose;
      settle_pose_stamp_ = robot.stamp;
    }
    if (robot.stamp <= settle_pose_stamp_) return stalled;
    if ((ros::Time::now()-goal_settle_started_).toSec() < goal_settle_sec_) return false;
  }
  if (transit) pose_ready = pose_ready && robot.radar_localization_ready && robot.chassis_connected && robot.chassis.valid;
  if (pose_ready) {
    ++current_goal_index_;
    if (current_goal_index_ >= active_path_.points.size()) {
      state_ = SchedulerState::Completed;
      stop_reason_ = "completed";
      finished_at_ms_ = nowMs();
    }
  }
  return !pose_ready && stalled;
}

SchedulerState TaskManager::state() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return state_;
}

std::size_t TaskManager::currentGoalIndex() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return current_goal_index_;
}

TaskRuntimeStatus TaskManager::runtimeStatus() const {
  std::lock_guard<std::mutex> lock(mutex_);
  TaskRuntimeStatus status;
  status.project_id = task_.project_id;
  status.task_id = task_.task_id;
  status.map_id = task_.map_id;
  status.state = state_;
  status.operation_state = operation_state_;
  status.continue_token = continueTokenLocked();
  status.current_path_index = std::min(current_goal_index_, active_path_.points.size());
  status.total_path_points = active_path_.points.size();
  status.progress_percent = status.total_path_points == 0U
                                ? 0.0
                                : 100.0 * static_cast<double>(status.current_path_index) /
                                      static_cast<double>(status.total_path_points);
  if (state_ == SchedulerState::Completed) status.progress_percent = 100.0;
  status.started_at_ms = started_at_ms_;
  status.finished_at_ms = finished_at_ms_;
  status.reason = stop_reason_;
  status.current_point_id = current_point_id_;
  status.route_point_id = route_point_id_;
  status.route_point_type = route_point_type_;
  status.current_unloading_point_id = current_unloading_point_id_;
  status.current_floor_id = current_floor_id_;
  status.target_floor_id = target_floor_id_;
  status.unloading_index = unloading_index_;
  status.unloading_completed_count = unloading_completed_count_;
  status.unloading_target_count = unloading_target_count_;
  return status;
}

}  // namespace tile_scheduler_cpp

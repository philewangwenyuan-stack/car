#include "tile_scheduler_cpp/scheduler_node.hpp"
#include <ros/service.h>
#include "tile_scheduler_cpp/scheduler_node_helpers.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <fcntl.h>
#include <fstream>
#include <limits>
#include <set>
#include <sys/stat.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

bool SchedulerNode::requestPlan(const TaskConfig& task) {
  TaskConfig effective_task = task;
  task_manager_.beginPlanning(effective_task);
  auto resolve_point = [&](const std::string& point_id,
                           bool& has_pose,
                           geometry_msgs::Pose2D& pose) -> bool {
    if (point_id.empty()) {
      return true;
    }
    TaskPoint point;
    if (!task_points_.get(effective_task.project_id, point_id, point)) {
      ROS_WARN_STREAM("PathPlanRequest rejected: task point not found: " << point_id);
      return false;
    }
    if (!point.enabled) {
      ROS_WARN_STREAM("PathPlanRequest rejected: task point disabled: " << point_id);
      return false;
    }
    if (effective_task.map_id.empty()) {
      effective_task.map_id = point.map_id;
    } else if (point.map_id != effective_task.map_id) {
      ROS_WARN_STREAM("PathPlanRequest rejected: task point map mismatch: point_id=" << point_id
                      << " point_map_id=" << point.map_id << " task_map_id=" << effective_task.map_id);
      return false;
    }
    pose = point.pose;
    has_pose = true;
    return true;
  };
  if (!resolve_point(effective_task.start_point_id, effective_task.has_start_pose, effective_task.start_pose) ||
      !resolve_point(effective_task.end_point_id, effective_task.has_end_pose, effective_task.end_pose)) {
    task_manager_.planningFailed("task point validation failed");
    return false;
  }

  nav_msgs::OccupancyGrid grid;
  if (!effective_task.map_id.empty()) {
    if ((map_service_.activeProjectId() != effective_task.project_id ||
         map_service_.activeMapId() != effective_task.map_id) &&
        !map_service_.loadMap(effective_task.project_id, effective_task.map_id)) {
      task_manager_.planningFailed("saved map not found");
      return false;
    }
  } else if (lio_bridge_.latestMap(grid)) {
    map_service_.setRawMap(grid);
  }
  if (!map_service_.composeMap(grid)) {
    ROS_WARN("PathPlanRequest rejected: map not ready");
    task_manager_.planningFailed("map not ready");
    return false;
  }

  std::vector<Region> regions = map_service_.workRegions(effective_task.project_id, effective_task.map_id);
  if (!effective_task.selected_region_ids.empty()) {
    std::vector<Region> selected;
    for (const auto& id : effective_task.selected_region_ids) {
      auto it = std::find_if(regions.begin(), regions.end(), [&](const Region& region) {
        return region.id == id;
      });
      if (it != regions.end()) {
        selected.push_back(*it);
      }
    }
    regions = selected;
  } else if (!effective_task.start_point_id.empty() || !effective_task.end_point_id.empty()) {
    // A point-only transport task must not implicitly execute every work region.
    regions.clear();
  }

  PlannedPath path = latest_path_;
  if (planner_.plan(grid, regions, effective_task, lio_bridge_.latestStatus(), path)) {
    latest_path_ = path;
    publishPath(latest_path_);
    task_manager_.setTaskConfig(effective_task);
    task_manager_.setPlannedPath(latest_path_);
    bool internal_transport_leg = false;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      internal_transport_leg = transport_task_active_ &&
                               transport_task_.project_id == effective_task.project_id &&
                               transport_task_.task_id == effective_task.task_id;
    }
    if (!internal_transport_leg && !project_index_.upsertTask(effective_task)) {
      ROS_ERROR_STREAM("Failed to update project index for task: project_id="
                       << effective_task.project_id << " task_id=" << effective_task.task_id);
    }
    ROS_INFO_STREAM("C++ planning success: points=" << latest_path_.points.size()
                    << " map_id=" << effective_task.map_id
                    << " start_point_id=" << effective_task.start_point_id
                    << " end_point_id=" << effective_task.end_point_id);
    return true;
  } else {
    ROS_WARN("C++ planning failed");
    task_manager_.planningFailed("planning failed");
    return false;
  }
}

bool SchedulerNode::startTask() {
  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  if (!radar_lock || !lio_bridge_.latestStatus().radar_localization_ready) return false;
  if (task_manager_.state() == SchedulerState::Running ||
      task_manager_.state() == SchedulerState::Planning) {
    ROS_WARN("Task start rejected: an execution is already active");
    return false;
  }
  if (emergency_stop_active_.load()) {
    task_manager_.planningFailed("cannot start while emergency stop is active");
    chassis_.stopMotion();
    return false;
  }

  if (latest_path_.points.empty() ||
      task_manager_.state() != SchedulerState::Ready) {
    const TaskRuntimeStatus identity = task_manager_.runtimeStatus();
    ProjectIndexSnapshot snapshot;
    TaskConfig persisted_task;
    bool task_found = false;
    if (project_index_.snapshot(identity.project_id, snapshot)) {
      for (const TaskPoint& point : snapshot.points) {
        TaskPoint cached;
        if (task_points_.get(identity.project_id, point.id, cached)) continue;
        std::string point_error;
        if (!task_points_.upsert(point, point_error)) {
          ROS_WARN_STREAM("Stored task point cache restore failed: project_id="
                          << identity.project_id << " point_id=" << point.id
                          << " error=" << point_error);
        } else {
          ROS_INFO_STREAM("Stored task point restored before repeat execution: project_id="
                          << identity.project_id << " point_id=" << point.id
                          << " type=" << point.type << " map_id=" << point.map_id);
        }
      }
      for (const TaskConfig& candidate : snapshot.tasks) {
        if (candidate.task_id == identity.task_id) {
          persisted_task = candidate;
          task_found = true;
          break;
        }
      }
    }

    std::string prepare_error;
    if (!task_found) {
      prepare_error = "task configuration not found in project index";
    } else if (!configureTransportTask(persisted_task, prepare_error)) {
      prepare_error = "stored task configuration is invalid: " + prepare_error;
    }
    if (!task_found || task_manager_.state() != SchedulerState::Ready ||
        latest_path_.points.empty()) {
      task_manager_.planningFailed(prepare_error.empty()
                                       ? "failed to prepare first task target"
                                       : prepare_error);
      chassis_.stopMotion();
      ROS_ERROR_STREAM("Task start rejected: project_id=" << identity.project_id
                       << " task_id=" << identity.task_id
                       << " reason=" << task_manager_.runtimeStatus().reason);
      return false;
    }
    ROS_INFO_STREAM("Stored task configuration loaded for repeat execution: project_id="
                    << persisted_task.project_id
                    << " task_id=" << persisted_task.task_id
                    << " first_target=" << persisted_task.loading_point_id);
  }

  TaskConfig execution_task = task_manager_.taskConfig();
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    if (transport_task_active_) {
      execution_task = transport_task_;
      if (execution_task.map_id.empty()) execution_task.map_id = current_map_id_;
    }
  }
  const bool started = startPlannedPath();
  if (started) {
    task_execution_logger_.begin(execution_task, task_manager_.runtimeStatus());
  }
  return started;
}

bool SchedulerNode::setTaskIdentity(const std::string& project_id,
                                    const std::string& task_id,
                                    std::string& error) {
  if (project_id.empty() || task_id.empty()) {
    error = project_id.empty() ? "projectId is required" : "taskId is required";
    return false;
  }
  const SchedulerState state = task_manager_.state();
  if (state == SchedulerState::Planning ||
      state == SchedulerState::Running ||
      state == SchedulerState::Paused) {
    error = "cannot change taskId while task is active";
    return false;
  }
  if (!saveActiveTaskIdentity(project_id, task_id, error)) {
    return false;
  }
  if (!task_manager_.setTaskIdentity(project_id, task_id, error)) {
    return false;
  }
  latest_path_ = PlannedPath();
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_task_ = TaskConfig();
    transport_task_.project_id = project_id;
    transport_task_.task_id = task_id;
    transport_task_active_ = false;
    transport_phase_ = TransportPhase::None;
    unloading_index_ = 0;
    unloading_completed_count_ = 0;
    current_map_id_.clear();
    current_point_id_.clear();
    pending_target_map_id_.clear();
    return_to_loading_requested_ = false;
    return_to_loading_reason_.clear();
  }
  ROS_INFO_STREAM("Active task identity updated: project_id=" << project_id
                  << " task_id=" << task_id);
  return true;
}

bool SchedulerNode::saveActiveTaskIdentity(const std::string& project_id,
                                           const std::string& task_id,
                                           std::string& error) const {
  if (!ensureDirectory(persist_state_dir_)) {
    error = "failed to create persist_state_dir";
    return false;
  }
  const std::string file = persist_state_dir_ + "/active_task.json";
  try {
    boost::property_tree::ptree root;
    root.put("projectId", project_id);
    root.put("taskId", task_id);
    boost::property_tree::write_json(file, root);
  } catch (const std::exception& exception) {
    error = std::string("failed to save active task identity: ") + exception.what();
    return false;
  }
  ROS_INFO_STREAM("Active task identity saved: file=" << file
                  << " project_id=" << project_id
                  << " task_id=" << task_id);
  error = "ok";
  return true;
}

void SchedulerNode::loadActiveTaskIdentity() {
  const std::string file = persist_state_dir_ + "/active_task.json";
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(file, root);
    const std::string project_id = root.get<std::string>("projectId", "");
    const std::string task_id = root.get<std::string>("taskId", "");
    std::string error;
    if (!task_manager_.setTaskIdentity(project_id, task_id, error)) {
      ROS_WARN_STREAM("Active task identity restore rejected: file=" << file
                      << " error=" << error);
      return;
    }
    ROS_INFO_STREAM("Active task identity restored: file=" << file
                    << " project_id=" << project_id
                    << " task_id=" << task_id);
  } catch (const boost::property_tree::json_parser::json_parser_error&) {
    ROS_INFO_STREAM("Active task identity not present yet: " << file);
  } catch (const std::exception& exception) {
    ROS_WARN_STREAM("Failed to restore active task identity: file=" << file
                    << " error=" << exception.what());
  }
}

bool SchedulerNode::pauseTask(const std::string& reason) {
  if (task_manager_.state() != SchedulerState::Running) {
    ROS_WARN_STREAM("Task pause rejected: task is not running");
    return false;
  }

  const OperationState paused_state = task_manager_.runtimeStatus().operation_state;
  task_manager_.pauseFor(paused_state == OperationState::Idle
                             ? OperationState::Transporting
                             : paused_state,
                         reason.empty() ? "task_paused" : reason);

  publishNavigationStop(3, "task_paused");
  publishNavigationControlMode(1, "task_paused");
  chassis_.stopMotion();
  chassis_.setTaskEnabled(false);
  ROS_WARN_STREAM("Task paused: reason=" << (reason.empty() ? "task_paused" : reason)
                  << " navigation_topic=" << navigation_stop_topic_
                  << " chassis_motion=stopped");
  return true;
}

bool SchedulerNode::startPlannedPath() {
  if (!lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id)) {
    task_manager_.planningFailed("localization_not_ready_for_task_map");
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    return false;
  }
  if (latest_path_.points.empty()) {
    ROS_ERROR("Navigation goal publish rejected: target point is empty");
    return false;
  }
  try {
    const auto pose_tf = tf_buffer_.lookupTransform("map", "base_link", ros::Time(0));
    if ((ros::Time::now() - pose_tf.header.stamp).toSec() > 1.0 ||
        !ros::service::exists("/move_base/make_plan", false)) {
      task_manager_.planningFailed("navigation_or_transform_not_ready");
      return false;
    }
  } catch (const tf2::TransformException&) {
    task_manager_.planningFailed("navigation_transform_unavailable");
    return false;
  }
  std::string navigation_map_error;
  if (!publishNavigationMap(latest_path_.project_id,
                            latest_path_.map_id,
                            navigation_map_error,
                            &latest_path_.points.back().pose.position, true)) {
    task_manager_.planningFailed("navigation_map_not_ready: " + navigation_map_error);
    ROS_ERROR_STREAM("Navigation goal publish rejected: navigation map unavailable: "
                     << navigation_map_error);
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    return false;
  }
  resetSlowdownSpeedLimit();
  if (emergency_stop_active_.load() ||
      !lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id)) return false;
  const double task_speed = taskNavigationSpeed();
  if (!setNavigationMaxSpeed(task_speed)) {
    ROS_ERROR_STREAM("Navigation goal publish rejected: invalid task runSpeed="
                     << task_speed);
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    return false;
  }
  bool elevator_maneuver;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    elevator_maneuver = mpc_elevator_navigation_ && transport_task_active_ &&
        (transport_phase_ == TransportPhase::EnteringElevator ||
         transport_phase_ == TransportPhase::ToElevatorExit);
  }
  if (elevator_maneuver && (emergency_stop_active_.load() || in_elevator_goal_pub_.getNumSubscribers() == 0U)) {
    task_manager_.planningFailed("elevator_navigation_unavailable");
    return false;
  }
  if (latest_path_.continuous_waypoints &&
      (elevator_maneuver || navigation_route_pub_.getNumSubscribers() == 0U)) {
    task_manager_.planningFailed("continuous_waypoint_navigation_unavailable");
    return false;
  }
  publishNavigationControlMode(0, "task_started");
  publishNavigationStop(0, "task_started");
  chassis_.setTaskEnabled(true);
  navigation_retry_used_ = false;
  task_manager_.start(latest_path_);
  task_manager_.setOperationState(elevator_maneuver ? OperationState::Parking : OperationState::Transporting);
  if (publishPlannedGoal(elevator_maneuver)) return true;
  pauseTask("navigation_target_publisher_unavailable");
  return false;
}

bool SchedulerNode::publishPlannedGoal(bool elevator_maneuver, std::size_t first_goal) {
  if (first_goal >= latest_path_.points.size()) return false;
  if (latest_path_.continuous_waypoints && first_goal + 1 < latest_path_.points.size()) {
    if (elevator_maneuver || navigation_route_pub_.getNumSubscribers() == 0U) return false;
    nav_msgs::Path route;
    route.header.frame_id = "map";
    route.header.stamp = ros::Time::now();
    route.poses.assign(latest_path_.points.begin() + first_goal, latest_path_.points.end());
    navigation_route_pub_.publish(route);
    ROS_INFO_STREAM("Continuous waypoint route published: task_id=" << latest_path_.task_id
                    << " map_id=" << latest_path_.map_id << " transit_points=" << route.poses.size() - 1);
    return true;
  }
  geometry_msgs::PoseStamped goal = latest_path_.points.back();
  goal.header.stamp = ros::Time::now();
  const auto& goal_pub = elevator_maneuver ? in_elevator_goal_pub_ : navigation_goal_pub_;
  goal_pub.publish(goal);
  ROS_INFO_STREAM("Navigation target point published: topic=" << goal_pub.getTopic()
                  << " task_id=" << latest_path_.task_id
                  << " map_id=" << latest_path_.map_id
                  << " x=" << goal.pose.position.x
                  << " y=" << goal.pose.position.y);
  return true;
}

double SchedulerNode::taskNavigationSpeed() const {
  const double speed = task_manager_.taskConfig().run_speed_mps;
  return speed == TaskConfig{}.run_speed_mps ? default_task_speed_mps_ : speed;
}

bool SchedulerNode::resumePausedTransportTarget(std::string& error) {
  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  if (!radar_lock) {
    error = "a mapping or localization operation is in progress";
    return false;
  }
  const OperationState paused_state = task_manager_.runtimeStatus().operation_state;
  if (task_manager_.state() != SchedulerState::Paused ||
      (paused_state != OperationState::Transporting &&
       paused_state != OperationState::ReturningToLoading)) {
    error = "task is not paused while transporting";
    return false;
  }
  if (latest_path_.points.empty()) {
    error = "paused navigation target is empty";
    return false;
  }
  if (!lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id)) return false;
  const double task_speed = taskNavigationSpeed();
  if (!setNavigationMaxSpeed(task_speed)) {
    error = "invalid task runSpeed";
    return false;
  }
  std::string navigation_map_error;
  if (!publishNavigationMap(latest_path_.project_id,
                            latest_path_.map_id,
                            navigation_map_error,
                            &latest_path_.points.back().pose.position, true)) {
    error = "navigation map unavailable: " + navigation_map_error;
    return false;
  }
  const auto first_goal = task_manager_.currentGoalIndex();
  if (emergency_stop_active_.load() ||
      !lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id)) {
    error = "emergency stop or localization unavailable";
    return false;
  }
  if (latest_path_.continuous_waypoints && first_goal + 1 < latest_path_.points.size() &&
      navigation_route_pub_.getNumSubscribers() == 0U) {
    error = "continuous_waypoint_navigation_unavailable";
    return false;
  }
  publishNavigationControlMode(0, "task_continued");
  publishNavigationStop(0, "task_continued");

  chassis_.setTaskEnabled(true);
  task_manager_.resumeRunning(paused_state, "");
  if (!publishPlannedGoal(false, first_goal)) {
    error = "navigation_target_publisher_unavailable";
    pauseTask(error);
    return false;
  }
  error = "resumed";
  ROS_INFO_STREAM("Paused transport task resumed: task_id=" << latest_path_.task_id
                  << " map_id=" << latest_path_.map_id
                  << " operation_state="
                  << (paused_state == OperationState::ReturningToLoading
                          ? "returning_to_loading"
                          : "transporting")
                  << " remaining_targets=" << latest_path_.points.size() - first_goal);
  return true;
}

bool SchedulerNode::continueTask(const std::string& project, const std::string& task,
                                 const std::string& token, std::string& error) {
  if (!task_manager_.claimContinue(project, task, token)) {
    error = "任务等待阶段已变化，请刷新车辆状态后再继续";
    return false;
  }
  const OperationState paused_operation = task_manager_.runtimeStatus().operation_state;
  if (task_manager_.state() == SchedulerState::Paused &&
      (paused_operation == OperationState::Transporting ||
       paused_operation == OperationState::ReturningToLoading)) {
    return resumePausedTransportTarget(error);
  }

  TransportPhase phase;
  std::size_t target_index;
  int completed_count;
  TaskConfig workflow;
  bool return_to_loading = false;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    if (!transport_task_active_) {
      error = "no transport task configured";
      return false;
    }
    phase = transport_phase_;
    target_index = unloading_index_;
    completed_count = unloading_completed_count_;
    workflow = transport_task_;
    return_to_loading = return_to_loading_requested_;
  }

  if (return_to_loading && phase != TransportPhase::WaitingParkingForLoading) {
    error = "task has been stopped; continue cannot dispatch the next business point";
    ROS_WARN_STREAM("Task continue rejected by stop-return lock: task_id="
                    << workflow.task_id << " phase=" << static_cast<int>(phase));
    return false;
  }

  if (phase == TransportPhase::WaitingLoading) {
    while (target_index < workflow.unloading_targets.size() &&
           completed_count >= workflow.unloading_targets[target_index].repeat) {
      ++target_index;
      completed_count = 0;
    }
    if (target_index >= workflow.unloading_targets.size()) {
      task_manager_.complete("all_unloading_cycles_completed");
      error = "task completed";
      return true;
    }
    TaskPoint loading;
    TaskPoint unloading;
    task_points_.get(workflow.project_id, workflow.loading_point_id, loading);
    task_points_.get(workflow.project_id, workflow.unloading_targets[target_index].point_id, unloading);
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      unloading_index_ = target_index;
      unloading_completed_count_ = completed_count;
    }
    if (loading.map_id == unloading.map_id) {
      if (!prepareDeliveryLeg(loading.map_id, unloading.id,
                                TransportPhase::ToUnloading, error)) return false;
    } else {
      std::string parking;
      {
        std::lock_guard<std::mutex> lock(transport_mutex_);
        pending_target_map_id_ = unloading.map_id;
      }
      if (!beginElevatorApproach(loading.map_id, unloading.map_id, false,
                                 parking, error)) {
        return false;
      }
      if (!prepareDeliveryLeg(loading.map_id, parking,
                                TransportPhase::ToParkingForUnloading, error)) {
        cancelElevatorWorkflow(true);
        return false;
      }
    }
    if (!startPlannedPath()) {
      cancelElevatorWorkflow(true);
      error = "failed to start navigation toward task target";
      return false;
    }
    updateTransportRuntimeStatus();
    return true;
  }

  if (phase == TransportPhase::WaitingUnloading) {
    TaskPoint loading;
    TaskPoint unloading;
    task_points_.get(workflow.project_id, workflow.loading_point_id, loading);
    task_points_.get(workflow.project_id, workflow.unloading_targets[target_index].point_id, unloading);
    if (loading.map_id == unloading.map_id) {
      if (!prepareDeliveryLeg(loading.map_id, loading.id,
                                TransportPhase::ToLoading, error)) return false;
    } else {
      std::string parking;
      {
        std::lock_guard<std::mutex> lock(transport_mutex_);
        pending_target_map_id_ = loading.map_id;
      }
      if (!beginElevatorApproach(unloading.map_id, loading.map_id, true,
                                 parking, error)) {
        return false;
      }
      if (!prepareDeliveryLeg(unloading.map_id, parking,
                                TransportPhase::ToParkingForLoading, error)) {
        cancelElevatorWorkflow(true);
        return false;
      }
    }
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      ++unloading_completed_count_;
    }
    if (!startPlannedPath()) {
      cancelElevatorWorkflow(true);
      error = "failed to start navigation toward task target";
      return false;
    }
    updateTransportRuntimeStatus();
    return true;
  }

  const bool toward_unloading = phase == TransportPhase::WaitingParkingForUnloading;
  const bool toward_loading = phase == TransportPhase::WaitingParkingForLoading;
  if (toward_unloading || toward_loading) {
    if (return_to_loading && !toward_loading) {
      error = "task has been stopped; unloading continuation is forbidden";
      return false;
    }
    if (elevator_.enabled()) {
      error = "elevator transfer is automatic; continue is not required";
      return false;
    }
    std::string target_map;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      target_map = pending_target_map_id_;
    }
    if (!importMapToRadar(workflow.project_id, target_map)) {
      error = "failed to import target-floor map to radar";
      return false;
    }
    std::string target_parking;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      if (!parkingPointForMap(target_map, target_parking)) {
        error = "target-floor parking point is not configured";
        return false;
      }
      current_map_id_ = target_map;
    }
    const std::string destination = toward_unloading
        ? workflow.unloading_targets[target_index].point_id
        : workflow.loading_point_id;
    const TransportPhase next_phase = toward_unloading
        ? TransportPhase::ToUnloading
        : TransportPhase::ToLoading;
    if (!prepareTransportGoal(target_map, destination, next_phase, error)) return false;
    startPlannedPath();
    updateTransportRuntimeStatus();
    return true;
  }

  error = "task is not waiting for continue";
  return false;
}

bool SchedulerNode::stopTask(const std::string& reason) {
  const std::string stop_reason = reason.empty() ? "task_stop" : reason;
  publishNavigationStop(3, stop_reason);
  publishNavigationControlMode(1, stop_reason);
  chassis_.stopMotion();
  chassis_.setTaskEnabled(false);
  cancelElevatorWorkflow(true);

  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_task_active_ = false;
    transport_phase_ = TransportPhase::None;
    localization_wait_started_at_ = ros::WallTime();
    return_to_loading_requested_ = false;
    return_to_loading_reason_.clear();
  }

  task_manager_.stop(stop_reason);
  finishTaskExecutionIfTerminal();
  ROS_WARN_STREAM("Task stopped in place: reason=" << stop_reason
                  << " navigation_topic=" << navigation_stop_topic_
                  << " chassis_motion=stopped");
  return true;
}

bool SchedulerNode::setOperationState(OperationState state) {
  const bool running = task_manager_.state() == SchedulerState::Running;
  if (running) return state == OperationState::Transporting;
  if (state == OperationState::Transporting) return false;
  task_manager_.setOperationState(state);
  return true;
}

}  // namespace tile_scheduler_cpp

#include "tile_scheduler_cpp/scheduler_node.hpp"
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

bool SchedulerNode::upsertTaskPoint(const TaskPoint& point, std::string& error) {
  const bool is_live_map = point.map_id == "LIVE_MAP";
  nav_msgs::OccupancyGrid current_map;
  const bool valid_live_map = is_live_map &&
      map_service_.activeProjectId() == point.project_id &&
      map_service_.activeMapId() == "LIVE_MAP" && currentMap(current_map);
  if (!valid_live_map && !map_service_.hasMap(point.project_id, point.map_id)) {
    error = "mapId does not belong to projectId";
    return false;
  }
  if (!task_points_.upsert(point, error)) return false;
  if (!is_live_map && !project_index_.upsertPoint(point)) {
    ROS_ERROR_STREAM("Failed to update project index for point: project_id="
                     << point.project_id << " point_id=" << point.id);
  }
  return true;
}

bool SchedulerNode::deleteTaskPoint(const std::string& project_id, const std::string& point_id) {
  const bool removed = task_points_.remove(project_id, point_id);
  if (removed && !project_index_.removePoint(project_id, point_id)) {
    ROS_ERROR_STREAM("Failed to update project index after point deletion: project_id="
                     << project_id << " point_id=" << point_id);
  }
  return removed;
}

bool SchedulerNode::getTaskPoint(const std::string& project_id, const std::string& point_id, TaskPoint& out) const {
  return task_points_.get(project_id, point_id, out);
}

std::vector<TaskPoint> SchedulerNode::listTaskPoints(const std::string& project_id,
                                                     const std::string& map_id,
                                                     const std::string& type) const {
  return task_points_.list(project_id, map_id, type);
}

bool SchedulerNode::setRoadNetwork(RoadNetwork& network, std::string& error) {
  const bool is_live_map = network.map_id == "LIVE_MAP";
  nav_msgs::OccupancyGrid current_map;
  const bool valid_live_map = is_live_map &&
      map_service_.activeProjectId() == network.project_id &&
      map_service_.activeMapId() == "LIVE_MAP" && currentMap(current_map);
  if (!valid_live_map && !map_service_.hasMap(network.project_id, network.map_id)) {
    error = "mapId does not belong to projectId";
    return false;
  }
  if (!road_networks_.set(network, error)) return false;
  if (!is_live_map && !project_index_.upsertRoadNetwork(network)) {
    ROS_ERROR_STREAM("Failed to update project index for road network: project_id="
                     << network.project_id << " map_id=" << network.map_id);
  }
  return true;
}

bool SchedulerNode::getRoadNetwork(const std::string& project_id, const std::string& map_id, RoadNetwork& out) const {
  return road_networks_.get(project_id, map_id, out);
}

bool SchedulerNode::deleteRoadNetwork(const std::string& project_id, const std::string& map_id) {
  const bool removed = road_networks_.remove(project_id, map_id);
  if (removed && !project_index_.removeRoadNetwork(project_id, map_id)) {
    ROS_ERROR_STREAM("Failed to update project index after road network deletion: project_id="
                     << project_id << " map_id=" << map_id);
  }
  return removed;
}

bool SchedulerNode::activeTaskMatches(const std::string& project_id, const std::string& task_id) const {
  const TaskRuntimeStatus status = task_manager_.runtimeStatus();
  return !project_id.empty() && status.project_id == project_id &&
         (task_id.empty() || status.task_id == task_id);
}

void SchedulerNode::tick(const ros::TimerEvent&) {
  lio_bridge_.updateLocalizationTimeout();
  if (chassis_.consumeEmergencyStopCleared()) {
    if (emergency_stop_active_.exchange(false)) {
      publishNavigationControlMode(1, "chassis_emergency_stop_recovered");
      publishNavigationStop(3, "chassis_emergency_stop_recovered");
      chassis_.stopMotion();
      chassis_.setTaskEnabled(false);
      ROS_WARN("Software emergency stop cleared after PLC confirmed D848=0; "
               "task remains stopped");
    }
  }
  nav_msgs::OccupancyGrid grid;
  if (map_service_.activeMapId() == "LIVE_MAP" && lio_bridge_.latestMap(grid)) {
    map_service_.setRawMap(grid);
  }
  TransportPhase transport_phase;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_phase = transport_phase_;
  }
  const bool mpc_elevator_maneuver = mpc_elevator_navigation_ &&
      (transport_phase == TransportPhase::EnteringElevator ||
       transport_phase == TransportPhase::ToElevatorExit);
  const auto operation = task_manager_.runtimeStatus().operation_state;
  const auto localization = lio_bridge_.latestStatus();
  const bool localization_failed = localization.radar_system_status == "LocalizationFailed";
  if (task_manager_.state() == SchedulerState::Running &&
      (operation == OperationState::Transporting || operation == OperationState::ReturningToLoading ||
       mpc_elevator_maneuver)) {
    bool navigation_pose_ready = lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id);
    try {
      const auto transform = tf_buffer_.lookupTransform("map", "base_link", ros::Time(0));
      navigation_pose_ready = navigation_pose_ready &&
          (ros::Time::now() - transform.header.stamp).toSec() < 1.0;
    } catch (const tf2::TransformException&) { navigation_pose_ready = false; }
    if (!navigation_pose_ready) {
      const auto reason = localization_failed ? localization.radar_localization_message : "localization_lost_or_stale";
      if (mpc_elevator_maneuver) {
        handleElevatorFailure(reason, 0);
      } else {
        pauseTask(reason);
      }
    }
  } else if (localization_failed && navigation_control_mode_.load() == 0 &&
             task_manager_.state() != SchedulerState::Running) {
    publishNavigationStop(3, localization.radar_localization_message);
    publishNavigationControlMode(1, localization.radar_localization_message);
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    invalidateNavigationMap();
  }
  const SchedulerState before = task_manager_.state();
  if (elevator_door_gate_ && transport_phase == TransportPhase::EnteringElevator &&
      before == SchedulerState::Running) {
    std::string error;
    if (!checkElevatorDoorEntry(false, error)) {
      handleElevatorFailure(error, 0);
      return;
    }
  }
  const RobotStatus robot = currentStatus();
  chassis_.traceContext(task_manager_.runtimeStatus(), robot, latest_path_);
  if (task_manager_.tick(robot)) {
    if (mpc_elevator_maneuver) {
      handleElevatorFailure("no navigation progress during elevator maneuver", 0);
    } else if (operation == OperationState::Parking) {
      pauseTask("parking_no_progress");
    } else if (!navigation_retry_used_ && robot.chassis_connected && robot.chassis.valid &&
        robot.radar_localization_ready && !emergency_stop_active_.load() &&
        !latest_path_.points.empty()) {
      navigation_retry_used_ = true;
      std::string error;
      if (publishNavigationMap(latest_path_.project_id, latest_path_.map_id, error,
                               &latest_path_.points.back().pose.position, true) &&
          !emergency_stop_active_.load() &&
          lio_bridge_.readyForMap(latest_path_.project_id, latest_path_.map_id) &&
          publishPlannedGoal(false, task_manager_.currentGoalIndex())) {
        ROS_WARN("Navigation stalled; requesting one replan through remaining waypoints");
      } else {
        pauseTask(error.empty() || error == "ok" ? "navigation_target_publisher_unavailable" : error);
      }
    } else {
      pauseTask("navigation_no_progress");
    }
  }
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_phase = transport_phase_;
  }
  if (transport_phase == TransportPhase::WaitingForLocalization) {
    std::string localization_error;
    if (!dispatchAfterElevatorExit(localization_error)) {
      handleElevatorFailure(localization_error, 0);
    }
  }
  updateSlowdownSpeedLimit();
  if (task_manager_.state() == SchedulerState::Running &&
      latest_path_.map_id == "LIVE_MAP" &&
      !latest_path_.points.empty() &&
      navigation_map_live_update_hz_ > 0.0) {
    const ros::Time now = ros::Time::now();
    bool update_due = false;
    {
      std::lock_guard<std::mutex> lock(navigation_map_mutex_);
      update_due = last_navigation_map_publish_time_.isZero() ||
          (now - last_navigation_map_publish_time_).toSec() >=
              1.0 / navigation_map_live_update_hz_;
    }
    if (update_due) {
      std::string map_error;
      if (!publishNavigationMap(latest_path_.project_id,
                                latest_path_.map_id,
                                map_error, &latest_path_.points.back().pose.position)) {
        ROS_WARN_STREAM_THROTTLE(
            5.0, "Live navigation map update skipped: " << map_error);
        if (require_road_network_costmap_) pauseTask("navigation_map_unavailable: " + map_error);
      }
    }
  }
  if (before == SchedulerState::Running && task_manager_.state() == SchedulerState::Completed) {
    bool transport_active;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      transport_active = transport_task_active_;
    }
    publishNavigationStop(3, "task_leg_completed");
    publishNavigationControlMode(1, "task_leg_completed");
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    if (transport_active) {
      handleTransportLegCompleted();
    } else {
      task_manager_.setOperationState(completedOperationState());
    }
    ROS_INFO("Task leg completed: vehicle stopped");
  }
  finishTaskExecutionIfTerminal();
  task_execution_logger_.update(task_manager_.runtimeStatus());
}

void SchedulerNode::finishTaskExecutionIfTerminal() {
  if (!task_execution_logger_.active()) return;
  const TaskRuntimeStatus status = task_manager_.runtimeStatus();
  std::string final_status;
  if (status.state == SchedulerState::Completed) {
    final_status = "completed";
  } else if (status.state == SchedulerState::Stopped) {
    final_status = status.reason.find("emergency_stop") != std::string::npos
                       ? "emergency_stopped"
                       : "manual_stopped";
  } else if (status.state == SchedulerState::Error) {
    final_status = "failed";
  } else {
    return;
  }
  task_execution_logger_.finish(status, final_status, status.reason);
}

OperationState SchedulerNode::completedOperationState() const {
  const TaskConfig task = task_manager_.taskConfig();
  if (task.end_point_id.empty()) return OperationState::Idle;
  TaskPoint point;
  if (!task_points_.get(task.project_id, task.end_point_id, point)) return OperationState::Idle;
  if (point.type == "loading") return OperationState::Loading;
  if (point.type == "unloading") return OperationState::Unloading;
  if (point.type == "parking") return OperationState::Parking;
  return OperationState::Idle;
}

}  // namespace tile_scheduler_cpp

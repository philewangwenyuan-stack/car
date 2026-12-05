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
#include <ros/callback_queue.h>
#include <std_msgs/Time.h>
#include <actionlib_msgs/GoalID.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

void SchedulerNode::publishNavigationStop(int8_t value,
                                          const std::string& reason) {
  std_msgs::Int8 message;
  message.data = value;
  navigation_stop_pub_.publish(message);
  ROS_INFO_STREAM("Navigation stop command published: topic="
                  << navigation_stop_topic_ << " value=" << static_cast<int>(value)
                  << " reason=" << reason);
}

void SchedulerNode::publishNavigationControlMode(
    int8_t value, const std::string& reason) {
  navigation_control_mode_.store(static_cast<int>(value));
  chassis_.setControlMode(static_cast<int>(value));
  std_msgs::Int8 message;
  message.data = value;
  navigation_control_mode_pub_.publish(message);
  ROS_INFO_STREAM("Navigation control mode published: topic="
                  << navigation_control_mode_topic_
                  << " value=" << static_cast<int>(value)
                  << " mode=" << (value == 0 ? "automatic" : "manual")
                  << " reason=" << reason);
}

bool SchedulerNode::publishNavigationMap(const std::string& project_id,
                                         const std::string& map_id,
                                         std::string& error,
                                         const geometry_msgs::Point* target,
                                         bool wait_for_costmaps,
                                         bool allow_missing_road_network) {
  std::lock_guard<std::mutex> publish_lock(navigation_map_mutex_);
  if (project_id.empty() || map_id.empty()) {
    error = project_id.empty() ? "projectId is empty" : "mapId is empty";
    return false;
  }

  nav_msgs::OccupancyGrid navigation_map;
  if (map_id == "LIVE_MAP") {
    if (!lio_bridge_.latestMap(navigation_map)) {
      error = "live map is not available";
      return false;
    }
    map_service_.setRawMap(navigation_map);
    if (!map_service_.loadMap(project_id, "")) {
      error = "failed to select live map";
      return false;
    }
  } else if (!map_service_.readSavedGrid(project_id, map_id, navigation_map)) {
    error = "saved map is not available";
    return false;
  }
  if (!applyNavigationConstraints(project_id, map_id, navigation_map, error,
                                  allow_missing_road_network)) return false;

  if (target) {
    const auto& info = navigation_map.info;
    const double target_x = std::floor((target->x - info.origin.position.x) / info.resolution);
    const double target_y = std::floor((target->y - info.origin.position.y) / info.resolution);
    if (!std::isfinite(target_x) || !std::isfinite(target_y) ||
        target_x < 0 || target_y < 0 || target_x >= info.width || target_y >= info.height) {
      error = "navigation target is outside the source occupancy grid";
      return false;
    }
    const int8_t target_occupancy = navigation_map.data[
        static_cast<std::size_t>(target_y) * info.width + static_cast<std::size_t>(target_x)];
    if (target_occupancy < 0 || target_occupancy >= 50) {
      error = "navigation target is outside the road network or inside an obstacle";
      return false;
    }
  }

  const auto stamp = publishNavigationGrid(navigation_map);
  last_navigation_map_publish_time_ = ros::Time::now();
  if (wait_for_costmaps && require_road_network_costmap_ &&
      !waitForNavigationCostmaps(stamp, error)) return false;
  error = "ok";
  ROS_INFO_STREAM("Navigation constraint map published: topic=" << navigation_map_topic_
                  << " project_id=" << project_id << " map_id=" << map_id);
  return true;
}

ros::Time SchedulerNode::publishNavigationGrid(nav_msgs::OccupancyGrid& grid) {
  grid.header.frame_id = "map";
  last_navigation_grid_stamp_ = std::max(ros::Time::now(), last_navigation_grid_stamp_ + ros::Duration(0, 1));
  grid.header.stamp = last_navigation_grid_stamp_;
  navigation_map_pub_.publish(grid);
  return grid.header.stamp;
}

void SchedulerNode::invalidateNavigationMap() {
  if (!require_road_network_costmap_) return;
  std::lock_guard<std::mutex> lock(navigation_map_mutex_);
  navigation_cancel_pub_.publish(actionlib_msgs::GoalID());
  nav_msgs::OccupancyGrid blocked;
  blocked.info.width = blocked.info.height = 1;
  blocked.info.resolution = 0.10;
  blocked.info.origin.orientation.w = 1.0;
  blocked.data.push_back(100);
  publishNavigationGrid(blocked);
  last_navigation_map_publish_time_ = ros::Time();
}

bool SchedulerNode::waitForNavigationCostmaps(const ros::Time& stamp, std::string& error) {
  // A private queue also works when called from the scheduler's ROS timer.
  bool global_ready = false;
  bool local_ready = false;
  ros::CallbackQueue queue;
  ros::NodeHandle listener(nh_);
  listener.setCallbackQueue(&queue);
  auto global = listener.subscribe<std_msgs::Time>("/move_base/global_costmap/static_layer/applied_map", 1,
      [&](const std_msgs::Time::ConstPtr& applied) { global_ready = applied->data == stamp; });
  auto local = listener.subscribe<std_msgs::Time>("/move_base/local_costmap/static_layer/applied_map", 1,
      [&](const std_msgs::Time::ConstPtr& applied) { local_ready = applied->data == stamp; });
  const auto deadline = ros::SteadyTime::now() + ros::WallDuration(3.0);
  while (ros::ok() && !(global_ready && local_ready) && ros::SteadyTime::now() < deadline) {
    queue.callAvailable(ros::WallDuration(0.02));
  }
  if (global_ready && local_ready) return true;
  error = "导航未确认已应用当前路网地图";
  return false;
}

bool SchedulerNode::prepareStandaloneNavigationMap(const geometry_msgs::PoseStamped& goal,
                                                    std::string& error,
                                                    bool allow_missing_road_network) {
  if (!require_road_network_costmap_) return true;
  const auto localization = lio_bridge_.latestStatus();
  const auto& project = localization.localization_project_id;
  const auto& map = localization.localization_map_id;
  if (project.empty() || map.empty() || !lio_bridge_.readyForMap(project, map)) {
    error = "单点导航需要当前地图和有效定位";
    return false;
  }
  geometry_msgs::PoseStamped map_goal;
  try {
    auto source = goal;
    source.header.stamp = ros::Time();
    tf_buffer_.transform(source, map_goal, "map");
  } catch (const tf2::TransformException& issue) {
    error = std::string("navigation goal transform unavailable: ") + issue.what();
    return false;
  }
  if (!publishNavigationMap(project, map, error, &map_goal.pose.position, true,
                            allow_missing_road_network)) return false;
  if (!lio_bridge_.readyForMap(project, map)) {
    error = "等待路网地图期间定位已失效";
    return false;
  }
  return true;
}

bool SchedulerNode::applyNavigationConstraints(const std::string& project_id,
                                               const std::string& map_id,
                                               nav_msgs::OccupancyGrid& navigation_map,
                                               std::string& error,
                                               bool allow_missing_road_network) const {
  const std::size_t expected_cells =
      static_cast<std::size_t>(navigation_map.info.width) *
      static_cast<std::size_t>(navigation_map.info.height);
  if (!std::isfinite(navigation_map.info.resolution) || navigation_map.info.resolution <= 0.0 ||
      !std::isfinite(navigation_map.info.origin.position.x) ||
      !std::isfinite(navigation_map.info.origin.position.y) ||
      navigation_map.info.width == 0U ||
      navigation_map.info.height == 0U ||
      navigation_map.data.size() != expected_cells) {
    error = "source occupancy grid metadata is invalid";
    return false;
  }

  RoadNetwork road_network;
  const bool has_road_network = road_networks_.get(project_id, map_id, road_network) &&
                                road_network.points.size() >= 3U;
  if (!has_road_network && !allow_missing_road_network) {
    error = "road network is not configured for the task map";
    return false;
  }
  const std::vector<Region> obstacles =
      map_service_.obstacleRegions(project_id, map_id);
  const std::vector<Region> erases =
      map_service_.eraseRegions(project_id, map_id);
  const std::vector<Region> crops =
      map_service_.cropRegions(project_id, map_id);
  const double resolution = navigation_map.info.resolution;
  const double origin_x = navigation_map.info.origin.position.x;
  const double origin_y = navigation_map.info.origin.position.y;
  std::size_t road_cells = 0U;
  std::size_t blocked_cells = 0U;
  std::size_t erased_cells = 0U;

  for (uint32_t row = 0; row < navigation_map.info.height; ++row) {
    const double world_y = origin_y + (static_cast<double>(row) + 0.5) * resolution;
    for (uint32_t column = 0; column < navigation_map.info.width; ++column) {
      const double world_x =
          origin_x + (static_cast<double>(column) + 0.5) * resolution;
      const std::size_t index =
          static_cast<std::size_t>(row) * navigation_map.info.width + column;
      bool allowed = !has_road_network || pointInPolygon(world_x, world_y, road_network.points);
      if (allowed) {
        ++road_cells;
        bool has_enabled_crop = false;
        bool inside_crop = false;
        for (const Region& crop : crops) {
          if (!crop.enabled || crop.polygon.size() < 3U) continue;
          has_enabled_crop = true;
          if (pointInPolygon(world_x, world_y, crop.polygon)) {
            inside_crop = true;
            break;
          }
        }
        if (has_enabled_crop && !inside_crop) allowed = false;
      }
      if (allowed) {
        bool inside_erase = false;
        for (const Region& erase : erases) {
          if (erase.enabled && erase.polygon.size() >= 3U &&
              pointInPolygon(world_x, world_y, erase.polygon)) {
            inside_erase = true;
            break;
          }
        }
        for (const Region& obstacle : obstacles) {
          if (obstacle.enabled && obstacle.polygon.size() >= 3U &&
              pointInPolygon(world_x, world_y, obstacle.polygon)) {
            allowed = false;
            break;
          }
        }
        if (allowed && inside_erase) {
          if (navigation_map.data[index] != 0) {
            navigation_map.data[index] = 0;
            ++erased_cells;
          }
        }
      }
      if (!allowed) {
        navigation_map.data[index] = 100;
        ++blocked_cells;
      }
    }
  }

  if (road_cells == 0U) {
    error = "road network does not overlap the source occupancy grid";
    return false;
  }

  ROS_DEBUG_STREAM("Navigation constraint grid built: project_id=" << project_id
                  << " map_id=" << map_id
                  << " size=" << navigation_map.info.width << "x"
                  << navigation_map.info.height
                  << " road_vertices=" << road_network.points.size()
                  << " obstacle_regions=" << obstacles.size()
                  << " erase_regions=" << erases.size()
                  << " crop_regions=" << crops.size()
                  << " erased_cells=" << erased_cells
                  << " blocked_cells=" << blocked_cells);
  return true;
}

bool SchedulerNode::setControlMode(int mode, const std::string& reason) {
  if (mode != 0 && mode != 1) {
    ROS_WARN_STREAM("Control mode rejected: value=" << mode
                    << " expected=0(automatic)|1(manual)");
    return false;
  }

  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  if (!radar_lock || (mode == 0 && !lio_bridge_.latestStatus().mapping_session_id.empty())) {
    ROS_WARN("Control mode change rejected during radar transition or mapping");
    return false;
  }
  if (mode == 1) {
    if (task_manager_.state() == SchedulerState::Running) {
      return pauseTask(reason.empty() ? "manual_mode_selected" : reason);
    }
    publishNavigationStop(3, reason.empty() ? "manual_mode_selected" : reason);
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
  }
  publishNavigationControlMode(static_cast<int8_t>(mode),
                               reason.empty() ? "control_mode_changed" : reason);
  return true;
}

int SchedulerNode::controlMode() const {
  return navigation_control_mode_.load();
}

bool SchedulerNode::applyManualDrive(double remote_x,
                                     double remote_y,
                                     double speed_ratio,
                                     double max_speed_mps) {
  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  if (!radar_lock) return false;
  if (emergency_stop_active_.load()) {
    chassis_.stopMotion();
    ROS_WARN_STREAM("Manual drive rejected: emergency_stop_active=true"
                    << " remote_x=" << remote_x
                    << " remote_y=" << remote_y
                    << " speed_ratio=" << speed_ratio
                    << " max_speed_mps=" << max_speed_mps);
    return false;
  }
  if (controlMode() != 1) {
    chassis_.stopMotion();
    ROS_WARN_STREAM("Manual drive rejected: control_mode=automatic"
                    << " remote_x=" << remote_x
                    << " remote_y=" << remote_y
                    << " speed_ratio=" << speed_ratio
                    << " max_speed_mps=" << max_speed_mps);
    return false;
  }
  ROS_INFO_STREAM("Manual drive: remote_x=" << remote_x
                  << " remote_y=" << remote_y
                  << " speed_ratio=" << speed_ratio
                  << " max_speed_mps=" << max_speed_mps);
  if (lio_bridge_.latestStatus().mapping_session_id.empty()) {
    publishNavigationStop(0, "manual_drive");
  }
  chassis_.publishManualDrive(remote_x, remote_y, speed_ratio, max_speed_mps);
  return true;
}

void SchedulerNode::triggerEmergencyStop() {
  emergency_stop_active_.store(true);
  chassis_.triggerEmergencyStopCommand();
  stopTask("emergency_stop");
  ROS_ERROR_STREAM("Emergency stop activated: navigation_topic=" << navigation_stop_topic_
                   << " chassis_motion=stopped");
}

bool SchedulerNode::emergencyStopActive() const {
  return emergency_stop_active_.load();
}

bool SchedulerNode::setNavigationMaxSpeed(double speed_mps) {
  std::lock_guard<std::mutex> lock(navigation_control_mutex_);
  if (!std::isfinite(speed_mps) || speed_mps <= 0.0 || speed_mps > navigation_max_speed_limit_mps_) {
    return false;
  }
  navigation_base_speed_mps_ = speed_mps;
  const double effective_speed = slowdown_limit_active_
      ? std::min(navigation_base_speed_mps_, slowdown_limit_mps_)
      : navigation_base_speed_mps_;
  publishNavigationSpeedLocked(
      effective_speed,
      slowdown_limit_active_ ? "base_speed_updated_with_slowdown_limit"
                             : "base_speed_updated");
  return true;
}

void SchedulerNode::publishNavigationSpeedLocked(
    double speed_mps,
    const std::string& reason) {
  navigation_max_speed_mps_ = speed_mps;
  std_msgs::Float32 msg;
  msg.data = static_cast<float>(speed_mps);
  navigation_max_speed_pub_.publish(msg);
  ROS_INFO_STREAM("Navigation max speed updated: topic=" << navigation_max_speed_topic_
                  << " speed_mps=" << speed_mps
                  << " base_speed_mps=" << navigation_base_speed_mps_
                  << " reason=" << reason);
}

double SchedulerNode::navigationMaxSpeed() const {
  std::lock_guard<std::mutex> lock(navigation_control_mutex_);
  return navigation_max_speed_mps_;
}

bool SchedulerNode::publishInElevatorGoal(double x,
                                          double y,
                                          double z,
                                          double heading_deg,
                                          const std::string& frame_id,
                                          std::string& error) {
  if (!std::isfinite(heading_deg)) {
    error = "headingDeg is invalid";
    return false;
  }
  const double yaw = heading_deg * 3.14159265358979323846 / 180.0;
  return publishInElevatorGoal(x, y, z,
                               0.0,
                               0.0,
                               std::sin(yaw * 0.5),
                               std::cos(yaw * 0.5),
                               frame_id,
                               error);
}

bool SchedulerNode::publishInElevatorGoal(double x,
                                          double y,
                                          double z,
                                          double qx,
                                          double qy,
                                          double qz,
                                          double qw,
                                          const std::string& frame_id,
                                          std::string& error) {
  if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z) ||
      !std::isfinite(qx) || !std::isfinite(qy) ||
      !std::isfinite(qz) || !std::isfinite(qw)) {
    error = "pose contains invalid number";
    return false;
  }
  const double norm = std::sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
  if (norm <= 1e-9) {
    error = "orientation quaternion is zero";
    return false;
  }

  geometry_msgs::PoseStamped goal;
  goal.header.stamp = ros::Time::now();
  goal.header.frame_id = frame_id.empty() ? "odom" : frame_id;
  goal.pose.position.x = x;
  goal.pose.position.y = y;
  goal.pose.position.z = z;
  goal.pose.orientation.x = qx / norm;
  goal.pose.orientation.y = qy / norm;
  goal.pose.orientation.z = qz / norm;
  goal.pose.orientation.w = qw / norm;
  if (elevator_door_gate_) {
    error = "verified elevator entry requires the automatic elevator workflow";
    return false;
  }
  if (mpc_elevator_navigation_) {
    std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
    if (!radar_lock) {
      error = "正在切图或重定位";
      return false;
    }
    const auto state = task_manager_.state();
    if (state == SchedulerState::Mapping || state == SchedulerState::Planning ||
        state == SchedulerState::Running || state == SchedulerState::Paused) {
      error = "a task already owns the navigation controller";
      return false;
    }
    bool elevator_workflow_active;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      elevator_workflow_active = transport_task_active_;
    }
    const auto localization = lio_bridge_.latestStatus();
    const double pose_age = (ros::Time::now() - localization.stamp).toSec();
    if (elevator_workflow_active || emergency_stop_active_.load() ||
        navigation_control_mode_.load() != 0 || !localization.radar_localization_ready ||
        pose_age < -0.1 || pose_age >= 1.0) {
      error = "in-elevator goal requires no active transport workflow, automatic mode and fresh localization";
      return false;
    }
    if (in_elevator_goal_pub_.getNumSubscribers() == 0U) {
      error = "in-elevator MPC goal subscriber is unavailable";
      return false;
    }
    try {
      geometry_msgs::PoseStamped map_goal;
      auto source_goal = goal;
      source_goal.header.stamp = ros::Time(0);
      tf_buffer_.transform(source_goal, map_goal, "map");
    } catch (const tf2::TransformException& issue) {
      error = std::string("in-elevator goal transform unavailable: ") + issue.what();
      return false;
    }
    if (!prepareStandaloneNavigationMap(goal, error)) return false;
    if (emergency_stop_active_.load()) {
      error = "emergency stop is active";
      return false;
    }
    publishNavigationStop(0, "mqtt_in_elevator_goal");
    chassis_.setTaskEnabled(true);
  }
  in_elevator_goal_pub_.publish(goal);
  error = "published";
  ROS_INFO_STREAM("In-elevator goal published: topic=" << in_elevator_goal_topic_
                  << " frame_id=" << goal.header.frame_id
                  << " x=" << goal.pose.position.x
                  << " y=" << goal.pose.position.y
                  << " z=" << goal.pose.position.z
                  << " q=(" << goal.pose.orientation.x
                  << "," << goal.pose.orientation.y
                  << "," << goal.pose.orientation.z
                  << "," << goal.pose.orientation.w << ")");
  return true;
}

bool SchedulerNode::publishNavigationGoal(double x,
                                          double y,
                                          double z,
                                          double heading_deg,
                                          const std::string& frame_id,
                                          std::string& error) {
  if (!std::isfinite(heading_deg)) {
    error = "headingDeg is invalid";
    return false;
  }
  const double yaw = heading_deg * 3.14159265358979323846 / 180.0;
  return publishNavigationGoal(x, y, z,
                               0.0,
                               0.0,
                               std::sin(yaw * 0.5),
                               std::cos(yaw * 0.5),
                               frame_id,
                               error);
}

bool SchedulerNode::publishNavigationGoal(double x,
                                          double y,
                                          double z,
                                          double qx,
                                          double qy,
                                          double qz,
                                          double qw,
                                          const std::string& frame_id,
                                          std::string& error) {
  geometry_msgs::PoseStamped goal;
  goal.header.frame_id = frame_id;
  goal.pose.position.x = x;
  goal.pose.position.y = y;
  goal.pose.position.z = z;
  goal.pose.orientation.x = qx;
  goal.pose.orientation.y = qy;
  goal.pose.orientation.z = qz;
  goal.pose.orientation.w = qw;
  return dispatchNavigationGoal(goal, false, error);
}

void SchedulerNode::handleRvizNavigationGoal(const geometry_msgs::PoseStamped::ConstPtr& goal) {
  std::string error;
  if (!dispatchNavigationGoal(*goal, true, error)) {
    ROS_WARN_STREAM("RViz navigation goal rejected: " << error);
  }
}

bool SchedulerNode::dispatchNavigationGoal(geometry_msgs::PoseStamped goal,
                                           bool from_rviz,
                                           std::string& error) {
  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  if (!radar_lock || !lio_bridge_.latestStatus().radar_localization_ready) {
    error = "localization is not ready";
    return false;
  }
  const auto& position = goal.pose.position;
  auto& orientation = goal.pose.orientation;
  if (!std::isfinite(position.x) || !std::isfinite(position.y) || !std::isfinite(position.z) ||
      !std::isfinite(orientation.x) || !std::isfinite(orientation.y) ||
      !std::isfinite(orientation.z) || !std::isfinite(orientation.w)) {
    error = "pose contains invalid number";
    return false;
  }
  const double norm = std::sqrt(orientation.x * orientation.x + orientation.y * orientation.y +
                                orientation.z * orientation.z + orientation.w * orientation.w);
  if (!std::isfinite(norm) || norm <= 1e-9) {
    error = "orientation quaternion is invalid";
    return false;
  }
  if (emergency_stop_active_.load()) {
    error = "emergency stop is active";
    return false;
  }
  const SchedulerState task_state = task_manager_.state();
  if (task_state == SchedulerState::Mapping ||
      task_state == SchedulerState::Planning ||
      task_state == SchedulerState::Running ||
      task_state == SchedulerState::Paused) {
    error = "navigation goal is unavailable while a task is active";
    return false;
  }
  if (navigation_goal_pub_.getNumSubscribers() == 0U) {
    error = "navigation goal subscriber is unavailable";
    return false;
  }
  const auto rvizGoalAllowed = [&]() {
    if (!from_rviz) return true;
    if (navigation_control_mode_.load() != 0) {
      error = "RViz navigation requires automatic control mode";
      return false;
    }
    std::lock_guard<std::mutex> lock(transport_mutex_);
    if (transport_task_active_) {
      error = "a transport task already owns the navigation controller";
      return false;
    }
    return true;
  };
  if (!rvizGoalAllowed()) return false;
  if (goal.header.frame_id.empty()) goal.header.frame_id = "map";
  orientation.x /= norm;
  orientation.y /= norm;
  orientation.z /= norm;
  orientation.w /= norm;

  const bool allow_missing_road_network = from_rviz && pnh_.param("simulation", false);
  if (!prepareStandaloneNavigationMap(goal, error, allow_missing_road_network)) return false;
  if (emergency_stop_active_.load()) {
    error = "emergency stop is active";
    return false;
  }
  if (!rvizGoalAllowed()) return false;
  const char* source = from_rviz ? "rviz_navigation_goal" : "mqtt_navigation_goal";
  if (!from_rviz) publishNavigationControlMode(0, source);
  publishNavigationStop(0, source);
  chassis_.setTaskEnabled(true);
  goal.header.stamp = ros::Time::now();
  navigation_goal_pub_.publish(goal);
  error = "published";
  ROS_INFO_STREAM("Navigation goal published: topic=" << navigation_goal_topic_
                  << " frame_id=" << goal.header.frame_id
                  << " x=" << goal.pose.position.x
                  << " y=" << goal.pose.position.y
                  << " z=" << goal.pose.position.z
                  << " q=(" << goal.pose.orientation.x
                  << "," << goal.pose.orientation.y
                  << "," << goal.pose.orientation.z
                  << "," << goal.pose.orientation.w << ")"
                  << " source=" << source);
  return true;
}

void SchedulerNode::setManualSpeedLimit(double speed_mps) {
  chassis_.setManualSpeedLimit(speed_mps);
}

void SchedulerNode::resetSlowdownSpeedLimit() {
  std::lock_guard<std::mutex> lock(navigation_control_mutex_);
  slowdown_limit_active_ = false;
  slowdown_limit_mps_ = 0.0;
  slowdown_region_ids_.clear();
  slowdown_candidate_active_ = false;
  slowdown_candidate_limit_mps_ = 0.0;
  slowdown_candidate_region_ids_.clear();
  slowdown_candidate_cycles_ = 0;
}

void SchedulerNode::updateSlowdownSpeedLimit() {
  if (task_manager_.state() != SchedulerState::Running) {
    std::lock_guard<std::mutex> lock(navigation_control_mutex_);
    const bool restore_base_speed = slowdown_limit_active_;
    slowdown_limit_active_ = false;
    slowdown_limit_mps_ = 0.0;
    slowdown_region_ids_.clear();
    slowdown_candidate_active_ = false;
    slowdown_candidate_limit_mps_ = 0.0;
    slowdown_candidate_region_ids_.clear();
    slowdown_candidate_cycles_ = 0;
    if (restore_base_speed) {
      publishNavigationSpeedLocked(navigation_base_speed_mps_,
                                   "task_not_running_slowdown_cleared");
    }
    return;
  }
  if (latest_path_.project_id.empty() || latest_path_.map_id.empty()) {
    return;
  }
  const RobotStatus status = lio_bridge_.latestStatus();
  if (!status.has_pose) {
    ROS_WARN_THROTTLE(5.0, "Slowdown region check skipped: robot pose unavailable");
    return;
  }

  geometry_msgs::PoseStamped source_pose;
  source_pose.header.frame_id =
      status.pose_frame_id.empty() ? "odom" : status.pose_frame_id;
  source_pose.header.stamp = ros::Time(0);
  source_pose.pose.position.x = status.pose.x;
  source_pose.pose.position.y = status.pose.y;
  source_pose.pose.orientation.z = std::sin(status.pose.theta * 0.5);
  source_pose.pose.orientation.w = std::cos(status.pose.theta * 0.5);
  geometry_msgs::PoseStamped map_pose;
  if (source_pose.header.frame_id == "map") {
    map_pose = source_pose;
  } else {
    try {
      tf_buffer_.transform(source_pose, map_pose, "map", ros::Duration(0.02));
    } catch (const tf2::TransformException& exception) {
      ROS_WARN_STREAM_THROTTLE(
          5.0, "Slowdown region check skipped: transform "
                   << source_pose.header.frame_id << " -> map unavailable: "
                   << exception.what());
      return;
    }
  }

  const std::vector<Region> regions = map_service_.slowdownRegions(
      latest_path_.project_id, latest_path_.map_id);
  bool candidate_active = false;
  double candidate_limit = navigation_max_speed_limit_mps_;
  std::vector<std::string> candidate_ids;
  for (const Region& region : regions) {
    if (!region.enabled || region.polygon.size() < 3U ||
        !std::isfinite(region.speed_limit_mps) ||
        region.speed_limit_mps <= 0.0) {
      continue;
    }
    if (!pointInPolygon(map_pose.pose.position.x,
                        map_pose.pose.position.y,
                        region.polygon)) {
      continue;
    }
    candidate_active = true;
    candidate_limit = std::min(candidate_limit, region.speed_limit_mps);
    candidate_ids.push_back(region.id);
  }
  std::sort(candidate_ids.begin(), candidate_ids.end());
  std::ostringstream candidate_id_stream;
  for (std::size_t index = 0; index < candidate_ids.size(); ++index) {
    if (index > 0U) candidate_id_stream << ",";
    candidate_id_stream << candidate_ids[index];
  }
  const std::string candidate_region_ids = candidate_id_stream.str();

  std::lock_guard<std::mutex> lock(navigation_control_mutex_);
  const bool same_candidate =
      slowdown_candidate_active_ == candidate_active &&
      slowdown_candidate_region_ids_ == candidate_region_ids &&
      (!candidate_active ||
       std::abs(slowdown_candidate_limit_mps_ - candidate_limit) < 1e-6);
  if (same_candidate) {
    ++slowdown_candidate_cycles_;
  } else {
    slowdown_candidate_active_ = candidate_active;
    slowdown_candidate_limit_mps_ = candidate_active ? candidate_limit : 0.0;
    slowdown_candidate_region_ids_ = candidate_region_ids;
    slowdown_candidate_cycles_ = 1;
  }
  if (slowdown_candidate_cycles_ < slowdown_region_debounce_cycles_) return;

  const bool state_changed =
      slowdown_limit_active_ != candidate_active ||
      slowdown_region_ids_ != candidate_region_ids ||
      (candidate_active &&
       std::abs(slowdown_limit_mps_ - candidate_limit) >= 1e-6);
  if (!state_changed) return;

  slowdown_limit_active_ = candidate_active;
  slowdown_limit_mps_ = candidate_active ? candidate_limit : 0.0;
  slowdown_region_ids_ = candidate_region_ids;
  const double effective_speed = slowdown_limit_active_
      ? std::min(navigation_base_speed_mps_, slowdown_limit_mps_)
      : navigation_base_speed_mps_;
  publishNavigationSpeedLocked(
      effective_speed,
      slowdown_limit_active_ ? "entered_slowdown_region"
                             : "left_slowdown_region");
  ROS_INFO_STREAM("Slowdown region state changed: active="
                  << (slowdown_limit_active_ ? "true" : "false")
                  << " project_id=" << latest_path_.project_id
                  << " map_id=" << latest_path_.map_id
                  << " region_ids="
                  << (slowdown_region_ids_.empty() ? "<none>"
                                                  : slowdown_region_ids_)
                  << " region_limit_mps=" << slowdown_limit_mps_
                  << " effective_speed_mps=" << effective_speed);
}

void SchedulerNode::setChassisLightingCommand(uint16_t command) {
  chassis_.setLightingCommand(command);
}

void SchedulerNode::requestChassisFaultReset() {
  chassis_.requestFaultReset();
}

void SchedulerNode::setChassisCylinderCommand(uint16_t command) {
  chassis_.setCylinderCommand(command);
}

bool SchedulerNode::setChassisBrakePosition(double position) {
  return chassis_.setBrakePosition(position);
}

void SchedulerNode::publishPath(const PlannedPath& path) {
  nav_msgs::Path msg;
  msg.header.frame_id = path.points.empty() ? "map" : path.points.front().header.frame_id;
  msg.header.stamp = ros::Time::now();
  msg.poses = path.points;
  path_pub_.publish(msg);
}

}  // namespace tile_scheduler_cpp

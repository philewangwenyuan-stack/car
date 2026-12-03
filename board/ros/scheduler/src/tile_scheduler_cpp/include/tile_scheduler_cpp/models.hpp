#pragma once

#include <geometry_msgs/Pose2D.h>
#include <geometry_msgs/Point.h>
#include <geometry_msgs/PoseStamped.h>
#include <nav_msgs/OccupancyGrid.h>
#include <ros/time.h>

#include <cstdint>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

enum class SchedulerState {
  Idle,
  Mapping,
  Planning,
  Ready,
  Running,
  Paused,
  Stopped,
  Completed,
  Error
};

enum class OperationState {
  Idle,
  Loading,
  Unloading,
  Transporting,
  ReturningToLoading,
  Parking
};

struct DeliveryTarget {
  std::string point_id;
  int repeat{1};
  std::vector<std::string> outbound_waypoint_ids;
  std::vector<std::string> return_waypoint_ids;
  std::vector<std::string> outbound_stop_waypoint_ids;
  std::vector<std::string> return_stop_waypoint_ids;
};

struct ElevatorMotionGoal {
  bool configured{false};
  std::string frame_id{"odom"};
  geometry_msgs::Pose2D pose;
};

struct ParkingPointBinding {
  std::string map_id;
  std::string point_id;
  std::string elevator_point_id;
  std::string elevator_floor;
  std::string elevator_device_code;
  std::string exit_point_id;
  ElevatorMotionGoal enter_goal;
  ElevatorMotionGoal exit_goal;
};

struct TaskRuntimeStatus {
  std::string project_id;
  std::string task_id;
  std::string map_id;
  SchedulerState state{SchedulerState::Idle};
  OperationState operation_state{OperationState::Idle};
  std::size_t current_path_index{0};
  std::size_t total_path_points{0};
  double progress_percent{0.0};
  std::string continue_token;
  uint64_t started_at_ms{0};
  uint64_t finished_at_ms{0};
  std::string reason;
  std::string current_point_id;
  std::string route_point_id;
  std::string route_point_type;
  std::string current_unloading_point_id;
  std::string current_floor_id;
  std::string target_floor_id;
  std::size_t unloading_index{0};
  int unloading_completed_count{0};
  int unloading_target_count{0};
};

enum class RegionKind {
  Work,
  Obstacle,
  Erase,
  Crop,
  Slowdown,
  OneWay
};

struct Region {
  std::string project_id;
  std::string id;
  std::string name;
  std::string map_id;
  RegionKind kind{RegionKind::Work};
  std::vector<geometry_msgs::Point> polygon;
  geometry_msgs::Pose2D start_pose;
  geometry_msgs::Pose2D end_pose;
  std::string direction{"x"};
  int order{0};
  bool enabled{true};
  double speed_limit_mps{0.0};
  double one_way_heading_deg{0.0};
};

struct TaskConfig {
  std::string project_id;
  std::string task_id{"task"};
  std::string map_id;
  std::vector<std::string> selected_region_ids;
  std::vector<int> repeats;
  double run_speed_mps{0.1};
  std::string start_point_id;
  std::string end_point_id;
  bool has_start_pose{false};
  bool has_end_pose{false};
  geometry_msgs::Pose2D start_pose;
  geometry_msgs::Pose2D end_pose;
  std::string loading_point_id;
  std::vector<DeliveryTarget> unloading_targets;
  std::vector<ParkingPointBinding> parking_points;
  std::string elevator_device_code;
};

struct TaskPoint {
  std::string project_id;
  std::string id;
  std::string name;
  std::string type;
  std::string map_id;
  std::string elevator_device_code;
  std::string elevator_point_id;
  geometry_msgs::Pose2D pose;
  bool enabled{true};
};

struct RoadNetwork {
  std::string project_id;
  std::string map_id;
  std::vector<geometry_msgs::Point> points;
  uint32_t version{0};
  uint64_t updated_at_ms{0};
};

struct PlannedPath {
  std::string project_id;
  std::string task_id;
  std::string map_id;
  std::vector<geometry_msgs::PoseStamped> points;
  uint32_t version{0};
  ros::Time stamp;
  bool continuous_waypoints{false};
};

struct LocalMapInfo {
  std::string project_id;
  std::string map_id;
  std::string map_name;
  std::string floor_id;
  std::string floor_name;
  uint64_t created_at_ms{0};
  std::vector<uint8_t> thumbnail_jpeg;
  bool alignment_yaw_available{false};
  double alignment_yaw_deg{0.0};
};

struct ChassisTelemetry {
  bool valid{false};
  bool battery_valid{false};
  double battery_level{0.0};
  double left_wheel_speed_mps{0.0};
  double right_wheel_speed_mps{0.0};
  double brake_actuator_position{0.0};
  int system_status{0};
  int run_status{0};
  int operation_mode{0};
  double actual_steering_angle_deg{0.0};
  int cylinder_position{0};
  int lighting_status{0};
  bool device_emergency_fault{false};
  bool remote_emergency_fault{false};
  bool steering_wheel_fault{false};
  bool left_wheel_fault{false};
  bool right_wheel_fault{false};
  bool cylinder_sensor_fault{false};
  bool collision_sensor_triggered{false};
  bool left_front_obstacle_triggered{false};
  bool left_rear_obstacle_triggered{false};
  bool right_front_obstacle_triggered{false};
  bool right_rear_obstacle_triggered{false};
};

struct RobotStatus {
  geometry_msgs::Pose2D pose;
  std::string pose_frame_id{"odom"};
  bool has_pose{false};
  bool chassis_connected{false};
  bool radar_system_status_available{false};
  std::string radar_system_status;
  bool radar_localization_ready{false};
  std::string radar_localization_message;
  std::string localization_project_id, localization_map_id, localization_session_id, localization_attempt_id;
  std::string work_project_id, work_map_id;
  std::string mapping_project_id, mapping_map_id, mapping_floor_id, mapping_session_id;
  bool localization_quality_available{false};
  int localization_quality{0};
  bool current_alignment_yaw_available{false};
  double current_alignment_yaw_deg{0.0};
  bool current_map_alignment_yaw_available{false};
  double current_map_alignment_yaw_deg{0.0};
  std::string elevator_workflow_state{"idle"};
  std::string elevator_workflow_message{"idle"};
  int64_t elevator_task_id{0};
  std::string elevator_device_code;
  ChassisTelemetry chassis;
  ros::Time stamp;
};

}  // namespace tile_scheduler_cpp

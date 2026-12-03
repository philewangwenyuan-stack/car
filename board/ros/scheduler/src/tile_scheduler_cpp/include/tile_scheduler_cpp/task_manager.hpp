#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>

#include <mutex>

namespace tile_scheduler_cpp {

class TaskManager {
public:
  explicit TaskManager(ros::NodeHandle& nh);

  void setTaskConfig(const TaskConfig& task);
  bool setTaskIdentity(const std::string& project_id,
                       const std::string& task_id,
                       std::string& error);
  void beginPlanning(const TaskConfig& task);
  void setPlannedPath(const PlannedPath& path);
  void planningFailed(const std::string& reason);
  TaskConfig taskConfig() const;
  bool hasTask() const;

  void start(const PlannedPath& path, bool pass_through = false);
  void pause();
  void pauseFor(OperationState state, const std::string& reason);
  void resumeRunning(OperationState state, const std::string& reason = "");
  void complete(const std::string& reason);
  void stop(const std::string& reason);
  bool tick(const RobotStatus& robot);  // True when navigation has stalled.
  void setOperationState(OperationState state);
  void setCurrentMapContext(const std::string& project_id,
                            const std::string& map_id,
                            const std::string& floor_id);
  void setWorkflowStatus(const std::string& current_point_id,
                         const std::string& route_point_id,
                         const std::string& route_point_type,
                         const std::string& unloading_point_id,
                         const std::string& current_floor_id,
                         const std::string& target_floor_id,
                         std::size_t unloading_index,
                         int completed_count,
                         int target_count);

  SchedulerState state() const;
  std::size_t currentGoalIndex() const;
  TaskRuntimeStatus runtimeStatus() const;
  bool claimContinue(const std::string& project, const std::string& task, const std::string& token);

private:
  std::string continueTokenLocked() const;
  mutable std::mutex mutex_;
  const std::string continue_epoch_;
  uint64_t pause_revision_{0};
  TaskConfig task_;
  PlannedPath active_path_;
  SchedulerState state_{SchedulerState::Idle};
  std::size_t current_goal_index_{0};
  bool pass_through_{false};
  double waypoint_radius_{0.30}, stall_timeout_{30.0};
  ros::Time progress_stamp_;
  geometry_msgs::Pose2D progress_pose_;
  double goal_reach_dist_{0.15};
  double goal_yaw_tolerance_{0.1745329252};
  double goal_stopped_speed_{0.02};
  double goal_settle_sec_{0.4};
  ros::Time goal_settle_started_, settle_pose_stamp_;
  geometry_msgs::Pose2D settle_pose_;
  std::string stop_reason_;
  OperationState operation_state_{OperationState::Idle};
  uint64_t started_at_ms_{0};
  uint64_t finished_at_ms_{0};
  std::string current_point_id_;
  std::string route_point_id_;
  std::string route_point_type_;
  std::string current_unloading_point_id_;
  std::string current_floor_id_;
  std::string target_floor_id_;
  std::size_t unloading_index_{0};
  int unloading_completed_count_{0};
  int unloading_target_count_{0};
};

}  // namespace tile_scheduler_cpp

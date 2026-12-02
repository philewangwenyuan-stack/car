#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <diagnostic_msgs/DiagnosticArray.h>
#include <nav_msgs/OccupancyGrid.h>
#include <nav_msgs/Odometry.h>
#include <geometry_msgs/PoseWithCovarianceStamped.h>
#include <ros/ros.h>
#include <std_msgs/String.h>
#include <std_msgs/Header.h>
#include <tf2_ros/buffer.h>

#include <mutex>
#include <map>
#include <cstdint>
#include <string>

namespace tile_scheduler_cpp {

class LioBridge {
public:
  LioBridge(ros::NodeHandle& nh, tf2_ros::Buffer& tf_buffer);

  bool latestMap(nav_msgs::OccupancyGrid& out, const std::string& project = "",
                 const std::string& session = "") const;
  uint64_t mapRevision() const;
  RobotStatus latestStatus() const;
  void mappingSession(const std::string& project, const std::string& map,
                      const std::string& floor, const std::string& session);
  void mappingSaved(const std::string& project, const std::string& map);
  void localizationMapLoading(const std::string& project, const std::string& map,
                              const std::string& session);
  bool armLocalization(const std::string& project, const std::string& map,
                       const std::string& session, bool armed);
  void localizationWaitingForInitialPose(const std::string& project = "", const std::string& map = "");
  bool canAcceptInitialPose() const;
  bool readyForMap(const std::string& project, const std::string& map) const;
  void localizationRequested(const std::string& attempt = "");
  void localizationFailed(const std::string& message);
  void updateLocalizationTimeout();

private:
  void mapCallback(const nav_msgs::OccupancyGridConstPtr& msg);
  void odomCallback(const nav_msgs::OdometryConstPtr& msg);
  void initialPoseCallback(const geometry_msgs::PoseWithCovarianceStampedConstPtr& msg);
  void lioModeCallback(const std_msgs::StringConstPtr& msg);

  void localizationResult(const std_msgs::HeaderConstPtr& msg);
  void registrationCallback(const diagnostic_msgs::DiagnosticArrayConstPtr& msg);
  void resetRegistrationHealth();
  void failLocalization(const std::string& reason);
  void confirmLocalization();
  void evaluateRegistrationFrame(const ros::Time& stamp);
  bool registrationFresh() const;
  struct RegistrationFrame {
    bool has_pose{false}, has_diagnostics{false};
    bool nonfinite_update{false};
    std::string pose_problem, registration_problem;
  };
  tf2_ros::Buffer& tf_buffer_;
  std::string lio_mode_, localization_project_, localization_map_;
  bool map_loaded_{false}, match_confirmed_{false};
  ros::Time initial_request_stamp_;
  ros::WallTime last_odom_wall_;
  unsigned valid_frames_{0};
  unsigned bad_registration_frames_{0};
  bool registration_gate_enabled_{false};
  int registration_stable_frames_{5}, registration_bad_frames_{15};
  double registration_max_age_sec_{1.0}, registration_fitness_max_m2_{0.05};
  double registration_inlier_min_{0.4}, registration_correspondences_min_{300.0};
  double registration_xy_variance_max_{0.01}, registration_yaw_variance_max_{0.00274};
  double registration_pose_jump_m_{0.20}, registration_yaw_jump_rad_{0.1745};
  std::map<ros::Time, RegistrationFrame> pending_registration_;
  ros::Time registration_pose_stamp_, paired_registration_stamp_;
  ros::WallTime paired_registration_wall_;
  double registration_pose_x_{0.0}, registration_pose_y_{0.0}, registration_pose_yaw_{0.0};
  ros::Subscriber result_sub_;
  ros::Subscriber registration_sub_;
  mutable std::mutex mutex_;
  nav_msgs::OccupancyGrid latest_map_;
  RobotStatus status_;
  bool has_map_{false};
  ros::Time mapping_started_at_;
  uint64_t map_revision_{0};
  uint64_t odom_revision_{0};
  uint64_t localization_start_odom_revision_{0};
  bool localization_waiting_for_odom_{false};
  ros::WallTime localization_started_at_;
  double localization_timeout_sec_{30.0};
  double localization_quality_position_reference_m_{0.1};
  double localization_quality_heading_reference_rad_{0.17453292519943295};

  ros::Subscriber map_sub_;
  ros::Subscriber odom_sub_;
  ros::Subscriber initial_pose_sub_;
  ros::Subscriber lio_mode_sub_;
};

}  // namespace tile_scheduler_cpp

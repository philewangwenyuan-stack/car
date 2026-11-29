#include "tile_scheduler_cpp/lio_bridge.hpp"

#include <geometry_msgs/PoseStamped.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>

#include <algorithm>
#include <cmath>

namespace tile_scheduler_cpp {

LioBridge::LioBridge(ros::NodeHandle& nh, tf2_ros::Buffer& tf_buffer)
    : tf_buffer_(tf_buffer) {
  std::string map_topic;
  std::string odom_topic;
  std::string lio_mode_topic;
  std::string initial_pose_topic;
  nh.param<std::string>("map_topic", map_topic, "/map");
  nh.param<std::string>("odom_topic", odom_topic, "/odom");
  nh.param<std::string>("lio_mode_topic", lio_mode_topic, "/tile_lio_mode");
  nh.param<std::string>("lio_initial_pose_topic", initial_pose_topic, "/initialpose");
  nh.param("lio_localization_timeout_sec", localization_timeout_sec_, 30.0);
  nh.param("localization_quality_position_reference_m",
           localization_quality_position_reference_m_, 0.1);
  double heading_reference_deg = 10.0;
  nh.param("localization_quality_heading_reference_deg", heading_reference_deg, 10.0);
  localization_quality_position_reference_m_ =
      std::max(1e-6, localization_quality_position_reference_m_);
  localization_quality_heading_reference_rad_ =
      std::max(1e-6, heading_reference_deg * 3.14159265358979323846 / 180.0);

  result_sub_ = nh.subscribe("/lio/localization_result", 2, &LioBridge::localizationResult, this);
  map_sub_ = nh.subscribe(map_topic, 1, &LioBridge::mapCallback, this);
  odom_sub_ = nh.subscribe(odom_topic, 20, &LioBridge::odomCallback, this);
  initial_pose_sub_ =
      nh.subscribe(initial_pose_topic, 2, &LioBridge::initialPoseCallback, this);
  lio_mode_sub_ = nh.subscribe(lio_mode_topic, 2, &LioBridge::lioModeCallback, this);
  ROS_INFO_STREAM("LioBridge subscriptions ready: map_topic=" << map_topic
                  << " odom_topic=" << odom_topic
                  << " lio_mode_topic=" << lio_mode_topic
                  << " initial_pose_topic=" << initial_pose_topic
                  << " localization_timeout_sec=" << localization_timeout_sec_);
}

bool LioBridge::latestMap(nav_msgs::OccupancyGrid& out, const std::string& project,
                             const std::string& session) const {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!has_map_ || (!session.empty() &&
      (status_.mapping_session_id != session || status_.mapping_project_id != project))) {
    return false;
  }
  out = latest_map_;
  return true;
}

uint64_t LioBridge::mapRevision() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return map_revision_;
}

RobotStatus LioBridge::latestStatus() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return status_;
}

void LioBridge::mapCallback(const nav_msgs::OccupancyGridConstPtr& msg) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!mapping_started_at_.isZero() && msg->info.map_load_time < mapping_started_at_) return;
  if (msg->info.width == 0 || msg->info.height == 0 ||
      std::none_of(msg->data.begin(), msg->data.end(), [](int8_t cell) { return cell >= 0; })) return;
  const bool first_map = !has_map_;
  latest_map_ = *msg;
  latest_map_.header.frame_id = "map";
  latest_map_.info.origin.orientation.x = 0.0;
  latest_map_.info.origin.orientation.y = 0.0;
  latest_map_.info.origin.orientation.z = 0.0;
  latest_map_.info.origin.orientation.w = 1.0;
  has_map_ = true;
  ++map_revision_;
  if (first_map) {
    ROS_INFO_STREAM("LioBridge first live map received: topic=/map size="
                    << latest_map_.info.width << "x" << latest_map_.info.height
                    << " resolution=" << latest_map_.info.resolution);
  }
}

void LioBridge::odomCallback(const nav_msgs::OdometryConstPtr& msg) {
  geometry_msgs::PoseStamped map_pose;
  map_pose.header = msg->header;
  map_pose.pose = msg->pose.pose;
  const auto& position = map_pose.pose.position;
  const auto& rotation = map_pose.pose.orientation;
  const double norm2 = rotation.x * rotation.x + rotation.y * rotation.y +
                       rotation.z * rotation.z + rotation.w * rotation.w;
  if (map_pose.header.stamp.isZero() || !std::isfinite(position.x) ||
      !std::isfinite(position.y) || !std::isfinite(position.z) ||
      !std::isfinite(norm2) || norm2 < 1e-9 ||
      (map_pose.header.frame_id != "map" &&
       (map_pose.header.frame_id != "odom" || msg->child_frame_id != "base_link"))) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (localization_waiting_for_odom_ || status_.radar_localization_ready) {
      status_.radar_localization_ready = false;
      status_.radar_system_status = "LocalizationFailed";
      status_.radar_localization_message = "invalid_localization_pose";
    }
    return;
  }
  if (map_pose.header.frame_id == "odom") {
    try {
      geometry_msgs::PoseStamped transformed_pose;
      tf_buffer_.transform(map_pose, transformed_pose, "map");
      map_pose = transformed_pose;
    } catch (const tf2::TransformException& error) {
      ROS_WARN_STREAM_THROTTLE(5.0, "Cannot transform Super-LIO odometry into map: "
                                       << error.what());
      return;
    }
  }

  std::lock_guard<std::mutex> lock(mutex_);
  if (msg->header.frame_id == "odom" && lio_mode_ == "relocation" &&
      (status_.radar_localization_message == "map_loading" ||
       (map_loaded_ && (!match_confirmed_ || msg->header.stamp < initial_request_stamp_)))) {
    return;
  }
  ++odom_revision_;
  last_odom_wall_ = ros::WallTime::now();
  status_.pose.x = map_pose.pose.position.x;
  status_.pose.y = map_pose.pose.position.y;
  status_.pose.theta = tf2::getYaw(map_pose.pose.orientation);
  status_.pose_frame_id = map_pose.header.frame_id;
  status_.has_pose = true;
  status_.stamp = msg->header.stamp;

  if (localization_waiting_for_odom_ && lio_mode_ == "relocation" && map_loaded_ && match_confirmed_ &&
      !msg->header.stamp.isZero() && (ros::Time::now() - msg->header.stamp).toSec() >= -0.1 &&
      (ros::Time::now() - msg->header.stamp).toSec() < 1.0 && ++valid_frames_ >= 3 &&
      odom_revision_ > localization_start_odom_revision_ &&
      (ros::WallTime::now() - localization_started_at_).toSec() >= 0.2) {
    localization_waiting_for_odom_ = false;
    status_.radar_system_status_available = true;
    status_.radar_system_status = "LocalizationSucceeded";
    status_.radar_localization_ready = true;
    status_.radar_localization_message = "localization_succeed";
    ROS_INFO_STREAM("Super-LIO localization succeeded: odom_frame="
                    << msg->header.frame_id << " x=" << status_.pose.x
                    << " y=" << status_.pose.y);
  }

  const double variance_x = msg->pose.covariance[0];
  const double variance_y = msg->pose.covariance[7];
  const double variance_yaw = msg->pose.covariance[35];
  const bool covariance_valid = std::isfinite(variance_x) && variance_x >= 0.0 &&
                                std::isfinite(variance_y) && variance_y >= 0.0 &&
                                std::isfinite(variance_yaw) && variance_yaw >= 0.0;
  status_.localization_quality_available = covariance_valid;
  if (covariance_valid) {
    const double position_std_m = std::sqrt((variance_x + variance_y) * 0.5);
    const double heading_std_rad = std::sqrt(variance_yaw);
    const double normalized_uncertainty =
        position_std_m / localization_quality_position_reference_m_ +
        heading_std_rad / localization_quality_heading_reference_rad_;
    status_.localization_quality = static_cast<int>(std::lround(
        100.0 / (1.0 + std::max(0.0, normalized_uncertainty))));
    status_.localization_quality =
        std::max(0, std::min(100, status_.localization_quality));
  } else {
    status_.localization_quality = 0;
  }
}

void LioBridge::lioModeCallback(const std_msgs::StringConstPtr& msg) {
  std::lock_guard<std::mutex> lock(mutex_);
  lio_mode_ = msg->data;
  status_.radar_system_status_available = true;
  if (msg->data == "mapping") {
    map_loaded_ = false;
    match_confirmed_ = false;
    localization_waiting_for_odom_ = false;
    has_map_ = false;
    latest_map_ = nav_msgs::OccupancyGrid();
    ++map_revision_;
    status_.radar_system_status = "Mapping";
    status_.radar_localization_ready = false;
    status_.radar_localization_message = "mapping";
  } else if (msg->data == "idle") {
    map_loaded_ = false;
    match_confirmed_ = false;
    localization_waiting_for_odom_ = false;
    status_.radar_system_status = "Idle";
    status_.radar_localization_ready = false;
    status_.radar_localization_message = "idle";
    status_.has_pose = false;
  } else if (msg->data == "relocation" && !map_loaded_ &&
             status_.radar_localization_message != "map_loading") {
    status_.radar_system_status = "LocalizationReady";
    status_.radar_localization_ready = false;
    status_.radar_localization_message = "waiting_for_map";
  }
  ROS_INFO_STREAM("Super-LIO mode status updated: mode=" << msg->data);
}

void LioBridge::initialPoseCallback(
    const geometry_msgs::PoseWithCovarianceStampedConstPtr& msg) {
  if (!msg->header.frame_id.empty() && msg->header.frame_id != "map") {
    ROS_WARN_STREAM("Ignoring Super-LIO initial pose status trigger with frame_id="
                    << msg->header.frame_id << "; expected map");
    return;
  }
  { std::lock_guard<std::mutex> lock(mutex_); initial_request_stamp_ = msg->header.stamp; }
  localizationRequested();
  ROS_INFO_STREAM("Manual Super-LIO initial pose received: x="
                  << msg->pose.pose.position.x << " y=" << msg->pose.pose.position.y);
}

void LioBridge::mappingSession(const std::string& project, const std::string& map,
                                  const std::string& floor, const std::string& session) {
  std::lock_guard<std::mutex> lock(mutex_);
  status_.mapping_project_id = project;
  status_.mapping_map_id = map;
  status_.mapping_floor_id = floor;
  status_.mapping_session_id = session;
  if (!session.empty()) {
    status_.work_project_id.clear();
    status_.work_map_id.clear();
    status_.localization_project_id.clear();
    status_.localization_map_id.clear();
    status_.localization_session_id.clear();
    status_.localization_attempt_id.clear();
    map_loaded_ = false;
    localization_waiting_for_odom_ = false;
  }
  mapping_started_at_ = session.empty() ? ros::Time() : ros::Time::now();
  has_map_ = false;
  status_.has_pose = false;
  status_.radar_localization_ready = false;
}

void LioBridge::mappingSaved(const std::string& project, const std::string& map) {
  std::lock_guard<std::mutex> lock(mutex_);
  status_.work_project_id = project;
  status_.work_map_id = map;
}

void LioBridge::localizationMapLoading(const std::string& project, const std::string& map,
                                          const std::string& session) {
  std::lock_guard<std::mutex> lock(mutex_);
  mapping_started_at_ = ros::Time();
  if (status_.work_project_id != project) {
    status_.work_project_id.clear();
    status_.work_map_id.clear();
  }
  status_.localization_project_id = project;
  status_.localization_map_id = map;
  status_.localization_session_id = session;
  status_.localization_attempt_id.clear();
  status_.has_pose = false;
  localization_waiting_for_odom_ = false;
  map_loaded_ = false;
  match_confirmed_ = false;
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationMapLoading";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = "map_loading";
}

void LioBridge::localizationWaitingForInitialPose(const std::string& project, const std::string& map) {
  std::lock_guard<std::mutex> lock(mutex_);
  localization_waiting_for_odom_ = false;
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationReady";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = status_.localization_session_id.empty()
      ? "waiting_for_initial_pose" : "map_loaded";
  map_loaded_ = true;
  localization_project_ = project;
  localization_map_ = map;
  status_.work_project_id = project;
  status_.work_map_id = map;
}

bool LioBridge::armLocalization(const std::string& project, const std::string& map,
                                   const std::string& session, bool armed) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (session.empty() || lio_mode_ != "relocation" || !map_loaded_ ||
      localization_waiting_for_odom_ || status_.localization_project_id != project ||
      status_.localization_map_id != map || status_.localization_session_id != session) return false;
  status_.radar_system_status = "LocalizationReady";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = armed ? "waiting_for_initial_pose" : "map_loaded";
  status_.localization_attempt_id.clear();
  return true;
}

void LioBridge::localizationRequested(const std::string& attempt) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (lio_mode_ != "relocation" || !map_loaded_ ||
      status_.radar_localization_message == "map_loaded") return;
  if (!attempt.empty()) {
    initial_request_stamp_ = ros::Time();
    status_.localization_attempt_id = attempt;
  }
  match_confirmed_ = false;
  valid_frames_ = 0;
  localization_waiting_for_odom_ = true;
  localization_start_odom_revision_ = odom_revision_;
  localization_started_at_ = ros::WallTime::now();
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationRunning";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = "localization_running";
}

void LioBridge::localizationFailed(const std::string& message) {
  std::lock_guard<std::mutex> lock(mutex_);
  localization_waiting_for_odom_ = false;
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationFailed";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = message.empty() ? "localization_failed" : message;
}

void LioBridge::updateLocalizationTimeout() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (status_.radar_localization_ready &&
      ((ros::WallTime::now() - last_odom_wall_).toSec() > 1.0 ||
       (ros::Time::now() - status_.stamp).toSec() > 1.0)) {
    status_.radar_localization_ready = false;
    status_.radar_system_status = "LocalizationFailed";
    status_.radar_localization_message = "localization_pose_stale";
  }
  if (!localization_waiting_for_odom_ || localization_timeout_sec_ <= 0.0) return;
  if ((ros::WallTime::now() - localization_started_at_).toSec() <
      localization_timeout_sec_) return;
  localization_waiting_for_odom_ = false;
  status_.radar_system_status = "LocalizationFailed";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = "localization_timeout";
  ROS_ERROR_STREAM("Super-LIO localization timed out after "
                   << localization_timeout_sec_ << " seconds");
}

bool LioBridge::canAcceptInitialPose() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return lio_mode_ == "relocation" && map_loaded_;
}
bool LioBridge::readyForMap(const std::string& project, const std::string& map) const {
  std::lock_guard<std::mutex> lock(mutex_);
  return lio_mode_ == "relocation" && map_loaded_ && status_.radar_localization_ready &&
      localization_project_ == project && localization_map_ == map &&
      (ros::WallTime::now() - last_odom_wall_).toSec() < 1.0 &&
      (ros::Time::now() - status_.stamp).toSec() < 1.0;
}
void LioBridge::localizationResult(const std_msgs::HeaderConstPtr& msg) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (localization_waiting_for_odom_ && map_loaded_ && lio_mode_ == "relocation" &&
      !msg->stamp.isZero() && msg->stamp == initial_request_stamp_) {
    match_confirmed_ = true;
    valid_frames_ = 0;
  }
}
}  // namespace tile_scheduler_cpp

#include "tile_scheduler_cpp/lio_bridge.hpp"

#include <geometry_msgs/PoseStamped.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <iterator>
#include <limits>
#include <stdexcept>

namespace tile_scheduler_cpp {
namespace {
double diagnosticNumber(const std::string& value) {
  char* end = nullptr;
  const double number = std::strtod(value.c_str(), &end);
  return end != value.c_str() && *end == '\0' && std::isfinite(number)
      ? number : std::numeric_limits<double>::quiet_NaN();
}
}  // namespace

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
  nh.param("lio_registration_gate_enabled", registration_gate_enabled_, false);
  nh.param("lio_registration_stable_frames", registration_stable_frames_, 5);
  nh.param("lio_registration_bad_frames", registration_bad_frames_, 15);
  nh.param("lio_registration_max_age_sec", registration_max_age_sec_, 1.0);
  nh.param("lio_registration_fitness_max_m2", registration_fitness_max_m2_, 0.05);
  nh.param("lio_registration_inlier_min", registration_inlier_min_, 0.4);
  nh.param("lio_registration_correspondences_min", registration_correspondences_min_, 300.0);
  nh.param("lio_registration_xy_variance_max", registration_xy_variance_max_, 0.01);
  nh.param("lio_registration_yaw_variance_max", registration_yaw_variance_max_, 0.00274);
  nh.param("lio_registration_pose_jump_m", registration_pose_jump_m_, 0.20);
  nh.param("lio_registration_yaw_jump_rad", registration_yaw_jump_rad_, 0.1745);
  if (registration_gate_enabled_) {
    const double limits[] = {registration_max_age_sec_, registration_fitness_max_m2_,
        registration_inlier_min_, registration_correspondences_min_, registration_xy_variance_max_,
        registration_yaw_variance_max_, registration_pose_jump_m_, registration_yaw_jump_rad_};
    if (registration_stable_frames_ < 1 || registration_bad_frames_ < 1 || registration_inlier_min_ > 1.0 ||
        std::any_of(std::begin(limits), std::end(limits), [](double value) {
          return !std::isfinite(value) || value <= 0.0;
        })) throw std::runtime_error("invalid localization registration gate parameters");
    registration_sub_ = nh.subscribe("/super_lio/registration_diagnostics", 32,
                                     &LioBridge::registrationCallback, this);
  }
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
  auto status = status_;
  if (!status.mapping_session_id.empty() && status.has_pose &&
      (ros::WallTime::now() - last_odom_wall_).toSec() > 2.0) {
    status.has_pose = false;
  }
  return status;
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
      failLocalization("invalid_localization_pose");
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
  if (!mapping_started_at_.isZero() && msg->header.stamp < mapping_started_at_) return;
  if ((registration_gate_enabled_ || msg->header.frame_id == "odom") && lio_mode_ == "relocation" &&
      (status_.radar_localization_message == "map_loading" ||
       (map_loaded_ && (!match_confirmed_ || msg->header.stamp < initial_request_stamp_)))) {
    return;
  }
  const bool monitor_registration = registration_gate_enabled_ && lio_mode_ == "relocation" &&
      map_loaded_ && match_confirmed_ && (localization_waiting_for_odom_ || status_.radar_localization_ready);
  const double yaw = tf2::getYaw(map_pose.pose.orientation);
  if (monitor_registration) {
    const double age = (ros::Time::now() - msg->header.stamp).toSec();
    if (age < -0.1 || age >= 1.0 || msg->header.stamp <= registration_pose_stamp_) return;
    if (!registration_pose_stamp_.isZero() &&
        (std::hypot(position.x - registration_pose_x_, position.y - registration_pose_y_) > registration_pose_jump_m_ ||
         std::abs(std::remainder(yaw - registration_pose_yaw_, 2.0 * M_PI)) > registration_yaw_jump_rad_)) {
      failLocalization("registration_pose_jump");
      return;
    }
    registration_pose_stamp_ = msg->header.stamp;
    registration_pose_x_ = position.x;
    registration_pose_y_ = position.y;
    registration_pose_yaw_ = yaw;
  }
  ++odom_revision_;
  last_odom_wall_ = ros::WallTime::now();
  status_.pose.x = map_pose.pose.position.x;
  status_.pose.y = map_pose.pose.position.y;
  status_.pose.theta = yaw;
  status_.pose_frame_id = map_pose.header.frame_id;
  status_.has_pose = true;
  status_.stamp = msg->header.stamp;

  if (!registration_gate_enabled_ && localization_waiting_for_odom_ &&
      lio_mode_ == "relocation" && map_loaded_ && match_confirmed_ &&
      !msg->header.stamp.isZero() && (ros::Time::now() - msg->header.stamp).toSec() >= -0.1 &&
      (ros::Time::now() - msg->header.stamp).toSec() < 1.0 && ++valid_frames_ >= 3 &&
      odom_revision_ > localization_start_odom_revision_ &&
      (ros::WallTime::now() - localization_started_at_).toSec() >= 0.2) {
    confirmLocalization();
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
  if (monitor_registration && msg->header.stamp > paired_registration_stamp_) {
    auto& frame = pending_registration_[msg->header.stamp];
    frame.has_pose = true;
    if (!covariance_valid || std::max(variance_x, variance_y) > registration_xy_variance_max_ ||
        variance_yaw > registration_yaw_variance_max_) {
      frame.pose_problem = "registration_covariance_exceeded";
    }
    evaluateRegistrationFrame(msg->header.stamp);
  }
}

void LioBridge::registrationCallback(const diagnostic_msgs::DiagnosticArrayConstPtr& msg) {
  const auto status = std::find_if(msg->status.begin(), msg->status.end(), [](const auto& item) {
    return item.name == "super_lio_registration";
  });
  if (status == msg->status.end()) return;

  auto field = [&status](const char* name) {
    const auto item = std::find_if(status->values.begin(), status->values.end(),
                                   [name](const auto& value) { return value.key == name; });
    return item == status->values.end() ? std::string() : item->value;
  };
  const double fitness = diagnosticNumber(field("fitness_m2"));
  const double inliers = diagnosticNumber(field("inlier_ratio"));
  const double correspondences = diagnosticNumber(field("valid_correspondences"));
  const bool nonfinite = field("kf_updates_finite") == "false";
  const char* problem = "";
  if (nonfinite) problem = "registration_nonfinite_update";
  else if (!std::isfinite(fitness) || fitness < 0.0 || fitness > registration_fitness_max_m2_)
    problem = "registration_fitness_exceeded";
  else if (!std::isfinite(inliers) || inliers > 1.0 || inliers < registration_inlier_min_)
    problem = "registration_inliers_insufficient";
  else if (!std::isfinite(correspondences) || correspondences < registration_correspondences_min_)
    problem = "registration_correspondences_insufficient";
  else if (field("converged") != "true") problem = "registration_not_converged";

  std::lock_guard<std::mutex> lock(mutex_);
  const auto stamp = msg->header.stamp;
  const double age = (ros::Time::now() - stamp).toSec();
  if (lio_mode_ != "relocation" || !map_loaded_ || !match_confirmed_ ||
      (!localization_waiting_for_odom_ && !status_.radar_localization_ready) ||
      stamp.isZero() || stamp < initial_request_stamp_ || stamp <= paired_registration_stamp_ ||
      age < -0.1 || age >= registration_max_age_sec_) return;
  auto& frame = pending_registration_[stamp];
  frame.has_diagnostics = true;
  frame.nonfinite_update = nonfinite;
  frame.registration_problem = problem;
  evaluateRegistrationFrame(stamp);
}

void LioBridge::evaluateRegistrationFrame(const ros::Time& stamp) {
  const auto found = pending_registration_.find(stamp);
  if (!found->second.has_pose || !found->second.has_diagnostics) {
    // Limit unmatched messages when one ROS stream drops out.
    if (pending_registration_.size() > 32) pending_registration_.erase(pending_registration_.begin());
    return;
  }
  const auto frame = found->second;
  // IMU-rate odometry also publishes between lidar registrations. Only a
  // skipped registration diagnostic breaks the consecutive registration count.
  if (std::any_of(pending_registration_.begin(), found, [](const auto& pending) {
        return pending.second.has_diagnostics;
      })) {
    valid_frames_ = 0;
  }
  pending_registration_.erase(pending_registration_.begin(), std::next(found));
  if (!paired_registration_stamp_.isZero() &&
      (stamp - paired_registration_stamp_).toSec() >= registration_max_age_sec_) {
    valid_frames_ = 0;
    bad_registration_frames_ = 0;
    if (status_.radar_localization_ready) {
      failLocalization("registration_diagnostics_stale");
      return;
    }
  }
  paired_registration_stamp_ = stamp;
  paired_registration_wall_ = ros::WallTime::now();
  const std::string& problem = frame.registration_problem.empty() ? frame.pose_problem : frame.registration_problem;
  if (!problem.empty()) {
    valid_frames_ = 0;
    status_.radar_localization_message = problem;
    if (frame.nonfinite_update || ++bad_registration_frames_ >= static_cast<unsigned>(registration_bad_frames_)) {
      failLocalization(problem);
    }
    return;
  }
  bad_registration_frames_ = 0;
  if (localization_waiting_for_odom_) {
    status_.radar_localization_message = "registration_stable_frames_pending";
    if (++valid_frames_ >= static_cast<unsigned>(registration_stable_frames_) &&
        (ros::WallTime::now() - localization_started_at_).toSec() >= 0.2) confirmLocalization();
  } else {
    status_.radar_localization_message = "localization_succeed";
  }
}

void LioBridge::resetRegistrationHealth() {
  valid_frames_ = bad_registration_frames_ = 0;
  registration_pose_stamp_ = paired_registration_stamp_ = ros::Time();
  paired_registration_wall_ = ros::WallTime();
  pending_registration_.clear();
}

bool LioBridge::registrationFresh() const {
  if (!registration_gate_enabled_) return true;
  const double age = (ros::Time::now() - paired_registration_stamp_).toSec();
  return !paired_registration_stamp_.isZero() && age >= -0.1 && age < registration_max_age_sec_ &&
      (ros::WallTime::now() - paired_registration_wall_).toSec() < registration_max_age_sec_;
}

void LioBridge::confirmLocalization() {
  localization_waiting_for_odom_ = false;
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationSucceeded";
  status_.radar_localization_ready = true;
  status_.radar_localization_message = "localization_succeed";
  ROS_INFO_STREAM("Super-LIO localization succeeded: odom_frame="
                  << status_.pose_frame_id << " x=" << status_.pose.x << " y=" << status_.pose.y);
}

void LioBridge::failLocalization(const std::string& reason) {
  localization_waiting_for_odom_ = false;
  status_.radar_system_status_available = true;
  status_.radar_system_status = "LocalizationFailed";
  status_.radar_localization_ready = false;
  status_.radar_localization_message = reason;
  resetRegistrationHealth();
}

void LioBridge::lioModeCallback(const std_msgs::StringConstPtr& msg) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (lio_mode_ != msg->data) resetRegistrationHealth();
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
    resetRegistrationHealth();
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
  resetRegistrationHealth();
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
  resetRegistrationHealth();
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
  resetRegistrationHealth();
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
  failLocalization(message.empty() ? "localization_failed" : message);
}

void LioBridge::updateLocalizationTimeout() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (status_.radar_localization_ready &&
      ((ros::WallTime::now() - last_odom_wall_).toSec() > 1.0 ||
       (ros::Time::now() - status_.stamp).toSec() > 1.0)) {
    failLocalization("localization_pose_stale");
  } else if (status_.radar_localization_ready && !registrationFresh()) {
    failLocalization("registration_diagnostics_stale");
  }
  if (!localization_waiting_for_odom_ || localization_timeout_sec_ <= 0.0) return;
  if ((ros::WallTime::now() - localization_started_at_).toSec() <
      localization_timeout_sec_) return;
  const auto reason = status_.radar_localization_message;
  if (registration_gate_enabled_ && match_confirmed_ && !registrationFresh()) {
    failLocalization("registration_diagnostics_stale");
  } else {
    failLocalization(reason.compare(0, 13, "registration_") == 0 && reason != "registration_stable_frames_pending"
                         ? reason : "localization_timeout");
  }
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
      registrationFresh() &&
      (ros::WallTime::now() - last_odom_wall_).toSec() < 1.0 &&
      (ros::Time::now() - status_.stamp).toSec() < 1.0;
}
void LioBridge::localizationResult(const std_msgs::HeaderConstPtr& msg) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (localization_waiting_for_odom_ && !match_confirmed_ && map_loaded_ && lio_mode_ == "relocation" &&
      !msg->stamp.isZero() && msg->stamp == initial_request_stamp_) {
    match_confirmed_ = true;
    valid_frames_ = 0;
  }
}
}  // namespace tile_scheduler_cpp

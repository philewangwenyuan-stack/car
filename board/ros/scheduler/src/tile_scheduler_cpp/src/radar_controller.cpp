#include "tile_scheduler_cpp/radar_controller.hpp"

#include <cmath>
#include <sys/stat.h>
#include <fstream>

namespace tile_scheduler_cpp {

RadarController::RadarController(ros::NodeHandle& nh) {
  std::string lio_mapping_mode_service;
  std::string lio_localization_mode_service;
  std::string lio_save_map_service;
  std::string lio_load_localization_map_service;
  std::string lio_load_grid_map_service;
  std::string initial_pose_topic;
  nh.param<std::string>("lio_mapping_mode_service", lio_mapping_mode_service,
                        "/tile_lio_mode_manager/enter_mapping");
  nh.param<std::string>("lio_localization_mode_service", lio_localization_mode_service,
                        "/tile_lio_mode_manager/enter_localization");
  nh.param<std::string>("lio_save_map_service", lio_save_map_service, "/lio/get_3dmap");
  nh.param<std::string>("lio_load_localization_map_service",
                        lio_load_localization_map_service, "/lio/set_loc_map");
  nh.param<std::string>("lio_load_grid_map_service", lio_load_grid_map_service,
                        "/pcd2pgm/get_pgm");
  nh.param<std::string>("lio_initial_pose_topic", initial_pose_topic, "/initialpose");

  lio_idle_mode_client_ = nh.serviceClient<std_srvs::Trigger>("/tile_lio_mode_manager/enter_idle");
  lio_freeze_client_ = nh.serviceClient<std_srvs::Trigger>("/lio/freeze_mapping");
  grid_freeze_client_ = nh.serviceClient<std_srvs::Trigger>("/cloud_to_occupancy_grid/freeze_map");
  lio_mapping_mode_client_ = nh.serviceClient<std_srvs::Trigger>(lio_mapping_mode_service);
  lio_localization_mode_client_ = nh.serviceClient<std_srvs::Trigger>(lio_localization_mode_service);
  lio_save_map_client_ = nh.serviceClient<super_lio::GetMap>(lio_save_map_service);
  lio_load_localization_map_client_ =
      nh.serviceClient<super_lio::SetMap>(lio_load_localization_map_service);
  lio_load_grid_map_client_ = nh.serviceClient<super_lio::SetMap>(lio_load_grid_map_service);
  initial_pose_pub_ =
      nh.advertise<geometry_msgs::PoseWithCovarianceStamped>(initial_pose_topic, 1, false);
  ROS_INFO_STREAM("RadarController ready: lio_mapping_service=" << lio_mapping_mode_service
                  << " lio_localization_service=" << lio_localization_mode_service
                  << " lio_save_map_service=" << lio_save_map_service
                  << " lio_load_localization_map_service=" << lio_load_localization_map_service
                  << " lio_load_grid_map_service=" << lio_load_grid_map_service
                  << " initial_pose_topic=" << initial_pose_topic);
}

bool RadarController::saveLioMap(const std::string& map_directory,
                                 const std::string& map_name,
                                 std::string& error) {
  const ros::WallTime started_at = ros::WallTime::now();
  ROS_INFO_STREAM("Super-LIO map save started: directory=" << map_directory
                  << " map_name=" << map_name);

  super_lio::GetMap service;
  service.request.cmd_id = 0;
  service.request.enable_filter = true;
  service.request.map_dir = map_directory;
  service.request.map_name = map_name;
  const bool service_ready = lio_save_map_client_.waitForExistence(ros::Duration(10.0));
  const bool call_succeeded = service_ready && lio_save_map_client_.call(service);
  if (!call_succeeded || !service.response.success) {
    error = "Super-LIO /lio/get_3dmap failed";
    ROS_ERROR_STREAM("Super-LIO map save failed: directory=" << map_directory
                     << " map_name=" << map_name
                     << " service_ready=" << (service_ready ? "true" : "false")
                     << " call_succeeded=" << (call_succeeded ? "true" : "false"));
    return false;
  }

  const std::string localization_path = map_directory + "/loc_" + map_name + ".pcd";
  const std::string planning_path = map_directory + "/plan_" + map_name + ".pcd";
  struct stat localization_info {};
  struct stat planning_info {};
  const bool localization_ok = ::stat(localization_path.c_str(), &localization_info) == 0 &&
                               localization_info.st_size > 0;
  const bool planning_ok = ::stat(planning_path.c_str(), &planning_info) == 0 &&
                           planning_info.st_size > 0;
  if (!localization_ok || !planning_ok) {
    error = "Super-LIO map files are missing or empty";
    ROS_ERROR_STREAM("Super-LIO map save verification failed: localization="
                     << localization_path << " localization_ok="
                     << (localization_ok ? "true" : "false") << " planning="
                     << planning_path << " planning_ok=" << (planning_ok ? "true" : "false"));
    return false;
  }
  const double elapsed_ms = (ros::WallTime::now() - started_at).toSec() * 1000.0;
  ROS_INFO_STREAM("Super-LIO map saved: localization=" << localization_path
                  << " localization_bytes=" << localization_info.st_size
                  << " planning=" << planning_path
                  << " planning_bytes=" << planning_info.st_size
                  << " elapsed_ms=" << elapsed_ms);
  return true;
}

bool RadarController::loadLioGridMap(const std::string& map_directory,
                                     const std::string& map_name,
                                     std::string& error) {
  super_lio::SetMap service;
  service.request.map_path = map_directory;
  service.request.map_name = map_name;
  service.request.create_dir = false;
  const bool ready = lio_load_grid_map_client_.waitForExistence(ros::Duration(10.0));
  const bool called = ready && lio_load_grid_map_client_.call(service);
  if (!called || !service.response.success) {
    error = service.response.message.empty() ? "pcd2pgm map load failed"
                                             : service.response.message;
    ROS_ERROR_STREAM("Super-LIO planning map load failed: directory=" << map_directory
                     << " map_name=" << map_name
                     << " ready=" << (ready ? "true" : "false")
                     << " called=" << (called ? "true" : "false")
                     << " error=" << error);
    return false;
  }
  ROS_INFO_STREAM("Super-LIO planning map loaded: path=" << service.response.full_path);
  return true;
}

bool RadarController::loadLioMap(const std::string& map_directory,
                                 const std::string& map_name,
                                 std::string& error) {
  const std::string localization_path = map_directory + "/loc_" + map_name + ".pcd";
  const std::string planning_path = map_directory + "/plan_" + map_name + ".pcd";
  struct stat localization_info {};
  struct stat planning_info {};
  if (::stat(localization_path.c_str(), &localization_info) != 0 ||
      localization_info.st_size <= 0 ||
      ((::stat(planning_path.c_str(), &planning_info) != 0 || planning_info.st_size <= 0) &&
       !(std::ifstream(map_directory + "/raw_grid/map.yaml").good() &&
         std::ifstream(map_directory + "/raw_grid/map.pgm").good()))) {
    error = "Super-LIO requires a localization PCD and either a saved grid or a planning PCD";
    ROS_ERROR_STREAM("Super-LIO map import rejected: localization=" << localization_path
                     << " planning=" << planning_path);
    return false;
  }
  if (!enterLocalizationMode()) {
    error = "failed to enter Super-LIO localization mode";
    return false;
  }

  super_lio::SetMap service;
  service.request.map_path = map_directory;
  service.request.map_name = map_name;
  service.request.create_dir = false;
  const bool ready =
      lio_load_localization_map_client_.waitForExistence(ros::Duration(20.0));
  const bool called = ready && lio_load_localization_map_client_.call(service);
  if (!called || !service.response.success) {
    error = service.response.message.empty() ? "Super-LIO localization map load failed"
                                             : service.response.message;
    ROS_ERROR_STREAM("Super-LIO localization map load failed: directory=" << map_directory
                     << " map_name=" << map_name
                     << " ready=" << (ready ? "true" : "false")
                     << " called=" << (called ? "true" : "false")
                     << " error=" << error);
    return false;
  }
  if (!loadLioGridMap(map_directory, map_name, error)) return false;
  ROS_INFO_STREAM("Super-LIO map imported: localization=" << localization_path
                  << " planning=" << planning_path);
  return true;
}

bool RadarController::enterIdleMode() {
  std_srvs::Trigger service;
  return lio_idle_mode_client_.waitForExistence(ros::Duration(3.0)) &&
      lio_idle_mode_client_.call(service) && service.response.success;
}

bool RadarController::freezeLioMap(ros::Time& grid_stamp, std::string& error) {
  std_srvs::Trigger cloud;
  if (!lio_freeze_client_.call(cloud) || !cloud.response.success) {
    error = "Could not freeze mapping cloud: " + cloud.response.message;
    return false;
  }
  ros::param::set("/cloud_to_occupancy_grid/freeze_target_stamp_ns", cloud.response.message);
  const auto deadline = ros::WallTime::now() + ros::WallDuration(5.0);
  do {
    std_srvs::Trigger grid;
    if (grid_freeze_client_.call(grid) && grid.response.success) {
      try {
        grid_stamp.fromNSec(std::stoull(grid.response.message));
        return true;
      } catch (const std::exception&) {
        error = "Invalid frozen grid timestamp";
        return false;
      }
    }
    error = "Could not freeze occupancy grid: " + grid.response.message;
    ros::WallDuration(0.1).sleep();
  } while (ros::ok() && ros::WallTime::now() < deadline);
  return false;
}

bool RadarController::enterMappingMode() {
  std_srvs::Trigger service;
  const bool ready = lio_mapping_mode_client_.waitForExistence(ros::Duration(3.0));
  const bool called = ready && lio_mapping_mode_client_.call(service);
  const bool success = called && service.response.success;
  ROS_INFO_STREAM("LIO mapping mode switch: ready=" << (ready ? "true" : "false")
                  << " called=" << (called ? "true" : "false")
                  << " success=" << (success ? "true" : "false")
                  << " message=" << service.response.message);
  return success;
}

bool RadarController::enterLocalizationMode() {
  std_srvs::Trigger service;
  const bool ready = lio_localization_mode_client_.waitForExistence(ros::Duration(3.0));
  const bool called = ready && lio_localization_mode_client_.call(service);
  const bool success = called && service.response.success;
  ROS_INFO_STREAM("LIO localization mode switch: ready=" << (ready ? "true" : "false")
                  << " called=" << (called ? "true" : "false")
                  << " success=" << (success ? "true" : "false")
                  << " message=" << service.response.message);
  return success;
}

bool RadarController::requestRelocalization(const geometry_msgs::Pose2D& initial_pose,
                                            std::string& error) {
  if (!std::isfinite(initial_pose.x) || !std::isfinite(initial_pose.y) ||
      !std::isfinite(initial_pose.theta)) {
    error = "initial pose contains an invalid number";
    return false;
  }
  const ros::WallTime deadline = ros::WallTime::now() + ros::WallDuration(5.0);
  while (ros::ok() && initial_pose_pub_.getNumSubscribers() == 0U &&
         ros::WallTime::now() < deadline) {
    ros::WallDuration(0.05).sleep();
  }
  if (initial_pose_pub_.getNumSubscribers() == 0U) {
    error = "Super-LIO initial pose subscriber is unavailable";
    ROS_ERROR_STREAM(error);
    return false;
  }

  geometry_msgs::PoseWithCovarianceStamped message;
  message.header.stamp = ros::Time::now();
  message.header.frame_id = "map";
  message.pose.pose.position.x = initial_pose.x;
  message.pose.pose.position.y = initial_pose.y;
  message.pose.pose.orientation.z = std::sin(initial_pose.theta * 0.5);
  message.pose.pose.orientation.w = std::cos(initial_pose.theta * 0.5);
  message.pose.covariance[0] = 0.25;
  message.pose.covariance[7] = 0.25;
  message.pose.covariance[35] = 0.06853891945200942;
  initial_pose_pub_.publish(message);
  error = "ok";
  ROS_INFO_STREAM("Super-LIO initial pose published: x=" << initial_pose.x
                  << " y=" << initial_pose.y
                  << " heading_deg="
                  << initial_pose.theta * 180.0 / 3.14159265358979323846);
  return true;
}

}  // namespace tile_scheduler_cpp

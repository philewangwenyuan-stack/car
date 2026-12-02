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
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

namespace {
std::string localizationVersion(const std::string& directory, const std::string& map_name) {
  const std::string files[] = {
      "/loc_" + map_name + ".pcd",
      "/raw_grid/map.yaml", "/raw_grid/map.pgm",
  };
  std::ostringstream version;
  for (const auto& file : files) {
    struct stat info {};
    if (::stat((directory + file).c_str(), &info) != 0 || info.st_size <= 0) return {};
    version << info.st_dev << '/' << info.st_ino << '/' << info.st_size << '/'
            << info.st_mtim.tv_sec << '/' << info.st_mtim.tv_nsec << ';';
  }
  return version.str();
}
}  // namespace

bool SchedulerNode::saveMap(const std::string& project_id,
                            const std::string& map_id,
                            const std::string& map_name,
                            const std::string& floor_id,
                            const std::string& floor_name,
                            const std::string& mapping_session) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  const auto status = lio_bridge_.latestStatus();
  const bool managed = !mapping_session.empty();
  if (managed && (status.mapping_session_id != mapping_session ||
                  status.mapping_project_id != project_id || status.mapping_map_id != map_id ||
                  status.mapping_floor_id != floor_id)) return false;
  if (!managed && !status.mapping_session_id.empty()) return false;

  const bool map_already_exists =
      !project_id.empty() && !map_id.empty() && map_service_.hasMap(project_id, map_id);
  if (project_id.empty() || map_id.empty()) return false;

  ros::Time frozen_grid_stamp;
  if (managed) {
    std::string error;
    if (!radar_.freezeLioMap(frozen_grid_stamp, error)) {
      ROS_WARN_STREAM("Mapping save deferred: " << error);
      return false;
    }
  }
  const std::string map_directory = persist_state_dir_ + "/projects/" +
      safeProjectPathSegment(project_id) + "/map_states/" + safeProjectPathSegment(map_id);
  if (!ensureDirectory(map_directory)) {
    ROS_ERROR_STREAM("Failed to create Super-LIO map directory: " << map_directory);
    return false;
  }
  const std::string localization_pcd = map_directory + "/loc_" +
      safeProjectPathSegment(map_id) + ".pcd";
  const std::string planning_pcd = map_directory + "/plan_" +
      safeProjectPathSegment(map_id) + ".pcd";
  if (!map_already_exists || !fileIsNonEmpty(localization_pcd) ||
      !fileIsNonEmpty(planning_pcd)) {
    std::string error;
    if (!radar_.saveLioMap(map_directory, safeProjectPathSegment(map_id), error)) {
      ROS_ERROR_STREAM("Failed to save Super-LIO PCD maps: project_id=" << project_id
                       << " map_id=" << map_id << " error=" << error);
      return false;
    }
  } else {
    ROS_INFO_STREAM("Super-LIO PCD save skipped for existing map: project_id="
                    << project_id << " map_id=" << map_id);
  }

  nav_msgs::OccupancyGrid grid;
  if (managed) {
    const auto deadline = ros::WallTime::now() + ros::WallDuration(3.0);
    while (ros::ok() && ros::WallTime::now() < deadline &&
           (!lio_bridge_.latestMap(grid) || grid.header.stamp < frozen_grid_stamp)) {
      ros::WallDuration(0.05).sleep();
    }
    if (grid.header.stamp < frozen_grid_stamp || grid.info.width == 0U) return false;
  }
  if (lio_bridge_.latestMap(grid) && grid.info.width > 0U && grid.info.height > 0U &&
      grid.data.size() == static_cast<std::size_t>(grid.info.width) * grid.info.height) {
    ROS_INFO_STREAM("Using accumulated real-time occupancy grid for map save: project_id="
                    << project_id << " map_id=" << map_id
                    << " size=" << grid.info.width << "x" << grid.info.height
                    << " resolution=" << grid.info.resolution);
  } else {
    const uint64_t previous_map_revision = lio_bridge_.mapRevision();
    std::string grid_error;
    if (!radar_.loadLioGridMap(map_directory, safeProjectPathSegment(map_id), grid_error)) {
      ROS_ERROR_STREAM("No real-time occupancy grid and failed to generate one from the planning PCD: project_id="
                       << project_id << " map_id=" << map_id << " error=" << grid_error);
      return false;
    }
    const ros::WallTime grid_deadline = ros::WallTime::now() + ros::WallDuration(5.0);
    while (ros::ok() && lio_bridge_.mapRevision() <= previous_map_revision &&
           ros::WallTime::now() < grid_deadline) {
      ros::WallDuration(0.05).sleep();
    }
    if (lio_bridge_.mapRevision() <= previous_map_revision || !lio_bridge_.latestMap(grid)) {
      ROS_ERROR_STREAM("Timed out waiting for generated Super-LIO occupancy grid: project_id="
                       << project_id << " map_id=" << map_id);
      return false;
    }
  }
  map_service_.setRawMap(grid);
  if (!map_service_.saveMap(project_id, map_id, map_name, floor_id, floor_name)) return false;
  double alignment_yaw_deg = 0.0;
  if (lookupCurrentAlignmentYawDeg(alignment_yaw_deg)) {
    if (map_service_.setMapAlignmentYaw(project_id, map_id, alignment_yaw_deg)) {
      ROS_INFO_STREAM("Map alignment yaw saved: project_id=" << project_id
                      << " map_id=" << map_id
                      << " alignment_yaw_deg=" << alignment_yaw_deg);
    }
  } else {
    ROS_WARN_STREAM("Map alignment yaw unavailable while saving map: project_id="
                    << project_id << " map_id=" << map_id
                    << " frame=map_aligned->map");
  }
  const std::vector<Region> live_regions = map_service_.allRegions(project_id, "LIVE_MAP");
  for (auto region : live_regions) {
    region.map_id = map_id;
    map_service_.upsertRegion(region);
  }
  if (!live_regions.empty()) {
    ROS_INFO_STREAM("Live regions migrated to saved map: project_id=" << project_id
                    << " map_id=" << map_id << " count=" << live_regions.size());
  }
  const std::vector<TaskPoint> live_points = task_points_.list(project_id, "LIVE_MAP", "");
  for (auto point : live_points) {
    point.map_id = map_id;
    std::string point_error;
    if (!task_points_.upsert(point, point_error)) {
      ROS_ERROR_STREAM("Failed to migrate live task point to saved map: project_id=" << project_id
                       << " point_id=" << point.id << " map_id=" << map_id
                       << " error=" << point_error);
      continue;
    }
  }
  if (!live_points.empty()) {
    ROS_INFO_STREAM("Live task points migrated to saved map: project_id=" << project_id
                    << " map_id=" << map_id << " count=" << live_points.size());
  }
  RoadNetwork live_network;
  if (road_networks_.get(project_id, "LIVE_MAP", live_network)) {
    live_network.map_id = map_id;
    std::string network_error;
    if (road_networks_.set(live_network, network_error)) {
      road_networks_.remove(project_id, "LIVE_MAP");
      ROS_INFO_STREAM("Live road network migrated to saved map: project_id=" << project_id
                      << " map_id=" << map_id << " version=" << live_network.version);
    } else {
      ROS_ERROR_STREAM("Failed to migrate live road network to saved map: project_id=" << project_id
                       << " map_id=" << map_id << " error=" << network_error);
    }
  }

  std::vector<uint8_t> raw_preview;
  std::vector<uint8_t> overlay_preview;
  std::vector<uint8_t> thumbnail;
  uint32_t raw_width = 0;
  uint32_t raw_height = 0;
  uint32_t overlay_width = 0;
  uint32_t overlay_height = 0;
  RoadNetwork saved_network;
  const bool has_saved_network = road_networks_.get(project_id, map_id, saved_network);
  const std::vector<TaskPoint> saved_points = task_points_.list(project_id, map_id);
  const bool raw_ok = map_service_.createPreview(
      "jpg", static_cast<uint32_t>(saved_map_preview_max_edge_), false, nullptr,
      saved_points,
      raw_preview, raw_width, raw_height);
  const bool overlay_ok = map_service_.createPreview(
      "jpg", static_cast<uint32_t>(saved_map_preview_max_edge_), true,
      has_saved_network ? &saved_network : nullptr,
      saved_points,
      overlay_preview, overlay_width, overlay_height);
  const bool thumbnail_ok = map_service_.createSquareThumbnail(128, thumbnail);
  const std::string raw_preview_path = map_directory + "/preview_raw.jpg";
  const std::string overlay_preview_path = map_directory + "/preview_overlay.jpg";
  const std::string thumbnail_path = map_directory + "/preview_thumbnail.jpg";
  if (!raw_ok || !overlay_ok || !thumbnail_ok ||
      !writeBinaryFile(raw_preview_path, raw_preview) ||
      !writeBinaryFile(overlay_preview_path, overlay_preview) ||
      !writeBinaryFile(thumbnail_path, thumbnail)) {
    ROS_ERROR_STREAM("Failed to save map preview images: project_id=" << project_id
                     << " map_id=" << map_id << " directory=" << map_directory);
    return false;
  }
  ROS_INFO_STREAM("Map preview images saved: project_id=" << project_id
                  << " map_id=" << map_id
                  << " raw=" << raw_preview_path << " size=" << raw_width << "x" << raw_height
                  << " overlay=" << overlay_preview_path << " size="
                  << overlay_width << "x" << overlay_height
                  << " thumbnail=" << thumbnail_path << " size=128x128");
  if (managed) {
    if (!radar_.enterIdleMode()) {
      ROS_WARN("Saved map is frozen, but the mapping nodes did not stop");
      return false;
    }
    lio_bridge_.mappingSession("", "", "", "");
  }
  lio_bridge_.mappingSaved(project_id, map_id);
  return true;
}

bool SchedulerNode::deleteMap(const std::string& project_id, const std::string& map_id) {
  const bool deleted = !project_id.empty() && map_service_.deleteMap(project_id, map_id);
  if (deleted) {
    const std::size_t removed_points = task_points_.removeByMap(project_id, map_id);
    const bool removed_road_network = road_networks_.remove(project_id, map_id);
    const std::size_t removed_regions = map_service_.deleteRegionsByMap(project_id, map_id);
    ROS_INFO_STREAM("Deleted task points with map: map_id=" << map_id << " count=" << removed_points);
    ROS_INFO_STREAM("Deleted road network with map: map_id=" << map_id
                    << " removed=" << (removed_road_network ? "true" : "false"));
    ROS_INFO_STREAM("Deleted regions with map: map_id=" << map_id
                    << " count=" << removed_regions);
    if (!project_index_.removeMap(project_id, map_id)) {
      ROS_ERROR_STREAM("Failed to update project index after map deletion: project_id="
                       << project_id << " map_id=" << map_id);
    }
  }
  return deleted;
}

std::vector<LocalMapInfo> SchedulerNode::listLocalMaps(const std::string& project_id) const {
  if (project_id.empty()) {
    return {};
  }
  return map_service_.listMaps(project_id);
}

bool SchedulerNode::deleteAllMaps(const std::string& project_id,
                                  std::size_t& deleted_count,
                                  std::vector<std::string>& failed_map_ids) {
  deleted_count = 0;
  failed_map_ids.clear();
  if (project_id.empty()) {
    return false;
  }
  const std::vector<LocalMapInfo> maps = map_service_.listMaps(project_id);
  for (const LocalMapInfo& map : maps) {
    if (deleteMap(project_id, map.map_id)) {
      ++deleted_count;
    } else {
      failed_map_ids.push_back(map.map_id);
    }
  }
  ROS_INFO_STREAM("All local maps delete finished: project_id=" << project_id
                  << " total=" << maps.size()
                  << " deleted=" << deleted_count
                  << " failed=" << failed_map_ids.size());
  return failed_map_ids.empty();
}

bool SchedulerNode::importMapToRadar(const std::string& project_id,
                                     const std::string& map_id,
                                     const geometry_msgs::Pose2D* initial_pose,
                                     const std::string& session) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  if (!lio_bridge_.latestStatus().mapping_session_id.empty()) return false;
  const std::string map_name = safeProjectPathSegment(map_id);
  const std::string map_directory = persist_state_dir_ + "/projects/" +
      safeProjectPathSegment(project_id) + "/map_states/" + map_name;
  const std::string version = session.empty() ? "" : localizationVersion(map_directory, map_name);
  if (!session.empty()) {
    if (!manualRadarChangeAllowed()) return false;
    const auto status = lio_bridge_.latestStatus();
    if (!version.empty() && version == loaded_localization_version_ &&
        !status.localization_session_id.empty() && status.localization_project_id == project_id &&
        status.localization_map_id == map_id && lio_bridge_.canAcceptInitialPose()) return true;
  }
  chassis_.stopMotion();
  chassis_.setTaskEnabled(false);
  publishNavigationStop(3, "load_localization_map");
  lio_bridge_.localizationMapLoading(project_id, map_id, session);
  invalidateNavigationMap();
  const auto started = ros::WallTime::now();
  const bool loaded = !project_id.empty() && map_service_.loadMap(project_id, map_id);
  if (!loaded) {
    lio_bridge_.localizationFailed("map_not_available");
    return false;
  }
  std::string error;
  const bool imported = radar_.loadLioMap(map_directory, map_name, error);
  if (!imported) {
    lio_bridge_.localizationFailed("map_load_failed");
    ROS_ERROR_STREAM("Failed to import Super-LIO map: project_id=" << project_id
                     << " map_id=" << map_id << " error=" << error);
    return false;
  }

  loaded_localization_version_ = version;
  lio_bridge_.localizationWaitingForInitialPose(project_id, map_id);
  ROS_INFO_STREAM("Localization map loaded: project=" << project_id << " map=" << map_id
                  << " load_ms=" << (ros::WallTime::now() - started).toSec() * 1000.0);
  if (initial_pose != nullptr) {
    if (!radar_.requestRelocalization(*initial_pose, error)) {
      lio_bridge_.localizationFailed("initial_pose_publish_failed");
      ROS_ERROR_STREAM("Failed to publish requested Super-LIO initial pose: project_id="
                       << project_id << " map_id=" << map_id << " error=" << error);
      return false;
    }
    ROS_INFO_STREAM("Super-LIO map imported with explicit initial pose: project_id="
                    << project_id << " map_id=" << map_id
                    << " x=" << initial_pose->x << " y=" << initial_pose->y
                    << " heading_deg="
                    << initial_pose->theta * 180.0 / 3.14159265358979323846);
  } else {
    ROS_INFO_STREAM("Super-LIO map imported; waiting for manual /initialpose: project_id="
                    << project_id << " map_id=" << map_id);
  }
  return true;
}

bool SchedulerNode::prepareLocalizationMap(const std::string& project_id,
                                           const std::string& map_id,
                                           const std::string& session) {
  if (session.empty() || !hasMap(project_id, map_id) ||
      map_service_.mapFloorId(project_id, map_id).empty()) return false;
  return importMapToRadar(project_id, map_id, nullptr, session);
}

bool SchedulerNode::armRadarRelocalization(const std::string& project_id,
                                           const std::string& map_id,
                                           const std::string& session, bool armed) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  if (!manualRadarChangeAllowed() || !lio_bridge_.armLocalization(project_id, map_id, session, armed)) {
    return false;
  }
  if (armed) {
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    publishNavigationStop(3, "manual_relocalization");
  }
  return true;
}

bool SchedulerNode::requestRadarRelocalization(
    const geometry_msgs::Pose2D* initial_pose, const std::string& session, const std::string& attempt) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  if (initial_pose == nullptr) {
    ROS_WARN("Super-LIO relocalization rejected: manual initial pose is required");
    return false;
  }
  if (!lio_bridge_.canAcceptInitialPose()) return false;
  const RobotStatus status = lio_bridge_.latestStatus();
  if (status.radar_system_status != "LocalizationReady" &&
      status.radar_system_status != "LocalizationSucceeded" &&
      status.radar_system_status != "LocalizationFailed") return false;
  if (status.radar_localization_message == "waiting_for_map" ||
      status.radar_localization_message == "map_loaded" ||
      status.localization_session_id != session ||
      (!session.empty() && !manualRadarChangeAllowed())) return false;
  if (!std::isfinite(initial_pose->x) || !std::isfinite(initial_pose->y) ||
      !std::isfinite(initial_pose->theta)) return false;
  if (!attempt.empty()) lio_bridge_.localizationRequested(attempt);
  std::string error;
  if (!radar_.requestRelocalization(*initial_pose, error)) {
    lio_bridge_.localizationFailed("initial_pose_publish_failed");
    return false;
  }
  ROS_INFO("Super-LIO relocalization requested with manual initial pose");
  return true;
}

bool SchedulerNode::setCurrentFloor(const std::string& project_id,
                                    const std::string& map_id,
                                    const std::string& floor_id,
                                    std::string& error) {
  if (project_id.empty()) {
    error = "projectId is required";
    return false;
  }
  if (map_id.empty() || map_id == "LIVE_MAP") {
    error = "a saved mapId is required";
    return false;
  }
  if (floor_id.empty()) {
    error = "floorId is required";
    return false;
  }
  if (!map_service_.hasMap(project_id, map_id)) {
    error = "mapId does not belong to projectId";
    return false;
  }
  const std::string saved_floor_id = map_service_.mapFloorId(project_id, map_id);
  if (saved_floor_id.empty()) {
    error = "map has no floorId";
    return false;
  }
  if (saved_floor_id != floor_id) {
    error = "floorId does not match mapId";
    return false;
  }
  if (!importMapToRadar(project_id, map_id)) {
    error = "map import to radar failed";
    return false;
  }
  ROS_INFO_STREAM("Current floor change waiting for manual localization: project_id="
                  << project_id << " map_id=" << map_id
                  << " floor_id=" << floor_id
                  << " timeout_sec=" << localization_wait_timeout_sec_);
  const ros::WallTime deadline =
      ros::WallTime::now() + ros::WallDuration(localization_wait_timeout_sec_);
  while (ros::ok() && ros::WallTime::now() < deadline) {
    const RobotStatus status = lio_bridge_.latestStatus();
    if (status.localization_project_id != project_id || status.localization_map_id != map_id ||
        !status.localization_session_id.empty()) {
      error = "floor localization was replaced";
      return false;
    }
    if (lio_bridge_.readyForMap(project_id, map_id)) break;
    if (status.radar_system_status == "LocalizationFailed") {
      error = "localization failed: " + status.radar_localization_message;
      return false;
    }
    ros::WallDuration(0.1).sleep();
  }
  if (!ros::ok()) {
    error = "scheduler is shutting down while waiting for localization";
    return false;
  }
  if (!lio_bridge_.readyForMap(project_id, map_id)) {
    const auto status = lio_bridge_.latestStatus();
    if (status.localization_project_id == project_id && status.localization_map_id == map_id &&
        status.localization_session_id.empty()) lio_bridge_.localizationFailed("floor_localization_wait_timeout");
    error = "timed out waiting for manual initial pose and localization";
    return false;
  }
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    current_map_id_ = map_id;
  }
  task_manager_.setCurrentMapContext(project_id, map_id, floor_id);
  if (require_road_network_costmap_) {
    std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
    if (lio_bridge_.readyForMap(project_id, map_id)) {
      std::string map_error;
      if (!publishNavigationMap(project_id, map_id, map_error)) {
        ROS_WARN_STREAM("Navigation remains blocked after floor change: " << map_error);
      }
    }
  }
  error = "ok";
  ROS_INFO_STREAM("Current floor set: project_id=" << project_id
                  << " map_id=" << map_id
                  << " floor_id=" << floor_id);
  return true;
}

bool SchedulerNode::selectMap(const std::string& project_id, const std::string& map_id) {
  if (project_id.empty()) return false;
  if (map_id.empty() || map_id == "LIVE_MAP") {
    nav_msgs::OccupancyGrid live_map;
    if (!lio_bridge_.latestMap(live_map)) return false;
    map_service_.setRawMap(live_map);
    return map_service_.loadMap(project_id, "");
  }
  return map_service_.loadMap(project_id, map_id);
}

bool SchedulerNode::hasMap(const std::string& project_id, const std::string& map_id) const {
  return !project_id.empty() && !map_id.empty() && map_service_.hasMap(project_id, map_id);
}

bool SchedulerNode::clearLiveMapCache(const std::string& project_id, bool allow_legacy_start) {
  if (project_id.empty()) return false;
  // The current tablet starts live mapping with map/clearLive, then polls
  // map/preview. Opt in only for local simulation; retain the real-car behavior.
  bool simulation = false;
  bool starts_mapping = false;
  pnh_.param("simulation", simulation, false);
  pnh_.param("app_clear_live_starts_mapping", starts_mapping, false);
  if (allow_legacy_start && !lio_bridge_.latestStatus().mapping_session_id.empty()) return false;
  if (allow_legacy_start && simulation && starts_mapping && !enterRadarMappingMode()) {
    ROS_ERROR("APP live map initialization failed to start Super-LIO mapping");
    return false;
  }
  for (const auto& region : map_service_.allRegions(project_id, "LIVE_MAP")) {
    deleteRegion(project_id, region.id);
  }
  for (const auto& point : task_points_.list(project_id, "LIVE_MAP", "")) {
    project_index_.removePoint(project_id, point.id);
  }
  task_points_.removeByMap(project_id, "LIVE_MAP");
  if (road_networks_.remove(project_id, "LIVE_MAP")) {
    project_index_.removeRoadNetwork(project_id, "LIVE_MAP");
  }
  return true;
}

bool SchedulerNode::manualRadarChangeAllowed() const {
  const auto status = task_manager_.runtimeStatus();
  if (status.state == SchedulerState::Planning || status.state == SchedulerState::Running) return false;
  if (status.state != SchedulerState::Paused) return true;
  if (status.operation_state != OperationState::Transporting &&
      status.operation_state != OperationState::ReturningToLoading) return false;
  const auto telemetry = chassis_.latestTelemetry();
  if (!chassis_.connected() || !telemetry.valid ||
      std::abs(telemetry.left_wheel_speed_mps) > 0.01 ||
      std::abs(telemetry.right_wheel_speed_mps) > 0.01) return false;
  std::lock_guard<std::mutex> lock(elevator_mutex_);
  return elevator_task_id_ <= 0 && !elevator_cabin_may_be_occupied_ &&
      (elevator_stage_ == ElevatorStage::Idle || elevator_stage_ == ElevatorStage::Completed ||
       elevator_stage_ == ElevatorStage::Failed || elevator_stage_ == ElevatorStage::Cancelled);
}

bool SchedulerNode::startMappingSession(const std::string& project_id,
                                        const std::string& map_id,
                                        const std::string& floor_id,
                                        const std::string& session) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  if (project_id.empty() || map_id.empty() || map_id == "LIVE_MAP" ||
      floor_id.empty() || session.empty() || !manualRadarChangeAllowed() ||
      hasMap(project_id, map_id)) return false;
  const auto previous = lio_bridge_.latestStatus();
  if (previous.mapping_session_id == session) {
    return previous.mapping_project_id == project_id && previous.mapping_map_id == map_id &&
        previous.mapping_floor_id == floor_id;
  }
  chassis_.stopMotion();
  chassis_.setTaskEnabled(false);
  publishNavigationStop(3, "start_mapping");
  invalidateNavigationMap();
  lio_bridge_.mappingSession(project_id, map_id, floor_id, session);
  if (!radar_.enterMappingMode()) {
    lio_bridge_.mappingSession("", "", "", "");
    return false;
  }
  if (!previous.mapping_project_id.empty() && previous.mapping_project_id != project_id) {
    clearLiveMapCache(previous.mapping_project_id, false);
  }
  return clearLiveMapCache(project_id, false);
}

bool SchedulerNode::cancelMappingSession(const std::string& session) {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  const auto status = lio_bridge_.latestStatus();
  if (session.empty() || status.mapping_session_id != session) return false;
  if (!radar_.enterIdleMode()) return false;
  lio_bridge_.mappingSession("", "", "", "");
  return clearLiveMapCache(status.mapping_project_id, false);
}

bool SchedulerNode::enterRadarMappingMode() {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  if (!manualRadarChangeAllowed() || !lio_bridge_.latestStatus().mapping_session_id.empty()) return false;
  invalidateNavigationMap();
  return radar_.enterMappingMode();
}

bool SchedulerNode::enterRadarLocalizationMode() {
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  return manualRadarChangeAllowed() && lio_bridge_.latestStatus().mapping_session_id.empty() &&
      radar_.enterLocalizationMode();
}

bool SchedulerNode::clearRadarMapCache() {
  // Entering mapping restarts Super-LIO and resets the live map.
  return enterRadarMappingMode();
}

void SchedulerNode::upsertRegion(const Region& region) {
  map_service_.upsertRegion(region);
  if (!project_index_.upsertRegion(region)) {
    ROS_ERROR_STREAM("Failed to update project index for region: project_id="
                     << region.project_id << " region_id=" << region.id);
  }
}

bool SchedulerNode::deleteRegion(const std::string& project_id, const std::string& region_id) {
  const bool removed = map_service_.deleteRegion(project_id, region_id);
  if (removed && !project_index_.removeRegion(project_id, region_id)) {
    ROS_ERROR_STREAM("Failed to update project index after region deletion: project_id="
                     << project_id << " region_id=" << region_id);
  }
  return removed;
}

bool SchedulerNode::getRegion(const std::string& project_id, const std::string& region_id, Region& out) const {
  return map_service_.getRegion(project_id, region_id, out);
}

std::vector<Region> SchedulerNode::specialRegions(const std::string& project_id, const std::string& map_id) const {
  return map_service_.specialRegions(project_id, map_id);
}

std::vector<Region> SchedulerNode::allRegions(const std::string& project_id, const std::string& map_id) const {
  return map_service_.allRegions(project_id, map_id);
}

bool SchedulerNode::renderPreview(const PlannedPath& path, const std::string& session,
                                  const std::string& format, uint32_t max_edge,
                                  bool include_overlay, nav_msgs::OccupancyGrid& grid,
                                  std::vector<uint8_t>& encoded,
                                  uint32_t& width, uint32_t& height) const {
  if (path.project_id.empty()) return false;
  if (path.map_id == "LIVE_MAP") {
    if (!lio_bridge_.latestMap(grid, path.project_id, session)) return false;
  } else if (!session.empty() || !map_service_.readSavedGrid(path.project_id, path.map_id, grid)) {
    return false;
  }
  RoadNetwork road_network;
  const bool has_road_network = include_overlay &&
      road_networks_.get(path.project_id, path.map_id, road_network);
  const auto points = include_overlay ? task_points_.list(path.project_id, path.map_id)
                                      : std::vector<TaskPoint>();
  return map_service_.createPathPreview(path, format, max_edge, include_overlay,
      has_road_network ? &road_network : nullptr, points, encoded, width, height, &grid);
}

bool SchedulerNode::createMapPreview(const std::string& format,
                                     uint32_t max_edge,
                                     bool include_overlay,
                                     std::vector<uint8_t>& encoded,
                                     uint32_t& width,
                                     uint32_t& height) const {
  const std::string project_id = map_service_.activeProjectId();
  const std::string map_id = map_service_.activeMapId();
  RoadNetwork road_network;
  const bool has_road_network = road_networks_.get(project_id, map_id, road_network);
  const std::vector<TaskPoint> task_points = task_points_.list(project_id, map_id);
  return map_service_.createPreview(format, max_edge, include_overlay,
                                    has_road_network ? &road_network : nullptr,
                                    task_points,
                                    encoded, width, height);
}

bool SchedulerNode::createPathPreview(const std::string& format,
                                      uint32_t max_edge,
                                      bool include_overlay,
                                      std::vector<uint8_t>& encoded,
                                      uint32_t& width,
                                      uint32_t& height) const {
  const std::string project_id = latest_path_.project_id.empty()
      ? map_service_.activeProjectId() : latest_path_.project_id;
  const std::string map_id = latest_path_.map_id.empty()
      ? map_service_.activeMapId() : latest_path_.map_id;
  RoadNetwork road_network;
  const bool has_road_network = road_networks_.get(project_id, map_id, road_network);
  const std::vector<TaskPoint> task_points = task_points_.list(project_id, map_id);
  return map_service_.createPathPreview(latest_path_, format, max_edge, include_overlay,
                                        has_road_network ? &road_network : nullptr,
                                        task_points,
                                        encoded, width, height);
}

RobotStatus SchedulerNode::currentStatus() const {
  RobotStatus status = lio_bridge_.latestStatus();
  if (!status.mapping_session_id.empty()) {
    status.work_project_id = status.mapping_project_id;
    status.work_map_id = status.mapping_map_id;
  } else if (!status.work_map_id.empty() && !hasMap(status.work_project_id, status.work_map_id)) {
    status.work_project_id.clear();
    status.work_map_id.clear();
  }
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    switch (elevator_stage_) {
      case ElevatorStage::Idle: status.elevator_workflow_state = "idle"; break;
      case ElevatorStage::ApproachingParking:
        status.elevator_workflow_state = "approaching_parking"; break;
      case ElevatorStage::CheckingStatus:
        status.elevator_workflow_state = "checking_status"; break;
      case ElevatorStage::Reserving:
        status.elevator_workflow_state = "reserving"; break;
      case ElevatorStage::CallingPickupFloor:
        status.elevator_workflow_state = "calling_pickup_floor"; break;
      case ElevatorStage::OpeningPickupDoor:
        status.elevator_workflow_state = "opening_pickup_door"; break;
      case ElevatorStage::Entering:
        status.elevator_workflow_state = "entering"; break;
      case ElevatorStage::ClosingDoor:
        status.elevator_workflow_state = "closing_door"; break;
      case ElevatorStage::Traveling:
        status.elevator_workflow_state = "traveling"; break;
      case ElevatorStage::OpeningTargetDoor:
        status.elevator_workflow_state = "opening_target_door"; break;
      case ElevatorStage::Exiting:
        status.elevator_workflow_state = "exiting"; break;
      case ElevatorStage::WaitingForLocalization:
        status.elevator_workflow_state = "waiting_for_localization"; break;
      case ElevatorStage::Completed:
        status.elevator_workflow_state = "completed"; break;
      case ElevatorStage::Failed:
        status.elevator_workflow_state = "failed"; break;
      case ElevatorStage::Cancelled:
        status.elevator_workflow_state = "cancelled"; break;
    }
    status.elevator_workflow_message = elevator_workflow_message_;
    status.elevator_task_id = elevator_task_id_;
    status.elevator_device_code = elevator_device_code_;
  }
  double alignment_yaw_deg = 0.0;
  if (lookupCurrentAlignmentYawDeg(alignment_yaw_deg)) {
    status.current_alignment_yaw_available = true;
    status.current_alignment_yaw_deg = alignment_yaw_deg;
  }
  const TaskRuntimeStatus task_status = task_manager_.runtimeStatus();
  const std::string project_id = task_status.project_id.empty()
      ? map_service_.activeProjectId() : task_status.project_id;
  const std::string map_id = task_status.map_id.empty()
      ? map_service_.activeMapId() : task_status.map_id;
  double map_alignment_yaw_deg = 0.0;
  if (!project_id.empty() && !map_id.empty() &&
      map_service_.mapAlignmentYaw(project_id, map_id, map_alignment_yaw_deg)) {
    status.current_map_alignment_yaw_available = true;
    status.current_map_alignment_yaw_deg = map_alignment_yaw_deg;
  }
  if (chassis_.modbusEnabled()) {
    status.chassis_connected = chassis_.connected();
    if (status.chassis_connected) {
      status.chassis = chassis_.latestTelemetry();
    }
  }
  return status;
}

bool SchedulerNode::lookupCurrentAlignmentYawDeg(double& yaw_deg) const {
  try {
    const geometry_msgs::TransformStamped transform =
        tf_buffer_.lookupTransform("map", "map_aligned", ros::Time(0), ros::Duration(0.02));
    yaw_deg = tf2::getYaw(transform.transform.rotation) * 180.0 / 3.14159265358979323846;
    return true;
  } catch (const tf2::TransformException&) {
    return false;
  }
}

PlannedPath SchedulerNode::latestPath() const {
  return latest_path_;
}

TaskRuntimeStatus SchedulerNode::taskRuntimeStatus() const {
  return task_manager_.runtimeStatus();
}

bool SchedulerNode::taskExecutionHistory(const std::string& project_id,
                                         std::string& records_json,
                                         std::size_t& record_count,
                                         std::string& error) const {
  return task_execution_logger_.readHistory(project_id, records_json, record_count, error);
}

uint32_t SchedulerNode::mapVersion() const {
  return map_service_.mapVersion();
}

std::string SchedulerNode::activeMapId() const {
  return map_service_.activeMapId();
}

std::string SchedulerNode::currentFloorName() const {
  const auto status = lio_bridge_.latestStatus();
  if (status.radar_localization_ready) {
    return map_service_.mapFloorName(status.localization_project_id, status.localization_map_id);
  }
  return {};
}

std::string SchedulerNode::localizedFloorId(const RobotStatus& status) const {
  return map_service_.mapFloorId(status.localization_project_id, status.localization_map_id);
}

bool SchedulerNode::currentMap(nav_msgs::OccupancyGrid& out) const {
  return map_service_.composeMap(out);
}

}  // namespace tile_scheduler_cpp

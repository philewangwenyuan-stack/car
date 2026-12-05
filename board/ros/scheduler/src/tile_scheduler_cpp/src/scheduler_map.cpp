#include "tile_scheduler_cpp/scheduler_node.hpp"
#include "tile_scheduler_cpp/map_save_directory.hpp"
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
#include <sys/statvfs.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

namespace {
void includeVehicleInLivePreview(nav_msgs::OccupancyGrid& grid, const RobotStatus& robot) {
  const auto& info = grid.info;
  if (!robot.has_pose || robot.pose_frame_id != grid.header.frame_id ||
      !std::isfinite(robot.pose.x) || !std::isfinite(robot.pose.y) ||
      grid.info.resolution <= 0.0 || info.width == 0 || info.height == 0 ||
      grid.data.size() != static_cast<std::size_t>(info.width) * info.height) return;

  // Live grids have a north-aligned origin. Leave room for the vehicle even
  // when the front-facing sensor has yet to observe the ground behind it.
  constexpr double vehicle_radius_m = 1.8;
  constexpr int max_padding_cells = 256;
  const double col = (robot.pose.x - info.origin.position.x) / info.resolution;
  const double row = (robot.pose.y - info.origin.position.y) / info.resolution;
  const double radius = vehicle_radius_m / info.resolution;
  const double left = std::max(0.0, std::ceil(radius - col));
  const double bottom = std::max(0.0, std::ceil(radius - row));
  const double right = std::max(0.0, std::ceil(col + radius - info.width));
  const double top = std::max(0.0, std::ceil(row + radius - info.height));
  const double padding = left + bottom + right + top;
  if (!std::isfinite(col) || !std::isfinite(row) || !std::isfinite(padding) ||
      padding <= 0.0 || padding > max_padding_cells) return;

  const auto new_width = info.width + static_cast<uint32_t>(left + right);
  const auto new_height = info.height + static_cast<uint32_t>(bottom + top);
  std::vector<int8_t> padded(static_cast<std::size_t>(new_width) * new_height, -1);
  for (uint32_t y = 0; y < info.height; ++y) {
    const auto input = static_cast<std::size_t>(y) * info.width;
    const auto output = (y + static_cast<std::size_t>(bottom)) * new_width +
                        static_cast<std::size_t>(left);
    std::copy_n(grid.data.begin() + input, info.width, padded.begin() + output);
  }
  grid.info.origin.position.x -= left * info.resolution;
  grid.info.origin.position.y -= bottom * info.resolution;
  grid.info.width = new_width;
  grid.info.height = new_height;
  grid.data = std::move(padded);
}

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

void SchedulerNode::checkMapHistoryStorage() {
  const auto history = persist_state_dir_ + "/map_save_history";
  auto path = history;
  struct statvfs volume {};
  while (::statvfs(path.c_str(), &volume) != 0) {
    if (errno != ENOENT || path == "/" || path == ".") {
      ROS_WARN_STREAM("Cannot read map history filesystem capacity: " << history);
      return;
    }
    const auto slash = path.find_last_of('/');
    path = slash == std::string::npos ? "." : (slash == 0 ? "/" : path.substr(0, slash));
  }
  const double free_mib = static_cast<double>(volume.f_bavail) * volume.f_frsize / (1024.0 * 1024.0);
  const double free_percent = volume.f_blocks > 0 ? 100.0 * volume.f_bavail / volume.f_blocks : 0.0;
  const bool low = (map_history_warn_free_mib_ > 0 && free_mib < map_history_warn_free_mib_) ||
      (map_history_warn_free_percent_ > 0 && free_percent < map_history_warn_free_percent_);
  const bool was_low = map_history_disk_low_.exchange(low);
  if (low) {
    ROS_WARN_STREAM("Map history filesystem low on space: directory=" << history
                    << " free_mib=" << free_mib << " free_percent=" << free_percent);
  } else if (was_low) {
    ROS_INFO_STREAM("Map history filesystem capacity recovered: directory=" << history);
  }
}

bool SchedulerNode::saveMap(const std::string& project_id,
                            const std::string& map_id,
                            const std::string& map_name,
                            const std::string& floor_id,
                            const std::string& floor_name,
                            const std::string& mapping_session) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) {
    ROS_WARN("Map save deferred while another map file operation is running");
    return false;
  }
  std::lock_guard<std::mutex> lock(radar_lifecycle_mutex_);
  const auto status = lio_bridge_.latestStatus();
  const bool managed = !mapping_session.empty();
  if (managed && (status.mapping_session_id != mapping_session ||
                  status.mapping_project_id != project_id || status.mapping_map_id != map_id ||
                  status.mapping_floor_id != floor_id)) return false;
  if (!managed && !status.mapping_session_id.empty()) return false;
  if (managed) chassis_.stopMotion();

  const auto project_folder = safeProjectPathSegment(project_id);
  const auto map_folder = safeProjectPathSegment(map_id);
  if (project_id.empty() || map_id.empty() || project_folder == "." || project_folder == ".." ||
      map_folder == "." || map_folder == "..") return false;
  const std::string map_directory = persist_state_dir_ + "/projects/" + project_folder +
      "/map_states/" + map_folder;
  MapSaveDirectory snapshot(persist_state_dir_, map_directory);
  if (!snapshot.prepare(map_folder)) {
    ROS_ERROR_STREAM("Cannot stage map save: " << snapshot.error());
    return false;
  }

  ros::Time frozen_grid_stamp;
  std::string error;
  if (!radar_.freezeLioMap(frozen_grid_stamp, error)) {
    ROS_WARN_STREAM("Mapping save deferred: " << error);
    return false;
  }
  nav_msgs::OccupancyGrid grid;
  const auto deadline = ros::WallTime::now() + ros::WallDuration(3.0);
  bool received_grid = false;
  do {
    received_grid = lio_bridge_.latestMap(grid, project_id, mapping_session) &&
                    grid.header.stamp == frozen_grid_stamp;
    if (received_grid) break;
    ros::WallDuration(0.02).sleep();
  } while (ros::ok() && ros::WallTime::now() < deadline);
  if (!received_grid || grid.info.width == 0U || grid.info.height == 0U ||
      grid.data.size() != static_cast<std::size_t>(grid.info.width) * grid.info.height) {
    ROS_ERROR("No valid occupancy grid matches the frozen mapping snapshot");
    return false;
  }
  const auto& stage = snapshot.stagedPath();
  if (!radar_.saveLioMap(stage, map_folder, error)) return false;

  double alignment_yaw_deg = 0.0;
  const bool has_alignment = lookupCurrentAlignmentYawDeg(alignment_yaw_deg);
  const auto live_points = task_points_.list(project_id, "LIVE_MAP", "");
  auto preview_points = task_points_.list(project_id, map_id);
  for (const auto& point : live_points) {
    preview_points.erase(std::remove_if(preview_points.begin(), preview_points.end(),
        [&](const TaskPoint& saved) { return saved.id == point.id; }), preview_points.end());
    preview_points.push_back(point);
  }
  RoadNetwork preview_network;
  const bool has_network = road_networks_.get(project_id, "LIVE_MAP", preview_network) ||
      road_networks_.get(project_id, map_id, preview_network);
  PlannedPath preview;
  preview.project_id = project_id;
  preview.map_id = map_id;
  std::vector<uint8_t> raw_preview, overlay_preview, thumbnail;
  uint32_t width = 0, height = 0;
  const auto max_edge = static_cast<uint32_t>(saved_map_preview_max_edge_);
  try {
    if (!map_service_.createPathPreview(preview, "jpg", max_edge, false, nullptr, {},
                                       raw_preview, width, height, &grid) ||
        !map_service_.createPathPreview(preview, "jpg", max_edge, true,
                                       has_network ? &preview_network : nullptr, preview_points,
                                       overlay_preview, width, height, &grid, true) ||
        !map_service_.createSquareThumbnail(grid, 128, thumbnail) ||
        !writeBinaryFile(stage + "/preview_raw.jpg", raw_preview) ||
        !writeBinaryFile(stage + "/preview_overlay.jpg", overlay_preview) ||
        !writeBinaryFile(stage + "/preview_thumbnail.jpg", thumbnail)) {
      ROS_ERROR_STREAM("Failed to stage map previews: project_id=" << project_id << " map_id=" << map_id);
      return false;
    }
  } catch (const std::exception& issue) {
    ROS_ERROR_STREAM("Failed to render staged map previews: " << issue.what());
    return false;
  }
  if (!map_service_.saveMap(snapshot, grid, project_id, map_id, map_name, floor_id, floor_name,
                            has_alignment ? &alignment_yaw_deg : nullptr)) return false;

  const std::vector<Region> live_regions = map_service_.allRegions(project_id, "LIVE_MAP");
  for (auto region : live_regions) {
    region.map_id = map_id;
    map_service_.upsertRegion(region);
  }
  if (!live_regions.empty()) {
    ROS_INFO_STREAM("Live regions migrated to saved map: project_id=" << project_id
                    << " map_id=" << map_id << " count=" << live_regions.size());
  }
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

  if (!radar_.enterIdleMode()) {
    ROS_WARN("Saved map is frozen, but the mapping nodes did not stop");
    return false;
  }
  if (managed) lio_bridge_.mappingSession("", "", "", "");
  lio_bridge_.mappingSaved(project_id, map_id);
  return true;
}

bool SchedulerNode::deleteMap(const std::string& project_id, const std::string& map_id) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return false;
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
  publishNavigationControlMode(1, "start_mapping");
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
  chassis_.stopMotion();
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
    if (!session.empty()) {
      const auto pose = lio_bridge_.latestStatus();
      if (pose.mapping_session_id == session && pose.mapping_project_id == path.project_id) {
        includeVehicleInLivePreview(grid, pose);
      }
    }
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

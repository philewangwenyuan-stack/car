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
#include <sys/stat.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

void SchedulerNode::setPlatformRequestToken(const std::string& token) {
  std::string error;
  if (!persistPlatformRequestToken(token, error)) {
    ROS_WARN_STREAM("Platform request token persistence failed; runtime token updated: "
                    << error);
  }
}

bool SchedulerNode::persistPlatformRequestToken(const std::string& token,
                                                std::string& error) {
  const std::string normalized = normalizedPlatformToken(token);
  if (normalized.empty()) {
    error = "token is required";
    return false;
  }
  file_management_.setRequestToken(normalized);
  elevator_.setRequestToken(normalized);
  if (!ensureDirectory(persist_state_dir_)) {
    error = "failed to create persist_state_dir";
    return false;
  }

  const std::string file = persist_state_dir_ + "/platform_token";
  if (!writePrivateFileAtomically(file, normalized, error)) return false;
  ROS_INFO_STREAM("Platform request token persisted: file=" << file
                  << " permissions=0600");
  error = "ok";
  return true;
}

void SchedulerNode::loadPersistedPlatformRequestToken() {
  const std::string file = persist_state_dir_ + "/platform_token";
  std::ifstream input(file, std::ios::in | std::ios::binary);
  if (!input) {
    ROS_INFO_STREAM("Persisted platform request token not present yet: " << file);
    return;
  }
  std::ostringstream contents;
  contents << input.rdbuf();
  const std::string token = normalizedPlatformToken(contents.str());
  if (token.empty()) {
    ROS_WARN_STREAM("Persisted platform request token is empty: file=" << file);
    return;
  }
  if (::chmod(file.c_str(), S_IRUSR | S_IWUSR) != 0) {
    ROS_WARN_STREAM("Failed to secure persisted platform request token: file="
                    << file << " error=" << std::strerror(errno));
  }
  file_management_.setRequestToken(token);
  elevator_.setRequestToken(token);
  ROS_INFO_STREAM("Persisted platform request token restored: file=" << file);
}

FileManagementResult SchedulerNode::getFileDocumentTree(const std::string& project_id,
                                                        const std::string& parent_id) {
  return file_management_.getDocumentTree(project_id, parent_id);
}

FileManagementResult SchedulerNode::addManagedFileFolder(const std::string& project_id,
                                                         const std::string& parent_id,
                                                         const std::string& name,
                                                         const std::string& code,
                                                         int order_num) {
  return file_management_.addFileFolder(project_id, parent_id, name, code, order_num);
}

FileManagementResult SchedulerNode::getManagedFileFolderTree(const std::string& project_id) {
  return file_management_.getFolderTree(project_id);
}

FileManagementResult SchedulerNode::getManagedFilesByFolder(const std::string& project_id,
                                                            const std::string& region_id,
                                                            int page_index,
                                                            int page_size,
                                                            const std::string& file_full_name) {
  return file_management_.getFilesByFolder(project_id, region_id, page_index, page_size, file_full_name);
}

FileContentResult SchedulerNode::getManagedFileContent(const std::string& code, bool is_thumbnail) {
  return file_management_.getFileContent(code, is_thumbnail);
}

FileManagementResult SchedulerNode::getManagedFileDownloadUrl(const std::string& file_id) {
  return file_management_.getFileDownloadUrl(file_id);
}

FileManagementResult SchedulerNode::uploadManagedFile(const std::string& file_path,
                                                       const std::string& project_id,
                                                       const std::string& region_id,
                                                       const std::string& same_name_policy) {
  return file_management_.uploadFileToFolderWithPolicy(
      file_path, project_id, region_id, same_name_policy);
}

FileManagementResult SchedulerNode::softDeleteManagedFile(const std::string& file_id) {
  return file_management_.softDeleteFile(file_id);
}

FileManagementResult SchedulerNode::uploadProject(const std::string& project_id,
                                                  const std::string& same_name_policy) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return localProjectResult(false, "another map file operation is in progress");
  if (project_id.empty()) return localProjectResult(false, "projectId is required");
  ProjectIndexSnapshot snapshot;
  if (!project_index_.snapshot(project_id, snapshot)) {
    return localProjectResult(false, "project index is unavailable");
  }
  const std::string directory = persist_state_dir_ + "/projects/" + safeProjectPathSegment(project_id);
  std::map<std::string, std::string> map_ids;
  for (const auto& map : snapshot.maps) map_ids[safeProjectPathSegment(map.map_id)] = map.map_id;
  return file_management_.uploadProjectDirectory(project_id, directory, same_name_policy, map_ids);
}

FileManagementResult SchedulerNode::uploadMapData(const std::string& project_id,
                                                  const std::string& map_id,
                                                  const std::string& same_name_policy) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return localProjectResult(false, "another map file operation is in progress");
  if (project_id.empty()) return localProjectResult(false, "projectId is required");
  if (map_id.empty()) return localProjectResult(false, "mapId is required");
  const std::string safe_project_id = safeProjectPathSegment(project_id);
  const std::string safe_map_id = safeProjectPathSegment(map_id);
  const std::string directory = persist_state_dir_ + "/projects/" + safe_project_id +
                                "/map_states/" + safe_map_id;
  return file_management_.uploadProjectSubdirectory(
      project_id, directory, "map_states/" + safe_map_id, same_name_policy, false, false, {{safe_map_id, map_id}});
}

FileManagementResult SchedulerNode::downloadProject(const std::string& project_id) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return localProjectResult(false, "another map file operation is in progress");
  if (project_id.empty()) return localProjectResult(false, "projectId is required");
  ProjectIndexSnapshot previous;
  project_index_.snapshot(project_id, previous);
  const auto folder = safeProjectPathSegment(project_id);
  if (folder == "." || folder == "..") return localProjectResult(false, "invalid projectId");
  const std::string directory = persist_state_dir_ + "/projects/" + folder;
  MapSaveDirectory snapshot(persist_state_dir_, directory);
  if (!snapshot.prepare("", false)) return localProjectResult(false, "project staging failed: " + snapshot.error());
  FileManagementResult result = file_management_.downloadProjectDirectory(project_id, snapshot.stagedPath());
  if (!result.success) return result;

  try {
    boost::property_tree::ptree index;
    boost::property_tree::read_json(snapshot.stagedPath() + "/project_index.json", index);
    const auto& maps = index.get_child("maps");
    if (maps.empty()) return localProjectResult(false, "downloaded project index contains no maps");
    std::set<std::string> map_folders;
    for (const auto& item : maps) {
      const auto id = item.second.get<std::string>("mapId");
      const auto map_folder = safeProjectPathSegment(id);
      if (id.empty() || map_folder == "." || map_folder == ".." || !map_folders.insert(map_folder).second) {
        return localProjectResult(false, "invalid or duplicate mapId in downloaded project index");
      }
      std::string issue;
      if (!validateDownloadedMap(snapshot.stagedPath() + "/map_states/" + map_folder, map_folder, issue)) {
        return localProjectResult(false, "invalid downloaded map " + id + ": " + issue);
      }
    }
  } catch (const std::exception&) {
    return localProjectResult(false, "downloaded project index is invalid");
  }

  std::unique_lock<std::mutex> radar_lock(radar_lifecycle_mutex_, std::try_to_lock);
  const auto localization = lio_bridge_.latestStatus();
  if (!radar_lock || !manualRadarChangeAllowed() || !localization.mapping_session_id.empty() ||
      (localization.localization_project_id == project_id && localization.radar_system_status != "Idle")) {
    return localProjectResult(false, "stop active navigation/mapping and unload this project's localization before replacing it");
  }
  if (!snapshot.publish()) return localProjectResult(false, "project activation failed: " + snapshot.error());
  std::string error;
  if (!restoreDownloadedProject(project_id, previous, error)) {
    ProjectIndexSnapshot attempted;
    project_index_.snapshot(project_id, attempted);
    std::string rollback_error;
    bool restored = snapshot.rollback();
    if (restored && !previous.maps.empty()) {
      restored = restoreDownloadedProject(project_id, attempted, rollback_error);
    } else if (restored) {
      for (const auto& entry : attempted.maps) {
        restored = map_service_.unregisterMap(project_id, entry.map_id) && restored;
      }
      project_index_.reload(project_id);
    }
    if (!restored) {
      ROS_ERROR_STREAM("Could not fully restore project registry after download: " << rollback_error);
    }
    result.success = false;
    result.message = "project files downloaded but restore failed: " + error;
  } else if (map_service_.activeProjectId() == project_id) {
    invalidateNavigationMap();
  }
  return result;
}

FileManagementResult SchedulerNode::downloadSelectedMaps(
    const std::string& project_id,
    const std::vector<std::string>& map_ids,
    bool include_project_index) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return localProjectResult(false, "another map file operation is in progress");
  if (project_id.empty()) return localProjectResult(false, "projectId is required");

  std::set<std::string> selected_map_ids;
  for (const auto& map_id : map_ids) {
    if (map_id.empty()) return localProjectResult(false, "mapIds must not contain empty values");
    selected_map_ids.insert(map_id);
  }
  if (selected_map_ids.empty() && !include_project_index) {
    return localProjectResult(
        false, "mapIds must not be empty when includeProjectIndex is false");
  }

  std::vector<std::string> selected_paths;
  std::vector<std::string> preserved_paths;
  std::set<std::string> existing_map_ids;
  if (include_project_index) selected_paths.push_back("project_index.json");
  for (const auto& map_id : selected_map_ids) {
    const std::string relative_map_directory =
        "map_states/" + safeProjectPathSegment(map_id);
    selected_paths.push_back(relative_map_directory);
    if (map_service_.hasMap(project_id, map_id)) {
      existing_map_ids.insert(map_id);
      preserved_paths.push_back(relative_map_directory);
    }
  }

  const std::string directory =
      persist_state_dir_ + "/projects/" + safeProjectPathSegment(project_id);
  FileManagementResult result = file_management_.downloadProjectPaths(
      project_id, directory, selected_paths, false, preserved_paths);
  if (!result.success) {
    result.message = "selected map download failed: " + result.message;
    return result;
  }

  ProjectIndexSnapshot snapshot;
  std::set<std::string> metadata_map_ids = selected_map_ids;
  if (include_project_index) {
    if (!project_index_.reload(project_id) ||
        !project_index_.snapshot(project_id, snapshot)) {
      return localProjectResult(false, "downloaded project_index.json could not be loaded");
    }
    if (metadata_map_ids.empty()) {
      for (const auto& map : snapshot.maps) {
        if (map_service_.hasMap(project_id, map.map_id)) {
          metadata_map_ids.insert(map.map_id);
        }
      }
      ROS_INFO_STREAM("Project index runtime restore selected local maps: project_id="
                      << project_id
                      << " local_map_count=" << metadata_map_ids.size());
    }
  }

  for (const auto& map_id : metadata_map_ids) {
    if (existing_map_ids.count(map_id) != 0U || selected_map_ids.count(map_id) == 0U) continue;
    std::string map_name = map_id;
    std::string floor_id;
    std::string floor_name;
    if (include_project_index) {
      const auto map = std::find_if(snapshot.maps.begin(), snapshot.maps.end(),
                                    [&](const ProjectMapIndexEntry& candidate) {
        return candidate.map_id == map_id;
      });
      if (map == snapshot.maps.end()) {
        return localProjectResult(
            false, "mapId is missing from downloaded project index: " + map_id);
      }
      map_name = map->map_name;
      floor_id = map->floor_id;
      floor_name = map->floor_name;
    }
    const std::string stcm_path = map_service_.stcmPathForMap(project_id, map_id);
    if (!map_service_.registerMap(project_id, map_id, map_name, floor_id,
                                  floor_name, stcm_path)) {
      return localProjectResult(false, "failed to register downloaded map: " + map_id);
    }
  }

  if (include_project_index) {
    std::size_t restored_points = 0U;
    std::size_t restored_regions = 0U;
    std::size_t restored_networks = 0U;
    for (const auto& point : snapshot.points) {
      if (metadata_map_ids.count(point.map_id) == 0U) continue;
      std::string point_error;
      if (!task_points_.upsert(point, point_error)) {
        return localProjectResult(false, "failed to restore task point " + point.id +
                                         ": " + point_error);
      }
      ++restored_points;
    }
    for (const auto& region : snapshot.regions) {
      if (metadata_map_ids.count(region.map_id) != 0U) {
        map_service_.upsertRegion(region);
        ++restored_regions;
      }
    }
    for (auto network : snapshot.road_networks) {
      if (metadata_map_ids.count(network.map_id) == 0U) continue;
      std::string network_error;
      if (!road_networks_.set(network, network_error)) {
        return localProjectResult(false, "failed to restore road network " +
                                         network.map_id + ": " + network_error);
      }
      ++restored_networks;
    }
    ROS_INFO_STREAM("Project index runtime metadata restored: project_id="
                    << project_id
                    << " local_maps=" << metadata_map_ids.size()
                    << " points=" << restored_points
                    << " regions=" << restored_regions
                    << " road_networks=" << restored_networks);
  }

  std::ostringstream downloaded_ids;
  bool first = true;
  for (const auto& map_id : selected_map_ids) {
    if (!first) downloaded_ids << ',';
    first = false;
    downloaded_ids << map_id;
  }
  result.result_id = downloaded_ids.str();
  result.message = "selected map data downloaded: maps=" +
                   std::to_string(selected_map_ids.size()) +
                   " include_project_index=" +
                   (include_project_index ? "true" : "false");
  ROS_INFO_STREAM("Selected map data restored: project_id=" << project_id
                  << " map_count=" << selected_map_ids.size()
                  << " map_ids=" << result.result_id
                  << " include_project_index="
                  << (include_project_index ? "true" : "false")
                  << " affected_files=" << result.affected_count);
  return result;
}

FileManagementResult SchedulerNode::downloadTaskData(const std::string& project_id,
                                                     const std::string& task_id) {
  std::unique_lock<std::mutex> persistence(map_persistence_mutex_, std::try_to_lock);
  if (!persistence.owns_lock()) return localProjectResult(false, "another map file operation is in progress");
  if (project_id.empty()) return localProjectResult(false, "projectId is required");
  if (task_id.empty()) return localProjectResult(false, "taskId is required");
  const std::string directory =
      persist_state_dir_ + "/projects/" + safeProjectPathSegment(project_id);
  ProjectIndexSnapshot previous;
  project_index_.snapshot(project_id, previous);

  const std::string inspection_state_dir =
      persist_state_dir_ + "/task_index_inspection";
  const std::string inspection_directory =
      inspection_state_dir + "/projects/" + safeProjectPathSegment(project_id);
  FileManagementResult result =
      file_management_.downloadProjectPaths(
          project_id, inspection_directory, {"project_index.json"}, true);
  if (!result.success) {
    result.message = "project index download failed: " + result.message;
    return result;
  }
  ros::NodeHandle inspection_nh(pnh_, "task_index_inspection_parser");
  inspection_nh.setParam("persist_state_dir", inspection_state_dir);
  ProjectIndexStore inspection_index(inspection_nh);
  if (!inspection_index.reload(project_id)) {
    return localProjectResult(false, "downloaded project_index.json could not be loaded");
  }

  ProjectIndexSnapshot snapshot;
  if (!inspection_index.snapshot(project_id, snapshot)) {
    return localProjectResult(false, "downloaded project index is unavailable");
  }
  auto task_it = std::find_if(snapshot.tasks.begin(), snapshot.tasks.end(),
                              [&](const TaskConfig& task) {
    return task.task_id == task_id;
  });
  if (task_it == snapshot.tasks.end()) {
    return localProjectResult(false, "taskId not found in project_index.json");
  }
  const TaskConfig& task = *task_it;

  std::set<std::string> required_map_ids;
  if (!task.map_id.empty()) required_map_ids.insert(task.map_id);
  for (const auto& binding : task.parking_points) {
    if (!binding.map_id.empty()) required_map_ids.insert(binding.map_id);
  }
  auto add_point_map = [&](const std::string& point_id) -> bool {
    if (point_id.empty()) return true;
    const auto point = std::find_if(snapshot.points.begin(), snapshot.points.end(),
                                    [&](const TaskPoint& candidate) {
      return candidate.id == point_id;
    });
    if (point == snapshot.points.end() || point->map_id.empty()) return false;
    required_map_ids.insert(point->map_id);
    return true;
  };
  if (!add_point_map(task.start_point_id) ||
      !add_point_map(task.end_point_id) ||
      !add_point_map(task.loading_point_id)) {
    return localProjectResult(false, "task references a missing point or point mapId");
  }
  for (const auto& target : task.unloading_targets) {
    if (!add_point_map(target.point_id)) {
      return localProjectResult(false, "task unloading point is missing from project index");
    }
  }
  for (const auto& binding : task.parking_points) {
    if (!add_point_map(binding.point_id)) {
      return localProjectResult(false, "task parking point is missing from project index");
    }
  }
  if (required_map_ids.empty()) {
    return localProjectResult(false, "task does not reference any mapId");
  }

  std::vector<std::string> selected_paths{"project_index.json"};
  std::vector<std::string> preserved_paths;
  std::set<std::string> downloaded_map_ids;
  std::set<std::string> reused_map_ids;
  for (const auto& map_id : required_map_ids) {
    const auto map = std::find_if(snapshot.maps.begin(), snapshot.maps.end(),
                                  [&](const ProjectMapIndexEntry& candidate) {
      return candidate.map_id == map_id;
    });
    if (map == snapshot.maps.end()) {
      return localProjectResult(false, "required mapId is missing from project index: " + map_id);
    }
    const std::string relative_map_directory =
        "map_states/" + safeProjectPathSegment(map_id);
    selected_paths.push_back(relative_map_directory);
    if (map_service_.hasMap(project_id, map_id)) {
      reused_map_ids.insert(map_id);
      preserved_paths.push_back(relative_map_directory);
    } else {
      downloaded_map_ids.insert(map_id);
      ROS_INFO_STREAM("Task map scheduled for download: project_id=" << project_id
                      << " task_id=" << task_id << " map_id=" << map_id);
    }
  }

  result = file_management_.downloadProjectPaths(
      project_id, directory, selected_paths, false, preserved_paths);
  if (!result.success) {
    result.message = "required map download failed: " + result.message;
    return result;
  }
  if (!project_index_.reload(project_id)) {
    return localProjectResult(false, "activated project_index.json could not be loaded");
  }

  for (const auto& region : previous.regions) {
    map_service_.deleteRegion(project_id, region.id);
  }
  for (const auto& point : previous.points) {
    task_points_.remove(project_id, point.id);
  }
  for (const auto& network : previous.road_networks) {
    road_networks_.remove(project_id, network.map_id);
  }
  for (const auto& map : snapshot.maps) {
    if (required_map_ids.count(map.map_id) == 0U || reused_map_ids.count(map.map_id) != 0U) continue;
    const std::string stcm_path = map_service_.stcmPathForMap(project_id, map.map_id);
    if (!map_service_.registerMap(project_id, map.map_id, map.map_name, map.floor_id,
                                  map.floor_name, stcm_path)) {
      return localProjectResult(false, "failed to register downloaded map: " + map.map_id);
    }
  }
  for (const auto& point : snapshot.points) {
    if (required_map_ids.count(point.map_id) == 0U) continue;
    std::string point_error;
    if (!task_points_.upsert(point, point_error)) {
      return localProjectResult(false, "failed to restore task point " + point.id +
                                       ": " + point_error);
    }
  }
  for (const auto& region : snapshot.regions) {
    if (required_map_ids.count(region.map_id) != 0U) map_service_.upsertRegion(region);
  }
  for (auto network : snapshot.road_networks) {
    if (required_map_ids.count(network.map_id) == 0U) continue;
    std::string network_error;
    if (!road_networks_.set(network, network_error)) {
      return localProjectResult(false, "failed to restore road network " +
                                       network.map_id + ": " + network_error);
    }
  }

  result.success = true;
  result.http_status = 200;
  result.message = "task project data synchronized: maps_downloaded=" +
                   std::to_string(downloaded_map_ids.size()) +
                   " maps_reused=" + std::to_string(reused_map_ids.size());
  result.affected_count = static_cast<int>(required_map_ids.size());
  std::ostringstream map_ids;
  bool first = true;
  for (const auto& map_id : required_map_ids) {
    if (!first) map_ids << ",";
    first = false;
    map_ids << map_id;
  }
  result.result_id = map_ids.str();
  ROS_INFO_STREAM("Task project data restored: project_id=" << project_id
                  << " task_id=" << task_id
                  << " maps=" << required_map_ids.size()
                  << " maps_downloaded=" << downloaded_map_ids.size()
                  << " maps_reused=" << reused_map_ids.size()
                  << " map_ids=" << result.result_id);
  return result;
}

bool SchedulerNode::restoreDownloadedProject(const std::string& project_id,
                                             const ProjectIndexSnapshot& previous,
                                             std::string& error) {
  if (!project_index_.reload(project_id)) {
    error = "project_index.json could not be loaded";
    return false;
  }
  ProjectIndexSnapshot snapshot;
  if (!project_index_.snapshot(project_id, snapshot) || snapshot.maps.empty()) {
    error = "project index contains no maps";
    return false;
  }
  std::set<std::string> map_ids;
  std::set<std::string> region_ids;
  std::set<std::string> point_ids;
  std::set<std::string> road_map_ids;
  for (const auto& map : snapshot.maps) map_ids.insert(map.map_id);
  for (const auto& region : snapshot.regions) region_ids.insert(region.id);
  for (const auto& point : snapshot.points) point_ids.insert(point.id);
  for (const auto& network : snapshot.road_networks) road_map_ids.insert(network.map_id);
  for (const auto& map : previous.maps) {
    if (map_ids.count(map.map_id) == 0U && !map_service_.unregisterMap(project_id, map.map_id)) {
      error = "failed to unregister replaced map " + map.map_id;
      return false;
    }
  }
  for (const auto& region : previous.regions) {
    if (region_ids.count(region.id) == 0U) map_service_.deleteRegion(project_id, region.id);
  }
  for (const auto& point : previous.points) {
    if (point_ids.count(point.id) == 0U) task_points_.remove(project_id, point.id);
  }
  for (const auto& network : previous.road_networks) {
    if (road_map_ids.count(network.map_id) == 0U) road_networks_.remove(project_id, network.map_id);
  }
  for (const auto& map : snapshot.maps) {
    const std::string stcm_path = map_service_.stcmPathForMap(project_id, map.map_id);
    if (!map_service_.registerMap(project_id, map.map_id, map.map_name, map.floor_id,
                                  map.floor_name, stcm_path)) {
      error = "failed to register map " + map.map_id;
      return false;
    }
  }
  for (const auto& region : snapshot.regions) map_service_.upsertRegion(region);
  for (const auto& point : snapshot.points) {
    std::string point_error;
    if (!task_points_.upsert(point, point_error)) {
      error = "failed to restore point " + point.id + ": " + point_error;
      return false;
    }
  }
  for (auto network : snapshot.road_networks) {
    std::string network_error;
    if (!road_networks_.set(network, network_error)) {
      error = "failed to restore road network " + network.map_id + ": " + network_error;
      return false;
    }
  }
  error = "ok";
  ROS_INFO_STREAM("Downloaded project restored: project_id=" << project_id
                  << " maps=" << snapshot.maps.size() << " regions=" << snapshot.regions.size()
                  << " points=" << snapshot.points.size() << " road_networks="
                  << snapshot.road_networks.size() << " tasks=" << snapshot.tasks.size());
  return true;
}

}  // namespace tile_scheduler_cpp

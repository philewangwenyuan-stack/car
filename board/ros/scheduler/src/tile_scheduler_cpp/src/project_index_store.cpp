#include "tile_scheduler_cpp/project_index_store.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cctype>
#include <cstdio>
#include <sys/stat.h>

namespace tile_scheduler_cpp {
namespace {

using boost::property_tree::ptree;

std::string safePathSegment(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (unsigned char c : value) {
    out.push_back(std::isalnum(c) || c == '-' || c == '_' || c == '.' ? static_cast<char>(c) : '_');
  }
  return out.empty() ? "legacy" : out;
}

bool ensureDir(const std::string& path) {
  if (path.empty()) return false;
  std::string current;
  for (char ch : path) {
    current.push_back(ch);
    if (ch == '/') ::mkdir(current.c_str(), 0755);
  }
  return ::mkdir(path.c_str(), 0755) == 0 || errno == EEXIST;
}

uint64_t nowMs() {
  return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::system_clock::now().time_since_epoch()).count());
}

std::string regionType(RegionKind kind) {
  switch (kind) {
    case RegionKind::Work: return "work";
    case RegionKind::Obstacle: return "obstacle";
    case RegionKind::Erase: return "erase";
    case RegionKind::Crop: return "crop";
    case RegionKind::Slowdown: return "slowdown";
    case RegionKind::OneWay: return "oneWay";
  }
  return "work";
}

RegionKind parseRegionType(const std::string& type) {
  if (type == "obstacle") return RegionKind::Obstacle;
  if (type == "erase") return RegionKind::Erase;
  if (type == "crop") return RegionKind::Crop;
  if (type == "slowdown") return RegionKind::Slowdown;
  if (type == "oneWay") return RegionKind::OneWay;
  return RegionKind::Work;
}

void appendStringArray(ptree& parent, const std::string& name, const std::vector<std::string>& values) {
  ptree array;
  for (const auto& value : values) {
    ptree node;
    node.put("", value);
    array.push_back(std::make_pair("", node));
  }
  parent.add_child(name, array);
}

void appendIntArray(ptree& parent, const std::string& name, const std::vector<int>& values) {
  ptree array;
  for (int value : values) {
    ptree node;
    node.put("", value);
    array.push_back(std::make_pair("", node));
  }
  parent.add_child(name, array);
}

bool taskReferencesPoint(const TaskConfig& task, const std::string& point_id) {
  if (point_id.empty()) return false;
  if (task.start_point_id == point_id || task.end_point_id == point_id ||
      task.loading_point_id == point_id) {
    return true;
  }
  for (const auto& target : task.unloading_targets) {
    if (target.point_id == point_id) return true;
  }
  for (const auto& binding : task.parking_points) {
    if (binding.point_id == point_id || binding.elevator_point_id == point_id) return true;
  }
  return false;
}

}  // namespace

ProjectIndexStore::ProjectIndexStore(ros::NodeHandle& nh) {
  nh.param<std::string>("persist_state_dir", state_dir_, "temp/tile_scheduler_state");
}

std::string ProjectIndexStore::projectDirectory(const std::string& project_id) const {
  return state_dir_ + "/projects/" + safePathSegment(project_id);
}

std::string ProjectIndexStore::indexFile(const std::string& project_id) const {
  return projectDirectory(project_id) + "/project_index.json";
}

bool ProjectIndexStore::ensureLoadedLocked(const std::string& project_id) {
  if (project_id.empty()) return false;
  if (loaded_projects_.count(project_id) != 0U) return true;
  ProjectData data;
  try {
    ptree root;
    boost::property_tree::read_json(indexFile(project_id), root);
    if (const auto maps = root.get_child_optional("maps")) {
      for (const auto& item : *maps) {
        ProjectMapIndexEntry entry;
        entry.map_id = item.second.get<std::string>("mapId", "");
        entry.map_name = item.second.get<std::string>("mapName", entry.map_id);
        entry.floor_id = item.second.get<std::string>("floorId", "");
        entry.floor_name = item.second.get<std::string>("floorName", entry.floor_id);
        entry.stcm_path = item.second.get<std::string>("stcmPath", "");
        if (!entry.map_id.empty()) data.maps[entry.map_id] = entry;
      }
    }
    if (const auto regions = root.get_child_optional("regions")) {
      for (const auto& item : *regions) {
        Region region;
        region.project_id = project_id;
        region.id = item.second.get<std::string>("regionId", "");
        region.name = item.second.get<std::string>("name", region.id);
        region.map_id = item.second.get<std::string>("mapId", "");
        region.kind = parseRegionType(item.second.get<std::string>("type", "work"));
        region.enabled = item.second.get<bool>("enabled", true);
        region.order = item.second.get<int>("order", 0);
        region.direction = item.second.get<std::string>("direction", "x");
        region.speed_limit_mps = item.second.get<double>("speedLimit", 0.0);
        region.one_way_heading_deg = item.second.get<double>("headingDeg", 0.0);
        region.start_pose.x = item.second.get<double>("startPose.x", 0.0);
        region.start_pose.y = item.second.get<double>("startPose.y", 0.0);
        region.start_pose.theta = item.second.get<double>("startPose.headingRad", 0.0);
        region.end_pose.x = item.second.get<double>("endPose.x", 0.0);
        region.end_pose.y = item.second.get<double>("endPose.y", 0.0);
        region.end_pose.theta = item.second.get<double>("endPose.headingRad", 0.0);
        if (const auto points = item.second.get_child_optional("points")) {
          for (const auto& value : *points) {
            geometry_msgs::Point point;
            point.x = value.second.get<double>("x", 0.0);
            point.y = value.second.get<double>("y", 0.0);
            point.z = value.second.get<double>("z", 0.0);
            region.polygon.push_back(point);
          }
        }
        if (!region.id.empty()) data.regions[region.id] = region;
      }
    }
    if (const auto points = root.get_child_optional("points")) {
      for (const auto& item : *points) {
        TaskPoint point;
        point.project_id = project_id;
        point.id = item.second.get<std::string>("pointId", "");
        point.name = item.second.get<std::string>("name", point.id);
        point.map_id = item.second.get<std::string>("mapId", "");
        point.type = item.second.get<std::string>("type", "");
        point.elevator_device_code =
            item.second.get<std::string>("elevatorDeviceCode", "");
        point.elevator_point_id =
            item.second.get<std::string>("elevatorPointId", "");
        point.pose.x = item.second.get<double>("x", 0.0);
        point.pose.y = item.second.get<double>("y", 0.0);
        point.pose.theta = item.second.get<double>("headingRad", 0.0);
        point.enabled = item.second.get<bool>("enabled", true);
        if (!point.id.empty()) data.points[point.id] = point;
      }
    }
    if (const auto networks = root.get_child_optional("roadNetworks")) {
      for (const auto& item : *networks) {
        RoadNetwork network;
        network.project_id = project_id;
        network.map_id = item.second.get<std::string>("mapId", "");
        network.version = item.second.get<uint32_t>("version", 0);
        network.updated_at_ms = item.second.get<uint64_t>("updatedAt", 0);
        if (const auto points = item.second.get_child_optional("points")) {
          for (const auto& value : *points) {
            geometry_msgs::Point point;
            point.x = value.second.get<double>("x", 0.0);
            point.y = value.second.get<double>("y", 0.0);
            point.z = value.second.get<double>("z", 0.0);
            network.points.push_back(point);
          }
        }
        if (!network.map_id.empty()) data.road_networks[network.map_id] = network;
      }
    }
    if (const auto tasks = root.get_child_optional("tasks")) {
      for (const auto& item : *tasks) {
        TaskConfig task;
        task.project_id = project_id;
        task.task_id = item.second.get<std::string>("taskId", "");
        task.map_id = item.second.get<std::string>("mapId", "");
        task.loading_point_id = item.second.get<std::string>("loadingPointId", "");
        task.elevator_device_code =
            item.second.get<std::string>("elevatorDeviceCode", "");
        task.start_point_id = item.second.get<std::string>("startPointId", "");
        task.end_point_id = item.second.get<std::string>("endPointId", "");
        task.run_speed_mps = item.second.get<double>("runSpeed", 0.1);
        if (const auto selected = item.second.get_child_optional("selectedRegionIds")) {
          for (const auto& value : *selected) task.selected_region_ids.push_back(value.second.get_value<std::string>());
        }
        if (const auto repeats = item.second.get_child_optional("regionRepeats")) {
          for (const auto& value : *repeats) task.repeats.push_back(value.second.get_value<int>());
        }
        if (const auto targets = item.second.get_child_optional("unloadingTargets")) {
          for (const auto& value : *targets) {
            DeliveryTarget target;
            target.point_id = value.second.get<std::string>("pointId", "");
            target.repeat = value.second.get<int>("repeat", 1);
            if (!target.point_id.empty()) task.unloading_targets.push_back(target);
          }
        }
        // File-server project indexes use array fields, while local indexes
        // historically used loadingPointId/unloadingTargets.
        if (const auto loading_points = item.second.get_child_optional("loadingPoints")) {
          for (const auto& value : *loading_points) {
            if (task.loading_point_id.empty()) {
              task.loading_point_id = value.second.get<std::string>("pointId", "");
            }
            if (task.map_id.empty()) {
              task.map_id = value.second.get<std::string>("mapId", "");
            }
            if (!task.loading_point_id.empty()) break;
          }
        }
        if (task.unloading_targets.empty()) {
          if (const auto unloading_points =
                  item.second.get_child_optional("unloadingPoints")) {
            for (const auto& value : *unloading_points) {
              DeliveryTarget target;
              target.point_id = value.second.get<std::string>("pointId", "");
              target.repeat = value.second.get<int>("repeat", 1);
              const auto load_waypoints = [&](const char* field, auto& ids) {
                if (const auto values = value.second.get_child_optional(field)) {
                  for (const auto& entry : *values) ids.push_back(entry.second.get_value<std::string>());
                }
              };
              load_waypoints("outboundWaypointIds", target.outbound_waypoint_ids);
              load_waypoints("returnWaypointIds", target.return_waypoint_ids);
              load_waypoints("outboundStopWaypointIds", target.outbound_stop_waypoint_ids);
              load_waypoints("returnStopWaypointIds", target.return_stop_waypoint_ids);
              if (!target.point_id.empty()) {
                task.unloading_targets.push_back(target);
              }
            }
          }
        }
        if (const auto parking_points = item.second.get_child_optional("parkingPoints")) {
          for (const auto& value : *parking_points) {
            ParkingPointBinding binding;
            binding.map_id = value.second.get<std::string>("mapId", "");
            binding.point_id = value.second.get<std::string>("pointId", "");
            binding.elevator_point_id =
                value.second.get<std::string>("elevatorPointId", "");
            binding.exit_point_id = value.second.get<std::string>("exitPointId", "");
            binding.elevator_floor =
                value.second.get<std::string>("elevatorFloor", "");
            binding.elevator_device_code =
                value.second.get<std::string>("elevatorDeviceCode", "");
            auto load_goal = [&](const char* name, ElevatorMotionGoal& goal) {
              const auto child = value.second.get_child_optional(name);
              if (!child) return;
              goal.configured = true;
              goal.frame_id = child->get<std::string>("frameId", "odom");
              goal.pose.x = child->get<double>("x", 0.0);
              goal.pose.y = child->get<double>("y", 0.0);
              goal.pose.theta =
                  child->get<double>("headingDeg", 0.0) *
                  3.14159265358979323846 / 180.0;
            };
            load_goal("enterGoal", binding.enter_goal);
            load_goal("exitGoal", binding.exit_goal);
            task.parking_points.push_back(binding);
          }
        }
        if (!task.task_id.empty()) data.tasks[task.task_id] = task;
      }
    }
  } catch (const boost::property_tree::json_parser::json_parser_error&) {
    ROS_INFO_STREAM("Project index not present yet: project_id=" << project_id);
  } catch (const std::exception& error) {
    ROS_WARN_STREAM("Failed to load project index: project_id=" << project_id << " error=" << error.what());
  }
  projects_[project_id] = data;
  loaded_projects_.insert(project_id);
  return true;
}

bool ProjectIndexStore::saveLocked(const std::string& project_id) const {
  const auto project_it = projects_.find(project_id);
  if (project_it == projects_.end() || !ensureDir(projectDirectory(project_id))) return false;
  const ProjectData& data = project_it->second;
  ptree root;
  root.put("projectId", project_id);
  root.put("updatedAt", nowMs());

  ptree maps;
  for (const auto& item : data.maps) {
    ptree node;
    node.put("mapId", item.second.map_id);
    node.put("mapName", item.second.map_name.empty() ? item.second.map_id : item.second.map_name);
    node.put("floorId", item.second.floor_id);
    node.put("floorName", item.second.floor_name.empty() ? item.second.floor_id : item.second.floor_name);
    node.put("rawGridPath", "map_states/" + safePathSegment(item.second.map_id) + "/raw_grid");
    node.put("stcmPath", "map_states/" + safePathSegment(item.second.map_id) + "/" +
                             safePathSegment(item.second.map_id) + ".stcm");
    maps.push_back(std::make_pair("", node));
  }
  root.add_child("maps", maps);

  ptree regions;
  for (const auto& item : data.regions) {
    ptree node;
    node.put("regionId", item.second.id);
    node.put("name", item.second.name);
    node.put("mapId", item.second.map_id);
    node.put("type", regionType(item.second.kind));
    node.put("enabled", item.second.enabled);
    node.put("order", item.second.order);
    node.put("direction", item.second.direction);
    node.put("speedLimit", item.second.speed_limit_mps);
    node.put("headingDeg", item.second.one_way_heading_deg);
    node.put("startPose.x", item.second.start_pose.x);
    node.put("startPose.y", item.second.start_pose.y);
    node.put("startPose.headingRad", item.second.start_pose.theta);
    node.put("endPose.x", item.second.end_pose.x);
    node.put("endPose.y", item.second.end_pose.y);
    node.put("endPose.headingRad", item.second.end_pose.theta);
    ptree polygon;
    for (const auto& point : item.second.polygon) {
      ptree point_node;
      point_node.put("x", point.x);
      point_node.put("y", point.y);
      point_node.put("z", point.z);
      polygon.push_back(std::make_pair("", point_node));
    }
    node.add_child("points", polygon);
    regions.push_back(std::make_pair("", node));
  }
  root.add_child("regions", regions);

  ptree points;
  for (const auto& item : data.points) {
    ptree node;
    node.put("pointId", item.second.id);
    node.put("name", item.second.name);
    node.put("mapId", item.second.map_id);
    node.put("type", item.second.type);
    node.put("elevatorDeviceCode", item.second.elevator_device_code);
    node.put("elevatorPointId", item.second.elevator_point_id);
    node.put("x", item.second.pose.x);
    node.put("y", item.second.pose.y);
    node.put("headingRad", item.second.pose.theta);
    node.put("enabled", item.second.enabled);
    points.push_back(std::make_pair("", node));
  }
  root.add_child("points", points);

  ptree networks;
  for (const auto& item : data.road_networks) {
    ptree node;
    node.put("mapId", item.second.map_id);
    node.put("version", item.second.version);
    node.put("updatedAt", item.second.updated_at_ms);
    node.put("closed", true);
    ptree network_points;
    for (const auto& point : item.second.points) {
      ptree point_node;
      point_node.put("x", point.x);
      point_node.put("y", point.y);
      point_node.put("z", point.z);
      network_points.push_back(std::make_pair("", point_node));
    }
    node.add_child("points", network_points);
    networks.push_back(std::make_pair("", node));
  }
  root.add_child("roadNetworks", networks);

  ptree tasks;
  for (const auto& item : data.tasks) {
    const TaskConfig& task = item.second;
    ptree node;
    node.put("taskId", task.task_id);
    node.put("mapId", task.map_id);
    node.put("loadingPointId", task.loading_point_id);
    node.put("elevatorDeviceCode", task.elevator_device_code);
    node.put("startPointId", task.start_point_id);
    node.put("endPointId", task.end_point_id);
    node.put("runSpeed", task.run_speed_mps);
    appendStringArray(node, "selectedRegionIds", task.selected_region_ids);
    appendIntArray(node, "regionRepeats", task.repeats);
    ptree unloading;
    for (const auto& target : task.unloading_targets) {
      ptree target_node;
      target_node.put("pointId", target.point_id);
      target_node.put("repeat", target.repeat);
      unloading.push_back(std::make_pair("", target_node));
    }
    node.add_child("unloadingTargets", unloading);
    ptree loading_points;
    if (!task.loading_point_id.empty()) {
      ptree loading_node;
      loading_node.put("pointId", task.loading_point_id);
      const auto point = data.points.find(task.loading_point_id);
      loading_node.put("mapId", point == data.points.end()
                                    ? task.map_id
                                    : point->second.map_id);
      loading_points.push_back(std::make_pair("", loading_node));
    }
    node.add_child("loadingPoints", loading_points);
    ptree unloading_points;
    for (const auto& target : task.unloading_targets) {
      ptree target_node;
      target_node.put("pointId", target.point_id);
      const auto point = data.points.find(target.point_id);
      target_node.put("mapId", point == data.points.end()
                                   ? task.map_id
                                   : point->second.map_id);
      target_node.put("repeat", target.repeat);
      const auto save_waypoints = [&](const char* field, const auto& ids) {
        if (ids.empty()) return;
        ptree values;
        for (const auto& id : ids) {
          ptree entry;
          entry.put_value(id);
          values.push_back(std::make_pair("", entry));
        }
        target_node.add_child(field, values);
      };
      save_waypoints("outboundWaypointIds", target.outbound_waypoint_ids);
      save_waypoints("returnWaypointIds", target.return_waypoint_ids);
      save_waypoints("outboundStopWaypointIds", target.outbound_stop_waypoint_ids);
      save_waypoints("returnStopWaypointIds", target.return_stop_waypoint_ids);
      unloading_points.push_back(std::make_pair("", target_node));
    }
    node.add_child("unloadingPoints", unloading_points);
    ptree parking_points;
    for (const auto& binding : task.parking_points) {
      ptree binding_node;
      binding_node.put("mapId", binding.map_id);
      binding_node.put("pointId", binding.point_id);
      binding_node.put("elevatorPointId", binding.elevator_point_id);
      if (!binding.exit_point_id.empty()) binding_node.put("exitPointId", binding.exit_point_id);
      binding_node.put("elevatorFloor", binding.elevator_floor);
      binding_node.put("elevatorDeviceCode", binding.elevator_device_code);
      auto save_goal = [&](const char* name, const ElevatorMotionGoal& goal) {
        if (!goal.configured) return;
        ptree goal_node;
        goal_node.put("frameId", goal.frame_id);
        goal_node.put("x", goal.pose.x);
        goal_node.put("y", goal.pose.y);
        goal_node.put(
            "headingDeg",
            goal.pose.theta * 180.0 / 3.14159265358979323846);
        binding_node.add_child(name, goal_node);
      };
      save_goal("enterGoal", binding.enter_goal);
      save_goal("exitGoal", binding.exit_goal);
      parking_points.push_back(std::make_pair("", binding_node));
    }
    node.add_child("parkingPoints", parking_points);
    tasks.push_back(std::make_pair("", node));
  }
  root.add_child("tasks", tasks);

  const std::string file = indexFile(project_id);
  const std::string temporary = file + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write project index: project_id=" << project_id << " error=" << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), file.c_str()) != 0) {
    ROS_ERROR_STREAM("Failed to replace project index: project_id=" << project_id << " errno=" << errno);
    ::remove(temporary.c_str());
    return false;
  }
  ROS_INFO_STREAM("Project index updated: project_id=" << project_id << " file=" << file
                  << " maps=" << data.maps.size() << " regions=" << data.regions.size()
                  << " points=" << data.points.size() << " tasks=" << data.tasks.size());
  return true;
}

bool ProjectIndexStore::upsertMap(const std::string& project_id, const std::string& map_id,
                                  const std::string& map_name, const std::string& floor_id,
                                  const std::string& floor_name,
                                  const std::string& stcm_path) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id) || map_id.empty()) return false;
  (void)stcm_path;
  const std::string portable_stcm_path =
      "map_states/" + safePathSegment(map_id) + "/" + safePathSegment(map_id) + ".stcm";
  projects_[project_id].maps[map_id] =
      ProjectMapIndexEntry{map_id, map_name.empty() ? map_id : map_name, floor_id,
                           floor_name.empty() ? floor_id : floor_name, portable_stcm_path};
  return saveLocked(project_id);
}

bool ProjectIndexStore::removeMap(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id) || map_id.empty()) return false;
  ProjectData& data = projects_[project_id];
  data.maps.erase(map_id);
  for (auto it = data.regions.begin(); it != data.regions.end();) {
    if (it->second.map_id == map_id) it = data.regions.erase(it); else ++it;
  }
  std::set<std::string> removed_point_ids;
  for (auto it = data.points.begin(); it != data.points.end();) {
    if (it->second.map_id == map_id) {
      removed_point_ids.insert(it->first);
      it = data.points.erase(it);
    } else {
      ++it;
    }
  }
  data.road_networks.erase(map_id);
  for (auto it = data.tasks.begin(); it != data.tasks.end();) {
    bool invalid = it->second.map_id == map_id;
    for (const auto& point_id : removed_point_ids) {
      invalid = invalid || taskReferencesPoint(it->second, point_id);
    }
    for (const auto& binding : it->second.parking_points) {
      invalid = invalid || binding.map_id == map_id;
    }
    if (invalid) it = data.tasks.erase(it); else ++it;
  }
  return saveLocked(project_id);
}

bool ProjectIndexStore::upsertRegion(const Region& region) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(region.project_id) || region.id.empty()) return false;
  projects_[region.project_id].regions[region.id] = region;
  return saveLocked(region.project_id);
}

bool ProjectIndexStore::removeRegion(const std::string& project_id, const std::string& region_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id)) return false;
  ProjectData& data = projects_[project_id];
  data.regions.erase(region_id);
  for (auto& task_item : data.tasks) {
    TaskConfig& task = task_item.second;
    for (std::size_t index = 0; index < task.selected_region_ids.size();) {
      if (task.selected_region_ids[index] != region_id) {
        ++index;
        continue;
      }
      task.selected_region_ids.erase(task.selected_region_ids.begin() + index);
      if (index < task.repeats.size()) task.repeats.erase(task.repeats.begin() + index);
    }
  }
  return saveLocked(project_id);
}

bool ProjectIndexStore::clearRegions(const std::string& project_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id)) return false;
  ProjectData& data = projects_[project_id];
  data.regions.clear();
  for (auto& task_item : data.tasks) {
    task_item.second.selected_region_ids.clear();
    task_item.second.repeats.clear();
  }
  return saveLocked(project_id);
}

bool ProjectIndexStore::upsertPoint(const TaskPoint& point) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(point.project_id) || point.id.empty()) return false;
  projects_[point.project_id].points[point.id] = point;
  return saveLocked(point.project_id);
}

bool ProjectIndexStore::removePoint(const std::string& project_id, const std::string& point_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id)) return false;
  ProjectData& data = projects_[project_id];
  data.points.erase(point_id);
  for (auto it = data.tasks.begin(); it != data.tasks.end();) {
    if (taskReferencesPoint(it->second, point_id)) it = data.tasks.erase(it); else ++it;
  }
  return saveLocked(project_id);
}

bool ProjectIndexStore::upsertRoadNetwork(const RoadNetwork& network) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(network.project_id) || network.map_id.empty()) return false;
  projects_[network.project_id].road_networks[network.map_id] = network;
  return saveLocked(network.project_id);
}

bool ProjectIndexStore::removeRoadNetwork(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id)) return false;
  projects_[project_id].road_networks.erase(map_id);
  return saveLocked(project_id);
}

bool ProjectIndexStore::upsertTask(const TaskConfig& task) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(task.project_id) || task.task_id.empty()) return false;
  projects_[task.project_id].tasks[task.task_id] = task;
  return saveLocked(task.project_id);
}

bool ProjectIndexStore::reload(const std::string& project_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  loaded_projects_.erase(project_id);
  projects_.erase(project_id);
  return ensureLoadedLocked(project_id);
}

bool ProjectIndexStore::snapshot(const std::string& project_id, ProjectIndexSnapshot& out) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ensureLoadedLocked(project_id)) return false;
  out = ProjectIndexSnapshot();
  const ProjectData& data = projects_[project_id];
  for (const auto& item : data.maps) out.maps.push_back(item.second);
  for (const auto& item : data.regions) out.regions.push_back(item.second);
  for (const auto& item : data.points) out.points.push_back(item.second);
  for (const auto& item : data.road_networks) out.road_networks.push_back(item.second);
  for (const auto& item : data.tasks) out.tasks.push_back(item.second);
  return true;
}

}  // namespace tile_scheduler_cpp

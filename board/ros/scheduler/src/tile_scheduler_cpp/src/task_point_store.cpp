#include "tile_scheduler_cpp/task_point_store.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <sys/stat.h>
#include <utility>

namespace tile_scheduler_cpp {
namespace {

std::string objectKey(const std::string& project_id, const std::string& object_id) {
  return project_id + "\x1f" + object_id;
}

bool ensureDir(const std::string& path) {
  if (path.empty()) {
    return false;
  }
  std::string current;
  for (char ch : path) {
    current.push_back(ch);
    if (ch == '/') {
      ::mkdir(current.c_str(), 0755);
    }
  }
  return ::mkdir(path.c_str(), 0755) == 0 || errno == EEXIST;
}

std::string parentDir(const std::string& path) {
  const std::size_t slash = path.find_last_of('/');
  return slash == std::string::npos ? "." : path.substr(0, slash);
}

}  // namespace

TaskPointStore::TaskPointStore(ros::NodeHandle& nh) {
  std::string state_dir;
  nh.param<std::string>("persist_state_dir", state_dir, "temp/tile_scheduler_state");
  state_file_ = state_dir + "/task_points.json";
  load();
}

TaskPointStore::TaskPointStore(std::string state_file) : state_file_(std::move(state_file)) {
  load();
}

bool TaskPointStore::validType(const std::string& type) {
  return type == "loading" || type == "unloading" || type == "parking" ||
         type == "elevator" || type == "elevator_exit" || type == "waypoint";
}

bool TaskPointStore::upsert(const TaskPoint& point, std::string& error) {
  if (point.project_id.empty()) {
    error = "projectId is empty";
    return false;
  }
  if (point.id.empty()) {
    error = "pointId is empty";
    return false;
  }
  if (point.map_id.empty()) {
    error = "mapId is empty";
    return false;
  }
  if (!validType(point.type)) {
    error = "unknown task point type";
    return false;
  }
  if (!std::isfinite(point.pose.x) || !std::isfinite(point.pose.y) || !std::isfinite(point.pose.theta)) {
    error = "point pose contains a non-finite value";
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(point.project_id, point.id);
  const auto old = points_.find(key);
  const bool had_old = old != points_.end();
  TaskPoint old_value;
  if (had_old) {
    old_value = old->second;
  }
  points_[key] = point;
  if (!saveLocked()) {
    if (had_old) {
      points_[key] = old_value;
    } else {
      points_.erase(key);
    }
    error = "failed to persist task point";
    return false;
  }
  error = "ok";
  return true;
}

bool TaskPointStore::remove(const std::string& project_id, const std::string& point_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(project_id, point_id);
  const auto it = points_.find(key);
  if (it == points_.end()) {
    return false;
  }
  const TaskPoint old = it->second;
  points_.erase(it);
  if (!saveLocked()) {
    points_[key] = old;
    return false;
  }
  return true;
}

std::size_t TaskPointStore::removeByMap(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto old = points_;
  for (auto it = points_.begin(); it != points_.end();) {
    if (it->second.project_id == project_id && it->second.map_id == map_id) {
      it = points_.erase(it);
    } else {
      ++it;
    }
  }
  const std::size_t removed = old.size() - points_.size();
  if (removed > 0 && !saveLocked()) {
    points_ = old;
    return 0;
  }
  return removed;
}

bool TaskPointStore::get(const std::string& project_id, const std::string& point_id, TaskPoint& out) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = points_.find(objectKey(project_id, point_id));
  if (it == points_.end()) {
    return false;
  }
  out = it->second;
  return true;
}

std::vector<TaskPoint> TaskPointStore::list(const std::string& project_id,
                                            const std::string& map_id,
                                            const std::string& type) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<TaskPoint> out;
  for (const auto& item : points_) {
    const TaskPoint& point = item.second;
    if (point.project_id != project_id || (!map_id.empty() && point.map_id != map_id) ||
        (!type.empty() && point.type != type)) {
      continue;
    }
    out.push_back(point);
  }
  return out;
}

bool TaskPointStore::load() {
  std::lock_guard<std::mutex> lock(mutex_);
  points_.clear();
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(state_file_, root);
    for (const auto& item : root.get_child("points")) {
      const auto& node = item.second;
      TaskPoint point;
      point.project_id = node.get<std::string>("projectId", "");
      point.id = node.get<std::string>("pointId", "");
      point.name = node.get<std::string>("name", "");
      point.type = node.get<std::string>("type", "");
      point.map_id = node.get<std::string>("mapId", "");
      point.elevator_device_code =
          node.get<std::string>("elevatorDeviceCode", "");
      point.elevator_point_id = node.get<std::string>("elevatorPointId", "");
      point.pose.x = node.get<double>("x", 0.0);
      point.pose.y = node.get<double>("y", 0.0);
      point.pose.theta = node.get<double>("headingRad", 0.0);
      point.enabled = node.get<bool>("enabled", true);
      if (!point.project_id.empty() && !point.id.empty() && !point.map_id.empty() && validType(point.type)) {
        points_[objectKey(point.project_id, point.id)] = point;
      }
    }
    ROS_INFO_STREAM("Loaded task points: count=" << points_.size() << " file=" << state_file_);
    return true;
  } catch (const boost::property_tree::json_parser::json_parser_error&) {
    ROS_INFO_STREAM("Task point registry not present yet: " << state_file_);
    return false;
  } catch (const std::exception& error) {
    ROS_WARN_STREAM("Failed to load task points: " << error.what());
    return false;
  }
}

bool TaskPointStore::saveLocked() const {
  if (!ensureDir(parentDir(state_file_))) {
    return false;
  }
  boost::property_tree::ptree root;
  boost::property_tree::ptree array;
  for (const auto& item : points_) {
    const TaskPoint& point = item.second;
    boost::property_tree::ptree node;
    node.put("projectId", point.project_id);
    node.put("pointId", point.id);
    node.put("name", point.name);
    node.put("type", point.type);
    node.put("mapId", point.map_id);
    node.put("elevatorDeviceCode", point.elevator_device_code);
    node.put("elevatorPointId", point.elevator_point_id);
    node.put("x", point.pose.x);
    node.put("y", point.pose.y);
    node.put("headingRad", point.pose.theta);
    node.put("enabled", point.enabled);
    array.push_back(std::make_pair("", node));
  }
  root.add_child("points", array);
  const std::string temporary = state_file_ + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write task point registry: " << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), state_file_.c_str()) != 0) {
    ROS_ERROR_STREAM("Failed to replace task point registry: errno=" << errno);
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

}  // namespace tile_scheduler_cpp

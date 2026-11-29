#include "tile_scheduler_cpp/road_network_store.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <cerrno>
#include <cmath>
#include <cstdio>
#include <ctime>
#include <sys/stat.h>
#include <utility>

namespace tile_scheduler_cpp {
namespace {

std::string objectKey(const std::string& project_id, const std::string& object_id) {
  return project_id + "\x1f" + object_id;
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

std::string parentDir(const std::string& path) {
  const std::size_t slash = path.find_last_of('/');
  return slash == std::string::npos ? "." : path.substr(0, slash);
}

uint64_t nowMs() {
  return static_cast<uint64_t>(std::time(nullptr)) * 1000ULL;
}

}  // namespace

RoadNetworkStore::RoadNetworkStore(ros::NodeHandle& nh) {
  std::string state_dir;
  nh.param<std::string>("persist_state_dir", state_dir, "temp/tile_scheduler_state");
  state_file_ = state_dir + "/road_networks.json";
  load();
}

RoadNetworkStore::RoadNetworkStore(std::string state_file) : state_file_(std::move(state_file)) {
  load();
}

bool RoadNetworkStore::set(RoadNetwork& network, std::string& error) {
  if (network.project_id.empty()) {
    error = "projectId is empty";
    return false;
  }
  if (network.map_id.empty()) {
    error = "mapId is empty";
    return false;
  }
  if (network.points.size() < 3) {
    error = "points must contain at least 3 polygon vertices";
    return false;
  }
  if (network.points.size() > 10000) {
    error = "points exceeds the 10000 point limit";
    return false;
  }
  double twice_area = 0.0;
  for (const auto& point : network.points) {
    if (!std::isfinite(point.x) || !std::isfinite(point.y) || !std::isfinite(point.z)) {
      error = "points contains a non-finite coordinate";
      return false;
    }
  }
  for (std::size_t i = 0; i < network.points.size(); ++i) {
    const auto& current = network.points[i];
    const auto& next = network.points[(i + 1U) % network.points.size()];
    twice_area += current.x * next.y - next.x * current.y;
  }
  if (std::abs(twice_area) < 1e-6) {
    error = "points must form a non-zero-area polygon";
    return false;
  }

  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(network.project_id, network.map_id);
  const auto old_it = networks_.find(key);
  const bool had_old = old_it != networks_.end();
  RoadNetwork old;
  if (had_old) old = old_it->second;
  network.version = had_old ? old.version + 1U : 1U;
  network.updated_at_ms = nowMs();
  networks_[key] = network;
  if (!saveLocked()) {
    if (had_old) networks_[key] = old;
    else networks_.erase(key);
    error = "failed to persist road network";
    return false;
  }
  error = "ok";
  ROS_INFO_STREAM("Road network saved: map_id=" << network.map_id
                  << " version=" << network.version
                  << " polygon_vertices=" << network.points.size());
  return true;
}

bool RoadNetworkStore::get(const std::string& project_id, const std::string& map_id, RoadNetwork& out) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = networks_.find(objectKey(project_id, map_id));
  if (it == networks_.end()) return false;
  out = it->second;
  return true;
}

bool RoadNetworkStore::remove(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(project_id, map_id);
  const auto it = networks_.find(key);
  if (it == networks_.end()) return false;
  const RoadNetwork old = it->second;
  networks_.erase(it);
  if (!saveLocked()) {
    networks_[key] = old;
    return false;
  }
  ROS_INFO_STREAM("Road network deleted: map_id=" << map_id);
  return true;
}

bool RoadNetworkStore::load() {
  std::lock_guard<std::mutex> lock(mutex_);
  networks_.clear();
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(state_file_, root);
    for (const auto& item : root.get_child("roadNetworks")) {
      const auto& node = item.second;
      RoadNetwork network;
      network.project_id = node.get<std::string>("projectId", "");
      network.map_id = node.get<std::string>("mapId", "");
      network.version = node.get<uint32_t>("version", 0);
      network.updated_at_ms = node.get<uint64_t>("updatedAt", 0);
      for (const auto& point_item : node.get_child("points")) {
        geometry_msgs::Point point;
        point.x = point_item.second.get<double>("x", 0.0);
        point.y = point_item.second.get<double>("y", 0.0);
        point.z = point_item.second.get<double>("z", 0.0);
        network.points.push_back(point);
      }
      if (!network.project_id.empty() && !network.map_id.empty() && network.points.size() >= 3) {
        networks_[objectKey(network.project_id, network.map_id)] = network;
      }
    }
    ROS_INFO_STREAM("Loaded road networks: count=" << networks_.size() << " file=" << state_file_);
    return true;
  } catch (const boost::property_tree::json_parser::json_parser_error&) {
    ROS_INFO_STREAM("Road network registry not present yet: " << state_file_);
  } catch (const std::exception& error) {
    ROS_WARN_STREAM("Failed to load road networks: " << error.what());
  }
  return false;
}

bool RoadNetworkStore::saveLocked() const {
  if (!ensureDir(parentDir(state_file_))) return false;
  boost::property_tree::ptree root;
  boost::property_tree::ptree networks_array;
  for (const auto& item : networks_) {
    const RoadNetwork& network = item.second;
    boost::property_tree::ptree node;
    node.put("projectId", network.project_id);
    node.put("mapId", network.map_id);
    node.put("closed", true);
    node.put("version", network.version);
    node.put("updatedAt", network.updated_at_ms);
    boost::property_tree::ptree points_array;
    for (const auto& point : network.points) {
      boost::property_tree::ptree point_node;
      point_node.put("x", point.x);
      point_node.put("y", point.y);
      point_node.put("z", point.z);
      points_array.push_back(std::make_pair("", point_node));
    }
    node.add_child("points", points_array);
    networks_array.push_back(std::make_pair("", node));
  }
  root.add_child("roadNetworks", networks_array);
  const std::string temporary = state_file_ + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write road network registry: " << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), state_file_.c_str()) != 0) {
    ROS_ERROR_STREAM("Failed to replace road network registry: errno=" << errno);
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

}  // namespace tile_scheduler_cpp

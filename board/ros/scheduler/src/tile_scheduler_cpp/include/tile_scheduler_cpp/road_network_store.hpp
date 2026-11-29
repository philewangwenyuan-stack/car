#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>

#include <map>
#include <mutex>
#include <string>

namespace tile_scheduler_cpp {

class RoadNetworkStore {
public:
  explicit RoadNetworkStore(ros::NodeHandle& nh);
  explicit RoadNetworkStore(std::string state_file);

  bool set(RoadNetwork& network, std::string& error);
  bool get(const std::string& project_id, const std::string& map_id, RoadNetwork& out) const;
  bool remove(const std::string& project_id, const std::string& map_id);

private:
  bool load();
  bool saveLocked() const;

  mutable std::mutex mutex_;
  std::map<std::string, RoadNetwork> networks_;
  std::string state_file_;
};

}  // namespace tile_scheduler_cpp

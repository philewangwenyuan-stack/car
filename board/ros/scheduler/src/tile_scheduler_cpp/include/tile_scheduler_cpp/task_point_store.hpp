#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>

#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

class TaskPointStore {
public:
  explicit TaskPointStore(ros::NodeHandle& nh);
  explicit TaskPointStore(std::string state_file);

  bool upsert(const TaskPoint& point, std::string& error);
  bool remove(const std::string& project_id, const std::string& point_id);
  std::size_t removeByMap(const std::string& project_id, const std::string& map_id);
  bool get(const std::string& project_id, const std::string& point_id, TaskPoint& out) const;
  std::vector<TaskPoint> list(const std::string& project_id,
                              const std::string& map_id = "",
                              const std::string& type = "") const;
  static bool validType(const std::string& type);

private:
  bool load();
  bool saveLocked() const;

  mutable std::mutex mutex_;
  std::map<std::string, TaskPoint> points_;
  std::string state_file_;
};

}  // namespace tile_scheduler_cpp

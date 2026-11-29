#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>

#include <map>
#include <mutex>
#include <set>
#include <string>

namespace tile_scheduler_cpp {

struct ProjectMapIndexEntry {
  std::string map_id;
  std::string map_name;
  std::string floor_id;
  std::string floor_name;
  std::string stcm_path;
};

struct ProjectIndexSnapshot {
  std::vector<ProjectMapIndexEntry> maps;
  std::vector<Region> regions;
  std::vector<TaskPoint> points;
  std::vector<RoadNetwork> road_networks;
  std::vector<TaskConfig> tasks;
};

class ProjectIndexStore {
public:
  explicit ProjectIndexStore(ros::NodeHandle& nh);

  bool upsertMap(const std::string& project_id,
                 const std::string& map_id,
                 const std::string& map_name,
                 const std::string& floor_id,
                 const std::string& floor_name,
                 const std::string& stcm_path);
  bool removeMap(const std::string& project_id, const std::string& map_id);
  bool upsertRegion(const Region& region);
  bool removeRegion(const std::string& project_id, const std::string& region_id);
  bool clearRegions(const std::string& project_id);
  bool upsertPoint(const TaskPoint& point);
  bool removePoint(const std::string& project_id, const std::string& point_id);
  bool upsertRoadNetwork(const RoadNetwork& network);
  bool removeRoadNetwork(const std::string& project_id, const std::string& map_id);
  bool upsertTask(const TaskConfig& task);
  bool reload(const std::string& project_id);
  bool snapshot(const std::string& project_id, ProjectIndexSnapshot& out);

private:
  struct ProjectData {
    std::map<std::string, ProjectMapIndexEntry> maps;
    std::map<std::string, Region> regions;
    std::map<std::string, TaskPoint> points;
    std::map<std::string, RoadNetwork> road_networks;
    std::map<std::string, TaskConfig> tasks;
  };

  bool ensureLoadedLocked(const std::string& project_id);
  bool saveLocked(const std::string& project_id) const;
  std::string projectDirectory(const std::string& project_id) const;
  std::string indexFile(const std::string& project_id) const;

  mutable std::mutex mutex_;
  std::string state_dir_{"temp/tile_scheduler_state"};
  std::map<std::string, ProjectData> projects_;
  std::set<std::string> loaded_projects_;
};

}  // namespace tile_scheduler_cpp

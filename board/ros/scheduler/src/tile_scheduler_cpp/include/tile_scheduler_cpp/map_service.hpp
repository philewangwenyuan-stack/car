#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <nav_msgs/OccupancyGrid.h>
#include <ros/ros.h>

#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

class MapSaveDirectory;

class MapService {
public:
  explicit MapService(ros::NodeHandle& nh);

  void setRawMap(const nav_msgs::OccupancyGrid& map);
  bool composeMap(nav_msgs::OccupancyGrid& out) const;
  bool readSavedGrid(const std::string& project_id, const std::string& map_id,
                     nav_msgs::OccupancyGrid& out) const;
  bool saveMap(MapSaveDirectory& directory,
               const nav_msgs::OccupancyGrid& grid,
               const std::string& project_id,
               const std::string& map_id,
               const std::string& map_name,
               const std::string& floor_id,
               const std::string& floor_name,
               const double* alignment_yaw);
  bool loadMap(const std::string& project_id, const std::string& map_id);
  bool deleteMap(const std::string& project_id, const std::string& map_id);
  bool unregisterMap(const std::string& project_id, const std::string& map_id);
  bool setMapStcmPath(const std::string& project_id, const std::string& map_id, const std::string& stcm_path);
  bool setMapAlignmentYaw(const std::string& project_id, const std::string& map_id, double yaw_deg);
  std::string mapStcmPath(const std::string& project_id, const std::string& map_id) const;
  bool mapAlignmentYaw(const std::string& project_id, const std::string& map_id, double& yaw_deg) const;
  std::string mapFloorId(const std::string& project_id, const std::string& map_id) const;
  std::string mapFloorName(const std::string& project_id, const std::string& map_id) const;
  std::string stcmPathForMap(const std::string& project_id, const std::string& map_id) const;
  bool hasMap(const std::string& project_id, const std::string& map_id) const;
  std::vector<LocalMapInfo> listMaps(const std::string& project_id) const;
  bool registerMap(const std::string& project_id,
                   const std::string& map_id,
                   const std::string& map_name,
                   const std::string& floor_id,
                   const std::string& floor_name,
                   const std::string& stcm_path);

  void upsertRegion(const Region& region);
  void upsertWorkRegion(const Region& region);
  bool deleteRegion(const std::string& project_id, const std::string& region_id);
  void clearOverlay(const std::string& project_id);
  std::vector<Region> workRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> obstacleRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> eraseRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> cropRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> slowdownRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> oneWayRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> specialRegions(const std::string& project_id, const std::string& map_id = "") const;
  std::vector<Region> allRegions(const std::string& project_id, const std::string& map_id = "") const;
  bool getRegion(const std::string& project_id, const std::string& region_id, Region& out) const;
  std::size_t deleteRegionsByMap(const std::string& project_id, const std::string& map_id);
  bool createPreview(const std::string& format,
                     uint32_t max_edge,
                     bool include_overlay,
                     const RoadNetwork* road_network,
                     const std::vector<TaskPoint>& task_points,
                     std::vector<uint8_t>& encoded,
                     uint32_t& width,
                     uint32_t& height) const;
  bool createSquareThumbnail(const nav_msgs::OccupancyGrid& grid, uint32_t size,
                             std::vector<uint8_t>& encoded) const;
  bool createPathPreview(const PlannedPath& path,
                         const std::string& format,
                         uint32_t max_edge,
                         bool include_overlay,
                         const RoadNetwork* road_network,
                         const std::vector<TaskPoint>& task_points,
                         std::vector<uint8_t>& encoded,
                         uint32_t& width,
                         uint32_t& height,
                         const nav_msgs::OccupancyGrid* grid = nullptr,
                         bool include_live_regions = false) const;
  std::string activeMapId() const;
  std::string activeProjectId() const;
  std::string activeFloorName() const;
  uint32_t mapVersion() const;

private:
  struct MapMetadata;
  std::string mapStateDir(const std::string& project_id, const std::string& map_id) const;
  bool writeMapYamlAndPgm(const std::string& dir, const nav_msgs::OccupancyGrid& map) const;
  bool loadRegions();
  bool saveRegionsLocked() const;
  bool loadMapRegistry();
  bool saveMapRegistryLocked() const;
  bool writeMapDescriptionLocked(const MapMetadata& metadata, const std::string& output_directory = "") const;
  bool readMapDescription(const std::string& project_id,
                          const std::string& map_id,
                          MapMetadata& metadata) const;
  bool readMapYamlAndPgm(const std::string& project_id, const std::string& map_id, nav_msgs::OccupancyGrid& map) const;

  struct MapMetadata {
    std::string project_id;
    std::string map_id;
    std::string map_name;
    std::string floor_id;
    std::string floor_name;
    std::string stcm_path;
    uint64_t created_at_ms{0};
    bool alignment_yaw_available{false};
    double alignment_yaw_deg{0.0};
    bool local_snapshot{false};
  };

  mutable std::mutex mutex_;
  nav_msgs::OccupancyGrid raw_map_;
  bool has_map_{false};
  std::string active_map_id_{"LIVE_MAP"};
  std::string active_project_id_;
  std::string persist_state_dir_{"temp/tile_scheduler_state"};
  std::map<std::string, Region> work_regions_;
  std::map<std::string, Region> obstacle_regions_;
  std::map<std::string, Region> erase_regions_;
  std::map<std::string, Region> crop_regions_;
  std::map<std::string, Region> slowdown_regions_;
  std::map<std::string, Region> one_way_regions_;
  std::map<std::string, MapMetadata> map_registry_;
  uint32_t map_version_{0};
};

}  // namespace tile_scheduler_cpp

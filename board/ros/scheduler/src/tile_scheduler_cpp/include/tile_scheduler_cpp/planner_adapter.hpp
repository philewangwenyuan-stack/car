#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <nav_msgs/OccupancyGrid.h>
#include <ros/ros.h>

namespace tile_scheduler_cpp {

class PlannerAdapter {
public:
  explicit PlannerAdapter(ros::NodeHandle& nh);
  explicit PlannerAdapter(double default_path_spacing);

  bool plan(const nav_msgs::OccupancyGrid& grid,
            const std::vector<Region>& regions,
            const TaskConfig& task,
            const RobotStatus& robot,
            PlannedPath& out);

private:
  std::vector<geometry_msgs::PoseStamped> planRegion(const nav_msgs::OccupancyGrid& grid,
                                                     const Region& region,
                                                     const std::string& direction) const;
  std::vector<geometry_msgs::PoseStamped> connect(const geometry_msgs::PoseStamped& from,
                                                  const geometry_msgs::PoseStamped& to,
                                                  double spacing_m) const;
  geometry_msgs::PoseStamped pose2DToStamped(const geometry_msgs::Pose2D& pose,
                                             const std::string& frame_id) const;
  int repeatForRegion(const TaskConfig& task, std::size_t index) const;

  double default_path_spacing_{0.3};
};

}  // namespace tile_scheduler_cpp

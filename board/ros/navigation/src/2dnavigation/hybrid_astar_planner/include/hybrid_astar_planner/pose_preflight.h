#pragma once

#include <costmap_2d/costmap_2d.h>
#include <geometry_msgs/PoseStamped.h>
#include <nav_msgs/OccupancyGrid.h>
#include <ros/node_handle.h>
#include <string>
#include <vector>

namespace hybrid_astar_planner {

class PosePreflight {
public:
  explicit PosePreflight(const ros::NodeHandle& navigation);
  bool buildStaticCostmap(const nav_msgs::OccupancyGrid& map, costmap_2d::Costmap2D& grid,
                          std::string& error) const;
  bool poseIsFree(costmap_2d::Costmap2D& grid, const geometry_msgs::PoseStamped& pose) const;
  bool connects(costmap_2d::Costmap2D& grid, const geometry_msgs::PoseStamped& start,
                const geometry_msgs::PoseStamped& goal, double search_seconds,
                const std::vector<geometry_msgs::PoseStamped>& vias = {}) const;

private:
  std::vector<geometry_msgs::Point> footprint_;
  double radius_, planning_time_, min_maneuver_leg_, inflation_radius_;
  bool maneuvers_, inflation_enabled_, track_unknown_;
  int lethal_threshold_, unknown_value_;
};

}  // namespace hybrid_astar_planner

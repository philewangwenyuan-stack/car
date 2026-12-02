#include <hybrid_astar_planner/pose_preflight.h>
#include <ros/ros.h>
#include <cmath>
#include <iostream>

namespace {

geometry_msgs::PoseStamped pose(double x, double y, double yaw) {
  geometry_msgs::PoseStamped result;
  result.header.frame_id = "map";
  result.pose.position.x = x;
  result.pose.position.y = y;
  result.pose.orientation.z = std::sin(yaw / 2.0);
  result.pose.orientation.w = std::cos(yaw / 2.0);
  return result;
}

}  // namespace

int main(int argc, char** argv) {
  ros::init(argc, argv, "transport_preflight_check");
  ros::NodeHandle params("~");
  params.setParam("global_costmap/footprint",
                  "[[1.57, -0.555], [-0.65, -0.555], [-0.65, 0.555], [1.57, 0.555]]");
  params.setParam("global_costmap/inflation_layer/enabled", false);
  hybrid_astar_planner::PosePreflight planner(params);

  nav_msgs::OccupancyGrid map;
  map.info.width = 100;
  map.info.height = 80;
  map.info.resolution = 0.1;
  map.info.origin.orientation.w = 1.0;
  map.data.assign(map.info.width * map.info.height, 0);
  costmap_2d::Costmap2D grid;
  std::string error;
  const auto start = pose(2.0, 3.0, 0.0);
  const auto unload = pose(7.0, 3.0, 0.0);
  const auto require = [](bool condition, const char* message) {
    if (!condition) std::cerr << message << '\n';
    return condition;
  };

  if (!require(planner.buildStaticCostmap(map, grid, error), "open map must load") ||
      !require(planner.connects(grid, start, unload, 0.20), "clear outbound leg must be reachable") ||
      !require(planner.connects(grid, unload, start, 0.20), "clear return leg must be reachable")) return 1;

  auto corridor = map;
  for (unsigned row = 0; row < corridor.info.height; ++row) {
    if (row >= 22 && row < 38) continue;
    for (unsigned col = 0; col < corridor.info.width; ++col) {
      corridor.data[row * corridor.info.width + col] = 100;
    }
  }
  const std::vector<geometry_msgs::PoseStamped> vias{pose(3.5, 3.0, 1.57), pose(5.5, 3.0, -1.57)};
  if (!require(planner.buildStaticCostmap(corridor, grid, error), "narrow corridor must load") ||
      !require(!planner.poseIsFree(grid, vias.front()), "authored stop heading must be blocked in narrow corridor") ||
      !require(planner.connects(grid, start, unload, 0.40, vias),
               "two transit points must connect using a continuous feasible heading")) return 1;

  map.data[30 * map.info.width + 83] = 100;
  if (!require(planner.buildStaticCostmap(map, grid, error), "workstation map must load") ||
      !require(!planner.poseIsFree(grid, unload), "free reference cell is insufficient for an occupied footprint") ||
      !require(planner.poseIsFree(grid, pose(7.0, 3.0, 3.141592653589793)),
               "same location with different heading must use a different footprint")) return 1;

  map.data[30 * map.info.width + 83] = 0;
  for (unsigned row = 0; row < map.info.height; ++row) map.data[row * map.info.width + 50] = 100;
  if (!require(planner.buildStaticCostmap(map, grid, error), "split map must load") ||
      !require(planner.poseIsFree(grid, start) && planner.poseIsFree(grid, unload),
               "split map endpoints must remain free") ||
      !require(!planner.connects(grid, start, unload, 0.20),
               "free endpoints separated by wall must fail reachability")) return 1;
  std::cout << "PASS: outbound, return, occupied footprint, heading, disconnected route, continuous corridor\n";
}

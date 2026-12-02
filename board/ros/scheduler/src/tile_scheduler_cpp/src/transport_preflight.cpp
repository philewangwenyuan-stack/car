#include "tile_scheduler_cpp/scheduler_node.hpp"

#include <hybrid_astar_planner/pose_preflight.h>
#include <algorithm>
#include <cmath>
#include <map>
#include <set>
#include <tuple>

namespace tile_scheduler_cpp {
namespace {

geometry_msgs::PoseStamped toMapPose(const TaskPoint& point) {
  geometry_msgs::PoseStamped pose;
  pose.header.frame_id = "map";
  pose.pose.position.x = point.pose.x;
  pose.pose.position.y = point.pose.y;
  pose.pose.orientation.z = std::sin(point.pose.theta / 2.0);
  pose.pose.orientation.w = std::cos(point.pose.theta / 2.0);
  return pose;
}

}  // namespace

bool SchedulerNode::validateTransportRoutes(const TaskConfig& task, std::string& error) const {
  const auto deadline = ros::SteadyTime::now() + ros::WallDuration(8.0);
  hybrid_astar_planner::PosePreflight planner{ros::NodeHandle("/move_base")};
  std::map<std::string, costmap_2d::Costmap2D> grids;
  std::set<std::tuple<std::string, std::string, std::string, std::vector<std::string>>> verified_legs;

  const auto check_leg = [&](const std::string& from_id, const std::string& to_id,
                             const std::string& map_id, const std::vector<TaskPoint>& via_points) {
    std::string leg = "地图 " + map_id + "，路段 " + from_id;
    std::vector<std::string> via_ids;
    std::vector<geometry_msgs::PoseStamped> vias;
    for (const auto& via : via_points) {
      leg += " → " + via.id;
      via_ids.push_back(via.id);
      vias.push_back(toMapPose(via));
    }
    leg += " → " + to_id;
    if (ros::SteadyTime::now() >= deadline) {
      error = leg + "：路线预检超时";
      return false;
    }
    const auto key = std::make_tuple(map_id, from_id, to_id, via_ids);
    if (verified_legs.count(key)) return true;

    TaskPoint from, to;
    if (!task_points_.get(task.project_id, from_id, from) ||
        !task_points_.get(task.project_id, to_id, to) ||
        from.map_id != map_id || to.map_id != map_id || !from.enabled || !to.enabled) {
      error = leg + "：点位已变化或不可用";
      return false;
    }

    auto grid = grids.find(map_id);
    if (grid == grids.end()) {
      nav_msgs::OccupancyGrid saved;
      if (!map_service_.readSavedGrid(task.project_id, map_id, saved)) {
        error = leg + "：车辆缺少已保存的地图栅格，请先同步地图";
        return false;
      }
      auto& costmap = grids[map_id];
      if (!applyNavigationConstraints(task.project_id, map_id, saved, error) ||
          !planner.buildStaticCostmap(saved, costmap, error)) {
        error = leg + "：" + error;
        return false;
      }
      grid = grids.find(map_id);
    }

    const auto start = toMapPose(from);
    const auto goal = toMapPose(to);
    if (!planner.poseIsFree(grid->second, start)) {
      error = leg + "：起点按指定朝向放置车身时占用障碍、未知区域或超出路网";
      return false;
    }
    if (!planner.poseIsFree(grid->second, goal)) {
      error = leg + "：终点按指定朝向放置车身时占用障碍、未知区域或超出路网";
      return false;
    }
    const double remaining = (deadline - ros::SteadyTime::now()).toSec();
    if (remaining <= 0.0) {
      error = leg + "：路线预检超时";
      return false;
    }
    if (!planner.connects(grid->second, start, goal, remaining, vias)) {
      error = leg + "：在规划时限内未找到满足车身包络、转弯半径和点位朝向的路径";
      return false;
    }
    verified_legs.insert(key);
    return true;
  };

  const auto check_floor_route = [&](std::string from, const std::string& to,
                                    const std::string& map_id, const auto& waypoints, const auto& stops) {
    std::vector<TaskPoint> vias;
    for (const auto& id : waypoints) {
      TaskPoint waypoint;
      if (!task_points_.get(task.project_id, id, waypoint) || !waypoint.enabled || waypoint.type != "waypoint") {
        error = "路线点位已变化或不可用：" + id;
        return false;
      }
      if (waypoint.map_id != map_id) continue;
      if (std::find(stops.begin(), stops.end(), id) != stops.end()) {
        if (!check_leg(from, id, map_id, vias)) return false;
        from = id;
        vias.clear();
      } else {
        vias.push_back(waypoint);
      }
    }
    return check_leg(from, to, map_id, vias);
  };

  TaskPoint loading;
  if (!task_points_.get(task.project_id, task.loading_point_id, loading)) {
    error = "装货点已变化或不可用";
    return false;
  }
  for (const auto& delivery : task.unloading_targets) {
    TaskPoint unloading;
    if (!task_points_.get(task.project_id, delivery.point_id, unloading)) {
      error = "卸货点已变化或不可用：" + delivery.point_id;
      return false;
    }
    if (loading.map_id == unloading.map_id) {
      if (!check_floor_route(loading.id, unloading.id, loading.map_id, delivery.outbound_waypoint_ids,
                             delivery.outbound_stop_waypoint_ids) ||
          !check_floor_route(unloading.id, loading.id, loading.map_id, delivery.return_waypoint_ids,
                             delivery.return_stop_waypoint_ids)) {
        return false;
      }
      continue;
    }

    bool checked_pair = false;
    for (const auto& source : task.parking_points) {
      if (source.map_id != loading.map_id) continue;
      for (const auto& target : task.parking_points) {
        if (target.map_id != unloading.map_id) continue;
        if (elevator_.enabled() && !matchesElevatorPair(task, source, target)) continue;
        const std::string& source_arrival = source.exit_point_id.empty() ? source.point_id : source.exit_point_id;
        const std::string& target_arrival = target.exit_point_id.empty() ? target.point_id : target.exit_point_id;
        if (!check_floor_route(loading.id, source.point_id, loading.map_id, delivery.outbound_waypoint_ids,
                               delivery.outbound_stop_waypoint_ids) ||
            !check_floor_route(target_arrival, unloading.id, unloading.map_id, delivery.outbound_waypoint_ids,
                               delivery.outbound_stop_waypoint_ids) ||
            !check_floor_route(unloading.id, target.point_id, unloading.map_id, delivery.return_waypoint_ids,
                               delivery.return_stop_waypoint_ids) ||
            !check_floor_route(source_arrival, loading.id, loading.map_id, delivery.return_waypoint_ids,
                               delivery.return_stop_waypoint_ids)) {
          return false;
        }
        checked_pair = true;
        if (!elevator_.enabled()) break;
      }
      if (checked_pair && !elevator_.enabled()) break;
    }
    if (!checked_pair) {
      error = "没有可用于路线预检的跨层候梯点：" + loading.map_id + " → " + unloading.map_id;
      return false;
    }
  }
  error = "路线预检通过";
  return true;
}

}  // namespace tile_scheduler_cpp

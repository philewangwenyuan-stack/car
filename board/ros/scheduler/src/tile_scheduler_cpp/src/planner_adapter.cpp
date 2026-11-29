#include "tile_scheduler_cpp/planner_adapter.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

#include <tf2/LinearMath/Quaternion.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>

namespace tile_scheduler_cpp {

PlannerAdapter::PlannerAdapter(ros::NodeHandle& nh) {
  nh.param<double>("default_path_spacing", default_path_spacing_, 0.3);
}

PlannerAdapter::PlannerAdapter(double default_path_spacing)
    : default_path_spacing_(std::max(0.05, default_path_spacing)) {}

bool PlannerAdapter::plan(const nav_msgs::OccupancyGrid& grid,
                          const std::vector<Region>& regions,
                          const TaskConfig& task,
                          const RobotStatus& robot,
                          PlannedPath& out) {
  if (regions.empty() && !task.has_start_pose && !task.has_end_pose) {
    ROS_WARN("Path planning skipped: no work regions or task points");
    return false;
  }

  out.points.clear();
  out.task_id = task.task_id;
  out.project_id = task.project_id;
  out.map_id = task.map_id;
  out.stamp = ros::Time::now();
  out.version += 1;

  geometry_msgs::PoseStamped cursor;
  bool has_cursor = false;
  if (robot.has_pose) {
    cursor = pose2DToStamped(robot.pose, grid.header.frame_id.empty() ? "map" : grid.header.frame_id);
    has_cursor = true;
  }

  if (task.has_start_pose) {
    const auto start = pose2DToStamped(task.start_pose, grid.header.frame_id.empty() ? "map" : grid.header.frame_id);
    if (has_cursor) {
      auto connector = connect(cursor, start, default_path_spacing_);
      out.points.insert(out.points.end(), connector.begin(), connector.end());
    } else {
      out.points.push_back(start);
    }
    cursor = start;
    has_cursor = true;
  }

  for (std::size_t i = 0; i < regions.size(); ++i) {
    const Region& region = regions[i];
    const int repeat = repeatForRegion(task, i);
    auto forward = planRegion(grid, region, region.direction.empty() ? "x" : region.direction);
    if (forward.empty()) {
      ROS_WARN_STREAM("Region planning failed: region_id=" << region.id);
      continue;
    }

    for (int lap = 0; lap < repeat; ++lap) {
      std::vector<geometry_msgs::PoseStamped> lap_path = forward;
      if (lap % 2 == 1) {
        std::reverse(lap_path.begin(), lap_path.end());
      }

      if (has_cursor && !lap_path.empty()) {
        auto connector = connect(cursor, lap_path.front(), default_path_spacing_);
        out.points.insert(out.points.end(), connector.begin(), connector.end());
      }
      out.points.insert(out.points.end(), lap_path.begin(), lap_path.end());
      if (!out.points.empty()) {
        cursor = out.points.back();
        has_cursor = true;
      }
    }
  }

  if (task.has_end_pose) {
    const auto end = pose2DToStamped(task.end_pose, grid.header.frame_id.empty() ? "map" : grid.header.frame_id);
    if (has_cursor) {
      auto connector = connect(cursor, end, default_path_spacing_);
      out.points.insert(out.points.end(), connector.begin(), connector.end());
    } else {
      out.points.push_back(end);
    }
  }

  return !out.points.empty();
}

std::vector<geometry_msgs::PoseStamped> PlannerAdapter::planRegion(const nav_msgs::OccupancyGrid& grid,
                                                                    const Region& region,
                                                                    const std::string& direction) const {
  std::vector<geometry_msgs::PoseStamped> path;
  if (region.polygon.empty()) {
    return path;
  }

  double min_x = std::numeric_limits<double>::infinity();
  double min_y = std::numeric_limits<double>::infinity();
  double max_x = -std::numeric_limits<double>::infinity();
  double max_y = -std::numeric_limits<double>::infinity();
  for (const auto& p : region.polygon) {
    min_x = std::min(min_x, p.x);
    min_y = std::min(min_y, p.y);
    max_x = std::max(max_x, p.x);
    max_y = std::max(max_y, p.y);
  }

  const std::string frame = grid.header.frame_id.empty() ? "map" : grid.header.frame_id;
  const bool along_x = direction != "y";
  const double step = std::max(0.05, default_path_spacing_);
  bool reverse = false;

  if (along_x) {
    for (double y = min_y; y <= max_y + 1e-6; y += step) {
      geometry_msgs::Pose2D a;
      geometry_msgs::Pose2D b;
      a.x = reverse ? max_x : min_x;
      b.x = reverse ? min_x : max_x;
      a.y = b.y = y;
      path.push_back(pose2DToStamped(a, frame));
      path.push_back(pose2DToStamped(b, frame));
      reverse = !reverse;
    }
  } else {
    for (double x = min_x; x <= max_x + 1e-6; x += step) {
      geometry_msgs::Pose2D a;
      geometry_msgs::Pose2D b;
      a.y = reverse ? max_y : min_y;
      b.y = reverse ? min_y : max_y;
      a.x = b.x = x;
      path.push_back(pose2DToStamped(a, frame));
      path.push_back(pose2DToStamped(b, frame));
      reverse = !reverse;
    }
  }
  return path;
}

std::vector<geometry_msgs::PoseStamped> PlannerAdapter::connect(const geometry_msgs::PoseStamped& from,
                                                                const geometry_msgs::PoseStamped& to,
                                                                double spacing_m) const {
  std::vector<geometry_msgs::PoseStamped> path;
  const double dx = to.pose.position.x - from.pose.position.x;
  const double dy = to.pose.position.y - from.pose.position.y;
  const double dist = std::hypot(dx, dy);
  const int steps = std::max(1, static_cast<int>(std::ceil(dist / std::max(0.05, spacing_m))));
  for (int i = 1; i <= steps; ++i) {
    geometry_msgs::PoseStamped p = to;
    const double t = static_cast<double>(i) / static_cast<double>(steps);
    p.pose.position.x = from.pose.position.x + dx * t;
    p.pose.position.y = from.pose.position.y + dy * t;
    path.push_back(p);
  }
  return path;
}

geometry_msgs::PoseStamped PlannerAdapter::pose2DToStamped(const geometry_msgs::Pose2D& pose,
                                                           const std::string& frame_id) const {
  geometry_msgs::PoseStamped stamped;
  stamped.header.frame_id = frame_id;
  stamped.header.stamp = ros::Time::now();
  stamped.pose.position.x = pose.x;
  stamped.pose.position.y = pose.y;
  tf2::Quaternion orientation;
  orientation.setRPY(0.0, 0.0, pose.theta);
  stamped.pose.orientation = tf2::toMsg(orientation);
  return stamped;
}

int PlannerAdapter::repeatForRegion(const TaskConfig& task, std::size_t index) const {
  if (index < task.repeats.size() && task.repeats[index] > 0) {
    return task.repeats[index];
  }
  return 1;
}

}  // namespace tile_scheduler_cpp

#pragma once

#include <geometry_msgs/PoseStamped.h>
#include <vector>

namespace nav_core {

class WaypointPlanner {
public:
  virtual ~WaypointPlanner() = default;
  virtual bool makeWaypointPlan(const geometry_msgs::PoseStamped& start,
                                const std::vector<geometry_msgs::PoseStamped>& vias,
                                const geometry_msgs::PoseStamped& goal,
                                std::vector<geometry_msgs::PoseStamped>& plan,
                                bool prefer_maneuver) = 0;
};

}  // namespace nav_core

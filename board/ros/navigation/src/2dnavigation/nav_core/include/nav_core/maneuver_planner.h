#ifndef NAV_CORE_MANEUVER_PLANNER_H_
#define NAV_CORE_MANEUVER_PLANNER_H_

#include <geometry_msgs/PoseStamped.h>
#include <vector>

namespace nav_core {
// Optional capability for a bounded, collision-checked carlike replan.
class ManeuverPlanner {
public:
  virtual ~ManeuverPlanner() = default;
  virtual bool makeManeuverPlan(const geometry_msgs::PoseStamped& start,
                                const geometry_msgs::PoseStamped& goal,
                                std::vector<geometry_msgs::PoseStamped>& plan) = 0;
  virtual bool makeDockingPlan(const geometry_msgs::PoseStamped& start,
                               const geometry_msgs::PoseStamped& goal,
                               std::vector<geometry_msgs::PoseStamped>& plan) = 0;
};

// An optional local controller can constrain its optimization to the selected gear.
class ManeuverController {
public:
  virtual ~ManeuverController() = default;
  virtual bool setManeuverDirection(int direction, bool intermediate_stop) = 0;
};
}  // namespace nav_core
#endif

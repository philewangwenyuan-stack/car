#include "tile_scheduler_cpp/task_manager.hpp"
#include <stdexcept>
void require(bool value) { if (!value) throw std::runtime_error("heading goal assertion failed"); }
#include <cmath>
#include <limits>
using namespace tile_scheduler_cpp;
int main(int argc, char** argv) {
  ros::init(argc, argv, "heading_goal_check");
  ros::NodeHandle nh("~");
  nh.setParam("path_goal_settle_sec", 0.4);
  TaskManager manager(nh);
  PlannedPath path;
  geometry_msgs::PoseStamped goal;
  goal.pose.orientation.z=std::sin(3.12/2); goal.pose.orientation.w=std::cos(3.12/2);
  path.points.push_back(goal);
  RobotStatus robot;
  robot.has_pose=true; robot.radar_localization_ready=true;
  robot.chassis_connected=true; robot.chassis.valid=true;
  manager.start(path); ros::Time::setNow(ros::Time(10));
  manager.tick(robot); require(manager.state()==SchedulerState::Running); // correct xy, wrong heading
  robot.pose.theta=-3.12; robot.chassis.left_wheel_speed_mps=.1;
  manager.tick(robot); require(manager.state()==SchedulerState::Running); // wrapped heading good, still moving
  robot.chassis.left_wheel_speed_mps=0; robot.chassis.valid=false;
  manager.tick(robot); require(manager.state()==SchedulerState::Running); // missing feedback is not stopped
  robot.chassis.valid=true; robot.stamp=ros::Time::now(); manager.tick(robot);
  ros::Time::setNow(ros::Time().fromSec(10.2));manager.tick(robot);require(manager.state()==SchedulerState::Running);
  robot.pose.theta=0; manager.tick(robot); // settling must reset if yaw moves out of tolerance
  robot.pose.theta=-3.12; ros::Time::setNow(ros::Time().fromSec(10.5)); manager.tick(robot);
  ros::Time::setNow(ros::Time(11));robot.stamp=ros::Time::now();manager.tick(robot);require(manager.state()==SchedulerState::Completed);
  manager.start(path); robot.pose.theta=std::numeric_limits<double>::quiet_NaN();manager.tick(robot);
  require(manager.state()==SchedulerState::Running);
  manager.start(path, true);
  robot.pose.theta=0; robot.pose.x=.25; robot.chassis.left_wheel_speed_mps=.1;
  manager.tick(robot); require(manager.state()==SchedulerState::Completed);
  manager.start(path, true); robot.pose.x=6.8;
  require(!manager.tick(robot));
  ros::Time::setNow(ros::Time(42)); require(manager.tick(robot));
  require(manager.state()==SchedulerState::Running); // stalled, never advanced
  require(!manager.tick(robot)); // full interval before another notification
  auto via = goal;
  via.pose.position.x = 2;
  path.continuous_waypoints = true;
  path.points.insert(path.points.begin(), via);
  manager.start(path);
  robot.pose.x = 2.25;
  manager.tick(robot);
  require(manager.currentGoalIndex() == 1 && manager.state() == SchedulerState::Running);
  robot.pose.x = 0;
  manager.tick(robot);
  require(manager.state() == SchedulerState::Running); // final pose still requires yaw and both wheels to stop
  path.continuous_waypoints = false;
  path.points = {via};
  manager.start(path);
  robot.pose.x = 2;
  manager.tick(robot);
  require(manager.currentGoalIndex() == 0 && manager.state() == SchedulerState::Running);
  ROS_INFO("Heading completion checks passed: xy-only rejection, wrapped yaw, wheel stop, feedback, settling, invalid pose");

  TaskConfig task;
  task.project_id = "project";
  task.task_id = "task";
  manager.setTaskConfig(task);
  manager.pauseFor(OperationState::Loading, "");
  const auto loading = manager.runtimeStatus().continue_token;
  require(!loading.empty());
  require(!manager.claimContinue("other", "task", loading));
  require(manager.claimContinue("project", "task", loading));
  require(!manager.claimContinue("project", "task", loading));
  manager.resumeRunning(OperationState::Transporting);
  require(manager.runtimeStatus().continue_token.empty());
  manager.pauseFor(OperationState::Unloading, "");
  const auto unloading = manager.runtimeStatus().continue_token;
  require(!manager.claimContinue("project", "task", loading));
  require(manager.claimContinue("project", "task", unloading));
  manager.pauseFor(OperationState::Loading, "");
  const auto next_loading = manager.runtimeStatus().continue_token;
  require(!manager.claimContinue("project", "task", loading));
  TaskManager restarted(nh);
  restarted.setTaskConfig(task);
  restarted.pauseFor(OperationState::Loading, "");
  require(!restarted.claimContinue("project", "task", next_loading));
  ROS_INFO("Task continuation checks passed: identity, duplicate, unload stage, repeated stage and restart");
}

#pragma once

#include "tile_scheduler_cpp/chassis_controller.hpp"

#include <geometry_msgs/Pose2D.h>
#include <tf2_ros/transform_broadcaster.h>

namespace tile_scheduler_cpp {

class WheelOdometry {
public:
  WheelOdometry(ros::NodeHandle& nh, const ChassisController& chassis);

private:
  void update(const ros::TimerEvent&);

  const ChassisController& chassis_;
  geometry_msgs::Pose2D pose_;
  ros::Time last_update_;
  double track_m_{0.8};
  double feedback_timeout_sec_{0.5};
  ros::Publisher odometry_pub_;
  tf2_ros::TransformBroadcaster tf_broadcaster_;
  ros::Timer timer_;
};

}  // namespace tile_scheduler_cpp

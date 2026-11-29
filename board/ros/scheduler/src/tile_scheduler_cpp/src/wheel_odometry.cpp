#include "tile_scheduler_cpp/wheel_odometry.hpp"

#include <geometry_msgs/TransformStamped.h>
#include <nav_msgs/Odometry.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>

#include <cmath>
#include <stdexcept>

namespace tile_scheduler_cpp {

WheelOdometry::WheelOdometry(ros::NodeHandle& nh, const ChassisController& chassis)
    : chassis_(chassis) {
  if (!nh.param("continuous_odom_tf", false)) return;
  nh.param("wheel_odometry_track_m", track_m_, track_m_);
  nh.param("wheel_odometry_feedback_timeout_sec", feedback_timeout_sec_, feedback_timeout_sec_);
  if (!std::isfinite(track_m_) || track_m_ <= 0.0 ||
      !std::isfinite(feedback_timeout_sec_) || feedback_timeout_sec_ <= 0.0) {
    throw std::invalid_argument("Wheel odometry requires a positive track and feedback timeout");
  }
  odometry_pub_ = nh.advertise<nav_msgs::Odometry>("/odom", 10);
  timer_ = nh.createTimer(ros::Duration(1.0 / 30.0), &WheelOdometry::update, this);
}

void WheelOdometry::update(const ros::TimerEvent&) {
  const auto now = ros::Time::now();
  const auto telemetry = chassis_.latestTelemetry();
  const double age = (now - telemetry.stamp).toSec();
  if (!chassis_.connected() || !telemetry.valid || !telemetry.right_wheel_speed_valid ||
      telemetry.stamp.isZero() || age < 0.0 || age > feedback_timeout_sec_ ||
      telemetry.left_wheel_fault || telemetry.right_wheel_fault) {
    last_update_ = ros::Time();
    ROS_WARN_THROTTLE(5.0, "Wheel odometry is waiting for fresh feedback from both rear wheels");
    return;
  }

  const double left = telemetry.left_wheel_speed_mps;
  const double right = telemetry.right_wheel_speed_mps;
  const double speed = (left + right) * 0.5;
  const double yaw_rate = (right - left) / track_m_;
  const double dt = (now - last_update_).toSec();
  if (!last_update_.isZero() && dt > 0.0 && dt <= feedback_timeout_sec_) {
    const double turn = yaw_rate * dt;
    const double half_turn = turn * 0.5;
    const double chord = speed * dt *
        (std::abs(half_turn) < 1e-6 ? 1.0 : std::sin(half_turn) / half_turn);
    pose_.x += chord * std::cos(pose_.theta + half_turn);
    pose_.y += chord * std::sin(pose_.theta + half_turn);
    pose_.theta = std::atan2(std::sin(pose_.theta + turn), std::cos(pose_.theta + turn));
  }
  last_update_ = now;

  nav_msgs::Odometry odometry;
  odometry.header.frame_id = "odom";
  odometry.header.stamp = now;
  odometry.child_frame_id = "base_link";
  odometry.pose.pose.position.x = pose_.x;
  odometry.pose.pose.position.y = pose_.y;
  tf2::Quaternion orientation;
  orientation.setRPY(0.0, 0.0, pose_.theta);
  odometry.pose.pose.orientation = tf2::toMsg(orientation);
  odometry.twist.twist.linear.x = speed;
  odometry.twist.twist.angular.z = yaw_rate;
  // Feedback is used for control velocity and TF, not as a calibrated covariance estimate.
  for (unsigned int i = 0; i < 6; ++i) {
    odometry.pose.covariance[i * 7] = 1e3;
    odometry.twist.covariance[i * 7] = 1e3;
  }

  geometry_msgs::TransformStamped transform;
  transform.header = odometry.header;
  transform.child_frame_id = odometry.child_frame_id;
  transform.transform.translation.x = pose_.x;
  transform.transform.translation.y = pose_.y;
  transform.transform.rotation = odometry.pose.pose.orientation;
  tf_broadcaster_.sendTransform(transform);
  odometry_pub_.publish(odometry);
}

}  // namespace tile_scheduler_cpp

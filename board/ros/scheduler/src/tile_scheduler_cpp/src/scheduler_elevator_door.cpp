#include "tile_scheduler_cpp/scheduler_node.hpp"

#include <XmlRpcValue.h>
#include <tf2/utils.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>

#include <algorithm>
#include <cmath>

namespace tile_scheduler_cpp {
namespace {
constexpr double kScanTimeout = 0.50;
constexpr double kThresholdMargin = 0.08;
constexpr double kGeometryAllowance = 0.04;
constexpr double kPi = 3.14159265358979323846;

bool fresh(const ros::Time& stamp) {
  const double age = (ros::Time::now() - stamp).toSec();
  return !stamp.isZero() && age >= 0.0 && age <= kScanTimeout;
}

bool matches(XmlRpc::XmlRpcValue& entry, const char* field, const std::string& expected) {
  return entry.hasMember(field) && entry[field].getType() == XmlRpc::XmlRpcValue::TypeString &&
      static_cast<std::string>(entry[field]) == expected;
}

bool number(XmlRpc::XmlRpcValue& entry, const char* field, double& value) {
  if (!entry.hasMember(field)) return false;
  auto& field_value = entry[field];
  if (field_value.getType() == XmlRpc::XmlRpcValue::TypeDouble) value = static_cast<double>(field_value);
  else if (field_value.getType() == XmlRpc::XmlRpcValue::TypeInt) value = static_cast<int>(field_value);
  else return false;
  return std::isfinite(value);
}
}  // namespace

sensor_msgs::LaserScan::ConstPtr SchedulerNode::recentElevatorDoorScan(const ros::Time& after) {
  std::lock_guard<std::mutex> lock(elevator_door_mutex_);
  for (auto scan = elevator_door_scans_.rbegin(); scan != elevator_door_scans_.rend(); ++scan) {
    const auto& header = (*scan)->header;
    if (header.stamp <= after) break;
    if (fresh(header.stamp) && !header.frame_id.empty() &&
        tf_buffer_.canTransform("map", header.frame_id, header.stamp)) return *scan;
  }
  return {};
}

bool SchedulerNode::observeElevatorDoor(const sensor_msgs::LaserScan::ConstPtr& scan,
                                        const DoorGeometry& nominal, DoorGeometry& door,
                                        std::string& error) {
  if (!scan || !fresh(scan->header.stamp) || !std::isfinite(scan->angle_min) ||
      !std::isfinite(scan->angle_increment) || scan->angle_increment <= 0.0 ||
      !std::isfinite(scan->range_min) || !std::isfinite(scan->range_max) ||
      scan->range_min < 0.0 || scan->range_min >= scan->range_max) {
    error = "elevator door scan invalid or stale";
    return false;
  }
  std::vector<DoorPoint> points;
  try {
    tf2::Transform laser_to_map;
    tf2::fromMsg(tf_buffer_.lookupTransform("map", scan->header.frame_id, scan->header.stamp).transform,
                 laser_to_map);
    for (std::size_t i = 0; i < scan->ranges.size(); ++i) {
      const double range = scan->ranges[i];
      if (!std::isfinite(range) || range < scan->range_min || range > scan->range_max) continue;
      const double angle = scan->angle_min + i * scan->angle_increment;
      const auto point = laser_to_map * tf2::Vector3(range * std::cos(angle), range * std::sin(angle), 0);
      points.push_back({point.x(), point.y()});
    }
  } catch (const tf2::TransformException&) {
    error = "elevator door scan transform unavailable";
    return false;
  }
  return detectElevatorDoor(points, nominal, door, error);
}

bool SchedulerNode::elevatorDoorPassageAtVehicle(const DoorGeometry& door, DoorPassage& passage,
                                                 std::string& error) {
  try {
    const auto pose = tf_buffer_.lookupTransform("map", "base_link", ros::Time(0));
    const auto& translation = pose.transform.translation;
    const double yaw = tf2::getYaw(pose.transform.rotation);
    if (fresh(pose.header.stamp) && std::isfinite(translation.x) &&
        std::isfinite(translation.y) && std::isfinite(yaw)) {
      passage = elevatorDoorPassage(door, {translation.x, translation.y}, yaw);
      return true;
    }
  } catch (const tf2::TransformException&) {}
  error = "elevator docking pose unavailable or stale";
  return false;
}

bool SchedulerNode::prepareElevatorDoorEntry(const TaskConfig& task, const ParkingPointBinding& binding,
                                             ElevatorMotionGoal& goal, std::string& error) {
  const auto opened_at = ros::Time::now();
  XmlRpc::XmlRpcValue configured_doors;
  DoorGeometry nominal;
  int match_count = 0;
  if (pnh_.getParam("elevator_doors", configured_doors) &&
      configured_doors.getType() == XmlRpc::XmlRpcValue::TypeArray) {
    for (int i = 0; i < configured_doors.size(); ++i) {
      auto& entry = configured_doors[i];
      if (entry.getType() != XmlRpc::XmlRpcValue::TypeStruct ||
          !matches(entry, "project_id", task.project_id) || !matches(entry, "map_id", binding.map_id) ||
          !matches(entry, "parking_point_id", binding.point_id)) continue;
      if (!number(entry, "x", nominal.center.x) || !number(entry, "y", nominal.center.y) ||
          !number(entry, "yaw", nominal.yaw) || !number(entry, "width", nominal.width)) {
        error = "invalid elevator door calibration";
        return false;
      }
      ++match_count;
    }
  }
  if (match_count != 1 || !std::isfinite(elevator_door_min_clearance_m_) ||
      elevator_door_min_clearance_m_ < kGeometryAllowance ||
      elevatorDoorPassage(nominal, nominal.center, nominal.yaw).projected_side_clearance <
          elevator_door_min_clearance_m_) {
    error = "elevator door calibration missing, ambiguous or too narrow for the configured margin";
    return false;
  }
  if (!goal.configured || goal.frame_id != "map") {
    error = "elevator door guidance requires a calibrated cabin parking goal in map";
    return false;
  }
  const auto cabin = doorLocalPoint(nominal, {goal.pose.x, goal.pose.y});
  const double relative_yaw = std::remainder(goal.pose.theta - nominal.yaw, 2 * kPi);
  const bool reverse = std::abs(relative_yaw) > kPi / 2;
  const DoorPoint cabin_center{nominal.center.x + cabin.x * std::cos(nominal.yaw),
                             nominal.center.y + cabin.x * std::sin(nominal.yaw)};
  const double cabin_yaw = nominal.yaw + (reverse ? kPi : 0.0);
  if (!std::isfinite(cabin.x) || !std::isfinite(cabin.y) || !std::isfinite(relative_yaw) ||
      std::abs(cabin.y) > 0.20 || std::min(std::abs(relative_yaw), kPi - std::abs(relative_yaw)) > 0.20 ||
      elevatorDoorPassage(nominal, cabin_center, cabin_yaw).rear_clearance < kThresholdMargin) {
    error = "calibrated cabin parking goal is not aligned or does not clear the doorway";
    return false;
  }
  {
    std::lock_guard<std::mutex> lock(elevator_door_mutex_);
    elevator_door_monitoring_ = false;
  }
  auto examined = opened_at;
  DoorGeometry reference;
  int stable_frames = 0;
  const auto deadline = ros::WallTime::now() + ros::WallDuration(4.0);
  error = "waiting for fresh elevator door scan";
  while (ros::ok() && !elevator_cancel_.load() && ros::WallTime::now() < deadline) {
    const auto scan = recentElevatorDoorScan(examined);
    if (!scan) {
      ros::WallDuration(0.02).sleep();
      continue;
    }
    const bool consecutive = (scan->header.stamp - examined).toSec() <= 0.25;
    examined = scan->header.stamp;
    DoorGeometry observed;
    if (!observeElevatorDoor(scan, nominal, observed, error)) {
      stable_frames = 0;
      continue;
    }
    if (!consecutive || stable_frames == 0 || !sameElevatorDoor(reference, observed)) {
      reference = observed;
      stable_frames = 1;
      error = "waiting for consistent observations of both elevator jambs";
      continue;
    }
    if (++stable_frames < 3) continue;
    reference.width = std::min({reference.width, observed.width, nominal.width});
    DoorPassage passage{};
    if (!elevatorDoorPassageAtVehicle(reference, passage, error)) return false;
    if (passage.front_extent >= -kGeometryAllowance ||
        passage.projected_side_clearance < elevator_door_min_clearance_m_) {
      error = "outside elevator alignment or side clearance insufficient for a single-direction entry";
      return false;
    }
    goal.pose.x = reference.center.x + cabin.x * std::cos(reference.yaw);
    goal.pose.y = reference.center.y + cabin.x * std::sin(reference.yaw);
    goal.pose.theta = std::remainder(reference.yaw + (reverse ? kPi : 0.0), 2 * kPi);
    if (!fresh(examined) || elevator_cancel_.load() || emergency_stop_active_.load()) {
      error = "elevator door observation expired or entry cancelled";
      return false;
    }
    std::lock_guard<std::mutex> lock(elevator_door_mutex_);
    elevator_door_reference_ = reference;
    elevator_door_calibration_ = nominal;
    elevator_door_last_accepted_ = examined;
    elevator_door_monitoring_ = true;
    elevator_door_cleared_ = false;
    ROS_INFO_STREAM("Elevator doorway verified: width=" << reference.width
                    << " projected_side_clearance=" << passage.projected_side_clearance);
    return true;
  }
  if (elevator_cancel_.load()) error = "elevator door alignment cancelled";
  return false;
}

bool SchedulerNode::checkElevatorDoorEntry(bool require_full_clearance, std::string& error) {
  DoorGeometry reference, nominal;
  ros::Time accepted;
  bool cleared;
  {
    std::lock_guard<std::mutex> lock(elevator_door_mutex_);
    if (!elevator_door_monitoring_) {
      error = "elevator door guidance was not acquired";
      return false;
    }
    reference = elevator_door_reference_;
    nominal = elevator_door_calibration_;
    accepted = elevator_door_last_accepted_;
    cleared = elevator_door_cleared_;
  }
  DoorPassage passage{};
  if (!elevatorDoorPassageAtVehicle(reference, passage, error)) return false;
  if (passage.rear_clearance >= kThresholdMargin && cleared) return true;
  if (require_full_clearance) {
    error = "vehicle has not fully cleared the elevator threshold";
    return false;
  }
  const auto scan = recentElevatorDoorScan(accepted);
  if (scan) {
    DoorGeometry observed;
    if (!observeElevatorDoor(scan, nominal, observed, error)) return false;
    if (!sameElevatorDoor(reference, observed)) {
      error = "elevator doorway moved or no longer agrees with the verified entry";
      return false;
    }
    observed.width = std::min(observed.width, reference.width);
    DoorPassage observed_passage{};
    if (!elevatorDoorPassageAtVehicle(observed, observed_passage, error)) return false;
    passage.projected_side_clearance =
        std::min(passage.projected_side_clearance, observed_passage.projected_side_clearance);
    passage.rear_clearance = std::min(passage.rear_clearance, observed_passage.rear_clearance);
    accepted = scan->header.stamp;
    std::lock_guard<std::mutex> lock(elevator_door_mutex_);
    elevator_door_last_accepted_ = accepted;
  }
  if (!fresh(accepted)) {
    error = "elevator doorway observation lost before vehicle fully cleared threshold";
    return false;
  }
  if (passage.rear_clearance >= kThresholdMargin) {
    std::lock_guard<std::mutex> lock(elevator_door_mutex_);
    elevator_door_cleared_ = true;
    return true;
  }
  if (passage.projected_side_clearance < elevator_door_min_clearance_m_) {
    error = "elevator doorway side clearance fell below entry margin";
    return false;
  }
  return true;
}
}  // namespace tile_scheduler_cpp

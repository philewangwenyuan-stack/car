#include "tile_scheduler_cpp/elevator_door.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>

namespace tile_scheduler_cpp {
namespace {
constexpr double kPi = 3.14159265358979323846;
constexpr double kPlaneWindow = 0.18;
constexpr double kEdgeWindow = 0.16;
constexpr double kWallSupport = 0.32;
constexpr double kSupportBin = 0.04;
constexpr double kFront = 1.57;
constexpr double kRear = -0.65;
constexpr double kHalfWidth = 0.555;

double median(std::vector<double>& values) {
  auto middle = values.begin() + values.size() / 2;
  std::nth_element(values.begin(), middle, values.end());
  return *middle;
}

// Find the inner end of a supported jamb run, ignoring isolated returns.
bool findEdge(const std::vector<DoorPoint>& points, double half_width, double side,
              DoorPoint& edge) {
  std::array<std::vector<DoorPoint>, 12> bins;
  for (const auto& point : points) {
    const double offset = side * point.y - half_width;
    if (std::abs(point.x) > kPlaneWindow || offset < -kEdgeWindow || offset >= kWallSupport) continue;
    const auto index = static_cast<std::size_t>((offset + kEdgeWindow) / kSupportBin);
    if (index < bins.size()) bins[index].push_back(point);
  }
  for (std::size_t i = 0; i < bins.size() / 2; ++i) {
    if (bins[i].size() < 2 || bins[i + 1].empty() || bins[i + 2].empty()) continue;
    std::vector<double> depth;
    double inner = std::numeric_limits<double>::infinity();
    for (const auto& point : bins[i]) {
      inner = std::min(inner, side * point.y);
      depth.push_back(point.x);
    }
    const double plane = median(depth);
    for (const auto& point : bins[i + 1]) depth.push_back(point.x);
    for (const auto& point : bins[i + 2]) depth.push_back(point.x);
    if (std::abs(median(depth) - plane) > 0.05) continue;
    edge = {plane, side * inner};
    return true;
  }
  return false;
}
}  // namespace

DoorPoint doorLocalPoint(const DoorGeometry& door, DoorPoint point) {
  const double x = point.x - door.center.x;
  const double y = point.y - door.center.y;
  const double c = std::cos(door.yaw), s = std::sin(door.yaw);
  return {c * x + s * y, -s * x + c * y};
}

bool detectElevatorDoor(const std::vector<DoorPoint>& scan, const DoorGeometry& nominal,
                        DoorGeometry& door, std::string& error) {
  std::vector<DoorPoint> points;
  for (const auto& point : scan) {
    if (std::isfinite(point.x) && std::isfinite(point.y)) points.push_back(doorLocalPoint(nominal, point));
  }
  DoorPoint left{}, right{};
  if (!findEdge(points, nominal.width / 2, 1.0, left) ||
      !findEdge(points, nominal.width / 2, -1.0, right)) {
    error = "both elevator door jambs must be visible";
    return false;
  }
  const double x = (left.x + right.x) / 2;
  const double y = (left.y + right.y) / 2;
  const double c = std::cos(nominal.yaw), s = std::sin(nominal.yaw);
  door = {{nominal.center.x + c * x - s * y, nominal.center.y + s * x + c * y},
          nominal.yaw - std::atan2(left.x - right.x, left.y - right.y),
          std::hypot(left.x - right.x, left.y - right.y)};
  if (std::hypot(x, y) > 0.16 || std::abs(door.width - nominal.width) > 0.14 ||
      std::abs(std::remainder(door.yaw - nominal.yaw, 2 * kPi)) > 0.12) {
    error = "observed elevator doorway disagrees with calibration";
    return false;
  }
  for (const auto& point : scan) {
    const auto local = doorLocalPoint(door, point);
    if (std::abs(local.x) < 0.22 && std::abs(local.y) < door.width / 2 - 0.05) {
      error = "elevator doorway is obstructed";
      return false;
    }
  }
  return true;
}

bool sameElevatorDoor(const DoorGeometry& reference, const DoorGeometry& observed) {
  return std::hypot(reference.center.x - observed.center.x, reference.center.y - observed.center.y) <= 0.06 &&
      std::abs(std::remainder(reference.yaw - observed.yaw, 2 * kPi)) <= 0.045 &&
      std::abs(reference.width - observed.width) <= 0.06;
}

DoorPassage elevatorDoorPassage(const DoorGeometry& door, DoorPoint rear_axle, double vehicle_yaw) {
  const auto axle = doorLocalPoint(door, rear_axle);
  const double yaw = vehicle_yaw - door.yaw;
  const double c = std::cos(yaw), s = std::sin(yaw);
  DoorPassage result{std::numeric_limits<double>::infinity(),
                     -std::numeric_limits<double>::infinity(),
                     -std::numeric_limits<double>::infinity()};
  for (const double x : {kRear, kFront}) {
    for (const double y : {-kHalfWidth, kHalfWidth}) {
      const double longitudinal = axle.x + c * x - s * y;
      result.rear_clearance = std::min(result.rear_clearance, longitudinal);
      result.front_extent = std::max(result.front_extent, longitudinal);
    }
  }
  // Project every corner to the threshold along the current driving line.
  // Include the portion already at the threshold when evaluating a crossing.
  if (std::abs(c) >= std::cos(0.20)) {
    result.projected_side_clearance = door.width / 2 - std::abs(axle.y - axle.x * s / c) -
        kHalfWidth / std::abs(c);
    double outermost = 0.0;
    for (const double x : {kRear, kFront}) {
      for (const double y : {-kHalfWidth, kHalfWidth}) {
        outermost = std::max(outermost, std::abs(axle.y + s * x + c * y));
      }
    }
    result.projected_side_clearance = std::min(result.projected_side_clearance, door.width / 2 - outermost);
  }
  return result;
}
}  // namespace tile_scheduler_cpp

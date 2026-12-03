#include "tile_scheduler_cpp/elevator_door.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>

using namespace tile_scheduler_cpp;

namespace {
constexpr double kPi = 3.14159265358979323846;

void require(bool condition, const char* message) {
  if (condition) return;
  std::cerr << message << '\n';
  std::exit(1);
}

DoorPoint toMap(const DoorGeometry& door, DoorPoint local) {
  const double c = std::cos(door.yaw), s = std::sin(door.yaw);
  return {door.center.x + c * local.x - s * local.y, door.center.y + s * local.x + c * local.y};
}

std::vector<DoorPoint> jambReturns(const DoorGeometry& actual, bool right_visible = true) {
  std::vector<DoorPoint> points;
  for (const double side : {-1.0, 1.0}) {
    if (side < 0.0 && !right_visible) continue;
    for (int i = 0; i < 27; ++i) {
      const double noise = (i % 3 - 1) * 0.003;
      points.push_back(toMap(actual, {noise, side * (actual.width / 2 + i * 0.008)}));
    }
  }
  return points;
}

std::vector<DoorPoint> scanDoor(const DoorGeometry& door, DoorPoint laser, double half_fov) {
  constexpr double angle_increment = kPi / 720.0;
  std::vector<DoorPoint> points;
  for (double angle = -half_fov; angle < half_fov; angle += angle_increment) {
    const double range = -laser.x / std::cos(angle);
    const double y = laser.y + range * std::sin(angle);
    if (range >= 0.20 && range < 10.0 && std::abs(y) >= door.width / 2) {
      points.push_back(toMap(door, {0.0, y}));
    }
  }
  return points;
}
}  // namespace

int main() {
  const DoorGeometry nominal{{12.0, -3.0}, 1.6, 1.50};
  const DoorGeometry actual{toMap(nominal, {0.05, -0.035}), nominal.yaw + 0.055, 1.46};
  DoorGeometry measured;
  std::string error;
  auto points = jambReturns(actual);
  const auto good_fit = detectElevatorDoor(points, nominal, measured, error);
  require(good_fit, "both rotated jambs must produce a doorway");
  require(sameElevatorDoor(measured, actual), "estimated center, yaw and width must match the doorway");
  require(!detectElevatorDoor(jambReturns(actual, false), nominal, measured, error),
          "one jamb cannot release entry");
  points.push_back(toMap(actual, {0.08, 0.15}));
  require(!detectElevatorDoor(points, nominal, measured, error), "an obstruction in the opening blocks entry");
  DoorGeometry other = actual;
  other.center = toMap(actual, {0.40, 0.0});
  require(!detectElevatorDoor(jambReturns(other), nominal, measured, error),
          "a different door plane must not be selected");
  other = actual;
  other.center = toMap(actual, {0.0, 0.09});
  require(!sameElevatorDoor(actual, other), "door geometry changed during entry");
  require(detectElevatorDoor(scanDoor(actual, {-0.66, 0.03}, kPi), nominal, measured, error),
          "the forward-mounted laser first sees the jambs from outside");
  require(detectElevatorDoor(scanDoor(actual, {1.8, 0.02}, kPi), nominal, measured, error),
          "an unobstructed 360 degree scan can observe behind the laser while crossing");
  require(!detectElevatorDoor(scanDoor(actual, {1.8, 0.02}, kPi / 2), nominal, measured, error),
          "limited front-only visibility must not be treated as a confirmed doorway after crossing");

  const auto forward = elevatorDoorPassage(actual, toMap(actual, {-2.2, 0.0}), actual.yaw);
  require(forward.front_extent < -0.04 && forward.projected_side_clearance > 0.10,
          "centered forward staging pose passes the geometry check");
  const auto angled = elevatorDoorPassage(actual, toMap(actual, {-2.2, 0.0}), actual.yaw + 0.1745329252);
  require(angled.projected_side_clearance < 0.10, "generic 10 degree parking tolerance is insufficient");
  const auto offset = elevatorDoorPassage(actual, toMap(actual, {-2.2, 0.09}), actual.yaw);
  require(offset.projected_side_clearance < 0.10, "one side below the margin blocks entry");
  other = actual;
  other.width = 1.25;
  require(elevatorDoorPassage(other, toMap(other, {-2.2, 0.0}), other.yaw).projected_side_clearance < 0.10,
          "insufficient door width blocks even a centered vehicle");
  require(elevatorDoorPassage(actual, toMap(actual, {0.69, 0.0}), actual.yaw).rear_clearance < 0.08,
          "forward vehicle still close to the threshold must not release the elevator");
  require(elevatorDoorPassage(actual, toMap(actual, {0.80, 0.0}), actual.yaw).rear_clearance >= 0.08,
          "the complete forward footprint has cleared");
  require(elevatorDoorPassage(actual, toMap(actual, {-1.2, 0.0}), actual.yaw + kPi).projected_side_clearance > 0.10,
          "a centered reverse approach is supported");
  require(elevatorDoorPassage(actual, toMap(actual, {1.55, 0.0}), actual.yaw + kPi).rear_clearance < 0.08,
          "reverse entry keeps the elevator held while the nose is in the doorway");
  require(elevatorDoorPassage(actual, toMap(actual, {1.70, 0.0}), actual.yaw + kPi).rear_clearance >= 0.08,
          "the complete reverse footprint has cleared");
  std::cout << "PASS: doorway fit, one-sided dropout, obstruction, calibration mismatch, alignment, width and footprint clearance\n";
}

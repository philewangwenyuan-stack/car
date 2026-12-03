#pragma once

#include <string>
#include <vector>

namespace tile_scheduler_cpp {

struct DoorPoint {
  double x, y;
};

struct DoorGeometry {
  DoorPoint center{};
  double yaw{0.0};  // Points from the landing into the cabin.
  double width{0.0};
};

bool detectElevatorDoor(const std::vector<DoorPoint>& scan, const DoorGeometry& nominal,
                        DoorGeometry& door, std::string& error);
bool sameElevatorDoor(const DoorGeometry& reference, const DoorGeometry& observed);
DoorPoint doorLocalPoint(const DoorGeometry& door, DoorPoint point);

struct DoorPassage {
  double rear_clearance;
  double front_extent;
  double projected_side_clearance;
};

// Clearance of the measured vehicle footprint in the door coordinate frame.
DoorPassage elevatorDoorPassage(const DoorGeometry& door, DoorPoint rear_axle, double vehicle_yaw);

}  // namespace tile_scheduler_cpp

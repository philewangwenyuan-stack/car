#include "tile_scheduler_cpp/scheduler_node.hpp"
#include "tile_scheduler_cpp/scheduler_node_helpers.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <fcntl.h>
#include <fstream>
#include <limits>
#include <set>
#include <sys/stat.h>
#include <unistd.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.h>
#include <tf2/utils.h>
#include <std_srvs/Trigger.h>

namespace tile_scheduler_cpp {

using namespace scheduler_node_helpers;

bool SchedulerNode::validateTransportTask(const TaskConfig& task, std::string& error) const {
  TaskPoint loading;
  if (task.project_id.empty()) {
    error = "projectId is empty";
    return false;
  }
  if (task.loading_point_id.empty()) {
    error = "loadingPointId is empty";
    return false;
  }
  if (!task_points_.get(task.project_id, task.loading_point_id, loading)) {
    error = "loading point not found: " + task.loading_point_id;
    return false;
  }
  if (!loading.enabled) {
    error = "loading point is disabled: " + task.loading_point_id;
    return false;
  }
  if (loading.type != "loading") {
    error = "loading point type is " + loading.type + ", expected loading: " +
            task.loading_point_id;
    return false;
  }
  if (task.unloading_targets.empty()) {
    error = "unloadingPoints must not be empty";
    return false;
  }
  if (map_service_.mapFloorId(task.project_id, loading.map_id).empty()) {
    error = "loading-point map has no floorId; save the map with floorId first";
    return false;
  }
  for (const auto& target : task.unloading_targets) {
    TaskPoint point;
    if (target.repeat <= 0) {
      error = "unloading repeat must be positive: " + target.point_id;
      return false;
    }
    if (!task_points_.get(task.project_id, target.point_id, point)) {
      error = "unloading point not found: " + target.point_id;
      return false;
    }
    if (!point.enabled) {
      error = "unloading point is disabled: " + target.point_id;
      return false;
    }
    if (point.type != "unloading") {
      error = "unloading point type is " + point.type + ", expected unloading: " +
              target.point_id;
      return false;
    }
    if (map_service_.mapFloorId(task.project_id, point.map_id).empty()) {
      error = "unloading-point map has no floorId; save the map with floorId first";
      return false;
    }
    const auto valid_waypoints = [&](const auto& ids, const auto& from, const auto& to) {
      std::string map = from;
      for (const auto& id : ids) {
        TaskPoint waypoint;
        if (!task_points_.get(task.project_id, id, waypoint) ||
            !waypoint.enabled || waypoint.type != "waypoint") return false;
        if (waypoint.map_id == to) map = to;
        if (waypoint.map_id != map) return false;
      }
      return true;
    };
    if (!valid_waypoints(target.outbound_waypoint_ids, loading.map_id, point.map_id) ||
        !valid_waypoints(target.return_waypoint_ids, point.map_id, loading.map_id)) {
      error = "route waypoints must be enabled and ordered by the departure and arrival maps";
      return false;
    }
    const auto valid_stops = [](const auto& stops, const auto& waypoints) {
      return std::all_of(stops.begin(), stops.end(), [&](const auto& id) {
        return std::find(waypoints.begin(), waypoints.end(), id) != waypoints.end();
      });
    };
    if (!valid_stops(target.outbound_stop_waypoint_ids, target.outbound_waypoint_ids) ||
        !valid_stops(target.return_stop_waypoint_ids, target.return_waypoint_ids)) {
      error = "定姿停车点必须属于对应方向的途经点列表";
      return false;
    }
    if (point.map_id != loading.map_id) {
      if (!elevator_.enabled()) {
        ParkingPointBinding loading_parking;
        ParkingPointBinding unloading_parking;
        if (!parkingBindingForMap(task, loading.map_id, loading_parking) ||
            !parkingBindingForMap(task, point.map_id, unloading_parking)) {
          error = "cross-floor target requires parking points on both maps";
          return false;
        }
        if (!loading_parking.exit_point_id.empty() || !unloading_parking.exit_point_id.empty()) {
          error = "configured cross-floor route requires automatic elevator control";
          return false;
        }
        continue;
      }
      bool matching_elevator = false;
      for (const auto& source : task.parking_points) {
        if (source.map_id != loading.map_id) continue;
        for (const auto& destination : task.parking_points) {
          if (destination.map_id != point.map_id) continue;
          if (matchesElevatorPair(task, source, destination)) {
            matching_elevator = true;
            break;
          }
        }
        if (matching_elevator) break;
      }
      if (!matching_elevator) {
        error = "cross-floor target requires elevator bindings with "
                "elevatorDeviceCode, elevatorFloor and enterGoal on both maps";
        return false;
      }
    }
  }
  for (const auto& binding : task.parking_points) {
    TaskPoint point;
    if (binding.map_id.empty() || !task_points_.get(task.project_id, binding.point_id, point) ||
        !point.enabled || point.type != "parking" || point.map_id != binding.map_id) {
      error = "each parking point must be enabled and match its mapId";
      return false;
    }
    if (!binding.exit_point_id.empty()) {
      TaskPoint exit_point;
      if (!task_points_.get(task.project_id, binding.exit_point_id, exit_point) ||
          !exit_point.enabled || exit_point.type != "elevator_exit" ||
          exit_point.map_id != binding.map_id ||
          exit_point.elevator_point_id != binding.elevator_point_id) {
        error = "elevator exit point is missing or not linked to the selected cabin point";
        return false;
      }
    }
  }
  error = "ok";
  return true;
}

void SchedulerNode::resolveTransportBindings(TaskConfig& task) const {
  for (auto& binding : task.parking_points) {
    populateElevatorGoalsFromPoints(task, binding);
    const std::string floor_name =
        map_service_.mapFloorName(task.project_id, binding.map_id);
    if (!floor_name.empty()) {
      if (!binding.elevator_floor.empty() &&
          binding.elevator_floor != floor_name) {
        ROS_WARN_STREAM("Task elevatorFloor overridden by map floorName: map_id="
                        << binding.map_id
                        << " task_elevator_floor=" << binding.elevator_floor
                        << " map_floor_name=" << floor_name);
      }
      binding.elevator_floor = floor_name;
    }
  }
}

bool SchedulerNode::preflightTransportTask(TaskConfig task, std::string& error) const {
  resolveTransportBindings(task);
  return validateTransportTask(task, error) && validateTransportRoutes(task, error);
}

bool SchedulerNode::configureTransportTask(const TaskConfig& task, std::string& error) {
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    if (elevator_cabin_may_be_occupied_ && elevator_task_id_ > 0) {
      error = "车辆可能仍在电梯内，请先处理当前乘梯任务";
      return false;
    }
  }
  TaskConfig resolved_task = task;
  resolveTransportBindings(resolved_task);
  if (!validateTransportTask(resolved_task, error) ||
      !validateTransportRoutes(resolved_task, error)) return false;
  cancelElevatorWorkflow(true);
  TaskPoint loading;
  task_points_.get(resolved_task.project_id, resolved_task.loading_point_id, loading);
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_task_ = resolved_task;
    transport_task_active_ = true;
    transport_phase_ = TransportPhase::None;
    unloading_index_ = 0;
    unloading_completed_count_ = 0;
    current_map_id_ = loading.map_id;
    current_point_id_.clear();
    pending_target_map_id_.clear();
    return_to_loading_requested_ = false;
    return_to_loading_reason_.clear();
  }
  if (!prepareTransportGoal(loading.map_id, loading.id, TransportPhase::ToLoading, error)) {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_task_active_ = false;
    return false;
  }
  if (!project_index_.upsertTask(resolved_task)) {
    ROS_ERROR_STREAM("Failed to update project index for transport task: project_id="
                     << resolved_task.project_id << " task_id=" << resolved_task.task_id);
  }
  updateTransportRuntimeStatus();
  return true;
}

bool SchedulerNode::parkingPointForMap(const std::string& map_id, std::string& point_id) const {
  for (const auto& binding : transport_task_.parking_points) {
    if (binding.map_id == map_id) {
      point_id = binding.point_id;
      return true;
    }
  }
  return false;
}

bool SchedulerNode::parkingBindingForMap(const TaskConfig& task,
                                         const std::string& map_id,
                                         ParkingPointBinding& binding) const {
  for (const auto& candidate : task.parking_points) {
    if (candidate.map_id == map_id) {
      binding = candidate;
      return true;
    }
  }
  return false;
}

std::string SchedulerNode::elevatorDeviceForParkingBinding(
    const TaskConfig& task,
    const ParkingPointBinding& binding) const {
  if (!binding.elevator_device_code.empty()) {
    return binding.elevator_device_code;
  }
  TaskPoint parking;
  TaskPoint elevator_point;
  std::string elevator_point_id = binding.elevator_point_id;
  if (task_points_.get(task.project_id, binding.point_id, parking) &&
      elevator_point_id.empty()) {
    elevator_point_id = parking.elevator_point_id;
  }
  if (!elevator_point_id.empty() &&
      task_points_.get(task.project_id, elevator_point_id, elevator_point) &&
      elevator_point.enabled && elevator_point.type == "elevator" &&
      !elevator_point.elevator_device_code.empty()) {
    return elevator_point.elevator_device_code;
  }
  if (!task.elevator_device_code.empty()) {
    return task.elevator_device_code;
  }
  return elevator_.defaultDeviceCode();
}

void SchedulerNode::populateElevatorGoalsFromPoints(
    const TaskConfig& task,
    ParkingPointBinding& binding) const {
  TaskPoint parking;
  if (!task_points_.get(task.project_id, binding.point_id, parking) ||
      !parking.enabled || parking.type != "parking") {
    return;
  }
  std::string elevator_point_id = binding.elevator_point_id;
  if (elevator_point_id.empty()) elevator_point_id = parking.elevator_point_id;
  TaskPoint elevator_point;
  if (elevator_point_id.empty() ||
      !task_points_.get(task.project_id, elevator_point_id, elevator_point) ||
      !elevator_point.enabled || elevator_point.type != "elevator" ||
      elevator_point.map_id != parking.map_id) {
    return;
  }
  if (!binding.enter_goal.configured) {
    binding.enter_goal.configured = true;
    binding.enter_goal.frame_id = "map";
    binding.enter_goal.pose = elevator_point.pose;
  }
  if (binding.elevator_device_code.empty()) {
    binding.elevator_device_code = elevator_point.elevator_device_code;
  }
  binding.elevator_point_id = elevator_point.id;
  ROS_INFO_STREAM("Elevator motion goals resolved from linked points: parking_point="
                  << parking.id << " elevator_point=" << elevator_point.id
                  << " device=" << binding.elevator_device_code
                  << " enter_frame=" << binding.enter_goal.frame_id
                  << " enter_x=" << binding.enter_goal.pose.x
                  << " enter_y=" << binding.enter_goal.pose.y);
}

bool SchedulerNode::matchesElevatorPair(const TaskConfig& task,
                                       const ParkingPointBinding& source,
                                       const ParkingPointBinding& target) const {
  const auto source_device = elevatorDeviceForParkingBinding(task, source);
  const auto target_device = elevatorDeviceForParkingBinding(task, target);
  if (source_device.empty() || target_device.empty() ||
      source.elevator_floor.empty() || target.elevator_floor.empty() ||
      !source.enter_goal.configured || !target.enter_goal.configured) return false;
  return (source.exit_point_id.empty() && target.exit_point_id.empty()) ||
      (source_device == target_device && !source.exit_point_id.empty() && !target.exit_point_id.empty());
}

bool SchedulerNode::selectElevatorForTransfer(
    const TaskConfig& task,
    const std::string& source_map,
    const std::string& target_map,
    ParkingPointBinding& source_binding,
    ParkingPointBinding& target_binding,
    std::string& error) const {
  const RobotStatus robot = lio_bridge_.latestStatus();
  bool found = false;
  double best_distance = std::numeric_limits<double>::infinity();
  auto device_for = [&](const ParkingPointBinding& binding) {
    return elevatorDeviceForParkingBinding(task, binding);
  };

  for (const auto& source : task.parking_points) {
    if (source.map_id != source_map) continue;
    const std::string source_device = device_for(source);
    if (source_device.empty()) continue;
    for (const auto& target : task.parking_points) {
      if (target.map_id != target_map || !matchesElevatorPair(task, source, target)) continue;
      const std::string target_device = device_for(target);
      TaskPoint parking;
      if (!task_points_.get(task.project_id, source.point_id, parking) ||
          !parking.enabled) {
        continue;
      }
      const double distance = robot.has_pose
          ? std::hypot(parking.pose.x - robot.pose.x,
                       parking.pose.y - robot.pose.y)
          : 0.0;
      if (!found || distance < best_distance) {
        found = true;
        best_distance = distance;
        source_binding = source;
        target_binding = target;
        source_binding.elevator_device_code = source_device;
        target_binding.elevator_device_code = target_device;
      }
    }
  }
  if (!found) {
    error = "no configured elevator endpoints match source and target maps";
    return false;
  }
  ROS_INFO_STREAM("Elevator selected: source_device="
                  << source_binding.elevator_device_code
                  << " target_device=" << target_binding.elevator_device_code
                  << " source_parking=" << source_binding.point_id
                  << " target_parking=" << target_binding.point_id
                  << " distance=" << best_distance
                  << " status_query=deferred_until_vehicle_at_parking");
  error = "ok";
  return true;
}

bool SchedulerNode::beginElevatorApproach(const std::string& source_map,
                                          const std::string& target_map,
                                          bool toward_loading,
                                          std::string& parking_point_id,
                                          std::string& error) {
  std::lock_guard<std::mutex> control_lock(elevator_control_mutex_);
  if (elevator_manual_) {
    error = "电梯处于手动模式，请切换到自动后再继续跨楼层任务";
    return false;
  }
  if (!elevator_.enabled()) {
    if (!parkingPointForMap(source_map, parking_point_id)) {
      error = "parking point is not configured for manual floor transfer";
      return false;
    }
    error = "manual floor transfer";
    return true;
  }
  TaskConfig task;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    task = transport_task_;
  }
  ParkingPointBinding source_binding;
  ParkingPointBinding target_binding;
  if (!selectElevatorForTransfer(task, source_map, target_map,
                                 source_binding, target_binding, error)) {
    return false;
  }
  cancelElevatorWorkflow(true);
  parking_point_id = source_binding.point_id;
  elevator_cancel_.store(false);
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    selected_source_elevator_ = source_binding;
    selected_target_elevator_ = target_binding;
    elevator_toward_loading_ = toward_loading;
    elevator_stage_ = ElevatorStage::ApproachingParking;
    elevator_workflow_message_ = "approaching elevator parking point";
    elevator_device_code_ = source_binding.elevator_device_code;
    elevator_task_id_ = 0;
  }
  ROS_INFO_STREAM("Elevator approach prepared without reservation: task_id="
                  << task.task_id
                  << " source_device=" << source_binding.elevator_device_code
                  << " parking_point=" << source_binding.point_id
                  << " reservation=deferred_until_vehicle_at_parking");
  error = "elevator approach prepared; reservation deferred until parking arrival";
  return true;
}

bool SchedulerNode::startElevatorPickup(std::string& error) {
  if (!elevator_.enabled()) {
    error = "elevator client disabled; waiting for manual floor transfer";
    return true;
  }
  task_manager_.pauseFor(OperationState::Parking,
                         "vehicle_at_parking_waiting_for_elevator");

  TaskConfig task;
  ParkingPointBinding source_binding;
  ParkingPointBinding target_binding;
  {
    std::lock_guard<std::mutex> transport_lock(transport_mutex_);
    task = transport_task_;
  }
  {
    std::lock_guard<std::mutex> elevator_lock(elevator_mutex_);
    source_binding = selected_source_elevator_;
    target_binding = selected_target_elevator_;
  }
  if (source_binding.elevator_device_code.empty()) {
    error = "selected source elevator is unavailable at parking arrival";
    return false;
  }
  if (elevator_thread_.joinable()) {
    error = "elevator pickup workflow is already running";
    return false;
  }

  elevator_thread_ = std::thread([this, task, source_binding, target_binding]() {
    if (elevator_cancel_.load()) return;
    const std::string device = source_binding.elevator_device_code;
    const std::string target_device = target_binding.elevator_device_code;
    int64_t elevator_task_id = 0;
    std::string request_error;
    ElevatorClient::RealtimeStatus status;
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::CheckingStatus;
      elevator_workflow_message_ = "checking elevator availability";
    }
    if (!elevator_.queryRealtimeStatus(device, status, request_error)) {
      handleElevatorFailure("elevator status preflight failed: " + request_error,
                            elevator_task_id);
      return;
    }
    const bool healthy = status.service_status == "1" &&
        status.resource_status != "2";
    const bool available = status.resource_status == "0" ||
        (status.resource_status == "1" &&
         status.current_holder == elevator_.userDeviceCode());
    if (!healthy || !available) {
      std::ostringstream preflight_error;
      preflight_error << "elevator unavailable after parking arrival: service_status="
                      << status.service_status
                      << " resource_status=" << status.resource_status
                      << " holder="
                      << (status.current_holder.empty() ? "<empty>"
                                                        : status.current_holder);
      handleElevatorFailure(preflight_error.str(), elevator_task_id);
      return;
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::Reserving;
      elevator_workflow_message_ = "reserving elevator resource";
    }
    if (!elevator_.reserveTask(elevator_.userDeviceCode(), device,
                               elevator_cancel_, elevator_task_id,
                               request_error)) {
      handleElevatorFailure(request_error, elevator_task_id);
      return;
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_task_id_ = elevator_task_id;
      elevator_stage_ = ElevatorStage::CallingPickupFloor;
      elevator_workflow_message_ = "calling elevator to pickup floor";
    }
    if (!elevator_.callFloorAndWait(
            elevator_.userDeviceCode(), device,
            source_binding.elevator_floor, true,
            elevator_cancel_, request_error)) {
      handleElevatorFailure(request_error, elevator_task_id);
      return;
    }
    if (elevator_cancel_.load()) return;
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::OpeningPickupDoor;
      elevator_workflow_message_ = "opening elevator door at pickup floor";
    }
    if (!elevator_.openDoorAndWait(elevator_.userDeviceCode(), device,
                                   elevator_cancel_, request_error)) {
      handleElevatorFailure(request_error, elevator_task_id);
      return;
    }
    ElevatorMotionGoal enter_goal = source_binding.enter_goal;
    if (elevator_door_gate_) {
      {
        std::lock_guard<std::mutex> lock(elevator_mutex_);
        elevator_workflow_message_ = "verifying open elevator doorway";
      }
      if (!mpc_elevator_navigation_ || !prepareElevatorDoorEntry(task, source_binding, enter_goal, request_error)) {
        if (!elevator_cancel_.load()) {
          handleElevatorFailure(mpc_elevator_navigation_ ? request_error : "elevator door guidance requires MPC",
                                elevator_task_id);
        }
        return;
      }
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::Entering;
      elevator_cabin_may_be_occupied_ = mpc_elevator_navigation_ || !source_binding.exit_point_id.empty();
      elevator_workflow_message_ = "vehicle entering elevator";
    }
    if (elevator_cancel_.load()) return;
    std::string motion_error;
    if (!elevator_door_gate_ && !source_binding.exit_point_id.empty()) {
      if (!prepareTransportGoal(source_binding.map_id, source_binding.elevator_point_id,
                                TransportPhase::EnteringElevator, motion_error) ||
          !startPlannedPath()) {
        handleElevatorFailure("failed to start navigation into elevator: " + motion_error,
                              elevator_task_id);
      } else {
        updateTransportRuntimeStatus();
      }
      return;
    }
    if (!startElevatorMotion(enter_goal,
                             TransportPhase::EnteringElevator,
                             "elevator_door_open_entering",
                             motion_error)) {
      handleElevatorFailure(motion_error, elevator_task_id);
      return;
    }
    ROS_INFO_STREAM("Elevator door open and automatic entry started: task_id="
                    << task.task_id << " source_device=" << device
                    << " target_device=" << target_device);
  });
  ROS_INFO_STREAM("Elevator reservation started after parking arrival: task_id="
                  << task.task_id
                  << " source_device=" << source_binding.elevator_device_code
                  << " parking_point=" << source_binding.point_id);
  error = "vehicle at parking; elevator reservation started";
  return true;
}

bool SchedulerNode::startElevatorTravel(std::string& error) {
  TaskConfig task;
  int64_t elevator_task_id = 0;
  ParkingPointBinding source_binding;
  ParkingPointBinding target_binding;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    if (elevator_stage_ == ElevatorStage::ClosingDoor ||
        elevator_stage_ == ElevatorStage::Traveling ||
        elevator_stage_ == ElevatorStage::OpeningTargetDoor) {
      error = "elevator is already traveling";
      return false;
    }
    if (elevator_stage_ != ElevatorStage::Entering ||
        elevator_task_id_ <= 0) {
      error = "vehicle is not entering an active elevator";
      return false;
    }
    elevator_stage_ = ElevatorStage::ClosingDoor;
    elevator_workflow_message_ = "closing elevator door before travel";
    elevator_task_id = elevator_task_id_;
    source_binding = selected_source_elevator_;
    target_binding = selected_target_elevator_;
  }
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    task = transport_task_;
  }
  if (elevator_thread_.joinable()) elevator_thread_.join();
  elevator_thread_ = std::thread(
      [this, task, source_binding, target_binding, elevator_task_id]() {
    std::string travel_error;
    const std::string source_device = source_binding.elevator_device_code;
    const bool close_ok = elevator_.closeDoorAndWait(
        elevator_.userDeviceCode(), source_device, elevator_cancel_, travel_error);
    if (close_ok) {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::Traveling;
      elevator_workflow_message_ = "elevator traveling to target floor";
    }
    const bool call_ok = close_ok && elevator_.callFloorAndWait(
        elevator_.userDeviceCode(), source_device, target_binding.elevator_floor,
        false, elevator_cancel_, travel_error);
    if (call_ok) {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::OpeningTargetDoor;
      elevator_workflow_message_ = "opening elevator door at target floor";
    }
    const bool open_ok = call_ok && elevator_.openDoorAndWait(
        elevator_.userDeviceCode(), source_device, elevator_cancel_, travel_error);
    if (!open_ok) {
      if (elevator_cancel_.load()) return;
      handleElevatorFailure(travel_error, elevator_task_id);
      return;
    }
    if (elevator_cancel_.load()) return;
    if (!target_binding.exit_point_id.empty()) {
      if (!importMapToRadar(task.project_id, target_binding.map_id,
                           &target_binding.enter_goal.pose)) {
        handleElevatorFailure("failed to localize on the target floor from the cabin point",
                              elevator_task_id);
        return;
      }
      if (elevator_cancel_.load()) return;
      task_manager_.pauseFor(OperationState::Parking, "localizing_in_target_floor_cabin");
      {
        std::lock_guard<std::mutex> lock(elevator_mutex_);
        elevator_stage_ = ElevatorStage::WaitingForLocalization;
        elevator_workflow_message_ = "localizing on the target floor inside the cabin";
      }
      {
        std::lock_guard<std::mutex> lock(transport_mutex_);
        transport_phase_ = TransportPhase::WaitingForLocalization;
        localization_wait_started_at_ = ros::WallTime::now();
      }
      return;
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::Exiting;
      elevator_workflow_message_ = "vehicle exiting elevator";
    }
    std::string exit_error;
    if (!triggerElevatorExit(exit_error)) {
      handleElevatorFailure(exit_error, elevator_task_id);
      return;
    }
    std::string dispatch_error;
    if (!dispatchAfterElevatorExit(dispatch_error)) {
      handleElevatorFailure(dispatch_error, elevator_task_id);
      return;
    }
    ROS_INFO_STREAM("Elevator exit completed; waiting for target-floor localization: task_id="
                    << task.task_id << " floor=" << target_binding.elevator_floor
                    << " source_device=" << source_device
                    << " service=" << out_elevator_trigger_service_);
  });
  task_manager_.pauseFor(OperationState::Parking, "elevator_traveling_to_target_floor");
  error = "elevator travel started";
  return true;
}

bool SchedulerNode::startElevatorMotion(const ElevatorMotionGoal& motion_goal,
                                        TransportPhase phase,
                                        const std::string& reason,
                                        std::string& error) {
  if (!motion_goal.configured) {
    error = "elevator motion goal is not configured";
    return false;
  }
  TaskConfig task;
  std::string map_id;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    task = transport_task_;
    map_id = current_map_id_;
  }
  geometry_msgs::PoseStamped goal;
  goal.header.stamp = ros::Time::now();
  goal.header.frame_id =
      motion_goal.frame_id.empty() ? "odom" : motion_goal.frame_id;
  goal.pose.position.x = motion_goal.pose.x;
  goal.pose.position.y = motion_goal.pose.y;
  goal.pose.orientation.z = std::sin(motion_goal.pose.theta * 0.5);
  goal.pose.orientation.w = std::cos(motion_goal.pose.theta * 0.5);

  auto tracked_goal = goal;
  if (mpc_elevator_navigation_) {
    if (emergency_stop_active_.load() || !lio_bridge_.readyForMap(task.project_id, map_id) ||
        in_elevator_goal_pub_.getNumSubscribers() == 0U) {
      error = "elevator MPC requires fresh localization and an active goal subscriber";
      return false;
    }
    try {
      auto source_goal = goal;
      source_goal.header.stamp = ros::Time(0);
      tf_buffer_.transform(source_goal, tracked_goal, "map");
      tracked_goal.header.stamp = goal.header.stamp;
    } catch (const tf2::TransformException& issue) {
      error = std::string("elevator goal transform unavailable: ") + issue.what();
      return false;
    }
  }
  if (elevator_door_gate_ && phase == TransportPhase::EnteringElevator) {
    if (!publishNavigationMap(task.project_id, map_id, error, &tracked_goal.pose.position, true) ||
        !checkElevatorDoorEntry(false, error) || elevator_cancel_.load() || emergency_stop_active_.load()) {
      if (elevator_cancel_.load() || emergency_stop_active_.load()) error = "elevator entry cancelled";
      return false;
    }
    if (!lio_bridge_.readyForMap(task.project_id, map_id)) {
      error = "localization lost before verified elevator entry";
      return false;
    }
  }
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_phase_ = phase;
  }

  latest_path_ = PlannedPath();
  latest_path_.project_id = task.project_id;
  latest_path_.task_id = task.task_id;
  latest_path_.map_id = map_id;
  latest_path_.stamp = goal.header.stamp;
  latest_path_.points.push_back(tracked_goal);
  task_manager_.setPlannedPath(latest_path_);
  task_manager_.start(latest_path_);
  task_manager_.setOperationState(OperationState::Parking);
  publishNavigationControlMode(0, reason);
  publishNavigationStop(0, reason);
  chassis_.setTaskEnabled(true);
  in_elevator_goal_pub_.publish(tracked_goal);
  ROS_INFO_STREAM("Automatic elevator motion goal published: topic="
                  << in_elevator_goal_topic_ << " phase="
                  << (phase == TransportPhase::EnteringElevator ? "enter" : "exit")
                  << " frame_id=" << tracked_goal.header.frame_id
                  << " x=" << tracked_goal.pose.position.x
                  << " y=" << tracked_goal.pose.position.y);
  error = "ok";
  return true;
}

bool SchedulerNode::triggerElevatorExit(std::string& error) {
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_phase_ = TransportPhase::ExitingElevator;
  }
  task_manager_.pauseFor(OperationState::Parking,
                         "elevator_exit_trigger_requested");
  std_srvs::Trigger request;
  if (!out_elevator_trigger_client_.call(request)) {
    error = "failed to call elevator exit trigger service: " +
            out_elevator_trigger_service_;
    return false;
  }
  if (!request.response.success) {
    error = "elevator exit trigger rejected: " + request.response.message;
    return false;
  }
  ROS_INFO_STREAM("Elevator exit trigger succeeded: service="
                  << out_elevator_trigger_service_
                  << " message=" << request.response.message);
  error = "ok";
  return true;
}

bool SchedulerNode::dispatchAfterElevatorExit(std::string& error) {
  TaskConfig workflow;
  TransportPhase phase;
  std::size_t target_index;
  std::string target_map;
  bool toward_loading = false;
  ParkingPointBinding target_binding;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    workflow = transport_task_;
    phase = transport_phase_;
    target_index = unloading_index_;
    target_map = pending_target_map_id_;
  }
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    toward_loading = elevator_toward_loading_;
    target_binding = selected_target_elevator_;
  }
  const bool localization_pending =
      phase == TransportPhase::WaitingForLocalization;
  const bool valid_phase = phase == TransportPhase::ExitingElevator ||
                           localization_pending;
  const bool toward_unloading = valid_phase && !toward_loading;
  toward_loading = valid_phase && toward_loading;
  if (!toward_unloading && !toward_loading) {
    error = "transport phase changed during elevator transfer";
    return false;
  }
  if (!localization_pending) {
    int64_t elevator_task_id = 0;
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_task_id = elevator_task_id_;
    }
    std::string release_error;
    if (elevator_task_id > 0 &&
        !elevator_.completeTask(elevator_task_id, release_error)) {
      error = "failed to release elevator resource: " + release_error;
      return false;
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_task_id_ = 0;
      elevator_cabin_may_be_occupied_ = false;
    }
    if (!importMapToRadar(workflow.project_id, target_map)) {
      error = "failed to import target-floor map to radar";
      return false;
    }
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      transport_phase_ = TransportPhase::WaitingForLocalization;
      localization_wait_started_at_ = ros::WallTime::now();
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::WaitingForLocalization;
      elevator_workflow_message_ =
          "target map loaded; waiting for manual initial pose and localization";
    }
    task_manager_.pauseFor(OperationState::Parking,
                           "waiting_for_target_floor_localization");
    ROS_INFO_STREAM("Elevator transfer waiting for target-floor localization: project_id="
                    << workflow.project_id << " map_id=" << target_map
                    << " timeout_sec=" << localization_wait_timeout_sec_);
    error = "waiting_for_localization";
    return true;
  }

  const RobotStatus localization_status = lio_bridge_.latestStatus();
  if (!lio_bridge_.readyForMap(workflow.project_id, target_map)) {
    if (localization_status.radar_system_status == "LocalizationFailed") {
      error = "target-floor localization failed: " +
              localization_status.radar_localization_message;
      return false;
    }
    ros::WallTime wait_started_at;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      wait_started_at = localization_wait_started_at_;
    }
    if (!wait_started_at.isZero() &&
        (ros::WallTime::now() - wait_started_at).toSec() >=
            localization_wait_timeout_sec_) {
      lio_bridge_.localizationFailed("target_floor_localization_wait_timeout");
      error = "timed out waiting for target-floor localization";
      return false;
    }
    error = "waiting_for_localization";
    return true;
  }
  if (!target_binding.exit_point_id.empty()) {
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      current_map_id_ = target_map;
      localization_wait_started_at_ = ros::WallTime();
    }
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_stage_ = ElevatorStage::Exiting;
      elevator_workflow_message_ = "driving to the configured exit point";
    }
    if (!prepareTransportGoal(target_map, target_binding.exit_point_id,
                              TransportPhase::ToElevatorExit, error)) return false;
    if (!startPlannedPath()) {
      error = "failed to start navigation to the elevator exit point";
      return false;
    }
    updateTransportRuntimeStatus();
    return true;
  }
  const std::string destination = toward_unloading
      ? workflow.unloading_targets[target_index].point_id
      : workflow.loading_point_id;
  const TransportPhase next_phase = toward_unloading
      ? TransportPhase::ToUnloading
      : TransportPhase::ToLoading;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    current_map_id_ = target_map;
    localization_wait_started_at_ = ros::WallTime();
  }
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    elevator_stage_ = ElevatorStage::Completed;
    elevator_workflow_message_ = "elevator transfer completed";
    selected_source_elevator_ = ParkingPointBinding();
    selected_target_elevator_ = ParkingPointBinding();
    elevator_toward_loading_ = false;
  }
  if (!prepareDeliveryLeg(target_map, destination, next_phase, error)) return false;
  if (!startPlannedPath()) {
    error = "failed to start navigation after elevator transfer";
    return false;
  }
  updateTransportRuntimeStatus();
  ROS_INFO_STREAM("Target-floor localization succeeded; navigation resumed: project_id="
                  << workflow.project_id << " map_id=" << target_map
                  << " destination=" << destination);
  return true;
}

void SchedulerNode::handleElevatorFailure(const std::string& error,
                                          int64_t task_id) {
  publishNavigationStop(3, "transport_workflow_failed");
  publishNavigationControlMode(1, "transport_workflow_failed");
  chassis_.stopMotion();
  chassis_.setTaskEnabled(false);
  bool hold_reservation;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    if (task_id <= 0) task_id = elevator_task_id_;
    hold_reservation = elevator_cabin_may_be_occupied_;
  }
  std::string release_error;
  const bool release_failed = task_id > 0 && !hold_reservation &&
      !elevator_.completeTask(task_id, release_error);
  if (release_failed) {
    ROS_ERROR_STREAM("Elevator failure cleanup also failed: elevator_task_id="
                     << task_id << " error=" << release_error);
  }
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    elevator_stage_ = ElevatorStage::Failed;
    elevator_workflow_message_ = error;
    if (hold_reservation) elevator_workflow_message_ += " (elevator reservation retained for recovery)";
    if (release_failed) elevator_workflow_message_ += " (release failed: " + release_error + ")";
    elevator_task_id_ = hold_reservation || release_failed ? task_id : 0;
    selected_source_elevator_ = ParkingPointBinding();
    selected_target_elevator_ = ParkingPointBinding();
    elevator_toward_loading_ = false;
  }
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_task_active_ = false;
    transport_phase_ = TransportPhase::None;
    localization_wait_started_at_ = ros::WallTime();
  }
  task_manager_.planningFailed("transport workflow failed: " + error);
  ROS_ERROR_STREAM("Elevator workflow failed: " << error);
}

void SchedulerNode::cancelElevatorWorkflow(bool release_task) {
  elevator_cancel_.store(true);
  if (elevator_thread_.joinable() &&
      elevator_thread_.get_id() != std::this_thread::get_id()) {
    elevator_thread_.join();
  }
  int64_t task_id = 0;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    task_id = elevator_task_id_;
    if (release_task && elevator_cabin_may_be_occupied_ && task_id > 0) {
      elevator_stage_ = ElevatorStage::Cancelled;
      elevator_workflow_message_ = "vehicle may still be in cabin; reservation retained for recovery";
      return;
    }
    elevator_task_id_ = 0;
    if (elevator_stage_ != ElevatorStage::Idle &&
        elevator_stage_ != ElevatorStage::Completed &&
        elevator_stage_ != ElevatorStage::Failed) {
      elevator_stage_ = ElevatorStage::Cancelled;
      elevator_workflow_message_ = "elevator workflow cancelled";
    }
    selected_source_elevator_ = ParkingPointBinding();
    selected_target_elevator_ = ParkingPointBinding();
    elevator_toward_loading_ = false;
  }
  if (release_task && task_id > 0) {
    std::string error;
    if (!elevator_.completeTask(task_id, error)) {
      ROS_ERROR_STREAM("Failed to release elevator task while cancelling: "
                       << error);
    }
  }
}

bool SchedulerNode::controlElevatorPanel(const std::string& action, uint8_t floor,
                                         SimElevator::Response& status, bool& manual,
                                         bool& task_controls_elevator,
                                         std::string& message) {
  if (!elevator_.hasGazeboElevator()) {
    message = "当前车辆未连接 Gazebo 电梯";
    return false;
  }

  std::lock_guard<std::mutex> control_lock(elevator_control_mutex_);
  manual = elevator_manual_;
  bool workflow_active;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    workflow_active = elevator_task_id_ > 0 ||
        (elevator_stage_ != ElevatorStage::Idle &&
         elevator_stage_ != ElevatorStage::Completed &&
         elevator_stage_ != ElevatorStage::Failed &&
         elevator_stage_ != ElevatorStage::Cancelled);
  }
  using Command = SimElevator::Request;
  bool reserved = false;
  if (!elevator_.gazeboPanelCommand(Command::STATUS, 0, status, reserved, message))
    return false;
  task_controls_elevator = workflow_active || reserved;
  if (action == "status") return true;
  if (task_controls_elevator) {
    message = "运输任务正在控制电梯";
    return false;
  }

  if (action == "manual" || action == "automatic") {
    const bool requested_manual = action == "manual";
    if (requested_manual != elevator_manual_ &&
        (status.moving || (!status.door_open && !status.door_closed) ||
         (!requested_manual && (status.occupied || status.fault || status.current_floor == 0)))) {
      message = "请等待电梯平稳并确认门状态，切回自动前请清空轿厢";
      return false;
    }
    manual = elevator_manual_ = requested_manual;
    message = manual ? "已切换到电梯手动模式" : "已切换到电梯自动模式";
    return true;
  }
  if (!elevator_manual_) {
    message = "请先切换电梯手动模式";
    return false;
  }

  uint8_t command;
  if (action == "open") command = Command::OPEN;
  else if (action == "close") command = Command::CLOSE;
  else if (action == "call" && (floor == 1 || floor == 2)) command = Command::CALL;
  else {
    message = "请选择有效的电梯动作及楼层";
    return false;
  }
  if (!elevator_.gazeboPanelCommand(command, floor, status, reserved, message)) {
    task_controls_elevator = reserved;
    return false;
  }
  message = "指令已受理";
  return true;
}

bool SchedulerNode::releaseElevator(std::string& message,
                                    int64_t& elevator_task_id,
                                    bool& task_stopped) {
  bool had_active_workflow = false;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    elevator_task_id = elevator_task_id_;
    had_active_workflow = elevator_task_id > 0 ||
        (elevator_stage_ != ElevatorStage::Idle &&
         elevator_stage_ != ElevatorStage::Completed &&
         elevator_stage_ != ElevatorStage::Failed &&
         elevator_stage_ != ElevatorStage::Cancelled);
  }

  task_stopped = false;
  const auto stop_transport_task = [this, &task_stopped, had_active_workflow]() {
    if (!had_active_workflow) return;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      transport_task_active_ = false;
      transport_phase_ = TransportPhase::None;
      pending_target_map_id_.clear();
      return_to_loading_requested_ = false;
      return_to_loading_reason_.clear();
    }
    task_manager_.stop("manual_elevator_release");
    finishTaskExecutionIfTerminal();
    task_stopped = true;
    ROS_WARN("Task stopped in place because elevator was released manually");
  };

  if (had_active_workflow) {
    // Stop vehicle motion immediately; releasing the platform resource may retry for a while.
    publishNavigationStop(3, "manual_elevator_release");
    publishNavigationControlMode(1, "manual_elevator_release");
    chassis_.stopMotion();
    chassis_.setTaskEnabled(false);
    stop_transport_task();
  }

  // Stop the workflow before releasing so no worker can issue another elevator command.
  cancelElevatorWorkflow(false);
  if (task_stopped) {
    // A worker finishing during join may have reported an error; manual release remains stopped.
    task_manager_.stop("manual_elevator_release");
    finishTaskExecutionIfTerminal();
  }

  if (elevator_task_id <= 0) {
    message = had_active_workflow
                  ? "elevator workflow cancelled before reservation; task stopped"
                  : "no active elevator task";
    return true;
  }

  std::string release_error;
  if (!elevator_.completeTask(elevator_task_id, release_error)) {
    {
      std::lock_guard<std::mutex> lock(elevator_mutex_);
      elevator_task_id_ = elevator_task_id;
      elevator_stage_ = ElevatorStage::Failed;
      elevator_workflow_message_ = "manual elevator release failed: " + release_error;
      message = elevator_workflow_message_;
    }
    ROS_ERROR_STREAM("MQTT elevator release failed: elevator_task_id="
                     << elevator_task_id << " error=" << release_error);
    return false;
  }

  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    elevator_task_id_ = 0;
    elevator_stage_ = ElevatorStage::Cancelled;
    elevator_cabin_may_be_occupied_ = false;
    elevator_workflow_message_ = "elevator released by MQTT command";
    selected_source_elevator_ = ParkingPointBinding();
    selected_target_elevator_ = ParkingPointBinding();
    elevator_toward_loading_ = false;
    message = elevator_workflow_message_;
  }
  ROS_INFO_STREAM("MQTT elevator release succeeded: elevator_task_id="
                  << elevator_task_id);
  return true;
}

bool SchedulerNode::finishConfiguredElevatorExit(std::string& error) {
  int64_t reservation;
  ParkingPointBinding binding;
  bool returning;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    reservation = elevator_task_id_;
    binding = selected_target_elevator_;
    returning = elevator_toward_loading_;
    elevator_cabin_may_be_occupied_ = false;
  }
  if (reservation > 0 && !elevator_.completeTask(reservation, error)) return false;
  {
    std::lock_guard<std::mutex> lock(elevator_mutex_);
    elevator_task_id_ = 0;
    elevator_stage_ = ElevatorStage::Completed;
    elevator_workflow_message_ = "vehicle reached the configured exit point";
  }
  std::string destination;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    current_point_id_ = binding.exit_point_id;
    destination = returning ? transport_task_.loading_point_id :
        transport_task_.unloading_targets[unloading_index_].point_id;
  }
  return prepareDeliveryLeg(binding.map_id, destination,
                            returning ? TransportPhase::ToLoading : TransportPhase::ToUnloading,
                            error) && startPlannedPath();
}

bool SchedulerNode::prepareDeliveryLeg(const std::string& map_id,
                                       const std::string& point_id,
                                       TransportPhase phase,
                                       std::string& error) {
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    pending_waypoints_.clear();
    next_waypoint_index_ = 0;
    waypoint_final_point_id_ = point_id;
    waypoint_final_phase_ = phase;
    if (!return_to_loading_requested_ && unloading_index_ < transport_task_.unloading_targets.size()) {
      const auto& delivery = transport_task_.unloading_targets[unloading_index_];
      const bool returning = phase == TransportPhase::ToLoading ||
                             phase == TransportPhase::ToParkingForLoading;
      const auto& ids = returning ? delivery.return_waypoint_ids : delivery.outbound_waypoint_ids;
      const auto& stops = returning ? delivery.return_stop_waypoint_ids : delivery.outbound_stop_waypoint_ids;
      for (const auto& id : ids) {
        TaskPoint point;
        if (!task_points_.get(transport_task_.project_id, id, point) ||
            !point.enabled || point.type != "waypoint") {
          error = "route waypoint is unavailable: " + id;
          return false;
        }
        if (point.map_id == map_id) {
          pending_waypoints_.emplace_back(id, std::find(stops.begin(), stops.end(), id) != stops.end());
        }
      }
    }
  }
  return prepareNextWaypoint(error);
}

namespace {
geometry_msgs::PoseStamped waypointPose(const TaskPoint& point) {
  geometry_msgs::PoseStamped pose;
  pose.header.frame_id = "map";
  pose.header.stamp = ros::Time::now();
  pose.pose.position.x = point.pose.x;
  pose.pose.position.y = point.pose.y;
  pose.pose.orientation.z = std::sin(point.pose.theta * 0.5);
  pose.pose.orientation.w = std::cos(point.pose.theta * 0.5);
  return pose;
}
}  // namespace

bool SchedulerNode::prepareNextWaypoint(std::string& error) {
  std::string map_id, point_id;
  std::vector<geometry_msgs::PoseStamped> vias;
  TransportPhase phase;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    map_id = current_map_id_;
    phase = waypoint_final_phase_;
    point_id = waypoint_final_point_id_;
    auto next = next_waypoint_index_;
    while (next < pending_waypoints_.size()) {
      const auto& waypoint = pending_waypoints_[next++];
      if (waypoint.second) {
        phase = TransportPhase::ToWaypoint;
        point_id = waypoint.first;
        break;
      }
      TaskPoint point;
      if (!task_points_.get(transport_task_.project_id, waypoint.first, point) ||
          !point.enabled || point.type != "waypoint" || point.map_id != map_id) {
        error = "经过点已变化或不可用：" + waypoint.first;
        return false;
      }
      vias.push_back(waypointPose(point));
    }
    next_waypoint_index_ = next;
  }
  return prepareTransportGoal(map_id, point_id, phase, error, vias);
}

bool SchedulerNode::prepareTransportGoal(const std::string& map_id,
                                         const std::string& target_point_id,
                                         TransportPhase phase,
                                         std::string& error,
                                         const std::vector<geometry_msgs::PoseStamped>& vias) {
  TaskConfig task;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    task = transport_task_;
  }
  TaskPoint target;
  if (!task_points_.get(task.project_id, target_point_id, target) ||
      !target.enabled || target.map_id != map_id ||
      (phase == TransportPhase::ToWaypoint && target.type != "waypoint")) {
    error = "transport target point is unavailable or does not match mapId";
    return false;
  }

  const auto goal = waypointPose(target);

  latest_path_ = PlannedPath();
  latest_path_.project_id = task.project_id;
  latest_path_.task_id = task.task_id;
  latest_path_.map_id = map_id;
  latest_path_.stamp = goal.header.stamp;
  latest_path_.continuous_waypoints = !vias.empty();
  latest_path_.points = vias;
  latest_path_.points.push_back(goal);
  task.map_id = map_id;
  task_manager_.setTaskConfig(task);
  task_manager_.setPlannedPath(latest_path_);
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    transport_phase_ = phase;
    active_route_point_id_ = target.id;
    active_route_point_type_ = target.type;
  }
  ROS_INFO_STREAM("Transport target prepared without scheduler path planning: task_id="
                  << task.task_id << " map_id=" << map_id
                  << " point_id=" << target_point_id
                  << " transit_points=" << vias.size()
                  << " x=" << target.pose.x << " y=" << target.pose.y);
  error = "ok";
  return true;
}

void SchedulerNode::handleTransportLegCompleted() {
  TransportPhase phase;
  TaskConfig workflow;
  std::size_t target_index;
  {
    std::lock_guard<std::mutex> lock(transport_mutex_);
    phase = transport_phase_;
    workflow = transport_task_;
    target_index = unloading_index_;
  }
  if (phase == TransportPhase::ToWaypoint) {
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      current_point_id_ = active_route_point_id_;
    }
    std::string error;
    if (!prepareNextWaypoint(error) || !startPlannedPath()) {
      handleElevatorFailure(error.empty() || error == "ok" ? "waypoint navigation could not start" : error, 0);
    }
  } else if (phase == TransportPhase::ToElevatorExit) {
    std::string error;
    if (!finishConfiguredElevatorExit(error)) {
      handleElevatorFailure(error.empty() || error == "ok" ? "navigation after elevator exit could not start" : error, 0);
    }
  } else if (phase == TransportPhase::ToLoading) {
    bool all_completed = false;
    bool stop_return_completed = false;
    std::string stop_reason;
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      current_point_id_ = workflow.loading_point_id;
      pending_target_map_id_.clear();
      TaskPoint loading;
      if (task_points_.get(workflow.project_id, workflow.loading_point_id, loading)) current_map_id_ = loading.map_id;
      stop_return_completed = return_to_loading_requested_;
      if (stop_return_completed) {
        stop_reason = return_to_loading_reason_;
        return_to_loading_requested_ = false;
        return_to_loading_reason_.clear();
        transport_phase_ = TransportPhase::None;
        transport_task_active_ = false;
      } else {
        std::size_t index = unloading_index_;
        int completed = unloading_completed_count_;
        while (index < workflow.unloading_targets.size() &&
               completed >= workflow.unloading_targets[index].repeat) {
          ++index;
          completed = 0;
        }
        all_completed = index >= workflow.unloading_targets.size();
        transport_phase_ = all_completed ? TransportPhase::None : TransportPhase::WaitingLoading;
        if (all_completed) transport_task_active_ = false;
      }
    }
    if (stop_return_completed) {
      task_manager_.stop((stop_reason.empty() ? "task_stop" : stop_reason) +
                         ": returned_to_loading_point");
      ROS_INFO_STREAM("Task stop return completed at loading point: point_id="
                      << workflow.loading_point_id);
    } else if (all_completed) {
      task_manager_.setOperationState(OperationState::Loading);
      task_manager_.complete("all_unloading_cycles_completed");
    } else {
      task_manager_.pauseFor(OperationState::Loading, "waiting_for_loading_continue");
    }
  } else if (phase == TransportPhase::ToUnloading) {
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      current_point_id_ = workflow.unloading_targets[target_index].point_id;
      pending_target_map_id_.clear();
      transport_phase_ = TransportPhase::WaitingUnloading;
    }
    task_manager_.pauseFor(OperationState::Unloading, "waiting_for_unloading_continue");
  } else if (phase == TransportPhase::ToParkingForUnloading) {
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      if (elevator_.enabled()) {
        std::lock_guard<std::mutex> elevator_lock(elevator_mutex_);
        current_point_id_ = selected_source_elevator_.point_id;
      } else {
        parkingPointForMap(current_map_id_, current_point_id_);
      }
      transport_phase_ = TransportPhase::WaitingParkingForUnloading;
    }
    task_manager_.pauseFor(OperationState::Parking,
                           "vehicle_at_parking_waiting_for_elevator");
    std::string elevator_error;
    if (!startElevatorPickup(elevator_error)) {
      handleElevatorFailure(elevator_error, 0);
    }
  } else if (phase == TransportPhase::ToParkingForLoading) {
    {
      std::lock_guard<std::mutex> lock(transport_mutex_);
      if (elevator_.enabled()) {
        std::lock_guard<std::mutex> elevator_lock(elevator_mutex_);
        current_point_id_ = selected_source_elevator_.point_id;
      } else {
        parkingPointForMap(current_map_id_, current_point_id_);
      }
      transport_phase_ = TransportPhase::WaitingParkingForLoading;
    }
    task_manager_.pauseFor(OperationState::Parking,
                           "vehicle_at_parking_waiting_for_elevator");
    std::string elevator_error;
    if (!startElevatorPickup(elevator_error)) {
      handleElevatorFailure(elevator_error, 0);
    }
  } else if (phase == TransportPhase::EnteringElevator) {
    std::string elevator_error;
    if (elevator_door_gate_ && !checkElevatorDoorEntry(true, elevator_error)) {
      handleElevatorFailure(elevator_error, 0);
      return;
    }
    task_manager_.pauseFor(OperationState::Parking,
                           "vehicle_entered_elevator");
    if (!startElevatorTravel(elevator_error)) {
      handleElevatorFailure(elevator_error, 0);
    }
  } else if (phase == TransportPhase::ExitingElevator) {
    task_manager_.pauseFor(OperationState::Parking,
                           "vehicle_exited_elevator_switching_map");
    std::string dispatch_error;
    if (!dispatchAfterElevatorExit(dispatch_error)) {
      handleElevatorFailure(dispatch_error, 0);
    }
  }
  updateTransportRuntimeStatus();
}

void SchedulerNode::updateTransportRuntimeStatus() {
  std::lock_guard<std::mutex> lock(transport_mutex_);
  std::string unloading_point;
  int target_count = 0;
  std::string target_floor;
  if (unloading_index_ < transport_task_.unloading_targets.size()) {
    const auto& target = transport_task_.unloading_targets[unloading_index_];
    unloading_point = target.point_id;
    target_count = target.repeat;
    TaskPoint point;
    if (task_points_.get(transport_task_.project_id, target.point_id, point)) {
      target_floor = map_service_.mapFloorId(transport_task_.project_id, point.map_id);
    }
  }
  if (!pending_target_map_id_.empty()) {
    target_floor = map_service_.mapFloorId(transport_task_.project_id, pending_target_map_id_);
  }
  task_manager_.setWorkflowStatus(current_point_id_,
                                  transport_task_active_ ? active_route_point_id_ : "",
                                  transport_task_active_ ? active_route_point_type_ : "",
                                  unloading_point,
                                  map_service_.mapFloorId(transport_task_.project_id, current_map_id_), target_floor,
                                  unloading_index_, unloading_completed_count_, target_count);
}

}  // namespace tile_scheduler_cpp

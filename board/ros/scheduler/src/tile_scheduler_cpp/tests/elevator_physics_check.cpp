// Test-only service that drives the real scheduler ElevatorClient API.
#include "tile_scheduler_cpp/elevator_client.hpp"
#include <curl/curl.h>
#include <std_srvs/Trigger.h>

extern "C" CURLcode __wrap_curl_easy_perform(CURL*) {
  ROS_FATAL("Physical simulation attempted an HTTP request");
  std::abort();
}

int main(int argc, char** argv) {
  ros::init(argc, argv, "elevator_physics_check");
  ros::NodeHandle nh("~");
  nh.setParam("simulation", true);
  nh.setParam("sim_elevator_physical", true);
  nh.setParam("elevator_travel_timeout_sec", 30.0);
  tile_scheduler_cpp::ElevatorClient lift(nh);
  const std::string robot = "test-car", cage = "test-hoist";
  int64_t reservation = 0;
  std::atomic<bool> cancel{false};
  using Trigger = std_srvs::Trigger;
  const auto prepare = nh.advertiseService<Trigger::Request, Trigger::Response>(
      "prepare_f1", [&](auto&, auto& result) {
        result.success = lift.prepareAtFloor(robot, cage, "F1", cancel, reservation, result.message);
        return true;
      });
  const auto up = nh.advertiseService<Trigger::Request, Trigger::Response>(
      "travel_f2", [&](auto&, auto& result) {
        result.success = lift.travelToFloor(robot, cage, "F2", reservation, cancel, result.message);
        return true;
      });
  const auto release = nh.advertiseService<Trigger::Request, Trigger::Response>(
      "release", [&](auto&, auto& result) {
        result.success = lift.completeTask(reservation, result.message);
        return true;
      });
  ros::spin();
  return 0;
}

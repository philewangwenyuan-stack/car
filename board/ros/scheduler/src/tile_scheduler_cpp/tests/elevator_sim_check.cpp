#include "tile_scheduler_cpp/elevator_client.hpp"
#include <curl/curl.h>
#include <iostream>
#include <stdexcept>

int http_calls = 0;
extern "C" CURLcode __wrap_curl_easy_perform(CURL*) {
  ++http_calls;
  return CURLE_COULDNT_CONNECT;  // never send any HTTP, including on test failure
}
void require(bool value, const std::string& reason) {
  if (!value) throw std::runtime_error(reason);
}
int main(int argc, char** argv) {
  ros::init(argc, argv, "elevator_sim_check");
  ros::NodeHandle nh("~");
  try {
    nh.setParam("simulation", true);
    nh.setParam("elevator_enabled", true);
    nh.setParam("elevator_base_url", "https://real-elevator.invalid");
    nh.setParam("sim_elevator_travel_sec", .25);
    tile_scheduler_cpp::ElevatorClient client(nh);
    client.setRequestToken("TEST-NOT-A-REAL-TOKEN");
    require(client.enabled() && client.simulated(), "simulation must be usable");
    tile_scheduler_cpp::ElevatorClient::RealtimeStatus status;
    std::string error;
    std::atomic<bool> cancel{false};
    int64_t id = 0, same_id = 0;
    require(client.queryRealtimeStatus("LIFT-A",status,error),error);
    require(status.resource_status=="0" && status.current_floor=="1", "initial state");
    require(client.prepareAtFloor("ROBOT-A","LIFT-A","F2",cancel,id,error),error);
    require(client.queryRealtimeStatus("LIFT-A",status,error),error);
    require(status.current_floor=="2" && status.door_status=="3" && status.current_holder=="ROBOT-A", "pickup/door feedback");
    require(client.reserveTask("ROBOT-A","LIFT-A",cancel,same_id,error) && same_id==id,"reservation reconciliation");
    require(client.travelToFloor("ROBOT-A","LIFT-A","B1",id,cancel,error),error);
    require(client.queryRealtimeStatus("LIFT-A",status,error),error);
    require(status.current_floor=="-1" && status.door_status=="3", "travel/door feedback");
    cancel.store(true);
    require(!client.callFloorAndWait("ROBOT-A","LIFT-A","F9",false,cancel,error), "cancel must not succeed");
    require(client.completeTask(id,error),error);
    require(client.completeTask(id,error),error);
    require(client.queryRealtimeStatus("LIFT-A",status,error),error);
    require(status.resource_status=="0" && status.current_holder.empty(), "release feedback");
    require(client.queryRealtimeStatus("LIFT-B",status,error) && status.current_floor=="1", "device isolation");
    // A private false flag cannot bypass the global simulation routing boundary.
    nh.setParam("simulation", false);
    nh.setParam("elevator_enabled", false);
    ros::param::set("/transcar/simulation", true);
    tile_scheduler_cpp::ElevatorClient global_guard(nh);
    global_guard.setRequestToken("TEST-NOT-A-REAL-TOKEN");
    require(global_guard.enabled() && global_guard.simulated(), "global simulation guard");
    require(global_guard.queryRealtimeStatus("REAL-NAME",status,error),error);
    // Real mode with its switch disabled retains the existing no-request behavior.
    ros::param::set("/transcar/simulation", false);
    nh.setParam("elevator_retry_count",1);
    tile_scheduler_cpp::ElevatorClient disabled(nh);
    require(!disabled.enabled() && !disabled.simulated(), "real disabled mode");
    require(!disabled.queryRealtimeStatus("LIFT-A",status,error), "disabled real query");
    require(http_calls==0,"an elevator request reached the HTTP implementation");
    std::cout << "{\"passed\":true,\"http_requests\":" << http_calls
              << ",\"checks\":[\"reserve\",\"arrive\",\"door\",\"travel\",\"release\",\"cancel\",\"isolation\",\"global_guard\",\"real_disabled\"]}" << std::endl;
  } catch (const std::exception& error) {
    std::cerr << error.what() << std::endl;
    return 1;
  }
  return 0;
}

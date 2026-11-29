#pragma once

#include <ros/ros.h>
#include <tile_scheduler_cpp/SimElevator.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <map>
#include <chrono>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

class ElevatorClient {
public:
  struct RealtimeStatus {
    std::string device_number;
    std::string door_status;
    std::string move_status;
    std::string service_status;
    std::string resource_status;
    std::string current_floor;
    std::string target_floor;
    std::string run_mode;
    std::string raw_move_status;
    std::string current_holder;
    uint64_t use_start_at_ms{0};
    std::vector<std::string> waiting_robot_queue;
  };

  explicit ElevatorClient(ros::NodeHandle& nh);

  bool enabled() const { return enabled_; }
  bool simulated() const { return simulation_; }
  bool hasGazeboElevator() const { return physical_elevator_; }
  static const char* gazeboDeviceCode() { return "construction_elevator_proxy"; }
  bool gazeboPanelCommand(uint8_t command, uint8_t floor,
                          SimElevator::Response& status, bool& reserved,
                          std::string& error) const;
  void setRequestToken(const std::string& token);
  const std::string& defaultDeviceCode() const { return device_code_; }
  const std::string& userDeviceCode() const { return user_device_code_; }

  bool queryRealtimeStatus(const std::string& elevator_device_code,
                           RealtimeStatus& status,
                           std::string& error) const;
  bool reserveTask(const std::string& user_device_code,
                   const std::string& elevator_device_code,
                   const std::atomic<bool>& cancel,
                   int64_t& task_id,
                   std::string& error) const;
  bool callFloorAndWait(const std::string& user_device_code,
                        const std::string& elevator_device_code,
                        const std::string& floor,
                        bool switch_robot_mode,
                        const std::atomic<bool>& cancel,
                        std::string& error) const;
  bool openDoorAndWait(const std::string& user_device_code,
                       const std::string& elevator_device_code,
                       const std::atomic<bool>& cancel,
                       std::string& error) const;
  bool closeDoorAndWait(const std::string& user_device_code,
                        const std::string& elevator_device_code,
                        const std::atomic<bool>& cancel,
                        std::string& error) const;
  bool prepareAtFloor(const std::string& user_device_code,
                      const std::string& elevator_device_code,
                      const std::string& floor,
                      const std::atomic<bool>& cancel,
                      int64_t& task_id,
                      std::string& error) const;
  bool travelToFloor(const std::string& user_device_code,
                     const std::string& elevator_device_code,
                     const std::string& floor,
                     int64_t task_id,
                     const std::atomic<bool>& cancel,
                     std::string& error) const;
  bool completeTask(int64_t task_id, std::string& error) const;

private:
  struct HttpResult {
    bool success{false};
    long status{0};
    std::string body;
    std::string error;
  };

  HttpResult request(const std::string& method,
                     const std::string& endpoint,
                     const std::string& body = "") const;
  bool waitForApplied(int64_t task_id,
                      const std::atomic<bool>& cancel,
                      std::string& error) const;
  bool sendControl(const std::string& user_device_code,
                   const std::string& elevator_device_code,
                   const std::string& method,
                   const std::string& field,
                   const std::string& value,
                   std::string& error) const;
  bool queryRuntimeData(const std::string& elevator_device_code,
                        RealtimeStatus& status,
                        std::string& error) const;
  bool queryRealtimeStatusOnce(const std::string& elevator_device_code,
                               RealtimeStatus& status,
                               std::string& error) const;
  bool queryActiveTask(const std::string& user_device_code,
                       const std::string& elevator_device_code,
                       int64_t& task_id,
                       std::string& error) const;
  bool ensureRobotMode(const std::string& user_device_code,
                       const std::string& elevator_device_code,
                       const std::atomic<bool>& cancel,
                       std::string& error) const;
  HttpResult simulatedRequest(const std::string& method, const std::string& endpoint,
                              const std::string& body) const;
  struct SimLift {
    std::string floor{"1"}, target{"1"}, door{"1"}, mode{"13"}, holder;
    std::chrono::steady_clock::time_point arrival{};
    bool moving{false};
  };
  struct SimTask { std::string user, device, status{"3"}; };
  bool simulation_{false};
  bool physical_elevator_{false};
  mutable ros::ServiceClient physical_elevator_client_;
  double simulated_travel_sec_{1.0};
  mutable std::mutex sim_mutex_;
  mutable std::map<std::string, SimLift> sim_lifts_;
  mutable std::map<int64_t, SimTask> sim_tasks_;
  mutable int64_t next_sim_task_{1};
  bool enabled_{false};
  std::string base_url_{"https://cloud.dev.pkpm.cn/bimserver/map/v3"};
  mutable std::mutex request_token_mutex_;
  std::string request_token_;
  std::string device_code_;
  std::string user_device_code_{"XM00013326072415543179801"};
  int timeout_sec_{15};
  double poll_period_sec_{2.0};
  double apply_timeout_sec_{300.0};
  double travel_timeout_sec_{300.0};
  int retry_count_{5};
  double retry_interval_sec_{10.0};
};

}  // namespace tile_scheduler_cpp

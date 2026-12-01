#pragma once

#include "tile_scheduler_cpp/modbus_tcp_client.hpp"
#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>
#include <geometry_msgs/Twist.h>
#include <std_msgs/Bool.h>
#include <std_msgs/Int16MultiArray.h>

#include "tile_scheduler_cpp/velocity_trace.hpp"
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace tile_scheduler_cpp {

class ChassisController {
public:
  explicit ChassisController(ros::NodeHandle& nh);
  ~ChassisController();

  void traceContext(const TaskRuntimeStatus&, const RobotStatus&, const PlannedPath&);
  void setTaskEnabled(bool enabled);
  void setControlMode(int mode);
  void stopMotion();
  void publishManualDrive(double remote_x, double remote_y, double speed_ratio, double max_speed_mps);
  void setManualSpeedLimit(double speed_mps);
  void setLightingCommand(uint16_t command);
  void requestFaultReset();
  void setCylinderCommand(uint16_t command);
  void triggerEmergencyStopCommand();
  bool consumeEmergencyStopCleared();
  bool setBrakePosition(double position);

  bool modbusEnabled() const { return modbus_enabled_; }
  bool connected() const { return modbus_connected_.load(); }
  std::vector<uint16_t> latestStatusRegisters() const;
  ChassisTelemetry latestTelemetry() const;

private:
  void onNavigationCommand(const geometry_msgs::Twist::ConstPtr& msg);
  ros::Subscriber navigation_command_sub_;
  void workerLoop();
  void publishConnection(bool connected);
  static uint16_t encodeSigned(double value, double scale);
  static int16_t decodeSigned(uint16_t value);

  ros::Publisher modbus_connected_pub_;
  ros::Publisher modbus_status_pub_;
  ros::Publisher wheel_twist_pub_;
  ros::Publisher navigation_wheels_pub_;
  double navigation_wheel_radius_{0.0};
  double lio_wheel_linear_variance_{0.04};

  VelocityTrace trace_;
  RobotStatus previous_trace_pose_;
  std::string trace_map_;
  bool modbus_enabled_{true};
  std::string modbus_host_{"192.168.6.6"};
  int modbus_port_{502};
  int modbus_unit_id_{1};
  int modbus_timeout_ms_{200};
  double modbus_poll_hz_{5.0};
  bool modbus_raw_log_enabled_{true};
  std::string modbus_raw_log_file_{"temp/logs/modbus_tcp.log"};
  double modbus_reconnect_sec_{1.0};
  double modbus_command_timeout_sec_{1.0};
  double manual_zero_write_duration_sec_{2.0};
  double cylinder_command_timeout_sec_{1.0};
  double auxiliary_command_expiry_sec_{2.0};
  double fault_reset_hold_sec_{1.0};
  double modbus_heartbeat_period_sec_{0.1};
  std::string modbus_address_mode_{"zero_based"};
  bool modbus_use_document_address_{false};
  int command_start_address_{0};       // 40001
  int command_register_count_{19};     // D800..D818
  int status_start_address_{29};       // 40030
  int status_register_count_{29};      // 40030..40058
  double speed_register_scale_{100.0};
  double steering_register_scale_{100.0};
  int automatic_speed_sign_{-1};
  int automatic_steering_sign_{-1};
  int motion_register_words_{1};
  double brake_register_scale_{1000.0};
  double battery_register_scale_{1.0};
  int system_status_offset_{1};
  int run_status_offset_{2};
  int operation_mode_offset_{3};
  int brake_status_offset_{-1};
  int left_wheel_speed_status_offset_{4};
  int right_wheel_speed_status_offset_{6};
  int steering_status_offset_{8};
  int cylinder_status_offset_{10};
  int battery_status_offset_{12};
  int lighting_status_offset_{16};
  double max_speed_mps_{3.0};
  double max_steering_rad_{0.7};
  int task_mode_value_{2};
  int manual_mode_value_{1};

  double manual_speed_limit_mps_{0.15};
  double manual_forward_sign_{1.0};
  double manual_steering_sign_{1.0};
  mutable std::mutex command_mutex_;
  double target_speed_mps_{0.0};
  double target_steering_rad_{0.0};
  double brake_position_{0.0};
  uint16_t lighting_command_{0};
  uint64_t lighting_command_generation_{0};
  ros::WallTime last_lighting_command_time_;
  uint16_t fault_reset_command_{0};
  uint64_t fault_reset_generation_{0};
  ros::WallTime last_fault_reset_command_time_;
  uint16_t cylinder_command_{0};
  ros::WallTime last_cylinder_command_time_;
  uint64_t emergency_stop_command_generation_{0};
  int requested_mode_{2};
  bool task_enabled_{false};
  bool manual_control_enabled_{false};
  ros::WallTime last_command_time_;

  mutable std::mutex status_mutex_;
  std::vector<uint16_t> latest_status_registers_;
  std::unique_ptr<ModbusTcpClient> modbus_client_;
  std::atomic<bool> worker_running_{false};
  std::atomic<bool> modbus_connected_{false};
  std::atomic<bool> emergency_stop_latched_{false};
  std::atomic<bool> awaiting_emergency_stop_clear_{false};
  std::atomic<bool> emergency_stop_cleared_event_{false};
  std::thread worker_;
};

}  // namespace tile_scheduler_cpp

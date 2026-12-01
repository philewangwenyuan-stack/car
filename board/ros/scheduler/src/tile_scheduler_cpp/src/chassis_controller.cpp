#include "tile_scheduler_cpp/chassis_controller.hpp"

#include <algorithm>
#include <arpa/inet.h>
#include <chrono>
#include <geometry_msgs/TwistWithCovarianceStamped.h>
#include <sensor_msgs/JointState.h>
#include <cmath>
#include <iomanip>
#include <limits>
#include <sstream>
#include <stdexcept>

namespace tile_scheduler_cpp {
namespace {

double clampValue(double value, double minimum, double maximum) {
  return std::max(minimum, std::min(maximum, value));
}

}  // namespace

ChassisController::ChassisController(ros::NodeHandle& nh) {
  nh.param<double>("manual_speed_limit_mps", manual_speed_limit_mps_, 0.15);
  bool app_simulation = false;
  nh.param("simulation", app_simulation, false);
  if (app_simulation) {
    nh.param("sim_app_manual_forward_sign", manual_forward_sign_, 1.0);
    nh.param("sim_app_manual_steering_sign", manual_steering_sign_, 1.0);
    manual_steering_sign_ = manual_steering_sign_ < 0 ? -1.0 : 1.0;
  }
  manual_forward_sign_ = manual_forward_sign_ < 0.0 ? -1.0 : 1.0;

  nh.param<bool>("chassis_modbus_tcp_enabled", modbus_enabled_, true);
  nh.param<std::string>("chassis_modbus_tcp_host", modbus_host_, "192.168.6.6");
  nh.param<int>("chassis_modbus_tcp_port", modbus_port_, 502);
  nh.param<int>("chassis_modbus_tcp_unit_id", modbus_unit_id_, 1);
  nh.param<int>("chassis_modbus_tcp_timeout_ms", modbus_timeout_ms_, 200);
  nh.param<double>("chassis_modbus_tcp_poll_hz", modbus_poll_hz_, 5.0);
  nh.param<bool>("chassis_modbus_raw_log_enabled", modbus_raw_log_enabled_, true);
  nh.param<std::string>("chassis_modbus_raw_log_file", modbus_raw_log_file_,
                        "temp/logs/modbus_tcp.log");
  nh.param<double>("chassis_modbus_tcp_reconnect_sec", modbus_reconnect_sec_, 1.0);
  nh.param<double>("chassis_modbus_command_timeout_sec", modbus_command_timeout_sec_, 1.0);
  nh.param<double>("chassis_modbus_manual_zero_write_duration_sec", manual_zero_write_duration_sec_, 2.0);
  nh.param<double>("chassis_modbus_cylinder_command_timeout_sec", cylinder_command_timeout_sec_, 1.0);
  nh.param<double>("chassis_modbus_auxiliary_command_expiry_sec", auxiliary_command_expiry_sec_, 2.0);
  nh.param<double>("chassis_modbus_fault_reset_hold_sec", fault_reset_hold_sec_, 1.0);
  nh.param<double>("chassis_modbus_heartbeat_period_sec", modbus_heartbeat_period_sec_, 0.1);
  nh.param<std::string>("chassis_modbus_address_mode", modbus_address_mode_, "zero_based");
  nh.param<bool>("chassis_modbus_use_document_address", modbus_use_document_address_, false);
  if (modbus_address_mode_ == "document") {
    modbus_use_document_address_ = true;
  } else if (modbus_address_mode_ == "plc") {
    modbus_use_document_address_ = false;
  } else {
    modbus_address_mode_ = modbus_use_document_address_ ? "document" : "zero_based";
  }
  nh.param<int>("chassis_modbus_command_start_address", command_start_address_,
                modbus_address_mode_ == "plc" ? 800 : (modbus_use_document_address_ ? 40001 : 0));
  nh.param<int>("chassis_modbus_command_register_count", command_register_count_, 19);
  nh.param<int>("chassis_modbus_status_start_address", status_start_address_,
                modbus_address_mode_ == "plc" ? 830 : (modbus_use_document_address_ ? 40030 : 29));
  nh.param<int>("chassis_modbus_status_register_count", status_register_count_, 29);
  nh.param<double>("chassis_modbus_speed_scale", speed_register_scale_, 100.0);
  nh.param<double>("chassis_modbus_steering_scale", steering_register_scale_, 100.0);
  nh.param("chassis_modbus_automatic_speed_sign", automatic_speed_sign_, -1);
  nh.param("chassis_modbus_automatic_steering_sign", automatic_steering_sign_, -1);
  nh.param("chassis_modbus_motion_register_words", motion_register_words_, 1);
  if ((automatic_speed_sign_ != -1 && automatic_speed_sign_ != 1) ||
      (automatic_steering_sign_ != -1 && automatic_steering_sign_ != 1) ||
      (motion_register_words_ != 1 && motion_register_words_ != 2)) {
    throw std::invalid_argument("PLC motion encoding requires signs of -1 or 1 and a register width of 1 or 2 words");
  }
  ROS_INFO_STREAM("PLC motion encoding: words=" << motion_register_words_
                  << " automatic_speed_sign=" << automatic_speed_sign_
                  << " automatic_steering_sign=" << automatic_steering_sign_);
  nh.param<double>("chassis_modbus_brake_scale", brake_register_scale_, 1000.0);
  nh.param<double>("chassis_modbus_battery_scale", battery_register_scale_, 1.0);
  nh.param<int>("chassis_modbus_system_status_offset", system_status_offset_, 1);
  nh.param<int>("chassis_modbus_run_status_offset", run_status_offset_, 2);
  nh.param<int>("chassis_modbus_operation_mode_offset", operation_mode_offset_, 3);
  nh.param<int>("chassis_modbus_brake_status_offset", brake_status_offset_, -1);
  nh.param<int>("chassis_modbus_left_wheel_speed_status_offset", left_wheel_speed_status_offset_, 4);
  nh.param<int>("chassis_modbus_wheel_speed_status_offset", left_wheel_speed_status_offset_,
                left_wheel_speed_status_offset_);
  nh.param<int>("chassis_modbus_right_wheel_speed_status_offset", right_wheel_speed_status_offset_, 6);
  nh.param<int>("chassis_modbus_steering_status_offset", steering_status_offset_, 8);
  nh.param<int>("chassis_modbus_cylinder_status_offset", cylinder_status_offset_, 10);
  nh.param<int>("chassis_modbus_battery_status_offset", battery_status_offset_, 12);
  nh.param<int>("chassis_modbus_lighting_status_offset", lighting_status_offset_, 16);
  nh.param<double>("chassis_modbus_max_speed_mps", max_speed_mps_, 3.0);
  nh.param<double>("chassis_modbus_max_steering_rad", max_steering_rad_, 0.7);
  nh.param<int>("chassis_modbus_task_mode_value", task_mode_value_, 2);
  nh.param<int>("chassis_modbus_manual_mode_value", manual_mode_value_, 1);

  modbus_port_ = std::max(1, modbus_port_);
  modbus_unit_id_ = std::max(0, std::min(255, modbus_unit_id_));
  modbus_poll_hz_ = std::max(1.0, modbus_poll_hz_);
  modbus_reconnect_sec_ = std::max(0.1, modbus_reconnect_sec_);
  modbus_command_timeout_sec_ = std::max(0.05, modbus_command_timeout_sec_);
  manual_zero_write_duration_sec_ = std::max(modbus_command_timeout_sec_, manual_zero_write_duration_sec_);
  cylinder_command_timeout_sec_ = std::max(0.05, cylinder_command_timeout_sec_);
  auxiliary_command_expiry_sec_ = std::max(cylinder_command_timeout_sec_, auxiliary_command_expiry_sec_);
  fault_reset_hold_sec_ = std::max(0.1, fault_reset_hold_sec_);
  modbus_heartbeat_period_sec_ = std::max(0.05, modbus_heartbeat_period_sec_);
  command_register_count_ = std::max(19, std::min(123, command_register_count_));
  status_register_count_ = std::max(1, std::min(125, status_register_count_));
  speed_register_scale_ = std::max(1.0, speed_register_scale_);
  steering_register_scale_ = std::max(1.0, steering_register_scale_);
  brake_register_scale_ = std::max(1.0, brake_register_scale_);
  battery_register_scale_ = std::max(1e-9, battery_register_scale_);
  last_command_time_ = ros::WallTime::now();
  last_lighting_command_time_ = ros::WallTime(0);
  last_fault_reset_command_time_ = ros::WallTime(0);
  last_cylinder_command_time_ = ros::WallTime(0);

  modbus_connected_pub_ = nh.advertise<std_msgs::Bool>("/tile_chassis/modbus_connected", 1, true);
  modbus_status_pub_ = nh.advertise<std_msgs::Int16MultiArray>("/tile_chassis/status_registers", 1);
  bool simulation = false;
  nh.param<bool>("simulation", simulation, false);
  if (!simulation && modbus_enabled_ && nh.getParam("/vehicle/wheel_radius", navigation_wheel_radius_) &&
      std::isfinite(navigation_wheel_radius_) && navigation_wheel_radius_ > 0.0) {
    navigation_wheels_pub_ = nh.advertise<sensor_msgs::JointState>("/chassis/navigation_wheels", 5);
  }
  if (!simulation && modbus_enabled_ && nh.param("lio_wheel_fusion_localization", false)) {
    nh.param("lio_wheel_linear_variance", lio_wheel_linear_variance_, lio_wheel_linear_variance_);
    if (std::isfinite(lio_wheel_linear_variance_) && lio_wheel_linear_variance_ > 0.0 &&
        lio_wheel_linear_variance_ < 1e6) {
      wheel_twist_pub_ = nh.advertise<geometry_msgs::TwistWithCovarianceStamped>(
          "/chassis/wheel_twist", 5);
    } else {
      ROS_ERROR("Invalid lio_wheel_linear_variance; wheel observations are disabled");
    }
  }
  std::string simulation_host;
  nh.param<std::string>("simulation_plc_host", simulation_host, "127.0.0.1");
  in_addr simulator_address{};
  if (simulation && inet_pton(AF_INET, modbus_host_.c_str(), &simulator_address) != 1) {
    throw std::runtime_error("Simulation PLC requires an explicit IPv4 address");
  }
  if (simulation && (modbus_host_ != simulation_host || modbus_host_ == "192.168.6.6" || modbus_port_ != 1502)) {
    throw std::runtime_error("Simulation PLC endpoint rejected: explicit simulator host and port 1502 required");
  }
  navigation_command_sub_ = nh.subscribe("/cmd_vel", 1, &ChassisController::onNavigationCommand, this);
  if (modbus_enabled_) {
    modbus_client_.reset(new ModbusTcpClient(
        modbus_host_, modbus_port_, static_cast<uint8_t>(modbus_unit_id_), modbus_timeout_ms_,
        modbus_raw_log_enabled_, modbus_raw_log_file_));
    trace_.start(boost::filesystem::absolute(modbus_raw_log_file_).parent_path().string());
    worker_running_.store(true);
    worker_ = std::thread(&ChassisController::workerLoop, this);
    ROS_INFO_STREAM("Chassis Modbus TCP enabled: host=" << modbus_host_ << ":" << modbus_port_
                    << " unit_id=" << modbus_unit_id_ << " poll_hz=" << modbus_poll_hz_
                    << " address_mode=" << modbus_address_mode_
                    << " command_start=" << command_start_address_
                    << " status_start=" << status_start_address_
                    << " raw_log="
                    << (modbus_raw_log_enabled_ ? modbus_raw_log_file_ : "disabled"));
  } else {
    publishConnection(false);
    ROS_WARN("Chassis Modbus TCP disabled; TileCarrier will not send chassis motion commands");
  }
}

ChassisController::~ChassisController() {
  worker_running_.store(false);
  if (modbus_client_) {
    modbus_client_->close();
  }
  if (worker_.joinable()) {
    worker_.join();
  }
}

void ChassisController::traceContext(const TaskRuntimeStatus& task, const RobotStatus& robot,
                                     const PlannedPath& path) {
  auto quoted = [](const std::string& text) {
    std::string field = "\"";
    for (char ch : text) { if (ch == '"') field += '"'; field += ch; }
    return field + '"';
  };
  static const char* states[] = {"idle","mapping","planning","ready","running","paused","stopped","completed","error"};
  static const char* operations[] = {"idle","loading","unloading","transporting","returning","parking"};
  std::ostringstream state, data;
  state << quoted(task.task_id) << ',' << quoted(task.current_floor_id) << ',' << quoted(task.route_point_id)
        << ',' << states[static_cast<int>(task.state)] << ',' << operations[static_cast<int>(task.operation_state)]
        << ',' << quoted(task.reason);
  const bool fresh = robot.has_pose && robot.radar_localization_ready && !robot.stamp.isZero() &&
      std::abs((ros::Time::now()-robot.stamp).toSec()) < 1.0;
  data << robot.stamp.toNSec() << ',';
  if (fresh && task.state == SchedulerState::Running && task.current_path_index < path.points.size()) {
    const auto& goal = path.points[task.current_path_index].pose;
    const auto& q = goal.orientation;
    const double yaw = std::atan2(2*(q.w*q.z+q.x*q.y),1-2*(q.y*q.y+q.z*q.z)) - robot.pose.theta;
    data << std::hypot(goal.position.x-robot.pose.x,goal.position.y-robot.pose.y) << ','
         << std::atan2(std::sin(yaw),std::cos(yaw));
  } else data << ',';
  data << ',';
  const double dt = (robot.stamp-previous_trace_pose_.stamp).toSec();
  if (fresh && previous_trace_pose_.has_pose && trace_map_ == robot.localization_map_id && dt > 0 && dt < 1) {
    data << ((robot.pose.x-previous_trace_pose_.pose.x)*std::cos(robot.pose.theta) +
             (robot.pose.y-previous_trace_pose_.pose.y)*std::sin(robot.pose.theta))/dt;
  }
  previous_trace_pose_ = robot;
  previous_trace_pose_.has_pose = fresh;
  trace_map_ = robot.localization_map_id;
  trace_.context(state.str(), data.str());
}

void ChassisController::onNavigationCommand(const geometry_msgs::Twist::ConstPtr& msg) {
  trace_.sample("navigation_request", "navigation,,," + std::to_string(msg->linear.x) + ",," +
                std::to_string(msg->angular.z) + ",,,");
  std::lock_guard<std::mutex> lock(command_mutex_);
  if (manual_control_enabled_ || !task_enabled_ || emergency_stop_latched_.load()) return;
  if (!std::isfinite(msg->linear.x) || !std::isfinite(msg->angular.z)) {
    target_speed_mps_ = target_steering_rad_ = 0.0;
    last_command_time_ = ros::WallTime(0);
    return;
  }
  target_speed_mps_ = clampValue(msg->linear.x, -max_speed_mps_, max_speed_mps_);
  target_steering_rad_ = clampValue(msg->angular.z, -max_steering_rad_, max_steering_rad_);
  last_command_time_ = ros::WallTime::now();
}

void ChassisController::setTaskEnabled(bool enabled) {
  {
    std::lock_guard<std::mutex> lock(command_mutex_);
    task_enabled_ = enabled && !emergency_stop_latched_.load();
    requested_mode_ = task_mode_value_;
    last_command_time_ = ros::WallTime::now();
    if (!enabled) {
      target_speed_mps_ = 0.0;
      target_steering_rad_ = 0.0;
    }
  }
}

void ChassisController::setControlMode(int mode) {
  std::lock_guard<std::mutex> lock(command_mutex_);
  manual_control_enabled_ = mode == 1;
  task_enabled_ = !manual_control_enabled_ && !emergency_stop_latched_.load();
  requested_mode_ = manual_control_enabled_ ? manual_mode_value_ : task_mode_value_;
  target_speed_mps_ = 0.0;
  target_steering_rad_ = 0.0;
  last_command_time_ = manual_control_enabled_ ? ros::WallTime::now()
                                               : ros::WallTime(0);
}

void ChassisController::stopMotion() {
  {
    std::lock_guard<std::mutex> lock(command_mutex_);
    target_speed_mps_ = 0.0;
    target_steering_rad_ = 0.0;
    task_enabled_ = false;
    last_command_time_ = ros::WallTime(0);
  }
}

void ChassisController::publishManualDrive(double remote_x,
                                           double remote_y,
                                           double speed_ratio,
                                           double max_speed_mps) {
  const double ratio = clampValue(speed_ratio, 0.0, 1.0);
  const double speed_limit = std::isfinite(max_speed_mps) && max_speed_mps > 0.0
                                 ? max_speed_mps
                                 : manual_speed_limit_mps_;
  std::lock_guard<std::mutex> lock(command_mutex_);
  if (!manual_control_enabled_ || emergency_stop_latched_.load()) {
    return;
  }
  task_enabled_ = false;
  requested_mode_ = manual_mode_value_;
  target_speed_mps_ = manual_forward_sign_ * clampValue(remote_y, -1.0, 1.0) * ratio * speed_limit;
  target_steering_rad_ = manual_steering_sign_ * clampValue(remote_x, -1.0, 1.0) * max_steering_rad_;
  last_command_time_ = ros::WallTime::now();
}

void ChassisController::setManualSpeedLimit(double speed_mps) {
  manual_speed_limit_mps_ = std::max(0.0, speed_mps);
}

void ChassisController::setLightingCommand(uint16_t command) {
  std::lock_guard<std::mutex> lock(command_mutex_);
  lighting_command_ = command;
  ++lighting_command_generation_;
  last_lighting_command_time_ = ros::WallTime::now();
}

void ChassisController::requestFaultReset() {
  std::lock_guard<std::mutex> lock(command_mutex_);
  fault_reset_command_ = 1;
  ++fault_reset_generation_;
  last_fault_reset_command_time_ = ros::WallTime::now();
}

void ChassisController::setCylinderCommand(uint16_t command) {
  std::lock_guard<std::mutex> lock(command_mutex_);
  cylinder_command_ = command;
  last_cylinder_command_time_ = ros::WallTime::now();
}

void ChassisController::triggerEmergencyStopCommand() {
  std::lock_guard<std::mutex> lock(command_mutex_);
  target_speed_mps_ = target_steering_rad_ = 0.0;
  task_enabled_ = false;
  manual_control_enabled_ = false;
  last_command_time_ = ros::WallTime(0);
  emergency_stop_latched_.store(true);
  ++emergency_stop_command_generation_;
}

bool ChassisController::consumeEmergencyStopCleared() {
  return emergency_stop_cleared_event_.exchange(false);
}

bool ChassisController::setBrakePosition(double position) {
  if (!std::isfinite(position) || position < 0.0 || position * brake_register_scale_ > 32767.0) {
    return false;
  }
  std::lock_guard<std::mutex> lock(command_mutex_);
  brake_position_ = position;
  return true;
}

std::vector<uint16_t> ChassisController::latestStatusRegisters() const {
  std::lock_guard<std::mutex> lock(status_mutex_);
  return latest_status_registers_;
}

ChassisTelemetry ChassisController::latestTelemetry() const {
  std::lock_guard<std::mutex> lock(status_mutex_);
  ChassisTelemetry telemetry;
  const auto available = [&](int offset) {
    return offset >= 0 && static_cast<std::size_t>(offset) < latest_status_registers_.size();
  };
  if (!available(system_status_offset_) || !available(left_wheel_speed_status_offset_) ||
      !available(steering_status_offset_) || !available(cylinder_status_offset_)) {
    return telemetry;
  }
  telemetry.valid = true;
  telemetry.system_status = latest_status_registers_[static_cast<std::size_t>(system_status_offset_)];
  if (available(run_status_offset_)) {
    telemetry.run_status = latest_status_registers_[static_cast<std::size_t>(run_status_offset_)];
  }
  if (available(operation_mode_offset_)) {
    telemetry.operation_mode = latest_status_registers_[static_cast<std::size_t>(operation_mode_offset_)];
  }
  if (available(brake_status_offset_)) {
    telemetry.brake_actuator_position =
        decodeSigned(latest_status_registers_[static_cast<std::size_t>(brake_status_offset_)]) /
        brake_register_scale_;
  }
  telemetry.left_wheel_speed_mps =
      decodeSigned(latest_status_registers_[static_cast<std::size_t>(left_wheel_speed_status_offset_)]) /
      speed_register_scale_;
  if (available(right_wheel_speed_status_offset_)) {
    telemetry.right_wheel_speed_mps =
        decodeSigned(latest_status_registers_[static_cast<std::size_t>(right_wheel_speed_status_offset_)]) /
        speed_register_scale_;
  } else {
    telemetry.right_wheel_speed_mps = telemetry.left_wheel_speed_mps;
  }
  telemetry.actual_steering_angle_deg =
      decodeSigned(latest_status_registers_[static_cast<std::size_t>(steering_status_offset_)]);
  telemetry.cylinder_position =
      latest_status_registers_[static_cast<std::size_t>(cylinder_status_offset_)];
  telemetry.battery_valid = available(battery_status_offset_);
  if (telemetry.battery_valid) {
    telemetry.battery_level =
        latest_status_registers_[static_cast<std::size_t>(battery_status_offset_)] /
        battery_register_scale_;
  }
  if (available(lighting_status_offset_)) {
    telemetry.lighting_status =
        latest_status_registers_[static_cast<std::size_t>(lighting_status_offset_)];
  }
  const auto flag = [&](int offset) {
    return available(offset) && latest_status_registers_[static_cast<std::size_t>(offset)] != 0;
  };
  telemetry.device_emergency_fault = flag(18);
  telemetry.remote_emergency_fault = flag(19);
  telemetry.steering_wheel_fault = flag(20);
  telemetry.left_wheel_fault = flag(21);
  telemetry.right_wheel_fault = flag(22);
  telemetry.cylinder_sensor_fault = flag(23);
  telemetry.collision_sensor_triggered = flag(24);
  telemetry.left_front_obstacle_triggered = flag(25);
  telemetry.left_rear_obstacle_triggered = flag(26);
  telemetry.right_front_obstacle_triggered = flag(27);
  telemetry.right_rear_obstacle_triggered = flag(28);
  return telemetry;
}

uint16_t ChassisController::encodeSigned(double value, double scale) {
  const long encoded = std::lround(value * scale);
  const int16_t signed_value = static_cast<int16_t>(std::max(-32768L, std::min(32767L, encoded)));
  return static_cast<uint16_t>(signed_value);
}

int16_t ChassisController::decodeSigned(uint16_t value) {
  return static_cast<int16_t>(value);
}

void ChassisController::publishConnection(bool connected) {
  const bool changed = modbus_connected_.exchange(connected) != connected;
  if (changed || !connected) {
    std_msgs::Bool msg;
    msg.data = connected;
    modbus_connected_pub_.publish(msg);
  }
}

void ChassisController::workerLoop() {
  using Clock = std::chrono::steady_clock;
  const auto period = std::chrono::duration<double>(1.0 / modbus_poll_hz_);
  auto next_cycle = Clock::now();
  auto next_reconnect = Clock::now();
  int last_sent_control_mode = -1;
  uint64_t last_sent_lighting_generation = 0;
  uint64_t active_fault_reset_generation = 0;
  bool fault_reset_high_sent = false;
  Clock::time_point fault_reset_high_time;
  uint64_t processed_emergency_stop_generation = 0;
  uint64_t pending_emergency_stop_generation = 0;
  int emergency_stop_write_attempts = 0;
  bool manual_motion_writes_suspended = false;
  bool cylinder_writes_suspended = true;
  bool last_moving = false;
  uint32_t previous_faults = 0;
  unsigned failures = 0;
  auto next_failure_summary = Clock::now();
  auto logFailure = [&](const std::string& reason) {
    ++failures;
    const auto now = Clock::now();
    if (failures == 1 || now >= next_failure_summary) {
      ROS_WARN_STREAM("Chassis communication failure: " << reason << " consecutive_failures=" << failures);
      next_failure_summary = now + std::chrono::seconds(30);
    }
  };
  auto next_summary = Clock::now();

  while (worker_running_.load() && ros::ok()) {
    next_cycle += std::chrono::duration_cast<Clock::duration>(period);
    try {
      if (!modbus_client_->connected()) {
        if (Clock::now() < next_reconnect) {
          std::this_thread::sleep_until(next_cycle);
          continue;
        }
        if (!modbus_client_->connect()) {
          publishConnection(false);
          next_reconnect = Clock::now() + std::chrono::duration_cast<Clock::duration>(
              std::chrono::duration<double>(modbus_reconnect_sec_));
          logFailure("connect to " + modbus_host_ + ":" + std::to_string(modbus_port_));
          std::this_thread::sleep_until(next_cycle);
          continue;
        }
        publishConnection(true);
        last_sent_control_mode = -1;
        ROS_INFO_STREAM("Chassis Modbus TCP connected: " << modbus_host_ << ":" << modbus_port_);
      }

      double requested_speed = 0.0;
      double speed = 0.0;
      double steering = 0.0;
      uint16_t lighting_command = 0;
      uint64_t lighting_generation = 0;
      double lighting_command_age_sec = 0.0;
      uint16_t fault_reset = 0;
      uint64_t fault_reset_generation = 0;
      double fault_reset_command_age_sec = 0.0;
      uint16_t cylinder_command = 0;
      double cylinder_command_age_sec = 0.0;
      uint64_t emergency_stop_generation = 0;
      bool enabled = false;
      bool stale = true;
      bool manual_mode_active = false;
      double command_age_sec = 0.0;
      bool cylinder_timed_out = false;
      {
        std::lock_guard<std::mutex> lock(command_mutex_);
        const ros::WallTime now = ros::WallTime::now();
        command_age_sec = (now - last_command_time_).toSec();
        stale = command_age_sec > modbus_command_timeout_sec_;
        manual_mode_active = manual_control_enabled_;
        enabled = (manual_control_enabled_ || task_enabled_) && !emergency_stop_latched_.load();
        requested_speed = target_speed_mps_;
        if (!stale && enabled) {
          speed = target_speed_mps_;
          steering = target_steering_rad_;
        }
        lighting_command = lighting_command_;
        lighting_generation = lighting_command_generation_;
        lighting_command_age_sec = (now - last_lighting_command_time_).toSec();
        fault_reset = fault_reset_command_;
        fault_reset_generation = fault_reset_generation_;
        fault_reset_command_age_sec = (now - last_fault_reset_command_time_).toSec();
        cylinder_command_age_sec = (now - last_cylinder_command_time_).toSec();
        if (cylinder_command_ != 0 &&
            cylinder_command_age_sec > cylinder_command_timeout_sec_) {
          cylinder_command_ = 0;
          cylinder_timed_out = true;
        }
        cylinder_command = cylinder_command_;
        emergency_stop_generation = emergency_stop_command_generation_;
      }

      if (cylinder_timed_out) {
        ROS_WARN_STREAM("Cylinder command watchdog timeout after " << cylinder_command_timeout_sec_
                        << "s; writing D810=0");
      }
      const uint16_t command_start = static_cast<uint16_t>(command_start_address_);
      if (emergency_stop_generation != processed_emergency_stop_generation) {
        if (pending_emergency_stop_generation != emergency_stop_generation) {
          pending_emergency_stop_generation = emergency_stop_generation;
          emergency_stop_write_attempts = 0;
        }
        ++emergency_stop_write_attempts;
        try {
          modbus_client_->writeSingleRegister(
              static_cast<uint16_t>(command_start + 18), 1);                                       // D818 emergency stop
          processed_emergency_stop_generation = emergency_stop_generation;
          pending_emergency_stop_generation = 0;
          emergency_stop_write_attempts = 0;
          ROS_WARN("Chassis emergency stop command written successfully: D818=1");
        } catch (const std::exception& exc) {
          if (emergency_stop_write_attempts >= 3) {
            processed_emergency_stop_generation = emergency_stop_generation;
            pending_emergency_stop_generation = 0;
            ROS_ERROR_STREAM("Chassis emergency stop D818=1 failed after 3 attempts: "
                             << exc.what());
          } else {
            ROS_WARN_STREAM("Chassis emergency stop D818=1 write failed; retry "
                            << emergency_stop_write_attempts << "/3: " << exc.what());
          }
          throw;
        }
      }
      const uint16_t control_mode =
          static_cast<uint16_t>((stale || !enabled) ? 2 : (std::abs(speed) > 1e-6 ? 1 : 2));
      if (static_cast<int>(control_mode) != last_sent_control_mode) {
        modbus_client_->writeSingleRegister(static_cast<uint16_t>(command_start + 2), control_mode); // D802 control mode
        last_sent_control_mode = control_mode;
      }
      const bool write_motion_registers = (manual_mode_active || enabled) &&
          command_age_sec <= manual_zero_write_duration_sec_;
      if (write_motion_registers) {
        if (manual_motion_writes_suspended) {
          ROS_INFO("Fresh drive command received; resuming D804/D806 writes");
          manual_motion_writes_suspended = false;
        }
        const int speed_sign = manual_mode_active ? -1 : automatic_speed_sign_;
        const int steering_sign = manual_mode_active ? -1 : automatic_steering_sign_;
        const auto write_motion = [&](uint16_t address, double value, double scale, int sign) {
          if (motion_register_words_ == 1) {
            const uint16_t word = encodeSigned(sign * value, scale);
            modbus_client_->writeSingleRegister(address, word);
            return sign * decodeSigned(word) / scale;
          }
          // The archived controller writes a signed 32-bit value, low word first.
          const double scaled = sign * value * scale;
          const double quantized = manual_mode_active ? std::round(scaled) : std::trunc(scaled);
          const auto encoded = static_cast<int32_t>(clampValue(
              quantized, std::numeric_limits<int32_t>::min(), std::numeric_limits<int32_t>::max()));
          const auto bits = static_cast<uint32_t>(encoded);
          modbus_client_->writeMultipleRegisters(address,
              {static_cast<uint16_t>(bits), static_cast<uint16_t>(bits >> 16)});
          return sign * static_cast<double>(encoded) / scale;
        };
        const double written_speed = write_motion(command_start + 4, speed, speed_register_scale_, speed_sign);
        write_motion(command_start + 6, steering, steering_register_scale_, steering_sign);
        std::ostringstream command;
        command << (manual_mode_active ? "manual" : "automatic") << ',' << enabled << ',' << stale
                << ',' << requested_speed << ',' << written_speed
                << ',' << steering << ",,," << control_mode;
        trace_.sample("write", command.str());
      } else if (!manual_motion_writes_suspended) {
        ROS_INFO_STREAM(manual_mode_active
                            ? "No drive command for " +
                                  std::to_string(manual_zero_write_duration_sec_) +
                                  "s; stopped writing D804/D806 zero commands"
                            : "Navigation disabled; D804/D806 writes suspended");
        manual_motion_writes_suspended = true;
      }
      if (lighting_generation != last_sent_lighting_generation &&
          lighting_command_age_sec <= auxiliary_command_expiry_sec_) {
        modbus_client_->writeSingleRegister(
            static_cast<uint16_t>(command_start + 11),
            lighting_command);                                                                     // D811 front lighting
        last_sent_lighting_generation = lighting_generation;
        ROS_INFO_STREAM("Chassis lighting command written: D811=" << lighting_command);
      }
      if (!fault_reset_high_sent && fault_reset != 0 &&
          fault_reset_command_age_sec <= auxiliary_command_expiry_sec_) {
        modbus_client_->writeSingleRegister(
            static_cast<uint16_t>(command_start + 9), 1);                                           // D809 reset high
        active_fault_reset_generation = fault_reset_generation;
        fault_reset_high_sent = true;
        fault_reset_high_time = Clock::now();
        ROS_INFO_STREAM("Chassis fault reset started: D809=1 hold_sec="
                        << fault_reset_hold_sec_);
      } else if (!fault_reset_high_sent && fault_reset != 0 &&
                 fault_reset_command_age_sec > auxiliary_command_expiry_sec_) {
        std::lock_guard<std::mutex> lock(command_mutex_);
        if (fault_reset_command_ == fault_reset &&
            fault_reset_generation_ == fault_reset_generation) {
          fault_reset_command_ = 0;
        }
        ROS_WARN_STREAM("Fault reset command expired after " << auxiliary_command_expiry_sec_
                        << "s without writing D809=1; command discarded");
      }
      if (fault_reset_high_sent &&
          std::chrono::duration<double>(Clock::now() - fault_reset_high_time).count() >=
              fault_reset_hold_sec_) {
        modbus_client_->writeSingleRegister(
            static_cast<uint16_t>(command_start + 9), 0);                                           // D809 reset low
        ROS_INFO_STREAM("Chassis fault reset completed: D809=0 after "
                        << fault_reset_hold_sec_ << "s");
        std::lock_guard<std::mutex> lock(command_mutex_);
        if (fault_reset_command_ != 0 &&
            fault_reset_generation_ == active_fault_reset_generation) {
          fault_reset_command_ = 0;
        }
        awaiting_emergency_stop_clear_.store(true);
        active_fault_reset_generation = 0;
        fault_reset_high_sent = false;
      }
      if (cylinder_command_age_sec <= auxiliary_command_expiry_sec_) {
        if (cylinder_writes_suspended) {
          ROS_INFO("Cylinder command received; resuming D810 writes");
          cylinder_writes_suspended = false;
        }
        modbus_client_->writeSingleRegister(
            static_cast<uint16_t>(command_start + 10),
            cylinder_command);                                                                     // D810 cylinder control
      } else if (!cylinder_writes_suspended) {
        ROS_INFO_STREAM("No cylinder command for " << auxiliary_command_expiry_sec_
                        << "s; stopped writing D810");
        cylinder_writes_suspended = true;
      }
      const std::vector<uint16_t> status = modbus_client_->readHoldingRegisters(
          static_cast<uint16_t>(status_start_address_), static_cast<uint16_t>(status_register_count_));
      const auto feedback_stamp = ros::Time::now();
      const auto statusValue = [&](int offset) -> uint16_t {
        return offset >= 0 && static_cast<std::size_t>(offset) < status.size()
                   ? status[static_cast<std::size_t>(offset)]
                   : 0;
      };
      const auto statusAvailable = [&](int offset) {
        return offset >= 0 && static_cast<std::size_t>(offset) < status.size();
      };
      // D848-D852 contain the emergency, steering and drive-wheel fault flags.
      if ((wheel_twist_pub_ || navigation_wheels_pub_) && !feedback_stamp.isZero() && statusAvailable(22) &&
          statusAvailable(left_wheel_speed_status_offset_) &&
          statusAvailable(right_wheel_speed_status_offset_) &&
          left_wheel_speed_status_offset_ != right_wheel_speed_status_offset_ &&
          std::all_of(status.begin() + 18, status.begin() + 23,
                      [](uint16_t flag) { return flag == 0; })) {
        const double left = decodeSigned(statusValue(left_wheel_speed_status_offset_)) / speed_register_scale_;
        const double right = decodeSigned(statusValue(right_wheel_speed_status_offset_)) / speed_register_scale_;
        if (navigation_wheels_pub_) {
          sensor_msgs::JointState wheels;
          wheels.header.stamp = feedback_stamp;
          wheels.name = {"rear_left_joint", "rear_right_joint"};
          wheels.velocity = {left / navigation_wheel_radius_, right / navigation_wheel_radius_};
          navigation_wheels_pub_.publish(wheels);
        }
        if (wheel_twist_pub_) {
          geometry_msgs::TwistWithCovarianceStamped observation;
          observation.header.stamp = feedback_stamp;
          observation.header.frame_id = "base_link";
          observation.twist.twist.linear.x = (left + right) * 0.5;
          observation.twist.covariance[0] = lio_wheel_linear_variance_;
          wheel_twist_pub_.publish(observation);
        }
      }
      const auto wheelSpeed = [&](int offset) -> std::string {
        if (!statusAvailable(offset)) return "";
        return std::to_string(decodeSigned(statusValue(offset)) / speed_register_scale_);
      };
      std::ostringstream feedback;
      feedback << (manual_mode_active ? "manual" : "automatic") << ',' << enabled << ',' << stale
               << ',' << requested_speed << ",,," << wheelSpeed(left_wheel_speed_status_offset_)
               << ',' << wheelSpeed(right_wheel_speed_status_offset_) << ',' << control_mode;
      trace_.sample("feedback", feedback.str());
      if (failures) {
        ROS_INFO_STREAM("Chassis communication restored after " << failures << " failed cycles");
        failures = 0;
      }
      uint32_t faults = 0;
      for (int offset = 18; offset <= 28; ++offset) {
        if (statusValue(offset)) faults |= 1u << (offset-18);
      }
      if (faults != previous_faults) {
        ROS_WARN_STREAM("Chassis fault bits D848-D858 changed: " << previous_faults << " -> " << faults);
        previous_faults = faults;
      }
      const double threshold = last_moving ? 0.012 : 0.025;
      const bool moving = std::abs(speed) > threshold ||
          std::abs(decodeSigned(statusValue(left_wheel_speed_status_offset_))) > threshold*speed_register_scale_ ||
          std::abs(decodeSigned(statusValue(right_wheel_speed_status_offset_))) > threshold*speed_register_scale_;
      const auto log_time = Clock::now();
      if (moving != last_moving || log_time >= next_summary) {
        ROS_INFO_STREAM("Chassis " << (moving ? "moving" : "stationary") << " command_mps=" << speed
            << " left_mps=" << wheelSpeed(left_wheel_speed_status_offset_)
            << " right_mps=" << wheelSpeed(right_wheel_speed_status_offset_) << " mode=" << control_mode);
        last_moving = moving;
        next_summary = log_time + std::chrono::seconds(moving ? 10 : 60);
      }
      const bool device_emergency_fault =
          status.size() > 18 && status[18] != 0;                                                     // D848
      if (awaiting_emergency_stop_clear_.load() && !device_emergency_fault) {
        awaiting_emergency_stop_clear_.store(false);
        emergency_stop_latched_.store(false);
        emergency_stop_cleared_event_.store(true);
        ROS_INFO("Chassis emergency stop recovery confirmed: D848=0");
      }
      {
        std::lock_guard<std::mutex> lock(status_mutex_);
        latest_status_registers_ = status;
      }
      std_msgs::Int16MultiArray status_msg;
      status_msg.data.reserve(status.size());
      for (uint16_t value : status) {
        status_msg.data.push_back(static_cast<int16_t>(value));
      }
      modbus_status_pub_.publish(status_msg);
      publishConnection(true);
    } catch (const std::exception& exc) {
      publishConnection(false);
      last_sent_control_mode = -1;
      next_reconnect = Clock::now() + std::chrono::duration_cast<Clock::duration>(
          std::chrono::duration<double>(modbus_reconnect_sec_));
      logFailure(exc.what());
    }

    const auto now = Clock::now();
    if (next_cycle <= now) {
      next_cycle = now;
    } else {
      std::this_thread::sleep_until(next_cycle);
    }
  }
  publishConnection(false);
}

}  // namespace tile_scheduler_cpp

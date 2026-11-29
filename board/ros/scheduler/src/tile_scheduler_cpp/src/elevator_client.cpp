#include <tile_scheduler_cpp/SimElevator.h>
#include "tile_scheduler_cpp/elevator_client.hpp"

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>
#include <curl/curl.h>

#include <algorithm>
#include <cctype>
#include <chrono>
#include <ctime>
#include <iomanip>
#include <mutex>
#include <sstream>
#include <thread>

namespace tile_scheduler_cpp {
namespace {

std::once_flag curl_init_once;

void initializeCurl() {
  curl_global_init(CURL_GLOBAL_DEFAULT);
}

size_t appendResponse(char* data, size_t size, size_t count, void* user_data) {
  const size_t bytes = size * count;
  static_cast<std::string*>(user_data)->append(data, bytes);
  return bytes;
}

std::string jsonEscape(const std::string& value) {
  std::string out;
  out.reserve(value.size() + 8U);
  for (const char c : value) {
    switch (c) {
      case '\\': out += "\\\\"; break;
      case '"': out += "\\\""; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default: out.push_back(c); break;
    }
  }
  return out;
}

bool parseJson(const std::string& text, boost::property_tree::ptree& tree) {
  try {
    std::istringstream input(text);
    boost::property_tree::read_json(input, tree);
    return true;
  } catch (const std::exception&) {
    return false;
  }
}

bool waitCancelled(const std::atomic<bool>& cancel, double seconds) {
  const auto deadline = std::chrono::steady_clock::now() +
      std::chrono::milliseconds(static_cast<int64_t>(std::max(0.0, seconds) * 1000.0));
  while (std::chrono::steady_clock::now() < deadline) {
    if (cancel.load()) return true;
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
  }
  return cancel.load();
}

std::string requestId() {
  const auto value = std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::system_clock::now().time_since_epoch()).count();
  return "TC-ELEVATOR-" + std::to_string(value);
}

std::string transactionTime() {
  const std::time_t now = std::time(nullptr);
  std::tm local_time{};
  localtime_r(&now, &local_time);
  std::ostringstream output;
  output << std::put_time(&local_time, "%Y-%m-%d %H:%M:%S");
  return output.str();
}

std::string normalizeElevatorFloor(const std::string& floor_name) {
  const auto first = std::find_if_not(
      floor_name.begin(), floor_name.end(),
      [](unsigned char c) { return std::isspace(c) != 0; });
  const auto last = std::find_if_not(
      floor_name.rbegin(), floor_name.rend(),
      [](unsigned char c) { return std::isspace(c) != 0; }).base();
  if (first >= last) return "";

  const std::string trimmed(first, last);
  if (trimmed.size() < 2U) return trimmed;
  const char prefix = static_cast<char>(
      std::toupper(static_cast<unsigned char>(trimmed.front())));
  if (prefix != 'F' && prefix != 'B') return trimmed;
  if (!std::all_of(trimmed.begin() + 1, trimmed.end(), [](unsigned char c) {
        return std::isdigit(c) != 0;
      })) {
    return trimmed;
  }

  try {
    const unsigned long floor_number = std::stoul(trimmed.substr(1));
    if (floor_number == 0UL) return "0";
    return prefix == 'B' ? "-" + std::to_string(floor_number)
                         : std::to_string(floor_number);
  } catch (const std::exception&) {
    return trimmed;
  }
}

}  // namespace

ElevatorClient::ElevatorClient(ros::NodeHandle& nh) {
  std::call_once(curl_init_once, initializeCurl);
  nh.param<bool>("elevator_enabled", enabled_, true);
  bool global_simulation = false;
  nh.param("simulation", simulation_, false);
  ros::param::param("/transcar/simulation", global_simulation, false);
  simulation_ = simulation_ || global_simulation;
  // Hard routing boundary: simulated calls never enter the HTTP implementation,
  // even if a loaded YAML contains a real URL, token or elevator device code.
  if (simulation_) enabled_ = true;
  bool physical_requested = false;
  nh.param("sim_elevator_physical", physical_requested, false);
  physical_elevator_ = simulation_ && physical_requested;
  if (physical_elevator_) {
    physical_elevator_client_ = nh.serviceClient<SimElevator>("/sim/elevator/control");
  }
  nh.param("sim_elevator_travel_sec", simulated_travel_sec_, 1.0);
  simulated_travel_sec_ = std::max(.05, simulated_travel_sec_);
  nh.param<std::string>("elevator_base_url", base_url_, base_url_);
  nh.param<std::string>("elevator_device_code", device_code_, "");
  nh.param<std::string>("device_code", user_device_code_, "");
  if (user_device_code_.empty()) {
    nh.param<std::string>("elevator_user_device_code", user_device_code_,
                          "XM00013326072415543179801");
  }
  nh.param<int>("elevator_http_timeout_sec", timeout_sec_, 15);
  nh.param<double>("elevator_poll_period_sec", poll_period_sec_, 2.0);
  nh.param<double>("elevator_apply_timeout_sec", apply_timeout_sec_, 300.0);
  nh.param<double>("elevator_travel_timeout_sec", travel_timeout_sec_, 300.0);
  nh.param<int>("elevator_retry_count", retry_count_, 5);
  nh.param<double>("elevator_retry_interval_sec", retry_interval_sec_, 10.0);
  if (simulation_) {
    poll_period_sec_ = .2;
    retry_interval_sec_ = physical_elevator_ ? .75 : .2;
    ROS_INFO_STREAM("Elevator simulation backend: "
                    << (physical_elevator_ ? "Gazebo joints" : "local signals")
                    << "; HTTP disabled");
  }
  while (!base_url_.empty() && base_url_.back() == '/') base_url_.pop_back();
  timeout_sec_ = std::max(1, timeout_sec_);
  poll_period_sec_ = std::max(0.2, poll_period_sec_);
  apply_timeout_sec_ = std::max(poll_period_sec_, apply_timeout_sec_);
  travel_timeout_sec_ = std::max(poll_period_sec_, travel_timeout_sec_);
  retry_count_ = std::max(1, retry_count_);
  retry_interval_sec_ = std::max(0.2, retry_interval_sec_);
  ROS_INFO_STREAM("Elevator client configured: enabled=" << (enabled_ ? "true" : "false")
                  << " base_url=" << base_url_
                  << " device_code=" << (device_code_.empty() ? "<task-config>" : device_code_)
                  << " retry_count=" << retry_count_
                  << " retry_interval_sec=" << retry_interval_sec_
                  << " auth=mqtt_platform_token");
}

void ElevatorClient::setRequestToken(const std::string& token) {
  std::string normalized = token;
  const std::string bearer_prefix = "Bearer ";
  if (normalized.compare(0, bearer_prefix.size(), bearer_prefix) == 0) {
    normalized.erase(0, bearer_prefix.size());
  }
  std::lock_guard<std::mutex> lock(request_token_mutex_);
  request_token_ = std::move(normalized);
}

ElevatorClient::HttpResult ElevatorClient::request(const std::string& method,
                                                   const std::string& endpoint,
                                                   const std::string& body) const {
  if (simulation_) return simulatedRequest(method, endpoint, body);
  HttpResult result;
  if (!enabled_) {
    result.error = "elevator client is disabled";
    return result;
  }
  std::string request_token;
  {
    std::lock_guard<std::mutex> lock(request_token_mutex_);
    request_token = request_token_;
  }
  if (request_token.empty()) {
    result.error = "elevator request token is empty";
    return result;
  }
  CURL* curl = curl_easy_init();
  if (curl == nullptr) {
    result.error = "curl_easy_init failed";
    return result;
  }
  const std::string url = base_url_ + endpoint;
  std::string response;
  char error_buffer[CURL_ERROR_SIZE]{};
  struct curl_slist* headers = nullptr;
  headers = curl_slist_append(headers, "Accept: application/json");
  headers = curl_slist_append(headers, "Content-Type: application/json");
  headers = curl_slist_append(headers, ("Authorization: Bearer " + request_token).c_str());
  curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
  curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
  curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, appendResponse);
  curl_easy_setopt(curl, CURLOPT_WRITEDATA, &response);
  curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec_);
  curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min(timeout_sec_, 10));
  curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
  curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
  if (method == "POST") {
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, body.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, static_cast<long>(body.size()));
  } else if (method != "GET") {
    curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, method.c_str());
    if (!body.empty()) {
      curl_easy_setopt(curl, CURLOPT_POSTFIELDS, body.c_str());
      curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, static_cast<long>(body.size()));
    }
  }
  const CURLcode code = curl_easy_perform(curl);
  curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &result.status);
  result.body = response;
  result.success = code == CURLE_OK && result.status >= 200 && result.status < 300;
  if (code != CURLE_OK) result.error = error_buffer;
  else if (!result.success) result.error = "HTTP " + std::to_string(result.status);
  curl_slist_free_all(headers);
  curl_easy_cleanup(curl);
  ROS_INFO_STREAM("Elevator HTTP: method=" << method << " endpoint=" << endpoint
                  << " status=" << result.status
                  << " success=" << (result.success ? "true" : "false")
                  << " response_bytes=" << result.body.size());
  return result;
}

bool ElevatorClient::waitForApplied(int64_t task_id,
                                    const std::atomic<bool>& cancel,
                                    std::string& error) const {
  const auto deadline = std::chrono::steady_clock::now() +
      std::chrono::milliseconds(static_cast<int64_t>(apply_timeout_sec_ * 1000.0));
  int consecutive_query_failures = 0;
  while (std::chrono::steady_clock::now() < deadline && !cancel.load()) {
    const HttpResult result = request("GET", "/elevatorTasks/" + std::to_string(task_id));
    boost::property_tree::ptree tree;
    if (!result.success || !parseJson(result.body, tree)) {
      error = result.error.empty() ? "invalid elevator task response" : result.error;
      ++consecutive_query_failures;
      ROS_WARN_STREAM("Elevator task status query failed: task_id=" << task_id
                      << " attempt=" << consecutive_query_failures << "/"
                      << retry_count_ << " error=" << error);
      if (consecutive_query_failures >= retry_count_) {
        error = "elevator task status query failed after " +
            std::to_string(retry_count_) + " attempts: " + error;
        return false;
      }
      if (waitCancelled(cancel, retry_interval_sec_)) break;
      continue;
    } else {
      if (consecutive_query_failures > 0) {
        ROS_INFO_STREAM("Elevator task status query recovered; consecutive failure count reset: task_id="
                        << task_id << " previous_failures="
                        << consecutive_query_failures);
      }
      consecutive_query_failures = 0;
      const std::string status = tree.get<std::string>("status", "");
      const std::string description = tree.get<std::string>("statusDesc", "");
      ROS_INFO_STREAM("Elevator task status: task_id=" << task_id
                      << " status=" << (status.empty() ? "<empty>" : status)
                      << " description="
                      << (description.empty() ? "<empty>" : description));
      if (status == "3") return true;
      if (status == "1" || status == "4") {
        error = "elevator task ended before applied: status=" + status +
                " description=" + description;
        return false;
      }
      error = "waiting for elevator task to become applied";
    }
    if (waitCancelled(cancel, poll_period_sec_)) break;
  }
  if (cancel.load()) error = "elevator request cancelled";
  else error = "elevator task apply timeout";
  return false;
}

bool ElevatorClient::sendControl(const std::string& user_device_code,
                                 const std::string& elevator_device_code,
                                 const std::string& method,
                                 const std::string& field,
                                 const std::string& value,
                                 std::string& error) const {
  CURL* escape_handle = curl_easy_init();
  if (escape_handle == nullptr) {
    error = "curl_easy_init failed";
    return false;
  }
  char* encoded_user = curl_easy_escape(
      escape_handle, user_device_code.c_str(), static_cast<int>(user_device_code.size()));
  const std::string endpoint = "/common/resource/elevator/devControl?userDeviceCode=" +
      std::string(encoded_user == nullptr ? "" : encoded_user);
  if (encoded_user != nullptr) curl_free(encoded_user);
  curl_easy_cleanup(escape_handle);

  std::ostringstream body;
  body << "{\"id\":\"" << requestId() << "\",\"version\":\"1.0\","
       << "\"method\":\"" << jsonEscape(method) << "\",\"params\":{"
       << "\"deviceName\":\"" << jsonEscape(elevator_device_code) << "\","
       << "\"transtime\":\"" << transactionTime() << "\","
       << "\"" << jsonEscape(field) << "\":\"" << jsonEscape(value) << "\"}}";
  const HttpResult result = request("POST", endpoint, body.str());
  if (!result.success) {
    error = result.error;
    return false;
  }
  boost::property_tree::ptree tree;
  if (parseJson(result.body, tree)) {
    const std::string successful = tree.get<std::string>("successful", "true");
    if (successful == "false") {
      error = tree.get<std::string>("message", "elevator control rejected");
      return false;
    }
  }
  ROS_INFO_STREAM("Elevator control accepted: device=" << elevator_device_code
                  << " method=" << method << " " << field << "=" << value);
  return true;
}

bool ElevatorClient::queryRealtimeStatus(
    const std::string& elevator_device_code,
    RealtimeStatus& status,
    std::string& error) const {
  std::string last_error;
  for (int attempt = 1; attempt <= retry_count_; ++attempt) {
    RealtimeStatus candidate;
    std::string realtime_error;
    std::string runtime_error;
    const bool realtime_ok =
        queryRealtimeStatusOnce(elevator_device_code, candidate, realtime_error);
    const bool runtime_ok = realtime_ok &&
        queryRuntimeData(elevator_device_code, candidate, runtime_error);
    if (realtime_ok && runtime_ok) {
      if (attempt > 1) {
        ROS_INFO_STREAM("Elevator realtimeStatus/runtimeData query recovered; consecutive failure count reset: device="
                        << elevator_device_code << " previous_failures="
                        << (attempt - 1));
      }
      status = std::move(candidate);
      const std::string normalized_current_floor =
          normalizeElevatorFloor(status.current_floor);
      const std::string normalized_target_floor =
          normalizeElevatorFloor(status.target_floor);
      ROS_INFO_STREAM("Elevator realtime status: device=" << status.device_number
                      << " current_floor="
                      << (status.current_floor.empty() ? "<empty>" : status.current_floor)
                      << " normalized_current_floor="
                      << (normalized_current_floor.empty() ? "<empty>"
                                                           : normalized_current_floor)
                      << " target_floor="
                      << (status.target_floor.empty() ? "<empty>" : status.target_floor)
                      << " normalized_target_floor="
                      << (normalized_target_floor.empty() ? "<empty>"
                                                          : normalized_target_floor)
                      << " door_status=" << status.door_status
                      << " move_status=" << status.move_status
                      << " raw_move_status="
                      << (status.raw_move_status.empty() ? "<empty>"
                                                         : status.raw_move_status)
                      << " service_status=" << status.service_status
                      << " resource_status=" << status.resource_status
                      << " run_mode="
                      << (status.run_mode.empty() ? "<empty>" : status.run_mode)
                      << " holder="
                      << (status.current_holder.empty() ? "<empty>"
                                                        : status.current_holder)
                      << " waiting_robots=" << status.waiting_robot_queue.size());
      error = "ok";
      return true;
    }
    last_error = realtime_ok ? "runtimeData: " + runtime_error
                             : "realtimeStatus: " + realtime_error;
    ROS_WARN_STREAM("Elevator combined status query failed: device="
                    << elevator_device_code << " attempt=" << attempt << "/"
                    << retry_count_ << " error=" << last_error);
    if (attempt < retry_count_) {
      std::this_thread::sleep_for(std::chrono::milliseconds(
          static_cast<int64_t>(retry_interval_sec_ * 1000.0)));
    }
  }
  error = "elevator realtimeStatus/runtimeData query failed after " +
      std::to_string(retry_count_) + " attempts: " + last_error;
  return false;
}

bool ElevatorClient::queryRealtimeStatusOnce(
    const std::string& elevator_device_code,
    RealtimeStatus& status,
    std::string& error) const {
  if (elevator_device_code.empty()) {
    error = "elevator device code is required";
    return false;
  }
  CURL* escape_handle = curl_easy_init();
  if (escape_handle == nullptr) {
    error = "curl_easy_init failed";
    return false;
  }
  char* encoded_device = curl_easy_escape(
      escape_handle, elevator_device_code.c_str(),
      static_cast<int>(elevator_device_code.size()));
  const std::string endpoint =
      "/common/resource/elevator/realtimeStatus?deviceNumber=" +
      std::string(encoded_device == nullptr ? "" : encoded_device) +
      "&dataType=SjjRuntimeData";
  if (encoded_device != nullptr) curl_free(encoded_device);
  curl_easy_cleanup(escape_handle);

  const HttpResult result = request("GET", endpoint);
  boost::property_tree::ptree tree;
  if (!result.success || !parseJson(result.body, tree) || tree.empty()) {
    error = result.error.empty() ? "invalid elevator realtime status" : result.error;
    return false;
  }
  const boost::property_tree::ptree* node = &tree;
  if (!node->get_optional<std::string>("deviceNumber")) {
    if (const auto wrapped = tree.get_child_optional("result")) {
      node = &*wrapped;
    }
    if (!node->get_optional<std::string>("deviceNumber") && !node->empty() &&
        !node->begin()->second.empty()) {
      node = &node->begin()->second;
    }
  }
  status = RealtimeStatus();
  status.device_number = node->get<std::string>("deviceNumber", elevator_device_code);
  status.door_status = node->get<std::string>("doorStatus", "");
  status.move_status = node->get<std::string>("moveStatus", "");
  status.service_status = node->get<std::string>("serviceStatus", "");
  status.resource_status = node->get<std::string>("resourceStatus", "");
  status.current_floor = node->get<std::string>(
      "currentFloor", node->get<std::string>(
          "cageCurrentFloor", node->get<std::string>("current_floor", "")));
  status.target_floor = node->get<std::string>(
      "targetFloor", node->get<std::string>("target_floor", ""));
  status.run_mode = node->get<std::string>(
      "runMode", node->get<std::string>("run_mode", ""));
  status.current_holder = node->get<std::string>(
      "currentHolder", node->get<std::string>("occupyDeviceCode", ""));
  if (status.current_holder == "null") status.current_holder.clear();
  const std::string use_start_at = node->get<std::string>("useStartAt", "");
  if (!use_start_at.empty() && use_start_at != "null") {
    try {
      status.use_start_at_ms = std::stoull(use_start_at);
    } catch (const std::exception&) {
      status.use_start_at_ms = 0;
    }
  }
  if (const auto queue = node->get_child_optional("waitingRobotQueue")) {
    for (const auto& item : *queue) {
      status.waiting_robot_queue.push_back(item.second.get_value<std::string>());
    }
  }
  if (status.device_number.empty() || status.service_status.empty() ||
      status.resource_status.empty()) {
    error = "elevator realtime status is missing required fields";
    return false;
  }
  error = "ok";
  return true;
}

bool ElevatorClient::queryRuntimeData(
    const std::string& elevator_device_code,
    RealtimeStatus& status,
    std::string& error) const {
  CURL* escape_handle = curl_easy_init();
  if (escape_handle == nullptr) {
    error = "curl_easy_init failed";
    return false;
  }
  char* encoded_device = curl_easy_escape(
      escape_handle, elevator_device_code.c_str(),
      static_cast<int>(elevator_device_code.size()));
  const std::string endpoint =
      "/common/resource/elevator/runtimeData?deviceNumberArray=" +
      std::string(encoded_device == nullptr ? "" : encoded_device) +
      "&dataType=SjjRuntimeData";
  if (encoded_device != nullptr) curl_free(encoded_device);
  curl_easy_cleanup(escape_handle);

  const HttpResult result = request("GET", endpoint);
  boost::property_tree::ptree tree;
  if (!result.success || !parseJson(result.body, tree)) {
    error = result.error.empty() ? "invalid elevator runtime data" : result.error;
    return false;
  }
  if (tree.get<std::string>("successful", "true") == "false") {
    error = tree.get<std::string>("message", "elevator runtime data rejected");
    return false;
  }

  const boost::property_tree::ptree* node = &tree;
  if (const auto result_node = tree.get_child_optional("result")) {
    node = &*result_node;
  }
  if (!node->get_optional<std::string>("cageCurrentFloor") &&
      !node->empty()) {
    node = &node->begin()->second;
  }

  const std::string device_number = node->get<std::string>(
      "devicenumber", node->get<std::string>("deviceNumber", ""));
  const std::string current_floor = node->get<std::string>(
      "cageCurrentFloor", node->get<std::string>("currentFloor", ""));
  const std::string target_floor = node->get<std::string>("targetFloor", "");
  const std::string run_mode = node->get<std::string>("runMode", "");
  const std::string raw_move_status = node->get<std::string>("moveStatus", "");
  if (current_floor.empty() || run_mode.empty()) {
    error = "elevator runtime data is missing cageCurrentFloor or runMode";
    return false;
  }

  if (!device_number.empty()) status.device_number = device_number;
  status.current_floor = current_floor;
  status.target_floor = target_floor;
  status.run_mode = run_mode;
  status.raw_move_status = raw_move_status;
  ROS_INFO_STREAM("Elevator runtime data: device=" << status.device_number
                  << " cage_current_floor=" << status.current_floor
                  << " target_floor="
                  << (status.target_floor.empty() ? "<empty>" : status.target_floor)
                  << " run_mode=" << status.run_mode
                  << " raw_move_status="
                  << (status.raw_move_status.empty() ? "<empty>"
                                                      : status.raw_move_status));
  error = "ok";
  return true;
}

bool ElevatorClient::queryActiveTask(const std::string& user_device_code,
                                     const std::string& elevator_device_code,
                                     int64_t& task_id,
                                     std::string& error) const {
  task_id = 0;
  CURL* escape_handle = curl_easy_init();
  if (escape_handle == nullptr) {
    error = "curl_easy_init failed";
    return false;
  }
  char* encoded_user = curl_easy_escape(
      escape_handle, user_device_code.c_str(), static_cast<int>(user_device_code.size()));
  const std::string user_query = encoded_user == nullptr ? "" : encoded_user;
  if (encoded_user != nullptr) curl_free(encoded_user);
  curl_easy_cleanup(escape_handle);

  for (const char* status : {"3", "2"}) {
    const std::string endpoint = "/elevatorTasks?userDeviceCode=" + user_query +
        "&status=" + status + "&pageNumber=0&pageSize=100";
    const HttpResult result = request("GET", endpoint);
    boost::property_tree::ptree tree;
    if (!result.success || !parseJson(result.body, tree)) {
      error = result.error.empty() ? "invalid elevator task list response" : result.error;
      return false;
    }
    const auto content = tree.get_child_optional("content");
    if (!content) continue;
    for (const auto& item : *content) {
      const auto& task = item.second;
      if (task.get<std::string>("userDeviceCode", "") != user_device_code ||
          task.get<std::string>("elevatorDeviceCode", "") != elevator_device_code) {
        continue;
      }
      const int64_t candidate_id = task.get<int64_t>("id", 0);
      if (candidate_id > 0) {
        task_id = candidate_id;
        ROS_INFO_STREAM("Existing active elevator task found: task_id=" << task_id
                        << " device=" << elevator_device_code
                        << " status=" << status);
        error = "ok";
        return true;
      }
    }
  }
  error = "ok";
  return true;
}

bool ElevatorClient::ensureRobotMode(
    const std::string& user_device_code,
    const std::string& elevator_device_code,
    const std::atomic<bool>& cancel,
    std::string& error) const {
  std::string last_error;
  for (int attempt = 1; attempt <= retry_count_ && !cancel.load(); ++attempt) {
    RealtimeStatus status;
    std::string status_error;
    if (!queryRealtimeStatus(elevator_device_code, status, status_error)) {
      error = "robot mode status check failed: " + status_error;
      return false;
    }
    if (status.run_mode == "13") {
      ROS_INFO_STREAM("Elevator already in robot mode: device="
                      << elevator_device_code);
      error = "ok";
      return true;
    }
    std::string control_error;
    if (!sendControl(user_device_code, elevator_device_code,
                     "thing.service.modSwitch", "switch", "13", control_error)) {
      last_error = control_error;
      ROS_WARN_STREAM("Elevator robot mode command failed; status will be reconciled: device="
                      << elevator_device_code << " attempt=" << attempt << "/"
                      << retry_count_ << " error=" << control_error);
    } else {
      last_error = "waiting for runMode=13";
    }
    if (waitCancelled(cancel, retry_interval_sec_)) break;
  }
  if (cancel.load()) {
    error = "elevator robot mode switch cancelled";
    return false;
  }
  RealtimeStatus final_status;
  std::string status_error;
  if (queryRealtimeStatus(elevator_device_code, final_status, status_error) &&
      final_status.run_mode == "13") {
    error = "ok";
    return true;
  }
  error = "elevator robot mode unavailable after " +
      std::to_string(retry_count_) + " attempts: " +
      (status_error.empty() ? last_error : status_error);
  return false;
}

bool ElevatorClient::reserveTask(const std::string& user_device_code,
                                 const std::string& elevator_device_code,
                                 const std::atomic<bool>& cancel,
                                 int64_t& task_id,
                                 std::string& error) const {
  const std::string device =
      elevator_device_code.empty() ? device_code_ : elevator_device_code;
  if (user_device_code.empty() || device.empty()) {
    error = "elevator user and device are required";
    return false;
  }
  const std::string body = "{\"userDeviceCode\":\"" + jsonEscape(user_device_code) +
      "\",\"elevatorDeviceCode\":\"" + jsonEscape(device) + "\"}";
  std::string last_error;
  for (int attempt = 1; attempt <= retry_count_ && !cancel.load(); ++attempt) {
    int64_t active_task_id = 0;
    std::string query_error;
    if (!queryActiveTask(user_device_code, device, active_task_id, query_error)) {
      last_error = "active task query failed: " + query_error;
      ROS_WARN_STREAM("Elevator reservation reconciliation failed: device=" << device
                      << " attempt=" << attempt << "/" << retry_count_
                      << " error=" << last_error);
    } else if (active_task_id > 0) {
      task_id = active_task_id;
      return waitForApplied(task_id, cancel, error);
    } else {
      const HttpResult create = request("POST", "/elevatorTasks", body);
      boost::property_tree::ptree tree;
      if (create.success && parseJson(create.body, tree)) {
        task_id = tree.get<int64_t>("id", 0);
        if (task_id > 0) return waitForApplied(task_id, cancel, error);
        last_error = "elevator task response has no valid id";
      } else {
        last_error = create.error.empty()
            ? "invalid create elevator task response" : create.error;
      }
      ROS_WARN_STREAM("Elevator reservation request failed; active tasks will be checked before retry: device="
                      << device << " attempt=" << attempt << "/" << retry_count_
                      << " error=" << last_error);
    }
    if (attempt < retry_count_ && waitCancelled(cancel, retry_interval_sec_)) break;
  }
  if (cancel.load()) error = "elevator reservation cancelled";
  else error = "elevator reservation failed after " + std::to_string(retry_count_) +
      " attempts: " + last_error;
  return false;
}

bool ElevatorClient::callFloorAndWait(
    const std::string& user_device_code,
    const std::string& elevator_device_code,
    const std::string& floor,
    bool switch_robot_mode,
    const std::atomic<bool>& cancel,
    std::string& error) const {
  const std::string request_floor = normalizeElevatorFloor(floor);
  if (request_floor.empty()) {
    error = "elevator floor is required";
    return false;
  }
  if (physical_elevator_ && request_floor != "1" && request_floor != "2") {
    error = "Gazebo elevator only serves F1 and F2";
    return false;
  }
  if (request_floor != floor) {
    ROS_INFO_STREAM("Elevator floor normalized: floor_name=" << floor
                    << " request_floor=" << request_floor);
  }
  if (switch_robot_mode &&
      !ensureRobotMode(user_device_code, elevator_device_code, cancel, error)) {
    return false;
  }

  const auto deadline = std::chrono::steady_clock::now() +
      std::chrono::milliseconds(static_cast<int64_t>(travel_timeout_sec_ * 1000.0));
  int command_attempts = 0;
  bool physical_call_accepted = false;
  const auto stopPhysicalCall = [&]() {
    if (!physical_call_accepted) return;
    SimElevator stop;
    stop.request.command = SimElevator::Request::STOP;
    physical_elevator_client_.call(stop);
  };
  std::string last_error;
  while (std::chrono::steady_clock::now() < deadline && !cancel.load()) {
    RealtimeStatus status;
    std::string status_error;
    if (!queryRealtimeStatus(elevator_device_code, status, status_error)) {
      error = "elevator floor status unavailable: " + status_error;
      stopPhysicalCall();
      return false;
    }
    if (status.service_status == "3" || status.resource_status == "2") {
      error = "elevator is in fault state";
      return false;
    }
    const std::string current_floor = normalizeElevatorFloor(status.current_floor);
    const std::string target_floor = normalizeElevatorFloor(status.target_floor);
    const bool stopped_or_arrived = status.move_status == "1" ||
        status.move_status == "5";
    if (status.service_status == "1" && current_floor == request_floor &&
        stopped_or_arrived) {
      ROS_INFO_STREAM("Elevator arrived at requested floor: device="
                      << elevator_device_code << " requested_floor=" << request_floor
                      << " reported_floor=" << status.current_floor
                      << " move_status=" << status.move_status
                      << " control_attempts=" << command_attempts);
      error = "ok";
      return true;
    }

    const bool moving = status.move_status == "2" || status.move_status == "3" ||
        status.move_status == "4";
    const bool command_in_progress = moving ||
        (!target_floor.empty() && target_floor == request_floor && !stopped_or_arrived);
    if (command_in_progress) {
      ROS_INFO_STREAM("Elevator floor call is in progress; command will not be repeated: device="
                      << elevator_device_code << " requested_floor=" << request_floor
                      << " current_floor=" << status.current_floor
                      << " target_floor=" << status.target_floor
                      << " move_status=" << status.move_status);
    } else {
      if (physical_elevator_ && status.door_status != "1") {
        if (!closeDoorAndWait(user_device_code, elevator_device_code, cancel, error))
          return false;
        continue;
      }
      if (command_attempts >= retry_count_) {
        error = "elevator floor call failed after " + std::to_string(retry_count_) +
            " attempts: " + last_error;
        return false;
      }
      ++command_attempts;
      std::string control_error;
      if (!sendControl(user_device_code, elevator_device_code,
                       "thing.service.floorCall", "floor", request_floor,
                       control_error)) {
        last_error = control_error;
        ROS_WARN_STREAM("Elevator floor call failed; current status will be checked before retry: device="
                        << elevator_device_code << " attempt=" << command_attempts
                        << "/" << retry_count_ << " error=" << control_error);
      } else {
        physical_call_accepted = physical_elevator_;
        last_error = "waiting for elevator to accept floor call";
      }
    }
    if (waitCancelled(cancel, retry_interval_sec_)) break;
  }
  stopPhysicalCall();
  if (cancel.load()) error = "elevator floor call cancelled";
  else error = "elevator floor arrival timeout";
  return false;
}

bool ElevatorClient::openDoorAndWait(
    const std::string& user_device_code,
    const std::string& elevator_device_code,
    const std::atomic<bool>& cancel,
    std::string& error) const {
  const double timeout = physical_elevator_ ? std::min(20.0, travel_timeout_sec_) : travel_timeout_sec_;
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::duration<double>(timeout);
  int command_attempts = 0;
  bool physical_command_accepted = false;
  std::string last_error;
  while (std::chrono::steady_clock::now() < deadline && !cancel.load()) {
    RealtimeStatus status;
    std::string status_error;
    if (!queryRealtimeStatus(elevator_device_code, status, status_error)) {
      error = "elevator door status unavailable: " + status_error;
      return false;
    }
    if (status.service_status == "3" || status.resource_status == "2") {
      error = "elevator is in fault state";
      return false;
    }
    if (status.service_status == "1" && status.door_status == "3") {
      error = "ok";
      return true;
    }
    if (physical_command_accepted) {
      if (waitCancelled(cancel, poll_period_sec_)) break;
      continue;
    }
    if (command_attempts >= retry_count_) {
      error = "elevator open-door command failed after " +
          std::to_string(retry_count_) + " attempts: " + last_error;
      return false;
    }
    ++command_attempts;
    std::string control_error;
    if (!sendControl(user_device_code, elevator_device_code,
                     "thing.service.remoteControl", "command", "1",
                     control_error)) {
      last_error = control_error;
      ROS_WARN_STREAM("Elevator open-door command failed; door status will be checked before retry: device="
                      << elevator_device_code << " door_status=" << status.door_status
                      << " attempt=" << command_attempts << "/" << retry_count_
                      << " error=" << control_error);
    } else {
      physical_command_accepted = physical_elevator_;
      last_error = "waiting for doorStatus=3; current=" + status.door_status;
    }
    if (waitCancelled(cancel, retry_interval_sec_)) break;
  }
  if (cancel.load()) error = "elevator open-door command cancelled";
  else error = "elevator open-door timeout";
  return false;
}

bool ElevatorClient::closeDoorAndWait(
    const std::string& user_device_code,
    const std::string& elevator_device_code,
    const std::atomic<bool>& cancel,
    std::string& error) const {
  const double timeout = physical_elevator_ ? std::min(20.0, travel_timeout_sec_) : travel_timeout_sec_;
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::duration<double>(timeout);
  int command_attempts = 0;
  bool physical_command_accepted = false;
  std::string last_error;
  while (std::chrono::steady_clock::now() < deadline && !cancel.load()) {
    RealtimeStatus status;
    std::string status_error;
    if (!queryRealtimeStatus(elevator_device_code, status, status_error)) {
      error = "elevator door status unavailable: " + status_error;
      return false;
    }
    if (status.service_status == "3" || status.resource_status == "2") {
      error = "elevator is in fault state";
      return false;
    }
    if (status.service_status == "1" && status.door_status == "1") {
      error = "ok";
      return true;
    }
    if (physical_command_accepted) {
      if (waitCancelled(cancel, poll_period_sec_)) break;
      continue;
    }
    if (command_attempts >= retry_count_) {
      error = "elevator close-door command failed after " +
          std::to_string(retry_count_) + " attempts: " + last_error;
      return false;
    }
    ++command_attempts;
    if (status.door_status == "5") {
      ROS_WARN_STREAM("Elevator door is obstructed; close-door command will be retried: device="
                      << elevator_device_code << " attempt=" << command_attempts
                      << "/" << retry_count_);
    }
    std::string control_error;
    if (!sendControl(user_device_code, elevator_device_code,
                     "thing.service.remoteControl", "command", "2",
                     control_error)) {
      last_error = control_error;
      ROS_WARN_STREAM("Elevator close-door command failed; door status will be checked before retry: device="
                      << elevator_device_code << " door_status=" << status.door_status
                      << " attempt=" << command_attempts << "/" << retry_count_
                      << " error=" << control_error);
    } else {
      physical_command_accepted = physical_elevator_;
      last_error = "waiting for doorStatus=1; current=" + status.door_status;
    }
    if (waitCancelled(cancel, retry_interval_sec_)) break;
  }
  if (cancel.load()) error = "elevator close-door command cancelled";
  else error = "elevator close-door timeout";
  return false;
}

bool ElevatorClient::prepareAtFloor(const std::string& user_device_code,
                                    const std::string& elevator_device_code,
                                    const std::string& floor,
                                    const std::atomic<bool>& cancel,
                                    int64_t& task_id,
                                    std::string& error) const {
  const std::string device = elevator_device_code.empty() ? device_code_ : elevator_device_code;
  if (user_device_code.empty() || device.empty() || floor.empty()) {
    error = "elevator user, device and floor are required";
    return false;
  }
  if (!reserveTask(user_device_code, device, cancel, task_id, error)) return false;
  if (!callFloorAndWait(user_device_code, device, floor, true, cancel, error)) return false;
  return openDoorAndWait(user_device_code, device, cancel, error);
}

bool ElevatorClient::travelToFloor(const std::string& user_device_code,
                                   const std::string& elevator_device_code,
                                   const std::string& floor,
                                   int64_t task_id,
                                   const std::atomic<bool>& cancel,
                                   std::string& error) const {
  const std::string device = elevator_device_code.empty() ? device_code_ : elevator_device_code;
  if (task_id <= 0 || user_device_code.empty() || device.empty() || floor.empty()) {
    error = "active elevator task, user, device and target floor are required";
    return false;
  }
  if (!closeDoorAndWait(user_device_code, device, cancel, error)) return false;
  if (!callFloorAndWait(user_device_code, device, floor, false, cancel, error)) return false;
  return openDoorAndWait(user_device_code, device, cancel, error);
}

bool ElevatorClient::completeTask(int64_t task_id, std::string& error) const {
  if (task_id <= 0) return true;
  std::string last_error;
  int consecutive_status_failures = 0;
  for (int attempt = 1; attempt <= retry_count_; ++attempt) {
    const HttpResult result =
        request("PUT", "/elevatorTasks/" + std::to_string(task_id) + "/complete");
    boost::property_tree::ptree complete_tree;
    if (result.success && parseJson(result.body, complete_tree) &&
        complete_tree.get<std::string>("status", "") == "4") {
      ROS_INFO_STREAM("Elevator task completion confirmed by response: task_id="
                      << task_id);
      error = "ok";
      return true;
    }
    last_error = result.success ? "completion accepted but status=4 is not confirmed"
                                : result.error;

    // A delayed or lost completion response is reconciled against task state.
    const HttpResult status_result =
        request("GET", "/elevatorTasks/" + std::to_string(task_id));
    boost::property_tree::ptree tree;
    if (status_result.success && parseJson(status_result.body, tree)) {
      if (consecutive_status_failures > 0) {
        ROS_INFO_STREAM("Elevator completion status query recovered; consecutive failure count reset: task_id="
                        << task_id << " previous_failures="
                        << consecutive_status_failures);
      }
      consecutive_status_failures = 0;
      const std::string status = tree.get<std::string>("status", "");
      const std::string description = tree.get<std::string>("statusDesc", "");
      ROS_INFO_STREAM("Elevator completion status: task_id=" << task_id
                      << " status=" << (status.empty() ? "<empty>" : status)
                      << " description="
                      << (description.empty() ? "<empty>" : description));
      if (status == "4") {
        ROS_INFO_STREAM("Elevator task completion confirmed after uncertain response: task_id="
                        << task_id);
        error = "ok";
        return true;
      }
      if (status == "1") {
        error = "elevator task entered error state while completing: " + description;
        return false;
      }
    } else {
      ++consecutive_status_failures;
      const std::string status_error = status_result.error.empty()
          ? "invalid elevator task status response" : status_result.error;
      last_error += "; status query failed: " + status_error;
      ROS_WARN_STREAM("Elevator completion status query failed: task_id=" << task_id
                      << " consecutive_failures=" << consecutive_status_failures
                      << "/" << retry_count_ << " error=" << status_error);
      if (consecutive_status_failures >= retry_count_) {
        error = "elevator completion status query failed after " +
            std::to_string(retry_count_) + " consecutive attempts: " + status_error;
        return false;
      }
    }
    ROS_WARN_STREAM("Elevator task completion not confirmed; task status checked before retry: task_id="
                    << task_id << " attempt=" << attempt << "/" << retry_count_
                    << " error=" << last_error);
    if (attempt < retry_count_) {
      std::this_thread::sleep_for(std::chrono::milliseconds(
          static_cast<int64_t>(retry_interval_sec_ * 1000.0)));
    }
  }
  error = "elevator task completion was not confirmed after " +
      std::to_string(retry_count_) + " attempts: " + last_error;
  return false;
}

}  // namespace tile_scheduler_cpp

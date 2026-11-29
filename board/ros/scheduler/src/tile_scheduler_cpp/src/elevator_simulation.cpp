#include "tile_scheduler_cpp/elevator_client.hpp"
#include <tile_scheduler_cpp/SimElevator.h>

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>
#include <sstream>

namespace tile_scheduler_cpp {
namespace {
std::string queryValue(const std::string& endpoint, const std::string& key) {
  const auto question = endpoint.find('?');
  if (question == std::string::npos) return "";
  std::istringstream fields(endpoint.substr(question + 1));
  std::string field;
  while (std::getline(fields, field, '&')) {
    if (field.compare(0, key.size() + 1, key + "=") != 0) continue;
    std::string value = field.substr(key.size() + 1), decoded;
    for (std::size_t i = 0; i < value.size(); ++i) {
      if (value[i] == '%' && i + 2 < value.size()) {
        decoded += static_cast<char>(std::stoi(value.substr(i + 1, 2), nullptr, 16));
        i += 2;
      } else decoded += value[i] == '+' ? ' ' : value[i];
    }
    return decoded;
  }
  return "";
}
}  // namespace

bool ElevatorClient::gazeboPanelCommand(uint8_t command, uint8_t floor,
                                       SimElevator::Response& status, bool& reserved,
                                       std::string& error) const {
  std::lock_guard<std::mutex> lock(sim_mutex_);
  const auto lift = sim_lifts_.find(gazeboDeviceCode());
  reserved = lift != sim_lifts_.end() && !lift->second.holder.empty();
  if (command != SimElevator::Request::STATUS && reserved) {
    error = "电梯已被运输任务预约";
    return false;
  }
  SimElevator service;
  service.request.command = command;
  service.request.floor = floor;
  if (!physical_elevator_ || !physical_elevator_client_.call(service)) {
    error = "仿真电梯服务不可用";
    return false;
  }
  status = service.response;
  error = status.message;
  return status.success;
}

ElevatorClient::HttpResult ElevatorClient::simulatedRequest(
    const std::string& method, const std::string& endpoint, const std::string& body) const {
  std::lock_guard<std::mutex> lock(sim_mutex_);
  HttpResult result;
  result.status = 400;
  try {
    using boost::property_tree::ptree;
    ptree input, output;
    if (!body.empty()) {
      std::istringstream stream(body);
      boost::property_tree::read_json(stream, input);
    }
    const auto physical = [this](uint8_t command, uint8_t floor = 0) {
      SimElevator service;
      service.request.command = command;
      service.request.floor = floor;
      if (!physical_elevator_client_.call(service))
        throw std::runtime_error("Gazebo elevator service unavailable");
      if (!service.response.success) throw std::runtime_error(service.response.message);
      return service.response;
    };
    // All device labels in this scene refer to one cage and one reservation.
    const auto key = [this](const std::string& device) {
      return physical_elevator_ ? std::string(gazeboDeviceCode()) : device;
    };
    const auto now = std::chrono::steady_clock::now();
    for (auto& item : sim_lifts_) {
      auto& lift = item.second;
      if (!physical_elevator_ && lift.moving && now >= lift.arrival) {
        lift.floor = lift.target;
        lift.moving = false;
      }
    }
    if (endpoint == "/elevatorTasks" && method == "POST") {
      const auto user = input.get<std::string>("userDeviceCode");
      const auto device = input.get<std::string>("elevatorDeviceCode");
      if (user.empty() || device.empty()) throw std::runtime_error("missing simulated user/device");
      auto& lift = sim_lifts_[key(device)];
      if (!lift.holder.empty() && lift.holder != user)
        throw std::runtime_error("simulated elevator is occupied");
      if (physical_elevator_) {
        const auto status = physical(SimElevator::Request::STATUS);
        if (status.fault || (lift.holder.empty() && status.occupied))
          throw std::runtime_error("Gazebo elevator is unavailable or occupied");
        for (const auto& entry : sim_tasks_) {
          if (entry.second.status != "3") continue;
          if (entry.second.device != device || entry.second.user != user)
            throw std::runtime_error("Gazebo elevator already reserved");
          output.put("id", entry.first);
          output.put("status", "3");
          break;
        }
      }
      if (!output.get_optional<int64_t>("id")) {
        const auto id = next_sim_task_++;
        sim_tasks_[id] = SimTask{user, device, "3"};
        lift.holder = user;
        output.put("id", id);
        output.put("status", "3");
      }
    } else if (endpoint.compare(0, 15, "/elevatorTasks?") == 0 && method == "GET") {
      const auto user = queryValue(endpoint, "userDeviceCode");
      const auto status = queryValue(endpoint, "status");
      ptree content;
      for (const auto& item : sim_tasks_) {
        if (item.second.user != user || item.second.status != status) continue;
        ptree task;
        task.put("id", item.first);
        task.put("userDeviceCode", item.second.user);
        task.put("elevatorDeviceCode", item.second.device);
        content.push_back({"", task});
      }
      output.add_child("content", content);
    } else if (endpoint.compare(0, 15, "/elevatorTasks/") == 0) {
      const auto id = std::stoll(endpoint.substr(15));
      auto& task = sim_tasks_.at(id);
      if (method == "PUT" && endpoint.find("/complete") != std::string::npos) {
        if (task.status != "4") {
          if (physical_elevator_) {
            const auto status = physical(SimElevator::Request::STATUS);
            if (status.occupied || status.moving)
              throw std::runtime_error("cannot release a moving or occupied cage");
          }
          auto& lift = sim_lifts_.at(key(task.device));
          lift.holder.clear();
          task.status = "4";
        }
      } else if (method != "GET") throw std::runtime_error("unknown simulated task method");
      output.put("id", id);
      output.put("status", task.status);
      output.put("statusDesc", "simulated");
    } else if (endpoint.find("/common/resource/elevator/devControl?") == 0 && method == "POST") {
      const auto device = input.get<std::string>("params.deviceName");
      const auto user = queryValue(endpoint, "userDeviceCode");
      auto& lift = sim_lifts_[key(device)];
      if (lift.holder.empty() || lift.holder != user)
        throw std::runtime_error("simulated elevator reservation required");
      if (physical_elevator_) {
        bool matches = false;
        for (const auto& entry : sim_tasks_) {
          const auto& task = entry.second;
          if (task.status == "3" && task.device == device && task.user == user) matches = true;
        }
        if (!matches) throw std::runtime_error("reservation does not match elevator device");
      }
      const auto control = input.get<std::string>("method");
      if (control == "thing.service.floorCall") {
        lift.target = input.get<std::string>("params.floor");
        if (physical_elevator_) {
          if (lift.target != "1" && lift.target != "2")
            throw std::runtime_error("Gazebo elevator only serves F1 and F2");
          physical(SimElevator::Request::CALL, lift.target == "1" ? 1 : 2);
        } else {
          lift.door = "1";
          lift.moving = lift.target != lift.floor;
          lift.arrival = now + std::chrono::milliseconds(static_cast<int64_t>(simulated_travel_sec_ * 1000));
        }
      } else if (control == "thing.service.remoteControl") {
        const auto command = input.get<std::string>("params.command");
        if (command != "1" && command != "2") throw std::runtime_error("unknown simulated door command");
        if (physical_elevator_) {
          physical(command == "1" ? SimElevator::Request::OPEN : SimElevator::Request::CLOSE);
        } else {
          if (command == "1" && lift.moving) throw std::runtime_error("simulated lift is moving");
          lift.door = command == "1" ? "3" : "1";
        }
      } else if (control == "thing.service.modSwitch") {
        lift.mode = input.get<std::string>("params.switch");
      } else throw std::runtime_error("unknown simulated elevator control");
      output.put("successful", true);
    } else if (method == "GET" && (endpoint.find("/common/resource/elevator/realtimeStatus?") == 0 ||
                                   endpoint.find("/common/resource/elevator/runtimeData?") == 0)) {
      auto device = queryValue(endpoint, "deviceNumber");
      if (device.empty()) device = queryValue(endpoint, "deviceNumberArray");
      if (device.empty()) throw std::runtime_error("simulated device is empty");
      auto& lift = sim_lifts_[key(device)];
      output.put("deviceNumber", device);
      if (physical_elevator_) {
        const auto state = physical(SimElevator::Request::STATUS);
        // Keep the field present while the cage is between landings.
        lift.floor = std::to_string(state.current_floor);
        lift.target = std::to_string(state.target_floor);
        lift.moving = state.moving;
        lift.door = state.door_open ? "3" : (state.door_closed ? "1" : "2");
        output.put("height", state.height);
        output.put("occupied", state.occupied);
        output.put("serviceStatus", state.fault ? "3" : "1");
      } else output.put("serviceStatus", "1");
      output.put("doorStatus", lift.door);
      output.put("moveStatus", lift.moving ? "2" : "1");
      output.put("resourceStatus", lift.holder.empty() ? "0" : "1");
      output.put("currentFloor", lift.floor);
      output.put("cageCurrentFloor", lift.floor);
      output.put("targetFloor", lift.target);
      output.put("runMode", lift.mode);
      output.put("currentHolder", lift.holder);
    } else throw std::runtime_error("unsupported simulated elevator endpoint");
    output.put("simulated", true);
    std::ostringstream stream;
    boost::property_tree::write_json(stream, output, false);
    result.body = stream.str();
    result.status = 200;
    result.success = true;
  } catch (const std::exception& error) {
    result.error = error.what();
  }
  ROS_INFO_STREAM("Elevator SIM signal: method=" << method << " endpoint=" << endpoint
                  << " success=" << result.success << " external_http=false");
  return result;
}
}  // namespace tile_scheduler_cpp

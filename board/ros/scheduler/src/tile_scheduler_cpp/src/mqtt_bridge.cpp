#include "tile_scheduler_cpp/log_rotation.hpp"
#include "tile_scheduler_cpp/mqtt_bridge.hpp"

#include "tile_scheduler_cpp/scheduler_node.hpp"
#include "tile_scheduler_cpp/task_command_journal.hpp"

#include <sensor_msgs/point_cloud2_iterator.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fstream>
#include <functional>
#include <iomanip>
#include <limits>
#include <mutex>
#include <netdb.h>
#include <regex>
#include <map>
#include <set>
#include <sstream>
#include <stdexcept>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <utility>
#include <vector>

namespace tile_scheduler_cpp {
namespace {
thread_local std::string command_request_id;
using MqttClock = std::chrono::steady_clock;

long long mqttElapsedMs(MqttClock::time_point start) {
  return std::chrono::duration_cast<std::chrono::milliseconds>(MqttClock::now() - start).count();
}

std::size_t mqttRequestTrace() {
  return command_request_id.empty() ? 0 : std::hash<std::string>{}(command_request_id);
}

std::mutex request_cache_mutex;
struct CachedCommand { std::string topic, reply; };
std::map<std::string, CachedCommand> request_cache;

std::string trimHardwareId(std::string value) {
  while (!value.empty() && (value.back() == '\0' || std::isspace(static_cast<unsigned char>(value.back())))) {
    value.pop_back();
  }
  std::size_t begin = 0;
  while (begin < value.size() && std::isspace(static_cast<unsigned char>(value[begin]))) {
    ++begin;
  }
  return value.substr(begin);
}

std::string readEnvironmentVariable(const char* name) {
  const char* value = std::getenv(name);
  return value == nullptr ? "" : trimHardwareId(value);
}

std::string readHardwareIdFile(const std::string& path) {
  std::ifstream input(path, std::ios::in | std::ios::binary);
  if (!input) {
    return "";
  }
  std::ostringstream contents;
  contents << input.rdbuf();
  return trimHardwareId(contents.str());
}

std::string sanitizeDeviceCodePart(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (unsigned char c : value) {
    if (std::isalnum(c)) {
      out.push_back(static_cast<char>(std::toupper(c)));
    } else if (c == '-' || c == '_') {
      out.push_back(static_cast<char>(c));
    }
  }
  return out;
}

std::string resolveHardwareDeviceCode(const std::string& prefix, std::string* source) {
  const std::pair<const char*, const char*> candidates[] = {
      {"/proc/device-tree/serial-number", "device_tree_serial"},
      {"/sys/devices/soc0/serial_number", "soc_serial"},
      {"/etc/machine-id", "machine_id_fallback"},
  };
  for (const auto& candidate : candidates) {
    const std::string value = sanitizeDeviceCodePart(readHardwareIdFile(candidate.first));
    if (!value.empty() && value != "0" && value != "0000000000000000") {
      if (source != nullptr) {
        *source = candidate.second;
      }
      return prefix + value;
    }
  }
  if (source != nullptr) {
    *source = "unavailable";
  }
  return "";
}

std::string nowMsString() {
  return std::to_string(static_cast<unsigned long long>(std::time(nullptr)) * 1000ULL);
}

bool measurePingLatency(const std::string& host,
                        int timeout_ms,
                        double& latency_ms) {
  if (host.empty()) return false;
  const std::string timeout_seconds =
      std::to_string(std::max(1, (timeout_ms + 999) / 1000));
  int output_pipe[2];
  if (::pipe(output_pipe) != 0) return false;
  const pid_t pid = ::fork();
  if (pid < 0) {
    ::close(output_pipe[0]);
    ::close(output_pipe[1]);
    return false;
  }
  if (pid == 0) {
    ::dup2(output_pipe[1], STDOUT_FILENO);
    ::dup2(output_pipe[1], STDERR_FILENO);
    ::close(output_pipe[0]);
    ::close(output_pipe[1]);
    ::execlp("ping", "ping", "-n", "-c", "1", "-W",
             timeout_seconds.c_str(), host.c_str(),
             static_cast<char*>(nullptr));
    ::_exit(127);
  }

  ::close(output_pipe[1]);
  std::string output;
  char buffer[512];
  ssize_t bytes = 0;
  while ((bytes = ::read(output_pipe[0], buffer, sizeof(buffer))) > 0) {
    output.append(buffer, static_cast<std::size_t>(bytes));
  }
  ::close(output_pipe[0]);
  int status = 0;
  if (::waitpid(pid, &status, 0) < 0 || !WIFEXITED(status) ||
      WEXITSTATUS(status) != 0) {
    return false;
  }
  const std::regex latency_pattern("time[=<]([0-9]+(?:\\.[0-9]+)?)\\s*ms");
  std::smatch match;
  if (!std::regex_search(output, match, latency_pattern) || match.size() < 2U) {
    return false;
  }
  try {
    latency_ms = std::stod(match[1].str());
  } catch (...) {
    return false;
  }
  return std::isfinite(latency_ms) && latency_ms >= 0.0;
}

void ensureParentDirectories(const std::string& file_path) {
  const std::size_t slash = file_path.find_last_of('/');
  if (slash == std::string::npos) {
    return;
  }
  const std::string directory = file_path.substr(0, slash);
  std::string current;
  if (!directory.empty() && directory.front() == '/') {
    current = "/";
  }
  std::istringstream parts(directory);
  std::string part;
  while (std::getline(parts, part, '/')) {
    if (part.empty()) {
      continue;
    }
    if (!current.empty() && current.back() != '/') {
      current.push_back('/');
    }
    current += part;
    if (::mkdir(current.c_str(), 0755) != 0 && errno != EEXIST) {
      return;
    }
  }
}

std::string singleLineLogValue(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (char character : value) {
    if (character == '\n') {
      out += "\\n";
    } else if (character == '\r') {
      out += "\\r";
    } else {
      out.push_back(character);
    }
  }
  return out;
}

std::string omitJsonStringField(std::string value, const std::string& key, const std::string& replacement) {
  const std::string quoted_key = "\"" + key + "\"";
  std::size_t search_from = 0;
  while (true) {
    const std::size_t key_pos = value.find(quoted_key, search_from);
    if (key_pos == std::string::npos) {
      break;
    }
    const std::size_t colon = value.find(':', key_pos + quoted_key.size());
    if (colon == std::string::npos) {
      break;
    }
    std::size_t value_start = colon + 1;
    while (value_start < value.size() &&
           std::isspace(static_cast<unsigned char>(value[value_start]))) {
      ++value_start;
    }
    if (value_start >= value.size() || value[value_start] != '"') {
      search_from = value_start;
      continue;
    }
    std::size_t value_end = value_start + 1;
    bool escaped = false;
    for (; value_end < value.size(); ++value_end) {
      const char c = value[value_end];
      if (escaped) {
        escaped = false;
      } else if (c == '\\') {
        escaped = true;
      } else if (c == '"') {
        break;
      }
    }
    if (value_end >= value.size()) {
      break;
    }
    value.replace(value_start + 1, value_end - value_start - 1, replacement);
    search_from = value_start + 1 + replacement.size();
  }
  return value;
}

std::string redactSensitiveJson(const std::string& value) {
  static const std::regex token_field(
      "(\"[^\"]*(?:token|authorization)[^\"]*\"[[:space:]]*:[[:space:]]*\")[^\"]*(\")",
      std::regex::icase);
  std::string redacted = omitJsonStringField(value, "imageBase64", "<omitted>");
  redacted = omitJsonStringField(std::move(redacted), "contentBase64", "<omitted>");
  redacted = omitJsonStringField(std::move(redacted), "thumbnailBase64", "<omitted>");
  return std::regex_replace(redacted, token_field, "$1***REDACTED***$2");
}

unsigned long long nowLogMilliseconds() {
  return static_cast<unsigned long long>(
      std::chrono::duration_cast<std::chrono::milliseconds>(
          std::chrono::system_clock::now().time_since_epoch()).count());
}

std::string vehicleStateName(const RobotStatus& status) {
  if (!status.chassis_connected) return "offline";
  if (status.chassis.valid && status.chassis.system_status == 2) return "fault";
  if (status.chassis.valid && status.chassis.run_status == 1) return "moving";
  if (status.chassis.valid && status.chassis.run_status == 2) return "stopped";
  if (status.chassis.valid &&
      (std::abs(status.chassis.left_wheel_speed_mps) > 0.01 ||
       std::abs(status.chassis.right_wheel_speed_mps) > 0.01)) {
    return "moving";
  }
  return "stopped";
}

std::string operationStateName(OperationState state) {
  switch (state) {
    case OperationState::Idle: return "idle";
    case OperationState::Loading: return "loading";
    case OperationState::Unloading: return "unloading";
    case OperationState::Transporting: return "transporting";
    case OperationState::ReturningToLoading: return "returning_to_loading";
    case OperationState::Parking: return "parking";
  }
  return "idle";
}

std::string taskStateName(const TaskRuntimeStatus& status) {
  switch (status.state) {
    case SchedulerState::Mapping:
    case SchedulerState::Planning:
    case SchedulerState::Ready:
      return "idle";
    case SchedulerState::Running: return operationStateName(status.operation_state);
    case SchedulerState::Paused:
      if (status.operation_state == OperationState::Loading ||
          status.operation_state == OperationState::Unloading ||
          status.operation_state == OperationState::Parking) {
        return operationStateName(status.operation_state);
      }
      return "paused";
    case SchedulerState::Stopped: return "stopped";
    case SchedulerState::Completed: return "completed";
    case SchedulerState::Error: return "error";
    case SchedulerState::Idle: return operationStateName(status.operation_state);
  }
  return "idle";
}

bool parseOperationState(std::string value, OperationState& state) {
  std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) {
    return static_cast<char>(std::tolower(c));
  });
  if (value == "idle") state = OperationState::Idle;
  else if (value == "loading") state = OperationState::Loading;
  else if (value == "unloading") state = OperationState::Unloading;
  else if (value == "parking") state = OperationState::Parking;
  else if (value == "transporting") state = OperationState::Transporting;
  else if (value == "returning_to_loading") state = OperationState::ReturningToLoading;
  else return false;
  return true;
}

std::string escapeJson(const std::string& value) {
  std::string out;
  out.reserve(value.size() + 8);
  for (char c : value) {
    switch (c) {
      case '\\': out += "\\\\"; break;
      case '"': out += "\\\""; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default: out += c; break;
    }
  }
  return out;
}

std::string base64Encode(const std::vector<uint8_t>& data) {
  static const char alphabet[] =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string encoded;
  encoded.reserve(((data.size() + 2U) / 3U) * 4U);
  for (std::size_t offset = 0; offset < data.size(); offset += 3U) {
    const uint32_t first = data[offset];
    const bool has_second = offset + 1U < data.size();
    const bool has_third = offset + 2U < data.size();
    const uint32_t second = has_second ? data[offset + 1U] : 0U;
    const uint32_t third = has_third ? data[offset + 2U] : 0U;
    const uint32_t block = (first << 16U) | (second << 8U) | third;
    encoded.push_back(alphabet[(block >> 18U) & 0x3FU]);
    encoded.push_back(alphabet[(block >> 12U) & 0x3FU]);
    encoded.push_back(has_second ? alphabet[(block >> 6U) & 0x3FU] : '=');
    encoded.push_back(has_third ? alphabet[block & 0x3FU] : '=');
  }
  return encoded;
}

std::string jsonStringField(const std::string& json, const std::string& key, const std::string& fallback = "") {
  const std::regex pattern("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"");
  std::smatch match;
  if (std::regex_search(json, match, pattern) && match.size() > 1) {
    return match[1].str();
  }
  return fallback;
}

double jsonNumberField(const std::string& json, const std::string& key, double fallback = 0.0) {
  const std::regex pattern("\"" + key +
                           "\"\\s*:\\s*(-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)");
  std::smatch match;
  if (std::regex_search(json, match, pattern) && match.size() > 1) {
    try {
      return std::stod(match[1].str());
    } catch (...) {
    }
  }
  return fallback;
}

bool jsonBoolField(const std::string& json, const std::string& key, bool fallback) {
  const std::regex pattern("\"" + key + "\"\\s*:\\s*(true|false)", std::regex::icase);
  std::smatch match;
  if (!std::regex_search(json, match, pattern) || match.size() <= 1) {
    return fallback;
  }
  std::string value = match[1].str();
  std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) { return std::tolower(c); });
  return value == "true";
}

std::string normalizedTaskPointType(const std::string& value) {
  if (value == "loading" || value == "load" || value == "装货点") return "loading";
  if (value == "unloading" || value == "unload" || value == "卸货点") return "unloading";
  if (value == "parking" || value == "park" || value == "泊车点") return "parking";
  if (value == "elevator" || value == "lift" || value == "电梯点") return "elevator";
  return value;
}

std::string taskPointJson(const TaskPoint& point) {
  std::ostringstream json;
  json << "{\"projectId\":\"" << escapeJson(point.project_id) << "\","
       << "\"pointId\":\"" << escapeJson(point.id) << "\","
       << "\"name\":\"" << escapeJson(point.name) << "\","
       << "\"type\":\"" << escapeJson(point.type) << "\","
       << "\"mapId\":\"" << escapeJson(point.map_id) << "\","
       << "\"elevatorDeviceCode\":\"" << escapeJson(point.elevator_device_code) << "\","
       << "\"elevatorPointId\":\"" << escapeJson(point.elevator_point_id) << "\","
       << "\"x\":" << point.pose.x << ","
       << "\"y\":" << point.pose.y << ","
       << "\"headingDeg\":" << point.pose.theta * 180.0 / 3.14159265358979323846 << ","
       << "\"enabled\":" << (point.enabled ? "true" : "false") << "}";
  return json.str();
}

std::string taskPointListExtra(const std::vector<TaskPoint>& points) {
  std::ostringstream extra;
  extra << "\"count\":" << points.size() << ",\"points\":[";
  for (std::size_t i = 0; i < points.size(); ++i) {
    if (i > 0) extra << ',';
    extra << taskPointJson(points[i]);
  }
  extra << ']';
  return extra.str();
}

std::vector<std::string> jsonStringArrayField(const std::string& json, const std::string& key) {
  std::vector<std::string> out;
  const std::regex array_pattern("\"" + key + "\"\\s*:\\s*\\[([^\\]]*)\\]");
  std::smatch array_match;
  if (!std::regex_search(json, array_match, array_pattern) || array_match.size() <= 1) {
    return out;
  }
  const std::string body = array_match[1].str();
  const std::regex item_pattern("\"([^\"]*)\"");
  for (std::sregex_iterator it(body.begin(), body.end(), item_pattern), end; it != end; ++it) {
    out.push_back((*it)[1].str());
  }
  return out;
}

std::vector<int> jsonIntArrayField(const std::string& json, const std::string& key) {
  std::vector<int> out;
  const std::regex array_pattern("\"" + key + "\"\\s*:\\s*\\[([^\\]]*)\\]");
  std::smatch array_match;
  if (!std::regex_search(json, array_match, array_pattern) || array_match.size() <= 1) {
    return out;
  }
  const std::string body = array_match[1].str();
  const std::regex item_pattern("-?[0-9]+");
  for (std::sregex_iterator it(body.begin(), body.end(), item_pattern), end; it != end; ++it) {
    out.push_back(std::stoi((*it)[0].str()));
  }
  return out;
}

bool jsonArrayBody(const std::string& json, const std::string& key, std::string& body) {
  const std::string quoted_key = "\"" + key + "\"";
  std::size_t pos = json.find(quoted_key);
  if (pos == std::string::npos) {
    return false;
  }
  pos = json.find(':', pos + quoted_key.size());
  if (pos == std::string::npos) {
    return false;
  }
  pos = json.find('[', pos + 1U);
  if (pos == std::string::npos) {
    return false;
  }

  int depth = 0;
  bool in_string = false;
  bool escaped = false;
  for (std::size_t i = pos; i < json.size(); ++i) {
    const char c = json[i];
    if (escaped) {
      escaped = false;
      continue;
    }
    if (c == '\\' && in_string) {
      escaped = true;
      continue;
    }
    if (c == '"') {
      in_string = !in_string;
      continue;
    }
    if (in_string) {
      continue;
    }
    if (c == '[') {
      ++depth;
    } else if (c == ']') {
      --depth;
      if (depth == 0) {
        body = json.substr(pos + 1U, i - pos - 1U);
        return true;
      }
    }
  }
  return false;
}

std::vector<std::string> jsonObjectArrayField(const std::string& json, const std::string& key) {
  std::string body;
  if (!jsonArrayBody(json, key, body)) return {};
  std::vector<std::string> objects;
  int depth = 0;
  bool in_string = false;
  bool escaped = false;
  std::size_t begin = std::string::npos;
  for (std::size_t i = 0; i < body.size(); ++i) {
    const char c = body[i];
    if (escaped) { escaped = false; continue; }
    if (c == '\\' && in_string) { escaped = true; continue; }
    if (c == '"') { in_string = !in_string; continue; }
    if (in_string) continue;
    if (c == '{') {
      if (depth == 0) begin = i;
      ++depth;
    } else if (c == '}' && depth > 0) {
      --depth;
      if (depth == 0 && begin != std::string::npos) {
        objects.push_back(body.substr(begin, i - begin + 1U));
        begin = std::string::npos;
      }
    }
  }
  return objects;
}

bool jsonObjectField(const std::string& json,
                     const std::string& key,
                     std::string& object) {
  const std::string quoted_key = "\"" + key + "\"";
  std::size_t pos = json.find(quoted_key);
  if (pos == std::string::npos) return false;
  pos = json.find(':', pos + quoted_key.size());
  if (pos == std::string::npos) return false;
  pos = json.find('{', pos + 1U);
  if (pos == std::string::npos) return false;
  const std::size_t begin = pos;
  int depth = 0;
  bool in_string = false;
  bool escaped = false;
  for (; pos < json.size(); ++pos) {
    const char c = json[pos];
    if (escaped) {
      escaped = false;
      continue;
    }
    if (c == '\\' && in_string) {
      escaped = true;
      continue;
    }
    if (c == '"') {
      in_string = !in_string;
      continue;
    }
    if (in_string) continue;
    if (c == '{') ++depth;
    if (c == '}' && --depth == 0) {
      object = json.substr(begin, pos - begin + 1U);
      return true;
    }
  }
  return false;
}

bool jsonPointArrayField(const std::string& json,
                         const std::string& key,
                         std::vector<geometry_msgs::Point>& points,
                         std::string& error) {
  std::string body;
  if (!jsonArrayBody(json, key, body)) {
    error = key + " must be a JSON array";
    return false;
  }

  points.clear();
  int depth = 0;
  bool in_string = false;
  bool escaped = false;
  std::size_t object_begin = std::string::npos;
  for (std::size_t i = 0; i < body.size(); ++i) {
    const char c = body[i];
    if (escaped) {
      escaped = false;
      continue;
    }
    if (c == '\\' && in_string) {
      escaped = true;
      continue;
    }
    if (c == '"') {
      in_string = !in_string;
      continue;
    }
    if (in_string) {
      continue;
    }
    if (c == '{') {
      if (depth == 0) {
        object_begin = i;
      }
      ++depth;
    } else if (c == '}') {
      --depth;
      if (depth < 0) {
        error = key + " contains malformed point objects";
        return false;
      }
      if (depth == 0 && object_begin != std::string::npos) {
        const std::string object = body.substr(object_begin, i - object_begin + 1U);
        geometry_msgs::Point point;
        point.x = jsonNumberField(object, "x", std::numeric_limits<double>::quiet_NaN());
        point.y = jsonNumberField(object, "y", std::numeric_limits<double>::quiet_NaN());
        point.z = jsonNumberField(object, "z", 0.0);
        if (!std::isfinite(point.x) || !std::isfinite(point.y) || !std::isfinite(point.z)) {
          error = key + " point must contain finite x and y values";
          return false;
        }
        points.push_back(point);
        object_begin = std::string::npos;
      }
    }
  }
  if (depth != 0) {
    error = key + " contains malformed point objects";
    return false;
  }
  return true;
}

std::string roadNetworkJson(const RoadNetwork& network) {
  std::ostringstream json;
  json << std::setprecision(15);
  json << "{\"projectId\":\"" << escapeJson(network.project_id) << "\","
       << "\"mapId\":\"" << escapeJson(network.map_id) << "\","
       << "\"closed\":true,"
       << "\"version\":" << network.version << ","
       << "\"updatedAt\":\"" << network.updated_at_ms << "\","
       << "\"pointCount\":" << network.points.size() << ","
       << "\"points\":[";
  for (std::size_t i = 0; i < network.points.size(); ++i) {
    if (i > 0U) {
      json << ',';
    }
    json << "{\"x\":" << network.points[i].x
         << ",\"y\":" << network.points[i].y
         << ",\"z\":" << network.points[i].z << '}';
  }
  json << "]}";
  return json.str();
}

std::string normalizedSpecialRegionType(std::string value) {
  std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) {
    return static_cast<char>(std::tolower(c));
  });
  if (value == "work" || value == "workregion") return "work";
  if (value == "obstacle" || value == "blocked") return "obstacle";
  if (value == "erase" || value == "erased") return "erase";
  if (value == "crop") return "crop";
  if (value == "slowdown" || value == "slow" || value == "speedlimit") return "slowdown";
  if (value == "oneway" || value == "one_way" || value == "one-way") return "oneWay";
  return "";
}

std::string specialRegionType(const Region& region) {
  switch (region.kind) {
    case RegionKind::Work: return "work";
    case RegionKind::Obstacle: return "obstacle";
    case RegionKind::Erase: return "erase";
    case RegionKind::Crop: return "crop";
    case RegionKind::Slowdown: return "slowdown";
    case RegionKind::OneWay: return "oneWay";
  }
  return "work";
}

RegionKind regionKindFromMqttType(const std::string& type) {
  if (type == "obstacle") return RegionKind::Obstacle;
  if (type == "erase") return RegionKind::Erase;
  if (type == "crop") return RegionKind::Crop;
  if (type == "slowdown") return RegionKind::Slowdown;
  if (type == "oneWay") return RegionKind::OneWay;
  return RegionKind::Work;
}

std::string regionJson(const Region& region) {
  std::ostringstream json;
  json << std::setprecision(15)
       << "{\"projectId\":\"" << escapeJson(region.project_id) << "\","
       << "\"regionId\":\"" << escapeJson(region.id) << "\","
       << "\"name\":\"" << escapeJson(region.name) << "\","
       << "\"mapId\":\"" << escapeJson(region.map_id) << "\","
       << "\"type\":\"" << specialRegionType(region) << "\","
       << "\"enabled\":" << (region.enabled ? "true" : "false") << ","
       << "\"order\":" << region.order << ","
       << "\"direction\":\"" << escapeJson(region.direction) << "\","
       << "\"startX\":" << region.start_pose.x << ","
       << "\"startY\":" << region.start_pose.y << ","
       << "\"startHeadingDeg\":" << region.start_pose.theta * 180.0 / 3.14159265358979323846 << ","
       << "\"endX\":" << region.end_pose.x << ","
       << "\"endY\":" << region.end_pose.y << ","
       << "\"endHeadingDeg\":" << region.end_pose.theta * 180.0 / 3.14159265358979323846 << ","
       << "\"speedLimit\":" << region.speed_limit_mps << ","
       << "\"headingDeg\":" << region.one_way_heading_deg << ","
       << "\"points\":[";
  for (std::size_t i = 0; i < region.polygon.size(); ++i) {
    if (i > 0U) json << ',';
    json << "{\"x\":" << region.polygon[i].x
         << ",\"y\":" << region.polygon[i].y
         << ",\"z\":" << region.polygon[i].z << '}';
  }
  json << "]}";
  return json.str();
}

std::string regionListExtra(const std::vector<Region>& regions) {
  std::ostringstream extra;
  extra << "\"count\":" << regions.size() << ",\"regions\":[";
  for (std::size_t i = 0; i < regions.size(); ++i) {
    if (i > 0U) extra << ',';
    extra << regionJson(regions[i]);
  }
  extra << ']';
  return extra.str();
}

std::string mqttTopicFromEnvelope(const std::string& envelope) {
  return jsonStringField(envelope, "topic");
}

std::string mqttPayloadFromEnvelope(const std::string& envelope) {
  const std::string key = "\"payload\"";
  std::size_t pos = envelope.find(key);
  if (pos == std::string::npos) {
    return envelope;
  }
  pos = envelope.find(':', pos + key.size());
  if (pos == std::string::npos) {
    return "{}";
  }
  ++pos;
  while (pos < envelope.size() && std::isspace(static_cast<unsigned char>(envelope[pos]))) {
    ++pos;
  }
  if (pos >= envelope.size()) {
    return "{}";
  }
  if (envelope[pos] != '{') {
    return envelope.substr(pos);
  }

  int depth = 0;
  bool in_string = false;
  bool escaped = false;
  for (std::size_t i = pos; i < envelope.size(); ++i) {
    const char c = envelope[i];
    if (escaped) {
      escaped = false;
      continue;
    }
    if (c == '\\') {
      escaped = true;
      continue;
    }
    if (c == '"') {
      in_string = !in_string;
      continue;
    }
    if (in_string) {
      continue;
    }
    if (c == '{') {
      ++depth;
    } else if (c == '}') {
      --depth;
      if (depth == 0) {
        return envelope.substr(pos, i - pos + 1);
      }
    }
  }
  return "{}";
}

std::string resultPayload(bool success, const std::string& message, const std::string& extra = "") {
  std::ostringstream oss;
  oss << "{\"result\":\"" << (success ? "success" : "failed") << "\","
      << "\"message\":\"" << escapeJson(message) << "\"";
  if (!extra.empty()) {
    oss << "," << extra;
  }
  oss << ",\"timestamp\":\"" << nowMsString() << "\"}";
  return oss.str();
}

std::string commandResponseTopic(const std::string& dev_code, const std::string& name) {
  return "rg/cloud/deviceCtrl/" + dev_code + "/" + name + "/reply";
}

std::string fileManagementExtra(const FileManagementResult& result) {
  std::string platform_response = result.response_body;
  const std::size_t first = platform_response.find_first_not_of(" \t\r\n");
  const bool is_json = first != std::string::npos &&
                       (platform_response[first] == '{' || platform_response[first] == '[');
  if (platform_response.empty()) {
    platform_response = "null";
  } else if (!is_json) {
    platform_response = "\"" + escapeJson(platform_response) + "\"";
  }
  std::ostringstream extra;
  extra << "\"httpStatus\":" << result.http_status << ","
        << "\"fileId\":\"" << escapeJson(result.result_id) << "\","
        << "\"affectedCount\":" << result.affected_count << ","
        << "\"platformResponse\":"
        << platform_response;
  if (result.download_files_json != "[]" && !result.download_files_json.empty())
    extra << ",\"downloadFiles\":" << result.download_files_json;
  return extra.str();
}

std::string folderManagementExtra(const FileManagementResult& result) {
  std::string extra = fileManagementExtra(result);
  const std::string file_id_field =
      "\"fileId\":\"" + escapeJson(result.result_id) + "\",";
  const std::size_t position = extra.find(file_id_field);
  if (position != std::string::npos) {
    extra.replace(position, file_id_field.size(),
                  "\"folderId\":\"" + escapeJson(result.result_id) + "\",");
  }
  return extra;
}

}  // namespace

class MqttBridge::BasicMqttClient {
public:
  using MessageCallback = std::function<void(const std::string&, const std::string&)>;
  using ConnectedCallback = std::function<void()>;

  BasicMqttClient(std::string host,
                  int port,
                  std::string client_id,
                  std::string username,
                  std::string password,
                  int keepalive_sec,
                  int qos,
                  std::vector<std::string> sub_topics,
                  ConnectedCallback on_connected,
                  MessageCallback on_message)
      : host_(std::move(host)),
        port_(port),
        client_id_(std::move(client_id)),
        username_(std::move(username)),
        password_(std::move(password)),
        keepalive_sec_(std::max(10, keepalive_sec)),
        qos_(std::max(0, std::min(1, qos))),
        sub_topics_(std::move(sub_topics)),
        on_connected_(std::move(on_connected)),
        on_message_(std::move(on_message)) {}

  ~BasicMqttClient() {
    stop();
  }

  void start() {
    running_.store(true);
    worker_ = std::thread([this]() { this->run(); });
  }

  void stop() {
    running_.store(false);
    closeSocket();
    if (worker_.joinable()) {
      worker_.join();
    }
  }

  bool publish(const std::string& topic, const std::string& payload) {
    std::vector<uint8_t> body;
    appendString(body, topic);
    body.insert(body.end(), payload.begin(), payload.end());
    std::vector<uint8_t> packet;
    packet.push_back(0x30);  // PUBLISH QoS0
    appendRemainingLength(packet, body.size());
    packet.insert(packet.end(), body.begin(), body.end());
    if (sendPacket(packet)) {
      return true;
    }
    std::lock_guard<std::mutex> lock(queue_mutex_);
    if (outbound_queue_.size() >= 50) {
      outbound_queue_.erase(outbound_queue_.begin());
    }
    outbound_queue_.push_back(packet);
    return false;
  }

private:
  static void appendUint16(std::vector<uint8_t>& out, uint16_t value) {
    out.push_back(static_cast<uint8_t>((value >> 8) & 0xFF));
    out.push_back(static_cast<uint8_t>(value & 0xFF));
  }

  static void appendString(std::vector<uint8_t>& out, const std::string& value) {
    appendUint16(out, static_cast<uint16_t>(value.size()));
    out.insert(out.end(), value.begin(), value.end());
  }

  static void appendRemainingLength(std::vector<uint8_t>& out, std::size_t value) {
    do {
      uint8_t encoded = static_cast<uint8_t>(value % 128);
      value /= 128;
      if (value > 0) {
        encoded |= 128;
      }
      out.push_back(encoded);
    } while (value > 0);
  }

  static uint16_t readUint16(const std::vector<uint8_t>& data, std::size_t offset) {
    if (offset + 1 >= data.size()) {
      throw std::runtime_error("mqtt uint16 out of range");
    }
    return static_cast<uint16_t>((data[offset] << 8) | data[offset + 1]);
  }

  int connectTcp() {
    struct addrinfo hints;
    std::memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;

    struct addrinfo* result = nullptr;
    const std::string port_str = std::to_string(port_);
    const int gai = getaddrinfo(host_.c_str(), port_str.c_str(), &hints, &result);
    if (gai != 0) {
      ROS_WARN_STREAM("MQTT getaddrinfo failed: host=" << host_ << " err=" << gai_strerror(gai));
      return -1;
    }

    int fd = -1;
    for (struct addrinfo* rp = result; rp != nullptr; rp = rp->ai_next) {
      fd = ::socket(rp->ai_family, rp->ai_socktype, rp->ai_protocol);
      if (fd < 0) {
        continue;
      }
      if (::connect(fd, rp->ai_addr, rp->ai_addrlen) == 0) {
        break;
      }
      ::close(fd);
      fd = -1;
    }
    freeaddrinfo(result);

    if (fd >= 0) {
      struct timeval tv;
      tv.tv_sec = 1;
      tv.tv_usec = 0;
      setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
      setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
    }
    return fd;
  }

  bool readExact(uint8_t* data, std::size_t size, bool allow_idle_timeout = false) {
    std::size_t got = 0;
    while (running_.load() && got < size) {
      const ssize_t n = ::recv(socket_fd_, data + got, size - got, 0);
      if (n > 0) {
        got += static_cast<std::size_t>(n);
        continue;
      }
      if (n < 0 && errno == EINTR) continue;
      if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
        if (allow_idle_timeout && got == 0) return false;
        throw std::runtime_error("mqtt receive timed out inside a packet: read_bytes=" +
                                 std::to_string(got) + " expected_bytes=" + std::to_string(size));
      }
      throw std::runtime_error("mqtt socket read failed");
    }
    return got == size;
  }

  bool writeAll(const uint8_t* data, std::size_t size, std::size_t& sent) {
    while (running_.load() && sent < size) {
      const ssize_t n = ::send(socket_fd_, data + sent, size - sent, MSG_NOSIGNAL);
      if (n > 0) {
        sent += static_cast<std::size_t>(n);
        continue;
      }
      if (n < 0 && errno == EINTR) continue;
      return false;
    }
    return sent == size;
  }

  bool sendPacket(const std::vector<uint8_t>& packet) {
    const auto started = MqttClock::now();
    std::lock_guard<std::mutex> lock(send_mutex_);
    if (!connected_.load() || socket_fd_ < 0) {
      return false;
    }
    std::size_t sent = 0;
    if (writeAll(packet.data(), packet.size(), sent)) return true;
    const int error = errno;
    ROS_WARN_STREAM("MQTT socket write failed: frame_type=" << static_cast<int>(packet.front() >> 4)
                    << " expected_bytes=" << packet.size() << " written_bytes=" << sent
                    << " errno=" << error << " elapsed_ms=" << mqttElapsedMs(started));
    // A partial write leaves the stream at an unknown packet boundary.
    connected_.store(false);
    ::shutdown(socket_fd_, SHUT_RDWR);
    return false;
  }

  bool sendConnect() {
    std::vector<uint8_t> body;
    appendString(body, "MQTT");
    body.push_back(4);  // MQTT 3.1.1
    uint8_t flags = 0x02;  // clean session
    if (!username_.empty()) {
      flags |= 0x80;
    }
    if (!password_.empty()) {
      flags |= 0x40;
    }
    body.push_back(flags);
    appendUint16(body, static_cast<uint16_t>(keepalive_sec_));
    appendString(body, client_id_);
    if (!username_.empty()) {
      appendString(body, username_);
    }
    if (!password_.empty()) {
      appendString(body, password_);
    }

    std::vector<uint8_t> packet;
    packet.push_back(0x10);
    appendRemainingLength(packet, body.size());
    packet.insert(packet.end(), body.begin(), body.end());
    {
      std::lock_guard<std::mutex> lock(send_mutex_);
      std::size_t sent = 0;
      if (!writeAll(packet.data(), packet.size(), sent)) {
        return false;
      }
    }

    uint8_t header = 0;
    if (!readExact(&header, 1) || header != 0x20) {
      return false;
    }
    uint8_t remaining = 0;
    if (!readExact(&remaining, 1) || remaining != 2) {
      return false;
    }
    uint8_t ack[2] = {0, 0};
    if (!readExact(ack, 2)) {
      return false;
    }
    if (ack[1] != 0) {
      ROS_WARN_STREAM("MQTT CONNACK failed: rc=" << static_cast<int>(ack[1]));
      return false;
    }
    connected_.store(true);
    ROS_INFO_STREAM("MQTT login success: broker=" << host_ << ":" << port_ << " client_id=" << client_id_);
    return true;
  }

  uint16_t sendSubscribe(const std::string& topic) {
    if (next_packet_id_ == 0) next_packet_id_ = 1;
    const uint16_t packet_id = next_packet_id_++;
    std::vector<uint8_t> body;
    appendUint16(body, packet_id);
    appendString(body, topic);
    body.push_back(static_cast<uint8_t>(qos_));

    std::vector<uint8_t> packet;
    packet.push_back(0x82);
    appendRemainingLength(packet, body.size());
    packet.insert(packet.end(), body.begin(), body.end());
    if (!sendPacket(packet)) throw std::runtime_error("mqtt subscribe send failed");
    return packet_id;
  }

  bool sendPing() {
    const std::vector<uint8_t> packet{0xC0, 0x00};
    return sendPacket(packet);
  }

  bool sendPubAck(uint16_t packet_id) {
    std::vector<uint8_t> packet{0x40, 0x02,
                                static_cast<uint8_t>((packet_id >> 8) & 0xFF),
                                static_cast<uint8_t>(packet_id & 0xFF)};
    return sendPacket(packet);
  }

  void flushQueue() {
    std::vector<std::vector<uint8_t>> queue;
    {
      std::lock_guard<std::mutex> lock(queue_mutex_);
      queue.swap(outbound_queue_);
    }
    for (const auto& packet : queue) {
      if (!sendPacket(packet)) {
        std::lock_guard<std::mutex> lock(queue_mutex_);
        outbound_queue_.insert(outbound_queue_.begin(), packet);
        break;
      }
    }
  }

  bool readPacket(uint8_t& header, std::vector<uint8_t>& body) {
    if (!readExact(&header, 1, true)) {
      return false;
    }
    std::size_t multiplier = 1;
    std::size_t remaining = 0;
    uint8_t encoded = 0;
    do {
      if (!readExact(&encoded, 1)) return false;
      remaining += (encoded & 127) * multiplier;
      multiplier *= 128;
      if (multiplier > 128 * 128 * 128) {
        throw std::runtime_error("mqtt remaining length malformed");
      }
    } while ((encoded & 128) != 0);

    body.assign(remaining, 0);
    if (remaining > 0 && !readExact(body.data(), remaining)) {
      return false;
    }
    return true;
  }

  void handlePublish(uint8_t header, const std::vector<uint8_t>& body) {
    if (body.size() < 2) {
      return;
    }
    const uint16_t topic_len = readUint16(body, 0);
    if (2U + topic_len > body.size()) {
      return;
    }
    const std::string topic(reinterpret_cast<const char*>(body.data() + 2), topic_len);
    std::size_t payload_offset = 2U + topic_len;
    const int qos = (header >> 1) & 0x03;
    uint16_t packet_id = 0;
    if (qos > 0) {
      if (payload_offset + 2 > body.size()) {
        return;
      }
      packet_id = readUint16(body, payload_offset);
      payload_offset += 2;
    }
    const std::string payload(reinterpret_cast<const char*>(body.data() + payload_offset),
                              body.size() - payload_offset);
    if (qos == 1) {
      sendPubAck(packet_id);
    }
    if ((header & 0x01) != 0 && topic.find("/control/manual") != std::string::npos) {
      ROS_WARN("Ignoring retained manual drive message after MQTT subscription");
      return;
    }
    if (on_message_) {
      on_message_(topic, payload);
    }
  }

  void closeSocket() {
    std::lock_guard<std::mutex> lock(send_mutex_);
    if (socket_fd_ >= 0) {
      ::close(socket_fd_);
      socket_fd_ = -1;
    }
    connected_.store(false);
  }

  void run() {
    uint64_t connection_number = 0;
    while (running_.load()) {
      auto last_frame = MqttClock::now();
      auto last_publish = last_frame;
      uint64_t received_frames = 0;
      uint64_t received_publishes = 0;
      try {
        socket_fd_ = connectTcp();
        if (socket_fd_ < 0 || !sendConnect()) {
          closeSocket();
          std::this_thread::sleep_for(std::chrono::seconds(3));
          continue;
        }
        ++connection_number;
        last_frame = last_publish = MqttClock::now();
        std::set<uint16_t> pending_subscriptions;
        for (const auto& topic : sub_topics_) pending_subscriptions.insert(sendSubscribe(topic));
        flushQueue();
        if (on_connected_) {
          on_connected_();
        }

        const auto subscription_deadline = MqttClock::now() + std::chrono::seconds(10);
        const auto ping_interval = std::chrono::seconds(keepalive_sec_ / 2);
        auto last_ping = MqttClock::now();
        bool awaiting_ping_reply = false;
        while (running_.load() && connected_.load()) {
          uint8_t header = 0;
          std::vector<uint8_t> body;
          if (readPacket(header, body)) {
            ++received_frames;
            last_frame = MqttClock::now();
            const uint8_t type = static_cast<uint8_t>(header >> 4);
            if (type == 3) {
              ++received_publishes;
              last_publish = last_frame;
              handlePublish(header, body);
            } else if (type == 9) {
              if (body.size() != 3 || body[2] > 1) {
                throw std::runtime_error("mqtt command subscription rejected");
              }
              if (pending_subscriptions.erase(readUint16(body, 0)) && pending_subscriptions.empty()) {
                ROS_INFO_STREAM("MQTT command subscriptions confirmed by broker: connection="
                                << connection_number << " wall_ms=" << nowLogMilliseconds());
              }
            } else if (type == 13) {
              if (awaiting_ping_reply) {
                ROS_INFO_STREAM("MQTT heartbeat rx: connection=" << connection_number
                                << " rtt_ms=" << mqttElapsedMs(last_ping)
                                << " wall_ms=" << nowLogMilliseconds());
              }
              awaiting_ping_reply = false;
            }
          }
          const auto now = MqttClock::now();
          if (!pending_subscriptions.empty() && now >= subscription_deadline) {
            throw std::runtime_error("mqtt command subscription acknowledgement timed out");
          }
          if (now - last_ping >= ping_interval) {
            if (awaiting_ping_reply) throw std::runtime_error("mqtt ping response timed out");
            if (!sendPing()) {
              throw std::runtime_error("mqtt ping failed");
            }
            awaiting_ping_reply = true;
            last_ping = now;
            ROS_INFO_STREAM("MQTT heartbeat tx: connection=" << connection_number
                            << " last_frame_age_ms=" << mqttElapsedMs(last_frame)
                            << " publishes=" << received_publishes
                            << " wall_ms=" << nowLogMilliseconds());
          }
        }
      } catch (const std::exception& exc) {
        if (running_.load()) {
          ROS_WARN_STREAM("MQTT connection lost: " << exc.what()
                          << " connection=" << connection_number
                          << " received_frames=" << received_frames
                          << " received_publishes=" << received_publishes
                          << " last_frame_age_ms=" << mqttElapsedMs(last_frame)
                          << " last_publish_age_ms=" << mqttElapsedMs(last_publish)
                          << " wall_ms=" << nowLogMilliseconds());
        }
      }
      closeSocket();
      if (running_.load()) {
        std::this_thread::sleep_for(std::chrono::seconds(3));
      }
    }
  }

  std::string host_;
  int port_{1883};
  std::string client_id_;
  std::string username_;
  std::string password_;
  int keepalive_sec_{60};
  int qos_{1};
  std::vector<std::string> sub_topics_;
  ConnectedCallback on_connected_;
  MessageCallback on_message_;
  std::atomic<bool> running_{false};
  std::atomic<bool> connected_{false};
  std::thread worker_;
  std::mutex send_mutex_;
  std::mutex queue_mutex_;
  std::vector<std::vector<uint8_t>> outbound_queue_;
  int socket_fd_{-1};
  uint16_t next_packet_id_{1};
};

MqttBridge::MqttBridge(ros::NodeHandle& nh, ros::NodeHandle& pnh, SchedulerNode& scheduler)
    : nh_(nh), pnh_(pnh), scheduler_(scheduler) {
  pnh_.param<bool>("mqtt_enabled", enabled_, false);
  std::string state_directory;
  pnh_.param<std::string>("persist_state_dir", state_directory, "temp/tile_scheduler_state");
  task_command_journal_.reset(new TaskCommandJournal(state_directory));
  bool simulation = false;
  pnh_.param("simulation", simulation, false);
  if (simulation) pnh_.param("sim_app_robot_marker_heading_offset_deg", robot_marker_heading_offset_deg_, 0.0);
  pnh_.param<std::string>("device_code", dev_code_, "");
  if (dev_code_.empty()) {
    pnh_.param<std::string>("mqtt_dev_code", dev_code_, "XM00013326072415543179801");
  }
  std::string dev_code_prefix;
  pnh_.param<std::string>("mqtt_dev_code_prefix", dev_code_prefix, "TC_");
  std::string dev_code_source = "configured";
  if (dev_code_.empty() || dev_code_ == "auto" || dev_code_ == "AUTO") {
    dev_code_ = resolveHardwareDeviceCode(dev_code_prefix, &dev_code_source);
  }
  if (dev_code_.empty()) {
    ROS_ERROR("MQTT devCode auto resolution failed: no hardware serial or machine-id available");
  } else {
    ROS_INFO_STREAM("MQTT devCode resolved: dev_code=" << dev_code_ << " source=" << dev_code_source);
  }
  pnh_.param<std::string>("mqtt_broker_host", broker_host_, "14.18.91.10");
  pnh_.param<int>("mqtt_broker_port", broker_port_, 1883);
  pnh_.param<std::string>("mqtt_client_id", client_id_, "auto");
  if (client_id_.empty() || client_id_ == "auto" || client_id_ == "AUTO") {
    client_id_ = "tilecarrier-" + dev_code_;
  }
  pnh_.param<std::string>("mqtt_username", username_, "");
  pnh_.param<std::string>("mqtt_password", password_, "");
  std::string credential_source = "ros_param";
  if (username_.empty()) {
    username_ = readEnvironmentVariable("MQTT_USERNAME");
    credential_source = username_.empty() ? "unset" : "MQTT_USERNAME";
  }
  if (username_.empty()) {
    username_ = readEnvironmentVariable("MQTT_ACCESS_KEY");
    credential_source = username_.empty() ? "unset" : "MQTT_ACCESS_KEY";
  }
  if (password_.empty()) {
    password_ = readEnvironmentVariable("MQTT_PASSWORD");
  }
  if (password_.empty()) {
    password_ = readEnvironmentVariable("MQTT_ACCESS_SECRET");
  }
  ROS_INFO_STREAM("MQTT credentials resolved: username_source=" << credential_source
                  << " password_configured=" << (!password_.empty() ? "true" : "false"));
  pnh_.param<int>("mqtt_keepalive_sec", keepalive_sec_, 60);
  pnh_.param<int>("mqtt_qos", qos_, 1);
  pnh_.param<bool>("mqtt_use_ros_transport", use_ros_transport_, false);
  if (!pnh_.getParam("mqtt_sub_topics", sub_topics_) || sub_topics_.empty()) {
    sub_topics_ = {
        "rg/cloud/deviceCtrl/" + dev_code_ + "/#",
    };
  }
  pnh_.param<std::string>("mqtt_incoming_ros_topic", incoming_ros_topic_, "/tile_scheduler/mqtt/incoming");
  pnh_.param<std::string>("mqtt_outgoing_ros_topic", outgoing_ros_topic_, "/tile_scheduler/mqtt/outgoing");
  pnh_.param<double>("mqtt_status_period_sec", status_period_sec_, 1.0);
  pnh_.param<bool>("mqtt_traffic_log_enabled", traffic_log_enabled_, true);
  pnh_.param<std::string>("mqtt_traffic_log_file", traffic_log_file_, "temp/logs/mqtt.log");
  pnh_.param<double>("mqtt_status_log_period_sec", status_log_period_sec_, 10.0);
  pnh_.param<bool>("mqtt_network_latency_enabled", network_latency_enabled_, true);
  pnh_.param<double>("mqtt_network_latency_period_sec",
                     network_latency_period_sec_, 5.0);
  pnh_.param<int>("mqtt_network_latency_timeout_ms",
                  network_latency_timeout_ms_, 1000);
  pnh_.param<std::string>("mqtt_global_path_topic", global_path_topic_,
                          "/move_base/GlobalPlanner/plan");
  pnh_.param<int>("mqtt_global_path_max_points", global_path_max_points_, 1000);
  pnh_.param<std::string>("mqtt_moved_path_topic", moved_path_topic_,
                          "/moved_path");
  pnh_.param<std::string>("mqtt_path_points_topic", path_points_topic_,
                          "/free_points");
  pnh_.param<int>("mqtt_auxiliary_path_max_points",
                  auxiliary_path_max_points_, 5000);
  pnh_.param<bool>("map_delete_sync_file_server_enabled",
                   map_delete_sync_file_server_enabled_, false);
  status_log_period_sec_ = std::max(0.0, status_log_period_sec_);
  network_latency_period_sec_ = std::max(1.0, network_latency_period_sec_);
  network_latency_timeout_ms_ = std::max(100, network_latency_timeout_ms_);
  global_path_max_points_ = std::max(1, global_path_max_points_);
  auxiliary_path_max_points_ = std::max(1, auxiliary_path_max_points_);
  if (traffic_log_enabled_ && !traffic_log_file_.empty()) {
    ensureParentDirectories(traffic_log_file_);
    // Existing traffic is retained across scheduler restarts.
  }
  status_period_sec_ = std::max(0.2, status_period_sec_);
  broker_port_ = std::max(1, broker_port_);
  keepalive_sec_ = std::max(10, keepalive_sec_);
  qos_ = std::max(0, std::min(1, qos_));
}

MqttBridge::~MqttBridge() {
  stop();
}

void MqttBridge::start() {
  if (!enabled_) {
    ROS_INFO("MQTT bridge disabled");
    return;
  }
  if (dev_code_.empty()) {
    ROS_ERROR("MQTT bridge not started: mqtt_dev_code could not be resolved");
    return;
  }
  global_path_sub_ = nh_.subscribe(global_path_topic_, 1, &MqttBridge::onGlobalPath, this);
  ROS_INFO_STREAM("MQTT global path cache subscribed: topic=" << global_path_topic_
                  << " max_points=" << global_path_max_points_);
  moved_path_sub_ = nh_.subscribe(moved_path_topic_, 1, &MqttBridge::onMovedPath, this);
  path_points_sub_ = nh_.subscribe(
      path_points_topic_, 1, &MqttBridge::onPathPoints, this);
  ROS_INFO_STREAM("MQTT auxiliary path caches subscribed: moved_path_topic="
                  << moved_path_topic_ << " path_points_topic=" << path_points_topic_
                  << " max_points=" << auxiliary_path_max_points_);
  if (use_ros_transport_) {
    outgoing_pub_ = nh_.advertise<std_msgs::String>(outgoing_ros_topic_, 20, false);
    incoming_sub_ = nh_.subscribe(incoming_ros_topic_, 20, &MqttBridge::onIncoming, this);
    ROS_INFO_STREAM("MQTT bridge enabled via ROS transport: in=" << incoming_ros_topic_
                    << " out=" << outgoing_ros_topic_);
  } else {
    direct_client_.reset(new BasicMqttClient(
        broker_host_, broker_port_, client_id_, username_, password_, keepalive_sec_, qos_, sub_topics_,
        [this]() {
          publishEnvelope("rg/cloud/deviceState/002/" + dev_code_ + "/online",
                          "{\"message\":\"设备在线\",\"timestamp\":\"" +
                              nowMsString() + "\"}");
          ROS_INFO_STREAM("MQTT online state published after connection: dev_code="
                          << dev_code_);
        },
        [this](const std::string& topic, const std::string& payload) { this->handleCommand(topic, payload); }));
    direct_client_->start();
    ROS_INFO_STREAM("MQTT bridge enabled via direct MQTT: broker=" << broker_host_ << ":" << broker_port_
                    << " client_id=" << client_id_);
  }
  ROS_INFO_STREAM("MQTT traffic log: "
                  << (traffic_log_enabled_ ? traffic_log_file_ : "disabled"));
  if (network_latency_enabled_) {
    network_latency_running_.store(true);
    network_latency_thread_ = std::thread(&MqttBridge::networkLatencyLoop, this);
    ROS_INFO_STREAM("MQTT broker latency monitoring started: host=" << broker_host_
                    << " period_sec=" << network_latency_period_sec_
                    << " timeout_ms=" << network_latency_timeout_ms_);
  }
  status_timer_ = nh_.createTimer(ros::Duration(status_period_sec_), &MqttBridge::publishStatus, this);
  if (use_ros_transport_) {
    publishEnvelope("rg/cloud/deviceState/002/" + dev_code_ + "/online",
                    "{\"message\":\"设备在线\",\"timestamp\":\"" +
                        nowMsString() + "\"}");
  }
}

void MqttBridge::stop() {
  if (!enabled_) {
    return;
  }
  network_latency_running_.store(false);
  network_latency_wait_cv_.notify_all();
  if (network_latency_thread_.joinable()) network_latency_thread_.join();
  std::thread project_transfer;
  {
    std::lock_guard<std::mutex> lock(project_transfer_mutex_);
    if (project_transfer_thread_.joinable()) {
      project_transfer = std::move(project_transfer_thread_);
    }
  }
  if (project_transfer.joinable()) project_transfer.join();
  {
    std::lock_guard<std::mutex> lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  }
  publishEnvelope("rg/cloud/deviceState/002/" + dev_code_ + "/offline",
                  "{\"message\":\"调度程序退出\",\"timestamp\":\"" + nowMsString() + "\"}");
  status_timer_.stop();
  incoming_sub_.shutdown();
  global_path_sub_.shutdown();
  moved_path_sub_.shutdown();
  path_points_sub_.shutdown();
  outgoing_pub_.shutdown();
  if (direct_client_) {
    direct_client_->stop();
    direct_client_.reset();
  }
}

void MqttBridge::networkLatencyLoop() {
  while (network_latency_running_.load()) {
    double latency_ms = 0.0;
    const bool available =
        measurePingLatency(broker_host_, network_latency_timeout_ms_, latency_ms);
    {
      std::lock_guard<std::mutex> lock(network_latency_mutex_);
      network_latency_available_ = available;
      network_latency_ms_ = available ? latency_ms : 0.0;
    }
    std::unique_lock<std::mutex> wait_lock(network_latency_wait_mutex_);
    network_latency_wait_cv_.wait_for(
        wait_lock, std::chrono::duration<double>(network_latency_period_sec_),
        [this]() { return !network_latency_running_.load(); });
  }
}

void MqttBridge::onIncoming(const std_msgs::String::ConstPtr& msg) {
  const std::string topic = mqttTopicFromEnvelope(msg->data);
  const std::string payload = mqttPayloadFromEnvelope(msg->data);
  if (topic.empty()) {
    ROS_WARN_STREAM("MQTT bridge incoming message missing topic: " << msg->data);
    return;
  }
  handleCommand(topic, payload);
}

void MqttBridge::onGlobalPath(const nav_msgs::Path::ConstPtr& msg) {
  std::lock_guard<std::mutex> lock(global_path_mutex_);
  latest_global_path_ = *msg;
  latest_global_path_received_at_ = ros::Time::now();
  global_path_available_ = true;
  if (msg->poses.empty()) {
    ROS_WARN_STREAM("Global path received but empty: topic=" << global_path_topic_
                    << " frame_id="
                    << (msg->header.frame_id.empty() ? "<empty>"
                                                     : msg->header.frame_id)
                    << " stamp_ns=" << msg->header.stamp.toNSec()
                    << " (planner did not produce a path)");
  } else {
    ROS_INFO_STREAM_THROTTLE(
        30.0, "Global path received: topic=" << global_path_topic_
                                             << " frame_id="
                                             << msg->header.frame_id
                                             << " points="
                                             << msg->poses.size());
  }
}

void MqttBridge::onMovedPath(const nav_msgs::Path::ConstPtr& msg) {
  std::lock_guard<std::mutex> lock(moved_path_mutex_);
  latest_moved_path_ = *msg;
  latest_moved_path_received_at_ = ros::Time::now();
  moved_path_available_ = true;
  ROS_INFO_STREAM_THROTTLE(
      30.0, "Moved path received: topic=" << moved_path_topic_
                                          << " frame_id="
                                          << (msg->header.frame_id.empty()
                                                  ? "<empty>"
                                                  : msg->header.frame_id)
                                          << " points=" << msg->poses.size());
}

void MqttBridge::onPathPoints(const sensor_msgs::PointCloud2::ConstPtr& msg) {
  const auto has_field = [&msg](const std::string& name) {
    return std::any_of(msg->fields.begin(), msg->fields.end(),
                       [&name](const sensor_msgs::PointField& field) {
                         return field.name == name;
                       });
  };
  if (!has_field("x") || !has_field("y")) {
    ROS_WARN_STREAM_THROTTLE(
        5.0, "PointCloud2 ignored: topic=" << path_points_topic_
                                            << " requires x/y fields");
    return;
  }

  nav_msgs::Path path;
  path.header = msg->header;
  path.poses.reserve(static_cast<std::size_t>(msg->width) *
                     static_cast<std::size_t>(msg->height));
  try {
    sensor_msgs::PointCloud2ConstIterator<float> iter_x(*msg, "x");
    sensor_msgs::PointCloud2ConstIterator<float> iter_y(*msg, "y");
    const auto end_x = iter_x.end();
    if (has_field("z")) {
      sensor_msgs::PointCloud2ConstIterator<float> iter_z(*msg, "z");
      for (; iter_x != end_x; ++iter_x, ++iter_y, ++iter_z) {
        if (!std::isfinite(*iter_x) || !std::isfinite(*iter_y) ||
            !std::isfinite(*iter_z)) {
          continue;
        }
        geometry_msgs::PoseStamped pose;
        pose.header = msg->header;
        pose.pose.position.x = *iter_x;
        pose.pose.position.y = *iter_y;
        pose.pose.position.z = *iter_z;
        pose.pose.orientation.w = 1.0;
        path.poses.push_back(pose);
      }
    } else {
      for (; iter_x != end_x; ++iter_x, ++iter_y) {
        if (!std::isfinite(*iter_x) || !std::isfinite(*iter_y)) {
          continue;
        }
        geometry_msgs::PoseStamped pose;
        pose.header = msg->header;
        pose.pose.position.x = *iter_x;
        pose.pose.position.y = *iter_y;
        pose.pose.position.z = 0.0;
        pose.pose.orientation.w = 1.0;
        path.poses.push_back(pose);
      }
    }
  } catch (const std::runtime_error& exception) {
    ROS_WARN_STREAM_THROTTLE(
        5.0, "PointCloud2 conversion failed: topic=" << path_points_topic_
                                                       << " error="
                                                       << exception.what());
    return;
  }

  std::lock_guard<std::mutex> lock(path_points_mutex_);
  latest_path_points_ = std::move(path);
  latest_path_points_received_at_ = ros::Time::now();
  path_points_available_ = true;
  if (latest_path_points_.poses.empty()) {
    ROS_WARN_STREAM("Free points received but empty: topic=" << path_points_topic_
                    << " frame_id="
                    << (msg->header.frame_id.empty() ? "<empty>"
                                                     : msg->header.frame_id)
                    << " raw_points="
                    << static_cast<std::size_t>(msg->width) *
                           static_cast<std::size_t>(msg->height));
  } else {
    ROS_INFO_STREAM_THROTTLE(
        30.0, "Free points received: topic=" << path_points_topic_
                                             << " frame_id="
                                             << msg->header.frame_id
                                             << " points="
                                             << latest_path_points_.poses.size());
  }
}

double MqttBridge::robotMarkerHeadingDeg(double yaw) const {
  return std::remainder(yaw * 180.0 / 3.14159265358979323846 + robot_marker_heading_offset_deg_, 360.0);
}

void MqttBridge::publishStatus(const ros::TimerEvent&) {
  const RobotStatus status = scheduler_.currentStatus();
  const TaskRuntimeStatus task_status = scheduler_.taskRuntimeStatus();
  bool network_latency_available = false;
  double network_latency_ms = 0.0;
  {
    std::lock_guard<std::mutex> lock(network_latency_mutex_);
    network_latency_available = network_latency_available_;
    network_latency_ms = network_latency_ms_;
  }
  std::ostringstream payload;
  payload << "{\"reported\":{"
          << "\"hasPose\":" << (status.has_pose ? "true" : "false") << ","
          << "\"odomX\":" << status.pose.x << ","
          << "\"odomY\":" << status.pose.y << ","
          << "\"headingDeg\":" << robotMarkerHeadingDeg(status.pose.theta) << ","
          << "\"baseHeadingDeg\":" << status.pose.theta * 180.0 / 3.14159265358979323846 << ","
          << "\"chassisConnected\":" << (status.chassis_connected ? "true" : "false") << ","
          << "\"vehicleState\":\""
          << (scheduler_.emergencyStopActive() ? "emergency_stop" : vehicleStateName(status)) << "\","
          << "\"radarSystemStatusAvailable\":"
          << (status.radar_system_status_available ? "true" : "false") << ","
          << "\"radarSystemStatus\":\"" << escapeJson(status.radar_system_status) << "\","
          << "\"localizationProjectId\":\"" << escapeJson(status.localization_project_id) << "\","
          << "\"localizationMapId\":\"" << escapeJson(status.localization_map_id) << "\","
          << "\"localizationSessionId\":\"" << escapeJson(status.localization_session_id) << "\","
          << "\"localizationAttemptId\":\"" << escapeJson(status.localization_attempt_id) << "\","
          << "\"mappingProjectId\":\"" << escapeJson(status.mapping_project_id) << "\","
          << "\"mappingMapId\":\"" << escapeJson(status.mapping_map_id) << "\","
          << "\"mappingFloorId\":\"" << escapeJson(status.mapping_floor_id) << "\","
          << "\"mappingSessionId\":\"" << escapeJson(status.mapping_session_id) << "\","
          << "\"radarLocalizationReady\":"
          << (status.radar_localization_ready ? "true" : "false") << ","
          << "\"radarLocalizationMessage\":\""
          << escapeJson(status.radar_localization_message) << "\","
          << "\"localizationQualityAvailable\":"
          << (status.localization_quality_available ? "true" : "false") << ","
          << "\"localizationQuality\":" << status.localization_quality << ","
          << "\"currentMapAlignmentYawAvailable\":"
          << (status.current_map_alignment_yaw_available ? "true" : "false") << ","
          << "\"currentMapAlignmentYawDeg\":" << status.current_map_alignment_yaw_deg << ","
          << "\"currentAlignmentYawAvailable\":"
          << (status.current_alignment_yaw_available ? "true" : "false") << ","
          << "\"currentAlignmentYawDeg\":" << status.current_alignment_yaw_deg << ","
          << "\"emergencyStopActive\":" << (scheduler_.emergencyStopActive() ? "true" : "false") << ","
          << "\"controlMode\":\""
          << (scheduler_.controlMode() == 0 ? "automatic" : "manual") << "\","
          << "\"controlModeValue\":" << scheduler_.controlMode() << ","
          << "\"navigationMaxSpeedMps\":" << scheduler_.navigationMaxSpeed() << ","
          << "\"serverVideoStreaming\":"
          << (scheduler_.videoStreamingOnline() ? "true" : "false") << ","
          << "\"mqttBrokerLatencyAvailable\":"
          << (network_latency_available ? "true" : "false") << ","
          << "\"mqttBrokerLatencyMs\":" << network_latency_ms << ","
          << "\"lightingStatus\":" << status.chassis.lighting_status << ","
          << "\"chassisStatusAvailable\":" << (status.chassis.valid ? "true" : "false") << ","
          << "\"batteryAvailable\":" << (status.chassis.battery_valid ? "true" : "false") << ","
          << "\"batteryLevel\":" << status.chassis.battery_level << ","
          << "\"leftWheelSpeedMps\":" << status.chassis.left_wheel_speed_mps << ","
          << "\"rightWheelSpeedMps\":" << status.chassis.right_wheel_speed_mps << ","
          << "\"brakeActuatorPosition\":" << status.chassis.brake_actuator_position << ","
          << "\"chassisSystemStatus\":" << status.chassis.system_status << ","
          << "\"chassisRunStatus\":" << status.chassis.run_status << ","
          << "\"chassisOperationMode\":" << status.chassis.operation_mode << ","
          << "\"actualSteeringAngleDeg\":" << status.chassis.actual_steering_angle_deg << ","
          << "\"cylinderPosition\":" << status.chassis.cylinder_position << ","
          << "\"deviceEmergencyFault\":" << (status.chassis.device_emergency_fault ? "true" : "false") << ","
          << "\"remoteEmergencyFault\":" << (status.chassis.remote_emergency_fault ? "true" : "false") << ","
          << "\"steeringWheelFault\":" << (status.chassis.steering_wheel_fault ? "true" : "false") << ","
          << "\"leftWheelFault\":" << (status.chassis.left_wheel_fault ? "true" : "false") << ","
          << "\"rightWheelFault\":" << (status.chassis.right_wheel_fault ? "true" : "false") << ","
          << "\"cylinderSensorFault\":" << (status.chassis.cylinder_sensor_fault ? "true" : "false") << ","
          << "\"collisionSensorTriggered\":" << (status.chassis.collision_sensor_triggered ? "true" : "false") << ","
          << "\"leftFrontObstacleTriggered\":" << (status.chassis.left_front_obstacle_triggered ? "true" : "false") << ","
          << "\"leftRearObstacleTriggered\":" << (status.chassis.left_rear_obstacle_triggered ? "true" : "false") << ","
          << "\"rightFrontObstacleTriggered\":" << (status.chassis.right_front_obstacle_triggered ? "true" : "false") << ","
          << "\"rightRearObstacleTriggered\":" << (status.chassis.right_rear_obstacle_triggered ? "true" : "false") << ","
          << "\"mapVersion\":" << scheduler_.mapVersion() << ","
          << "\"mapHistoryDiskLow\":" << (scheduler_.mapHistoryDiskLow() ? "true" : "false") << ","
          << "\"projectId\":\"" << escapeJson(status.work_project_id) << "\","
          << "\"mapId\":\"" << escapeJson(status.work_map_id) << "\","
          << "\"taskId\":\"" << escapeJson(task_status.project_id.empty() ? "" : task_status.task_id) << "\","
          << "\"taskProjectId\":\"" << escapeJson(task_status.project_id) << "\","
          << "\"taskMapId\":\"" << escapeJson(task_status.map_id) << "\","
          << "\"taskState\":\"" << taskStateName(task_status) << "\","
          << "\"taskContinueToken\":\"" << escapeJson(task_status.continue_token) << "\","
          << "\"elevatorWorkflowState\":\""
          << escapeJson(status.elevator_workflow_state) << "\","
          << "\"elevatorWorkflowMessage\":\""
          << escapeJson(status.elevator_workflow_message) << "\","
          << "\"elevatorSimulated\":" << (scheduler_.elevatorSimulationEnabled() ? "true" : "false") << ","
          << "\"simulatedElevatorDeviceCode\":\""
          << escapeJson(scheduler_.simulatedElevatorDeviceCode()) << "\","
          << "\"elevatorTaskId\":" << status.elevator_task_id << ","
          << "\"elevatorDeviceCode\":\""
          << escapeJson(status.elevator_device_code) << "\","
          << "\"currentPathPointIndex\":" << task_status.current_path_index << ","
          << "\"totalPathPoints\":" << task_status.total_path_points << ","
          << "\"taskProgressPercent\":" << task_status.progress_percent << ","
          << "\"taskStartedAt\":\"" << task_status.started_at_ms << "\","
          << "\"taskFinishedAt\":\"" << task_status.finished_at_ms << "\","
          << "\"taskReason\":\"" << escapeJson(task_status.reason) << "\""
          << ",\"currentPointId\":\"" << escapeJson(task_status.current_point_id) << "\""
          << ",\"routePointId\":\"" << escapeJson(task_status.route_point_id) << "\""
          << ",\"routePointType\":\"" << escapeJson(task_status.route_point_type) << "\""
          << ",\"currentUnloadingPointId\":\"" << escapeJson(task_status.current_unloading_point_id) << "\""
          << ",\"currentFloorId\":\"" << escapeJson(
                 status.radar_localization_ready && !status.localization_session_id.empty()
                     ? scheduler_.localizedFloorId(status) : task_status.current_floor_id) << "\""
          << ",\"currentFloorName\":\"" << escapeJson(scheduler_.currentFloorName()) << "\""
          << ",\"targetFloorId\":\"" << escapeJson(task_status.target_floor_id) << "\""
          << ",\"unloadingIndex\":" << task_status.unloading_index
          << ",\"unloadingCompletedCount\":" << task_status.unloading_completed_count
          << ",\"unloadingTargetCount\":" << task_status.unloading_target_count
          << "},\"timestamp\":\"" << nowMsString() << "\"}";
  publishEnvelope("rg/cloud/deviceData/002/" + dev_code_, payload.str());
}

void MqttBridge::publishEnvelope(const std::string& topic, const std::string& raw_payload) {
  if (!command_request_id.empty()) {
    std::lock_guard<std::mutex> lock(request_cache_mutex);
    auto found = request_cache.find(command_request_id);
    if (found != request_cache.end() && topic == found->second.topic + "/reply")
      found->second.reply = raw_payload;
  }
  std::string payload = raw_payload;
  if (!command_request_id.empty() && topic.size() >= 6 &&
      topic.compare(topic.size()-6, 6, "/reply") == 0 && !payload.empty() && payload.back() == '}') {
    payload.pop_back();
    payload += ",\"requestId\":\"" + escapeJson(command_request_id) + "\"}";
  }
  appendTrafficLog("TX", topic, payload);
  if (direct_client_) {
    const auto started = MqttClock::now();
    const bool written = direct_client_->publish(topic, payload);
    if (topic.find("/map/preview/reply") != std::string::npos ||
        topic.find("/path/preview/reply") != std::string::npos) {
      ROS_INFO_STREAM("MQTT preview socket tx: trace=" << mqttRequestTrace()
                      << " outcome=" << (written ? "socket_written" : "queued_for_reconnect")
                      << " qos=0 payload_bytes=" << payload.size()
                      << " elapsed_ms=" << mqttElapsedMs(started)
                      << " wall_ms=" << nowLogMilliseconds());
    }
    return;
  }
  std_msgs::String msg;
  msg.data = "{\"topic\":\"" + escapeJson(topic) + "\",\"payload\":" + payload + "}";
  outgoing_pub_.publish(msg);
}

void MqttBridge::publishCachedPathResponse(
    const std::string& command_suffix,
    const std::string& source_topic,
    const std::string& ready_message,
    const std::string& empty_message,
    const std::string& unavailable_message,
    const nav_msgs::Path& path,
    const ros::Time& received_at,
    bool available,
    const std::string& request_payload,
    int configured_max_points) {
  const int requested_max = static_cast<int>(
      jsonNumberField(request_payload, "maxPoints", configured_max_points));
  const std::size_t limit = static_cast<std::size_t>(
      std::max(1, std::min(configured_max_points, requested_max)));
  const std::size_t total = path.poses.size();
  const std::size_t returned = std::min(total, limit);
  const bool has_points = available && total > 0U;
  std::ostringstream extra;
  extra << std::setprecision(10)
        << "\"sourceTopic\":\"" << escapeJson(source_topic) << "\","
        << "\"available\":" << (available ? "true" : "false") << ","
        << "\"frameId\":\"" << escapeJson(path.header.frame_id) << "\","
        << "\"pathStampNs\":\"" << path.header.stamp.toNSec() << "\","
        << "\"receivedAtNs\":\"" << received_at.toNSec() << "\","
        << "\"totalPointCount\":" << total << ","
        << "\"returnedPointCount\":" << returned << ","
        << "\"truncated\":" << (returned < total ? "true" : "false") << ","
        << "\"points\":[";
  for (std::size_t i = 0; i < returned; ++i) {
    std::size_t source_index = i;
    if (returned > 1U && returned < total) {
      source_index = static_cast<std::size_t>(std::llround(
          static_cast<double>(i) * static_cast<double>(total - 1U) /
          static_cast<double>(returned - 1U)));
    }
    const geometry_msgs::Pose& pose = path.poses[source_index].pose;
    const double sin_yaw = 2.0 * (pose.orientation.w * pose.orientation.z +
                                  pose.orientation.x * pose.orientation.y);
    const double cos_yaw = 1.0 - 2.0 *
        (pose.orientation.y * pose.orientation.y +
         pose.orientation.z * pose.orientation.z);
    const double heading_deg = std::atan2(sin_yaw, cos_yaw) * 180.0 /
                               3.14159265358979323846;
    if (i != 0U) extra << ',';
    extra << "{\"index\":" << source_index
          << ",\"x\":" << pose.position.x
          << ",\"y\":" << pose.position.y
          << ",\"z\":" << pose.position.z
          << ",\"headingDeg\":" << heading_deg << '}';
  }
  extra << ']';
  publishEnvelope(commandResponseTopic(dev_code_, command_suffix),
                  resultPayload(has_points,
                                !available ? unavailable_message
                                           : (has_points ? ready_message
                                                         : empty_message),
                                extra.str()));
  ROS_INFO_STREAM("MQTT cached path query: command=" << command_suffix
                  << " available=" << (available ? "true" : "false")
                  << " has_points=" << (has_points ? "true" : "false")
                  << " frame_id="
                  << (path.header.frame_id.empty() ? "<empty>"
                                                   : path.header.frame_id)
                  << " source_topic=" << source_topic
                  << " total_points=" << total
                  << " returned_points=" << returned);
}

bool MqttBridge::startProjectTransfer(bool upload,
                                      const std::string& project_id,
                                      const std::string& same_name_policy,
                                      const std::string& token,
                                      bool publish_final_reply) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) {
    return false;
  }
  if (project_transfer_thread_.joinable()) {
    project_transfer_thread_.join();
  }
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, upload, project_id, same_name_policy, token, publish_final_reply]() {
    scheduler_.setPlatformRequestToken(token);
    const FileManagementResult result = upload
        ? scheduler_.uploadProject(project_id, same_name_policy)
        : scheduler_.downloadProject(project_id);
    const std::string operation = upload ? "upload" : "download";
    const std::string topic = "rg/cloud/deviceState/002/" + dev_code_ +
                              "/project/" + operation + "/result";
    const std::string extra = "\"projectId\":\"" + escapeJson(project_id) + "\"," +
                              fileManagementExtra(result);
    const std::string final_payload = resultPayload(result.success, result.message, extra);
    if (publish_final_reply) {
      publishEnvelope(commandResponseTopic(dev_code_, "project/" + operation),
                      final_payload);
    }
    publishEnvelope(topic, final_payload);
    ROS_INFO_STREAM("MQTT project " << operation << " finished: project_id=" << project_id
                    << " success=" << (result.success ? "true" : "false")
                    << " affected=" << result.affected_count
                    << " message=" << result.message);
    std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  });
  return true;
}

bool MqttBridge::startMapLoadWorkflow(const std::string& project_id,
                                      const std::string& map_id,
                                      const std::string& session) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) return false;
  if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread([this, project_id, map_id, session,
                                          request_id = command_request_id]() {
    command_request_id = request_id;
    const bool ok = scheduler_.prepareLocalizationMap(project_id, map_id, session);
    const auto status = scheduler_.currentStatus();
    {
      std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
      project_transfer_running_ = false;
    }
    publishEnvelope(commandResponseTopic(dev_code_, "map/importToRadar"),
                    resultPayload(ok, ok ? "map_loaded" : "map_load_failed",
                                  "\"mapId\":\"" + escapeJson(map_id) +
                                  "\",\"sessionId\":\"" +
                                  escapeJson(status.localization_session_id) + "\""));
  });
  return true;
}

bool MqttBridge::startMappingModeWorkflow(bool start, const std::string& project_id,
                                         const std::string& map_id, const std::string& floor_id,
                                         const std::string& session) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) return false;
  if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, start, project_id, map_id, floor_id, session, request_id = command_request_id]() {
    command_request_id = request_id;
    const bool ok = start ? scheduler_.startMappingSession(project_id, map_id, floor_id, session)
                          : scheduler_.cancelMappingSession(session);
    const auto topic = commandResponseTopic(dev_code_, start ? "radar/mode/mapping" : "radar/mode/idle");
    const auto result = resultPayload(ok, start ? (ok ? "ok" : "radar_mapping_topic_not_connected")
                                               : (ok ? "mapping_cancelled" : "mapping_session_not_active"));
    {
      std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
      project_transfer_running_ = false;
    }
    publishEnvelope(topic, result);
  });
  return true;
}

bool MqttBridge::startMapSaveWorkflow(const std::string& project_id,
                                      const std::string& map_id,
                                      const std::string& map_name,
                                      const std::string& floor_id,
                                      const std::string& floor_name, const std::string& session) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) {
    return false;
  }
  if (project_transfer_thread_.joinable()) {
    project_transfer_thread_.join();
  }
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, project_id, map_id, map_name, floor_id, floor_name, session,
       request_id = command_request_id]() {
    command_request_id = request_id;
    ROS_INFO_STREAM("Map save workflow started: project_id=" << project_id
                    << " map_id=" << map_id << " step=save_map");
    const bool map_saved =
        scheduler_.saveMap(project_id, map_id, map_name, floor_id, floor_name, session);
    if (!map_saved) {
      const std::string extra = "\"projectId\":\"" + escapeJson(project_id) +
          "\",\"mapId\":\"" + escapeJson(map_id) +
          "\",\"mapName\":\"" + escapeJson(map_name) +
          "\",\"floorId\":\"" + escapeJson(floor_id) +
          "\",\"floorName\":\"" + escapeJson(floor_name) +
          "\",\"step\":\"save_map\"";
      publishEnvelope(commandResponseTopic(dev_code_, "map/save"),
                      resultPayload(false, "map_or_pcd_save_failed", extra));
      ROS_ERROR_STREAM("Map save workflow failed: project_id=" << project_id
                       << " map_id=" << map_id << " step=save_map");
    } else {
      const std::string extra = "\"projectId\":\"" + escapeJson(project_id) +
          "\",\"mapId\":\"" + escapeJson(map_id) +
          "\",\"mapName\":\"" + escapeJson(map_name) +
          "\",\"floorId\":\"" + escapeJson(floor_id) +
          "\",\"floorName\":\"" + escapeJson(floor_name) +
          "\",\"step\":\"save_map\"";
      publishEnvelope(commandResponseTopic(dev_code_, "map/save"),
                      resultPayload(true, "map_saved", extra));
      ROS_INFO_STREAM("Map save workflow finished: project_id=" << project_id
                      << " map_id=" << map_id
                      << " success=true local_only=true");
    }
    std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  });
  return true;
}

bool MqttBridge::startMapUploadWorkflow(const std::string& project_id,
                                        const std::string& map_id,
                                        const std::string& same_name_policy,
                                        const std::string& token) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) {
    return false;
  }
  if (project_transfer_thread_.joinable()) {
    project_transfer_thread_.join();
  }
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, project_id, map_id, same_name_policy, token]() {
    scheduler_.setPlatformRequestToken(token);
    ROS_INFO_STREAM("MQTT specified map upload started: project_id=" << project_id
                    << " map_id=" << map_id);
    const FileManagementResult result =
        scheduler_.uploadMapData(project_id, map_id, same_name_policy);
    const std::string extra = "\"projectId\":\"" + escapeJson(project_id) +
        "\",\"mapId\":\"" + escapeJson(map_id) + "\"," +
        fileManagementExtra(result);
    const auto payload = resultPayload(result.success,
                                       result.success ? "map_uploaded" : result.message, extra);
    publishEnvelope(commandResponseTopic(dev_code_, "map/upload"), payload);
    publishEnvelope("rg/cloud/deviceState/002/" + dev_code_ + "/map/upload/result", payload);
    ROS_INFO_STREAM("MQTT specified map upload finished: project_id=" << project_id
                    << " map_id=" << map_id
                    << " success=" << (result.success ? "true" : "false")
                    << " affected=" << result.affected_count
                    << " message=" << result.message);
    std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  });
  return true;
}

bool MqttBridge::startSetCurrentFloorWorkflow(const std::string& project_id,
                                              const std::string& map_id,
                                              const std::string& floor_id) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) return false;
  if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, project_id, map_id, floor_id, request_id = command_request_id]() {
    command_request_id = request_id;
    std::string message;
    const bool ok = scheduler_.setCurrentFloor(project_id, map_id, floor_id, message);
    ROS_INFO_STREAM("MQTT current floor workflow finished: project_id=" << project_id
                    << " map_id=" << map_id
                    << " floor_id=" << floor_id
                    << " success=" << (ok ? "true" : "false")
                    << " message=" << message);
    publishEnvelope(
        commandResponseTopic(dev_code_, "floor/setCurrent"),
        resultPayload(ok, message,
                      "\"projectId\":\"" + escapeJson(project_id) + "\"," +
                      "\"mapId\":\"" + escapeJson(map_id) + "\"," +
                      "\"floorId\":\"" + escapeJson(floor_id) + "\"," +
                      "\"localizationReady\":" + (ok ? "true" : "false")));
    std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  });
  return true;
}

bool MqttBridge::startSelectedMapDownloadWorkflow(
    const std::string& project_id,
    const std::vector<std::string>& map_ids,
    bool include_project_index,
    const std::string& token) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) return false;
  if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread(
      [this, project_id, map_ids, include_project_index, token]() {
    scheduler_.setPlatformRequestToken(token);
    ROS_INFO_STREAM("Selected map download started: project_id=" << project_id
                    << " map_count=" << map_ids.size()
                    << " include_project_index="
                    << (include_project_index ? "true" : "false"));
    const FileManagementResult result =
        scheduler_.downloadSelectedMaps(project_id, map_ids, include_project_index);
    const std::string extra = "\"projectId\":\"" + escapeJson(project_id) +
        "\",\"mapIds\":\"" + escapeJson(result.result_id) +
        "\",\"mapCount\":" + std::to_string(map_ids.size()) +
        ",\"includeProjectIndex\":" +
        (include_project_index ? "true" : "false") +
        ",\"affectedFiles\":" + std::to_string(result.affected_count);
    ROS_INFO_STREAM("Selected map download finished: project_id=" << project_id
                    << " success=" << (result.success ? "true" : "false")
                    << " map_ids=" << result.result_id
                    << " include_project_index="
                    << (include_project_index ? "true" : "false")
                    << " affected_files=" << result.affected_count
                    << " message=" << result.message);
    {
      std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
      project_transfer_running_ = false;
    }
    publishEnvelope(commandResponseTopic(dev_code_, "map/downloadSelected"),
                    resultPayload(result.success,
                                  result.success ? "selected_maps_downloaded"
                                                 : result.message,
                                  extra));
  });
  return true;
}

bool MqttBridge::startTaskSetIdWorkflow(const std::string& project_id,
                                        const std::string& task_id,
                                        const std::string& token) {
  std::lock_guard<std::mutex> lock(project_transfer_mutex_);
  if (project_transfer_running_) return false;
  if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
  project_transfer_running_ = true;
  project_transfer_thread_ = std::thread([this, project_id, task_id, token]() {
    std::string token_error;
    if (!scheduler_.persistPlatformRequestToken(token, token_error)) {
      const std::string message = "failed to persist task token: " + token_error;
      publishEnvelope(commandResponseTopic(dev_code_, "task/setId"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"taskId\":\"" + escapeJson(task_id) +
                                        "\",\"projectIndexDownloaded\":false,"
                                        "\"mapsDownloaded\":false,\"affectedFiles\":0"));
      ROS_ERROR_STREAM("Task selection rejected: project_id=" << project_id
                       << " task_id=" << task_id << " message=" << message);
      std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
      project_transfer_running_ = false;
      return;
    }
    ROS_INFO_STREAM("Task selection project index download started: project_id="
                    << project_id << " task_id=" << task_id);
    const FileManagementResult download_result =
        scheduler_.downloadSelectedMaps(project_id, {}, true);
    std::string error;
    const bool selected = download_result.success &&
                          scheduler_.setTaskIdentity(project_id, task_id, error);
    const std::string message = !download_result.success
        ? "project_index download failed: " + download_result.message
        : (selected ? "task_selected_after_project_index_download" : error);
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(project_id) << "\","
          << "\"taskId\":\"" << escapeJson(task_id) << "\","
          << "\"projectIndexDownloaded\":"
          << (download_result.success ? "true" : "false") << ','
          << "\"mapsDownloaded\":false,"
          << "\"affectedFiles\":" << download_result.affected_count;
    publishEnvelope(commandResponseTopic(dev_code_, "task/setId"),
                    resultPayload(selected, message, extra.str()));
    ROS_INFO_STREAM("Task selection workflow finished: project_id=" << project_id
                    << " task_id=" << task_id
                    << " success=" << (selected ? "true" : "false")
                    << " project_index_downloaded="
                    << (download_result.success ? "true" : "false")
                    << " affected_files=" << download_result.affected_count
                    << " message=" << message);
    std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
    project_transfer_running_ = false;
  });
  return true;
}

void MqttBridge::handleTaskDispatch(const std::string& action, const std::string& payload) {
  std::lock_guard<std::mutex> lock(task_dispatch_mutex_);
  const auto reply_topic = commandResponseTopic(dev_code_, action);
  const auto project = jsonStringField(payload, "projectId");
  const auto task = jsonStringField(payload, "taskId");
  const auto continue_token = action == "task/continue" ? jsonStringField(payload, "taskContinueToken") : "";
  const auto journal_action = continue_token.empty() ? action : action + ":" + continue_token;
  const auto& request = command_request_id;
  if (request.size() > 128 || continue_token.size() > 128) {
    publishEnvelope(reply_topic, resultPayload(false, "requestId or taskContinueToken is too long"));
    return;
  }
  const bool correlated = !request.empty();
  if (correlated) {
    std::string saved_reply;
    switch (task_command_journal_->claim(dev_code_, request, journal_action, project, task, saved_reply)) {
      case TaskCommandJournal::Decision::Execute:
        break;
      case TaskCommandJournal::Decision::Replay:
        publishEnvelope(reply_topic, saved_reply);
        return;
      case TaskCommandJournal::Decision::Conflict:
        publishEnvelope(reply_topic, resultPayload(false, "requestId already belongs to another task command"));
        return;
      case TaskCommandJournal::Decision::Pending:
        publishEnvelope(reply_topic, resultPayload(false, "无法确认上次任务指令是否执行，请刷新车辆状态后再操作"));
        return;
      case TaskCommandJournal::Decision::Unavailable:
        ROS_ERROR_THROTTLE(5.0, "Cannot persist task command before dispatch");
        publishEnvelope(reply_topic, resultPayload(false, "任务指令记录不可用，指令未执行"));
        return;
    }
  }

  bool success = false;
  std::string message;
  if (scheduler_.taskRuntimeStatus().project_id.empty()) {
    message = "车辆尚未选定任务，请先在任务管理中同步任务";
  } else if (task.empty() || !scheduler_.activeTaskMatches(project, task)) {
    message = "projectId/taskId does not match active task";
  } else if (action == "task/start") {
    success = scheduler_.startTask();
    const auto status = scheduler_.taskRuntimeStatus();
    message = success ? "started" : (status.reason.empty() ? "task cannot start" : status.reason);
  } else {
    success = scheduler_.continueTask(project, task, continue_token, message);
    if (!success && message.empty()) message = "task cannot continue in the current phase";
  }
  const auto reply = resultPayload(success, message);
  if (correlated && !task_command_journal_->complete(dev_code_, request, reply)) {
    ROS_ERROR("Could not persist task command result; request remains indeterminate");
    publishEnvelope(reply_topic, resultPayload(false, "任务执行结果无法确认，请刷新车辆状态后再操作"));
    return;
  }
  publishEnvelope(reply_topic, reply);
}

void MqttBridge::handleCommand(const std::string& topic, const std::string& payload) {
  command_request_id = jsonStringField(payload, "requestId");
  const bool elevator_panel = topic + "/reply" == commandResponseTopic(dev_code_, "elevator/control");
  const auto elevator_action = elevator_panel ? jsonStringField(payload, "action") : "";
  if (!command_request_id.empty() &&
      (topic.find("/floor/setCurrent") != std::string::npos ||
       topic.find("/radar/relocalization") != std::string::npos ||
       topic.find("/radar/mode/") != std::string::npos ||
       topic.find("/map/save") != std::string::npos ||
       topic.find("/map/importToRadar") != std::string::npos ||
       (elevator_panel && elevator_action != "status"))) {
    std::string replay;
    bool duplicate = false;
    {
      std::lock_guard<std::mutex> lock(request_cache_mutex);
      auto found = request_cache.find(command_request_id);
      if (found != request_cache.end()) {
        duplicate = true;
        if (found->second.topic == topic) replay = found->second.reply;
      } else {
        if (request_cache.size() >= 1024) {
          for (auto it = request_cache.begin(); it != request_cache.end(); ++it) {
            if (!it->second.reply.empty()) { request_cache.erase(it); break; }
          }
        }
        request_cache[command_request_id] = CachedCommand{topic, ""};
      }
    }
    if (duplicate) {
      if (!replay.empty()) publishEnvelope(topic + "/reply", replay);
      return;
    }
  }
  static const std::string reply_suffix = "/reply";
  if (topic.size() >= reply_suffix.size() &&
      topic.compare(topic.size() - reply_suffix.size(), reply_suffix.size(), reply_suffix) == 0) {
    ROS_DEBUG_STREAM("MQTT bridge ignored command response topic: " << topic);
    return;
  }
  appendTrafficLog("RX", topic, payload);
  const bool polling = topic.find("/preview") != std::string::npos ||
      topic.find("/path/global/get") != std::string::npos || topic.find("/status/get") != std::string::npos;
  if (!polling) {
    const std::string redacted_payload = redactSensitiveJson(payload);
    constexpr std::size_t kConsolePayloadLimit = 2048U;
    const bool payload_truncated = redacted_payload.size() > kConsolePayloadLimit;
    ROS_INFO_STREAM("MQTT RX command: topic=" << topic
                    << " payload_bytes=" << payload.size()
                    << " payload="
                    << singleLineLogValue(redacted_payload.substr(0, kConsolePayloadLimit))
                    << (payload_truncated ? "...<truncated>" : ""));
  }

  if (topic.find("/video/stream") != std::string::npos) {
    const bool enabled = jsonBoolField(payload, "enabled", false);
    scheduler_.setVideoStreamingEnabled(enabled);
    const bool actual_enabled = scheduler_.videoStreamingEnabled();
    const bool accepted = actual_enabled == enabled;
    const char* message = actual_enabled ? "video streaming enabled" : "video streaming disabled";
    if (!accepted) message = "video image topic is not configured";
    const bool online = scheduler_.videoStreamingOnline();
    ROS_INFO_STREAM("MQTT server video streaming control: requested="
                    << (enabled ? "true" : "false")
                    << " enabled=" << (actual_enabled ? "true" : "false")
                    << " online=" << (online ? "true" : "false"));
    publishEnvelope(
        commandResponseTopic(dev_code_, "video/stream"),
        resultPayload(accepted, message,
                      "\"enabled\":" + std::string(actual_enabled ? "true" : "false") +
                          ",\"online\":" + std::string(online ? "true" : "false") +
                          ",\"playUrl\":\"" + escapeJson(scheduler_.videoPlayUrl()) + "\""));
    return;
  }

  if (topic.find("/control/mode") != std::string::npos) {
    const std::string requested = jsonStringField(payload, "mode");
    int mode = static_cast<int>(jsonNumberField(payload, "mode", -1.0));
    if (requested == "automatic" || requested == "auto") {
      mode = 0;
    } else if (requested == "manual") {
      mode = 1;
    }
    const bool accepted = scheduler_.setControlMode(
        mode, jsonStringField(payload, "reason", "mqtt_control_mode"));
    publishEnvelope(commandResponseTopic(dev_code_, "control/mode"),
                    resultPayload(
                        accepted,
                        accepted ? "control mode updated" : "mode must be automatic/manual or 0/1",
                        "\"controlMode\":\"" +
                            std::string(scheduler_.controlMode() == 0 ? "automatic" : "manual") +
                            "\",\"controlModeValue\":" +
                            std::to_string(scheduler_.controlMode())));
    return;
  }

  if (topic.find("/control/manual") != std::string::npos) {
    const double max_speed_mps = jsonNumberField(
        payload,
        "maxSpeedMps",
        jsonNumberField(payload, "speed", std::numeric_limits<double>::quiet_NaN()));
    const double remote_x = jsonNumberField(payload, "remoteX");
    const double remote_y = jsonNumberField(payload, "remoteY");
    const double speed_ratio = jsonNumberField(payload, "speedRatio", 1.0);
    const bool accepted = scheduler_.applyManualDrive(remote_x, remote_y, speed_ratio, max_speed_mps);
    ROS_INFO_STREAM_THROTTLE(1, "MQTT manual dispatch: accepted=" << accepted
                             << " nonzero=" << (remote_x != 0.0 || remote_y != 0.0)
                             << " payload_bytes=" << payload.size()
                             << " wall_ms=" << nowLogMilliseconds());
    publishEnvelope(commandResponseTopic(dev_code_, "control/manual"),
                    resultPayload(accepted,
                                  accepted ? "ok" :
                                      (scheduler_.emergencyStopActive()
                                           ? "emergency stop is active"
                                           : (scheduler_.controlMode() != 1
                                                  ? "manual control mode is required"
                                                  : "radar operation in progress"))));
    return;
  }

  if (elevator_panel) {
    const double floor_value = jsonNumberField(payload, "floor", 0);
    const uint8_t floor = floor_value == 1 ? 1 : floor_value == 2 ? 2 : 0;
    SimElevator::Response status;
    bool manual = false;
    bool task_controls_elevator = false;
    std::string message;
    const bool accepted = scheduler_.controlElevatorPanel(
        elevator_action, floor, status, manual, task_controls_elevator, message);
    std::ostringstream extra;
    extra << "\"elevatorControl\":{"
          << "\"deviceCode\":\"" << escapeJson(scheduler_.simulatedElevatorDeviceCode()) << "\","
          << "\"manual\":" << (manual ? "true" : "false") << ','
          << "\"taskControlsElevator\":" << (task_controls_elevator ? "true" : "false") << ','
          << "\"currentFloor\":" << static_cast<int>(status.current_floor) << ','
          << "\"targetFloor\":" << static_cast<int>(status.target_floor) << ','
          << "\"moving\":" << (status.moving ? "true" : "false") << ','
          << "\"doorOpen\":" << (status.door_open ? "true" : "false") << ','
          << "\"doorClosed\":" << (status.door_closed ? "true" : "false") << ','
          << "\"occupied\":" << (status.occupied ? "true" : "false") << ','
          << "\"fault\":" << (status.fault ? "true" : "false") << '}';
    publishEnvelope(topic + "/reply", resultPayload(accepted, message, extra.str()));
    return;
  }

  if (topic.find("/elevator/release") != std::string::npos) {
    std::string message;
    int64_t elevator_task_id = 0;
    bool task_stopped = false;
    const bool released = scheduler_.releaseElevator(
        message, elevator_task_id, task_stopped);
    std::ostringstream extra;
    extra << "\"elevatorTaskId\":" << elevator_task_id << ','
          << "\"released\":" << (released ? "true" : "false") << ','
          << "\"taskStopped\":" << (task_stopped ? "true" : "false");
    publishEnvelope(commandResponseTopic(dev_code_, "elevator/release"),
                    resultPayload(released, message, extra.str()));
    return;
  }

  if (topic.find("/navigation/in_elevator/goal") != std::string::npos) {
    const std::string frame_id = jsonStringField(payload, "frameId", "odom");
    const double x = jsonNumberField(payload, "x", 0.0);
    const double y = jsonNumberField(payload, "y", 0.0);
    const double z = jsonNumberField(payload, "z", 0.0);
    const double heading_deg =
        jsonNumberField(payload, "headingDeg", std::numeric_limits<double>::quiet_NaN());
    std::string message;
    bool accepted = false;
    if (std::isfinite(heading_deg)) {
      accepted = scheduler_.publishInElevatorGoal(
          x, y, z, heading_deg, frame_id, message);
    } else {
      accepted = scheduler_.publishInElevatorGoal(
          x, y, z,
          jsonNumberField(payload, "qx", 0.0),
          jsonNumberField(payload, "qy", 0.0),
          jsonNumberField(payload, "qz", 0.0),
          jsonNumberField(payload, "qw", 1.0),
          frame_id,
          message);
    }
    publishEnvelope(commandResponseTopic(dev_code_, "navigation/in_elevator/goal"),
                    resultPayload(accepted, message.empty()
                                              ? (accepted ? "published" : "publish failed")
                                              : message));
    return;
  }

  if (topic.find("/navigation/goal") != std::string::npos) {
    const std::string frame_id = jsonStringField(payload, "frameId", "map");
    const double x = jsonNumberField(
        payload, "x", std::numeric_limits<double>::quiet_NaN());
    const double y = jsonNumberField(
        payload, "y", std::numeric_limits<double>::quiet_NaN());
    const double z = jsonNumberField(payload, "z", 0.0);
    const double heading_deg =
        jsonNumberField(payload, "headingDeg", std::numeric_limits<double>::quiet_NaN());
    std::string message;
    bool accepted = false;
    if (std::isfinite(heading_deg)) {
      accepted = scheduler_.publishNavigationGoal(
          x, y, z, heading_deg, frame_id, message);
    } else {
      accepted = scheduler_.publishNavigationGoal(
          x, y, z,
          jsonNumberField(payload, "qx", 0.0),
          jsonNumberField(payload, "qy", 0.0),
          jsonNumberField(payload, "qz", 0.0),
          jsonNumberField(payload, "qw", 1.0),
          frame_id,
          message);
    }
    publishEnvelope(commandResponseTopic(dev_code_, "navigation/goal"),
                    resultPayload(accepted, message.empty()
                                              ? (accepted ? "published" : "publish failed")
                                              : message));
    return;
  }

  if (topic.find("/settings/write") != std::string::npos) {
    const double run_speed = jsonNumberField(payload, "runSpeed", -1.0);
    if (run_speed > 0.0) {
      scheduler_.setManualSpeedLimit(run_speed);
    }
    publishEnvelope(commandResponseTopic(dev_code_, "settings/write"),
                    resultPayload(run_speed > 0.0, run_speed > 0.0 ? "ok" : "missing runSpeed"));
    return;
  }

  if (topic.find("/control/lighting") != std::string::npos) {
    const double raw_command = jsonNumberField(payload, "command", -1.0);
    const bool valid = std::isfinite(raw_command) && raw_command >= 0.0 && raw_command <= 2.0 &&
                       std::floor(raw_command) == raw_command;
    if (valid) {
      scheduler_.setChassisLightingCommand(static_cast<uint16_t>(raw_command));
      ROS_INFO_STREAM("MQTT chassis lighting command accepted: command=" << raw_command);
    }
    const bool connected = scheduler_.currentStatus().chassis_connected;
    publishEnvelope(commandResponseTopic(dev_code_, "control/lighting"),
                    resultPayload(valid,
                                  valid ? "accepted" : "command must be 0, 1 or 2",
                                  "\"command\":" + std::to_string(static_cast<int>(raw_command)) +
                                      ",\"chassisConnected\":" +
                                      std::string(connected ? "true" : "false")));
    return;
  }

  if (topic.find("/chassis/emergencyStop") != std::string::npos) {
    scheduler_.triggerEmergencyStop();
    publishEnvelope(commandResponseTopic(dev_code_, "chassis/emergencyStop"),
                    resultPayload(true,
                                  "emergency stop activated",
                                  "\"active\":true"));
    return;
  }

  if (topic.find("/navigation/maxSpeed") != std::string::npos) {
    const double speed_mps = jsonNumberField(payload, "maxSpeed", -1.0);
    const bool accepted = scheduler_.setNavigationMaxSpeed(speed_mps);
    publishEnvelope(commandResponseTopic(dev_code_, "navigation/maxSpeed"),
                    resultPayload(accepted,
                                  accepted ? "updated" : "maxSpeed is outside the configured range",
                                  "\"maxSpeed\":" + std::to_string(speed_mps)));
    return;
  }

  if (topic.find("/control/faultReset") != std::string::npos ||
      topic.find("/chassis/faultReset") != std::string::npos) {
    scheduler_.requestChassisFaultReset();
    const bool connected = scheduler_.currentStatus().chassis_connected;
    ROS_INFO("MQTT chassis fault reset accepted");
    const std::string response_path = topic.find("/control/faultReset") != std::string::npos
                                          ? "control/faultReset"
                                          : "chassis/faultReset";
    publishEnvelope(commandResponseTopic(dev_code_, response_path),
                    resultPayload(true,
                                  "reset pulse accepted",
                                  "\"chassisConnected\":" + std::string(connected ? "true" : "false")));
    return;
  }

  if (topic.find("/control/cylinder") != std::string::npos ||
      topic.find("/chassis/cylinder") != std::string::npos) {
    double raw_command = jsonNumberField(payload, "command", -1.0);
    std::string action = jsonStringField(payload, "action", jsonStringField(payload, "command"));
    std::transform(action.begin(), action.end(), action.begin(), [](unsigned char c) {
      return static_cast<char>(std::tolower(c));
    });
    if (action == "up" || action == "extend") {
      raw_command = 1.0;
    } else if (action == "down" || action == "retract") {
      raw_command = 2.0;
    } else if (action == "stop") {
      raw_command = 0.0;
    }
    const bool valid = raw_command == 0.0 || raw_command == 1.0 || raw_command == 2.0;
    if (valid) {
      scheduler_.setChassisCylinderCommand(static_cast<uint16_t>(raw_command));
      ROS_INFO_STREAM("MQTT chassis cylinder command accepted: command=" << raw_command);
    }
    const bool connected = scheduler_.currentStatus().chassis_connected;
    const std::string response_path = topic.find("/control/cylinder") != std::string::npos
                                          ? "control/cylinder"
                                          : "chassis/cylinder";
    publishEnvelope(commandResponseTopic(dev_code_, response_path),
                    resultPayload(valid,
                                  valid ? "accepted" : "command must be up/down/stop or 0/1/2",
                                  "\"command\":" + std::to_string(static_cast<int>(raw_command)) +
                                      ",\"chassisConnected\":" +
                                      std::string(connected ? "true" : "false")));
    return;
  }

  if (topic.find("/chassis/brake") != std::string::npos) {
    const double position = jsonNumberField(payload, "position", -1.0);
    const bool valid = std::isfinite(position) && position >= 0.0;
    const bool accepted = valid && scheduler_.setChassisBrakePosition(position);
    if (accepted) {
      ROS_INFO_STREAM("MQTT chassis brake position accepted: position=" << position);
    }
    const bool connected = scheduler_.currentStatus().chassis_connected;
    publishEnvelope(commandResponseTopic(dev_code_, "chassis/brake"),
                    resultPayload(accepted,
                                  accepted ? "accepted" : "position is invalid or exceeds the configured register range",
                                  "\"chassisConnected\":" + std::string(connected ? "true" : "false")));
    return;
  }

  if (topic.find("/point/upsert") != std::string::npos) {
    TaskPoint point;
    point.project_id = jsonStringField(payload, "projectId");
    point.id = jsonStringField(payload, "pointId");
    point.name = jsonStringField(payload, "name", point.id);
    point.type = normalizedTaskPointType(jsonStringField(payload, "type"));
    point.map_id = jsonStringField(payload, "mapId");
    point.elevator_device_code = jsonStringField(payload, "elevatorDeviceCode");
    point.elevator_point_id = jsonStringField(payload, "elevatorPointId");
    point.pose.x = jsonNumberField(payload, "x", std::numeric_limits<double>::quiet_NaN());
    point.pose.y = jsonNumberField(payload, "y", std::numeric_limits<double>::quiet_NaN());
    point.pose.theta = jsonNumberField(payload, "headingRad", std::numeric_limits<double>::quiet_NaN());
    if (!std::isfinite(point.pose.theta)) {
      point.pose.theta = jsonNumberField(payload, "headingDeg", 0.0) *
                         3.14159265358979323846 / 180.0;
    }
    point.enabled = jsonBoolField(payload, "enabled", true);
    std::string message;
    const bool ok = scheduler_.upsertTaskPoint(point, message);
    ROS_INFO_STREAM("MQTT task point upsert: project_id=" << point.project_id
                    << " map_id=" << point.map_id
                    << " point_id=" << point.id
                    << " name=" << point.name
                    << " type=" << point.type
                    << " elevator_point_id=" << point.elevator_point_id
                    << " elevator_device_code=" << point.elevator_device_code
                    << " x=" << point.pose.x
                    << " y=" << point.pose.y
                    << " heading_deg=" << point.pose.theta * 180.0 / 3.14159265358979323846
                    << " enabled=" << (point.enabled ? "true" : "false")
                    << " success=" << (ok ? "true" : "false")
                    << " message=" << message);
    publishEnvelope(commandResponseTopic(dev_code_, "point/upsert"),
                    resultPayload(ok, message, "\"projectId\":\"" + escapeJson(point.project_id) +
                                                    "\",\"pointId\":\"" + escapeJson(point.id) + "\""));
    return;
  }

  if (topic.find("/point/delete") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string point_id = jsonStringField(payload, "pointId");
    const bool ok = !project_id.empty() && !point_id.empty() && scheduler_.deleteTaskPoint(project_id, point_id);
    publishEnvelope(commandResponseTopic(dev_code_, "point/delete"),
                    resultPayload(ok,
                                  ok ? "deleted" : "point not found or persistence failed",
                                  "\"projectId\":\"" + escapeJson(project_id) +
                                      "\",\"pointId\":\"" + escapeJson(point_id) + "\""));
    return;
  }

  if (topic.find("/point/get") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string point_id = jsonStringField(payload, "pointId");
    TaskPoint point;
    const bool ok = !project_id.empty() && !point_id.empty() && scheduler_.getTaskPoint(project_id, point_id, point);
    publishEnvelope(commandResponseTopic(dev_code_, "point/get"),
                    resultPayload(ok,
                                  ok ? "ok" : "point not found",
                                  ok ? "\"point\":" + taskPointJson(point)
                                     : "\"pointId\":\"" + escapeJson(point_id) + "\""));
    return;
  }

  if (topic.find("/point/listAll") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::vector<TaskPoint> points = project_id.empty()
        ? std::vector<TaskPoint>() : scheduler_.listTaskPoints(project_id, "", "");
    publishEnvelope(commandResponseTopic(dev_code_, "point/listAll"),
                    resultPayload(!project_id.empty(), project_id.empty() ? "projectId is required" : "ok",
                                  taskPointListExtra(points)));
    ROS_INFO_STREAM("MQTT all task points listed: count=" << points.size());
    return;
  }

  if (topic.find("/point/list") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string requested_type = normalizedTaskPointType(jsonStringField(payload, "type"));
    const bool valid_type = requested_type.empty() || TaskPointStore::validType(requested_type);
    const bool valid = !project_id.empty() && valid_type;
    const std::vector<TaskPoint> points = valid
                                              ? scheduler_.listTaskPoints(project_id, map_id, requested_type)
                                              : std::vector<TaskPoint>();
    publishEnvelope(commandResponseTopic(dev_code_, "point/list"),
                    resultPayload(valid,
                                  project_id.empty() ? "projectId is required" :
                                      (valid_type ? "ok" : "invalid point type"),
                                  taskPointListExtra(points)));
    return;
  }

  if (topic.find("/roadNetwork/set") != std::string::npos) {
    RoadNetwork network;
    network.project_id = jsonStringField(payload, "projectId");
    network.map_id = jsonStringField(payload, "mapId");
    std::string message;
    const bool parsed = jsonPointArrayField(payload, "points", network.points, message);
    const bool ok = parsed && scheduler_.setRoadNetwork(network, message);
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(network.project_id) << "\","
          << "\"mapId\":\"" << escapeJson(network.map_id) << "\","
          << "\"closed\":true,"
          << "\"version\":" << network.version << ","
          << "\"pointCount\":" << network.points.size();
    ROS_INFO_STREAM("MQTT road network set: map_id=" << network.map_id
                    << " success=" << (ok ? "true" : "false")
                    << " polygon_vertices=" << network.points.size()
                    << " version=" << network.version
                    << " message=" << message);
    publishEnvelope(commandResponseTopic(dev_code_, "roadNetwork/set"),
                    resultPayload(ok, ok ? "saved" : message, extra.str()));
    return;
  }

  if (topic.find("/roadNetwork/get") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    RoadNetwork network;
    const bool ok = !project_id.empty() && !map_id.empty() && scheduler_.getRoadNetwork(project_id, map_id, network);
    publishEnvelope(commandResponseTopic(dev_code_, "roadNetwork/get"),
                    resultPayload(ok,
                                  ok ? "ok" : "road network not found",
                                  ok ? "\"roadNetwork\":" + roadNetworkJson(network)
                                     : "\"mapId\":\"" + escapeJson(map_id) + "\""));
    return;
  }

  if (topic.find("/roadNetwork/delete") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const bool ok = !project_id.empty() && !map_id.empty() && scheduler_.deleteRoadNetwork(project_id, map_id);
    publishEnvelope(commandResponseTopic(dev_code_, "roadNetwork/delete"),
                    resultPayload(ok,
                                  ok ? "deleted" : "road network not found or persistence failed",
                                  "\"mapId\":\"" + escapeJson(map_id) + "\""));
    return;
  }

  if (topic.find("/region/upsert") != std::string::npos) {
    Region region;
    region.project_id = jsonStringField(payload, "projectId");
    region.id = jsonStringField(payload, "regionId");
    region.name = jsonStringField(payload, "name", region.id);
    region.map_id = jsonStringField(payload, "mapId");
    const std::string type = normalizedSpecialRegionType(jsonStringField(payload, "type"));
    region.kind = regionKindFromMqttType(type);
    region.enabled = jsonBoolField(payload, "enabled", true);
    region.order = static_cast<int>(jsonNumberField(payload, "order", 0.0));
    region.direction = jsonStringField(payload, "direction", "x") == "y" ? "y" : "x";
    region.start_pose.x = jsonNumberField(payload, "startX", 0.0);
    region.start_pose.y = jsonNumberField(payload, "startY", 0.0);
    region.start_pose.theta = jsonNumberField(payload, "startHeadingDeg", 0.0) *
                              3.14159265358979323846 / 180.0;
    region.end_pose.x = jsonNumberField(payload, "endX", 0.0);
    region.end_pose.y = jsonNumberField(payload, "endY", 0.0);
    region.end_pose.theta = jsonNumberField(payload, "endHeadingDeg", 0.0) *
                            3.14159265358979323846 / 180.0;
    region.speed_limit_mps = jsonNumberField(
        payload, "speedLimit", std::numeric_limits<double>::quiet_NaN());
    region.one_way_heading_deg = jsonNumberField(
        payload, "headingDeg", std::numeric_limits<double>::quiet_NaN());
    std::string message;
    bool ok = jsonPointArrayField(payload, "points", region.polygon, message);
    if (ok && region.project_id.empty()) {
      ok = false;
      message = "projectId is empty";
    } else if (ok && region.id.empty()) {
      ok = false;
      message = "regionId is empty";
    } else if (ok && region.map_id.empty()) {
      ok = false;
      message = "mapId is empty";
    } else if (ok && type.empty()) {
      ok = false;
      message = "type must be work, obstacle, erase, crop, slowdown or oneWay";
    } else if (ok && region.polygon.size() < 3U) {
      ok = false;
      message = "points must contain at least 3 polygon vertices";
    } else if (ok && region.polygon.size() > 1000U) {
      ok = false;
      message = "points exceeds the 1000 point limit";
    } else if (ok && region.kind == RegionKind::Slowdown &&
               (!std::isfinite(region.speed_limit_mps) || region.speed_limit_mps <= 0.0 ||
                region.speed_limit_mps > 5.0)) {
      ok = false;
      message = "speedLimit must be greater than 0 and no more than 5 m/s";
    } else if (ok && region.kind == RegionKind::OneWay &&
               !std::isfinite(region.one_way_heading_deg)) {
      ok = false;
      message = "headingDeg is required for oneWay region";
    }
    if (ok) {
      if (!std::isfinite(region.speed_limit_mps)) region.speed_limit_mps = 0.0;
      if (!std::isfinite(region.one_way_heading_deg)) region.one_way_heading_deg = 0.0;
      scheduler_.upsertRegion(region);
      message = "saved";
    }
    ROS_INFO_STREAM("MQTT region upsert: map_id=" << region.map_id
                    << " region_id=" << region.id
                    << " type=" << type
                    << " points=" << region.polygon.size()
                    << " success=" << (ok ? "true" : "false")
                    << " message=" << message);
    publishEnvelope(commandResponseTopic(dev_code_, "region/upsert"),
                    resultPayload(ok,
                                  message,
                                  "\"projectId\":\"" + escapeJson(region.project_id) + "\","
                                  "\"regionId\":\"" + escapeJson(region.id) + "\","
                                  "\"mapId\":\"" + escapeJson(region.map_id) + "\","
                                  "\"mapVersion\":" + std::to_string(scheduler_.mapVersion())));
    return;
  }

  if (topic.find("/region/get") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string region_id = jsonStringField(payload, "regionId");
    Region region;
    const bool found = !project_id.empty() && !region_id.empty() && scheduler_.getRegion(project_id, region_id, region);
    publishEnvelope(commandResponseTopic(dev_code_, "region/get"),
                    resultPayload(found,
                                  found ? "ok" : "region not found",
                                  found ? "\"region\":" + regionJson(region)
                                        : "\"regionId\":\"" + escapeJson(region_id) + "\""));
    return;
  }

  if (topic.find("/region/list") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string raw_type = jsonStringField(payload, "type");
    const std::string type = normalizedSpecialRegionType(raw_type);
    const bool valid_type = raw_type.empty() || !type.empty();
    const bool valid = !project_id.empty() && valid_type;
    std::vector<Region> regions = valid ? scheduler_.allRegions(project_id, map_id) : std::vector<Region>();
    if (!type.empty()) {
      regions.erase(std::remove_if(regions.begin(), regions.end(), [&](const Region& region) {
        return specialRegionType(region) != type;
      }), regions.end());
    }
    publishEnvelope(commandResponseTopic(dev_code_, "region/list"),
                    resultPayload(valid, project_id.empty() ? "projectId is required" :
                                      (valid_type ? "ok" : "invalid region type"), regionListExtra(regions)));
    return;
  }

  if (topic.find("/region/delete") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string region_id = jsonStringField(payload, "regionId");
    Region region;
    const bool found = !project_id.empty() && !region_id.empty() && scheduler_.getRegion(project_id, region_id, region);
    const bool deleted = found && scheduler_.deleteRegion(project_id, region_id);
    publishEnvelope(commandResponseTopic(dev_code_, "region/delete"),
                    resultPayload(deleted,
                                  deleted ? "deleted" : "region not found",
                                  "\"regionId\":\"" + escapeJson(region_id) + "\""));
    return;
  }

  if (topic.find("/task/log/list") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    std::string records_json;
    std::string error;
    std::size_t record_count = 0U;
    const bool ok = scheduler_.taskExecutionHistory(
        project_id, records_json, record_count, error);
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(project_id) << "\","
          << "\"count\":" << record_count << ","
          << "\"records\":" << (records_json.empty() ? "[]" : records_json);
    publishEnvelope(commandResponseTopic(dev_code_, "task/log/list"),
                    resultPayload(ok, ok ? "ok" : error, extra.str()));
    ROS_INFO_STREAM("MQTT task execution history queried: project_id=" << project_id
                    << " success=" << (ok ? "true" : "false")
                    << " count=" << record_count
                    << (error.empty() ? "" : " error=" + error));
    return;
  }

  if (topic.find("/task/setId") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string task_id = jsonStringField(payload, "taskId");
    const std::string token = jsonStringField(payload, "token");
    const SchedulerState scheduler_state = scheduler_.taskRuntimeStatus().state;
    const bool task_active = scheduler_state == SchedulerState::Planning ||
                             scheduler_state == SchedulerState::Running ||
                             scheduler_state == SchedulerState::Paused;
    const bool valid = !project_id.empty() && !task_id.empty() && !token.empty() &&
                       !task_active;
    const bool accepted = valid &&
        startTaskSetIdWorkflow(project_id, task_id, token);
    const std::string message = project_id.empty()
                                    ? "projectId is required"
                                    : (task_id.empty()
                                           ? "taskId is required"
                                           : (token.empty()
                                                  ? "token is required"
                                                  : (task_active
                                                         ? "cannot change taskId while task is active"
                                                         : (accepted
                                                                ? "accepted"
                                                                : "another project transfer is running"))));
    if (!accepted) {
      publishEnvelope(commandResponseTopic(dev_code_, "task/setId"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"taskId\":\"" + escapeJson(task_id) +
                                        "\",\"downloadStarted\":false"));
    }
    ROS_INFO_STREAM("MQTT task identity selection request: project_id=" << project_id
                    << " task_id=" << task_id
                    << " accepted=" << (accepted ? "true" : "false")
                    << " project_index_download_started="
                    << (accepted ? "true" : "false")
                    << (accepted ? "" : " message=" + message));
    return;
  }

  const bool task_preflight = topic + "/reply" == commandResponseTopic(dev_code_, "task/preflight");
  if (task_preflight || topic.find("/task/config") != std::string::npos) {
    TaskConfig task;
    task.project_id = jsonStringField(payload, "projectId");
    task.task_id = jsonStringField(payload, "taskId");
    if (task.task_id.empty()) {
      const TaskRuntimeStatus current_task = scheduler_.taskRuntimeStatus();
      task.task_id = current_task.project_id == task.project_id && !current_task.task_id.empty()
                         ? current_task.task_id
                         : "task";
    }
    task.map_id = jsonStringField(payload, "mapId");
    task.selected_region_ids = jsonStringArrayField(payload, "selectedWorkRegionIds");
    task.repeats = jsonIntArrayField(payload, "regionRepeats");
    task.start_point_id = jsonStringField(payload, "startPointId");
    task.end_point_id = jsonStringField(payload, "endPointId");
    task.run_speed_mps = jsonNumberField(payload, "runSpeed", 0.1);
    task.loading_point_id = jsonStringField(payload, "loadingPointId");
    if (task.loading_point_id.empty()) {
      for (const auto& object : jsonObjectArrayField(payload, "loadingPoints")) {
        task.loading_point_id = jsonStringField(object, "pointId");
        if (task.map_id.empty()) task.map_id = jsonStringField(object, "mapId");
        if (!task.loading_point_id.empty()) break;
      }
    }
    task.elevator_device_code = jsonStringField(payload, "elevatorDeviceCode");
    for (const auto& object : jsonObjectArrayField(payload, "unloadingPoints")) {
      DeliveryTarget target;
      target.point_id = jsonStringField(object, "pointId");
      target.repeat = static_cast<int>(jsonNumberField(object, "repeat", 1.0));
      target.outbound_waypoint_ids = jsonStringArrayField(object, "outboundWaypointIds");
      target.return_waypoint_ids = jsonStringArrayField(object, "returnWaypointIds");
      target.outbound_stop_waypoint_ids = jsonStringArrayField(object, "outboundStopWaypointIds");
      target.return_stop_waypoint_ids = jsonStringArrayField(object, "returnStopWaypointIds");
      task.unloading_targets.push_back(target);
    }
    for (const auto& object : jsonObjectArrayField(payload, "parkingPoints")) {
      ParkingPointBinding binding;
      binding.map_id = jsonStringField(object, "mapId");
      binding.point_id = jsonStringField(object, "pointId");
      binding.elevator_point_id = jsonStringField(object, "elevatorPointId");
      binding.exit_point_id = jsonStringField(object, "exitPointId");
      binding.elevator_floor = jsonStringField(object, "elevatorFloor");
      binding.elevator_device_code =
          jsonStringField(object, "elevatorDeviceCode");
      auto parse_motion_goal = [&](const std::string& key,
                                   ElevatorMotionGoal& goal) {
        std::string goal_object;
        if (!jsonObjectField(object, key, goal_object)) return;
        goal.configured = true;
        goal.frame_id = jsonStringField(goal_object, "frameId", "odom");
        goal.pose.x = jsonNumberField(goal_object, "x", 0.0);
        goal.pose.y = jsonNumberField(goal_object, "y", 0.0);
        goal.pose.theta =
            jsonNumberField(goal_object, "headingDeg", 0.0) *
            3.14159265358979323846 / 180.0;
      };
      parse_motion_goal("enterGoal", binding.enter_goal);
      parse_motion_goal("exitGoal", binding.exit_goal);
      task.parking_points.push_back(binding);
    }
    std::string message;
    const bool transport_task = !task.loading_point_id.empty() || !task.unloading_targets.empty();
    const bool has_project = !task.project_id.empty();
    if (task_preflight) {
      const auto reply_topic = commandResponseTopic(dev_code_, "task/preflight");
      const std::string identity = "\"projectId\":\"" + escapeJson(task.project_id) +
          "\",\"taskId\":\"" + escapeJson(task.task_id) + "\",\"supportsWaypointStops\":true";
      if (!has_project || !transport_task) {
        publishEnvelope(reply_topic, resultPayload(false, "缺少项目或运输任务定义", identity));
        return;
      }
      std::lock_guard<std::mutex> lock(project_transfer_mutex_);
      if (project_transfer_running_) {
        publishEnvelope(reply_topic, resultPayload(false, "车辆正在同步项目或校验路线，请稍后重试", identity));
        return;
      }
      if (project_transfer_thread_.joinable()) project_transfer_thread_.join();
      project_transfer_thread_ = std::thread([this, task, reply_topic, identity,
                                              request_id = command_request_id]() {
        command_request_id = request_id;
        std::string error;
        bool valid = false;
        try {
          valid = scheduler_.preflightTransportTask(task, error);
        } catch (const std::exception& exception) {
          ROS_ERROR_STREAM("Transport preflight failed: " << exception.what());
          error = "车辆无法完成路线预检，请检查地图和导航配置";
        }
        publishEnvelope(reply_topic, resultPayload(valid, error, identity));
        command_request_id.clear();
        std::lock_guard<std::mutex> finished_lock(project_transfer_mutex_);
        project_transfer_running_ = false;
      });
      project_transfer_running_ = true;
      return;
    }
    const bool planned = has_project && (transport_task
        ? scheduler_.configureTransportTask(task, message)
        : scheduler_.requestPlan(task));
    publishEnvelope(commandResponseTopic(dev_code_, "task/config"),
                    resultPayload(planned,
                                  planned ? "accepted" : (!has_project ? "projectId is required" :
                                      (transport_task ? message : "planning_failed")),
                                  "\"projectId\":\"" + escapeJson(task.project_id) +
                                      "\",\"taskId\":\"" + escapeJson(task.task_id) + "\""));
    return;
  }

  if (topic.find("/task/state/set") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string task_id = jsonStringField(payload, "taskId");
    const std::string requested = jsonStringField(payload, "taskState");
    OperationState state = OperationState::Idle;
    const bool parsed = parseOperationState(requested, state);
    const bool accepted = parsed && scheduler_.activeTaskMatches(project_id, task_id) &&
                          scheduler_.setOperationState(state);
    publishEnvelope(commandResponseTopic(dev_code_, "task/state/set"),
                    resultPayload(accepted,
                                  !parsed ? "invalid taskState"
                                          : (accepted ? "updated" : "task state transition rejected"),
                                  "\"taskState\":\"" +
                                      escapeJson(accepted ? operationStateName(state) : requested) + "\""));
    return;
  }

  if (topic + "/reply" == commandResponseTopic(dev_code_, "task/start")) {
    handleTaskDispatch("task/start", payload);
    return;
  }

  if (topic.find("/task/pause") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string task_id = jsonStringField(payload, "taskId");
    const bool matches = scheduler_.activeTaskMatches(project_id, task_id);
    const bool paused = matches && scheduler_.pauseTask(jsonStringField(payload, "reason", "mqtt_pause"));
    publishEnvelope(commandResponseTopic(dev_code_, "task/pause"),
                    resultPayload(paused,
                                  !matches ? "projectId/taskId does not match active task"
                                           : (paused ? "paused" : "task is not running")));
    return;
  }

  if (topic + "/reply" == commandResponseTopic(dev_code_, "task/continue")) {
    handleTaskDispatch("task/continue", payload);
    return;
  }

  if (topic.find("/task/stop") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string task_id = jsonStringField(payload, "taskId");
    const bool matches = scheduler_.activeTaskMatches(project_id, task_id);
    const bool stopped = matches &&
        scheduler_.stopTask(jsonStringField(payload, "reason", "mqtt_stop"));
    publishEnvelope(commandResponseTopic(dev_code_, "task/stop"),
                    resultPayload(stopped,
                                  !matches ? "projectId/taskId does not match active task"
                                           : (stopped ? "stopped" : "task stop failed")));
    return;
  }

  if (topic.find("/path/moved/get") != std::string::npos) {
    nav_msgs::Path path;
    ros::Time received_at;
    bool available = false;
    {
      std::lock_guard<std::mutex> lock(moved_path_mutex_);
      path = latest_moved_path_;
      received_at = latest_moved_path_received_at_;
      available = moved_path_available_;
    }
    publishCachedPathResponse("path/moved/get", moved_path_topic_,
                              "moved_path_ready", "moved_path_empty",
                              "moved_path_not_available",
                              path, received_at, available, payload,
                              auxiliary_path_max_points_);
    return;
  }

  if (topic.find("/path/points/get") != std::string::npos) {
    nav_msgs::Path path;
    ros::Time received_at;
    bool available = false;
    {
      std::lock_guard<std::mutex> lock(path_points_mutex_);
      path = latest_path_points_;
      received_at = latest_path_points_received_at_;
      available = path_points_available_;
    }
    publishCachedPathResponse("path/points/get", path_points_topic_,
                              "path_points_ready", "path_points_empty",
                              "path_points_not_available",
                              path, received_at, available, payload,
                              auxiliary_path_max_points_);
    return;
  }

  if (topic.find("/path/global/get") != std::string::npos) {
    nav_msgs::Path path;
    ros::Time received_at;
    bool available = false;
    {
      std::lock_guard<std::mutex> lock(global_path_mutex_);
      path = latest_global_path_;
      received_at = latest_global_path_received_at_;
      available = global_path_available_;
    }

    const int requested_max = static_cast<int>(
        jsonNumberField(payload, "maxPoints", global_path_max_points_));
    const std::size_t limit = static_cast<std::size_t>(
        std::max(1, std::min(global_path_max_points_, requested_max)));
    const std::size_t total = path.poses.size();
    const std::size_t returned = std::min(total, limit);
    const bool has_points = available && total > 0U;
    std::ostringstream extra;
    extra << std::setprecision(10)
          << "\"topic\":\"" << escapeJson(global_path_topic_) << "\","
          << "\"available\":" << (available ? "true" : "false") << ","
          << "\"frameId\":\"" << escapeJson(path.header.frame_id) << "\","
          << "\"pathStampNs\":\"" << path.header.stamp.toNSec() << "\","
          << "\"receivedAtNs\":\"" << received_at.toNSec() << "\","
          << "\"totalPointCount\":" << total << ","
          << "\"returnedPointCount\":" << returned << ","
          << "\"truncated\":" << (returned < total ? "true" : "false") << ","
          << "\"points\":[";
    for (std::size_t i = 0; i < returned; ++i) {
      std::size_t source_index = i;
      if (returned > 1 && returned < total) {
        source_index = static_cast<std::size_t>(std::llround(
            static_cast<double>(i) * static_cast<double>(total - 1) /
            static_cast<double>(returned - 1)));
      }
      const geometry_msgs::Pose& pose = path.poses[source_index].pose;
      const double sin_yaw = 2.0 * (pose.orientation.w * pose.orientation.z +
                                    pose.orientation.x * pose.orientation.y);
      const double cos_yaw = 1.0 - 2.0 * (pose.orientation.y * pose.orientation.y +
                                          pose.orientation.z * pose.orientation.z);
      const double heading_deg = std::atan2(sin_yaw, cos_yaw) * 180.0 /
                                 3.14159265358979323846;
      if (i != 0) extra << ',';
      extra << "{\"index\":" << source_index
            << ",\"x\":" << pose.position.x
            << ",\"y\":" << pose.position.y
            << ",\"z\":" << pose.position.z
            << ",\"headingDeg\":" << heading_deg << '}';
    }
    extra << ']';
    publishEnvelope(commandResponseTopic(dev_code_, "path/global/get"),
                    resultPayload(has_points,
                                  !available ? "global_path_not_available"
                                             : (has_points
                                                    ? "global_path_ready"
                                                    : "global_path_empty"),
                                  extra.str()));
    ROS_INFO_STREAM_THROTTLE(30, "MQTT global path query: available="
                    << (available ? "true" : "false")
                    << " has_points=" << (has_points ? "true" : "false")
                    << " frame_id="
                    << (path.header.frame_id.empty() ? "<empty>"
                                                     : path.header.frame_id)
                    << " topic=" << global_path_topic_
                    << " total_points=" << total
                    << " returned_points=" << returned);
    return;
  }

  if (topic.find("/path/plan") != std::string::npos) {
    TaskConfig task;
    task.project_id = jsonStringField(payload, "projectId");
    task.task_id = jsonStringField(payload, "taskId", "task");
    task.map_id = jsonStringField(payload, "mapId");
    task.selected_region_ids = jsonStringArrayField(payload, "selectedWorkRegionIds");
    task.repeats = jsonIntArrayField(payload, "regionRepeats");
    task.start_point_id = jsonStringField(payload, "startPointId");
    task.end_point_id = jsonStringField(payload, "endPointId");
    task.run_speed_mps = jsonNumberField(payload, "runSpeed", 0.1);
    const bool planned = !task.project_id.empty() && scheduler_.requestPlan(task);
    const PlannedPath path = scheduler_.latestPath();
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(task.project_id) << "\","
          << "\"taskId\":\"" << escapeJson(path.task_id) << "\","
          << "\"mapId\":\"" << escapeJson(path.map_id) << "\","
          << "\"pathPointCount\":" << path.points.size();
    publishEnvelope(commandResponseTopic(dev_code_, "path/plan"),
                    resultPayload(planned,
                                  planned ? "planning_ok" : "planning_failed",
                                  extra.str()));
    return;
  }

  if (topic.find("/map/list") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const bool valid = !project_id.empty();
    const std::vector<LocalMapInfo> maps = valid
        ? scheduler_.listLocalMaps(project_id)
        : std::vector<LocalMapInfo>();
    std::ostringstream extra;
    extra << std::setprecision(10)
          << "\"projectId\":\"" << escapeJson(project_id) << "\","
          << "\"count\":" << maps.size() << ",\"maps\":[";
    for (std::size_t i = 0; i < maps.size(); ++i) {
      if (i != 0) extra << ',';
      const LocalMapInfo& map = maps[i];
      const bool thumbnail_available = !map.thumbnail_jpeg.empty();
      const std::string thumbnail_base64 = thumbnail_available
          ? base64Encode(map.thumbnail_jpeg) : "";
      extra << "{\"mapId\":\"" << escapeJson(map.map_id) << "\","
            << "\"mapName\":\"" << escapeJson(map.map_name) << "\","
            << "\"floorId\":\"" << escapeJson(map.floor_id) << "\","
            << "\"floorName\":\"" << escapeJson(map.floor_name) << "\","
            << "\"createdAt\":\"" << map.created_at_ms << "\","
            << "\"thumbnailAvailable\":"
            << (thumbnail_available ? "true" : "false") << ','
            << "\"thumbnailWidth\":128,\"thumbnailHeight\":128,"
            << "\"thumbnailEncoding\":\"base64\","
            << "\"thumbnailBytes\":" << map.thumbnail_jpeg.size() << ','
            << "\"thumbnailBase64\":\"" << thumbnail_base64 << "\","
            << "\"alignmentYawAvailable\":"
            << (map.alignment_yaw_available ? "true" : "false") << ','
            << "\"alignmentYawDeg\":" << map.alignment_yaw_deg << '}';
    }
    extra << ']';
    publishEnvelope(commandResponseTopic(dev_code_, "map/list"),
                    resultPayload(valid, valid ? "local_maps_ready" : "projectId is required",
                                  extra.str()));
    ROS_INFO_STREAM("MQTT local map list: project_id=" << project_id
                    << " count=" << maps.size());
    return;
  }

  if (topic.find("/map/deleteAll") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    bool transfer_running = false;
    {
      std::lock_guard<std::mutex> lock(project_transfer_mutex_);
      transfer_running = project_transfer_running_;
    }
    std::size_t deleted_count = 0;
    std::vector<std::string> failed_map_ids;
    const bool valid = !project_id.empty() && !transfer_running;
    const bool ok = valid &&
        scheduler_.deleteAllMaps(project_id, deleted_count, failed_map_ids);
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(project_id) << "\","
          << "\"deletedCount\":" << deleted_count << ","
          << "\"failedMapIds\":[";
    for (std::size_t i = 0; i < failed_map_ids.size(); ++i) {
      if (i != 0) extra << ',';
      extra << '\"' << escapeJson(failed_map_ids[i]) << '\"';
    }
    extra << ']';
    const std::string message = project_id.empty()
        ? "projectId is required"
        : (transfer_running ? "project transfer is running"
                            : (ok ? "all_local_maps_deleted"
                                  : "some_local_maps_failed_to_delete"));
    publishEnvelope(commandResponseTopic(dev_code_, "map/deleteAll"),
                    resultPayload(ok, message, extra.str()));
    return;
  }

  if (topic.find("/map/downloadSelected") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string token = jsonStringField(payload, "token");
    const std::vector<std::string> map_ids = jsonStringArrayField(payload, "mapIds");
    const bool include_project_index =
        jsonBoolField(payload, "includeProjectIndex", false);
    const SchedulerState scheduler_state = scheduler_.taskRuntimeStatus().state;
    const bool task_active = scheduler_state == SchedulerState::Planning ||
                             scheduler_state == SchedulerState::Running ||
                             scheduler_state == SchedulerState::Paused;
    const bool has_selection = include_project_index || !map_ids.empty();
    const bool accepted = !project_id.empty() && !token.empty() && has_selection &&
                          !task_active && startSelectedMapDownloadWorkflow(
                              project_id, map_ids, include_project_index, token);
    if (!accepted) {
      const std::string message = project_id.empty()
          ? "projectId is required"
          : (token.empty()
                 ? "token is required"
                 : (!has_selection
                        ? "mapIds must not be empty when includeProjectIndex is false"
                        : (task_active
                               ? "cannot download maps while task is active"
                               : "another project transfer is running")));
      publishEnvelope(commandResponseTopic(dev_code_, "map/downloadSelected"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"includeProjectIndex\":" +
                                        (include_project_index ? "true" : "false")));
    }
    return;
  }

  if (topic.find("/map/upload") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string token = jsonStringField(payload, "token");
    const std::string same_name_policy = jsonStringField(payload, "sameNamePolicy", "replace");
    const bool local_map_exists = !project_id.empty() && !map_id.empty() &&
                                  scheduler_.hasMap(project_id, map_id);
    const bool valid = local_map_exists && !token.empty();
    const bool accepted = valid && startMapUploadWorkflow(
        project_id, map_id, same_name_policy, token);
    if (!accepted) {
      const std::string message = project_id.empty()
          ? "projectId is required"
          : (map_id.empty()
                 ? "mapId is required"
                 : (!local_map_exists
                        ? "local map does not exist"
                        : (token.empty() ? "token is required"
                                         : "another project transfer is running")));
      publishEnvelope(commandResponseTopic(dev_code_, "map/upload"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"mapId\":\"" + escapeJson(map_id) + "\""));
    }
    return;
  }

  if (topic.find("/map/save") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId", "map_cpp");
    const std::string map_name = jsonStringField(payload, "mapName", map_id);
    const std::string floor_id = jsonStringField(payload, "floorId");
    const std::string floor_name = jsonStringField(payload, "floorName", floor_id);
    const bool valid = !project_id.empty() && !floor_id.empty();
    const bool accepted = valid && startMapSaveWorkflow(
        project_id, map_id, map_name, floor_id, floor_name, jsonStringField(payload, "sessionId"));
    if (!accepted) {
      const std::string message = project_id.empty()
          ? "projectId is required"
          : (floor_id.empty() ? "floorId is required"
                              : "another project transfer is running");
      publishEnvelope(commandResponseTopic(dev_code_, "map/save"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"mapId\":\"" + escapeJson(map_id) +
                                        "\",\"async\":false"));
    } else {
      ROS_INFO_STREAM("MQTT map save accepted; final reply will be published after local map save: project_id=" << project_id
                      << " map_id=" << map_id);
    }
    return;
  }

  if (topic.find("/map/delete") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string token = jsonStringField(payload, "token");
    const bool sync_file_server = jsonBoolField(
        payload, "syncFileServer", map_delete_sync_file_server_enabled_);
    const bool auth_ready = !sync_file_server || !token.empty();
    const bool ok = auth_ready && scheduler_.deleteMap(project_id, map_id);
    bool sync_started = false;
    if (ok && sync_file_server) {
      sync_started = startProjectTransfer(true, project_id, "replace", token);
      if (sync_started) {
        ROS_INFO_STREAM("Map delete file-server synchronization started: project_id=" << project_id
                        << " map_id=" << map_id);
      } else {
        ROS_WARN_STREAM("Map deleted locally but file-server synchronization was not started because "
                        "another project transfer is running: project_id=" << project_id
                        << " map_id=" << map_id);
      }
    }
    publishEnvelope(commandResponseTopic(dev_code_, "map/delete"),
                    resultPayload(ok, ok ? "ok" : (!auth_ready ? "token is required when syncFileServer is true"
                                                               : "delete_failed"),
                                  "\"projectId\":\"" + escapeJson(project_id) +
                                      "\",\"mapId\":\"" + escapeJson(map_id) +
                                      "\",\"syncFileServer\":" +
                                      (sync_file_server ? "true" : "false") +
                                      ",\"fileServerSyncStarted\":" +
                                      (sync_started ? "true" : "false")));
    return;
  }

  if (topic.find("/map/importToRadar") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string session = jsonStringField(payload, "sessionId");
    if (!session.empty()) {
      if (!startMapLoadWorkflow(project_id, map_id, session)) {
        publishEnvelope(commandResponseTopic(dev_code_, "map/importToRadar"),
                        resultPayload(false, "another map operation is running"));
      }
      return;
    }
    std::string initial_pose_object;
    geometry_msgs::Pose2D initial_pose;
    const bool has_initial_pose = jsonObjectField(
        payload, "initialPose", initial_pose_object);
    if (has_initial_pose) {
      initial_pose.x = jsonNumberField(initial_pose_object, "x", 0.0);
      initial_pose.y = jsonNumberField(initial_pose_object, "y", 0.0);
      initial_pose.theta = jsonNumberField(initial_pose_object, "headingDeg", 0.0) *
          3.14159265358979323846 / 180.0;
    }
    const bool ok = scheduler_.importMapToRadar(
        project_id, map_id, has_initial_pose ? &initial_pose : nullptr);
    publishEnvelope(commandResponseTopic(dev_code_, "map/importToRadar"),
                    resultPayload(ok, ok ? "ok" : "import_failed", "\"mapId\":\"" + escapeJson(map_id) + "\""));
    return;
  }

  if (topic.find("/floor/setCurrent") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string map_id = jsonStringField(payload, "mapId");
    const std::string floor_id = jsonStringField(payload, "floorId");
    const SchedulerState scheduler_state = scheduler_.taskRuntimeStatus().state;
    const bool task_active = scheduler_state == SchedulerState::Planning ||
                             scheduler_state == SchedulerState::Running ||
                             scheduler_state == SchedulerState::Paused;
    const bool valid = !project_id.empty() && !map_id.empty() &&
                       !floor_id.empty() && !task_active;
    const bool accepted = valid &&
        startSetCurrentFloorWorkflow(project_id, map_id, floor_id);
    if (!accepted) {
      const std::string message = project_id.empty()
          ? "projectId is required"
          : (map_id.empty()
                 ? "mapId is required"
                 : (floor_id.empty()
                        ? "floorId is required"
                        : (task_active ? "cannot set floor while task is active"
                                       : "another project transfer is running")));
      publishEnvelope(
          commandResponseTopic(dev_code_, "floor/setCurrent"),
          resultPayload(false, message,
                        "\"projectId\":\"" + escapeJson(project_id) + "\"," +
                        "\"mapId\":\"" + escapeJson(map_id) + "\"," +
                        "\"floorId\":\"" + escapeJson(floor_id) + "\"," +
                        "\"localizationReady\":false"));
    } else {
      ROS_INFO_STREAM("MQTT current floor workflow accepted; final reply waits for localization: project_id="
                      << project_id << " map_id=" << map_id
                      << " floor_id=" << floor_id);
    }
    return;
  }

  if (topic.find("/radar/map/clear") != std::string::npos) {
    ROS_INFO("MQTT radar map clear ignored: operation is temporarily disabled");
    publishEnvelope(commandResponseTopic(dev_code_, "radar/map/clear"),
                    resultPayload(true, "disabled_no_action", "\"executed\":false"));
    return;
  }

  if (topic.find("/radar/map/sync") != std::string::npos) {
    ROS_INFO("MQTT radar map sync ignored: operation is temporarily disabled");
    publishEnvelope(commandResponseTopic(dev_code_, "radar/map/sync"),
                    resultPayload(true, "disabled_no_action", "\"executed\":false"));
    return;
  }

  if (topic.find("/radar/mode/mapping") != std::string::npos) {
    const std::string session = jsonStringField(payload, "sessionId");
    if (!session.empty()) {
      if (!startMappingModeWorkflow(true, jsonStringField(payload, "projectId"),
                                    jsonStringField(payload, "mapId"),
                                    jsonStringField(payload, "floorId"), session)) {
        publishEnvelope(commandResponseTopic(dev_code_, "radar/mode/mapping"),
                        resultPayload(false, "radar_operation_in_progress"));
      }
    } else {
      const bool ok = scheduler_.enterRadarMappingMode();
      publishEnvelope(commandResponseTopic(dev_code_, "radar/mode/mapping"),
                      resultPayload(ok, ok ? "ok" : "radar_mapping_topic_not_connected"));
    }
    return;
  }

  if (topic.find("/radar/mode/idle") != std::string::npos) {
    const std::string session = jsonStringField(payload, "sessionId");
    if (session.empty() || !startMappingModeWorkflow(false, "", "", "", session)) {
      publishEnvelope(commandResponseTopic(dev_code_, "radar/mode/idle"),
                      resultPayload(false, session.empty() ? "mapping_session_not_active"
                                                           : "radar_operation_in_progress"));
    }
    return;
  }

  if (topic.find("/radar/mode/localization") != std::string::npos) {
    const std::string session = jsonStringField(payload, "sessionId");
    const bool ok = session.empty() ? scheduler_.enterRadarLocalizationMode()
        : scheduler_.armRadarRelocalization(jsonStringField(payload, "projectId"),
                                            jsonStringField(payload, "mapId"), session,
                                            jsonBoolField(payload, "armed", true));
    ROS_INFO_STREAM("MQTT radar localization mode: success=" << (ok ? "true" : "false"));
    publishEnvelope(commandResponseTopic(dev_code_, "radar/mode/localization"),
                    resultPayload(ok, ok ? "ok" : "radar_localization_topic_not_connected"));
    return;
  }

  if (topic.find("/radar/relocalization") != std::string::npos) {
    geometry_msgs::Pose2D initial_pose;
    const bool has_initial_pose = jsonBoolField(payload, "hasInitialPose", false);
    if (has_initial_pose) {
      initial_pose.x = jsonNumberField(payload, "x", 0.0);
      initial_pose.y = jsonNumberField(payload, "y", 0.0);
      initial_pose.theta = jsonNumberField(payload, "headingDeg", 0.0) *
          3.14159265358979323846 / 180.0;
    }
    const bool ok = scheduler_.requestRadarRelocalization(
        has_initial_pose ? &initial_pose : nullptr, jsonStringField(payload, "sessionId"),
        command_request_id);
    publishEnvelope(commandResponseTopic(dev_code_, "radar/relocalization"),
                    resultPayload(ok, ok ? "localization_requested"
                                         : "localization_request_failed"));
    return;
  }

  if (topic.find("/map/clearLive") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const bool ok = scheduler_.clearLiveMapCache(project_id);
    publishEnvelope(commandResponseTopic(dev_code_, "map/clearLive"), resultPayload(ok, ok ? "ok" : "clear_failed"));
    return;
  }

  if (topic.find("/map/sync") != std::string::npos) {
    ROS_INFO("MQTT compatibility map sync ignored: operation is temporarily disabled");
    publishEnvelope(commandResponseTopic(dev_code_, "map/sync"),
                    resultPayload(true, "disabled_no_action", "\"executed\":false"));
    return;
  }

  if (topic.find("/map/clearRadar") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    ROS_INFO_STREAM("MQTT compatibility radar map clear ignored: project_id="
                    << project_id << " operation is temporarily disabled");
    publishEnvelope(commandResponseTopic(dev_code_, "map/clearRadar"),
                    resultPayload(true, "disabled_no_action", "\"executed\":false"));
    return;
  }

  if (topic.find("/map/preview") != std::string::npos || topic.find("/path/preview") != std::string::npos) {
    const auto started = MqttClock::now();
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string requested_map_id = jsonStringField(payload, "mapId");
    const std::string requested_task_id = jsonStringField(payload, "taskId");
    std::string selected_map_id = requested_map_id;
    std::vector<uint8_t> image;
    uint32_t width = 0;
    uint32_t height = 0;
    const std::string format = jsonStringField(payload, "format", "jpg");
    const uint32_t max_edge = static_cast<uint32_t>(std::max(64.0, jsonNumberField(payload, "maxEdge", 640.0)));
    const bool include_overlay = jsonBoolField(payload, "includeOverlay", true);
    const bool is_path = topic.find("/path/preview") != std::string::npos;
    PlannedPath preview;
    bool context_ok = !project_id.empty();
    if (is_path) {
      preview = scheduler_.latestPath();
      context_ok = context_ok && preview.project_id == project_id &&
                   (requested_map_id.empty() || preview.map_id == requested_map_id) &&
                   (requested_task_id.empty() || preview.task_id == requested_task_id);
    } else {
      if (selected_map_id.empty()) {
        const TaskRuntimeStatus task_status = scheduler_.taskRuntimeStatus();
        selected_map_id = task_status.project_id == project_id && !task_status.map_id.empty()
            ? task_status.map_id
            : "LIVE_MAP";
      }
      preview.project_id = project_id;
      preview.map_id = selected_map_id;
    }
    const std::string mapping_session = jsonStringField(payload, "sessionId");
    nav_msgs::OccupancyGrid current_map;
    const auto render_started = MqttClock::now();
    const bool ok = context_ok && scheduler_.renderPreview(preview, mapping_session, format, max_edge,
        include_overlay, current_map, image, width, height);
    const auto render_ms = mqttElapsedMs(render_started);
    const bool has_map = current_map.info.width > 0 && current_map.info.height > 0;
    const std::string response_map_id = preview.map_id;
    const std::string image_base64 = ok ? base64Encode(image) : "";
    const double origin_heading_deg = has_map
        ? std::atan2(2.0 * (current_map.info.origin.orientation.w * current_map.info.origin.orientation.z +
                           current_map.info.origin.orientation.x * current_map.info.origin.orientation.y),
                     1.0 - 2.0 * (current_map.info.origin.orientation.y * current_map.info.origin.orientation.y +
                                  current_map.info.origin.orientation.z * current_map.info.origin.orientation.z)) *
              180.0 / 3.14159265358979323846
        : 0.0;
    const double preview_scale_x = has_map && current_map.info.width > 0
        ? static_cast<double>(width) / static_cast<double>(current_map.info.width)
        : 1.0;
    const double preview_scale_y = has_map && current_map.info.height > 0
        ? static_cast<double>(height) / static_cast<double>(current_map.info.height)
        : 1.0;
    const double meters_per_preview_pixel_x = has_map && preview_scale_x > 0.0
        ? static_cast<double>(current_map.info.resolution) / preview_scale_x
        : 0.0;
    const double meters_per_preview_pixel_y = has_map && preview_scale_y > 0.0
        ? static_cast<double>(current_map.info.resolution) / preview_scale_y
        : 0.0;
    const RobotStatus robot_status = scheduler_.currentStatus();
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(project_id) << "\"," 
          << "\"mapId\":\"" << escapeJson(response_map_id) << "\"," 
          << "\"sessionId\":\"" << escapeJson(mapping_session) << "\","
          << "\"frameId\":\"map\"," 
          << "\"sourceWidth\":" << (has_map ? current_map.info.width : 0) << ","
          << "\"sourceHeight\":" << (has_map ? current_map.info.height : 0) << ","
          << "\"width\":" << width << ","
          << "\"height\":" << height << ","
          << "\"resolution\":" << (has_map ? current_map.info.resolution : 0.0f) << ","
          << "\"origin\":{\"x\":" << (has_map ? current_map.info.origin.position.x : 0.0)
          << ",\"y\":" << (has_map ? current_map.info.origin.position.y : 0.0)
          << ",\"headingDeg\":" << origin_heading_deg << "},"
          << "\"previewScaleX\":" << preview_scale_x << ","
          << "\"previewScaleY\":" << preview_scale_y << ","
          << "\"metersPerPreviewPixelX\":" << meters_per_preview_pixel_x << ","
          << "\"metersPerPreviewPixelY\":" << meters_per_preview_pixel_y << ","
          << "\"robotPose\":{\"available\":"
          << (robot_status.has_pose ? "true" : "false")
          << ",\"x\":" << robot_status.pose.x
          << ",\"y\":" << robot_status.pose.y
          << ",\"headingDeg\":"
          << robotMarkerHeadingDeg(robot_status.pose.theta)
          << ",\"baseHeadingDeg\":" << robot_status.pose.theta * 180.0 / 3.14159265358979323846 << "},"
          << "\"format\":\"" << escapeJson(format) << "\"," 
          << "\"imageBytes\":" << image.size() << ","
          << "\"imageEncoding\":\"base64\","
          << "\"imageBase64\":\"" << image_base64 << "\"";
    ROS_INFO_STREAM("MQTT preview response prepared: trace=" << mqttRequestTrace()
                    << " type=" << (is_path ? "path" : "map")
                    << " success=" << (ok ? "true" : "false")
                    << " live=" << (response_map_id == "LIVE_MAP")
                    << " size=" << width << "x" << height
                    << " image_bytes=" << image.size()
                    << " base64_bytes=" << image_base64.size()
                    << " render_ms=" << render_ms
                    << " prepare_ms=" << mqttElapsedMs(started)
                    << " wall_ms=" << nowLogMilliseconds());
    publishEnvelope(commandResponseTopic(dev_code_, is_path ? "path/preview" : "map/preview"),
                    resultPayload(ok, ok ? "preview_ready" : (has_map ? "preview_failed" : "map_not_ready"),
                                  extra.str()));
    return;
  }

  if (topic.find("/task/result") != std::string::npos) {
    const PlannedPath path = scheduler_.latestPath();
    const std::string project_id = jsonStringField(payload, "projectId");
    std::vector<uint8_t> image;
    uint32_t width = 0;
    uint32_t height = 0;
    const std::string format = jsonStringField(payload, "format", "jpg");
    const uint32_t max_edge = static_cast<uint32_t>(
        std::max(64.0, jsonNumberField(payload, "maxEdge", 640.0)));
    const bool include_overlay = jsonBoolField(payload, "includeOverlay", true);
    const std::string requested_task_id = jsonStringField(payload, "taskId");
    const std::string requested_map_id = jsonStringField(payload, "mapId");
    const bool context_ok = !project_id.empty() && path.project_id == project_id &&
                            (requested_task_id.empty() || path.task_id == requested_task_id) &&
                            (requested_map_id.empty() || path.map_id == requested_map_id);
    const bool map_ready = context_ok && scheduler_.selectMap(project_id, path.map_id);
    const bool ok = map_ready && scheduler_.createPathPreview(
        format, max_edge, include_overlay, image, width, height);
    nav_msgs::OccupancyGrid current_map;
    const bool has_map = scheduler_.currentMap(current_map);
    const std::string image_base64 = ok ? base64Encode(image) : "";
    std::ostringstream extra;
    extra << "\"projectId\":\"" << escapeJson(project_id) << "\","
          << "\"taskId\":\""
          << escapeJson(requested_task_id.empty() ? path.task_id : requested_task_id) << "\","
          << "\"mapId\":\""
          << escapeJson(requested_map_id.empty() ? path.map_id : requested_map_id) << "\","
          << "\"allCompleted\":" << (!path.points.empty() ? "true" : "false") << ","
          << "\"width\":" << width << ","
          << "\"height\":" << height << ","
          << "\"format\":\"" << escapeJson(format) << "\","
          << "\"imageBytes\":" << image.size() << ","
          << "\"imageEncoding\":\"base64\","
          << "\"imageBase64\":\"" << image_base64 << "\"";
    ROS_INFO_STREAM_THROTTLE(30, "MQTT preview response prepared: type=task_result"
                    << " success=" << (ok ? "true" : "false")
                    << " format=" << format
                    << " size=" << width << "x" << height
                    << " image_bytes=" << image.size()
                    << " base64_bytes=" << image_base64.size()
                    << " include_overlay=" << (include_overlay ? "true" : "false"));
    publishEnvelope(commandResponseTopic(dev_code_, "task/result"),
                    resultPayload(ok,
                                  ok ? "task_result_ready"
                                     : (has_map ? "task_result_image_not_ready" : "map_not_ready"),
                                  extra.str()));
    return;
  }

  if (topic.find("/project/upload") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string token = jsonStringField(payload, "token");
    const std::string same_name_policy = jsonStringField(payload, "sameNamePolicy", "replace");
    const bool accepted = !project_id.empty() && !token.empty() &&
                          startProjectTransfer(true, project_id, same_name_policy, token, true);
    const std::string message = project_id.empty()
                                    ? "projectId is required"
                                    : (token.empty() ? "token is required"
                                                     : (accepted ? "accepted" : "another project transfer is running"));
    if (!accepted) {
      publishEnvelope(commandResponseTopic(dev_code_, "project/upload"),
                      resultPayload(false, message,
                                    "\"projectId\":\"" + escapeJson(project_id) +
                                        "\",\"async\":false"));
    } else {
      ROS_INFO_STREAM("MQTT project upload accepted; final reply will be published after transfer: "
                      "project_id=" << project_id);
    }
    return;
  }

  if (topic.find("/project/download") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string token = jsonStringField(payload, "token");
    const bool accepted = !project_id.empty() && !token.empty() &&
                          startProjectTransfer(false, project_id, "replace", token);
    const std::string message = project_id.empty()
                                    ? "projectId is required"
                                    : (token.empty() ? "token is required"
                                                     : (accepted ? "accepted" : "another project transfer is running"));
    publishEnvelope(commandResponseTopic(dev_code_, "project/download"),
                    resultPayload(accepted, message,
                                  "\"projectId\":\"" + escapeJson(project_id) +
                                      "\",\"async\":true"));
    return;
  }

  if (topic.find("/file/") != std::string::npos) {
    const std::string token = jsonStringField(payload, "token");
    if (token.empty()) {
      publishEnvelope(topic + "/reply", resultPayload(false, "token is required"));
      return;
    }
    scheduler_.setPlatformRequestToken(token);
  }

  if (topic.find("/file/tree") != std::string::npos) {
    const FileManagementResult result = scheduler_.getFileDocumentTree(
        jsonStringField(payload, "projectId"), jsonStringField(payload, "parentId"));
    publishEnvelope(commandResponseTopic(dev_code_, "file/tree"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/file/folder/create") != std::string::npos) {
    const FileManagementResult result = scheduler_.addManagedFileFolder(
        jsonStringField(payload, "projectId"),
        jsonStringField(payload, "parentId"),
        jsonStringField(payload, "name"),
        jsonStringField(payload, "code"),
        static_cast<int>(jsonNumberField(payload, "orderNum", 0.0)));
    publishEnvelope(commandResponseTopic(dev_code_, "file/folder/create"),
                    resultPayload(result.success, result.message, folderManagementExtra(result)));
    return;
  }

  if (topic.find("/file/folder/tree") != std::string::npos) {
    const FileManagementResult result = scheduler_.getManagedFileFolderTree(
        jsonStringField(payload, "projectId"));
    publishEnvelope(commandResponseTopic(dev_code_, "file/folder/tree"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/file/folder/list") != std::string::npos) {
    const FileManagementResult result = scheduler_.getManagedFilesByFolder(
        jsonStringField(payload, "projectId"),
        jsonStringField(payload, "regionId"),
        static_cast<int>(jsonNumberField(payload, "pageIndex", 1.0)),
        static_cast<int>(jsonNumberField(payload, "pageSize", 20.0)),
        jsonStringField(payload, "fileFullName"));
    publishEnvelope(commandResponseTopic(dev_code_, "file/folder/list"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/file/content") != std::string::npos) {
    const bool thumbnail = jsonBoolField(payload, "isThumbnail", false);
    const FileContentResult result = scheduler_.getManagedFileContent(
        jsonStringField(payload, "code"), thumbnail);
    const std::string content_base64 = result.request.success ? base64Encode(result.content) : "";
    std::ostringstream extra;
    extra << "\"httpStatus\":" << result.request.http_status << ","
          << "\"isThumbnail\":" << (thumbnail ? "true" : "false") << ","
          << "\"contentType\":\"" << escapeJson(result.content_type) << "\","
          << "\"contentBytes\":" << result.content.size() << ","
          << "\"contentEncoding\":\"base64\","
          << "\"contentBase64\":\"" << content_base64 << "\"";
    ROS_INFO_STREAM("MQTT managed file content response prepared: success="
                    << (result.request.success ? "true" : "false")
                    << " thumbnail=" << (thumbnail ? "true" : "false")
                    << " content_type=" << result.content_type
                    << " content_bytes=" << result.content.size()
                    << " base64_bytes=" << content_base64.size());
    publishEnvelope(commandResponseTopic(dev_code_, "file/content"),
                    resultPayload(result.request.success, result.request.message, extra.str()));
    return;
  }

  if (topic.find("/file/download/url") != std::string::npos) {
    const FileManagementResult result = scheduler_.getManagedFileDownloadUrl(
        jsonStringField(payload, "fileId"));
    publishEnvelope(commandResponseTopic(dev_code_, "file/download/url"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/file/upload") != std::string::npos) {
    const std::string project_id = jsonStringField(payload, "projectId");
    const std::string requested_policy = jsonStringField(payload, "sameNamePolicy");
    const std::string policy = requested_policy.empty()
                                   ? (project_id.empty() ? "keep" : "replace")
                                   : requested_policy;
    FileManagementResult result = scheduler_.uploadManagedFile(
        jsonStringField(payload, "filePath"), project_id,
        jsonStringField(payload, "regionId"), policy);
    if (result.success && !result.result_id.empty()) {
      FileManagementResult url_result;
      bool url_ready = false;
      for (int attempt = 0; attempt < 3 && !url_ready; ++attempt) {
        if (attempt != 0) ros::WallDuration(0.3).sleep();
        url_result = scheduler_.getManagedFileDownloadUrl(result.result_id);
        url_ready = url_result.success && !url_result.result_id.empty();
      }
      result.download_files_json = "[{\"path\":\"" +
          escapeJson(jsonStringField(payload, "filePath")) + "\",\"fileId\":\"" +
          escapeJson(result.result_id) + "\",\"downloadUrl\":\"" +
          escapeJson(url_ready ? url_result.result_id : "") +
          "\",\"downloadUrlReady\":" + (url_ready ? "true" : "false") + "}]";
    }
    publishEnvelope(commandResponseTopic(dev_code_, "file/upload"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/file/delete") != std::string::npos) {
    const FileManagementResult result = scheduler_.softDeleteManagedFile(jsonStringField(payload, "fileId"));
    publishEnvelope(commandResponseTopic(dev_code_, "file/delete"),
                    resultPayload(result.success, result.message, fileManagementExtra(result)));
    return;
  }

  if (topic.find("/status/get") != std::string::npos) {
    publishStatus(ros::TimerEvent());
    publishEnvelope(commandResponseTopic(dev_code_, "status/get"), resultPayload(true, "ok"));
    return;
  }

  ROS_WARN_STREAM("MQTT bridge unsupported topic: " << topic);
  publishEnvelope(commandResponseTopic(dev_code_, "unsupported"),
                  resultPayload(false, "unsupported topic: " + topic));
}

void MqttBridge::appendTrafficLog(const std::string& direction,
                                  const std::string& topic,
                                  const std::string& payload) const {
  if (!traffic_log_enabled_ || traffic_log_file_.empty()) {
    return;
  }
  std::lock_guard<std::mutex> lock(traffic_log_mutex_);
  const uint64_t timestamp_ms = nowLogMilliseconds();
  const std::string status_topic = "rg/cloud/deviceData/002/" + dev_code_;
  if (direction == "TX" && topic == status_topic && status_log_period_sec_ > 0.0) {
    const uint64_t period_ms = static_cast<uint64_t>(status_log_period_sec_ * 1000.0);
    if (last_status_log_ms_ != 0U && timestamp_ms - last_status_log_ms_ < period_ms) {
      return;
    }
    last_status_log_ms_ = timestamp_ms;
  }
  rotateTrafficLog(traffic_log_file_);
  std::ofstream output(traffic_log_file_, std::ios::out | std::ios::app);
  if (!output) {
    return;
  }
  output << "timestamp_ms=" << timestamp_ms
         << " direction=" << direction
         << " topic=" << singleLineLogValue(topic)
         << " payload_bytes=" << payload.size()
         << " payload=" << ((payload.find("\"imageBase64\"") != std::string::npos ||
                             (topic.find("/path/global/get") != std::string::npos && payload.size() > 2048))
                              ? ("summary success=" + jsonStringField(payload, "message") +
                                 " requestId=" + jsonStringField(payload, "requestId"))
                              : singleLineLogValue(redactSensitiveJson(payload)))
         << '\n';
}

}  // namespace tile_scheduler_cpp

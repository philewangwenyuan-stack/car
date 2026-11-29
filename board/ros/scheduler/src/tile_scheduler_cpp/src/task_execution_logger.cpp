#include "tile_scheduler_cpp/task_execution_logger.hpp"

#include <chrono>
#include <atomic>
#include <cerrno>
#include <cctype>
#include <cstdio>
#include <fstream>
#include <iomanip>
#include <sstream>
#include <sys/stat.h>

namespace tile_scheduler_cpp {
namespace {

uint64_t nowMs() {
  return static_cast<uint64_t>(
      std::chrono::duration_cast<std::chrono::milliseconds>(
          std::chrono::system_clock::now().time_since_epoch())
          .count());
}

uint64_t nextExecutionSequence() {
  static std::atomic<uint64_t> sequence{0};
  return sequence.fetch_add(1, std::memory_order_relaxed);
}

std::string safePathSegment(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (unsigned char c : value) {
    out.push_back(std::isalnum(c) || c == '-' || c == '_' || c == '.'
                      ? static_cast<char>(c)
                      : '_');
  }
  return out.empty() ? "legacy" : out;
}

std::string escapeJson(const std::string& value) {
  std::ostringstream out;
  for (unsigned char c : value) {
    switch (c) {
      case '"': out << "\\\""; break;
      case '\\': out << "\\\\"; break;
      case '\b': out << "\\b"; break;
      case '\f': out << "\\f"; break;
      case '\n': out << "\\n"; break;
      case '\r': out << "\\r"; break;
      case '\t': out << "\\t"; break;
      default:
        if (c < 0x20) {
          out << "\\u" << std::hex << std::setw(4) << std::setfill('0')
              << static_cast<int>(c) << std::dec;
        } else {
          out << static_cast<char>(c);
        }
    }
  }
  return out.str();
}

bool ensureDirectories(const std::string& directory) {
  std::string current;
  if (!directory.empty() && directory.front() == '/') current = "/";
  std::istringstream parts(directory);
  std::string part;
  while (std::getline(parts, part, '/')) {
    if (part.empty()) continue;
    if (!current.empty() && current.back() != '/') current.push_back('/');
    current += part;
    if (::mkdir(current.c_str(), 0755) != 0 && errno != EEXIST) return false;
  }
  return true;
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

}  // namespace

TaskExecutionLogger::TaskExecutionLogger(ros::NodeHandle& nh) {
  nh.param<bool>("task_execution_log_enabled", enabled_, true);
  nh.param<std::string>("persist_state_dir", persist_state_dir_,
                        "temp/tile_scheduler_state");
  nh.param<std::string>("task_execution_log_file_name", history_file_name_,
                        "task_execution_history.jsonl");
}

void TaskExecutionLogger::begin(const TaskConfig& task,
                                const TaskRuntimeStatus& status) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!enabled_) return;
  project_id_ = task.project_id;
  task_id_ = task.task_id;
  map_id_ = task.map_id;
  started_at_ms_ = nowMs();
  execution_id_ = safePathSegment(task_id_) + "_" +
                  std::to_string(started_at_ms_) + "_" +
                  std::to_string(nextExecutionSequence());
  active_ = true;
  last_task_state_ = taskStateName(status);
  const bool written = writeRecordLocked(status, "", "", 0);
  ROS_INFO_STREAM("Task execution tracking started: project_id=" << project_id_
                  << " task_id=" << task_id_
                  << " execution_id=" << execution_id_
                  << " task_state=" << last_task_state_
                  << " start_time=" << started_at_ms_
                  << " record_written=" << (written ? "true" : "false"));
}

void TaskExecutionLogger::update(const TaskRuntimeStatus& status) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!enabled_ || !active_) return;
  const std::string task_state = taskStateName(status);
  if (task_state == last_task_state_) return;
  if (writeRecordLocked(status, "", status.reason, 0)) {
    ROS_INFO_STREAM("Task execution state updated: project_id=" << project_id_
                    << " task_id=" << task_id_
                    << " execution_id=" << execution_id_
                    << " task_state=" << task_state);
    last_task_state_ = task_state;
  }
}

void TaskExecutionLogger::finish(const TaskRuntimeStatus& status,
                                 const std::string& final_status,
                                 const std::string& reason) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!enabled_ || !active_) return;

  const uint64_t ended_at_ms = nowMs();
  const bool written = writeRecordLocked(status, final_status, reason, ended_at_ms);
  last_task_state_ = taskStateName(status);
  active_ = false;
  const std::string file = persist_state_dir_ + "/projects/" +
                           safePathSegment(project_id_) + "/task_logs/" +
                           safePathSegment(history_file_name_);
  if (written) {
    ROS_INFO_STREAM("Task execution record finalized: project_id=" << project_id_
                    << " task_id=" << task_id_
                    << " execution_id=" << execution_id_
                    << " task_state=" << last_task_state_
                    << " final_status=" << final_status
                    << " file=" << file);
  } else {
    ROS_ERROR_STREAM("Failed to finalize task execution record: project_id="
                     << project_id_ << " task_id=" << task_id_
                     << " file=" << file);
  }
}

bool TaskExecutionLogger::writeRecordLocked(
    const TaskRuntimeStatus& status,
    const std::string& final_status,
    const std::string& reason,
    uint64_t ended_at_ms) {
  const std::string project_dir = persist_state_dir_ + "/projects/" +
                                  safePathSegment(project_id_) + "/task_logs";
  const std::string file = project_dir + "/" + safePathSegment(history_file_name_);
  if (!ensureDirectories(project_dir)) return false;

  const uint64_t record_time_ms = ended_at_ms == 0 ? nowMs() : ended_at_ms;
  std::ostringstream record;
  record << "{"
         << "\"projectId\":\"" << escapeJson(project_id_) << "\","
         << "\"taskId\":\"" << escapeJson(task_id_) << "\","
         << "\"executionId\":\"" << escapeJson(execution_id_) << "\","
         << "\"mapId\":\"" << escapeJson(map_id_) << "\","
         << "\"finalMapId\":\"" << escapeJson(status.map_id) << "\","
         << "\"startTime\":" << started_at_ms_ << ","
         << "\"endTime\":" << ended_at_ms << ","
         << "\"durationMs\":" << (record_time_ms - started_at_ms_) << ","
         << "\"taskState\":\"" << taskStateName(status) << "\","
         << "\"finalStatus\":\"" << escapeJson(final_status) << "\","
         << "\"reason\":\"" << escapeJson(reason) << "\","
         << "\"progressPercent\":" << std::fixed << std::setprecision(3)
         << status.progress_percent << ","
         << "\"currentPointId\":\"" << escapeJson(status.current_point_id) << "\","
         << "\"currentUnloadingPointId\":\""
         << escapeJson(status.current_unloading_point_id) << "\""
         << "}";

  std::vector<std::string> lines;
  {
    std::ifstream input(file);
    std::string line;
    while (std::getline(input, line)) lines.push_back(line);
  }

  const std::string marker = "\"executionId\":\"" + escapeJson(execution_id_) + "\"";
  bool replaced = false;
  for (std::string& line : lines) {
    if (line.find(marker) != std::string::npos) {
      line = record.str();
      replaced = true;
      break;
    }
  }
  if (!replaced) lines.push_back(record.str());

  const std::string temporary = file + ".tmp";
  std::ofstream output(temporary, std::ios::out | std::ios::trunc);
  if (!output) return false;
  for (const std::string& line : lines) output << line << "\n";
  output.close();
  if (!output.good()) {
    std::remove(temporary.c_str());
    return false;
  }
  if (std::rename(temporary.c_str(), file.c_str()) != 0) {
    std::remove(temporary.c_str());
    return false;
  }
  return true;
}

bool TaskExecutionLogger::readHistory(const std::string& project_id,
                                      std::string& records_json,
                                      std::size_t& record_count,
                                      std::string& error) const {
  std::lock_guard<std::mutex> lock(mutex_);
  records_json = "[]";
  record_count = 0U;
  error.clear();
  if (project_id.empty()) {
    error = "projectId is required";
    return false;
  }

  const std::string file = persist_state_dir_ + "/projects/" +
                           safePathSegment(project_id) + "/task_logs/" +
                           safePathSegment(history_file_name_);
  std::ifstream input(file);
  if (!input) {
    struct stat status {};
    if (::stat(file.c_str(), &status) != 0 && errno == ENOENT) {
      return true;
    }
    error = "failed to open task execution history";
    return false;
  }

  std::ostringstream records;
  records << "[";
  std::string line;
  bool first = true;
  while (std::getline(input, line)) {
    const std::size_t begin = line.find_first_not_of(" \t\r\n");
    const std::size_t end = line.find_last_not_of(" \t\r\n");
    if (begin == std::string::npos || line[begin] != '{' || line[end] != '}') {
      continue;
    }
    if (!first) records << ",";
    records << line.substr(begin, end - begin + 1U);
    first = false;
    ++record_count;
  }
  if (input.bad()) {
    error = "failed while reading task execution history";
    return false;
  }
  records << "]";
  records_json = records.str();
  return true;
}

bool TaskExecutionLogger::active() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return active_;
}

}  // namespace tile_scheduler_cpp

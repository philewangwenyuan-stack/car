#pragma once

#include "tile_scheduler_cpp/models.hpp"

#include <ros/ros.h>

#include <cstdint>
#include <mutex>
#include <string>

namespace tile_scheduler_cpp {

class TaskExecutionLogger {
public:
  explicit TaskExecutionLogger(ros::NodeHandle& nh);

  void begin(const TaskConfig& task, const TaskRuntimeStatus& status);
  void update(const TaskRuntimeStatus& status);
  void finish(const TaskRuntimeStatus& status,
              const std::string& final_status,
              const std::string& reason);
  bool readHistory(const std::string& project_id,
                   std::string& records_json,
                   std::size_t& record_count,
                   std::string& error) const;
  bool active() const;

private:
  mutable std::mutex mutex_;
  bool enabled_{true};
  bool active_{false};
  std::string persist_state_dir_{"temp/tile_scheduler_state"};
  std::string history_file_name_{"task_execution_history.jsonl"};
  std::string project_id_;
  std::string task_id_;
  std::string map_id_;
  std::string execution_id_;
  std::string last_task_state_;
  uint64_t started_at_ms_{0};

  bool writeRecordLocked(const TaskRuntimeStatus& status,
                         const std::string& final_status,
                         const std::string& reason,
                         uint64_t ended_at_ms);
};

}  // namespace tile_scheduler_cpp

#pragma once

#include <ros/ros.h>
#include <boost/filesystem.hpp>
#include <condition_variable>
#include <deque>
#include <fstream>
#include <iomanip>
#include <mutex>
#include <thread>
#include <unistd.h>

namespace tile_scheduler_cpp {

// Keep filesystem latency outside the Modbus control loop.
class VelocityTrace {
public:
  void start(const std::string& directory) {
    prefix_ = directory + "/velocity_trace_" + std::to_string(ros::WallTime::now().toNSec())
              + "_" + std::to_string(getpid());
    writer_ = std::thread(&VelocityTrace::writeLoop, this);
  }
  ~VelocityTrace() {
    {
      std::lock_guard<std::mutex> lock(mutex_);
      stopping_ = true;
    }
    changed_.notify_one();
    if (writer_.joinable()) writer_.join();
  }
  void context(const std::string& state, const std::string& measurements) {
    std::lock_guard<std::mutex> lock(mutex_);
    const bool transition = state != state_;
    state_ = state;
    measurements_ = measurements;
    if (transition) enqueue("state", ",,,,,,,,");
  }
  void sample(const char* type, const std::string& values) {
    std::lock_guard<std::mutex> lock(mutex_);
    enqueue(type, values);
  }

private:
  void enqueue(const char* type, const std::string& values) {
    if (!writer_.joinable()) return;
    if (rows_.size() >= 4096) {
      ++dropped_;
      ROS_ERROR_STREAM_THROTTLE(10, "Velocity trace queue full, dropped=" << dropped_);
      return;
    }
    rows_.push_back(std::to_string(ros::WallTime::now().toNSec()) + "," +
        std::to_string(ros::Time::now().toNSec()) + "," + type + "," + state_ +
        "," + measurements_ + "," + values + "\n");
    changed_.notify_one();
  }
  void writeLoop() {
    std::ofstream file;
    unsigned part = 0;
    while (true) {
      std::deque<std::string> batch;
      {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [&]{return stopping_ || !rows_.empty();});
        if (rows_.empty() && stopping_) break;
        batch.swap(rows_);
      }
      if (!file.is_open() || file.tellp() >= 20*1024*1024) {
        if (file.is_open()) file.close();
        boost::system::error_code error;
        boost::filesystem::create_directories(boost::filesystem::path(prefix_).parent_path(), error);
        file.open(prefix_ + "_" + std::to_string(part++) + ".csv");
        if (file) file << "wall_ns,ros_ns,event,task_id,floor_id,point_id,scheduler_state,operation,reason,"
                         "pose_ns,distance_m,yaw_error_rad,body_speed_mps,source,enabled,stale,requested_mps,"
                         "written_mps,steering_rad,left_mps,right_mps,control_mode\n";
      }
      for (const auto& row : batch) file << row;
      file.flush();
      if (!file) {
        ROS_ERROR_STREAM_THROTTLE(10, "Velocity trace write failed; affected rows=" << batch.size());
        file.close();
        file.clear();
      }
    }
  }
  std::mutex mutex_;
  std::condition_variable changed_;
  std::thread writer_;
  std::deque<std::string> rows_;
  std::string prefix_, state_ = ",,,,,", measurements_ = ",,,";
  uint64_t dropped_{0};
  bool stopping_{false};
};
}  // namespace tile_scheduler_cpp

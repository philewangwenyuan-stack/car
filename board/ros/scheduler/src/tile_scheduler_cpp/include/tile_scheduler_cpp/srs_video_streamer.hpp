#pragma once

#include <opencv2/core.hpp>
#include <ros/ros.h>
#include <sensor_msgs/Image.h>

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include <sys/types.h>

namespace tile_scheduler_cpp {

class SrsVideoStreamer {
public:
  explicit SrsVideoStreamer(ros::NodeHandle& pnh);
  ~SrsVideoStreamer();

  void start();
  void stop();
  void setEnabled(bool enabled);
  bool enabled() const;
  bool online() const;
  std::string playUrl() const;
  std::string pushUrl() const;

private:
  void imageCallback(const sensor_msgs::ImageConstPtr& msg);
  void workerLoop();
  bool convertImage(const sensor_msgs::Image& msg, cv::Mat& bgr) const;
  bool startFfmpeg(uint32_t width, uint32_t height);
  void stopFfmpeg();
  bool writeFrame(const cv::Mat& frame);
  bool childRunning();

  ros::NodeHandle pnh_;
  ros::Subscriber image_sub_;

  std::atomic<bool> enabled_{false};
  std::string image_topic_;
  std::string stream_name_;
  std::string push_url_;
  std::string play_url_;
  std::string ffmpeg_path_;
  bool rtmp_fallback_enabled_{true};
  std::string rtmp_fallback_url_;
  std::string rtmp_ffmpeg_path_;
  std::string rtmp_backend_;
  std::string gstreamer_path_;
  std::string ffmpeg_log_path_;
  std::string codec_;
  int fps_{10};
  int max_width_{640};
  int bitrate_kbps_{800};
  int keyframe_interval_{20};
  double reconnect_sec_{3.0};

  std::atomic<bool> running_{false};
  std::atomic<bool> online_{false};
  std::atomic<int64_t> last_accepted_frame_ns_{0};
  std::thread worker_;
  mutable std::mutex frame_mutex_;
  std::condition_variable frame_cv_;
  cv::Mat latest_frame_;
  uint64_t frame_sequence_{0};

  pid_t ffmpeg_pid_{-1};
  int ffmpeg_stdin_fd_{-1};
  uint32_t ffmpeg_width_{0};
  uint32_t ffmpeg_height_{0};
  std::string active_transport_;
};

}  // namespace tile_scheduler_cpp

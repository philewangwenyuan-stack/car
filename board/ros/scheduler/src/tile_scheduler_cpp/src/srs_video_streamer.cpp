#include "tile_scheduler_cpp/srs_video_streamer.hpp"

#include <opencv2/imgproc.hpp>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <csignal>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <sstream>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

namespace tile_scheduler_cpp {
namespace {

std::string replaceStreamName(std::string value, const std::string& stream_name) {
  const std::string placeholder = "{stream}";
  std::size_t position = 0;
  while ((position = value.find(placeholder, position)) != std::string::npos) {
    value.replace(position, placeholder.size(), stream_name);
    position += stream_name.size();
  }
  return value;
}

std::string intString(int value) {
  return std::to_string(value);
}

}  // namespace

SrsVideoStreamer::SrsVideoStreamer(ros::NodeHandle& pnh) : pnh_(pnh) {
  // Server publishing is opt-in for every process start and can only be
  // enabled through the MQTT runtime control interface.
  enabled_.store(false);
  pnh_.param<std::string>("srs_video_image_topic", image_topic_, "");
  pnh_.param<std::string>("srs_video_stream_name", stream_name_, "");
  if (stream_name_.empty() || stream_name_ == "auto" || stream_name_ == "AUTO") {
    pnh_.param<std::string>("device_code", stream_name_, "");
    if (stream_name_.empty()) {
      pnh_.param<std::string>("mqtt_dev_code", stream_name_, "XM00013326072415543179801");
    }
  }
  pnh_.param<std::string>("srs_video_whip_url", push_url_,
                          "http://219.135.183.242:1985/rtc/v1/whip/?app=live&stream={stream}");
  pnh_.param<std::string>("srs_video_play_url", play_url_,
                          "http://219.135.183.242:8088/live/{stream}.flv");
  pnh_.param<std::string>("srs_video_ffmpeg_path", ffmpeg_path_, "/usr/local/bin/ffmpeg-whip");
  pnh_.param<bool>("srs_video_rtmp_fallback_enabled", rtmp_fallback_enabled_, true);
  pnh_.param<std::string>("srs_video_rtmp_fallback_url", rtmp_fallback_url_,
                          "rtmp://219.135.183.242:1935/live/{stream}");
  pnh_.param<std::string>("srs_video_rtmp_ffmpeg_path", rtmp_ffmpeg_path_, "/usr/bin/ffmpeg");
  pnh_.param<std::string>("srs_video_rtmp_backend", rtmp_backend_, "gstreamer_mpp");
  pnh_.param<std::string>("srs_video_gstreamer_path", gstreamer_path_, "/usr/bin/gst-launch-1.0");
  pnh_.param<std::string>("srs_video_ffmpeg_log", ffmpeg_log_path_,
                          "/tmp/tilecarrier_srs_ffmpeg.log");
  pnh_.param<std::string>("srs_video_codec", codec_, "libx264");
  pnh_.param<int>("srs_video_fps", fps_, 10);
  pnh_.param<int>("srs_video_max_width", max_width_, 640);
  pnh_.param<int>("srs_video_bitrate_kbps", bitrate_kbps_, 800);
  pnh_.param<int>("srs_video_keyframe_interval", keyframe_interval_, 20);
  pnh_.param<double>("srs_video_reconnect_sec", reconnect_sec_, 3.0);
  fps_ = std::max(1, fps_);
  max_width_ = std::max(0, max_width_);
  bitrate_kbps_ = std::max(100, bitrate_kbps_);
  keyframe_interval_ = std::max(1, keyframe_interval_);
  reconnect_sec_ = std::max(0.5, reconnect_sec_);
  push_url_ = replaceStreamName(push_url_, stream_name_);
  rtmp_fallback_url_ = replaceStreamName(rtmp_fallback_url_, stream_name_);
  play_url_ = replaceStreamName(play_url_, stream_name_);
}

SrsVideoStreamer::~SrsVideoStreamer() {
  stop();
}

void SrsVideoStreamer::start() {
  if (!enabled_.load() || running_.exchange(true)) {
    return;
  }
  std::signal(SIGPIPE, SIG_IGN);
  image_sub_ = pnh_.subscribe(image_topic_, 1, &SrsVideoStreamer::imageCallback, this);
  worker_ = std::thread(&SrsVideoStreamer::workerLoop, this);
  ROS_INFO_STREAM("SRS video streamer enabled: image_topic=" << image_topic_
                  << " stream=" << stream_name_
                  << " push_url=" << push_url_
                  << " play_url=" << play_url_
                  << " ffmpeg=" << ffmpeg_path_);
}

void SrsVideoStreamer::stop() {
  if (!running_.exchange(false)) {
    return;
  }
  image_sub_.shutdown();
  frame_cv_.notify_all();
  if (worker_.joinable()) {
    worker_.join();
  }
  stopFfmpeg();
}

void SrsVideoStreamer::setEnabled(bool enabled) {
  if (enabled && image_topic_.empty()) {
    ROS_WARN("Video streaming requires srs_video_image_topic");
    return;
  }
  enabled_.store(enabled);
  if (enabled) {
    start();
  } else {
    stop();
  }
}

bool SrsVideoStreamer::enabled() const {
  return enabled_.load();
}

bool SrsVideoStreamer::online() const {
  return online_.load();
}

std::string SrsVideoStreamer::playUrl() const {
  return play_url_;
}

std::string SrsVideoStreamer::pushUrl() const {
  return push_url_;
}

void SrsVideoStreamer::imageCallback(const sensor_msgs::ImageConstPtr& msg) {
  const int64_t now_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                             std::chrono::steady_clock::now().time_since_epoch())
                             .count();
  const int64_t interval_ns = 1000000000LL / std::max(1, fps_);
  int64_t previous_ns = last_accepted_frame_ns_.load();
  if (previous_ns > 0 && now_ns - previous_ns < interval_ns) {
    return;
  }
  if (!last_accepted_frame_ns_.compare_exchange_strong(previous_ns, now_ns)) {
    return;
  }
  cv::Mat bgr;
  if (!convertImage(*msg, bgr)) {
    ROS_WARN_STREAM_THROTTLE(10.0, "SRS video dropped unsupported camera image: encoding="
                                     << msg->encoding << " size=" << msg->width << "x" << msg->height);
    return;
  }
  if (max_width_ > 0 && bgr.cols > max_width_) {
    const double scale = static_cast<double>(max_width_) / static_cast<double>(bgr.cols);
    const int target_width = std::max(2, max_width_ - (max_width_ % 2));
    int target_height = std::max(2, static_cast<int>(std::lround(bgr.rows * scale)));
    target_height -= target_height % 2;
    cv::resize(bgr, bgr, cv::Size(target_width, target_height), 0.0, 0.0, cv::INTER_AREA);
  }
  {
    std::lock_guard<std::mutex> lock(frame_mutex_);
    latest_frame_ = std::move(bgr);
    ++frame_sequence_;
  }
  frame_cv_.notify_one();
}

bool SrsVideoStreamer::convertImage(const sensor_msgs::Image& msg, cv::Mat& bgr) const {
  if (msg.width == 0 || msg.height == 0 || msg.data.empty()) {
    return false;
  }
  try {
    if (msg.encoding == "bgr8") {
      cv::Mat src(static_cast<int>(msg.height), static_cast<int>(msg.width), CV_8UC3,
                  const_cast<uint8_t*>(msg.data.data()), msg.step);
      bgr = src.clone();
      return true;
    }
    if (msg.encoding == "rgb8") {
      cv::Mat src(static_cast<int>(msg.height), static_cast<int>(msg.width), CV_8UC3,
                  const_cast<uint8_t*>(msg.data.data()), msg.step);
      cv::cvtColor(src, bgr, cv::COLOR_RGB2BGR);
      return true;
    }
    if (msg.encoding == "mono8" || msg.encoding == "8UC1") {
      cv::Mat src(static_cast<int>(msg.height), static_cast<int>(msg.width), CV_8UC1,
                  const_cast<uint8_t*>(msg.data.data()), msg.step);
      cv::cvtColor(src, bgr, cv::COLOR_GRAY2BGR);
      return true;
    }
    if (msg.encoding == "rgba8" || msg.encoding == "bgra8") {
      cv::Mat src(static_cast<int>(msg.height), static_cast<int>(msg.width), CV_8UC4,
                  const_cast<uint8_t*>(msg.data.data()), msg.step);
      cv::cvtColor(src, bgr, msg.encoding == "rgba8" ? cv::COLOR_RGBA2BGR : cv::COLOR_BGRA2BGR);
      return true;
    }
  } catch (const cv::Exception& error) {
    ROS_WARN_STREAM_THROTTLE(10.0, "SRS video image conversion failed: " << error.what());
  }
  return false;
}

void SrsVideoStreamer::workerLoop() {
  uint64_t consumed_sequence = 0;
  while (running_.load()) {
    cv::Mat frame;
    uint64_t sequence = 0;
    {
      std::unique_lock<std::mutex> lock(frame_mutex_);
      frame_cv_.wait_for(lock, std::chrono::milliseconds(500), [&]() {
        return !running_.load() || frame_sequence_ != consumed_sequence;
      });
      if (!running_.load()) {
        break;
      }
      if (latest_frame_.empty() || frame_sequence_ == consumed_sequence) {
        if (!childRunning()) {
          online_.store(false);
        }
        continue;
      }
      // The callback replaces latest_frame_ with a new allocation, so retaining
      // this reference is safe and avoids another full-frame memory copy.
      frame = latest_frame_;
      sequence = frame_sequence_;
    }

    const uint32_t width = static_cast<uint32_t>(frame.cols);
    const uint32_t height = static_cast<uint32_t>(frame.rows);
    if (!childRunning() || width != ffmpeg_width_ || height != ffmpeg_height_) {
      stopFfmpeg();
      if (!startFfmpeg(width, height)) {
        consumed_sequence = sequence;
        std::this_thread::sleep_for(std::chrono::duration<double>(reconnect_sec_));
        continue;
      }
    }
    if (!writeFrame(frame)) {
      ROS_WARN_STREAM("SRS video FFmpeg input failed; restarting in " << reconnect_sec_ << "s");
      stopFfmpeg();
      std::this_thread::sleep_for(std::chrono::duration<double>(reconnect_sec_));
    }
    consumed_sequence = sequence;
  }
}

bool SrsVideoStreamer::startFfmpeg(uint32_t width, uint32_t height) {
  std::string executable = ffmpeg_path_;
  std::string output_format = "whip";
  std::string output_url = push_url_;
  bool use_gstreamer_mpp = false;
  active_transport_ = "whip";
  if (::access(executable.c_str(), X_OK) != 0) {
    if (!rtmp_fallback_enabled_) {
      ROS_ERROR_STREAM_THROTTLE(10.0, "SRS video FFmpeg executable unavailable: " << ffmpeg_path_
                                        << "; install a WHIP-enabled FFmpeg or enable RTMP fallback");
      return false;
    }
    output_url = rtmp_fallback_url_;
    if (rtmp_backend_ == "gstreamer_mpp" && ::access(gstreamer_path_.c_str(), X_OK) == 0) {
      executable = gstreamer_path_;
      use_gstreamer_mpp = true;
      active_transport_ = "rtmp_gstreamer_mpp";
    } else if (::access(rtmp_ffmpeg_path_.c_str(), X_OK) == 0) {
      executable = rtmp_ffmpeg_path_;
      output_format = "flv";
      active_transport_ = "rtmp_ffmpeg";
    } else {
      ROS_ERROR_STREAM_THROTTLE(10.0, "SRS RTMP fallback unavailable: gstreamer=" << gstreamer_path_
                                        << " ffmpeg=" << rtmp_ffmpeg_path_);
      return false;
    }
    ROS_WARN_STREAM_THROTTLE(30.0, "WHIP-enabled FFmpeg unavailable at " << ffmpeg_path_
                                      << "; using " << active_transport_ << ": " << output_url);
  }
  int input_pipe[2] = {-1, -1};
  if (::pipe(input_pipe) != 0) {
    ROS_ERROR_STREAM("SRS video pipe creation failed: " << std::strerror(errno));
    return false;
  }

  const pid_t child = ::fork();
  if (child < 0) {
    ::close(input_pipe[0]);
    ::close(input_pipe[1]);
    ROS_ERROR_STREAM("SRS video FFmpeg fork failed: " << std::strerror(errno));
    return false;
  }
  if (child == 0) {
    ::dup2(input_pipe[0], STDIN_FILENO);
    ::close(input_pipe[0]);
    ::close(input_pipe[1]);
    const int log_fd = ::open(ffmpeg_log_path_.c_str(), O_CREAT | O_WRONLY | O_APPEND, 0644);
    if (log_fd >= 0) {
      ::dup2(log_fd, STDOUT_FILENO);
      ::dup2(log_fd, STDERR_FILENO);
      ::close(log_fd);
    }

    std::vector<std::string> args;
    if (use_gstreamer_mpp) {
      args = {executable, "-q",
              "fdsrc", "fd=0", "do-timestamp=true", "!",
              "rawvideoparse", "format=bgr", "width=" + intString(static_cast<int>(width)),
              "height=" + intString(static_cast<int>(height)),
              "framerate=" + intString(fps_) + "/1", "!",
              "videoconvert", "!", "video/x-raw,format=NV12", "!",
              "mpph264enc", "bps=" + intString(bitrate_kbps_ * 1000),
              "gop=" + intString(keyframe_interval_), "profile=baseline", "rc-mode=cbr", "!",
              "h264parse", "config-interval=-1", "!",
              "flvmux", "streamable=true", "!",
              "rtmpsink", "location=" + output_url, "sync=false", "async=false"};
    } else {
      const std::string video_size = std::to_string(width) + "x" + std::to_string(height);
      const std::string bitrate = intString(bitrate_kbps_) + "k";
      args = {executable, "-hide_banner", "-loglevel", "warning", "-nostdin",
              "-f", "rawvideo", "-pixel_format", "bgr24", "-video_size", video_size,
              "-framerate", intString(fps_), "-i", "pipe:0", "-an", "-c:v", codec_};
      if (codec_ == "libx264" || codec_ == "libx264rgb") {
        args.insert(args.end(), {"-preset", "ultrafast", "-tune", "zerolatency",
                                 "-profile:v", "baseline", "-pix_fmt", "yuv420p"});
      } else {
        args.insert(args.end(), {"-pix_fmt", "nv12"});
      }
      args.insert(args.end(), {"-g", intString(keyframe_interval_), "-bf", "0", "-b:v", bitrate,
                               "-f", output_format, output_url});
    }
    std::vector<char*> argv;
    argv.reserve(args.size() + 1);
    for (auto& arg : args) {
      argv.push_back(&arg[0]);
    }
    argv.push_back(nullptr);
    ::execv(executable.c_str(), argv.data());
    _exit(127);
  }

  ::close(input_pipe[0]);
  ffmpeg_pid_ = child;
  ffmpeg_stdin_fd_ = input_pipe[1];
  ffmpeg_width_ = width;
  ffmpeg_height_ = height;
  online_.store(true);
  ROS_INFO_STREAM("SRS video publisher started: transport=" << active_transport_
                  << " pid=" << ffmpeg_pid_
                  << " input=" << width << "x" << height << "@" << fps_
                  << " push_url=" << output_url
                  << " play_url=" << play_url_
                  << " ffmpeg_log=" << ffmpeg_log_path_);
  return true;
}

void SrsVideoStreamer::stopFfmpeg() {
  online_.store(false);
  if (ffmpeg_stdin_fd_ >= 0) {
    ::close(ffmpeg_stdin_fd_);
    ffmpeg_stdin_fd_ = -1;
  }
  if (ffmpeg_pid_ > 0) {
    int status = 0;
    if (::waitpid(ffmpeg_pid_, &status, WNOHANG) == 0) {
      ::kill(ffmpeg_pid_, SIGTERM);
      for (int i = 0; i < 10; ++i) {
        if (::waitpid(ffmpeg_pid_, &status, WNOHANG) == ffmpeg_pid_) {
          break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
      }
      if (::waitpid(ffmpeg_pid_, &status, WNOHANG) == 0) {
        ::kill(ffmpeg_pid_, SIGKILL);
        ::waitpid(ffmpeg_pid_, &status, 0);
      }
    }
    ffmpeg_pid_ = -1;
  }
  ffmpeg_width_ = 0;
  ffmpeg_height_ = 0;
  active_transport_.clear();
}

bool SrsVideoStreamer::writeFrame(const cv::Mat& frame) {
  if (ffmpeg_stdin_fd_ < 0 || frame.empty() || frame.type() != CV_8UC3) {
    return false;
  }
  const cv::Mat contiguous = frame.isContinuous() ? frame : frame.clone();
  const uint8_t* data = contiguous.ptr<uint8_t>();
  const std::size_t size = contiguous.total() * contiguous.elemSize();
  std::size_t offset = 0;
  while (running_.load() && offset < size) {
    pollfd descriptor{};
    descriptor.fd = ffmpeg_stdin_fd_;
    descriptor.events = POLLOUT;
    const int ready = ::poll(&descriptor, 1, 500);
    if (ready <= 0 || (descriptor.revents & (POLLERR | POLLHUP | POLLNVAL)) != 0) {
      return false;
    }
    const ssize_t written = ::write(ffmpeg_stdin_fd_, data + offset, size - offset);
    if (written > 0) {
      offset += static_cast<std::size_t>(written);
      continue;
    }
    if (written < 0 && errno == EINTR) {
      continue;
    }
    return false;
  }
  return offset == size;
}

bool SrsVideoStreamer::childRunning() {
  if (ffmpeg_pid_ <= 0) {
    return false;
  }
  int status = 0;
  const pid_t result = ::waitpid(ffmpeg_pid_, &status, WNOHANG);
  if (result == 0) {
    return true;
  }
  if (result == ffmpeg_pid_) {
    ROS_WARN_STREAM("SRS video FFmpeg exited: status=" << status
                    << " log=" << ffmpeg_log_path_);
    ffmpeg_pid_ = -1;
    if (ffmpeg_stdin_fd_ >= 0) {
      ::close(ffmpeg_stdin_fd_);
      ffmpeg_stdin_fd_ = -1;
    }
    online_.store(false);
  }
  return false;
}

}  // namespace tile_scheduler_cpp

#pragma once

#include <ros/ros.h>

#include <atomic>
#include <cstdint>
#include <string>
#include <thread>
#include <vector>

namespace tile_scheduler_cpp {

struct SlFrame {
  uint8_t version{1};
  uint8_t flags{0};
  uint16_t seq{0};
  uint16_t ack_seq{0};
  uint8_t src_id{0};
  uint8_t dst_id{0};
  uint8_t comp_id{0};
  uint16_t msg_id{0};
  std::vector<uint8_t> payload;
};

class SchedulerNode;

class SlLinkServer {
public:
  SlLinkServer(ros::NodeHandle& nh, SchedulerNode& scheduler);
  ~SlLinkServer();

  void start();
  void stop();

private:
  void run();
  void handleClient(int client_fd);
  bool readFrame(int client_fd, SlFrame& frame);
  bool sendFrame(int client_fd, uint16_t msg_id, uint8_t comp_id, uint16_t ack_seq, const std::vector<uint8_t>& payload);
  std::vector<uint8_t> dispatch(const SlFrame& frame, uint16_t& response_msg_id, uint8_t& response_comp_id);

  SchedulerNode& scheduler_;
  std::string host_{"0.0.0.0"};
  int port_{8002};
  bool rtsp_enabled_{false};
  std::string rtsp_url_;
  std::string rtsp_codec_{"h264"};
  int rtsp_width_{1280};
  int rtsp_height_{720};
  std::atomic<bool> running_{false};
  std::thread thread_;
};

}  // namespace tile_scheduler_cpp

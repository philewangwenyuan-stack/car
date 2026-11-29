#include "tile_scheduler_cpp/sl_link_server.hpp"

#include "tile_scheduler_cpp/scheduler_node.hpp"

extern "C" {
#include "pb_decode.h"
#include "pb_encode.h"
#include "sl_frame.h"
#include "sl_link.pb.h"
}

#include <arpa/inet.h>
#include <netinet/in.h>
#include <poll.h>
#include <cerrno>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstring>
#include <ctime>
#include <limits>

namespace tile_scheduler_cpp {

namespace {

struct StringArg {
  std::string value;
};

struct BytesArg {
  const std::vector<uint8_t>* value{nullptr};
};

struct PointListArg {
  std::vector<geometry_msgs::Point> points;
};

bool decodeString(pb_istream_t* stream, const pb_field_t*, void** arg) {
  auto* out = static_cast<StringArg*>(*arg);
  if (out == nullptr) {
    return false;
  }
  const std::size_t old_size = out->value.size();
  out->value.resize(old_size + stream->bytes_left);
  return pb_read(stream, reinterpret_cast<pb_byte_t*>(&out->value[old_size]), stream->bytes_left);
}

bool decodePoint(pb_istream_t* stream, const pb_field_t*, void** arg) {
  auto* out = static_cast<PointListArg*>(*arg);
  if (out == nullptr) {
    return false;
  }
  sl_link_PolygonPoint point = sl_link_PolygonPoint_init_zero;
  if (!pb_decode(stream, sl_link_PolygonPoint_fields, &point)) {
    return false;
  }
  geometry_msgs::Point ros_point;
  ros_point.x = point.x;
  ros_point.y = point.y;
  ros_point.z = 0.0;
  out->points.push_back(ros_point);
  return true;
}

bool encodeString(pb_ostream_t* stream, const pb_field_t* field, void* const* arg) {
  const auto* value = static_cast<const std::string*>(*arg);
  if (value == nullptr || value->empty()) {
    return true;
  }
  return pb_encode_tag_for_field(stream, field) &&
         pb_encode_string(stream,
                          reinterpret_cast<const pb_byte_t*>(value->data()),
                          value->size());
}

void bindEncode(pb_callback_t& cb, const std::string& value) {
  cb.funcs.encode = &encodeString;
  cb.arg = const_cast<std::string*>(&value);
}

bool encodeBytes(pb_ostream_t* stream, const pb_field_t* field, void* const* arg) {
  const auto* bytes = static_cast<const BytesArg*>(*arg);
  if (bytes == nullptr || bytes->value == nullptr || bytes->value->empty()) {
    return true;
  }
  return pb_encode_tag_for_field(stream, field) &&
         pb_encode_string(stream, bytes->value->data(), bytes->value->size());
}

void bindEncodeBytes(pb_callback_t& cb, BytesArg& bytes) {
  cb.funcs.encode = &encodeBytes;
  cb.arg = &bytes;
}

float originYawDeg(const nav_msgs::OccupancyGrid&) {
  return 0.0f;
}

RegionKind regionKindFromProto(sl_link_RegionType type, sl_link_MapEditOperation op) {
  if (op == sl_link_MapEditOperation_MAP_EDIT_OP_UPSERT_ERASE_REGION ||
      type == sl_link_RegionType_REGION_TYPE_ERASE) {
    return RegionKind::Erase;
  }
  if (op == sl_link_MapEditOperation_MAP_EDIT_OP_UPSERT_CROP_REGION ||
      type == sl_link_RegionType_REGION_TYPE_CROP) {
    return RegionKind::Crop;
  }
  if (op == sl_link_MapEditOperation_MAP_EDIT_OP_UPSERT_OBSTACLE_REGION ||
      type == sl_link_RegionType_REGION_TYPE_OBSTACLE) {
    return RegionKind::Obstacle;
  }
  return RegionKind::Work;
}

uint16_t readU16(const uint8_t* p) {
  return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

void writeU16(uint8_t* p, uint16_t v) {
  p[0] = static_cast<uint8_t>(v & 0xFF);
  p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
}

uint16_t crc16(const uint8_t* data, std::size_t len) {
  uint16_t crc = 0xFFFF;
  for (std::size_t i = 0; i < len; ++i) {
    crc ^= static_cast<uint16_t>(data[i]) << 8;
    for (int bit = 0; bit < 8; ++bit) {
      crc = (crc & 0x8000) ? static_cast<uint16_t>((crc << 1) ^ 0x1021) : static_cast<uint16_t>(crc << 1);
    }
  }
  return crc;
}

bool readExact(int fd, uint8_t* data, std::size_t len, const std::atomic<bool>& running) {
  std::size_t got = 0;
  while (got < len) {
    if (!running.load() || !ros::ok()) return false;
    pollfd ready{fd, POLLIN, 0};
    const int result = ::poll(&ready, 1, 200);
    if (result < 0 && errno == EINTR) continue;
    if (result < 0 || (ready.revents & (POLLERR | POLLNVAL))) return false;
    if (result == 0) continue;
    const ssize_t n = ::recv(fd, data + got, len - got, 0);
    if (n <= 0) {
      return false;
    }
    got += static_cast<std::size_t>(n);
  }
  return true;
}

template <typename T>
std::vector<uint8_t> encodeMessage(const pb_msgdesc_t* fields, T& msg) {
  std::vector<uint8_t> out(65535);
  pb_ostream_t stream = pb_ostream_from_buffer(out.data(), out.size());
  if (!pb_encode(&stream, fields, &msg)) {
    ROS_WARN_STREAM("SL-LinkA nanopb encode failed: " << PB_GET_ERROR(&stream));
    return {};
  }
  out.resize(stream.bytes_written);
  return out;
}

template <typename T>
bool decodeMessage(const std::vector<uint8_t>& payload, const pb_msgdesc_t* fields, T& msg) {
  pb_istream_t stream = pb_istream_from_buffer(payload.data(), payload.size());
  if (!pb_decode(&stream, fields, &msg)) {
    ROS_WARN_STREAM("SL-LinkA nanopb decode failed: " << PB_GET_ERROR(&stream));
    return false;
  }
  return true;
}

template <typename T>
std::vector<uint8_t> simpleResult(const pb_msgdesc_t* fields,
                                  T& response,
                                  sl_link_ResultCode result,
                                  const std::string& message) {
  response.result = result;
  bindEncode(response.message, message);
  return encodeMessage(fields, response);
}

}  // namespace

SlLinkServer::SlLinkServer(ros::NodeHandle& nh, SchedulerNode& scheduler)
    : scheduler_(scheduler) {
  nh.param<std::string>("sl_linka_host", host_, "0.0.0.0");
  nh.param<int>("sl_linka_port", port_, 8002);
  nh.param<bool>("rtsp_enabled", rtsp_enabled_, false);
  nh.param<std::string>("rtsp_url", rtsp_url_, "rtsp://127.0.0.1:8554/grinder");
  std::string device_code;
  nh.param<std::string>("device_code", device_code, "");
  const std::string placeholder = "{device_code}";
  std::size_t position = 0;
  while (!device_code.empty() &&
         (position = rtsp_url_.find(placeholder, position)) != std::string::npos) {
    rtsp_url_.replace(position, placeholder.size(), device_code);
    position += device_code.size();
  }
  nh.param<std::string>("rtsp_codec", rtsp_codec_, "h264");
  nh.param<int>("rtsp_width", rtsp_width_, 1280);
  nh.param<int>("rtsp_height", rtsp_height_, 720);
}

SlLinkServer::~SlLinkServer() {
  stop();
}

void SlLinkServer::start() {
  if (running_.exchange(true)) {
    return;
  }
  thread_ = std::thread(&SlLinkServer::run, this);
}

void SlLinkServer::stop() {
  if (!running_.exchange(false)) {
    return;
  }
  if (thread_.joinable()) {
    thread_.join();
  }
}

void SlLinkServer::run() {
  const int server_fd = ::socket(AF_INET, SOCK_STREAM, 0);
  if (server_fd < 0) {
    ROS_ERROR("SL-LinkA socket create failed");
    return;
  }

  int reuse = 1;
  ::setsockopt(server_fd, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_port = htons(static_cast<uint16_t>(port_));
  addr.sin_addr.s_addr = INADDR_ANY;
  if (host_ != "0.0.0.0") {
    ::inet_pton(AF_INET, host_.c_str(), &addr.sin_addr);
  }

  if (::bind(server_fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) {
    ROS_ERROR_STREAM("SL-LinkA bind failed on " << host_ << ":" << port_ << ": " << std::strerror(errno));
    ::close(server_fd);
    return;
  }
  if (::listen(server_fd, 4) != 0) {
    ROS_ERROR("SL-LinkA listen failed");
    ::close(server_fd);
    return;
  }

  ROS_INFO_STREAM("SL-LinkA C++ server listening on " << host_ << ":" << port_);
  while (running_ && ros::ok()) {
    pollfd ready{server_fd, POLLIN, 0};
    const int result = ::poll(&ready, 1, 200);
    if (result < 0 && errno == EINTR) continue;
    if (result < 0) break;
    if (result == 0) continue;
    if (!(ready.revents & POLLIN)) break;
    sockaddr_in client_addr{};
    socklen_t len = sizeof(client_addr);
    const int client_fd = ::accept(server_fd, reinterpret_cast<sockaddr*>(&client_addr), &len);
    if (client_fd < 0) {
      if (running_) {
        ROS_WARN("SL-LinkA accept failed");
      }
      continue;
    }
    timeval send_timeout{1, 0};
    ::setsockopt(client_fd, SOL_SOCKET, SO_SNDTIMEO, &send_timeout, sizeof(send_timeout));
    handleClient(client_fd);
    ::close(client_fd);
  }
  ::close(server_fd);
}

void SlLinkServer::handleClient(int client_fd) {
  ROS_INFO("SL-LinkA client connected");
  while (running_ && ros::ok()) {
    SlFrame frame;
    if (!readFrame(client_fd, frame)) {
      break;
    }

    uint16_t response_msg_id = sl_link_MessageId_MSG_ID_UNKNOWN;
    uint8_t response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
    std::vector<uint8_t> response = dispatch(frame, response_msg_id, response_comp_id);
    if (!response.empty() || response_msg_id != sl_link_MessageId_MSG_ID_UNKNOWN) {
      sendFrame(client_fd, response_msg_id, response_comp_id, frame.seq, response);
    }
  }
  ROS_INFO("SL-LinkA client disconnected");
}

bool SlLinkServer::readFrame(int client_fd, SlFrame& frame) {
  uint8_t b = 0;
  do {
    if (!readExact(client_fd, &b, 1, running_)) {
      return false;
    }
  } while (b != SL_STX1);

  if (!readExact(client_fd, &b, 1, running_) || b != SL_STX2) {
    return false;
  }

  std::array<uint8_t, SL_FRAME_HEADER_SIZE> header{};
  header[0] = SL_STX1;
  header[1] = SL_STX2;
  if (!readExact(client_fd, header.data() + 2, SL_FRAME_HEADER_SIZE - 2, running_)) {
    return false;
  }

  frame.version = header[2];
  frame.flags = header[3];
  frame.seq = readU16(&header[4]);
  frame.ack_seq = readU16(&header[6]);
  frame.src_id = header[8];
  frame.dst_id = header[9];
  frame.comp_id = header[10];
  frame.msg_id = readU16(&header[11]);
  const uint16_t payload_len = readU16(&header[13]);
  frame.payload.assign(payload_len, 0);
  if (payload_len > 0 && !readExact(client_fd, frame.payload.data(), payload_len, running_)) {
    return false;
  }

  uint8_t crc_buf[2] = {0, 0};
  uint8_t tail = 0;
  if (!readExact(client_fd, crc_buf, 2, running_) || !readExact(client_fd, &tail, 1, running_)) {
    return false;
  }
  if (tail != SL_TAIL) {
    ROS_WARN("SL-LinkA frame tail mismatch");
    return false;
  }

  std::vector<uint8_t> crc_data(header.begin(), header.end());
  crc_data.insert(crc_data.end(), frame.payload.begin(), frame.payload.end());
  const uint16_t expected = crc16(crc_data.data(), crc_data.size());
  const uint16_t actual = readU16(crc_buf);
  if (expected != actual) {
    ROS_WARN_STREAM("SL-LinkA frame CRC mismatch expected=" << expected << " actual=" << actual);
    return false;
  }

  ROS_INFO_STREAM("SL-LinkA RX command: msg_id=0x" << std::hex << frame.msg_id << std::dec
                  << " seq=" << frame.seq << " payload_len=" << frame.payload.size());
  return true;
}

bool SlLinkServer::sendFrame(int client_fd,
                             uint16_t msg_id,
                             uint8_t comp_id,
                             uint16_t ack_seq,
                             const std::vector<uint8_t>& payload) {
  static uint16_t seq = 1;
  std::vector<uint8_t> frame(SL_FRAME_HEADER_SIZE + payload.size() + 3, 0);
  frame[0] = SL_STX1;
  frame[1] = SL_STX2;
  frame[2] = SL_PROTOCOL_VERSION;
  frame[3] = 0;
  writeU16(&frame[4], seq++);
  writeU16(&frame[6], ack_seq);
  frame[8] = sl_link_DeviceId_DEVICE_LOWER;
  frame[9] = sl_link_DeviceId_DEVICE_APP;
  frame[10] = comp_id;
  writeU16(&frame[11], msg_id);
  writeU16(&frame[13], static_cast<uint16_t>(payload.size()));
  std::copy(payload.begin(), payload.end(), frame.begin() + SL_FRAME_HEADER_SIZE);
  const uint16_t crc = crc16(frame.data(), SL_FRAME_HEADER_SIZE + payload.size());
  writeU16(frame.data() + SL_FRAME_HEADER_SIZE + payload.size(), crc);
  frame.back() = SL_TAIL;

  const ssize_t sent = ::send(client_fd, frame.data(), frame.size(), MSG_NOSIGNAL);
  return sent == static_cast<ssize_t>(frame.size());
}

std::vector<uint8_t> SlLinkServer::dispatch(const SlFrame& frame,
                                            uint16_t& response_msg_id,
                                            uint8_t& response_comp_id) {
  const std::string ok = "ok";
  switch (frame.msg_id) {
    case sl_link_MessageId_MSG_ID_SETTINGS_READ_REQUEST: {
      response_msg_id = sl_link_MessageId_MSG_ID_SETTINGS_READ_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SETTINGS;
      sl_link_SettingsReadResponse res = sl_link_SettingsReadResponse_init_zero;
      res.result = sl_link_ResultCode_RESULT_SUCCESS;
      res.has_chassis = true;
      res.chassis.run_speed = 0.1f;
      res.has_map = true;
      res.map.default_path_spacing = 0.925f;
      res.map.inflation_radius = 0.06f;
      bindEncode(res.message, ok);
      return encodeMessage(sl_link_SettingsReadResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_SETTINGS_WRITE_REQUEST: {
      sl_link_SettingsWriteRequest req = sl_link_SettingsWriteRequest_init_zero;
      decodeMessage(frame.payload, sl_link_SettingsWriteRequest_fields, req);
      if (req.has_chassis && req.chassis.run_speed > 0.0f) {
        scheduler_.setManualSpeedLimit(req.chassis.run_speed);
      }
      response_msg_id = sl_link_MessageId_MSG_ID_SETTINGS_WRITE_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SETTINGS;
      sl_link_SettingsWriteResponse res = sl_link_SettingsWriteResponse_init_zero;
      res.has_chassis = req.has_chassis;
      res.chassis = req.chassis;
      return simpleResult(sl_link_SettingsWriteResponse_fields, res, sl_link_ResultCode_RESULT_SUCCESS, ok);
    }
    case sl_link_MessageId_MSG_ID_MAP_PREVIEW_REQUEST: {
      StringArg image_format;
      StringArg map_id;
      sl_link_MapPreviewRequest req = sl_link_MapPreviewRequest_init_zero;
      req.image_format.funcs.decode = &decodeString;
      req.image_format.arg = &image_format;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      decodeMessage(frame.payload, sl_link_MapPreviewRequest_fields, req);
      nav_msgs::OccupancyGrid map;
      const bool has_map = scheduler_.currentMap(map);
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_PREVIEW_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapPreviewResponse res = sl_link_MapPreviewResponse_init_zero;
      const std::string format = image_format.value.empty() ? "jpg" : image_format.value;
      std::vector<uint8_t> image;
      uint32_t preview_width = 0;
      uint32_t preview_height = 0;
      const bool image_ok = has_map && scheduler_.createMapPreview(format,
                                                                    req.max_edge == 0 ? 640 : req.max_edge,
                                                                    req.include_overlay,
                                                                    image,
                                                                    preview_width,
                                                                    preview_height);
      std::string message = has_map ? ok : std::string("map_not_ready");
      const std::string frame_id = "map";
      BytesArg image_arg{&image};
      res.result = image_ok ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED;
      res.map_version = scheduler_.mapVersion();
      if (has_map) {
        res.width = preview_width;
        res.height = preview_height;
        res.resolution = map.info.resolution;
        res.has_origin = true;
        res.origin.x = map.info.origin.position.x;
        res.origin.y = map.info.origin.position.y;
        res.origin.heading_deg = originYawDeg(map);
        res.preview_scale_x = map.info.width > 0 ? static_cast<float>(preview_width) / static_cast<float>(map.info.width) : 1.0f;
        res.preview_scale_y = map.info.height > 0 ? static_cast<float>(preview_height) / static_cast<float>(map.info.height) : 1.0f;
      }
      res.alignment_yaw_deg = 0.0f;
      res.app_rotation_deg = 0.0f;
      res.rotation_alignment_delta_deg = 0.0f;
      bindEncode(res.message, message);
      bindEncode(res.frame_id, frame_id);
      bindEncodeBytes(res.image_data, image_arg);
      return encodeMessage(sl_link_MapPreviewResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_MAP_REQUEST: {
      nav_msgs::OccupancyGrid map;
      const bool has_map = scheduler_.currentMap(map);
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_CHUNK;
      response_comp_id = sl_link_ComponentId_COMP_MEDIA;
      sl_link_MapChunk chunk = sl_link_MapChunk_init_zero;
      const std::string frame_id = "map";
      std::vector<uint8_t> data;
      if (has_map) {
        data.assign(reinterpret_cast<const uint8_t*>(map.data.data()),
                    reinterpret_cast<const uint8_t*>(map.data.data()) + map.data.size());
        chunk.encoding = sl_link_MapEncoding_MAP_ENCODING_OCCUPANCY_GRID;
        chunk.width = map.info.width;
        chunk.height = map.info.height;
        chunk.resolution = map.info.resolution;
        chunk.total_chunks = 1;
        chunk.chunk_index = 0;
        chunk.has_origin = true;
        chunk.origin.x = map.info.origin.position.x;
        chunk.origin.y = map.info.origin.position.y;
        chunk.origin.heading_deg = originYawDeg(map);
        chunk.preview_scale_x = 1.0f;
        chunk.preview_scale_y = 1.0f;
      }
      chunk.alignment_yaw_deg = 0.0f;
      chunk.app_rotation_deg = 0.0f;
      chunk.rotation_alignment_delta_deg = 0.0f;
      BytesArg data_arg{&data};
      bindEncodeBytes(chunk.data, data_arg);
      bindEncode(chunk.frame_id, frame_id);
      return encodeMessage(sl_link_MapChunk_fields, chunk);
    }
    case sl_link_MessageId_MSG_ID_CONTROL_COMMAND: {
      sl_link_ControlCommand req = sl_link_ControlCommand_init_zero;
      decodeMessage(frame.payload, sl_link_ControlCommand_fields, req);
      bool command_ok = true;
      if (req.which_command == sl_link_ControlCommand_manual_drive_tag) {
        command_ok = scheduler_.applyManualDrive(req.command.manual_drive.remote_x,
                                                  req.command.manual_drive.remote_y,
                                                  req.command.manual_drive.speed_ratio,
                                                  std::numeric_limits<double>::quiet_NaN());
      }
      response_msg_id = sl_link_MessageId_MSG_ID_CONTROL_COMMAND_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_CONTROL;
      sl_link_ControlCommandResponse res = sl_link_ControlCommandResponse_init_zero;
      return simpleResult(sl_link_ControlCommandResponse_fields,
                          res,
                          command_ok ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          command_ok ? ok : std::string("emergency_stop_active"));
    }
    case sl_link_MessageId_MSG_ID_TASK_COMMAND: {
      sl_link_TaskCommand req = sl_link_TaskCommand_init_zero;
      decodeMessage(frame.payload, sl_link_TaskCommand_fields, req);
      bool command_ok = true;
      if (req.command == sl_link_TaskCommandType_TASK_CMD_START) {
        command_ok = scheduler_.startTask();
      } else if (req.command == sl_link_TaskCommandType_TASK_CMD_PAUSE) {
        command_ok = scheduler_.pauseTask("app_pause");
      } else if (req.command == sl_link_TaskCommandType_TASK_CMD_STOP) {
        command_ok = scheduler_.stopTask("app_stop");
      }
      response_msg_id = sl_link_MessageId_MSG_ID_TASK_COMMAND_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_TaskCommandResponse res = sl_link_TaskCommandResponse_init_zero;
      return simpleResult(sl_link_TaskCommandResponse_fields,
                          res,
                          command_ok ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          command_ok ? ok : std::string("planned_path_empty"));
    }
    case sl_link_MessageId_MSG_ID_PATH_PLAN_REQUEST: {
      TaskConfig task;
      task.project_id = "legacy";
      task.task_id = "task";
      const bool planned = scheduler_.requestPlan(task);
      const PlannedPath path = scheduler_.latestPath();
      std::vector<uint8_t> preview;
      uint32_t preview_width = 0;
      uint32_t preview_height = 0;
      const std::string preview_format = "jpg";
      scheduler_.createPathPreview(preview_format, 640, true, preview, preview_width, preview_height);
      BytesArg preview_arg{&preview};
      response_msg_id = sl_link_MessageId_MSG_ID_PATH_PLAN_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_PathPlanResponse res = sl_link_PathPlanResponse_init_zero;
      res.result = planned ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED;
      res.planned = planned;
      res.path_version = path.version;
      res.path_point_count = static_cast<uint32_t>(path.points.size());
      res.map_version = scheduler_.mapVersion();
      res.width = preview_width;
      res.height = preview_height;
      nav_msgs::OccupancyGrid map;
      if (scheduler_.currentMap(map)) {
        res.resolution = map.info.resolution;
        res.has_origin = true;
        res.origin.x = map.info.origin.position.x;
        res.origin.y = map.info.origin.position.y;
        res.origin.heading_deg = 0.0f;
        res.preview_scale_x = map.info.width > 0
                                  ? static_cast<float>(preview_width) / static_cast<float>(map.info.width)
                                  : 1.0f;
        res.preview_scale_y = map.info.height > 0
                                  ? static_cast<float>(preview_height) / static_cast<float>(map.info.height)
                                  : 1.0f;
      }
      res.alignment_yaw_deg = 0.0f;
      res.app_rotation_deg = 0.0f;
      res.rotation_alignment_delta_deg = 0.0f;
      const std::string frame_id = "map";
      bindEncodeBytes(res.preview_image, preview_arg);
      bindEncode(res.preview_format, preview_format);
      bindEncode(res.frame_id, frame_id);
      bindEncode(res.message, path.points.empty() ? std::string("planning_failed") : ok);
      return encodeMessage(sl_link_PathPlanResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_MAP_SAVE_REQUEST: {
      StringArg map_id;
      sl_link_MapSaveRequest req = sl_link_MapSaveRequest_init_zero;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      decodeMessage(frame.payload, sl_link_MapSaveRequest_fields, req);
      const std::string saved_map_id = map_id.value.empty() ? "map_cpp" : map_id.value;
      const bool saved = scheduler_.saveMap("legacy", saved_map_id, saved_map_id);
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_SAVE_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapSaveResponse res = sl_link_MapSaveResponse_init_zero;
      bindEncode(res.map_id, map_id.value.empty() ? std::string("map_cpp") : map_id.value);
      return simpleResult(sl_link_MapSaveResponse_fields,
                          res,
                          saved ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          saved ? ok : std::string("map_not_ready"));
    }
    case sl_link_MessageId_MSG_ID_MAP_DELETE_REQUEST: {
      StringArg map_id;
      sl_link_MapDeleteRequest req = sl_link_MapDeleteRequest_init_zero;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      decodeMessage(frame.payload, sl_link_MapDeleteRequest_fields, req);
      const bool deleted = scheduler_.deleteMap("legacy", map_id.value);
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_DELETE_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapDeleteResponse res = sl_link_MapDeleteResponse_init_zero;
      res.deleted = deleted;
      bindEncode(res.map_id, map_id.value);
      return simpleResult(sl_link_MapDeleteResponse_fields,
                          res,
                          deleted ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          deleted ? ok : std::string("delete_failed"));
    }
    case sl_link_MessageId_MSG_ID_MAP_CATALOG_REQUEST: {
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_CATALOG_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapCatalogResponse res = sl_link_MapCatalogResponse_init_zero;
      res.result = sl_link_ResultCode_RESULT_SUCCESS;
      res.total_count = 0;
      bindEncode(res.message, ok);
      return encodeMessage(sl_link_MapCatalogResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_MAP_EDIT_COMMAND: {
      StringArg edit_id;
      StringArg region_name;
      StringArg region_id;
      StringArg region_inner_name;
      StringArg target_region_id;
      StringArg direction;
      StringArg map_id;
      PointListArg region_points;
      PointListArg polygon_points;
      sl_link_MapEditCommand req = sl_link_MapEditCommand_init_zero;
      req.edit_id.funcs.decode = &decodeString;
      req.edit_id.arg = &edit_id;
      req.region_name.funcs.decode = &decodeString;
      req.region_name.arg = &region_name;
      req.region.region_id.funcs.decode = &decodeString;
      req.region.region_id.arg = &region_id;
      req.region.name.funcs.decode = &decodeString;
      req.region.name.arg = &region_inner_name;
      req.region.points.funcs.decode = &decodePoint;
      req.region.points.arg = &region_points;
      req.region.global_direction.funcs.decode = &decodeString;
      req.region.global_direction.arg = &direction;
      req.polygon.funcs.decode = &decodePoint;
      req.polygon.arg = &polygon_points;
      req.target_region_id.funcs.decode = &decodeString;
      req.target_region_id.arg = &target_region_id;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      decodeMessage(frame.payload, sl_link_MapEditCommand_fields, req);

      bool applied = true;
      std::string message = ok;
      if (req.operation == sl_link_MapEditOperation_MAP_EDIT_OP_DELETE_REGION) {
        applied = scheduler_.deleteRegion("legacy", target_region_id.value.empty() ? region_id.value : target_region_id.value);
        if (!applied) {
          message = "region_not_found";
        }
      } else if (req.operation == sl_link_MapEditOperation_MAP_EDIT_OP_CLEAR_OVERLAY_PATCH) {
        applied = scheduler_.clearLiveMapCache("legacy");
      } else {
        Region region;
        region.project_id = "legacy";
        region.id = !region_id.value.empty() ? region_id.value : target_region_id.value;
        if (region.id.empty()) {
          region.id = edit_id.value.empty() ? "region_cpp" : edit_id.value;
        }
        region.name = !region_inner_name.value.empty() ? region_inner_name.value : region_name.value;
        if (region.name.empty()) {
          region.name = region.id;
        }
        region.map_id = map_id.value;
        region.kind = regionKindFromProto(req.region.region_type, req.operation);
        region.polygon = region_points.points.empty() ? polygon_points.points : region_points.points;
        region.order = static_cast<int>(req.region.priority);
        region.direction = direction.value == "y" ? "y" : "x";
        if (req.has_start_pose) {
          region.start_pose.x = req.start_pose.x;
          region.start_pose.y = req.start_pose.y;
          region.start_pose.theta = req.start_pose.heading_deg * 3.14159265358979323846 / 180.0;
        }
        if (req.has_end_pose) {
          region.end_pose.x = req.end_pose.x;
          region.end_pose.y = req.end_pose.y;
          region.end_pose.theta = req.end_pose.heading_deg * 3.14159265358979323846 / 180.0;
        }
        if (region.polygon.empty()) {
          applied = false;
          message = "empty_polygon";
        } else {
          scheduler_.upsertRegion(region);
        }
      }
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_EDIT_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapEditResponse res = sl_link_MapEditResponse_init_zero;
      res.map_version = scheduler_.mapVersion();
      return simpleResult(sl_link_MapEditResponse_fields,
                          res,
                          applied ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          message);
    }
    case sl_link_MessageId_MSG_ID_MAP_IMPORT_TO_RADAR_REQUEST: {
      StringArg map_id;
      sl_link_MapImportToRadarRequest req = sl_link_MapImportToRadarRequest_init_zero;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      decodeMessage(frame.payload, sl_link_MapImportToRadarRequest_fields, req);
      const bool imported = scheduler_.importMapToRadar("legacy", map_id.value);
      response_msg_id = sl_link_MessageId_MSG_ID_MAP_IMPORT_TO_RADAR_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_MapImportToRadarResponse res = sl_link_MapImportToRadarResponse_init_zero;
      res.imported = imported;
      bindEncode(res.map_id, map_id.value);
      return simpleResult(sl_link_MapImportToRadarResponse_fields,
                          res,
                          imported ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          imported ? ok : std::string("import_failed"));
    }
    case sl_link_MessageId_MSG_ID_LIVE_MAP_CACHE_CLEAR_REQUEST: {
      scheduler_.clearLiveMapCache("legacy");
      response_msg_id = sl_link_MessageId_MSG_ID_LIVE_MAP_CACHE_CLEAR_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_LiveMapCacheClearResponse res = sl_link_LiveMapCacheClearResponse_init_zero;
      return simpleResult(sl_link_LiveMapCacheClearResponse_fields, res, sl_link_ResultCode_RESULT_SUCCESS, ok);
    }
    case sl_link_MessageId_MSG_ID_RADAR_MAP_CACHE_CLEAR_REQUEST: {
      const bool cleared = scheduler_.clearRadarMapCache();
      response_msg_id = sl_link_MessageId_MSG_ID_RADAR_MAP_CACHE_CLEAR_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_RadarMapCacheClearResponse res = sl_link_RadarMapCacheClearResponse_init_zero;
      return simpleResult(sl_link_RadarMapCacheClearResponse_fields,
                          res,
                          cleared ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED,
                          cleared ? ok : std::string("radar_clear_failed"));
    }
    case sl_link_MessageId_MSG_ID_RADAR_SYSTEM_STATUS_REQUEST: {
      const RobotStatus status = scheduler_.currentStatus();
      response_msg_id = sl_link_MessageId_MSG_ID_RADAR_SYSTEM_STATUS_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_RadarSystemStatusResponse res =
          sl_link_RadarSystemStatusResponse_init_zero;
      res.result = sl_link_ResultCode_RESULT_SUCCESS;
      res.available = status.radar_system_status_available;
      res.timestamp_ns = status.stamp.isZero() ? ros::Time::now().toNSec()
                                               : status.stamp.toNSec();
      const std::string message = status.radar_system_status_available
          ? "lio_status_ready" : "lio_status_unavailable";
      bindEncode(res.message, message);
      bindEncode(res.status, status.radar_system_status);
      return encodeMessage(sl_link_RadarSystemStatusResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_RADAR_RELOCALIZATION_REQUEST: {
      const bool accepted = scheduler_.requestRadarRelocalization();
      response_msg_id = sl_link_MessageId_MSG_ID_RADAR_RELOCALIZATION_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_RadarRelocalizationResponse res =
          sl_link_RadarRelocalizationResponse_init_zero;
      res.result = accepted ? sl_link_ResultCode_RESULT_SUCCESS
                            : sl_link_ResultCode_RESULT_FAILED;
      res.accepted = accepted;
      const std::string message = accepted ? "localization_requested"
                                           : "localization_request_failed";
      const std::string status = accepted ? "localization_running"
                                          : "localization_failed";
      bindEncode(res.message, message);
      bindEncode(res.status, status);
      return encodeMessage(sl_link_RadarRelocalizationResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_RADAR_RELOCALIZATION_STATUS_REQUEST: {
      const RobotStatus status = scheduler_.currentStatus();
      response_msg_id = sl_link_MessageId_MSG_ID_RADAR_RELOCALIZATION_STATUS_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_RadarRelocalizationStatusResponse res =
          sl_link_RadarRelocalizationStatusResponse_init_zero;
      res.timestamp_ns = status.stamp.isZero() ? ros::Time::now().toNSec()
                                               : status.stamp.toNSec();
      bindEncode(res.raw_status, status.radar_localization_message);
      return encodeMessage(sl_link_RadarRelocalizationStatusResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_VIDEO_STREAM_INFO_REQUEST: {
      response_msg_id = sl_link_MessageId_MSG_ID_VIDEO_STREAM_INFO_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_VideoStreamInfoResponse res = sl_link_VideoStreamInfoResponse_init_zero;
      res.result = sl_link_ResultCode_RESULT_SUCCESS;
      res.online = rtsp_enabled_;
      res.width = static_cast<uint32_t>(std::max(0, rtsp_width_));
      res.height = static_cast<uint32_t>(std::max(0, rtsp_height_));
      res.utc_time = static_cast<uint32_t>(std::time(nullptr));
      bindEncode(res.message, ok);
      bindEncode(res.stream_url, rtsp_url_);
      bindEncode(res.codec, rtsp_codec_);
      return encodeMessage(sl_link_VideoStreamInfoResponse_fields, res);
    }
    case sl_link_MessageId_MSG_ID_TASK_RESULT_REQUEST: {
      StringArg map_id;
      StringArg task_id;
      sl_link_TaskResultRequest req = sl_link_TaskResultRequest_init_zero;
      req.map_id.funcs.decode = &decodeString;
      req.map_id.arg = &map_id;
      req.task_id.funcs.decode = &decodeString;
      req.task_id.arg = &task_id;
      decodeMessage(frame.payload, sl_link_TaskResultRequest_fields, req);

      const PlannedPath path = scheduler_.latestPath();
      std::vector<uint8_t> image;
      uint32_t image_width = 0;
      uint32_t image_height = 0;
      const std::string image_format = "jpg";
      const bool image_ok = scheduler_.createPathPreview(image_format, 640, true, image, image_width, image_height);
      BytesArg image_arg{&image};
      response_msg_id = sl_link_MessageId_MSG_ID_TASK_RESULT_RESPONSE;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      sl_link_TaskResultResponse res = sl_link_TaskResultResponse_init_zero;
      res.result = image_ok ? sl_link_ResultCode_RESULT_SUCCESS : sl_link_ResultCode_RESULT_FAILED;
      res.final_state = path.points.empty() ? sl_link_TaskState_TASK_STATE_IDLE : sl_link_TaskState_TASK_STATE_COMPLETED;
      res.all_completed = !path.points.empty();
      res.path_version = path.version;
      res.image_width = image_width;
      res.image_height = image_height;
      res.finished_at = static_cast<uint64_t>(std::time(nullptr));
      res.alignment_yaw_deg = 0.0f;
      res.app_rotation_deg = 0.0f;
      res.rotation_alignment_delta_deg = 0.0f;
      bindEncode(res.message, image_ok ? ok : std::string("task_result_image_not_ready"));
      bindEncode(res.map_id, map_id.value.empty() ? path.map_id : map_id.value);
      bindEncode(res.task_id, task_id.value.empty() ? path.task_id : task_id.value);
      bindEncode(res.stop_reason, path.points.empty() ? std::string("no_task_result") : std::string("completed"));
      bindEncode(res.image_format, image_format);
      bindEncodeBytes(res.image_data, image_arg);
      return encodeMessage(sl_link_TaskResultResponse_fields, res);
    }
    default:
      response_msg_id = sl_link_MessageId_MSG_ID_UNKNOWN;
      response_comp_id = sl_link_ComponentId_COMP_SCHEDULER;
      ROS_WARN_STREAM("SL-LinkA unsupported msg_id=0x" << std::hex << frame.msg_id << std::dec);
      return {};
  }
}

}  // namespace tile_scheduler_cpp

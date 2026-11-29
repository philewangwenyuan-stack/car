#include "tile_scheduler_cpp/log_rotation.hpp"
#include "tile_scheduler_cpp/modbus_tcp_client.hpp"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <iomanip>
#include <netdb.h>
#include <sstream>
#include <stdexcept>
#include <sys/select.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/time.h>
#include <unistd.h>
#include <utility>

namespace tile_scheduler_cpp {
namespace {

uint16_t readU16(const uint8_t* data) {
  return static_cast<uint16_t>((static_cast<uint16_t>(data[0]) << 8) | data[1]);
}

void appendU16(std::vector<uint8_t>& out, uint16_t value) {
  out.push_back(static_cast<uint8_t>((value >> 8) & 0xff));
  out.push_back(static_cast<uint8_t>(value & 0xff));
}

std::runtime_error socketError(const std::string& operation) {
  return std::runtime_error(operation + ": " + std::strerror(errno));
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

std::string frameHex(const std::vector<uint8_t>& frame) {
  std::ostringstream out;
  out << std::hex << std::setfill('0');
  for (std::size_t index = 0; index < frame.size(); ++index) {
    if (index != 0) {
      out << ' ';
    }
    out << std::setw(2) << static_cast<unsigned int>(frame[index]);
  }
  return out.str();
}

unsigned long long nowMilliseconds() {
  return static_cast<unsigned long long>(
      std::chrono::duration_cast<std::chrono::milliseconds>(
          std::chrono::system_clock::now().time_since_epoch()).count());
}

}  // namespace

ModbusTcpClient::ModbusTcpClient(std::string host,
                                 int port,
                                 uint8_t unit_id,
                                 int timeout_ms,
                                 bool raw_log_enabled,
                                 std::string raw_log_file)
    : host_(std::move(host)),
      port_(std::max(1, port)),
      unit_id_(unit_id),
      timeout_ms_(std::max(10, timeout_ms)),
      raw_log_enabled_(raw_log_enabled),
      raw_log_file_(std::move(raw_log_file)) {
  if (raw_log_enabled_ && !raw_log_file_.empty()) {
    ensureParentDirectories(raw_log_file_);
    // Existing traffic is retained across scheduler restarts.
  }
}

ModbusTcpClient::~ModbusTcpClient() {
  close();
}

bool ModbusTcpClient::connect() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (socket_fd_ >= 0) {
    return true;
  }

  addrinfo hints{};
  hints.ai_family = AF_UNSPEC;
  hints.ai_socktype = SOCK_STREAM;
  addrinfo* result = nullptr;
  const std::string port_text = std::to_string(port_);
  const int gai = ::getaddrinfo(host_.c_str(), port_text.c_str(), &hints, &result);
  if (gai != 0) {
    appendRawLog("CONNECT_ERROR", 0, {},
                 "host=" + host_ + " port=" + port_text + " dns=" + ::gai_strerror(gai));
    return false;
  }

  for (addrinfo* address = result; address != nullptr; address = address->ai_next) {
    const int fd = ::socket(address->ai_family, address->ai_socktype, address->ai_protocol);
    if (fd < 0) {
      continue;
    }
    const int original_flags = ::fcntl(fd, F_GETFL, 0);
    ::fcntl(fd, F_SETFL, original_flags | O_NONBLOCK);
    int rc = ::connect(fd, address->ai_addr, address->ai_addrlen);
    bool connection_ready = (rc == 0);
    if (!connection_ready && rc < 0 && errno == EINPROGRESS) {
      fd_set write_set;
      FD_ZERO(&write_set);
      FD_SET(fd, &write_set);
      timeval timeout{timeout_ms_ / 1000, (timeout_ms_ % 1000) * 1000};
      rc = ::select(fd + 1, nullptr, &write_set, nullptr, &timeout);
      if (rc > 0) {
        int error = 0;
        socklen_t error_size = sizeof(error);
        connection_ready = (::getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &error_size) == 0 && error == 0);
      }
    }
    if (connection_ready) {
      ::fcntl(fd, F_SETFL, original_flags);
      timeval io_timeout{timeout_ms_ / 1000, (timeout_ms_ % 1000) * 1000};
      ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &io_timeout, sizeof(io_timeout));
      ::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &io_timeout, sizeof(io_timeout));
      socket_fd_ = fd;
      break;
    }
    ::close(fd);
  }
  ::freeaddrinfo(result);
  if (socket_fd_ >= 0) {
    appendRawLog("CONNECT_OK", 0, {}, "host=" + host_ + " port=" + port_text);
  } else {
    appendRawLog("CONNECT_ERROR", 0, {},
                 "host=" + host_ + " port=" + port_text +
                     " timeout_ms=" + std::to_string(timeout_ms_));
  }
  return socket_fd_ >= 0;
}

void ModbusTcpClient::close() {
  std::lock_guard<std::mutex> lock(mutex_);
  closeUnlocked();
}

void ModbusTcpClient::closeUnlocked() {
  if (socket_fd_ >= 0) {
    ::shutdown(socket_fd_, SHUT_RDWR);
    ::close(socket_fd_);
    socket_fd_ = -1;
  }
}

bool ModbusTcpClient::connected() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return socket_fd_ >= 0;
}

void ModbusTcpClient::sendAll(const uint8_t* data, std::size_t size) {
  std::size_t sent = 0;
  while (sent < size) {
    const ssize_t rc = ::send(socket_fd_, data + sent, size - sent, MSG_NOSIGNAL);
    if (rc <= 0) {
      throw socketError("Modbus TCP send failed");
    }
    sent += static_cast<std::size_t>(rc);
  }
}

void ModbusTcpClient::receiveAll(uint8_t* data, std::size_t size) {
  std::size_t received = 0;
  while (received < size) {
    const ssize_t rc = ::recv(socket_fd_, data + received, size - received, 0);
    if (rc <= 0) {
      throw socketError("Modbus TCP receive failed");
    }
    received += static_cast<std::size_t>(rc);
  }
}

std::vector<uint8_t> ModbusTcpClient::transact(const std::vector<uint8_t>& pdu) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (socket_fd_ < 0) {
    throw std::runtime_error("Modbus TCP is not connected");
  }
  const uint16_t transaction = ++transaction_id_;
  std::vector<uint8_t> request;
  request.reserve(7 + pdu.size());
  appendU16(request, transaction);
  appendU16(request, 0);
  appendU16(request, static_cast<uint16_t>(pdu.size() + 1));
  request.push_back(unit_id_);
  request.insert(request.end(), pdu.begin(), pdu.end());

  try {
    appendRawLog("TX", transaction, request);
    sendAll(request.data(), request.size());
    uint8_t header[7]{};
    receiveAll(header, sizeof(header));
    const uint16_t response_transaction = readU16(header);
    const uint16_t protocol = readU16(header + 2);
    const uint16_t length = readU16(header + 4);
    if (length < 2) {
      appendRawLog("RX", transaction, std::vector<uint8_t>(header, header + sizeof(header)),
                   "invalid_mbap_length");
      throw std::runtime_error("Invalid Modbus TCP MBAP response");
    }
    std::vector<uint8_t> response(length - 1);
    receiveAll(response.data(), response.size());
    std::vector<uint8_t> response_frame(header, header + sizeof(header));
    response_frame.insert(response_frame.end(), response.begin(), response.end());
    appendRawLog("RX", transaction, response_frame);
    if (response_transaction != transaction || protocol != 0 || header[6] != unit_id_) {
      throw std::runtime_error("Invalid Modbus TCP MBAP response");
    }
    if (response.empty() || response[0] != pdu[0]) {
      if (!response.empty() && response[0] == static_cast<uint8_t>(pdu[0] | 0x80)) {
        throw std::runtime_error("Modbus exception code " +
                                 std::to_string(response.size() > 1 ? response[1] : 0));
      }
      throw std::runtime_error("Unexpected Modbus TCP function response");
    }
    return response;
  } catch (const std::exception& error) {
    appendRawLog("ERROR", transaction, {}, error.what());
    closeUnlocked();
    throw;
  } catch (...) {
    appendRawLog("ERROR", transaction, {}, "unknown_exception");
    closeUnlocked();
    throw;
  }
}

void ModbusTcpClient::appendRawLog(const std::string& direction,
                                   uint16_t transaction,
                                   const std::vector<uint8_t>& frame,
                                   const std::string& detail) const {
  if (!raw_log_enabled_ || raw_log_file_.empty()) {
    return;
  }
  rotateTrafficLog(raw_log_file_);
  std::ofstream output(raw_log_file_, std::ios::out | std::ios::app);
  if (!output) {
    return;
  }
  output << "timestamp_ms=" << nowMilliseconds()
         << " direction=" << direction
         << " transaction=" << transaction
         << " bytes=" << frame.size();
  if (!frame.empty()) {
    output << " hex=" << frameHex(frame);
  }
  if (!detail.empty()) {
    output << " detail=" << detail;
  }
  output << '\n';
}

std::vector<uint16_t> ModbusTcpClient::readHoldingRegisters(uint16_t address, uint16_t count) {
  if (count == 0 || count > 125) {
    throw std::invalid_argument("Modbus read register count must be 1..125");
  }
  std::vector<uint8_t> pdu{0x03};
  appendU16(pdu, address);
  appendU16(pdu, count);
  const std::vector<uint8_t> response = transact(pdu);
  if (response.size() != static_cast<std::size_t>(2 + count * 2) || response[1] != count * 2) {
    throw std::runtime_error("Invalid Modbus read response length");
  }
  std::vector<uint16_t> values;
  values.reserve(count);
  for (std::size_t offset = 2; offset < response.size(); offset += 2) {
    values.push_back(readU16(response.data() + offset));
  }
  return values;
}

void ModbusTcpClient::writeSingleRegister(uint16_t address, uint16_t value) {
  std::vector<uint8_t> pdu{0x06};
  appendU16(pdu, address);
  appendU16(pdu, value);
  const std::vector<uint8_t> response = transact(pdu);
  if (response.size() != 5 || readU16(response.data() + 1) != address ||
      readU16(response.data() + 3) != value) {
    throw std::runtime_error("Invalid Modbus single-write response");
  }
}

void ModbusTcpClient::writeMultipleRegisters(uint16_t address, const std::vector<uint16_t>& values) {
  if (values.empty() || values.size() > 123) {
    throw std::invalid_argument("Modbus write register count must be 1..123");
  }
  std::vector<uint8_t> pdu{0x10};
  appendU16(pdu, address);
  appendU16(pdu, static_cast<uint16_t>(values.size()));
  pdu.push_back(static_cast<uint8_t>(values.size() * 2));
  for (uint16_t value : values) {
    appendU16(pdu, value);
  }
  const std::vector<uint8_t> response = transact(pdu);
  if (response.size() != 5 || readU16(response.data() + 1) != address ||
      readU16(response.data() + 3) != values.size()) {
    throw std::runtime_error("Invalid Modbus multi-write response");
  }
}

}  // namespace tile_scheduler_cpp

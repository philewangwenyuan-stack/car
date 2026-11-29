#pragma once

#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

class ModbusTcpClient {
public:
  ModbusTcpClient(std::string host,
                  int port,
                  uint8_t unit_id,
                  int timeout_ms,
                  bool raw_log_enabled,
                  std::string raw_log_file);
  ~ModbusTcpClient();

  bool connect();
  void close();
  bool connected() const;

  std::vector<uint16_t> readHoldingRegisters(uint16_t address, uint16_t count);
  void writeSingleRegister(uint16_t address, uint16_t value);
  void writeMultipleRegisters(uint16_t address, const std::vector<uint16_t>& values);

private:
  std::vector<uint8_t> transact(const std::vector<uint8_t>& pdu);
  void sendAll(const uint8_t* data, std::size_t size);
  void receiveAll(uint8_t* data, std::size_t size);
  void closeUnlocked();
  void appendRawLog(const std::string& direction,
                    uint16_t transaction,
                    const std::vector<uint8_t>& frame,
                    const std::string& detail = "") const;

  std::string host_;
  int port_{502};
  uint8_t unit_id_{1};
  int timeout_ms_{200};
  int socket_fd_{-1};
  uint16_t transaction_id_{0};
  bool raw_log_enabled_{false};
  std::string raw_log_file_;
  mutable std::mutex mutex_;
};

}  // namespace tile_scheduler_cpp

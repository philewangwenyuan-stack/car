#pragma once

#include "tile_scheduler_cpp/file_management_client.hpp"

#include <geometry_msgs/Point.h>

#include <cerrno>
#include <cctype>
#include <cmath>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace tile_scheduler_cpp {
namespace scheduler_node_helpers {

inline std::string safeProjectPathSegment(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (unsigned char c : value) {
    out.push_back(std::isalnum(c) || c == '-' || c == '_' || c == '.'
                      ? static_cast<char>(c)
                      : '_');
  }
  return out.empty() ? "legacy" : out;
}

inline FileManagementResult localProjectResult(bool success,
                                                const std::string& message) {
  FileManagementResult result;
  result.success = success;
  result.http_status = success ? 200 : 0;
  result.message = message;
  return result;
}

inline bool writeBinaryFile(const std::string& path,
                            const std::vector<uint8_t>& data) {
  std::ofstream output(path, std::ios::binary | std::ios::trunc);
  if (!output) return false;
  output.write(reinterpret_cast<const char*>(data.data()),
               static_cast<std::streamsize>(data.size()));
  output.close();
  return output.good();
}

inline bool ensureDirectory(const std::string& path) {
  if (path.empty()) return false;
  std::string current;
  for (const char ch : path) {
    current.push_back(ch);
    if (ch == '/' && current.size() > 1U &&
        ::mkdir(current.c_str(), 0755) != 0 && errno != EEXIST) {
      return false;
    }
  }
  return ::mkdir(path.c_str(), 0755) == 0 || errno == EEXIST;
}

inline bool fileIsNonEmpty(const std::string& path) {
  struct stat info {};
  return ::stat(path.c_str(), &info) == 0 && S_ISREG(info.st_mode) &&
         info.st_size > 0;
}

inline std::string normalizedPlatformToken(std::string token) {
  const std::string bearer_prefix = "Bearer ";
  if (token.compare(0, bearer_prefix.size(), bearer_prefix) == 0) {
    token.erase(0, bearer_prefix.size());
  }
  while (!token.empty() &&
         std::isspace(static_cast<unsigned char>(token.front()))) {
    token.erase(token.begin());
  }
  while (!token.empty() &&
         std::isspace(static_cast<unsigned char>(token.back()))) {
    token.pop_back();
  }
  return token;
}

inline bool writePrivateFileAtomically(const std::string& path,
                                       const std::string& contents,
                                       std::string& error) {
  const std::string temporary = path + ".tmp";
  const int fd = ::open(temporary.c_str(), O_WRONLY | O_CREAT | O_TRUNC,
                        S_IRUSR | S_IWUSR);
  if (fd < 0) {
    error = std::string("failed to open token file: ") + std::strerror(errno);
    return false;
  }

  std::size_t offset = 0;
  while (offset < contents.size()) {
    const ssize_t written =
        ::write(fd, contents.data() + offset, contents.size() - offset);
    if (written > 0) {
      offset += static_cast<std::size_t>(written);
      continue;
    }
    if (written < 0 && errno == EINTR) continue;
    error = std::string("failed to write token file: ") + std::strerror(errno);
    ::close(fd);
    ::unlink(temporary.c_str());
    return false;
  }

  if (::fsync(fd) != 0) {
    error = std::string("failed to sync token file: ") + std::strerror(errno);
    ::close(fd);
    ::unlink(temporary.c_str());
    return false;
  }
  if (::close(fd) != 0) {
    error = std::string("failed to close token file: ") + std::strerror(errno);
    ::unlink(temporary.c_str());
    return false;
  }
  if (::rename(temporary.c_str(), path.c_str()) != 0) {
    error = std::string("failed to replace token file: ") + std::strerror(errno);
    ::unlink(temporary.c_str());
    return false;
  }
  if (::chmod(path.c_str(), S_IRUSR | S_IWUSR) != 0) {
    error = std::string("failed to secure token file: ") + std::strerror(errno);
    return false;
  }
  return true;
}

inline bool pointOnSegment(double x,
                           double y,
                           const geometry_msgs::Point& start,
                           const geometry_msgs::Point& end) {
  const double cross = (x - start.x) * (end.y - start.y) -
                       (y - start.y) * (end.x - start.x);
  if (std::abs(cross) > 1e-8) return false;
  const double dot = (x - start.x) * (x - end.x) +
                     (y - start.y) * (y - end.y);
  return dot <= 1e-8;
}

inline bool pointInPolygon(double x,
                           double y,
                           const std::vector<geometry_msgs::Point>& polygon) {
  if (polygon.size() < 3U) return false;
  bool inside = false;
  for (std::size_t i = 0, previous = polygon.size() - 1U;
       i < polygon.size(); previous = i++) {
    const auto& current = polygon[i];
    const auto& prior = polygon[previous];
    if (pointOnSegment(x, y, prior, current)) return true;
    const bool crosses = (current.y > y) != (prior.y > y);
    if (crosses) {
      const double intersection_x =
          (prior.x - current.x) * (y - current.y) /
              (prior.y - current.y) +
          current.x;
      if (x < intersection_x) inside = !inside;
    }
  }
  return inside;
}

}  // namespace scheduler_node_helpers
}  // namespace tile_scheduler_cpp

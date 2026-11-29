#pragma once

#include <ros/ros.h>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <string>
#include <sys/stat.h>

namespace tile_scheduler_cpp {
// Each protocol file has one serialized writer. Rename before the next append.
inline void rotateTrafficLog(const std::string& path) {
  struct stat info;
  if (::stat(path.c_str(), &info) != 0 || info.st_size < 20 * 1024 * 1024) return;
  for (int i = 5; i > 0; --i) {
    const std::string source = i == 1 ? path : path + "." + std::to_string(i - 1);
    const std::string dest = path + "." + std::to_string(i);
    if (std::rename(source.c_str(), dest.c_str()) != 0 && errno != ENOENT) {
      ROS_WARN_STREAM_THROTTLE(30, "Could not rotate " << source << ": " << std::strerror(errno));
      return;
    }
  }
}
}  // namespace tile_scheduler_cpp

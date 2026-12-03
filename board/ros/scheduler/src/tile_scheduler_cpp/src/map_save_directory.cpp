#include "tile_scheduler_cpp/map_save_directory.hpp"

#include <boost/filesystem.hpp>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <linux/fs.h>
#include <sys/syscall.h>
#include <unistd.h>

namespace tile_scheduler_cpp {
namespace {
namespace fs = boost::filesystem;

bool syncPath(const fs::path& path, bool directory) {
  const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | (directory ? O_DIRECTORY : 0));
  if (fd < 0) return false;
  const bool ok = ::fsync(fd) == 0;
  ::close(fd);
  return ok;
}

bool swapDirectories(const std::string& first, const std::string& second) {
  return ::syscall(SYS_renameat2, AT_FDCWD, first.c_str(), AT_FDCWD, second.c_str(), RENAME_EXCHANGE) == 0;
}
}  // namespace

MapSaveDirectory::MapSaveDirectory(const std::string& state_root, const std::string& destination)
    : root_(state_root + "/map_save_history"), destination_(destination) {}

MapSaveDirectory::~MapSaveDirectory() {
  if (temporary_.empty() || (published_ && replacing_)) return;
  boost::system::error_code ignored;
  fs::remove_all(temporary_, ignored);
}

bool MapSaveDirectory::prepare(const std::string& map_name) {
  try {
    root_ = fs::absolute(root_).lexically_normal().string();
    destination_ = fs::absolute(destination_).lexically_normal().string();
    fs::create_directories(root_);
    fs::create_directories(fs::path(destination_).parent_path());
    std::string pattern = root_ + "/save-XXXXXX";
    if (!::mkdtemp(&pattern[0])) {
      error_ = std::strerror(errno);
      return false;
    }
    temporary_ = pattern;
    staged_ = temporary_ + "/snapshot";
    fs::create_directory(staged_);
    replacing_ = fs::exists(fs::symlink_status(destination_));
    if (!replacing_) return true;
    if (!fs::is_directory(fs::symlink_status(destination_))) {
      error_ = "existing map path is not a directory";
      return false;
    }
    for (fs::recursive_directory_iterator it(destination_), end; it != end; ++it) {
      const auto relative = it->path().string().substr(destination_.size() + 1);
      if (relative == "loc_" + map_name + ".pcd" || relative == "plan_" + map_name + ".pcd" ||
          relative == "raw_grid/map.pgm" || relative == "raw_grid/map.yaml" ||
          relative == "map_metadata.json" || relative == "map_metadata.json.tmp" ||
          relative == "preview_raw.jpg" ||
          relative == "preview_overlay.jpg" || relative == "preview_thumbnail.jpg") {
        if (fs::is_directory(it->symlink_status())) it.no_push();
        continue;
      }
      const auto target = fs::path(staged_) / relative;
      const auto type = it->symlink_status();
      if (relative == "raw_grid" && !fs::is_directory(type)) {
        error_ = "saved raw_grid path is not a directory";
        return false;
      }
      if (fs::is_directory(type)) fs::create_directory(target);
      else if (fs::is_symlink(type)) fs::copy_symlink(it->path(), target);
      else if (fs::is_regular_file(type)) fs::copy_file(it->path(), target);
      else {
        error_ = "unsupported file type in saved map: " + relative;
        return false;
      }
    }
    return true;
  } catch (const fs::filesystem_error& issue) {
    error_ = issue.what();
    return false;
  }
}

bool MapSaveDirectory::publish() {
  try {
    for (fs::recursive_directory_iterator it(staged_), end; it != end; ++it) {
      const auto type = it->symlink_status();
      if ((fs::is_regular_file(type) || fs::is_directory(type)) &&
          !syncPath(it->path(), fs::is_directory(type))) {
        error_ = "cannot synchronize staged map asset: " + it->path().string();
        return false;
      }
    }
    if (!syncPath(staged_, true) || !syncPath(temporary_, true) || !syncPath(root_, true)) {
      error_ = "cannot synchronize staged map directories";
      return false;
    }
  } catch (const fs::filesystem_error& issue) {
    error_ = issue.what();
    return false;
  }
  const bool moved = replacing_ ? swapDirectories(staged_, destination_)
                                : ::rename(staged_.c_str(), destination_.c_str()) == 0;
  if (!moved) {
    error_ = std::strerror(errno);
    return false;
  }
  published_ = true;
  if (!syncPath(fs::path(destination_).parent_path(), true) || !syncPath(temporary_, true)) {
    error_ = "cannot synchronize published map directories";
    rollback();
    return false;
  }
  return true;
}

bool MapSaveDirectory::rollback() {
  if (!published_) return true;
  const bool restored = replacing_ ? swapDirectories(staged_, destination_)
                                   : ::rename(destination_.c_str(), staged_.c_str()) == 0;
  if (restored) {
    published_ = false;
    syncPath(fs::path(destination_).parent_path(), true);
    syncPath(temporary_, true);
  }
  return restored;
}

}  // namespace tile_scheduler_cpp

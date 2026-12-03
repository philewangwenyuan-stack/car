#include "tile_scheduler_cpp/map_save_directory.hpp"

#include <boost/filesystem.hpp>
#include <boost/property_tree/json_parser.hpp>
#include <cerrno>
#include <cctype>
#include <cmath>
#include <array>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <iomanip>
#include <linux/fs.h>
#include <opencv2/imgcodecs.hpp>
#include <openssl/evp.h>
#include <map>
#include <memory>
#include <regex>
#include <sstream>
#include <sys/syscall.h>
#include <unistd.h>
#include <vector>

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

const char* const kOptionalAssets[] = {"map_metadata.json", "preview_raw.jpg",
                                      "preview_overlay.jpg", "preview_thumbnail.jpg"};

std::array<std::string, 3> requiredAssets(const std::string& name) {
  return {{"loc_" + name + ".pcd", "raw_grid/map.yaml", "raw_grid/map.pgm"}};
}

std::string sha256(const fs::path& path) {
  std::ifstream input(path.string(), std::ios::binary);
  std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> context(EVP_MD_CTX_new(), EVP_MD_CTX_free);
  if (!input || !context || EVP_DigestInit_ex(context.get(), EVP_sha256(), nullptr) != 1) return {};
  std::array<char, 65536> buffer;
  while (input) {
    input.read(buffer.data(), buffer.size());
    if (EVP_DigestUpdate(context.get(), buffer.data(), input.gcount()) != 1) return {};
  }
  if (!input.eof() || input.bad()) return {};
  unsigned char digest[EVP_MAX_MD_SIZE];
  unsigned int length = 0;
  if (EVP_DigestFinal_ex(context.get(), digest, &length) != 1) return {};
  std::ostringstream hex;
  hex << std::hex << std::setfill('0');
  for (unsigned int i = 0; i < length; ++i) hex << std::setw(2) << static_cast<unsigned int>(digest[i]);
  return hex.str();
}

bool bundleHashes(const fs::path& directory, const std::string& name,
                  std::map<std::string, std::string>& hashes, std::string& error) {
  const auto required = requiredAssets(name);
  std::vector<std::string> assets(required.begin(), required.end());
  for (const auto* asset : kOptionalAssets) {
    if (fs::exists(directory / asset)) assets.emplace_back(asset);
  }
  for (const auto& asset : assets) {
    const auto path = directory / asset;
    if (!fs::is_regular_file(fs::symlink_status(path)) || fs::file_size(path) == 0 ||
        (hashes[asset] = sha256(path)).empty()) {
      error = "missing or unreadable map asset " + asset;
      return false;
    }
  }
  return true;
}
}  // namespace

MapSaveDirectory::MapSaveDirectory(const std::string& state_root, const std::string& destination)
    : root_(state_root + "/map_save_history"), destination_(destination) {}

MapSaveDirectory::~MapSaveDirectory() {
  if (temporary_.empty() || (published_ && replacing_)) return;
  boost::system::error_code ignored;
  fs::remove_all(temporary_, ignored);
}

bool MapSaveDirectory::prepare(const std::string& map_name, bool preserve_auxiliary) {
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
    if (!preserve_auxiliary) return true;
    for (fs::recursive_directory_iterator it(destination_), end; it != end; ++it) {
      const auto relative = it->path().string().substr(destination_.size() + 1);
      if (relative == "loc_" + map_name + ".pcd" || relative == "plan_" + map_name + ".pcd" ||
          relative == "raw_grid/map.pgm" || relative == "raw_grid/map.yaml" ||
          relative == "map_metadata.json" || relative == "map_metadata.json.tmp" ||
          relative == "map_bundle.json" ||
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

bool validateDownloadedMap(const std::string& directory, const std::string& map_name,
                           std::string& error) {
  try {
    for (const auto& asset : requiredAssets(map_name)) {
      const auto path = fs::path(directory) / asset;
      if (!fs::is_regular_file(fs::symlink_status(path)) || fs::file_size(path) == 0) {
        error = "map bundle is missing " + asset;
        return false;
      }
    }
    if (cv::imread(directory + "/raw_grid/map.pgm", cv::IMREAD_GRAYSCALE).empty()) {
      error = "map PGM cannot be decoded";
      return false;
    }
    std::ifstream yaml(directory + "/raw_grid/map.yaml");
    const std::regex number("[-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?");
    bool has_resolution = false;
    for (std::string line; std::getline(yaml, line);) {
      if (line.find("resolution:") == 0U) {
        std::smatch value;
        if (!std::regex_search(line, value, number) || !(std::stod(value.str()) > 0.0)) {
          error = "invalid map grid resolution";
          return false;
        }
        has_resolution = true;
      } else if (line.find("origin:") == 0U) {
        for (std::sregex_iterator it(line.begin(), line.end(), number), end; it != end; ++it) {
          if (!std::isfinite(std::stod(it->str()))) {
            error = "invalid map grid origin";
            return false;
          }
        }
      }
    }
    if (!has_resolution || yaml.bad()) {
      error = "map grid YAML has no readable resolution";
      return false;
    }
    for (const auto* asset : {"preview_raw.jpg", "preview_overlay.jpg", "preview_thumbnail.jpg"}) {
      const auto path = fs::path(directory) / asset;
      if (fs::exists(path) && (!fs::is_regular_file(fs::symlink_status(path)) || fs::file_size(path) == 0)) {
        error = std::string("invalid map preview ") + asset;
        return false;
      }
    }
    const auto metadata = fs::path(directory) / "map_metadata.json";
    if (fs::exists(metadata)) {
      boost::property_tree::ptree contents;
      boost::property_tree::read_json(metadata.string(), contents);
      auto id = contents.get<std::string>("mapId", "");
      for (char& ch : id) {
        const auto value = static_cast<unsigned char>(ch);
        if (!std::isalnum(value) && ch != '-' && ch != '_' && ch != '.') ch = '_';
      }
      if (id != map_name) {
        error = "map metadata identifies another map";
        return false;
      }
    }
    const auto manifest = fs::path(directory) / "map_bundle.json";
    if (fs::exists(manifest)) {
      boost::property_tree::ptree bundle;
      boost::property_tree::read_json(manifest.string(), bundle);
      std::map<std::string, std::string> expected, actual;
      if (bundle.get<std::string>("mapId", "") != map_name) {
        error = "map checksum manifest identifies another map";
        return false;
      }
      for (const auto& item : bundle.get_child("files")) {
        if (!expected.emplace(item.second.get<std::string>("path"),
                              item.second.get<std::string>("sha256")).second) {
          error = "duplicate asset in map checksum manifest";
          return false;
        }
      }
      if (!bundleHashes(directory, map_name, actual, error)) return false;
      if (actual != expected) {
        error = "map files do not match the published version";
        return false;
      }
    }
  } catch (const std::exception& issue) {
    error = issue.what();
    return false;
  }
  return true;
}

bool buildMapBundleManifest(const std::string& directory, const std::string& map_name,
                            std::string& manifest, std::string& error) {
  try {
    std::map<std::string, std::string> hashes;
    if (!bundleHashes(directory, map_name, hashes, error)) return false;
    boost::property_tree::ptree bundle, files;
    bundle.put("mapId", map_name);
    for (const auto& hash : hashes) {
      boost::property_tree::ptree item;
      item.put("path", hash.first);
      item.put("sha256", hash.second);
      files.push_back(std::make_pair("", std::move(item)));
    }
    bundle.add_child("files", files);
    std::ostringstream output;
    boost::property_tree::write_json(output, bundle, false);
    manifest = output.str();
    return true;
  } catch (const std::exception& issue) {
    error = issue.what();
    return false;
  }
}

}  // namespace tile_scheduler_cpp

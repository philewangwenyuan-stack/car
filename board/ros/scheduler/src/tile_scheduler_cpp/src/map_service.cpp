#include "tile_scheduler_cpp/map_service.hpp"
#include "tile_scheduler_cpp/map_save_directory.hpp"

#include <boost/filesystem.hpp>
#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <dirent.h>
#include <fstream>
#include <iomanip>
#include <iterator>
#include <cmath>
#include <chrono>
#include <regex>
#include <sstream>
#include <sys/stat.h>
#include <sys/types.h>

#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

namespace tile_scheduler_cpp {

namespace {

uint64_t nowMs() {
  return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::system_clock::now().time_since_epoch()).count());
}

std::string objectKey(const std::string& project_id, const std::string& object_id) {
  return project_id + "\x1f" + object_id;
}

std::string safePathSegment(const std::string& value) {
  std::string out;
  out.reserve(value.size());
  for (unsigned char c : value) {
    out.push_back(std::isalnum(c) || c == '-' || c == '_' || c == '.' ? static_cast<char>(c) : '_');
  }
  return out.empty() ? "legacy" : out;
}

bool ensureDir(const std::string& path) {
  if (path.empty()) {
    return false;
  }
  std::string current;
  for (char ch : path) {
    current.push_back(ch);
    if (ch == '/') {
      mkdir(current.c_str(), 0755);
    }
  }
  return mkdir(path.c_str(), 0755) == 0 || errno == EEXIST;
}

std::vector<uint8_t> readBinaryFile(const std::string& path) {
  std::ifstream input(path, std::ios::binary);
  if (!input) return {};
  return std::vector<uint8_t>(std::istreambuf_iterator<char>(input),
                              std::istreambuf_iterator<char>());
}

bool removeTree(const std::string& path) {
  struct stat info{};
  if (::lstat(path.c_str(), &info) != 0) return errno == ENOENT;
  if (!S_ISDIR(info.st_mode) || S_ISLNK(info.st_mode)) return ::remove(path.c_str()) == 0;
  DIR* directory = ::opendir(path.c_str());
  if (directory == nullptr) return false;
  bool ok = true;
  while (dirent* entry = ::readdir(directory)) {
    const std::string name(entry->d_name);
    if (name == "." || name == "..") continue;
    ok = removeTree(path + "/" + name) && ok;
  }
  ::closedir(directory);
  return ok && ::rmdir(path.c_str()) == 0;
}

uint8_t occupancyToPgm(int8_t value) {
  if (value < 0) {
    return 205;
  }
  if (value >= 65) {
    return 0;
  }
  return 254;
}

cv::Point worldToImage(const nav_msgs::OccupancyGrid& map, double x, double y) {
  const double res = std::max(1e-6, static_cast<double>(map.info.resolution));
  const int col = static_cast<int>(std::round((x - map.info.origin.position.x) / res));
  const int row_map = static_cast<int>(std::round((y - map.info.origin.position.y) / res));
  const int row_img = static_cast<int>(map.info.height) - 1 - row_map;
  return cv::Point(col, row_img);
}

std::vector<cv::Point> polygonToImage(const nav_msgs::OccupancyGrid& map,
                                      const std::vector<geometry_msgs::Point>& polygon) {
  std::vector<cv::Point> out;
  out.reserve(polygon.size());
  for (const auto& point : polygon) {
    out.push_back(worldToImage(map, point.x, point.y));
  }
  return out;
}

cv::Mat mapToBgrImage(const nav_msgs::OccupancyGrid& map) {
  cv::Mat image(static_cast<int>(map.info.height), static_cast<int>(map.info.width), CV_8UC3);
  for (uint32_t y = 0; y < map.info.height; ++y) {
    const int row_img = static_cast<int>(map.info.height - 1 - y);
    for (uint32_t x = 0; x < map.info.width; ++x) {
      const auto idx = static_cast<std::size_t>(y) * map.info.width + x;
      const uint8_t gray = occupancyToPgm(map.data.at(idx));
      image.at<cv::Vec3b>(row_img, static_cast<int>(x)) = cv::Vec3b(gray, gray, gray);
    }
  }
  return image;
}

void drawRegion(cv::Mat& image,
                const nav_msgs::OccupancyGrid& map,
                const Region& region,
                const cv::Scalar& color,
                int thickness) {
  const auto points = polygonToImage(map, region.polygon);
  if (points.size() >= 2) {
    const bool closed = points.size() >= 3;
    cv::polylines(image, points, closed, color, thickness, cv::LINE_AA);
  }
  if (region.start_pose.x != 0.0 || region.start_pose.y != 0.0) {
    cv::circle(image, worldToImage(map, region.start_pose.x, region.start_pose.y), 4, cv::Scalar(0, 210, 0), -1, cv::LINE_AA);
  }
  if (region.end_pose.x != 0.0 || region.end_pose.y != 0.0) {
    cv::circle(image, worldToImage(map, region.end_pose.x, region.end_pose.y), 4, cv::Scalar(0, 165, 255), -1, cv::LINE_AA);
  }
}

void drawOneWayRegion(cv::Mat& image,
                      const nav_msgs::OccupancyGrid& map,
                      const Region& region) {
  const auto points = polygonToImage(map, region.polygon);
  if (points.size() >= 3) {
    cv::Mat overlay = image.clone();
    cv::fillPoly(overlay, std::vector<std::vector<cv::Point>>{points}, cv::Scalar(255, 190, 80), cv::LINE_AA);
    cv::addWeighted(overlay, 0.22, image, 0.78, 0.0, image);
    cv::polylines(image, points, true, cv::Scalar(255, 120, 0), 2, cv::LINE_AA);
  }
  if (region.polygon.empty()) return;
  double center_x = 0.0;
  double center_y = 0.0;
  for (const auto& point : region.polygon) {
    center_x += point.x;
    center_y += point.y;
  }
  center_x /= static_cast<double>(region.polygon.size());
  center_y /= static_cast<double>(region.polygon.size());
  const double radians = region.one_way_heading_deg * 3.14159265358979323846 / 180.0;
  const double arrow_length_m = 1.0;
  const cv::Point from = worldToImage(map,
                                      center_x - std::cos(radians) * arrow_length_m * 0.5,
                                      center_y - std::sin(radians) * arrow_length_m * 0.5);
  const cv::Point to = worldToImage(map,
                                    center_x + std::cos(radians) * arrow_length_m * 0.5,
                                    center_y + std::sin(radians) * arrow_length_m * 0.5);
  cv::arrowedLine(image, from, to, cv::Scalar(255, 80, 0), 3, cv::LINE_AA, 0, 0.25);
}

void drawSlowdownRegion(cv::Mat& image,
                        const nav_msgs::OccupancyGrid& map,
                        const Region& region) {
  const auto points = polygonToImage(map, region.polygon);
  if (points.size() < 3) return;
  cv::Mat overlay = image.clone();
  cv::fillPoly(overlay, std::vector<std::vector<cv::Point>>{points}, cv::Scalar(0, 210, 255), cv::LINE_AA);
  cv::addWeighted(overlay, 0.20, image, 0.80, 0.0, image);
  cv::polylines(image, points, true, cv::Scalar(0, 170, 230), 2, cv::LINE_AA);

  cv::Mat polygon_mask(image.rows, image.cols, CV_8UC1, cv::Scalar(0));
  cv::fillPoly(polygon_mask, std::vector<std::vector<cv::Point>>{points}, cv::Scalar(255), cv::LINE_8);
  cv::Mat hatch_mask(image.rows, image.cols, CV_8UC1, cv::Scalar(0));
  const cv::Rect bounds = cv::boundingRect(points) & cv::Rect(0, 0, image.cols, image.rows);
  for (int x = bounds.x - bounds.height; x < bounds.x + bounds.width; x += 12) {
    cv::line(hatch_mask,
             cv::Point(x, bounds.y + bounds.height),
             cv::Point(x + bounds.height, bounds.y),
             cv::Scalar(255), 1, cv::LINE_AA);
  }
  cv::bitwise_and(hatch_mask, polygon_mask, hatch_mask);
  image.setTo(cv::Scalar(0, 180, 255), hatch_mask);
}

void drawTaskPoint(cv::Mat& image,
                   const nav_msgs::OccupancyGrid& map,
                   const TaskPoint& point) {
  if (!point.enabled) return;

  cv::Scalar color;
  std::string marker;
  if (point.type == "loading") {
    color = cv::Scalar(40, 180, 40);
    marker = "L";
  } else if (point.type == "unloading") {
    color = cv::Scalar(0, 140, 255);
    marker = "U";
  } else if (point.type == "parking") {
    color = cv::Scalar(255, 110, 30);
    marker = "P";
  } else {
    return;
  }

  const cv::Point center = worldToImage(map, point.pose.x, point.pose.y);
  if (center.x < 0 || center.x >= image.cols || center.y < 0 || center.y >= image.rows) {
    return;
  }

  cv::circle(image, center, 8, cv::Scalar(255, 255, 255), -1, cv::LINE_AA);
  cv::circle(image, center, 6, color, -1, cv::LINE_AA);
  int baseline = 0;
  const double font_scale = 0.38;
  const cv::Size text_size =
      cv::getTextSize(marker, cv::FONT_HERSHEY_SIMPLEX, font_scale, 1, &baseline);
  const cv::Point text_origin(center.x - text_size.width / 2,
                              center.y + text_size.height / 2);
  cv::putText(image, marker, text_origin, cv::FONT_HERSHEY_SIMPLEX, font_scale,
              cv::Scalar(255, 255, 255), 1, cv::LINE_AA);
}

std::string regionKindName(RegionKind kind) {
  switch (kind) {
    case RegionKind::Work: return "work";
    case RegionKind::Obstacle: return "obstacle";
    case RegionKind::Erase: return "erase";
    case RegionKind::Crop: return "crop";
    case RegionKind::Slowdown: return "slowdown";
    case RegionKind::OneWay: return "oneWay";
  }
  return "work";
}

RegionKind regionKindFromName(const std::string& name) {
  if (name == "obstacle") return RegionKind::Obstacle;
  if (name == "erase") return RegionKind::Erase;
  if (name == "crop") return RegionKind::Crop;
  if (name == "slowdown") return RegionKind::Slowdown;
  if (name == "oneWay") return RegionKind::OneWay;
  return RegionKind::Work;
}

std::string normalizedImageFormat(std::string format) {
  std::transform(format.begin(), format.end(), format.begin(), [](unsigned char c) {
    return static_cast<char>(std::tolower(c));
  });
  if (format == "png") {
    return ".png";
  }
  return ".jpg";
}

bool encodeImage(const cv::Mat& image, const std::string& format, std::vector<uint8_t>& encoded) {
  std::vector<int> params;
  const std::string ext = normalizedImageFormat(format);
  if (ext == ".jpg") {
    params = {cv::IMWRITE_JPEG_QUALITY, 85};
  }
  return cv::imencode(ext, image, encoded, params);
}

}  // namespace

MapService::MapService(ros::NodeHandle& nh) {
  nh.param<std::string>("persist_state_dir", persist_state_dir_, "temp/tile_scheduler_state");
  loadRegions();
  loadMapRegistry();
}

void MapService::setRawMap(const nav_msgs::OccupancyGrid& map) {
  std::lock_guard<std::mutex> lock(mutex_);
  raw_map_ = map;
  // TileCarrier uses one unrotated map frame end-to-end.
  raw_map_.header.frame_id = "map";
  raw_map_.info.origin.orientation.x = 0.0;
  raw_map_.info.origin.orientation.y = 0.0;
  raw_map_.info.origin.orientation.z = 0.0;
  raw_map_.info.origin.orientation.w = 1.0;
  has_map_ = true;
  ++map_version_;
}

bool MapService::composeMap(nav_msgs::OccupancyGrid& out) const {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!has_map_) {
    return false;
  }
  out = raw_map_;
  return true;
}

bool MapService::readSavedGrid(const std::string& project_id, const std::string& map_id,
                               nav_msgs::OccupancyGrid& out) const {
  std::lock_guard<std::mutex> lock(mutex_);
  return map_registry_.count(objectKey(project_id, map_id)) &&
      readMapYamlAndPgm(project_id, map_id, out);
}

bool MapService::saveMap(MapSaveDirectory& directory,
                         const nav_msgs::OccupancyGrid& grid,
                         const std::string& project_id,
                         const std::string& map_id,
                         const std::string& map_name,
                         const std::string& floor_id,
                         const std::string& floor_name,
                         const double* alignment_yaw) {
  if (map_id.empty() || !writeMapYamlAndPgm(directory.stagedPath() + "/raw_grid", grid)) return false;
  std::lock_guard<std::mutex> lock(mutex_);
  const auto key = objectKey(project_id, map_id);
  for (const auto& entry : map_registry_) {
    if (entry.first != key && safePathSegment(entry.second.project_id) == safePathSegment(project_id) &&
        safePathSegment(entry.second.map_id) == safePathSegment(map_id)) {
      ROS_ERROR("Map snapshot path is shared with a different registered map");
      return false;
    }
  }
  const auto existing = map_registry_.find(key);
  const bool replacing = existing != map_registry_.end();
  const MapMetadata previous = replacing ? existing->second : MapMetadata{};
  MapMetadata metadata = previous;
  metadata.project_id = project_id;
  metadata.map_id = map_id;
  metadata.map_name = map_name.empty() ? map_id : map_name;
  if (!floor_id.empty()) metadata.floor_id = floor_id;
  metadata.floor_name = floor_name.empty() ? floor_id : floor_name;
  if (metadata.stcm_path.empty()) metadata.stcm_path = stcmPathForMap(project_id, map_id);
  if (metadata.created_at_ms == 0) metadata.created_at_ms = nowMs();
  metadata.local_snapshot = true;
  metadata.alignment_yaw_available = alignment_yaw != nullptr;
  metadata.alignment_yaw_deg = alignment_yaw ? *alignment_yaw : 0.0;
  if (!writeMapDescriptionLocked(metadata, directory.stagedPath())) return false;
  if (!directory.publish()) {
    ROS_ERROR_STREAM("Map snapshot publish failed: " << directory.error());
    return false;
  }
  map_registry_[key] = metadata;
  if (!saveMapRegistryLocked()) {
    if (directory.rollback()) {
      if (replacing) map_registry_[key] = previous;
      else map_registry_.erase(key);
    } else {
      ROS_ERROR("Map snapshot rollback failed; published directory remains complete");
    }
    return false;
  }
  raw_map_ = grid;
  raw_map_.header.frame_id = "map";
  raw_map_.info.origin.orientation = geometry_msgs::Quaternion();
  raw_map_.info.origin.orientation.w = 1.0;
  has_map_ = true;
  active_map_id_ = map_id;
  active_project_id_ = project_id;
  ++map_version_;
  return true;
}

bool MapService::loadMap(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (map_id.empty()) {
    active_map_id_ = "LIVE_MAP";
    active_project_id_ = project_id;
    return true;
  }
  nav_msgs::OccupancyGrid loaded;
  if (map_registry_.find(objectKey(project_id, map_id)) == map_registry_.end() ||
      !readMapYamlAndPgm(project_id, map_id, loaded)) return false;
  raw_map_ = loaded;
  has_map_ = true;
  active_map_id_ = map_id;
  active_project_id_ = project_id;
  ++map_version_;
  return true;
}

bool MapService::deleteMap(const std::string& project_id, const std::string& map_id) {
  if (map_id.empty()) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(project_id, map_id);
  if (map_registry_.find(key) == map_registry_.end()) {
    return false;
  }
  const std::string map_directory = persist_state_dir_ + "/projects/" +
      safePathSegment(project_id) + "/map_states/" + safePathSegment(map_id);
  if (!removeTree(map_directory)) {
    ROS_ERROR_STREAM("Failed to delete map directory: project_id=" << project_id
                     << " map_id=" << map_id << " directory=" << map_directory);
    return false;
  }
  if (active_project_id_ == project_id && active_map_id_ == map_id) {
    active_map_id_ = "LIVE_MAP";
  }
  map_registry_.erase(key);
  const bool saved = saveMapRegistryLocked();
  if (saved) {
    ROS_INFO_STREAM("Map directory deleted: project_id=" << project_id
                    << " map_id=" << map_id << " directory=" << map_directory);
  }
  return saved;
}

bool MapService::unregisterMap(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto key = objectKey(project_id, map_id);
  const auto existing = map_registry_.find(key);
  if (existing == map_registry_.end()) return true;
  auto metadata = existing->second;
  map_registry_.erase(existing);
  if (!saveMapRegistryLocked()) {
    map_registry_.emplace(key, std::move(metadata));
    return false;
  }
  if (active_project_id_ == project_id && active_map_id_ == map_id) active_map_id_ = "LIVE_MAP";
  return true;
}

bool MapService::setMapStcmPath(const std::string& project_id, const std::string& map_id, const std::string& stcm_path) {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  if (it == map_registry_.end() || stcm_path.empty()) return false;
  it->second.stcm_path = stcm_path;
  if (!writeMapDescriptionLocked(it->second)) return false;
  return saveMapRegistryLocked();
}

bool MapService::setMapAlignmentYaw(const std::string& project_id, const std::string& map_id, double yaw_deg) {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  if (it == map_registry_.end()) return false;
  it->second.alignment_yaw_available = true;
  it->second.alignment_yaw_deg = yaw_deg;
  if (!writeMapDescriptionLocked(it->second)) return false;
  return saveMapRegistryLocked();
}

std::string MapService::mapStcmPath(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  return it == map_registry_.end() ? std::string() : it->second.stcm_path;
}

bool MapService::mapAlignmentYaw(const std::string& project_id, const std::string& map_id, double& yaw_deg) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  if (it == map_registry_.end() || !it->second.alignment_yaw_available) return false;
  yaw_deg = it->second.alignment_yaw_deg;
  return true;
}

std::string MapService::mapFloorId(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  return it == map_registry_.end() ? std::string() : it->second.floor_id;
}

std::string MapService::mapFloorName(const std::string& project_id,
                                     const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(project_id, map_id));
  return it == map_registry_.end() ? std::string() : it->second.floor_name;
}

std::string MapService::stcmPathForMap(const std::string& project_id, const std::string& map_id) const {
  return persist_state_dir_ + "/projects/" + safePathSegment(project_id) + "/map_states/" +
         safePathSegment(map_id) + "/" + safePathSegment(map_id) + ".stcm";
}

bool MapService::hasMap(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  return map_registry_.find(objectKey(project_id, map_id)) != map_registry_.end();
}

std::vector<LocalMapInfo> MapService::listMaps(const std::string& project_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<LocalMapInfo> maps;
  for (const auto& item : map_registry_) {
    const MapMetadata& metadata = item.second;
    if (metadata.project_id != project_id) {
      continue;
    }
    LocalMapInfo map;
    map.project_id = metadata.project_id;
    map.map_id = metadata.map_id;
    map.map_name = metadata.map_name;
    map.floor_id = metadata.floor_id;
    map.floor_name = metadata.floor_name;
    map.created_at_ms = metadata.created_at_ms;
    const std::string thumbnail_path = persist_state_dir_ + "/projects/" +
        safePathSegment(metadata.project_id) + "/map_states/" +
        safePathSegment(metadata.map_id) + "/preview_thumbnail.jpg";
    map.thumbnail_jpeg = readBinaryFile(thumbnail_path);
    map.alignment_yaw_available = metadata.alignment_yaw_available;
    map.alignment_yaw_deg = metadata.alignment_yaw_deg;
    maps.push_back(std::move(map));
  }
  std::sort(maps.begin(), maps.end(), [](const LocalMapInfo& lhs, const LocalMapInfo& rhs) {
    return lhs.map_id < rhs.map_id;
  });
  return maps;
}

bool MapService::registerMap(const std::string& project_id,
                             const std::string& map_id,
                             const std::string& map_name,
                             const std::string& floor_id,
                             const std::string& floor_name,
                             const std::string& stcm_path) {
  if (project_id.empty() || map_id.empty()) return false;
  nav_msgs::OccupancyGrid map;
  if (!readMapYamlAndPgm(project_id, map_id, map)) return false;
  MapMetadata described;
  const bool has_description = readMapDescription(project_id, map_id, described);
  std::lock_guard<std::mutex> lock(mutex_);
  MapMetadata& metadata = map_registry_[objectKey(project_id, map_id)];
  metadata.project_id = project_id;
  metadata.map_id = map_id;
  metadata.map_name = has_description && !described.map_name.empty()
                          ? described.map_name
                          : (map_name.empty() ? map_id : map_name);
  metadata.floor_id = has_description && !described.floor_id.empty()
                          ? described.floor_id : floor_id;
  metadata.floor_name = has_description && !described.floor_name.empty()
                            ? described.floor_name
                            : (floor_name.empty() ? metadata.floor_id : floor_name);
  metadata.stcm_path = stcm_path.empty() ? stcmPathForMap(project_id, map_id) : stcm_path;
  metadata.created_at_ms = has_description && described.created_at_ms != 0
                               ? described.created_at_ms : nowMs();
  if (has_description) {
    metadata.alignment_yaw_available = described.alignment_yaw_available;
    metadata.alignment_yaw_deg = described.alignment_yaw_deg;
    metadata.local_snapshot = described.local_snapshot;
  }
  if (!has_description && !writeMapDescriptionLocked(metadata)) return false;
  return saveMapRegistryLocked();
}

void MapService::upsertRegion(const Region& region) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (region.id.empty()) {
    return;
  }
  const std::string key = objectKey(region.project_id, region.id);
  work_regions_.erase(key);
  obstacle_regions_.erase(key);
  erase_regions_.erase(key);
  crop_regions_.erase(key);
  slowdown_regions_.erase(key);
  one_way_regions_.erase(key);
  switch (region.kind) {
    case RegionKind::Work:
      work_regions_[key] = region;
      break;
    case RegionKind::Obstacle:
      obstacle_regions_[key] = region;
      break;
    case RegionKind::Erase:
      erase_regions_[key] = region;
      break;
    case RegionKind::Crop:
      for (auto it = crop_regions_.begin(); it != crop_regions_.end();) {
        if (it->second.project_id == region.project_id && it->second.map_id == region.map_id) it = crop_regions_.erase(it);
        else ++it;
      }
      crop_regions_[key] = region;
      break;
    case RegionKind::Slowdown:
      slowdown_regions_[key] = region;
      break;
    case RegionKind::OneWay:
      one_way_regions_[key] = region;
      break;
  }
  saveRegionsLocked();
  ++map_version_;
}

void MapService::upsertWorkRegion(const Region& region) {
  Region copy = region;
  copy.kind = RegionKind::Work;
  upsertRegion(copy);
}

bool MapService::deleteRegion(const std::string& project_id, const std::string& region_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  const std::string key = objectKey(project_id, region_id);
  bool removed = false;
  removed = work_regions_.erase(key) > 0 || removed;
  removed = obstacle_regions_.erase(key) > 0 || removed;
  removed = erase_regions_.erase(key) > 0 || removed;
  removed = crop_regions_.erase(key) > 0 || removed;
  bool removed_special = slowdown_regions_.erase(key) > 0;
  removed_special = one_way_regions_.erase(key) > 0 || removed_special;
  removed = removed_special || removed;
  if (removed) {
    ++map_version_;
  }
  if (removed) saveRegionsLocked();
  return removed;
}

void MapService::clearOverlay(const std::string& project_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  auto clear_project = [&](std::map<std::string, Region>& regions) {
    for (auto it = regions.begin(); it != regions.end();) {
      if (it->second.project_id == project_id) it = regions.erase(it);
      else ++it;
    }
  };
  clear_project(work_regions_);
  clear_project(obstacle_regions_);
  clear_project(erase_regions_);
  clear_project(crop_regions_);
  clear_project(slowdown_regions_);
  clear_project(one_way_regions_);
  saveRegionsLocked();
  ++map_version_;
}

std::vector<Region> MapService::workRegions(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  regions.reserve(work_regions_.size());
  for (const auto& kv : work_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) regions.push_back(kv.second);
  }
  std::sort(regions.begin(), regions.end(), [](const Region& a, const Region& b) {
    if (a.order != b.order) {
      return a.order < b.order;
    }
    return a.id < b.id;
  });
  return regions;
}

std::vector<Region> MapService::obstacleRegions(const std::string& project_id,
                                                const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  regions.reserve(obstacle_regions_.size());
  for (const auto& kv : obstacle_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) {
      regions.push_back(kv.second);
    }
  }
  return regions;
}

std::vector<Region> MapService::eraseRegions(const std::string& project_id,
                                             const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  regions.reserve(erase_regions_.size());
  for (const auto& kv : erase_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) {
      regions.push_back(kv.second);
    }
  }
  return regions;
}

std::vector<Region> MapService::cropRegions(const std::string& project_id,
                                            const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  regions.reserve(crop_regions_.size());
  for (const auto& kv : crop_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) {
      regions.push_back(kv.second);
    }
  }
  return regions;
}

std::vector<Region> MapService::slowdownRegions(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  for (const auto& kv : slowdown_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) regions.push_back(kv.second);
  }
  return regions;
}

std::vector<Region> MapService::oneWayRegions(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  for (const auto& kv : one_way_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) regions.push_back(kv.second);
  }
  return regions;
}

std::vector<Region> MapService::specialRegions(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  for (const auto& kv : slowdown_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) regions.push_back(kv.second);
  }
  for (const auto& kv : one_way_regions_) {
    if (kv.second.project_id == project_id && (map_id.empty() || kv.second.map_id == map_id)) regions.push_back(kv.second);
  }
  return regions;
}

std::vector<Region> MapService::allRegions(const std::string& project_id, const std::string& map_id) const {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<Region> regions;
  const std::map<std::string, Region>* stores[] = {
      &work_regions_, &obstacle_regions_, &erase_regions_, &crop_regions_,
      &slowdown_regions_, &one_way_regions_};
  for (const auto* store : stores) {
    for (const auto& item : *store) {
      if (item.second.project_id == project_id && (map_id.empty() || item.second.map_id == map_id)) regions.push_back(item.second);
    }
  }
  std::sort(regions.begin(), regions.end(), [](const Region& a, const Region& b) {
    if (a.order != b.order) return a.order < b.order;
    return a.id < b.id;
  });
  return regions;
}

bool MapService::getRegion(const std::string& project_id, const std::string& region_id, Region& out) const {
  std::lock_guard<std::mutex> lock(mutex_);
  const std::map<std::string, Region>* stores[] = {
      &work_regions_, &obstacle_regions_, &erase_regions_, &crop_regions_,
      &slowdown_regions_, &one_way_regions_};
  for (const auto* store : stores) {
    const auto it = store->find(objectKey(project_id, region_id));
    if (it != store->end()) {
      out = it->second;
      return true;
    }
  }
  return false;
}

std::size_t MapService::deleteRegionsByMap(const std::string& project_id, const std::string& map_id) {
  std::lock_guard<std::mutex> lock(mutex_);
  std::size_t removed = 0;
  auto erase_map = [&](std::map<std::string, Region>& regions) {
    for (auto it = regions.begin(); it != regions.end();) {
      if (it->second.project_id == project_id && it->second.map_id == map_id) {
        it = regions.erase(it);
        ++removed;
      } else {
        ++it;
      }
    }
  };
  erase_map(work_regions_);
  erase_map(obstacle_regions_);
  erase_map(erase_regions_);
  erase_map(crop_regions_);
  erase_map(slowdown_regions_);
  erase_map(one_way_regions_);
  if (removed > 0U) {
    ++map_version_;
    saveRegionsLocked();
  }
  return removed;
}

bool MapService::createPreview(const std::string& format,
                               uint32_t max_edge,
                               bool include_overlay,
                               const RoadNetwork* road_network,
                               const std::vector<TaskPoint>& task_points,
                               std::vector<uint8_t>& encoded,
                               uint32_t& width,
                               uint32_t& height) const {
  PlannedPath empty_path;
  return createPathPreview(empty_path, format, max_edge, include_overlay, road_network, task_points,
                           encoded, width, height);
}

bool MapService::createSquareThumbnail(const nav_msgs::OccupancyGrid& grid, uint32_t size,
                                       std::vector<uint8_t>& encoded) const {
  if (size == 0) return false;
  const cv::Mat image = mapToBgrImage(grid);
  if (image.empty()) return false;
  const double scale = std::min(static_cast<double>(size) / image.cols,
                                static_cast<double>(size) / image.rows);
  cv::Mat resized;
  cv::resize(image, resized,
             cv::Size(std::max(1, static_cast<int>(std::lround(image.cols * scale))),
                      std::max(1, static_cast<int>(std::lround(image.rows * scale)))),
             0.0, 0.0, cv::INTER_AREA);
  cv::Mat canvas(static_cast<int>(size), static_cast<int>(size), CV_8UC3,
                 cv::Scalar(205, 205, 205));
  const int x = (canvas.cols - resized.cols) / 2;
  const int y = (canvas.rows - resized.rows) / 2;
  resized.copyTo(canvas(cv::Rect(x, y, resized.cols, resized.rows)));
  return cv::imencode(".jpg", canvas, encoded,
                      std::vector<int>{cv::IMWRITE_JPEG_QUALITY, 85});
}

bool MapService::createPathPreview(const PlannedPath& path,
                                   const std::string& format,
                                   uint32_t max_edge,
                                   bool include_overlay,
                                   const RoadNetwork* road_network,
                                   const std::vector<TaskPoint>& task_points,
                                   std::vector<uint8_t>& encoded,
                                   uint32_t& width,
                                   uint32_t& height,
                                    const nav_msgs::OccupancyGrid* grid,
                                    bool include_live_regions) const {
  nav_msgs::OccupancyGrid current_map;
  std::vector<Region> works;
  std::vector<Region> obstacles;
  std::vector<Region> erases;
  std::vector<Region> crops;
  std::vector<Region> slowdowns;
  std::vector<Region> one_ways;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!grid && !has_map_) return false;
    if (!grid) current_map = raw_map_;
    const std::string preview_project = path.project_id.empty() ? active_project_id_ : path.project_id;
    const std::string preview_map = path.map_id.empty() ? active_map_id_ : path.map_id;
    auto belongs = [&](const Region& region) {
      return region.project_id == preview_project &&
          (region.map_id == preview_map || (include_live_regions && region.map_id == "LIVE_MAP"));
    };
    for (const auto& kv : work_regions_) {
      if (belongs(kv.second)) works.push_back(kv.second);
    }
    for (const auto& kv : obstacle_regions_) {
      if (belongs(kv.second)) obstacles.push_back(kv.second);
    }
    for (const auto& kv : erase_regions_) {
      if (belongs(kv.second)) erases.push_back(kv.second);
    }
    for (const auto& kv : crop_regions_) {
      if (belongs(kv.second)) crops.push_back(kv.second);
    }
    for (const auto& kv : slowdown_regions_) {
      if (belongs(kv.second)) slowdowns.push_back(kv.second);
    }
    for (const auto& kv : one_way_regions_) {
      if (belongs(kv.second)) one_ways.push_back(kv.second);
    }
  }

  const auto& map = grid ? *grid : current_map;
  cv::Mat image = mapToBgrImage(map);
  if (include_overlay) {
    if (road_network != nullptr && road_network->points.size() >= 3U) {
      const auto points = polygonToImage(map, road_network->points);
      cv::Mat tint = image.clone();
      cv::fillPoly(tint, std::vector<std::vector<cv::Point>>{points},
                   cv::Scalar(255, 210, 80), cv::LINE_AA);
      cv::addWeighted(tint, 0.18, image, 0.82, 0.0, image);
      cv::polylines(image, points, true, cv::Scalar(255, 170, 0), 2, cv::LINE_AA);
    }
    for (const auto& region : erases) {
      const auto points = polygonToImage(map, region.polygon);
      if (points.size() >= 3) {
        cv::fillPoly(image, std::vector<std::vector<cv::Point>>{points}, cv::Scalar(254, 254, 254), cv::LINE_AA);
        cv::polylines(image, points, true, cv::Scalar(180, 180, 180), 1, cv::LINE_AA);
      }
    }
    for (const auto& region : works) {
      drawRegion(image, map, region, cv::Scalar(0, 210, 0), 2);
    }
    for (const auto& region : obstacles) {
      drawRegion(image, map, region, cv::Scalar(0, 80, 255), 2);
    }
    for (const auto& region : crops) {
      drawRegion(image, map, region, cv::Scalar(255, 180, 0), 2);
    }
    for (const auto& region : slowdowns) {
      if (region.enabled) drawSlowdownRegion(image, map, region);
    }
    for (const auto& region : one_ways) {
      if (region.enabled) drawOneWayRegion(image, map, region);
    }
    for (const auto& point : task_points) {
      drawTaskPoint(image, map, point);
    }
  }

  if (!path.points.empty()) {
    std::vector<cv::Point> pixels;
    pixels.reserve(path.points.size());
    for (const auto& pose : path.points) {
      pixels.push_back(worldToImage(map, pose.pose.position.x, pose.pose.position.y));
    }
    if (pixels.size() >= 2) {
      cv::polylines(image, pixels, false, cv::Scalar(0, 0, 220), 1, cv::LINE_AA);
    }
  }

  if (max_edge > 0) {
    const uint32_t current_max = std::max<uint32_t>(image.cols, image.rows);
    if (current_max > max_edge) {
      const double scale = static_cast<double>(max_edge) / static_cast<double>(current_max);
      cv::resize(image, image, cv::Size(), scale, scale, cv::INTER_AREA);
    }
  }
  width = static_cast<uint32_t>(image.cols);
  height = static_cast<uint32_t>(image.rows);
  return encodeImage(image, format, encoded);
}

std::string MapService::activeMapId() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return active_map_id_;
}

std::string MapService::activeProjectId() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return active_project_id_;
}

std::string MapService::activeFloorName() const {
  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = map_registry_.find(objectKey(active_project_id_, active_map_id_));
  return it == map_registry_.end() ? std::string() : it->second.floor_name;
}

uint32_t MapService::mapVersion() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return map_version_;
}

bool MapService::loadRegions() {
  const std::string file = persist_state_dir_ + "/regions.json";
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(file, root);
    for (const auto& item : root.get_child("regions")) {
      const auto& node = item.second;
      Region region;
      region.project_id = node.get<std::string>("projectId", "");
      region.id = node.get<std::string>("regionId", "");
      region.name = node.get<std::string>("name", region.id);
      region.map_id = node.get<std::string>("mapId", "");
      region.kind = regionKindFromName(node.get<std::string>("type", "slowdown"));
      region.enabled = node.get<bool>("enabled", true);
      region.order = node.get<int>("order", 0);
      region.speed_limit_mps = node.get<double>("speedLimit", 0.0);
      region.one_way_heading_deg = node.get<double>("headingDeg", 0.0);
      for (const auto& point_item : node.get_child("points")) {
        geometry_msgs::Point point;
        point.x = point_item.second.get<double>("x", 0.0);
        point.y = point_item.second.get<double>("y", 0.0);
        point.z = point_item.second.get<double>("z", 0.0);
        region.polygon.push_back(point);
      }
      region.direction = node.get<std::string>("direction", "x");
      region.start_pose.x = node.get<double>("startPose.x", 0.0);
      region.start_pose.y = node.get<double>("startPose.y", 0.0);
      region.start_pose.theta = node.get<double>("startPose.headingRad", 0.0);
      region.end_pose.x = node.get<double>("endPose.x", 0.0);
      region.end_pose.y = node.get<double>("endPose.y", 0.0);
      region.end_pose.theta = node.get<double>("endPose.headingRad", 0.0);
      if (region.id.empty() || region.polygon.size() < 3U) continue;
      switch (region.kind) {
        case RegionKind::Work: work_regions_[objectKey(region.project_id, region.id)] = region; break;
        case RegionKind::Obstacle: obstacle_regions_[objectKey(region.project_id, region.id)] = region; break;
        case RegionKind::Erase: erase_regions_[objectKey(region.project_id, region.id)] = region; break;
        case RegionKind::Crop: crop_regions_[objectKey(region.project_id, region.id)] = region; break;
        case RegionKind::Slowdown: slowdown_regions_[objectKey(region.project_id, region.id)] = region; break;
        case RegionKind::OneWay: one_way_regions_[objectKey(region.project_id, region.id)] = region; break;
      }
    }
    ROS_INFO_STREAM("Loaded regions: work=" << work_regions_.size()
                    << " obstacle=" << obstacle_regions_.size()
                    << " erase=" << erase_regions_.size()
                    << " crop=" << crop_regions_.size()
                    << " slowdown=" << slowdown_regions_.size()
                    << " one_way=" << one_way_regions_.size() << " file=" << file);
    return true;
  } catch (const boost::property_tree::json_parser::json_parser_error&) {
    ROS_INFO_STREAM("Region registry not present yet: " << file);
  } catch (const std::exception& error) {
    ROS_WARN_STREAM("Failed to load regions: " << error.what());
  }
  return false;
}

bool MapService::saveRegionsLocked() const {
  if (!ensureDir(persist_state_dir_)) return false;
  boost::property_tree::ptree root;
  boost::property_tree::ptree array;
  auto append = [&](const std::map<std::string, Region>& regions) {
    for (const auto& item : regions) {
      const Region& region = item.second;
      boost::property_tree::ptree node;
      node.put("projectId", region.project_id);
      node.put("regionId", region.id);
      node.put("name", region.name);
      node.put("mapId", region.map_id);
      node.put("type", regionKindName(region.kind));
      node.put("enabled", region.enabled);
      node.put("order", region.order);
      node.put("speedLimit", region.speed_limit_mps);
      node.put("headingDeg", region.one_way_heading_deg);
      node.put("direction", region.direction);
      node.put("startPose.x", region.start_pose.x);
      node.put("startPose.y", region.start_pose.y);
      node.put("startPose.headingRad", region.start_pose.theta);
      node.put("endPose.x", region.end_pose.x);
      node.put("endPose.y", region.end_pose.y);
      node.put("endPose.headingRad", region.end_pose.theta);
      boost::property_tree::ptree points;
      for (const auto& point : region.polygon) {
        boost::property_tree::ptree point_node;
        point_node.put("x", point.x);
        point_node.put("y", point.y);
        point_node.put("z", point.z);
        points.push_back(std::make_pair("", point_node));
      }
      node.add_child("points", points);
      array.push_back(std::make_pair("", node));
    }
  };
  append(work_regions_);
  append(obstacle_regions_);
  append(erase_regions_);
  append(crop_regions_);
  append(slowdown_regions_);
  append(one_way_regions_);
  root.add_child("regions", array);
  const std::string file = persist_state_dir_ + "/regions.json";
  const std::string temporary = file + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write region registry: " << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), file.c_str()) != 0) {
    ROS_ERROR_STREAM("Failed to replace region registry: errno=" << errno);
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

std::string MapService::mapStateDir(const std::string& project_id, const std::string& map_id) const {
  return persist_state_dir_ + "/projects/" + safePathSegment(project_id) + "/map_states/" +
         safePathSegment(map_id) + "/raw_grid";
}

bool MapService::writeMapYamlAndPgm(const std::string& dir,
                                    const nav_msgs::OccupancyGrid& map) const {
  if (map.info.width == 0 || map.info.height == 0 ||
      map.data.size() != static_cast<std::size_t>(map.info.width) * map.info.height) return false;
  if (!ensureDir(dir)) {
    ROS_ERROR_STREAM("Failed to create map state directory: " << dir);
    return false;
  }

  const std::string pgm_path = dir + "/map.pgm";
  std::ofstream pgm(pgm_path, std::ios::binary);
  if (!pgm) {
    ROS_ERROR_STREAM("Failed to write " << pgm_path);
    return false;
  }
  pgm << "P5\n" << map.info.width << " " << map.info.height << "\n255\n";
  std::vector<uint8_t> row(map.info.width);
  for (uint32_t y = map.info.height; y > 0; --y) {
    for (uint32_t x = 0; x < map.info.width; ++x) {
      const auto idx = static_cast<std::size_t>(y - 1) * map.info.width + x;
      row[x] = occupancyToPgm(map.data[idx]);
    }
    pgm.write(reinterpret_cast<const char*>(row.data()), row.size());
  }
  pgm.close();
  if (!pgm) return false;

  const std::string yaml_path = dir + "/map.yaml";
  std::ofstream yaml(yaml_path);
  if (!yaml) {
    ROS_ERROR_STREAM("Failed to write " << yaml_path);
    return false;
  }
  yaml << std::setprecision(17) << "image: map.pgm\n";
  yaml << "resolution: " << map.info.resolution << "\n";
  yaml << "origin: [" << map.info.origin.position.x << ", "
       << map.info.origin.position.y << ", 0.0]\n";
  yaml << "negate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n";
  yaml.close();
  return static_cast<bool>(yaml);
}

bool MapService::readMapYamlAndPgm(const std::string& project_id,
                                   const std::string& map_id,
                                   nav_msgs::OccupancyGrid& map) const {
  const std::string dir = mapStateDir(project_id, map_id);
  std::ifstream yaml(dir + "/map.yaml");
  if (!yaml) {
    ROS_ERROR_STREAM("Saved map yaml not found: map_id=" << map_id);
    return false;
  }
  double resolution = 0.05;
  double origin_x = 0.0;
  double origin_y = 0.0;
  std::string line;
  const std::regex number("[-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?");
  while (std::getline(yaml, line)) {
    if (line.find("resolution:") == 0U) {
      std::smatch match;
      if (std::regex_search(line, match, number)) resolution = std::stod(match.str());
    } else if (line.find("origin:") == 0U) {
      std::vector<double> values;
      for (std::sregex_iterator it(line.begin(), line.end(), number), end; it != end; ++it) {
        values.push_back(std::stod((*it).str()));
      }
      if (values.size() >= 2U) {
        origin_x = values[0];
        origin_y = values[1];
      }
    }
  }
  const cv::Mat image = cv::imread(dir + "/map.pgm", cv::IMREAD_GRAYSCALE);
  if (image.empty()) {
    ROS_ERROR_STREAM("Saved map image not found: map_id=" << map_id);
    return false;
  }
  map = nav_msgs::OccupancyGrid();
  map.header.frame_id = "map";
  map.header.stamp = ros::Time::now();
  map.info.resolution = static_cast<float>(resolution);
  map.info.width = static_cast<uint32_t>(image.cols);
  map.info.height = static_cast<uint32_t>(image.rows);
  map.info.origin.position.x = origin_x;
  map.info.origin.position.y = origin_y;
  map.info.origin.orientation.w = 1.0;
  map.data.resize(static_cast<std::size_t>(image.cols) * image.rows);
  for (int row = 0; row < image.rows; ++row) {
    const int map_y = image.rows - 1 - row;
    for (int col = 0; col < image.cols; ++col) {
      const uint8_t pixel = image.at<uint8_t>(row, col);
      const int8_t occupancy = pixel <= 50 ? 100 : (pixel >= 250 ? 0 : -1);
      map.data[static_cast<std::size_t>(map_y) * image.cols + col] = occupancy;
    }
  }
  return true;
}

bool MapService::loadMapRegistry() {
  std::lock_guard<std::mutex> lock(mutex_);
  map_registry_.clear();
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(persist_state_dir_ + "/map_registry.json", root);
    for (const auto& item : root.get_child("maps")) {
      const auto& node = item.second;
      const std::string map_id = node.get<std::string>("mapId", "");
      if (map_id.empty()) continue;
      MapMetadata metadata;
      metadata.project_id = node.get<std::string>("projectId", "");
      metadata.map_id = map_id;
      metadata.map_name = node.get<std::string>("mapName", map_id);
      metadata.floor_id = node.get<std::string>("floorId", "");
      metadata.floor_name = node.get<std::string>("floorName", metadata.floor_id);
      metadata.stcm_path = node.get<std::string>(
          "stcmPath", stcmPathForMap(metadata.project_id, map_id));
      metadata.created_at_ms = node.get<uint64_t>("createdAt", 0);
      metadata.alignment_yaw_available = node.get<bool>("alignmentYawAvailable", false);
      metadata.alignment_yaw_deg = node.get<double>("alignmentYawDeg", 0.0);
      if (!node.get_optional<bool>("alignmentYawAvailable") &&
          node.get_optional<double>("alignmentYawDeg")) {
        metadata.alignment_yaw_available = true;
      }
      map_registry_[objectKey(metadata.project_id, map_id)] = metadata;
    }
  } catch (const std::exception&) {
    ROS_INFO_STREAM("Map registry not present yet: " << persist_state_dir_ << "/map_registry.json");
  }
  // The directory is the commit record if a restart happened before the
  // registry rename. Legacy and downloaded maps retain their existing loader.
  namespace fs = boost::filesystem;
  const auto projects = fs::path(persist_state_dir_) / "projects";
  try {
    if (!fs::is_directory(projects)) return true;
    for (const auto& project : fs::directory_iterator(projects)) {
      if (!fs::is_directory(project.symlink_status())) continue;
      const auto maps = project.path() / "map_states";
      if (!fs::is_directory(fs::symlink_status(maps))) continue;
      for (const auto& directory : fs::directory_iterator(maps)) {
        if (!fs::is_directory(directory.symlink_status())) continue;
        boost::property_tree::ptree node;
        try {
          boost::property_tree::read_json((directory.path() / "map_metadata.json").string(), node);
        } catch (const boost::property_tree::json_parser_error&) {
          continue;
        }
        if (node.get<std::string>("localSnapshot", "") != "true") continue;
        const auto project_id = node.get<std::string>("projectId", "");
        const auto map_id = node.get<std::string>("mapId", "");
        const auto name = safePathSegment(map_id);
        if (project_id.empty() || map_id.empty() || safePathSegment(project_id) != project.path().filename().string() ||
            name != directory.path().filename().string()) continue;
        const auto& path = directory.path();
        if (!fs::is_regular_file(path / ("loc_" + name + ".pcd")) ||
            !fs::is_regular_file(path / ("plan_" + name + ".pcd")) ||
            !fs::is_regular_file(path / "raw_grid/map.pgm") ||
            !fs::is_regular_file(path / "raw_grid/map.yaml")) continue;
        MapMetadata metadata;
        if (readMapDescription(project_id, map_id, metadata)) {
          const auto key = objectKey(project_id, map_id);
          const auto existing = map_registry_.find(key);
          if (existing != map_registry_.end() && !existing->second.stcm_path.empty()) {
            metadata.stcm_path = existing->second.stcm_path;
          }
          map_registry_[key] = metadata;
        }
      }
    }
  } catch (const fs::filesystem_error& error) {
    ROS_WARN_STREAM("Could not recover all locally saved map snapshots: " << error.what());
  }
  return true;
}

bool MapService::saveMapRegistryLocked() const {
  if (!ensureDir(persist_state_dir_)) return false;
  boost::property_tree::ptree root;
  boost::property_tree::ptree maps;
  for (const auto& item : map_registry_) {
    boost::property_tree::ptree node;
    node.put("projectId", item.second.project_id);
    node.put("mapId", item.second.map_id);
    node.put("mapName", item.second.map_name.empty() ? item.second.map_id : item.second.map_name);
    node.put("floorId", item.second.floor_id);
    node.put("floorName", item.second.floor_name.empty() ? item.second.floor_id : item.second.floor_name);
    node.put("stcmPath", item.second.stcm_path);
    node.put("createdAt", item.second.created_at_ms);
    node.put("alignmentYawAvailable", item.second.alignment_yaw_available);
    node.put("alignmentYawDeg", item.second.alignment_yaw_deg);
    maps.push_back(std::make_pair("", node));
  }
  root.add_child("maps", maps);
  const std::string file = persist_state_dir_ + "/map_registry.json";
  const std::string temporary = file + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write map registry: " << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), file.c_str()) != 0) {
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

bool MapService::writeMapDescriptionLocked(const MapMetadata& metadata,
                                          const std::string& output_directory) const {
  const std::string directory = output_directory.empty() ? persist_state_dir_ + "/projects/" +
      safePathSegment(metadata.project_id) + "/map_states/" +
      safePathSegment(metadata.map_id) : output_directory;
  if (!ensureDir(directory)) return false;
  boost::property_tree::ptree root;
  root.put("projectId", metadata.project_id);
  root.put("mapId", metadata.map_id);
  root.put("mapName", metadata.map_name);
  root.put("floorId", metadata.floor_id);
  root.put("floorName", metadata.floor_name);
  root.put("createdAt", metadata.created_at_ms);
  if (metadata.local_snapshot) root.put("localSnapshot", true);
  root.put("alignmentYawAvailable", metadata.alignment_yaw_available);
  root.put("alignmentYawDeg", metadata.alignment_yaw_deg);
  root.put("thumbnail", "preview_thumbnail.jpg");
  const std::string file = directory + "/map_metadata.json";
  const std::string temporary = file + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), true);
  } catch (const std::exception& error) {
    ROS_ERROR_STREAM("Failed to write map description: " << error.what());
    return false;
  }
  if (::rename(temporary.c_str(), file.c_str()) != 0) {
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

bool MapService::readMapDescription(const std::string& project_id,
                                    const std::string& map_id,
                                    MapMetadata& metadata) const {
  const std::string file = persist_state_dir_ + "/projects/" +
      safePathSegment(project_id) + "/map_states/" + safePathSegment(map_id) +
      "/map_metadata.json";
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(file, root);
    if (root.get<std::string>("mapId", "") != map_id) return false;
    metadata.project_id = project_id;
    metadata.map_id = map_id;
    metadata.map_name = root.get<std::string>("mapName", map_id);
    metadata.floor_id = root.get<std::string>("floorId", "");
    metadata.floor_name = root.get<std::string>("floorName", metadata.floor_id);
    metadata.created_at_ms = root.get<uint64_t>("createdAt", 0);
    metadata.stcm_path = stcmPathForMap(project_id, map_id);
    metadata.local_snapshot = root.get<std::string>("localSnapshot", "") == "true";
    metadata.alignment_yaw_available =
        root.get<bool>("alignmentYawAvailable", false);
    metadata.alignment_yaw_deg = root.get<double>("alignmentYawDeg", 0.0);
    return true;
  } catch (const std::exception&) {
    return false;
  }
}

}  // namespace tile_scheduler_cpp

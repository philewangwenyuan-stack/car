#include "tile_scheduler_cpp/file_management_client.hpp"
#include "tile_scheduler_cpp/map_save_directory.hpp"
#include "tile_scheduler_cpp/scheduler_node_helpers.hpp"

#include <curl/curl.h>

#include <boost/property_tree/json_parser.hpp>
#include <boost/property_tree/ptree.hpp>

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <dirent.h>
#include <fstream>
#include <functional>
#include <limits.h>
#include <map>
#include <regex>
#include <set>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace tile_scheduler_cpp {
namespace {

std::once_flag curl_init_once;
thread_local std::string request_jwt;

void initializeCurl() {
  curl_global_init(CURL_GLOBAL_DEFAULT);
}

std::size_t appendResponse(char* data, std::size_t size, std::size_t count, void* user_data) {
  const std::size_t bytes = size * count;
  static_cast<std::string*>(user_data)->append(data, bytes);
  return bytes;
}

std::string trim(std::string value) {
  while (!value.empty() && std::isspace(static_cast<unsigned char>(value.back()))) {
    value.pop_back();
  }
  std::size_t begin = 0;
  while (begin < value.size() && std::isspace(static_cast<unsigned char>(value[begin]))) {
    ++begin;
  }
  return value.substr(begin);
}

std::string stripTrailingSlash(std::string value) {
  while (!value.empty() && value.back() == '/') {
    value.pop_back();
  }
  return value;
}

std::string nullableJsonString(std::string value) {
  value = trim(std::move(value));
  std::string lowered = value;
  std::transform(lowered.begin(), lowered.end(), lowered.begin(), [](unsigned char c) {
    return static_cast<char>(std::tolower(c));
  });
  return lowered == "null" ? "" : value;
}

std::string jsonEscape(const std::string& value) {
  std::string out;
  out.reserve(value.size() + 8);
  for (char c : value) {
    switch (c) {
      case '\\': out += "\\\\"; break;
      case '"': out += "\\\""; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default: out += c; break;
    }
  }
  return out;
}

std::string jsonString(const std::string& body, const std::string& key) {
  const std::regex pattern("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"");
  std::smatch match;
  if (std::regex_search(body, match, pattern) && match.size() > 1) {
    return match[1].str();
  }
  return "";
}

bool jsonSuccess(const std::string& body, bool fallback) {
  const std::regex pattern("\"(?:isSuccess|success)\"\\s*:\\s*(true|false)",
                           std::regex::icase);
  std::smatch match;
  if (std::regex_search(body, match, pattern) && match.size() > 1) {
    std::string value = match[1].str();
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) { return std::tolower(c); });
    return value == "true";
  }
  return fallback;
}

bool jsonInteger(const std::string& body, const std::string& key, long& value) {
  const std::regex pattern("\"" + key + "\"\\s*:\\s*(-?[0-9]+)");
  std::smatch match;
  if (!std::regex_search(body, match, pattern) || match.size() <= 1) {
    return false;
  }
  try {
    value = std::stol(match[1].str());
    return true;
  } catch (...) {
    return false;
  }
}

std::string fileNameFromPath(const std::string& path) {
  const std::size_t slash = path.find_last_of("/\\");
  return slash == std::string::npos ? path : path.substr(slash + 1);
}

// Map directories are keyed by their stable ID in the project tree.
std::string mapFolderId(const std::string& directory) {
  const std::string prefix = "map_states/";
  if (directory.compare(0, prefix.size(), prefix) != 0) return {};
  return directory.substr(prefix.size(), directory.find('/', prefix.size()) - prefix.size());
}

bool namedMapAsset(const std::string& name) {
  static const std::set<std::string> names{"map.yaml", "map.pgm", "map_metadata.json",
      "preview_overlay.jpg", "preview_raw.jpg", "preview_thumbnail.jpg", "map_bundle.json"};
  return names.count(name) != 0;
}

std::string localAssetName(const std::string& directory, const std::string& remote) {
  const auto id = mapFolderId(directory);
  if (id.empty() || remote.compare(0, id.size()+1, id+"_") != 0) return remote;
  const auto name = remote.substr(id.size()+1);
  return namedMapAsset(name) ? name : remote;
}

void restoreGridYaml(std::vector<uint8_t>& data, const std::string& remote,
                     const std::string& local) {
  if (local != "map.yaml" || local == remote) return;
  std::string yaml(data.begin(), data.end());
  const auto image = remote.substr(0, remote.size()-4) + "pgm";
  const auto pos = yaml.find("image: " + image);
  if (pos != std::string::npos) yaml.replace(pos+7, image.size(), "map.pgm");
  data.assign(yaml.begin(), yaml.end());
}

std::string stableCacheFileName(const std::string& value) {
  std::uint64_t hash = 1469598103934665603ULL;
  for (unsigned char character : value) {
    hash ^= character;
    hash *= 1099511628211ULL;
  }
  std::ostringstream name;
  name << std::hex << hash << ".json";
  return name.str();
}

struct FileListEntry {
  std::string id;
  std::string name;
  std::string download_url;
};

struct FileListPage {
  int total_rows{0};
  std::vector<FileListEntry> files;
};

struct ChunkUploadStatus {
  std::string upload_id;
  std::size_t chunk_size{0U};
  int total_chunks{0};
  std::set<int> uploaded_chunks;
};

bool ensureDirectory(const std::string& path);

struct PersistedChunkUpload {
  std::string upload_id;
  std::string file_path;
  std::string region_id;
  std::size_t file_size{0U};
  std::int64_t modified_time{0};
  bool overwrite{true};
};

std::string chunkSessionPath(const std::string& allowed_root,
                             const std::string& file_path,
                             const std::string& region_id) {
  std::uint64_t hash = 1469598103934665603ULL;
  const std::string key = file_path + "\n" + region_id;
  for (unsigned char value : key) {
    hash ^= value;
    hash *= 1099511628211ULL;
  }
  std::ostringstream name;
  name << std::hex << hash << ".json";
  return allowed_root + "/.chunk_upload_sessions/" + name.str();
}

bool loadChunkSession(const std::string& path, PersistedChunkUpload& session) {
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(path, root);
    session.upload_id = root.get<std::string>("uploadId", "");
    session.file_path = root.get<std::string>("filePath", "");
    session.region_id = root.get<std::string>("regionId", "");
    session.file_size = root.get<std::size_t>("fileSize", 0U);
    session.modified_time = root.get<std::int64_t>("modifiedTime", 0);
    session.overwrite = root.get<bool>("overwrite", true);
    return !session.upload_id.empty();
  } catch (const std::exception&) {
    return false;
  }
}

bool saveChunkSession(const std::string& path, const PersistedChunkUpload& session) {
  const std::size_t slash = path.find_last_of('/');
  if (slash == std::string::npos || !ensureDirectory(path.substr(0, slash))) return false;
  boost::property_tree::ptree root;
  root.put("uploadId", session.upload_id);
  root.put("filePath", session.file_path);
  root.put("regionId", session.region_id);
  root.put("fileSize", session.file_size);
  root.put("modifiedTime", session.modified_time);
  root.put("overwrite", session.overwrite);
  const std::string temporary = path + ".tmp";
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), false);
  } catch (const std::exception&) {
    ::remove(temporary.c_str());
    return false;
  }
  if (::rename(temporary.c_str(), path.c_str()) != 0) {
    ::remove(temporary.c_str());
    return false;
  }
  return true;
}

bool parseChunkUploadStatus(const std::string& body, ChunkUploadStatus& status) {
  try {
    std::istringstream input(body);
    boost::property_tree::ptree root;
    boost::property_tree::read_json(input, root);
    const boost::property_tree::ptree* response = nullptr;
    std::function<void(const boost::property_tree::ptree&)> find_response;
    find_response = [&](const boost::property_tree::ptree& node) {
      if (response != nullptr) return;
      if (!node.get<std::string>("uploadId", "").empty()) {
        response = &node;
        return;
      }
      for (const auto& child : node) find_response(child.second);
    };
    find_response(root);
    if (response == nullptr) {
      const std::regex upload_id_pattern("\"uploadId\"\\s*:\\s*\"([^\"]+)\"",
                                         std::regex::icase);
      std::smatch upload_id_match;
      if (!std::regex_search(body, upload_id_match, upload_id_pattern) ||
          upload_id_match.size() <= 1) {
        return false;
      }
      status.upload_id = upload_id_match[1].str();
      long numeric_value = 0;
      const std::regex chunk_size_pattern("\"chunkSize\"\\s*:\\s*\"?([0-9]+)\"?",
                                          std::regex::icase);
      const std::regex total_chunks_pattern("\"totalChunks\"\\s*:\\s*\"?([0-9]+)\"?",
                                            std::regex::icase);
      std::smatch numeric_match;
      if (std::regex_search(body, numeric_match, chunk_size_pattern) &&
          numeric_match.size() > 1) {
        numeric_value = std::stol(numeric_match[1].str());
        status.chunk_size = numeric_value > 0 ? static_cast<std::size_t>(numeric_value) : 0U;
      }
      if (std::regex_search(body, numeric_match, total_chunks_pattern) &&
          numeric_match.size() > 1) {
        numeric_value = std::stol(numeric_match[1].str());
        status.total_chunks = numeric_value > 0 ? static_cast<int>(numeric_value) : 0;
      }
      return !status.upload_id.empty();
    }
    status.upload_id = response->get<std::string>("uploadId", "");
    status.chunk_size = response->get<std::size_t>("chunkSize", 0U);
    status.total_chunks = response->get<int>("totalChunks", 0);
    status.uploaded_chunks.clear();
    const auto chunks = response->get_child_optional("uploadedChunks");
    if (chunks) {
      for (const auto& item : *chunks) {
        status.uploaded_chunks.insert(item.second.get_value<int>());
      }
    }
    return !status.upload_id.empty();
  } catch (const std::exception&) {
    return false;
  }
}

struct RemoteTreeNode {
  std::string id;
  std::string parent_id;
  std::string name;
  std::string code;
  int type{-1};
};

void collectRemoteTreeNodes(const boost::property_tree::ptree& tree,
                            const std::string& inherited_parent,
                            std::vector<RemoteTreeNode>& nodes) {
  const std::string id = tree.get<std::string>("id", tree.get<std::string>("key", ""));
  const int type = tree.get<int>("type", -1);
  std::string next_parent = inherited_parent;
  if (!id.empty() && type >= 0) {
    RemoteTreeNode node;
    node.id = id;
    node.parent_id = nullableJsonString(tree.get<std::string>("parentId", ""));
    if (node.parent_id.empty()) node.parent_id = inherited_parent;
    node.name = type == 5
                    ? tree.get<std::string>("fileName", tree.get<std::string>("name", ""))
                    : tree.get<std::string>("name", "");
    node.code = nullableJsonString(tree.get<std::string>("code", ""));
    node.type = type;
    nodes.push_back(node);
    if (type == 3) next_parent = id;
  }
  for (const auto& child : tree) {
    if (child.first == "children" || child.first.empty() ||
        child.first == "result" || child.first == "data") {
      collectRemoteTreeNodes(child.second, next_parent, nodes);
    }
  }
}

bool parseRemoteTree(const std::string& body,
                     std::vector<RemoteTreeNode>& nodes,
                     const std::string& scoped_parent_id = "") {
  try {
    std::istringstream input(body);
    boost::property_tree::ptree root;
    boost::property_tree::read_json(input, root);
    collectRemoteTreeNodes(root, scoped_parent_id, nodes);
    return true;
  } catch (const std::exception&) {
    return false;
  }
}

bool safeFileName(const std::string& value) {
  return !value.empty() && value != "." && value != ".." &&
         value.find('/') == std::string::npos && value.find('\\') == std::string::npos &&
         value.find('\0') == std::string::npos;
}

bool ensureDirectory(const std::string& path) {
  if (path.empty()) return false;
  std::string current;
  for (char ch : path) {
    current.push_back(ch);
    if (ch == '/') ::mkdir(current.c_str(), 0755);
  }
  return ::mkdir(path.c_str(), 0755) == 0 || errno == EEXIST;
}

bool listLocalDirectory(const std::string& directory,
                        std::vector<std::string>& directories,
                        std::vector<std::string>& files) {
  DIR* handle = ::opendir(directory.c_str());
  if (handle == nullptr) return false;
  while (dirent* entry = ::readdir(handle)) {
    const std::string name(entry->d_name);
    if (name == "." || name == ".." || !safeFileName(name)) continue;
    const std::string path = directory + "/" + name;
    struct stat info{};
    if (::lstat(path.c_str(), &info) != 0 || S_ISLNK(info.st_mode)) continue;
    if (S_ISDIR(info.st_mode)) directories.push_back(name);
    else if (S_ISREG(info.st_mode)) files.push_back(name);
  }
  ::closedir(handle);
  std::sort(directories.begin(), directories.end());
  std::sort(files.begin(), files.end());
  return true;
}

std::string createdFolderId(const FileManagementResult& result) {
  if (!result.result_id.empty()) return result.result_id;
  return jsonString(result.response_body, "id");
}

bool removeTree(const std::string& path) {
  struct stat info{};
  if (::lstat(path.c_str(), &info) != 0) return errno == ENOENT;
  if (!S_ISDIR(info.st_mode) || S_ISLNK(info.st_mode)) return ::remove(path.c_str()) == 0;
  DIR* handle = ::opendir(path.c_str());
  if (handle == nullptr) return false;
  bool ok = true;
  while (dirent* entry = ::readdir(handle)) {
    const std::string name(entry->d_name);
    if (name == "." || name == "..") continue;
    ok = removeTree(path + "/" + name) && ok;
  }
  ::closedir(handle);
  return ::rmdir(path.c_str()) == 0 && ok;
}

bool parseFileListPage(const std::string& body, FileListPage& page) {
  try {
    std::istringstream input(body);
    boost::property_tree::ptree root;
    boost::property_tree::read_json(input, root);
    auto payload = root.get_child_optional("data");
    if (!payload) payload = root.get_child_optional("result");
    if (!payload) return false;
    page.total_rows = payload->get<int>("totalRows", 0);
    auto rows = payload->get_child_optional("dataList");
    if (!rows) return true;
    for (const auto& item : *rows) {
      const std::string id = item.second.get<std::string>("id", "");
      const std::string name = item.second.get<std::string>(
          "fileFullName", item.second.get<std::string>("fileName", ""));
      const std::string download_url = nullableJsonString(
          item.second.get<std::string>("downloadUrl", ""));
      if (!id.empty() && !name.empty()) {
        page.files.push_back(FileListEntry{id, name, download_url});
      }
    }
    return true;
  } catch (const std::exception&) {
    return false;
  }
}

void logHttpRequestStart(const std::string& operation,
                         const std::string& method,
                         const std::string& url,
                         bool authenticated,
                         std::size_t request_bytes) {
  ROS_INFO_STREAM("File management HTTP request start: operation=" << operation
                  << " method=" << method
                  << " url=" << url
                  << " authenticated=" << (authenticated ? "true" : "false")
                  << " request_bytes=" << request_bytes);
}

void logHttpRequestDone(const std::string& operation,
                        const std::string& url,
                        CURLcode curl_code,
                        long http_status,
                        double connect_seconds,
                        double total_seconds,
                        std::size_t response_bytes,
                        const FileManagementResult& result) {
  std::ostringstream message;
  message << "File management HTTP request done: operation=" << operation
          << " url=" << url
          << " success=" << (result.success ? "true" : "false")
          << " http_status=" << http_status
          << " curl_code=" << static_cast<int>(curl_code)
          << " connect_ms=" << connect_seconds * 1000.0
          << " total_ms=" << total_seconds * 1000.0
          << " response_bytes=" << response_bytes;
  if (result.has_platform_code) {
    message << " platform_code=" << result.platform_code;
  }
  message << " message=" << result.message;
  if (result.success) {
    ROS_INFO_STREAM(message.str());
  } else {
    ROS_WARN_STREAM(message.str());
  }
}

}  // namespace

FileManagementClient::FileManagementClient(ros::NodeHandle& nh) {
  std::call_once(curl_init_once, initializeCurl);
  nh.param<bool>("file_management_enabled", enabled_, false);
  nh.param<std::string>("file_management_base_url", base_url_, base_url_);
  nh.param<std::string>("file_management_allowed_root", allowed_root_, "temp");
  std::string persist_state_dir;
  nh.param<std::string>("persist_state_dir", persist_state_dir, "temp/tile_scheduler_state");
  if (allowed_root_ == "temp" && !persist_state_dir.empty() && persist_state_dir.front() == '/') {
    const std::size_t separator = persist_state_dir.find_last_of('/');
    if (separator != std::string::npos && separator > 0U) {
      allowed_root_ = persist_state_dir.substr(0, separator);
    }
  }
  nh.param<int>("file_management_timeout_sec", timeout_sec_, 300);
  int chunk_threshold_mb = 10;
  int chunk_size_mb = 5;
  nh.param<int>("file_management_chunk_threshold_mb", chunk_threshold_mb, 10);
  nh.param<int>("file_management_chunk_size_mb", chunk_size_mb, 5);
  nh.param<int>("file_management_upload_retry_count", upload_retry_count_, 3);
  nh.param<double>("file_management_upload_retry_delay_sec", upload_retry_delay_sec_, 2.0);
  base_url_ = stripTrailingSlash(trim(base_url_));
  timeout_sec_ = std::max(1, timeout_sec_);
  chunk_threshold_mb = std::max(1, chunk_threshold_mb);
  chunk_size_mb = std::max(1, chunk_size_mb);
  chunk_upload_threshold_bytes_ = static_cast<std::size_t>(chunk_threshold_mb) * 1024U * 1024U;
  chunk_upload_size_bytes_ = static_cast<std::size_t>(chunk_size_mb) * 1024U * 1024U;
  upload_retry_count_ = std::max(1, upload_retry_count_);
  upload_retry_delay_sec_ = std::max(0.0, upload_retry_delay_sec_);
  ROS_INFO_STREAM("File management client " << (enabled_ ? "enabled" : "disabled")
                  << ": base_url=" << base_url_ << " allowed_root=" << allowed_root_
                  << " auth=mqtt_request_token"
                  << " chunk_threshold_bytes=" << chunk_upload_threshold_bytes_
                  << " chunk_size_bytes=" << chunk_upload_size_bytes_
                  << " upload_retry_count=" << upload_retry_count_);
}

FileManagementClient::FileManagementClient(std::string base_url,
                                           std::string jwt,
                                           std::string allowed_root,
                                           int timeout_sec,
                                           bool auto_fetch_token)
    : enabled_(true),
      base_url_(stripTrailingSlash(trim(std::move(base_url)))),
      allowed_root_(std::move(allowed_root)),
      timeout_sec_(std::max(1, timeout_sec)) {
  std::call_once(curl_init_once, initializeCurl);
  (void)auto_fetch_token;
  setRequestToken(jwt);
}

void FileManagementClient::setRequestToken(const std::string& token) {
  request_jwt = trim(token);
}

FileManagementResult FileManagementClient::parseResult(long http_status,
                                                        const std::string& body,
                                                        const std::string& curl_error) {
  FileManagementResult result;
  result.http_status = http_status;
  result.response_body = body;
  if (!curl_error.empty()) {
    result.message = curl_error;
    return result;
  }
  const bool http_ok = http_status >= 200 && http_status < 300;
  long platform_code = 0;
  if (jsonInteger(body, "code", platform_code)) {
    result.has_platform_code = true;
    result.platform_code = platform_code;
    const bool platform_code_ok = platform_code == 0 || platform_code == 200;
    result.success = http_ok && platform_code_ok && jsonSuccess(body, true);
  } else {
    result.success = jsonSuccess(body, http_ok) && http_ok;
  }
  result.message = jsonString(body, "message");
  if (result.message.empty()) {
    result.message = jsonString(body, "msg");
  }
  result.result_id = jsonString(body, "result");
  if (result.result_id.empty()) {
    result.result_id = jsonString(body, "data");
  }
  if (result.message.empty()) {
    result.message = result.success ? "ok" : "HTTP " + std::to_string(http_status);
  }
  return result;
}

bool FileManagementClient::ensureAuthToken(FileManagementResult& failure) {
  if (!request_jwt.empty()) {
    return true;
  }
  failure.message = "file management token is unavailable";
  return false;
}

FileManagementResult FileManagementClient::performJsonPost(const std::string& endpoint,
                                                            const std::string& json,
                                                            bool requires_auth) {
  FileManagementResult auth_failure;
  if (requires_auth && !ensureAuthToken(auth_failure)) {
    return auth_failure;
  }
  CURL* curl = curl_easy_init();
  if (curl == nullptr) {
    return parseResult(0, "", "curl_easy_init failed");
  }
  std::string response;
  char error_buffer[CURL_ERROR_SIZE]{};
  struct curl_slist* headers = nullptr;
  headers = curl_slist_append(headers, "Content-Type: application/json");
  if (requires_auth) {
    headers = curl_slist_append(headers, ("Authorization: " + request_jwt).c_str());
  }
  const std::string url = base_url_ + endpoint;
  logHttpRequestStart(endpoint, "POST", url, requires_auth, json.size());
  curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
  curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
  curl_easy_setopt(curl, CURLOPT_POST, 1L);
  curl_easy_setopt(curl, CURLOPT_POSTFIELDS, json.data());
  curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, static_cast<long>(json.size()));
  curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, appendResponse);
  curl_easy_setopt(curl, CURLOPT_WRITEDATA, &response);
  curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec_);
  curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min(timeout_sec_, 10));
  curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
  curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
  const CURLcode code = curl_easy_perform(curl);
  long http_status = 0;
  double connect_seconds = 0.0;
  double total_seconds = 0.0;
  curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &http_status);
  curl_easy_getinfo(curl, CURLINFO_CONNECT_TIME, &connect_seconds);
  curl_easy_getinfo(curl, CURLINFO_TOTAL_TIME, &total_seconds);
  curl_slist_free_all(headers);
  curl_easy_cleanup(curl);
  FileManagementResult result = parseResult(http_status, response, code == CURLE_OK ? "" : error_buffer);
  logHttpRequestDone(endpoint, url, code, http_status, connect_seconds, total_seconds,
                     response.size(), result);
  return result;
}

FileManagementResult FileManagementClient::getDocumentTree(const std::string& project_id,
                                                             const std::string& parent_id) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  std::ostringstream json;
  json << "{\"projectId\":"
       << (project_id.empty() ? "null" : "\"" + jsonEscape(project_id) + "\"")
       << ",\"parentId\":"
       << (parent_id.empty() ? "null" : "\"" + jsonEscape(parent_id) + "\"") << "}";
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performJsonPost("/api/app/GetAllFileDocumentTree", json.str(), true);
}

bool FileManagementClient::loadProjectRootFolderCache(
    const std::string& project_id,
    std::string& root_folder_id) const {
  root_folder_id.clear();
  const std::string cache_path = allowed_root_ + "/.file_management_folder_cache/" +
                                 stableCacheFileName(project_id);
  try {
    boost::property_tree::ptree root;
    boost::property_tree::read_json(cache_path, root);
    if (root.get<std::string>("projectId", "") != project_id) return false;
    root_folder_id = root.get<std::string>("rootFolderId", "");
    return !root_folder_id.empty();
  } catch (const std::exception&) {
    return false;
  }
}

void FileManagementClient::saveProjectRootFolderCache(
    const std::string& project_id,
    const std::string& root_folder_id) const {
  if (project_id.empty() || root_folder_id.empty()) return;
  const std::string directory = allowed_root_ + "/.file_management_folder_cache";
  if (!ensureDirectory(directory)) {
    ROS_WARN_STREAM("Failed to create project root folder cache directory: " << directory);
    return;
  }
  const std::string cache_path = directory + "/" + stableCacheFileName(project_id);
  const std::string temporary = cache_path + ".tmp";
  boost::property_tree::ptree root;
  root.put("projectId", project_id);
  root.put("rootFolderId", root_folder_id);
  try {
    boost::property_tree::write_json(temporary, root, std::locale(), false);
  } catch (const std::exception& error) {
    ::remove(temporary.c_str());
    ROS_WARN_STREAM("Failed to write project root folder cache: " << error.what());
    return;
  }
  if (::rename(temporary.c_str(), cache_path.c_str()) != 0) {
    ::remove(temporary.c_str());
    ROS_WARN_STREAM("Failed to replace project root folder cache: " << cache_path);
    return;
  }
  ROS_INFO_STREAM("Project root folder cache updated: project_id=" << project_id
                  << " parent_id=" << root_folder_id << " file=" << cache_path);
}

void FileManagementClient::clearProjectRootFolderCache(const std::string& project_id) const {
  if (project_id.empty()) return;
  const std::string cache_path = allowed_root_ + "/.file_management_folder_cache/" +
                                 stableCacheFileName(project_id);
  ::remove(cache_path.c_str());
}

FileManagementResult FileManagementClient::getProjectDocumentTree(
    const std::string& project_id,
    std::string& root_folder_id,
    bool force_full_refresh) {
  root_folder_id.clear();
  std::string cached_root_id;
  if (!force_full_refresh && loadProjectRootFolderCache(project_id, cached_root_id)) {
    FileManagementResult scoped = getDocumentTree(project_id, cached_root_id);
    std::vector<RemoteTreeNode> scoped_nodes;
    if (scoped.success && parseRemoteTree(scoped.response_body, scoped_nodes, cached_root_id) &&
        !scoped_nodes.empty()) {
      root_folder_id = cached_root_id;
      ROS_INFO_STREAM("Project document tree cache hit: project_id=" << project_id
                      << " parent_id=" << cached_root_id
                      << " nodes=" << scoped_nodes.size());
      return scoped;
    }
    ROS_WARN_STREAM("Project root folder cache invalid; refreshing full document tree: project_id="
                    << project_id << " parent_id=" << cached_root_id
                    << " query_success=" << (scoped.success ? "true" : "false"));
    clearProjectRootFolderCache(project_id);
  }

  FileManagementResult full = getDocumentTree(project_id, "");
  if (!full.success) return full;
  std::vector<RemoteTreeNode> nodes;
  if (!parseRemoteTree(full.response_body, nodes)) {
    return parseResult(0, full.response_body, "failed to parse full project folder tree");
  }
  for (const auto& node : nodes) {
    if (node.type != 3 || node.code != "tilecarrier-project-root") continue;
    if (!root_folder_id.empty() && root_folder_id != node.id) {
      return parseResult(0, full.response_body,
                         "multiple TileCarrier project root folders found");
    }
    root_folder_id = node.id;
  }
  if (!root_folder_id.empty()) saveProjectRootFolderCache(project_id, root_folder_id);
  ROS_INFO_STREAM("Project document tree full refresh: project_id=" << project_id
                  << " root_folder_id="
                  << (root_folder_id.empty() ? "<not_found>" : root_folder_id)
                  << " nodes=" << nodes.size());
  return full;
}

FileManagementResult FileManagementClient::addFileFolder(const std::string& project_id,
                                                          const std::string& parent_id,
                                                          const std::string& name,
                                                          const std::string& code,
                                                          int order_num) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  if (project_id.empty() || name.empty()) {
    return parseResult(0, "", "projectId and name are required");
  }
  std::ostringstream json;
  json << "{\"projectId\":\"" << jsonEscape(project_id) << "\","
       << "\"parentId\":"
       << (parent_id.empty() ? "null" : "\"" + jsonEscape(parent_id) + "\"") << ","
       << "\"name\":\"" << jsonEscape(name) << "\","
       << "\"code\":" << (code.empty() ? "null" : "\"" + jsonEscape(code) + "\"") << ","
       << "\"type\":3,\"orderNum\":" << std::max(0, order_num) << "}";
  std::lock_guard<std::mutex> lock(request_mutex_);
  FileManagementResult result =
      performJsonPost("/api/app/AddFileFolder", json.str(), true);
  if (result.success) {
    // AddFileFolder returns the newly created folder ID directly in top-level data.
    const std::string folder_id = jsonString(result.response_body, "data");
    if (!folder_id.empty()) result.result_id = folder_id;
    ROS_INFO_STREAM("File folder create result: project_id=" << project_id
                    << " parent_id=" << (parent_id.empty() ? "<root>" : parent_id)
                    << " name=" << name
                    << " folder_id="
                    << (result.result_id.empty() ? "<missing>" : result.result_id));
  }
  return result;
}

FileManagementResult FileManagementClient::getFolderTree(const std::string& project_id) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  const std::string json = project_id.empty()
                               ? "{\"projectId\":null}"
                               : "{\"projectId\":\"" + jsonEscape(project_id) + "\"}";
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performJsonPost("/api/app/GetAllFileFloderTreeList", json, true);
}

FileManagementResult FileManagementClient::getFilesByFolder(const std::string& project_id,
                                                             const std::string& region_id,
                                                             int page_index,
                                                             int page_size,
                                                             const std::string& file_full_name) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  if (project_id.empty() || region_id.empty()) {
    return parseResult(0, "", "projectId and regionId are required");
  }
  std::ostringstream json;
  json << "{\"projectId\":\"" << jsonEscape(project_id) << "\","
       << "\"regionId\":\"" << jsonEscape(region_id) << "\","
       << "\"pageIndex\":" << std::max(1, page_index) << ","
       << "\"pageSize\":" << std::max(1, std::min(200, page_size)) << ","
       << "\"totalCount\":0,"
       << "\"fileFullName\":"
       << (file_full_name.empty() ? "null" : "\"" + jsonEscape(file_full_name) + "\"") << "}";
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performJsonPost("/api/app/GetFileListByFloder", json.str(), true);
}

FileContentResult FileManagementClient::performBinaryGet(const std::string& endpoint) {
  FileContentResult output;
  FileManagementResult auth_failure;
  if (!ensureAuthToken(auth_failure)) {
    output.request = auth_failure;
    return output;
  }
  CURL* curl = curl_easy_init();
  if (curl == nullptr) {
    output.request = parseResult(0, "", "curl_easy_init failed");
    return output;
  }
  std::string response;
  char error_buffer[CURL_ERROR_SIZE]{};
  struct curl_slist* headers = nullptr;
  headers = curl_slist_append(headers, ("Authorization: " + request_jwt).c_str());
  const bool absolute_url = endpoint.compare(0, 7, "http://") == 0 ||
                            endpoint.compare(0, 8, "https://") == 0;
  const std::string url = absolute_url ? endpoint : base_url_ + endpoint;
  logHttpRequestStart(endpoint, "GET", url, true, 0);
  curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
  curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
  curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, appendResponse);
  curl_easy_setopt(curl, CURLOPT_WRITEDATA, &response);
  curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec_);
  curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min(timeout_sec_, 10));
  curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
  curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
  const CURLcode curl_code = curl_easy_perform(curl);
  long http_status = 0;
  double connect_seconds = 0.0;
  double total_seconds = 0.0;
  char* content_type = nullptr;
  curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &http_status);
  curl_easy_getinfo(curl, CURLINFO_CONNECT_TIME, &connect_seconds);
  curl_easy_getinfo(curl, CURLINFO_TOTAL_TIME, &total_seconds);
  curl_easy_getinfo(curl, CURLINFO_CONTENT_TYPE, &content_type);
  output.content_type = content_type == nullptr ? "application/octet-stream" : content_type;
  curl_slist_free_all(headers);
  curl_easy_cleanup(curl);
  const bool http_ok = curl_code == CURLE_OK && http_status >= 200 && http_status < 300;
  if (http_ok) {
    output.request.success = true;
    output.request.http_status = http_status;
    output.request.message = "ok";
    output.content.assign(response.begin(), response.end());
  } else {
    output.request = parseResult(http_status, response, curl_code == CURLE_OK ? "" : error_buffer);
  }
  logHttpRequestDone(endpoint, url, curl_code, http_status, connect_seconds, total_seconds,
                     response.size(), output.request);
  return output;
}

FileContentResult FileManagementClient::getFileContent(const std::string& code, bool is_thumbnail) {
  FileContentResult output;
  if (!enabled_) {
    output.request = parseResult(0, "", "file management is disabled");
    return output;
  }
  if (code.empty() || code.find_first_not_of("0123456789abcdefABCDEF-") != std::string::npos) {
    output.request = parseResult(0, "", "file code is invalid");
    return output;
  }
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performBinaryGet("/api/app/file/" + code + "/" + (is_thumbnail ? "true" : "false"));
}

FileManagementResult FileManagementClient::getFileDownloadUrl(const std::string& file_id) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  if (file_id.empty()) {
    return parseResult(0, "", "file id is empty");
  }
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performJsonPost("/api/app/GetFileDownloadUrl",
                         "{\"id\":\"" + jsonEscape(file_id) + "\"}", true);
}

bool FileManagementClient::isAllowedFile(const std::string& file_path, std::string& resolved_path) const {
  char file_real[PATH_MAX]{};
  char root_real[PATH_MAX]{};
  if (::realpath(file_path.c_str(), file_real) == nullptr ||
      ::realpath(allowed_root_.c_str(), root_real) == nullptr) {
    return false;
  }
  struct stat info{};
  if (::stat(file_real, &info) != 0 || !S_ISREG(info.st_mode)) {
    return false;
  }
  const std::string file(file_real);
  std::string root(root_real);
  if (!root.empty() && root.back() != '/') {
    root.push_back('/');
  }
  if (file.compare(0, root.size(), root) != 0) {
    return false;
  }
  resolved_path = file;
  return true;
}

FileManagementResult FileManagementClient::uploadFileToFolder(const std::string& file_path,
                                                               const std::string& region_id,
                                                               bool overwrite, const std::string& remote_name, const std::string& map_id) {
  if (!enabled_) return parseResult(0, "", "file management is disabled");
  if (region_id.empty()) return parseResult(0, "", "RegionId is empty");
  std::string resolved_path;
  if (!isAllowedFile(file_path, resolved_path)) {
    return parseResult(0, "", "file is missing or outside file_management_allowed_root");
  }
  struct stat file_info{};
  if (::stat(resolved_path.c_str(), &file_info) != 0 || file_info.st_size <= 0) {
    return parseResult(0, "", "upload file is empty or unavailable");
  }
  const std::size_t file_size = static_cast<std::size_t>(file_info.st_size);
  if (file_size >= chunk_upload_threshold_bytes_ && (map_id.empty() || fileNameFromPath(resolved_path) != "map.yaml")) {
    return uploadFileInChunks(resolved_path, region_id, overwrite, file_size, remote_name, map_id);
  }

  FileManagementResult result;
  for (int attempt = 1; attempt <= upload_retry_count_; ++attempt) {
    result = uploadFileToFolderOnce(resolved_path, region_id, overwrite, remote_name, map_id);
    if (result.success) return result;
    ROS_WARN_STREAM("Direct file upload attempt failed: file=" << resolved_path
                    << " attempt=" << attempt << "/" << upload_retry_count_
                    << " message=" << result.message);
    if (attempt < upload_retry_count_ && upload_retry_delay_sec_ > 0.0) {
      ros::WallDuration(upload_retry_delay_sec_).sleep();
    }
  }
  result.message = "direct upload failed after " + std::to_string(upload_retry_count_) +
                   " attempts: " + result.message;
  return result;
}

FileManagementResult FileManagementClient::uploadFileToFolderOnce(
    const std::string& file_path,
    const std::string& region_id,
    bool overwrite, const std::string& remote_name, const std::string& map_id) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  if (region_id.empty()) {
    return parseResult(0, "", "RegionId is empty");
  }
  std::string resolved_path;
  if (!isAllowedFile(file_path, resolved_path)) {
    return parseResult(0, "", "file is missing or outside file_management_allowed_root");
  }

  std::lock_guard<std::mutex> lock(request_mutex_);
  FileManagementResult auth_failure;
  if (!ensureAuthToken(auth_failure)) {
    return auth_failure;
  }
  CURL* curl = curl_easy_init();
  if (curl == nullptr) {
    return parseResult(0, "", "curl_easy_init failed");
  }
  std::string response;
  char error_buffer[CURL_ERROR_SIZE]{};
  struct curl_slist* headers = nullptr;
  headers = curl_slist_append(headers, ("Authorization: " + request_jwt).c_str());
  curl_mime* mime = curl_mime_init(curl);
  curl_mimepart* region_part = curl_mime_addpart(mime);
  curl_mime_name(region_part, "RegionId");
  curl_mime_data(region_part, region_id.c_str(), CURL_ZERO_TERMINATED);
  curl_mimepart* overwrite_part = curl_mime_addpart(mime);
  curl_mime_name(overwrite_part, "Overwrite");
  curl_mime_data(overwrite_part, overwrite ? "true" : "false", CURL_ZERO_TERMINATED);
  curl_mimepart* file_part = curl_mime_addpart(mime);
  curl_mime_name(file_part, "File");
  if (!map_id.empty()) {
    auto part = curl_mime_addpart(mime);
    curl_mime_name(part, "mapId");
    curl_mime_data(part, map_id.c_str(), CURL_ZERO_TERMINATED);
  }
  if (!map_id.empty() && fileNameFromPath(resolved_path) == "map.yaml") {
    std::ifstream input(resolved_path);
    std::ostringstream content;
    content << input.rdbuf();
    auto yaml = content.str();
    const auto pos = yaml.find("image: map.pgm");
    if (pos != std::string::npos) yaml.replace(pos+7, 7, remote_name.substr(0, remote_name.size()-4)+"pgm");
    curl_mime_data(file_part, yaml.data(), yaml.size());
  } else {
    curl_mime_filedata(file_part, resolved_path.c_str());
  }
  curl_mime_filename(file_part, remote_name.empty() ? fileNameFromPath(resolved_path).c_str()
                                                    : remote_name.c_str());

  const std::string url = base_url_ + "/api/app/UploadFileToFolder";
  struct stat file_info{};
  const std::size_t request_bytes = ::stat(resolved_path.c_str(), &file_info) == 0
                                        ? static_cast<std::size_t>(file_info.st_size)
                                        : 0;
  logHttpRequestStart("file_upload", "POST", url, true, request_bytes);
  curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
  curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
  curl_easy_setopt(curl, CURLOPT_MIMEPOST, mime);
  curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, appendResponse);
  curl_easy_setopt(curl, CURLOPT_WRITEDATA, &response);
  curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec_);
  curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min(timeout_sec_, 10));
  curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
  curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
  const CURLcode code = curl_easy_perform(curl);
  long http_status = 0;
  double connect_seconds = 0.0;
  double total_seconds = 0.0;
  curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &http_status);
  curl_easy_getinfo(curl, CURLINFO_CONNECT_TIME, &connect_seconds);
  curl_easy_getinfo(curl, CURLINFO_TOTAL_TIME, &total_seconds);
  curl_mime_free(mime);
  curl_slist_free_all(headers);
  curl_easy_cleanup(curl);
  FileManagementResult result = parseResult(http_status, response, code == CURLE_OK ? "" : error_buffer);
  if (result.result_id.empty()) result.result_id = jsonString(response, "fileId");
  if (result.result_id.empty()) result.result_id = jsonString(response, "id");
  logHttpRequestDone("file_upload", url, code, http_status, connect_seconds, total_seconds,
                     response.size(), result);
  return result;
}

FileManagementResult FileManagementClient::uploadChunkOnce(
    const std::string& file_path,
    const std::string& upload_id,
    int chunk_index,
    std::size_t offset,
    std::size_t size) {
  std::ifstream input(file_path, std::ios::in | std::ios::binary);
  if (!input || !input.seekg(static_cast<std::streamoff>(offset))) {
    return parseResult(0, "", "failed to seek upload file for chunk");
  }
  std::vector<char> chunk(size);
  input.read(chunk.data(), static_cast<std::streamsize>(size));
  if (input.gcount() != static_cast<std::streamsize>(size)) {
    return parseResult(0, "", "failed to read complete upload chunk");
  }

  std::lock_guard<std::mutex> lock(request_mutex_);
  FileManagementResult auth_failure;
  if (!ensureAuthToken(auth_failure)) return auth_failure;
  CURL* curl = curl_easy_init();
  if (curl == nullptr) return parseResult(0, "", "curl_easy_init failed");

  std::string response;
  char error_buffer[CURL_ERROR_SIZE]{};
  struct curl_slist* headers = nullptr;
  headers = curl_slist_append(headers, ("Authorization: " + request_jwt).c_str());
  curl_mime* mime = curl_mime_init(curl);
  curl_mimepart* upload_id_part = curl_mime_addpart(mime);
  curl_mime_name(upload_id_part, "uploadId");
  curl_mime_data(upload_id_part, upload_id.c_str(), CURL_ZERO_TERMINATED);
  curl_mimepart* chunk_index_part = curl_mime_addpart(mime);
  curl_mime_name(chunk_index_part, "chunkIndex");
  const std::string chunk_index_text = std::to_string(chunk_index);
  curl_mime_data(chunk_index_part, chunk_index_text.c_str(), CURL_ZERO_TERMINATED);
  curl_mimepart* file_part = curl_mime_addpart(mime);
  curl_mime_name(file_part, "file");
  const std::string chunk_name = fileNameFromPath(file_path) + ".part" + chunk_index_text;
  curl_mime_filename(file_part, chunk_name.c_str());
  curl_mime_data(file_part, chunk.data(), chunk.size());

  const std::string url = base_url_ + "/api/app/UploadChunk";
  const std::string operation = "chunk_upload[" + chunk_index_text + "]";
  logHttpRequestStart(operation, "POST", url, true, size);
  curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
  curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
  curl_easy_setopt(curl, CURLOPT_MIMEPOST, mime);
  curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, appendResponse);
  curl_easy_setopt(curl, CURLOPT_WRITEDATA, &response);
  curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_sec_);
  curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min(timeout_sec_, 10));
  curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
  curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
  const CURLcode code = curl_easy_perform(curl);
  long http_status = 0;
  double connect_seconds = 0.0;
  double total_seconds = 0.0;
  curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &http_status);
  curl_easy_getinfo(curl, CURLINFO_CONNECT_TIME, &connect_seconds);
  curl_easy_getinfo(curl, CURLINFO_TOTAL_TIME, &total_seconds);
  curl_mime_free(mime);
  curl_slist_free_all(headers);
  curl_easy_cleanup(curl);
  FileManagementResult result =
      parseResult(http_status, response, code == CURLE_OK ? "" : error_buffer);
  logHttpRequestDone(operation, url, code, http_status, connect_seconds, total_seconds,
                     response.size(), result);
  return result;
}

FileManagementResult FileManagementClient::uploadFileInChunks(
    const std::string& file_path,
    const std::string& region_id,
    bool overwrite,
    std::size_t file_size, const std::string& remote_name, const std::string& map_id) {
  const auto post_with_retry = [&](const std::string& endpoint,
                                   const std::string& json) {
    FileManagementResult result;
    for (int attempt = 1; attempt <= upload_retry_count_; ++attempt) {
      {
        std::lock_guard<std::mutex> lock(request_mutex_);
        result = performJsonPost(endpoint, json, true);
      }
      if (result.success) return result;
      ROS_WARN_STREAM("Chunk upload API attempt failed: endpoint=" << endpoint
                      << " attempt=" << attempt << "/" << upload_retry_count_
                      << " message=" << result.message);
      if (attempt < upload_retry_count_ && upload_retry_delay_sec_ > 0.0) {
        ros::WallDuration(upload_retry_delay_sec_).sleep();
      }
    }
    return result;
  };

  ChunkUploadStatus session;
  const auto query_status = [&]() {
    const std::string json = "{\"uploadId\":\"" + jsonEscape(session.upload_id) + "\"}";
    FileManagementResult status_result =
        post_with_retry("/api/app/GetChunkUploadStatus", json);
    if (!status_result.success) return status_result;
    ChunkUploadStatus refreshed;
    if (!parseChunkUploadStatus(status_result.response_body, refreshed) ||
        refreshed.upload_id != session.upload_id) {
      return parseResult(status_result.http_status, status_result.response_body,
                         "failed to parse chunk upload status response");
    }
    if (refreshed.chunk_size == 0U) refreshed.chunk_size = session.chunk_size;
    if (refreshed.total_chunks <= 0) refreshed.total_chunks = session.total_chunks;
    session = std::move(refreshed);
    return status_result;
  };

  struct stat file_info{};
  if (::stat(file_path.c_str(), &file_info) != 0) {
    return parseResult(0, "", "failed to stat file for chunk upload session");
  }
  const std::string session_path = chunkSessionPath(allowed_root_, file_path, remote_name.empty() ? region_id : region_id + "/" + remote_name);
  PersistedChunkUpload persisted;
  bool resumed = false;
  if (loadChunkSession(session_path, persisted)) {
    const bool same_file = persisted.file_path == file_path &&
                           persisted.region_id == region_id &&
                           persisted.file_size == file_size &&
                           persisted.modified_time == static_cast<std::int64_t>(file_info.st_mtime) &&
                           persisted.overwrite == overwrite;
    if (same_file) {
      session.upload_id = persisted.upload_id;
      FileManagementResult resume_status = query_status();
      if (resume_status.success) {
        resumed = true;
        ROS_INFO_STREAM("Chunked file upload resumed: file=" << file_path
                        << " upload_id=" << session.upload_id
                        << " uploaded_chunks=" << session.uploaded_chunks.size()
                        << "/" << session.total_chunks);
      } else if (resume_status.http_status >= 200 && resume_status.http_status < 300) {
        ROS_WARN_STREAM("Stored chunk upload session is no longer valid; creating a new session: file="
                        << file_path << " upload_id=" << persisted.upload_id
                        << " message=" << resume_status.message);
        ::remove(session_path.c_str());
        session = ChunkUploadStatus{};
      } else {
        resume_status.message = "failed to query stored chunk upload session; session preserved: " +
                                resume_status.message;
        return resume_status;
      }
    } else {
      ROS_INFO_STREAM("Discarding stale chunk upload session because local file changed: file="
                      << file_path << " upload_id=" << persisted.upload_id);
      ::remove(session_path.c_str());
    }
  }

  FileManagementResult init_result;
  if (!resumed) {
    std::ostringstream init_json;
    init_json << "{\"fileName\":\"" << jsonEscape(remote_name.empty() ? fileNameFromPath(file_path) : remote_name) << "\","
              << (map_id.empty() ? "" : "\"mapId\":\"" + jsonEscape(map_id) + "\",")
              << "\"fileSize\":" << file_size << ","
              << "\"regionId\":\"" << jsonEscape(region_id) << "\","
              << "\"overwrite\":" << (overwrite ? "true" : "false") << ","
              << "\"chunkSize\":" << chunk_upload_size_bytes_ << "}";
    init_result = post_with_retry("/api/app/InitChunkUpload", init_json.str());
    if (!init_result.success) {
      init_result.message = "chunk upload initialization failed: " + init_result.message;
      return init_result;
    }
    if (!parseChunkUploadStatus(init_result.response_body, session)) {
      ROS_WARN_STREAM("Chunk upload initialization response could not be parsed: response="
                      << init_result.response_body);
      return parseResult(init_result.http_status, init_result.response_body,
                         "failed to parse chunk upload initialization response");
    }
    if (session.chunk_size == 0U) session.chunk_size = chunk_upload_size_bytes_;
    if (session.total_chunks <= 0) {
      session.total_chunks = static_cast<int>(
          (file_size + session.chunk_size - 1U) / session.chunk_size);
    }
    persisted.upload_id = session.upload_id;
    persisted.file_path = file_path;
    persisted.region_id = region_id;
    persisted.file_size = file_size;
    persisted.modified_time = static_cast<std::int64_t>(file_info.st_mtime);
    persisted.overwrite = overwrite;
    if (!saveChunkSession(session_path, persisted)) {
      return parseResult(0, "", "failed to persist chunk upload session");
    }
    ROS_INFO_STREAM("Chunked file upload initialized: file=" << file_path
                    << " bytes=" << file_size << " upload_id=" << session.upload_id
                    << " chunk_size=" << session.chunk_size
                    << " total_chunks=" << session.total_chunks
                    << " overwrite=" << (overwrite ? "true" : "false")
                    << " session_file=" << session_path);
  }

  const std::size_t expected_chunks =
      (file_size + session.chunk_size - 1U) / session.chunk_size;
  if (expected_chunks != static_cast<std::size_t>(session.total_chunks)) {
    return parseResult(init_result.http_status, init_result.response_body,
                       "chunk upload session returned inconsistent totalChunks");
  }

  for (int chunk_index = 0; chunk_index < session.total_chunks; ++chunk_index) {
    if (session.uploaded_chunks.count(chunk_index) != 0U) continue;
    const std::size_t offset = static_cast<std::size_t>(chunk_index) * session.chunk_size;
    const std::size_t chunk_size = std::min(session.chunk_size, file_size - offset);
    FileManagementResult chunk_result;
    for (int attempt = 1; attempt <= upload_retry_count_; ++attempt) {
      chunk_result = uploadChunkOnce(file_path, session.upload_id, chunk_index,
                                     offset, chunk_size);
      if (chunk_result.success) break;
      ROS_WARN_STREAM("File chunk upload attempt failed: upload_id=" << session.upload_id
                      << " chunk=" << chunk_index << "/" << session.total_chunks
                      << " attempt=" << attempt << "/" << upload_retry_count_
                      << " message=" << chunk_result.message);
      if (attempt < upload_retry_count_ && upload_retry_delay_sec_ > 0.0) {
        ros::WallDuration(upload_retry_delay_sec_).sleep();
      }
    }
    if (!chunk_result.success) {
      const FileManagementResult status_result = query_status();
      if (!status_result.success || session.uploaded_chunks.count(chunk_index) == 0U) {
        chunk_result.message = "chunk " + std::to_string(chunk_index) +
                               " failed after retries: " + chunk_result.message;
        return chunk_result;
      }
      ROS_WARN_STREAM("Chunk response failed but server status confirms upload: upload_id="
                      << session.upload_id << " chunk=" << chunk_index);
    } else {
      session.uploaded_chunks.insert(chunk_index);
    }
    const double progress = 100.0 * static_cast<double>(session.uploaded_chunks.size()) /
                            static_cast<double>(session.total_chunks);
    ROS_INFO_STREAM("Chunked file upload progress: file=" << file_path
                    << " uploaded_chunks=" << session.uploaded_chunks.size()
                    << "/" << session.total_chunks << " progress=" << progress);
  }

  FileManagementResult status_result = query_status();
  if (!status_result.success) {
    status_result.message = "chunk upload status verification failed: " + status_result.message;
    return status_result;
  }
  if (session.uploaded_chunks.size() != static_cast<std::size_t>(session.total_chunks)) {
    status_result.success = false;
    status_result.message = "chunk upload verification found missing chunks";
    return status_result;
  }

  const std::string complete_json =
      "{\"uploadId\":\"" + jsonEscape(session.upload_id) + "\"}";
  FileManagementResult complete_result =
      post_with_retry("/api/app/CompleteChunkUpload", complete_json);
  if (!complete_result.success) {
    complete_result.message = "chunk upload completion failed: " + complete_result.message;
    return complete_result;
  }
  complete_result.result_id = jsonString(complete_result.response_body, "fileId");
  if (complete_result.result_id.empty()) {
    complete_result.success = false;
    complete_result.message = "chunk upload completion response is missing fileId";
    return complete_result;
  }
  complete_result.message = "chunked upload completed";
  ::remove(session_path.c_str());
  ROS_INFO_STREAM("Chunked file upload completed: file=" << file_path
                  << " upload_id=" << session.upload_id
                  << " file_id=" << complete_result.result_id
                  << " chunks=" << session.total_chunks);
  return complete_result;
}

FileManagementResult FileManagementClient::uploadFileToFolderWithPolicy(
    const std::string& file_path,
    const std::string& project_id,
    const std::string& region_id,
    const std::string& same_name_policy) {
  (void)project_id;
  (void)same_name_policy;
  FileManagementResult uploaded = uploadFileToFolder(file_path, region_id, true);
  if (uploaded.success) uploaded.message = "uploaded with same-name overwrite enabled";
  return uploaded;
}

FileManagementResult FileManagementClient::softDeleteFile(const std::string& file_id) {
  if (!enabled_) {
    return parseResult(0, "", "file management is disabled");
  }
  if (file_id.empty()) {
    return parseResult(0, "", "file id is empty");
  }
  std::lock_guard<std::mutex> lock(request_mutex_);
  return performJsonPost("/api/app/SoftDeleteFile",
                         "{\"id\":\"" + jsonEscape(file_id) + "\"}", true);
}

FileManagementResult FileManagementClient::uploadProjectDirectory(
    const std::string& project_id,
    const std::string& local_directory,
    const std::string& same_name_policy,
    const std::map<std::string, std::string>& map_ids) {
  return uploadProjectSubdirectory(
      project_id, local_directory, "", same_name_policy, false, false, map_ids);
}

FileManagementResult FileManagementClient::uploadProjectSubdirectory(
    const std::string& project_id,
    const std::string& local_directory,
    const std::string& remote_relative_directory,
    const std::string& same_name_policy,
    bool resolve_download_urls,
    bool exclude_stcm, const std::map<std::string, std::string>& map_ids) {
  if (!enabled_) return parseResult(0, "", "file management is disabled");
  if (project_id.empty()) return parseResult(0, "", "projectId is required");
  struct stat root_info{};
  if (::stat(local_directory.c_str(), &root_info) != 0 || !S_ISDIR(root_info.st_mode)) {
    return parseResult(0, "", "local upload directory does not exist");
  }

  std::string project_root_id;
  FileManagementResult tree_result = getProjectDocumentTree(project_id, project_root_id);
  if (!tree_result.success) return tree_result;
  std::vector<RemoteTreeNode> nodes;
  if (!parseRemoteTree(tree_result.response_body, nodes)) {
    return parseResult(0, "", "failed to parse project folder tree");
  }
  const bool response_contains_project_root =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == project_root_id;
      });
  if (!project_root_id.empty() && !response_contains_project_root) {
    for (auto& node : nodes) {
      if (node.parent_id.empty()) node.parent_id = project_root_id;
    }
  }

  const std::string root_code = "tilecarrier-project-root";
  std::string remote_root_id = project_root_id;
  if (remote_root_id.empty()) {
    const FileManagementResult created = addFileFolder(
        project_id, "", "TileCarrierProject", root_code, 0);
    if (!created.success) return created;
    remote_root_id = createdFolderId(created);
    if (remote_root_id.empty()) {
      for (int attempt = 0; attempt < 3 && remote_root_id.empty(); ++attempt) {
        if (attempt != 0) ros::WallDuration(0.2).sleep();
        std::string refreshed_root_id;
        FileManagementResult refreshed =
            getProjectDocumentTree(project_id, refreshed_root_id, true);
        if (!refreshed.success) return refreshed;
        std::vector<RemoteTreeNode> refreshed_nodes;
        if (!parseRemoteTree(refreshed.response_body, refreshed_nodes)) {
          return parseResult(0, refreshed.response_body,
                             "failed to parse refreshed project folder tree");
        }
        nodes.swap(refreshed_nodes);
        remote_root_id = refreshed_root_id;
      }
      if (remote_root_id.empty()) {
        return parseResult(0, created.response_body,
                           "folder created but could not be found in refreshed project tree");
      }
      ROS_INFO_STREAM("Resolved created project root folder from refreshed tree: project_id="
                      << project_id << " region_id=" << remote_root_id);
    }
    saveProjectRootFolderCache(project_id, remote_root_id);
    const bool root_already_listed = std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
      return node.id == remote_root_id;
    });
    if (!root_already_listed) {
      nodes.push_back(RemoteTreeNode{remote_root_id, "", "TileCarrierProject", root_code, 3});
    }
  }
  const std::string project_root_folder_id = remote_root_id;
  const bool root_already_listed =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == project_root_folder_id;
      });
  if (!root_already_listed) {
    nodes.push_back(RemoteTreeNode{
        project_root_folder_id, "", "TileCarrierProject", root_code, 3});
  }
  auto refresh_remote_nodes = [&](const std::string& parent_id) -> FileManagementResult {
    FileManagementResult refreshed = getDocumentTree(project_id, parent_id);
    if (!refreshed.success) {
      ROS_WARN_STREAM("Parent-scoped document tree query failed; refreshing full tree once: project_id="
                      << project_id << " parent_id=" << parent_id);
      clearProjectRootFolderCache(project_id);
      std::string refreshed_root_id;
      refreshed = getProjectDocumentTree(project_id, refreshed_root_id, true);
      if (!refreshed.success) return refreshed;
      if (refreshed_root_id != project_root_folder_id) {
        return parseResult(0, refreshed.response_body,
                           "cached project root folder changed during upload");
      }
    }
    std::vector<RemoteTreeNode> refreshed_nodes;
    if (!parseRemoteTree(refreshed.response_body, refreshed_nodes, parent_id)) {
      return parseResult(0, refreshed.response_body,
                         "failed to parse refreshed project folder tree");
    }
    for (const auto& refreshed_node : refreshed_nodes) {
      const auto existing = std::find_if(nodes.begin(), nodes.end(),
                                         [&](const RemoteTreeNode& node) {
                                           return node.id == refreshed_node.id;
                                         });
      if (existing == nodes.end()) {
        nodes.push_back(refreshed_node);
      } else {
        *existing = refreshed_node;
      }
    }
    return refreshed;
  };

  std::string upload_relative_root;
  if (!remote_relative_directory.empty()) {
    std::istringstream path_stream(remote_relative_directory);
    std::string directory;
    while (std::getline(path_stream, directory, '/')) {
      if (directory.empty()) continue;
      if (!safeFileName(directory)) {
        return parseResult(0, "", "invalid remote relative directory");
      }
      std::string remote_id;
      for (const auto& node : nodes) {
        if (node.type == 3 && node.parent_id == remote_root_id && node.name == directory) {
          remote_id = node.id;
          break;
        }
      }
      if (remote_id.empty()) {
        FileManagementResult created =
            addFileFolder(project_id, remote_root_id, directory, "", 0);
        if (!created.success) return created;
        remote_id = createdFolderId(created);
        if (remote_id.empty()) {
          for (int attempt = 0; attempt < 3 && remote_id.empty(); ++attempt) {
            if (attempt != 0) ros::WallDuration(0.2).sleep();
            FileManagementResult refreshed = refresh_remote_nodes(remote_root_id);
            if (!refreshed.success) return refreshed;
            for (const auto& node : nodes) {
              if (node.type == 3 && node.parent_id == remote_root_id &&
                  node.name == directory) {
                remote_id = node.id;
                break;
              }
            }
          }
          if (remote_id.empty()) {
            return parseResult(
                0, created.response_body,
                "upload folder created but could not be found in refreshed project tree: " +
                    directory);
          }
        }
        nodes.push_back(RemoteTreeNode{remote_id, remote_root_id, directory, "", 3});
      }
      remote_root_id = remote_id;
      upload_relative_root = upload_relative_root.empty()
                                 ? directory
                                 : upload_relative_root + "/" + directory;
    }
  }

  (void)same_name_policy;  // The platform uses overwrite for project synchronization.
  // The tablet owns the task metadata index and its legacy directories.
  const auto is_tablet_task_path = [&](const std::string& relative) {
    const auto folder = relative.substr(0, relative.find('/'));
    return relative == "task_index.json" || folder == "Android" ||
           folder == "Android-" + project_root_folder_id;
  };
  int uploaded_files = 0;
  int skipped_stcm_files = 0;
  int created_folders = 0;
  std::set<std::string> local_file_paths;
  const auto is_stcm_path = [](const std::string& path) {
    constexpr const char* suffix = ".stcm";
    constexpr std::size_t suffix_size = 5U;
    return path.size() >= suffix_size &&
           path.compare(path.size() - suffix_size, suffix_size, suffix) == 0;
  };
  struct UploadedFile {
    std::string relative_path;
    std::string file_id;
    std::string download_url;
    std::string map_id;
    std::string remote_name;
    bool download_url_ready{false};
  };
  std::vector<UploadedFile> uploaded_file_list;
  std::function<FileManagementResult(const std::string&, const std::string&, const std::string&)>
      upload_directory;
  upload_directory = [&](const std::string& local,
                         const std::string& remote_parent,
                         const std::string& relative) {
    std::vector<std::string> directories;
    std::vector<std::string> files;
    if (!listLocalDirectory(local, directories, files)) {
      return parseResult(0, "", "failed to enumerate local directory: " + local);
    }
    const auto map_id = mapFolderId(relative);
    const auto identity = map_ids.find(map_id);
    const auto& report_id = identity == map_ids.end() ? map_id : identity->second;
    const bool map_folder = !map_id.empty() && relative == "map_states/" + map_id;
    std::string manifest;
    if (map_folder &&
        (std::find(files.begin(), files.end(), "loc_" + map_id + ".pcd") != files.end() ||
         std::find(files.begin(), files.end(), "plan_" + map_id + ".pcd") != files.end())) {
      std::string error;
      if (!buildMapBundleManifest(local, map_id, manifest, error)) {
        return parseResult(0, "", "incomplete map " + map_id + ": " + error);
      }
    }
    for (const auto& file : files) {
      if (map_folder && file == "map_bundle.json") continue;
      if (exclude_stcm && is_stcm_path(file)) {
        ++skipped_stcm_files;
        ROS_INFO_STREAM("Project map upload skipped STCM: project_id=" << project_id
                        << " path=" << local + "/" + file);
        continue;
      }
      if (!map_id.empty() && file.size() >= 4 && file.compare(file.size()-4, 4, ".pcd") == 0 &&
          file != "loc_" + map_id + ".pcd") continue;
      const auto remote = !map_id.empty() && namedMapAsset(file) ? map_id + "_" + file : file;
      local_file_paths.insert(relative.empty() ? remote : relative + "/" + remote);
      auto uploaded = uploadFileToFolder(local + "/" + file, remote_parent, true, remote, report_id);
      if (!uploaded.success) {
        uploaded.message = "project upload failed at " + file + ": " + uploaded.message;
        return uploaded;
      }
      {
        UploadedFile uploaded_file;
        uploaded_file.relative_path = relative.empty() ? file : relative + "/" + file;
        uploaded_file.map_id = report_id;
        uploaded_file.remote_name = remote;
        uploaded_file.file_id = uploaded.result_id;
        uploaded_file_list.push_back(std::move(uploaded_file));
      }
      ++uploaded_files;
    }
    for (const auto& directory : directories) {
      if (relative.empty() && is_tablet_task_path(directory)) continue;
      std::string remote_id;
      for (const auto& node : nodes) {
        if (node.type == 3 && node.parent_id == remote_parent && node.name == directory) {
          remote_id = node.id;
          break;
        }
      }
      if (remote_id.empty()) {
        FileManagementResult created = addFileFolder(project_id, remote_parent, directory, "", 0);
        if (!created.success) return created;
        remote_id = createdFolderId(created);
        if (remote_id.empty()) {
          for (int attempt = 0; attempt < 3 && remote_id.empty(); ++attempt) {
            if (attempt != 0) ros::WallDuration(0.2).sleep();
            FileManagementResult refreshed = refresh_remote_nodes(remote_parent);
            if (!refreshed.success) return refreshed;
            for (const auto& node : nodes) {
              if (node.type == 3 && node.parent_id == remote_parent && node.name == directory) {
                remote_id = node.id;
                break;
              }
            }
          }
          if (remote_id.empty()) {
            return parseResult(0, created.response_body,
                               "subfolder created but could not be found in refreshed project tree: " +
                                   directory);
          }
          ROS_INFO_STREAM("Resolved created project subfolder from refreshed tree: project_id="
                          << project_id << " parent_id=" << remote_parent
                          << " name=" << directory << " region_id=" << remote_id);
        }
        const bool folder_already_listed =
            std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
              return node.id == remote_id;
            });
        if (!folder_already_listed) {
          nodes.push_back(RemoteTreeNode{remote_id, remote_parent, directory, "", 3});
        }
        ++created_folders;
      }
      const std::string nested_relative = relative.empty() ? directory : relative + "/" + directory;
      FileManagementResult nested = upload_directory(local + "/" + directory, remote_id, nested_relative);
      if (!nested.success) return nested;
    }
    if (!manifest.empty()) {
      // The generated manifest uses the same upload-root check as other files.
      std::string path = allowed_root_ + "/.tilecarrier-map-bundle-XXXXXX";
      const int fd = ::mkstemp(&path[0]);
      if (fd < 0) return parseResult(0, "", "could not stage map checksum manifest");
      FILE* output = ::fdopen(fd, "wb");
      if (!output) {
        ::close(fd);
        ::unlink(path.c_str());
        return parseResult(0, "", "could not open staged map checksum manifest");
      }
      const bool written = ::fwrite(manifest.data(), 1, manifest.size(), output) == manifest.size();
      const bool closed = ::fclose(output) == 0;
      if (!written || !closed) {
        ::unlink(path.c_str());
        return parseResult(0, "", "could not write map checksum manifest");
      }
      const auto remote = map_id + "_map_bundle.json";
      auto uploaded = uploadFileToFolder(path, remote_parent, true, remote, report_id);
      ::unlink(path.c_str());
      if (!uploaded.success) {
        uploaded.message = "project upload failed at map_bundle.json: " + uploaded.message;
        return uploaded;
      }
      local_file_paths.insert(relative + "/" + remote);
      ++uploaded_files;
    }
    FileManagementResult ok;
    ok.success = true;
    ok.http_status = 200;
    ok.message = "ok";
    return ok;
  };

  FileManagementResult result =
      upload_directory(local_directory, remote_root_id, upload_relative_root);
  int removed_stale_files = 0;
  if (result.success) {
    std::map<std::string, std::string> relative_by_remote;
    relative_by_remote[remote_root_id] = upload_relative_root;
    bool progressed = true;
    while (progressed) {
      progressed = false;
      for (const auto& node : nodes) {
        if (node.type != 3 || relative_by_remote.count(node.id) != 0U) continue;
        const auto parent = relative_by_remote.find(node.parent_id);
        if (parent == relative_by_remote.end()) continue;
        relative_by_remote[node.id] = parent->second.empty()
                                             ? node.name
                                             : parent->second + "/" + node.name;
        progressed = true;
      }
    }
    for (const auto& node : nodes) {
      if (node.type != 5 || node.id.empty()) continue;
      const auto parent = relative_by_remote.find(node.parent_id);
      if (parent == relative_by_remote.end()) continue;
      const std::string relative_path = parent->second.empty()
                                            ? node.name
                                            : parent->second + "/" + node.name;
      if (is_tablet_task_path(relative_path)) continue;
      if (exclude_stcm && is_stcm_path(relative_path)) continue;
      if (local_file_paths.count(relative_path) != 0U) continue;
      const FileManagementResult removed = softDeleteFile(node.id);
      if (!removed.success) {
        result.success = false;
        result.message = "project files uploaded, but stale remote file could not be deleted: " +
                         relative_path;
        break;
      }
      ++removed_stale_files;
    }
  }
  result.affected_count = uploaded_files;
  if (result.success) {
    result.message = "directory uploaded: files=" + std::to_string(uploaded_files) +
                     " folders_created=" + std::to_string(created_folders) +
                     " stale_files_removed=" + std::to_string(removed_stale_files) +
                     " stcm_skipped=" + std::to_string(skipped_stcm_files);
    result.result_id = remote_root_id;
  }
  // Resolve URLs after all uploads complete so the platform has time to persist
  // each FileMain/Object record. A missing URL does not invalidate the upload;
  // callers can retry later with the returned fileId.
  if (resolve_download_urls) {
    for (auto& file : uploaded_file_list) {
      if (file.file_id.empty()) continue;
      FileManagementResult url_result;
      for (int attempt = 0; attempt < 3 && !file.download_url_ready; ++attempt) {
        if (attempt != 0) ros::WallDuration(0.3).sleep();
        url_result = getFileDownloadUrl(file.file_id);
        if (url_result.success && !url_result.result_id.empty()) {
          file.download_url = url_result.result_id;
          file.download_url_ready = true;
        }
      }
      if (!file.download_url_ready) {
        ROS_WARN_STREAM("Uploaded project file but download URL is not ready after retries: project_id="
                        << project_id << " path=" << file.relative_path
                        << " file_id=" << file.file_id << " message=" << url_result.message);
      }
    }
  }
  {
    std::ostringstream download_files;
    download_files << "[";
    for (std::size_t index = 0; index < uploaded_file_list.size(); ++index) {
      if (index != 0U) download_files << ",";
      const UploadedFile& file = uploaded_file_list[index];
      download_files << "{\"path\":\"" << jsonEscape(file.relative_path)
                     << "\",\"fileName\":\"" << jsonEscape(file.remote_name)
                     << "\",\"projectId\":\"" << jsonEscape(project_id)
                     << (file.map_id.empty() ? "" : "\",\"mapId\":\"" + jsonEscape(file.map_id))
                     << "\",\"fileId\":\"" << jsonEscape(file.file_id)
                     << "\",\"downloadUrl\":\"" << jsonEscape(file.download_url)
                     << "\",\"downloadUrlReady\":"
                     << (file.download_url_ready ? "true" : "false") << "}";
    }
    download_files << "]";
    result.download_files_json = download_files.str();
  }
  ROS_INFO_STREAM("Project directory upload: project_id=" << project_id
                  << " remote_directory="
                  << (upload_relative_root.empty() ? "<root>" : upload_relative_root)
                  << " success=" << (result.success ? "true" : "false")
                  << " files=" << uploaded_files << " folders_created=" << created_folders
                  << " stale_files_removed=" << removed_stale_files
                  << " stcm_skipped=" << skipped_stcm_files
                  << " resolve_download_urls="
                  << (resolve_download_urls ? "true" : "false"));
  return result;
}

FileManagementResult FileManagementClient::downloadProjectDirectory(
    const std::string& project_id,
    const std::string& local_directory) {
  if (!enabled_) return parseResult(0, "", "file management is disabled");
  if (project_id.empty()) return parseResult(0, "", "projectId is required");
  // The document tree contains both type=3 folders and type=5 files. The
  // folder-only endpoint cannot provide the file code needed for download.
  std::string remote_root_id;
  FileManagementResult tree_result = getProjectDocumentTree(project_id, remote_root_id);
  if (!tree_result.success) return tree_result;
  std::vector<RemoteTreeNode> nodes;
  if (!parseRemoteTree(tree_result.response_body, nodes)) {
    return parseResult(0, "", "failed to parse project folder tree");
  }
  if (remote_root_id.empty()) return parseResult(0, "", "TileCarrier project root folder not found");
  const bool response_contains_project_root =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == remote_root_id;
      });
  if (!response_contains_project_root) {
    for (auto& node : nodes) {
      if (node.parent_id.empty()) node.parent_id = remote_root_id;
    }
  }
  const bool root_already_listed =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == remote_root_id;
      });
  if (!root_already_listed) {
    nodes.push_back(RemoteTreeNode{remote_root_id, "", "TileCarrierProject",
                                   "tilecarrier-project-root", 3});
  }

  // Resolve every URL before deleting local data. This keeps the local project
  // intact when the file server rejects folder-list access or lacks a URL.
  std::map<std::string, std::map<std::string, std::string>> download_urls_by_folder;
  std::set<std::string> folders_to_list;
  for (const auto& node : nodes) {
    if (node.type == 5 && node.code.empty() && !node.parent_id.empty()) {
      folders_to_list.insert(node.parent_id);
    }
  }
  for (const auto& folder_id : folders_to_list) {
    std::map<std::string, std::string> urls;
    int page_index = 1;
    int total_rows = 0;
    do {
      const FileManagementResult listed = getFilesByFolder(
          project_id, folder_id, page_index, 200, "");
      if (!listed.success) {
        FileManagementResult failure = listed;
        failure.message = "project download preflight failed while listing folder " + folder_id +
                          ": " + listed.message;
        return failure;
      }
      FileListPage page;
      if (!parseFileListPage(listed.response_body, page)) {
        return parseResult(0, listed.response_body,
                           "project download preflight could not parse file list");
      }
      total_rows = page.total_rows;
      for (const auto& file : page.files) {
        if (!file.download_url.empty()) urls[file.id] = file.download_url;
      }
      ++page_index;
    } while ((page_index - 1) * 200 < total_rows);
    download_urls_by_folder.emplace(folder_id, std::move(urls));
  }
  for (const auto& node : nodes) {
    if (node.type != 5 || !node.code.empty()) continue;
    auto folder = download_urls_by_folder.find(node.parent_id);
    if (folder != download_urls_by_folder.end() && folder->second.count(node.id) != 0U) continue;
    const FileManagementResult url_result = getFileDownloadUrl(node.id);
    if (!url_result.success || url_result.result_id.empty()) {
      FileManagementResult failure = url_result;
      failure.message = "project download preflight failed at " + node.name +
                        ": download URL unavailable: " + url_result.message;
      return failure;
    }
    download_urls_by_folder[node.parent_id][node.id] = url_result.result_id;
  }
  ROS_INFO_STREAM("Project download preflight passed: project_id=" << project_id
                  << " folders=" << folders_to_list.size());

  const std::string staging = local_directory + ".download_tmp";
  removeTree(staging);
  if (!ensureDirectory(staging)) return parseResult(0, "", "failed to create project staging directory");
  std::map<std::string, std::string> local_by_remote;
  local_by_remote[remote_root_id] = staging;
  bool progressed = true;
  while (progressed) {
    progressed = false;
    for (const auto& node : nodes) {
      if (node.type != 3 || local_by_remote.count(node.id) != 0U) continue;
      const auto parent = local_by_remote.find(node.parent_id);
      if (parent == local_by_remote.end()) continue;
      if (!safeFileName(node.name)) {
        removeTree(staging);
        return parseResult(0, "", "unsafe remote folder name");
      }
      const std::string path = parent->second + "/" + node.name;
      if (!ensureDirectory(path)) {
        removeTree(staging);
        return parseResult(0, "", "failed to create local folder");
      }
      local_by_remote[node.id] = path;
      progressed = true;
    }
  }

  int downloaded_files = 0;
  std::set<std::string> received_paths;
  for (const auto& node : nodes) {
    if (node.type != 5) continue;
    const auto parent = local_by_remote.find(node.parent_id);
    if (parent == local_by_remote.end()) continue;
    if (!safeFileName(node.name)) {
      removeTree(staging);
      return parseResult(0, "", "unsafe remote file name");
    }
    FileContentResult content;
    if (!node.code.empty()) {
      content = getFileContent(node.code, false);
    } else {
      auto cached_folder = download_urls_by_folder.find(node.parent_id);
      if (cached_folder == download_urls_by_folder.end()) {
        std::map<std::string, std::string> urls;
        int page_index = 1;
        int total_rows = 0;
        do {
          const FileManagementResult listed = getFilesByFolder(
              project_id, node.parent_id, page_index, 200, "");
          if (!listed.success) {
            removeTree(staging);
            FileManagementResult failure = listed;
            failure.message = "project download failed while listing folder for " + node.name +
                              ": " + listed.message;
            return failure;
          }
          FileListPage page;
          if (!parseFileListPage(listed.response_body, page)) {
            removeTree(staging);
            return parseResult(0, listed.response_body,
                               "failed to parse file list while downloading project");
          }
          total_rows = page.total_rows;
          for (const auto& file : page.files) {
            if (!file.download_url.empty()) urls[file.id] = file.download_url;
          }
          ++page_index;
        } while ((page_index - 1) * 200 < total_rows);
        cached_folder = download_urls_by_folder.emplace(node.parent_id, std::move(urls)).first;
      }

      std::string download_url;
      const auto cached_url = cached_folder->second.find(node.id);
      if (cached_url != cached_folder->second.end()) download_url = cached_url->second;
      FileManagementResult url_result;
      if (download_url.empty()) {
        url_result = getFileDownloadUrl(node.id);
        if (url_result.success) download_url = url_result.result_id;
      }
      if (download_url.empty()) {
        removeTree(staging);
        FileManagementResult failure = url_result;
        failure.message = "project download failed at " + node.name +
                          ": download URL unavailable: " + url_result.message;
        return failure;
      }
      std::lock_guard<std::mutex> lock(request_mutex_);
      content = performBinaryGet(download_url);
    }
    if (!content.request.success) {
      removeTree(staging);
      content.request.message = "project download failed at " + node.name + ": " + content.request.message;
      return content.request;
    }
    const auto directory = parent->second == staging ? "" : parent->second.substr(staging.size()+1);
    if (!received_paths.insert(parent->second + "/" + localAssetName(directory, node.name)).second) {
      removeTree(staging);
      return parseResult(0, "", "duplicate map asset in project download");
    }
    const auto name = localAssetName(directory, node.name);
    restoreGridYaml(content.content, node.name, name);
    const std::string target = parent->second + "/" + name;
    const std::string temporary = target + ".tmp";
    std::ofstream output(temporary, std::ios::out | std::ios::binary | std::ios::trunc);
    if (!output || (!content.content.empty() &&
        !output.write(reinterpret_cast<const char*>(content.content.data()), content.content.size()))) {
      removeTree(staging);
      return parseResult(0, "", "failed to write downloaded project file");
    }
    output.close();
    if (!output || ::rename(temporary.c_str(), target.c_str()) != 0) {
      removeTree(staging);
      return parseResult(0, "", "failed to commit downloaded project file");
    }
    ++downloaded_files;
  }
  if (downloaded_files == 0) {
    removeTree(staging);
    return parseResult(0, "", "remote project folder contains no files");
  }

  if (::rename(staging.c_str(), local_directory.c_str()) != 0) {
    removeTree(staging);
    return parseResult(0, "", "failed to activate downloaded project");
  }
  FileManagementResult result;
  result.success = true;
  result.http_status = 200;
  result.message = "project downloaded: files=" + std::to_string(downloaded_files);
  result.result_id = remote_root_id;
  result.affected_count = downloaded_files;
  ROS_INFO_STREAM("Project directory download: project_id=" << project_id
                  << " files=" << downloaded_files << " directory=" << local_directory);
  return result;
}

FileManagementResult FileManagementClient::downloadProjectPaths(
    const std::string& project_id,
    const std::string& local_directory,
    const std::vector<std::string>& relative_paths,
    bool replace_local_project,
    const std::vector<std::string>& preserved_paths) {
  if (!enabled_) return parseResult(0, "", "file management is disabled");
  if (project_id.empty()) return parseResult(0, "", "projectId is required");
  if (relative_paths.empty()) return parseResult(0, "", "download paths are required");

  std::set<std::string> requested_paths;
  for (std::string path : relative_paths) {
    while (!path.empty() && path.front() == '/') path.erase(path.begin());
    while (!path.empty() && path.back() == '/') path.pop_back();
    if (path.empty() || path == "." || path == ".." ||
        path.find("/../") != std::string::npos ||
        path.compare(0, 3, "../") == 0 ||
        (path.size() >= 3 && path.compare(path.size() - 3, 3, "/..") == 0)) {
      return parseResult(0, "", "invalid project download path");
    }
    requested_paths.insert(path);
  }

  std::set<std::string> normalized_preserved_paths;
  for (std::string path : preserved_paths) {
    while (!path.empty() && path.front() == '/') path.erase(path.begin());
    while (!path.empty() && path.back() == '/') path.pop_back();
    if (!path.empty()) normalized_preserved_paths.insert(path);
  }
  const auto is_preserved = [&](const std::string& relative_path) {
    for (const auto& preserved : normalized_preserved_paths) {
      if (relative_path == preserved ||
          (relative_path.size() > preserved.size() &&
           relative_path.compare(0, preserved.size(), preserved) == 0 &&
           relative_path[preserved.size()] == '/')) {
        return true;
      }
    }
    return false;
  };

  std::string remote_root_id;
  FileManagementResult tree_result = getProjectDocumentTree(project_id, remote_root_id);
  if (!tree_result.success) return tree_result;
  std::vector<RemoteTreeNode> nodes;
  if (!parseRemoteTree(tree_result.response_body, nodes)) {
    return parseResult(0, "", "failed to parse project folder tree");
  }
  if (remote_root_id.empty()) {
    return parseResult(0, "", "TileCarrier project root folder not found");
  }
  const bool response_contains_project_root =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == remote_root_id;
      });
  if (!response_contains_project_root) {
    for (auto& node : nodes) {
      if (node.parent_id.empty()) node.parent_id = remote_root_id;
    }
  }
  const bool root_already_listed =
      std::any_of(nodes.begin(), nodes.end(), [&](const RemoteTreeNode& node) {
        return node.id == remote_root_id;
      });
  if (!root_already_listed) {
    nodes.push_back(RemoteTreeNode{remote_root_id, "", "TileCarrierProject",
                                   "tilecarrier-project-root", 3});
  }

  std::map<std::string, std::string> relative_by_remote;
  relative_by_remote[remote_root_id] = "";
  bool progressed = true;
  while (progressed) {
    progressed = false;
    for (const auto& node : nodes) {
      if (node.type != 3 || relative_by_remote.count(node.id) != 0U) continue;
      const auto parent = relative_by_remote.find(node.parent_id);
      if (parent == relative_by_remote.end() || !safeFileName(node.name)) continue;
      relative_by_remote[node.id] = parent->second.empty()
                                         ? node.name
                                         : parent->second + "/" + node.name;
      progressed = true;
    }
  }

  struct SelectedFile {
    const RemoteTreeNode* node{nullptr};
    std::string relative_path;
  };
  std::vector<SelectedFile> selected_files;
  std::set<std::string> selected_paths_seen;
  std::set<std::string> matched_requests;
  for (const auto& node : nodes) {
    if (node.type != 5 || !safeFileName(node.name)) continue;
    const auto parent = relative_by_remote.find(node.parent_id);
    if (parent == relative_by_remote.end()) continue;
    const std::string relative = parent->second.empty()
                                     ? node.name
                                     : parent->second + "/" + localAssetName(parent->second, node.name);
    if (is_preserved(relative)) continue;
    for (const auto& requested : requested_paths) {
      if (relative == requested ||
          (relative.size() > requested.size() &&
           relative.compare(0, requested.size(), requested) == 0 &&
           relative[requested.size()] == '/')) {
        if (!selected_paths_seen.insert(relative).second) {
          return parseResult(0, "", "duplicate asset in selected download: " + relative);
        }
        selected_files.push_back(SelectedFile{&node, relative});
        matched_requests.insert(requested);
        break;
      }
    }
  }
  for (const auto& requested : requested_paths) {
    if (matched_requests.count(requested) == 0U && !is_preserved(requested)) {
      return parseResult(0, "", "remote project path not found: " + requested);
    }
  }

  std::map<std::string, std::map<std::string, std::string>> download_urls_by_folder;
  std::set<std::string> folders_to_list;
  for (const auto& selected : selected_files) {
    if (selected.node->code.empty()) folders_to_list.insert(selected.node->parent_id);
  }
  for (const auto& folder_id : folders_to_list) {
    std::map<std::string, std::string> urls;
    int page_index = 1;
    int total_rows = 0;
    do {
      const FileManagementResult listed =
          getFilesByFolder(project_id, folder_id, page_index, 200, "");
      if (!listed.success) {
        FileManagementResult failure = listed;
        failure.message = "selected download preflight failed while listing folder " +
                          folder_id + ": " + listed.message;
        return failure;
      }
      FileListPage page;
      if (!parseFileListPage(listed.response_body, page)) {
        return parseResult(0, listed.response_body,
                           "selected download preflight could not parse file list");
      }
      total_rows = page.total_rows;
      for (const auto& file : page.files) {
        if (!file.download_url.empty()) urls[file.id] = file.download_url;
      }
      ++page_index;
    } while ((page_index - 1) * 200 < total_rows);
    download_urls_by_folder.emplace(folder_id, std::move(urls));
  }

  const std::string staging = local_directory + ".selected_download_tmp";
  removeTree(staging);
  if (!ensureDirectory(staging)) {
    return parseResult(0, "", "failed to create selected download staging directory");
  }
  int downloaded_files = 0;
  for (const auto& selected : selected_files) {
    const RemoteTreeNode& node = *selected.node;
    FileContentResult content;
    if (!node.code.empty()) {
      content = getFileContent(node.code, false);
    } else {
      std::string download_url;
      const auto folder = download_urls_by_folder.find(node.parent_id);
      if (folder != download_urls_by_folder.end()) {
        const auto url = folder->second.find(node.id);
        if (url != folder->second.end()) download_url = url->second;
      }
      FileManagementResult url_result;
      if (download_url.empty()) {
        url_result = getFileDownloadUrl(node.id);
        if (url_result.success) download_url = url_result.result_id;
      }
      if (download_url.empty()) {
        removeTree(staging);
        FileManagementResult failure = url_result;
        failure.message = "selected download failed at " + selected.relative_path +
                          ": download URL unavailable: " + url_result.message;
        return failure;
      }
      std::lock_guard<std::mutex> lock(request_mutex_);
      content = performBinaryGet(download_url);
    }
    if (!content.request.success) {
      removeTree(staging);
      content.request.message = "selected download failed at " + selected.relative_path +
                                ": " + content.request.message;
      return content.request;
    }
    restoreGridYaml(content.content, selected.node->name, fileNameFromPath(selected.relative_path));
    const std::string target = staging + "/" + selected.relative_path;
    const std::size_t slash = target.find_last_of('/');
    if (slash == std::string::npos || !ensureDirectory(target.substr(0, slash))) {
      removeTree(staging);
      return parseResult(0, "", "failed to create selected download folder");
    }
    std::ofstream output(target, std::ios::out | std::ios::binary | std::ios::trunc);
    if (!output || (!content.content.empty() &&
        !output.write(reinterpret_cast<const char*>(content.content.data()),
                      content.content.size()))) {
      removeTree(staging);
      return parseResult(0, "", "failed to write selected project file");
    }
    output.close();
    if (!output) {
      removeTree(staging);
      return parseResult(0, "", "failed to close selected project file");
    }
    ++downloaded_files;
  }

  // Validate every new bundle before making any of this download visible.
  std::set<std::string> indexed_maps;
  const bool has_index = requested_paths.count("project_index.json") != 0U &&
                         !is_preserved("project_index.json");
  if (has_index) {
    try {
      boost::property_tree::ptree index;
      boost::property_tree::read_json(staging + "/project_index.json", index);
      if (const auto maps = index.get_child_optional("maps")) {
        for (const auto& item : *maps) {
          const auto id = item.second.get<std::string>("mapId", "");
          if (!id.empty()) indexed_maps.insert(scheduler_node_helpers::safeProjectPathSegment(id));
        }
      }
    } catch (const std::exception&) {
      removeTree(staging);
      return parseResult(0, "", "invalid downloaded project index");
    }
  }
  for (const auto& requested : requested_paths) {
    if (is_preserved(requested)) continue;
    const auto map_id = mapFolderId(requested);
    if (map_id.empty() || requested != "map_states/" + map_id) continue;
    if (has_index && indexed_maps.count(map_id) == 0U) {
      removeTree(staging);
      return parseResult(0, "", "map is missing from downloaded project index: " + map_id);
    }
    std::string error;
    if (!validateDownloadedMap(staging + "/" + requested, map_id, error)) {
      removeTree(staging);
      return parseResult(0, "", "invalid downloaded map " + map_id + ": " + error);
    }
    struct stat existing {};
    if (!replace_local_project && (::lstat((local_directory + "/" + requested).c_str(), &existing) == 0 ||
        errno != ENOENT)) {
      removeTree(staging);
      return parseResult(0, "", "local map directory must be preserved or replaced as a complete project: " + map_id);
    }
  }

  if (replace_local_project && !removeTree(local_directory)) {
    removeTree(staging);
    return parseResult(0, "", "failed to remove local project before selected download");
  }
  if (!ensureDirectory(local_directory)) {
    removeTree(staging);
    return parseResult(0, "", "failed to create local project directory");
  }
  std::vector<std::string> activated_maps;
  for (const auto& requested : requested_paths) {
    if (is_preserved(requested)) continue;
    const std::string source = staging + "/" + requested;
    const std::string target = local_directory + "/" + requested;
    const std::size_t slash = target.find_last_of('/');
    if (slash == std::string::npos || !ensureDirectory(target.substr(0, slash)) ||
        ::rename(source.c_str(), target.c_str()) != 0) {
      for (auto it = activated_maps.rbegin(); it != activated_maps.rend(); ++it) {
        if (::rename((local_directory + "/" + *it).c_str(), (staging + "/" + *it).c_str()) != 0) {
          ROS_ERROR_STREAM("Failed to move a complete downloaded map back to staging: " << *it);
        }
      }
      removeTree(staging);
      return parseResult(0, "", "failed to activate selected project path: " + requested);
    }
    if (!mapFolderId(requested).empty()) activated_maps.push_back(requested);
  }
  removeTree(staging);

  FileManagementResult result;
  result.success = true;
  result.http_status = 200;
  result.message = "selected project data downloaded: files=" +
                   std::to_string(downloaded_files);
  result.affected_count = downloaded_files;
  ROS_INFO_STREAM("Selected project download: project_id=" << project_id
                  << " paths=" << requested_paths.size()
                  << " files=" << downloaded_files
                  << " replaced_local_project="
                  << (replace_local_project ? "true" : "false")
                  << " preserved_paths=" << normalized_preserved_paths.size()
                  << " directory=" << local_directory);
  return result;
}

}  // namespace tile_scheduler_cpp

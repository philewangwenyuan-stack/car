#pragma once

#include <ros/ros.h>

#include <cstdint>
#include <cstddef>
#include <mutex>
#include <map>
#include <string>
#include <vector>

namespace tile_scheduler_cpp {

struct FileManagementResult {
  bool success{false};
  long http_status{0};
  bool has_platform_code{false};
  long platform_code{0};
  std::string message;
  std::string result_id;
  std::string response_body;
  std::string download_files_json{"[]"};
  int affected_count{0};
};

struct FileContentResult {
  FileManagementResult request;
  std::string content_type;
  std::vector<uint8_t> content;
};

class FileManagementClient {
public:
  explicit FileManagementClient(ros::NodeHandle& nh);
  FileManagementClient(std::string base_url,
                       std::string jwt,
                       std::string allowed_root,
                       int timeout_sec = 300,
                       bool auto_fetch_token = false);

  bool enabled() const { return enabled_; }
  void setRequestToken(const std::string& token);
  FileManagementResult getDocumentTree(const std::string& project_id,
                                       const std::string& parent_id = "");
  FileManagementResult addFileFolder(const std::string& project_id,
                                     const std::string& parent_id,
                                     const std::string& name,
                                     const std::string& code,
                                     int order_num);
  FileManagementResult getFolderTree(const std::string& project_id);
  FileManagementResult getFilesByFolder(const std::string& project_id,
                                        const std::string& region_id,
                                        int page_index,
                                        int page_size,
                                        const std::string& file_full_name);
  FileContentResult getFileContent(const std::string& code, bool is_thumbnail);
  FileManagementResult getFileDownloadUrl(const std::string& file_id);
  FileManagementResult uploadFileToFolder(const std::string& file_path,
                                          const std::string& region_id,
                                          bool overwrite = true,
                                          const std::string& remote_name = {}, const std::string& map_id = {});
  FileManagementResult uploadFileToFolderWithPolicy(const std::string& file_path,
                                                    const std::string& project_id,
                                                    const std::string& region_id,
                                                    const std::string& same_name_policy);
  FileManagementResult softDeleteFile(const std::string& file_id);
  FileManagementResult uploadProjectDirectory(const std::string& project_id,
                                              const std::string& local_directory,
                                              const std::string& same_name_policy,
                                              const std::map<std::string, std::string>& map_ids = {});
  FileManagementResult uploadProjectSubdirectory(const std::string& project_id,
                                                 const std::string& local_directory,
                                                 const std::string& remote_relative_directory,
                                                 const std::string& same_name_policy,
                                                 bool resolve_download_urls = false,
                                                 bool exclude_stcm = false,
                                                 const std::map<std::string, std::string>& map_ids = {});
  FileManagementResult downloadProjectDirectory(const std::string& project_id,
                                                const std::string& local_directory);
  FileManagementResult downloadProjectPaths(const std::string& project_id,
                                            const std::string& local_directory,
                                            const std::vector<std::string>& relative_paths,
                                            bool replace_local_project = false,
                                            const std::vector<std::string>& preserved_paths = {});

private:
  FileManagementResult uploadFileToFolderOnce(const std::string& file_path,
                                              const std::string& region_id,
                                              bool overwrite,
                                          const std::string& remote_name, const std::string& map_id);
  FileManagementResult uploadFileInChunks(const std::string& file_path,
                                          const std::string& region_id,
                                          bool overwrite,
                                          std::size_t file_size,
                                          const std::string& remote_name, const std::string& map_id);
  FileManagementResult uploadChunkOnce(const std::string& file_path,
                                       const std::string& upload_id,
                                       int chunk_index,
                                       std::size_t offset,
                                       std::size_t size);
  FileManagementResult performJsonPost(const std::string& endpoint,
                                       const std::string& json,
                                       bool requires_auth);
  FileManagementResult getProjectDocumentTree(const std::string& project_id,
                                              std::string& root_folder_id,
                                              bool force_full_refresh = false);
  bool loadProjectRootFolderCache(const std::string& project_id,
                                  std::string& root_folder_id) const;
  void saveProjectRootFolderCache(const std::string& project_id,
                                  const std::string& root_folder_id) const;
  void clearProjectRootFolderCache(const std::string& project_id) const;
  FileContentResult performBinaryGet(const std::string& endpoint);
  bool ensureAuthToken(FileManagementResult& failure);
  bool isAllowedFile(const std::string& file_path, std::string& resolved_path) const;
  static FileManagementResult parseResult(long http_status,
                                          const std::string& body,
                                          const std::string& curl_error);

  bool enabled_{false};
  std::string base_url_{"http://14.18.103.194:19001"};
  std::string allowed_root_;
  int timeout_sec_{300};
  std::size_t chunk_upload_threshold_bytes_{10U * 1024U * 1024U};
  std::size_t chunk_upload_size_bytes_{5U * 1024U * 1024U};
  int upload_retry_count_{3};
  double upload_retry_delay_sec_{2.0};
  mutable std::mutex request_mutex_;
};

}  // namespace tile_scheduler_cpp

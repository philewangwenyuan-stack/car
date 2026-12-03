#pragma once

#include <string>

namespace tile_scheduler_cpp {

// Stage new assets outside the project upload tree. Publishing keeps the old
// directory as a local backup and never exposes a mixture of the two versions.
class MapSaveDirectory {
 public:
  MapSaveDirectory(const std::string& state_root, const std::string& destination);
  ~MapSaveDirectory();
  MapSaveDirectory(const MapSaveDirectory&) = delete;
  MapSaveDirectory& operator=(const MapSaveDirectory&) = delete;

  bool prepare(const std::string& map_name, bool preserve_auxiliary = true);
  bool publish();
  bool rollback();
  const std::string& stagedPath() const { return staged_; }
  const std::string& error() const { return error_; }

 private:
  std::string root_;
  std::string destination_;
  std::string temporary_;
  std::string staged_;
  std::string error_;
  bool replacing_{false};
  bool published_{false};
};

bool validateDownloadedMap(const std::string& directory, const std::string& map_name,
                           std::string& error);
bool buildMapBundleManifest(const std::string& directory, const std::string& map_name,
                            std::string& manifest, std::string& error);

}  // namespace tile_scheduler_cpp

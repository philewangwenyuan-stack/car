#include "tile_scheduler_cpp/map_save_directory.hpp"

#include <boost/filesystem.hpp>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <stdexcept>

namespace fs = boost::filesystem;
using tile_scheduler_cpp::MapSaveDirectory;
using tile_scheduler_cpp::buildMapBundleManifest;
using tile_scheduler_cpp::validateDownloadedMap;

void require(bool condition, const std::string& message) {
  if (!condition) throw std::runtime_error(message);
}

void write(const fs::path& file, const std::string& bytes) {
  std::ofstream stream(file.string(), std::ios::binary);
  stream.write(bytes.data(), bytes.size());
  stream.close();
  require(static_cast<bool>(stream), "fixture write failed");
}

void writeMap(const fs::path& directory, const std::string& revision) {
  fs::create_directories(directory / "raw_grid");
  write(directory / "raw_grid/map.pgm", "P5\n2 2\n255\n" + std::string(4, '\xfe'));
  write(directory / "raw_grid/map.yaml", "image: map.pgm\nresolution: 0.1\n");
  write(directory / "loc_floor.pcd", "fixture loc " + revision);
  write(directory / "map_metadata.json", "{\"mapId\":\"floor\"}");
  write(directory / "preview_raw.jpg", "fixture preview " + revision);
}

int main() {
  const auto root = fs::temp_directory_path() / fs::unique_path("transcar-map-bundle-%%%%%%%%");
  const auto destination = root / "projects/site/map_states/floor";
  try {
    writeMap(destination, "old");
    MapSaveDirectory transfer(root.string(), destination.string());
    require(transfer.prepare("", false), "could not create download staging");
    const fs::path stage = transfer.stagedPath();
    writeMap(stage, "new");
    std::string manifest, error;
    require(buildMapBundleManifest(stage.string(), "floor", manifest, error), error);
    write(stage / "map_bundle.json", manifest);
    require(validateDownloadedMap(stage.string(), "floor", error), error);
    write(stage / "preview_raw.jpg", "fixture preview old");
    require(!validateDownloadedMap(stage.string(), "floor", error), "mixed preview was accepted");
    std::ifstream preview((destination / "preview_raw.jpg").string());
    std::string text;
    std::getline(preview, text);
    require(text == "fixture preview old", "existing map changed while staging");
    write(stage / "preview_raw.jpg", "fixture preview new");
    require(validateDownloadedMap(stage.string(), "floor", error), error);
    require(transfer.publish(), transfer.error());
    require(validateDownloadedMap(destination.string(), "floor", error), error);
    require(fs::exists(stage / "preview_raw.jpg"), "prior version was not kept");
    fs::remove_all(root);
    std::cout << "PASS: complete bundle validation, checksum mismatch refusal, atomic publication and backup\n";
    return 0;
  } catch (const std::exception& error) {
    std::cerr << error.what() << '\n';
    fs::remove_all(root);
    return 1;
  }
}

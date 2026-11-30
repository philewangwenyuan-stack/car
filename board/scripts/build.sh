#!/usr/bin/env bash
set -euo pipefail
transcar_build_plugin=ON
transcar_workspaces=(ros/navigation ros/scheduler ros/simulation)
transcar_output=sim
if [[ "${1:-}" == "--original-navigation" ]]; then
  transcar_build_plugin=OFF
  transcar_output=real
elif [[ "${1:-}" == "--robot-only" ]]; then
  transcar_build_plugin=OFF
  transcar_workspaces=(ros/navigation ros/scheduler)
  transcar_output=real
elif [[ "$#" -gt 0 ]]; then
  echo 'Usage: scripts/build.sh [--robot-only | --original-navigation]' >&2
  exit 2
fi
root_dir="$(cd "$(dirname "$0")/.." && pwd)"
if [[ "${1:-}" == "--original-navigation" && ! -d "$root_dir/ros/original_navigation" ]]; then
  echo 'Missing ros/original_navigation; restore the original navigation source before building this profile.' >&2
  exit 2
fi
if [[ ! -f /opt/ros/noetic/setup.bash ]]; then
  echo 'Missing /opt/ros/noetic/setup.bash; install ROS Noetic and Gazebo 11 dependencies first.' >&2
  exit 2
fi
set +u
source /opt/ros/noetic/setup.bash
set -u
source "$root_dir/scripts/deps_env.sh"
if [[ "${1:-}" != "--original-navigation" ]]; then
  if ! rospack find control_box_rst >/dev/null; then
    echo 'Missing Corbo dependencies. Install ros-noetic-mpc-local-planner before building current navigation.' >&2
    exit 2
  fi
  bash "$root_dir/scripts/prepare_mpc_source.sh"
fi
# The export omits the generated ROS1 manifest; do not run the vendor build.sh,
# which deletes existing workspace output directories.
if [[ ! -f "$root_dir/ros/navigation/src/livox_ros_driver2/package.xml" ]]; then
  cp "$root_dir/ros/navigation/src/livox_ros_driver2/package_ROS1.xml" "$root_dir/ros/navigation/src/livox_ros_driver2/package.xml"
fi
# genmsg discovers dependency prefixes through the catkin workspace marker.
if [[ -d "$transcar_deps/opt/ros/noetic/share" ]]; then
  touch "$transcar_deps/opt/ros/noetic/.catkin"
fi
# Build the SDK supplied with the project for the current CPU architecture.
if [[ ! -f "$transcar_deps/usr/local/lib/liblivox_lidar_sdk_static.a" ]]; then
  cmake -S "$root_dir/ros/navigation/src/Livox_SDK2" -B "$root_dir/.tools/native-livox-sdk" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$transcar_deps/usr/local"
  cmake --build "$root_dir/.tools/native-livox-sdk" -j2
  cmake --install "$root_dir/.tools/native-livox-sdk"
fi
transcar_cmake_extra=()
# The board's BFD linker stalls on the large LIO/PCL dependency graph.
# gold is shipped by binutils here and links the same ARM64 objects successfully.
if [[ "$transcar_output" == real && "$(uname -m)" == aarch64 && -x /usr/bin/ld.gold ]]; then
  transcar_cmake_extra+=("-DCMAKE_EXE_LINKER_FLAGS=-fuse-ld=gold" "-DCMAKE_SHARED_LINKER_FLAGS=-fuse-ld=gold")
fi
if [[ -f "$transcar_deps/usr/include/suitesparse/cholmod.h" ]]; then
  transcar_cmake_extra+=("-DCHOLMOD_INCLUDE_DIR=$transcar_deps/usr/include/suitesparse" "-DSUITESPARSE_LIBRARY_DIR=$transcar_deps/usr/lib/$transcar_multiarch")
fi
if [[ "${1:-}" == "--original-navigation" ]]; then
  mkdir -p "$root_dir/.tools/original-nav"
  cd "$root_dir/.tools/original-nav"
  catkin_make --source "$root_dir/ros/original_navigation" -DCMAKE_BUILD_TYPE=Release -DROS_EDITION=ROS1 \
    -DPYTHON_EXECUTABLE=/usr/bin/python3 "${transcar_cmake_extra[@]}" \
    '-DCATKIN_WHITELIST_PACKAGES=basic;super_lio;global_planner;move_base;nav_core;costmap_2d;base_local_planner;navfn;clear_costmap_recovery;rotate_recovery;local_planner;teb_local_planner_tutorials;livox_ros_driver2' -j2 -l2
  # roslaunch stops executable lookup at the first workspace with the package.
  # Point the two grid packages in this overlay to the APP-compatible binaries.
  for grid_package in pcd2pgm cloud_to_occupancy_grid; do
    grid_runtime="$root_dir/ros/navigation/devel_real/lib/$grid_package"
    if [[ ! -d "$grid_runtime" ]]; then
      echo "Missing $grid_runtime; first build with scripts/build.sh --robot-only" >&2
      exit 1
    fi
    ln -sfnT "$grid_runtime" "devel/lib/$grid_package"
  done
  exit
fi
# Existing build/devel trees contain paths from other machines. Use fresh output dirs.
for workspace in "${transcar_workspaces[@]}"; do
  cd "$root_dir/$workspace"
  catkin_make --build "build_$transcar_output" -DCATKIN_DEVEL_PREFIX="$PWD/devel_$transcar_output" -DCMAKE_BUILD_TYPE=Release -DCATKIN_WHITELIST_PACKAGES="" -DTRANSCAR_BUILD_GAZEBO_PLUGIN="$transcar_build_plugin" -DROS_EDITION=ROS1 "${transcar_cmake_extra[@]}" -DPYTHON_EXECUTABLE=/usr/bin/python3 -j2 -l2
  set +u
  source "devel_$transcar_output/setup.bash"
  set -u
done

#!/usr/bin/env bash
# System install for this project's Ubuntu 20.04 / ROS Noetic / Gazebo 11 baseline.
set -euo pipefail
if [[ "$EUID" -ne 0 ]]; then
  echo 'Run locally: sudo bash scripts/install_ros_gazebo.sh' >&2
  exit 2
fi
source /etc/os-release
if [[ "$ID" != ubuntu || "$VERSION_ID" != 20.04 ]]; then
  echo 'This installer requires Ubuntu 20.04.' >&2
  exit 2
fi
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y ca-certificates curl gnupg lsb-release
install -d -m 0755 /usr/share/keyrings
key_tmp="$(mktemp)"
trap 'unlink "$key_tmp"' EXIT
curl --fail --location --retry 3 https://raw.githubusercontent.com/ros/rosdistro/master/ros.asc -o "$key_tmp"
gpg --batch --yes --dearmor --output /usr/share/keyrings/transcar-ros-archive-keyring.gpg "$key_tmp"
chmod 0644 /usr/share/keyrings/transcar-ros-archive-keyring.gpg
printf '%s\n' 'deb [signed-by=/usr/share/keyrings/transcar-ros-archive-keyring.gpg] http://packages.ros.org/ros/ubuntu focal main' > /etc/apt/sources.list.d/transcar-ros-noetic.list
apt-get update
apt-get install -y ros-noetic-desktop-full ros-noetic-gazebo-ros-pkgs \
  ros-noetic-gazebo-ros-control ros-noetic-topic-tools ros-noetic-pcl-ros \
  ros-noetic-tf2-geometry-msgs ros-noetic-ackermann-msgs ros-noetic-costmap-converter \
  ros-noetic-move-base-msgs ros-noetic-dynamic-reconfigure ros-noetic-mpc-local-planner \
  python3-rosdep python3-catkin-tools python3-yaml libsqlite3-dev libssl-dev \
  build-essential cmake git pkg-config libgazebo11-dev libeigen3-dev \
  libpcl-dev libopencv-dev libcurl4-openssl-dev libmodbus-dev libgoogle-glog-dev
if [[ ! -f /etc/ros/rosdep/sources.list.d/20-default.list ]]; then
  rosdep init
fi
/opt/ros/noetic/bin/rosversion -d
gazebo --version
printf '%s\n' 'Installed. In a regular user shell: source /opt/ros/noetic/setup.bash; rosdep update'

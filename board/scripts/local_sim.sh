#!/usr/bin/env bash
set -e
transcar_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# Source Catkin without forwarding simulator flags such as --help.
load_ros_env() {
  source "$transcar_root/scripts/env.sh"
}
load_ros_env
exec /usr/bin/python3 "$transcar_root/scripts/local_sim.py" "$@"

# Usage: source scripts/env.sh (keep conda environments deactivated for ROS).
transcar_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source /opt/ros/noetic/setup.bash
source "$transcar_root/scripts/deps_env.sh"
for transcar_ws in ros/navigation/devel_sim ros/scheduler/devel_sim ros/simulation/devel_sim; do
  if [[ -f "$transcar_root/$transcar_ws/setup.bash" ]]; then
    source "$transcar_root/$transcar_ws/setup.bash"
  fi
done
source "$transcar_root/scripts/deps_env.sh"
export GAZEBO_PLUGIN_PATH="$transcar_root/ros/simulation/devel_sim/lib:${GAZEBO_PLUGIN_PATH:-}"

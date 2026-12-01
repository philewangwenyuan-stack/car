# Usage: source scripts/env_real.sh
transcar_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source /opt/ros/noetic/setup.bash
source "$transcar_root/scripts/deps_env.sh"
case "${transcar_nav_profile:-current}" in
  original)
    transcar_original_setup="$transcar_root/.tools/original-nav/devel/local_setup.bash"
    if [[ ! -d "$transcar_root/ros/original_navigation" ]]; then
      echo 'Missing ros/original_navigation; restore the original navigation source before using this profile.' >&2
      return 1
    fi
    if [[ ! -f "$transcar_original_setup" || ! -f "$transcar_root/ros/navigation/devel_real/local_setup.bash" || ! -f "$transcar_root/ros/scheduler/devel_real/local_setup.bash" ]]; then
      echo 'Build the real scheduler and original navigation with scripts/build.sh --robot-only and --original-navigation' >&2
      return 1
    fi
    source "$transcar_root/ros/navigation/devel_real/local_setup.bash"
    source "$transcar_root/ros/scheduler/devel_real/local_setup.bash"
    source "$transcar_original_setup"
    # Use original LIO/navigation with the existing APP grid conversion packages.
    transcar_original="$transcar_root/ros/original_navigation"
    export ROS_PACKAGE_PATH="$transcar_original/2dnavigation:$transcar_original/3dLocAndMap/Super-LIO:$transcar_original/livox_ros_driver2:$transcar_root/ros/scheduler/src:$transcar_root/ros/navigation/src:${ROS_PACKAGE_PATH:-}"
    for transcar_pkg in super_lio move_base global_planner local_planner teb_local_planner_tutorials livox_ros_driver2; do
      if [[ "$(rospack find "$transcar_pkg")" != "$transcar_root/ros/original_navigation/"* ]]; then
        echo "Original navigation package resolved outside ros/original_navigation: $transcar_pkg" >&2
        return 1
      fi
    done
    ;;
  current)
    for transcar_ws in ros/navigation ros/scheduler; do
      if [[ ! -f "$transcar_root/$transcar_ws/devel_real/setup.bash" ]]; then
        echo "Missing $transcar_ws/devel_real; run bash scripts/build.sh --robot-only" >&2
        return 1
      fi
      source "$transcar_root/$transcar_ws/devel_real/setup.bash"
    done
    ;;
  *) echo "Unknown navigation profile: $transcar_nav_profile" >&2; return 2 ;;
esac
source "$transcar_root/scripts/deps_env.sh"
export ROS_MASTER_URI="${TRANSCAR_ROS_MASTER_URI:-http://192.168.8.192:11311}"
export ROS_IP="${TRANSCAR_ROS_IP:-192.168.8.192}"
unset ROS_HOSTNAME
export TRANSCAR_ACADOS_LIBRARY="${TRANSCAR_ACADOS_LIBRARY:-$transcar_root/.tools/acados-runtime-$(uname -m)/lib/libtranscar_acados_backend.so}"

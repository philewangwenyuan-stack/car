#!/usr/bin/env bash
set -eo pipefail
transcar_root="$(cd "$(dirname "$0")/.." && pwd)"
transcar_instance_dir="$transcar_root/ros/scheduler/temp/real"
mkdir -p "$transcar_instance_dir"
exec 9>>"$transcar_instance_dir/.real_robot.lock"
if ! flock -n -E 75 9; then
  echo 'The real robot stack already holds the launch lock, or the lock is unavailable.' >&2
  exit 75
fi
transcar_nav_profile=current
transcar_launch_args=()
for transcar_arg in "$@"; do
  case "$transcar_arg" in
    navigation_profile:=*) transcar_nav_profile="${transcar_arg#navigation_profile:=}" ;;
    *) transcar_launch_args+=("$transcar_arg") ;;
  esac
done
source "$transcar_root/scripts/env_real.sh"
if [[ "$transcar_nav_profile" == original ]]; then
  cd "$transcar_root"
  # APP map IDs and project assets are shared across the two navigation modes.
  mkdir -p ros/scheduler/temp/real/state ros/scheduler/temp/real_original/{logs,maps}
  exec roslaunch --no-summary tile_scheduler_cpp real_robot.launch \
    state_dir:="$transcar_root/ros/scheduler/temp/real/state" \
    log_dir:="$transcar_root/ros/scheduler/temp/real_original/logs" \
    map_dir:="$transcar_root/ros/scheduler/temp/real_original/maps" \
    "${transcar_launch_args[@]}" original_navigation:=true
fi
set -- "${transcar_launch_args[@]}"
transcar_mpc_solver=acados
transcar_navigation=true
for transcar_arg in "$@"; do
  case "$transcar_arg" in
    mpc_solver:=*) transcar_mpc_solver="${transcar_arg#mpc_solver:=}";;
    navigation:=*) transcar_navigation="${transcar_arg#navigation:=}";;
  esac
done
if [[ "${transcar_navigation,,}" != false && "$transcar_navigation" != 0 && "$transcar_mpc_solver" == acados ]]; then
  /usr/bin/python3 - "$TRANSCAR_ACADOS_LIBRARY" <<'PY'
import ctypes
import sys

try:
    ctypes.CDLL(sys.argv[1], mode=ctypes.RTLD_LOCAL)
except OSError as error:
    raise SystemExit("Cannot load the real navigation acados backend. Build it with "
                     "bash scripts/build_acados.sh on the target architecture. " + str(error))
PY
fi
mkdir -p "$transcar_root/ros/scheduler/temp/real/"{state,logs,maps}
# Take static TF from the same calibration YAML used on every LIO mode switch.
transcar_calibration="$transcar_root/ros/scheduler/src/tile_scheduler_cpp/config/rk3588_lio.yaml"
for transcar_arg in "$@"; do
  case "$transcar_arg" in calibration_file:=*) transcar_calibration="${transcar_arg#calibration_file:=}";; esac
done
mapfile -t transcar_tf_args < <(/usr/bin/python3 - "$transcar_calibration" <<'PY'
import math, sys, yaml
config = yaml.safe_load(open(sys.argv[1]))
mount = config['lio']['extrinsic']
for axis in ('x', 'y', 'z', 'roll', 'pitch', 'yaw'):
    key = 'base_to_laser_' + axis
    value = float(mount[key])
    if not math.isfinite(value):
        raise ValueError('Invalid calibration: ' + key)
    print(key + ':=' + str(value))
PY
)
[[ ${#transcar_tf_args[@]} == 6 ]] || { echo 'Invalid calibration YAML' >&2; exit 2; }
cd "$transcar_root"
exec roslaunch --no-summary tile_scheduler_cpp real_robot.launch "${transcar_tf_args[@]}" "$@"

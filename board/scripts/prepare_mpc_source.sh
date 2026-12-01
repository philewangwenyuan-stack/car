#!/usr/bin/env bash
set -euo pipefail

transcar_board="$(cd "$(dirname "$0")/.." && pwd)"
transcar_revision=8a5980a7aedfc6385a2329a3f2baba8318091857
transcar_sha256=4fc0ae8e5c362ecca1749a328d0a68802b3b15699a242f4358df879ac6b82d08
transcar_downloads="$transcar_board/.tools/downloads"
transcar_archive="$transcar_downloads/mpc-local-planner-$transcar_revision.tar.gz"
transcar_mpc="$transcar_board/ros/navigation/src/tu_dortmund_mpc"
transcar_maneuver_patch="$transcar_board/scripts/patches/mpc-maneuver-direction.patch"
transcar_acados_patch="$transcar_board/scripts/patches/mpc-acados-backend.patch"
transcar_wheels_patch="$transcar_board/scripts/patches/mpc-acados-wheel-feedback.patch"

apply_maneuver_patch() {
    local source_tree="$1"
    if patch --directory "$source_tree" -p1 --reverse --dry-run --force --silent <"$transcar_maneuver_patch" >/dev/null 2>&1; then
        return
    fi
    if ! patch --directory "$source_tree" -p1 --forward --dry-run --batch --silent <"$transcar_maneuver_patch" >/dev/null 2>&1; then
        echo "Existing MPC source differs from the pinned patch baseline: $source_tree" >&2
        return 2
    fi
    patch --directory "$source_tree" -p1 --forward --batch <"$transcar_maneuver_patch"
}

apply_navigation_patches() {
  local source_tree="$1"
  if patch --directory "$source_tree" -p1 --reverse --dry-run --force --silent <"$transcar_wheels_patch" >/dev/null 2>&1; then
    return
  fi
  if ! patch --directory "$source_tree" -p1 --reverse --dry-run --force --silent <"$transcar_acados_patch" >/dev/null 2>&1; then
    apply_maneuver_patch "$source_tree"
    patch --directory "$source_tree" -p1 --forward --dry-run --batch --silent <"$transcar_acados_patch"
    patch --directory "$source_tree" -p1 --forward --batch <"$transcar_acados_patch"
  fi
  patch --directory "$source_tree" -p1 --forward --dry-run --batch --silent <"$transcar_wheels_patch"
  patch --directory "$source_tree" -p1 --forward --batch <"$transcar_wheels_patch"
}

if [[ -f "$transcar_mpc/.transcar_revision" ]] &&
   [[ "$(cat "$transcar_mpc/.transcar_revision")" == "$transcar_revision" ]]; then
  apply_navigation_patches "$transcar_mpc"
  exit 0
fi
if [[ -e "$transcar_mpc" ]]; then
  echo "Unexpected MPC source tree at $transcar_mpc. Move it aside before building the pinned version." >&2
  exit 2
fi

mkdir -p "$transcar_downloads"
transcar_stage="$(mktemp -d "$transcar_downloads/mpc-source.XXXXXX")"
trap 'rm -rf -- "$transcar_stage"' EXIT
if [[ ! -f "$transcar_archive" ]]; then
  curl -fLSs --retry 2 --connect-timeout 10 --max-time 120     "https://codeload.github.com/rst-tu-dortmund/mpc_local_planner/tar.gz/$transcar_revision"     -o "$transcar_stage/archive.tar.gz"
  printf '%s  %s\n' "$transcar_sha256" "$transcar_stage/archive.tar.gz" | sha256sum --check --status
  mv "$transcar_stage/archive.tar.gz" "$transcar_archive"
fi
printf '%s  %s\n' "$transcar_sha256" "$transcar_archive" | sha256sum --check

mkdir "$transcar_stage/source"
tar -xzf "$transcar_archive" --strip-components=1 -C "$transcar_stage/source"
transcar_ros_cpp="$transcar_stage/source/mpc_local_planner/src/mpc_local_planner_ros.cpp"
# The repository's TEB fork takes a third argument for the line footprint.
transcar_constructor='Eigen::Map<const Eigen::Vector2d>(line_end.data()))'
if [[ "$(grep -Fc "$transcar_constructor" "$transcar_ros_cpp")" != 1 ]]; then
  echo 'Unexpected TU Dortmund line footprint constructor.' >&2
  exit 2
fi
sed -i 's/line_end\.data()))/line_end.data()), 0.0)/' "$transcar_ros_cpp"
apply_navigation_patches "$transcar_stage/source"
touch "$transcar_stage/source/mpc_local_planner_examples/CATKIN_IGNORE"
printf '%s\n' "$transcar_revision" >"$transcar_stage/source/.transcar_revision"
mv -T -- "$transcar_stage/source" "$transcar_mpc"

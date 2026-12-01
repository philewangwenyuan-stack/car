#!/usr/bin/env bash
set -euo pipefail

board="$(cd "$(dirname "$0")/.." && pwd)"
version=v0.4.4
revision=5c98c317416a9bb335a99d1bf7933a04712ea72b
arch="$(uname -m)"
src="$board/.tools/acados-src"
work="${TRANSCAR_ACADOS_BUILD_DIR:-$board/.tools/acados-build-$arch}"
prefix="$board/.tools/acados-runtime-$arch"
model="$board/ros/navigation/src/2dnavigation/transcar_acados"
jobs="${BUILD_JOBS:-4}"

if [[ ! -d "$src" ]]; then
  git clone --depth 1 --branch "$version" https://github.com/acados/acados.git "$src"
fi
if [[ "$(git -C "$src" rev-parse HEAD)" != "$revision" ]]; then
  echo "Expected acados $version ($revision) at $src" >&2
  exit 2
fi
if [[ ! -f "$src/external/blasfeo/CMakeLists.txt" || ! -f "$src/external/hpipm/CMakeLists.txt" ]]; then
  git -C "$src" submodule update --init --depth 1 external/blasfeo external/hpipm
fi

cmake -S "$src" -B "$work/sdk" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$prefix" \
  -DBLASFEO_TARGET=GENERIC -DHPIPM_TARGET=GENERIC
cmake --build "$work/sdk" --target install --parallel "$jobs"

# A previously generated directory can be copied from a build host to an ARM target.
if [[ -z "${TRANSCAR_ACADOS_GENERATED:-}" ]]; then
  if [[ -z "${TERA_PATH:-}" ]]; then
    if [[ "$arch" != x86_64 ]]; then
      echo 'Set TERA_PATH to a native renderer or provide TRANSCAR_ACADOS_GENERATED from an x86_64 build host.' >&2
      exit 2
    fi
    renderer="$board/.tools/downloads/t_renderer-v0.0.34-linux"
    renderer_sha256=390063f34a8e13620564b4a136012270168e1421dd7920a747048749e1d99718
    if [[ ! -f "$renderer" ]]; then
      mkdir -p "$(dirname "$renderer")"
      renderer_download="$(mktemp "$renderer.XXXXXX")"
      trap 'rm -f -- "$renderer_download"' EXIT
      curl -fLsS --retry 2 --connect-timeout 10 --max-time 120 \
        https://github.com/acados/tera_renderer/releases/download/v0.0.34/t_renderer-v0.0.34-linux \
        -o "$renderer_download"
      printf '%s  %s\n' "$renderer_sha256" "$renderer_download" | sha256sum --check --status
      mv -T -- "$renderer_download" "$renderer"
      trap - EXIT
    fi
    printf '%s  %s\n' "$renderer_sha256" "$renderer" | sha256sum --check --status
    chmod +x "$renderer"
    export TERA_PATH="$renderer"
  fi
  if [[ ! -x "$TERA_PATH" ]]; then
    echo "Tera renderer is not executable: $TERA_PATH" >&2
    exit 2
  fi
  if [[ -n "${TRANSCAR_ACADOS_PYTHON_PATH:-}" ]]; then
    python=python3
    export PYTHONPATH="$TRANSCAR_ACADOS_PYTHON_PATH${PYTHONPATH:+:$PYTHONPATH}"
  else
    python="$work/venv/bin/python"
    if [[ ! -x "$python" ]]; then python3 -m venv "$work/venv"; fi
    "$python" -m pip install 'numpy>=1.24,<2' 'scipy>=1.10,<2' casadi==3.6.7 'matplotlib>=3.3,<4' future-fstrings==1.2.0
  fi
  export PYTHONPATH="$src/interfaces/acados_template${PYTHONPATH:+:$PYTHONPATH}"
  export ACADOS_SOURCE_DIR="$src"
  mkdir -p "$work/model"
  "$python" "$model/generate_solver.py" "$work/model"
fi
cmake -S "$model" -B "$work/backend" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$prefix" \
  -DACADOS_INSTALL="$prefix" -DGENERATED="${TRANSCAR_ACADOS_GENERATED:-$work/model/generated}"
cmake --build "$work/backend" --target install --parallel "$jobs"
printf 'TRANSCAR_ACADOS_LIBRARY=%s/lib/libtranscar_acados_backend.so\n' "$prefix"

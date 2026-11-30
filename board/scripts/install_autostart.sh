#!/usr/bin/env bash
set -euo pipefail

transcar_root="$(cd "$(dirname "$0")/.." && pwd -P)"
transcar_render_only=false
if [[ "${1:-}" == --print ]]; then
  transcar_render_only=true
  shift
fi
if (( $# > 1 )); then
  echo 'Usage: bash scripts/install_autostart.sh [--print] [run-user]' >&2
  exit 2
fi

transcar_user="${1:-${SUDO_USER:-$(id -un)}}"
if [[ ! "$transcar_user" =~ ^[a-zA-Z_][a-zA-Z0-9_.-]*$ ]] ||
   ! transcar_uid="$(id -u "$transcar_user" 2>/dev/null)" ||
   [[ "$transcar_uid" == 0 ]]; then
  echo 'Specify an existing non-root board account as run-user.' >&2
  exit 2
fi
if [[ "$transcar_root" =~ [[:cntrl:]] ]]; then
  echo 'The board checkout path contains a control character.' >&2
  exit 2
fi

# systemd expands percent specifiers even in quoted arguments.
transcar_entry="$transcar_root/scripts/real_robot.sh"
transcar_entry="${transcar_entry//\\/\\\\}"
transcar_entry="${transcar_entry//\"/\\\"}"
transcar_entry="${transcar_entry//%/%%}"
transcar_unit=transcar-robot.service

render_unit() {
  cat <<EOF
[Unit]
Description=Transcar RK3588 robot stack
Wants=network-online.target
After=network-online.target
StartLimitIntervalSec=60s
StartLimitBurst=5

[Service]
Type=simple
User=$transcar_user
EnvironmentFile=-/etc/default/transcar-robot
ExecStart=:/bin/bash "$transcar_entry" lio_mode:=idle
Restart=always
RestartSec=5s
RestartPreventExitStatus=75
KillMode=mixed
KillSignal=SIGINT
TimeoutStopSec=45s

[Install]
WantedBy=multi-user.target
EOF
}

if "$transcar_render_only"; then
  render_unit
  exit
fi
if (( EUID != 0 )); then
  echo 'Run this installer with sudo to register the system service.' >&2
  exit 2
fi

render_unit | install -m 0644 /dev/stdin "/etc/systemd/system/$transcar_unit"
systemctl daemon-reload
systemctl enable "$transcar_unit"
printf '%s is enabled for the next boot. Start it now with: sudo systemctl start %s\n' "$transcar_unit" "$transcar_unit"

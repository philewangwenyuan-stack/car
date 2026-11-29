#!/usr/bin/env bash
# Run the local simulator in a private X display for an interactive browser view.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
tools="$root/.tools/gui-view/usr"
if [[ -n "${DISPLAY:-}" ]]; then
  # Keep the server's GPU sensor on WSLg while gzclient uses the private display.
  export TRANSCAR_GAZEBO_SERVER_DISPLAY="${TRANSCAR_GAZEBO_SERVER_DISPLAY:-$DISPLAY}"
  export TRANSCAR_GAZEBO_SERVER_XAUTHORITY="${TRANSCAR_GAZEBO_SERVER_XAUTHORITY:-${XAUTHORITY:-$HOME/.Xauthority}}"
fi
export DISPLAY=:93
unset WAYLAND_DISPLAY
export QT_QPA_PLATFORM=xcb
auth=$(mktemp)
export XAUTHORITY="$auth"
children=()
cleanup() {
  for child in "${children[@]}"; do kill "$child" 2>/dev/null || true; done
  wait || true
  unlink "$auth"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
xauth -f "$auth" add "$DISPLAY" . "$(mcookie)"
"$tools/bin/Xvfb" "$DISPLAY" -screen 0 1440x900x24 -nolisten tcp -auth "$auth" &
children+=("$!")
for i in {1..50}; do
  kill -0 "${children[0]}" || exit 1
  if xdpyinfo >/dev/null 2>&1; then break; fi
  sleep .1
done
xdpyinfo >/dev/null
LD_LIBRARY_PATH="$tools/lib/x86_64-linux-gnu:${LD_LIBRARY_PATH:-}" "$tools/bin/x11vnc" -display "$DISPLAY" -listen 127.0.0.1 -localhost -noipv6 -rfbportv6 0 -rfbport 5993 -forever -shared -nopw -noxdamage &
children+=("$!")
PYTHONPATH="$tools/lib/python3/dist-packages" /usr/bin/python3 -m websockify --web "$tools/share/novnc" 127.0.0.1:6093 127.0.0.1:5993 &
children+=("$!")
sleep .4
for child in "${children[@]}"; do kill -0 "$child" || exit 1; done
echo 'Gazebo 浏览器窗口 http://127.0.0.1:6093/vnc.html?autoconnect=true&resize=scale'
bash "$root/scripts/local_sim.sh" --offline "$@"

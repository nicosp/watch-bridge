#!/usr/bin/env bash
# Hand the PC's Bluetooth adapter to the Android 17 emulator (watch3test).
#
# Linux loses Bluetooth while this runs. Closing the emulator (or Ctrl+C here)
# stops the bridge; then run ./bt-to-linux.sh to give Bluetooth back to Linux.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/env.sh"
AVD="${AVD:-watch3test}"
PORT="${BRIDGE_PORT:-8877}"
USB_ID="${BT_USB_ID:-8087:0029}"           # Intel AX200 Bluetooth
VENV="$HERE/.venv"
LOG="$HERE/private/logs/bridge.log"; mkdir -p "$HERE/private/logs"

find_usb_dev() {
  for d in /sys/bus/usb/devices/*; do
    [ -f "$d/idVendor" ] || continue
    if [ "$(cat "$d/idVendor"):$(cat "$d/idProduct")" = "$USB_ID" ]; then
      echo "$d"; return 0
    fi
  done
  return 1
}

dev="$(find_usb_dev)" || { echo "Bluetooth adapter $USB_ID not found" >&2; exit 1; }
node="/dev/bus/usb/$(printf %03d "$(cat "$dev/busnum")")/$(printf %03d "$(cat "$dev/devnum")")"
if [ ! -w "$node" ]; then
  echo "No write access to $node. Install the udev rule (see DEVELOPMENT.md)." >&2
  exit 1
fi

# Bumble (Google's Python Bluetooth stack) provides the bridge.
if [ ! -x "$VENV/bin/bumble-hci-bridge" ]; then
  echo "Creating Python environment in $VENV ..."
  virtualenv -q "$VENV"
  "$VENV/bin/pip" install -q bumble grpcio protobuf
fi

if pgrep -f "qemu.*-avd $AVD" >/dev/null; then
  echo "Emulator $AVD is already running; close it first." >&2
  exit 1
fi

echo "Stopping Linux Bluetooth service (sudo)..."
sudo systemctl stop bluetooth

echo "Starting Bluetooth bridge on port $PORT (log: $LOG)..."
BUMBLE_LOGLEVEL="${BUMBLE_LOGLEVEL:-INFO}" \
  "$VENV/bin/bumble-hci-bridge" "android-netsim:_:$PORT,mode=controller" usb:0 >"$LOG" 2>&1 &
bridge_pid=$!
trap 'kill $bridge_pid 2>/dev/null || true; wait $bridge_pid 2>/dev/null || true; echo "Bridge stopped. Run ./bt-to-linux.sh to give Bluetooth back to Linux."' EXIT

for _ in $(seq 1 40); do
  ss -ltn | >/dev/null grep -c ":$PORT " && break
  kill -0 $bridge_pid 2>/dev/null || { echo "Bridge failed to start:" >&2; tail -20 "$LOG" >&2; exit 1; }
  sleep 0.5
done
ss -ltn | >/dev/null grep -c ":$PORT " || { echo "Bridge is not listening on $PORT" >&2; exit 1; }

echo "Starting emulator $AVD with real Bluetooth..."
ANDROID_SDK_ROOT="$SDK" ANDROID_HOME="$SDK" \
  "$SDK/emulator/emulator" -avd "$AVD" -no-snapshot -no-boot-anim \
  -packet-streamer-endpoint "localhost:$PORT"

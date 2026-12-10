#!/usr/bin/env bash
# Give the PC's Bluetooth adapter back to Linux after ./bt-to-emulator.sh.
set -uo pipefail

. "$(cd "$(dirname "$0")" && pwd)/env.sh"
AVD="${AVD:-watch3test}"
USB_ID="${BT_USB_ID:-8087:0029}"           # Intel AX200 Bluetooth

# Close the emulator and the bridge if they are still running.
if pgrep -f "qemu.*-avd $AVD" >/dev/null; then
  echo "Closing emulator $AVD..."
  "$SDK/platform-tools/adb" emu kill >/dev/null 2>&1 || true
  for _ in $(seq 1 30); do pgrep -f "qemu.*-avd $AVD" >/dev/null || break; sleep 1; done
fi
if pgrep -f "bumble-hci-bridge android-netsim" >/dev/null; then
  echo "Stopping Bluetooth bridge..."
  pkill -f "[b]umble-hci-bridge android-netsim" || true
  sleep 1
fi

dev=""
for d in /sys/bus/usb/devices/*; do
  [ -f "$d/idVendor" ] || continue
  [ "$(cat "$d/idVendor"):$(cat "$d/idProduct")" = "$USB_ID" ] && { dev="$d"; break; }
done
[ -n "$dev" ] || { echo "Bluetooth adapter $USB_ID not found" >&2; exit 1; }

# Re-attach Linux's btusb driver to any interface that lost it.
for intf in "$dev"/"$(basename "$dev")":*; do
  name="$(basename "$intf")"
  drv="$(basename "$(readlink "$intf/driver" 2>/dev/null)" 2>/dev/null || true)"
  if [ "$drv" != "btusb" ]; then
    [ -n "$drv" ] && echo "$name" | sudo tee "/sys/bus/usb/drivers/$drv/unbind" >/dev/null 2>&1
    echo "$name" | sudo tee /sys/bus/usb/drivers/btusb/bind >/dev/null 2>&1 || true
  fi
done

sudo systemctl start bluetooth
sleep 2
if bluetoothctl list | >/dev/null grep -c Controller; then
  echo "Bluetooth is back on Linux:"
  bluetoothctl list
else
  echo "Linux does not see the adapter yet. Try: sudo modprobe -r btusb && sudo modprobe btusb" >&2
  exit 1
fi

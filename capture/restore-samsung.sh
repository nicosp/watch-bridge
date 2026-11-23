#!/usr/bin/env bash
# Undo switch-to-watchbridge.sh: stop and disable Watch Bridge (its data is kept), re-enable the
# Samsung apps exactly as they were. Touches only phone apps, never the watch.
# Usage: capture/restore-samsung.sh [--dry-run]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ADB="${ADB:-adb}"; DRY=0; [ "${1:-}" = "--dry-run" ] && DRY=1
run(){ echo "+ $*"; [ $DRY = 1 ] || "$@"; }
WB=io.github.nicosp.watchbridge; STATE="$HERE/.samsung-state"
[ "$("$ADB" get-state 2>/dev/null)" = "device" ] || { echo "No phone over adb."; exit 1; }
run "$ADB" shell am force-stop "$WB" || true
run "$ADB" shell pm disable-user --user 0 "$WB" || true            # so it can't take the watch link again
if [ -s "$STATE" ]; then
  while read -r p st; do [ "$st" = enabled ] && run "$ADB" shell pm enable "$p"; done < "$STATE"
else
  echo "No saved state: enabling all three Samsung apps."
  for p in com.samsung.accessory com.samsung.android.gearnplugin com.samsung.android.app.watchmanager; do run "$ADB" shell pm enable "$p" || true; done
fi
[ $DRY = 1 ] || rm -f "$STATE"
cat <<'MSG'

Samsung's apps are back. They reconnect to the watch by themselves (toggle the phone's Bluetooth
off/on if it takes long). Watch Bridge is disabled, not uninstalled: re-run switch-to-watchbridge.sh to go back.
MSG

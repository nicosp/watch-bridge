#!/usr/bin/env bash
# Hand the watch from Samsung's apps to Watch Bridge on the phone it is ALREADY paired with.
# Reversible: capture/restore-samsung.sh puts everything back. Touches only phone apps, never
# the watch: no re-pairing, no reset. Usage: capture/switch-to-watchbridge.sh [--dry-run]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(dirname "$HERE")"
ADB="${ADB:-adb}"; DRY=0; [ "${1:-}" = "--dry-run" ] && DRY=1
run(){ echo "+ $*"; [ $DRY = 1 ] || "$@"; }
SAMSUNG=(com.samsung.android.app.watchmanager com.samsung.android.gearnplugin com.samsung.accessory)
WB=io.github.nicosp.watchbridge; STATE="$HERE/.samsung-state"

[ "$("$ADB" get-state 2>/dev/null)" = "device" ] || { echo "No phone over adb (USB debugging on, one device connected)."; exit 1; }
echo "Phone: $("$ADB" shell getprop ro.product.manufacturer | tr -d '\r') $("$ADB" shell getprop ro.product.model | tr -d '\r'), Android $("$ADB" shell getprop ro.build.version.release | tr -d '\r')"
APK="$ROOT/app/build/app.apk"; [ -f "$APK" ] || { echo "Build first: $ROOT/app/build-app.sh"; exit 1; }

# remember exactly which Samsung apps are installed and enabled now
: > "$STATE.new"
for p in "${SAMSUNG[@]}"; do
  if "$ADB" shell pm list packages "$p" | tr -d '\r' | >/dev/null grep -cx "package:$p"; then
    if "$ADB" shell pm list packages -d "$p" | tr -d '\r' | >/dev/null grep -cx "package:$p"; then echo "$p disabled" >> "$STATE.new"; else echo "$p enabled" >> "$STATE.new"; fi
  fi
done
[ -s "$STATE" ] && echo "(keeping the earlier saved state in $STATE)" || mv "$STATE.new" "$STATE"; rm -f "$STATE.new"
echo "Samsung apps before the switch:"; sed 's/^/   /' "$STATE"

read -r -p "Disable these Samsung apps (reversible) and start Watch Bridge? [y/N] " ok; [ "$ok" = "y" ] || { echo "Nothing changed."; exit 0; }
while read -r p st; do [ "$st" = enabled ] && run "$ADB" shell pm disable-user --user 0 "$p"; done < "$STATE"
run "$ADB" install -r "$APK"                                     # plain install: call-log permission stays grantable
run "$ADB" shell pm enable "$WB" >/dev/null 2>&1 || true         # if restore-samsung.sh disabled it
run "$ADB" shell am start -n "$WB/.app.MainActivity"
cat <<'MSG'

Done. On the phone: tap "Set up your Galaxy watch", then follow docs/capture/FIRST-SESSION.md.
To undo everything at any time:  capture/restore-samsung.sh
MSG

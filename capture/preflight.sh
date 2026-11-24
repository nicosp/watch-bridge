#!/usr/bin/env bash
# Verify everything that can be checked WITHOUT the watch, before a capture.
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(cd "$HERE/.." && pwd)"
. "$ROOT/env.sh"
ok(){ printf '  \033[32mOK\033[0m  %s\n' "$*"; }
no(){ printf '  \033[31mXX\033[0m  %s\n' "$*"; }
warn(){ printf '  \033[33m!!\033[0m  %s\n' "$*"; }

echo "Machine-side capture preflight:"
$ADB devices | grep -q "emulator-.*device" && ok "emulator running" || no "emulator NOT running — ./bt-to-emulator.sh"
for p in com.samsung.accessory com.samsung.android.app.watchmanager com.samsung.android.gearnplugin; do
  $ADB shell pm path "$p" >/dev/null 2>&1 && ok "installed: $p" || no "MISSING: $p (adb install private/apk/)"
done
FR="$(command -v frida || echo "$ROOT/.venv/bin/frida")"
[ -x "$FR" ] && ok "frida host CLI: $("$FR" --version 2>/dev/null)" || no "frida CLI missing (pip install frida-tools)"
[ -f "$PRIVATE/tools/frida-server" ] && ok "frida-server staged ($(du -h "$PRIVATE/tools/frida-server"|cut -f1))" || warn "frida-server not staged (plaintext capture needs it)"
$ADB shell 'ls /data/local/tmp/frida-server' >/dev/null 2>&1 && ok "frida-server pushed to emulator" \
  || warn "frida-server NOT pushed yet — see PRECAPTURE.md §2 (manual: adb push + run)"
$ADB shell pidof frida-server >/dev/null 2>&1 && ok "frida-server running on emulator" || warn "frida-server not running yet"
[ -x "$ROOT/bt-to-emulator.sh" ] && ok "bridge script present" || no "bt-to-emulator.sh missing"

echo
echo "Manual, on the WATCH (cannot be auto-checked):"
echo "  [ ] Reactivation Lock OFF (FINDINGS §6) — do this before any reset/re-pair"
echo "  [ ] Watch charged and within ~1 m"
echo
echo "When all OK/handled: ./capture.sh ; python3 parse.py out"

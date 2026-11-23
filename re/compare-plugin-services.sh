#!/usr/bin/env bash
# Compare the SAP services and service code of other Tizen watch plugins with the
# Watch3 plugin (private/apk/gearnplugin.apk), the one the specs were built from.
#
#   re/compare-plugin-services.sh private/apk/plugins/*.apk
#
# For each APK: diffs the declared SAP service profiles (accessoryservices XMLs:
# service IDs, channels, roles), then compares the service classes at bytecode
# level (re/plugin_classes.py). Uses dexdump and aapt only, so it needs little
# memory and no decompile. Extracted classes go to private/re/plugin-classes/.
set -uo pipefail
. "$(cd "$(dirname "$0")/.." && pwd)/env.sh"
HERE="$(cd "$(dirname "$0")" && pwd)"
BASE="$PRIVATE/apk/gearnplugin.apk"
OUT="$PRIVATE/re/plugin-classes"; mkdir -p "$OUT"
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
[ -f "$BASE" ] || { echo "missing $BASE" >&2; exit 1; }

name() { "$BT/aapt" dump badging "$1" 2>/dev/null | sed -nE "1s/.*name='com\.samsung\.android\.([^']*)'.*/\1/p"; }

profiles() {  # <apk> <label>: dump the two service-profile XMLs, paths resolved via the resource table
  for x in accessoryservices hmaccessoryservices_new; do
    p=$("$BT/aapt" dump --values resources "$1" 2>/dev/null | grep -A1 "xml/$x:" | grep -oE '"res/[^"]+"' | head -1 | tr -d '"')
    [ -n "$p" ] && "$BT/aapt" dump xmltree "$1" "$p" 2>/dev/null \
      | sed -E 's/\(line=[0-9]+\)//; s/0x7f[0-9a-f]{6}/RES/g' > "$work/$2-$x.txt"
  done
}

classes() {  # <apk> <label>
  [ -d "$OUT/$2" ] && return
  mkdir -p "$work/dex-$2"; unzip -q -o "$1" 'classes*.dex' -d "$work/dex-$2"
  for d in "$work/dex-$2"/classes*.dex; do "$BT/dexdump" -d "$d" 2>/dev/null; done \
    | python3 -I "$HERE/plugin_classes.py" extract "$OUT/$2"
  rm -rf "$work/dex-$2"
}

b=$(name "$BASE"); profiles "$BASE" "$b"; classes "$BASE" "$b"
for apk in "$@"; do
  n=$(name "$apk"); [ -n "$n" ] || { echo "== $apk: not a plugin APK"; continue; }
  echo "######## $n ($(basename "$apk"))"
  profiles "$apk" "$n"
  for x in accessoryservices hmaccessoryservices_new; do
    if diff -q "$work/$b-$x.txt" "$work/$n-$x.txt" >/dev/null; then echo "== $x: identical to $b"
    else echo "== $x: differs from $b"; diff "$work/$b-$x.txt" "$work/$n-$x.txt" | grep -E '^[<>].*(id=|name=|serviceImpl=)'; fi
  done
  classes "$apk" "$n"
  python3 -I "$HERE/plugin_classes.py" compare "$OUT/$b" "$OUT/$n"
done

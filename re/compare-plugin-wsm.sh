#!/usr/bin/env bash
# Compare the Samsung WSM libraries inside watch plugin APKs with the audited build.
#
#   re/compare-plugin-wsm.sh private/apk/plugins/*.apk
#
# For each APK: checks it is signed by Samsung, then finds libwsm2.so and
# libwsm2_jni.so, either directly in the APK or inside an embedded Accessory
# Service APK (plugins ship one in assets/), and compares their SHA-256 with
# WSM_AUDITED in env.sh. Differing libraries are kept in private/re/wsm-variants/
# for re/wsm_audit.py. Nothing is installed or executed.
set -uo pipefail
. "$(cd "$(dirname "$0")/.." && pwd)/env.sh"
SAMSUNG_CERT=34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42
OUT="$PRIVATE/re/wsm-variants"; mkdir -p "$OUT"
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT

badging() { "$BT/aapt2" dump badging "$1" 2>/dev/null | head -1 | sed -E "s/.*name='([^']*)'.*versionName='([^']*)'.*/\1 \2/"; }
signer()  { "$BT/apksigner" verify --print-certs "$1" 2>/dev/null | grep -m1 'SHA-256' | awk '{print $NF}'; }

check_libs() {  # <apk> <label>
  local apk="$1" label="$2" d="$work/libs" f h abi
  rm -rf "$d"; mkdir -p "$d"
  unzip -qo "$apk" 'lib/*/libwsm2*.so' -d "$d" 2>/dev/null || { echo "    $label: no WSM libraries"; return; }
  for f in "$d"/lib/*/libwsm2*.so; do
    abi="$(basename "$(dirname "$f")")"; h="$(sha256sum "$f" | cut -d' ' -f1)"
    if [ "$abi" = arm64-v8a ]; then
      if printf '%s\n' "$WSM_AUDITED" | >/dev/null grep -cx "$h $(basename "$f")"; then
        echo "    $label $abi/$(basename "$f"): SAME as audited"
      else
        echo "    $label $abi/$(basename "$f"): DIFFERENT ($h)"
        cp "$f" "$OUT/${h:0:12}-$(basename "$f")"
      fi
    else
      echo "    $label $abi/$(basename "$f"): $h"
    fi
  done
}

for apk in "$@"; do
  echo "== $(basename "$apk"): $(badging "$apk")"
  cert="$(signer "$apk")"
  [ "$cert" = "$SAMSUNG_CERT" ] && echo "    signed by Samsung" || { echo "    NOT signed by Samsung's key ($cert): skipped"; continue; }
  check_libs "$apk" "direct"
  unzip -Z1 "$apk" 'assets/*.apk' 2>/dev/null | while read -r inner; do
    unzip -qo "$apk" "$inner" -d "$work/inner"
    ia="$work/inner/$inner"
    echo "    embedded $(basename "$inner"): $(badging "$ia"), signer $( [ "$(signer "$ia")" = "$SAMSUNG_CERT" ] && echo Samsung || echo OTHER)"
    check_libs "$ia" "  embedded"
  done
done
echo "Differing arm64 libraries (if any) were copied to private/re/wsm-variants/ for re/wsm_audit.py."

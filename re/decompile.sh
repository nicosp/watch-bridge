#!/usr/bin/env bash
# Decompile Samsung's APKs with jadx into private/re/ (gitignored), the layout the
# protocol docs refer to: `$RE/re/plugin-src/...` means private/re/plugin-src/...
# (set RE=private when reading the docs/services/*/*.md specs).
#
#   re/decompile.sh            # needs jadx on PATH (https://github.com/skylot/jadx)
set -euo pipefail
. "$(cd "$(dirname "$0")/.." && pwd)/env.sh"
command -v jadx >/dev/null || { echo "jadx not found on PATH" >&2; exit 1; }
OUT="$PRIVATE/re"; mkdir -p "$OUT"
# One jadx at a time with a capped heap: parallel runs with big heaps exhausted RAM.
# 4 GB suffices for every plugin (2.5 GB thrashes on the Watch Active2 plugin).
export JAVA_OPTS="${JAVA_OPTS:--Xmx4g -XX:+UseSerialGC}"
dec() {  # <apk> <outdir>
  if [ ! -f "$PRIVATE/apk/$1" ]; then echo "skip: private/apk/$1 not present"; return; fi
  echo "jadx $1 -> private/re/$2"
  jadx -q --show-bad-code -d "$OUT/$2" "$PRIVATE/apk/$1" || true   # jadx exits 1 on any partial class
}
dec gearnplugin.apk                              plugin-src     # Galaxy Watch3 Plugin
dec com.samsung.accessory.apk                    accessory-src  # Samsung Accessory Service (SAP, WSM)
dec com.samsung.android.app.watchmanager.apk     wm-src         # Galaxy Wearable
mkdir -p "$OUT/lib"
[ -f "$SAMSUNG_ACCESSORY_APK" ] && unzip -qo "$SAMSUNG_ACCESSORY_APK" 'lib/arm64-v8a/libwsm2*.so' -d "$OUT/lib" \
  && echo "native libs -> private/re/lib/lib/arm64-v8a/ (for re/wsm_*.py)"

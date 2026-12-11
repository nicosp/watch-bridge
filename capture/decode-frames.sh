#!/usr/bin/env bash
# Decode a Watch Bridge frame recording (watch-data/frames-*.txt from Export
# diagnostics) into readable messages, and show what Watch Bridge does with each
# message from the watch. Needs a JDK and org.json (./doctor.sh --fix); no watch
# or device.
#
#   capture/decode-frames.sh frames-20261123-101500.txt          # all messages
#   capture/decode-frames.sh frames-....txt -p /system/weather    # one service
#   capture/decode-frames.sh frames-....txt -x -v                 # full payloads, acks
#   capture/decode-frames.sh frames-....txt -n                    # without Watch Bridge's reactions
#
# Encrypted messages are listed but can't be decrypted offline.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/../env.sh"
[ -n "$JSON_JAR" ] && [ -f "$JSON_JAR" ] || { echo "decode-frames needs org.json: run ./doctor.sh --fix" >&2; exit 1; }
OUT="$HERE/frames/out"; mkdir -p "$OUT"
T="$ROOT/sap/src/main/java/io/github/nicosp/watchbridge/transport"
# The transport and every service codec, the router and the decoder (services/diagnostics).
mapfile -t SRC < <(printf '%s\n' "$T"/{Crc16,SapProtocol,SapVersion,SapFrame,SapMessages,SapService,PeerHandshake,SapCompression,SapFragments,SapReliability}.java
                   find "$ROOT/services" -mindepth 2 -maxdepth 2 -name '*.java' ! -name '*Tests.java' | sort)
# Rebuild when any source is newer than the compiled decoder.
CLS="$OUT/io/github/nicosp/watchbridge/services/FrameDecoder.class"
if [ ! -f "$CLS" ] || [ -n "$(find "${SRC[@]}" -newer "$CLS" 2>/dev/null)" ]; then
  javac -nowarn -encoding UTF-8 -cp "$JSON_JAR" -d "$OUT" "${SRC[@]}"
fi
exec java -cp "$OUT:$JSON_JAR" io.github.nicosp.watchbridge.services.FrameDecoder "$@"

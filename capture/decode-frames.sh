#!/usr/bin/env bash
# Decode a Watch Bridge frame recording (watch-data/frames-*.txt from Export
# diagnostics) into readable messages, and show what Watch Bridge does with each
# message from the watch. Needs a JDK (Gradle builds the decoder and fetches
# org.json on the first run); no watch or device.
#
#   capture/decode-frames.sh frames-20261123-101500.txt          # all messages
#   capture/decode-frames.sh frames-....txt -p /system/weather    # one service
#   capture/decode-frames.sh frames-....txt -x -v                 # full payloads, acks
#   capture/decode-frames.sh frames-....txt -n                    # without Watch Bridge's reactions
#
# Encrypted messages are listed but can't be decrypted offline.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
D="$ROOT/services/build/decoder"   # ./gradlew :services:decoder: services, sap and org.json
# Rebuild when any transport or service source is newer than the decoder.
if [ ! -f "$D/services.jar" ] || [ -n "$(find "$ROOT/sap/src/main" "$ROOT/services" -path "$ROOT/services/build" -prune -o -name '*.java' -newer "$D/services.jar" -print -quit)" ]; then
  "$ROOT/gradlew" --no-daemon --console=plain -q -p "$ROOT" :services:decoder >&2
fi
exec java -cp "$D/*" io.github.nicosp.watchbridge.services.FrameDecoder "$@"

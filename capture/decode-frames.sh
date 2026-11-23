#!/usr/bin/env bash
# Decode a Watch Bridge frame recording (watch-data/frames-*.txt from Export
# diagnostics) into readable messages. Needs only a JDK; no watch or device.
#
#   capture/decode-frames.sh frames-20261123-101500.txt          # all messages
#   capture/decode-frames.sh frames-....txt -p /system/weather    # one service
#   capture/decode-frames.sh frames-....txt -x -v                 # full hex, acks
#
# Encrypted messages are listed but can't be decrypted offline.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$(dirname "$HERE")"
OUT="$HERE/frames/out"; mkdir -p "$OUT"
T="$ROOT/sap/src/io/github/nicosp/watchbridge/transport"
SRC=("$T/Crc16.java" "$T/SapProtocol.java" "$T/SapFrame.java" "$T/SapMessages.java" "$T/SapService.java"
     "$T/PeerHandshake.java" "$T/SapCompression.java" "$T/SapFragments.java" "$T/SapReliability.java"
     "$HERE/frames/FrameDecoder.java")
# Rebuild when any source is newer than the compiled decoder.
if [ ! -f "$OUT/FrameDecoder.class" ] || [ -n "$(find "${SRC[@]}" -newer "$OUT/FrameDecoder.class" 2>/dev/null)" ]; then
  javac -nowarn -d "$OUT" "${SRC[@]}"
fi
exec java -cp "$OUT" FrameDecoder "$@"

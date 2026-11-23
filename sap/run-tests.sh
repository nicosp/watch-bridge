#!/usr/bin/env bash
# Unit tests for the SAP transport layer (pure-Java parts; no watch/Android/native).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
rm -rf "$HERE/out"; mkdir -p "$HERE/out"
javac -d "$HERE/out" \
  "$HERE/src/com/example/sap/Crc16.java" \
  "$HERE/src/com/example/sap/SapProtocol.java" \
  "$HERE/src/com/example/sap/SapFrame.java" \
  "$HERE/src/com/example/sap/SapMessages.java" \
  "$HERE/src/com/example/sap/SapService.java" \
  "$HERE/src/com/example/sap/PeerHandshake.java" \
  "$HERE/src/com/example/sap/SapCompression.java" \
  "$HERE/src/com/example/sap/SapFragments.java" \
  "$HERE/src/com/example/sap/SapReliability.java"
javac -cp "$HERE/out" -d "$HERE/out" "$HERE/test/SapTests.java" "$HERE/test/SapMessagesTests.java" "$HERE/test/PeerHandshakeTests.java" "$HERE/test/SapFragmentsTests.java" "$HERE/test/SapReliabilityTests.java"
rc=0
java -cp "$HERE/out" SapTests || rc=1
echo
java -cp "$HERE/out" SapMessagesTests || rc=1
echo
java -cp "$HERE/out" PeerHandshakeTests || rc=1
echo
java -cp "$HERE/out" SapFragmentsTests || rc=1
echo
java -cp "$HERE/out" SapReliabilityTests || rc=1
exit $rc

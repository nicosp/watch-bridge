#!/usr/bin/env bash
# Unit tests for the SAP transport layer (pure-Java parts; no watch/Android/native).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
rm -rf "$HERE/out"; mkdir -p "$HERE/out"
javac -d "$HERE/out" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/Crc16.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapProtocol.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapFrame.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapMessages.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapService.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/PeerHandshake.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapCompression.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapFragments.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/SapReliability.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/secure/WsmCrypto.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/secure/CipherChannel.java" \
  "$HERE/src/io/github/nicosp/watchbridge/transport/secure/JavaWsmCrypto.java"
javac -cp "$HERE/out" -d "$HERE/out" "$HERE/test/SapTests.java" "$HERE/test/SapMessagesTests.java" "$HERE/test/PeerHandshakeTests.java" "$HERE/test/SapFragmentsTests.java" "$HERE/test/SapReliabilityTests.java" "$HERE/test/JavaWsmCryptoTests.java"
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
echo
java -cp "$HERE/out" io.github.nicosp.watchbridge.transport.secure.JavaWsmCryptoTests || rc=1
exit $rc

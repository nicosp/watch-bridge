#!/usr/bin/env bash
# Make a replay fixture from a Watch Bridge frame recording: every message the watch sent on one
# service, one per line, for services/src/test/java/FixtureReplayTests (./gradlew test).
#
#   capture/make-fixture.sh frames-20261211-062927.txt /system/music services/music/fixtures/watch3-controls.txt
#
# A recording holds message contents. Read the fixture before committing it, and remove or
# replace anything personal (names, numbers, addresses, places, titles you don't want public).
# This script flags the obvious ones, but can't know everything.
# Replace text with text of the same length: some messages (notifications) carry length fields.
# Leave out binary payloads that are the user's own data (file contents such as voice memos).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
[ $# -eq 3 ] || { sed -n 2,11p "$0" | sed 's/^# \{0,1\}//'; exit 2; }
REC="$1" PROFILE="$2" OUT="$3"
TMP="$(mktemp)"; trap 'rm -f "$TMP"' EXIT
"$HERE/decode-frames.sh" "$REC" -n -p "$PROFILE" -e "$TMP" > /dev/null
mkdir -p "$(dirname "$OUT")"
{
  echo "# Messages a watch sent on $PROFILE, from a Watch Bridge recording,"
  echo "# replayed by FixtureReplayTests (services/src/test/java). Made with capture/make-fixture.sh; reviewed for personal data."
  awk -F'\t' -v p="$PROFILE" '$1 == p' "$TMP"
} > "$OUT"
echo "$(grep -vc '^#' "$OUT") messages -> $OUT"
# things that are often personal: Bluetooth/MAC addresses, e-mail, 7+ digit numbers, IPv4, long hex blobs
if grep -nE '([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}|\+?[0-9][0-9 ()-]{6,}[0-9]|\b([0-9]{1,3}\.){3}[0-9]{1,3}\b' "$OUT" | cut -c1-160; then
  echo "check the lines above before committing" >&2
fi

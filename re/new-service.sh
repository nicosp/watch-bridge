#!/usr/bin/env bash
# Starts a new watch service (services/ADD-A-SERVICE.md): a codec, its test and a spec in
# services/<folder>/, and the test's codec_test line in run-all-tests.sh. Prints the rest of the
# checklist (registration, routing, the app side).
#   re/new-service.sh <folder> <Name> <profile>
#   re/new-service.sh findphone Fmp /system/fmp
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[ $# -eq 3 ] || { sed -n 2,6p "$0" | sed 's/^# \{0,1\}//'; exit 2; }
DIR="$1" NAME="$2" PROFILE="$3"
[[ "$DIR" =~ ^[a-z][a-z0-9]*$ ]] || { echo "folder: lower-case letters and digits, like findphone" >&2; exit 2; }
[[ "$NAME" =~ ^[A-Z][A-Za-z0-9]*$ ]] || { echo "Name: a Java class-name start, like Fmp" >&2; exit 2; }
[[ "$PROFILE" =~ ^/[A-Za-z0-9_/.-]+$ ]] || { echo "profile: the SAP profile, like /system/fmp" >&2; exit 2; }
D="$ROOT/services/$DIR"
for f in "$D/${NAME}Codec.java" "$D/${NAME}Tests.java"; do [ ! -e "$f" ] || { echo "already there: ${f#"$ROOT"/}" >&2; exit 1; }; done
mkdir -p "$D"
UPPER="$(echo "$DIR" | tr '[:lower:]' '[:upper:]')"
REG="$(grep -F "| $PROFILE |" "$ROOT/services/SAP-REGISTRY.md" | head -1 || true)"

cat > "$D/${NAME}Codec.java" <<EOF
// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;

/**
 * $PROFILE (services/$DIR/$UPPER.md): what the watch sends and what the phone answers, built
 * exactly as Samsung's phone does. Pure Java, no Android classes.
 */
public final class ${NAME}Codec {
    private ${NAME}Codec() {}

    /** The message's msgId, or null if it has none. */
    public static String kind(byte[] p) {
        String s = new String(p, StandardCharsets.UTF_8);
        int k = s.indexOf("\"msgId\""); if (k < 0) return null;
        int q1 = s.indexOf('"', s.indexOf(':', k) + 1); int q2 = q1 < 0 ? -1 : s.indexOf('"', q1 + 1);
        return q2 < 0 ? null : s.substring(q1 + 1, q2);
    }
}
EOF

cat > "$D/${NAME}Tests.java" <<EOF
// SPDX-License-Identifier: GPL-3.0-or-later
import io.github.nicosp.watchbridge.services.${NAME}Codec;
import java.nio.charset.StandardCharsets;

public class ${NAME}Tests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    public static void main(String[] a) {
        System.out.println("$PROFILE:");
        ok("kind reads the msgId", "x-req".equals(${NAME}Codec.kind(u("{\"msgId\":\"x-req\"}"))));
        ok("kind without a msgId", ${NAME}Codec.kind(u("{}")) == null);
        // TODO: every reply, byte for byte against $UPPER.md; field types; broken input
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
EOF

[ -e "$D/$UPPER.md" ] || cat > "$D/$UPPER.md" <<EOF
# $PROFILE

Registry: ${REG:-not in services/SAP-REGISTRY.md yet}

Source: Samsung's phone side (class and line for each fact), and recordings from a real watch
(model, date).

## Framing

## Messages

| Direction | msgId | Fields (JSON type) | Phone does |
|---|---|---|---|

## A conversation

## Open questions

- TODO(capture):
EOF

# register the test: after the last codec_test line
T="$ROOT/run-all-tests.sh"
if ! grep -qE "^[[:space:]]*codec_test $DIR ${NAME}Tests\$" "$T"; then
  last="$(grep -nE '^[[:space:]]*codec_test [a-z0-9]+ [A-Za-z0-9]+$' "$T" | tail -1 | cut -d: -f1)"
  sed -i "${last}a\\  codec_test $DIR ${NAME}Tests" "$T"
fi

echo "Made services/$DIR/${NAME}Codec.java, ${NAME}Tests.java and $UPPER.md; added codec_test $DIR ${NAME}Tests."
cat <<EOF
Next (services/ADD-A-SERVICE.md):
  4. sap/src/io/github/nicosp/watchbridge/transport/SapService.java: register $PROFILE in defaults()
  5. services/router/WatchRouter.java: a P_ constant, a case in route(), the handler, Actions methods;
     tests in services/router/WatchRouterTests.java
  6. app/.../WatchActions.java (the Actions methods), Features.java and strings.xml (feature switch)
  7. DebugInject on the emulator; sim-test/SimWatch.java and a need line in sim-test/build.sh
  8. capture/make-fixture.sh once a real watch has sent it
EOF

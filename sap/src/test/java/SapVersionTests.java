// SPDX-License-Identifier: GPL-3.0-or-later
import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.transport.SapMessages;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapVersion;

/**
 * SapVersion replaced comparisons with literal version numbers in the transport. Each check here
 * is the literal comparison as it was, against the named one, for every version 0..2000.
 */
public class SapVersionTests extends Checks {
    static void same(String name, java.util.function.IntPredicate was, java.util.function.IntPredicate now) {
        for (int v = 0; v <= 2000; v++) if (was.test(v) != now.test(v)) { ok(name + " at version " + v, false); return; }
        ok(name, true);
    }

    @Test public void run() {
        System.out.println("SAP versions (named thresholds = the literal comparisons they replaced):");
        same("supported (>= 512)", v -> v >= 512, SapVersion::supported);
        same("unique id in peer description (>= 518)", v -> v >= 518, SapVersion::hasUniqueId);
        same("device category (>= 769)", v -> v >= 769, SapVersion::hasDeviceCategory);
        same("classic handshake SUCCESS (>= 769)", v -> v >= 769, SapVersion::classicConfirm);
        same("WSM unique-id identities (>= 770)", v -> v >= 770, SapVersion::wsmUsesUniqueIds);
        same("compression fields (>= 771)", v -> v >= 771, SapVersion::hasCompressionFields);
        same("reserved capability session (>= 771)", v -> v >= 771, SapVersion::reservedCapabilitySession);
        same("auth protocol (< 773 ? 1 : 2)", v -> (v < 773 ? 1 : 2) == 2, v -> SapVersion.authProtocol(v) == 2);
        same("capability role flags (>= 774)", v -> v >= 774, SapVersion::capabilityRoleFlags);
        same("short lengths (>= 1025)", v -> v >= 1025, SapVersion::shortLengths);
        same("session id limit", v -> true, v -> SapVersion.sessionIdLimit(v) == (v >= 771 ? 992 : v >= 770 ? 1021 : 1022));
        same("negotiateVersion", v -> true, v -> SapProtocol.negotiateVersion(v) == ((v < SapProtocol.PHONE_PROTOCOL_VERSION && v >= 512) ? v : SapProtocol.PHONE_PROTOCOL_VERSION));
        same("crcEnabled (clMode 0)", v -> v == 513, v -> SapProtocol.crcEnabled(v, 0));
        same("skipAuth (authMode 3)", v -> v <= 512, v -> SapProtocol.skipAuth(v, SapProtocol.AUTH_MODE_SECURE));
        same("skipAuth (authMode 0)", v -> v <= 512 || v >= 1025, v -> SapProtocol.skipAuth(v, SapProtocol.AUTH_MODE_NONE));
        same("lengthSize (CSDU 256)", v -> (v < 1025 ? 2 : 1) == 1, v -> SapProtocol.lengthSize(v, 256) == 1);
        same("hasSeq (reliable, tlMode 0)", v -> v == 513, v -> SapMessages.hasSeq(SapProtocol.QOS_RELIABILITY_ENABLE, v, 0));
        same("old constant names unchanged", v -> true, v -> SapProtocol.AUTH_V2_MIN_VERSION == 773 && SapProtocol.CAP_RESERVED_MIN_VERSION == 771
            && SapProtocol.CAP_ROLE_FLAGS_MIN_VERSION == 774 && SapProtocol.VERSION_SKIP_SECURITY_MIN == 1025);
    }
}

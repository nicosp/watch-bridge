// Which paired Bluetooth devices count as a supported watch (WatchDetector).
package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.testing.Checks;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import org.junit.Test;
import java.util.*;

public class WatchDetectorTests extends Checks {
    private static final Set<UUID> SAP = Collections.singleton(SapProtocol.SAP_RFCOMM_UUID);
    private static final Set<UUID> HEADSET = Collections.singleton(UUID.fromString("0000111e-0000-1000-8000-00805f9b34fb"));
    private static byte[] data(int... v) { byte[] b = new byte[v.length]; for (int i = 0; i < b.length; i++) b[i] = (byte) v[i]; return b; }

    @Test public void run() {
        for (String n : new String[]{ "Galaxy Watch3 (A1B2)", "Galaxy Watch 3", "Galaxy Watch (0F3C)", "Galaxy Watch Active(12AB)",
                "Galaxy Watch Active2 (12AB)", "Gear S2 (12AB)", "Gear S3 (12AB)", "Gear Sport (12AB)", "galaxy watch3" })
            ok("by name: " + n, WatchDetector.isWatch(n, null, null));
        for (String n : new String[]{ "Galaxy Watch4 (A1B2)", "Galaxy Watch10", "Galaxy Watch FE (A1B2)", "Galaxy Watch Ultra", "Gear IconX (12AB)",
                "Gear Fit2 Pro (12AB)", "Gear S (12AB)", "Galaxy Buds2 (12AB)" })
            ok("not a supported model, even with the service: " + n, !WatchDetector.isWatch(n, null, SAP));

        ok("renamed, by its service", WatchDetector.isWatch("Living room", null, SAP));
        ok("no name, by its service", WatchDetector.isWatch(null, null, SAP));
        ok("a headset is not a watch", !WatchDetector.isWatch("My headset", null, HEADSET));
        ok("nothing known", !WatchDetector.isWatch(null, null, null));

        byte[] tizen = data(9, 0xFF, 0x75, 0, 1, 0, 2, 0, 1, 2, 2), wear = data(16, 0xFF, 0x75, 0, 1, 0, 2, 0, 1, 2, 0xFF, 0, 0, 0x43, 0x04);
        ok("renamed, by manufacturer data", WatchDetector.isWatch("Living room", tizen, null));
        ok("manufacturer data with a device id (Wear OS)", !WatchDetector.isWatch("Living room", wear, null));
        ok("other manufacturer data", !WatchDetector.isTizenWatchData(data(9, 0xFF, 0x75, 0, 1, 0, 3, 0, 1, 2, 2)));
        ok("short manufacturer data", !WatchDetector.isTizenWatchData(data(3, 0xFF, 0x75, 0)));
    }
}

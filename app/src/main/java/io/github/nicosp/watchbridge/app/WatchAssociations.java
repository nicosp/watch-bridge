package io.github.nicosp.watchbridge.app;

import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Android adds a new companion-device association each time a watch is set up, also when it already
 * has one, and then reports the watch in range once for each. Only the newest is kept per watch.
 */
final class WatchAssociations {
    private static final String TAG = "WatchAssociations";
    private WatchAssociations() {}

    /**
     * Removes all but the newest watch association of each address. The newest always stays, because
     * the watch role (calls, contacts, messages) goes with the last one. The pairing isn't touched.
     */
    static void removeOlder(Context c) {
        CompanionDeviceManager cdm = c.getSystemService(CompanionDeviceManager.class);
        if (cdm == null) return;
        Map<Integer, String> watches = new HashMap<>();
        for (AssociationInfo a : cdm.getMyAssociations())
            if (AssociationRequest.DEVICE_PROFILE_WATCH.equals(a.getDeviceProfile()) && a.getDeviceMacAddress() != null)
                watches.put(a.getId(), a.getDeviceMacAddress().toString().toUpperCase(Locale.ROOT));
        List<Integer> older = older(watches);
        if (older.isEmpty()) return;
        for (int id : older) {
            try { cdm.disassociate(id); } catch (RuntimeException e) { Log.w(TAG, "remove " + id + ": " + e); }
        }
        Log.i(TAG, "removed " + older.size() + " older association(s)");
        // before Android 16 presence is observed by address, maybe through one just removed: ask again
        for (Map.Entry<Integer, String> w : watches.entrySet())
            if (!older.contains(w.getKey()) && older.stream().anyMatch(id -> w.getValue().equals(watches.get(id))))
                observePresence(cdm, w.getKey(), w.getValue());
    }

    /** The ids that aren't the newest (highest) of their address. */
    static List<Integer> older(Map<Integer, String> addressById) {
        Map<String, Integer> newest = new HashMap<>();
        addressById.forEach((id, addr) -> newest.merge(addr, id, Math::max));
        List<Integer> r = new ArrayList<>();
        new TreeMap<>(addressById).forEach((id, addr) -> { if (!newest.get(addr).equals(id)) r.add(id); });
        return r;
    }

    /** Wakes WatchPresenceService when the watch comes into range: by association id on Android 16+, by address before. */
    @SuppressWarnings("deprecation")
    static void observePresence(CompanionDeviceManager cdm, int id, String addr) {
        try {
            if (Build.VERSION.SDK_INT >= 36)
                cdm.startObservingDevicePresence(new ObservingDevicePresenceRequest.Builder().setAssociationId(id).build());
            else if (addr != null) cdm.startObservingDevicePresence(addr);
        } catch (Exception e) { Log.w(TAG, "watch presence: " + e); }
    }
}

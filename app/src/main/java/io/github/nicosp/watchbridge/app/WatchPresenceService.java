package io.github.nicosp.watchbridge.app;

import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.companion.CompanionDeviceService;
import android.content.Intent;
import android.util.Log;

import java.util.Locale;

/** Companion-device presence: the system wakes us when the associated watch comes into range. */
public class WatchPresenceService extends CompanionDeviceService {
    @Override public void onDeviceAppeared(AssociationInfo info) {
        String addr = info.getDeviceMacAddress() == null ? null : info.getDeviceMacAddress().toString().toUpperCase(Locale.ROOT);
        // A report still on its way when the user forgot the watch must not bring it back
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        if (cdm != null && cdm.getMyAssociations().stream().noneMatch(a -> a.getId() == info.getId())) {
            Log.i("WatchPresence", "a forgotten watch is in range: ignored"); return;
        }
        Log.i("WatchPresence", "watch in range: " + addr);
        WatchService.watchInRange();
        Intent i = new Intent(this, WatchService.class);
        if (addr != null) i.putExtra("watch_addr", addr);
        try { startForegroundService(i); } catch (Exception e) { Log.w("WatchPresence", "start service: " + e); }
    }
    @Override public void onDeviceDisappeared(AssociationInfo info) { Log.i("WatchPresence", "watch out of range"); }
}

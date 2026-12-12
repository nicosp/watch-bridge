package io.github.nicosp.watchbridge.app;

import android.app.NotificationManager;
import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchSettings;

/**
 * Do Not Disturb on the phone and the watch's "Turn on now" follow each other (off by default),
 * as Samsung's SyncDNDManager does on Samsung phones (services/hostmanager/SETTINGS.md):
 * <ul>
 *   <li>the phone's filter changes (PhoneNotificationListener): the watch's setting follows;</li>
 *   <li>the watch changes it: the phone's filter follows, through the notification listener
 *       (priority only when on, all when off);</li>
 *   <li>the watch sends its whole file (on connecting, or the Watch settings screen opening): the
 *       phone's state wins.</li>
 * </ul>
 * Each side is only changed when it differs, so the two never echo each other.
 */
final class DndSync {
    private static final String TAG = "DndSync";
    private DndSync() {}

    static boolean on(Context c) { return Features.dndSync(c); }
    /** Whether the phone can be followed and changed: the notification listener is connected. */
    static boolean available() { return PhoneNotificationListener.instance() != null; }

    /** The phone's Do Not Disturb is on (any filter but "all"). */
    static boolean phoneOn(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        int f = nm == null ? NotificationManager.INTERRUPTION_FILTER_UNKNOWN : nm.getCurrentInterruptionFilter();
        return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
    }

    /** The phone's filter changed. */
    static void phoneChanged(Context c) {
        if (!on(c)) return;
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !hm.connected() || !hm.settings.has(WatchSettings.DND_NOW)) return;
        boolean phone = phoneOn(c);
        if (phone == hm.settings.on(WatchSettings.DND_NOW)) return;
        Log.i(TAG, "phone Do Not Disturb " + (phone ? "on" : "off") + ": the watch follows");
        WatchService.sendHostManager(hm.changeSetting(WatchSettings.DND_NOW, String.valueOf(phone)));
        shown();
    }

    /** The Watch settings screen, if open, shows the watch's new state. */
    private static void shown() { Runnable ui = WatchService.watchSettingsUi; if (ui != null) ui.run(); }

    /** The watch's advanced settings arrived (whole) or changed on the watch. */
    static void watchChanged(Context c, HostManagerSession hm) {
        if (!on(c) || !hm.settings.has(WatchSettings.DND_NOW)) return;
        boolean watch = hm.settings.on(WatchSettings.DND_NOW), phone = phoneOn(c);
        if (watch == phone) return;
        if (hm.settings.lastWasFullSync()) {
            Log.i(TAG, "watch Do Not Disturb " + (watch ? "on" : "off") + " on connecting: the phone's state wins");
            WatchService.sendHostManager(hm.changeSetting(WatchSettings.DND_NOW, String.valueOf(phone)));
            shown();
            return;
        }
        PhoneNotificationListener l = PhoneNotificationListener.instance();
        if (l == null) { Log.w(TAG, "watch Do Not Disturb changed, but notification access is off"); return; }
        Log.i(TAG, "watch Do Not Disturb " + (watch ? "on" : "off") + ": the phone follows");
        try {
            l.requestInterruptionFilter(watch ? NotificationManager.INTERRUPTION_FILTER_PRIORITY : NotificationManager.INTERRUPTION_FILTER_ALL);
        } catch (RuntimeException e) { Log.w(TAG, "requestInterruptionFilter: " + e); }
    }
}

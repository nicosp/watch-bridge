package io.github.nicosp.watchbridge.app;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Notification access: feeds posted/removed notifications to NotificationForwarder (the
 * Samsung wire format lives there and in NotificationCodec), the ringing alarm to AlarmMirror
 * and media sessions to MediaBridge. The user grants "Notification access" once.
 */
public class PhoneNotificationListener extends NotificationListenerService {
    private static volatile PhoneNotificationListener sInstance;
    static PhoneNotificationListener instance() { return sInstance; }

    @Override public void onListenerConnected() {
        sInstance = this; MediaBridge.start(getApplicationContext());
        try {                                      // an alarm already ringing when we (re)start
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (AlarmMirror.fromClockApp(sbn)) AlarmMirror.describe(sbn, "already showing");
                if (AlarmMirror.isAlarm(sbn)) AlarmMirror.onPosted(sbn);
            }
        } catch (RuntimeException e) { Log.w("AlarmMirror", "active notifications: " + e); }
    }
    @Override public void onListenerDisconnected() { sInstance = null; }
    @Override public void onInterruptionFilterChanged(int filter) { DndSync.phoneChanged(getApplicationContext()); }

    @Override public void onNotificationPosted(StatusBarNotification sbn, RankingMap map) {
        if (AlarmMirror.fromClockApp(sbn)) AlarmMirror.describe(sbn, "posted");
        if (AlarmMirror.isAlarm(sbn)) { AlarmMirror.onPosted(sbn); NotificationForwarder.removed(sbn); return; }   // ringing alarm -> alarm service (clear any card)
        Ranking r = new Ranking();
        NotificationForwarder.posted(this, sbn, map != null && map.getRanking(sbn.getKey(), r) ? r : null);
    }
    @Override public void onNotificationRemoved(StatusBarNotification sbn, RankingMap map, int reason) {
        if (AlarmMirror.fromClockApp(sbn)) AlarmMirror.describe(sbn, "removed (reason " + reason + ")");
        AlarmMirror.onRemoved(sbn);
        NotificationForwarder.removed(sbn);
    }
}

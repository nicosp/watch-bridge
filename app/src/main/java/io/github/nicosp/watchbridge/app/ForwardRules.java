package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationManager;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Which notifications go to the watch and how they alert there (NotificationForwarder), as plain rules. */
final class ForwardRules {
    private ForwardRules() {}

    /** Samsung's filter (PackageUtil / NotificationListener:244-271): not ours, not media, not ongoing (except VoIP calls). */
    static boolean candidate(boolean ours, String template, int flags, boolean voipCall) {
        if (ours) return false;
        if (template != null && template.contains("MediaStyle")) return false;   // music: the music service shows it
        return (flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) == 0 || voipCall;
    }
    /** An incoming call (CallStyle, callType 1) from an app other than the phone dialer: the call service handles carrier calls. */
    static boolean voipIncoming(String category, String template, int callType) {
        return Notification.CATEGORY_CALL.equals(category) && template != null && template.contains("CallStyle") && callType == 1;
    }
    /** Low importance: silent, no status-bar icon ("Physical keyboards configured", backup reminders). Unknown importance isn't. */
    static boolean quiet(int importance) {
        return importance != NotificationManager.IMPORTANCE_UNSPECIFIED && importance <= NotificationManager.IMPORTANCE_LOW;
    }

    /** bit0 vibrate, bit1 sound, 4 muted (DND / silent channel still alerts as "muted"); low importance = no alert. */
    static int alert(int importance, boolean allowedNow, boolean vibrates, boolean sounds) {
        if (importance <= NotificationManager.IMPORTANCE_LOW) return 0;
        if (!allowedNow) return NotificationCodec.ALERT_MUTED;
        int a = (vibrates ? NotificationCodec.ALERT_VIBRATE : 0) | (sounds ? NotificationCodec.ALERT_SOUND : 0);
        return a == 0 ? NotificationCodec.ALERT_MUTED : a;
    }
    /** No alert, however it would alert: an update that shouldn't, or Android's group alert rules (our choice). */
    static boolean noAlert(boolean update, int flags, String group, int groupAlertBehavior) {
        if (update && (flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0) return true;
        boolean summary = (flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        return group != null && groupAlertBehavior == (summary ? Notification.GROUP_ALERT_CHILDREN : Notification.GROUP_ALERT_SUMMARY);
    }

    /** The buttons the watch gets: the first 3 with a title of their own. */
    static <A> List<A> buttons(A[] all, Function<A, String> title) {
        List<A> out = new ArrayList<>(); Set<String> titles = new HashSet<>();
        if (all != null) for (A a : all) {
            if (out.size() == 3) break;
            String t = title.apply(a);
            if (t != null && titles.add(t)) out.add(a);
        }
        return out;
    }
}

package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Telephony;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Marks a conversation read on the phone for a text read on the watch. Android lets only the
 * default SMS app write read status, so this presses the "Mark as read" button on that app's
 * notification for the conversation, when it shows one. Nothing to do when there's none: the
 * text was then already seen on the phone.
 */
final class SmsReadMarker {
    private static final String TAG = "SmsReadMarker";
    private SmsReadMarker() {}

    static void markRead(Context c, String address, String name) {
        PhoneNotificationListener l = PhoneNotificationListener.instance();
        String pkg = Telephony.Sms.getDefaultSmsPackage(c);
        if (l == null || pkg == null) { Log.i(TAG, "read on the watch: no notification access or no SMS app"); return; }
        try {
            for (StatusBarNotification sbn : l.getActiveNotifications()) {
                Notification n = sbn.getNotification();
                if (!pkg.equals(sbn.getPackageName()) || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || !matches(n, address, name)) continue;
                Notification.Action a = markReadAction(n);
                if (a == null) { Log.i(TAG, "read on the watch: the SMS app's notification has no \"Mark as read\" button"); return; }
                NotificationForwarder.sendIntent(a.actionIntent, null);
                Log.i(TAG, "read on the watch: pressed \"" + a.title + "\" on the SMS app's notification");
                return;
            }
        } catch (Exception e) { Log.w(TAG, "mark read: " + e); return; }
        Log.i(TAG, "read on the watch: the SMS app shows no notification for that conversation");
    }

    /** The conversation's notification: its title or a message's sender is the contact, or its number. */
    static boolean matches(Notification n, String address, String name) {
        List<String> who = new ArrayList<>();
        Bundle x = n.extras;
        for (String k : new String[]{ Notification.EXTRA_TITLE, Notification.EXTRA_CONVERSATION_TITLE, Notification.EXTRA_TITLE_BIG }) {
            CharSequence v = x.getCharSequence(k); if (v != null) who.add(v.toString());
        }
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs != null) for (Parcelable p : msgs) if (p instanceof Bundle) {
            CharSequence s = ((Bundle) p).getCharSequence("sender"); if (s != null) who.add(s.toString());
        }
        return matches(who, address, name);
    }
    static boolean matches(List<String> who, String address, String name) {
        String tail = lastDigits(address);
        for (String w : who) {
            if (name != null && !name.isEmpty() && w.trim().equalsIgnoreCase(name.trim())) return true;
            if (tail.length() >= 6 && lastDigits(w).equals(tail)) return true;
        }
        return false;
    }
    /** The last 8 digits of a number (country code and spacing differ between the two). */
    static String lastDigits(String s) {
        String d = s == null ? "" : s.replaceAll("[^0-9]", "");
        return d.length() > 8 ? d.substring(d.length() - 8) : d;
    }
    /** By its semantic action, else by an English title. */
    static Notification.Action markReadAction(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions) if (a.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ) return a;
        for (Notification.Action a : n.actions) {
            String t = a.title == null ? "" : a.title.toString().toLowerCase(Locale.ROOT);
            if (t.contains("mark as read") || t.equals("read")) return a;
        }
        return null;
    }
}

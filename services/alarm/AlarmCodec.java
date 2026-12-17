package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;

/**
 * Alarm (/system/alarm, channel 100), as the plugin's saalarm provider
 * (docs/services/alarm/ALARM.md): plain UTF-8 JSON, "msgId", plain send (not secure).
 * This service MIRRORS A RINGING PHONE ALARM to the watch; it does not sync the list.
 */
public final class AlarmCodec {
    public static final int CHANNEL_ID = 100;
    public static final String NOTI_REQ = "alarm-notification-req", NOTI_RSP = "alarm-notification-rsp",
        ALERT_IND = "alarm-alert-ind", ACTION_REQ = "alarm-action-req", ACTION_RSP = "alarm-action-rsp",
        WATCH_MUTE_REQ = "watch-mute-alarm-req", MUTE_REQ = "mute-alarm-req";
    public static final String A_ENABLE = "enable", A_DISABLE = "disable", A_SNOOZE = "snooze-alarm",
        A_DISMISS = "dismiss-alarm", A_SNOOZE_SMART = "snooze-smart", A_DISMISS_SMART = "dismiss-smart";
    private AlarmCodec() {}

    /** Samsung Clock's snooze counts: snzRepeat is an index into this (ALARM.md). */
    public static final int[] SNOOZE_COUNTS = { 1, 2, 3, 5, 10 };

    /** A ringing alarm as the watch expects it (14 keys, Samsung field order). */
    public static final class Ringing {
        public int id; public String name; public int hhmm; public boolean snoozeAllowed = true;
        public long alertTimeMs, nowMs; public int snzDurationIdx = 1, snzRepeatIdx = 2;
        /** Sent as snzCount: the snoozes LEFT. The Watch3's alert app shows Snooze only when snz is 1
         *  and snzCount > 0 (AlarmMobileAlertApp::_initAlarmValue; ALARM.md); -1 = all of them. */
        public int snoozesLeft = -1;
    }
    /** snzCount for the watch: 0 without snooze, else the snoozes left (all of snzRepeat's by default). */
    static int snzCount(Ringing r) {
        if (!r.snoozeAllowed) return 0;
        if (r.snoozesLeft >= 0) return r.snoozesLeft;
        return SNOOZE_COUNTS[Math.max(0, Math.min(SNOOZE_COUNTS.length - 1, r.snzRepeatIdx))];
    }

    public static byte[] notificationResponse() {
        return u("{\"msgId\":\"" + NOTI_RSP + "\",\"result\":\"success\",\"version\":100}");
    }
    public static byte[] alertOn(Ringing r) {
        StringBuilder b = new StringBuilder("{\"msgId\":\"" + ALERT_IND + "\",\"value\":\"on\",\"id\":").append(r.id);
        if (r.name != null) b.append(",\"alarmName\":").append(quote(r.name));
        b.append(",\"alarmTime\":").append(r.hhmm).append(",\"active\":1,\"snz\":").append(r.snoozeAllowed ? 1 : 0)
         .append(",\"alertTime\":").append(r.alertTimeMs).append(",\"snzDuration\":").append(r.snzDurationIdx)
         .append(",\"snzRepeat\":").append(r.snzRepeatIdx).append(",\"snzCount\":").append(snzCount(r))
         .append(",\"currentTime\":").append(r.nowMs).append(",\"alarmSoundType\":0,\"unlimitedSnooze\":")
         .append(r.snoozeAllowed ? -1 : -1).append('}');
        return u(b.toString());
    }
    public static byte[] alertOff(int id) { return u("{\"msgId\":\"" + ALERT_IND + "\",\"value\":\"off\",\"id\":" + id + "}"); }
    public static byte[] actionResponse(int id) { return u("{\"msgId\":\"" + ACTION_RSP + "\",\"id\":" + id + "}"); }
    public static byte[] muteRequest() { return u("{\"msgId\":\"" + MUTE_REQ + "\"}"); }

    /** Samsung dispatches by substring on the raw text, in this order (ALARM.md, Impl:625-631); so do we. */
    public static String kind(byte[] p) {
        String s = new String(p, StandardCharsets.UTF_8);
        for (String k : new String[]{ ACTION_REQ, NOTI_REQ, WATCH_MUTE_REQ }) if (s.contains(k)) return k;
        return null;
    }

    public static int hhmm(long timeMs) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(timeMs);
        return c.get(Calendar.HOUR_OF_DAY) * 100 + c.get(Calendar.MINUTE);
    }
    public static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch == '\r') b.append("\\r"); else if (ch == '\n') b.append("\\n"); else if (ch == '\t') b.append("\\t");
            else if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}

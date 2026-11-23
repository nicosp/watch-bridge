package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Calendar (/system/calendar, channel 101), as the plugin's sacalendar provider
 * (services/calendar/CALENDAR.md): plain UTF-8 JSON with "msgId"; event bodies are
 * vCalendar-like text in "vcs"/"deleted_vcs" built EXACTLY like VCalComposer
 * (property order, CRLF, local wall-clock time with a literal Z, 101-char texts).
 * Plus the pure sync state (window, sequence, snapshot diff).
 */
public final class CalendarCodec {
    public static final int CHANNEL_ID = 101, MAX_TEXT = 101, DEFAULT_MAX_EVENTS = 1500, DEFAULT_MAX_ALLDAY = 750;
    public static final String CHANGE_REQ = "calendar-change-req", CHANGE_RSP = "calendar-change-rsp",
        LIST_REQ = "calendar-listwithoption-req", LIST_RSP = "calendar-listwithoption-rsp",
        UPDATE_IND = "calendar-update-ind", UPDATE_ACK = "calendar-update-ack",
        DATECHANGED_REQ = "calendar-datechanged-req", DATECHANGED_RSP = "calendar-datechanged-rsp",
        SEQUENCE_REQ = "calendar-sequence-req", SEQUENCE_RSP = "calendar-sequence-rsp",
        FDOW_REQ = "calendar-firstdayofweek-req", FDOW_RSP = "calendar-firstdayofweek-rsp", FDOW_ACK = "calendar-firstdayofweek-ack",
        HOMETZ_REQ = "calendar-home-timezone-req", HOMETZ_RSP = "calendar-home-timezone-rsp", HOMETZ_ACK = "calendar-home-timezone-ack",
        GEARCHANGE_REQ = "calendar-gearchange-req", GEARCHANGE_RSP = "calendar-gearchange-rsp",
        RECONNECT_GEARCHANGE_REQ = "calendar-reconnect-gearchange-req", RECONNECT_GEARCHANGE_RSP = "calendar-reconnect-gearchange-rsp",
        ACTION_REQ = "calendar-action-req", ACTION_RSP = "calendar-action-rsp", ACTION_ACK = "calendar-action-ack", ACTION_IND = "calendar-action-ind",
        ACTIONUPDATE_ACK = "calendar-actionupdate-ack", INTENT_REQ = "calendar-intent-req", INTENT_RSP = "calendar-intent-rsp";
    private CalendarCodec() {}

    /** One calendar instance (CalendarContract.Instances row + its event + reminders). */
    public static final class Instance {
        public long eventId = -1, begin, end; public boolean allDay, repeat, editable, deletable;
        public String title, description, location, timezone, organizer; public int color, selfAttendeeStatus;
        public final List<int[]> reminders = new ArrayList<>();          // {method, minutes}
        public String watchUid;                                         // events created on the watch
    }

    /** One watch-side edit (GearChangeReq). uid < 0 = new event. */
    public static final class Edit {
        public boolean deleted, repeat, allDay; public long uid = -1, originalStart; public String watchUid, organizer, timezone = "UTC";
        public long start = -1, end = -1; public String summary, location, description; public final List<int[]> alarms = new ArrayList<>();
    }
    /** GearChangeReq.fromJSON: {count, list:[{ISDELETED, UID, WATCHUID, REPEAT, ORIGINALSTART, ORGANIZER, TIMEZONE, ALLDAY, DTSTART, DTEND, SUMMARY, LOCATION, DESCRIPTION, ALARM_LIST}]} */
    /** @return the edits, or null on a JSON error (Samsung then replies failure). */
    public static List<Edit> parseGearChange(String json, TimeZone local) {
        List<Edit> out = new ArrayList<>();
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            org.json.JSONArray l = o.optJSONArray("list"); if (l == null || o.optInt("count", l.length()) <= 0) return out;
            for (int i = 0; i < l.length(); i++) {
                org.json.JSONObject e = l.optJSONObject(i); if (e == null) continue; Edit x = new Edit();
                x.deleted = !e.isNull("ISDELETED") && !"0".equals(String.valueOf(e.opt("ISDELETED")));
                // getLong like Samsung: a UID that isn't a number fails the whole message (failure
                // reply) instead of turning an edit into an insert, i.e. a duplicate event.
                if (!e.isNull("UID")) x.uid = e.getLong("UID");
                x.watchUid = e.isNull("WATCHUID") ? null : String.valueOf(e.opt("WATCHUID"));
                x.repeat = e.optInt("REPEAT", 0) != 0; x.originalStart = e.optLong("ORIGINALSTART", 0);
                x.organizer = e.isNull("ORGANIZER") ? null : e.optString("ORGANIZER"); x.timezone = e.isNull("TIMEZONE") ? "UTC" : e.optString("TIMEZONE", "UTC");
                x.allDay = e.optInt("ALLDAY", 0) == 1;
                if (!e.isNull("DTSTART")) x.start = parseTime(e.optString("DTSTART"), local);
                if (!e.isNull("DTEND")) x.end = parseTime(e.optString("DTEND"), local);
                x.summary = e.isNull("SUMMARY") ? null : e.optString("SUMMARY"); x.location = e.isNull("LOCATION") ? null : e.optString("LOCATION");
                x.description = e.isNull("DESCRIPTION") ? null : e.optString("DESCRIPTION");
                org.json.JSONArray al = e.optJSONArray("ALARM_LIST");
                if (al != null) for (int j = 0; j < al.length(); j++) { org.json.JSONObject a = al.optJSONObject(j); if (a != null) x.alarms.add(new int[]{ a.optInt("ACTION", 1), a.optInt("TRIGGER", 0) }); }
                out.add(x);
            }
        } catch (Exception e) { return null; }
        return out;
    }
    /** android.text.format.Time.parse + toMillis (Samsung CommonUtils.getTimeMillis): "yyyyMMdd" (all-day, UTC),
     *  "yyyyMMddTHHmmss" (local), "...Z" (UTC). -1 if unparseable. */
    public static long parseTime(String s, TimeZone local) {
        if (s == null) return -1; String t = s.trim();
        try {
            // Exact shapes only, and no rolling over (month 13, hour 25), like Time.parse.
            if (t.matches("\\d{8}")) { SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US); f.setLenient(false); f.setTimeZone(TimeZone.getTimeZone("UTC")); return f.parse(t).getTime(); }
            if (!t.matches("\\d{8}T\\d{6}Z?")) return -1;
            boolean utc = t.endsWith("Z"); String b = utc ? t.substring(0, t.length() - 1) : t;
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US); f.setLenient(false); f.setTimeZone(utc ? TimeZone.getTimeZone("UTC") : local);
            return f.parse(b).getTime();
        } catch (Exception e) { return -1; }
    }

    /** calendar-action-ind: a reminder fired (vcs WITHOUT VALARM). */
    public static byte[] actionInd(long eventId, int notifyId, String vcs) {
        return u("{\"msgId\":\"calendar-action-ind\",\"id\":" + eventId + ",\"notifyId\":" + notifyId + ",\"vcs\":" + AlarmCodec.quote(vcs) + "}");
    }
    /** calendar-actionupdate-ind: the alert was handled on the phone. */
    public static byte[] actionUpdateInd() { return u("{\"msgId\":\"calendar-actionupdate-ind\",\"result\":\"success\",\"reason\":100}"); }

    // ---------------------------------------------------------------- vcs body
    public static String vcs(Instance e, boolean withReminders, TimeZone local) {
        StringBuilder b = new StringBuilder("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n");
        if (e.eventId != -1) b.append("UID:").append(e.eventId).append("\r\n");
        if (notEmpty(e.watchUid)) b.append("WATCHUID:").append(e.watchUid).append("\r\n");
        if (notEmpty(e.description)) b.append("DESCRIPTION:").append(cut(e.description).replace("\r\n", "\n").replace("\n", "\r\n ")).append("\r\n");
        b.append("DTEND:").append(dateTime(e.end, local)).append("\r\n");
        b.append("DTSTART:").append(dateTime(e.begin, local)).append("\r\n");
        if (notEmpty(e.location)) b.append("LOCATION:").append(cut(e.location)).append("\r\n");
        if (notEmpty(e.title)) b.append("SUMMARY:").append(cut(e.title)).append("\r\n");
        if (e.color != 0) b.append("COLOR:").append(e.color).append("\r\n");
        b.append("ALLDAY:").append(e.allDay ? 1 : 0).append("\r\n");
        if (notEmpty(e.timezone)) b.append("TIMEZONE:").append(e.timezone).append("\r\n");
        String st = status(e.selfAttendeeStatus); if (st != null) b.append("STATUS:").append(st).append("\r\n");
        b.append("ORIGINALSTART:").append(e.begin).append("\r\n");
        if (withReminders && !e.reminders.isEmpty()) {
            List<int[]> r = new ArrayList<>(e.reminders); r.sort((x, y) -> Integer.compare(y[1], x[1]));   // minutes descending
            b.append("BEGIN:VALARM\r\n");
            for (int[] x : r) b.append("ACTION:").append(x[0]).append("\r\nTRIGGER:-PT").append(x[1]).append("M\r\n");
            b.append("END:VALARM\r\n");
        }
        b.append("REPEAT:").append(e.repeat ? 1 : 0).append("\r\nEDITABLE:").append(e.editable ? 1 : 0)
         .append("\r\nDELETABLE:").append(e.deletable ? 1 : 0).append("\r\nORGANIZER:").append(e.organizer).append("\r\n");
        return b.append("END:VEVENT\r\nEND:VCALENDAR\r\n\r\n").toString();
    }
    /** Samsung CommonUtils.getDateTimeString: LOCAL wall-clock time + literal "Z" (not real UTC). */
    public static String dateTime(long ms, TimeZone local) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd,HHmmss", Locale.ENGLISH); f.setTimeZone(local);
        String[] p = f.format(new Date(ms)).split(","); return p[0] + "T" + p[1] + "Z";
    }
    static String cut(String s) {
        if (s.length() < MAX_TEXT) return s;
        int n = MAX_TEXT; if (Character.isHighSurrogate(s.charAt(n - 1))) n--;
        return s.substring(0, n);
    }
    static String status(int self) {
        switch (self) { case 1: return "CONFIRMED"; case 2: return "CANCELLED"; case 3: case 4: return "TENTATIVE"; default: return null; }
    }
    private static boolean notEmpty(String s) { return s != null && !s.isEmpty(); }

    /** Samsung EventCountCalculator: all-day first up to its cap, then timed (begin DESC) to the total. */
    public static List<Instance> select(List<Instance> all, int maxEvents, int maxAllday) {
        int total = maxEvents > 0 ? maxEvents : DEFAULT_MAX_EVENTS, allCap = maxAllday > 0 ? maxAllday : DEFAULT_MAX_ALLDAY;
        List<Instance> ad = new ArrayList<>(), timed = new ArrayList<>(), out = new ArrayList<>();
        for (Instance i : all) (i.allDay ? ad : timed).add(i);
        ad.sort((x, y) -> Long.compare(y.eventId, x.eventId)); timed.sort((x, y) -> Long.compare(y.begin, x.begin));
        for (Instance i : ad) { if (out.size() >= Math.min(allCap, total)) break; out.add(i); }
        for (Instance i : timed) { if (out.size() >= total) break; out.add(i); }
        return out;
    }

    // ---------------------------------------------------------------- messages
    public static byte[] common(String msgId, boolean ok) { return u("{\"msgId\":\"" + msgId + "\",\"result\":\"" + (ok ? "success" : "failure") + "\",\"reason\":0}"); }
    public static byte[] sequence(long seq) { return u("{\"msgId\":\"" + SEQUENCE_RSP + "\",\"sequence\":" + seq + "}"); }
    public static byte[] firstDayOfWeek(int calendarDay) { return u("{\"msgId\":\"" + FDOW_RSP + "\",\"data\":\"" + calendarDay + "\"}"); }
    public static byte[] homeTimezone() { return u("{\"msgId\":\"" + HOMETZ_RSP + "\",\"preferences_home_tz_enabled\":false}"); }
    public static byte[] list(List<String> vcs) {
        StringBuilder b = new StringBuilder("{\"msgId\":\"" + LIST_RSP + "\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":")
            .append(vcs.size()).append(",\"list\":[");
        for (int i = 0; i < vcs.size(); i++) { if (i > 0) b.append(','); b.append("{\"vcs\":").append(AlarmCodec.quote(vcs.get(i))).append('}'); }
        return u(b.append("]}").toString());
    }
    public static byte[] update(List<String> added, List<String> deleted, long seq) {
        StringBuilder b = new StringBuilder("{\"msgId\":\"" + UPDATE_IND + "\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":")
            .append(added.size()).append(",\"deleted_count\":").append(deleted.size()).append(",\"sequence\":").append(seq).append(",\"list\":[");
        boolean first = true;
        for (String v : added)   { if (!first) b.append(','); first = false; b.append("{\"vcs\":").append(AlarmCodec.quote(v)).append('}'); }
        for (String v : deleted) { if (!first) b.append(','); first = false; b.append("{\"deleted_vcs\":").append(AlarmCodec.quote(v)).append('}'); }
        return u(b.append("]}").toString());
    }

    // ---------------------------------------------------------------- sync state
    /** Per-watch sync state (Samsung GearInfo + SACalendarData snapshot). */
    public static final class Sync {
        public long start = Long.MAX_VALUE, end = 0, sequence = -1; public boolean supportSync, reminders;
        public int maxEvents, maxAllday;
        private final LinkedHashSet<String> snapshot = new LinkedHashSet<>();

        public synchronized void reset(boolean supportSync) { start = Long.MAX_VALUE; end = 0; sequence = 0; snapshot.clear(); this.supportSync = supportSync; }
        public synchronized boolean hasWindow() { return end != 0; }
        /** Conflict check for a watch edit (Samsung: Modification table): has the phone's copy of this
         *  event changed since we last sent it? Then the watch edit is dropped and the next diff re-sends it. */
        public synchronized boolean phoneChanged(long eventId, List<String> current) {
            String k = "\r\nUID:" + eventId + "\r\n";
            java.util.Set<String> was = new java.util.HashSet<>(), now = new java.util.HashSet<>();
            for (String v : snapshot) if (v.contains(k)) was.add(v);
            for (String v : current) if (v.contains(k)) now.add(v);
            return !was.equals(now);
        }
        /** listwithoption: widen the window to the union, remember what we sent. */
        public synchronized List<String> list(long s, long e, List<String> vcs) {
            if (start > s) start = s; if (end < e) end = e;
            snapshot.addAll(vcs); return vcs;
        }
        public synchronized void replaceWindow(long s, long e) { start = s; end = e; }
        /** Diff current vs snapshot; returns the update-ind or null if nothing changed (or not synced yet). */
        public synchronized byte[] diff(List<String> current) {
            if (sequence < 0) return null;
            LinkedHashSet<String> cur = new LinkedHashSet<>(current);
            List<String> added = new ArrayList<>(), deleted = new ArrayList<>();
            for (String v : cur) if (!snapshot.contains(v)) added.add(v);
            for (String v : snapshot) if (!cur.contains(v)) deleted.add(v);
            if (added.isEmpty() && deleted.isEmpty()) return null;
            snapshot.clear(); snapshot.addAll(cur); sequence++;
            return update(added, deleted, sequence);
        }
    }

    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}

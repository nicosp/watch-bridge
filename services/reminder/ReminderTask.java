// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A watch reminder (wire item, REMINDER-APP.md §3) as the fields of a Tasks.org task, and back.
 * Pure Java; the Android store (app ReminderBridge) reads and writes the task.
 *
 * Title, done, due time, all-day and repeat map directly. A check list becomes lines of the
 * task's notes, "- [ ] text" or "- [x] text", a Markdown check list as Tasks.org shows it. Everything else
 * (colour, alarm ids, alert strength, place alerts...) stays in the stored wire item, so a
 * reminder edited on the phone goes back to the watch with it.
 */
public final class ReminderTask {
    public String title = "";
    public final List<String[]> checks = new ArrayList<>();   // {text, "1" checked / "0"}
    public boolean done;
    public long due = -1;                                     // ms, -1 = none
    public boolean allDay;
    public String rrule;                                      // null = once
    public long modified;                                     // ms

    // ---- watch -> task ----------------------------------------------------------------
    public static ReminderTask fromWire(JSONObject it) {
        ReminderTask t = new ReminderTask();
        t.title = it.optString("title", it.optString("text", ""));
        JSONArray cl = it.optJSONArray("check_list");
        if (cl != null) for (int i = 0; i < cl.length(); i++) {
            JSONObject c = cl.optJSONObject(i); if (c == null) continue;
            t.checks.add(new String[]{ c.optString("text_item", ""), c.optBoolean("check_item", false) ? "1" : "0" });
        }
        t.done = it.optInt("item_status", 0) == 2;
        t.modified = it.optLong("modified_time", 0);
        int type = it.optInt("event_type", 0);
        JSONObject alarm = it.optJSONObject("alarm_items");
        if ((type == 1 || type == 4 || type == 7) && alarm != null) {
            t.due = alarm.optLong("time_to_alarm", -1);
            int repeat = alarm.optInt("repeat_type", 0);
            String r = alarm.optString("rrule", "");
            t.rrule = repeat == 5 && !r.isEmpty() ? r : legacyRule(repeat, alarm.optInt("repeat_weekdays", 0));
        }
        JSONObject dates = it.optJSONObject("dates_items");
        if (t.due < 0 && dates != null) { t.due = dates.optLong("dates_start_time", -1); t.allDay = dates.optBoolean("is_all_day", true); }
        return t;
    }

    /** repeat_type 1-4 (and weekdays) as an RRULE; null for once or ones we can't express. */
    static String legacyRule(int repeat, int weekdays) {
        switch (repeat) {
            case 1: return "FREQ=DAILY";
            case 2: {
                String days = days(weekdays);
                return days.isEmpty() ? "FREQ=WEEKLY" : "FREQ=WEEKLY;BYDAY=" + days;
            }
            case 3: return "FREQ=MONTHLY";
            case 4: return "FREQ=YEARLY";
            default: return null;
        }
    }
    private static final int[] DAY_BITS = { 0x1000000, 0x100000, 0x10000, 0x1000, 0x100, 0x10, 0x1 };
    private static final String[] DAY_NAMES = { "SU", "MO", "TU", "WE", "TH", "FR", "SA" };
    static String days(int bits) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < DAY_BITS.length; i++) if ((bits & DAY_BITS[i]) != 0) b.append(b.length() == 0 ? "" : ",").append(DAY_NAMES[i]);
        return b.toString();
    }

    /** The check list as task notes. */
    public String notes() {
        StringBuilder b = new StringBuilder();
        for (String[] c : checks) b.append(b.length() == 0 ? "" : "\n").append("1".equals(c[1]) ? "- [x] " : "- [ ] ").append(c[0]);
        return b.toString();
    }
    /** Task notes back to a check list: lines "- [ ]" or "- [x]" (the "- " or "* " optional); other lines are ignored. */
    public void setNotes(String notes) {
        checks.clear();
        if (notes == null) return;
        for (String l : notes.split("\n")) {
            String s = l.trim();
            if (s.startsWith("- ") || s.startsWith("* ")) s = s.substring(2).trim();
            if (s.startsWith("[ ]")) checks.add(new String[]{ s.substring(3).trim(), "0" });
            else if (s.startsWith("[x]") || s.startsWith("[X]")) checks.add(new String[]{ s.substring(3).trim(), "1" });
        }
    }

    // ---- task -> watch ----------------------------------------------------------------
    /**
     * This task as a wire item. base = the item as last stored (null for a reminder made on the
     * phone): its other fields are kept, the task's fields replace theirs.
     */
    public JSONObject toWire(JSONObject base, String uuid, long now) throws JSONException {
        JSONObject it = base == null ? newItem(uuid, modified > 0 ? modified : now) : new JSONObject(base.toString());
        it.put("uuid", uuid);
        it.put("title", title == null ? "" : title);
        it.remove("text");
        if (checks.isEmpty()) it.remove("check_list");
        else {
            JSONArray a = new JSONArray();
            for (String[] c : checks) a.put(new JSONObject().put("text_item", c[0]).put("check_item", "1".equals(c[1])));
            it.put("check_list", a);
        }
        it.put("item_status", done ? 2 : (base == null ? 0 : Math.min(base.optInt("item_status", 0), 1)));
        it.put("modified_time", modified > 0 ? modified : now);
        it.put("is_deleted", false);
        int type = it.optInt("event_type", 0);
        boolean timed = type == 1 || type == 4 || type == 7;
        if (due >= 0 && (timed || type == 0)) {
            JSONObject alarm = it.optJSONObject("alarm_items");
            if (alarm == null) alarm = new JSONObject().put("gear_alarm_id", 0);
            alarm.put("time_to_alarm", due);
            alarm.remove("repeat_weekdays");
            if (rrule == null || rrule.isEmpty()) { alarm.put("repeat_type", 0); alarm.remove("rrule"); }
            else { alarm.put("repeat_type", 5); alarm.put("rrule", rrule); }
            it.put("alarm_items", alarm);
            it.put("event_type", rrule == null || rrule.isEmpty() ? 1 : 4);
            if (!it.has("alert_type")) it.put("alert_type", 16);
            it.put("event_status", done ? 3 : due > now ? 1 : 2);
        } else if (due < 0 && timed) {                              // the due time was removed on the phone
            it.remove("alarm_items"); it.remove("alert_type");
            it.put("event_type", 0); it.put("event_status", 3);
        }
        return it;
    }

    private static JSONObject newItem(String uuid, long now) throws JSONException {
        return new JSONObject().put("uuid", uuid).put("event_type", 0).put("item_status", 0)
            .put("created_time", now).put("modified_time", now).put("event_status", 3)
            .put("time_dismissed", 0).put("notification_time", 0).put("snooze_time", 0)
            .put("item_color", "FFFAFAFA").put("item_color_index", 0).put("space_id", "LOCAL_SPACE")
            .put("attached", 0).put("is_deleted", false);
    }
}

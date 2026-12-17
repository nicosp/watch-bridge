// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Cycle tracking ("Women's Health" on the watch) as Samsung Health does it on channel 999
 * (docs/services/health/CYCLE.md): the capability that turns it on, the cycle tables in the ordinary
 * SYNC_DATA, and the watch's "period started" message. Pure Java; the app keeps the days in
 * Health Connect.
 *
 * Days are epoch days (days since 1970-01-01, the user's calendar day). Predictions are only the
 * next periods: no fertile window or ovulation (both fields sent as 0, and the watch's fertile-window
 * preference off).
 */
public final class CycleSync {
    private CycleSync() {}

    public static final String T_FLOW = "com.samsung.health.cycle.flow", T_PROFILE = "com.samsung.health.cycle.profile",
        T_PREDICTION = "com.samsung.shealth.cycle.prediction", T_PREFERENCES = "com.samsung.shealth.preferences",
        T_MOOD = "com.samsung.health.cycle.mood", T_SYMPTOM = "com.samsung.health.cycle.symptom",
        T_SEX = "com.samsung.health.cycle.sexual_activity", T_NOTE = "com.samsung.health.cycle.note";
    /** The watch's tables of cycle data, which are kept out of the raw health dumps. */
    public static boolean isCycleTable(String t) { return t.startsWith("com.samsung.health.cycle.") || t.equals(T_PREDICTION); }
    public static final String RECEIVER = "com.samsung.mobile.app.shealth.cycle";
    static final long DAY = 86_400_000L;

    /** tracker_feature.cycle_message, as Samsung Health 6.24 sends it (version 1001; the Watch3 has no skin-temperature sensor). */
    public static JSONObject capability() {
        try { return new JSONObject().put("cycle_message", 1001).put("cycle_prediction_based_on_skin_temperature", false); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    // ================================================================ flow days -> periods -> prediction
    /** One bleeding day: amount 1 not specified, 2 light, 3 medium, 4 heavy. */
    public static final class Day {
        public final long day; public final int amount; public String uuid;   // uuid: the watch's row id, when the watch made it
        public Day(long day, int amount) { this.day = day; this.amount = amount; }
    }
    /** A period: {first day, length in days}. Flow days one day apart or less belong to the same period. */
    public static List<long[]> periods(List<Long> days) {
        List<Long> d = new ArrayList<>(new TreeSet<>(days));
        List<long[]> out = new ArrayList<>();
        for (long x : d) {
            long[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && x - (last[0] + last[1] - 1) <= 2) last[1] = x - last[0] + 1;
            else out.add(new long[]{ x, 1 });
        }
        return out;
    }

    /** The estimate: cycle and period length in days, and the next period starts. */
    public static final class Prediction {
        public int cycle, period; public final List<Long> starts = new ArrayList<>(); public int cyclesUsed;
    }
    public static final int PRIOR_CYCLE = 28, PRIOR_PERIOD = 5;
    /** How many pseudo-cycles the population prior counts for; it fades as real cycles are logged. */
    static final double PRIOR_WEIGHT = 2;
    /** Gaps outside this are not taken as a cycle (most often a period that was not logged). */
    static final int MIN_CYCLE = 15, MAX_CYCLE = 50;
    static final int RECENT = 6;

    /**
     * Next periods from the logged ones: the last RECENT cycles of a plausible length, the newest
     * counting most (weights 1..n), pulled towards 28 days (5 for the period) while there are few.
     * Null with no period at all. count = how many future periods to give.
     */
    public static Prediction predict(List<long[]> periods, int count) {
        if (periods.isEmpty()) return null;
        List<Double> cycles = new ArrayList<>(), lengths = new ArrayList<>();
        for (int i = 1; i < periods.size(); i++) {
            long gap = periods.get(i)[0] - periods.get(i - 1)[0];
            if (gap >= MIN_CYCLE && gap <= MAX_CYCLE) cycles.add((double) gap);
        }
        for (long[] p : periods) if (p[1] >= 2 && p[1] <= 10) lengths.add((double) p[1]);   // one day: only the start was logged
        Prediction r = new Prediction();
        List<Double> recent = cycles.subList(Math.max(0, cycles.size() - RECENT), cycles.size());
        r.cyclesUsed = recent.size();
        r.cycle = (int) Math.round(blend(recent, PRIOR_CYCLE));
        r.period = (int) Math.round(blend(lengths.subList(Math.max(0, lengths.size() - RECENT), lengths.size()), PRIOR_PERIOD));
        long last = periods.get(periods.size() - 1)[0];
        for (int i = 1; i <= count; i++) r.starts.add(last + (long) i * r.cycle);
        return r;
    }
    /** Weighted moving average (weights 1..n, newest last) blended with a prior of PRIOR_WEIGHT pseudo-values. */
    static double blend(List<Double> xs, double prior) {
        if (xs.isEmpty()) return prior;
        double sw = 0, s = 0;
        for (int i = 0; i < xs.size(); i++) { double w = i + 1; s += w * xs.get(i); sw += w; }
        double n = xs.size();
        return (PRIOR_WEIGHT * prior + n * (s / sw)) / (PRIOR_WEIGHT + n);
    }

    // ================================================================ rows to the watch
    /** A stable id, so a row sent again replaces the watch's copy. */
    public static String uuid(String key) { return UUID.nameUUIDFromBytes(("wb:cycle:" + key).getBytes(StandardCharsets.UTF_8)).toString(); }
    private static JSONObject row(String key, String deviceUuid, long now) throws Exception {
        return new JSONObject().put("datauuid", uuid(key)).put("deviceuuid", deviceUuid).put("pkg_name", ShealthSync.NODE)
            .put("create_time", now).put("update_time", now);
    }

    /**
     * The cycle tables for one SYNC_DATA: flow days (start_time = the day's local midnight, with
     * its offset), the profile, the predicted periods (dates at 00:00 UTC of the day) and the
     * prediction preferences. Empty (no rows) when no period is known: the watch then stays at
     * its "turn on" screen. offsetMs = the phone's UTC offset now.
     */
    public static TreeMap<String, JSONArray> tables(List<Day> flow, String deviceUuid, int offsetMs, long now) {
        TreeMap<String, JSONArray> t = new TreeMap<>();
        if (flow.isEmpty()) return t;
        try {
            List<Long> days = new ArrayList<>();
            JSONArray f = new JSONArray();
            for (Day d : flow) {
                days.add(d.day);
                JSONObject r = row("flow:" + d.day, deviceUuid, now);
                if (d.uuid != null) r.put("datauuid", d.uuid);
                f.put(r.put("start_time", d.day * DAY - offsetMs).put("time_offset", offsetMs)
                    .put("amount", d.amount < 1 || d.amount > 4 ? 1 : d.amount).put("spotting", 0));
            }
            t.put(T_FLOW, f);
            List<long[]> ps = periods(days);
            Prediction p = predict(ps, 3);
            long last = ps.get(ps.size() - 1)[0];
            t.put(T_PROFILE, new JSONArray().put(row("profile", deviceUuid, now).put("last_start_date", ymd(last)).put("period", p.period).put("cycle", p.cycle)));
            // The watch counts only predictions that start today or earlier (CycleTrackerController::CheckOOBEStatus:
            // menstruation_start_date <= end of today), so the current cycle comes first: the latest start, real or
            // predicted, that is not after today; then the next three.
            long today = Math.floorDiv(now + offsetMs, DAY);
            long k = last > today ? 0 : (today - last) / p.cycle;
            JSONArray pr = new JSONArray();
            for (int i = 0; i < 4; i++) {
                long s = last + (k + i) * p.cycle;
                pr.put(row("prediction:" + i, deviceUuid, now).put("period", p.period).put("cycle", p.cycle)
                    .put("menstruation_start_date", s * DAY).put("menstruation_end_date", (s + p.period - 1) * DAY)
                    .put("fertile_window_start_date", 0).put("fertile_window_end_date", 0).put("ovulation_date", 0));
            }
            t.put(T_PREDICTION, pr);
            t.put(T_PREFERENCES, new JSONArray()
                .put(new JSONObject().put("datauuid", "cycle.period_prediction").put("int_value", 1).put("update_time", now).put("create_time", now))
                .put(new JSONObject().put("datauuid", "cycle.fertile_window_prediction").put("int_value", 0).put("update_time", now).put("create_time", now)));
        } catch (Exception e) { throw new RuntimeException(e); }
        return t;
    }
    static String ymd(long epochDay) {
        LocalDate d = LocalDate.ofEpochDay(epochDay);
        return String.format(Locale.ROOT, "%04d/%02d/%02d", d.getYear(), d.getMonthValue(), d.getDayOfMonth());
    }

    // ================================================================ from the watch
    /** What the watch logged: flow days (spotting = bleeding outside a period), days with sexual activity, and how many other rows (mood, symptoms, notes: not kept). */
    public static final class FromWatch {
        public final List<Day> flow = new ArrayList<>(), spotting = new ArrayList<>();
        public final List<Long> sex = new ArrayList<>();
        public int ignored;
    }
    /** The day of a watch row: its start_time in its own time zone. */
    static long dayOf(JSONObject r) { return Math.floorDiv(r.optLong("start_time") + r.optLong("time_offset"), DAY); }
    public static FromWatch fromWatch(ShealthSync.Sync s) {
        FromWatch w = new FromWatch();
        for (Map.Entry<String, List<JSONObject>> e : s.tables.entrySet()) {
            String t = e.getKey();
            for (JSONObject r : e.getValue()) {
                if (t.equals(T_FLOW)) {
                    if (!r.has("start_time")) continue;
                    Day d = new Day(dayOf(r), r.optInt("amount", 1)); d.uuid = r.optString("datauuid", null);
                    if (r.optInt("spotting", 0) == 1) w.spotting.add(d); else w.flow.add(d);
                } else if (t.equals(T_SEX)) { if (r.has("start_time")) w.sex.add(dayOf(r)); }
                else if (t.equals(T_MOOD) || t.equals(T_SYMPTOM) || t.equals(T_NOTE)) w.ignored++;
                // profile and prediction rows from the watch are our own, sent back
            }
        }
        return w;
    }
    /** Ids of rows the watch deleted (its deleted_data), to match against the flow days' ids. */
    public static List<String> deletedIds(ShealthSync.Sync s) {
        List<String> out = new ArrayList<>();
        for (JSONObject d : s.deleted) { String id = d.optString("datauuid", ""); if (!id.isEmpty()) out.add(id); }
        return out;
    }

    /** A watch MESSAGE to the cycle receiver: "set_start_period" gives the day the user picked, else null. */
    public static Long startPeriodDay(String decodedBody) {
        try {
            JSONObject o = new JSONObject(decodedBody);
            if (!"set_start_period".equals(o.optString("message")) || !o.has("date")) return null;
            return Math.floorDiv(o.getLong("date") + o.optLong("time_offset"), DAY);
        } catch (Exception e) { return null; }
    }
    public static boolean isCycleMessage(ShealthSync.Envelope e) {
        return e != null && "MESSAGE".equals(e.type) && e.receiver != null && e.receiver.endsWith(".shealth.cycle");
    }

    /** Flow days as a list sorted by day, one per day (the heavier amount wins). */
    public static List<Day> merge(List<Day> a) {
        TreeMap<Long, Day> m = new TreeMap<>();
        for (Day d : a) m.merge(d.day, d, (x, y) -> { Day z = new Day(x.day, Math.max(x.amount, y.amount)); z.uuid = x.uuid != null ? x.uuid : y.uuid; return z; });
        List<Day> out = new ArrayList<>(m.values());
        return Collections.unmodifiableList(out);
    }
}

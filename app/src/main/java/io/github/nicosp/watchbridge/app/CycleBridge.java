// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.InsertRecordsResponse;
import android.health.connect.ReadRecordsRequestUsingFilters;
import android.health.connect.ReadRecordsResponse;
import android.health.connect.RecordIdFilter;
import android.health.connect.TimeInstantRangeFilter;
import android.health.connect.datatypes.IntermenstrualBleedingRecord;
import android.health.connect.datatypes.MenstruationFlowRecord;
import android.health.connect.datatypes.MenstruationPeriodRecord;
import android.health.connect.datatypes.Metadata;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.SexualActivityRecord;
import android.os.Build;
import android.os.OutcomeReceiver;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.json.JSONArray;
import org.json.JSONObject;

import io.github.nicosp.watchbridge.R;

import io.github.nicosp.watchbridge.services.CycleSync;
import io.github.nicosp.watchbridge.services.CycleSync.Day;
import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * Cycle tracking for the watch's Women's Health (docs/services/health/CYCLE.md), beta. The periods are
 * kept in Health Connect, so any cycle app that writes there (and reads there) shares them with
 * the watch: Watch Bridge reads the bleeding days of the last year, estimates only the next
 * periods (CycleSync.predict) and sends both to the watch; what is logged on the watch (flow,
 * spotting, sexual activity, "period started") is written to Health Connect. Off by default.
 */
// Only used behind a version check, which Lint can't follow across methods:
// Health Connect (Android 14): every entry point returns early unless active(), which
// checks available() (SDK_INT >= 34) first.
@TargetApi(34)
final class CycleBridge {
    private static final String TAG = "CycleBridge";
    static final String[] PERMISSIONS = {
        "android.permission.health.READ_MENSTRUATION", "android.permission.health.WRITE_MENSTRUATION",
        "android.permission.health.WRITE_INTERMENSTRUAL_BLEEDING", "android.permission.health.WRITE_SEXUAL_ACTIVITY" };
    /** Android 15+: reading data older than 30 days before the permission was granted. */
    static final String HISTORY = "android.permission.health.READ_HEALTH_DATA_HISTORY";
    private static final int DAYS_BACK = 400;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private CycleBridge() {}

    static boolean available(Context c) { return Build.VERSION.SDK_INT >= 34 && c.getSystemService(HealthConnectManager.class) != null; }
    static boolean permitted(Context c) {
        for (String p : PERMISSIONS) if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }
    /** Permissions to ask for (with the history one where Android has it). */
    static String[] toRequest() {
        if (Build.VERSION.SDK_INT < 35) return PERMISSIONS;
        String[] a = new String[PERMISSIONS.length + 1];
        System.arraycopy(PERMISSIONS, 0, a, 0, PERMISSIONS.length); a[PERMISSIONS.length] = HISTORY;
        return a;
    }
    static boolean on(Context c) { return c.getSharedPreferences("cycle", Context.MODE_PRIVATE).getBoolean("on", false); }
    static void set(Context c, boolean on) {
        c.getSharedPreferences("cycle", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply();
        announce(c);
        if (!on) HealthBridge.SYNC.phoneTables = null; else refresh(c, true);
    }

    /**
     * Tell a connected watch at once whether cycle tracking is on: its Women's Health reads the
     * capability (tracker_feature.cycle_message), which the watch otherwise gets only when it
     * connects. Sent unasked, as the answer to its capability request is (INFERRED that the watch
     * takes it unasked: its health service reads capability_type on every message).
     */
    private static void announce(Context ctx) {
        Context c = ctx.getApplicationContext();
        IO.execute(() -> {
            ServiceChannel ch = WatchService.channelFor(WatchRouter.P_PEDOMETER);
            if (ch == null || !HealthBridge.SYNC.capabilityReceived) return;
            boolean on = active(c);
            try {
                ch.send(ShealthSync.capabilityResponse(WatchRouter.SHEALTH_VERSION_CODE, Build.VERSION.SDK_INT,
                    Locale.getDefault().getCountry().toLowerCase(Locale.ROOT), on).getBytes(StandardCharsets.UTF_8));
                Log.i(TAG, "told the watch cycle tracking is " + (on ? "on" : "off"));
            } catch (Exception e) { Log.w(TAG, "capability to the watch: " + e); }
        });
    }
    /** Whether Health Connect holds any period of the last year (answer on a background thread). */
    static void hasHistory(Context ctx, Consumer<Boolean> answer) {
        Context c = ctx.getApplicationContext();
        if (!active(c)) return;
        IO.execute(() -> { try { answer.accept(!readDays(c).isEmpty()); } catch (Exception e) { Log.w(TAG, "reading Health Connect: " + e); } });
    }
    /** The watch asked (capability exchange) and there is no period: a notice to enter the last one, at most once a day. */
    private static void askForStart(Context c) {
        SharedPreferences p = c.getSharedPreferences("cycle", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - p.getLong("asked_at", 0) < 24 * 3600_000L) return;
        p.edit().putLong("asked_at", now).apply();
        PendingIntent tap = PendingIntent.getActivity(c, 15, new Intent(c, MainActivity.class).putExtra(MainActivity.EXTRA_CYCLE_ASK, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notify.post(c, c.getString(R.string.cycle_ask_title), c.getString(R.string.cycle_ask_text), tap);
    }
    /** "Show on phone" from the watch: the period picker now (companion apps may open screens from the
     *  background, as ContextLauncher does), else the notice that opens it. */
    static void openPeriodPicker(Context c) {
        Intent i = new Intent(c, MainActivity.class).putExtra(MainActivity.EXTRA_CYCLE_ASK, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { c.startActivity(i); }
        catch (Exception e) {
            Log.w(TAG, "period picker: " + e);
            PendingIntent tap = PendingIntent.getActivity(c, 15, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notify.post(c, c.getString(R.string.cycle_ask_title), c.getString(R.string.cycle_ask_text), tap);
        }
    }
    /** On, allowed, with the full health sync (Samsung Health's part) on: then the watch is told. */
    static boolean active(Context c) { return on(c) && Features.healthFull(c) && available(c) && permitted(c); }

    // ---------------------------------------------------------------- Health Connect -> watch
    /** Reads Health Connect and sets the tables the next phone SYNC_DATA carries; push: send them now. */
    static void refresh(Context ctx, boolean push) { refresh(ctx, push, false); }
    /** watchAsked: the watch just asked (capability exchange): with no period, the user is asked for one. */
    static void refresh(Context ctx, boolean push, boolean watchAsked) {
        Context c = ctx.getApplicationContext();
        if (!active(c)) return;
        IO.execute(() -> {
            try {
                List<Day> days = readDays(c);
                ZoneOffset now = ZoneId.systemDefault().getRules().getOffset(Instant.now());
                Map<String, JSONArray> t = CycleSync.tables(days, phoneUuid(c), now.getTotalSeconds() * 1000, System.currentTimeMillis());
                HealthBridge.SYNC.phoneTables = t.isEmpty() ? null : t;
                if (days.isEmpty() && watchAsked) askForStart(c);
                Log.i(TAG, days.isEmpty() ? "no period in Health Connect: nothing for the watch yet" : "cycle tables ready (" + days.size() + " day(s))");
                if (push && !t.isEmpty()) {
                    ServiceChannel ch = WatchService.channelFor(WatchRouter.P_PEDOMETER);
                    ShealthSync sh = HealthBridge.SYNC;
                    if (ch != null && sh.capabilityReceived)
                        ch.send(sh.request(sh.syncDataBody(Build.MODEL, System.currentTimeMillis(), t, "CYCLE")).getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) { Log.w(TAG, "reading Health Connect: " + e); }
        });
    }
    /** A stable id for this phone in the rows we send (no hardware id). */
    private static String phoneUuid(Context c) {
        SharedPreferences p = c.getSharedPreferences("cycle", Context.MODE_PRIVATE);
        String u = p.getString("device_uuid", null);
        if (u == null) { u = UUID.randomUUID().toString(); p.edit().putString("device_uuid", u).apply(); }
        return u;
    }

    /** Bleeding days of the last DAYS_BACK days: flow records and the days of period records. */
    private static List<Day> readDays(Context c) throws Exception {
        HealthConnectManager hc = c.getSystemService(HealthConnectManager.class);
        Instant end = Instant.now().plusSeconds(86400), start = end.minusSeconds(86400L * DAYS_BACK);
        List<Day> out = new ArrayList<>();
        for (MenstruationFlowRecord r : read(hc, MenstruationFlowRecord.class, start, end)) {
            int a; switch (r.getFlow()) { case MenstruationFlowRecord.MenstruationFlowType.FLOW_LIGHT: a = 2; break;
                case MenstruationFlowRecord.MenstruationFlowType.FLOW_MEDIUM: a = 3; break;
                case MenstruationFlowRecord.MenstruationFlowType.FLOW_HEAVY: a = 4; break; default: a = 1; }
            out.add(new Day(LocalDate.ofInstant(r.getTime(), r.getZoneOffset()).toEpochDay(), a));
        }
        for (MenstruationPeriodRecord r : read(hc, MenstruationPeriodRecord.class, start, end)) {
            long a = LocalDate.ofInstant(r.getStartTime(), r.getStartZoneOffset()).toEpochDay();
            long b = LocalDate.ofInstant(r.getEndTime().minusMillis(1), r.getEndZoneOffset()).toEpochDay();
            for (long d = a; d <= b && d - a < 15; d++) out.add(new Day(d, 1));
        }
        JSONObject ids = watchIds(c);
        for (Day d : out) { String u = ids.optString(Long.toString(d.day), null); if (u != null) d.uuid = u; }
        return CycleSync.merge(out);
    }
    /** day -> the watch's row id for flow days the watch made, so they go back under its own id. */
    private static JSONObject watchIds(Context c) {
        try { return new JSONObject(c.getSharedPreferences("cycle", Context.MODE_PRIVATE).getString("watch_ids", "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }
    private static void saveWatchIds(Context c, JSONObject ids) {
        c.getSharedPreferences("cycle", Context.MODE_PRIVATE).edit().putString("watch_ids", ids.toString()).apply();
    }
    private static <T extends Record> List<T> read(HealthConnectManager hc, Class<T> type, Instant start, Instant end) throws Exception {
        List<T> out = new ArrayList<>(); Object[] err = { null };
        CountDownLatch done = new CountDownLatch(1);
        hc.readRecords(new ReadRecordsRequestUsingFilters.Builder<>(type)
                .setTimeRangeFilter(new TimeInstantRangeFilter.Builder().setStartTime(start).setEndTime(end).build()).setPageSize(5000).build(),
            Runnable::run, new OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException>() {
                @Override public void onResult(ReadRecordsResponse<T> r) { out.addAll(r.getRecords()); done.countDown(); }
                @Override public void onError(HealthConnectException e) { err[0] = e; done.countDown(); }
            });
        if (!done.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Health Connect did not answer");
        if (err[0] != null) throw (Exception) err[0];
        return out;
    }

    // ---------------------------------------------------------------- watch -> Health Connect
    /** Rows the watch logged in a sync (and its deletions); afterwards the predictions are redone. */
    static void fromWatch(Context ctx, ShealthSync.Sync s) {
        Context c = ctx.getApplicationContext();
        if (!active(c)) return;
        CycleSync.FromWatch w = CycleSync.fromWatch(s);
        List<String> deleted = CycleSync.deletedIds(s);
        IO.execute(() -> {
            List<Record> rs = new ArrayList<>();
            JSONObject ids = watchIds(c);
            for (Day d : w.flow) {
                rs.add(flow(d.day, d.amount));
                try { if (d.uuid != null) ids.put(Long.toString(d.day), d.uuid); } catch (Exception ignored) {}
            }
            saveWatchIds(c, ids);
            for (Day d : w.spotting) rs.add(new IntermenstrualBleedingRecord.Builder(meta("spotting:" + d.day), noon(d.day)).setZoneOffset(offset(d.day)).build());
            for (long d : w.sex) rs.add(new SexualActivityRecord.Builder(meta("sex:" + d), noon(d),
                SexualActivityRecord.SexualActivityProtectionUsed.PROTECTION_USED_UNKNOWN).setZoneOffset(offset(d)).build());
            if (w.ignored > 0) Log.i(TAG, w.ignored + " mood, symptom or note row(s) from the watch: Health Connect has no place for them");
            write(c, rs);
            if (!deleted.isEmpty()) deleteFlowDays(c, deleted);
            refresh(c, false);
        });
    }
    /** "Period started" on the watch for a day: a flow day of unknown amount, then the new estimate goes to the watch. */
    static void periodStarted(Context ctx, long day) {
        Context c = ctx.getApplicationContext();
        if (!active(c)) return;
        IO.execute(() -> { write(c, List.of(flow(day, 1))); refresh(c, true); });
    }
    private static Record flow(long day, int amount) {
        int f = amount == 2 ? MenstruationFlowRecord.MenstruationFlowType.FLOW_LIGHT : amount == 3 ? MenstruationFlowRecord.MenstruationFlowType.FLOW_MEDIUM
            : amount == 4 ? MenstruationFlowRecord.MenstruationFlowType.FLOW_HEAVY : MenstruationFlowRecord.MenstruationFlowType.FLOW_UNKNOWN;
        return new MenstruationFlowRecord.Builder(meta("flow:" + day), noon(day), f).setZoneOffset(offset(day)).build();
    }
    /** Client ids make a day written again replace our earlier record. */
    private static Metadata meta(String key) { return new Metadata.Builder().setClientRecordId("wb:cycle:" + key).setClientRecordVersion(System.currentTimeMillis()).build(); }
    private static ZoneOffset offset(long day) { return ZoneId.systemDefault().getRules().getOffset(LocalDate.ofEpochDay(day).atTime(12, 0)); }
    private static Instant noon(long day) { return LocalDate.ofEpochDay(day).atTime(12, 0).toInstant(offset(day)); }

    private static void write(Context c, List<Record> rs) {
        if (rs.isEmpty()) return;
        HealthConnectManager hc = c.getSystemService(HealthConnectManager.class);
        hc.insertRecords(rs, Runnable::run, new OutcomeReceiver<InsertRecordsResponse, HealthConnectException>() {
            @Override public void onResult(InsertRecordsResponse r) { Log.i(TAG, "wrote " + rs.size() + " cycle record(s) to Health Connect"); }
            @Override public void onError(HealthConnectException e) { Log.w(TAG, "write failed: " + e.getMessage()); }
        });
    }
    /** Watch deletions: matched against our flow rows of the last DAYS_BACK days. */
    private static void deleteFlowDays(Context c, List<String> ids) {
        List<RecordIdFilter> f = new ArrayList<>();
        JSONObject watch = watchIds(c);
        long today = LocalDate.now().toEpochDay();
        for (long d = today - DAYS_BACK; d <= today + 1; d++) {
            String k = Long.toString(d);
            if (ids.contains(CycleSync.uuid("flow:" + d)) || ids.contains(watch.optString(k, "-"))) {
                f.add(RecordIdFilter.fromClientRecordId(MenstruationFlowRecord.class, "wb:cycle:flow:" + d));
                watch.remove(k);
            }
        }
        saveWatchIds(c, watch);
        if (f.isEmpty()) return;
        c.getSystemService(HealthConnectManager.class).deleteRecords(f, Runnable::run, new OutcomeReceiver<Void, HealthConnectException>() {
            @Override public void onResult(Void v) { Log.i(TAG, "deleted " + f.size() + " flow day(s) the watch deleted"); }
            @Override public void onError(HealthConnectException e) { Log.w(TAG, "delete failed: " + e.getMessage()); }
        });
    }
}

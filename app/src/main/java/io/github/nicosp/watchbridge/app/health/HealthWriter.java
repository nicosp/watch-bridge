package io.github.nicosp.watchbridge.app.health;

import android.annotation.TargetApi;
import android.content.Context;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.InsertRecordsResponse;
import android.health.connect.RecordIdFilter;
import android.health.connect.datatypes.*;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.units.Energy;
import android.health.connect.datatypes.units.Length;
import android.health.connect.datatypes.units.Percentage;
import android.os.OutcomeReceiver;
import android.util.Log;

import io.github.nicosp.watchbridge.services.ShealthSync;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Health Connect through the PLATFORM API (android.health.connect, Android 14+).
 * Every record carries a client record id (watch row datauuid / summary day), so
 * re-sent rows UPDATE instead of duplicating (upsert by clientRecordId + version).
 */
// Only used behind a version check, which Lint can't follow across methods:
// Health Connect (Android 14): only reached through HealthBridge, which returns early
// when the phone has no Health Connect system service (HealthBridge.available()).
@TargetApi(34)
public final class HealthWriter {
    private static final String TAG = "HealthWriter";
    private HealthWriter() {}

    private static Metadata md(String id) { return new Metadata.Builder().setClientRecordId(id).setClientRecordVersion(System.currentTimeMillis()).build(); }
    private static ZoneOffset zone(int offsetMs) { return ZoneOffset.ofTotalSeconds(Math.max(-18 * 3600, Math.min(18 * 3600, offsetMs / 1000))); }
    private static Instant t(long ms) { return Instant.ofEpochMilli(ms); }
    private static Instant end(long st, long en) { return Instant.ofEpochMilli(Math.max(en, st + 1)); }

    /** Watch history rows (Samsung Health role) -> Health Connect. */
    public static void writeSync(Context ctx, List<ShealthSync.Rec> recs) {
        List<Record> rs = new ArrayList<>();
        for (ShealthSync.Rec r : recs) {
            String id = "wb:" + r.kind.name().toLowerCase() + ":" + r.id; ZoneOffset z = zone(r.offsetMs);
            Instant a = t(r.start), b = end(r.start, r.end);
            try {
                switch (r.kind) {
                    case STEPS: rs.add(new StepsRecord.Builder(md(id), a, b, (long) r.value).setStartZoneOffset(z).setEndZoneOffset(z).build()); break;
                    case DISTANCE: rs.add(new DistanceRecord.Builder(md(id), a, b, Length.fromMeters(r.value)).setStartZoneOffset(z).setEndZoneOffset(z).build()); break;
                    case ACTIVE_CALORIES: rs.add(new ActiveCaloriesBurnedRecord.Builder(md(id), a, b, Energy.fromCalories(r.value * 1000)).setStartZoneOffset(z).setEndZoneOffset(z).build()); break;
                    case FLOORS: rs.add(new FloorsClimbedRecord.Builder(md(id), a, b, r.value).setStartZoneOffset(z).setEndZoneOffset(z).build()); break;
                    case HEART_RATE: {
                        List<HeartRateRecord.HeartRateSample> s = new ArrayList<>();
                        for (long[] x : r.samples) { long tt = Math.max(r.start, Math.min(x[0], b.toEpochMilli() - 1)); if (x[1] > 0 && x[1] < 300) s.add(new HeartRateRecord.HeartRateSample(x[1], t(tt))); }
                        if (!s.isEmpty()) rs.add(new HeartRateRecord.Builder(md(id), a, b, s).setStartZoneOffset(z).setEndZoneOffset(z).build());
                        break;
                    }
                    case SLEEP: {
                        List<SleepSessionRecord.Stage> st = new ArrayList<>();
                        for (long[] x : r.samples) if (x[1] > x[0]) st.add(new SleepSessionRecord.Stage(t(x[0]), t(x[1]), stage((int) x[2])));
                        rs.add(new SleepSessionRecord.Builder(md(id), a, b).setStages(st).setStartZoneOffset(z).setEndZoneOffset(z).build());
                        break;
                    }
                    case EXERCISE: {
                        rs.add(new ExerciseSessionRecord.Builder(md(id), a, b, sessionType(r.exerciseType)).setStartZoneOffset(z).setEndZoneOffset(z).build());
                        if (r.value > 0) rs.add(new ActiveCaloriesBurnedRecord.Builder(md(id + "#c"), a, b, Energy.fromCalories(r.value * 1000)).setStartZoneOffset(z).setEndZoneOffset(z).build());
                        break;
                    }
                    case OXYGEN: rs.add(new OxygenSaturationRecord.Builder(md(id), a, Percentage.fromValue(r.value)).setZoneOffset(z).build()); break;
                    default: break;                                   // STRESS: no Health Connect type
                }
            } catch (IllegalArgumentException e) { Log.w(TAG, "skip invalid " + r + ": " + e.getMessage()); }
        }
        insert(ctx, rs);
    }

    /** Daily-summary fallback: one upserted StepsRecord per day (midnight..now), plus latest HR. */
    public static void writeSummary(Context ctx, String day, long midnight, long time, int offsetMs, int steps, int lastHr) {
        List<Record> rs = new ArrayList<>(); ZoneOffset z = zone(offsetMs);
        if (steps > 0 && time > midnight)
            rs.add(new StepsRecord.Builder(md("wb:summary-steps:" + day), t(midnight), t(time), steps).setStartZoneOffset(z).setEndZoneOffset(z).build());
        if (lastHr > 0 && lastHr < 300)
            rs.add(new HeartRateRecord.Builder(md("wb:summary-hr:" + time), t(time), t(time + 1), List.of(new HeartRateRecord.HeartRateSample(lastHr, t(time))))
                    .setStartZoneOffset(z).setEndZoneOffset(z).build());
        insert(ctx, rs);
    }
    /** The full sync delivered real step bins for this day: drop the summary placeholder. */
    public static void deleteSummary(Context ctx, String day) {
        HealthConnectManager hc = ctx.getSystemService(HealthConnectManager.class); if (hc == null) return;
        hc.deleteRecords(List.of(RecordIdFilter.fromClientRecordId(StepsRecord.class, "wb:summary-steps:" + day)), Runnable::run,
            new OutcomeReceiver<Void, HealthConnectException>() {
                @Override public void onResult(Void v) { Log.i(TAG, "replaced summary steps for " + day + " with watch bins"); }
                @Override public void onError(HealthConnectException e) { Log.d(TAG, "delete summary " + day + ": " + e.getMessage()); }
            });
    }

    private static void insert(Context ctx, List<Record> rs) {
        if (rs.isEmpty()) return;
        HealthConnectManager hc = ctx.getSystemService(HealthConnectManager.class);
        if (hc == null) { Log.w(TAG, "Health Connect not available on this phone"); return; }
        hc.insertRecords(rs, Runnable::run, new OutcomeReceiver<InsertRecordsResponse, HealthConnectException>() {
            @Override public void onResult(InsertRecordsResponse r) { Log.i(TAG, "wrote " + r.getRecords().size() + " records to Health Connect"); }
            @Override public void onError(HealthConnectException e) { Log.w(TAG, "Health Connect write failed (permission?): " + e.getMessage()); }
        });
    }

    /** Samsung sleep_stage: 40001 awake, 40002 light, 40003 deep, 40004 REM. */
    static int stage(int samsung) {
        switch (samsung) {
            case 40001: return SleepSessionRecord.StageType.STAGE_TYPE_AWAKE;
            case 40002: return SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_LIGHT;
            case 40003: return SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_DEEP;
            case 40004: return SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING_REM;
            default: return SleepSessionRecord.StageType.STAGE_TYPE_SLEEPING;
        }
    }
    /** Samsung Health exercise type -> Health Connect (codes seen in Samsung Health code; others = other workout). */
    static int sessionType(int samsung) {
        switch (samsung) {
            case 1001: return ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING;
            case 1002: return ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING;
            case 11007: return ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING;
            case 13001: return ExerciseSessionType.EXERCISE_SESSION_TYPE_HIKING;
            default: return ExerciseSessionType.EXERCISE_SESSION_TYPE_OTHER_WORKOUT;
        }
    }
}

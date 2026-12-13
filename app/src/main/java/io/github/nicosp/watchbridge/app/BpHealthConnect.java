package io.github.nicosp.watchbridge.app;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.pm.PackageManager;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.InsertRecordsResponse;
import android.health.connect.datatypes.BloodPressureRecord;
import android.health.connect.datatypes.BloodPressureRecord.BloodPressureMeasurementLocation;
import android.health.connect.datatypes.BloodPressureRecord.BodyPosition;
import android.health.connect.datatypes.Metadata;
import android.health.connect.datatypes.Record;
import android.health.connect.datatypes.units.Pressure;
import android.os.Build;
import android.os.OutcomeReceiver;
import android.util.Log;

import io.github.nicosp.watchbridge.services.BpProtocol.Reading;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Blood-pressure readings to Health Connect's standard BloodPressureRecord (the values exactly as
 * the watch sent them, measured at the wrist). Only when the user turned it on in BpActivity.
 */
// Only used behind a version check, which Lint can't follow across methods:
// Health Connect (Android 14): write returns early unless available(), which checks
// SDK_INT >= 34 first; nothing else in it is called elsewhere.
@TargetApi(34)
final class BpHealthConnect {
    static final String PERMISSION = "android.permission.health.WRITE_BLOOD_PRESSURE";
    private static final String TAG = "BpHealthConnect";
    private BpHealthConnect() {}

    /** Health Connect's platform API is Android 14 (API 34); minSdk is 33. */
    static boolean available(Context c) { return Build.VERSION.SDK_INT >= 34 && c.getSystemService(HealthConnectManager.class) != null; }
    static boolean permitted(Context c) { return c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }

    /** Write readings; done gets null or an error text (on the binder thread). */
    static void write(Context ctx, List<Reading> readings, Consumer<String> done) {
        if (!available(ctx)) { if (done != null) done.accept("Health Connect not available"); return; }
        HealthConnectManager hc = ctx.getSystemService(HealthConnectManager.class);
        if (hc == null || !permitted(ctx)) { if (done != null) done.accept("Health Connect not available or not allowed"); return; }
        List<Record> rs = new ArrayList<>();
        for (Reading r : readings) {
            try {
                if (r.systolic <= 0 || r.diastolic <= 0 || r.startTime <= 0) continue;
                Metadata md = new Metadata.Builder().setClientRecordId("wb:bp:" + BpStore.id(r.uuid, r.startTime)).setClientRecordVersion(1).build();
                ZoneOffset z = ZoneOffset.ofTotalSeconds((int) Math.max(-18 * 3600, Math.min(18 * 3600, r.timeOffset / 1000)));
                rs.add(new BloodPressureRecord.Builder(md, Instant.ofEpochMilli(r.startTime), wrist(ctx),
                        Pressure.fromMillimetersOfMercury(r.systolic), Pressure.fromMillimetersOfMercury(r.diastolic), BodyPosition.BODY_POSITION_UNKNOWN)
                    .setZoneOffset(z).build());
            } catch (IllegalArgumentException e) { Log.w(TAG, "skipped a reading Health Connect refuses: " + e.getMessage()); }
        }
        if (rs.isEmpty()) { if (done != null) done.accept(null); return; }
        hc.insertRecords(rs, Runnable::run, new OutcomeReceiver<InsertRecordsResponse, HealthConnectException>() {
            @Override public void onResult(InsertRecordsResponse r) { Log.i(TAG, "wrote " + rs.size() + " reading(s)"); if (done != null) done.accept(null); }
            @Override public void onError(HealthConnectException e) { Log.w(TAG, "write failed: " + e.getMessage()); if (done != null) done.accept(e.getMessage()); }
        });
    }
    /** The watch is on the wrist the user gave for ECG (left if not given). */
    private static int wrist(Context c) {
        return EcgConsent.leftWrist(c) ? BloodPressureMeasurementLocation.BLOOD_PRESSURE_MEASUREMENT_LOCATION_LEFT_WRIST
            : BloodPressureMeasurementLocation.BLOOD_PRESSURE_MEASUREMENT_LOCATION_RIGHT_WRIST;
    }
}

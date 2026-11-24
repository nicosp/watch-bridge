package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.health.connect.CreateMedicalDataSourceRequest;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.UpsertMedicalResourceRequest;
import android.health.connect.datatypes.FhirVersion;
import android.health.connect.datatypes.MedicalDataSource;
import android.health.connect.datatypes.MedicalResource;
import android.net.Uri;
import android.os.OutcomeReceiver;
import android.util.Log;

import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Writes ECG recordings to Health Connect's medical records (Android 16+, platform API): one FHIR
 * Observation per recording (EcgProtocol.fhirObservation), under a data source "Watch Bridge ECG".
 * Health Connect has no ECG record type; this is the only place it can hold the waveform.
 */
final class EcgHealthConnect {
    private static final String TAG = "EcgHealthConnect";
    static final String PERMISSION = "android.permission.health.WRITE_MEDICAL_DATA";
    private static final Executor EX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ecg-hc"); t.setDaemon(true); return t; });
    private EcgHealthConnect() {}

    static boolean available(Context c) {
        return android.os.Build.VERSION.SDK_INT >= 36 && c.getSystemService(HealthConnectManager.class) != null;
    }
    static boolean permitted(Context c) {
        return available(c) && c.checkSelfPermission(PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Write (or replace) the recordings; done gets null on success, else the reason. Any thread. */
    static void write(Context ctx, List<Recording> recs, Consumer<String> done) {
        Consumer<String> d = done != null ? done : r -> { if (r != null) Log.w(TAG, r); };
        if (!permitted(ctx)) { d.accept("no permission"); return; }
        if (android.os.Build.VERSION.SDK_INT < 36) return;
        Context c = ctx.getApplicationContext();
        withSource(c, true, (id, err) -> {
            if (id == null) { d.accept(err); return; }
            upsert(c, id, recs, err2 -> {
                if (err2 != null && err2.startsWith("source:")) {               // the user removed our data source: once more
                    EcgConsent.setHcSource(c, null);
                    withSource(c, false, (id2, e3) -> { if (id2 == null) d.accept(e3); else upsert(c, id2, recs, d); });
                } else d.accept(err2);
            });
        });
    }

    private interface SourceCb { void got(String id, String err); }
    private static void withSource(Context c, boolean useSaved, SourceCb cb) {
        String saved = EcgConsent.hcSource(c);
        if (useSaved && saved != null) { cb.got(saved, null); return; }
        HealthConnectManager hc = c.getSystemService(HealthConnectManager.class);
        FhirVersion v = FhirVersion.parseFhirVersion("4.0.1");
        hc.createMedicalDataSource(new CreateMedicalDataSourceRequest.Builder(Uri.parse("https://github.com/nicosp/watch-bridge/ecg"),
                "Watch Bridge ECG", v).build(), EX,
            new OutcomeReceiver<MedicalDataSource, HealthConnectException>() {
                @Override public void onResult(MedicalDataSource ds) { EcgConsent.setHcSource(c, ds.getId()); cb.got(ds.getId(), null); }
                @Override public void onError(HealthConnectException e) { cb.got(null, "data source: " + e.getErrorCode() + " " + e.getMessage()); }
            });
    }

    private static void upsert(Context c, String sourceId, List<Recording> recs, Consumer<String> done) {
        HealthConnectManager hc = c.getSystemService(HealthConnectManager.class);
        FhirVersion v = FhirVersion.parseFhirVersion("4.0.1");
        List<UpsertMedicalResourceRequest> req = new ArrayList<>();
        for (Recording r : recs) if (r.samples.length > 0) req.add(new UpsertMedicalResourceRequest.Builder(sourceId, v, EcgProtocol.fhirObservation(r)).build());
        if (req.isEmpty()) { done.accept(null); return; }
        hc.upsertMedicalResources(req, EX, new OutcomeReceiver<List<MedicalResource>, HealthConnectException>() {
            @Override public void onResult(List<MedicalResource> r) { Log.i(TAG, "wrote " + r.size() + " ECG observation(s)"); done.accept(null); }
            @Override public void onError(HealthConnectException e) {
                String m = String.valueOf(e.getMessage());
                done.accept((m.toLowerCase(java.util.Locale.ROOT).contains("data source") ? "source: " : "") + e.getErrorCode() + " " + m);
            }
        });
    }
}

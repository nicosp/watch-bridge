package io.github.nicosp.watchbridge.app;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.health.connect.CreateMedicalDataSourceRequest;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.UpsertMedicalResourceRequest;
import android.health.connect.datatypes.FhirVersion;
import android.health.connect.datatypes.MedicalDataSource;
import android.health.connect.datatypes.MedicalResource;
import android.net.Uri;
import android.os.Build;
import android.os.OutcomeReceiver;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Writes ECG recordings to Health Connect's medical records (Android 16+, platform API): one FHIR
 * Observation per recording (EcgProtocol.fhirObservation), under a data source "Watch Bridge ECG".
 * Health Connect has no ECG record type; this is the only place it can hold the waveform.
 */
// Only used behind a version check, which Lint can't follow across methods:
// Health Connect medical records (Android 16): every entry point returns early unless
// permitted()/available(), which check SDK_INT >= 36 first.
@TargetApi(36)
final class EcgHealthConnect {
    private static final String TAG = "EcgHealthConnect";
    static final String PERMISSION = "android.permission.health.WRITE_MEDICAL_DATA";
    private static final Executor EX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ecg-hc"); t.setDaemon(true); return t; });
    private EcgHealthConnect() {}

    static boolean available(Context c) {
        return Build.VERSION.SDK_INT >= 36 && c.getSystemService(HealthConnectManager.class) != null;
    }
    static boolean permitted(Context c) {
        return available(c) && c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Write (or replace) the recordings; done gets null on success, else the reason. Any thread. */
    static void write(Context ctx, List<Recording> recs, Consumer<String> done) {
        Context c = ctx.getApplicationContext();
        List<String> ids = new ArrayList<>(); for (Recording r : recs) ids.add(EcgStore.id(r));
        Consumer<String> d = err -> {                                     // keep track of what isn't saved yet
            if (err == null) EcgConsent.hcPending(c, Collections.emptyList(), ids);
            else { Log.w(TAG, "not saved: " + err); if (Consent.ECG.healthConnect(c)) EcgConsent.hcPending(c, ids, Collections.emptyList()); }
            if (done != null) done.accept(err);
        };
        if (!permitted(c)) { d.accept(NO_PERMISSION); return; }
        if (Build.VERSION.SDK_INT < 36) return;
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

    static final String NO_PERMISSION = "no permission";

    /** New recordings arrived: save them with anything that failed before; a notification if it fails. */
    static void saveNew(Context ctx, List<Recording> added) {
        Context c = ctx.getApplicationContext();
        List<String> ids = new ArrayList<>(); for (Recording r : added) ids.add(EcgStore.id(r));
        EcgConsent.hcPending(c, ids, Collections.emptyList());
        retryPending(c, true, null);
    }
    /** Save what failed before. notify: post a notification if it fails (the ECG screen shows it instead);
     *  after (any thread, may be null) runs once it is done. */
    static void retryPending(Context ctx, boolean notify, Runnable after) {
        Context c = ctx.getApplicationContext();
        Runnable done = after != null ? after : () -> {};
        if (!Consent.ECG.healthConnect(c) || !available(c)) { done.run(); return; }
        Set<String> pending = EcgConsent.hcPending(c);
        if (pending.isEmpty()) { done.run(); return; }
        List<Recording> recs = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String id : pending) { Recording r = EcgStore.load(c, id); if (r != null) recs.add(r); else missing.add(id); }
        if (!missing.isEmpty()) EcgConsent.hcPending(c, Collections.emptyList(), missing);   // deleted meanwhile
        if (recs.isEmpty()) { done.run(); return; }
        write(c, recs, err -> { if (err != null && notify) notifyFailure(c, err); done.run(); });
    }
    private static void notifyFailure(Context c, String err) {
        int n = EcgConsent.hcPending(c).size();
        PendingIntent tap = PendingIntent.getActivity(c, 0x4ec6,
            new Intent(c, EcgActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notify.post(c, c.getString(R.string.ecg_hc_fail_title),
            NO_PERMISSION.equals(err) ? c.getString(R.string.ecg_hc_no_permission)
                                      : c.getString(R.string.ecg_hc_fail_text, n, err), tap);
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
                done.accept((m.toLowerCase(Locale.ROOT).contains("data source") ? "source: " : "") + e.getErrorCode() + " " + m);
            }
        });
    }
}

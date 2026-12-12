package io.github.nicosp.watchbridge.app;

import android.app.Application;

/** Runs first in each of the app's processes: records crashes for reports (CrashLog). */
public final class WatchBridgeApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        if (getPackageName().equals(getProcessName())) {                   // not in the isolated WSM process
            DiagLog.start(this);                                            // the log that lasts (reports, adb pull)
            Diag.load(this);
        }
        if (getPackageName().equals(getProcessName()))
            new Thread(() -> { try { EcgHealthConnect.retryPending(this, false, null); } catch (Throwable ignored) {} }, "ecg-hc-retry").start();
    }
}

package io.github.nicosp.watchbridge.app;

import android.app.Application;

/** Runs first in each of the app's processes: records crashes for reports (CrashLog). */
public final class WatchBridgeApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
    }
}

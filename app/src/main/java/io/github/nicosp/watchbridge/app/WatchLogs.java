// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The watch's own logs, on request (HOSTMANAGER.md §5.5): asks for the zip, then takes the file the watch
 * sends with SAP file transfer from its host-manager agent. The zip stays in the app's cache (reports/,
 * shared through ReportProvider) until the user shares it; only one is kept.
 * Not tried on a watch yet: every step is logged under "WatchLogs" to find out what really happens.
 */
final class WatchLogs {
    private static final String TAG = "WatchLogs";
    enum State { IDLE, MAKING, SENDING, RECEIVING, DONE, FAILED }
    /** The current state; file once DONE; detail: the watch's result or why it failed. */
    static volatile State state = State.IDLE;
    static volatile File file;
    static volatile String detail;
    static volatile long receivedBytes, totalBytes;
    /** Runs on the main thread after every change. */
    static volatile Runnable ui;
    /** The watch takes a while to make the zip, and may try Wi-Fi Direct for a while before Bluetooth. */
    private static final long MAKE_MS = 5 * 60_000, SEND_MS = 15 * 60_000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable timeout = () -> {
        if (state == State.MAKING || state == State.SENDING || state == State.RECEIVING) fail("timed out in " + state);
    };
    private static String expected;

    private WatchLogs() {}

    /** Asks the connected watch; false when there is none. */
    static synchronized boolean request(Context ctx) {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !hm.connected()) return false;
        install(ctx.getApplicationContext(), hm);
        if (!WatchService.sendHostManager(hm.requestWatchLogs())) return false;
        File old = file; if (old != null) old.delete();
        file = null; detail = null; receivedBytes = 0; totalBytes = 0; wifiOffered = false;
        set(State.MAKING, MAKE_MS);
        Log.i(TAG, "asked the watch for its logs");
        return true;
    }

    private static void install(Context ctx, HostManagerSession hm) {
        hm.watchLogsAnswered = (path, result) -> {
            Log.i(TAG, "watch answered: result " + result + ", file " + (path == null ? "none" : SaftHub.basename(path)));
            if (state != State.MAKING) { Log.w(TAG, "answer while " + state + ": ignored"); return; }
            if (path == null) { fail(result); return; }
            synchronized (WatchLogs.class) { expected = SaftHub.basename(path); }
            SaftHub.expectName(WatchRouter.P_HOSTMANAGER, expected);
            answeredMs = System.currentTimeMillis();
            set(State.SENDING, SEND_MS);
        };
        SaftHub.sinks.put(WatchRouter.P_HOSTMANAGER, new SaftHub.Sink() {
            @Override public File target(Saft.Setup s) {
                Log.i(TAG, "incoming file " + SaftHub.basename(s.fileName) + ", " + s.fileSize + " bytes (peerId " + s.peerId + ")");
                if (state != State.SENDING && state != State.MAKING) { Log.w(TAG, "not asked for: refused"); return null; }
                totalBytes = s.fileSize;
                set(State.RECEIVING, SEND_MS);
                File dir = new File(ctx.getCacheDir(), "reports"); dir.mkdirs();
                return new File(dir, ".watch-logs.partial");
            }
            @Override public void received(Saft.Setup s, File f, boolean ok, int reason) {
                if (!ok) { fail("transfer failed (reason " + reason + ")"); return; }
                File to = new File(f.getParentFile(), "watch-logs-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date()) + ".zip");
                if (!f.renameTo(to)) { f.delete(); fail("couldn't keep the file"); return; }
                file = to; receivedBytes = to.length();
                if (wifiOffered) useBluetooth = false;                    // it came over Wi-Fi: keep using it
                Log.i(TAG, "received the watch's logs: " + to.length() + " bytes");
                set(State.DONE, 0);
            }
        });
    }

    /** Asked for and not yet received: the Wi-Fi link then offers host manager (WatchService.openFileLink). */
    static boolean pending() { State s = state; return s == State.MAKING || s == State.SENDING; }
    /** Set when a Wi-Fi link offered host manager for the logs. */
    static volatile boolean wifiOffered;
    /** After a Wi-Fi attempt that brought nothing: refuse Wi-Fi Direct next time, so the watch uses Bluetooth. */
    static volatile boolean useBluetooth;
    private static volatile long answeredMs;
    /** Keep an idle Wi-Fi link up this long after the watch's answer: the file starts after its peer search there. */
    private static final long WIFI_HOLD_MS = 120_000;
    static boolean holdsWifi() { return state == State.SENDING && System.currentTimeMillis() - answeredMs < WIFI_HOLD_MS; }
    /** The Wi-Fi link ended: with the file not started, this try is lost (the watch doesn't switch to Bluetooth). */
    static void wifiLinkEnded() {
        if (state != State.SENDING || !wifiOffered) return;
        useBluetooth = true;
        fail("the watch didn't send them over Wi-Fi Direct; try again and they'll come over Bluetooth");
    }

    static void progress(long bytes) { if (state == State.RECEIVING) { receivedBytes = bytes; post(); } }

    private static void fail(String why) {
        Log.w(TAG, "failed: " + why);
        detail = why;
        set(State.FAILED, 0);
    }

    private static void set(State s, long timeoutMs) {
        state = s;
        main.removeCallbacks(timeout);
        if (timeoutMs > 0) main.postDelayed(timeout, timeoutMs);
        if (s == State.DONE || s == State.FAILED) SaftHub.forgetName(expected == null ? "" : expected);
        post();
    }
    private static void post() { Runnable r = ui; if (r != null) main.post(r); }
}

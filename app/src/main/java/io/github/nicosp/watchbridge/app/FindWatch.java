package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;

/**
 * Find my watch: the watch rings (Samsung's 180 s, FmmConstants) while a dialog shows here with a
 * Stop button. The dialog closes when the ring is stopped on the watch (mgr-stopalert-rsq) or ends.
 */
final class FindWatch {
    private FindWatch() {}
    static final int SECONDS = 180;
    private static final String TAG = "FindWatch";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static AlertDialog dialog;
    private static final Runnable END = () -> close(false);

    /** Rings the watch and shows the dialog. */
    static void start(Activity a) {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !WatchService.sendHostManager(hm.findWatchStart(SECONDS))) {
            Toast.makeText(a, R.string.faces_connect_first, Toast.LENGTH_SHORT).show(); return;
        }
        Log.i(TAG, "ringing the watch");
        close(false);
        dialog = new AlertDialog.Builder(a).setTitle(R.string.find_watch_title).setMessage(R.string.find_watch_ringing)
            .setPositiveButton(R.string.find_watch_stop, (d, w) -> close(true))
            .setOnCancelListener(d -> close(true)).show();
        MAIN.postDelayed(END, SECONDS * 1000L);
    }

    /** From the watch: the ring was stopped there (or refused). */
    static void stoppedOnWatch() { MAIN.post(() -> { Log.i(TAG, "stopped on the watch"); close(false); }); }

    private static void close(boolean askWatch) {
        MAIN.removeCallbacks(END);
        if (askWatch) {
            HostManagerSession hm = WatchService.hostManagerSession();
            if (hm != null) WatchService.sendHostManager(hm.findWatchStop());
            Log.i(TAG, "stop asked");
        }
        if (dialog != null) { AlertDialog d = dialog; dialog = null; if (d.isShowing()) try { d.dismiss(); } catch (Exception ignored) {} }
    }
}

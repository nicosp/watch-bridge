package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.util.Log;
import android.widget.Toast;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.DeviceCare;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.util.Locale;

/**
 * "Where is my watch": asks the watch for its own location (mgr_wearable_location_req; DeviceCare)
 * and shows it, with a button to open it in the phone's map app. The watch turns its location on
 * for the search and back off after, and answers at its first fix or after 2 minutes. Closing the
 * dialog cancels the search.
 */
final class WatchLocator {
    private WatchLocator() {}
    private static final String TAG = "WatchLocator";
    /** The watch gives up after 120 s; a little longer here before saying there was no answer. */
    private static final long WAIT_MS = 130_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static AlertDialog dialog;
    private static final Runnable NO_ANSWER = () -> show(null, null);

    /** Waits for the watch's answer while a search runs; null: no longer. */
    private static WatchListener listening;
    private static void listen(WatchListener l) {
        if (listening != null) WatchEvents.remove(listening);
        listening = l;
        if (l != null) WatchEvents.add(l, MAIN::post);
    }

    static void start(Activity a) {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !WatchService.sendHostManager(hm.locateWatch(true))) {
            Toast.makeText(a, R.string.faces_connect_first, Toast.LENGTH_SHORT).show(); return;
        }
        Log.i(TAG, "asking the watch where it is");
        dismiss();
        listen(new WatchListener() {
            @Override public void located() { HostManagerSession h = WatchService.hostManagerSession(); show(a, h == null ? null : h.care.location); }
        });
        dialog = new AlertDialog.Builder(a).setTitle(R.string.locate_title).setMessage(R.string.locate_searching)
            .setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
            .setOnCancelListener(d -> cancel()).show();
        MAIN.postDelayed(NO_ANSWER, WAIT_MS);
    }

    private static void show(Activity a, DeviceCare.Location l) {
        MAIN.removeCallbacks(NO_ANSWER);
        listen(null);
        if (dialog == null || !dialog.isShowing()) { dialog = null; return; }
        Activity owner = a != null ? a : dialog.getOwnerActivity();
        AlertDialog old = dialog; dialog = null;
        android.content.Context c = old.getContext();
        try { old.dismiss(); } catch (Exception ignored) {}
        if (owner != null && owner.isFinishing()) return;
        AlertDialog.Builder b = new AlertDialog.Builder(c).setTitle(R.string.locate_title).setPositiveButton(android.R.string.ok, null);
        if (l == null || !l.ok) {
            Log.i(TAG, l == null ? "no answer" : "the watch found no location");
            b.setMessage(l == null ? R.string.locate_no_answer : R.string.locate_failed);
        } else {
            String where = String.format(Locale.ROOT, "%.5f, %.5f", l.latitude, l.longitude);
            String when = l.timeMillis > 0 ? DateUtils.formatDateTime(c, l.timeMillis, DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH) : "";
            b.setMessage(when.isEmpty() ? c.getString(R.string.locate_found, where) : c.getString(R.string.locate_found_at, where, when));
            b.setNeutralButton(R.string.locate_open_map, (d, w) -> {
                Uri geo = Uri.parse(String.format(Locale.ROOT, "geo:%.6f,%.6f?q=%.6f,%.6f", l.latitude, l.longitude, l.latitude, l.longitude));
                try { c.startActivity(new Intent(Intent.ACTION_VIEW, geo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                catch (ActivityNotFoundException e) { Toast.makeText(c, R.string.locate_no_map, Toast.LENGTH_SHORT).show(); }
            });
        }
        b.show();
    }

    private static void cancel() {
        MAIN.removeCallbacks(NO_ANSWER);
        listen(null); dialog = null;
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null) WatchService.sendHostManager(hm.locateWatch(false));
        Log.i(TAG, "search cancelled");
    }
    private static void dismiss() {
        if (dialog != null) { AlertDialog d = dialog; dialog = null; try { d.dismiss(); } catch (Exception ignored) {} }
    }
}

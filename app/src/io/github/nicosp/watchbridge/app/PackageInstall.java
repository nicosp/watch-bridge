package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.TizenPackage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Experimental: install a watch face or app file (.tpk/.wgt) the user already has, the way Galaxy
 * Wearable installed Galaxy Store downloads (services/packages/INSTALL.md):
 *   phone mgr_wapps_install_req (plain) -> watch mgr_wapps_install_data_req -> phone sends the file
 *   over SAFT from the host manager's agent -> watch installs it -> mgr_wapps_install_res.
 * The watch checks the package's signature and decides; nothing is ever uninstalled from here.
 */
final class PackageInstall {
    private static final String TAG = "PackageInstall";
    private static final long WAIT_FOR_WATCH_MS = 60_000, WAIT_FOR_RESULT_MS = 10 * 60_000;
    private PackageInstall() {}

    /** Status updates for the screen, on the main thread; done = the install ended (either way). */
    interface Progress { void update(String text, boolean done); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final class Job { File file; String name; Progress ui; Runnable timeout; }
    private static final Map<String, Job> jobs = new ConcurrentHashMap<>();

    /** Reads what the file is (off the main thread). */
    static TizenPackage inspect(Context ctx, Uri uri) {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) { return TizenPackage.read(in); }
        catch (Exception e) { TizenPackage p = new TizenPackage(); p.problems.add("can't open the file: " + e.getMessage()); return p; }
    }

    /** Starts the install of uri (off the main thread). */
    static void start(Context ctx, Uri uri, String displayName, TizenPackage pkg, Progress ui) {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !hm.connected()) { say(ui, "Connect the watch first (it must be fully connected).", true); return; }
        File file;
        try { file = copy(ctx, uri, displayName, pkg); }
        catch (Exception e) { say(ui, "Couldn't read the file: " + e.getMessage(), true); return; }
        String reqId = HostManagerSession.newInstallRequestId();
        Job j = new Job(); j.file = file; j.ui = ui; j.name = pkg.label != null ? pkg.label : displayName;
        jobs.put(reqId, j);
        hm.installs = LISTENER;
        List<HostManagerSession.Out> outs;
        try { outs = hm.installRequest(file.getPath(), reqId, HostManagerSession.FROM_STORE); }
        catch (Exception e) { end(reqId, "Couldn't ask the watch: " + e.getMessage()); return; }
        if (!WatchService.sendHostManager(outs)) { end(reqId, "The watch connection is gone."); return; }
        Log.i(TAG, "asked the watch to install " + file.getName() + " (" + file.length() + " B, " + reqId + ")");
        say(ui, "Asked the watch to install " + j.name + "…", false);
        arm(reqId, WAIT_FOR_WATCH_MS, "The watch didn't ask for the file. It may not support installing this way, or it was busy.");
    }

    private static final HostManagerSession.Installs LISTENER = new HostManagerSession.Installs() {
        @Override public void sendFile(String reqId) {
            Job j = jobs.get(reqId); if (j == null) return;
            arm(reqId, WAIT_FOR_RESULT_MS, "The watch didn't report a result.");
            say(j.ui, "Sending " + j.name + " to the watch (" + (j.file.length() / 1024) + " KB)…", false);
            new Thread(() -> SaftHub.send("/system/hostmanager", j.file, j.file.getPath(), new Saft.SendListener() {
                long last;
                @Override public void progress(long bytes) {
                    if (bytes - last < 64 * 1024) return; last = bytes;
                    say(j.ui, "Sending " + j.name + ": " + (100 * bytes / Math.max(1, j.file.length())) + " %", false);
                }
                @Override public void done(boolean ok, int reason) {
                    if (ok) say(j.ui, "Sent. Waiting for the watch to install " + j.name + "…", false);
                    else end(reqId, "Sending the file failed (file transfer error " + reason + ").");
                }
            }), "package-send").start();
        }
        @Override public void finished(String reqId, boolean ok, int returnCode, String errorCode, String packageName, boolean watchFace) {
            Job j = jobs.get(reqId); if (j == null) return;
            String what = watchFace ? "watch face" : "app";
            end(reqId, ok ? "Installed: " + (packageName != null ? packageName : j.name) + (watchFace ? ". Choose it on the watch (touch and hold the watch face)." : ".")
                : "The watch didn't install the " + what + " (result " + returnCode + (errorCode.isEmpty() ? "" : ", watch error " + errorCode) + "). "
                  + "Most often the watch doesn't trust the file's signature.");
        }
    };

    /** Fails the job with text when nothing happens for ms. */
    private static void arm(String reqId, long ms, String text) {
        Job j = jobs.get(reqId); if (j == null) return;
        if (j.timeout != null) MAIN.removeCallbacks(j.timeout);
        j.timeout = () -> end(reqId, text);
        MAIN.postDelayed(j.timeout, ms);
    }
    private static void end(String reqId, String text) {
        Job j = jobs.remove(reqId); if (j == null) return;
        if (j.timeout != null) MAIN.removeCallbacks(j.timeout);
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null) hm.installAbandoned(reqId);
        if (!j.file.delete()) Log.w(TAG, "couldn't delete " + j.file);
        Log.i(TAG, reqId + ": " + text);
        say(j.ui, text, true);
        Context c = WatchService.appContext();
        if (c != null) Notify.post(c, "Watch install: " + j.name, text);
    }
    private static void say(Progress ui, String text, boolean done) { MAIN.post(() -> ui.update(text, done)); }

    /** Into the app's files, named as Samsung's copies (PM_backup/<tpk|wgt>/tizenapp_<ms>_<name>). */
    private static File copy(Context ctx, Uri uri, String displayName, TizenPackage pkg) throws Exception {
        String ext = pkg.kind == TizenPackage.Kind.WGT ? "wgt" : "tpk";
        File dir = new File(ctx.getFilesDir(), "PM_backup/" + ext);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("can't create " + dir);
        String base = displayName == null ? "package" : displayName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!base.toLowerCase(java.util.Locale.ROOT).endsWith("." + ext)) base += "." + ext;
        File f = new File(dir, "tizenapp_" + System.currentTimeMillis() + "_" + base);
        try (InputStream in = ctx.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IllegalStateException("no data");
            byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        return f;
    }
}

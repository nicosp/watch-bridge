package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.TizenPackage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Experimental: install a watch face or app file (.tpk/.wgt) the user already has, the way Galaxy
 * Wearable installed Galaxy Store downloads (docs/services/packages/INSTALL.md):
 *   phone mgr_wapps_install_req (plain) -> watch mgr_wapps_install_data_req -> phone sends the file
 *   over SAFT from the host manager's agent -> watch installs it -> mgr_wapps_install_res.
 * The watch checks the package's signature and decides; nothing is ever uninstalled from here.
 * A file the watch installed is kept for a backup (KeptPackages); any other is deleted.
 */
final class PackageInstall {
    private static final String TAG = "PackageInstall";
    private static final long WAIT_FOR_WATCH_MS = 60_000, WAIT_FOR_RESULT_MS = 10 * 60_000;
    private PackageInstall() {}

    /** Status updates for the screen, on the main thread; done = the install ended (either way). */
    interface Progress { void update(String text, boolean done); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final class Job { File file; String name; TizenPackage pkg; Progress ui; Runnable timeout; boolean kept; }
    private static final Map<String, Job> jobs = new ConcurrentHashMap<>();

    /** Reads what the file is (off the main thread). */
    static TizenPackage inspect(Context ctx, Uri uri) {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) { return TizenPackage.read(in); }
        catch (Exception e) { TizenPackage p = new TizenPackage(); p.problems.add("can't open the file: " + e.getMessage()); return p; }
    }

    /** What the file is, for the confirmation dialog (TizenPackage.summary, in the phone's language). */
    static String describe(Context c, TizenPackage p) {
        StringBuilder b = new StringBuilder();
        String what = c.getString(p.watchFace ? R.string.pkg_watch_face : R.string.pkg_watch_app);
        b.append(p.kind == TizenPackage.Kind.UNKNOWN ? what : c.getString(R.string.pkg_kind, what, p.kind.name().toLowerCase(Locale.ROOT))).append('\n');
        if (p.label != null) b.append(c.getString(R.string.pkg_name, p.label)).append('\n');
        if (p.packageId != null) b.append(p.version != null ? c.getString(R.string.pkg_package_version, p.packageId, p.version) : c.getString(R.string.pkg_package, p.packageId)).append('\n');
        if (p.requiredVersion != null) b.append(c.getString(R.string.pkg_needs_tizen, p.requiredVersion)).append('\n');
        int sig;
        switch (p.signature) {
            case STORE: sig = R.string.pkg_sig_store; break;
            case DEVICES: sig = R.string.pkg_sig_devices; break;
            case REFUSED: sig = R.string.pkg_sig_refused; break;
            case UNSIGNED: sig = R.string.pkg_sig_unsigned; break;
            default: sig = R.string.pkg_sig_unknown;
        }
        b.append(c.getString(sig));
        if (!p.distributors.isEmpty()) b.append(" (").append(String.join(" / ", p.distributors)).append(')');
        b.append('\n');
        if (!p.deviceIds.isEmpty()) b.append(c.getResources().getQuantityString(R.plurals.pkg_signed_for, p.deviceIds.size(), p.deviceIds.size())).append('\n');
        for (String pr : p.problems) b.append(c.getString(R.string.pkg_problem, pr)).append('\n');   // technical detail: English
        return b.toString().trim();
    }

    private static volatile Context app;
    private static String s(int id, Object... args) { return app.getString(id, args); }

    /** Starts the install of uri (off the main thread). */
    static void start(Context ctx, Uri uri, String displayName, TizenPackage pkg, Progress ui) {
        app = ctx.getApplicationContext();
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !hm.connected()) { say(ui, s(R.string.install_connect_first), true); return; }
        File file;
        try { file = copy(ctx, uri, displayName, pkg); }
        catch (Exception e) { say(ui, s(R.string.install_cant_read, e.getMessage()), true); return; }
        String reqId = HostManagerSession.newInstallRequestId();
        Job j = new Job(); j.file = file; j.pkg = pkg; j.ui = ui; j.name = pkg.label != null ? pkg.label : displayName;
        jobs.put(reqId, j);
        hm.installs = LISTENER;
        List<HostManagerSession.Out> outs;
        try { outs = hm.installRequest(file.getPath(), reqId, HostManagerSession.FROM_STORE); }
        catch (Exception e) { end(reqId, s(R.string.install_cant_ask, e.getMessage())); return; }
        if (!WatchService.sendHostManager(outs)) { end(reqId, s(R.string.install_connection_gone)); return; }
        Log.i(TAG, "asked the watch to install " + file.getName() + " (" + file.length() + " B, " + reqId + ")");
        say(ui, s(R.string.install_asked, j.name), false);
        arm(reqId, WAIT_FOR_WATCH_MS, s(R.string.install_no_file_request));
    }

    private static final HostManagerSession.Installs LISTENER = new HostManagerSession.Installs() {
        @Override public void sendFile(String reqId) {
            Job j = jobs.get(reqId); if (j == null) return;
            arm(reqId, WAIT_FOR_RESULT_MS, s(R.string.install_no_result));
            say(j.ui, s(R.string.install_sending, j.name, (int) (j.file.length() / 1024)), false);
            Context ctx = WatchService.appContext();
            Transfers.start(ctx, true, j.name, 0, 0, j.file.length());
            new Thread(() -> SaftHub.send("/system/hostmanager", j.file, j.file.getPath(), new Saft.SendListener() {
                long last;
                @Override public void progress(long bytes) {
                    Transfers.progress(ctx, true, bytes);
                    if (bytes - last < 64 * 1024) return; last = bytes;
                    say(j.ui, s(R.string.install_sending_percent, j.name, (int) (100 * bytes / Math.max(1, j.file.length()))), false);
                }
                @Override public void done(boolean ok, int reason) {
                    Transfers.end(ctx, true);
                    if (ok) say(j.ui, s(R.string.install_sent, j.name), false);
                    else end(reqId, s(R.string.install_send_failed, reason));
                }
            }), "package-send").start();
        }
        @Override public void finished(String reqId, boolean ok, int returnCode, String errorCode, String packageName, boolean watchFace) {
            Job j = jobs.get(reqId); if (j == null) return;
            String name = packageName != null ? packageName : j.name;
            String id = packageName != null ? packageName : j.pkg.packageId;   // kept for a backup (KeptPackages)
            if (ok && id != null) j.kept = KeptPackages.keep(app, j.file, id, j.pkg);
            String result = errorCode.isEmpty() ? s(R.string.install_result_code, returnCode) : s(R.string.install_result_code_error, returnCode, errorCode);
            end(reqId, ok ? s(watchFace ? R.string.install_done_face : R.string.install_done_app, name)
                : s(watchFace ? R.string.install_failed_face : R.string.install_failed_app, result));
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
        if (!j.kept && !j.file.delete()) Log.w(TAG, "couldn't delete " + j.file);
        Log.i(TAG, reqId + ": " + text);
        say(j.ui, text, true);
        Context c = WatchService.appContext();
        if (c != null) Notify.post(c, s(R.string.install_notification_title, j.name), text);
    }
    private static void say(Progress ui, String text, boolean done) { MAIN.post(() -> ui.update(text, done)); }

    /** Into the app's files, named as Samsung's copies (PM_backup/<tpk|wgt>/tizenapp_<ms>_<name>). */
    private static File copy(Context ctx, Uri uri, String displayName, TizenPackage pkg) throws Exception {
        String ext = pkg.kind == TizenPackage.Kind.WGT ? "wgt" : "tpk";
        File dir = new File(ctx.getFilesDir(), "PM_backup/" + ext);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("can't create " + dir);
        String base = displayName == null ? "package" : displayName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!base.toLowerCase(Locale.ROOT).endsWith("." + ext)) base += "." + ext;
        File f = new File(dir, "tizenapp_" + System.currentTimeMillis() + "_" + base);
        try (InputStream in = ctx.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IllegalStateException("no data");
            byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        return f;
    }
}

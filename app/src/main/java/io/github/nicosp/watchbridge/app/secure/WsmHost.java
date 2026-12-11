package io.github.nicosp.watchbridge.app.secure;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.nicosp.watchbridge.app.CrashLog;

/**
 * The app's side of the isolated WSM process (WsmService): binds it when the first user needs it,
 * loads the library there once, and unbinds when the last user is done, which ends the process and
 * unloads the library. Users are watch connections (RemoteWsmCrypto) and the library check after the
 * user adds it. Never call from the main thread: binding is waited for.
 */
public final class WsmHost {
    private WsmHost() {}
    private static final String TAG = "WsmHost";
    private static final long BIND_TIMEOUT_S = 15;

    private static Context app;
    private static ServiceConnection conn;
    private static volatile IBinder binder;
    private static CountDownLatch connected;
    private static boolean loaded;
    private static int users;

    /** One more user. engine: the user-added libwsm2.so, or null when the APK bundles the library. */
    public static IBinder acquire(Context ctx, File engine) throws Exception {
        synchronized (WsmHost.class) {
            if (conn == null) {
                app = ctx.getApplicationContext();
                connected = new CountDownLatch(1);
                conn = new ServiceConnection() {
                    @Override public void onServiceConnected(ComponentName n, IBinder b) {
                        synchronized (WsmHost.class) { binder = b; loaded = false; }   // also after a crash and restart
                        connected.countDown();
                    }
                    @Override public void onServiceDisconnected(ComponentName n) {
                        Log.w(TAG, "the WSM process ended unexpectedly (crash?); open sessions fail and reconnect");
                        CrashLog.event(app, "The isolated WSM process (Samsung's library) ended unexpectedly; the watch connection reconnects.");
                        synchronized (WsmHost.class) { binder = null; loaded = false; }
                    }
                };
                if (!app.bindService(new Intent(app, WsmService.class), conn, Context.BIND_AUTO_CREATE)) {
                    conn = null; throw new IOException("can't start the WSM process");
                }
            }
            users++;
        }
        try {
            if (!connected.await(BIND_TIMEOUT_S, TimeUnit.SECONDS)) throw new IOException("the WSM process didn't start");
            synchronized (WsmHost.class) {
                IBinder b = binder;
                if (b == null) throw new IOException("the WSM process is not running");
                if (!loaded) { load(b, engine); loaded = true; }
                return b;
            }
        } catch (Exception e) {
            release();
            throw e;
        }
    }

    /** One user fewer; the last one ends the process (and so unloads the library). */
    public static synchronized void release() {
        if (users <= 0) return;
        if (--users > 0 || conn == null) return;
        try { app.unbindService(conn); } catch (Exception ignored) {}
        conn = null; binder = null; loaded = false;
        Log.i(TAG, "no watch connection uses WSM: its process ends and the library is unloaded");
    }

    /** Loads the library in the process and returns WSM's protocol version. */
    private static int load(IBinder b, File engine) throws Exception {
        ParcelFileDescriptor fd = null;
        if (engine != null) {
            if (!engine.isFile()) throw new IOException("Samsung's libwsm2.so hasn't been added");
            fd = ParcelFileDescriptor.open(engine, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        final ParcelFileDescriptor f = fd;
        try {
            return call(b, WsmService.LOAD, p -> {
                p.writeInt(f != null ? 1 : 0);
                if (f != null) p.writeFileDescriptor(f.getFileDescriptor());
            }, Parcel::readInt);
        } finally { if (fd != null) fd.close(); }
    }

    /** Checks that the library loads and works, in a short-lived process. Returns WSM's protocol version. */
    public static int check(Context ctx, File engine) throws Exception {
        IBinder b = acquire(ctx, engine);
        try { return call(b, WsmService.LOAD, p -> p.writeInt(0), Parcel::readInt); }    // already loaded: just the version
        finally { release(); }
    }

    interface Writer { void write(Parcel p); }
    interface Reader<T> { T read(Parcel p); }

    /** One call: writes the token and arguments, reads ok/result or throws with the remote message. */
    static <T> T call(IBinder b, int code, Writer args, Reader<T> result) throws Exception {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeInterfaceToken(WsmService.DESCRIPTOR);
            if (args != null) args.write(in);
            b.transact(code, in, out, 0);                              // DeadObjectException if the process died
            if (out.readInt() != 1) throw new WsmRemoteException(out.readString());
            return result != null ? result.read(out) : null;
        } finally { in.recycle(); out.recycle(); }
    }

    /** A failure reported by the WSM process (authentication failed, library missing, …). */
    public static final class WsmRemoteException extends Exception {
        WsmRemoteException(String m) { super(m); }
    }
}

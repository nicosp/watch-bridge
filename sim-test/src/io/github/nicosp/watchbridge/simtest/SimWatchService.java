package io.github.nicosp.watchbridge.simtest;

import android.app.Service;
import android.content.Intent;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.IBinder;

/** Hosts the simulated watch in its own process (":watch") — libwsm2 keeps
 *  process-global state, so phone and watch must be separate processes. */
public class SimWatchService extends Service {
    public static final String SOCKET = "watchbridge-simwatch";
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int f, int id) {
        final String mode = i == null ? null : i.getStringExtra("mode"), profile = i == null ? null : i.getStringExtra("profile");
        final boolean javaWsm = i != null && "java".equals(i.getStringExtra("wsm"));
        if (i != null) Log.open(getExternalFilesDir(null), i.getStringExtra("run"), "watch");
        new Thread(() -> {
            try (LocalServerSocket server = new LocalServerSocket(SOCKET)) {
                Log.i(SimWatch.T, "sim watch listening");
                LocalSocket s = server.accept();
                new SimWatch(s.getInputStream(), s.getOutputStream(), mode, profile, javaWsm).run();
                s.close();
            } catch (Exception e) { Log.e(SimWatch.T, "sim watch: " + e, e); }
        }, "simwatch").start();
        return START_NOT_STICKY;
    }
}

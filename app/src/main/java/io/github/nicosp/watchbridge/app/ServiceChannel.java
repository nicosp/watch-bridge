package io.github.nicosp.watchbridge.app;

import android.util.Log;

import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A phone-side service the app pushes on. send() never blocks the caller (often Android's main
 * thread).
 *
 * As Samsung's accessory framework (one queue per watch, SADispatchController): one sending thread
 * for every service, so messages leave in the order they were given, across services. Opening a
 * service is kept out of that queue: Samsung's apps open first and send once connected. Here a
 * send for a service that isn't open starts the open on the side (it can take up to
 * SapService.openTimeoutMs); that service's messages wait with it and join the queue, in order,
 * once the watch accepts. A slow open holds up only its own service (FINDINGS §72).
 */
public class ServiceChannel {
    private static final String TAG = "ServiceChannel";
    private static final ExecutorService SENDER =
        Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "watch-send"); t.setDaemon(true); return t; });
    private static final ExecutorService OPENER =
        Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "watch-open"); t.setDaemon(true); return t; });
    /** Messages waiting for their service to open, by connection and service; guarded by itself. */
    private static final Map<String, List<byte[]>> WAITING = new HashMap<>();
    private final SapConnection conn;
    private final SapService service;
    private final int channelId;

    public ServiceChannel(SapConnection conn, SapService service, int channelId) {
        this.conn = conn; this.service = service; this.channelId = channelId;
    }
    public void send(byte[] payload) {
        if ("/system/hostmanager".equals(service.profile)) {                          // only WatchRouter (guarded) talks to the host manager
            Log.e(TAG, "refused: host-manager traffic must go through the guarded router"); return;
        }
        if (!Features.enabled(WatchService.appContext(), service.profile)) return;   // feature switched off
        if (!conn.isRunning()) { Log.i(TAG, service.profile + ": not sent, the watch is disconnected"); return; }
        String key = System.identityHashCode(conn) + " " + service.profile;
        synchronized (WAITING) {
            List<byte[]> waiting = WAITING.get(key);
            if (waiting != null) { waiting.add(payload); return; }                   // behind the open in progress
            if (needsOpen()) {
                waiting = new ArrayList<>(); waiting.add(payload); WAITING.put(key, waiting);
                OPENER.execute(() -> open(key));
                return;
            }
            queue(payload);
        }
    }
    /** Not open, and ours to open (a SAFT-style receiver the watch opens fails in SapConnection.send). */
    private boolean needsOpen() {
        return !conn.isServiceConnected(service) && !(service.role == SapProtocol.ROLE_CONSUMER && !service.initiate);
    }
    private void open(String key) {
        String error = null;
        try { conn.openService(service, service.openTimeoutMs); }
        catch (Exception e) { error = e.getMessage() != null ? e.getMessage() : String.valueOf(e); }
        synchronized (WAITING) {
            List<byte[]> waiting = WAITING.remove(key);
            if (waiting == null) return;
            if (error == null) { for (byte[] p : waiting) queue(p); return; }
            Log.w(TAG, service.profile + ": " + waiting.size() + " message(s) not sent: " + error);
            for (byte[] p : waiting) conn.sendAbandoned(service, p.length, error);
        }
    }
    private void queue(byte[] payload) {
        SENDER.execute(() -> {
            try { conn.send(service, channelId, payload); }
            catch (Exception e) { Log.w(TAG, service.profile + ": " + e.getMessage()); }
        });
    }
    public boolean isConnected() { return conn.isServiceConnected(service); }
    /** The watch's profile version for the other end of this service, (major << 8) | minor; null if unknown. */
    public Integer peerVersion() {
        return service.role == SapProtocol.ROLE_PROVIDER
            ? conn.remoteConsumerVersion(service.profile) : conn.remoteProviderVersion(service.profile);
    }
    public SapService service() { return service; }
    public int channelId() { return channelId; }
}

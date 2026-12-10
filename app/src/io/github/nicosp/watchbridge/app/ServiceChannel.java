package io.github.nicosp.watchbridge.app;

import android.util.Log;

import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A phone-side service the app pushes on. send() is asynchronous and ordered: if the
 * watch hasn't opened the service, SapConnection opens it (can take seconds), so it
 * must never block the caller (often Android's main thread).
 */
public class ServiceChannel {
    private static final ExecutorService SENDER =
        Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "watch-send"); t.setDaemon(true); return t; });
    private final SapConnection conn;
    private final SapService service;
    private final int channelId;

    public ServiceChannel(SapConnection conn, SapService service, int channelId) {
        this.conn = conn; this.service = service; this.channelId = channelId;
    }
    public void send(byte[] payload) {
        if ("/system/hostmanager".equals(service.profile)) {                          // only WatchRouter (guarded) talks to the host manager
            Log.e("ServiceChannel", "refused: host-manager traffic must go through the guarded router"); return;
        }
        if (!Features.enabled(WatchService.appContext(), service.profile)) return;   // feature switched off
        SENDER.execute(() -> {
            try { conn.send(service, channelId, payload); }
            catch (Exception e) { Log.w("ServiceChannel", service.profile + ": " + e.getMessage()); }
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

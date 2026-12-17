package io.github.nicosp.watchbridge.app;

import android.util.Log;

import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.transport.SapConnection;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * The SAP link over Wi-Fi Direct: a TCP connection to the watch's port 8230 carrying a second,
 * complete SAP connection (peer description, WSM, service discovery), for file transfers only
 * (docs/re/WIFI-DIRECT.md §4).
 */
final class WifiDirectLink implements WatchLink {
    private static final String TAG = "WifiDirectLink";
    static final int PORT = 8230;
    private static final int CONNECT_TRIES = 3, CONNECT_TIMEOUT_MS = 10_000;

    /** Builds a SAP connection on a stream pair: the phone speaks first, as the TCP client. */
    interface SapOpener {
        /** Handshake, login and service discovery done; onLost when the link fails later. */
        SapConnection open(InputStream in, OutputStream out, Runnable onLost) throws Exception;
    }

    private final Socket socket;
    private final SapConnection sap;

    private WifiDirectLink(Socket socket, SapConnection sap) { this.socket = socket; this.sap = sap; }

    /** Connect to the watch (up to 3 tries, as Samsung) and bring SAP up on the socket. */
    static WifiDirectLink open(String watchIp, SapOpener opener, Runnable onLost) throws Exception {
        Exception last = null;
        for (int i = 1; i <= CONNECT_TRIES; i++) {
            Socket s = new Socket();
            try {
                s.setTcpNoDelay(true);
                long t0 = System.currentTimeMillis();
                s.connect(new InetSocketAddress(watchIp, PORT), CONNECT_TIMEOUT_MS);
                Log.i(TAG, "TCP connected to " + watchIp + ":" + PORT + " from " + s.getLocalAddress() + " (try " + i + ", " + (System.currentTimeMillis() - t0) + " ms)");
                SapConnection sap = opener.open(s.getInputStream(), s.getOutputStream(), onLost);
                Log.i(TAG, "SAP up on the link: protocol " + sap.negotiatedVersion() + ", WSM " + (sap.needsAuth() ? "used" : "not used") + " (" + (System.currentTimeMillis() - t0) + " ms)");
                return new WifiDirectLink(s, sap);
            } catch (Exception e) {
                last = e;
                Log.w(TAG, "try " + i + ": " + e);
                try { s.close(); } catch (Exception ignored) {}
                Thread.sleep(1000);
            }
        }
        throw last;
    }

    @Override public SapConnection sap() { return sap; }
    @Override public String name() { return "Wi-Fi Direct"; }
    @Override public int preference() { return 10; }
    @Override public Saft.Settings saftSettings() { return Saft.Settings.WIFI; }

    void close() {
        try { sap.close(); } catch (Exception ignored) {}
        try { socket.close(); } catch (Exception ignored) {}
    }
}

package io.github.nicosp.watchbridge.transport;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

/**
 * Listens on the SAP data service (a49eb41e-...-aa80a90cdf4a), which is how a
 * paired watch connects to the phone (Samsung SABtServerListener, sapd
 * sapbtlistener). The phone-initiated "nudge" (bb80) is the other direction.
 * Each accepted socket is handed to the callback, which runs the normal
 * SapConnection flow via attach(socket, false).
 */
public final class SapListener {
    public interface Callback { void onIncoming(BluetoothSocket socket); }

    private static final String T = "SAPListener";
    private volatile boolean running;
    private BluetoothServerSocket server;

    public void start(Callback cb) {
        if (running) return;
        running = true;
        Thread t = new Thread(() -> {
            try {
                server = BluetoothAdapter.getDefaultAdapter()
                        .listenUsingRfcommWithServiceRecord("SAP", SapProtocol.SAP_DATA_UUID);
                Log.i(T, "listening for watch connections");
                while (running) {
                    BluetoothSocket s = server.accept();
                    Log.i(T, "incoming SAP connection from " + s.getRemoteDevice().getAddress());
                    cb.onIncoming(s);
                }
            } catch (Exception e) {
                if (running) Log.w(T, "listener stopped: " + e);
            }
        }, "sap-listener");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }
}

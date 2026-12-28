package io.github.nicosp.watchbridge.app;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * A Wi-Fi Direct group with one peer, the watch, using Android's public WifiP2pManager the way
 * Samsung's phone app does (docs/re/WIFI-DIRECT.md §2): discover, wait for the watch's address in the
 * peer list, connect with push-button setup and group-owner intent 15 (the phone owns the group;
 * the watch only listens and accepts). Callbacks come on the main thread.
 */
final class WifiP2pGroup {
    private static final String TAG = "WifiP2pGroup";

    interface Listener {
        /** The group exists with the watch in it. */
        void formed();
        /** It could not be made (permission, Wi-Fi Direct refused). */
        void failed(String why);
        /** It existed and is gone. */
        void lost();
    }

    private final Context ctx;
    private final String peerMac;
    private final Listener listener;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private boolean connecting, formed, closed;
    private static final long QUICK_SEARCH_MS = 4000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable fullSearch = this::discoverAll;

    WifiP2pGroup(Context ctx, String peerMac, Listener listener) {
        this.ctx = ctx.getApplicationContext(); this.peerMac = peerMac; this.listener = listener;
    }

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (closed) return;
            if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(i.getAction())) peersChanged();
            else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(i.getAction())) connectionChanged();
        }
    };

    /** Start discovery; the rest follows from Android's broadcasts. The caller has checked the permission. */
    @SuppressLint("MissingPermission")
    void start() {
        manager = ctx.getSystemService(WifiP2pManager.class);
        if (manager == null) { listener.failed("no Wi-Fi Direct on this phone"); return; }
        channel = manager.initialize(ctx, Looper.getMainLooper(), () -> { if (!closed) listener.failed("Wi-Fi Direct channel lost"); });
        IntentFilter f = new IntentFilter();
        f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        ctx.registerReceiver(events, f, Context.RECEIVER_NOT_EXPORTED);
        try { manager.requestGroupInfo(channel, this::leaveOldGroup); }
        catch (SecurityException e) { listener.failed("no permission for nearby Wi-Fi devices"); }
    }
    /** A group with the watch can outlive the app (a crash, an update). The watch can't be found while it is in one. */
    private void leaveOldGroup(android.net.wifi.p2p.WifiP2pGroup g) {
        if (closed) return;
        boolean ours = false;
        if (g != null) for (WifiP2pDevice d : g.getClientList()) ours |= peerMac.equalsIgnoreCase(d.deviceAddress);
        if (!ours) { discover(); return; }
        Log.i(TAG, "leaving an old group with the watch");
        manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { discover(); }
            @Override public void onFailure(int reason) { Log.w(TAG, "old group not removed: " + reason); discover(); }
        });
    }
    @SuppressLint("MissingPermission")
    private void discover() {
        if (closed) return;
        try {
            // A listening device uses channel 1, 6 or 11; the usual search scans every channel first (4 to 5 s).
            if (Build.VERSION.SDK_INT >= 33 && manager.isChannelConstrainedDiscoverySupported()) {
                main.postDelayed(fullSearch, QUICK_SEARCH_MS);
                manager.discoverPeersOnSocialChannels(channel, new WifiP2pManager.ActionListener() {
                    @Override public void onSuccess() { Log.i(TAG, "quick discover started"); }
                    @Override public void onFailure(int reason) {
                        Log.i(TAG, "quick discover failed: " + reason);
                        main.removeCallbacks(fullSearch); discoverAll();
                    }
                });
            } else discoverAll();
        } catch (SecurityException e) { listener.failed("no permission for nearby Wi-Fi devices"); }
    }
    @SuppressLint("MissingPermission")
    private void discoverAll() {
        if (closed || connecting) return;
        try { manager.discoverPeers(channel, step("discover")); }
        catch (SecurityException e) { listener.failed("no permission for nearby Wi-Fi devices"); }
    }

    @SuppressLint("MissingPermission")
    private void peersChanged() {
        if (connecting) return;
        try {
            manager.requestPeers(channel, peers -> {
                if (closed || connecting || peers == null) return;
                for (WifiP2pDevice d : peers.getDeviceList()) if (peerMac.equalsIgnoreCase(d.deviceAddress)) {
                    Log.i(TAG, "the watch is in the peer list (status " + d.status + ")"); connect(); return;
                }
                Log.i(TAG, peers.getDeviceList().size() + " peers, not the watch yet");
            });
        } catch (SecurityException e) { listener.failed("no permission for nearby Wi-Fi devices"); }
    }

    @SuppressLint("MissingPermission")
    private void connect() {
        connecting = true;
        main.removeCallbacks(fullSearch);
        WifiP2pConfig config = new WifiP2pConfig();
        config.deviceAddress = peerMac;
        config.wps.setup = WpsInfo.PBC;                                  // as Samsung: push-button, no PIN
        config.groupOwnerIntent = 15;                                    // the phone owns the group (WPH:430-437)
        Log.i(TAG, "connecting to the watch");
        try { manager.connect(channel, config, step("connect")); }
        catch (SecurityException e) { listener.failed("no permission for nearby Wi-Fi devices"); }
    }

    @SuppressLint("MissingPermission")
    private void connectionChanged() {
        manager.requestConnectionInfo(channel, info -> {
            if (closed || info == null) return;
            if (info.groupFormed && !formed) {
                formed = true;
                Log.i(TAG, "group formed: phone is " + (info.isGroupOwner ? "the owner" : "a client (unexpected)") + ", owner address " + info.groupOwnerAddress);
                try { manager.requestGroupInfo(channel, g -> { if (g != null) Log.i(TAG, "group: interface " + g.getInterface() + ", " + g.getFrequency() + " MHz, " + g.getClientList().size() + " client(s)"); }); }
                catch (SecurityException ignored) {}                          // only for the log
                listener.formed();
            }
            else if (!info.groupFormed && formed) { formed = false; Log.i(TAG, "group gone"); listener.lost(); }
        });
    }

    /** Leave nothing behind: the group, discovery, a pending connect, the receiver. */
    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(fullSearch);
        try { ctx.unregisterReceiver(events); } catch (IllegalArgumentException ignored) {}   // start() failed before registering
        if (manager == null || channel == null) return;
        manager.cancelConnect(channel, null);
        manager.stopPeerDiscovery(channel, null);
        manager.removeGroup(channel, null);
        channel.close();
    }

    private WifiP2pManager.ActionListener step(String what) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { Log.i(TAG, what + " started"); }
            @Override public void onFailure(int reason) {
                if (closed) return;
                Log.w(TAG, what + " failed: " + reason);
                listener.failed("Wi-Fi Direct " + what + " refused (" + reason + ")");
            }
        };
    }
}

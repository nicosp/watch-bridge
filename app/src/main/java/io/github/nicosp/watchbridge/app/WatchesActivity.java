// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.nicosp.watchbridge.R;

/**
 * The watches this phone knows, the one in use first, with "Forget" for each: Watch Bridge
 * disconnects and stops connecting to it, drops its companion association and what it remembers about it, and
 * unpairs it from Bluetooth (Android 16+ lets a companion app do that for its own association;
 * otherwise the user finishes in Bluetooth settings). With no watch left, the connection service stops.
 */
public class WatchesActivity extends Screen {
    private static final String TAG = "Watches";
    private LinearLayout root;

    /** One watch, from any of the three places it can be known. */
    private static final class Watch {
        final String addr; String name; boolean bonded, setUp; final List<Integer> associations = new ArrayList<>();
        Watch(String addr) { this.addr = addr; }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(R.string.watches_title);
        root = page(8);
    }
    /** Unpairing finishes a moment after it is asked for: show the list again then. */
    private final BroadcastReceiver bonds = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { show(); }
    };
    @Override protected void onResume() {
        super.onResume();
        registerReceiver(bonds, new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED));
        show();
    }
    @Override protected void onPause() { super.onPause(); unregisterReceiver(bonds); }

    /** The watch in use: the connected one, else the last one Watch Bridge connected to. */
    private String current() {
        String c = WatchService.connectedAddress();
        if (c == null) c = WatchStore.lastUsed(this);
        return c == null ? null : c.toUpperCase(Locale.ROOT);
    }

    private void show() {
        root.removeAllViews();
        String current = current();
        Map<String, Watch> all = known();
        if (all.isEmpty()) { Ui.text(this, root, getString(R.string.watches_none)); return; }
        Ui.note(this, root, getString(R.string.watches_note));
        Watch used = current == null ? null : all.remove(current);
        if (used != null) watchCard(used, getString(R.string.watches_in_use), true);
        String title = used != null ? getString(R.string.watches_others) : null;
        for (Watch w : all.values()) { watchCard(w, title, false); title = null; }
    }

    private void watchCard(Watch w, String title, boolean inUse) {
        LinearLayout panel = Ui.section(this, root, title);
        List<String> where = new ArrayList<>();
        if (w.bonded) where.add(getString(R.string.watches_bonded));
        if (w.setUp) where.add(getString(R.string.watches_set_up));
        if (!w.associations.isEmpty()) where.add(getString(R.string.watches_companion));
        Ui.infoRow(this, panel, w.name != null ? w.name : getString(R.string.watches_unnamed), w.addr + "\n" + String.join(" · ", where));
        Ui.actionRow(this, panel, 0, getString(R.string.watches_forget), null, v -> confirmForget(w, inUse));
    }

    /** Bluetooth-paired Galaxy watches, watches set up in Watch Bridge, and our watch associations. */
    private Map<String, Watch> known() {
        Map<String, Watch> m = new LinkedHashMap<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a != null && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            try {
                for (BluetoothDevice d : a.getBondedDevices()) {
                    if (!WatchDetector.isWatch(d)) continue;
                    Watch w = m.computeIfAbsent(d.getAddress().toUpperCase(Locale.ROOT), Watch::new);
                    w.name = d.getName(); w.bonded = true;
                }
            } catch (SecurityException e) { Log.w(TAG, "bonded devices: " + e); }
        }
        for (String addr : WatchStore.remembered(this)) m.computeIfAbsent(addr.toUpperCase(Locale.ROOT), Watch::new).setUp = true;
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        if (cdm != null) for (AssociationInfo i : cdm.getMyAssociations()) {
            if (i.getDeviceMacAddress() == null) continue;
            Watch w = m.computeIfAbsent(i.getDeviceMacAddress().toString().toUpperCase(Locale.ROOT), Watch::new);
            w.associations.add(i.getId());
            CharSequence n = i.getDisplayName();                       // some associations carry only the role string
            if (w.name == null && n != null && !n.toString().startsWith("android.app.role.")) w.name = n.toString();
        }
        // a watch known only by address: ask Bluetooth for its name
        if (a != null && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
            for (Watch w : m.values()) if (w.name == null) {
                try { w.name = a.getRemoteDevice(w.addr).getName(); } catch (RuntimeException ignored) {}
            }
        return m;
    }

    private void confirmForget(Watch w, boolean inUse) {
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.watches_forget_title, w.name != null ? w.name : w.addr))
            .setMessage(inUse ? R.string.watches_forget_in_use_text : R.string.watches_forget_text)
            .setPositiveButton(R.string.watches_forget, (d, x) -> forget(w, inUse))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    @SuppressWarnings("deprecation")
    private void forget(Watch w, boolean inUse) {
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        boolean unpairing = false;
        for (int id : w.associations) {
            // removeBond needs the association, so it goes first (Android 16+)
            if (w.bonded && !unpairing && Build.VERSION.SDK_INT >= 36) {
                try { unpairing = cdm.removeBond(id); } catch (RuntimeException e) { Log.w(TAG, "remove bond: " + e); }
            }
            try {
                if (Build.VERSION.SDK_INT >= 36) cdm.stopObservingDevicePresence(
                    new ObservingDevicePresenceRequest.Builder().setAssociationId(id).build());
                else cdm.stopObservingDevicePresence(w.addr);
            } catch (RuntimeException e) { Log.w(TAG, "stop presence: " + e); }
            try { cdm.disassociate(id); } catch (RuntimeException e) { Log.w(TAG, "disassociate: " + e); }
        }
        WatchStore.forget(this, w.addr);
        WatchService.forgotten(w.addr);
        ContactsBridge.forgotten(getApplicationContext(), w.addr);
        Log.i(TAG, "forgot a watch" + (unpairing ? ", unpairing it" : ""));
        if (w.bonded && !unpairing) {
            // Android lets only the Bluetooth settings unpair it here
            Ui.toast(this, getString(R.string.watches_unpair_in_settings, w.name != null ? w.name : w.addr));
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); } catch (RuntimeException ignored) {}
        } else {
            Ui.toast(this, getString(R.string.watches_forgotten));
        }
        if (inUse) finish(); else show();                                // the main screen offers to set up a watch
    }
}

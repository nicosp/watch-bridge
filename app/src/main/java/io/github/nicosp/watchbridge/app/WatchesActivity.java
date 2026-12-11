// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.companion.AssociationInfo;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.nicosp.watchbridge.R;

/**
 * The other watches this phone knows (not the one in use), with "Forget" for each: Watch Bridge
 * stops connecting to it, drops its companion association and what it remembers about it, and
 * unpairs it from Bluetooth (Android 16+ lets a companion app do that for its own association;
 * otherwise the user finishes in Bluetooth settings).
 */
public class WatchesActivity extends Activity {
    private static final String TAG = "Watches";
    private static final String WATCH_NAME = "(?i).*(galaxy watch|gear|watch3|watch 3).*";
    private LinearLayout root;

    /** One watch, from any of the three places it can be known. */
    private static final class Watch {
        final String addr; String name; boolean bonded, setUp; final List<Integer> associations = new ArrayList<>();
        Watch(String addr) { this.addr = addr; }
    }

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.watches_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);
    }
    @Override protected void onResume() { super.onResume(); show(); }
    @Override public boolean onNavigateUp() { finish(); return true; }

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
        if (current != null) {
            Watch w = all.remove(current);
            Ui.note(this, root, getString(R.string.watches_in_use, w != null && w.name != null ? w.name : current));
        }
        if (all.isEmpty()) { Ui.text(this, root, getString(R.string.watches_none)); return; }
        Ui.note(this, root, getString(R.string.watches_note));
        for (Watch w : all.values()) {
            LinearLayout card = Ui.card(this, root, Ui.NEUTRAL);
            Ui.header(this, card, w.name != null ? w.name : getString(R.string.watches_unnamed));
            List<String> where = new ArrayList<>();
            if (w.bonded) where.add(getString(R.string.watches_bonded));
            if (w.setUp) where.add(getString(R.string.watches_set_up));
            if (!w.associations.isEmpty()) where.add(getString(R.string.watches_companion));
            Ui.note(this, card, w.addr + "\n" + String.join(" · ", where));
            Ui.button(this, card, getString(R.string.watches_forget), v -> confirmForget(w));
        }
    }

    /** Bluetooth-paired Galaxy watches, watches set up in Watch Bridge, and our watch associations. */
    private Map<String, Watch> known() {
        Map<String, Watch> m = new LinkedHashMap<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a != null && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            try {
                for (BluetoothDevice d : a.getBondedDevices()) {
                    String n = d.getName();
                    if (n == null || !n.matches(WATCH_NAME)) continue;
                    Watch w = m.computeIfAbsent(d.getAddress().toUpperCase(Locale.ROOT), Watch::new);
                    w.name = n; w.bonded = true;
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

    private void confirmForget(Watch w) {
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.watches_forget_title, w.name != null ? w.name : w.addr))
            .setMessage(R.string.watches_forget_text)
            .setPositiveButton(R.string.watches_forget, (d, x) -> forget(w))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    @SuppressWarnings("deprecation")
    private void forget(Watch w) {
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
        Log.i(TAG, "forgot a watch" + (unpairing ? ", unpairing it" : ""));
        if (w.bonded && !unpairing) {
            // Android lets only the Bluetooth settings unpair it here
            Ui.toast(this, getString(R.string.watches_unpair_in_settings, w.name != null ? w.name : w.addr));
            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); } catch (RuntimeException ignored) {}
        } else {
            Ui.toast(this, getString(R.string.watches_forgotten));
        }
        show();
    }
}

package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.*;

import java.util.ArrayList;
import java.util.List;

/**
 * Main screen: connection status, setup (permissions, background, Health Connect),
 * per-feature switches, diagnostics export, and the paired watches (connect /
 * associate as a companion device for automatic reconnects).
 */
public class MainActivity extends Activity {
    private final List<BluetoothDevice> devices = new ArrayList<>();

    private static final int REQ_EXPORT = 7, REQ_ASSOCIATE = 8, REQ_PHOTOS = 9, REQ_MUSIC = 10;
    private TextView statusView;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        boolean setUp = watchAssociation() != null;
        if (setUp) requestRuntimePermissions(true);   // what the watch role didn't grant (health), once; before setup: one dialog does it
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        header(root, "Watch Bridge");
        statusView = new TextView(this); statusView.setTextIsSelectable(true); root.addView(statusView); refreshStatus();
        button(root, "Refresh status", v -> refreshStatus());

        header(root, "Setup");
        android.companion.AssociationInfo ai = watchAssociation();
        if (ai == null) {
            note(root, "Step 1: set up your watch. One system dialog lets Watch Bridge reconnect by itself and grants its permissions (calls, contacts, SMS, calendar, notifications).");
            button(root, "Set up your Galaxy watch", v -> startSetup());
        } else {
            note(root, "Watch set up: " + (ai.getDisplayName() != null ? ai.getDisplayName() : "") + " " + (ai.getDeviceMacAddress() != null ? ai.getDeviceMacAddress().toString().toUpperCase(java.util.Locale.ROOT) : "")
                + (notificationAccess() ? "" : "\nNotification access is still missing."));
            if (!notificationAccess()) button(root, "Grant notification access", v -> requestNotificationAccess());
        }
        io.github.nicosp.watchbridge.services.HostManagerSession hmNow = WatchService.hostManagerSession();
        if (hmNow != null && hmNow.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_WAIT_USER)
            button(root, "Finish setting up the new watch", v -> confirmFinishSetup());
        button(root, "Set up a NEW watch (factory-fresh, never set up)", v -> startNewWatch());
        if (WatchService.newWatchAddress(this) != null)
            button(root, "Cancel new-watch setup (" + WatchService.newWatchAddress(this) + ")", v -> { WatchService.setNewWatch(this, null); toast("Cancelled"); recreate(); });
        button(root, "Grant permissions one by one (if the setup dialog isn't available)", v -> { requestRuntimePermissions(); startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); });
        button(root, "Allow running in background (battery)", v -> {
            android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) { toast("Already allowed"); return; }
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + getPackageName())));
        });
        button(root, "Allow location (only for sharing phone location with the watch)", v -> {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{ android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION }, 2);
            else requestPermissions(new String[]{ android.Manifest.permission.ACCESS_BACKGROUND_LOCATION }, 3);   // "all the time": a separate step on Android
        });
        button(root, "Health Connect permissions", v -> {
            try { startActivity(new Intent(android.health.connect.HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS).putExtra(Intent.EXTRA_PACKAGE_NAME, getPackageName())); }
            catch (Exception e) { toast("Health Connect not available: " + e.getMessage()); }
        });

        header(root, "Features (switch off anything that misbehaves)");
        for (java.util.Map.Entry<String, String> e : Features.ALL.entrySet()) switchRow(root, e.getValue(), Features.enabled(this, e.getKey()), on -> Features.set(this, e.getKey(), on));
        switchRow(root, "Health: full history (act as Samsung Health) — off = daily summary only", Features.healthFull(this), on -> Features.set(this, Features.HEALTH_FULL, on));
        note(root, "Changes apply to new messages immediately; reconnect the watch for the setup handshake / health mode.");

        header(root, "Files");
        button(root, "Send photos to the watch", v -> {
            Intent i = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 50);
            startActivityForResult(i, REQ_PHOTOS);                          // Photo Picker: no permission needed
        });
        button(root, "Send music to the watch", v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_MUSIC));
        button(root, "Get voice memos from the watch now", v -> { WatchService.voiceMemosNow(); toast("Asked the watch"); });
        int vs = getSharedPreferences("voicememo", MODE_PRIVATE).getInt("transfer_state", 0);
        switchRow(root, "Voice memos: transfer automatically", vs != 2, on -> getSharedPreferences("voicememo", MODE_PRIVATE).edit().putInt("transfer_state", on ? 0 : 2).apply());
        note(root, "Voice memos go to Recordings/Sounds/Gear (transcripts to Documents/Watch); pictures to Pictures/Watch.");

        header(root, "Compatibility (for the first watch sessions)");
        note(root, "Each option starts as Samsung does it. Change one only when asked to while testing with the real watch.");
        for (String[] o : Compat.OPTIONS) {
            Button cb = new Button(this); cb.setText(o[1] + ": " + o[2 + Compat.get(this, o[0])]);
            cb.setOnClickListener(v -> { int nv = Compat.cycle(this, o[0], o.length - 2); cb.setText(o[1] + ": " + o[2 + nv]); });
            root.addView(cb);
        }
        switchRow(root, "Record raw Bluetooth frames (includes message contents; for diagnostics)", Compat.frameCapture(this), on -> Compat.setFrameCapture(this, on));

        header(root, "Diagnostics");
        button(root, "Export diagnostics (logs + raw watch messages)", v -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, "watchbridge-diagnostics-" + System.currentTimeMillis() + ".zip");
            startActivityForResult(i, REQ_EXPORT);
        });

        header(root, "Paired watches");
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a != null) {
            try {
                for (BluetoothDevice d : a.getBondedDevices()) {
                    String name = safeName(d);
                    if (name == null || !(name.toLowerCase().contains("galaxy") || name.toLowerCase().contains("watch") || name.toLowerCase().contains("gear")))
                        continue;
                    devices.add(d);
                    Button bd = new Button(this);
                    bd.setText("Connect " + name + "  (" + d.getAddress() + ")");
                    bd.setOnClickListener(v -> connect(d));
                    list.addView(bd);
                    Button as = new Button(this);
                    as.setText("Set up " + name + " as this phone's watch (auto-reconnect + permissions)");
                    as.setOnClickListener(v -> associate(d.getAddress()));
                    list.addView(as);
                }
            } catch (SecurityException e) {
                TextView t = new TextView(this); t.setText("Grant Bluetooth permission and reopen.");
                root.addView(t);
            }
        }
        setContentView(scroll);
        String dbg = getIntent().getStringExtra("debug_associate");      // test: open the system dialog
        if (dbg != null) associate(dbg.equals("name") ? null : dbg);
    }

    private void refreshStatus() { statusView.setText(WatchService.statusText()); }

    private static final int REQ_BT = 11, REQ_BT_NEW = 12;
    private boolean newWatchFlow;

    /** Brand-new watch: explain, then find it in pairing mode (system dialog), associate, bond, connect in setup mode. */
    private void startNewWatch() {
        new android.app.AlertDialog.Builder(this).setTitle("Set up a new watch")
            .setMessage("Only for a watch that has never been set up, or was reset on purpose.\n\n"
                + "1. Put the watch in pairing mode (it shows the phone icon / \"Install Galaxy Wearable\").\n"
                + "2. Pick it in the next screen and confirm the code on both devices.\n"
                + "3. Watch Bridge runs the watch's first-time setup. You confirm once more at the end.\n\n"
                + "A watch with Reactivation Lock on can't be set up (that needs Samsung's servers); Watch Bridge then stops without changing anything.\n\n"
                + "Your already-set-up watch is never put through this.")
            .setPositiveButton("Continue", (d, w) -> {
                newWatchFlow = true;
                if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{ android.Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT_NEW);
                else associate(null);                                       // scan by name: finds a watch in pairing mode
            })
            .setNegativeButton("Cancel", null).show();
    }
    /** After association: bond (Android's own code dialog), then connect in setup mode. */
    private void bondAndSetUp(String mac) {
        WatchService.setNewWatch(this, mac);
        BluetoothDevice d = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac);
        try {
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) { connect(d); return; }
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    BluetoothDevice dev = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                    if (dev == null || !mac.equalsIgnoreCase(dev.getAddress())) return;
                    int st = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                    if (st == BluetoothDevice.BOND_BONDED) { try { unregisterReceiver(this); } catch (Exception ignored) {} toast("Paired: setting up the watch"); connect(dev); }
                    else if (st == BluetoothDevice.BOND_NONE) { try { unregisterReceiver(this); } catch (Exception ignored) {} toast("Pairing failed or was cancelled"); }
                }
            }, new android.content.IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), RECEIVER_EXPORTED);
            if (!d.createBond()) toast("Could not start pairing");
        } catch (SecurityException e) { toast("Bluetooth permission missing"); }
    }
    private void confirmFinishSetup() {
        new android.app.AlertDialog.Builder(this).setTitle("Finish setting up the watch")
            .setMessage("This ends the watch's first-time setup. By continuing you accept the watch's terms of use as shown on the watch. "
                + "Watch Bridge sends no diagnostic data and enables no location services for Samsung.")
            .setPositiveButton("Finish", (d, w) -> toast(WatchService.finishNewWatchSetup() ? "Finishing setup..." : "The watch isn't ready yet"))
            .setNegativeButton("Not now", null).show();
    }
    /**
     * The system dialog only lists an already-paired (bonded/connected) watch when asked for that
     * exact address (CompanionDeviceDiscoveryService: singleDevice + address filter). So: Bluetooth
     * permission (one prompt) -> bonded Galaxy watch -> associate(address). No bonded watch: scan by name.
     */
    private void startSetup() {
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ android.Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT); return;
        }
        java.util.List<BluetoothDevice> watches = new java.util.ArrayList<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        try { if (a != null) for (BluetoothDevice d : a.getBondedDevices()) { String n = safeName(d); if (n != null && n.toLowerCase().matches(".*(galaxy watch|gear|watch3|watch 3).*")) watches.add(d); } }
        catch (SecurityException ignored) {}
        if (watches.isEmpty()) { toast("No paired Galaxy watch found: looking for one in pairing mode"); associate(null); return; }
        if (watches.size() == 1) { associate(watches.get(0).getAddress()); return; }
        String[] names = new String[watches.size()];
        for (int i = 0; i < names.length; i++) names[i] = safeName(watches.get(i)) + "  (" + watches.get(i).getAddress() + ")";
        new android.app.AlertDialog.Builder(this).setTitle("Which watch?").setItems(names, (dl, w) -> associate(watches.get(w).getAddress())).show();
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_BT_NEW) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) associate(null);
            else toast("Watch Bridge needs the nearby-devices permission to find the watch");
            return;
        }
        if (req == REQ_BT) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) startSetup();
            else toast("Watch Bridge needs the nearby-devices permission to find your paired watch");
        }
    }

    /** Our watch-profile association, or null. */
    private android.companion.AssociationInfo watchAssociation() {
        android.companion.CompanionDeviceManager cdm = getSystemService(android.companion.CompanionDeviceManager.class);
        if (cdm == null) return null;
        for (android.companion.AssociationInfo a : cdm.getMyAssociations())
            if (android.companion.AssociationRequest.DEVICE_PROFILE_WATCH.equals(a.getDeviceProfile())) return a;
        return null;
    }
    private android.content.ComponentName listener() { return new android.content.ComponentName(this, PhoneNotificationListener.class); }
    private boolean notificationAccess() {
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        return nm != null && nm.isNotificationListenerAccessGranted(listener());
    }
    /** Associated companion apps may open the notification-access screen for their listener directly. */
    private void requestNotificationAccess() {
        try { getSystemService(android.companion.CompanionDeviceManager.class).requestNotificationAccess(listener()); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
    }

    /**
     * Companion Device association with the WATCH profile: one system dialog grants the watch role
     * (calls, call log, contacts, SMS, calendar, notification access, nearby devices), background
     * starts, and wake-ups when the watch comes into range. addr == null: find it by name (works
     * before any Bluetooth permission is granted).
     */
    private void associate(String addr) {
        android.companion.CompanionDeviceManager cdm = getSystemService(android.companion.CompanionDeviceManager.class);
        if (cdm == null) { toast("Companion devices not supported"); return; }
        android.companion.BluetoothDeviceFilter.Builder f = new android.companion.BluetoothDeviceFilter.Builder();
        if (addr != null) f.setAddress(addr);
        else f.setNamePattern(java.util.regex.Pattern.compile("(?i).*(galaxy watch|gear|watch3|watch 3).*"));
        android.companion.AssociationRequest req = new android.companion.AssociationRequest.Builder()
            .addDeviceFilter(f.build())
            .setSingleDevice(addr != null)
            .setDeviceProfile(android.companion.AssociationRequest.DEVICE_PROFILE_WATCH)   // the watch role: call log, contacts, SMS, calendar, phone
            .build();
        cdm.associate(req, getMainExecutor(), new android.companion.CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(android.content.IntentSender sender) {
                try { startIntentSenderForResult(sender, REQ_ASSOCIATE, null, 0, 0, 0); } catch (Exception e) { toast("Association: " + e.getMessage()); }
            }
            @Override public void onAssociationCreated(android.companion.AssociationInfo info) { onAssociated(info); }
            @Override public void onFailure(CharSequence error) { toast("Association failed: " + error); }
        });
    }
    /** Watch presence by association id (API 36+), then make sure notification access is on. */
    private void onAssociated(android.companion.AssociationInfo info) {
        try {
            getSystemService(android.companion.CompanionDeviceManager.class).startObservingDevicePresence(
                new android.companion.ObservingDevicePresenceRequest.Builder().setAssociationId(info.getId()).build());
        } catch (Exception e) { toast("Presence monitoring: " + e.getMessage()); }
        String mac = info.getDeviceMacAddress() == null ? null : info.getDeviceMacAddress().toString().toUpperCase(java.util.Locale.ROOT);
        if (newWatchFlow && mac != null) { newWatchFlow = false; bondAndSetUp(mac); toast("Watch found: confirm the pairing code"); return; }
        if (mac != null) {                                             // remember + connect right away
            Intent i = new Intent(this, WatchService.class).putExtra("watch_addr", mac);
            try { startForegroundService(i); } catch (Exception ignored) {}
        }
        toast("Watch set up: it will reconnect automatically");
        if (!notificationAccess()) requestNotificationAccess();
        recreate();                                                    // show the new state
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_EXPORT && res == RESULT_OK && data != null && data.getData() != null) {
            new Thread(() -> {
                try { int n = DiagnosticsExport.write(this, data.getData()); runOnUiThread(() -> toast("Exported " + n + " files")); }
                catch (Exception e) { runOnUiThread(() -> toast("Export failed: " + e.getMessage())); }
            }).start();
        } else if ((req == REQ_PHOTOS || req == REQ_MUSIC) && res == RESULT_OK && data != null) {
            java.util.List<android.net.Uri> uris = new java.util.ArrayList<>();
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (req == REQ_PHOTOS) MediaPush.sendPhotos(this, uris); else MediaPush.sendMusic(this, uris);
            toast("Sending " + uris.size() + " file(s) to the watch");
        } else if (req == REQ_ASSOCIATE && res == RESULT_OK && data != null) {
            android.companion.AssociationInfo info = data.getParcelableExtra(android.companion.CompanionDeviceManager.EXTRA_ASSOCIATION, android.companion.AssociationInfo.class);
            if (info != null) onAssociated(info);
        }
    }

    private void header(LinearLayout root, String t) { TextView v = new TextView(this); v.setText("\n" + t); v.setTextSize(18); v.setTypeface(null, android.graphics.Typeface.BOLD); root.addView(v); }
    private void note(LinearLayout root, String t) { TextView v = new TextView(this); v.setText(t); v.setTextSize(12); root.addView(v); }
    private void button(LinearLayout root, String t, View.OnClickListener l) { Button b = new Button(this); b.setText(t); b.setOnClickListener(l); root.addView(b); }
    private void switchRow(LinearLayout root, String t, boolean on, java.util.function.Consumer<Boolean> change) {
        Switch s = new Switch(this); s.setText(t); s.setChecked(on); s.setOnCheckedChangeListener((x, c) -> change.accept(c)); root.addView(s);
    }
    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }

    private String safeName(BluetoothDevice d) { try { return d.getName(); } catch (SecurityException e) { return null; } }

    private void requestRuntimePermissions() { requestRuntimePermissions(false); }
    private void requestRuntimePermissions(boolean auto) {
        java.util.List<String> need = new java.util.ArrayList<>();
        for (String p : new String[]{ "android.permission.BLUETOOTH_CONNECT",
                                       "android.permission.BLUETOOTH_SCAN",
                                       android.Manifest.permission.POST_NOTIFICATIONS,
                                       android.Manifest.permission.READ_PHONE_STATE,
                                       android.Manifest.permission.ANSWER_PHONE_CALLS,
                                       android.Manifest.permission.CALL_PHONE,
                                       
                                       android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR, android.Manifest.permission.SEND_SMS, android.Manifest.permission.READ_SMS, android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.WRITE_CONTACTS,
                                       "android.permission.health.WRITE_STEPS", "android.permission.health.WRITE_HEART_RATE",
                                       "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED", "android.permission.health.WRITE_EXERCISE",
                                       "android.permission.health.WRITE_SLEEP", "android.permission.health.WRITE_DISTANCE",
                                       "android.permission.health.WRITE_FLOORS_CLIMBED" }) {
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        // Ask automatically once; afterwards only from the buttons (no prompt on every launch).
        android.content.SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
        if (need.isEmpty() || (auto && sp.getBoolean("asked_permissions", false))) return;
        sp.edit().putBoolean("asked_permissions", true).apply();
        requestPermissions(need.toArray(new String[0]), 1);
    }

    private void connect(BluetoothDevice d) {
        Intent i = new Intent(this, WatchService.class);
        i.putExtra("watch_addr", d.getAddress());
        startForegroundService(i);
        Toast.makeText(this, "Connecting to " + d.getAddress() + "…", Toast.LENGTH_SHORT).show();
    }
}

package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.*;

import io.github.nicosp.watchbridge.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Main screen, for everyday use: a plain-language status, what's still missing in setup, the
 * features, and sending files. Rare and developer tools live in the overflow menu: setting up a
 * factory-fresh watch, exporting diagnostics, and Developer options (DeveloperActivity).
 */
public class MainActivity extends Activity {
    private static final int REQ_ASSOCIATE = 8, REQ_PHOTOS = 9, REQ_MUSIC = 10;
    private static final int MENU_NEW_WATCH = 1, MENU_REPORT = 2, MENU_DEVELOPER = 3;
    private LinearLayout statusCard, checklist;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { renderStatus(); ui.postDelayed(this, 2000); } };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (watchAssociation() != null) requestRuntimePermissions(true);   // what the watch role didn't grant (health), once
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        statusCard = Ui.card(this, root, Ui.NEUTRAL);
        checklist = Ui.column(this); root.addView(checklist);

        Ui.header(this, root, getString(R.string.main_on_your_watch));
        Ui.button(this, root, getString(R.string.main_watch_faces), v -> startActivity(new Intent(this, WatchFacesActivity.class)));
        Ui.button(this, root, getString(R.string.main_ecg), v -> startActivity(new Intent(this, EcgActivity.class)));
        for (java.util.Map.Entry<String, String> e : Features.ALL.entrySet()) {
            if (e.getKey().equals("/system/hostmanager")) continue;          // a developer switch (Developer options)
            Ui.switchRow(this, root, Features.label(this, e.getKey()), Features.enabled(this, e.getKey()), on -> { Features.set(this, e.getKey(), on); renderChecklist(); })
                .setEnabled(Features.available(this, e.getKey()));          // off and greyed out if the phone can't do it
        }
        Ui.switchRow(this, root, getString(R.string.main_quiet_notifications), Features.forwardQuiet(this), on -> {
            Features.set(this, Features.QUIET_NOTIFICATIONS, on); NotificationForwarder.optionsChanged(this); });
        Ui.switchRow(this, root, getString(R.string.main_health_full), Features.healthFull(this), on -> Features.set(this, Features.HEALTH_FULL, on))
            .setEnabled(HealthBridge.available(this));
        if (!HealthBridge.available(this))
            Ui.note(this, root, getString(R.string.main_health_unavailable));
        Ui.note(this, root, getString(R.string.main_changes_apply));

        Ui.header(this, root, getString(R.string.main_send_to_watch));
        Ui.button(this, root, getString(R.string.main_photos), v -> {
            Intent i = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 50);
            startActivityForResult(i, REQ_PHOTOS);                          // Photo Picker: no permission needed
        });
        Ui.button(this, root, getString(R.string.main_music), v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_MUSIC));

        Ui.header(this, root, getString(R.string.main_voice_memos));
        int vs = getSharedPreferences("voicememo", MODE_PRIVATE).getInt("transfer_state", 0);
        Ui.switchRow(this, root, getString(R.string.main_voice_auto), vs != 2,
            on -> getSharedPreferences("voicememo", MODE_PRIVATE).edit().putInt("transfer_state", on ? 0 : 2).apply());
        Ui.button(this, root, getString(R.string.main_voice_now), v -> { WatchService.voiceMemosNow(); Ui.toast(this, getString(R.string.main_asked_watch)); });
        Ui.note(this, root, getString(R.string.main_where_files));

        setContentView(scroll);
        String dbg = getIntent().getStringExtra("debug_associate");      // tests and Developer options: open the system dialog
        if (dbg != null) associate(dbg.equals("name") ? null : dbg);
        if (getIntent().getBooleanExtra("request_permissions", false)) {   // Developer options: one by one
            requestRuntimePermissions(); startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    @Override protected void onResume() { super.onResume(); renderChecklist(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    @Override public boolean onCreateOptionsMenu(android.view.Menu m) {
        m.add(0, MENU_NEW_WATCH, 0, R.string.menu_new_watch);
        m.add(0, MENU_REPORT, 1, R.string.menu_report);
        m.add(0, MENU_DEVELOPER, 2, R.string.menu_developer);
        return true;
    }
    @Override public boolean onOptionsItemSelected(android.view.MenuItem item) {
        switch (item.getItemId()) {
            case MENU_NEW_WATCH: startNewWatch(); return true;
            case MENU_REPORT: startActivity(new Intent(this, ReportActivity.class)); return true;
            case MENU_DEVELOPER: startActivity(new Intent(this, DeveloperActivity.class)); return true;
            default: return super.onOptionsItemSelected(item);
        }
    }

    /** The status card: one plain sentence, a detail line, and the one action that matters now. */
    private void renderStatus() {
        android.companion.AssociationInfo ai = watchAssociation();
        io.github.nicosp.watchbridge.services.HostManagerSession hm = WatchService.hostManagerSession();
        String addr = WatchService.connectedAddress();
        // Seen on Android 17: with no name stored, getDisplayName() returns the device profile
        // ("android.app.role.COMPANION_DEVICE_WATCH"); that is not a name.
        boolean named = ai != null && ai.getDisplayName() != null
                && !ai.getDisplayName().toString().equals(ai.getDeviceProfile());
        String name = named ? ai.getDisplayName().toString() : getString(R.string.status_your_watch);
        String nameStart = named ? name : getString(R.string.status_your_watch_start);   // at the start of a sentence
        String title, detail = null; int color = Ui.NEUTRAL; boolean needsLibrary = false;
        if (ai == null && addr == null) {
            title = getString(R.string.status_no_watch);
            detail = getString(R.string.status_no_watch_detail);
        } else if (WatchService.needsLibrary() && !WsmLibrary.available(this)) {
            title = getString(R.string.status_needs_library, nameStart);
            detail = getString(R.string.status_needs_library_detail);
            color = Ui.BAD; needsLibrary = true;
        } else if (hm != null && hm.stopReason != null) {
            title = getString(R.string.status_stopped, name); detail = hm.stopReason; color = Ui.BAD;
        } else if (addr != null && hm != null && (hm.oobe || hm.setupMode) && hm.state != io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_DONE) {
            title = getString(hm.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_WAIT_USER ? R.string.status_new_watch_ready : R.string.status_new_watch_setting_up);
            color = Ui.WARN;
        } else if (addr != null && hm != null && hm.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.CONNECTED) {
            title = getString(R.string.status_connected, name); color = Ui.OK;
            if (hm.watchModel != null) detail = hm.watchSw != null ? getString(R.string.status_model_software, hm.watchModel, hm.watchSw) : hm.watchModel;
        } else if (addr != null) {
            title = getString(R.string.status_connecting, name); color = Ui.WARN;
        } else {
            title = getString(R.string.status_not_connected, nameStart);
            detail = getString(R.string.status_not_connected_detail);
        }
        String key = title + "|" + detail + "|" + color;
        if (key.equals(statusCard.getTag())) return;                        // unchanged: don't rebuild (keeps buttons stable)
        statusCard.setTag(key); statusCard.removeAllViews();
        ((android.graphics.drawable.GradientDrawable) statusCard.getBackground()).setColor(color);
        TextView t = Ui.text(this, statusCard, title); t.setTextSize(19); t.setTypeface(null, android.graphics.Typeface.BOLD);
        if (detail != null) Ui.text(this, statusCard, detail);
        if (ai == null && addr == null) Ui.button(this, statusCard, getString(R.string.status_set_up_watch), v -> startSetup());
        if (needsLibrary) Ui.button(this, statusCard, getString(R.string.status_add_library), v -> startActivity(new Intent(this, WsmLibraryActivity.class)));
        if (hm != null && hm.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_WAIT_USER)
            Ui.button(this, statusCard, getString(R.string.status_finish_setup), v -> confirmFinishSetup());
    }

    /** Only what's still missing; nothing when all is set. */
    private void renderChecklist() {
        checklist.removeAllViews();
        if (watchAssociation() == null) return;                              // the setup button comes first
        java.util.List<Runnable> rows = new java.util.ArrayList<>();
        if (!WsmLibrary.available(this) && !WatchService.needsLibrary())     // (when a watch asked, the status card says so)
            rows.add(() -> item(R.string.check_needs_library, R.string.status_add_library,
                v -> startActivity(new Intent(this, WsmLibraryActivity.class))));
        if (!notificationAccess()) rows.add(() -> item(R.string.check_notifications, R.string.check_notifications_action, v -> requestNotificationAccess()));
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName()))
            rows.add(() -> item(R.string.check_background, R.string.check_background_action,
                v -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + getPackageName())))));
        if (Features.enabled(this, "/system/watch_pedometer") && HealthBridge.available(this) && checkSelfPermission("android.permission.health.WRITE_STEPS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            rows.add(() -> item(R.string.check_health, R.string.check_health_action, v -> {
                // Health Connect permissions are asked for like runtime permissions (Android 14+).
                // ACTION_MANAGE_HEALTH_PERMISSIONS needs GRANT_RUNTIME_PERMISSIONS: system apps only.
                requestPermissions(HEALTH_PERMISSIONS, REQ_HEALTH);
            }));
        if (Features.enabled(this, "/system/lbs-server")) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                rows.add(() -> item(R.string.check_location, R.string.check_location_action,
                    v -> requestPermissions(new String[]{ android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION }, 2)));
            else if (checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                rows.add(() -> item(R.string.check_location_background, R.string.check_location_background_action,   // a separate step on Android
                    v -> requestPermissions(new String[]{ android.Manifest.permission.ACCESS_BACKGROUND_LOCATION }, 3)));
        }
        if (rows.isEmpty()) return;
        Ui.header(this, checklist, getString(R.string.check_header));
        for (Runnable r : rows) r.run();
    }
    private void item(int why, int action, View.OnClickListener l) {
        LinearLayout c = Ui.card(this, checklist, Ui.WARN);
        Ui.text(this, c, getString(why));
        Ui.button(this, c, getString(action), l);
    }

    private static final int REQ_BT = 11, REQ_BT_NEW = 12;
    private boolean newWatchFlow;

    /** Brand-new watch: explain, then find it in pairing mode (system dialog), associate, bond, connect in setup mode. */
    private void startNewWatch() {
        new android.app.AlertDialog.Builder(this).setTitle(R.string.new_watch_title)
            .setMessage(R.string.new_watch_message)
            .setPositiveButton(R.string.action_continue, (d, w) -> {
                newWatchFlow = true;
                if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{ android.Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT_NEW);
                else associate(null);                                       // scan by name: finds a watch in pairing mode
            })
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    /** After association: bond (Android's own code dialog), then connect in setup mode. */
    private void bondAndSetUp(String mac) {
        WatchStore.setNewWatch(this, mac);
        BluetoothDevice d = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac);
        try {
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) { connect(d); return; }
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    BluetoothDevice dev = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                    if (dev == null || !mac.equalsIgnoreCase(dev.getAddress())) return;
                    int st = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                    if (st == BluetoothDevice.BOND_BONDED) { try { unregisterReceiver(this); } catch (Exception ignored) {} toast(getString(R.string.pair_paired)); connect(dev); }
                    else if (st == BluetoothDevice.BOND_NONE) { try { unregisterReceiver(this); } catch (Exception ignored) {} toast(getString(R.string.pair_failed)); }
                }
            }, new android.content.IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), RECEIVER_EXPORTED);
            if (!d.createBond()) toast(getString(R.string.pair_could_not_start));
        } catch (SecurityException e) { toast(getString(R.string.bt_permission_missing)); }
    }
    private void confirmFinishSetup() {
        new android.app.AlertDialog.Builder(this).setTitle(R.string.status_finish_setup)
            .setMessage(R.string.finish_setup_message)
            .setPositiveButton(R.string.finish_setup_finish, (d, w) -> toast(getString(WatchService.finishNewWatchSetup() ? R.string.finish_setup_finishing : R.string.finish_setup_not_ready)))
            .setNegativeButton(R.string.action_not_now, null).show();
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
        if (watches.isEmpty()) { toast(getString(R.string.setup_no_paired_watch)); associate(null); return; }
        if (watches.size() == 1) { associate(watches.get(0).getAddress()); return; }
        String[] names = new String[watches.size()];
        for (int i = 0; i < names.length; i++) names[i] = safeName(watches.get(i)) + "  (" + watches.get(i).getAddress() + ")";
        new android.app.AlertDialog.Builder(this).setTitle(R.string.setup_which_watch).setItems(names, (dl, w) -> associate(watches.get(w).getAddress())).show();
    }
    static final String[] HEALTH_PERMISSIONS = {
        "android.permission.health.WRITE_STEPS", "android.permission.health.WRITE_HEART_RATE",
        "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED", "android.permission.health.WRITE_EXERCISE",
        "android.permission.health.WRITE_SLEEP", "android.permission.health.WRITE_DISTANCE",
        "android.permission.health.WRITE_FLOORS_CLIMBED" };
    private static final int REQ_HEALTH = 13;

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_HEALTH) {
            boolean any = false;
            for (int r : res) any |= r == android.content.pm.PackageManager.PERMISSION_GRANTED;
            if (!any) {   // denied, or Android no longer shows the dialog: Health Connect's own settings
                try { startActivity(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")); }
                catch (Exception e) { Ui.toast(this, getString(R.string.check_health_unavailable, e.getMessage())); }
            }
            renderChecklist();
            return;
        }
        if (req == REQ_BT_NEW) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) associate(null);
            else toast(getString(R.string.setup_needs_nearby_new));
            return;
        }
        if (req == REQ_BT) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) startSetup();
            else toast(getString(R.string.setup_needs_nearby));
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
        if (cdm == null) { toast(getString(R.string.setup_no_companion)); return; }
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
                try { startIntentSenderForResult(sender, REQ_ASSOCIATE, null, 0, 0, 0); } catch (Exception e) { toast(getString(R.string.setup_association_error, e.getMessage())); }
            }
            @Override public void onAssociationCreated(android.companion.AssociationInfo info) { onAssociated(info); }
            @Override public void onFailure(CharSequence error) { toast(getString(R.string.setup_association_failed, error)); }
        });
    }
    /** Watch presence (by association id on Android 16+, by address before), then make sure notification access is on. */
    @SuppressWarnings("deprecation")
    private void onAssociated(android.companion.AssociationInfo info) {
        String mac = info.getDeviceMacAddress() == null ? null : info.getDeviceMacAddress().toString().toUpperCase(java.util.Locale.ROOT);
        try {
            android.companion.CompanionDeviceManager cdm = getSystemService(android.companion.CompanionDeviceManager.class);
            if (android.os.Build.VERSION.SDK_INT >= 36)
                cdm.startObservingDevicePresence(new android.companion.ObservingDevicePresenceRequest.Builder().setAssociationId(info.getId()).build());
            else if (mac != null) cdm.startObservingDevicePresence(mac);
        } catch (Exception e) { toast(getString(R.string.setup_presence_error, e.getMessage())); }
        if (newWatchFlow && mac != null) { newWatchFlow = false; bondAndSetUp(mac); toast(getString(R.string.setup_found_confirm_code)); return; }
        if (mac != null) {                                             // remember + connect right away
            Intent i = new Intent(this, WatchService.class).putExtra("watch_addr", mac);
            try { startForegroundService(i); } catch (Exception ignored) {}
        }
        toast(getString(R.string.setup_done));
        if (!notificationAccess()) requestNotificationAccess();
        recreate();                                                    // show the new state
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if ((req == REQ_PHOTOS || req == REQ_MUSIC) && res == RESULT_OK && data != null) {
            java.util.List<android.net.Uri> uris = new java.util.ArrayList<>();
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (req == REQ_PHOTOS) MediaPush.sendPhotos(this, uris); else MediaPush.sendMusic(this, uris);
            toast(getResources().getQuantityString(R.plurals.send_files, uris.size(), uris.size()));
        } else if (req == REQ_ASSOCIATE && res == RESULT_OK && data != null) {
            android.companion.AssociationInfo info = data.getParcelableExtra(android.companion.CompanionDeviceManager.EXTRA_ASSOCIATION, android.companion.AssociationInfo.class);
            if (info != null) onAssociated(info);
        }
    }

    private void toast(String m) { Ui.toast(this, m); }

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
                                       }) {
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        for (String p : HEALTH_PERMISSIONS)
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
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
        Toast.makeText(this, getString(R.string.connecting_to, d.getAddress()), Toast.LENGTH_SHORT).show();
    }
}

package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.companion.ObservingDevicePresenceRequest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.*;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Main screen, for everyday use: a plain-language status, what's still missing in setup, the
 * features, and sending files. Rare and developer tools live in the overflow menu: setting up a
 * factory-fresh watch, exporting diagnostics, and Developer options (DeveloperActivity).
 */
public class MainActivity extends Activity {
    private static final int REQ_ASSOCIATE = 8, REQ_PHOTOS = 9, REQ_MUSIC = 10;
    private static final int MENU_NEW_WATCH = 1, MENU_REPORT = 2, MENU_DEVELOPER = 3, MENU_WATCHES = 4;
    private LinearLayout statusCard, checklist;
    private final Handler ui = new Handler(Looper.getMainLooper());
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
        Ui.button(this, root, getString(R.string.main_apps_tiles), v -> startActivity(new Intent(this, AppOrderActivity.class)));
        Ui.button(this, root, getString(R.string.main_quick_replies), v -> startActivity(new Intent(this, QuickRepliesActivity.class)));
        Ui.button(this, root, getString(R.string.main_ecg), v -> startActivity(new Intent(this, EcgActivity.class)));
        Ui.button(this, root, getString(R.string.main_bp), v -> startActivity(new Intent(this, BpActivity.class)));
        Ui.button(this, root, getString(R.string.main_install), v -> startActivity(new Intent(this, InstallActivity.class)));
        Ui.button(this, root, getString(R.string.find_watch_title), v -> FindWatch.start(this));
        for (Map.Entry<String, String> e : Features.ALL.entrySet()) {
            if (e.getKey().equals("/system/hostmanager")) continue;          // a developer switch (Developer options)
            Switch sw = Ui.switchRow(this, root, Features.label(this, e.getKey()), Features.enabled(this, e.getKey()), on -> {
                if (on && e.getKey().equals(ReminderBridge.PROFILE) && !remindersCanStart()) return;   // switched back off by it
                Features.set(this, e.getKey(), on); renderChecklist();
                if (on && e.getKey().equals(ReminderBridge.PROFILE)) remindersStartNow(); });
            sw.setEnabled(Features.available(this, e.getKey()));            // off and greyed out if the phone can't do it
            if (e.getKey().equals(ReminderBridge.PROFILE)) reminderSwitch = sw;
        }
        Ui.switchRow(this, root, getString(R.string.main_quiet_notifications), Features.forwardQuiet(this), on -> {
            Features.set(this, Features.QUIET_NOTIFICATIONS, on); NotificationForwarder.optionsChanged(this); });
        Ui.switchRow(this, root, getString(R.string.main_smart_relay), Features.smartRelay(this), on -> {
            Features.set(this, Features.SMART_RELAY, on); WatchService.smartRelayChanged(); });
        Ui.note(this, root, getString(R.string.main_smart_relay_note));
        Ui.switchRow(this, root, getString(R.string.main_health_full), Features.healthFull(this), on -> Features.set(this, Features.HEALTH_FULL, on))
            .setEnabled(HealthBridge.available(this));
        if (!HealthBridge.available(this))
            Ui.note(this, root, getString(R.string.main_health_unavailable));
        cycleSwitch = Ui.switchRow(this, root, getString(R.string.main_cycle), CycleBridge.on(this), on -> {
            if (on && !CycleBridge.permitted(this)) { cycleSwitch.setChecked(false); requestPermissions(CycleBridge.toRequest(), REQ_CYCLE); return; }
            CycleBridge.set(this, on);
            if (on) askIfNoHistory(); });
        cycleSwitch.setEnabled(CycleBridge.available(this));
        Ui.button(this, root, getString(R.string.main_cycle_log), v -> {
            if (!CycleBridge.active(this)) { Ui.toast(this, getString(R.string.main_cycle_log_off)); return; }
            askPeriodStart(false);
        });
        Ui.note(this, root, getString(R.string.main_cycle_note));
        Ui.note(this, root, getString(R.string.main_changes_apply));

        Ui.header(this, root, getString(R.string.main_send_to_watch));
        Ui.button(this, root, getString(R.string.main_photos), v -> {
            Intent i = new Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 50);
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
        if (getIntent().getBooleanExtra(EXTRA_CYCLE_ASK, false)) askPeriodStart(true);
        String dbg = getIntent().getStringExtra("debug_associate");      // tests and Developer options: open the system dialog
        if (dbg != null) associate(dbg.equals("name") ? null : dbg);
        if (getIntent().getBooleanExtra("request_permissions", false)) {   // Developer options: one by one
            requestRuntimePermissions(); startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    @Override protected void onResume() { super.onResume(); renderChecklist(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    @Override public boolean onCreateOptionsMenu(Menu m) {
        m.add(0, MENU_NEW_WATCH, 0, R.string.menu_new_watch);
        m.add(0, MENU_WATCHES, 1, R.string.main_watches);
        m.add(0, MENU_REPORT, 2, R.string.menu_report);
        m.add(0, MENU_DEVELOPER, 3, R.string.menu_developer);
        return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case MENU_NEW_WATCH: startNewWatch(); return true;
            case MENU_WATCHES: startActivity(new Intent(this, WatchesActivity.class)); return true;
            case MENU_REPORT: startActivity(new Intent(this, ReportActivity.class)); return true;
            case MENU_DEVELOPER: startActivity(new Intent(this, DeveloperActivity.class)); return true;
            default: return super.onOptionsItemSelected(item);
        }
    }

    /** The status card: one plain sentence, a detail line, and the one action that matters now. */
    private void renderStatus() {
        AssociationInfo ai = watchAssociation();
        HostManagerSession hm = WatchService.hostManagerSession();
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
        } else if (addr != null && hm != null && (hm.oobe || hm.setupMode) && hm.state != HostManagerSession.State.OOBE_DONE) {
            title = getString(hm.state == HostManagerSession.State.OOBE_WAIT_USER ? R.string.status_new_watch_ready : R.string.status_new_watch_setting_up);
            color = Ui.WARN;
        } else if (addr != null && hm != null && hm.connected()) {
            title = getString(R.string.status_connected, name); color = Ui.OK;
            if (hm.watchModel != null) detail = hm.watchSw != null ? getString(R.string.status_model_software, hm.watchModel, hm.watchSw) : hm.watchModel;
            String more = watchState(hm);
            if (!more.isEmpty()) detail = detail == null ? more : detail + "\n" + more;
            askDeviceInfo(hm);
        } else if (addr != null) {
            title = getString(R.string.status_connecting, name); color = Ui.WARN;
        } else {
            title = getString(R.string.status_not_connected, nameStart);
            detail = getString(R.string.status_not_connected_detail);
        }
        String key = title + "|" + detail + "|" + color;
        if (key.equals(statusCard.getTag())) return;                        // unchanged: don't rebuild (keeps buttons stable)
        statusCard.setTag(key); statusCard.removeAllViews();
        ((GradientDrawable) statusCard.getBackground()).setColor(color);
        TextView t = Ui.text(this, statusCard, title); t.setTextSize(19); t.setTypeface(null, Typeface.BOLD);
        if (detail != null) Ui.text(this, statusCard, detail);
        if (ai == null && addr == null) Ui.button(this, statusCard, getString(R.string.status_set_up_watch), v -> startSetup());
        if (needsLibrary) Ui.button(this, statusCard, getString(R.string.status_add_library), v -> startActivity(new Intent(this, WsmLibraryActivity.class)));
        if (hm != null && hm.state == HostManagerSession.State.OOBE_WAIT_USER)
            Ui.button(this, statusCard, getString(R.string.status_finish_setup), v -> confirmFinishSetup());
    }

    /** Battery, storage and whether the watch is worn, one per line; only what the watch has reported. */
    private String watchState(HostManagerSession hm) {
        List<String> lines = new ArrayList<>();
        HostManagerSession.DeviceInfo di = hm.deviceInfo;
        if (di != null && di.battery >= 0) {
            if (di.charging && di.battery >= 100) lines.add(getString(R.string.status_battery_full));
            else if (di.charging) lines.add(getString(R.string.status_battery_charging, di.battery));
            else if (di.remainingMinutes > 0) {
                int h = di.remainingMinutes / 60, m = di.remainingMinutes % 60;
                lines.add(getString(R.string.status_battery_left, di.battery,
                    h > 0 ? getString(R.string.status_hours_minutes, h, m) : getString(R.string.status_minutes, m)));
            } else lines.add(getString(R.string.status_battery, di.battery));
        }
        if (di != null && di.storageTotal > 0 && di.storageUsed >= 0)
            lines.add(getString(R.string.status_storage, Formatter.formatShortFileSize(this, di.storageUsed), Formatter.formatShortFileSize(this, di.storageTotal)));
        Boolean worn = hm.worn();
        if (worn != null) lines.add(getString(worn ? R.string.status_worn : R.string.status_not_worn));
        return String.join("\n", lines);
    }
    /** Asks for the watch's battery and storage while this screen shows: at most once every 5 minutes. */
    private static long lastDeviceInfoAsk;
    private static HostManagerSession lastDeviceInfoSession;
    private void askDeviceInfo(HostManagerSession hm) {
        long now = SystemClock.elapsedRealtime();
        if (hm == lastDeviceInfoSession && now - lastDeviceInfoAsk < 5 * 60_000L) return;
        if (WatchService.sendHostManager(hm.requestDeviceInfo())) { lastDeviceInfoAsk = now; lastDeviceInfoSession = hm; }
    }

    /** Only what's still missing; nothing when all is set. */
    private void renderChecklist() {
        checklist.removeAllViews();
        if (watchAssociation() == null) return;                              // the setup button comes first
        List<Runnable> rows = new ArrayList<>();
        // Only when the user chose Samsung's library (Developer options): the open-source WSM, the
        // default, needs none. A v1 watch that needs it says so on the status card instead.
        if (!Compat.wsmJava(this) && !WsmLibrary.available(this) && !WatchService.needsLibrary())
            rows.add(() -> item(R.string.check_needs_library, R.string.status_add_library,
                v -> startActivity(new Intent(this, WsmLibraryActivity.class))));
        if (!notificationAccess()) rows.add(() -> item(R.string.check_notifications, R.string.check_notifications_action, v -> requestNotificationAccess()));
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName()))
            rows.add(() -> item(R.string.check_background, R.string.check_background_action,
                v -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())))));
        if (Features.enabled(this, "/system/watch_pedometer") && HealthBridge.available(this) && checkSelfPermission("android.permission.health.WRITE_STEPS") != PackageManager.PERMISSION_GRANTED)
            rows.add(() -> item(R.string.check_health, R.string.check_health_action, v -> {
                // Health Connect permissions are asked for like runtime permissions (Android 14+).
                // ACTION_MANAGE_HEALTH_PERMISSIONS needs GRANT_RUNTIME_PERMISSIONS: system apps only.
                requestPermissions(HEALTH_PERMISSIONS, REQ_HEALTH);
            }));
        if (Features.enabled(this, "/system/lbs-server")) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                rows.add(() -> item(R.string.check_location, R.string.check_location_action,
                    v -> requestPermissions(new String[]{ Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }, 2)));
            else if (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED)
                rows.add(() -> item(R.string.check_location_background, R.string.check_location_background_action,   // a separate step on Android
                    v -> requestPermissions(new String[]{ Manifest.permission.ACCESS_BACKGROUND_LOCATION }, 3)));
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
        new AlertDialog.Builder(this).setTitle(R.string.new_watch_title)
            .setMessage(R.string.new_watch_message)
            .setPositiveButton(R.string.action_continue, (d, w) -> {
                newWatchFlow = true;
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{ Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT_NEW);
                else associate(null);                                       // scan by name: finds a watch in pairing mode
            })
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    /** After association: remember the watch and start bonding (Android's own code dialog).
     *  WatchService waits for the bond and then connects in setup mode; it listens for the bond
     *  itself, so a recreated activity can't lose the result. */
    private void bondAndSetUp(String mac) {
        WatchStore.setNewWatch(this, mac);
        BluetoothDevice d = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac);
        connect(d);                                                    // remembered; waits for the bond
        try {
            if (d.getBondState() != BluetoothDevice.BOND_BONDED && !d.createBond()) toast(getString(R.string.pair_could_not_start));
        } catch (SecurityException e) { toast(getString(R.string.bt_permission_missing)); }
    }
    private void confirmFinishSetup() {
        new AlertDialog.Builder(this).setTitle(R.string.status_finish_setup)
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
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT); return;
        }
        List<BluetoothDevice> watches = new ArrayList<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        try { if (a != null) for (BluetoothDevice d : a.getBondedDevices()) { String n = safeName(d); if (n != null && n.toLowerCase().matches(".*(galaxy watch|gear|watch3|watch 3).*")) watches.add(d); } }
        catch (SecurityException ignored) {}
        if (watches.isEmpty()) { toast(getString(R.string.setup_no_paired_watch)); associate(null); return; }
        if (watches.size() == 1) { associate(watches.get(0).getAddress()); return; }
        String[] names = new String[watches.size()];
        for (int i = 0; i < names.length; i++) names[i] = safeName(watches.get(i)) + "  (" + watches.get(i).getAddress() + ")";
        new AlertDialog.Builder(this).setTitle(R.string.setup_which_watch).setItems(names, (dl, w) -> associate(watches.get(w).getAddress())).show();
    }
    static final String[] HEALTH_PERMISSIONS = {
        "android.permission.health.WRITE_STEPS", "android.permission.health.WRITE_HEART_RATE",
        "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED", "android.permission.health.WRITE_EXERCISE",
        "android.permission.health.WRITE_SLEEP", "android.permission.health.WRITE_DISTANCE",
        "android.permission.health.WRITE_FLOORS_CLIMBED", "android.permission.health.WRITE_OXYGEN_SATURATION" };
    private static final int REQ_HEALTH = 13, REQ_TASKS = 14, REQ_CYCLE = 15;
    /** From the "your watch needs your last period start" notice. */
    static final String EXTRA_CYCLE_ASK = "cycle_ask";
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra(EXTRA_CYCLE_ASK, false)) askPeriodStart(true);
    }
    /** Cycle tracking just turned on: with no period in Health Connect, ask for the last one. */
    private void askIfNoHistory() {
        CycleBridge.hasHistory(this, has -> { if (!has) runOnUiThread(() -> { if (!isFinishing()) askPeriodStart(true); }); });
    }
    /** The date picker for a period start; first: explain that the watch needs one (with Skip). */
    private void askPeriodStart(boolean first) {
        if (!CycleBridge.active(this)) return;
        LocalDate today = LocalDate.now();
        DatePickerDialog d = new DatePickerDialog(this, (dp, y, mo, day) -> {
            LocalDate picked = LocalDate.of(y, mo + 1, day);
            CycleBridge.periodStarted(this, picked.toEpochDay());
            Ui.toast(this, getString(R.string.main_cycle_logged, picked.toString()));
        }, today.getYear(), today.getMonthValue() - 1, today.getDayOfMonth());
        d.getDatePicker().setMaxDate(System.currentTimeMillis());
        if (first) { d.setTitle(R.string.cycle_ask_title); d.setMessage(getString(R.string.cycle_ask_dialog)); }
        d.setButton(DatePickerDialog.BUTTON_NEGATIVE, getString(first ? R.string.cycle_ask_skip : android.R.string.cancel), (x, y) -> {});
        d.show();
    }
    private Switch cycleSwitch;

    // ---------------------------------------------------------------- reminders need Tasks.org
    private Switch reminderSwitch;
    /** Turning reminders on: Tasks.org must be installed (else offer it) and its permissions granted (else ask). */
    private boolean remindersCanStart() {
        if (!ReminderBridge.installed(this)) {
            reminderSwitch.setChecked(false);
            new AlertDialog.Builder(this).setTitle(R.string.reminders_need_tasks_title).setMessage(R.string.reminders_need_tasks)
                .setPositiveButton(R.string.reminders_get_play, (d, w) -> openStore("market://details?id=" + ReminderBridge.PKG,
                    "https://play.google.com/store/apps/details?id=" + ReminderBridge.PKG))
                .setNeutralButton(R.string.reminders_get_fdroid, (d, w) -> openStore("https://f-droid.org/packages/" + ReminderBridge.PKG + "/", null))
                .setNegativeButton(android.R.string.cancel, null).show();
            return false;
        }
        if (!ReminderBridge.permitted(this)) {
            reminderSwitch.setChecked(false);
            requestPermissions(new String[]{ ReminderBridge.READ, ReminderBridge.WRITE }, REQ_TASKS);
            return false;
        }
        return true;
    }
    /** Connected already: start now rather than at the next connection. */
    private void remindersStartNow() {
        ServiceChannel ch = WatchService.channelFor(ReminderBridge.PROFILE);
        if (ch != null) ReminderBridge.onConnected(this, ch);
    }
    private void openStore(String url, String fallback) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { if (fallback != null) openStore(fallback, null); else toast(e.getMessage()); }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CYCLE) {
            if (CycleBridge.permitted(this)) { CycleBridge.set(this, true); if (cycleSwitch != null) cycleSwitch.setChecked(true); askIfNoHistory(); }
            else Ui.toast(this, getString(R.string.main_cycle_denied));
            return;
        }
        if (req == REQ_HEALTH) {
            boolean any = false;
            for (int r : res) any |= r == PackageManager.PERMISSION_GRANTED;
            if (!any) {   // denied, or Android no longer shows the dialog: Health Connect's own settings
                try { startActivity(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")); }
                catch (Exception e) { Ui.toast(this, getString(R.string.check_health_unavailable, e.getMessage())); }
            }
            renderChecklist();
            return;
        }
        if (req == REQ_TASKS) {
            if (ReminderBridge.permitted(this)) { if (reminderSwitch != null) reminderSwitch.setChecked(true); else Features.set(this, ReminderBridge.PROFILE, true); }
            else toast(getString(R.string.reminders_need_permission));
            return;
        }
        if (req == REQ_BT_NEW) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) associate(null);
            else toast(getString(R.string.setup_needs_nearby_new));
            return;
        }
        if (req == REQ_BT) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startSetup();
            else toast(getString(R.string.setup_needs_nearby));
        }
    }

    /** Our watch-profile association, or null. */
    private AssociationInfo watchAssociation() {
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        if (cdm == null) return null;
        for (AssociationInfo a : cdm.getMyAssociations())
            if (AssociationRequest.DEVICE_PROFILE_WATCH.equals(a.getDeviceProfile())) return a;
        return null;
    }
    private ComponentName listener() { return new ComponentName(this, PhoneNotificationListener.class); }
    private boolean notificationAccess() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        return nm != null && nm.isNotificationListenerAccessGranted(listener());
    }
    /** Associated companion apps may open the notification-access screen for their listener directly. */
    private void requestNotificationAccess() {
        try { getSystemService(CompanionDeviceManager.class).requestNotificationAccess(listener()); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
    }

    /**
     * Companion Device association with the WATCH profile: one system dialog grants the watch role
     * (calls, call log, contacts, SMS, calendar, notification access, nearby devices), background
     * starts, and wake-ups when the watch comes into range. addr == null: find it by name (works
     * before any Bluetooth permission is granted).
     */
    private void associate(String addr) {
        CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
        if (cdm == null) { toast(getString(R.string.setup_no_companion)); return; }
        BluetoothDeviceFilter.Builder f = new BluetoothDeviceFilter.Builder();
        if (addr != null) f.setAddress(addr);
        else f.setNamePattern(Pattern.compile("(?i).*(galaxy watch|gear|watch3|watch 3).*"));
        AssociationRequest req = new AssociationRequest.Builder()
            .addDeviceFilter(f.build())
            .setSingleDevice(addr != null)
            .setDeviceProfile(AssociationRequest.DEVICE_PROFILE_WATCH)   // the watch role: call log, contacts, SMS, calendar, phone
            .build();
        cdm.associate(req, getMainExecutor(), new CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(IntentSender sender) {
                try { startIntentSenderForResult(sender, REQ_ASSOCIATE, null, 0, 0, 0); } catch (Exception e) { toast(getString(R.string.setup_association_error, e.getMessage())); }
            }
            @Override public void onAssociationCreated(AssociationInfo info) { onAssociated(info); }
            @Override public void onFailure(CharSequence error) { toast(getString(R.string.setup_association_failed, error)); }
        });
    }
    /** Watch presence (by association id on Android 16+, by address before), then make sure notification access is on. */
    @SuppressWarnings("deprecation")
    private void onAssociated(AssociationInfo info) {
        String mac = info.getDeviceMacAddress() == null ? null : info.getDeviceMacAddress().toString().toUpperCase(Locale.ROOT);
        try {
            CompanionDeviceManager cdm = getSystemService(CompanionDeviceManager.class);
            if (Build.VERSION.SDK_INT >= 36)
                cdm.startObservingDevicePresence(new ObservingDevicePresenceRequest.Builder().setAssociationId(info.getId()).build());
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
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (req == REQ_PHOTOS) MediaPush.sendPhotos(this, uris); else MediaPush.sendMusic(this, uris);
            toast(getResources().getQuantityString(R.plurals.send_files, uris.size(), uris.size()));
        } else if (req == REQ_ASSOCIATE && res == RESULT_OK && data != null) {
            AssociationInfo info = data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo.class);
            if (info != null) onAssociated(info);
        }
    }

    private void toast(String m) { Ui.toast(this, m); }

    private String safeName(BluetoothDevice d) { try { return d.getName(); } catch (SecurityException e) { return null; } }

    private void requestRuntimePermissions() { requestRuntimePermissions(false); }
    private void requestRuntimePermissions(boolean auto) {
        List<String> need = new ArrayList<>();
        for (String p : new String[]{ "android.permission.BLUETOOTH_CONNECT",
                                       "android.permission.BLUETOOTH_SCAN",
                                       Manifest.permission.POST_NOTIFICATIONS,
                                       Manifest.permission.READ_PHONE_STATE,
                                       Manifest.permission.ANSWER_PHONE_CALLS,
                                       Manifest.permission.CALL_PHONE,
                                       
                                       Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR, Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS,
                                       }) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        for (String p : HEALTH_PERMISSIONS)
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        // Ask automatically once; afterwards only from the buttons (no prompt on every launch).
        SharedPreferences sp = getSharedPreferences("ui", MODE_PRIVATE);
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

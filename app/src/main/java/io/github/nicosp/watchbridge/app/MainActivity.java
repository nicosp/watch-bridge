package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.companion.AssociationInfo;
import android.companion.AssociationRequest;
import android.companion.BluetoothDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.*;
import android.widget.Button;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Main screen, for everyday use: a plain-language status (with Find my watch), what's still
 * missing in setup, then rows grouped as Watch, Health and Send and receive. The switches live in
 * Settings (SettingsActivity), behind the gear in the title bar; the overflow menu keeps the rare
 * and developer tools: setting up a factory-fresh watch, other watches, sending a report, and
 * Developer options (DeveloperActivity).
 */
public class MainActivity extends Activity {
    private static final int REQ_ASSOCIATE = 8, REQ_PHOTOS = 9, REQ_MUSIC = 10, REQ_SYNC_FOLDER = 11, REQ_BT_ON_SETUP = 12, REQ_BT_ON = 13;
    private static final int MENU_NEW_WATCH = 1, MENU_REPORT = 2, MENU_DEVELOPER = 3, MENU_WATCHES = 4, MENU_SETTINGS = 5, MENU_HELP = 6;
    private LinearLayout statusCard, transfersBox, checklist, cycleSlot, rowsBox;
    private TextView rowsLater;
    static final String ALL_ROWS = "all_rows";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { renderStatus(); renderRows(); renderTransfers(); watchCallAudio(); ui.postDelayed(this, Transfers.active() ? 500 : 2000); } };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        WatchAssociations.removeOlder(this);                               // left by versions up to 0.1.2
        if (watchAssociation() != null) requestRuntimePermissions(true);   // what the watch role didn't grant (health), once
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        statusCard = Ui.card(this, root, Ui.NEUTRAL);
        transfersBox = Ui.column(this); root.addView(transfersBox);
        checklist = Ui.column(this); root.addView(checklist);
        rowsLater = Ui.note(this, root, getString(R.string.main_rows_later));
        rowsBox = Ui.column(this); root.addView(rowsBox);

        LinearLayout watch = Ui.section(this, rowsBox, getString(R.string.main_section_watch));
        Ui.navRow(this, watch, R.drawable.ic_watch, getString(R.string.main_watch_faces), getString(R.string.main_watch_faces_detail),
            v -> startActivity(new Intent(this, WatchFacesActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_apps, getString(R.string.main_apps_tiles), getString(R.string.main_apps_tiles_detail),
            v -> startActivity(new Intent(this, AppOrderActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_tune, getString(R.string.main_watch_settings), getString(R.string.main_watch_settings_detail),
            v -> startActivity(new Intent(this, WatchSettingsActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_quickreply, getString(R.string.main_quick_replies), getString(R.string.main_quick_replies_detail),
            v -> startActivity(new Intent(this, QuickRepliesActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_wifi, getString(R.string.main_wifi), getString(R.string.main_wifi_detail),
            v -> startActivity(new Intent(this, WifiActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_install_mobile, getString(R.string.main_install), getString(R.string.main_install_detail),
            v -> startActivity(new Intent(this, InstallActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_storage, getString(R.string.main_storage), getString(R.string.main_storage_detail),
            v -> startActivity(new Intent(this, WatchStorageActivity.class)));
        Ui.navRow(this, watch, R.drawable.ic_backup_restore, getString(R.string.main_backup), getString(R.string.main_backup_detail),
            v -> startActivity(new Intent(this, BackupActivity.class)));

        LinearLayout health = Ui.section(this, rowsBox, getString(R.string.main_section_health));
        Ui.navRow(this, health, R.drawable.ic_ecg_heart, getString(R.string.main_ecg), getString(R.string.main_ecg_detail),
            v -> startActivity(new Intent(this, EcgActivity.class)));
        Ui.navRow(this, health, R.drawable.ic_blood_pressure, getString(R.string.main_bp), getString(R.string.main_bp_detail),
            v -> startActivity(new Intent(this, BpActivity.class)));
        cycleSlot = Ui.column(this); health.addView(cycleSlot);            // "Log a period start…" while cycle tracking is on

        LinearLayout files = Ui.section(this, rowsBox, getString(R.string.main_section_files));
        Ui.navRow(this, files, R.drawable.ic_photo_library, getString(R.string.main_photos), getString(R.string.main_photos_detail), v -> {
            Intent i = new Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 50);
            startActivityForResult(i, REQ_PHOTOS);                          // Photo Picker: no permission needed
        });
        Ui.navRow(this, files, R.drawable.ic_library_music, getString(R.string.main_music), getString(R.string.main_music_detail),
            v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_MUSIC));
        musicSyncRow = Ui.navRow(this, files, R.drawable.ic_library_music, getString(R.string.music_sync), musicSyncDetail(), v -> musicSyncMenu());
        Ui.actionRow(this, files, R.drawable.ic_mic, getString(R.string.main_voice_memos), getString(R.string.main_voice_detail),
            v -> { WatchService.voiceMemosNow(); Ui.toast(this, getString(R.string.main_asked_watch)); });

        renderRows();
        setContentView(scroll);
        if (getIntent().getBooleanExtra(EXTRA_CYCLE_ASK, false)) SettingsActivity.askPeriodStart(this, true);
        String dbg = getIntent().getStringExtra("debug_associate");      // tests and Developer options: open the system dialog
        if (dbg != null) associate(dbg.equals("name") ? null : dbg);
        if (getIntent().getBooleanExtra("request_permissions", false)) {   // Developer options: one by one
            requestRuntimePermissions(); startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    @Override protected void onResume() { super.onResume(); ensureServiceRunning(); renderChecklist(); renderCycle(); ui.post(tick);
        if (musicSyncRow != null) Ui.setDetail(musicSyncRow, musicSyncDetail()); }

    // ---------------------------------------------------------------- music auto-sync (MusicSync)
    private LinearLayout musicSyncRow;
    private String musicSyncDetail() {
        String f = MusicSync.folderName(this);
        return f == null ? getString(R.string.music_sync_off) : getString(R.string.music_sync_on, f);
    }
    private void pickSyncFolder() { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_SYNC_FOLDER); }
    private void musicSyncMenu() {
        if (!MusicSync.on(this)) {
            new AlertDialog.Builder(this).setTitle(R.string.music_sync).setMessage(R.string.music_sync_explain)
                .setPositiveButton(R.string.music_sync_choose, (d, w) -> pickSyncFolder()).setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        String[] items = { getString(R.string.music_sync_now), getString(R.string.music_sync_change), getString(R.string.music_sync_stop) };
        new AlertDialog.Builder(this).setTitle(getString(R.string.music_sync_on, MusicSync.folderName(this))).setItems(items, (d, w) -> {
            if (w == 0) Ui.toast(this, getString(MusicSync.announce(this) ? R.string.music_sync_told : R.string.music_sync_not_connected));
            else if (w == 1) pickSyncFolder();
            else { MusicSync.off(this); Ui.setDetail(musicSyncRow, musicSyncDetail()); Ui.toast(this, getString(R.string.music_sync_stopped)); }
        }).show();
    }

    /**
     * Opening the app starts the connection service if a watch is set up and it isn't running.
     * It normally restarts by itself (after an update, a reboot, or when the watch comes near),
     * but some phones block that: on a Xiaomi phone without Autostart, nothing reconnected after
     * an update until the watch was tapped in Bluetooth settings (FINDINGS §72).
     */
    private void ensureServiceRunning() {
        if (WatchService.isRunning() || !WatchStore.hasRemembered(this)) return;
        Log.i("MainActivity", "connection service not running: starting it");
        try { startForegroundService(new Intent(this, WatchService.class)); }
        catch (Exception e) { Log.w("MainActivity", "start connection service: " + e); }
    }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    @Override public boolean onCreateOptionsMenu(Menu m) {
        Ui.barIcon(m, MENU_SETTINGS, R.string.settings_title, R.drawable.ic_settings);
        m.add(0, MENU_NEW_WATCH, 1, R.string.menu_new_watch);
        m.add(0, MENU_WATCHES, 2, R.string.main_watches);
        m.add(0, MENU_HELP, 3, R.string.help_title);
        m.add(0, MENU_REPORT, 4, R.string.menu_report);
        m.add(0, MENU_DEVELOPER, 5, R.string.menu_developer);
        return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case MENU_SETTINGS: startActivity(new Intent(this, SettingsActivity.class)); return true;
            case MENU_NEW_WATCH: startSetup(); return true;
            case MENU_HELP: startActivity(new Intent(this, HelpActivity.class)); return true;
            case MENU_WATCHES: startActivity(new Intent(this, WatchesActivity.class)); return true;
            case MENU_REPORT: startActivity(new Intent(this, ReportActivity.class)); return true;
            case MENU_DEVELOPER: startActivity(new Intent(this, DeveloperActivity.class)); return true;
            default: return super.onOptionsItemSelected(item);
        }
    }

    /** A card per file transfer under way (to and from the watch), with a progress bar. */
    private void renderTransfers() {
        Transfers.Now out = Transfers.toWatch(), in = Transfers.fromWatch();
        String key = (out != null) + "|" + (in != null);
        if (!key.equals(transfersBox.getTag())) {                          // rebuild only when one starts or ends
            transfersBox.setTag(key); transfersBox.removeAllViews();
            for (Transfers.Now n : new Transfers.Now[]{ out, in }) {
                if (n == null) continue;
                LinearLayout c = Ui.card(this, transfersBox, Ui.NEUTRAL);
                TextView t = Ui.text(this, c, ""); t.setTypeface(null, Typeface.BOLD);
                ProgressBar p = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); p.setMax(100);
                c.addView(p, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                TextView d = Ui.text(this, c, "");
                c.setTag(new Object[]{ n.toWatch, t, p, d });
            }
        }
        for (int i = 0; i < transfersBox.getChildCount(); i++) {
            Object[] v = (Object[]) transfersBox.getChildAt(i).getTag();
            Transfers.Now n = (Boolean) v[0] ? Transfers.toWatch() : Transfers.fromWatch();
            if (n == null) continue;                                       // ended just now: gone on the next tick
            ((TextView) v[1]).setText(Transfers.title(this, n));
            ProgressBar p = (ProgressBar) v[2]; p.setIndeterminate(n.total <= 0); p.setProgress(n.percent());
            ((TextView) v[3]).setText(Transfers.detail(this, n));
        }
    }

    /** Faces, health, photos and the rest do nothing before a watch is set up: hidden until then, so setup stands alone. */
    private void renderRows() {
        boolean show = watchAssociation() != null || WatchService.connectedAddress() != null || WatchStore.hasRemembered(this)
            || getSharedPreferences("ui", MODE_PRIVATE).getBoolean(ALL_ROWS, false);
        rowsBox.setVisibility(show ? View.VISIBLE : View.GONE);
        rowsLater.setVisibility(show ? View.GONE : View.VISIBLE);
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
        String title, detail = null; int color = Ui.NEUTRAL; boolean needsLibrary = false, bluetoothOff = false, away = false, tryingNow = false;
        if (ai == null && addr == null) {
            title = getString(R.string.status_no_watch);
            detail = getString(R.string.status_no_watch_detail);
        } else if (addr == null && bluetoothOff()) {
            title = getString(R.string.status_bluetooth_off);
            detail = getString(R.string.status_bluetooth_off_detail);
            color = Ui.WARN; bluetoothOff = true;
        } else if (WatchService.needsLibrary() && !SamsungWsm.SUPPORTED) {   // a WSM v1 watch on the Play build
            title = getString(R.string.status_needs_library, nameStart);
            detail = getString(R.string.status_needs_library_play);
            color = Ui.BAD;
        } else if (WatchService.needsLibrary() && !SamsungWsm.available(this)) {
            title = getString(R.string.status_needs_library, nameStart);
            detail = getString(R.string.status_needs_library_detail);
            color = Ui.BAD; needsLibrary = true;
        } else if (addr != null && hm != null && hm.canOfferSetup()) {          // a new or reset watch: set up only on the user's tap
            title = getString(R.string.status_reset_watch, nameStart);
            detail = getString(R.string.status_reset_watch_detail);
            color = Ui.WARN;
        } else if (hm != null && hm.stopReason != null) {
            title = getString(R.string.status_stopped, name); detail = hm.stopReason; color = Ui.BAD;
        } else if (addr != null && hm != null && (hm.oobe || hm.setupMode) && hm.state != HostManagerSession.State.OOBE_DONE) {
            title = getString(hm.state == HostManagerSession.State.OOBE_WAIT_USER ? R.string.status_new_watch_ready : R.string.status_new_watch_setting_up);
            color = Ui.WARN;
        } else if (addr != null && hm != null && hm.connected()) {
            title = getString(R.string.status_connected, name); color = Ui.OK;
            // The model only when the title doesn't already say it (the watch's name usually starts with it).
            boolean modelInName = hm.watchModel != null && name.startsWith(hm.watchModel);
            if (hm.watchModel != null && !modelInName) detail = hm.watchSw != null ? getString(R.string.status_model_software, hm.watchModel, hm.watchSw) : hm.watchModel;
            else if (hm.watchSw != null) detail = getString(R.string.status_software, hm.watchSw);
            String more = watchState(hm);
            if (!more.isEmpty()) detail = detail == null ? more : detail + "\n" + more;
            askDeviceInfo(hm);
        } else if (addr != null) {
            title = getString(R.string.status_connecting, name); color = Ui.WARN;
        } else {
            title = getString(R.string.status_not_connected, nameStart);
            tryingNow = WatchService.tryingNow();
            detail = getString(!tryingNow && WatchService.missed() ? R.string.status_missed
                : WatchService.trying() ? R.string.status_trying : R.string.status_not_connected_detail);
            away = true;
        }
        boolean canFind = addr != null && hm != null && hm.connected() && hm.state != HostManagerSession.State.OOBE_WAIT_USER;
        String key = title + "|" + detail + "|" + color + "|" + canFind + "|" + tryingNow;
        if (key.equals(statusCard.getTag())) return;                        // unchanged: don't rebuild (keeps buttons stable)
        statusCard.setTag(key); statusCard.removeAllViews();
        ((GradientDrawable) statusCard.getBackground()).setColor(color);
        TextView t = Ui.text(this, statusCard, title); t.setTextSize(19); t.setTypeface(null, Typeface.BOLD);
        if (detail != null) Ui.text(this, statusCard, detail);
        if (ai == null && addr == null) Ui.primaryButton(this, statusCard, getString(R.string.status_set_up_watch), v -> startSetup());
        if (bluetoothOff) Ui.primaryButton(this, statusCard, getString(R.string.status_bluetooth_turn_on), v -> turnBluetoothOn(REQ_BT_ON));
        if (away && !tryingNow) Ui.primaryButton(this, statusCard, getString(R.string.status_try_now), v -> { WatchService.tryNow(this); renderStatus(); });
        if (away) Ui.button(this, statusCard, getString(R.string.status_not_connected_help), v -> startActivity(new Intent(this, HelpActivity.class)));
        if (needsLibrary) Ui.primaryButton(this, statusCard, getString(R.string.status_add_library), v -> startActivity(SamsungWsm.libraryScreen(this)));
        if (addr != null && hm != null && hm.canOfferSetup())
            Ui.primaryButton(this, statusCard, getString(R.string.status_reset_watch_set_up), v -> confirmSetUpResetWatch(addr));
        if (hm != null && hm.state == HostManagerSession.State.OOBE_WAIT_USER)
            Ui.primaryButton(this, statusCard, getString(R.string.status_finish_setup), v -> confirmFinishSetup());
        if (canFind) {                                                      // urgent when needed: on the card, not in a list
            Button find = Ui.button(this, statusCard, getString(R.string.find_watch_title), v -> FindWatch.start(this));
            Drawable icon = getDrawable(R.drawable.ic_vibration);
            if (icon != null) { icon.setTintList(Ui.primary(this)); find.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null); }
            Ui.button(this, statusCard, getString(R.string.locate_button), v -> WatchLocator.start(this));
        }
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
        long synced = WatchActions.lastHealthSync(this);
        if (synced > 0 && Features.enabled(this, Features.HEALTH)) {
            int flags = DateUtils.isToday(synced) ? DateUtils.FORMAT_SHOW_TIME : DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH;
            lines.add(getString(R.string.status_health_synced, DateUtils.formatDateTime(this, synced, flags)));
        }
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
        List<Runnable> rows = new ArrayList<>();
        List<String> samsung = HelpActivity.samsungApps(this);               // before setup too: they'd take the watch's connection
        if (WatchService.needsLibrary()) samsung.remove("com.samsung.accessory");   // needed until its library is added
        String samsungKey = "samsung:" + String.join(",", samsung);
        if (!samsung.isEmpty() && !dismissed(samsungKey)) {
            List<String> names = new ArrayList<>();
            for (String p : samsung) names.add(HelpActivity.appName(this, p));
            rows.add(() -> tip(getString(R.string.check_samsung_apps, String.join(", ", names)), R.string.check_samsung_apps_action, samsungKey,
                v -> startActivity(new Intent(this, HelpActivity.class))));
        }
        if (watchAssociation() != null) addSetupRows(rows);                  // else the setup button comes first
        if (rows.isEmpty()) return;
        Ui.header(this, checklist, getString(R.string.check_header));
        for (Runnable r : rows) r.run();
    }
    private void addSetupRows(List<Runnable> rows) {
        // Only when the user chose Samsung's library (Developer options): the open-source WSM, the
        // default, needs none. A v1 watch that needs it says so on the status card instead.
        if (!Compat.wsmJava(this) && !SamsungWsm.available(this) && !WatchService.needsLibrary())
            rows.add(() -> item(R.string.check_needs_library, R.string.status_add_library,
                v -> startActivity(SamsungWsm.libraryScreen(this))));
        if (!notificationAccess()) rows.add(() -> {
            LinearLayout c = item(R.string.check_notifications, R.string.check_notifications_action, v -> requestNotificationAccess());
            Ui.note(this, c, getString(R.string.check_notifications_restricted));
            Ui.button(this, c, getString(R.string.help_open_app_info), v -> HelpActivity.openAppInfo(this, getPackageName()));
        });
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
        if (callAudioCard && !dismissed("call_audio"))
            rows.add(() -> tip(getString(R.string.check_call_audio), R.string.help_open_bluetooth, "call_audio",
                v -> HelpActivity.open(this, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))));
        int autostart = HelpActivity.hasAutostart(this) ? R.string.help_open_autostart : R.string.help_open_app_info;
        if (SelfStart.blocked(this))                                         // comes back if the phone does it again
            rows.add(() -> Ui.button(this, item(getString(R.string.check_self_start) + "\n\n" + getString(HelpActivity.makerText()), autostart,
                v -> HelpActivity.openAutostart(this)), getString(R.string.check_self_start_done), v -> { SelfStart.settled(this); renderChecklist(); }));
        else if (HelpActivity.makerStopsApps() && !dismissed("maker"))       // apps can't see these settings: shown until dismissed
            rows.add(() -> tip(getString(R.string.check_maker) + "\n\n" + getString(HelpActivity.makerText()), autostart, "maker",
                v -> HelpActivity.openAutostart(this)));
    }
    private LinearLayout item(int why, int action, View.OnClickListener l) { return item(getString(why), action, l); }
    private LinearLayout item(String why, int action, View.OnClickListener l) {
        LinearLayout c = Ui.card(this, checklist, Ui.WARN);
        Ui.text(this, c, why);
        Ui.primaryButton(this, c, getString(action), l);
        return c;
    }
    /** An item Watch Bridge can't tell is settled: "Don't show again" puts it away (Help keeps the text). */
    private void tip(String why, int action, String key, View.OnClickListener l) {
        Ui.button(this, item(why, action, l), getString(R.string.check_dismiss), v -> {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("dismissed_" + key, true).apply();
            renderChecklist();
        });
    }
    private boolean dismissed(String key) { return getSharedPreferences("ui", MODE_PRIVATE).getBoolean("dismissed_" + key, false); }

    /** Call audio normally connects a little after the watch does: the card shows once it has been missing for 30 s. */
    private long callAudioMissingSince;
    private boolean callAudioCard;
    private void watchCallAudio() {
        boolean missing = Features.enabled(this, "/system/callhandler") && Boolean.FALSE.equals(Diag.callAudio(this));
        long now = SystemClock.elapsedRealtime();
        if (!missing) callAudioMissingSince = 0;
        else if (callAudioMissingSince == 0) callAudioMissingSince = now;
        boolean show = missing && now - callAudioMissingSince >= 30_000;
        if (show != callAudioCard) { callAudioCard = show; renderChecklist(); }
    }

    private static boolean bluetoothOff() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        return a != null && !a.isEnabled();
    }
    /** Android's own "turn on Bluetooth?" dialog; without the permission it needs, the Bluetooth settings. */
    private void turnBluetoothOn(int req) {
        try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), req); }
        catch (RuntimeException e) { HelpActivity.open(this, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
    }

    private static final int REQ_BT = 11;
    private boolean newWatchFlow;

    /** Brand-new watch: explain, then find it in pairing mode (system dialog), associate, bond, connect in setup mode. */
    private void startNewWatch() {
        new AlertDialog.Builder(this).setTitle(R.string.new_watch_title)
            .setMessage(R.string.new_watch_message)
            .setPositiveButton(R.string.action_continue, (d, w) -> {
                newWatchFlow = true;
                associate(null);                                            // scan by name: finds a watch in pairing mode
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
            if (d.getBondState() != BluetoothDevice.BOND_BONDED && !d.createBond()) setupProblem(getString(R.string.pair_could_not_start));
        } catch (SecurityException e) { setupProblem(getString(R.string.setup_needs_nearby)); }
    }
    /** The connected watch doesn't know this phone (new, reset, or set up elsewhere): set it up in place (no new pairing). The next
     *  connection runs in setup mode, which checks the lock state again and waits for Finish. */
    private void confirmSetUpResetWatch(String addr) {
        new AlertDialog.Builder(this).setTitle(R.string.reset_watch_title)
            .setMessage(R.string.reset_watch_message)
            .setPositiveButton(R.string.action_continue, (d, w) -> {
                WatchStore.setNewWatch(this, addr);
                WatchService.reconnect();
                Ui.toast(this, getString(R.string.status_new_watch_setting_up));
            })
            .setNegativeButton(android.R.string.cancel, null).show();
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
     * permission (one prompt) -> Bluetooth on -> which watch: a paired one -> associate(address), or
     * one that isn't paired yet -> startNewWatch, which scans by name.
     */
    private void startSetup() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ Manifest.permission.BLUETOOTH_CONNECT }, REQ_BT); return;
        }
        if (bluetoothOff()) { turnBluetoothOn(REQ_BT_ON_SETUP); return; }     // the paired devices can't be read while it's off
        List<BluetoothDevice> watches = new ArrayList<>(), others = new ArrayList<>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        try { if (a != null) for (BluetoothDevice d : a.getBondedDevices()) (WatchDetector.isWatch(d) ? watches : others).add(d); }
        catch (SecurityException ignored) {}
        if (watches.isEmpty() && others.isEmpty()) { startNewWatch(); return; }
        List<String> labels = new ArrayList<>(); List<Runnable> picks = new ArrayList<>();
        for (BluetoothDevice d : watches) { labels.add(getString(R.string.setup_paired_watch, label(d, watches))); picks.add(() -> setUpPaired(d)); }
        labels.add(getString(R.string.setup_not_paired)); picks.add(this::startNewWatch);
        if (!others.isEmpty()) { labels.add(getString(R.string.setup_not_listed)); picks.add(() -> pickOther(others)); }
        new AlertDialog.Builder(this).setTitle(R.string.setup_which_watch)
            .setItems(labels.toArray(new String[0]), (dl, w) -> picks.get(w).run())
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    /** The paired devices that don't look like a watch, for one that WatchDetector doesn't recognise. */
    private void pickOther(List<BluetoothDevice> others) {
        String[] names = new String[others.size()];
        for (int i = 0; i < names.length; i++) names[i] = label(others.get(i), others);
        new AlertDialog.Builder(this).setTitle(R.string.setup_pick_device)
            .setItems(names, (dl, w) -> setUpPaired(others.get(w)))
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    private void setUpPaired(BluetoothDevice d) { newWatchFlow = false; associate(d.getAddress()); }
    /** The device's name; with its address when it has none or shares it with another in the list. */
    private String label(BluetoothDevice d, List<BluetoothDevice> list) {
        String n = safeName(d);
        if (n == null || n.isEmpty()) return d.getAddress();
        for (BluetoothDevice o : list) if (!o.equals(d) && n.equals(safeName(o))) return n + "  (" + d.getAddress() + ")";
        return n;
    }
    static final String[] HEALTH_PERMISSIONS = {
        "android.permission.health.WRITE_STEPS", "android.permission.health.WRITE_HEART_RATE",
        "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED", "android.permission.health.WRITE_EXERCISE",
        "android.permission.health.WRITE_SLEEP", "android.permission.health.WRITE_DISTANCE",
        "android.permission.health.WRITE_FLOORS_CLIMBED", "android.permission.health.WRITE_OXYGEN_SATURATION" };
    private static final int REQ_HEALTH = 13;
    /** From the "your watch needs your last period start" notice. */
    static final String EXTRA_CYCLE_ASK = "cycle_ask";
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra(EXTRA_CYCLE_ASK, false)) SettingsActivity.askPeriodStart(this, true);
    }
    /** "Log a period start…", only while cycle tracking is on (it is switched in Settings). */
    private void renderCycle() {
        cycleSlot.removeAllViews();
        if (CycleBridge.active(this))
            Ui.navRow(this, cycleSlot, R.drawable.ic_calendar_month, getString(R.string.main_cycle_log), getString(R.string.main_cycle_log_detail),
                v -> SettingsActivity.askPeriodStart(this, false));
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_HEALTH) {
            boolean any = false;
            for (int r : res) any |= r == PackageManager.PERMISSION_GRANTED;
            if (!any) {   // denied, or Android no longer shows the dialog: Health Connect's own settings
                try { startActivity(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")); }
                catch (Exception e) { Ui.toast(this, getString(R.string.check_health_unavailable)); }
            }
            renderChecklist();
            return;
        }
        if (req == REQ_BT) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startSetup();
            else setupProblem(getString(R.string.setup_needs_nearby));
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
        if (cdm == null) { Ui.problem(this, getString(R.string.setup_problem), getString(R.string.setup_no_companion), null); return; }
        BluetoothDeviceFilter.Builder f = new BluetoothDeviceFilter.Builder();
        if (addr != null) f.setAddress(addr);
        else f.setNamePattern(WatchDetector.NAME);
        AssociationRequest req = new AssociationRequest.Builder()
            .addDeviceFilter(f.build())
            .setSingleDevice(addr != null)
            .setDeviceProfile(AssociationRequest.DEVICE_PROFILE_WATCH)   // the watch role: call log, contacts, SMS, calendar, phone
            .build();
        cdm.associate(req, getMainExecutor(), new CompanionDeviceManager.Callback() {
            @Override public void onAssociationPending(IntentSender sender) {
                try { startIntentSenderForResult(sender, REQ_ASSOCIATE, null, 0, 0, 0); } catch (Exception e) { associationFailed(e.toString()); }
            }
            @Override public void onAssociationCreated(AssociationInfo info) { onAssociated(info); }
            @Override public void onFailure(CharSequence error) { associationFailed(String.valueOf(error)); }
        });
    }
    /** Android's reasons are fixed words for developers (CompanionDeviceManager.REASON_*): logged, and put plainly here. */
    private void associationFailed(String reason) {
        Log.w("MainActivity", "association: " + reason);
        if (reason.equals("canceled") || reason.equals("user_rejected")) return;   // the user's own choice
        setupProblem(getString(reason.equals("discovery_timeout") ? R.string.setup_not_found : R.string.setup_failed));
    }
    private void setupProblem(String text) { Ui.problem(this, getString(R.string.setup_problem), text, this::startSetup); }

    /** One association per watch, with presence observed; then connect and make sure notification access is on. */
    private void onAssociated(AssociationInfo info) {
        String mac = info.getDeviceMacAddress() == null ? null : info.getDeviceMacAddress().toString().toUpperCase(Locale.ROOT);
        WatchAssociations.removeOlder(this);                           // from setting up the same watch before
        WatchAssociations.observePresence(getSystemService(CompanionDeviceManager.class), info.getId(), mac);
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
        if (req == REQ_BT_ON_SETUP) { if (res == RESULT_OK) startSetup(); return; }
        if (req == REQ_SYNC_FOLDER && res == RESULT_OK && data != null && data.getData() != null) {
            MusicSync.choose(this, data.getData());
            Ui.setDetail(musicSyncRow, musicSyncDetail());
            Ui.toast(this, getString(R.string.music_sync_chosen));
            return;
        }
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
                                       
                                       Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS,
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

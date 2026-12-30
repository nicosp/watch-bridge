package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Host-manager connection sequence for an ALREADY SET-UP watch, mirroring the
 * plugin's ConnectionExchangeJSONReceiver (docs/services/hostmanager/HOSTMANAGER.md):
 *   P watch_info_req -> W watch_info_res (STOP if is_initialed_watch: watch was reset)
 *   P wearable_status_req(connect) -> W wearable_status_res (DeviceStatus XML)
 *   W host_status_req -> P host_status_res (secure, our DeviceStatus XML)
 *   W status_exchange_done -> [sync_required 1/2: apps_info + icons] -> P ready_for_restore_req
 *   W ready_for_restore_res = CONNECTED -> P time zone/date/12-24, initial-done bundle, sync_init_setting (secure)
 * plus the watch's normal-use requests. Samsung's "reset needed" prompt is skipped on purpose.
 * Every outgoing message passes {@link #guard}: messages that could reset, lock, unpair or
 * strip the watch are refused in code.
 */
public final class HostManagerSession {
    /** Never sent, whatever happens (HOSTMANAGER.md section 6). */
    public static final Set<String> FORBIDDEN = new HashSet<>(Arrays.asList(
        "mgr_factory_reset_device_req", "mgr_reset_device_req", "mgr_reactivationlock_set_req", "mgr_reactivationlock_unlock_req",
        "mgr_lock_device_req", "mgr_lockRandom_req", "samsung_account_logout", "mgr_3g_connection_setting_req",
        "mgr_samsung_account_login_req", "mgr_generic_apps_token_deliver_req", "mgr_gear_authcode_req",
        "mgr_setupwizard_eula_finished_req", "mgr_eula_screen_launched_req", "mgr_restore_start", "mgr_fmm_set_config_req",
        "mgr_esim2ModifyProfile_req", "mgr_esim2ActivateProfile_req", "mgr_esim2ProfileDownload_req",
        "mgr_wearable_auto_pairing_req", "mgr_silent_disconnect_req", "mgr_wapps_uninstall_req"));
    static final String[] FORBIDDEN_PREFIXES = { "bnr_", "mgr_general_bnr", "mgr_reactivationlock", "mgr_esim2" };

    /** Phone facts the session needs (supplied by the app). */
    public interface Host {
        String phoneBtMac(); String phoneBtName(); String model(); String release(); String display(); int sdk(); String resolution();
        String manufacturer(); String locale(); TimeZone zone(); boolean is24h(); String dateFormat(); int autoTime();
        int batteryPercent(); int dataNetwork(); long[] ntp(); String hmVersion();
        /** A phone app's versionCode, or -1 if it isn't installed (mgr_validate_hostpackage_req). */
        int packageVersion(String pkg);
        /** Smart relay ("open on phone" by picking the phone up, docs/services/CONTEXT.md): offered, and turned on. */
        default boolean smartRelaySupported() { return false; }
        default boolean smartRelayOn() { return false; }
        /** The watch's Store asked to show a store page on the phone (mgr_install_host_app_req): link is
         *  storeLink's answer, null when there is nothing the phone could open. */
        default void openStore(String link) {}
        /** A notification switch the phone keeps (NOTI_SCREEN_ON, NOTI_DETAILS, NOTI_ONLY_WORN), or null when the user
         *  hasn't chosen one: then nothing is sent and the watch keeps its own. */
        default Boolean notiPref(String key) { return null; }
        /** The watch asked the phone to open one of its pages (mgr_show_on_device_req; SHOW_* below): true when the phone
         *  opened it, or offered it as a notification to tap. Unknown pages: false. */
        default boolean showOnPhone(String page) { return false; }
    }
    /** Pages the Watch3 asks the phone to open (mgr_show_on_device_req "data"): its quick replies and call-decline
     *  messages, text-to-speech, and from its Reset screen, backup. Samsung's plugin also knows esim2activation_settings
     *  and updategm_setting, which have no counterpart here. */
    public static final String SHOW_QUICK_REPLIES = "texttemplate_setting", SHOW_CALL_DECLINES = "callrejection_setting",
        SHOW_TTS = "tts_setting", SHOW_BACKUP = "BACKUP_DATA_MENU_PAGE";
    private String lastShowPage; private long lastShowMs;
    /** Notification switches the watch never reports, so the phone keeps them and sends them on connect, as Samsung
     *  (NotificationSettingsManager; HOSTMANAGER.md §5.3): turn the screen on, show details on wrist-up, only while worn. */
    public static final String NOTI_SCREEN_ON = "noti_screen_on", NOTI_DETAILS = "noti_details", NOTI_ONLY_WORN = "noti_only_worn";
    /** Notifications to the watch at all (mgr_noti_onoff, both ways), and power saving (mgr_ups_mode): null until known. */
    public volatile Boolean notificationsOn, powerSaving;
    /** True from a power-saving request until the watch says it has switched (the watch refuses another meanwhile). */
    public volatile boolean powerSavingChanging;
    /** One outgoing message. */
    public static final class Out { public final String json; public final boolean secure;
        Out(String j, boolean s) { json = j; secure = s; } @Override public String toString() { return (secure ? "[secure] " : "") + json; } }

    public enum State { IDLE, WAIT_WATCH_INFO, WAIT_STATUS_EXCHANGE, WAIT_APPS, WAIT_READY, CONNECTED, STOPPED_RESET, STOPPED_STANDALONE,
        // first-time setup of a factory-fresh watch (OOBE.md §7), only when the user chose it for this watch
        OOBE_EXCHANGE, OOBE_WAIT_USER, OOBE_FINISHING, OOBE_DONE, STOPPED_LOCKED }
    public State state = State.IDLE;
    public final String watchMac; public int syncRequired = -1; public String watchStatusXml, watchModel, watchSw, stopReason;
    public final Map<String, String> features = new HashMap<>(); public JSONObject watchSettings; boolean readySent;
    /** The watch's Tizen version ("android_version" in mgr_watch_info_res) and its DeviceStatus devicePlatformVersion. */
    public String tizenVersion, platformVersion;
    /** Per-app features from the watch's DeviceStatus: id (e.g. "Messaging/ProtocolVer") -> value. */
    public final Map<String, String> appFeatures = new HashMap<>();
    private Object reactivationLock;
    private final Host host;

    /**
     * Experimental: installing a package file the user already has (docs/services/INSTALL.md).
     * The phone asks (installRequest), the watch asks for the file (sendFile: send it over SAFT on the
     * host manager's own agent), installs it and reports (finished). Callbacks run on the router
     * thread: return quickly.
     */
    public interface Installs {
        void sendFile(String reqId);
        /** errorCode: the watch's own code ("" if none); packageName/watchFace as the watch reports them. */
        void finished(String reqId, boolean ok, int returnCode, String errorCode, String packageName, boolean watchFace);
    }
    public volatile Installs installs;
    /** The watch's faces (WatchFaces); facesChanged runs (router thread) whenever they change. */
    public final WatchFaces faces = new WatchFaces();
    public volatile Runnable facesChanged;
    /** Runs (router thread) when the watch answers a removeFace: the package, and whether it was removed. */
    public volatile BiConsumer<String, Boolean> faceRemoved;
    private final Set<String> pendingRemovals = new HashSet<>();
    /** Runs (router thread) when the watch reports its order after a setFaceOrder: whether it is the one sent. */
    public volatile Consumer<Boolean> orderAnswered;
    private void facesChanged() { Runnable r = facesChanged; if (r != null) r.run(); }

    /** The watch's app and tile order (WatchApps); appsChanged runs (router thread) whenever either changes. */
    public final WatchApps apps = new WatchApps();
    public volatile Runnable appsChanged;
    /** Runs (router thread) when the watch reports its order after a setAppOrder / setTileOrder: tiles?, whether it took. */
    public volatile BiConsumer<Boolean, Boolean> appsOrderAnswered;
    private List<String> expectedTiles; private int tileAsks; private long tilesSentAt = -1;   // setTiles: tiles added or removed, not reported yet
    private void appsChanged() { Runnable r = appsChanged; if (r != null) r.run(); }

    /** The watch's battery, storage and memory (mgr_about_gear_battery_storage_ram_info_res). */
    public static final class DeviceInfo {
        /** battery: percent (-1 unknown); remainingMinutes: the watch's estimate, -1 or 0 while it is still learning. */
        public final int battery, remainingMinutes; public final boolean charging;
        /** Bytes; -1 when missing. */
        public final long storageTotal, storageUsed, storageFree;
        DeviceInfo(JSONObject o) {
            battery = num(o.opt("battery_level"), -1); charging = num(o.opt("battery_charge"), 0) == 1;   // Samsung: 1 = charging
            remainingMinutes = num(o.opt("remaining_time"), -1);
            storageTotal = lnum(o.opt("storage_total")); storageUsed = lnum(o.opt("storage_used")); storageFree = lnum(o.opt("storage_remain"));
        }
        private static int num(Object v, int dflt) { long l = lnum(v); return l == -1 ? dflt : (int) l; }
        private static long lnum(Object v) { try { return v == null ? -1 : Long.parseLong(String.valueOf(v).trim()); } catch (NumberFormatException e) { return -1; } }
    }
    /** Null until the watch reports; it does when asked ({@link #requestDeviceInfo}) and sometimes by itself. */
    public volatile DeviceInfo deviceInfo;
    /** mgr_gear_wear_onoff_req "value": null until reported. Samsung reads -1 as 0 ("unknown") and 0 or 1 as worn. */
    public volatile Integer wearValue;
    /** True on the wrist, false off it, null unknown (not reported, or 0). */
    public Boolean worn() { Integer v = wearValue; return v == null || v == 0 ? null : v == 1; }
    /** The watch's quick replies and call-decline messages, in its order (mgr_text_template_update_req); null until it sends them.
     *  Its built-in ones are ids such as WDS_IME_MBODY_YES_M_TEMPLATE_ABB, which the watch shows in its own language. */
    public volatile List<String> quickReplies, callDeclines;
    /** Samsung's limits (SAQuickMessageListActivity, SAQuickMessageEditActivity): 30 replies, 6 call-decline messages, 30 characters each. */
    public static final int MAX_QUICK_REPLIES = 30, MAX_CALL_DECLINES = 6, MAX_TEMPLATE_CHARS = 30;
    /** Runs (router thread) when the battery, storage, worn state or quick replies change. */
    public volatile Runnable statusChanged;
    private void statusChanged() { Runnable r = statusChanged; if (r != null) r.run(); }
    private final Set<String> pendingInstalls = Collections.synchronizedSet(new HashSet<>());
    /** from_where: 1 = Galaxy Store (also Samsung's own install-from-file path), 2 = another source. */
    public static final int FROM_STORE = 1, FROM_OTHER = 2;

    public HostManagerSession(String watchMac, Host host) { this(watchMac, host, false, false); }
    /**
     * setupMode: the user explicitly chose "Set up a new watch" for this watch. Only then may a watch that
     * reports factory state (is_initialed_watch) be set up; everything else behaves as normal mode.
     * allowUnknownLock: proceed when the watch doesn't report its Reactivation Lock state (default: refuse).
     */
    public HostManagerSession(String watchMac, Host host, boolean setupMode, boolean allowUnknownLock) {
        this.watchMac = watchMac; this.host = host; this.setupMode = setupMode; this.allowUnknownLock = allowUnknownLock;
    }
    public final boolean setupMode, allowUnknownLock;
    /** True while this connection is running a first-time setup. */
    public boolean oobe;
    private boolean finishSent;
    /** One-shot releases of normally forbidden ids, created only by {@link #oobeFinish}; consumed by {@link #checkOutgoing}. */
    private final List<String> released = new ArrayList<>();
    /** Second line of defence at the send point: the static guard, except an id this session released once. */
    public synchronized void checkOutgoing(String msgId) {
        if (msgId != null && released.remove(msgId)) return;
        guard(msgId);
    }

    /** Throws if the message must never go to the watch. */
    public static void guard(String msgId) {
        String m = msgId == null ? "" : msgId.toLowerCase(Locale.ROOT);
        if (FORBIDDEN.contains(m)) throw new SecurityException("refusing to send dangerous host-manager message " + msgId);
        for (String p : FORBIDDEN_PREFIXES) if (m.startsWith(p)) throw new SecurityException("refusing to send dangerous host-manager message " + msgId);
    }

    // ------------------------------------------------------------ outgoing builders
    private Out msg(boolean secure, String msgId, Object... kv) {
        guard(msgId);
        try {
            JSONObject o = new JSONObject().put("msgId", msgId).put("deviceid", watchMac);
            for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) o.put((String) kv[i], kv[i + 1]);
            return new Out(o.toString(), secure);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** The SAP link to the host manager is up: the phone speaks first. */
    public List<Out> onConnected() {
        state = State.WAIT_WATCH_INFO; readySent = false;
        return List.of(msg(false, "mgr_watch_info_req", "btMac", host.phoneBtMac(), "hmVer", host.hmVersion(), "dp_lastapp", 1,
                "locale", host.locale(), "fbe_mode", "disable", "watchResourceTransferDone", false));
    }

    /** Handles one message from the watch: reads o, adds what to send back to out. */
    private interface Handler { void handle(HostManagerSession s, JSONObject o, List<Out> out); }
    /** What to do with each message, by its exact msgId: many ids start alike and mean different things. */
    private static final Map<String, Handler> HANDLERS = new HashMap<>();
    private static void on(String msgId, Handler h) {
        if (HANDLERS.put(msgId, h) != null) throw new IllegalStateException("two handlers for " + msgId);
    }
    /** Known messages with nothing to do and no answer (acks). */
    private static void ack(String... msgIds) { for (String id : msgIds) on(id, (s, o, out) -> {}); }
    static {
        on("mgr_watch_info_res", HostManagerSession::onWatchInfoRes);
        on("mgr_first_connection_res", HostManagerSession::onFirstConnectionRes);
        on("mgr_wearable_status_res", HostManagerSession::onWearableStatusRes);
        on("mgr_host_status_req", HostManagerSession::onHostStatusReq);
        on("mgr_status_exchange_done", HostManagerSession::onStatusExchangeDone);
        on("mgr_apps_info_res", HostManagerSession::onAppsInfoRes);
        on("mgr_apps_icon_res", HostManagerSession::onAppsIconRes);
        on("mgr_wearable_ready_for_restore_res", HostManagerSession::onWearableReadyForRestoreRes);
        on("mgr_sync_init_setting_res", HostManagerSession::onSyncInitSettingRes);
        on("mgr_setupwizard_eula_finished_res", HostManagerSession::onSetupwizardEulaFinishedRes);
        ack("mgr_app_user_agreement_res", "mgr_gear_package_status_update_res");
        // ---- watch requests during normal use
        on("mgr_validate_hostpackage_req", HostManagerSession::onValidateHostpackageReq);
        on("mgr_install_host_app_req", HostManagerSession::onInstallHostAppReq);
        on("mgr_systemtime_req", HostManagerSession::onSystemtimeReq);
        on("mgr_time_req", HostManagerSession::onTimeReq);
        on("mgr_auto_sync_date_time", HostManagerSession::onAutoSyncDateTime);
        on("mgr_host_battery_level_req", HostManagerSession::onHostBatteryLevelReq);
        on("mgr_datanetwork_req", HostManagerSession::onDatanetworkReq);
        on("mgr_datanetwork_monitor_req", HostManagerSession::onDatanetworkMonitorReq);
        on("mgr_app_user_agreement_req", HostManagerSession::onAppUserAgreementReq);
        on("mgr_noti_indicator_req", HostManagerSession::onNotiIndicatorReq);
        // acks only the Gear S / Galaxy Watch / Watch Active plugins send (newer watches don't ask)
        on("mgr_noti_onoff_req", HostManagerSession::onNotiOnoffReq);
        on("mgr_ups_mode_res", HostManagerSession::onUpsModeRes);
        on("mgr_ups_mode_ind", HostManagerSession::onUpsModeInd);
        ack("mgr_noti_screen_onoff_res", "mgr_noti_detail_gesture_res", "mgr_show_noti_while_wearing_gear_res");
        // ---- photos for the photo faces (WatchGallery), both ways
        on("mgr_watch_gallery_add_req", HostManagerSession::onWatchGalleryAddReq);
        on("mgr_watch_gallery_del_req", HostManagerSession::onWatchGalleryDelReq);
        on("mgr_watch_gallery_add_res", HostManagerSession::onWatchGalleryRes);
        on("mgr_watch_gallery_del_res", HostManagerSession::onWatchGalleryRes);
        on("mgr_setting_mobile_network_state_req", HostManagerSession::onSettingMobileNetworkStateReq);
        // list requests from the watch: Samsung answers success once it has stored the list
        on("mgr_wapps_list_req", HostManagerSession::onWappsListReq);
        on("mgr_update_checklist_ind", HostManagerSession::onUpdateChecklistInd);
        on("mgr_wapps_uninstall_req", HostManagerSession::onWappsUninstallReq);
        on("mgr_application_launch_res", HostManagerSession::onApplicationLaunchRes);
        on("mgr_font_list_req", HostManagerSession::onFontListReq);
        on("mgr_tts_list_req", HostManagerSession::onTtsListReq);
        on("mgr_get_app_icon_res", HostManagerSession::onGetAppIconRes);
        on("mgr_packageSize_res", HostManagerSession::onPackageSizeRes);
        on("mgr_setting_apps_order_type_req", HostManagerSession::onSettingAppsOrderTypeReq);
        on("mgr_setting_apps_order_type_res", HostManagerSession::onSettingAppsOrderTypeRes);
        on("mgr_clocks_list_req", HostManagerSession::onClocksListReq);
        on("mgr_clockslist_res", HostManagerSession::onClockslistRes);
        on("mgr_clocks_order_res", HostManagerSession::onClocksOrderRes);
        on("mgr_apps_order_res", HostManagerSession::onAppsOrderRes);
        on("mgr_widgets_order_res", HostManagerSession::onWidgetsOrderRes);
        on("mgr_watchface_modify_res", HostManagerSession::onWatchfaceModifyRes);
        on("mgr_watchface_modify_req", HostManagerSession::onWatchfaceModifyReq);
        on("mgr_watchface_icon_update_req", HostManagerSession::onWatchfaceIconUpdateReq);
        on("mgr_clock_set_idle_res", HostManagerSession::onClockSetIdleRes);
        on("mgr_clock_set_widget_req", HostManagerSession::onClockSetWidgetReq);
        on("mgr_about_gear_battery_storage_ram_info_res", HostManagerSession::onAboutGearBatteryStorageRamInfoRes);
        on("mgr_gear_wear_onoff_req", HostManagerSession::onGearWearOnoffReq);
        on("mgr_text_template_update_req", HostManagerSession::onTextTemplateUpdateReq);
        on("mgr_wapps_uninstall_res", HostManagerSession::onWappsUninstallRes);
        on("mgr_update_appinfo_after_sync_locale_req", HostManagerSession::onUpdateAppinfoAfterSyncLocaleReq);
        on("mgr_wapps_install_data_req", HostManagerSession::onWappsInstallDataReq);
        on("mgr_wapps_install_res", HostManagerSession::onWappsInstallRes);
        on("mgr_account_info_req", HostManagerSession::onAccountInfoReq);
        on("mgr_FeatureChange_req", HostManagerSession::onFeatureChangeReq);
        on("mgr_app_message_delivery_req", HostManagerSession::onAppMessageDeliveryReq);
        on("mgr_wearable_dumpfile_res", HostManagerSession::onWearableDumpfileRes);
        on("mgr_show_on_device_req", HostManagerSession::onShowOnDeviceReq);
        ack("mgr-smartrelay-res");   // the watch's ack of mgr-smartrelay-req
        ack("mgr_gps_changed_res", "mgr_wps_changed_res");   // acks of the location switches
    }

    /** A message from the watch (already un-framed JSON). Returns what to send back. */
    public List<Out> onMessage(String json) {
        List<Out> out = new ArrayList<>();
        JSONObject o; try { o = new JSONObject(json); } catch (Exception e) { return out; }
        String id = o.optString("msgId", "");
        String late = requests.received(id, System.currentTimeMillis());
        if (late != null) { Consumer<String> n = requestNote; if (n != null) n.accept(late); }
        if (state == State.STOPPED_RESET || state == State.STOPPED_LOCKED || state == State.STOPPED_STANDALONE) return out;     // say nothing to a reset / locked / standalone watch
        Handler h = HANDLERS.get(id);
        if (h != null) h.handle(this, o, out); else onOther(o, out);
        return out;
    }

    private void onWatchInfoRes(JSONObject o, List<Out> out) {
        watchModel = o.optString("model_name", null); watchSw = o.optString("software_version", null);
        syncRequired = o.optInt("sync_required", -1);
        tizenVersion = o.optString("android_version", null);
        faces.setCurrent(o.optString("watchface", null));
        reactivationLock = o.opt("isReactivationlocked");
        if (o.optInt("standalone_mode", 0) == 1) {                // LTE watch in standalone mode: Samsung asks the user to switch it
            state = State.STOPPED_STANDALONE;                     // (no status request; HandleWatchInformation)
            stopReason = "the watch is in standalone mode. Switch it back to phone mode on the watch, then reconnect.";
            return;
        }
        if (o.optBoolean("is_initialed_watch", false)) {
            if (!resetWatch(out)) return;
            out.add(msg(false, "mgr_wearable_status_req", "type", "connect", "timestamp", statusToken()));
            return;
        }
        state = State.WAIT_STATUS_EXCHANGE;
        out.add(msg(false, "mgr_wearable_status_req", "type", "connect", "timestamp", statusToken()));
    }
    private void onFirstConnectionRes(JSONObject o, List<Out> out) { // older watches' "I was reset" flag (OOBE.md §7); not in the Watch3's firmware (U-O8)
        if (!o.optBoolean("data", false) || oobe) return;
        if (state == State.WAIT_STATUS_EXCHANGE && setupMode) resetWatch(out);   // same checks as is_initialed_watch
        else if (!setupMode) resetWatch(out);
        else { state = State.STOPPED_RESET; stopReason = "the watch reported it was reset after the connection was set up: reconnect to set it up"; }
    }
    private void onWearableStatusRes(JSONObject o, List<Out> out) {
        watchStatusXml = o.optString("data", null); parseFeatures(watchStatusXml);
    }
    private void onHostStatusReq(JSONObject o, List<Out> out) {
        out.add(msg(true, "mgr_host_status_res", "data", hostStatusXml(), "type", o.optString("type", "connect"), "preinstalled", "true"));
    }
    private void onStatusExchangeDone(JSONObject o, List<Out> out) {
        String r = o.optString("result", ""); if (!r.isEmpty() && !"connect".equals(r)) return;
        if (oobe) { out.add(ready()); state = State.OOBE_EXCHANGE; return; }   // OOBE: ready_for_restore first, whatever sync_required
        // Samsung's phone would prompt "reset your watch" here because it has no saved data: skipped on purpose.
        if (syncRequired == 1 || syncRequired == 2) { state = State.WAIT_APPS; out.add(msg(false, "mgr_apps_info_req", "locale", host.locale())); }
        else out.add(ready());
    }
    private void onAppsInfoRes(JSONObject o, List<Out> out) {
        if (faces.setList(o.optString("clocklist", null)) > 0) facesChanged();
        if (keepFaceFiles(o)) facesChanged();
        apps.setNames(o.optString("wapplist", null), o.optString("widgetlist", null)); appsChanged();
        // All icons come in one large message that holds up the link for up to a minute on a Watch3:
        // after connecting, an app-list refresh that has icons asks only for the missing ones.
        boolean skipIcons = appsRefresh && (readySent || initialSent) && !apps.icons().isEmpty();
        sizesAfterIcons = appsRefresh && !skipIcons;
        appsRefresh = false;
        if (skipIcons) { out.addAll(missingIconRequests()); out.addAll(sizeRequests(true)); }
        else out.add(msg(false, "mgr_apps_icon_req", "sync", "all"));
        // sync_required 2 (after a watch update): Samsung runs "initial done" right away, without
        // waiting for the icons (HandleAppsInfoList); 1 waits for mgr_apps_icon_res.
        if (!oobe && syncRequired == 2 && !readySent && !initialSent) out.addAll(initialDone());
        out.add(msg(false, "mgr_clocks_order_req"));
    }
    private void onAppsIconRes(JSONObject o, List<Out> out) {
        List<String> names = strings(o.optJSONArray("imagenamearray")), data = strings(o.optJSONArray("imagedataarray"));
        if (faces.addIcons(names, data) > 0) facesChanged();
        if (apps.addIcons(names, data) > 0) appsChanged();
        if (oobe) { if (!initialSent) out.addAll(initialDone()); } else if (!readySent && !initialSent) out.addAll(initialDone());
        out.addAll(missingIconRequests());                       // the watch leaves out what isn't preinstalled
        if (sizesAfterIcons) { sizesAfterIcons = false; out.addAll(sizeRequests(true)); }
    }
    /** A phone app with a watch part (CompanionApps); minVersion: the oldest watch app it works with. */
    public static final class PhoneApp {
        public final String name, packageName, version, minVersion; public final boolean preloaded;
        public PhoneApp(String name, String packageName, String version, String minVersion, boolean preloaded) {
            this.name = name; this.packageName = packageName; this.version = version;
            this.minVersion = minVersion == null || minVersion.isEmpty() || "none".equals(minVersion) ? "0.0.1" : minVersion; this.preloaded = preloaded;
        }
    }
    /** Runs (router thread) once the watch is connected and takes phoneApps. */
    public volatile Runnable phoneAppsWanted;
    /**
     * Tells the watch which phone apps with a watch part are installed, and which are gone since the
     * last time (mgr_gear_package_status_update_req, PMJSONSender.sendCompanionAppInfoToWearable). It keeps
     * them for its apps to look up. A watch with support.companionapplist.syncall takes them all in
     * one message, an older one each by itself.
     */
    public synchronized List<Out> phoneApps(List<PhoneApp> installed, Collection<String> removed) {
        List<Out> out = new ArrayList<>();
        if (!isUp() || installed.isEmpty() && removed.isEmpty()) return out;
        List<String[]> rows = new ArrayList<>();
        for (PhoneApp a : installed) rows.add(new String[]{ a.name, a.packageName, a.version, a.minVersion, "installed", String.valueOf(a.preloaded) });
        for (String p : removed) rows.add(new String[]{ "", p, "", "", "removed", "false" });
        String[] keys = { "name", "packagename", "version", "minVer", "status", "preloaded" };
        if (!"true".equalsIgnoreCase(features.get("support.companionapplist.syncall"))) {
            for (String[] r : rows) out.add(msg(false, "mgr_gear_package_status_update_req", keys[0], r[0], keys[1], r[1], keys[2], r[2], keys[3], r[3], keys[4], r[4], keys[5], Boolean.valueOf(r[5])));
            return out;
        }
        Object[] kv = new Object[2 + 2 * keys.length]; kv[0] = "type"; kv[1] = "sync";
        for (int k = 0; k < keys.length; k++) {
            JSONArray col = new JSONArray(); for (String[] r : rows) col.put(r[k]);
            kv[2 + 2 * k] = keys[k]; kv[3 + 2 * k] = col;
        }
        out.add(msg(false, "mgr_gear_package_status_update_req", kv));
        return out;
    }
    private boolean sizesAfterIcons;                              // a refresh that had to ask for all icons first
    private final Deque<String> sizesToAsk = new ArrayDeque<>();
    /**
     * Asks how much space each listed app takes (mgr_packageSize_req, as Samsung's battery and storage
     * code), one app at a time: the next once the watch has answered. all: also those already known.
     * appsChanged runs when the last one is in.
     */
    public synchronized List<Out> sizeRequests(boolean all) {
        sizesToAsk.clear();
        if (!isUp()) return new ArrayList<>();
        for (WatchApps.Info i : apps.shown()) if (all || apps.size(i.packageName) < 0) sizesToAsk.add(i.packageName);
        return nextSize();
    }
    private List<Out> nextSize() {
        String pkg = sizesToAsk.peek();
        return pkg == null ? new ArrayList<>() : List.of(msg(false, "mgr_packageSize_req", "package_name", pkg));
    }
    private void onPackageSizeRes(JSONObject o, List<Out> out) {   // package_size: bytes as text, data and cache included
        String pkg = o.optString("package_name", "");
        apps.setSize(pkg, o.optString("package_size", ""));
        if (!pkg.equals(sizesToAsk.peek())) return;
        sizesToAsk.poll();
        if (sizesToAsk.isEmpty()) appsChanged(); else out.addAll(nextSize());
    }

    /** The watch's app screen shows the last used apps first instead of the user's order; null until the watch says. */
    public volatile Boolean sortByRecents;
    private Boolean sortAsked;
    /** Runs (router thread) with the watch's answer to setSortByRecents. */
    public volatile Consumer<Boolean> sortAnswered;
    /** Switches the order of the watch's app screen; nothing when it is already so (the watch would then
     *  not report the next change made on it: w-manager-service, _wms_event_handler_cb_vconf_apps_order_sort_type). */
    public synchronized List<Out> setSortByRecents(boolean on) {
        if (!isUp() || sortByRecents == null || sortByRecents == on) return new ArrayList<>();
        sortAsked = on;
        return List.of(msg(false, "mgr_setting_apps_order_type_req", "isSortByRecentsEnabled", on));
    }
    private void onSettingAppsOrderTypeReq(JSONObject o, List<Out> out) { // changed on the watch (no answer: as Samsung)
        if (o.has("isSortByRecentsEnabled")) { sortByRecents = truthy(o.opt("isSortByRecentsEnabled")); appsChanged(); }
    }
    private void onSettingAppsOrderTypeRes(JSONObject o, List<Out> out) {
        Boolean asked = sortAsked; sortAsked = null; if (asked == null) return;
        boolean ok = "success".equalsIgnoreCase(o.optString("result"));
        if (ok) sortByRecents = asked;
        appsChanged();
        Consumer<Boolean> l = sortAnswered; if (l != null) l.accept(ok);
    }
    private void onGetAppIconRes(JSONObject o, List<Out> out) {   // one icon (missingIconRequests); result "failure" has no iconData
        String pkg = o.optString("packageName", ""), data = o.optString("iconData", "");
        if (faceIcon(pkg, data)) facesChanged();
        if (apps.setIcon(pkg, data)) appsChanged();
    }
    private final Set<String> iconsAsked = new HashSet<>();        // packages asked for by themselves on this connection
    /**
     * Asks for the icon of each listed app and face that has none, one small message each. The answer
     * to sync "all" holds only preinstalled apps' and faces' icons (w-manager-service,
     * handle_mgr_apps_icon_req), so the others never come with it. Each is asked for once per
     * connection: the watch may have none. Nothing while no icons are known at all: "all" is for that.
     */
    public synchronized List<Out> missingIconRequests() {
        List<Out> out = new ArrayList<>();
        if (!isUp()) return out;
        if (!apps.icons().isEmpty())
            for (WatchApps.Info i : apps.withoutIcon())
                if (iconsAsked.add(i.packageName)) out.add(msg(false, "mgr_get_app_icon_req", "packageName", i.packageName, "className", i.className));
        if (!faces.icons().isEmpty())
            for (WatchFaces.Face f : faces.list())
                if (f.imageFile != null && f.className != null && !f.className.isEmpty() && faces.icon(f) == null && iconsAsked.add(f.packageName))
                    out.add(msg(false, "mgr_get_app_icon_req", "packageName", f.packageName, "className", f.className, "clock_type", f.type));
        return out;
    }
    private void onWearableReadyForRestoreRes(JSONObject o, List<Out> out) {
        if (oobe) {                                               // then apps/icons (sync 1/2) or straight to initial settings
            out.addAll(timeSync());
            if (syncRequired == 1 || syncRequired == 2) out.add(msg(false, "mgr_apps_info_req", "locale", host.locale()));
            else out.addAll(initialDone());
            return;
        }
        state = State.CONNECTED;
        out.addAll(timeSync()); out.addAll(initialDone()); out.add(smartRelay());
        for (String k : List.of(NOTI_SCREEN_ON, NOTI_DETAILS, NOTI_ONLY_WORN)) { Boolean v = host.notiPref(k); if (v != null) out.add(notiPrefMessage(k, v)); }
        if (syncDnd) out.add(settingsRequest());                 // Do Not Disturb sync needs the watch's state
        Runnable w = phoneAppsWanted; if (w != null) w.run();
    }
    private void onSyncInitSettingRes(JSONObject o, List<Out> out) {
        watchSettings = o;
        if (o.has("noti_onoff")) notificationsOn = truthy(o.opt("noti_onoff"));
        if (o.has("isSortByRecentsEnabled")) sortByRecents = truthy(o.opt("isSortByRecentsEnabled"));
        if (o.has("ups_status")) powerSaving = DeviceCare.lng(o.opt("ups_status")) > 0;   // Samsung: status > 0 is on
        if (oobe) { if (state == State.OOBE_EXCHANGE) state = State.OOBE_WAIT_USER; return; }   // data exchange done: the user confirms
        if (!readySent) out.add(ready());
    }
    private void onSetupwizardEulaFinishedRes(JSONObject o, List<Out> out) {
        if (oobe) { state = State.OOBE_DONE; oobe = false; }      // the watch left setup mode
    }
    private void onValidateHostpackageReq(JSONObject o, List<Out> out) { // a watch app asks if its phone app is installed
        String pkg = o.optString("packagename"); int v = pkg.isEmpty() ? -1 : host.packageVersion(pkg);
        out.add(msg(false, "mgr_validate_hostpackage_res", "installed", v >= 0, "versioncode", v, "packagename", pkg));
    }
    private void onInstallHostAppReq(JSONObject o, List<Out> out) { // the watch's Store: "Show on phone"
        host.openStore(storeLink(o.optString("deeplink_url", null)));
        out.add(msg(false, "mgr_install_host_app_res", "result", "true"));   // as Samsung, whatever happened on the phone
    }
    private void onSystemtimeReq(JSONObject o, List<Out> out) { long now = System.currentTimeMillis(); out.add(msg(false, "mgr_systemtime_res", "t1", o.optLong("t1"), "t2", now, "t3", System.currentTimeMillis())); }
    private void onTimeReq(JSONObject o, List<Out> out) {
        long t2 = System.currentTimeMillis(); long[] ntp = host.ntp();
        out.add(msg(false, "mgr_time_res", "t1", o.optLong("t1"), "t2", t2, "t3", System.currentTimeMillis(), "ntp_t2", ntp == null ? 0 : ntp[0], "ntp_t3", ntp == null ? 0 : ntp[1]));
    }
    private void onAutoSyncDateTime(JSONObject o, List<Out> out) { out.addAll(timeSync()); }
    private void onHostBatteryLevelReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_host_battery_level_res", "battery_level", host.batteryPercent())); }
    private void onDatanetworkReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_datanetwork_res", "data", host.dataNetwork())); }
    private void onDatanetworkMonitorReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_datanetwork_monitor_res", "result", "true", "reason", 0)); }
    private void onAppUserAgreementReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_app_user_agreement_res")); }
    private void onNotiIndicatorReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_noti_indicator_res", "result", "success")); }
    private void onNotiOnoffReq(JSONObject o, List<Out> out) {   // switched on the watch (the Watch3 sends this too)
        if (o.has("value")) { notificationsOn = truthy(o.opt("value")); statusChanged(); }
        out.add(msg(false, "mgr_noti_onoff_res"));
    }
    private void onUpsModeRes(JSONObject o, List<Out> out) {     // {result, reason: changing | same status | mdm}
        if (!"success".equalsIgnoreCase(o.optString("result"))) { powerSavingChanging = false; statusChanged(); }
    }
    private void onUpsModeInd(JSONObject o, List<Out> out) {     // the watch has switched
        powerSaving = DeviceCare.lng(o.opt("status")) > 0; powerSavingChanging = false; statusChanged();
    }
    private void onWatchGalleryAddReq(JSONObject o, List<Out> out) { // a photo added on the watch: keep it, as Samsung (HomeScreenJSONReceiver)
        String clock = o.optString("clockname"), name = baseName(o.optString("filename")); byte[] data = null;
        try { data = Base64.getMimeDecoder().decode(o.optString("data", "")); } catch (IllegalArgumentException ignored) {}
        GalleryListener g = gallery; int reason;
        if (data == null || data.length == 0) reason = 1;          // Samsung: 1 no data, 2 not saved
        else if (!WatchGallery.knownClock(clock) || !WatchGallery.safeName(name) || g == null || !g.addedOnWatch(clock, name, data)) reason = 2;
        else reason = 0;
        out.add(msg(false, "mgr_watch_gallery_add_res", "result", reason == 0 ? "success" : "failure", "reason", reason));
    }
    private void onWatchGalleryDelReq(JSONObject o, List<Out> out) {
        String clock = o.optString("clockname"); List<String> names = new ArrayList<>();
        JSONArray a = o.optJSONArray("filename");
        if (a != null) for (int i = 0; i < a.length(); i++) {   // a name with "../" is skipped, as the watch does (it makes it "NULL")
            String raw = a.optString(i), n = baseName(raw); if (!raw.contains("..") && WatchGallery.safeName(n)) names.add(n);
        }
        else { String n = baseName(o.optString("filename")); if (WatchGallery.safeName(n)) names.add(n); }
        GalleryListener g = gallery;
        if (g != null && WatchGallery.knownClock(clock) && !names.isEmpty()) g.deletedOnWatch(clock, names);
        out.add(msg(false, "mgr_watch_gallery_del_res", "result", "success", "reason", 0));
    }
    private void onWatchGalleryRes(JSONObject o, List<Out> out) {
        GalleryListener g = gallery;
        if (g != null) g.answered(o.optString("msgId").contains("_add_"), "success".equalsIgnoreCase(o.optString("result")));
    }
    private void onSettingMobileNetworkStateReq(JSONObject o, List<Out> out) { out.add(msg(true, "mgr_setting_mobile_network_state_res")); }
    private void onWappsListReq(JSONObject o, List<Out> out) {   // the watch's apps changed: "clocklist" holds the wapplist (HandleWappList)
        apps.setNames(o.optString("clocklist", null), null);
        apps.addIcons(strings(o.optJSONArray("imagenamearray")), strings(o.optJSONArray("imagedataarray")));
        appsChanged();
        out.add(msg(false, "mgr_wapps_list_res", "result", "success", "reason", 0));
        out.addAll(missingIconRequests());
    }
    private void onUpdateChecklistInd(JSONObject o, List<Out> out) { // stored only, no answer (ConnectionExchangeJSONReceiver)
        String w = o.optString("wapplist", "");
        if (!w.isEmpty()) { apps.setNames(w, null); appsChanged(); }
    }
    private void onWappsUninstallReq(JSONObject o, List<Out> out) { // the user uninstalled an app on the watch (PMJSONReceiver): no answer
        String pkg = o.optString("result", o.optString("packageName", ""));
        if (apps.remove(pkg)) { appsChanged(); out.add(msg(false, "mgr_apps_order_req")); }
    }
    private void onApplicationLaunchRes(JSONObject o, List<Out> out) { // Samsung reads it only as "done" (PMJSONReceiver)
        Consumer<String> l = appLaunched;
        if (l != null) l.accept(o.optString("result", ""));
    }
    private void onFontListReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_font_list_res", "result", "success", "reason", 0)); }
    private void onTtsListReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_tts_list_res", "result", "success", "reason", 0)); }
    private void onClocksListReq(JSONObject o, List<Out> out) {  // the watch's faces changed: it sends the new list (and icons)
        faces.setList(o.optString("clocklist", null));
        faces.addIcons(strings(o.optJSONArray("imagenamearray")), strings(o.optJSONArray("imagedataarray")));
        keepFaceFiles(o);
        out.add(msg(false, "mgr_clocks_list_res", "result", "success", "reason", 0));
        out.addAll(missingIconRequests());
        facesChanged();
    }
    private void onClockslistRes(JSONObject o, List<Out> out) {
        if (faces.setList(o.optString("clocklist", null)) > 0) facesChanged();
        if (facesFromSaved) { facesFromSaved = false; out.addAll(missingIconRequests()); }   // refreshFaces(saved): only the missing icons
    }
    private synchronized void onClocksOrderRes(JSONObject o, List<Out> out) {
        boolean read = faces.setOrder(o.optString("data", null)) > 0;
        Boolean took = read ? faceOrder.reported() : null;
        if (read) facesChanged();
        Consumer<Boolean> l = orderAnswered;
        if (took != null && l != null) l.accept(took);
    }
    private synchronized void onAppsOrderRes(JSONObject o, List<Out> out) {
        boolean read = apps.setAppOrder(o.optString("data", null)) > 0;
        String[] hid = expectedHide;                             // after setAppHidden: a hidden app leaves the order
        if (hid != null) {                                       // (a shown one can come back only in a later order:
            boolean hide = Boolean.parseBoolean(hid[1]);         //  wait for the match, never report a failure here)
            if (hide != apps.inOrder(hid[0])) {
                expectedHide = null; apps.markHidden(hid[0], hide);
                BiConsumer<String, Boolean> hl = hideAnswered;
                if (hl != null) hl.accept(hid[0], true);
            }
        }
        Boolean took = read ? appOrder.reported() : null;
        appsChanged();
        BiConsumer<Boolean, Boolean> l = appsOrderAnswered;
        if (took != null && l != null) l.accept(false, took);
    }
    private synchronized void onWidgetsOrderRes(JSONObject o, List<Out> out) {
        String xml = o.optString("data", null); apps.setTileOrder(xml);
        Boolean moved = xml != null && xml.contains("<data") ? tileOrder.reported() : null;
        appsChanged();
        BiConsumer<Boolean, Boolean> l = appsOrderAnswered;
        if (moved != null && l != null) l.accept(true, moved);
        // A list with a new tile still on uid "temp" is our own file read back before the watch's
        // home screen took it (it sends the list again once it has): wait for that one.
        if (expectedTiles != null && apps.tilesSettling()) return;
        List<String> want = expectedTiles; expectedTiles = null;
        if (want != null && l != null) l.accept(true, apps.tilesAre(want));
    }
    private void onWatchfaceModifyRes(JSONObject o, List<Out> out) { // sent for any modify with a package: not a success flag
        String pkg = o.optString("result", "");
        Consumer<String> l = faceModified; if (l != null && !pkg.isEmpty()) l.accept(pkg);
    }
    private void onWatchfaceModifyReq(JSONObject o, List<Out> out) { // the face was changed on the watch: keep its choices
        String pkg = o.optString("PackageName", ""), data = o.optString("data", "");
        if (!pkg.isEmpty() && !data.isEmpty()) { synchronized (this) { faceResults.put(pkg, data); } }
        faceIcon(pkg, o.optString("imagedata", ""));
        facesChanged();
        // as Samsung (ClockDataJsonMessenger.handleWatchFaceModifyReq): result = the package, reason "1", secure
        out.add(msg(true, "mgr_watchface_modify_res", "result", pkg, "reason", "1"));
    }
    private void onWatchfaceIconUpdateReq(JSONObject o, List<Out> out) { // a new thumbnail for a face (no answer: as Samsung)
        if (faceIcon(o.optString("PackageName", ""), o.optString("imagedata", ""))) facesChanged();
    }
    private void onClockSetIdleRes(JSONObject o, List<Out> out) { faces.setCurrent(o.optString("pkgName", null)); facesChanged(); }
    private void onClockSetWidgetReq(JSONObject o, List<Out> out) { // the user picked a face on the watch (no reply: as Samsung)
        faces.setCurrent(o.optString("pkgName", null)); facesChanged();
    }
    private void onAboutGearBatteryStorageRamInfoRes(JSONObject o, List<Out> out) { deviceInfo = new DeviceInfo(o); statusChanged(); }
    private void onGearWearOnoffReq(JSONObject o, List<Out> out) { // no reply: Samsung only stores it
        int v = o.optInt("value", -99); if (v == -99) return;
        wearValue = v == -1 ? 0 : v; statusChanged();
    }
    private void onTextTemplateUpdateReq(JSONObject o, List<Out> out) { // the watch's lists, on connect and after an edit on the watch
        JSONArray q = o.optJSONArray("quick_response"), d = o.optJSONArray("call_decline");
        if (q == null || d == null) return;                       // Samsung keeps its lists unless both come
        quickReplies = Collections.unmodifiableList(strings(q)); callDeclines = Collections.unmodifiableList(strings(d));
        statusChanged();
    }
    private void onWappsUninstallRes(JSONObject o, List<Out> out) { // ours only (PMJSONReceiver.HandleWappsUninstallResultResponse)
        String pkg = o.optString("result", "");                  // the package, or "failure"
        int reason = o.optInt("reason", 0), err = o.optInt("errorcode", 0);
        boolean ok = reason == 1 || reason == 3 || err == 3;     // Samsung: anything else is a failure
        if ("failure".equals(pkg) && pendingAppRemovals.size() == 1) pkg = pendingAppRemovals.iterator().next();
        if (pendingAppRemovals.remove(pkg)) {                    // an app (removeApp)
            if (ok) { apps.remove(pkg); appsChanged(); out.add(msg(false, "mgr_apps_order_req")); }
            BiConsumer<String, Boolean> l = appRemoved;
            if (l != null) l.accept(pkg, ok);
            return;
        }
        if ("failure".equals(pkg) && pendingRemovals.size() == 1) pkg = pendingRemovals.iterator().next();
        if (!pendingRemovals.remove(pkg)) return;
        if (ok) { faces.remove(pkg); facesChanged(); out.add(msg(false, "mgr_clockslist_req")); }
        BiConsumer<String, Boolean> l = faceRemoved;
        if (l != null) l.accept(pkg, ok);
    }
    private void onUpdateAppinfoAfterSyncLocaleReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_update_appinfo_after_sync_locale_res", "locale", host.locale())); }
    private void onWappsInstallDataReq(JSONObject o, List<Out> out) { // the watch wants the file of our request
        String r = o.optString("result", "");                     // (Samsung reads the request id from "result")
        Installs l = installs;
        if (pendingInstalls.contains(r) && l != null) l.sendFile(r);
    }
    private void onWappsInstallRes(JSONObject o, List<Out> out) { // ours only: updates the watch starts itself have no/other ids
        String r = o.optString("reqId", "");
        if (r.isEmpty() || !pendingInstalls.remove(r)) {           // the watch installed or updated something itself
            if (apps.namesKnown()) out.addAll(List.of(msg(false, "mgr_apps_info_req", "locale", host.locale()), msg(false, "mgr_apps_order_req")));
            return;
        }
        int rc = o.optInt("returncode", 0);
        iconsAsked.remove(o.optString("packagename", ""));        // a new version may bring an icon
        Installs l = installs;
        if (l != null) l.finished(r, rc == 1, rc, o.optString("errorcode", ""), o.optString("packagename", null), o.optBoolean("isclock", false));
        out.add(msg(false, "mgr_apps_order_req"));                // as Samsung: refresh the app list after an install
    }
    private void onAccountInfoReq(JSONObject o, List<Out> out) { out.add(msg(false, "mgr_account_info_res", "result", "failure", "errorcode", 1)); }
    private void onFeatureChangeReq(JSONObject o, List<Out> out) { features.put(o.optString("feature"), String.valueOf(o.optBoolean("value"))); }
    private void onAppMessageDeliveryReq(JSONObject o, List<Out> out) { // tunnel; EULA state and "Edit on phone" are answered
        String data = o.optString("data", "");
        if (data.contains("samsung_connect_eula_state_req")) {
            guard("samsung_connect_eula_state_res");
            out.add(new Out(tunnel(o.optString("from", null), "{\"msgId\":\"samsung_connect_eula_state_res\",\"result\":0}"), false));
        }
        if (accountLoginRequest(data)) {
            // The watch's Samsung account app asks the phone to sign it in (Bixby's setup,
            // for one). Samsung's phone app answers at once without a result, and the watch
            // goes on and waits about 25 s for a sign-in that can't come here. Any result
            // but "1" makes it report "not available" to the app that asked at once
            // (SessionRequestAuthcode's callback). Nothing about any account is sent.
            guard("samsung_account_login");
            out.add(new Out(tunnel(o.optString("from", null),
                "{\"msgId\":\"samsung_account_login\",\"result\":\"0\",\"reason\":\"no Samsung account on this phone\"}"), false));
        }
        hideAppsReport(o);
        settingsReport(o);
        facePreviewReport(o);
        String inner = launchWatchfaceRequest(o);
        if (inner != null) {                                     // Samsung: open the watch faces tab, then answer success
            guard(inner.replace("_req", "_res"));                // (ClockDataJsonMessenger.launchWatchFaceTab)
            out.add(msg(false, "mgr_host_message_delivery_req", "data",
                "{\"msgId\":\"" + inner.replace("_req", "_res") + "\",\"result\":\"success\"}"));
        }
    }
    private void onWearableDumpfileRes(JSONObject o, List<Out> out) { // the watch's log zip: made, file to follow (or failure)
        String result = o.optString("result", ""), file = o.optString("filename", "");
        BiConsumer<String, String> l = watchLogsAnswered;
        if (l != null) l.accept(file.isEmpty() || !"success".equals(result) ? null : file, result);
    }
    private void onShowOnDeviceReq(JSONObject o, List<Out> out) { // a watch screen's "open on phone" (SettingsJSONReceiver.handleHostShowOnReq)
        String page = o.optString("data", "");
        long now = System.currentTimeMillis();
        boolean again = page.equals(lastShowPage) && now - lastShowMs < 500;   // as Samsung: a double tap opens once
        lastShowPage = page; lastShowMs = now;
        boolean ok = again || (!page.isEmpty() && host.showOnPhone(page));
        // The watch tells the screen that asked whether it worked (handle_mgr_show_on_device_res: "success" or not).
        out.add(msg(false, "mgr_show_on_device_res", "data", page, "result", ok ? "success" : "failure", "reason", ok ? 0 : 1));
    }
    /** Any other message: location, storage and memory (DeviceCare), or unknown and ignored, as the plugin. */
    private void onOther(JSONObject o, List<Out> out) {
        String c = care.accept(o);
        if (c != null) { BiConsumer<String, JSONObject> l = careAnswered; if (l != null) l.accept(c, o); }
    }

    /** Photos for the photo faces: what the watch did, and its answers (router thread). */
    public interface GalleryListener {
        /** A photo added on the watch; returns whether the phone kept it. */
        boolean addedOnWatch(String clock, String name, byte[] file);
        void deletedOnWatch(String clock, List<String> names);
        /** The watch's answer to the phone's add (add true) or delete. */
        void answered(boolean add, boolean ok);
    }
    public volatile GalleryListener gallery;
    /** How many photos the watch takes per face gallery (support.moreimages.num; Samsung's 20 when it says nothing). */
    public int maxGalleryPhotos() {
        try { int n = Integer.parseInt(String.valueOf(features.get("support.moreimages.num")).trim()); return n > 0 ? n : WatchGallery.DEFAULT_MAX_PHOTOS; }
        catch (NumberFormatException e) { return WatchGallery.DEFAULT_MAX_PHOTOS; }
    }
    /** Sends a prepared photo (PNG) to a face's gallery. */
    public synchronized List<Out> addGalleryPhoto(String clock, String name, byte[] png) {
        if (!isUp() || !WatchGallery.knownClock(clock) || !WatchGallery.safeName(name) || png == null || png.length == 0) return new ArrayList<>();
        return List.of(msg(false, "mgr_watch_gallery_add_req", "clockname", clock, "filename", name, "data", Base64.getEncoder().encodeToString(png)));
    }
    /** Removes photos from a face's gallery on the watch. */
    public synchronized List<Out> deleteGalleryPhotos(String clock, List<String> names) {
        if (!isUp() || !WatchGallery.knownClock(clock) || names == null || names.isEmpty()) return new ArrayList<>();
        for (String n : names) if (!WatchGallery.safeName(n)) return new ArrayList<>();
        return List.of(msg(false, "mgr_watch_gallery_del_req", "clockname", clock, "filename", new JSONArray(names)));
    }
    private static String baseName(String f) { return f == null ? "" : f.substring(Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\')) + 1); }

    private static boolean truthy(Object v) { String t = String.valueOf(v).trim(); return "1".equals(t) || "true".equalsIgnoreCase(t); }
    /** Sends a notification switch the phone keeps (the app stores it, and Host.notiPref gives it on the next connect). */
    public synchronized List<Out> setNotiPref(String key, boolean on) {
        if (!isUp()) return new ArrayList<>();
        Out o = notiPrefMessage(key, on); return o == null ? new ArrayList<>() : List.of(o);
    }
    private Out notiPrefMessage(String key, boolean on) {
        switch (key) {
            case NOTI_SCREEN_ON: return msg(false, "mgr_noti_screen_onoff_req", "value", on ? 1 : 0);
            case NOTI_DETAILS: return msg(false, "mgr_noti_detail_gesture_req", "value", on ? 1 : 0);
            case NOTI_ONLY_WORN: return msg(false, "mgr_show_noti_while_wearing_gear_req", "value", on);
            default: return null;
        }
    }
    /** Turns notifications to the watch on or off (the watch's own switch; it stops showing the phone's notifications). */
    public synchronized List<Out> setNotificationsOn(boolean on) {
        if (!isUp()) return new ArrayList<>();
        notificationsOn = on;
        return List.of(msg(false, "mgr_noti_onoff_req", "value", on ? 1 : 0));
    }
    /** Turns the watch's power saving on or off; refused while a change is still going on. */
    public synchronized List<Out> setPowerSaving(boolean on) {
        if (!isUp() || powerSavingChanging) return new ArrayList<>();
        powerSavingChanging = true;
        return List.of(msg(false, "mgr_ups_mode_req", "status", on ? "on" : "off"));
    }

    /** The watch's location, storage and memory (DeviceCare); careAnswered runs (router thread) with each answer's msgId. */
    public final DeviceCare care = new DeviceCare();
    public volatile BiConsumer<String, JSONObject> careAnswered;
    /** Asks the watch for its location (start true), or stops a search. The watch turns its location on for the search and back after. */
    public synchronized List<Out> locateWatch(boolean start) {
        if (!isUp() || (!start && !care.locating)) return new ArrayList<>();
        care.locating = start;
        return List.of(msg(false, "mgr_wearable_location_req", "reason", start ? "request" : "cancel"));
    }
    /** Asks for the storage by kind and the running apps' memory. */
    public synchronized List<Out> requestStorageAndMemory() {
        if (!isUp()) return new ArrayList<>();
        return List.of(msg(false, "mgr_wearable_device_status_req"), msg(false, "mgr_ram_usage_info_req"));
    }
    /** Asks the watch for a zip of its logs (mgr_wearable_dumpfile_req, HOSTMANAGER.md §5.5). It answers first with
     *  mgr_wearable_dumpfile_res {filename, result} (watchLogsAnswered), then sends the zip by SAP file transfer. */
    public synchronized List<Out> requestWatchLogs() {
        if (!isUp()) return new ArrayList<>();
        return List.of(msg(false, "mgr_wearable_dumpfile_req"));
    }
    /** Runs (router thread) with the watch's answer to requestWatchLogs: the zip's path on the watch (null on failure)
     *  and the result ("success", "failure"). */
    public volatile BiConsumer<String, String> watchLogsAnswered;
    /** Empties the watch apps' cache folders (only those: the watch's package manager clears every app's cache). */
    public synchronized List<Out> cleanStorage() {
        if (!isUp()) return new ArrayList<>();
        return List.of(msg(false, "mgr_storage_clean_now_req"));
    }
    /** Force-closes these running apps (class names from the watch's latest list only); then asks for the memory again. */
    public synchronized List<Out> closeApps(List<String> classNames) {
        List<String> ok = care.closable(classNames);
        if (!isUp() || ok == null) return new ArrayList<>();
        return List.of(msg(false, "mgr_ram_clean_now_req", "applist", new JSONArray(ok)));
    }

    /** The watch's settings (WatchSettings); settingsChanged runs (router thread) with the category that changed. */
    public final WatchSettings settings = new WatchSettings();
    public volatile Consumer<String> settingsChanged;
    /** Requests the watch should answer, and whether it does (diagnostics; WatchRouter records what is sent). */
    public final RequestTracker requests = new RequestTracker();
    /** Told when a request is answered late, or not at all (WatchService checks every 30 s). */
    public volatile Consumer<String> requestNote;
    private void settingsReport(JSONObject o) {
        try {
            String cat = settings.accept(new JSONObject(o.optString("data", "{}")));
            Consumer<String> l = settingsChanged;
            if (cat != null && l != null) l.accept(cat);
        } catch (Exception ignored) {}
    }
    /** Asks the watch's settings app for every category (Samsung's requestFullSync; read only). */
    public synchronized List<Out> requestSettings() {
        if (!isUp()) return new ArrayList<>();
        return List.of(settingsRequest());
    }
    private Out settingsRequest() {
        guard("mgr_host_message_delivery_req");
        try {
            return new Out(new JSONObject().put("msgId", "mgr_host_message_delivery_req").put("to", WatchSettings.TARGET)
                .put("data", WatchSettings.fullSyncRequest()).toString(), false);
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    /** Set by the app: Do Not Disturb follows the phone, so the settings are asked for once connected. */
    public volatile boolean syncDnd;

    /**
     * Changes one of the watch's settings (WatchSettings.SETTINGS only), as Samsung's settings screens:
     * a "changed" message tunnelled to the watch's settings app. The watch doesn't answer; the phone's
     * copy changes at once. Empty when the setting isn't allowed, known or the value is out of range.
     */
    public synchronized List<Out> changeSetting(String id, String value) {
        if (!isUp()) return new ArrayList<>();
        String inner = settings.change(id, value);
        if (inner == null) return new ArrayList<>();
        List<Out> out = new ArrayList<>(List.of(toSettings(inner)));
        for (String f : settings.followUps(id)) out.add(toSettings(f));
        return out;
    }
    private Out toSettings(String inner) {
        guard("mgr_host_message_delivery_req");
        try {
            return new Out(new JSONObject().put("msgId", "mgr_host_message_delivery_req").put("to", WatchSettings.TARGET).put("data", inner).toString(), false);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Stops the watch's volume preview (WatchSettings.prelistenFinish), after a volume change. */
    public synchronized List<Out> finishVolumePreview() { return finishPreview(true); }
    /** Stops a preview: a volume's (volume true) or a ringtone or notification sound's. */
    public synchronized List<Out> finishPreview(boolean volume) {
        if (!isUp()) return new ArrayList<>();
        return List.of(toSettings(WatchSettings.prelistenFinish(volume)));
    }

    /** The watch home screen's hide list, tunnelled as mgr_hide_apps_res: keep it, and answer a pending setAppHidden. */
    private void hideAppsReport(JSONObject o) {
        try {
            JSONObject in = new JSONObject(o.optString("data", "{}"));
            if (!"mgr_hide_apps_res".equals(in.optString("msgId"))) return;
            if (apps.setHidden(in.optJSONArray("data")) == 0) return;
            appsChanged();
            String[] want = expectedHide; expectedHide = null;
            BiConsumer<String, Boolean> l = hideAnswered;
            if (want != null && l != null) l.accept(want[0], apps.hidden(want[0]) == Boolean.parseBoolean(want[1]));
        } catch (Exception ignored) {}
    }
    /** While a setAppHidden is unconfirmed: ask for the app order again (the Watch3 updates it some seconds later). */
    public synchronized List<Out> recheckHidden() {
        if (!isUp() || expectedHide == null) return new ArrayList<>();
        return List.of(msg(false, "mgr_apps_order_req"));
    }
    /** Runs (router thread) when the watch reports its hide list after a setAppHidden: the class name, whether it took. */
    public volatile BiConsumer<String, Boolean> hideAnswered;
    private String[] expectedHide;
    /**
     * Hides or shows an app on the watch's app screen, as Samsung's "Hide apps": mgr_hide_apps_req with
     * every app the watch listed, tunnelled in mgr_host_message_delivery_req {data} (HostManager code 5055;
     * no deviceid outside, "deviceId" inside). The app stays installed; showing it again undoes it.
     * The Watch3 doesn't answer, but leaves hidden apps out of its app order: hideAnswered runs when an
     * order shows the change (a shown app can come back only in a later order, so no failure is reported).
     */
    public synchronized List<Out> setAppHidden(String className, boolean hide) {
        if (!isUp()) return new ArrayList<>();
        JSONArray a = apps.hideRequest(className, hide); if (a == null) return new ArrayList<>();
        expectedHide = new String[] { className, String.valueOf(hide) };
        return hideRequest(a);
    }

    /**
     * Hides or shows several apps in one mgr_hide_apps_req (className -> hide; restoring a backup), as
     * setAppHidden but with no hideAnswered: the caller checks the app order. The phone's copy is
     * updated at once. Empty when any app isn't in the watch's hide list.
     */
    public synchronized List<Out> setAppsHidden(Map<String, Boolean> changes) {
        if (!isUp()) return new ArrayList<>();
        JSONArray a = apps.hideRequest(changes); if (a == null) return new ArrayList<>();
        for (Map.Entry<String, Boolean> e : changes.entrySet()) apps.markHidden(e.getKey(), e.getValue());
        return hideRequest(a);
    }

    private List<Out> hideRequest(JSONArray a) {
        guard("mgr_host_message_delivery_req");
        try {
            JSONObject inner = new JSONObject().put("msgId", "mgr_hide_apps_req").put("deviceId", watchMac).put("data", a);
            // the watch doesn't answer; a hidden app drops out of its app order, so ask for that to check
            return List.of(new Out(new JSONObject().put("msgId", "mgr_host_message_delivery_req").put("data", inner.toString()).toString(), false),
                msg(false, "mgr_apps_order_req"));
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /**
     * "Edit on phone" on the watch: mgr_launch_watchface_req (from the home screen) or
     * mgr_launch_watchface_s_req (from settings), tunnelled in mgr_app_message_delivery_req.
     * Returns the inner msgId, or null for any other message.
     */
    public static String launchWatchfaceRequest(JSONObject o) {
        if (o == null || !"mgr_app_message_delivery_req".equals(o.optString("msgId"))) return null;
        try {
            String id = new JSONObject(o.optString("data", "{}")).optString("msgId");
            return "mgr_launch_watchface_req".equals(id) || "mgr_launch_watchface_s_req".equals(id) ? id : null;
        } catch (Exception e) { return null; }
    }

    /** OOBE: the icons never came (OOBE.md §2.2: move on after ~120 s). The app calls this from a timer. */
    public List<Out> oobeIconTimeout() { return oobe && state == State.OOBE_EXCHANGE && !initialSent ? initialDone() : new ArrayList<>(); }

    /**
     * The user confirmed on the phone: end first-time setup (OOBE.md §2.3). Exactly once per session:
     * mgr_app_user_agreement_req (no diagnostics, no HERE) then mgr_setupwizard_eula_finished_req.
     */
    public synchronized List<Out> oobeFinish() {
        List<Out> out = new ArrayList<>();
        if (!oobe || state != State.OOBE_WAIT_USER || finishSent) return out;
        finishSent = true; state = State.OOBE_FINISHING;
        if (tizenAtLeast("3.0")) {
            JSONObject agree = new JSONObject();
            try { agree.put("S-Voice", true).put("ErrorLog", false).put("HERE", false); } catch (Exception ignored) {}
            out.add(msg(false, "mgr_app_user_agreement_req", "data", agree));
        } else {                                                          // below Tizen 3.0 (or unknown): the legacy flat form, no HERE
            out.add(msg(false, "mgr_app_user_agreement_req", "S-Voice", true, "FMD&FMG", false, "ErrorLog", false));
        }
        released.add("mgr_setupwizard_eula_finished_req");               // the one-shot release, for this session only
        try {
            JSONObject o = new JSONObject().put("msgId", "mgr_setupwizard_eula_finished_req").put("deviceid", watchMac)
                .put("isOld", 1).put("btMac", host.phoneBtMac());
            out.add(new Out(o.toString(), false));
        } catch (Exception e) { throw new RuntimeException(e); }
        return out;
    }

    /**
     * The phone link for a watch Store request (CompanionAppManager.handleInstallHostAppRequest):
     * GearApps://Watch (watch faces) and other GearApps:// links become Galaxy Store's watch section,
     * as Samsung's openGalaxyAppStoreFromGearStore does; samsungapps://, market:// and https:// links
     * stay as they are. Anything else: null.
     */
    public static String storeLink(String deeplink) {
        if (deeplink == null || deeplink.isEmpty()) return null;
        String lower = deeplink.toLowerCase(Locale.ROOT);
        if (lower.startsWith("gearapps://")) {
            String[] parts = deeplink.split("/");
            return "Watch".equalsIgnoreCase(parts[parts.length - 1]) ? "samsungapps://GearMain/6" : "samsungapps://GearMain/0";
        }
        return lower.startsWith("samsungapps://") || lower.startsWith("market://") || lower.startsWith("https://") ? deeplink : null;
    }

    private Out ready() { readySent = true; state = State.WAIT_READY; return msg(false, "mgr_wearable_ready_for_restore_req"); }

    /** A reset watch (is_initialed_watch or mgr_first_connection_res): stop, or start setup when the user chose it.
     *  Returns true when setup starts. */
    private boolean lockReported() {
        Object rl = reactivationLock;
        return Boolean.TRUE.equals(rl) || "true".equalsIgnoreCase(String.valueOf(rl)) || "1".equals(String.valueOf(rl));
    }
    /** Normal mode stopped on a watch that doesn't know this phone (is_initialed_watch: new, reset, or set up
     *  with another phone or app; HOSTMANAGER.md U5) that hasn't reported Reactivation Lock on: the app may
     *  offer to set it up. Only the user's tap does that (setupMode on the next connection), and setup
     *  then runs every setup-mode check again, the lock state included, and waits for Finish. */
    public boolean canOfferSetup() { return state == State.STOPPED_RESET && !setupMode && !lockReported(); }

    private boolean resetWatch(List<Out> out) {
        if (!setupMode) {                                                 // normal mode: a reset watch is never touched
            state = State.STOPPED_RESET; stopReason = "the watch doesn't know this phone yet: it is new, was reset, or was set up with another phone or app. It is set up only if you choose to (Set up on the main screen).";
            return false;
        }
        Object rl = reactivationLock;
        boolean locked = lockReported();
        if (locked || (rl == null && !allowUnknownLock)) {                // RL needs a Samsung account + server code: impossible
            state = State.STOPPED_LOCKED;
            stopReason = locked ? "the watch has Reactivation Lock on: unlocking needs Samsung's servers, so it can't be set up"
                                : "the watch did not report its Reactivation Lock state: setup not started (safety)";
            return false;
        }
        oobe = true; state = State.OOBE_EXCHANGE;
        return true;
    }

    /** Samsung's CommonUtils.compareGearOSVersion: the watch's Tizen version is at least v (missing or unparseable = no). */
    public boolean tizenAtLeast(String v) {
        if (tizenVersion == null || tizenVersion.isEmpty()) return false;
        String[] a = tizenVersion.split("\\."), b = v.split("\\.");
        try {
            for (int i = 0; i < Math.min(a.length, b.length); i++) {
                int x = Integer.parseInt(a[i]), y = Integer.parseInt(b[i]);
                if (x != y) return x > y;
            }
        } catch (NumberFormatException e) { return false; }
        return a.length >= b.length;
    }

    /** The phone's time zone / date and time / locale changed while connected (HostManager's broadcast receiver). */
    public List<Out> phoneTimeZoneChanged() { return isUp() ? timeSync().subList(0, 1) : new ArrayList<>(); }   // time zone only, as Samsung
    public List<Out> phoneDateTimeChanged() { return isUp() ? timeSync().subList(1, 3) : new ArrayList<>(); }
    /** The phone's "Automatic date and time" switch changed (mgr_autotimesync_ind, as Samsung's observer): the watch
     *  stores it as its own (db/setting/automatic_time_update). On connect it goes in mgr_sync_init_setting_req. */
    public List<Out> phoneAutoTimeChanged() {
        List<Out> out = new ArrayList<>();
        if (isUp()) out.add(msg(false, "mgr_autotimesync_ind", "autotimesync", host.autoTime()));
        return out;
    }
    public List<Out> phoneLocaleChanged() {
        List<Out> out = new ArrayList<>();
        if (isUp()) out.add(msg(false, "mgr_only_sync_locale_req", "data", host.locale()));
        return out;
    }
    /** The phone's GPS, or its network location (Wi-Fi positioning, "WPS"), was turned on or off while
     *  connected: HostManager's PROVIDERS_CHANGED receiver sends only the one that changed, plain. */
    public List<Out> phoneGpsChanged(boolean on) {
        List<Out> out = new ArrayList<>();
        if (isUp()) out.add(msg(false, "mgr_gps_changed_req", "gps", on));
        return out;
    }
    public List<Out> phoneWpsChanged(boolean on) {
        List<Out> out = new ArrayList<>();
        if (isUp()) out.add(msg(false, "mgr_wps_changed_req", "wps", on));
        return out;
    }
    /** Smart relay on or off on the watch (db/wms/smart_relay), as Samsung's "Auto open apps on phone"
     *  (BroadcastUtil.setAutoOpenAppsOnPhoneSetMessage): plain, hyphenated msgId, "on"/"off". */
    private Out smartRelay() { return msg(false, "mgr-smartrelay-req", "value", host.smartRelaySupported() && host.smartRelayOn() ? "on" : "off"); }
    public List<Out> smartRelayChanged() {
        List<Out> out = new ArrayList<>();
        if (isUp()) out.add(smartRelay());
        return out;
    }
    /** Connected: a normal connect, or first-time setup that has finished on this link (OOBE.md: then normal-mode handling). */
    private boolean isUp() { return state == State.CONNECTED || state == State.OOBE_DONE; }
    public boolean connected() { return isUp(); }

    /** Asks the watch to install a package file (PMJSONSender.requestInstallApkToWearable): plain, with the
     *  phone-side path of the file and our request id; the watch then asks for the file. */
    public synchronized List<Out> installRequest(String phonePath, String reqId, int from) {
        if (!isUp()) throw new IllegalStateException("the watch isn't connected yet");
        pendingInstalls.add(reqId);
        return List.of(msg(false, "mgr_wapps_install_req", "packageName", "null", "appData", "null", "from_where", from, "filePath", phonePath, "reqID", reqId));
    }
    // ------------------------------------------------------------ customising a built-in face (WATCHFACES.md)

    /** &lt;pkg&gt;_settings.xml and &lt;pkg&gt;_result.xml of the built-in faces, by package, from mgr_apps_info_res. */
    private final Map<String, String> faceSettings = new HashMap<>(), faceResults = new HashMap<>();
    /** Runs (router thread) when the watch answers a modifyFace (mgr_watchface_modify_res): the package. */
    public volatile Consumer<String> faceModified;
    /** Runs (router thread) with the watch's picture of a face with unsaved choices (facePreview): package, JPEG bytes. */
    public volatile BiConsumer<String, byte[]> facePreviewed;

    /** Keeps the face files of a mgr_apps_info_res or mgr_clocks_list_req (whose name key is spelled settinganmearray). */
    private synchronized boolean keepFaceFiles(JSONObject o) {
        JSONArray sn = o.optJSONArray("settingnamearray"); if (sn == null) sn = o.optJSONArray("settinganmearray");
        int n = keep(faceSettings, strings(sn), strings(o.optJSONArray("settingdataarray")), "_settings.xml")
            + keep(faceResults, strings(o.optJSONArray("resultnamearray")), strings(o.optJSONArray("resultdataarray")), "_result.xml");
        return n > 0;
    }
    private static int keep(Map<String, String> into, List<String> names, List<String> data, String suffix) {
        int n = 0;
        for (int i = 0; i < Math.min(names.size(), data.size()); i++) {
            String name = names.get(i), xml = data.get(i);
            if (!name.endsWith(suffix) || xml.isEmpty()) continue;
            into.put(name.substring(0, name.length() - suffix.length()), xml); n++;
        }
        return n;
    }
    private boolean faceIcon(String pkg, String base64) {
        if (pkg.isEmpty() || base64.isEmpty()) return false;
        for (WatchFaces.Face f : faces.list())
            if (f.packageName.equals(pkg) && f.imageFile != null) return faces.addIcons(List.of(f.imageFile), List.of(base64)) > 0;
        return false;
    }
    /** Whether the watch sent the option files of its faces (they come with the app list: refreshApps asks for it). */
    public synchronized boolean faceFilesKnown() { return !faceSettings.isEmpty(); }
    /**
     * The options of a built-in face (ClockType pre-watchface), or null when the face isn't one, isn't
     * listed, or the watch hasn't sent its files. Samsung customises only the face showing; so does the app.
     */
    public synchronized FaceOptions faceOptions(String pkg) {
        WatchFaces.Face face = null;
        for (WatchFaces.Face f : faces.list()) if (f.packageName.equals(pkg)) face = f;
        if (face == null || face.type == null || !face.type.startsWith("pre-watchface")) return null;
        return FaceOptions.parse(pkg, faceSettings.get(pkg), faceResults.get(pkg));
    }
    /**
     * Asks the watch for a picture of the face with these choices, unsaved (mgr_watchface_screenshot_req,
     * tunnelled to its watch-face service); the answer comes to facePreviewed. resultXml: FaceOptions.changed.
     */
    public synchronized List<Out> facePreview(String pkg, String resultXml) {
        FaceOptions f = faceOptions(pkg);
        if (!isUp() || f == null || FaceOptions.parse(pkg, faceSettings.get(pkg), resultXml) == null) return new ArrayList<>();
        guard("mgr_host_message_delivery_req");
        try {
            JSONObject inner = new JSONObject().put("msgId", "mgr_watchface_screenshot_req").put("deviceid", watchMac)
                .put("PackageName", pkg).put("data", resultXml).put("label", f.displayName == null ? pkg : f.displayName);
            return List.of(new Out(new JSONObject().put("msgId", "mgr_host_message_delivery_req").put("data", inner.toString()).toString(), false));
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    private void facePreviewReport(JSONObject o) {
        try {
            JSONObject in = new JSONObject(o.optString("data", "{}"));
            if (!"mgr_watchface_screenshot_res".equals(in.optString("msgId"))) return;
            String pkg = in.optString("PackageName", ""), img = in.optString("imagedata", "");
            BiConsumer<String, byte[]> l = facePreviewed;
            if (l != null && !pkg.isEmpty() && !img.isEmpty()) l.accept(pkg, java.util.Base64.getMimeDecoder().decode(img));
        } catch (Exception ignored) {}
    }
    /**
     * Saves new choices for a built-in face (mgr_watchface_modify_req, as Samsung's Save): the whole
     * result file, the face's name and a PNG for its thumbnail, which the watch needs before it applies
     * anything. Only for a face faceOptions offers, with a result file that parses against its settings
     * (the watch stores it as it is, and uses the package name in its file paths). Then asks for the app
     * list again, whose result files show what the watch kept.
     */
    public synchronized List<Out> modifyFace(String pkg, String resultXml, byte[] png) {
        FaceOptions f = faceOptions(pkg);
        if (!isUp() || f == null || png == null || png.length == 0 || FaceOptions.parse(pkg, faceSettings.get(pkg), resultXml) == null) return new ArrayList<>();
        faceResults.put(pkg, resultXml);
        List<Out> out = new ArrayList<>(List.of(msg(false, "mgr_watchface_modify_req", "PackageName", pkg, "data", resultXml,
            "label", f.displayName == null ? pkg : f.displayName, "imagedata", java.util.Base64.getEncoder().encodeToString(png))));
        out.addAll(refreshApps());
        return out;
    }

    /** Asks for the faces, their order and the icons (WatchFaceModelHost: mgr_clockslist_req; icons: sync "all", as Samsung). */
    public synchronized List<Out> refreshFaces() {
        if (!isUp()) return new ArrayList<>();
        facesFromSaved = false;
        List<Out> out = facesRequest(); out.add(msg(false, "mgr_apps_icon_req", "sync", "all")); return out;
    }
    /** Like {@link #refreshFaces()}, but starting from what the phone saved for this watch: the saved
     *  faces and icons show at once, and after the watch's list only the icons still missing are asked
     *  for ({@link #missingIconRequests}). Nothing saved, or no icons: all. */
    public synchronized List<Out> refreshFaces(WatchFaces saved) {
        if (!isUp()) return new ArrayList<>();
        if (saved == null || !saved.known() || saved.icons().isEmpty()) return refreshFaces();
        if (!faces.known()) faces.restore(saved.listXml(), saved.orderXml(), saved.current(), saved.icons());
        else faces.restoreIcons(saved.icons());                   // the list came with the apps' (refreshApps), without icons
        facesFromSaved = true;
        return facesRequest();
    }
    private List<Out> facesRequest() {
        List<Out> out = new ArrayList<>(List.of(msg(false, "mgr_clockslist_req")));
        if (!faceOrder.quiet()) out.add(msg(false, "mgr_clocks_order_req"));   // else orderTick asks
        return out;
    }
    private boolean facesFromSaved;                                        // refreshFaces(saved) waiting for the list
    /** Shows this installed face on the watch (ClockDataJsonMessenger.reqSetIdleClock); the watch answers mgr_clock_set_idle_res. */
    /** Find my watch: the watch rings for alertTime seconds (Samsung: 180, FmmConstants) until stopped
     *  there or by {@link #findWatchStop()}. Samsung's fields are all strings (HMMessage
     *  MGR_FIND_MY_WATCH_START_ALERT_REQ); callstate "false": the phone isn't in a call. The watch
     *  answers mgr-startalert-res, and mgr-stopalert-rsq when stopped on the watch. */
    public synchronized List<Out> findWatchStart(int seconds) {
        return List.of(msg(false, "mgr-startalert-rsq", "alertTime", String.valueOf(seconds), "callstate", "false"));
    }
    /** Stops the find-my-watch ring (MGR_FIND_MY_WATCH_STOP_ALERT_REQ: reason int, deviceid). */
    public synchronized List<Out> findWatchStop() { return List.of(msg(false, "mgr-stopalert-rsq", "reason", 0)); }

    public synchronized List<Out> setFace(String packageName) {
        if (!isUp() || packageName == null || packageName.isEmpty()) return new ArrayList<>();
        return List.of(msg(false, "mgr_clock_set_idle_req", "pkgName", packageName));
    }
    /** Removes a face the user installed (PMJSONSender.requestUninstallAppToWearable), after the user
     *  confirmed it on the phone. mgr_wapps_uninstall_req stays in FORBIDDEN: only this path releases
     *  it, once, and only for a face the watch lists that isn't preinstalled or showing. */
    public synchronized List<Out> removeFace(String packageName) {
        if (!isUp() || !faces.removable(packageName)) return new ArrayList<>();
        pendingRemovals.add(packageName);
        return uninstallRequest(packageName);
    }
    /** The one place that releases mgr_wapps_uninstall_req (FORBIDDEN): for removeFace and removeApp, after their checks. */
    private List<Out> uninstallRequest(String packageName) {
        released.add("mgr_wapps_uninstall_req");                         // one-shot, consumed at the send point
        try {
            JSONObject o = new JSONObject().put("msgId", "mgr_wapps_uninstall_req").put("deviceid", watchMac)
                .put("packageName", packageName).put("companion_packageName", "null");
            return List.of(new Out(o.toString(), false));
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    /** Runs (router thread) when the watch answers a removeApp: the package, and whether it was removed. */
    public volatile BiConsumer<String, Boolean> appRemoved;
    private final Set<String> pendingAppRemovals = new HashSet<>();
    /**
     * Uninstalls an app from the watch (PMJSONSender.requestUninstallAppToWearable), after the user
     * confirmed it on the phone. As removeFace, this path alone releases mgr_wapps_uninstall_req, once,
     * and only for an app the watch lists as removable (WatchApps.removable), never a watch face.
     */
    public synchronized List<Out> removeApp(String packageName) {
        if (!isUp() || !apps.removable(packageName) || faces.list().stream().anyMatch(f -> f.packageName.equals(packageName))) return new ArrayList<>();
        pendingAppRemovals.add(packageName);
        return uninstallRequest(packageName);
    }
    /** Runs (router thread) when the watch answers an openApp, with its result as sent (Samsung reads none). */
    public volatile Consumer<String> appLaunched;
    /** Opens an app on the watch, as Samsung's "Open app" in an app's info (mgr_application_launch_req; HMGearAppInfo). */
    public synchronized List<Out> openApp(String packageName) {
        WatchApps.Info i = apps.info(packageName);
        if (!isUp() || i == null || i.noDisplay) return new ArrayList<>();
        return List.of(msg(false, "mgr_application_launch_req", "packageName", i.packageName, "className", i.className.isEmpty() ? i.packageName : i.className));
    }
    // Orders: the lists have a new one at once, orderTick sends it (OrderSync). On a new app or tile order the watch's
    // home screen loads the file and reports its own list when it is done, for apps only once the display is on; a
    // question makes it write its own list over the file (w-home). A new face order is copied into the watch's
    // database a second later and never reported; the question then reads the file back (libclock-list).
    private final OrderSync appOrder = new OrderSync(15_000) {
        @Override List<String> now() { return apps.appKeys(); }
        @Override void show(List<String> order) { apps.setAppOrder(apps.appOrderXml(order)); }
        /** While the last used apps come first, that is turned off after the order is sent (as Samsung's editor): the watch
         *  then shows the new order. Turned off first, it goes back to the order it had before (w-home, _mainViewCtrlOptionEvent). */
        @Override List<Out> send(List<String> order) {
            String xml = apps.appOrderXml(order); if (xml == null) return List.of();
            List<Out> out = new ArrayList<>(List.of(msg(false, "mgr_apps_order_res", "data", xml)));
            out.addAll(setSortByRecents(false));
            return out;
        }
        @Override Out ask() { return msg(false, "mgr_apps_order_req"); }
    };
    private final OrderSync tileOrder = new OrderSync(TILES_ASK_MS) {
        @Override List<String> now() { return apps.tileKeys(); }
        @Override void show(List<String> order) { apps.setTileOrder(apps.tileOrderXml(order)); }
        @Override List<Out> send(List<String> order) { String xml = apps.tileOrderXml(order); return xml == null ? List.of() : List.of(tilesMsg(xml)); }
        @Override Out ask() { return msg(false, "mgr_widgets_order_req"); }
    };
    private final OrderSync faceOrder = new OrderSync(5_000) {
        @Override List<String> now() { List<String> l = new ArrayList<>(); for (WatchFaces.Face f : faces.list()) l.add(f.packageName); return l; }
        @Override void show(List<String> order) { faces.applyOrder(order); }
        @Override List<Out> send(List<String> order) { String xml = faces.applyOrder(order); return xml == null ? List.of() : List.of(msg(false, "mgr_clocks_order_res", "data", xml)); }
        @Override Out ask() { return msg(false, "mgr_clocks_order_req"); }
    };
    private static final long TILES_ASK_MS = 15_000;
    /** Whether an order or a tile change isn't settled yet: call orderTick about once a second, or now and then once all are sent. */
    public synchronized boolean ordersPending() { return isUp() && (appOrder.pending() || tileOrder.pending() || faceOrder.pending() || expectedTiles != null); }
    /** Nothing left to send, only the watch's reports to wait for. */
    public synchronized boolean ordersSent() {
        for (OrderSync o : List.of(appOrder, tileOrder, faceOrder)) if (o.pending() && !o.sent()) return false;
        return true;
    }
    /** What to send now for setAppOrder, setTileOrder, setTiles and setFaceOrder (now: any clock in ms). */
    public synchronized List<Out> orderTick(long now) {
        List<Out> out = new ArrayList<>(); if (!isUp()) return out;
        out.addAll(appOrder.tick(now)); out.addAll(tileOrder.tick(now)); out.addAll(faceOrder.tick(now));
        if (expectedTiles != null) {
            if (tilesSentAt < 0) tilesSentAt = now;
            else if (OrderSync.askNow(now - tilesSentAt, tileAsks, TILES_ASK_MS)) { tileAsks++; out.add(msg(false, "mgr_widgets_order_req")); }
        }
        return out;
    }
    /** Sets the faces' order (every listed face, once), as Samsung's sendClockOrderXml; orderAnswered tells whether it took. False: refused. */
    public synchronized boolean setFaceOrder(List<String> packageNames) {
        if (!isUp() || faces.applyOrder(packageNames) == null) return false;
        faceOrder.set(packageNames); facesChanged();
        return true;
    }
    private boolean appsRefresh;
    /** Asks for the app list (names), the app order and the tile order; the icons only when one is missing. */
    public synchronized List<Out> refreshApps() {
        if (!isUp()) return new ArrayList<>();
        appsRefresh = true;
        List<Out> out = new ArrayList<>(List.of(msg(false, "mgr_apps_info_req", "locale", host.locale())));
        if (!appOrder.quiet()) out.add(msg(false, "mgr_apps_order_req"));   // else orderTick asks
        if (supportsTiles() && !tileOrder.quiet() && (expectedTiles == null || tileAsks >= OrderSync.ASKS)) out.add(msg(false, "mgr_widgets_order_req"));
        return out;
    }
    public boolean supportsTiles() { return "true".equalsIgnoreCase(features.get("support.widgets")); }
    /** Sets the app order (every app the watch listed, once; WatchApps.appOrderXml). False: refused. */
    public synchronized boolean setAppOrder(List<String> keys) {
        if (!isUp() || apps.appOrderXml(keys) == null) return false;
        appOrder.set(keys); appsChanged();
        return true;
    }
    /** Sets the tile order (every tile the watch listed, once; never when the watch disallows tile editing, or while tilesBusy with added or removed ones). False: refused. */
    public synchronized boolean setTileOrder(List<String> keys) {
        if (!isUp() || !supportsTiles() || expectedTiles != null || apps.tileOrderXml(keys) == null) return false;
        tileOrder.set(keys); appsChanged();
        return true;
    }
    /** Whether the watch is still taking a tile change: then no tile can be added or removed. */
    public synchronized boolean tilesBusy() { return expectedTiles != null || tileOrder.sent(); }
    /**
     * Sets a new tile list, as Samsung's tile editor saves it: the watch's tiles to keep (Tile.key, in
     * the order wanted; one left out is removed) and tiles to add (TileType.key). Refused (nothing) as
     * WatchApps.tileListXml refuses it, and while tilesBusy. The watch reports its list by itself; orderTick asks if it doesn't.
     */
    public synchronized List<Out> setTiles(List<String> keys) {
        if (!isUp() || !supportsTiles() || tilesBusy()) return new ArrayList<>();
        String xml = apps.tileListXml(keys); List<String> ids = xml == null ? null : apps.tileIds(keys);
        if (ids == null) return new ArrayList<>();
        tileOrder.cancel();                                      // a move not sent yet is in this list
        expectedTiles = ids; tileAsks = 0; tilesSentAt = -1;
        return List.of(tilesMsg(xml));
    }
    private Out tilesMsg(String xml) {                           // Samsung sends this one without deviceid
        guard("mgr_widgets_order_res");
        try { return new Out(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", xml).toString(), false); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    /**
     * Saves a Wi-Fi network on the watch, next to the ones it has (HOSTMANAGER.md §5.6). Encrypted, as it
     * holds the password. The watch sends no answer. Nothing if the network has a problem().
     */
    public synchronized List<Out> sendWifi(WifiNetwork n) {
        if (!isUp() || n.problem() != null) return new ArrayList<>();
        return List.of(msg(true, "mgr_wifi_networks_info_ind", "WifiData", n.xml()));
    }
    /** Asks the watch for its battery, storage and memory (read-only; HostManager's MGR_WEARABLE_SMART_MANAGER_REQ). */
    public synchronized List<Out> requestDeviceInfo() {
        if (!isUp()) return new ArrayList<>();
        return List.of(msg(false, "mgr_about_gear_battery_storage_ram_info_req"));
    }
    /**
     * Replaces the watch's quick replies and call-decline messages (HostManager.sendMessageListToWMS), in
     * this order. Blank entries are dropped and text is cut to {@link #MAX_TEMPLATE_CHARS}; too many entries
     * or an empty list is refused (returns nothing). The watch's built-in ids pass through unchanged.
     */
    public synchronized List<Out> setTextTemplates(List<String> quick, List<String> decline) {
        if (!isUp() || quick == null || decline == null) return new ArrayList<>();
        List<String> q = cleanTemplates(quick), d = cleanTemplates(decline);
        if (q.isEmpty() || d.isEmpty() || q.size() > MAX_QUICK_REPLIES || d.size() > MAX_CALL_DECLINES) return new ArrayList<>();
        quickReplies = Collections.unmodifiableList(q); callDeclines = Collections.unmodifiableList(d);
        return List.of(msg(false, "mgr_text_template_update_req", "quick_response", new JSONArray(q), "call_decline", new JSONArray(d)));
    }
    /** One of the watch's built-in replies (e.g. WDS_IME_MBODY_YES_M_TEMPLATE_ABB), shown in the watch's language. */
    public static boolean builtInTemplate(String s) { return s != null && s.matches("WDS_[A-Z0-9_]+"); }
    static List<String> cleanTemplates(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) {
            if (s == null) continue;
            String t = s.replaceAll("[\\r\\n\\t]+", " ").trim(); if (t.isEmpty()) continue;
            if (builtInTemplate(t)) { out.add(t); continue; }             // the watch's own ids are longer than 30: never cut
            if (t.codePointCount(0, t.length()) > MAX_TEMPLATE_CHARS) t = t.substring(0, t.offsetByCodePoints(0, MAX_TEMPLATE_CHARS));
            out.add(t);
        }
        return out;
    }
    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>(); if (a == null) return out;
        for (int i = 0; i < a.length(); i++) out.add(a.optString(i, ""));
        return out;
    }
    /** Samsung's request id format. */
    public static String newInstallRequestId() { return "requestId_" + System.currentTimeMillis(); }
    /** Stop waiting for an install (timeout, or the file couldn't be sent). */
    public void installAbandoned(String reqId) { pendingInstalls.remove(reqId); }

    /** Time zone, date/time, 12/24 h (TimeJSONReceiver). */
    public List<Out> timeSync() {
        TimeZone tz = host.zone(); long now = System.currentTimeMillis();
        SimpleDateFormat f = new SimpleDateFormat("yyyy MM dd HH mm ss", Locale.US); f.setTimeZone(tz);
        return List.of(
            msg(false, "mgr_sync_time_zone_req", "data", tz.getID(), "gmt", Long.toString(tz.getRawOffset()), "hometimezone", ""),
            msg(false, "mgr_only_sync_date_time_req", "datetime", f.format(new Date(now)), "datetimeepoch", Long.toString(now)),
            msg(false, "mgr_sync_time_1224_time", "data", host.is24h() ? "24" : "12"));
    }

    /** The "initial done" bundle: app/widget/clock order requests, then initial settings (secure). */
    private boolean initialSent;
    List<Out> initialDone() {
        initialSent = true;
        List<Out> out = new ArrayList<>();
        out.add(msg(false, "mgr_apps_order_req"));
        if ("true".equalsIgnoreCase(features.get("support.widgets"))) out.add(msg(false, "mgr_widgets_order_req"));
        out.add(msg(false, "mgr_clocks_order_req"));
        TimeZone tz = host.zone(); long now = System.currentTimeMillis();
        SimpleDateFormat f = new SimpleDateFormat("yyyy MM dd HH mm ss", Locale.US); f.setTimeZone(tz);
        out.add(msg(true, "mgr_sync_init_setting_req", "timezone", tz.getID(), "dateformat", host.dateFormat(), "date1224", host.is24h() ? "24" : "12",
                "datetime", f.format(new Date(now)), "autotimesync", host.autoTime(), "isfrominitial", true, "locale", host.locale(), "tablet", "false",
                "datetimeepoch", Long.toString(now), "safety", "false", "safety_cam", "1", "safety_voice", "1", "safety_declared", "0",
                "incomingCall", "false", "usingCamera", "false", "safetyVersion", 0, "dualModel", false,
                "LastCallForwardingAction", -1, "LastCallForwardingActionSim2", -1, "showautocfd", "false", "isautocallforward", "false",
                "callfwduseragreement", false, "gmt", Long.toString(tz.getRawOffset()), "screenOnOff", 1, "gestureDetail", 1, "smartreply", "true",
                "isRoaming", false, "show_noti_while_wearing_gear", true, "safety_delay", 0, "safety_silent_call", "0",
                "safety_silent_call_name", "0", "safety_silent_call_number", "0", "hometimezone", ""));
        return out;
    }

    /** Phone DeviceStatus XML (StatusParser schema; values per HostDevice). */
    public String hostStatusXml() {
        StringBuilder b = new StringBuilder("<DeviceStatus><device>");
        Xml.el(b, "deviceID", host.phoneBtMac()); Xml.el(b, "deviceName", host.phoneBtName()); Xml.el(b, "devicePlatform", "android");
        Xml.el(b, "devicePlatformVersion", host.release()); Xml.el(b, "deviceType", "Host"); Xml.el(b, "modelNumber", host.model());
        Xml.el(b, "swVersion", host.display()); Xml.el(b, "salesCode", ""); Xml.el(b, "countryCode", ""); Xml.el(b, "MCC", ""); Xml.el(b, "MNC", "");
        Xml.el(b, "SDKVersion", String.valueOf(host.sdk())); Xml.el(b, "Resolution", host.resolution());
        // Always there, empty for a phone (StatusParser): without it the Watch3 rejects the whole status for any vendor
        // but "LO" ("Fail to get tag: connectivity", "Status Retrival Fail") and applies none of deviceFeature.
        b.append("<connectivity/>");
        b.append("<deviceFeature>");
        String[][] f = { {"telephony","true"}, {"messaging","true"}, {"tablet","false"}, {"vendor", host.manufacturer()}, {"smartrelay", String.valueOf(host.smartRelaySupported())},
            {"safetyassistance","false"}, {"autolock","false"}, {"support.callforward","false"}, {"support.callforward.multisim","false"},
            {"support.callforward.primary","false"}, {"support.callforward.carrier","open"}, {"support.callforward.primarynum","none"},
            {"support.doublepressing.lastapp","true"}, {"support.texttemplate.default.vp1","true"}, {"support.app.nodisplay","true"},
            {"support.email.sync","false"},
            // echoes the watch's own release.version when it is "solis" (StatusUtils), else "unknown"
            {"release.version", "solis".equalsIgnoreCase(features.get("release.version")) ? "solis" : "unknown"},
            {"support.esim.activation","false"}, {"support.samsungpay","false"}, {"support.push","false"} };
        for (String[] kv : f) Xml.el(b, kv[0], kv[1]);
        return b.append("</deviceFeature><apps/></device></DeviceStatus>").toString();
    }
    /** Fresh token each connect (Samsung: millis + watch MAC chars shifted by 10) so the watch sends its full status. */
    String statusToken() {
        StringBuilder s = new StringBuilder(Long.toString(System.currentTimeMillis()));
        for (char c : watchMac.replace(":", "").toCharArray()) s.append((char) (c + 10));
        return s.toString();
    }
    void parseFeatures(String xml) {
        if (xml == null) return;
        Matcher pv = Pattern.compile("<devicePlatformVersion>([^<]*)</devicePlatformVersion>").matcher(xml);
        if (pv.find()) platformVersion = pv.group(1).trim();
        // per-app features: <featureN id="Messaging/ProtocolVer">2</featureN> inside each <app> (StatusParser)
        Matcher af = Pattern.compile("<(feature[0-9]*)\\s+id=\"([^\"]*)\"[^>]*>([^<]*)</\\1>").matcher(xml);
        while (af.find()) appFeatures.put(af.group(2), af.group(3).trim());
        int a = xml.indexOf("<deviceFeature>"), z = xml.indexOf("</deviceFeature>"); if (a < 0 || z < a) return;
        Matcher m = Pattern.compile("<([A-Za-z0-9_.\\-]+)>([^<]*)</\\1>").matcher(xml.substring(a, z));
        while (m.find()) features.put(m.group(1), m.group(2));
    }
    /** The watch's DeviceStatus platform version is at least major (e.g. 4 for Tizen 4.0); unknown = false. */
    public boolean platformAtLeast(int major) {
        if (platformVersion == null) return false;
        try { return Integer.parseInt(platformVersion.split("\\.")[0].trim()) >= major; } catch (Exception e) { return false; }
    }
    /** The tunnelled data is the watch's Samsung account app asking the phone to sign it in. */
    static boolean accountLoginRequest(String data) {
        try { return "samsung_account_login".equals(new JSONObject(data).optString("msgId")); }
        catch (Exception e) { return false; }
    }

    static String tunnel(String to, String inner) {
        try { JSONObject o = new JSONObject().put("msgId", "mgr_app_message_delivery_res"); if (to != null) o.put("to", to); o.put("data", inner); return o.toString(); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    public static byte[] bytes(Out o) { return o.json.getBytes(StandardCharsets.UTF_8); }
}

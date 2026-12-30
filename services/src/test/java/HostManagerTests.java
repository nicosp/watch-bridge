import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

public class HostManagerTests extends Checks {
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static final String MAC = "34:14:5F:00:11:22";

    static class Host implements HostManagerSession.Host {
        public String phoneBtMac() { return "AA:BB:CC:DD:EE:FF"; } public String phoneBtName() { return "Pixel & Co"; } public String model() { return "Pixel 9"; }
        public String release() { return "17"; } public String display() { return "BP1A"; } public int sdk() { return 37; } public String resolution() { return "1080x2400"; }
        public String manufacturer() { return "Google"; } public String locale() { return "en_GB"; } public TimeZone zone() { return TimeZone.getTimeZone("Europe/Athens"); }
        public boolean is24h() { return true; } public String dateFormat() { return "dd-MM-yyyy"; } public int autoTime() { return 1; }
        public int batteryPercent() { return 77; } public int dataNetwork() { return 2; } public long[] ntp() { return new long[]{ 11, 12 }; } public String hmVersion() { return "2.2.09.24012551"; }
        public int packageVersion(String p) { return "com.example.installed".equals(p) ? 42 : -1; }
    }
    /** Router harness: records what goes to the watch (un-framed) and the secure flag. */
    static final class Rec implements WatchRouter.Actions, WatchRouter.Replier {
        final HostManagerSession hm; final HmFraming.Reader rd = new HmFraming.Reader();
        Rec() { this(new HostManagerSession(MAC, new Host())); }
        Rec(HostManagerSession h) { hm = h; }
        HostManagerSession.State setupState;
        public void hostManagerSetupState(HostManagerSession.State st) { setupState = st; }
        final List<String> sent = new ArrayList<>(); final List<Boolean> secure = new ArrayList<>(); String stopped; final HmFraming.Reader outRd = new HmFraming.Reader();
        public HostManagerSession hostManagerSession() { return hm; } public HmFraming.Reader hostManagerReader() { return rd; }
        public void hostManagerStopped(String r) { stopped = r; }
        public void notificationPacket(NotificationCodec.In in) {} public void answerCall(boolean v) {} public void rejectCall(String n) {}
        public boolean startRinging(String t) { return true; } public void stopRinging() {} public void hostManager(String id, String j) {}
        public void pedometer(byte[] r) {} public void unhandled(String p, String w, byte[] b) {}
        public void reply(String p, byte[] b) { reply(p, b, true); }
        public void reply(String p, byte[] b, boolean sec) { byte[] j = outRd.accept(b); if (j != null) { sent.add(new String(j, StandardCharsets.UTF_8)); secure.add(sec); } }
        String last() { return sent.isEmpty() ? "" : sent.get(sent.size() - 1); }
        boolean sentId(String id) { for (String s : sent) if (s.contains("\"msgId\":\"" + id + "\"")) return true; return false; }
        int idx(String id) { for (int i = 0; i < sent.size(); i++) if (sent.get(i).contains("\"msgId\":\"" + id + "\"")) return i; return -1; }
    }
    static byte[] hm(String json) { return HmFraming.frame(u(json)).get(0); }

    /** A session past the connect sequence, for one message at a time. */
    static HostManagerSession connected() {
        HostManagerSession s = new HostManagerSession(MAC, new Host()); s.onConnected();
        s.onMessage("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}");
        s.onMessage("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}");
        s.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");
        return s;
    }
    static String msg(String id) { return new JSONObject().put("msgId", id).toString(); }

    /** The message table: simple answers, acks, and only exact ids (many start alike: mgr_noti_onoff_req, mgr_noti_onoff_res). */
    @Test public void messageTable() {
        HostManagerSession s = connected();
        ok("connected", s.state == HostManagerSession.State.CONNECTED);
        String[][] answers = { { "mgr_noti_indicator_req", "mgr_noti_indicator_res" }, { "mgr_datanetwork_monitor_req", "mgr_datanetwork_monitor_res" },
            { "mgr_account_info_req", "mgr_account_info_res" }, { "mgr_font_list_req", "mgr_font_list_res" }, { "mgr_tts_list_req", "mgr_tts_list_res" },
            { "mgr_noti_onoff_req", "mgr_noti_onoff_res" }, { "mgr_datanetwork_req", "mgr_datanetwork_res" } };
        for (String[] a : answers) {
            List<HostManagerSession.Out> out = s.onMessage(msg(a[0]));
            ok(a[0] + " -> " + a[1] + ", only", out.size() == 1 && a[1].equals(new JSONObject(out.get(0).json).getString("msgId")));
            for (String near : new String[]{ a[0] + "x", a[0] + "_req", a[0].substring(0, a[0].length() - 1), a[0].toUpperCase(Locale.ROOT) })
                ok(near + ": unknown, no answer", s.onMessage(msg(near)).isEmpty());
        }
        ok("mgr_account_info_req: no account", new JSONObject(s.onMessage(msg("mgr_account_info_req")).get(0).json).getString("result").equals("failure"));
        for (String ack : new String[]{ "mgr_app_user_agreement_res", "mgr_noti_screen_onoff_res", "mgr_noti_detail_gesture_res", "mgr_show_noti_while_wearing_gear_res",
                "mgr-smartrelay-res", "mgr_gps_changed_res", "mgr_wps_changed_res", "" })
            ok("ack '" + ack + "': no answer", s.onMessage(msg(ack)).isEmpty());
        ok("mgr_FeatureChange_req: stored, no answer", s.onMessage("{\"msgId\":\"mgr_FeatureChange_req\",\"feature\":\"f\",\"value\":true}").isEmpty() && "true".equals(s.features.get("f")));
        ok("mgr_watchface_icon_update_req: no answer", s.onMessage(msg("mgr_watchface_icon_update_req")).isEmpty());
        ok("still connected", s.state == HostManagerSession.State.CONNECTED);
    }

    @Test public void run() throws Exception {
        System.out.println("Framing (HMSAPSASocket):");
        byte[] one = HmFraming.frame(u("{\"msgId\":\"x\"}")).get(0);
        ok("single message = 00 00 + JSON", one[0] == 0 && one[1] == 0 && new String(one, 2, one.length - 2, StandardCharsets.UTF_8).equals("{\"msgId\":\"x\"}"));
        byte[] big = new byte[150000]; Arrays.fill(big, (byte) 'a');
        List<byte[]> parts = HmFraming.frame(big);
        ok("150000 B -> 3 chunks, LE headers: idx<<2 | frag | last", parts.size() == 3 && (parts.get(0)[0] & 0xFF) == ((1 << 2) | 1) && (parts.get(2)[0] & 0xFF) == ((3 << 2) | 3) && parts.get(0).length == 65529);
        HmFraming.Reader r = new HmFraming.Reader(); byte[] got = null; for (byte[] p : parts) got = r.accept(p);
        ok("reassembled", got != null && got.length == 150000);
        HmFraming.Reader r2 = new HmFraming.Reader(); r2.accept(parts.get(0));
        ok("out-of-order fragment -> dropped with error", r2.accept(parts.get(2)) == null && r2.lastError != null);

        System.out.println("Connect sequence (already set-up watch):");
        Rec x = new Rec(); WatchRouter w = new WatchRouter(x, x);
        w.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        ok("phone speaks first: watch_info_req (plain) with btMac/hmVer/locale/fbe_mode", x.last().contains("\"msgId\":\"mgr_watch_info_req\"") && !x.secure.get(0)
            && x.last().contains("\"deviceid\":\"" + MAC + "\"") && x.last().contains("\"hmVer\":\"2.2.09.24012551\"") && x.last().contains("\"fbe_mode\":\"disable\"")
            && x.last().contains("\"watchResourceTransferDone\":false"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"model_name\":\"SM-R840\",\"is_initialed_watch\":false,\"sync_required\":0}"));
        ok("watch_info_res -> wearable_status_req type connect + fresh token", x.last().contains("mgr_wearable_status_req") && x.last().contains("\"type\":\"connect\"")
            && x.last().matches(".*\"timestamp\":\"\\d{13}[^\"]{12}\".*"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_status_res\",\"data\":\"<DeviceStatus><device><deviceFeature><support.widgets>true</support.widgets><voicecall>true</voicecall></deviceFeature></device></DeviceStatus>\"}"));
        ok("watch deviceFeature parsed", "true".equals(x.hm.features.get("support.widgets")) && "true".equals(x.hm.features.get("voicecall")));
        int n = x.sent.size();
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_status_req\",\"type\":\"connect\"}"));
        ok("host_status_req -> host_status_res SECURE with DeviceStatus XML (escaped name)", x.sent.size() == n + 1 && x.last().contains("mgr_host_status_res") && x.secure.get(n)
            && new JSONObject(x.last()).getString("data").contains("<deviceType>Host</deviceType>")
            && new JSONObject(x.last()).getString("data").contains("<deviceName>Pixel &amp; Co</deviceName>") && x.last().contains("\"preinstalled\":\"true\""));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
        ok("status_exchange_done (sync 0) -> ready_for_restore_req (no reset prompt)", x.last().contains("mgr_wearable_ready_for_restore_req"));
        n = x.sent.size();
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
        ok("ready_for_restore_res -> CONNECTED", x.hm.state == HostManagerSession.State.CONNECTED);
        ok("then time zone, date/time, 12/24", x.idx("mgr_sync_time_zone_req") >= n && x.sent.get(x.idx("mgr_sync_time_zone_req")).replace("\\/", "/").contains("\"data\":\"Europe/Athens\"")   // Android's org.json escapes "/" (as Samsung's app does)
            && x.idx("mgr_only_sync_date_time_req") > 0 && x.sent.get(x.idx("mgr_sync_time_1224_time")).contains("\"data\":\"24\""));
        int relayIdx = x.idx("mgr-smartrelay-req");
        ok("then smart relay off, plain (no support on this host)", relayIdx > 0 && !x.secure.get(relayIdx) && x.sent.get(relayIdx).contains("\"value\":\"off\""));
        ok("smart relay switch while connected -> mgr-smartrelay-req", x.hm.smartRelayChanged().size() == 1);
        ok("device status says smartrelay false", x.hm.hostStatusXml().contains("<smartrelay>false</smartrelay>"));
        String hs = x.hm.hostStatusXml();
        ok("device status has a connectivity section before deviceFeature (the Watch3 needs it)", hs.contains("<connectivity/>") && hs.indexOf("<connectivity/>") < hs.indexOf("<deviceFeature>"));
        HostManagerSession relay = new HostManagerSession(MAC, new Host() {
            public boolean smartRelaySupported() { return true; } public boolean smartRelayOn() { return true; } });
        ok("supported: device status says smartrelay true", relay.hostStatusXml().contains("<smartrelay>true</smartrelay>"));
        ok("not connected: nothing sent on a switch change", relay.smartRelayChanged().isEmpty());
        List<HostManagerSession.Out> wps = x.hm.phoneWpsChanged(false), gps = x.hm.phoneGpsChanged(true);
        org.json.JSONObject wj = new org.json.JSONObject(wps.get(0).json), gj = new org.json.JSONObject(gps.get(0).json);
        ok("network location switched off -> mgr_wps_changed_req, plain, boolean wps", wps.size() == 1 && !wps.get(0).secure && wj.length() == 3
            && "mgr_wps_changed_req".equals(wj.getString("msgId")) && MAC.equals(wj.getString("deviceid")) && Boolean.FALSE.equals(wj.get("wps")));
        ok("GPS switched on -> mgr_gps_changed_req, plain, boolean gps", gps.size() == 1 && !gps.get(0).secure && gj.length() == 3
            && "mgr_gps_changed_req".equals(gj.getString("msgId")) && MAC.equals(gj.getString("deviceid")) && Boolean.TRUE.equals(gj.get("gps")));
        ok("not connected: no location switch messages", relay.phoneWpsChanged(true).isEmpty() && relay.phoneGpsChanged(true).isEmpty());
        ok("the watch's acks are taken quietly", x.hm.onMessage("{\"msgId\":\"mgr_wps_changed_res\",\"deviceid\":\"" + MAC + "\",\"result\":\"success\"}").isEmpty());
        ok("then initial-done: apps, widgets (feature on), clocks order", x.idx("mgr_apps_order_req") > 0 && x.idx("mgr_widgets_order_req") > 0 && x.idx("mgr_clocks_order_req") > 0);
        int si = x.idx("mgr_sync_init_setting_req");
        ok("then sync_init_setting_req SECURE with timezone/locale/24h", si > 0 && x.secure.get(si) && x.sent.get(si).contains("\"isfrominitial\":true")
            && x.sent.get(si).contains("\"locale\":\"en_GB\"") && x.sent.get(si).contains("\"date1224\":\"24\""));

        System.out.println("Watch requests during normal use:");
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_validate_hostpackage_req\",\"packagename\":\"com.example.installed\"}"));
        ok("validate host package: installed", x.last().contains("mgr_validate_hostpackage_res") && x.last().contains("\"installed\":true") && x.last().contains("\"versioncode\":42") && x.last().contains("\"packagename\":\"com.example.installed\""));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_validate_hostpackage_req\",\"packagename\":\"com.example.missing\"}"));
        ok("validate host package: missing", x.last().contains("\"installed\":false") && x.last().contains("\"versioncode\":-1"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_systemtime_req\",\"t1\":123}")); ok("systemtime -> t1 echo + t2/t3", x.last().contains("mgr_systemtime_res") && x.last().contains("\"t1\":123") && x.last().contains("\"t3\":"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_time_req\",\"t1\":5}")); ok("time_req -> with NTP times", x.last().contains("mgr_time_res") && x.last().contains("\"ntp_t2\":11"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_battery_level_req\"}")); ok("phone battery", x.last().contains("\"battery_level\":77"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_datanetwork_req\"}")); ok("data network (2 = wifi)", x.last().contains("mgr_datanetwork_res") && x.last().contains("\"data\":2"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_user_agreement_req\",\"S-Voice\":false}")); ok("user agreement ack", x.last().contains("mgr_app_user_agreement_res"));
        n = x.sent.size(); w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_auto_sync_date_time\"}")); ok("auto_sync_date_time -> tz + date + 12/24", x.sent.size() == n + 3);
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"x.app\",\"data\":\"{\\\"msgId\\\":\\\"samsung_connect_eula_state_req\\\"}\"}"));
        ok("EULA-state tunnel -> result 0 to the sender", x.last().contains("mgr_app_message_delivery_res") && x.last().contains("\"to\":\"x.app\"") && x.last().contains("samsung_connect_eula_state_res"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"com.samsung.w-home\",\"data\":\"{\\\"msgId\\\":\\\"mgr_launch_watchface_req\\\"}\"}"));
        ok("Edit on phone (home) -> host delivery of mgr_launch_watchface_res success", x.last().contains("\"msgId\":\"mgr_host_message_delivery_req\"")
            && x.last().contains("mgr_launch_watchface_res") && x.last().contains("success") && !x.last().contains("\"to\""));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"x\",\"data\":\"{\\\"msgId\\\":\\\"mgr_launch_watchface_s_req\\\"}\"}"));
        ok("Edit on phone (settings) -> mgr_launch_watchface_s_res", x.last().contains("mgr_launch_watchface_s_res"));
        w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"com.samsung.tizen.samsung-account.ui\",\"data\":\"{\\\"msgId\\\" : \\\"samsung_account_login\\\"}\"}"));
        ok("account sign-in request -> \"not available\" (result 0) to the sender, no account data",
            x.last().contains("mgr_app_message_delivery_res") && x.last().contains("\"to\":\"com.samsung.tizen.samsung-account.ui\"")
            && x.last().contains("samsung_account_login") && x.last().contains("result") && !x.last().contains("dsc") && !x.last().contains("userid"));
        n = x.sent.size(); w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"x\",\"data\":\"{\\\"msgId\\\":\\\"samsung_account_login_info\\\"}\"}"));
        ok("account login-info request: no answer", x.sent.size() == n);
        n = x.sent.size(); w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_app_message_delivery_req\",\"from\":\"x\",\"data\":\"{\\\"msgId\\\":\\\"mgr_hide_apps_res\\\"}\"}"));
        ok("other tunnelled messages: no answer", x.sent.size() == n);
        n = x.sent.size(); w.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_something_new\"}")); ok("unknown msgId ignored", x.sent.size() == n);

        System.out.println("Other paths:");
        Rec y = new Rec(); WatchRouter wy = new WatchRouter(y, y); wy.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wy.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"is_initialed_watch\":true}"));
        n = y.sent.size(); wy.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_status_req\"}"));
        ok("RESET watch -> stop, alert user, send nothing more", y.stopped != null && y.hm.state == HostManagerSession.State.STOPPED_RESET && y.sent.size() == n);
        Rec s1 = new Rec(); WatchRouter w1 = new WatchRouter(s1, s1); w1.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        w1.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":1}"));
        w1.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\"}"));
        ok("sync_required 1 -> apps_info_req first (not ready yet)", s1.last().contains("mgr_apps_info_req") && !s1.sentId("mgr_wearable_ready_for_restore_req"));
        w1.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_info_res\"}")); ok("apps_info_res -> icons (sync all)", s1.sentId("mgr_apps_icon_req") && s1.sent.get(s1.idx("mgr_apps_icon_req")).contains("\"sync\":\"all\""));
        w1.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_icon_res\"}")); ok("icons -> initial done (sync_init_setting)", s1.sentId("mgr_sync_init_setting_req"));
        w1.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_sync_init_setting_res\",\"noti_onoff\":1}")); ok("init settings res -> ready_for_restore now", s1.sentId("mgr_wearable_ready_for_restore_req") && s1.hm.watchSettings != null);
        Rec fr = new Rec(); WatchRouter wf = new WatchRouter(fr, fr); wf.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        byte[][] pieces = HmFraming.frame(u("{\"msgId\":\"mgr_watch_info_res\",\"pad\":\"" + "x".repeat(70000) + "\"}")).toArray(new byte[0][]);
        for (byte[] pc : pieces) wf.route(WatchRouter.P_HOSTMANAGER, pc);
        ok("fragmented watch message reassembled and handled", pieces.length == 2 && fr.last().contains("mgr_wearable_status_req"));

        System.out.println("Never-send list (HOSTMANAGER.md section 6):");
        boolean all = true;
        for (String d : new String[]{ "mgr_factory_reset_device_req", "mgr_reset_device_req", "mgr_reactivationlock_set_req", "MGR_REACTIVATIONLOCK_UNLOCK_REQ",
                "mgr_lock_device_req", "samsung_account_logout", "mgr_3g_connection_setting_req", "mgr_restore_start", "bnr_delete_device", "mgr_esim2ModifyProfile_req",
                "mgr_wearable_auto_pairing_req", "mgr_setupwizard_eula_finished_req", "mgr_fmm_set_config_req" })
            try { HostManagerSession.guard(d); all = false; } catch (SecurityException e) { }
        ok("guard refuses every dangerous msgId (case-insensitive, prefixes)", all);
        boolean clean = true; for (Rec z : new Rec[]{ x, y, s1, fr }) for (String m : z.sent) for (String d : HostManagerSession.FORBIDDEN) clean &= !m.contains("\"msgId\":\"" + d + "\"");
        ok("nothing dangerous was sent in any flow above", clean);
        boolean safe = true; try { HostManagerSession.guard("mgr_sync_init_setting_req"); HostManagerSession.guard("mgr_watch_info_req"); } catch (SecurityException e) { safe = false; }
        ok("normal messages pass the guard", safe);

        System.out.println("Find my watch (HMMessage MGR_FIND_MY_WATCH_*):");
        HostManagerSession fw = new HostManagerSession(MAC, new Host());
        JSONObject fs = new JSONObject(fw.findWatchStart(180).get(0).json), fp = new JSONObject(fw.findWatchStop().get(0).json);
        ok("start: mgr-startalert-rsq, all strings (alertTime 180, callstate false, deviceid)", "mgr-startalert-rsq".equals(fs.getString("msgId"))
            && "180".equals(fs.get("alertTime")) && "false".equals(fs.get("callstate")) && MAC.equals(fs.get("deviceid")) && fs.length() == 4);
        ok("stop: mgr-stopalert-rsq, reason int 0, deviceid", "mgr-stopalert-rsq".equals(fp.getString("msgId"))
            && Integer.valueOf(0).equals(fp.get("reason")) && MAC.equals(fp.get("deviceid")) && fp.length() == 3);
        ok("not secure (as the other host-manager settings)", !fw.findWatchStart(180).get(0).secure && !fw.findWatchStop().get(0).secure);

        System.out.println("Store \"Show on phone\" (mgr_install_host_app_req):");
        ok("GearApps://Watch -> Galaxy Store's watch faces", "samsungapps://GearMain/6".equals(HostManagerSession.storeLink("GearApps://Watch")));
        ok("GearApps://App -> Galaxy Store's watch apps", "samsungapps://GearMain/0".equals(HostManagerSession.storeLink("GearApps://App")));
        ok("market:// and samsungapps:// stay as they are", "market://details?id=com.example.app".equals(HostManagerSession.storeLink("market://details?id=com.example.app"))
            && "samsungapps://ProductDetail/com.example.app".equals(HostManagerSession.storeLink("samsungapps://ProductDetail/com.example.app")));
        ok("other links and none: nothing to open", HostManagerSession.storeLink("intent://x") == null && HostManagerSession.storeLink("http://example.com") == null && HostManagerSession.storeLink(null) == null);
        Rec st = new Rec(); WatchRouter wst = new WatchRouter(st, st); wst.onServiceConnected(WatchRouter.P_HOSTMANAGER); int bst = st.sent.size();
        wst.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_install_host_app_req\",\"pkg_name\":\"com.samsung.gearstore\",\"download_type\":\"gear\",\"deeplink_url\":\"GearApps://App\"}"));
        ok("the watch gets mgr_install_host_app_res result true", st.sent.size() == bst + 1 && st.sent.get(bst).contains("\"mgr_install_host_app_res\"") && st.sent.get(bst).contains("\"result\":\"true\""));

        System.out.println("First-time setup of a new watch (OOBE.md §7):");
        String fresh = "{\"msgId\":\"mgr_watch_info_res\",\"model_name\":\"SM-R840\",\"android_version\":\"5.5.0.2\",\"is_initialed_watch\":true,\"sync_required\":1,\"isReactivationlocked\":false}";
        Rec n0 = new Rec(); WatchRouter wn0 = new WatchRouter(n0, n0); wn0.onServiceConnected(WatchRouter.P_HOSTMANAGER); int b0 = n0.sent.size();
        wn0.route(WatchRouter.P_HOSTMANAGER, hm(fresh));
        ok("normal mode + factory watch: STOPPED_RESET, nothing sent", n0.hm.state == HostManagerSession.State.STOPPED_RESET && n0.sent.size() == b0 && n0.stopped != null);
        ok("normal mode + factory watch: the app may offer setup", n0.hm.canOfferSetup());
        Rec nl = new Rec(); WatchRouter wnl = new WatchRouter(nl, nl); wnl.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wnl.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace("\"isReactivationlocked\":false", "\"isReactivationlocked\":true")));
        ok("normal mode + factory watch with Reactivation Lock on: stopped, setup not offered", nl.hm.state == HostManagerSession.State.STOPPED_RESET && !nl.hm.canOfferSetup());

        Rec lk = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter wl = new WatchRouter(lk, lk); wl.onServiceConnected(WatchRouter.P_HOSTMANAGER); int b1 = lk.sent.size();
        wl.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace("\"isReactivationlocked\":false", "\"isReactivationlocked\":true")));
        wl.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_status_req\",\"type\":\"connect\"}"));
        ok("setup mode + Reactivation Lock on: STOPPED_LOCKED, silent afterwards", lk.hm.state == HostManagerSession.State.STOPPED_LOCKED && lk.sent.size() == b1 && lk.stopped.contains("Reactivation Lock"));
        Rec uk = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter wu = new WatchRouter(uk, uk); wu.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wu.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace(",\"isReactivationlocked\":false", "")));
        ok("lock state not reported: refused by default", uk.hm.state == HostManagerSession.State.STOPPED_LOCKED);
        Rec uk2 = new Rec(new HostManagerSession(MAC, new Host(), true, true)); WatchRouter wu2 = new WatchRouter(uk2, uk2); wu2.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wu2.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace(",\"isReactivationlocked\":false", "")));
        ok("lock state not reported + compatibility override: proceeds", uk2.hm.state == HostManagerSession.State.OOBE_EXCHANGE);

        Rec ob = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter wo = new WatchRouter(ob, ob);
        wo.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wo.route(WatchRouter.P_HOSTMANAGER, hm(fresh));
        ok("setup mode + factory watch: OOBE starts with wearable_status_req", ob.hm.oobe && ob.last().contains("mgr_wearable_status_req"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_status_res\",\"data\":\"<DeviceStatus><device><deviceFeature></deviceFeature></device></DeviceStatus>\"}"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_status_req\",\"type\":\"connect\"}"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
        ok("OOBE: ready_for_restore right after status_exchange_done (whatever sync_required)", ob.last().contains("mgr_wearable_ready_for_restore_req") && !ob.sentId("mgr_apps_info_req"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
        ok("OOBE: time sync, then apps_info (sync_required 1)", ob.sentId("mgr_sync_time_zone_req") && ob.last().contains("mgr_apps_info_req"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_info_res\"}"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_icon_res\"}"));
        ok("OOBE: icons -> initial settings (secure, isfrominitial)", ob.sentId("mgr_sync_init_setting_req") && ob.secure.get(ob.idx("mgr_sync_init_setting_req")) && ob.sent.get(ob.idx("mgr_sync_init_setting_req")).contains("\"isfrominitial\":true"));
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_sync_init_setting_res\"}"));
        ok("OOBE: waits for the user; nothing that ends setup was sent", ob.hm.state == HostManagerSession.State.OOBE_WAIT_USER && ob.setupState == HostManagerSession.State.OOBE_WAIT_USER
            && !ob.sentId("mgr_setupwizard_eula_finished_req") && !ob.sentId("mgr_app_user_agreement_req"));
        int b2 = ob.sent.size();
        wo.hostManagerSend(ob.hm.oobeFinish());
        ok("user confirmed: user agreement (no diagnostics/HERE) then eula_finished {isOld:1, btMac}", ob.sent.size() == b2 + 2
            && ob.sent.get(b2).contains("\"msgId\":\"mgr_app_user_agreement_req\"") && ob.sent.get(b2).contains("\"ErrorLog\":false") && ob.sent.get(b2).contains("\"HERE\":false") && ob.sent.get(b2).contains("\"S-Voice\":true")
            && ob.sent.get(b2 + 1).contains("\"msgId\":\"mgr_setupwizard_eula_finished_req\"") && ob.sent.get(b2 + 1).contains("\"isOld\":1") && ob.sent.get(b2 + 1).contains("\"btMac\""));
        int b3 = ob.sent.size(); wo.hostManagerSend(ob.hm.oobeFinish());
        ok("finish is one-shot", ob.sent.size() == b3);
        boolean reuse; try { ob.hm.checkOutgoing("mgr_setupwizard_eula_finished_req"); reuse = true; } catch (SecurityException e) { reuse = false; }
        ok("the release is consumed: eula_finished forbidden again", !reuse);
        wo.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_setupwizard_eula_finished_res\",\"isOld\":1}"));
        ok("watch confirmed: OOBE_DONE", ob.hm.state == HostManagerSession.State.OOBE_DONE && !ob.hm.oobe && ob.setupState == HostManagerSession.State.OOBE_DONE);
        ok("after setup the same link counts as connected", ob.hm.connected());
        boolean resetOk; try { ob.hm.checkOutgoing("mgr_reset_device_req"); resetOk = true; } catch (SecurityException e) { resetOk = false; }
        ok("factory reset still forbidden in setup mode", !resetOk);
        boolean otherWatch; try { new HostManagerSession(MAC, new Host(), true, false).checkOutgoing("mgr_setupwizard_eula_finished_req"); otherWatch = true; } catch (SecurityException e) { otherWatch = false; }
        ok("no release without oobeFinish (other sessions)", !otherWatch);
        Rec early = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter we = new WatchRouter(early, early); we.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        we.route(WatchRouter.P_HOSTMANAGER, hm(fresh));
        ok("finish before the data exchange is done: refused", early.hm.oobeFinish().isEmpty());

        Rec set = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter ws = new WatchRouter(set, set); ws.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        ws.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"is_initialed_watch\":false,\"sync_required\":0}"));
        ok("setup mode but the watch is already set up: normal mode, no OOBE", !set.hm.oobe && set.hm.state == HostManagerSession.State.WAIT_STATUS_EXCHANGE && set.hm.oobeFinish().isEmpty());
        Rec sy0 = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter w0 = new WatchRouter(sy0, sy0); w0.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        w0.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace("\"sync_required\":1", "\"sync_required\":0")));
        w0.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
        w0.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
        ok("OOBE with sync_required 0: straight to initial settings", sy0.sentId("mgr_sync_init_setting_req") && !sy0.sentId("mgr_apps_info_req"));
        Rec ic = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter wi = new WatchRouter(ic, ic); wi.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        wi.route(WatchRouter.P_HOSTMANAGER, hm(fresh)); wi.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
        wi.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
        wi.hostManagerSend(ic.hm.oobeIconTimeout());
        ok("icons never come: timeout moves on to initial settings", ic.sentId("mgr_sync_init_setting_req"));

        System.out.println("Watch versions and older firmware:");
        {   // user agreement form by Tizen version (SettingsJSONReceiver.sendJsonUserAgreementRequestToGear)
            for (String[] v : new String[][]{ {"2.3.2", "legacy"}, {"", "legacy"}, {"x.y", "legacy"}, {"3.0", "new"}, {"5.5.0.2", "new"} }) {
                Rec vr = new Rec(new HostManagerSession(MAC, new Host(), true, false)); WatchRouter vw = new WatchRouter(vr, vr); vw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
                vw.route(WatchRouter.P_HOSTMANAGER, hm(fresh.replace("\"5.5.0.2\"", "\"" + v[0] + "\"").replace("\"sync_required\":1", "\"sync_required\":0")));
                vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
                vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
                vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_sync_init_setting_res\"}"));
                int vbefore = vr.sent.size(); for (HostManagerSession.Out o : vr.hm.oobeFinish()) vr.sent.add(o.json);
                String ag = vr.sent.size() > vbefore ? vr.sent.get(vbefore) : "";
                boolean legacy = ag.contains("\"S-Voice\":true") && ag.contains("\"FMD&FMG\":false") && ag.contains("\"ErrorLog\":false") && !ag.contains("HERE") && !ag.contains("\"data\"");
                boolean nested = ag.contains("\"data\":{") && ag.contains("\"HERE\":false");
                ok("user agreement for Tizen \"" + v[0] + "\": " + v[1] + " form", "legacy".equals(v[1]) ? legacy : nested);
            }
        }
        {   // mgr_first_connection_res {data:true}: same safety stop as is_initialed_watch
            Rec vr = new Rec(); WatchRouter vw = new WatchRouter(vr, vr); vw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"model_name\":\"SM-R760\",\"sync_required\":0}"));
            int vb = vr.sent.size();
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_first_connection_res\",\"data\":true}"));
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_host_status_req\",\"type\":\"connect\"}"));
            ok("first_connection_res true in normal mode: STOPPED_RESET, silent afterwards", vr.hm.state == HostManagerSession.State.STOPPED_RESET && vr.sent.size() == vb && vr.stopped != null);
            Rec vf = new Rec(); WatchRouter vwf = new WatchRouter(vf, vf); vwf.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            vwf.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
            vwf.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_first_connection_res\",\"data\":false}"));
            ok("first_connection_res false: carries on", vf.hm.state == HostManagerSession.State.WAIT_STATUS_EXCHANGE);
        }
        {   // standalone LTE watch: no status request, stop with a message
            Rec vr = new Rec(); WatchRouter vw = new WatchRouter(vr, vr); vw.onServiceConnected(WatchRouter.P_HOSTMANAGER); int vb = vr.sent.size();
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0,\"standalone_mode\":1}"));
            ok("standalone_mode 1: STOPPED_STANDALONE, no wearable_status_req", vr.hm.state == HostManagerSession.State.STOPPED_STANDALONE && vr.sent.size() == vb && vr.stopped != null && vr.stopped.contains("standalone"));
        }
        {   // sync_required 2: initial done right after apps_info_res, not after the icons
            Rec vr = new Rec(); WatchRouter vw = new WatchRouter(vr, vr); vw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":2}"));
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_info_res\"}"));
            ok("sync_required 2: icons requested and initial settings sent without waiting", vr.sentId("mgr_apps_icon_req") && vr.sentId("mgr_sync_init_setting_req"));
            int vn = vr.sent.size(); vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_icon_res\"}"));
            ok("sync_required 2: the icons arriving later don't repeat it", vr.sent.size() == vn);
            Rec vq = new Rec(); WatchRouter vwq = new WatchRouter(vq, vq); vwq.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            vwq.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":1}"));
            vwq.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
            vwq.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_apps_info_res\"}"));
            ok("sync_required 1: still waits for the icons", !vq.sentId("mgr_sync_init_setting_req"));
        }
        {   // acks and replies the watch may ask for
            Rec vr = new Rec(); WatchRouter vw = new WatchRouter(vr, vr);
            String[][] cases = { {"mgr_noti_onoff_req", "mgr_noti_onoff_res"}, {"mgr_setting_mobile_network_state_req", "mgr_setting_mobile_network_state_res"},
                {"mgr_wapps_list_req", "mgr_wapps_list_res"}, {"mgr_font_list_req", "mgr_font_list_res"}, {"mgr_tts_list_req", "mgr_tts_list_res"},
                {"mgr_clocks_list_req", "mgr_clocks_list_res"}, {"mgr_update_appinfo_after_sync_locale_req", "mgr_update_appinfo_after_sync_locale_res"} };
            boolean vall = true;
            for (String[] c : cases) { vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"" + c[0] + "\",\"value\":1}")); vall &= vr.last().contains("\"msgId\":\"" + c[1] + "\""); }
            ok("acks and list/locale replies sent", vall);
            ok("mobile network ack is secure, list replies plain with result/reason", vr.secure.get(vr.idx("mgr_setting_mobile_network_state_res"))
                && !vr.secure.get(vr.idx("mgr_wapps_list_res")) && vr.sent.get(vr.idx("mgr_wapps_list_res")).contains("\"result\":\"success\"") && vr.sent.get(vr.idx("mgr_wapps_list_res")).contains("\"reason\":0"));
            ok("locale reply carries the phone locale", vr.last().contains("\"locale\":\"en_GB\""));
        }
        {   // the watch'vs DeviceStatus: release.version echo, platform version and per-app features
            HostManagerSession vs = new HostManagerSession(MAC, new Host());
            vs.onMessage("{\"msgId\":\"mgr_wearable_status_res\",\"data\":\"<DeviceStatus><device><devicePlatformVersion>3.0.0.2</devicePlatformVersion>"
                + "<deviceFeature><release.version>SOLIS</release.version><support.widgets>TRUE</support.widgets></deviceFeature>"
                + "<apps><app><name>Messages</name><features><feature1 id=\\\"Messaging/ProtocolVer\\\">2</feature1></features></app></apps></device></DeviceStatus>\"}");
            ok("release.version solis echoed in host status", vs.hostStatusXml().contains("<release.version>solis</release.version>"));
            ok("platform version and app features parsed", "3.0.0.2".equals(vs.platformVersion) && vs.platformAtLeast(3) && !vs.platformAtLeast(4)
                && "2".equals(vs.appFeatures.get("Messaging/ProtocolVer")));
            ok("default release.version unknown", new HostManagerSession(MAC, new Host()).hostStatusXml().contains("<release.version>unknown</release.version>"));
        }
        {   // phone settings changed while connected
            Rec vr = new Rec(); WatchRouter vw = new WatchRouter(vr, vr); vw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
            ok("no setting pushes before the connection is set up", vr.hm.phoneTimeZoneChanged().isEmpty() && vr.hm.phoneLocaleChanged().isEmpty());
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
            vw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
            List<HostManagerSession.Out> tz = vr.hm.phoneTimeZoneChanged(), dt = vr.hm.phoneDateTimeChanged(), lc = vr.hm.phoneLocaleChanged();
            ok("time zone change -> time zone only; time change -> date/time + 12/24; locale -> only_sync_locale",
               tz.size() == 1 && tz.get(0).json.contains("mgr_sync_time_zone_req") && dt.size() == 2 && dt.get(0).json.contains("mgr_only_sync_date_time_req")
               && dt.get(1).json.contains("mgr_sync_time_1224_time") && lc.size() == 1 && lc.get(0).json.contains("\"msgId\":\"mgr_only_sync_locale_req\"") && lc.get(0).json.contains("\"data\":\"en_GB\""));
        }
        {   // installing a package file (docs/services/INSTALL.md)
            Rec ir = new Rec(); WatchRouter iw = new WatchRouter(ir, ir); iw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            boolean refused = false;
            try { ir.hm.installRequest("/data/x/tizenapp_1_face.tpk", "requestId_1", HostManagerSession.FROM_STORE); } catch (IllegalStateException e) { refused = true; }
            ok("install before the connection is set up: refused", refused);
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
            final List<String> ev = new ArrayList<>();
            ir.hm.installs = new HostManagerSession.Installs() {
                public void sendFile(String id) { ev.add("send:" + id); }
                public void finished(String id, boolean ok, int rc, String err, String pkg, boolean face) { ev.add("done:" + id + ":" + ok + ":" + rc + ":" + err + ":" + pkg + ":" + face); }
            };
            List<HostManagerSession.Out> req = ir.hm.installRequest("/data/x/tizenapp_1_face.tpk", "requestId_1", HostManagerSession.FROM_STORE);
            JSONObject j = new JSONObject(req.get(0).json);
            ok("install_req: plain, Samsung's fields (\"null\" package/appData, from 1, phone path, reqID)", req.size() == 1 && !req.get(0).secure
                && "mgr_wapps_install_req".equals(j.getString("msgId")) && MAC.equals(j.getString("deviceid")) && "null".equals(j.getString("packageName"))
                && "null".equals(j.getString("appData")) && j.getInt("from_where") == 1 && "/data/x/tizenapp_1_face.tpk".equals(j.getString("filePath")) && "requestId_1".equals(j.getString("reqID")));
            ok("request id format", HostManagerSession.newInstallRequestId().matches("requestId_\\d+"));
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_data_req\",\"result\":\"requestId_9\",\"reason\":0}"));
            ok("data_req for someone else's request: ignored", ev.isEmpty());
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_data_req\",\"result\":\"requestId_1\",\"reason\":0}"));
            ok("data_req for ours -> send the file", ev.equals(List.of("send:requestId_1")));
            int nSent = ir.sent.size();
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_res\",\"returncode\":1,\"reqId\":\"\",\"packagename\":\"auto.update\"}"));
            ok("install_res without our id (an auto-update): ignored", ev.size() == 1 && ir.sent.size() == nSent);
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_res\",\"returncode\":1,\"reqId\":\"requestId_1\",\"packagename\":\"com.example.face\",\"isclock\":true}"));
            ok("install_res ok -> finished(ok, package, face) + apps_order_req", ev.get(1).equals("done:requestId_1:true:1::com.example.face:true") && ir.last().contains("\"msgId\":\"mgr_apps_order_req\""));
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_res\",\"returncode\":1,\"reqId\":\"requestId_1\"}"));
            ok("a second answer for the same request: ignored", ev.size() == 2);
            ir.hm.installRequest("/data/x/tizenapp_2_app.wgt", "requestId_2", HostManagerSession.FROM_STORE);
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_res\",\"returncode\":\"0\",\"reqId\":\"requestId_2\",\"errorcode\":\"7012\"}"));
            ok("install_res failure -> finished(false, the watch's code)", ev.get(2).equals("done:requestId_2:false:0:7012:null:false"));
            ir.hm.installRequest("/data/x/tizenapp_3.tpk", "requestId_3", HostManagerSession.FROM_STORE);
            ir.hm.installAbandoned("requestId_3");
            iw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_install_data_req\",\"result\":\"requestId_3\"}"));
            ok("abandoned request: the watch's data_req is ignored", ev.size() == 3);
        }
        {   // watch faces: list, order, icons, current, switching
            Rec wfR = new Rec(); WatchRouter wfW = new WatchRouter(wfR, wfR); wfW.onServiceConnected(WatchRouter.P_HOSTMANAGER);
            final int[] changed = { 0 }; wfR.hm.facesChanged = () -> changed[0]++;
            ok("faces before the connection: nothing to send", wfR.hm.refreshFaces().isEmpty() && wfR.hm.setFace("x").isEmpty());
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0,\"watchface\":\"com.a\"}"));
            ok("watch_info_res watchface -> current face", "com.a".equals(wfR.hm.faces.current()));
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
            List<HostManagerSession.Out> rf = wfR.hm.refreshFaces();
            ok("refresh: clockslist_req, clocks_order_req, apps_icon_req all (plain)", rf.size() == 3 && rf.get(0).json.contains("\"msgId\":\"mgr_clockslist_req\"")
                && rf.get(1).json.contains("mgr_clocks_order_req") && rf.get(2).json.contains("\"sync\":\"all\"") && !rf.get(0).secure && !rf.get(2).secure);
            String list = "<ClockList><item><AppName>A</AppName><PackageName>com.a</PackageName><ImageFileName>a.png</ImageFileName><PreLoad>true</PreLoad></item>"
                + "<item><AppName>B</AppName><PackageName>com.b</PackageName><ImageFileName>b.png</ImageFileName></item></ClockList>";
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("clocklistname", "clocklist.xml").put("clocklist", list).toString()));
            ok("clockslist_res -> faces + changed", wfR.hm.faces.list().size() == 2 && changed[0] == 1);
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("data", "<Items><PackageName>com.b</PackageName><PackageName>com.a</PackageName></Items>").toString()));
            ok("clocks_order_res -> order", wfR.hm.faces.list().get(0).packageName.equals("com.b") && changed[0] == 2);
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_apps_icon_res").put("imagenamearray", new JSONArray().put("a.png"))
                .put("imagedataarray", new JSONArray().put(Base64.getEncoder().encodeToString(new byte[]{ 1, 2, 3 }))).toString()));
            ok("apps_icon_res -> the face's icon", wfR.hm.faces.icon(wfR.hm.faces.list().get(1)) != null && changed[0] == 3);
            List<HostManagerSession.Out> s = wfR.hm.setFace("com.b");
            ok("setFace -> plain clock_set_idle_req {pkgName}", s.size() == 1 && !s.get(0).secure && s.get(0).json.contains("\"msgId\":\"mgr_clock_set_idle_req\"") && s.get(0).json.contains("\"pkgName\":\"com.b\""));
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_clock_set_idle_res\",\"pkgName\":\"com.b\"}"));
            ok("clock_set_idle_res -> current", "com.b".equals(wfR.hm.faces.current()) && changed[0] == 4);
            int fn0 = wfR.sent.size();
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_list_req").put("clocklist", list.replace("<AppName>B</AppName>", "<AppName>B2</AppName>")).toString()));
            ok("the watch's clocks_list_req -> list updated + success reply", wfR.hm.faces.list().get(0).name.equals("B2") && wfR.sent.size() == fn0 + 1
                && wfR.last().contains("mgr_clocks_list_res") && wfR.last().contains("\"result\":\"success\""));

            // reorder and remove (list: com.b "B2" installed, com.a; current com.b)
            String ab = "<Items><PackageName>com.a</PackageName><PackageName>com.b</PackageName></Items>", ba = "<Items><PackageName>com.b</PackageName><PackageName>com.a</PackageName></Items>";
            final Boolean[] took = { null }; wfR.hm.orderAnswered = t -> took[0] = t;
            ok("setFaceOrder: the list has it at once, nothing sent yet", wfR.hm.setFaceOrder(List.of("com.a", "com.b")) && wfR.hm.faces.list().get(0).packageName.equals("com.a")
                && wfR.hm.orderTick(0).isEmpty() && wfR.hm.orderTick(1_000).isEmpty());
            List<HostManagerSession.Out> ord = wfR.hm.orderTick(1_500);
            ok("after a pause: plain mgr_clocks_order_res with the order file, no question with it", ord.size() == 1 && !ord.get(0).secure && ord.get(0).json.contains("\"msgId\":\"mgr_clocks_order_res\"")
                && ord.get(0).json.contains("<Items><PackageName>com.a<\\/PackageName><PackageName>com.b<\\/PackageName><\\/Items>"));
            ok("no order question from a refresh meanwhile", wfR.hm.refreshFaces().stream().noneMatch(q -> q.json.contains("mgr_clocks_order_req")));
            ord = wfR.hm.orderTick(6_500);
            ok("asked once the watch has had time to copy it", wfR.hm.orderTick(6_600).isEmpty() && ord.size() == 1 && ord.get(0).json.contains("\"msgId\":\"mgr_clocks_order_req\""));
            ok("setFaceOrder refuses a wrong list", !wfR.hm.setFaceOrder(List.of("com.a")));
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("data", ab).toString()));
            ok("the watch's order matches -> orderAnswered(true)", Boolean.TRUE.equals(took[0]) && !wfR.hm.ordersPending());
            wfR.hm.setFaceOrder(List.of("com.b", "com.a")); took[0] = null;
            for (int go = 1; go <= 3; go++) {
                ok("sent, try " + go, wfR.hm.orderTick(go * 100_000).isEmpty() && wfR.hm.orderTick(go * 100_000 + 1_500).size() == 1 && took[0] == null && wfR.hm.faces.list().get(0).packageName.equals("com.b"));
                wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("data", ab).toString()));
            }
            ok("the watch kept its own order three times -> orderAnswered(false), the list shows the watch's", Boolean.FALSE.equals(took[0]) && wfR.hm.faces.list().get(0).packageName.equals("com.a"));
            took[0] = null;
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("data", ba).toString()));
            ok("an order the watch sends on its own isn't a check", took[0] == null);
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("data", ab).toString()));
            ok("removeFace refuses the face showing, a preinstalled or unknown one", wfR.hm.removeFace("com.b").isEmpty() && wfR.hm.removeFace("com.a").isEmpty() && wfR.hm.removeFace("x").isEmpty());
            boolean genericBlocked; try { HostManagerSession.guard("mgr_wapps_uninstall_req"); genericBlocked = false; } catch (SecurityException e) { genericBlocked = true; }
            ok("mgr_wapps_uninstall_req stays forbidden for everything else", genericBlocked);
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_clock_set_idle_res\",\"pkgName\":\"com.a\"}"));
            ok("com.b removable once another face shows", wfR.hm.faces.removable("com.b"));
            final String[] removed = { null }; final boolean[] removedOk = { false };
            wfR.hm.faceRemoved = (p, okk) -> { removed[0] = p; removedOk[0] = okk; };
            List<HostManagerSession.Out> rm = wfR.hm.removeFace("com.b");
            ok("removeFace: plain mgr_wapps_uninstall_req with the package", rm.size() == 1 && !rm.get(0).secure && rm.get(0).json.contains("\"msgId\":\"mgr_wapps_uninstall_req\"")
                && rm.get(0).json.contains("\"packageName\":\"com.b\"") && rm.get(0).json.contains("\"companion_packageName\":\"null\""));
            boolean through; try { wfR.hm.checkOutgoing("mgr_wapps_uninstall_req"); through = true; } catch (SecurityException e) { through = false; }
            boolean twice; try { wfR.hm.checkOutgoing("mgr_wapps_uninstall_req"); twice = true; } catch (SecurityException e) { twice = false; }
            ok("the send point lets that one request through, once", through && !twice);
            int rn0 = wfR.sent.size();
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_uninstall_res\",\"result\":\"com.other\",\"reason\":1}"));
            ok("an uninstall answer for another package is ignored", removed[0] == null && wfR.hm.faces.list().size() == 2);
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_uninstall_res\",\"result\":\"com.b\",\"reason\":1,\"errorcode\":0}"));
            ok("uninstall_res reason 1 -> removed, listener told, list asked again", "com.b".equals(removed[0]) && removedOk[0] && wfR.hm.faces.list().size() == 1
                && wfR.sent.size() == rn0 + 1 && wfR.last().contains("mgr_clockslist_req"));
            wfW.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("clocklist", list).toString()));
            removed[0] = null; wfR.hm.removeFace("com.b");
            wfW.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wapps_uninstall_res\",\"result\":\"com.b\",\"reason\":2,\"errorcode\":5}"));
            ok("uninstall_res failure -> kept, listener told", "com.b".equals(removed[0]) && !removedOk[0] && wfR.hm.faces.removable("com.b"));
        }
        {   // watch faces from the phone's saved copy: icons asked only for a new face
            String list = "<ClockList><item><AppName>A</AppName><PackageName>com.a</PackageName><ImageFileName>a.png</ImageFileName></item>"
                + "<item><AppName>B</AppName><PackageName>com.b</PackageName><ImageFileName>b.png</ImageFileName></item></ClockList>";
            WatchFaces saved = new WatchFaces(); saved.setList(list); saved.setCurrent("com.a");
            saved.addIcons(List.of("a.png", "b.png"), List.of(Base64.getEncoder().encodeToString(new byte[]{ 1 }), Base64.getEncoder().encodeToString(new byte[]{ 2 })));
            for (int newFace = 0; newFace < 2; newFace++) {
                Rec sr = new Rec(); WatchRouter sw = new WatchRouter(sr, sr); sw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
                sw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
                sw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
                sw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
                List<HostManagerSession.Out> rf = sr.hm.refreshFaces(saved);
                if (newFace == 0) ok("saved faces: shown at once with their icons; only list + order asked", rf.size() == 2 && rf.get(0).json.contains("mgr_clockslist_req")
                    && rf.get(1).json.contains("mgr_clocks_order_req") && sr.hm.faces.list().size() == 2 && sr.hm.faces.icon(sr.hm.faces.list().get(1)) != null);
                int before = sr.sent.size();
                String now = newFace == 0 ? list : list.replace("</ClockList>", "<item><AppName>C</AppName><PackageName>com.c</PackageName><ClassName>com.c.Main</ClassName><ImageFileName>c.png</ImageFileName><ClockType>3rd</ClockType></item></ClockList>");
                sw.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("clocklist", now).toString()));
                boolean asked = sr.sent.size() > before && sr.last().contains("icon_req");
                if (newFace == 0) ok("same faces as saved: no icon request", !asked);
                else {
                    ok("a new face: only its icon asked", asked && sr.sent.size() == before + 1 && sr.last().contains("\"msgId\":\"mgr_get_app_icon_req\"")
                        && sr.last().contains("\"packageName\":\"com.c\"") && sr.last().contains("\"className\":\"com.c.Main\"") && sr.last().contains("\"clock_type\":\"3rd\""));
                }
                if (newFace == 1) {
                    int sb2 = sr.sent.size();
                    sw.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("clocklist", now).toString()));
                    ok("asked once per refresh, not on every later list", sr.sent.size() == sb2);
                }
            }
            {   // Apps and tiles was opened first: its answer lists the faces too, but without icons
                Rec ar = new Rec(); WatchRouter aw = new WatchRouter(ar, ar); aw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
                aw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
                aw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
                aw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
                aw.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_apps_info_res").put("clocklist", list).toString()));
                ok("the app list brings the faces without icons", ar.hm.faces.known() && ar.hm.faces.icons().isEmpty());
                WatchFaces kept = new WatchFaces(); kept.setList(list);
                kept.addIcons(List.of("a.png"), List.of(Base64.getEncoder().encodeToString(new byte[]{ 1 })));
                ok("the faces screen then takes the saved icons", ar.hm.refreshFaces(kept).size() == 2 && ar.hm.faces.icons().containsKey("a.png"));
            }
            {   // a face the watch never sends an icon for (some third-party faces) doesn't make it ask every time
                WatchFaces partial = new WatchFaces(); partial.setList(list);
                partial.addIcons(List.of("a.png"), List.of(Base64.getEncoder().encodeToString(new byte[]{ 1 })));
                Rec pr = new Rec(); WatchRouter pw = new WatchRouter(pr, pr); pw.onServiceConnected(WatchRouter.P_HOSTMANAGER);
                pw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0}"));
                pw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
                pw.route(WatchRouter.P_HOSTMANAGER, hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
                pr.hm.refreshFaces(partial); int pb = pr.sent.size();
                pw.route(WatchRouter.P_HOSTMANAGER, hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("clocklist", list).toString()));
                ok("a known face without an icon: no icon request", pr.sent.size() == pb);
                List<HostManagerSession.Out> none = pr.hm.refreshFaces(new WatchFaces());
                ok("nothing saved: refreshFaces(saved) asks for everything", none.size() == 3 && none.get(2).json.contains("mgr_apps_icon_req"));
            }
        }
    }
}

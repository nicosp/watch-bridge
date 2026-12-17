import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchSettings;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONObject;

/** The watch's settings mirrored from a real Galaxy Watch3 (WatchSettings; docs/services/hostmanager/SETTINGS.md). */
public class WatchSettingsTests extends Checks {
    static String fixture(String cat) throws Exception {
        return new String(Files.readAllBytes(Paths.get(root(), "services/hostmanager/fixtures/settings/" + cat + ".xml")), "UTF-8");
    }
    static JSONObject fullsync(String cat) throws Exception {
        return new JSONObject().put("msgId", WatchSettings.MSG).put("category", cat).put("action", "fullsync").put("value", fixture(cat));
    }
    static String tunnel(JSONObject inner) throws Exception {
        return new JSONObject().put("msgId", "mgr_app_message_delivery_req").put("from", WatchSettings.TARGET).put("data", inner.toString()).toString();
    }

    @Test public void run() throws Exception {
        WatchSettings s = new WatchSettings();
        ok("nothing known before the watch sends", !s.known() && s.get(WatchSettings.BRIGHTNESS) == null && s.change(WatchSettings.BRIGHTNESS, "5") == null);
        ok("request: all categories, read only (no value)", new JSONObject(WatchSettings.fullSyncRequest()).toString().equals(
            new JSONObject().put("msgId", "gear_setting_mirroring_sync_req").put("category", "all").put("action", "fullsync").toString()));
        for (String c : new String[] { "display", "sound", "advancedfeatures", "watchface" }) ok("fullsync " + c + " read", c.equals(s.accept(fullsync(c))));

        // the Watch3's values (2026-12-12)
        ok("display: brightness, auto low brightness, timeout index and its items", "6".equals(s.get(WatchSettings.BRIGHTNESS)) && s.on(WatchSettings.AUTO_LOW_BRIGHTNESS)
            && "1".equals(s.get(WatchSettings.SCREEN_TIMEOUT)) && s.items(WatchSettings.SCREEN_TIMEOUT).equals(List.of("10", "15", "30", "60", "300")));
        ok("sound: mode, vibration index and its items", "sound".equals(s.get(WatchSettings.SOUND_MODE)) && "0".equals(s.get(WatchSettings.VIBRATION))
            && s.items(WatchSettings.VIBRATION).equals(List.of("Strong", "Light")) && !s.on(WatchSettings.VIBRATE_WITH_SOUND));
        ok("advanced: DND now and scheduled, its times, modes, wake-up", !s.on(WatchSettings.DND_NOW) && !s.on(WatchSettings.DND_SCHEDULED)
            && "22:00".equals(s.get(WatchSettings.DND_START)) && "06:00".equals(s.get(WatchSettings.DND_END))
            && !s.on(WatchSettings.THEATER) && !s.on(WatchSettings.GOODNIGHT) && s.on(WatchSettings.WAKE_GESTURE) && s.on(WatchSettings.WAKE_BEZEL) && !s.on(WatchSettings.WAKE_TOUCH));
        ok("watch face: always on, notification indicator", s.on(WatchSettings.ALWAYS_ON) && s.on(WatchSettings.NOTI_INDICATOR));

        // changes from the phone: exactly Samsung's messages
        JSONObject dnd = new JSONObject(s.change(WatchSettings.DND_NOW, "true"));
        ok("DND now on: changed, tag enabled, parent dndTurnOnNow", dnd.optString("msgId").equals(WatchSettings.MSG) && dnd.optString("category").equals("advancedfeatures")
            && dnd.optString("action").equals("changed") && dnd.optString("tag").equals("enabled") && dnd.optString("parenttag").equals("dndTurnOnNow")
            && dnd.optString("value").equals("true") && !dnd.has("attribute") && s.on(WatchSettings.DND_NOW));
        JSONObject tmo = new JSONObject(s.change(WatchSettings.SCREEN_TIMEOUT, "3"));
        ok("screen timeout: the index attribute of screenTimeout under displaySetting", tmo.optString("tag").equals("screenTimeout") && tmo.optString("parenttag").equals("displaySetting")
            && tmo.optString("attribute").equals("index") && tmo.optString("value").equals("3") && "3".equals(s.get(WatchSettings.SCREEN_TIMEOUT)));
        JSONObject top = new JSONObject(s.change(WatchSettings.THEATER, "true"));
        ok("a top-level setting's parent is the file's root", top.optString("tag").equals("theaterMode") && top.optString("parenttag").equals("advancedFeatures"));
        ok("out of range or not allowed: nothing", s.change(WatchSettings.BRIGHTNESS, "11") == null && s.change(WatchSettings.BRIGHTNESS, "0") == null
            && s.change(WatchSettings.SCREEN_TIMEOUT, "5") == null && s.change(WatchSettings.SOUND_MODE, "loud") == null && s.change(WatchSettings.DND_NOW, "yes") == null
            && s.change(WatchSettings.DND_START, "25:00") == null && s.change("voiceAssistant", "true") == null && s.change(null, "1") == null);
        boolean[] all = s.days(WatchSettings.DND_DAYS); boolean every = true; for (boolean b : all) every &= b;
        ok("DND days: every day (0 = Sunday ... 6), theater for 2 hours (index 2)", every && "2".equals(s.get(WatchSettings.THEATER_HOURS)));
        JSONObject days = new JSONObject(s.change(WatchSettings.DND_DAYS, "1,2,3,4,5"));
        ok("DND days: tag day under dndScheduled", days.optString("tag").equals("day") && days.optString("parenttag").equals("dndScheduled")
            && !days.has("attribute") && days.optString("value").equals("1,2,3,4,5"));
        ok("DND days: weekdays read back, value built from a set", !s.days(WatchSettings.DND_DAYS)[0] && s.days(WatchSettings.DND_DAYS)[1]
            && "0,6".equals(WatchSettings.daysValue(new boolean[] { true, false, false, false, false, false, true })) && WatchSettings.daysValue(new boolean[7]) == null);
        ok("DND days: unordered, repeated, empty or out of range refused", s.change(WatchSettings.DND_DAYS, "2,1") == null && s.change(WatchSettings.DND_DAYS, "1,1") == null
            && s.change(WatchSettings.DND_DAYS, "") == null && s.change(WatchSettings.DND_DAYS, "7") == null && s.change(WatchSettings.DND_DAYS, "1, 2") == null);
        JSONObject th = new JSONObject(s.change(WatchSettings.THEATER_HOURS, "1"));
        boolean theaterWas = s.on(WatchSettings.THEATER);
        ok("theater duration: hours in the index attribute of theaterMode, 1..4; the on/off text untouched", th.optString("tag").equals("theaterMode")
            && th.optString("attribute").equals("index") && th.optString("value").equals("1") && s.on(WatchSettings.THEATER) == theaterWas
            && s.change(WatchSettings.THEATER_HOURS, "4") != null && s.change(WatchSettings.THEATER_HOURS, "5") == null && s.change(WatchSettings.THEATER_HOURS, "0") == null);
        ok("DND until: none on the watch yet", "".equals(s.get(WatchSettings.DND_UNTIL)));
        s.change(WatchSettings.DND_NOW, "false");
        JSONObject until = new JSONObject(s.change(WatchSettings.DND_UNTIL, "07:30"));
        ok("DND until: endTime under dndTurnOnNow (not the schedule's), and DND is on", until.optString("tag").equals("endTime")
            && until.optString("parenttag").equals("dndTurnOnNow") && until.optString("value").equals("07:30")
            && s.on(WatchSettings.DND_NOW) && "07:30".equals(s.get(WatchSettings.DND_UNTIL)) && "06:00".equals(s.get(WatchSettings.DND_END)));
        ok("DND until: a bad time refused; turning DND off by hand clears it", s.change(WatchSettings.DND_UNTIL, "7:30") == null
            && s.change(WatchSettings.DND_UNTIL, "24:00") == null && s.change(WatchSettings.DND_NOW, "false") != null && "".equals(s.get(WatchSettings.DND_UNTIL)));
        ok("valid values pass", s.change(WatchSettings.BRIGHTNESS, "10") != null && s.change(WatchSettings.SOUND_MODE, "mute") != null && s.change(WatchSettings.DND_START, "23:30") != null);

        // changes from the watch
        ok("a change on the watch updates the copy", "sound".equals(s.accept(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "sound").put("action", "changed")
            .put("tag", "soundmode").put("parenttag", "soundSetting").put("value", "vibrate"))) && "vibrate".equals(s.get(WatchSettings.SOUND_MODE)));
        s.accept(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "sound").put("action", "changed").put("tag", "vibrationIntensity")
            .put("parenttag", "soundSetting").put("attribute", "index").put("value", "1"));
        ok("an attribute change on the watch", "1".equals(s.get(WatchSettings.VIBRATION)));
        ok("other messages and broken XML are ignored", s.accept(new JSONObject().put("msgId", "other")) == null
            && s.accept(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "display").put("action", "fullsync").put("value", "<x")) == null
            && "10".equals(s.get(WatchSettings.BRIGHTNESS)));
        ok("a DOCTYPE is refused", s.accept(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "watchInfo").put("action", "fullsync")
            .put("value", "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><watchInfo><phoneNumber>&e;</phoneNumber></watchInfo>")) == null);

        // the session: tunnelled both ways
        HostManagerSession h = WatchAppsTests.connected(false);
        List<HostManagerSession.Out> req = h.requestSettings();
        JSONObject r = new JSONObject(req.get(0).json);
        ok("requestSettings: plain host_message_delivery_req to the settings app", req.size() == 1 && !req.get(0).secure && r.optString("msgId").equals("mgr_host_message_delivery_req")
            && r.optString("to").equals(WatchSettings.TARGET) && new JSONObject(r.optString("data")).optString("action").equals("fullsync"));
        final String[] changed = { null }; h.settingsChanged = c -> changed[0] = c;
        ok("the watch's answer, tunnelled, is kept", h.onMessage(tunnel(fullsync("advancedfeatures"))).isEmpty() && "advancedfeatures".equals(changed[0]) && h.settings.has(WatchSettings.DND_NOW));
        List<HostManagerSession.Out> ch = h.changeSetting(WatchSettings.GOODNIGHT, "true");
        JSONObject c = new JSONObject(ch.get(0).json);
        ok("changeSetting: plain, to the settings app, the inner change", ch.size() == 1 && !ch.get(0).secure && c.optString("to").equals(WatchSettings.TARGET)
            && new JSONObject(c.optString("data")).optString("tag").equals("goodNightMode"));
        ok("a change made on the watch is not a full sync; a file is", h.settings.lastWasFullSync() == true);
        h.onMessage(tunnel(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "advancedfeatures").put("action", "changed")
            .put("tag", "enabled").put("parenttag", "dndTurnOnNow").put("value", "true")));
        ok("the watch turning DND on: kept, marked as a change", h.settings.on(WatchSettings.DND_NOW) && !h.settings.lastWasFullSync());
        for (boolean sync : new boolean[] { false, true }) {
            HostManagerSession d = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host());
            d.syncDnd = sync; d.onConnected();
            boolean asks = false;
            for (HostManagerSession.Out x : d.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}")) asks |= x.json.contains(WatchSettings.TARGET);
            ok("on connecting, settings asked only with DND sync on (" + sync + ")", asks == sync);
        }
        ok("changeSetting refuses unknown settings and categories not yet sent", h.changeSetting("x", "true").isEmpty() && h.changeSetting(WatchSettings.BRIGHTNESS, "5").isEmpty());
    }

    @Test public void moreSettings() throws Exception {
        WatchSettings s = new WatchSettings();
        for (String c : new String[] { "display", "sound", "advancedfeatures", "watchface" }) s.accept(fullsync(c));
        for (String id : List.of(WatchSettings.EASY_MUTE, WatchSettings.GESTURE_ANSWER, WatchSettings.TOUCH_SENSITIVITY, WatchSettings.GOODNIGHT_DAILY,
                WatchSettings.DOUBLE_PRESS, WatchSettings.PRESS_AND_HOLD, WatchSettings.VOL_RINGTONE, WatchSettings.VOL_MEDIA, WatchSettings.VOL_NOTIFICATION,
                WatchSettings.VOL_SYSTEM, WatchSettings.VOL_BIXBY, WatchSettings.NOTI_VIBRATION, WatchSettings.RING_VIBRATION, WatchSettings.LONG_VIBRATION,
                WatchSettings.HOURLY_CHIME, WatchSettings.TICKING_SOUND, WatchSettings.SCREEN_LOCK_SOUND, WatchSettings.CHARGING_SOUND, WatchSettings.KEYPAD_TONE,
                WatchSettings.VIBRATION_FEEDBACK, WatchSettings.CHARGING_INFO, WatchSettings.STATUS_ICONS, WatchSettings.ONGOING_ICON, WatchSettings.ONGOING_POSITION, WatchSettings.SHOW_LAST_APP))
            ok("the Watch3 lists " + id, s.has(id) && s.get(id) != null && !s.get(id).isEmpty());
        ok("Home key lists from the watch", s.items(WatchSettings.DOUBLE_PRESS).size() > 10 && s.items(WatchSettings.PRESS_AND_HOLD).size() == 2);
        JSONObject c = new JSONObject(s.change(WatchSettings.VOL_MEDIA, "9"));
        ok("volume: sound/volume/media", c.optString("category").equals("sound") && c.optString("tag").equals("media") && c.optString("parenttag").equals("volume")
            && !c.has("attribute") && c.optString("value").equals("9") && "9".equals(s.get(WatchSettings.VOL_MEDIA)));
        JSONObject fin = new JSONObject(WatchSettings.prelistenFinish());
        ok("volume preview stop: as Samsung's volume screen", fin.optString("action").equals("prelisten") && fin.optString("category").equals("sound")
            && fin.optString("tag").equals("volume") && fin.optString("parenttag").equals("soundSetting") && fin.optString("value").equals("finish") && !fin.has("attribute"));
        HostManagerSession h = WatchAppsTests.connected(false);
        List<HostManagerSession.Out> fo = h.finishVolumePreview();
        ok("sent tunnelled to the settings service", fo.size() == 1 && new JSONObject(fo.get(0).json).optString("to").equals(WatchSettings.TARGET)
            && new JSONObject(new JSONObject(fo.get(0).json).optString("data")).optString("value").equals("finish"));
        ok("the Watch3 lists a ringtone and a notification sound", s.has(WatchSettings.RINGTONE) && s.items(WatchSettings.RINGTONE).size() > 5
            && !s.items(WatchSettings.RINGTONE).get(0).contains("false") && s.has(WatchSettings.NOTI_SOUND));
        List<HostManagerSession.Out> rt = h.changeSetting(WatchSettings.RINGTONE, "2");
        ok("no ringtone change before the watch's list", rt.isEmpty());
        h.settings.accept(fullsync("sound"));
        rt = h.changeSetting(WatchSettings.RINGTONE, "2");
        JSONObject r1 = new JSONObject(new JSONObject(rt.get(0).json).optString("data")), r2 = rt.size() > 1 ? new JSONObject(new JSONObject(rt.get(1).json).optString("data")) : new JSONObject();
        ok("ringtone: index, then highlightsOnly false (as Samsung)", rt.size() == 2 && r1.optString("tag").equals("ringtoneList") && r1.optString("attribute").equals("index")
            && r1.optString("value").equals("2") && r2.optString("attribute").equals("highlightsOnly") && r2.optString("value").equals("false"));
        ok("ringtone out of the list refused", h.changeSetting(WatchSettings.RINGTONE, String.valueOf(h.settings.items(WatchSettings.RINGTONE).size())).isEmpty());
        List<HostManagerSession.Out> ns = h.changeSetting(WatchSettings.NOTI_SOUND, "9");
        JSONObject n1 = new JSONObject(new JSONObject(ns.get(0).json).optString("data"));
        ok("notification sound: a number, no attribute; 0-9 only", ns.size() == 1 && n1.optString("tag").equals("notificationSound") && !n1.has("attribute")
            && n1.optString("value").equals("9") && h.changeSetting(WatchSettings.NOTI_SOUND, "10").isEmpty() && WatchSettings.NOTI_SOUND_NAMES.size() == 10);
        ok("notification sound names by model: Gear S plugin's watches have their own", WatchSettings.notiSoundNames("SM-R760").get(2).equals("Ding Dong")
            && WatchSettings.notiSoundNames("SM-R720").get(7).equals("Tick Tock") && WatchSettings.notiSoundNames("SM-R600").size() == 10
            && WatchSettings.notiSoundNames("SM-R850").get(6).equals("Sky") && WatchSettings.notiSoundNames("SM-R805F").get(2).equals("Flicker")
            && WatchSettings.notiSoundNames("SM-R830").get(7).equals("Soft Chime") && WatchSettings.notiSoundNames("SM-R500").get(6).equals("Sky")
            && WatchSettings.notiSoundNames(null) == WatchSettings.NOTI_SOUND_NAMES);
        JSONObject tf = new JSONObject(WatchSettings.prelistenFinish(false));
        ok("a tone's preview stop has no tag", tf.optString("action").equals("prelisten") && tf.optString("value").equals("finish") && !tf.has("tag") && !tf.has("parenttag"));
        ok("volume out of range refused", s.change(WatchSettings.VOL_MEDIA, "16") == null && s.change(WatchSettings.VOL_MEDIA, "-1") == null);
        c = new JSONObject(s.change(WatchSettings.DOUBLE_PRESS, "3"));
        ok("double press: index attribute", c.optString("tag").equals("doublePress") && c.optString("attribute").equals("index") && c.optString("value").equals("3"));
        ok("double press out of the list refused", s.change(WatchSettings.DOUBLE_PRESS, String.valueOf(s.items(WatchSettings.DOUBLE_PRESS).size())) == null);
        c = new JSONObject(s.change(WatchSettings.HOURLY_CHIME, "true"));
        ok("hourly chime goes under sound, as Samsung", c.optString("category").equals("sound") && c.optString("parenttag").equals("soundSetting"));
        ok("ongoing position 0-2", s.change(WatchSettings.ONGOING_POSITION, "2") != null && s.change(WatchSettings.ONGOING_POSITION, "3") == null);
        JSONObject last = new JSONObject(s.change(WatchSettings.SHOW_LAST_APP, "1"));
        ok("show last app: display/showLastApp under displaySetting, 0-2", last.optString("category").equals("display") && last.optString("tag").equals("showLastApp")
            && last.optString("parenttag").equals("displaySetting") && !last.has("attribute") && last.optString("value").equals("1")
            && s.change(WatchSettings.SHOW_LAST_APP, "3") == null && s.change(WatchSettings.SHOW_LAST_APP, "-1") == null);

        WatchSettings d = new WatchSettings();
        String xml = fixture("advancedfeatures");
        int first = xml.indexOf("<item", xml.indexOf("<doublePress"));
        xml = xml.substring(0, first) + "<item enabled=\"0\"" + xml.substring(xml.indexOf('>', first));
        d.accept(new JSONObject().put("msgId", WatchSettings.MSG).put("category", "advancedfeatures").put("action", "fullsync").put("value", xml));
        ok("an option the watch marks enabled=0 is refused", d.disabled(WatchSettings.DOUBLE_PRESS, 0) && d.change(WatchSettings.DOUBLE_PRESS, "0") == null
            && !d.disabled(WatchSettings.DOUBLE_PRESS, 1) && d.change(WatchSettings.DOUBLE_PRESS, "1") != null);
    }

    @Test public void openOnPhoneAndAutoTime() throws Exception {
        List<String> asked = new ArrayList<>();
        HostManagerSession s = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host() {
            @Override public boolean showOnPhone(String page) { asked.add(page); return !page.equals("esim2activation_settings"); }
            @Override public int autoTime() { return 0; }
        });
        ok("automatic time: nothing before connect", s.phoneAutoTimeChanged().isEmpty());
        s.onConnected();
        s.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");
        List<HostManagerSession.Out> r = s.onMessage("{\"msgId\":\"mgr_show_on_device_req\",\"data\":\"texttemplate_setting\"}");
        JSONObject a = new JSONObject(r.get(0).json);
        ok("open on phone: asked, answered success with the page", asked.equals(List.of("texttemplate_setting")) && r.size() == 1 && !r.get(0).secure
            && a.optString("msgId").equals("mgr_show_on_device_res") && a.optString("data").equals("texttemplate_setting") && a.optString("result").equals("success")
            && a.opt("reason").equals(0) && a.has("deviceid"));
        r = s.onMessage("{\"msgId\":\"mgr_show_on_device_req\",\"data\":\"texttemplate_setting\"}");
        ok("a double tap opens once, still success", asked.size() == 1 && new JSONObject(r.get(0).json).optString("result").equals("success"));
        r = s.onMessage("{\"msgId\":\"mgr_show_on_device_req\",\"data\":\"esim2activation_settings\"}");
        ok("a page the phone can't open: failure", new JSONObject(r.get(0).json).optString("result").equals("failure"));
        r = s.onMessage("{\"msgId\":\"mgr_show_on_device_req\"}");
        ok("no page: failure, host not asked", asked.size() == 2 && new JSONObject(r.get(0).json).optString("result").equals("failure"));
        String[] logs = new String[2];
        s.watchLogsAnswered = (f, res) -> { logs[0] = f; logs[1] = res; };
        r = s.requestWatchLogs();
        ok("watch logs: plain mgr_wearable_dumpfile_req", r.size() == 1 && !r.get(0).secure && new JSONObject(r.get(0).json).optString("msgId").equals("mgr_wearable_dumpfile_req"));
        s.onMessage("{\"msgId\":\"mgr_wearable_dumpfile_res\",\"filename\":\"/opt/usr/media/debug/dump_x.zip\",\"result\":\"success\"}");
        ok("logs made: the zip's name passed on", "/opt/usr/media/debug/dump_x.zip".equals(logs[0]) && "success".equals(logs[1]));
        s.onMessage("{\"msgId\":\"mgr_wearable_dumpfile_res\",\"filename\":\"\",\"result\":\"failure\"}");
        ok("logs failed: no file", logs[0] == null && "failure".equals(logs[1]));
        r = s.phoneAutoTimeChanged();
        JSONObject t = new JSONObject(r.get(0).json);
        ok("automatic time change: mgr_autotimesync_ind with an int", r.size() == 1 && !r.get(0).secure && t.optString("msgId").equals("mgr_autotimesync_ind")
            && t.opt("autotimesync").equals(0) && t.has("deviceid"));
    }

    @Test public void notificationsAndPowerSaving() throws Exception {
        HostManagerSession plain = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host());
        plain.onConnected();
        List<HostManagerSession.Out> r = plain.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");
        ok("no switch chosen: none sent on connect", r.stream().noneMatch(o -> o.json.contains("noti_screen") || o.json.contains("noti_detail") || o.json.contains("wearing_gear_req")));

        HostManagerSession s = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host() {
            @Override public Boolean notiPref(String k) { return HostManagerSession.NOTI_SCREEN_ON.equals(k) ? Boolean.FALSE : HostManagerSession.NOTI_ONLY_WORN.equals(k) ? Boolean.TRUE : null; }
        });
        s.onConnected();
        r = s.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");
        JSONObject screen = null, worn = null;
        for (HostManagerSession.Out o : r) { JSONObject j = new JSONObject(o.json);
            if (j.optString("msgId").equals("mgr_noti_screen_onoff_req")) screen = j;
            if (j.optString("msgId").equals("mgr_show_noti_while_wearing_gear_req")) worn = j;
            ok("never a detail-gesture message when unchosen", !j.optString("msgId").equals("mgr_noti_detail_gesture_req")); }
        ok("chosen switches sent on connect: screen as int, only-worn as boolean", screen != null && screen.opt("value").equals(0) && !r.get(0).secure
            && worn != null && worn.opt("value").equals(true) && worn.has("deviceid"));
        r = s.setNotiPref(HostManagerSession.NOTI_DETAILS, true);
        ok("details on wrist-up", r.size() == 1 && new JSONObject(r.get(0).json).optString("msgId").equals("mgr_noti_detail_gesture_req") && new JSONObject(r.get(0).json).opt("value").equals(1));
        ok("unknown switch: nothing", s.setNotiPref("x", true).isEmpty());

        s.onMessage("{\"msgId\":\"mgr_sync_init_setting_res\",\"noti_onoff\":1,\"ups_status\":0}");
        s.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");   // (the init settings come before ready in a real connect)
        ok("states from the watch's init settings", Boolean.TRUE.equals(s.notificationsOn) && Boolean.FALSE.equals(s.powerSaving));
        r = s.onMessage("{\"msgId\":\"mgr_noti_onoff_req\",\"value\":0}");
        ok("notifications switched off on the watch: noted, acked", Boolean.FALSE.equals(s.notificationsOn) && r.size() == 1);
        r = s.setNotificationsOn(true);
        ok("switch notifications on", r.size() == 1 && new JSONObject(r.get(0).json).opt("value").equals(1) && s.notificationsOn);

        r = s.setPowerSaving(true);
        ok("power saving: status on", r.size() == 1 && new JSONObject(r.get(0).json).optString("msgId").equals("mgr_ups_mode_req")
            && new JSONObject(r.get(0).json).optString("status").equals("on") && s.powerSavingChanging);
        ok("no second request while it changes", s.setPowerSaving(false).isEmpty());
        s.onMessage("{\"msgId\":\"mgr_ups_mode_res\",\"result\":\"success\",\"reason\":\"\"}");
        ok("success alone: still changing", s.powerSavingChanging);
        s.onMessage("{\"msgId\":\"mgr_ups_mode_ind\",\"status\":4}");
        ok("the watch switched: on", Boolean.TRUE.equals(s.powerSaving) && !s.powerSavingChanging);
        s.setPowerSaving(false);
        s.onMessage("{\"msgId\":\"mgr_ups_mode_res\",\"result\":\"failure\",\"reason\":\"mdm\"}");
        ok("refused: no longer changing, still on", !s.powerSavingChanging && Boolean.TRUE.equals(s.powerSaving));
    }
}

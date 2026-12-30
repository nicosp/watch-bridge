import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchApps;

import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/** The watch's apps, tiles, battery/storage, worn state and quick replies (WatchApps, HostManagerSession; HOSTMANAGER.md). */
public class WatchAppsTests extends Checks {

    static final String APPS = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<data><itemperPage>10</itemperPage>"
        + "<item><packageName>com.samsung.w-taskmanager</packageName><className>com.samsung.w-taskmanager</className></item>"
        + "<item><packageName>com.samsung.alarm</packageName><className>com.samsung.alarm</className></item>"
        + "<item><packageName>org.example.a&amp;b</packageName><className>org.example.Main</className></item>"
        + "<item><packageName>com.samsung.w-music</packageName><className>com.samsung.w-music</className></item></data>";
    static final String TILES = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<data><loadedWidgets>"
        + "<item><packageName>com.samsung.shealth_gear</packageName><widgetID>dashboard.shealth_gear</widgetID><uid>11</uid><order>1</order></item>"
        + "<item><packageName>com.samsung.weather</packageName><widgetID>weather.widget</widgetID><uid>12</uid><order>2</order></item>"
        + "</loadedWidgets><unloadedWidgets><item><packageName>x.y</packageName><widgetID>z</widgetID><uid>9</uid></item></unloadedWidgets>"
        + "<widgetEditEnabled>1</widgetEditEnabled></data>";
    static final String WAPPS = "<Wapp><item><AppName>Alarm</AppName><PackageName>com.samsung.alarm</PackageName><ClassName>com.samsung.alarm</ClassName></item>"
        + "<item><AppName>Music</AppName><PackageName>com.samsung.w-music</PackageName><ClassName>com.samsung.w-music</ClassName></item></Wapp>";
    // As the Watch3's w-manager-service writes it: MaxCount always a number, 0 for no limit.
    static final String WIDGETS = "<Widget><item><WidgetName>Weather</WidgetName><AppName>Weather</AppName><PackageName>com.samsung.weather</PackageName><ClassName>weather.widget</ClassName>"
        + "<ImageFileName>weather.widget.png</ImageFileName><MaxCount>1</MaxCount></item>"
        + "<item><WidgetName>Steps</WidgetName><AppName>Samsung Health</AppName><PackageName>com.samsung.shealth_gear</PackageName><ClassName>dashboard.shealth_gear</ClassName>"
        + "<ImageFileName>dashboard.shealth_gear.png</ImageFileName><MaxCount>0</MaxCount></item>"
        + "<item><WidgetName>Heart rate</WidgetName><AppName>Samsung Health</AppName><PackageName>com.samsung.shealth_gear</PackageName><ClassName>hr.shealth_gear</ClassName>"
        + "<ImageFileName>hr.png</ImageFileName><MaxCount>1</MaxCount></item>"
        + "<item><WidgetName>Odd</WidgetName><AppName>Odd</AppName><PackageName>org.example.odd</PackageName><ClassName>odd.widget</ClassName><MaxCount>null</MaxCount></item></Widget>";

    static class Host implements HostManagerSession.Host {
        public String phoneBtMac() { return "AA:BB:CC:DD:EE:FF"; } public String phoneBtName() { return "Phone"; } public String model() { return "Pixel"; }
        public String release() { return "17"; } public String display() { return "B"; } public int sdk() { return 37; } public String resolution() { return "1080x2400"; }
        public String manufacturer() { return "Google"; } public String locale() { return "en_GB"; } public TimeZone zone() { return TimeZone.getTimeZone("UTC"); }
        public boolean is24h() { return true; } public String dateFormat() { return "dd-MM-yyyy"; } public int autoTime() { return 1; }
        public int batteryPercent() { return 50; } public int dataNetwork() { return 2; } public long[] ntp() { return null; } public String hmVersion() { return "2"; }
        public int packageVersion(String p) { return "com.example.installed".equals(p) ? 42 : -1; }
    }
    static HostManagerSession connected(boolean widgets) {
        HostManagerSession s = new HostManagerSession("34:14:5F:00:11:22", new Host());
        s.onConnected();
        if (widgets) s.onMessage("{\"msgId\":\"mgr_wearable_status_res\",\"data\":\"<DeviceStatus><deviceFeature><support.widgets>true</support.widgets></deviceFeature></DeviceStatus>\"}");
        s.onMessage("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}");
        return s;
    }
    static JSONObject j(HostManagerSession.Out o) { try { return new JSONObject(o.json); } catch (Exception e) { throw new RuntimeException(e); } }
    static String id(HostManagerSession.Out o) { return j(o).optString("msgId"); }

    @Test public void run() throws Exception {
        // ---- WatchApps on its own
        WatchApps w = new WatchApps();
        ok("empty: nothing known", !w.appsKnown() && !w.tilesKnown() && w.apps().isEmpty() && w.appOrderXml(List.of()) == null);
        ok("apps read (task manager included)", w.setAppOrder(APPS) == 4 && w.appsKnown());
        List<WatchApps.App> apps = w.apps();
        ok("task manager left out of the list", apps.size() == 3 && apps.get(0).packageName.equals("com.samsung.alarm"));
        ok("no names yet: readable fallback; entities decoded", apps.get(0).name.equals("Alarm") && apps.get(1).packageName.equals("org.example.a&b")
            && apps.get(2).name.equals("Music"));
        w.setNames(WAPPS, WIDGETS);
        ok("names from the watch's app list", w.apps().get(0).name.equals("Alarm") && w.apps().get(2).name.equals("Music"));
        ok("an empty app list keeps the old one", w.setAppOrder("<data></data>") == 0 && w.apps().size() == 3);

        List<String> keys = new ArrayList<>(); for (WatchApps.App x : w.apps()) keys.add(x.key());
        Collections.reverse(keys);
        String ax = w.appOrderXml(keys);
        ok("app order: task manager first, then the new order; only packageName/className",
            ax != null && ax.indexOf("w-taskmanager") < ax.indexOf("w-music") && ax.indexOf("w-music") < ax.indexOf("org.example.a&amp;b")
            && ax.indexOf("org.example.a&amp;b") < ax.indexOf("com.samsung.alarm") && !ax.contains("itemperPage") && ax.startsWith("<?xml"));
        ok("app order refused: missing, extra, duplicate or unknown", w.appOrderXml(keys.subList(0, 2)) == null
            && w.appOrderXml(List.of(keys.get(0), keys.get(0), keys.get(1))) == null
            && w.appOrderXml(List.of(keys.get(0), keys.get(1), "x/y")) == null && w.appOrderXml(null) == null);

        ok("tiles read (loaded only)", w.setTileOrder(TILES) == 2 && w.tilesKnown() && w.tilesEditable());
        List<WatchApps.Tile> tl = w.tiles();
        ok("tile fields; the tile's own name with its app's, matched by widget id", tl.get(0).uid.equals("11") && tl.get(0).widgetId.equals("dashboard.shealth_gear")
            && tl.get(0).name.equals("Steps") && "Samsung Health".equals(tl.get(0).app));
        ok("tile named as its app: no second name", tl.get(1).name.equals("Weather") && tl.get(1).app == null);
        ok("names known after the app list", w.namesKnown() && !new WatchApps().namesKnown());
        List<String> tk = List.of(tl.get(1).key(), tl.get(0).key());
        String tx = w.tileOrderXml(tk);
        ok("tile order: every tile with its ids, renumbered from 1", tx != null && tx.indexOf("weather.widget") < tx.indexOf("dashboard.shealth")
            && tx.contains("<uid>12</uid><order>1</order>") && tx.contains("<uid>11</uid><order>2</order>") && tx.contains("<unloadedWidgets/>"));
        ok("tile order refused when a tile is missing (it would be removed)", w.tileOrderXml(tk.subList(0, 1)) == null);
        WatchApps locked = new WatchApps();
        locked.setTileOrder(TILES.replace("<widgetEditEnabled>1", "<widgetEditEnabled>0"));
        ok("widgetEditEnabled 0: tiles never sent", !locked.tilesEditable() && locked.tileOrderXml(tk) == null);
        WatchApps none = new WatchApps();
        ok("no tiles is a known, empty list", none.setTileOrder("<data><loadedWidgets></loadedWidgets></data>") == 0 && none.tilesKnown() && none.tiles().isEmpty());

        // ---- through the session
        HostManagerSession s = new HostManagerSession("34:14:5F:00:11:22", new Host());
        ok("not connected: nothing sent", s.refreshApps().isEmpty() && s.requestDeviceInfo().isEmpty() && s.setTextTemplates(List.of("a"), List.of("b")).isEmpty());
        s = connected(true);
        int[] changed = { 0, 0, 0 };
        s.appsChanged = () -> changed[0]++; s.statusChanged = () -> changed[1]++; s.facesChanged = () -> changed[2]++;
        List<HostManagerSession.Out> r = s.refreshApps();
        ok("refresh: app list, app order, tile order", r.size() == 3 && id(r.get(0)).equals("mgr_apps_info_req") && id(r.get(1)).equals("mgr_apps_order_req") && id(r.get(2)).equals("mgr_widgets_order_req"));
        ok("no tile request without support.widgets", connected(false).refreshApps().size() == 2);

        s.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", TILES).toString());
        ok("orders from the watch reach the lists", s.apps.apps().size() == 3 && s.apps.tiles().size() == 2 && changed[0] == 2);

        List<Boolean[]> answers = new ArrayList<>();
        s.appsOrderAnswered = (tiles, took) -> answers.add(new Boolean[] { tiles, took });
        List<String> ak = new ArrayList<>(); for (WatchApps.App x : s.apps.apps()) ak.add(x.key()); Collections.reverse(ak);
        ok("set app order: the list has it at once, nothing sent yet", s.setAppOrder(ak) && s.apps.appsInOrder(ak) && s.orderTick(0).isEmpty() && s.orderTick(1_000).isEmpty());
        r = s.orderTick(1_500);
        ok("after a pause: our order file (plain, deviceid), no question with it", r.size() == 1 && id(r.get(0)).equals("mgr_apps_order_res") && !r.get(0).secure
            && j(r.get(0)).has("deviceid") && j(r.get(0)).optString("data").contains("w-taskmanager"));
        ok("no order question from a refresh meanwhile", s.refreshApps().stream().noneMatch(x -> id(x).equals("mgr_apps_order_req")));
        ok("asked only when the watch doesn't report by itself", s.orderTick(16_000).isEmpty() && id(s.orderTick(16_500).get(0)).equals("mgr_apps_order_req") && s.orderTick(17_000).isEmpty());
        long at = 20_000;
        for (int n = 2; n <= 3; n++) {
            s.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());   // the watch still has its old order
            ok("lost: the list keeps ours, sent again after a pause", answers.isEmpty() && s.apps.appsInOrder(ak) && s.orderTick(at).isEmpty() && id(s.orderTick(at + 1_500).get(0)).equals("mgr_apps_order_res"));
            at += 10_000;
        }
        s.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());
        ok("lost three times: not taken, the watch's order shows", answers.size() == 1 && !answers.get(0)[0] && !answers.get(0)[1] && !s.apps.appsInOrder(ak) && !s.ordersPending());
        ok("a bad app order is refused", !s.setAppOrder(ak.subList(0, 1)) && !s.ordersPending());

        List<String> tkk = List.of(s.apps.tiles().get(1).key(), s.apps.tiles().get(0).key());
        ok("set tile order: the list has it at once, nothing sent yet", s.setTileOrder(tkk) && s.apps.tilesInOrder(tkk) && s.orderTick(100_000).isEmpty() && s.orderTick(101_000).isEmpty());
        r = s.orderTick(101_500);
        ok("after a pause: the tiles (no deviceid, as Samsung), no question with them", r.size() == 1 && id(r.get(0)).equals("mgr_widgets_order_res") && !j(r.get(0)).has("deviceid"));
        ok("no tile question from a refresh, no tile added or removed meanwhile", s.refreshApps().stream().noneMatch(x -> id(x).equals("mgr_widgets_order_req"))
            && s.tilesBusy() && s.setTiles(tkk.subList(0, 1)).isEmpty());
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", TILES).toString());
        ok("lost: the list keeps ours, sent again", answers.size() == 1 && s.apps.tilesInOrder(tkk) && s.orderTick(103_000).isEmpty() && id(s.orderTick(104_500).get(0)).equals("mgr_widgets_order_res"));
        String swapped = TILES.replace("<uid>11</uid><order>1</order>", "<uid>11</uid><order>2</order>");
        int p1 = swapped.indexOf("<item>"), p2 = swapped.indexOf("<item>", p1 + 1), end = swapped.indexOf("</loadedWidgets>");
        swapped = swapped.substring(0, p1) + swapped.substring(p2, end) + swapped.substring(p1, p2) + swapped.substring(end);
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", swapped).toString());
        ok("tile answer: taken", answers.size() == 2 && answers.get(1)[0] && answers.get(1)[1] && !s.ordersPending() && s.apps.tilesInOrder(tkk));
        ok("tiles not sent without support.widgets", !connected(false).setTileOrder(tkk));
        List<String> back = List.of(tkk.get(1), tkk.get(0));
        s.setTileOrder(back); s.orderTick(200_000);
        r = s.setTiles(back.subList(0, 1));
        ok("a tile removed right after a move: one list with both", r.size() == 1 && s.orderTick(202_000).isEmpty() && s.orderTick(203_000).isEmpty() && s.tilesBusy() && !s.setTileOrder(back));
        ok("asked only after a while", id(s.orderTick(217_000).get(0)).equals("mgr_widgets_order_req") && s.orderTick(218_000).isEmpty());
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", j(r.get(0)).optString("data")).toString());
        ok("taken", answers.size() == 3 && answers.get(2)[0] && answers.get(2)[1] && !s.ordersPending() && s.apps.tilesInOrder(back.subList(0, 1)));

        // current face reported by the watch (after the tile edits, below)
        s.onMessage("{\"msgId\":\"mgr_clock_set_widget_req\",\"pkgName\":\"com.samsung.watchface-noblesse-a6\"}");
        ok("face picked on the watch: current updated, no reply", "com.samsung.watchface-noblesse-a6".equals(s.faces.current()) && changed[2] == 1
            && s.onMessage("{\"msgId\":\"mgr_clock_set_widget_req\",\"pkgName\":\"x\"}").isEmpty());

        // battery and storage
        r = s.requestDeviceInfo();
        ok("battery/storage request", r.size() == 1 && id(r.get(0)).equals("mgr_about_gear_battery_storage_ram_info_req"));
        ok("no device info yet", s.deviceInfo == null);
        List<HostManagerSession.Out> none2 = s.onMessage("{\"msgId\":\"mgr_about_gear_battery_storage_ram_info_res\",\"battery_level\":\"39\",\"battery_charge\":1,\"remaining_time\":70,"
            + "\"storage_total\":\"8589934592\",\"storage_used\":\"3964215296\",\"storage_remain\":\"4625719296\",\"ram_total\":1536,\"ram_used\":900,\"ram_remain\":636}");
        HostManagerSession.DeviceInfo di = s.deviceInfo;
        ok("battery/storage read (strings and numbers), no reply", none2.isEmpty() && di != null && di.battery == 39 && di.charging && di.remainingMinutes == 70
            && di.storageTotal == 8589934592L && di.storageUsed == 3964215296L && di.storageFree == 4625719296L);
        s.onMessage("{\"msgId\":\"mgr_about_gear_battery_storage_ram_info_res\",\"battery_level\":\"x\",\"battery_charge\":0}");
        ok("bad numbers: unknown, not an exception", s.deviceInfo.battery == -1 && !s.deviceInfo.charging && s.deviceInfo.storageTotal == -1);

        // worn
        ok("worn: unknown until reported", s.worn() == null);
        ok("value 1: worn; no reply", s.onMessage("{\"msgId\":\"mgr_gear_wear_onoff_req\",\"value\":1}").isEmpty() && Boolean.TRUE.equals(s.worn()));
        s.onMessage("{\"msgId\":\"mgr_gear_wear_onoff_req\",\"value\":2}");
        ok("value 2: not worn", Boolean.FALSE.equals(s.worn()));
        s.onMessage("{\"msgId\":\"mgr_gear_wear_onoff_req\",\"value\":-1}");
        ok("value -1: unknown (Samsung: 0)", s.worn() == null && s.wearValue == 0);
        s.onMessage("{\"msgId\":\"mgr_gear_wear_onoff_req\"}");
        ok("no value: kept", s.wearValue == 0);

        // quick replies
        s.onMessage("{\"msgId\":\"mgr_text_template_update_req\",\"quick_response\":[\"WDS_IME_MBODY_YES_M_TEMPLATE_ABB\",\"Running late\"],"
            + "\"call_decline\":[\"WDS_WNOTI_BODY_I_CANT_TALK_NOW_ABB\"]}");
        ok("quick replies from the watch, in order", s.quickReplies.equals(List.of("WDS_IME_MBODY_YES_M_TEMPLATE_ABB", "Running late"))
            && s.callDeclines.equals(List.of("WDS_WNOTI_BODY_I_CANT_TALK_NOW_ABB")));
        s.onMessage("{\"msgId\":\"mgr_text_template_update_req\",\"quick_response\":[\"only one list\"]}");
        ok("one list missing: both kept (as Samsung)", s.quickReplies.size() == 2);
        String longText = "a".repeat(40) + "😀";
        r = s.setTextTemplates(Arrays.asList("WDS_IME_MBODY_YES_M_TEMPLATE_ABB", " On\nmy way ", "", null, longText), List.of("Busy"));
        JSONArray q = j(r.get(0)).getJSONArray("quick_response");
        ok("set: built-in ids kept, text cleaned, blanks dropped, cut to 30", r.size() == 1 && id(r.get(0)).equals("mgr_text_template_update_req") && !r.get(0).secure
            && q.length() == 3 && q.getString(0).equals("WDS_IME_MBODY_YES_M_TEMPLATE_ABB") && q.getString(1).equals("On my way") && q.getString(2).length() == 30
            && j(r.get(0)).getJSONArray("call_decline").getString(0).equals("Busy"));
        ok("set: our lists become the known ones", s.quickReplies.size() == 3 && s.callDeclines.equals(List.of("Busy")));
        ok("set refused: empty list, or over Samsung's limits", s.setTextTemplates(List.of(), List.of("x")).isEmpty()
            && s.setTextTemplates(List.of("x"), Collections.nCopies(7, "y")).isEmpty() && s.setTextTemplates(Collections.nCopies(31, "y"), List.of("x")).isEmpty());
        ok("cut never splits an emoji", s.setTextTemplates(List.of("b".repeat(29) + "😀😀"), List.of("x")).size() == 1 && s.quickReplies.get(0).endsWith("😀")
            && s.quickReplies.get(0).codePointCount(0, s.quickReplies.get(0).length()) == 30);
        ok("status listener ran", changed[1] >= 6);

        // hidden apps (mgr_hide_apps_res tunnelled from the watch's home screen)
        HostManagerSession h = connected(true);
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());
        h.apps.setNames(WAPPS, WIDGETS);
        ok("no hide list yet: nothing sent", !h.apps.hiddenKnown() && h.setAppHidden("com.samsung.alarm", true).isEmpty());
        String hideList = new JSONObject().put("msgId", "mgr_hide_apps_res").put("data", new JSONArray()
            .put(new JSONObject().put("packageName", "com.samsung.w-taskmanager").put("className", "com.samsung.w-taskmanager").put("isHidden", "0"))
            .put(new JSONObject().put("packageName", "com.samsung.alarm").put("className", "com.samsung.alarm").put("isHidden", "0"))
            .put(new JSONObject().put("packageName", "com.samsung.w-music").put("className", "com.samsung.w-music").put("isHidden", "1"))).toString();
        String tunnel = new JSONObject().put("msgId", "mgr_app_message_delivery_req").put("from", "com.samsung.w-home").put("data", hideList).toString();
        h.onMessage(tunnel);
        ok("hide list read; an app in the order is never hidden", h.apps.hiddenKnown() && !h.apps.hidden("com.samsung.w-music")
            && !h.apps.hidden("com.samsung.alarm") && !h.apps.hidden("nope") && h.apps.hiddenApps().isEmpty());
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS.replace(
            "<item><packageName>com.samsung.w-music</packageName><className>com.samsung.w-music</className></item>", "")).toString());
        ok("hidden and out of the order: listed as hidden, named", h.apps.hidden("com.samsung.w-music")
            && h.apps.hiddenApps().size() == 1 && h.apps.hiddenApps().get(0).name.equals("Music"));
        String[] ans = new String[2];
        h.hideAnswered = (c, took) -> { ans[0] = c; ans[1] = String.valueOf(took); };
        r = h.setAppHidden("com.samsung.alarm", true);
        JSONObject outer = j(r.get(0)), inner = new JSONObject(outer.getString("data"));
        JSONArray items = inner.getJSONArray("data");
        ok("hide: tunnelled request, plain, no deviceid outside, deviceId inside", id(r.get(0)).equals("mgr_host_message_delivery_req") && !r.get(0).secure
            && !outer.has("deviceid") && inner.getString("msgId").equals("mgr_hide_apps_req") && inner.has("deviceId"));
        ok("hide: every app, only this one changed", items.length() == 3 && items.getJSONObject(1).getString("appid").equals("com.samsung.alarm")
            && items.getJSONObject(1).getBoolean("hide") && items.getJSONObject(2).getBoolean("hide") && !items.getJSONObject(0).getBoolean("hide"));
        List<HostManagerSession.Out> bulk = h.setAppsHidden(java.util.Map.of("com.samsung.alarm", true));   // restoring a backup
        ok("several at once: the same request, then the app order", bulk.size() == 2 && bulk.get(0).json.equals(r.get(0).json) && bulk.get(1).json.equals(r.get(1).json));
        ok("several at once: none when one is unknown", h.setAppsHidden(java.util.Map.of("com.samsung.alarm", true, "x.y", true)).isEmpty());
        h.setAppsHidden(java.util.Map.of("com.samsung.alarm", false));
        ok("recheck while unconfirmed: the order again", h.recheckHidden().size() == 1 && id(h.recheckHidden().get(0)).equals("mgr_apps_order_req"));
        ok("never the task manager, nor an unknown app", h.setAppHidden("com.samsung.w-taskmanager", true).isEmpty() && h.setAppHidden("x.y", true).isEmpty());
        ok("hide: then the app order, to check", r.size() == 2 && id(r.get(1)).equals("mgr_apps_order_req"));
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS.replace(
            "<item><packageName>com.samsung.alarm</packageName><className>com.samsung.alarm</className></item>", "")).toString());
        ok("confirmed: no more rechecks", h.recheckHidden().isEmpty());
        ok("gone from the order: hidden, taken", "com.samsung.alarm".equals(ans[0]) && "true".equals(ans[1]) && h.apps.hidden("com.samsung.alarm"));
        h.setAppHidden("com.samsung.alarm", false);
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS.replace(
            "<item><packageName>com.samsung.alarm</packageName><className>com.samsung.alarm</className></item>", "")).toString());
        ans[0] = null;
        ok("still missing after a show: no answer yet, still hidden", ans[0] == null && h.apps.hidden("com.samsung.alarm"));
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());   // a later order has it
        ok("back in the order: shown, taken", "true".equals(ans[1]) && !h.apps.hidden("com.samsung.alarm"));
        ok("other tunnelled messages leave the list alone", h.onMessage(new JSONObject().put("msgId", "mgr_app_message_delivery_req")
            .put("data", "{\"msgId\":\"something_else\"}").toString()).isEmpty() && !h.apps.hidden("com.samsung.alarm") && h.apps.hiddenKnown());

    }

    /** App details, icons, uninstall and open (wapplist flags; mgr_wapps_uninstall_req, mgr_application_launch_req). */
    @Test public void details() throws Exception {
        String wapps = "<Wapp>"
            + "<item><AppName>Maps</AppName><PackageName>com.example.maps</PackageName><ClassName>com.example.maps.Main</ClassName><ImageFileName>maps.png</ImageFileName>"
            + "<SettingFileName>null</SettingFileName><PreLoad>false</PreLoad><Version>2.1.0</Version><IsRemovable>true</IsRemovable><NoDisplay>false</NoDisplay></item>"
            + "<item><AppName>Alarm</AppName><PackageName>com.samsung.alarm</PackageName><ClassName>com.samsung.alarm</ClassName><ImageFileName>alarm.png</ImageFileName>"
            + "<PreLoad>true</PreLoad><IsRemovable>true</IsRemovable></item>"
            + "<item><AppName>Helper</AppName><PackageName>com.example.helper</PackageName><ClassName>com.example.helper</ClassName><ImageFileName>null</ImageFileName>"
            + "<PreLoad>false</PreLoad><IsRemovable>true</IsRemovable><NoDisplay>true</NoDisplay></item>"
            + "<item><AppName>Fixed</AppName><PackageName>com.example.fixed</PackageName><ClassName>com.example.fixed</ClassName><PreLoad>false</PreLoad></item>"
            + "</Wapp>";
        WatchApps w = new WatchApps();
        w.setNames(wapps, null);
        WatchApps.Info maps = w.info("com.example.maps");
        ok("details read: name, class, version, icon file, flags", maps != null && maps.name.equals("Maps") && maps.className.equals("com.example.maps.Main")
            && "2.1.0".equals(maps.version) && "maps.png".equals(maps.imageFile) && maps.removable && !maps.preloaded && !maps.noDisplay);
        ok("missing tags: no version, no icon, not removable", w.info("com.example.fixed").version == null && w.info("com.example.fixed").imageFile == null
            && !w.info("com.example.fixed").removable && w.info("com.example.helper").imageFile == null);
        ok("removable only: listed removable, shown, not preinstalled", w.removable("com.example.maps") && !w.removable("com.samsung.alarm")
            && !w.removable("com.example.helper") && !w.removable("com.example.fixed") && !w.removable("x") && !w.removable(null));
        String png = Base64.getEncoder().encodeToString(new byte[]{ (byte) 0x89, 'P', 'N', 'G' });
        ok("icons: only those an app names are kept", w.addIcons(List.of("maps.png", "face.png"), List.of(png, png)) == 1 && w.icon("com.example.maps").length == 4
            && w.icon("com.samsung.alarm") == null);
        ok("icons under a folder, or named after the class when the list names none", w.addIcons(List.of("/opt/x/com.example.fixed.png"), List.of(png)) == 1
            && w.icon("com.example.fixed") != null && w.icon("com.example.helper") == null);
        WatchApps named = new WatchApps(), later = new WatchApps(); named.setNames(wapps, null);
        ok("no list from the watch yet: nothing to save", later.listXml() == null);
        later.restoreNames(named.listXml());
        ok("saved names show, but still count as not known, nor as the watch's own", later.info("com.example.maps") != null && !later.namesKnown() && later.listXml() == null);
        later.setNames(wapps.replace("com.example.maps", "com.example.other"), null);
        ok("the watch's list replaces the saved one", later.namesKnown() && later.info("com.example.maps") == null && later.info("com.example.other") != null);
        later.restoreNames(named.listXml());
        ok("a saved list never replaces the watch's", later.info("com.example.maps") == null);
        WatchApps fresh = new WatchApps(); fresh.restoreIcons(w.icons()); fresh.setNames(wapps, null);
        ok("icons saved on the phone show before the watch sends its own", fresh.icon("com.example.maps") != null && fresh.icon("com.example.fixed") != null);
        w.setAppOrder("<data><item><packageName>com.example.maps</packageName><className>com.example.maps.Main</className></item>"
            + "<item><packageName>com.samsung.alarm</packageName><className>com.samsung.alarm</className></item></data>");
        ok("remove: gone from details, icon and order", w.remove("com.example.maps") && w.info("com.example.maps") == null && w.apps().size() == 1 && !w.remove("com.example.maps"));

        // the session
        HostManagerSession h = connected(false);
        h.onMessage(new JSONObject().put("msgId", "mgr_apps_info_res").put("wapplist", wapps).put("clocklist",
            "<ClockList><item><AppName>Face</AppName><PackageName>com.example.face</PackageName><ImageFileName>face.png</ImageFileName></item></ClockList>").toString());
        final int[] changed = { 0 }; h.appsChanged = () -> changed[0]++;
        List<HostManagerSession.Out> single = h.onMessage(new JSONObject().put("msgId", "mgr_apps_icon_res").put("imagenamearray", new JSONArray().put("maps.png").put("face.png").put("alarm.png"))
            .put("imagedataarray", new JSONArray().put(png).put(png).put("null")).toString());
        List<String> askedFor = new ArrayList<>(); for (HostManagerSession.Out x : single) if (id(x).equals("mgr_get_app_icon_req") && !x.secure) askedFor.add(j(x).optString("packageName") + "/" + j(x).optString("className"));
        ok("icons the watch left out are asked for one by one, not the hidden app's", askedFor.equals(List.of("com.samsung.alarm/com.samsung.alarm", "com.example.fixed/com.example.fixed")));
        ok("apps_icon_res: the app's icon kept, apps changed", h.apps.icon("com.example.maps") != null && changed[0] == 1);

        changed[0] = 0;
        h.onMessage(new JSONObject().put("msgId", "mgr_get_app_icon_res").put("packageName", "com.samsung.alarm").put("className", "com.samsung.alarm").put("appCategory", "WATCH_APP").put("iconData", png).put("result", "success").toString());
        ok("get_app_icon_res: that app's icon kept, apps changed", h.apps.icon("com.samsung.alarm") != null && changed[0] == 1);
        h.onMessage("{\"msgId\":\"mgr_get_app_icon_res\",\"packageName\":\"com.example.fixed\",\"className\":\"com.example.fixed\",\"result\":\"failure\"}");
        ok("a failure leaves the app without an icon", h.apps.icon("com.example.fixed") == null && changed[0] == 1);

        // sizes: one app at a time
        changed[0] = 0;
        List<HostManagerSession.Out> size = h.sizeRequests(false);
        List<String> sized = new ArrayList<>();
        while (size.size() == 1 && id(size.get(0)).equals("mgr_packageSize_req")) {
            String p = j(size.get(0)).optString("package_name"); sized.add(p);
            size = h.onMessage(new JSONObject().put("msgId", "mgr_packageSize_res").put("package_name", p).put("package_size", p.equals("com.example.fixed") ? "0" : "5242880").toString());
        }
        ok("sizes: each shown app asked in turn, the screen told once at the end", sized.equals(List.of("com.example.maps", "com.samsung.alarm", "com.example.fixed")) && size.isEmpty() && changed[0] == 1);
        ok("a size in bytes; 0 means the watch couldn't tell", h.apps.size("com.example.maps") == 5242880L && h.apps.size("com.example.fixed") == -1 && h.apps.size("x") == -1);
        ok("later only the unknown ones are asked", j(h.sizeRequests(false).get(0)).optString("package_name").equals("com.example.fixed"));

        HostManagerSession f = connected(false);
        f.refreshApps();
        List<HostManagerSession.Out> all = f.onMessage(new JSONObject().put("msgId", "mgr_apps_info_res").put("wapplist", wapps).toString());
        List<String> then = new ArrayList<>(), first = new ArrayList<>(); for (HostManagerSession.Out x : all) first.add(id(x));
        for (HostManagerSession.Out x : f.onMessage(new JSONObject().put("msgId", "mgr_apps_icon_res").put("imagenamearray", new JSONArray().put("maps.png")).put("imagedataarray", new JSONArray().put(png)).toString())) then.add(id(x));
        ok("a refresh without icons: all icons, then the sizes", first.contains("mgr_apps_icon_req") && !first.contains("mgr_packageSize_req") && then.contains("mgr_packageSize_req"));

        // last used apps first
        final Boolean[] sortOk = { null }; h.sortAnswered = k -> sortOk[0] = k;
        ok("sorting not known yet: nothing to change", h.sortByRecents == null && h.setSortByRecents(true).isEmpty());
        ok("the watch's own change is kept, without an answer", h.onMessage("{\"msgId\":\"mgr_setting_apps_order_type_req\",\"isSortByRecentsEnabled\":false}").isEmpty() && Boolean.FALSE.equals(h.sortByRecents));
        List<HostManagerSession.Out> so = h.setSortByRecents(true);
        ok("setSortByRecents: plain request with a boolean, kept only once the watch agrees", so.size() == 1 && !so.get(0).secure && Boolean.TRUE.equals(j(so.get(0)).opt("isSortByRecentsEnabled")) && !h.sortByRecents);
        h.onMessage("{\"msgId\":\"mgr_setting_apps_order_type_res\",\"result\":\"failure\"}");
        ok("a refusal keeps the old sorting", !h.sortByRecents && Boolean.FALSE.equals(sortOk[0]));
        h.setSortByRecents(true); h.onMessage("{\"msgId\":\"mgr_setting_apps_order_type_res\",\"result\":\"success\"}");
        ok("success: the new sorting; the same one again sends nothing", h.sortByRecents && Boolean.TRUE.equals(sortOk[0]) && h.setSortByRecents(true).isEmpty());

        // a new order while the last used apps come first: the order, then the sorting off, and no question in between
        HostManagerSession m = connected(true);
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", APPS).toString());
        m.onMessage("{\"msgId\":\"mgr_setting_apps_order_type_req\",\"isSortByRecentsEnabled\":true}");
        List<Boolean> took = new ArrayList<>(); m.appsOrderAnswered = (tiles, ok) -> took.add(ok);
        List<String> mk = new ArrayList<>(); for (WatchApps.App x : m.apps.apps()) mk.add(x.key()); Collections.reverse(mk);
        m.setAppOrder(mk); m.orderTick(0);
        List<HostManagerSession.Out> mo = m.orderTick(1_500);
        ok("moved while sorted by last used: the order first, then the sorting off, nothing else", mo.size() == 2 && id(mo.get(0)).equals("mgr_apps_order_res")
            && id(mo.get(1)).equals("mgr_setting_apps_order_type_req") && Boolean.FALSE.equals(j(mo.get(1)).opt("isSortByRecentsEnabled")));
        m.onMessage("{\"msgId\":\"mgr_setting_apps_order_type_res\",\"result\":\"success\"}");
        ok("sorting off; the order is checked when the watch reports it", Boolean.FALSE.equals(m.sortByRecents) && took.isEmpty());
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", m.apps.appOrderXml(mk)).toString());
        ok("the watch's own report confirms it", took.equals(List.of(true)) && m.apps.appsInOrder(mk) && !m.ordersPending() && m.orderTick(60_000).isEmpty());

        // more moves while one is on its way: one order at a time
        took.clear();
        List<String> m2 = new ArrayList<>(mk); m2.add(m2.remove(0)); String x2 = m.apps.appOrderXml(m2);
        List<String> m3 = new ArrayList<>(m2); m3.add(m3.remove(0)); String x3 = m.apps.appOrderXml(m3);
        m.setAppOrder(m2); m.orderTick(100_000);
        ok("m2 sent", m.orderTick(101_500).size() == 1);
        ok("moved again: shown at once, not sent while the watch works on the first", m.setAppOrder(m3) && m.apps.appsInOrder(m3) && m.orderTick(104_000).isEmpty());
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", x2).toString());
        ok("the first one's report doesn't move the list back", took.isEmpty() && m.apps.appsInOrder(m3) && m.orderTick(105_000).isEmpty());
        mo = m.orderTick(106_500);
        ok("then the newest goes out", mo.size() == 1 && j(mo.get(0)).optString("data").equals(x3));
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", x3).toString());
        ok("one result for both", took.equals(List.of(true)) && m.apps.appsInOrder(m3) && !m.ordersPending());

        // each move restarts the pause; an app that goes meanwhile; no report at all
        took.clear(); m.setAppOrder(m2); m.orderTick(200_000); m.setAppOrder(mk);
        ok("a move restarts the pause", m.orderTick(201_400).isEmpty() && m.orderTick(202_000).isEmpty() && m.orderTick(202_900).size() == 1);
        List<String> less = new ArrayList<>(mk); String gone = less.remove(0);
        String xl = m.apps.appOrderXml(mk).replaceFirst("<item><packageName>" + java.util.regex.Pattern.quote(gone.substring(0, gone.indexOf('/'))) + "</packageName>.*?</item>", "");
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", xl).toString());
        ok("an app gone from the watch's order doesn't count as lost", took.equals(List.of(true)) && m.apps.appsInOrder(less));
        took.clear(); List<String> l2 = new ArrayList<>(less); Collections.reverse(l2); m.setAppOrder(l2); m.orderTick(300_000); m.orderTick(301_500);
        String xr = m.apps.appOrderXml(l2); int asks = 0;
        for (long t = 302_000; t < 4_000_000; t += 3_000) asks += m.orderTick(t).size();
        ok("no report (the watch's display is off): asked three times, then waits, the list keeps ours", asks == 3 && took.isEmpty() && m.ordersPending() && m.ordersSent() && m.apps.appsInOrder(l2));
        m.onMessage(new JSONObject().put("msgId", "mgr_apps_order_res").put("data", xr).toString());
        ok("its report an hour later still confirms it", took.equals(List.of(true)) && !m.ordersPending());

        // phone apps with a watch part
        HostManagerSession.PhoneApp pa = new HostManagerSession.PhoneApp("Golf", "com.example.golf", "12", null, false), pb = new HostManagerSession.PhoneApp("Run", "com.example.run", "3", "1.2.0", true);
        ok("no companion apps: nothing sent", h.phoneApps(List.of(), List.of()).isEmpty());
        List<HostManagerSession.Out> each = h.phoneApps(List.of(pa, pb), List.of("com.example.old"));
        ok("a watch without sync-all: one message per app, no type", each.size() == 3 && !each.get(0).secure && id(each.get(0)).equals("mgr_gear_package_status_update_req") && !j(each.get(0)).has("type")
            && j(each.get(0)).optString("packagename").equals("com.example.golf") && j(each.get(0)).optString("minVer").equals("0.0.1") && Boolean.TRUE.equals(j(each.get(1)).opt("preloaded"))
            && j(each.get(2)).optString("status").equals("removed"));
        h.features.put("support.companionapplist.syncall", "true");
        List<HostManagerSession.Out> sync = h.phoneApps(List.of(pa, pb), List.of("com.example.old"));
        JSONObject sj = j(sync.get(0));
        ok("sync-all: one message, matching arrays of text", sync.size() == 1 && sj.optString("type").equals("sync") && sj.getJSONArray("packagename").toString().equals("[\"com.example.golf\",\"com.example.run\",\"com.example.old\"]")
            && sj.getJSONArray("status").toString().equals("[\"installed\",\"installed\",\"removed\"]") && sj.getJSONArray("version").toString().equals("[\"12\",\"3\",\"\"]")
            && sj.getJSONArray("minVer").toString().equals("[\"0.0.1\",\"1.2.0\",\"\"]") && sj.getJSONArray("preloaded").toString().equals("[\"false\",\"true\",\"false\"]") && sj.getJSONArray("name").length() == 3);

        List<HostManagerSession.Out> again = h.refreshApps();
        List<HostManagerSession.Out> listAgain = h.onMessage(new JSONObject().put("msgId", "mgr_apps_info_res").put("wapplist", wapps).toString());
        boolean askedIcons = false; for (HostManagerSession.Out x : listAgain) askedIcons |= id(x).equals("mgr_apps_icon_req") || id(x).equals("mgr_get_app_icon_req");
        ok("a refresh asks neither for all icons nor again for one the watch was asked for", again.size() == 2 && !askedIcons);
        h.apps.restoreIcons(Map.of("com.example.fixed.png", new byte[]{ 1 }, "alarm.png", new byte[]{ 1 }));
        h.refreshApps(); askedIcons = false;
        for (HostManagerSession.Out x : h.onMessage(new JSONObject().put("msgId", "mgr_apps_info_res").put("wapplist", wapps).toString())) askedIcons |= id(x).equals("mgr_apps_icon_req");
        ok("a refresh with every icon known doesn't ask for them (the big message holds up the link)", !askedIcons && h.apps.withoutIcon().isEmpty());
        askedIcons = false;
        for (HostManagerSession.Out x : h.onMessage(new JSONObject().put("msgId", "mgr_apps_info_res").put("wapplist", wapps).toString())) askedIcons |= id(x).equals("mgr_apps_icon_req");
        ok("an app list the phone didn't ask for still asks icons, as Samsung", askedIcons);
        List<HostManagerSession.Out> open = h.openApp("com.example.maps");
        ok("openApp: plain mgr_application_launch_req {packageName, className}", open.size() == 1 && !open.get(0).secure && id(open.get(0)).equals("mgr_application_launch_req")
            && j(open.get(0)).optString("packageName").equals("com.example.maps") && j(open.get(0)).optString("className").equals("com.example.maps.Main"));
        ok("openApp refuses an unknown or hidden-from-display app", h.openApp("x").isEmpty() && h.openApp("com.example.helper").isEmpty());
        final String[] launched = { null }; h.appLaunched = r -> launched[0] = r;
        h.onMessage("{\"msgId\":\"mgr_application_launch_res\",\"result\":\"success\",\"reason\":0}");
        ok("launch_res -> appLaunched with the watch's result", "success".equals(launched[0]));

        ok("removeApp refuses preinstalled, not removable, not shown, unknown apps and faces", h.removeApp("com.samsung.alarm").isEmpty() && h.removeApp("com.example.fixed").isEmpty()
            && h.removeApp("com.example.helper").isEmpty() && h.removeApp("x").isEmpty() && h.removeApp("com.example.face").isEmpty());
        final String[] removed = { null }; final Boolean[] removedOk = { null };
        h.appRemoved = (p, k) -> { removed[0] = p; removedOk[0] = k; };
        List<HostManagerSession.Out> rm = h.removeApp("com.example.maps");
        ok("removeApp: plain mgr_wapps_uninstall_req with the package", rm.size() == 1 && !rm.get(0).secure && id(rm.get(0)).equals("mgr_wapps_uninstall_req")
            && j(rm.get(0)).optString("packageName").equals("com.example.maps") && j(rm.get(0)).optString("companion_packageName").equals("null"));
        boolean through; try { h.checkOutgoing("mgr_wapps_uninstall_req"); through = true; } catch (SecurityException e) { through = false; }
        boolean twice; try { h.checkOutgoing("mgr_wapps_uninstall_req"); twice = true; } catch (SecurityException e) { twice = false; }
        ok("the send point lets that one request through, once", through && !twice);
        List<HostManagerSession.Out> fail = h.onMessage("{\"msgId\":\"mgr_wapps_uninstall_res\",\"result\":\"failure\",\"reason\":2,\"errorcode\":5}");
        ok("uninstall_res failure -> kept, listener told", "com.example.maps".equals(removed[0]) && Boolean.FALSE.equals(removedOk[0]) && h.apps.info("com.example.maps") != null && fail.isEmpty());
        h.removeApp("com.example.maps"); removed[0] = null;
        List<HostManagerSession.Out> done = h.onMessage("{\"msgId\":\"mgr_wapps_uninstall_res\",\"result\":\"com.example.maps\",\"reason\":1,\"errorcode\":0}");
        ok("uninstall_res reason 1 -> removed, listener told, order asked again", "com.example.maps".equals(removed[0]) && Boolean.TRUE.equals(removedOk[0])
            && h.apps.info("com.example.maps") == null && done.size() == 1 && id(done.get(0)).equals("mgr_apps_order_req"));
        ok("faces untouched by an app's removal", h.faces.list().size() == 1);

        // the watch's own changes
        changed[0] = 0;
        List<HostManagerSession.Out> wl = h.onMessage(new JSONObject().put("msgId", "mgr_wapps_list_req").put("clocklist", wapps).put("wapplistname", "wapplist.xml")
            .put("imagenamearray", new JSONArray().put("maps.png")).put("imagedataarray", new JSONArray().put(png)).toString());
        ok("the watch's wapps_list_req: list and icons kept, success answered", h.apps.info("com.example.maps") != null && h.apps.icon("com.example.maps") != null
            && changed[0] == 1 && wl.size() == 1 && id(wl.get(0)).equals("mgr_wapps_list_res") && j(wl.get(0)).optString("result").equals("success"));
        List<HostManagerSession.Out> un = h.onMessage("{\"msgId\":\"mgr_wapps_uninstall_req\",\"result\":\"com.example.maps\",\"reason\":1}");
        ok("an app uninstalled on the watch: dropped, order asked", h.apps.info("com.example.maps") == null && un.size() == 1 && id(un.get(0)).equals("mgr_apps_order_req"));
        ok("an unknown package uninstalled on the watch: nothing", h.onMessage("{\"msgId\":\"mgr_wapps_uninstall_req\",\"result\":\"x\"}").isEmpty());
        h.onMessage(new JSONObject().put("msgId", "mgr_update_checklist_ind").put("wapplist", wapps).toString());
        ok("update_checklist_ind: list kept, no answer", h.apps.info("com.example.maps") != null);
        List<HostManagerSession.Out> self = h.onMessage("{\"msgId\":\"mgr_wapps_install_res\",\"returncode\":1,\"packagename\":\"com.example.new\"}");
        ok("an install the watch made itself: app list and order asked", self.size() == 2 && id(self.get(0)).equals("mgr_apps_info_req") && id(self.get(1)).equals("mgr_apps_order_req"));
    }

    @Test public void addAndRemoveTiles() throws Exception {
        WatchApps w = new WatchApps();
        ok("nothing to add before the lists", w.addableTiles().isEmpty() && w.tileListXml(List.of()) == null);
        w.setNames(WAPPS, WIDGETS); w.setTileOrder(TILES);
        List<WatchApps.TileType> add = w.addableTiles();
        List<String> names = new ArrayList<>(); for (WatchApps.TileType t : add) names.add(t.name);
        ok("addable: under MaxCount (0 no limit), a non-number never; by app then name", names.equals(List.of("Heart rate", "Steps")));
        WatchApps.TileType hr = add.get(0);
        List<WatchApps.Tile> tl = w.tiles();
        List<String> keys = new ArrayList<>(List.of(tl.get(0).key(), hr.key(), tl.get(1).key()));
        String x = w.tileListXml(keys);
        ok("add: new tile with uid temp, in place, renumbered", x != null && x.contains("<widgetID>hr.shealth_gear</widgetID><uid>temp</uid><order>2</order>")
            && x.contains("<uid>12</uid><order>3</order>") && x.contains("<unloadedWidgets/>"));
        ok("remove: a tile left out is left out", w.tileListXml(List.of(tl.get(1).key())).indexOf("shealth") < 0);
        ok("Steps twice is fine (no limit); Heart rate twice is not; Odd never",
            w.tileListXml(List.of(tl.get(0).key(), tl.get(1).key(), add.get(1).key())) != null
            && w.tileListXml(List.of(hr.key(), hr.key())) == null
            && w.tileListXml(List.of("+org.example.odd/odd.widget")) == null);
        ok("Weather (MaxCount 1, on the watch already) can't be added again", w.tileListXml(List.of(tl.get(1).key(), "+com.samsung.weather/weather.widget")) == null);
        ok("unknown, mismatched package, repeated keys refused", w.tileListXml(List.of("+x/y")) == null
            && w.tileListXml(List.of("+com.samsung.weather/hr.shealth_gear")) == null && w.tileListXml(List.of(tl.get(0).key(), tl.get(0).key())) == null
            && w.tileListXml(List.of("a/b/c")) == null);
        List<String> many = new ArrayList<>(); for (int i = 0; i < WatchApps.MAX_TILES + 1; i++) many.add(add.get(1).key());
        ok("at most 15 tiles", w.tileListXml(many) == null && w.tileListXml(many.subList(0, WatchApps.MAX_TILES)) != null);
        ok("ids for the check", w.tileIds(keys).equals(List.of("com.samsung.shealth_gear/dashboard.shealth_gear", "com.samsung.shealth_gear/hr.shealth_gear", "com.samsung.weather/weather.widget")));

        WatchApps locked = new WatchApps(); locked.setNames(WAPPS, WIDGETS);
        locked.setTileOrder(TILES.replace("<widgetEditEnabled>1", "<widgetEditEnabled>0"));
        ok("locked: nothing to add, nothing sent", locked.addableTiles().isEmpty() && locked.tileListXml(List.of()) == null);

        // through the session: our own file read back with uid temp is not the answer; the watch's is
        HostManagerSession s = connected(true);
        s.apps.setNames(WAPPS, WIDGETS);
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", TILES).toString());
        List<Boolean[]> answers = new ArrayList<>();
        s.appsOrderAnswered = (tiles, took) -> answers.add(new Boolean[] { tiles, took });
        List<HostManagerSession.Out> r = s.setTiles(keys);
        ok("set tiles: the list (no deviceid), no question with it", r.size() == 1 && id(r.get(0)).equals("mgr_widgets_order_res") && !j(r.get(0)).has("deviceid")
            && j(r.get(0)).optString("data").contains("<uid>temp</uid>"));
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", j(r.get(0)).optString("data")).toString());
        ok("read back with temp: waiting, and no edits meanwhile", answers.isEmpty() && s.apps.tilesSettling() && s.setTiles(List.of()).isEmpty()
            && s.apps.addableTiles().size() == 1);
        String real = j(r.get(0)).optString("data").replace("<uid>temp</uid>", "<uid>31</uid>");
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", real).toString());
        ok("the watch's list with its own uid: taken", answers.size() == 1 && answers.get(0)[0] && answers.get(0)[1] && s.apps.tiles().size() == 3
            && s.apps.tiles().get(1).uid.equals("31"));
        r = s.setTiles(List.of(s.apps.tiles().get(0).key()));
        s.onMessage(new JSONObject().put("msgId", "mgr_widgets_order_res").put("data", TILES).toString());
        ok("a removal the watch didn't take: not taken", r.size() == 1 && answers.size() == 2 && !answers.get(1)[1]);
        ok("no tiles without support.widgets", connected(false).setTiles(keys).isEmpty());
    }
}

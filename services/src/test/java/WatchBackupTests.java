import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.WatchApps;
import io.github.nicosp.watchbridge.services.WatchBackup;
import io.github.nicosp.watchbridge.services.WatchFaces;
import io.github.nicosp.watchbridge.services.WatchSettings;

import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/** A backup of the watch made by Watch Bridge (WatchBackup): what goes in, and reading it back. */
public class WatchBackupTests extends Checks {

    @Test public void run() throws Exception {
        WatchSettings s = new WatchSettings();                          // the Watch3's settings (2026-12-12)
        for (String c : new String[] { "display", "sound", "advancedfeatures", "watchface" }) s.accept(WatchSettingsTests.fullsync(c));
        s.change(WatchSettings.DND_NOW, "true"); s.change(WatchSettings.THEATER, "true");
        WatchFaces f = new WatchFaces();
        f.setList(WatchFacesTests.LIST); f.setCurrent("org.example.tj");
        WatchApps a = new WatchApps();
        a.setAppOrder(WatchAppsTests.APPS); a.setTileOrder(WatchAppsTests.TILES); a.setNames(WatchAppsTests.WAPPS, WatchAppsTests.WIDGETS);
        a.setHidden(new JSONArray().put(new JSONObject().put("packageName", "com.example.hid").put("className", "com.example.hid").put("isHidden", "1"))
            .put(new JSONObject().put("packageName", "com.samsung.alarm").put("className", "com.samsung.alarm").put("isHidden", "0")));
        List<WatchBackup.Pkg> kept = List.of(
            new WatchBackup.Pkg("org.example.tj", "1.0.2", "Tom & Jerry", "org.example.tj.tpk", true),
            new WatchBackup.Pkg("com.example.hid", null, null, "com.example.hid.wgt", false),
            new WatchBackup.Pkg("com.example.gone", "3", "Gone", "com.example.gone.tpk", false));

        WatchBackup b = WatchBackup.of(s, f, a, kept);
        ok("settings: the user's choices, not what is on right now", "6".equals(b.settings.get(WatchSettings.BRIGHTNESS))
            && "22:00".equals(b.settings.get(WatchSettings.DND_START)) && "2".equals(b.settings.get(WatchSettings.THEATER_HOURS))
            && "0,1,2,3,4,5,6".equals(b.settings.get(WatchSettings.DND_DAYS))
            && !b.settings.containsKey(WatchSettings.DND_NOW) && !b.settings.containsKey(WatchSettings.DND_UNTIL)
            && !b.settings.containsKey(WatchSettings.THEATER) && !b.settings.containsKey(WatchSettings.GOODNIGHT));
        ok("every setting the watch listed, except the four momentary ones", b.settings.size() == WatchBackup.SETTINGS.size()
            && WatchBackup.SETTINGS.size() == WatchSettings.SETTINGS.size() - 4);
        ok("faces: the watch's order and the current one", b.faceOrder.equals(List.of("com.samsung.watchface.info", "org.example.tj", "com.example.noname"))
            && "org.example.tj".equals(b.currentFace));
        ok("apps: the order without the task manager, the hidden one", b.appOrder.equals(List.of("com.samsung.alarm/com.samsung.alarm",
            "org.example.a&b/org.example.Main", "com.samsung.w-music/com.samsung.w-music")) && b.hiddenApps.equals(List.of("com.example.hid/com.example.hid")));
        ok("tiles: package/widgetID, without the watch's uid", b.tileOrder.equals(List.of("com.samsung.shealth_gear/dashboard.shealth_gear", "com.samsung.weather/weather.widget")));
        ok("packages: only those still on the watch (a face, a hidden app)", b.packages.size() == 2
            && b.packages.get(0).packageId.equals("org.example.tj") && b.packages.get(1).packageId.equals("com.example.hid"));

        b.model = "SM-R850"; b.created = "2026-12-15T10:00:00Z"; b.appVersion = "0.0.20";
        WatchBackup r = WatchBackup.parse(b.toJson());
        ok("read back: the same", r.settings.equals(b.settings) && r.faceOrder.equals(b.faceOrder) && "org.example.tj".equals(r.currentFace)
            && r.appOrder.equals(b.appOrder) && r.tileOrder.equals(b.tileOrder) && r.hiddenApps.equals(b.hiddenApps)
            && "SM-R850".equals(r.model) && "2026-12-15T10:00:00Z".equals(r.created) && "0.0.20".equals(r.appVersion));
        WatchBackup.Pkg p = r.packages.get(0), q = r.packages.get(1);
        ok("read back: packages", r.packages.size() == 2 && p.watchFace && "1.0.2".equals(p.version) && "Tom & Jerry".equals(p.label)
            && "org.example.tj.tpk".equals(p.file) && !q.watchFace && q.version == null && q.label == null);

        ok("nothing known: an empty backup", WatchBackup.of(new WatchSettings(), new WatchFaces(), new WatchApps(), null).toJson().contains("\"format\": 1"));
        ok("not a backup, or from a newer version: refused", refused("{}") && refused("{\"format\":2}") && refused("[]") && refused("not json"));

        JSONObject odd = new JSONObject().put("format", 1)
            .put("settings", new JSONObject().put("brightness", "4").put(WatchSettings.DND_NOW, "true").put("voiceAssistant", "true"))
            .put("faces", new JSONObject().put("order", new JSONArray().put("a").put("a").put("").put("b")))
            .put("packages", new JSONArray()
                .put(new JSONObject().put("packageId", "x").put("file", "../x.tpk"))
                .put(new JSONObject().put("packageId", "y").put("file", "dir/y.tpk"))
                .put(new JSONObject().put("packageId", "z").put("file", ".z"))
                .put(new JSONObject().put("packageId", "").put("file", "e.tpk"))
                .put(new JSONObject().put("packageId", "ok").put("file", "ok-1.0.tpk")));
        WatchBackup o = WatchBackup.parse(odd.toString());
        ok("only settings a backup keeps; the rest dropped", o.settings.size() == 1 && "4".equals(o.settings.get(WatchSettings.BRIGHTNESS)));
        ok("orders: no empty names, each once", o.faceOrder.equals(List.of("a", "b")) && o.appOrder.isEmpty() && o.currentFace == null);
        ok("package files that could leave packages/ dropped", o.packages.size() == 1 && o.packages.get(0).file.equals("ok-1.0.tpk"));
    }

    /** Restoring onto the watch as it is now: only what differs, nothing removed, new things left alone. */
    @Test public void restorePlan() throws Exception {
        WatchSettings s = new WatchSettings();
        for (String c : new String[] { "display", "sound", "advancedfeatures", "watchface" }) s.accept(WatchSettingsTests.fullsync(c));
        WatchBackup b = new WatchBackup();
        b.settings.put(WatchSettings.BRIGHTNESS, "6"); b.settings.put(WatchSettings.DND_START, "23:30"); b.settings.put(WatchSettings.SCREEN_TIMEOUT, "3");
        b.faceOrder.addAll(List.of("org.example.tj", "com.example.gone", "com.samsung.watchface.info"));
        b.currentFace = "org.example.tj";
        b.appOrder.addAll(List.of("com.samsung.w-music/com.samsung.w-music", "com.samsung.alarm/com.samsung.alarm"));
        b.hiddenApps.add("com.example.hid/com.example.hid");
        b.tileOrder.addAll(List.of("com.samsung.weather/weather.widget", "com.example.gone/w", "com.samsung.shealth_gear/dashboard.shealth_gear"));
        b.packages.add(new WatchBackup.Pkg("org.example.tj", "1", "TJ", "org.example.tj.tpk", true));
        b.packages.add(new WatchBackup.Pkg("com.example.new", "1", "New", "com.example.new.tpk", false));

        ok("settings: only those that differ", b.settingChanges(s).equals(Map.of(WatchSettings.DND_START, "23:30", WatchSettings.SCREEN_TIMEOUT, "3")));
        ok("nothing known: no setting changes", b.settingChanges(new WatchSettings()).isEmpty());

        WatchFaces f = new WatchFaces(); f.setList(WatchFacesTests.LIST); f.setCurrent("com.samsung.watchface.info");
        WatchApps a = new WatchApps();
        a.setAppOrder(WatchAppsTests.APPS); a.setTileOrder(WatchAppsTests.TILES); a.setNames(WatchAppsTests.WAPPS, WatchAppsTests.WIDGETS);
        a.setHidden(new JSONArray().put(hide("com.example.hid", "0")).put(hide("com.samsung.alarm", "0")).put(hide("com.samsung.w-music", "0"))
            .put(hide("org.example.a&b", "0")).put(hide("com.samsung.w-taskmanager", "0")).put(hide("com.example.extra", "1")));

        ok("install: the kept package the watch doesn't have", b.toInstall(f, a).size() == 1 && b.toInstall(f, a).get(0).packageId.equals("com.example.new"));
        ok("faces: the saved order, a face gone skipped, a new one after", List.of("org.example.tj", "com.samsung.watchface.info", "com.example.noname").equals(b.faceOrderFor(f)));
        ok("face to show: the saved one, when the watch has it", "org.example.tj".equals(b.faceToShow(f)));
        f.setCurrent("org.example.tj");
        ok("face to show: none when it shows already", b.faceToShow(f) == null);
        WatchBackup gone = new WatchBackup(); gone.currentFace = "com.example.gone";
        ok("face to show: none when the watch doesn't have it", gone.faceToShow(f) == null);
        ok("apps: the saved order, apps the backup didn't know after", List.of("com.samsung.w-music/com.samsung.w-music",
            "com.samsung.alarm/com.samsung.alarm", "org.example.a&b/org.example.Main").equals(b.appOrderFor(a)));
        ok("tiles: matched by package/widgetID, with the watch's uids", List.of("com.samsung.weather/weather.widget/12",
            "com.samsung.shealth_gear/dashboard.shealth_gear/11").equals(b.tileOrderFor(a)));
        ok("hide: the app hidden in the backup; an app it didn't know left alone", b.hideChangesFor(a).equals(Map.of("com.example.hid", true)));

        WatchBackup same = WatchBackup.of(s, f, a, null);
        ok("a backup of the watch as it is: nothing to change", same.settingChanges(s).isEmpty() && same.faceOrderFor(f) == null && same.faceToShow(f) == null
            && same.appOrderFor(a) == null && same.tileOrderFor(a) == null && same.hideChangesFor(a).isEmpty() && same.toInstall(f, a).isEmpty());
        ok("nothing listed yet: no orders", b.faceOrderFor(new WatchFaces()) == null && b.appOrderFor(new WatchApps()) == null && b.tileOrderFor(new WatchApps()) == null);

        org.json.JSONArray req = a.hideRequest(Map.of("com.example.hid", true, "com.samsung.alarm", true));
        Map<String, Boolean> sent = new java.util.HashMap<>();
        for (int i = 0; i < req.length(); i++) { JSONObject o = req.getJSONObject(i); sent.put(o.getString("appid"), o.getBoolean("hide")); }
        ok("hide several at once: every listed app, the changed ones set, the rest as they were", sent.equals(Map.of("com.example.hid", true,
            "com.samsung.alarm", true, "com.samsung.w-music", false, "org.example.a&b", false, "com.samsung.w-taskmanager", false, "com.example.extra", true)));
        ok("hide several: refused for an app the watch doesn't list, or the task manager", a.hideRequest(Map.of("com.example.hid", true, "x.y", true)) == null
            && a.hideRequest(Map.of("com.samsung.w-taskmanager", true)) == null && a.hideRequest(Map.of()) == null);
    }
    private static JSONObject hide(String app, String hidden) throws Exception {
        return new JSONObject().put("packageName", app).put("className", app).put("isHidden", hidden);
    }

    private static boolean refused(String json) {
        try { WatchBackup.parse(json); return false; } catch (Exception e) { return true; }
    }
}

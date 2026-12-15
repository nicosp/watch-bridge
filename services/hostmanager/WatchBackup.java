package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A backup of the watch that Watch Bridge can make without Samsung's servers (HOSTMANAGER.md §5,
 * "Backup & restore"): the user's settings choices, the order of faces, apps and tiles, which face
 * shows, which apps are hidden, and the package files of the faces and apps Watch Bridge installed.
 * App data and health data are out of reach (Samsung backs those up only through Samsung Cloud).
 * <p>
 * Saved as backup.json next to the package files (packages/&lt;file&gt;) in one zip. Pure Java.
 */
public final class WatchBackup {
    public static final int FORMAT = 1;

    /**
     * The settings a backup keeps: every one Watch Bridge may change except what is on right now
     * (Do Not Disturb now and its end time, theater mode, goodnight mode), which restoring later
     * would switch on at the wrong time.
     */
    public static final List<String> SETTINGS;
    static {
        Set<String> momentary = Set.of(WatchSettings.DND_NOW, WatchSettings.DND_UNTIL, WatchSettings.THEATER, WatchSettings.GOODNIGHT);
        List<String> l = new ArrayList<>();
        for (String id : WatchSettings.SETTINGS.keySet()) if (!momentary.contains(id)) l.add(id);
        SETTINGS = Collections.unmodifiableList(l);
    }

    /** A package file kept after Watch Bridge installed it. file: its name in packages/. */
    public static final class Pkg {
        public final String packageId, version, label, file; public final boolean watchFace;
        public Pkg(String packageId, String version, String label, String file, boolean watchFace) {
            this.packageId = packageId; this.version = version; this.label = label; this.file = file; this.watchFace = watchFace;
        }
    }

    public String model, created, appVersion;
    /** Setting id (WatchSettings) -> value, as the watch reported it. */
    public final Map<String, String> settings = new LinkedHashMap<>();
    public String currentFace;
    /** Face package names, in the watch's order. */
    public final List<String> faceOrder = new ArrayList<>();
    /** Apps as package/class (WatchApps.App.key), in the watch's order, without the task manager. */
    public final List<String> appOrder = new ArrayList<>();
    /**
     * Tiles as package/widgetID, in the watch's order. The watch's uid is left out: it names one
     * tile on one watch, and changes when a tile is added again.
     */
    public final List<String> tileOrder = new ArrayList<>();
    /** Hidden apps as package/class. */
    public final List<String> hiddenApps = new ArrayList<>();
    public final List<Pkg> packages = new ArrayList<>();

    /**
     * A backup of what the phone knows of the watch now. kept: the package files Watch Bridge has;
     * only those for faces and apps the watch still lists are taken.
     */
    public static WatchBackup of(WatchSettings s, WatchFaces f, WatchApps a, List<Pkg> kept) {
        WatchBackup b = new WatchBackup();
        for (String id : SETTINGS) { String v = s.get(id); if (v != null) b.settings.put(id, v); }
        b.currentFace = f.current();
        Set<String> installed = new HashSet<>();
        for (WatchFaces.Face x : f.list()) { b.faceOrder.add(x.packageName); installed.add(x.packageName); }
        for (WatchApps.App x : a.apps()) b.appOrder.add(x.key());
        for (WatchApps.Tile x : a.tiles()) b.tileOrder.add(x.packageName + "/" + x.widgetId);
        for (WatchApps.App x : a.hiddenApps()) b.hiddenApps.add(x.key());
        for (WatchApps.App x : a.apps()) installed.add(x.packageName);
        for (WatchApps.App x : a.hiddenApps()) installed.add(x.packageName);
        if (kept != null) for (Pkg p : kept) if (p.packageId != null && (installed.contains(p.packageId) || a.info(p.packageId) != null)) b.packages.add(p);
        return b;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject().put("format", FORMAT);
            if (model != null) o.put("model", model);
            if (created != null) o.put("created", created);
            if (appVersion != null) o.put("appVersion", appVersion);
            JSONObject st = new JSONObject(); for (Map.Entry<String, String> e : settings.entrySet()) st.put(e.getKey(), e.getValue());
            o.put("settings", st);
            JSONObject faces = new JSONObject().put("order", new JSONArray(faceOrder));
            if (currentFace != null) faces.put("current", currentFace);
            o.put("faces", faces);
            o.put("apps", new JSONObject().put("order", new JSONArray(appOrder)).put("hidden", new JSONArray(hiddenApps)));
            o.put("tiles", new JSONObject().put("order", new JSONArray(tileOrder)));
            JSONArray pk = new JSONArray();
            for (Pkg p : packages) {
                JSONObject x = new JSONObject().put("packageId", p.packageId).put("file", p.file).put("watchFace", p.watchFace);
                if (p.version != null) x.put("version", p.version);
                if (p.label != null) x.put("label", p.label);
                pk.put(x);
            }
            return o.put("packages", pk).toString(2);
        } catch (JSONException e) { throw new RuntimeException(e); }
    }

    /**
     * Reads backup.json. Refuses a newer format, and anything that isn't a backup. Settings this
     * version doesn't keep, and package files whose name could leave packages/, are dropped.
     */
    public static WatchBackup parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        int format = o.optInt("format", 0);
        if (format < 1) throw new JSONException("not a Watch Bridge backup");
        if (format > FORMAT) throw new JSONException("made by a newer Watch Bridge (format " + format + ")");
        WatchBackup b = new WatchBackup();
        b.model = o.optString("model", null); b.created = o.optString("created", null); b.appVersion = o.optString("appVersion", null);
        JSONObject st = o.optJSONObject("settings");
        if (st != null) for (String id : SETTINGS) if (st.has(id)) b.settings.put(id, st.optString(id));
        JSONObject faces = o.optJSONObject("faces");
        if (faces != null) { b.currentFace = faces.optString("current", null); strings(faces.optJSONArray("order"), b.faceOrder); }
        JSONObject apps = o.optJSONObject("apps");
        if (apps != null) { strings(apps.optJSONArray("order"), b.appOrder); strings(apps.optJSONArray("hidden"), b.hiddenApps); }
        JSONObject tiles = o.optJSONObject("tiles");
        if (tiles != null) strings(tiles.optJSONArray("order"), b.tileOrder);
        JSONArray pk = o.optJSONArray("packages");
        if (pk != null) for (int i = 0; i < pk.length(); i++) {
            JSONObject x = pk.optJSONObject(i); if (x == null) continue;
            String id = x.optString("packageId", ""), file = x.optString("file", "");
            if (id.isEmpty() || !safeFileName(file)) continue;
            b.packages.add(new Pkg(id, x.optString("version", null), x.optString("label", null), file, x.optBoolean("watchFace")));
        }
        return b;
    }
    private static void strings(JSONArray a, List<String> out) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) { String s = a.optString(i, ""); if (!s.isEmpty() && !out.contains(s)) out.add(s); }
    }

    // ---- restoring: what to change on the watch as it is now ----
    // Each part is worked out against the watch's current lists, so a restore changes only what
    // differs, never removes anything, and leaves faces, apps and tiles the backup didn't know alone
    // (after the ones it knows, in their current order).

    /** The settings to change (id -> value): those the watch lists with another value. */
    public Map<String, String> settingChanges(WatchSettings s) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : settings.entrySet()) {
            String now = s.get(e.getKey());
            if (now != null && !now.equals(e.getValue())) out.put(e.getKey(), e.getValue());
        }
        return out;
    }
    /** The kept packages the watch doesn't have. */
    public List<Pkg> toInstall(WatchFaces f, WatchApps a) {
        Set<String> on = new HashSet<>();
        for (WatchFaces.Face x : f.list()) on.add(x.packageName);
        for (WatchApps.App x : a.apps()) on.add(x.packageName);
        for (WatchApps.App x : a.hideListApps()) on.add(x.packageName);
        List<Pkg> out = new ArrayList<>();
        for (Pkg p : packages) if (!on.contains(p.packageId) && a.info(p.packageId) == null) out.add(p);
        return out;
    }
    /** The face order to set, or null when it is already so (or the watch hasn't listed its faces). */
    public List<String> faceOrderFor(WatchFaces f) {
        List<String> now = new ArrayList<>(); for (WatchFaces.Face x : f.list()) now.add(x.packageName);
        return changed(merged(faceOrder, now), now);
    }
    /** The face to show, or null when it shows already or the watch doesn't have it. */
    public String faceToShow(WatchFaces f) {
        if (currentFace == null || currentFace.equals(f.current())) return null;
        for (WatchFaces.Face x : f.list()) if (x.packageName.equals(currentFace)) return currentFace;
        return null;
    }
    /** The app order (WatchApps.App keys) to set, or null when it is already so. */
    public List<String> appOrderFor(WatchApps a) {
        if (!a.appsKnown()) return null;
        List<String> now = new ArrayList<>(); for (WatchApps.App x : a.apps()) now.add(x.key());
        return changed(merged(appOrder, now), now);
    }
    /**
     * The tile order (WatchApps.Tile keys, with the watch's uids) to set, or null when it is already so
     * or the watch doesn't allow it. Saved tiles are matched by package/widgetID, in turn when the same
     * tile is there more than once.
     */
    public List<String> tileOrderFor(WatchApps a) {
        if (!a.tilesKnown() || !a.tilesEditable()) return null;
        List<String> now = new ArrayList<>();
        Map<String, List<String>> byWidget = new LinkedHashMap<>();
        for (WatchApps.Tile t : a.tiles()) { now.add(t.key()); byWidget.computeIfAbsent(t.packageName + "/" + t.widgetId, k -> new ArrayList<>()).add(t.key()); }
        List<String> out = new ArrayList<>();
        for (String w : tileOrder) { List<String> keys = byWidget.get(w); if (keys != null && !keys.isEmpty()) out.add(keys.remove(0)); }
        for (String k : now) if (!out.contains(k)) out.add(k);
        return changed(out, now);
    }
    /**
     * The apps to hide (true) or show (false), by class name: those the backup knew whose state
     * differs. Apps installed since the backup are left as they are. Empty when nothing changes or the
     * watch hasn't sent its hide list.
     */
    public Map<String, Boolean> hideChangesFor(WatchApps a) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (WatchApps.App x : a.hideListApps()) {
            String k = x.key(); boolean want = hiddenApps.contains(k);
            if (!want && !appOrder.contains(k)) continue;
            if (a.hidden(x.className) != want) out.put(x.className, want);
        }
        return out;
    }
    /** saved, without what isn't there now, then the rest of now in its order. */
    static List<String> merged(List<String> saved, List<String> now) {
        List<String> out = new ArrayList<>();
        for (String k : saved) if (now.contains(k) && !out.contains(k)) out.add(k);
        for (String k : now) if (!out.contains(k)) out.add(k);
        return out;
    }
    private static List<String> changed(List<String> want, List<String> now) { return now.isEmpty() || want.equals(now) ? null : want; }

    /** A plain file name (letters, digits, . _ -), so a backup can't name a path outside packages/. */
    public static boolean safeFileName(String f) {
        return f != null && f.matches("[A-Za-z0-9._-]{1,200}") && !f.startsWith(".");
    }
}

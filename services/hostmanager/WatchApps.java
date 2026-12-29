package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The watch's app order and tile (widget) order, and setting them, as Samsung's phone does
 * (docs/services/hostmanager/HOSTMANAGER.md, "Apps and tiles"):
 * <pre>
 *   W mgr_apps_order_res    {data: &lt;data&gt;&lt;itemperPage/&gt;&lt;item&gt;&lt;packageName/&gt;&lt;className/&gt;...&lt;/item&gt;...&lt;/data&gt;}
 *   P mgr_apps_order_res    {deviceid, data: &lt;data&gt;&lt;item&gt;&lt;packageName/&gt;&lt;className/&gt;&lt;/item&gt;...&lt;/data&gt;}
 *       (SetupManager.saveAppsOrderXML; the task manager first, as ReorderActivity.updateAppsOrderList)
 *   W mgr_widgets_order_res {data: &lt;data&gt;&lt;loadedWidgets&gt;&lt;item&gt;&lt;packageName/&gt;&lt;widgetID/&gt;&lt;uid/&gt;&lt;order/&gt;&lt;/item&gt;...
 *                              &lt;/loadedWidgets&gt;...&lt;widgetEditEnabled/&gt;&lt;/data&gt;}
 *   P mgr_widgets_order_res {data: the same items, renumbered from 1; &lt;unloadedWidgets/&gt;}  (no deviceid, as Samsung)
 * </pre>
 * The tile list is the watch's whole set: a tile left out is removed. So a new order must hold
 * exactly the items the watch reported, each once; anything else is refused. Names come from
 * mgr_apps_info_res (wapplist: &lt;item&gt;&lt;AppName/&gt;&lt;PackageName/&gt;&lt;ClassName/&gt;...; widgetlist adds
 * &lt;WidgetName/&gt;, matched to the order by ClassName = widgetID).
 * <p>
 * The same wapplist gives each app's details (Info: version, PreLoad, IsRemovable, NoDisplay,
 * ImageFileName; Samsung's SetupManager.parseMyAppsInfo); its icon arrives in mgr_apps_icon_res.
 * Samsung offers to uninstall an app only when IsRemovable is true and NoDisplay false
 * (HMWatchAppsUninstallFragment); {@link #removable} also refuses preinstalled apps and the task manager.
 * <p>
 * Adding and removing tiles uses the same full list (Samsung's HMWidgetsFragment): a tile left out
 * is removed, and a new one goes in with uid "temp", which the watch's home screen replaces with
 * its own. The tiles that can be added are the widgetlist's, each up to its MaxCount (0: no limit),
 * at most {@link #MAX_TILES} in all.
 */
public final class WatchApps {
    /** Samsung keeps its task manager ("recent apps") first, whatever the user's order. */
    public static final String TASK_MANAGER = "com.samsung.w-taskmanager";

    public static final class App {
        public final String packageName, className; public final String name;
        App(String p, String c, String n) { packageName = p; className = c; name = n; }
        public String key() { return packageName + "/" + className; }
        @Override public String toString() { return name; }
    }
    public static final class Tile {
        /** name: the tile's own name (WidgetName), else its app's; app: its app's name, or null when that is the name already. */
        public final String packageName, widgetId, uid; public final String name, app;
        Tile(String p, String w, String u, String n, String a) { packageName = p; widgetId = w; uid = u; name = n; app = a; }
        public String key() { return packageName + "/" + widgetId + "/" + uid; }
        @Override public String toString() { return name; }
    }

    /** A kind of tile the watch offers (widgetlist): maxCount 0 means no limit. */
    public static final class TileType {
        public final String packageName, widgetId, name, app, imageFile; public final int maxCount;
        TileType(String p, String w, String n, String a, String img, int max) { packageName = p; widgetId = w; name = n; app = a; imageFile = img; maxCount = max; }
        /** The key that adds one of these in {@link #tileListXml}. */
        public String key() { return NEW_TILE + packageName + "/" + widgetId; }
        @Override public String toString() { return name; }
    }
    /** Samsung's limit on the number of tiles (HMWidgetsFragment). */
    public static final int MAX_TILES = 15;
    /** Starts a key for a tile to add: NEW_TILE + package + "/" + widgetID. */
    public static final String NEW_TILE = "+";
    /** The uid a new tile goes in with; the watch gives it its own. */
    public static final String TEMP_UID = "temp";
    private final Map<String, TileType> tileTypes = new LinkedHashMap<>();   // by widgetID (ClassName)

    /** One app from the watch's wapplist. version: null when the watch sent none. */
    public static final class Info {
        public final String packageName, className, name, version, imageFile;
        public final boolean preloaded, removable, noDisplay;
        Info(String p, String c, String n, String v, String img, boolean pre, boolean rem, boolean nd) {
            packageName = p; className = c; name = n; version = v; imageFile = img; preloaded = pre; removable = rem; noDisplay = nd;
        }
    }
    private final Map<String, Info> infos = new LinkedHashMap<>();   // by package
    private final Map<String, byte[]> icons = new HashMap<>();       // by image file name

    private final List<String[]> apps = new ArrayList<>();    // {package, class}, the watch's order
    private final List<String[]> tiles = new ArrayList<>();   // {package, widgetID, uid}
    private final Map<String, String> appNames = new HashMap<>(), tileNames = new HashMap<>(), tileApps = new HashMap<>();
    private boolean tilesEditable = true, appsKnown, tilesKnown, namesKnown;
    /** The watch home screen's app list with each app's hidden flag (mgr_hide_apps_res): className -> {package, "1" hidden / "0" shown}. */
    private final Map<String, String[]> hiddenList = new LinkedHashMap<>();

    /** The watch's apps-order XML; returns the number of apps read (0 leaves the old list). */
    public synchronized int setAppOrder(String xml) {
        List<String[]> read = new ArrayList<>();
        for (String it : items(xml)) {
            String p = tag(it, "packageName"), c = tag(it, "className");
            if (p != null && !p.isEmpty()) read.add(new String[] { p, c == null ? "" : c });
        }
        if (read.isEmpty()) return 0;
        apps.clear(); apps.addAll(read); appsKnown = true;
        return read.size();
    }
    /** The watch's widgets-order XML (loaded tiles only); returns the number read. An empty list is kept: the watch may have no tiles. */
    public synchronized int setTileOrder(String xml) {
        if (xml == null || !xml.contains("<data")) return 0;
        String loaded = section(xml, "loadedWidgets");
        List<String[]> read = new ArrayList<>();
        for (String it : items(loaded == null ? "" : loaded)) {
            String p = tag(it, "packageName"), w = tag(it, "widgetID"), u = tag(it, "uid");
            if (p != null && !p.isEmpty()) read.add(new String[] { p, w == null ? "" : w, u == null ? "" : u });
        }
        tiles.clear(); tiles.addAll(read); tilesKnown = true;
        String e = tag(xml, "widgetEditEnabled");
        tilesEditable = e == null || !"0".equals(e.trim());                // Samsung: "0" hides tile editing
        return read.size();
    }
    private String[] listXml;                                    // {wapplist, widgetlist} as the watch sent them
    /** The watch's own lists for restoreNames, or null when it hasn't sent any yet. */
    public synchronized String[] listXml() { return listXml == null ? null : listXml.clone(); }
    /** Names and tile kinds saved earlier (listXml), to show until the watch sends its list: namesKnown stays false. */
    public synchronized void restoreNames(String[] saved) {
        if (namesKnown || saved == null || saved.length != 2) return;
        String[] own = listXml; setNames(saved[0], saved[1]); namesKnown = false; listXml = own;
    }
    /** wapplist / widgetlist from mgr_apps_info_res. */
    public synchronized void setNames(String wapplist, String widgetlist) {
        if (readNames(wapplist, appNames) > 0) { namesKnown = true; listXml = new String[] { wapplist, nz(widgetlist) }; }
        Map<String, Info> read = new LinkedHashMap<>();
        for (String it : items(wapplist)) {
            String p = tag(it, "PackageName"); if (p == null || p.isEmpty()) continue;
            String n = tag(it, "AppName"), v = tag(it, "Version"), img = tag(it, "ImageFileName");
            read.put(p, new Info(p, nz(tag(it, "ClassName")), n == null || n.isEmpty() ? prettify(p) : n,
                v == null || v.isEmpty() ? null : v, img == null || img.isEmpty() || "null".equals(img) ? null : img,
                yes(tag(it, "PreLoad")), yes(tag(it, "IsRemovable")), yes(tag(it, "NoDisplay"))));
        }
        if (!read.isEmpty()) { infos.clear(); infos.putAll(read); }
        // tiles: Samsung matches <ClassName> to the order's widgetID and shows <WidgetName> with <AppName> (HMWidgetsFragment)
        Map<String, TileType> types = new LinkedHashMap<>();
        for (String it : items(widgetlist)) {
            String w = tag(it, "WidgetName"), n = tag(it, "AppName"), c = tag(it, "ClassName"), p = tag(it, "PackageName"), img = tag(it, "ImageFileName");
            if (c == null || c.isEmpty()) continue;
            if (w != null && !w.isEmpty()) tileNames.put(c, w);
            if (n != null && !n.isEmpty()) tileApps.put(c, n);
            if (p == null || p.isEmpty()) continue;
            int max;                                                       // the watch writes a number; anything else: never offered (Samsung: -1)
            try { max = Integer.parseInt(nz(tag(it, "MaxCount")).trim()); } catch (NumberFormatException e) { max = -1; }
            String app = n == null || n.isEmpty() ? prettify(p) : n;
            types.put(c, new TileType(p, c, w == null || w.isEmpty() ? app : w, app, img == null || img.isEmpty() || "null".equals(img) ? null : img, max));
        }
        if (!types.isEmpty()) { tileTypes.clear(); tileTypes.putAll(types); }
    }
    /** The app's details from the wapplist, or null when the watch hasn't listed it. */
    public synchronized Info info(String packageName) { return packageName == null ? null : infos.get(packageName); }
    /**
     * Icons by file name (mgr_apps_icon_res, and with the watch's own list updates); only those an
     * app refers to are kept. Returns how many were kept.
     */
    public synchronized int addIcons(List<String> names, List<String> base64) {
        if (names == null || base64 == null) return 0;
        Set<String> wanted = new HashSet<>();
        for (Info i : infos.values()) wanted.addAll(iconNames(i));
        for (TileType t : tileTypes.values()) wanted.add(t.imageFile != null ? baseName(t.imageFile) : t.widgetId + ".png");
        int n = 0;
        for (int i = 0; i < Math.min(names.size(), base64.size()); i++) {
            String name = baseName(names.get(i));
            if (!wanted.contains(name) || base64.get(i).isEmpty() || "null".equals(base64.get(i))) continue;   // "null": the watch couldn't read it
            try { icons.put(name, Base64.getDecoder().decode(base64.get(i).replaceAll("\\s", ""))); n++; } catch (IllegalArgumentException ignored) {}
        }
        return n;
    }
    private final Map<String, Long> sizes = new HashMap<>();
    /** The space an app takes on the watch, its data and cache included, in bytes; -1 when not known. */
    public synchronized long size(String packageName) { Long s = sizes.get(packageName); return s == null ? -1 : s; }
    /** Keeps a size as the watch writes it; "0" is its answer when it couldn't tell. */
    public synchronized void setSize(String packageName, String bytes) {
        long n; try { n = Long.parseLong(nz(bytes).trim()); } catch (NumberFormatException e) { n = 0; }
        if (n > 0) sizes.put(packageName, n); else sizes.remove(packageName);
    }
    /** The listed apps shown on the watch. */
    public synchronized List<Info> shown() {
        List<Info> out = new ArrayList<>(); for (Info i : infos.values()) if (!i.noDisplay) out.add(i);
        return out;
    }
    /** The listed apps shown on the watch that have no icon yet. */
    public synchronized List<Info> withoutIcon() {
        List<Info> out = new ArrayList<>();
        for (Info i : infos.values()) if (!i.noDisplay && !i.className.isEmpty() && icon(i.packageName) == null) out.add(i);
        return out;
    }
    /** One app's icon (mgr_get_app_icon_res); false when the app isn't listed or there is no picture. */
    public synchronized boolean setIcon(String packageName, String base64) {
        Info i = info(packageName);
        return i != null && addIcons(List.of(iconNames(i).get(0)), List.of(base64)) > 0;
    }
    /** A copy of the icons kept, by file name (for the phone's cache). */
    public synchronized Map<String, byte[]> icons() { return new HashMap<>(icons); }
    /** Icons saved on the phone from an earlier connection: kept unless the watch has sent its own. */
    public synchronized void restoreIcons(Map<String, byte[]> saved) {
        if (saved != null) for (Map.Entry<String, byte[]> e : saved.entrySet()) icons.putIfAbsent(baseName(e.getKey()), e.getValue());
    }
    /** The app's icon as the watch sent it (PNG), or null. */
    public synchronized byte[] icon(String packageName) {
        Info i = info(packageName); if (i == null) return null;
        for (String name : iconNames(i)) { byte[] b = icons.get(name); if (b != null) return b; }
        return null;
    }
    /** A tile's picture as the watch sent it (PNG), by widgetID; else its app's icon; or null. */
    public synchronized byte[] tileIcon(String widgetId, String packageName) {
        TileType t = tileTypes.get(widgetId);
        byte[] b = t == null ? null : icons.get(t.imageFile != null ? baseName(t.imageFile) : t.widgetId + ".png");
        return b != null ? b : icon(packageName);
    }
    /** The file names an app's icon may come under: its ImageFileName (without a folder), else its class or package name + ".png". */
    private static List<String> iconNames(Info i) {
        List<String> out = new ArrayList<>();
        if (i.imageFile != null) out.add(baseName(i.imageFile));
        if (!i.className.isEmpty()) out.add(i.className + ".png");
        out.add(i.packageName + ".png");
        return out;
    }
    private static String baseName(String f) { return f.substring(Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\')) + 1); }
    /**
     * Whether the user may uninstall this app from the phone: one the watch lists as removable, shown
     * in its app screen (not NoDisplay), not preinstalled, and not the task manager.
     */
    public synchronized boolean removable(String packageName) {
        Info i = info(packageName);
        return i != null && i.removable && !i.noDisplay && !i.preloaded && !TASK_MANAGER.equals(packageName);
    }
    /** The app is gone from the watch (uninstalled from the phone or on the watch). Returns whether it was listed. */
    public synchronized boolean remove(String packageName) {
        Info i = infos.remove(packageName);
        boolean was = i != null;
        if (i != null) for (String name : iconNames(i)) icons.remove(name);
        for (Iterator<String[]> it = apps.iterator(); it.hasNext(); ) if (it.next()[0].equals(packageName)) { it.remove(); was = true; }
        hiddenList.values().removeIf(h -> h[0].equals(packageName));
        return was;
    }
    private static boolean yes(String v) { return v != null && "true".equalsIgnoreCase(v.trim()); }
    private static String nz(String v) { return v == null ? "" : v; }

    /** Whether the watch has sent its app names (mgr_apps_info_res), which it does on connect only after changes. */
    public synchronized boolean namesKnown() { return namesKnown; }
    private static int readNames(String xml, Map<String, String> into) {
        int n0 = 0;
        for (String it : items(xml)) {
            String n = tag(it, "AppName"), p = tag(it, "PackageName"), c = tag(it, "ClassName");
            if (n == null || n.isEmpty() || p == null) continue;
            into.put(p, n); if (c != null && !c.isEmpty()) into.put(p + "/" + c, n);
            n0++;
        }
        return n0;
    }

    /**
     * The watch's hide list, from mgr_hide_apps_res (tunnelled from com.samsung.w-home in
     * mgr_app_message_delivery_req): [{packageName, className, isHidden: "0" shown, else hidden}, ...]
     * (Samsung: AppsDataJSONReceiver, MGR_HIDE_APPS_RES). Returns the number of apps read (0 keeps the old list).
     */
    public synchronized int setHidden(JSONArray a) {
        if (a == null) return 0;
        Map<String, String[]> read = new LinkedHashMap<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i); if (o == null) continue;
            String p = o.optString("packageName", ""), c = o.optString("className", ""), h = o.optString("isHidden", "0").trim();
            if (c.isEmpty()) continue;
            read.put(c, new String[] { p, "0".equals(h) || "false".equalsIgnoreCase(h) ? "0" : "1" });
        }
        if (read.isEmpty()) return 0;
        hiddenList.clear(); hiddenList.putAll(read);
        return read.size();
    }
    /** Whether the watch's app order lists this app (by className). */
    public synchronized boolean inOrder(String className) { for (String[] a : apps) if (a[1].equals(className)) return true; return false; }
    /** Records a confirmed hide or show until the watch sends its list again. */
    public synchronized void markHidden(String className, boolean hide) { String[] h = hiddenList.get(className); if (h != null) h[1] = hide ? "1" : "0"; }
    public synchronized boolean hiddenKnown() { return !hiddenList.isEmpty(); }
    /** Whether the app (by className) is hidden on the watch; false when unknown. */
    public synchronized boolean hidden(String className) {
        if (inOrder(className)) return false;                           // the watch leaves hidden apps out of its order
        String[] h = hiddenList.get(className); return h != null && "1".equals(h[1]);
    }
    /** The apps the watch hides, as App (name from the app list). */
    public synchronized List<App> hiddenApps() {
        List<App> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : hiddenList.entrySet())
            if ("1".equals(e.getValue()[1]) && !inOrder(e.getKey())) out.add(new App(e.getValue()[0], e.getKey(), appName(e.getValue()[0], e.getKey())));
        return out;
    }
    /**
     * The data array of mgr_hide_apps_req with this one app changed: every app the watch listed, as
     * Samsung's HMAppsAdapter.sendDataToGear ({appid: className, hide}). Null when the app isn't in the
     * watch's list, or it is the task manager (Samsung never offers to hide it).
     */
    public synchronized JSONArray hideRequest(String className, boolean hide) {
        return hideRequest(Map.of(className, hide));
    }
    /**
     * The same with several apps changed at once (className -> hide). Null when any of them isn't in
     * the watch's list or is the task manager, or there is no change.
     */
    public synchronized JSONArray hideRequest(Map<String, Boolean> changes) {
        if (changes == null || changes.isEmpty()) return null;
        for (String c : changes.keySet()) { String[] t = hiddenList.get(c); if (t == null || TASK_MANAGER.equals(t[0])) return null; }
        JSONArray a = new JSONArray();
        try {
            for (Map.Entry<String, String[]> e : hiddenList.entrySet()) {
                Boolean c = changes.get(e.getKey());
                boolean h = c != null ? c : "1".equals(e.getValue()[1]);
                a.put(new JSONObject().put("appid", e.getKey()).put("hide", h));
            }
        } catch (JSONException ex) { throw new RuntimeException(ex); }
        return a;
    }
    /** Every app in the watch's hide list (shown or hidden), as App, the task manager left out. */
    public synchronized List<App> hideListApps() {
        List<App> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : hiddenList.entrySet())
            if (!TASK_MANAGER.equals(e.getValue()[0])) out.add(new App(e.getValue()[0], e.getKey(), appName(e.getValue()[0], e.getKey())));
        return out;
    }

    public synchronized boolean appsKnown() { return appsKnown; }
    public synchronized boolean tilesKnown() { return tilesKnown; }
    /** False when the watch reports widgetEditEnabled 0: then its tiles are never sent. */
    public synchronized boolean tilesEditable() { return tilesEditable; }

    /** The apps in the watch's order, without the task manager (always first). */
    public synchronized List<App> apps() {
        List<App> out = new ArrayList<>();
        for (String[] a : apps) if (!TASK_MANAGER.equals(a[0])) out.add(new App(a[0], a[1], appName(a[0], a[1])));
        return out;
    }
    public synchronized List<Tile> tiles() {
        List<Tile> out = new ArrayList<>();
        for (String[] t : tiles) {
            String app = tileApps.get(t[1]); if (app == null) app = appNames.get(t[0]);
            String name = tileNames.get(t[1]);
            if (name == null || name.equals(app)) out.add(new Tile(t[0], t[1], t[2], app != null ? app : prettify(t[0]), null));
            else out.add(new Tile(t[0], t[1], t[2], name, app));
        }
        return out;
    }
    private String appName(String p, String c) {
        String n = appNames.get(p + "/" + c); if (n == null) n = appNames.get(p);
        return n != null ? n : prettify(p);
    }
    /** "com.samsung.w-taskmanager" -> "Taskmanager": a readable fallback when the watch sent no name. */
    static String prettify(String pkg) {
        String s = pkg.substring(pkg.lastIndexOf('.') + 1).replaceFirst("^w-", "").replace('-', ' ').replace('_', ' ').trim();
        return s.isEmpty() ? pkg : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /**
     * The apps-order XML for this order of {@link App#key()}s, or null unless it is exactly the
     * watch's apps (without the task manager), each once,
     * and the watch has sent its list. The task manager goes first when the watch has it.
     */
    public synchronized String appOrderXml(List<String> keys) {
        if (!appsKnown) return null;
        Map<String, String[]> byKey = new LinkedHashMap<>(); boolean hasTm = false;
        for (String[] a : apps) { if (TASK_MANAGER.equals(a[0])) { hasTm = true; continue; } byKey.put(a[0] + "/" + a[1], a); }
        if (!sameSet(keys, byKey.keySet())) return null;
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><data>");
        if (hasTm) { for (String[] a : apps) if (TASK_MANAGER.equals(a[0])) { appItem(b, a); break; } }
        for (String k : keys) appItem(b, byKey.get(k));
        return b.append("</data>").toString();
    }
    private static void appItem(StringBuilder b, String[] a) { b.append("<item>"); Xml.el(b, "packageName", a[0]); Xml.el(b, "className", a[1]); b.append("</item>"); }

    /** The widgets-order XML for this order of {@link Tile#key()}s, or null unless it is exactly the watch's tiles, each once, and editing is allowed. */
    public synchronized String tileOrderXml(List<String> keys) {
        if (!tilesEditable || !tilesKnown) return null;
        Set<String> all = new LinkedHashSet<>();
        for (String[] t : tiles) all.add(t[0] + "/" + t[1] + "/" + t[2]);
        if (all.size() != tiles.size() || !sameSet(keys, all)) return null;   // duplicate tiles: can't tell them apart
        return tileListXml(keys);
    }
    /**
     * The tiles the user may add now: each kind the watch offers while it has fewer than its MaxCount
     * (0: no limit; unknown: never), none when the watch has {@link #MAX_TILES} already, editing is
     * locked or the lists aren't known. By app name, then tile name, as Samsung.
     */
    public synchronized List<TileType> addableTiles() {
        List<TileType> out = new ArrayList<>();
        if (!tilesKnown || !tilesEditable || tiles.size() >= MAX_TILES) return out;
        for (TileType t : tileTypes.values()) if (t.maxCount == 0 || (t.maxCount > 0 && count(t.widgetId) < t.maxCount)) out.add(t);
        out.sort(Comparator.comparing((TileType t) -> t.app.toLowerCase(Locale.ROOT)).thenComparing(t -> t.name.toLowerCase(Locale.ROOT)));
        return out;
    }
    private int count(String widgetId) { int n = 0; for (String[] t : tiles) if (t[1].equals(widgetId)) n++; return n; }
    /** Whether a tile the phone added is still waiting for the watch's own uid (then the list can't be edited). */
    public synchronized boolean tilesSettling() { for (String[] t : tiles) if (TEMP_UID.equals(t[2])) return true; return false; }

    /**
     * The widgets-order XML for a new tile list: {@link Tile#key()}s of the watch's tiles (each at most
     * once; one left out is removed) and {@link TileType#key()}s of tiles to add, in the order wanted.
     * Null when the lists aren't known, editing is locked, a tile is still settling, the list is longer
     * than {@link #MAX_TILES}, a key is unknown or repeated, or a kind would go over its MaxCount.
     */
    public synchronized String tileListXml(List<String> keys) {
        if (keys == null || !tilesEditable || !tilesKnown || tilesSettling() || keys.size() > MAX_TILES) return null;
        Map<String, String[]> byKey = new LinkedHashMap<>();
        for (String[] t : tiles) byKey.put(t[0] + "/" + t[1] + "/" + t[2], t);
        if (byKey.size() != tiles.size()) return null;                   // duplicate tiles: can't tell them apart
        Set<String> seen = new HashSet<>(); Map<String, Integer> counts = new HashMap<>(); List<String[]> list = new ArrayList<>();
        for (String k : keys) {
            String[] t;
            if (k != null && k.startsWith(NEW_TILE)) {
                String id = k.substring(NEW_TILE.length()); int slash = id.indexOf('/');
                TileType tt = slash < 0 ? null : tileTypes.get(id.substring(slash + 1));
                if (tt == null || !tt.packageName.equals(id.substring(0, slash)) || tt.maxCount < 0) return null;
                t = new String[] { tt.packageName, tt.widgetId, TEMP_UID };
            } else {
                t = byKey.get(k);
                if (t == null || !seen.add(k)) return null;
            }
            counts.merge(t[1], 1, Integer::sum); list.add(t);
        }
        for (Map.Entry<String, Integer> e : counts.entrySet()) {          // only the kinds being added are limited
            TileType tt = tileTypes.get(e.getKey());
            boolean adds = false; for (String[] t : list) if (t[1].equals(e.getKey()) && TEMP_UID.equals(t[2])) adds = true;
            if (adds && tt.maxCount > 0 && e.getValue() > tt.maxCount) return null;
        }
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><data><loadedWidgets>");
        int order = 1;
        for (String[] t : list) {
            b.append("<item>"); Xml.el(b, "packageName", t[0]); Xml.el(b, "widgetID", t[1]); Xml.el(b, "uid", t[2]); Xml.el(b, "order", String.valueOf(order++)); b.append("</item>");
        }
        return b.append("</loadedWidgets><unloadedWidgets/></data>").toString();
    }
    /** package/widgetID for each key of {@link #tileListXml}, to check the watch's list against later; null for an unknown key. */
    public synchronized List<String> tileIds(List<String> keys) {
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            if (k.startsWith(NEW_TILE)) { out.add(k.substring(NEW_TILE.length())); continue; }
            String id = null;
            for (String[] t : tiles) if ((t[0] + "/" + t[1] + "/" + t[2]).equals(k)) id = t[0] + "/" + t[1];
            if (id == null) return null;
            out.add(id);
        }
        return out;
    }
    /** Whether the watch's tiles are now these package/widgetIDs, in this order. */
    public synchronized boolean tilesAre(List<String> ids) { List<String> now = new ArrayList<>(); for (String[] t : tiles) now.add(t[0] + "/" + t[1]); return now.equals(ids); }

    /** After a set: whether the watch's list now has these keys in this order. */
    public synchronized boolean appsInOrder(List<String> keys) { List<String> now = new ArrayList<>(); for (App a : apps()) now.add(a.key()); return now.equals(keys); }
    /** These keys without the apps no longer in the order, and with the new ones at the end. */
    synchronized List<String> withCurrentApps(List<String> keys) {
        Set<String> now = new LinkedHashSet<>(); for (App a : apps()) now.add(a.key());
        List<String> out = new ArrayList<>(keys); out.retainAll(now); now.removeAll(out); out.addAll(now);
        return out;
    }
    public synchronized boolean tilesInOrder(List<String> keys) { List<String> now = new ArrayList<>(); for (Tile t : tiles()) now.add(t.key()); return now.equals(keys); }

    private static boolean sameSet(List<String> keys, Set<String> want) {
        if (keys == null || keys.size() != want.size()) return false;
        return new HashSet<>(keys).equals(want);
    }
    private static List<String> items(String xml) {
        List<String> out = new ArrayList<>(); if (xml == null) return out;
        Matcher m = Pattern.compile("<item>(.*?)</item>", Pattern.DOTALL).matcher(xml);
        while (m.find()) out.add(m.group(1));
        return out;
    }
    private static String section(String xml, String t) {
        int a = xml.indexOf("<" + t + ">"), z = xml.indexOf("</" + t + ">");
        return a < 0 || z < a ? null : xml.substring(a + t.length() + 2, z);
    }
    private static String tag(String xml, String t) {
        Matcher m = Pattern.compile("<" + t + ">(.*?)</" + t + ">", Pattern.DOTALL).matcher(xml);
        return m.find() ? unescape(m.group(1).trim()) : null;
    }
    private static String unescape(String s) { return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&"); }
}

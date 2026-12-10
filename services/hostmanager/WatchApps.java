package io.github.nicosp.watchbridge.services;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The watch's app order and tile (widget) order, and setting them, as Samsung's phone does
 * (services/hostmanager/HOSTMANAGER.md, "Apps and tiles"):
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

    private final List<String[]> apps = new ArrayList<>();    // {package, class}, the watch's order
    private final List<String[]> tiles = new ArrayList<>();   // {package, widgetID, uid}
    private final Map<String, String> appNames = new HashMap<>(), tileNames = new HashMap<>(), tileApps = new HashMap<>();
    private boolean tilesEditable = true, appsKnown, tilesKnown, namesKnown;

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
    /** wapplist / widgetlist from mgr_apps_info_res. */
    public synchronized void setNames(String wapplist, String widgetlist) {
        if (readNames(wapplist, appNames) > 0) namesKnown = true;
        // tiles: Samsung matches <ClassName> to the order's widgetID and shows <WidgetName> with <AppName> (HMWidgetsFragment)
        for (String it : items(widgetlist)) {
            String w = tag(it, "WidgetName"), n = tag(it, "AppName"), c = tag(it, "ClassName");
            if (c == null || c.isEmpty()) continue;
            if (w != null && !w.isEmpty()) tileNames.put(c, w);
            if (n != null && !n.isEmpty()) tileApps.put(c, n);
        }
    }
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
    private static void appItem(StringBuilder b, String[] a) { b.append("<item>"); el(b, "packageName", a[0]); el(b, "className", a[1]); b.append("</item>"); }

    /** The widgets-order XML for this order of {@link Tile#key()}s, or null unless it is exactly the watch's tiles, each once, and editing is allowed. */
    public synchronized String tileOrderXml(List<String> keys) {
        if (!tilesEditable || !tilesKnown) return null;
        Map<String, String[]> byKey = new LinkedHashMap<>();
        for (String[] t : tiles) byKey.put(t[0] + "/" + t[1] + "/" + t[2], t);
        if (byKey.size() != tiles.size() || !sameSet(keys, byKey.keySet())) return null;   // duplicate tiles: can't tell them apart
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><data><loadedWidgets>");
        int order = 1;
        for (String k : keys) {
            String[] t = byKey.get(k);
            b.append("<item>"); el(b, "packageName", t[0]); el(b, "widgetID", t[1]); el(b, "uid", t[2]); el(b, "order", String.valueOf(order++)); b.append("</item>");
        }
        return b.append("</loadedWidgets><unloadedWidgets/></data>").toString();
    }
    /** After a set: whether the watch's list now has these keys in this order. */
    public synchronized boolean appsInOrder(List<String> keys) { List<String> now = new ArrayList<>(); for (App a : apps()) now.add(a.key()); return now.equals(keys); }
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
    private static void el(StringBuilder b, String k, String v) {
        b.append('<').append(k).append('>').append(v == null ? "" : v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</").append(k).append('>');
    }
}

package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The watch faces installed on the watch, in the watch's order, with their icons and which one is
 * showing (HOSTMANAGER.md, "Watch faces"). Filled from the host-manager messages that carry them:
 *   clocklist (mgr_apps_info_res, mgr_clockslist_res, the watch's mgr_clocks_list_req):
 *     <item><AppName/><PackageName/><ClassName/><ImageFileName/><PreLoad/><ClockType/>...</item> per face
 *     (Samsung's watchface/model/parcer/DataParser)
 *   order (mgr_clocks_order_res "data"): <Items><PackageName/>...</Items> [<HiddenItems>...] (ClockListOrderParser)
 *   icons (mgr_apps_icon_res / mgr_clocks_list_req): imagenamearray[] + base64 imagedataarray[]
 *   current: mgr_watch_info_res "watchface", then mgr_clock_set_idle_res "pkgName"
 * Pure Java; thread-safe.
 */
public final class WatchFaces {
    public static final class Face {
        public final String name, packageName, className, imageFile, type;
        public final boolean preloaded;
        Face(String n, String p, String c, String i, String t, boolean pre) { name = n; packageName = p; className = c; imageFile = i; type = t; preloaded = pre; }
        @Override public String toString() { return name + " (" + packageName + ")"; }
    }

    private final Map<String, Face> faces = new LinkedHashMap<>();
    private final List<String> order = new ArrayList<>(), hidden = new ArrayList<>();
    private final Map<String, byte[]> icons = new HashMap<>();
    private String current;

    /** The installed faces, in the watch's order (faces it doesn't order come last); hidden ones left out. */
    public synchronized List<Face> list() {
        List<Face> out = new ArrayList<>();
        for (String p : order) { Face f = faces.get(p); if (f != null) out.add(f); }
        for (Face f : faces.values()) if (!order.contains(f.packageName) && !hidden.contains(f.packageName)) out.add(f);
        return out;
    }
    public synchronized boolean known() { return !faces.isEmpty(); }
    public synchronized String current() { return current; }
    public synchronized void setCurrent(String pkg) { if (pkg != null && !pkg.isEmpty()) current = pkg; }
    /** The face's icon (PNG/JPEG bytes), or null. */
    public synchronized byte[] icon(Face f) { return f == null || f.imageFile == null ? null : icons.get(f.imageFile); }

    /** A clocklist XML string; returns the number of faces read (0 leaves the old list). */
    public synchronized int setList(String xml) {
        if (xml == null || xml.isEmpty()) return 0;
        Map<String, Face> read = new LinkedHashMap<>();
        Matcher m = Pattern.compile("<item>(.*?)</item>", Pattern.DOTALL).matcher(xml);
        while (m.find()) {
            String it = m.group(1), pkg = tag(it, "PackageName");
            if (pkg == null || pkg.isEmpty()) continue;
            String name = tag(it, "AppName");
            read.put(pkg, new Face(name != null && !name.isEmpty() ? name : pkg, pkg, tag(it, "ClassName"), tag(it, "ImageFileName"),
                tag(it, "ClockType"), "true".equalsIgnoreCase(tag(it, "PreLoad"))));
        }
        if (read.isEmpty()) return 0;
        faces.clear(); faces.putAll(read);
        return read.size();
    }
    /** The clocks-order XML; returns the number of ordered faces. */
    public synchronized int setOrder(String xml) {
        if (xml == null || xml.isEmpty()) return 0;
        order.clear(); hidden.clear();
        String items = section(xml, "Items"), hid = section(xml, "HiddenItems");
        if (items != null) order.addAll(all(items, "PackageName"));
        if (hid != null) hidden.addAll(all(hid, "PackageName"));
        return order.size();
    }
    /** Icons by file name; only those a face refers to are kept. Returns how many were kept. */
    public synchronized int addIcons(List<String> names, List<String> base64) {
        if (names == null || base64 == null) return 0;
        java.util.Set<String> wanted = new java.util.HashSet<>();
        for (Face f : faces.values()) if (f.imageFile != null) wanted.add(f.imageFile);
        int n = 0;
        for (int i = 0; i < Math.min(names.size(), base64.size()); i++) {
            String name = names.get(i);
            if (!faces.isEmpty() && !wanted.contains(name)) continue;   // before the list is known: keep everything
            try { icons.put(name, Base64.getDecoder().decode(base64.get(i).replaceAll("\\s", ""))); n++; } catch (IllegalArgumentException ignored) {}   // strict: no silent skipping
        }
        return n;
    }

    // ---- small XML helpers (these lists are flat, written by the watch) ----
    private static String tag(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + "(?:\\s[^>]*)?>(.*?)</" + name + ">", Pattern.DOTALL).matcher(xml);
        return m.find() ? unescape(m.group(1).trim()) : null;
    }
    private static String section(String xml, String name) {
        Matcher m = Pattern.compile("<" + name + "(?:\\s[^>]*)?>(.*?)</" + name + ">", Pattern.DOTALL).matcher(xml);
        return m.find() ? m.group(1) : null;
    }
    private static List<String> all(String xml, String name) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("<" + name + "(?:\\s[^>]*)?>(.*?)</" + name + ">", Pattern.DOTALL).matcher(xml);
        while (m.find()) { String v = unescape(m.group(1).trim()); if (!v.isEmpty()) out.add(v); }
        return Collections.unmodifiableList(out);
    }
    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }
}

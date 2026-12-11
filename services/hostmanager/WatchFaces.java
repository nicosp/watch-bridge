package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        Set<String> wanted = new HashSet<>();
        for (Face f : faces.values()) if (f.imageFile != null) wanted.add(f.imageFile);
        int n = 0;
        for (int i = 0; i < Math.min(names.size(), base64.size()); i++) {
            String name = names.get(i);
            if (!faces.isEmpty() && !wanted.contains(name)) continue;   // before the list is known: keep everything
            try { icons.put(name, Base64.getDecoder().decode(base64.get(i).replaceAll("\\s", ""))); n++; } catch (IllegalArgumentException ignored) {}   // strict: no silent skipping
        }
        return n;
    }

    // ---- changes the phone makes ----
    /** Whether the user may remove this face: one the watch lists, not preinstalled, not the one showing. */
    public synchronized boolean removable(String pkg) {
        Face f = pkg == null ? null : faces.get(pkg);
        return f != null && !f.preloaded && !pkg.equals(current);
    }
    /** The face is gone from the watch. */
    public synchronized void remove(String pkg) {
        Face f = faces.remove(pkg); order.remove(pkg); hidden.remove(pkg);
        if (f != null && f.imageFile != null) {
            boolean shared = false; for (Face o : faces.values()) shared |= f.imageFile.equals(o.imageFile);
            if (!shared) icons.remove(f.imageFile);
        }
    }
    /** The listed order with pkg moved by delta places (-1 up, +1 down), or null if it can't move. */
    public synchronized List<String> moved(String pkg, int delta) {
        List<String> l = new ArrayList<>(); for (Face f : list()) l.add(f.packageName);
        int i = l.indexOf(pkg), j = i + delta;
        if (i < 0 || j < 0 || j >= l.size() || delta == 0) return null;
        l.remove(i); l.add(j, pkg);
        return l;
    }
    /** Makes newOrder (every listed face, once) the order; hidden faces stay hidden. Returns the order
     *  XML to send, as Samsung writes it (DataFileManager.writeWatchFaceOrderListXML), or null if
     *  newOrder isn't exactly the listed faces. */
    public synchronized String applyOrder(List<String> newOrder) {
        List<String> now = new ArrayList<>(); for (Face f : list()) now.add(f.packageName);
        if (newOrder == null || newOrder.size() != now.size() || !new HashSet<>(newOrder).equals(new HashSet<>(now))) return null;
        order.clear(); order.addAll(newOrder);
        return orderXml();
    }

    // ---- saving and restoring (the phone keeps the last list it saw) ----
    /** The faces as a clocklist (the fields this class reads). */
    public synchronized String listXml() {
        StringBuilder b = new StringBuilder("<ClockList>");
        for (Face f : faces.values()) {
            b.append("<item>"); el(b, "AppName", f.name); el(b, "PackageName", f.packageName); el(b, "ClassName", f.className);
            el(b, "ImageFileName", f.imageFile); el(b, "PreLoad", f.preloaded ? "true" : "false"); el(b, "ClockType", f.type); b.append("</item>");
        }
        return b.append("</ClockList>").toString();
    }
    /** The order, as Samsung's clocklist_order.xml. */
    public synchronized String orderXml() {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?><Order>");
        el(b, "TotalCount", Integer.toString(order.size() + hidden.size()));
        b.append("<Items>"); for (String p : order) el(b, "PackageName", p); b.append("</Items>");
        b.append("<HiddenItems>"); for (String p : hidden) el(b, "PackageName", p); b.append("</HiddenItems>");
        return b.append("</Order>").toString();
    }
    /** The image file names the listed faces refer to. */
    public synchronized Set<String> imageFiles() {
        Set<String> out = new HashSet<>();
        for (Face f : faces.values()) if (f.imageFile != null && !f.imageFile.isEmpty()) out.add(f.imageFile);
        return out;
    }
    /** A copy of the icons by file name. */
    public synchronized Map<String, byte[]> icons() { return new HashMap<>(icons); }
    /** Restores what listXml/orderXml/icons() saved. */
    public synchronized void restore(String listXml, String orderXml, String cur, Map<String, byte[]> savedIcons) {
        setList(listXml); setOrder(orderXml); setCurrent(cur);
        if (savedIcons != null) icons.putAll(savedIcons);
    }
    private static void el(StringBuilder b, String name, String v) {
        if (v == null) return;
        b.append('<').append(name).append('>').append(v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</").append(name).append('>');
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

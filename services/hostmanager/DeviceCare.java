package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The watch's location, storage and memory, and cleaning them up, as Samsung's "Find My Watch ▸
 * Locate" and "About watch ▸ Storage / RAM" screens (HOSTMANAGER.md §5.2). Every request is plain,
 * with deviceid:
 * <pre>
 *   P mgr_wearable_location_req {reason: "request" | "cancel"}
 *   W mgr_wearable_location_res {result: "0" ok | "1" failed, reason, latitude, longitude, time: epoch s}
 *       (one answer, at the first fix or after the watch's own 120 s; none to "cancel")
 *   P mgr_wearable_device_status_req          W _res {memory_total/used/remain, sys/app/cache/image/video/audio/other_size: byte strings, ...}
 *   P mgr_ram_usage_info_req                  W _res {ram_total, ram_used, ram_remain, ram_reserved, apps: [{app_name, class_name, ram_used, cpu_usage_ratio}]}
 *   P mgr_storage_clean_now_req               W _res {result}, then device status again (the watch empties every app's cache folder)
 *   P mgr_ram_clean_now_req {applist: [class_name]}   W _res {result, cleaned} about 5 s later (the watch force-closes those apps)
 * </pre>
 * Closing apps can lose what they hadn't saved, so {@link #closable} lets through only apps from the
 * watch's latest running list. Nothing here deletes the user's files.
 */
public final class DeviceCare {
    /** A location answer: ok false when the watch found none (then the numbers are 0). */
    public static final class Location {
        public final boolean ok; public final double latitude, longitude; public final long timeMillis;
        Location(boolean ok, double lat, double lon, long t) { this.ok = ok; latitude = lat; longitude = lon; timeMillis = t; }
        static Location of(JSONObject o) {
            String r = o.optString("result", "1").trim();
            double lat = dbl(o.opt("latitude")), lon = dbl(o.opt("longitude"));
            long t = lng(o.opt("time"));
            boolean ok = ("0".equals(r) || "success".equalsIgnoreCase(r)) && !Double.isNaN(lat) && !Double.isNaN(lon) && !(lat == 0 && lon == 0)
                && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;        // Samsung also reads 0,0 as no fix
            return ok ? new Location(true, lat, lon, t > 0 ? t * 1000 : 0) : new Location(false, 0, 0, 0);
        }
    }
    /** Internal storage in bytes, by kind; -1 when the watch sent none. */
    public static final class Storage {
        public final long total, used, free, system, apps, cache, images, video, audio, other;
        Storage(JSONObject o) {
            total = lng(o.opt("memory_total")); used = lng(o.opt("memory_used")); free = lng(o.opt("memory_remain"));
            system = lng(o.opt("sys_size")); apps = lng(o.opt("app_size")); cache = lng(o.opt("cache_size"));
            images = lng(o.opt("image_size")); video = lng(o.opt("video_size")); audio = lng(o.opt("audio_size")); other = lng(o.opt("other_size"));
        }
    }
    /** A running app: memory as the watch counts it (KiB, inferred). */
    public static final class RunningApp {
        public final String name, className; public final long used;
        RunningApp(String n, String c, long u) { name = n; className = c; used = u; }
    }
    /** Memory (KiB, inferred from Samsung's MB = value / 1024) and the running apps, most memory first. */
    public static final class Ram {
        public final long total, used, free; public final List<RunningApp> apps;
        Ram(JSONObject o) {
            total = lng(o.opt("ram_total")); used = lng(o.opt("ram_used")); free = lng(o.opt("ram_remain"));
            List<RunningApp> a = new ArrayList<>();
            JSONArray arr = o.optJSONArray("apps");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject x = arr.optJSONObject(i); if (x == null) continue;
                String c = x.optString("class_name", "").trim(); if (c.isEmpty()) continue;
                String n = x.optString("app_name", "").trim();
                a.add(new RunningApp(n.isEmpty() ? c : n, c, lng(x.opt("ram_used"))));
            }
            a.sort((p, q) -> Long.compare(q.used, p.used));
            apps = Collections.unmodifiableList(a);
        }
    }

    public volatile Storage storage;
    public volatile Ram ram;
    public volatile Location location;
    /** True from a locate request until its answer or a cancel. */
    public volatile boolean locating;

    /** Takes a message from the watch; returns its msgId when it was one of these, else null. */
    String accept(JSONObject o) {
        String id = o.optString("msgId");
        switch (id) {
            case "mgr_wearable_location_res": locating = false; location = Location.of(o); return id;
            case "mgr_wearable_device_status_res": storage = new Storage(o); return id;
            case "mgr_ram_usage_info_res": ram = new Ram(o); return id;
            case "mgr_storage_clean_now_res": case "mgr_ram_clean_now_res": return id;
            default: return null;
        }
    }
    /** The class names that may be closed: only those in the watch's latest running list, each once; null if any isn't. */
    public List<String> closable(List<String> classNames) {
        Ram r = ram;
        if (r == null || classNames == null || classNames.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        for (String c : classNames) {
            boolean running = false; for (RunningApp a : r.apps) if (a.className.equals(c)) running = true;
            if (!running || out.contains(c)) return null;
            out.add(c);
        }
        return out;
    }

    static long lng(Object v) {
        if (v == null) return -1;
        try { return Long.parseLong(String.valueOf(v).trim()); }
        catch (NumberFormatException e) { double d = dbl(v); return Double.isNaN(d) ? -1 : (long) d; }
    }
    static double dbl(Object v) {
        if (v == null) return Double.NaN;
        try { return Double.parseDouble(String.valueOf(v).trim()); } catch (NumberFormatException e) { return Double.NaN; }
    }
}

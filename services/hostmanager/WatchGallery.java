package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Photos for the photo watch faces (HOSTMANAGER.md §5.4), as Samsung's WallpaperManager. Each photo
 * travels whole, base64, inside one plain host-manager message (split into fragments like any other):
 * <pre>
 *   P/W mgr_watch_gallery_add_req {deviceid, clockname, filename, data: base64 of the file}
 *   W/P mgr_watch_gallery_add_res {result: "success" | "failure", reason}
 *   P/W mgr_watch_gallery_del_req {deviceid, clockname, filename: [names]}
 *   W/P mgr_watch_gallery_del_res {result, reason}
 * </pre>
 * Both directions: the watch sends the same add and delete when its user adds or removes a photo there
 * (and queues them while away). clockname picks the face's gallery: "photo" (My Photo), "digital"
 * (Digital photo) or "u1". Samsung prepares a square crop masked to a circle, at most 512 × 512, as
 * PNG, named extended_wallpaper_&lt;ms&gt;&lt;2-digit index&gt;.png; the watch takes up to
 * support.moreimages.num (20) and refuses a name with "../". The sync and img_send messages of older
 * watches don't exist on the Watch3.
 */
public final class WatchGallery {
    public static final String PHOTO = "photo", DIGITAL = "digital", U1 = "u1";
    /** The faces that show these photos, by package, and the gallery each uses (Samsung's WatchfaceUtils). */
    public static final Map<String, String> FACES;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("com.samsung.watch-face-editor-digital-my-photo", PHOTO);
        m.put("com.samsung.watch-face-editor-digital-photo", DIGITAL);
        m.put("com.samsung.watchface-noblesse-u1", U1);
        m.put("com.samsung.watchface-renaissance-u1", U1);
        FACES = Collections.unmodifiableMap(m);
    }
    /** Samsung's largest photo: width × height at most 1 MiB / 4 pixels. */
    public static final int MAX_SIDE = 512;
    /** What the Watch3 advertises (support.moreimages.num) when a watch says nothing. */
    public static final int DEFAULT_MAX_PHOTOS = 20;

    private WatchGallery() {}

    public static boolean knownClock(String clock) { return PHOTO.equals(clock) || DIGITAL.equals(clock) || U1.equals(clock); }
    /** A file name the phone may store and send: letters, digits, dot, dash, underscore; not starting with a dot. */
    public static boolean safeName(String name) { return name != null && name.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,199}") && !name.contains(".."); }
    /** Samsung's name for the index-th photo of a batch started at nowMillis. */
    public static String fileName(long nowMillis, int index) { return String.format(Locale.ROOT, "extended_wallpaper_%d%02d.png", nowMillis, index % 100); }
    /** The galleries of the faces in this list, in FACES order, each once. */
    public static List<String> clocksFor(List<String> facePackages) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : FACES.entrySet())
            if (facePackages.contains(e.getKey()) && !out.contains(e.getValue())) out.add(e.getValue());
        return out;
    }
}

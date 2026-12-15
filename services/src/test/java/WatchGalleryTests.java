import io.github.nicosp.watchbridge.testing.Checks;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchGallery;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Photos for the photo watch faces, both ways (WatchGallery, HostManagerSession; HOSTMANAGER.md §5.4). */
public class WatchGalleryTests extends Checks {
    static JSONObject j(HostManagerSession.Out o) { try { return new JSONObject(o.json); } catch (Exception e) { throw new RuntimeException(e); } }

    @Test public void run() throws Exception {
        ok("Samsung's names", WatchGallery.fileName(1797000000000L, 3).equals("extended_wallpaper_179700000000003.png"));
        ok("safe names only", WatchGallery.safeName("extended_wallpaper_1.png") && !WatchGallery.safeName("../x.png") && !WatchGallery.safeName(".hidden")
            && !WatchGallery.safeName("a/b.png") && !WatchGallery.safeName("") && !WatchGallery.safeName(null) && !WatchGallery.safeName("a..png"));
        ok("galleries of the listed faces, each once", WatchGallery.clocksFor(List.of("com.samsung.watchface-renaissance-u1", "com.samsung.watch-face-editor-digital-my-photo",
            "com.samsung.watchface-noblesse-u1", "x")).equals(List.of(WatchGallery.PHOTO, WatchGallery.U1)));

        HostManagerSession off = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host());
        ok("not connected: nothing", off.addGalleryPhoto("photo", "a.png", new byte[] { 1 }).isEmpty());

        HostManagerSession s = WatchAppsTests.connected(false);
        ok("20 photos unless the watch says", s.maxGalleryPhotos() == 20);
        byte[] png = { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3 };
        List<HostManagerSession.Out> r = s.addGalleryPhoto("photo", "extended_wallpaper_100.png", png);
        JSONObject a = j(r.get(0));
        ok("add: plain, deviceid, clockname, filename, base64 data", r.size() == 1 && !r.get(0).secure && a.optString("msgId").equals("mgr_watch_gallery_add_req")
            && a.has("deviceid") && a.optString("clockname").equals("photo") && a.optString("filename").equals("extended_wallpaper_100.png")
            && java.util.Arrays.equals(Base64.getDecoder().decode(a.optString("data")), png));
        ok("add refused: unknown gallery, bad name, empty", s.addGalleryPhoto("x", "a.png", png).isEmpty() && s.addGalleryPhoto("photo", "../a.png", png).isEmpty()
            && s.addGalleryPhoto("photo", "a.png", new byte[0]).isEmpty());
        r = s.deleteGalleryPhotos("digital", List.of("a.png", "b.png"));
        ok("delete: names as an array", r.size() == 1 && j(r.get(0)).optString("msgId").equals("mgr_watch_gallery_del_req")
            && j(r.get(0)).getJSONArray("filename").length() == 2 && j(r.get(0)).optString("clockname").equals("digital"));
        ok("delete refused with a bad name", s.deleteGalleryPhotos("digital", List.of("a.png", "../b")).isEmpty());

        List<String> log = new ArrayList<>();
        s.gallery = new HostManagerSession.GalleryListener() {
            public boolean addedOnWatch(String clock, String name, byte[] file) { log.add("add " + clock + " " + name + " " + file.length); return true; }
            public void deletedOnWatch(String clock, List<String> names) { log.add("del " + clock + " " + names); }
            public void answered(boolean add, boolean ok) { log.add("ans " + add + " " + ok); }
        };
        // Java's Base64.DEFAULT wraps lines; the watch's own encoder may too
        String wrapped = Base64.getMimeEncoder().encodeToString(new byte[200]);
        r = s.onMessage(new JSONObject().put("msgId", "mgr_watch_gallery_add_req").put("clockname", "photo").put("filename", "/opt/x/GalleryBackgrounds/w1.png").put("data", wrapped).toString());
        ok("added on the watch: kept by name, answered success 0", log.contains("add photo w1.png 200") && r.size() == 1
            && j(r.get(0)).optString("msgId").equals("mgr_watch_gallery_add_res") && j(r.get(0)).optString("result").equals("success") && j(r.get(0)).optInt("reason") == 0);
        r = s.onMessage(new JSONObject().put("msgId", "mgr_watch_gallery_add_req").put("clockname", "photo").put("filename", "w2.png").put("data", "").toString());
        ok("no data: failure 1", j(r.get(0)).optString("result").equals("failure") && j(r.get(0)).optInt("reason") == 1);
        r = s.onMessage(new JSONObject().put("msgId", "mgr_watch_gallery_add_req").put("clockname", "photo").put("filename", "..").put("data", wrapped).toString());
        ok("bad name: failure 2, not kept", j(r.get(0)).optInt("reason") == 2 && log.size() == 1);
        r = s.onMessage(new JSONObject().put("msgId", "mgr_watch_gallery_del_req").put("clockname", "u1").put("filename", new JSONArray(List.of("w1.png", "../x"))).toString());
        ok("deleted on the watch: safe names passed on, answered", log.contains("del u1 [w1.png]") && j(r.get(0)).optString("msgId").equals("mgr_watch_gallery_del_res"));
        s.onMessage("{\"msgId\":\"mgr_watch_gallery_add_res\",\"result\":\"success\",\"reason\":0}");
        s.onMessage("{\"msgId\":\"mgr_watch_gallery_del_res\",\"result\":\"failure\",\"reason\":0}");
        ok("answers passed on", log.contains("ans true true") && log.contains("ans false false"));
    }
}

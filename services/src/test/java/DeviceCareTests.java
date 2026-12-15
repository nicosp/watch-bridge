import io.github.nicosp.watchbridge.testing.Checks;
import io.github.nicosp.watchbridge.services.DeviceCare;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** DeviceCare through the host-manager session: locating the watch, its storage and memory, cleaning up (HOSTMANAGER.md §5.2). */
public class DeviceCareTests extends Checks {
    static JSONObject j(HostManagerSession.Out o) { try { return new JSONObject(o.json); } catch (Exception e) { throw new RuntimeException(e); } }

    @Test public void run() throws Exception {
        HostManagerSession off = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host());
        ok("not connected: nothing sent", off.locateWatch(true).isEmpty() && off.requestStorageAndMemory().isEmpty() && off.cleanStorage().isEmpty());

        HostManagerSession s = WatchAppsTests.connected(false);
        List<String> seen = new ArrayList<>();
        s.careAnswered = (id, o) -> seen.add(id);

        // ---- location
        ok("no cancel before a search", s.locateWatch(false).isEmpty());
        List<HostManagerSession.Out> r = s.locateWatch(true);
        ok("locate: plain, reason request, deviceid", r.size() == 1 && !r.get(0).secure && j(r.get(0)).optString("msgId").equals("mgr_wearable_location_req")
            && j(r.get(0)).optString("reason").equals("request") && j(r.get(0)).has("deviceid") && s.care.locating);
        r = s.locateWatch(false);
        ok("cancel while searching", r.size() == 1 && j(r.get(0)).optString("reason").equals("cancel") && !s.care.locating);
        s.locateWatch(true);
        ok("answer: no reply", s.onMessage("{\"msgId\":\"mgr_wearable_location_res\",\"result\":\"0\",\"reason\":0,\"latitude\":34.6786,\"longitude\":33.0413,\"time\":1797000000}").isEmpty());
        DeviceCare.Location l = s.care.location;
        ok("a fix: numbers, time in ms, search over", l.ok && l.latitude == 34.6786 && l.longitude == 33.0413 && l.timeMillis == 1797000000000L
            && !s.care.locating && seen.contains("mgr_wearable_location_res"));
        s.onMessage("{\"msgId\":\"mgr_wearable_location_res\",\"result\":\"0\",\"latitude\":\"51.5\",\"longitude\":\"-0.12\",\"time\":\"1797000000\"}");
        ok("strings read too (Samsung's parser takes both)", s.care.location.ok && s.care.location.longitude == -0.12);
        s.onMessage("{\"msgId\":\"mgr_wearable_location_res\",\"result\":\"1\",\"reason\":0,\"latitude\":0,\"longitude\":0,\"time\":0}");
        ok("no fix", !s.care.location.ok);
        s.onMessage("{\"msgId\":\"mgr_wearable_location_res\",\"result\":\"0\",\"latitude\":0,\"longitude\":0,\"time\":5}");
        ok("0,0 is no fix (as Samsung)", !s.care.location.ok);
        s.onMessage("{\"msgId\":\"mgr_wearable_location_res\",\"result\":\"0\",\"latitude\":95,\"longitude\":10,\"time\":5}");
        ok("out of range is no fix", !s.care.location.ok);

        // ---- storage and memory
        r = s.requestStorageAndMemory();
        ok("storage and memory requests", r.size() == 2 && j(r.get(0)).optString("msgId").equals("mgr_wearable_device_status_req")
            && j(r.get(1)).optString("msgId").equals("mgr_ram_usage_info_req"));
        s.onMessage("{\"msgId\":\"mgr_wearable_device_status_res\",\"battery_level\":\"80\",\"memory_total\":\"8589934592\",\"memory_used\":\"4000000000\","
            + "\"memory_remain\":\"4589934592\",\"sys_size\":\"3000000000\",\"app_size\":\"500000000\",\"cache_size\":\"12345678\",\"image_size\":\"1000\","
            + "\"video_size\":\"0\",\"audio_size\":\"300000000\",\"other_size\":\"10\",\"lock_status\":0}");
        DeviceCare.Storage st = s.care.storage;
        ok("storage by kind", st.total == 8589934592L && st.free == 4589934592L && st.cache == 12345678 && st.audio == 300000000 && st.video == 0);
        s.onMessage("{\"msgId\":\"mgr_ram_usage_info_res\",\"ram_total\":1500000,\"ram_reserved\":100000,\"ram_used\":900000,\"ram_remain\":600000,\"apps\":["
            + "{\"app_name\":\"Music\",\"class_name\":\"com.samsung.w-music-player.music-control-service\",\"app_icon\":\"/x.png\",\"ram_used\":20000,\"cpu_usage_ratio\":1},"
            + "{\"app_name\":\"Exercise\",\"class_name\":\"com.samsung.shealth.exercise\",\"ram_used\":50000,\"cpu_usage_ratio\":3},"
            + "{\"app_name\":\"\",\"class_name\":\"org.example.noname\",\"ram_used\":10},{\"app_name\":\"No class\",\"ram_used\":5}]}");
        DeviceCare.Ram ram = s.care.ram;
        ok("memory and running apps, most memory first; a nameless app named by class; no class: left out", ram.total == 1500000 && ram.free == 600000
            && ram.apps.size() == 3 && ram.apps.get(0).name.equals("Exercise") && ram.apps.get(2).name.equals("org.example.noname"));

        // ---- cleaning up
        r = s.cleanStorage();
        ok("clean storage: one plain request", r.size() == 1 && j(r.get(0)).optString("msgId").equals("mgr_storage_clean_now_req") && !r.get(0).secure);
        s.onMessage("{\"msgId\":\"mgr_storage_clean_now_res\",\"result\":\"success\",\"reason\":0}");
        ok("its answer is passed on", seen.contains("mgr_storage_clean_now_res"));
        r = s.closeApps(List.of("com.samsung.shealth.exercise"));
        ok("close apps: the class names as applist", r.size() == 1 && j(r.get(0)).optString("msgId").equals("mgr_ram_clean_now_req")
            && j(r.get(0)).getJSONArray("applist").length() == 1 && j(r.get(0)).getJSONArray("applist").getString(0).equals("com.samsung.shealth.exercise"));
        ok("close apps refused: not running, repeated, empty, none", s.closeApps(List.of("com.samsung.w-home")).isEmpty()
            && s.closeApps(List.of("org.example.noname", "org.example.noname")).isEmpty() && s.closeApps(List.of()).isEmpty() && s.closeApps(null).isEmpty());
        s.onMessage("{\"msgId\":\"mgr_ram_clean_now_res\",\"result\":\"success\",\"cleaned\":51200}");
        ok("its answer is passed on", seen.contains("mgr_ram_clean_now_res"));
        ok("nothing known before the watch says", new DeviceCare().closable(List.of("a")) == null);
    }
}

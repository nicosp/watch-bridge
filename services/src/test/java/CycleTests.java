import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.CycleSync;
import io.github.nicosp.watchbridge.services.CycleSync.Day;
import io.github.nicosp.watchbridge.services.ShealthSync;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Cycle tracking (docs/services/health/CYCLE.md, beta): capability, periods, the estimate, rows both ways. */
public class CycleTests extends Checks {
    static List<long[]> starts(long... s) { List<long[]> l = new ArrayList<>(); for (long x : s) l.add(new long[]{ x, 5 }); return l; }

    @Test public void run() throws Exception {
        // ---- capability: only when on
        JSONObject on = new JSONObject(ShealthSync.capabilityResponse(6_240_000, 34, "cy", true)).getJSONObject("tracker_feature");
        JSONObject off = new JSONObject(ShealthSync.capabilityResponse(6_240_000, 34, "cy")).getJSONObject("tracker_feature");
        ok("capability: cycle_message 1001 when on, absent when off", on.getJSONObject("cycle_message").getInt("cycle_message") == 1001
            && !on.getJSONObject("cycle_message").getBoolean("cycle_prediction_based_on_skin_temperature") && !off.has("cycle_message")
            && on.has("sleep_message"));

        // ---- flow days -> periods
        List<long[]> ps = CycleSync.periods(Arrays.asList(100L, 101L, 103L, 104L, 130L, 131L, 129L));
        ok("periods: days up to one apart join, unsorted input", ps.size() == 2 && ps.get(0)[0] == 100 && ps.get(0)[1] == 5 && ps.get(1)[0] == 129 && ps.get(1)[1] == 3);

        // ---- the estimate
        ok("no period: no estimate", CycleSync.predict(new ArrayList<>(), 3) == null);
        List<long[]> startOnly = new ArrayList<>(); startOnly.add(new long[]{ 1000, 1 });
        ok("a start logged alone: period length from the prior (5), not 1", CycleSync.predict(startOnly, 1).period == 5);
        CycleSync.Prediction one = CycleSync.predict(starts(1000), 3);
        ok("one period: 28-day prior, 5-day period, 3 starts", one.cycle == 28 && one.period == 5 && one.starts.equals(Arrays.asList(1028L, 1056L, 1084L)) && one.cyclesUsed == 0);
        CycleSync.Prediction reg = CycleSync.predict(starts(0, 32, 64, 96, 128, 160, 192), 1);
        ok("six 32-day cycles: pulled only a little towards 28 (31)", reg.cycle == 31 && reg.starts.get(0) == 223 && reg.cyclesUsed == 6);
        CycleSync.Prediction missed = CycleSync.predict(starts(0, 30, 90, 120), 1);
        ok("a 60-day gap (a missed log) is not a cycle", missed.cyclesUsed == 2 && missed.cycle == 29);
        CycleSync.Prediction recent = CycleSync.predict(starts(0, 26, 52, 78, 112, 146, 180), 1);
        ok("recent cycles count more (26,26,26,34,34,34 -> 31, plain mean 30)", recent.cycle == 31);

        // ---- rows to the watch
        int off2h = 2 * 3600_000; long now = 1_797_000_000_000L;
        Day w = new Day(20_430, 3); w.uuid = "watch-made";
        Map<String, JSONArray> t = CycleSync.tables(Arrays.asList(new Day(20_429, 2), w, new Day(20_431, 9)), "phone-uuid", off2h, now);
        ok("no days: no tables (the watch keeps its turn-on screen)", CycleSync.tables(new ArrayList<>(), "p", 0, now).isEmpty());
        JSONArray flow = t.get(CycleSync.T_FLOW);
        ok("flow: local midnight with its offset, amount kept or 1", flow.length() == 3 && flow.getJSONObject(0).getLong("start_time") == 20_429L * 86_400_000L - off2h
            && flow.getJSONObject(0).getLong("time_offset") == off2h && flow.getJSONObject(2).getInt("amount") == 1 && flow.getJSONObject(0).getInt("spotting") == 0);
        ok("flow: the watch's own row id kept, ours stable", flow.getJSONObject(1).getString("datauuid").equals("watch-made")
            && flow.getJSONObject(0).getString("datauuid").equals(CycleSync.uuid("flow:20429")) && flow.getJSONObject(0).getString("pkg_name").equals(ShealthSync.NODE));
        // now = day 20798 (local): 20429 + 13 x 28 = 20793 is the current cycle's start
        JSONArray prs = t.get(CycleSync.T_PREDICTION);
        JSONObject pr = prs.getJSONObject(0);
        ok("prediction: current cycle first (start not after today, as the watch requires), then 3 more", prs.length() == 4
            && pr.getLong("menstruation_start_date") == 20_793L * 86_400_000L && prs.getJSONObject(1).getLong("menstruation_start_date") == 20_821L * 86_400_000L);
        ok("prediction: period end (3 logged days pulled to 4), no fertile window", pr.getLong("menstruation_end_date") == (20_793L + 3) * 86_400_000L
            && pr.getInt("period") == 4 && pr.getLong("fertile_window_start_date") == 0 && pr.getLong("ovulation_date") == 0);
        Map<String, JSONArray> fresh = CycleSync.tables(Arrays.asList(new Day(20_797, 2)), "p", 0, now);
        ok("prediction: a period that started yesterday is the current cycle", fresh.get(CycleSync.T_PREDICTION).getJSONObject(0).getLong("menstruation_start_date") == 20_797L * 86_400_000L);
        JSONObject prof = t.get(CycleSync.T_PROFILE).getJSONObject(0);
        ok("profile: last start as YYYY/MM/DD", prof.getString("last_start_date").equals("2025/12/07") && prof.getInt("cycle") == 28);
        JSONArray prefs = t.get(CycleSync.T_PREFERENCES);
        ok("preferences: period prediction on, fertile window off", prefs.getJSONObject(0).getString("datauuid").equals("cycle.period_prediction")
            && prefs.getJSONObject(0).getInt("int_value") == 1 && prefs.getJSONObject(1).getInt("int_value") == 0);

        // ---- the phone's SYNC_DATA carries them after the watch's REQUEST_DATA
        ShealthSync sh = new ShealthSync();
        String body = sh.syncDataBody("Phone", now, t, "CYCLE");
        ShealthSync.Sync back = ShealthSync.parseSyncBody(body);
        ok("SYNC_DATA with cycle tables and request_module_list", back.tables.get(CycleSync.T_FLOW).size() == 3 && "SYNC_DATA".equals(back.action)
            && body.contains("\"request_module_list\":\"CYCLE\""));
        ok("without tables: the empty SYNC_DATA as before", sh.emptySyncDataBody("Phone", now).equals(sh.syncDataBody("Phone", now, null, null)));

        // ---- from the watch
        String rows = "{\"SYNC_REQUEST\":[{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},"
            + "{\"" + CycleSync.T_FLOW + "\":[{\"datauuid\":\"a\",\"start_time\":" + (20_500L * 86_400_000L - off2h) + ",\"time_offset\":" + off2h + ",\"amount\":4,\"spotting\":0},"
            + "{\"datauuid\":\"b\",\"start_time\":" + (20_510L * 86_400_000L) + ",\"time_offset\":0,\"amount\":1,\"spotting\":1}]},"
            + "{\"" + CycleSync.T_SEX + "\":[{\"start_time\":" + (20_501L * 86_400_000L + 3600_000) + ",\"time_offset\":0}]},"
            + "{\"" + CycleSync.T_MOOD + "\":[{\"start_time\":1,\"mood\":3}]},"
            + "{\"deleted_data\":[{\"datauuid\":\"gone\"}]}]}";
        ShealthSync.Sync s = ShealthSync.parseSyncBody(rows);
        CycleSync.FromWatch fw = CycleSync.fromWatch(s);
        ok("watch flow: its local day, amount and row id; spotting apart", fw.flow.size() == 1 && fw.flow.get(0).day == 20_500 && fw.flow.get(0).amount == 4
            && "a".equals(fw.flow.get(0).uuid) && fw.spotting.size() == 1 && fw.spotting.get(0).day == 20_510);
        ok("watch: sexual activity day, mood counted as not kept, deletions", fw.sex.equals(Arrays.asList(20_501L)) && fw.ignored == 1
            && CycleSync.deletedIds(s).equals(Arrays.asList("gone")));
        ok("cycle tables are kept out of raw dumps", CycleSync.isCycleTable(CycleSync.T_FLOW) && CycleSync.isCycleTable(CycleSync.T_PREDICTION)
            && !CycleSync.isCycleTable(ShealthSync.T_STEPS));

        // ---- "show on phone": only with cycle tracking, the cycle survey, in both places
        JSONObject capOn = new JSONObject(ShealthSync.capabilityResponse(6_240_000, 34, "cy", true));
        JSONObject capOff = new JSONObject(ShealthSync.capabilityResponse(6_240_000, 34, "cy"));
        ok("launch_support: the cycle survey, top level and tracker_feature (c50/c.java, c50/d.java keys)",
            capOn.getJSONObject("launch_support").getBoolean("support") && capOn.getJSONObject("launch_support").getString("target_list").equals("tracker.cycle.survey")
            && capOn.getJSONObject("tracker_feature").getJSONObject("launch_support").getString("target_list").equals("tracker.cycle.survey"));
        ok("launch_support: none with cycle tracking off", !capOff.has("launch_support") && !capOff.getJSONObject("tracker_feature").has("launch_support"));
        ok("launch target: view + target_id + device_id; else null", "tracker.cycle.survey".equals(ShealthSync.launchTarget("{\"action\":\"view\",\"target_id\":\"tracker.cycle.survey\",\"device_id\":\"d\"}"))
            && ShealthSync.launchTarget("{\"action\":\"view\",\"target_id\":\"x\"}") == null && ShealthSync.launchTarget("{\"action\":\"open\",\"target_id\":\"x\",\"device_id\":\"d\"}") == null
            && ShealthSync.launchTarget("not json") == null);

        // ---- "period started" message
        ok("set_start_period: the picked day in its time zone", CycleSync.startPeriodDay("{\"message\":\"set_start_period\",\"date\":" + (20_600L * 86_400_000L - off2h) + ",\"time_offset\":" + off2h + "}") == 20_600L);
        ok("other cycle messages: none", CycleSync.startPeriodDay("{\"message\":\"set_delete_period\",\"date\":5}") == null && CycleSync.startPeriodDay("not json") == null);
        ShealthSync.Envelope e = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"type\":\"MESSAGE\",\"version\":5.03,\"sequence_num\":17,\"device\":\"10050\","
            + "\"sender\":\"com.samsung.wearable.app.shealth.cycle\",\"receiver\":\"com.samsung.mobile.app.shealth.cycle\",\"body\":\"{}\"}");
        ok("cycle MESSAGE recognised; a DATA request is not", CycleSync.isCycleMessage(e) && !CycleSync.isCycleMessage(ShealthSync.parseEnvelope(
            "{\"message\":\"REQUEST\",\"type\":\"DATA\",\"sender\":\"x\",\"receiver\":\"com.samsung.android.app.shealth.wearable.syncmanager\",\"body\":\"{}\",\"version\":5.03,\"sequence_num\":1,\"device\":\"10050\"}")));
    }
}

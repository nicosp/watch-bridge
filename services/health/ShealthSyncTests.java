import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.services.ShealthSync.Kind;
import io.github.nicosp.watchbridge.services.ShealthSync.Rec;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;

public class ShealthSyncTests {
    // Works with both desktop org.json and Android's built-in copy (no keySet() or similar() there).
    static Set<String> keysOf(JSONObject o) { Set<String> s = new TreeSet<>(); for (Iterator<String> i = o.keys(); i.hasNext(); ) s.add(i.next()); return s; }
    static boolean eq(Object a, Object b) {
        try {
            if (a instanceof JSONObject && b instanceof JSONObject) {
                JSONObject x = (JSONObject) a, y = (JSONObject) b;
                if (!keysOf(x).equals(keysOf(y))) return false;
                for (String k : keysOf(x)) if (!eq(x.get(k), y.get(k))) return false;
                return true;
            }
            if (a instanceof JSONArray && b instanceof JSONArray) {
                JSONArray x = (JSONArray) a, y = (JSONArray) b;
                if (x.length() != y.length()) return false;
                for (int i = 0; i < x.length(); i++) if (!eq(x.get(i), y.get(i))) return false;
                return true;
            }
            if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
            return a == null ? b == null : a.equals(b);
        } catch (Exception e) { return false; }
    }
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String b64gz(String s) throws Exception { ByteArrayOutputStream o = new ByteArrayOutputStream(); try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(s.getBytes(StandardCharsets.UTF_8)); } return Base64.getEncoder().encodeToString(o.toByteArray()); }
    static boolean same(String a, String b) { try { return a.trim().startsWith("[") ? eq(new JSONArray(a), new JSONArray(b)) : eq(new JSONObject(a), new JSONObject(b)); } catch (Exception e) { return false; } }
    static List<Rec> of(List<Rec> l, Kind k) { List<Rec> r = new ArrayList<>(); for (Rec x : l) if (x.kind == k) r.add(x); return r; }
    static List<Rec> recs(String body) { return ShealthSync.records(ShealthSync.parseSyncBody(body)); }
    static String req(String bodyField) { return "{\"message\":\"REQUEST\",\"sender\":\"com.samsung.wearable.shealth.syncmanager\",\"receiver\":\"" + ShealthSync.SYNC_MANAGER
        + "\",\"source_node\":\"watch\",\"destination_node\":\"" + ShealthSync.NODE + "\",\"version\":5.03,\"device\":\"10050\",\"sequence_num\":41,\"type\":\"DATA\",\"body\":" + bodyField + "}"; }
    static String q(String s) { return JSONObject.quote(s); }
    static JSONObject syncPart(String decodedBody, String wrapper, int i, String key) throws Exception { return new JSONObject(decodedBody).getJSONArray(wrapper).getJSONObject(i).getJSONArray(key).getJSONObject(0); }

    static final String STEPS = "com.samsung.shealth.tracker.pedometer_step_count", HR = "com.samsung.shealth.tracker.heart_rate", SLEEP = "com.samsung.shealth.sleep",
        STAGE = "com.samsung.health.sleep_stage", EXER = "com.samsung.shealth.exercise", FLOORS = "com.samsung.health.floors_climbed", STRESS = "com.samsung.shealth.stress",
        SPO2 = "com.samsung.shealth.tracker.oxygen_saturation";

    public static void main(String[] a) throws Exception {
        System.out.println("Samsung Health side (SHEALTH-SIDE.md):");
        ok("sync manager address (WearableConstants.java:69-70)", ShealthSync.SYNC_MANAGER.equals("com.samsung.android.app.shealth.wearable.syncmanager"));
        ok("node id (e.java:597)", ShealthSync.NODE.equals("com.sec.android.app.shealth"));
        ok("manifest ids (section 4)", ShealthSync.T_STEPS.equals(STEPS) && ShealthSync.T_HR.equals(HR) && ShealthSync.T_SLEEP.equals(SLEEP)
            && ShealthSync.T_STAGE.equals(STAGE) && ShealthSync.T_EXERCISE.equals(EXER) && ShealthSync.T_FLOORS.equals(FLOORS) && ShealthSync.T_STRESS.equals(STRESS) && ShealthSync.T_SPO2.equals(SPO2));

        // ================= capability (1.1, 1.2)
        System.out.println("capability:");
        ShealthSync d = new ShealthSync();
        ok("defaults before capability: 4.51 / 5.03 / no compression / body key / device 10050", d.protocolVersion == 4.51 && d.messageVersion == 5.03
            && !d.watchCompression && d.wmBodyKey && !d.capabilityReceived && d.deviceType.equals("10050") && d.watchLastSyncTime == -1);
        ShealthSync c = new ShealthSync();
        c.onCapability("{\"capability_type\":\"com.samsung.shealth.REQUEST_CAPABILITY\",\"sender\":\"wearable\",\"receiver\":\"shealth\",\"protocol_version\":4.51,"
            + "\"device_type\":10050,\"device_id\":\"R840ABC\",\"wearable_message\":{\"message_version\":5.03,\"message_support\":true,\"message_compression\":true},"
            + "\"protocol_feature\":{\"wearable_messaging\":true,\"wm_body_key\":\"false\",\"blob_compression\":true},\"sync_address\":{\"common_sync\":\"com.samsung.wearable.shealth.syncmanager\"}}");
        ok("nested sub-objects: all fields kept", c.capabilityReceived && c.protocolVersion == 4.51 && c.messageVersion == 5.03 && c.watchCompression
            && !c.wmBodyKey && c.deviceType.equals("10050") && "R840ABC".equals(c.deviceId) && c.watchSyncAddress.equals("com.samsung.wearable.shealth.syncmanager"));
        ShealthSync cs = new ShealthSync();
        cs.onCapability("{\"device_type\":\"10050\",\"device_id\":\"x\",\"wearable_message\":\"{\\\"message_version\\\":5.01,\\\"message_compression\\\":true}\","
            + "\"protocol_feature\":\"{\\\"wm_body_key\\\":\\\"true\\\"}\",\"sync_address\":\"{\\\"common_sync\\\":\\\"wa\\\"}\"}");
        ok("JSON-string sub-objects re-parsed (FB WearableDeviceCapability:548,653)", cs.messageVersion == 5.01 && cs.watchCompression && cs.wmBodyKey && cs.watchSyncAddress.equals("wa"));
        ShealthSync hi = new ShealthSync(); hi.onCapability("{\"protocol_version\":9.9,\"wearable_message\":{\"message_version\":7.0}}");
        ok("versions capped: min(4.51, pv), min(5.03, mv) (:488, :116)", hi.protocolVersion == 4.51 && hi.messageVersion == 5.03);
        ShealthSync lo = new ShealthSync(); lo.onCapability("{\"protocol_version\":4.01,\"wearable_message\":{\"message_version\":4.01}}");
        ok("lower versions kept", lo.protocolVersion == 4.01 && lo.messageVersion == 4.01);
        ShealthSync bk = new ShealthSync(); bk.onCapability("{\"protocol_feature\":{\"wm_body_key\":false}}");
        ok("wm_body_key boolean false also drops the wrapper", !bk.wmBodyKey);
        ShealthSync na = new ShealthSync(); na.onCapability("{\"device_id\":\"z\",\"sync_address\":{}}");
        ok("absent sync_address.common_sync -> default 'wearable' kept", na.watchSyncAddress.equals("wearable") && na.capabilityReceived);
        ShealthSync bs = new ShealthSync(); bs.onCapability("{\"device_id\":\"z\",\"wearable_message\":\"{not json\",\"protocol_feature\":42}");
        // A malformed wearable_message counts as absent: the message version then comes from protocol_version (default 4.51).
        ok("malformed sub-objects ignored, defaults kept", bs.capabilityReceived && bs.messageVersion == 4.51 && !bs.watchCompression && bs.wmBodyKey);
        ShealthSync bad = new ShealthSync(); bad.onCapability("not json"); bad.onCapability(""); bad.onCapability("[1,2]"); bad.onCapability(null);
        ok("non-JSON / empty / array / null capability -> ignored, no throw", !bad.capabilityReceived && bad.protocolVersion == 4.51);
        ShealthSync st = new ShealthSync(); st.onCapability("{\"protocol_version\":\"abc\",\"wearable_message\":{\"message_version\":\"5.02\"}}");
        ok("non-numeric protocol_version -> default; numeric string accepted", st.protocolVersion == 4.51 && st.messageVersion == 5.02);

        JSONObject r = new JSONObject(ShealthSync.capabilityResponse(6241031, 34, "GR"));
        ok("RESPONSE_CAPABILITY header (W/capability/a.java:48-52)", r.getDouble("protocol_version") == 4.51 && r.getInt("shealth_version") == 6241031
            && r.getString("message_type").equals("com.samsung.android.app.shealth.RESPONSE_CAPABILITY") && r.getString("capability_type").equals("com.samsung.shealth.RESPONSE_CAPABILITY")
            && r.getString("sender").equals("shealth") && r.getString("receiver").equals("wearable"));
        ok("binning pedometer 4 (:360)", r.getJSONObject("binning").getInt("pedometer") == 4);
        ok("protocol_feature (:366,:368)", eq(r.getJSONObject("protocol_feature"), new JSONObject("{\"wearable_messaging\":true,\"compression\":true,\"sync_duration\":30,\"wm_chunk_size\":10000,\"blob_compression\":true}")));
        ok("compression gzip, common_sync = sync manager (:374)", r.getJSONObject("compression").getString("format").equals("gzip")
            && r.getJSONObject("sync_address").getString("common_sync").equals("com.samsung.android.app.shealth.wearable.syncmanager"));
        ok("wearable_message (:383,:387)", eq(r.getJSONObject("wearable_message"), new JSONObject("{\"message_version\":5.03,\"message_support\":true,\"message_compression\":true,\"message_compression_format\":\"gzip\",\"message_size\":10000}")));
        JSONObject tf = r.getJSONObject("tracker_feature");
        ok("tracker_feature goals (a.java:75-108)", eq(tf.getJSONObject("goal_support"), new JSONObject("{\"pedometer\":1,\"floor\":1,\"water\":0}"))
            && eq(tf.getJSONObject("goal_backsync"), new JSONObject("{\"pedometer\":{\"back_sync_support\":true,\"default_target\":6000},\"floor\":{\"back_sync_support\":true,\"default_target\":10},\"water\":{\"back_sync_support\":true,\"default_target\":8}}")));
        ok("tracker_feature pedometer_sync / sleep_message / caloric / daily_activity", tf.getJSONObject("pedometer_sync").getBoolean("support_wearable_all_step")
            && tf.getJSONObject("sleep_message").getInt("sleep_message_version") == 1001 && tf.getJSONObject("wm_caloric_balance").getString("formula").equals("dcn")
            && !tf.getJSONObject("daily_activity").getBoolean("support"));
        JSONObject cfg = r.getJSONObject("config");
        ok("config: os android, os_version as string, country_iso", cfg.getString("os").equals("android") && cfg.get("os_version").equals("34") && cfg.getString("country_iso").equals("GR"));
        ok("null country -> \"\"", new JSONObject(ShealthSync.capabilityResponse(1, 30, null)).getJSONObject("config").getString("country_iso").equals(""));

        // ================= body codec (2.2)
        System.out.println("body codec:");
        String body = "{\"SYNC_REQUEST\":[{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},{\"x\":\"Ελλάδα ✓\"}]}";
        ShealthSync p = new ShealthSync();
        ok("v5.03 + watch without message_compression -> plain JSON", p.encodeBody(body).equals(body));
        p.watchCompression = true; String enc = p.encodeBody(body);
        ok("v5.03 + watch message_compression -> base64(gzip), NO_WRAP", !enc.startsWith("{") && !enc.contains("\n") && !enc.contains("\r"));
        byte[] raw = Base64.getDecoder().decode(enc);
        ok("decoded bytes are gzip (1F 8B)", (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B);
        ok("encode/decode round trip (UTF-8)", ShealthSync.decodeBody(enc).equals(body));
        ShealthSync v501 = new ShealthSync(); v501.messageVersion = 5.01;
        ok("v5.01 without compression -> plain (sync layer passes through)", v501.encodeBody(body).equals(body));
        ShealthSync v4 = new ShealthSync(); v4.messageVersion = 4.01;
        ok("v < 5.01 -> base64(gzip) sync layer (WearableSyncUtilForBackward:105-115)", !v4.encodeBody(body).startsWith("{") && ShealthSync.decodeBody(v4.encodeBody(body)).equals(body));
        ok("decode external base64(gzip)", ShealthSync.decodeBody(b64gz(body)).equals(body));
        ok("decode plain object / array passes through (trimmed)", ShealthSync.decodeBody("  " + body + "\n").equals(body) && ShealthSync.decodeBody("[1]").equals("[1]"));
        ok("decode null -> \"\"", ShealthSync.decodeBody(null).equals(""));
        ok("decode empty -> \"\"", ShealthSync.decodeBody("").equals(""));
        ok("base64 of non-gzip -> raw string unchanged (g.java:73-76)", ShealthSync.decodeBody("aGVsbG8=").equals("aGVsbG8="));
        ok("not base64 -> raw string unchanged", ShealthSync.decodeBody("EXCEPTION_TIME_OUT").equals("EXCEPTION_TIME_OUT"));
        String tr = b64gz(body); tr = tr.substring(0, tr.length() / 2);
        ok("truncated base64(gzip) -> raw string, no throw", ShealthSync.decodeBody(tr).equals(tr));

        // ================= envelopes (1.3, 2.1)
        System.out.println("envelopes:");
        ShealthSync s = new ShealthSync(); s.watchSyncAddress = "com.samsung.wearable.shealth.syncmanager";
        JSONObject e1 = new JSONObject(s.request(s.requestDataBody("SM-G990B")));
        ok("REQUEST envelope fields (6.2; m.java:562,503)", e1.getString("message").equals("REQUEST") && e1.getString("sender").equals(ShealthSync.SYNC_MANAGER)
            && e1.getString("receiver").equals("com.samsung.wearable.shealth.syncmanager") && e1.getDouble("version") == 5.03 && e1.get("device").equals("10050")
            && e1.getString("type").equals("DATA"));
        ok("only the 8 serialized fields (WearableMessageManager:233-242)", new TreeSet<>(keysOf(e1)).equals(new TreeSet<>(Arrays.asList("message", "sender", "receiver", "version", "device", "sequence_num", "type", "body"))));
        ok("sequence counter starts at 1 (e.java:321)", e1.getInt("sequence_num") == 1);
        ok("REQUEST_DATA body = SHEALTH-SIDE 6.2", same(e1.getString("body"), "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"SM-G990B\",\"device_type\":0,\"version\":4.51,\"last_sync_time\":0}]},"
            + "{\"message_info\":[{\"action\":\"REQUEST_DATA\"}]}]}"));
        ok("sequence increments", new JSONObject(s.request("{}")).getInt("sequence_num") == 2 && new JSONObject(s.request("{}")).getInt("sequence_num") == 3);
        Field sf = ShealthSync.class.getDeclaredField("seq"); sf.setAccessible(true); sf.setInt(s, Integer.MAX_VALUE - 1);
        ok("sequence wraps to 1, never 0/negative (HC/HealthConnectivityMessage:129-131)", new JSONObject(s.request("{}")).getInt("sequence_num") == 1);
        ShealthSync cv = new ShealthSync(); cv.onCapability("{\"device_type\":10051,\"wearable_message\":{\"message_version\":5.02,\"message_compression\":true}}");
        JSONObject e2 = new JSONObject(cv.request(cv.requestDataBody("P")));
        ok("REQUEST uses negotiated version + device type, compressed body", e2.getDouble("version") == 5.02 && e2.get("device").equals("10051")
            && !e2.getString("body").startsWith("{") && ShealthSync.decodeBody(e2.getString("body")).contains("REQUEST_DATA"));
        ShealthSync nk = new ShealthSync(); nk.wmBodyKey = false;
        ok("wm_body_key false -> bare array body (m.java:175)", same(nk.requestDataBody("P"), "[{\"device_info\":[{\"device\":\"P\",\"device_type\":0,\"version\":4.51,\"last_sync_time\":0}]},{\"message_info\":[{\"action\":\"REQUEST_DATA\"}]}]"));
        ShealthSync ls = new ShealthSync(); ls.phoneLastSyncTime = 1795000000000L;
        ok("device_info carries phone last_sync_time", syncPart(ls.requestDataBody("P"), "SYNC_REQUEST", 0, "device_info").getLong("last_sync_time") == 1795000000000L);
        ok("empty SYNC_DATA body (section 5 / 6.4)", same(new ShealthSync().emptySyncDataBody("SM-G990B", 1795000000123L), "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"SM-G990B\",\"device_type\":0,"
            + "\"version\":4.51,\"last_sync_time\":0,\"start_time\":1795000000123,\"end_time\":1795000000123,\"is_last_chunk\":true}]},{\"message_info\":[{\"action\":\"SYNC_DATA\"}]}]}"));

        ShealthSync.Envelope pe = ShealthSync.parseEnvelope(req(q(body)));
        ok("parseEnvelope fields", pe != null && pe.message.equals("REQUEST") && pe.sender.equals("com.samsung.wearable.shealth.syncmanager") && pe.receiver.equals(ShealthSync.SYNC_MANAGER)
            && pe.version == 5.03 && pe.device.equals("10050") && pe.seq == 41 && pe.type.equals("DATA") && pe.body.equals(body));
        ShealthSync.Envelope pn = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"device\":10050,\"sequence_num\":\"9\",\"version\":\"5.03\"}");
        ok("numeric device / string seq+version coerced (Gson)", pn != null && pn.device.equals("10050") && pn.seq == 9 && pn.version == 5.03);
        ShealthSync.Envelope pm = ShealthSync.parseEnvelope("{}");
        ok("missing fields -> empty message, null sender/receiver/device/type, seq 0, body \"\"", pm != null && pm.message.equals("") && pm.sender == null && pm.receiver == null
            && pm.device == null && pm.type == null && pm.seq == 0 && pm.version == 0 && pm.body.equals(""));
        ShealthSync.Envelope po = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"body\":{\"SYNC_REQUEST\":[]}}");
        ok("body sent as an object (not a string) -> its JSON text", po != null && same(po.body, "{\"SYNC_REQUEST\":[]}"));
        ok("non-JSON / empty / array envelope -> null", ShealthSync.parseEnvelope("x") == null && ShealthSync.parseEnvelope("") == null && ShealthSync.parseEnvelope("[]") == null);
        ShealthSync.Envelope rt = ShealthSync.parseEnvelope(s.request("{\"a\":1}"));
        ok("request -> parseEnvelope round trip", rt != null && rt.message.equals("REQUEST") && rt.sender.equals(ShealthSync.SYNC_MANAGER) && rt.type.equals("DATA") && same(ShealthSync.decodeBody(rt.body), "{\"a\":1}"));

        ShealthSync rs = new ShealthSync(); rs.phoneLastSyncTime = 77;
        JSONObject resp = new JSONObject(rs.response(pe, "{}"));
        ok("RESPONSE swaps sender/receiver, echoes seq/type/version/device (WearableMessageData:97-111)", resp.getString("message").equals("RESPONSE")
            && resp.getString("sender").equals(ShealthSync.SYNC_MANAGER) && resp.getString("receiver").equals("com.samsung.wearable.shealth.syncmanager")
            && resp.getInt("sequence_num") == 41 && resp.getString("type").equals("DATA") && resp.getDouble("version") == 5.03 && resp.get("device").equals("10050"));
        ShealthSync.Envelope bare = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"sequence_num\":5}");
        JSONObject rd = new JSONObject(new ShealthSync().response(bare, "{}"));
        ok("RESPONSE defaults when request lacks fields", rd.getString("sender").equals(ShealthSync.SYNC_MANAGER) && rd.getString("receiver").equals("wearable")
            && rd.getDouble("version") == 5.03 && rd.get("device").equals("10050") && rd.getString("type").equals("DATA") && rd.getInt("sequence_num") == 5);

        // ================= parseSyncBody (2.3)
        System.out.println("sync body:");
        String full = "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"SM-R840\",\"is_last_chunk\":false,\"start_time\":1794900000000,\"end_time\":1795000000000,\"last_sync_time\":1794000000000}]},"
            + "{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},{\"" + STEPS + "\":[{\"datauuid\":\"s1\",\"count\":1}]},{\"com.samsung.shealth.unknown_table\":[{\"datauuid\":\"u1\"}]},"
            + "{\"deleted_data\":[{\"data_type\":\"" + STEPS + "\",\"datauuid\":\"old\",\"delete_time\":1795000000001}]}]}";
        ShealthSync.Sync y = ShealthSync.parseSyncBody(full);
        ok("device_info: is_last_chunk / start / end / last_sync_time (m.java:164,171,189)", y != null && !y.lastChunk && y.startTime == 1794900000000L
            && y.endTime == 1795000000000L && y.lastSyncTime == 1794000000000L);
        ok("message_info action", y != null && "SYNC_DATA".equals(y.action) && y.result == null);
        ok("tables keyed by manifest id, unknown table kept raw", y != null && y.tables.size() == 2 && y.tables.get(STEPS).size() == 1 && y.tables.containsKey("com.samsung.shealth.unknown_table"));
        ok("deleted_data collected, not a table (4.1)", y != null && y.deleted.size() == 1 && y.deleted.get(0).getString("datauuid").equals("old") && !y.tables.containsKey("deleted_data"));
        ShealthSync.Sync yr = ShealthSync.parseSyncBody("{\"SYNC_RESPONSE\":[{\"device_info\":[{\"device\":\"w\"}]},{\"message_info\":[{\"action\":\"SYNC_DATA\",\"result\":\"VALIDATION_ERROR\",\"detailed_result\":{\"datauuid\":\"a#b\"}}]}]}");
        ok("SYNC_RESPONSE: action + result", yr != null && "SYNC_DATA".equals(yr.action) && "VALIDATION_ERROR".equals(yr.result));
        ok("absent is_last_chunk -> true, absent last_sync_time -> -1", yr != null && yr.lastChunk && yr.lastSyncTime == -1);
        ShealthSync.Sync ya = ShealthSync.parseSyncBody("[{\"message_info\":[{\"action\":\"CHECK_STATUS\"}]}]");
        ok("bare array body (wm_body_key false)", ya != null && "CHECK_STATUS".equals(ya.action));
        ShealthSync.Sync yp = ShealthSync.parseSyncBody("{\"SYNC_REQUEST\":[{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},{\"device_info\":[{\"is_last_chunk\":true}]},"
            + "{\"com.samsung.health.user_profile\":[{\"key\":\"height\"}],\"" + STEPS + "\":[{\"count\":1}],\"deleted_data\":[{\"datauuid\":\"d\"}]}]}");
        ok("phone shape: one object holding every table (HEALTH-PROFILE 1)", yp != null && yp.tables.size() == 2 && yp.deleted.size() == 1);
        ShealthSync.Sync ym = ShealthSync.parseSyncBody("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"a\"}]},{\"" + STEPS + "\":[{\"datauuid\":\"b\"}]}]}");
        ok("same table in two parts -> rows merged", ym != null && ym.tables.get(STEPS).size() == 2);
        ShealthSync.Sync yj = ShealthSync.parseSyncBody("{\"SYNC_REQUEST\":[1,null,\"x\",[],{\"" + STEPS + "\":[1,null,\"r\",{\"datauuid\":\"ok\"}]},{\"" + HR + "\":{\"datauuid\":\"notarray\"}},"
            + "{\"device_info\":[]},{\"message_info\":[\"x\"]},{\"deleted_data\":[2,{\"datauuid\":\"d\"}]}]}");
        ok("junk parts / rows / non-array tables skipped", yj != null && yj.tables.get(STEPS).size() == 1 && !yj.tables.containsKey(HR) && yj.deleted.size() == 1 && yj.action == null && yj.lastChunk);
        ShealthSync.Sync ys = ShealthSync.parseSyncBody("{\"SYNC_REQUEST\":[{\"device_info\":[{\"is_last_chunk\":\"false\",\"start_time\":\"1794900000000\"}]}]}");
        ok("string-typed is_last_chunk / start_time coerced", ys != null && !ys.lastChunk && ys.startTime == 1794900000000L);
        ok("empty / non-JSON / {} / wrapper not array -> null", ShealthSync.parseSyncBody("") == null && ShealthSync.parseSyncBody("nope") == null
            && ShealthSync.parseSyncBody("{}") == null && ShealthSync.parseSyncBody("{\"SYNC_REQUEST\":{}}") == null && ShealthSync.parseSyncBody("null") == null);
        ShealthSync.Sync ye = ShealthSync.parseSyncBody("[]");
        ok("empty array -> empty sync", ye != null && ye.tables.isEmpty() && ye.action == null);
        ok("round trip: emptySyncDataBody parses back", ShealthSync.parseSyncBody(new ShealthSync().emptySyncDataBody("P", 5)) != null
            && "SYNC_DATA".equals(ShealthSync.parseSyncBody(new ShealthSync().emptySyncDataBody("P", 5)).action) && ShealthSync.parseSyncBody(new ShealthSync().emptySyncDataBody("P", 5)).startTime == 5);

        // ================= onWatchRequest (2.4, 6.3-6.6)
        System.out.println("watch requests:");
        ShealthSync w = new ShealthSync(); w.phoneLastSyncTime = 0;
        String sdLast = "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"SM-R840\",\"is_last_chunk\":true,\"last_sync_time\":1795000000000}]},{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},"
            + "{\"" + STEPS + "\":[{\"datauuid\":\"s1\",\"start_time\":1,\"end_time\":2,\"count\":5}]}]}";
        ShealthSync.Handled h = w.onWatchRequest(ShealthSync.parseEnvelope(req(q(sdLast))), "SM-G990B", 1795000001000L);
        ShealthSync.Envelope hr = ShealthSync.parseEnvelope(h.responseEnvelope);
        ok("SYNC_DATA -> RESPONSE seq 41, swapped addresses", hr.message.equals("RESPONSE") && hr.seq == 41 && hr.sender.equals(ShealthSync.SYNC_MANAGER)
            && hr.receiver.equals("com.samsung.wearable.shealth.syncmanager") && hr.type.equals("DATA") && hr.device.equals("10050") && hr.version == 5.03);
        ok("SYNC_DATA RESPONSE body = 6.4", same(ShealthSync.decodeBody(hr.body), "{\"SYNC_RESPONSE\":[{\"device_info\":[{\"device\":\"SM-G990B\",\"device_type\":0,\"version\":4.51,\"last_sync_time\":0}]},"
            + "{\"message_info\":[{\"action\":\"SYNC_DATA\",\"result\":\"SUCCESS\"}]}]}"));
        ok("last chunk -> sync complete, no follow-up", h.syncComplete && h.followUpRequest == null);
        ok("watch last_sync_time stored (k.java:162)", w.watchLastSyncTime == 1795000000000L);
        ok("Handled.sync carries the rows", h.sync != null && h.sync.tables.get(STEPS).size() == 1);
        ShealthSync.Handled h2 = w.onWatchRequest(ShealthSync.parseEnvelope(req(q(sdLast.replace("\"is_last_chunk\":true", "\"is_last_chunk\":false").replace(",\"last_sync_time\":1795000000000", "")))), "P", 0);
        ok("not last chunk -> answered SUCCESS but not complete (h.java:393-398)", !h2.syncComplete && ShealthSync.decodeBody(ShealthSync.parseEnvelope(h2.responseEnvelope).body).contains("\"SUCCESS\""));
        ok("absent last_sync_time leaves stored value", w.watchLastSyncTime == 1795000000000L);
        w.onWatchRequest(ShealthSync.parseEnvelope(req(q(sdLast.replace("1795000000000", "0")))), "P", 0);
        ok("watch last_sync_time 0 (factory reset) stored as 0", w.watchLastSyncTime == 0);
        ShealthSync wc = new ShealthSync(); wc.watchCompression = true;
        ShealthSync.Handled hc = wc.onWatchRequest(ShealthSync.parseEnvelope(req(q(b64gz(sdLast)))), "P", 0);
        ShealthSync.Envelope hce = ShealthSync.parseEnvelope(hc.responseEnvelope);
        ok("base64(gzip) request body decoded; compressed response", hc.sync != null && hc.syncComplete && !hce.body.startsWith("{") && ShealthSync.decodeBody(hce.body).contains("\"SUCCESS\""));
        for (String act : new String[]{"CHECK_STATUS", "LOG_DATA"}) {
            ShealthSync.Handled ha = new ShealthSync().onWatchRequest(ShealthSync.parseEnvelope(req(q("{\"SYNC_REQUEST\":[{\"message_info\":[{\"action\":\"" + act + "\"}]}]}"))), "P", 0);
            JSONObject mi = syncPart(ShealthSync.decodeBody(ShealthSync.parseEnvelope(ha.responseEnvelope).body), "SYNC_RESPONSE", 1, "message_info");
            ok(act + " -> same action, SUCCESS, not complete, no follow-up", mi.getString("action").equals(act) && mi.getString("result").equals("SUCCESS") && !ha.syncComplete && ha.followUpRequest == null);
        }
        ShealthSync wr = new ShealthSync(); wr.watchSyncAddress = "wsa";
        ShealthSync.Handled hq = wr.onWatchRequest(ShealthSync.parseEnvelope(req(q("{\"SYNC_REQUEST\":[{\"message_info\":[{\"action\":\"REQUEST_DATA\"}]}]}"))), "SM-G990B", 1795000002000L);
        JSONObject fu = hq.followUpRequest == null ? null : new JSONObject(hq.followUpRequest);
        ok("REQUEST_DATA -> SUCCESS response + follow-up SYNC_DATA REQUEST (h.java:680-690)", !hq.syncComplete && fu != null && fu.getString("message").equals("REQUEST")
            && fu.getString("receiver").equals("wsa") && fu.getInt("sequence_num") >= 1
            && syncPart(ShealthSync.decodeBody(ShealthSync.parseEnvelope(hq.responseEnvelope).body), "SYNC_RESPONSE", 1, "message_info").getString("action").equals("REQUEST_DATA"));
        ok("follow-up = empty last chunk stamped now", fu != null && same(ShealthSync.decodeBody(fu.getString("body")), wr.emptySyncDataBody("SM-G990B", 1795000002000L)));
        ShealthSync.Handled hx = new ShealthSync().onWatchRequest(ShealthSync.parseEnvelope(req(q("not json at all"))), "P", 0);
        JSONObject mx = syncPart(ShealthSync.parseEnvelope(hx.responseEnvelope).body, "SYNC_RESPONSE", 1, "message_info");
        ok("unparseable body -> RESPONSE PARSING_ERROR (s.java:168-189), not complete", hx.sync == null && mx.getString("result").equals("PARSING_ERROR") && !hx.syncComplete && hx.followUpRequest == null);
        ShealthSync.Handled he = new ShealthSync().onWatchRequest(ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"sequence_num\":3}"), "P", 0);
        ok("missing body -> PARSING_ERROR, seq echoed", ShealthSync.parseEnvelope(he.responseEnvelope).seq == 3 && he.responseEnvelope.length() > 0
            && syncPart(ShealthSync.parseEnvelope(he.responseEnvelope).body, "SYNC_RESPONSE", 1, "message_info").getString("result").equals("PARSING_ERROR"));
        ShealthSync nb = new ShealthSync(); nb.wmBodyKey = false;
        ShealthSync.Handled hb = nb.onWatchRequest(ShealthSync.parseEnvelope(req(q("[{\"message_info\":[{\"action\":\"CHECK_STATUS\"}]}]"))), "P", 0);
        ok("wm_body_key false: bare-array request and response", hb.sync != null && ShealthSync.decodeBody(ShealthSync.parseEnvelope(hb.responseEnvelope).body).startsWith("["));

        // ================= records (section 4)
        System.out.println("records:");
        List<Rec> sr = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"s1\",\"start_time\":1795000000000,\"end_time\":1795000059999,\"time_offset\":-25200000,"
            + "\"count\":87,\"walk_step\":80,\"run_step\":7,\"distance\":61.5,\"calorie\":3.25,\"speed\":1.2}]}]}");
        Rec s1 = of(sr, Kind.STEPS).isEmpty() ? null : of(sr, Kind.STEPS).get(0);
        ok("steps: count per bin (4.2), id = datauuid", s1 != null && s1.value == 87 && s1.id.equals("s1"));
        ok("steps: epoch ms UTC interval as sent, ms offset (4.1)", s1 != null && s1.start == 1795000000000L && s1.end == 1795000059999L && s1.offsetMs == -25200000);
        ok("steps: distance in meters, id#d", of(sr, Kind.DISTANCE).size() == 1 && of(sr, Kind.DISTANCE).get(0).value == 61.5 && of(sr, Kind.DISTANCE).get(0).id.equals("s1#d"));
        ok("steps: calorie kcal -> active calories, id#c", of(sr, Kind.ACTIVE_CALORIES).size() == 1 && of(sr, Kind.ACTIVE_CALORIES).get(0).value == 3.25
            && of(sr, Kind.ACTIVE_CALORIES).get(0).id.equals("s1#c"));
        ok("steps: 3 records total", sr.size() == 3);
        List<Rec> z0 = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"z\",\"start_time\":1,\"end_time\":2,\"count\":0,\"distance\":0,\"calorie\":0},"
            + "{\"datauuid\":\"n\",\"start_time\":1,\"end_time\":2,\"count\":-5,\"distance\":-1,\"calorie\":-2}]}]}");
        ok("zero / negative count, distance, calorie -> no records", z0.isEmpty());
        List<Rec> nu = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"start_time\":1795000000000,\"end_time\":1795000059999,\"count\":3},{\"datauuid\":\"\",\"start_time\":1795000060000,\"count\":4}]}]}");
        ok("no / empty datauuid -> stable fallback id table:start", nu.size() == 2 && nu.get(0).id.equals(STEPS + ":1795000000000") && nu.get(1).id.equals(STEPS + ":1795000060000"));
        ok("missing end_time -> end = start", nu.size() == 2 && nu.get(1).end == 1795000060000L);
        List<Rec> inv = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"i\",\"start_time\":2000,\"end_time\":1000,\"count\":3}]}]}");
        ok("end before start -> clamped to start (no negative interval)", inv.size() == 1 && inv.get(0).start == 2000 && inv.get(0).end == 2000);
        List<Rec> ss = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"q\",\"start_time\":\"1795000000000\",\"end_time\":\"1795000059999\",\"count\":\"12\",\"distance\":\"8.5\"}]}]}");
        ok("numeric strings accepted (float/double as numeric string, 4.1)", of(ss, Kind.STEPS).size() == 1 && of(ss, Kind.STEPS).get(0).value == 12
            && of(ss, Kind.STEPS).get(0).start == 1795000000000L && of(ss, Kind.DISTANCE).get(0).value == 8.5);
        List<Rec> du = recs("{\"SYNC_REQUEST\":[{\"" + STEPS + "\":[{\"datauuid\":\"dup\",\"start_time\":1,\"count\":5},{\"datauuid\":\"dup\",\"start_time\":1,\"count\":5}]}]}");
        ok("duplicate rows keep the same id (upsert by datauuid collapses them)", du.size() == 2 && du.get(0).id.equals(du.get(1).id));

        List<Rec> hrr = recs("{\"SYNC_REQUEST\":[{\"" + HR + "\":[{\"datauuid\":\"h1\",\"start_time\":1795000000000,\"end_time\":1795000600000,\"time_offset\":3600000,\"heart_rate\":71.6,"
            + "\"binning_data\":" + q("[{\"heart_rate\":70,\"heart_rate_min\":65,\"heart_rate_max\":75,\"start_time\":1795000000000,\"end_time\":1795000059999},"
            + "{\"heart_rate\":0,\"start_time\":1795000060000},{\"heart_rate\":-3,\"start_time\":1795000120000},{\"heart_rate\":72.5},7]") + "}]}]}");
        Rec h1 = hrr.size() == 1 ? hrr.get(0) : null;
        ok("HR: one record, value bpm, ms offset", h1 != null && h1.kind == Kind.HEART_RATE && h1.id.equals("h1") && h1.value == 71.6 && h1.offsetMs == 3600000);
        ok("HR: plain-JSON binning_data -> samples; 0/negative/non-object bins skipped", h1 != null && h1.samples.size() == 2 && h1.samples.get(0)[0] == 1795000000000L && h1.samples.get(0)[1] == 70);
        ok("HR: bin without start_time -> row start; bpm rounded", h1 != null && h1.samples.size() == 2 && h1.samples.get(1)[0] == 1795000000000L && h1.samples.get(1)[1] == 73);
        List<Rec> hz = recs("{\"SYNC_REQUEST\":[{\"" + HR + "\":[{\"datauuid\":\"h2\",\"start_time\":10,\"heart_rate\":60,\"binning_data\":" + q(b64gz("[{\"heart_rate\":61,\"start_time\":11}]")) + "}]}]}");
        ok("HR: base64(gzip) blob (blob_compression, 4.1)", hz.size() == 1 && hz.get(0).samples.size() == 1 && hz.get(0).samples.get(0)[0] == 11 && hz.get(0).samples.get(0)[1] == 61);
        List<Rec> hi2 = recs("{\"SYNC_REQUEST\":[{\"" + HR + "\":[{\"datauuid\":\"h3\",\"start_time\":10,\"heart_rate\":60,\"binning_data\":[{\"heart_rate\":62,\"start_time\":12}]}]}]}");
        ok("HR: inline array binning_data", hi2.size() == 1 && hi2.get(0).samples.get(0)[1] == 62);
        List<Rec> hn = recs("{\"SYNC_REQUEST\":[{\"" + HR + "\":[{\"datauuid\":\"h4\",\"start_time\":10,\"heart_rate\":64.4,\"binning_data\":\"garbage\"},"
            + "{\"datauuid\":\"h5\",\"start_time\":10,\"heart_rate\":64,\"binning_data\":42}]}]}");
        ok("HR: unusable blob -> single sample (start_time, heart_rate) (4.3)", hn.size() == 2 && hn.get(0).samples.size() == 1 && hn.get(0).samples.get(0)[0] == 10
            && hn.get(0).samples.get(0)[1] == 64 && hn.get(1).samples.size() == 1);
        ok("HR: no heart_rate and no bins -> no record", recs("{\"SYNC_REQUEST\":[{\"" + HR + "\":[{\"datauuid\":\"h6\",\"start_time\":10}]}]}").isEmpty());

        List<Rec> sl = recs("{\"SYNC_REQUEST\":[{\"" + SLEEP + "\":[{\"datauuid\":\"z1\",\"start_time\":1794970000000,\"end_time\":1794995000000,\"time_offset\":7200000,\"sleep_score\":81,\"sleep_duration\":416}]},"
            + "{\"" + STAGE + "\":[{\"datauuid\":\"g1\",\"sleep_id\":\"z1\",\"start_time\":1794970000000,\"end_time\":1794971000000,\"stage\":40001},"
            + "{\"datauuid\":\"g2\",\"sleep_id\":\"z1\",\"start_time\":1794971000000,\"end_time\":1794972000000,\"stage\":40002},"
            + "{\"datauuid\":\"g3\",\"sleep_id\":\"z1\",\"start_time\":1794972000000,\"end_time\":1794973000000,\"stage\":40003},"
            + "{\"datauuid\":\"g4\",\"sleep_id\":\"z1\",\"start_time\":1794994000000,\"end_time\":1794996000000,\"stage\":40004}]}]}");
        Rec z1 = sl.size() == 1 ? sl.get(0) : null;
        ok("sleep: one session, id = datauuid, value = sleep_score", z1 != null && z1.kind == Kind.SLEEP && z1.id.equals("z1") && z1.value == 81 && z1.offsetMs == 7200000);
        ok("sleep: stages grouped by sleep_id with codes 40001..40004 ({start,end,stage})", z1 != null && z1.samples.size() == 4 && z1.samples.get(0)[2] == 40001
            && z1.samples.get(3)[2] == 40004 && z1.samples.get(1)[0] == 1794971000000L && z1.samples.get(1)[1] == 1794972000000L);
        ok("sleep: session widened to cover stages", z1 != null && z1.start == 1794970000000L && z1.end == 1794996000000L);
        List<Rec> orphan = recs("{\"SYNC_REQUEST\":[{\"" + STAGE + "\":[{\"datauuid\":\"g1\",\"sleep_id\":\"zz\",\"start_time\":100,\"end_time\":200,\"stage\":40002},"
            + "{\"datauuid\":\"g2\",\"sleep_id\":\"zz\",\"start_time\":50,\"end_time\":300,\"stage\":40003},{\"datauuid\":\"g3\",\"start_time\":1,\"end_time\":2,\"stage\":40001}]}]}");
        ok("stages without session row -> one session keyed by sleep_id spanning the stages", orphan.size() == 1 && orphan.get(0).id.equals("zz") && orphan.get(0).samples.size() == 2
            && orphan.get(0).start == 50 && orphan.get(0).end == 300);
        ok("stage without sleep_id dropped", orphan.size() == 1);

        List<Rec> ex = recs("{\"SYNC_REQUEST\":[{\"" + EXER + "\":[{\"datauuid\":\"e1\",\"start_time\":1794990000000,\"end_time\":1794991800000,\"time_offset\":0,\"duration\":1800000,"
            + "\"exercise_type\":1002,\"calorie\":210.5,\"distance\":4200}, {\"datauuid\":\"e2\",\"start_time\":1,\"end_time\":2,\"exercise_type\":13001}]}]}");
        List<Rec> exs = of(ex, Kind.EXERCISE);
        ok("exercise: session, type code, kcal (4.6)", exs.size() == 2 && exs.get(0).id.equals("e1") && exs.get(0).exerciseType == 1002 && exs.get(0).value == 210.5
            && exs.get(0).start == 1794990000000L && exs.get(0).end == 1794991800000L);
        ok("exercise: distance (m) -> DISTANCE id#d; none when absent", of(ex, Kind.DISTANCE).size() == 1 && of(ex, Kind.DISTANCE).get(0).id.equals("e1#d") && of(ex, Kind.DISTANCE).get(0).value == 4200);
        ok("exercise without calorie still a session (hiking 13001)", exs.size() == 2 && exs.get(1).exerciseType == 13001 && exs.get(1).value == 0);
        List<Rec> fl = recs("{\"SYNC_REQUEST\":[{\"" + FLOORS + "\":[{\"datauuid\":\"f1\",\"start_time\":1,\"end_time\":2,\"floor\":3.5},{\"datauuid\":\"f0\",\"start_time\":1,\"floor\":0}]}]}");
        List<Rec> ox = recs("{\"SYNC_REQUEST\":[{\"" + SPO2 + "\":[{\"datauuid\":\"o1\",\"start_time\":5,\"end_time\":5,\"spo2\":97.0},"
            + "{\"datauuid\":\"o0\",\"start_time\":5,\"spo2\":0},{\"datauuid\":\"o2\",\"start_time\":5,\"spo2\":101}]}]}");
        ok("oxygen: spo2 percent; 0 and over 100 dropped", ox.size() == 1 && ox.get(0).kind == Kind.OXYGEN && ox.get(0).value == 97.0 && ox.get(0).id.equals("o1"));
        ok("floors: floor value; zero dropped (4.7)", fl.size() == 1 && fl.get(0).kind == Kind.FLOORS && fl.get(0).value == 3.5 && fl.get(0).id.equals("f1"));
        List<Rec> sx = recs("{\"SYNC_REQUEST\":[{\"" + STRESS + "\":[{\"datauuid\":\"x1\",\"start_time\":1,\"end_time\":2,\"score\":42.5,\"min\":10,\"max\":60}]}]}");
        ok("stress: score (4.5)", sx.size() == 1 && sx.get(0).kind == Kind.STRESS && sx.get(0).value == 42.5);
        ok("unknown / other tables -> no records (kept raw)", recs("{\"SYNC_REQUEST\":[{\"com.samsung.shealth.tracker.pedometer_day_summary\":[{\"datauuid\":\"d\",\"step_count\":9000}]},"
            + "{\"com.samsung.health.weight\":[{\"datauuid\":\"w\",\"weight\":70}]}]}").isEmpty());
        ok("deleted_data produces no records", recs("{\"SYNC_REQUEST\":[{\"deleted_data\":[{\"data_type\":\"" + STEPS + "\",\"datauuid\":\"x\",\"count\":5}]}]}").isEmpty());
        ok("records(null) -> empty", ShealthSync.records(null).isEmpty());
        ok("Rec.toString", s1 != null && s1.toString().equals("STEPS s1 1795000000000..1795000059999 v=87.0 n=0"));

        // The body is an array of one-key objects in no fixed order (SHEALTH-SIDE.md, HEALTH-PROFILE.md):
        // stages listed before their session must still end up in one SLEEP record with the score.
        {
            List<ShealthSync.Rec> got = ShealthSync.records(ShealthSync.parseSyncBody("[{\"" + STAGE + "\":["
                + "{\"datauuid\":\"s1\",\"sleep_id\":\"z9\",\"start_time\":1000,\"end_time\":2000,\"stage\":40001},"
                + "{\"datauuid\":\"s2\",\"sleep_id\":\"z9\",\"start_time\":2000,\"end_time\":3000,\"stage\":40002}]},"
                + "{\"" + SLEEP + "\":[{\"datauuid\":\"z9\",\"start_time\":500,\"end_time\":5000,\"sleep_score\":81}]}]"));
            long sleeps = got.stream().filter(x -> x.kind == ShealthSync.Kind.SLEEP).count();
            ShealthSync.Rec z = got.stream().filter(x -> x.kind == ShealthSync.Kind.SLEEP).findFirst().orElse(null);
            ok("stages before their session: one SLEEP record with score and stages",
               sleeps == 1 && z != null && z.value == 81 && z.samples.size() == 2 && z.start == 500 && z.end == 5000);
        }
        // Samsung Health's manifest ranges (SHEALTH-SIDE.md): count 0..12000, distance 0..18000 m,
        // heart_rate 0..300, floor 0..10000. Rows outside them are not written.
        {
            List<ShealthSync.Rec> got = ShealthSync.records(ShealthSync.parseSyncBody("[{\"" + STEPS + "\":["
                + "{\"datauuid\":\"a\",\"start_time\":1,\"end_time\":2,\"count\":12000,\"distance\":18000},"
                + "{\"datauuid\":\"b\",\"start_time\":1,\"end_time\":2,\"count\":12001,\"distance\":18001},"
                + "{\"datauuid\":\"c\",\"start_time\":1,\"end_time\":2,\"count\":5000000000}]},"
                + "{\"" + HR + "\":[{\"datauuid\":\"h\",\"start_time\":1,\"end_time\":2,\"heart_rate\":301}]},"
                + "{\"" + FLOORS + "\":[{\"datauuid\":\"f\",\"start_time\":1,\"end_time\":2,\"floor\":10001}]}]"));
            Set<String> ids = new HashSet<>(); for (ShealthSync.Rec x : got) ids.add(x.kind + ":" + x.id);
            ok("range edges kept (count 12000, distance 18000)", ids.contains("STEPS:a") && ids.contains("DISTANCE:a#d"));
            ok("out of range dropped (count 12001, 5e9; distance 18001; heart rate 301; floor 10001)",
               ids.size() == 2);
        }
        // Message version 4.01 (older Tizen watches): the plugin renames REQUEST to
        // com.samsung.android.shealth.REMOTE_REQUEST and anything else to ..._REMOTE_RESPONSE (HEALTH-WIRE.md 1.3).
        {
            ShealthSync old = new ShealthSync(); old.onCapability("{\"device_type\":\"10050\",\"device_id\":\"x\",\"wearable_message\":{\"message_version\":4.01}}");
            JSONObject rq = new JSONObject(old.request("{}"));
            ok("v4.01: phone request named REMOTE_REQUEST", "com.samsung.android.shealth.REMOTE_REQUEST".equals(rq.optString("message")) && rq.optDouble("version") == 4.01);
            ShealthSync.Envelope in = ShealthSync.parseEnvelope("{\"message\":\"com.samsung.tizengear.shealth.REMOTE_REQUEST\",\"sender\":\"w\",\"receiver\":\"p\",\"version\":4.01,\"device\":\"10050\",\"sequence_num\":3,\"type\":\"DATA\",\"body\":\"{}\"}");
            JSONObject rsp = new JSONObject(old.response(in, "{}"));
            ok("v4.01: reply named REMOTE_RESPONSE, seq echoed", "com.samsung.android.shealth.REMOTE_RESPONSE".equals(rsp.optString("message")) && rsp.optInt("sequence_num") == 3);
            ShealthSync cur = new ShealthSync();
            ok("v5.x keeps REQUEST / RESPONSE", "REQUEST".equals(new JSONObject(cur.request("{}")).optString("message"))
                && "RESPONSE".equals(new JSONObject(cur.response(ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"version\":5.03,\"sequence_num\":1}"), "{}")).optString("message")));
        }
        // Envelope edge cases: "device":null falls back to our device type; sequence_num must be an int > 0.
        {
            ShealthSync es = new ShealthSync();
            ShealthSync.Envelope nd = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"version\":5.03,\"device\":null,\"sequence_num\":2}");
            ok("device null -> reply uses our device type, not \"null\"", nd.device == null && "10050".equals(new JSONObject(es.response(nd, "{}")).optString("device")));
            ok("sequence_num beyond int range -> 0, not wrapped", ShealthSync.parseEnvelope("{\"sequence_num\":3000000000}").seq == 0);
            ok("negative sequence_num -> 0", ShealthSync.parseEnvelope("{\"sequence_num\":-5}").seq == 0);
            ok("valid sequence_num kept", ShealthSync.parseEnvelope("{\"sequence_num\":2147483647}").seq == Integer.MAX_VALUE);
        }
        // Older watches (SHEALTH-SIDE / Samsung Health WearableDeviceCapability and sync/m.java).
        {
            ShealthSync o = new ShealthSync();
            o.onCapability("{\"device_type\":\"10035\",\"device_id\":\"x\",\"protocol_version\":4.21,\"protocol_feature\":{\"compression\":\"true\",\"long_term_sync\":\"true\"}}");
            ok("no wearable_message: message version = protocol_version, compression from protocol_feature",
               o.messageVersion == 4.21 && o.watchCompression && o.longTermSync && !o.phoneRequestsSupported());
            JSONObject rq = new JSONObject(o.request("{}"));
            ok("4.21 is not renamed (only exactly 4.01 is)", "REQUEST".equals(rq.optString("message")));
            ShealthSync.Envelope in = ShealthSync.parseEnvelope("{\"message\":\"REQUEST\",\"sender\":\"w\",\"receiver\":\"p\",\"version\":4.21,\"sequence_num\":4,\"body\":"
                + JSONObject.quote("[{\"" + STEPS + "\":[{\"datauuid\":\"a\",\"start_time\":1,\"end_time\":2,\"count\":10}]}]") + "}");
            ShealthSync.Handled ho = o.onWatchRequest(in, "Pixel", 1000);
            String ob = ShealthSync.decodeBody(new JSONObject(ho.responseEnvelope).getString("body"));
            ok("below 4.51: reply body is {\"SYNC_RESPONSE\":\"SUCCESS_REQUEST\"}, compressed, no follow-up",
               same(ob, "{\"SYNC_RESPONSE\":\"SUCCESS_REQUEST\"}") && !new JSONObject(ho.responseEnvelope).getString("body").startsWith("{")
               && ho.followUpRequest == null && ho.sync != null && !ho.refused);
            ShealthSync nolt = new ShealthSync(); nolt.onCapability("{\"device_type\":\"10035\",\"protocol_version\":4.21}");
            ok("below 4.51 without long_term_sync: refused, no reply", nolt.onWatchRequest(in, "Pixel", 1000).refused
               && nolt.onWatchRequest(in, "Pixel", 1000).responseEnvelope == null);
            ShealthSync s2 = new ShealthSync(); s2.onCapability("{\"device_type\":10032,\"device_id\":\"x\",\"wearable_message\":{\"message_version\":5.01},\"sync_address\":{\"common_sync\":\"other\"}}");
            ok("Gear S2 (10032): fixed receiver, sync_address ignored", "com.samsung.tizengear.app.shealth.wearable.syncmanager".equals(new JSONObject(s2.request("{}")).optString("receiver")));
            ShealthSync w3 = new ShealthSync(); w3.onCapability("{\"device_type\":\"10050\",\"protocol_version\":4.51,\"wearable_message\":{\"message_version\":5.03}}");
            ok("4.51 watch: phone requests still sent", w3.phoneRequestsSupported());
        }
        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

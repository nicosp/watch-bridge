import io.github.nicosp.watchbridge.services.HealthWireCodec;
import io.github.nicosp.watchbridge.services.HealthWireCodec.Kind;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

public class HealthWireTests {
    // Works with both desktop org.json and Android's built-in copy (no keySet() or similar() there).
    static java.util.Set<String> keysOf(JSONObject o) { java.util.Set<String> s = new java.util.TreeSet<>(); for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) s.add(i.next()); return s; }
    static boolean eq(Object a, Object b) {
        try {
            if (a instanceof JSONObject && b instanceof JSONObject) {
                JSONObject x = (JSONObject) a, y = (JSONObject) b;
                if (!keysOf(x).equals(keysOf(y))) return false;
                for (String k : keysOf(x)) if (!eq(x.get(k), y.get(k))) return false;
                return true;
            }
            if (a instanceof org.json.JSONArray && b instanceof org.json.JSONArray) {
                org.json.JSONArray x = (org.json.JSONArray) a, y = (org.json.JSONArray) b;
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
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static boolean throwsIo(byte[] p) { try { HealthWireCodec.decompress(p); return false; } catch (java.io.IOException e) { return true; } catch (Exception e) { return false; } }
    static byte[] cat(byte[] a, byte[] b) { byte[] r = Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, r, a.length, b.length); return r; }
    static byte[] gz(byte[] d) throws Exception { ByteArrayOutputStream o = new ByteArrayOutputStream(); try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(o)) { g.write(d); } return o.toByteArray(); }
    static Set<String> keys(JSONObject o) { return new TreeSet<>(keysOf(o)); }

    public static void main(String[] a) throws Exception {
        System.out.println("Health wire (plugin shealthproviders, HEALTH-WIRE.md):");
        // ---- constants (HEALTH-WIRE 1.2 table, 2.2, 2.5; WearableSAPDataConnection.java:29)
        ok("channel 999", HealthWireCodec.CHANNEL_ID == 999);
        ok("discriminator keys", HealthWireCodec.K_ENVELOPE.equals("message") && HealthWireCodec.K_LEGACY_RSP.equals("responseMessage")
            && HealthWireCodec.K_LEGACY_REQ.equals("requestMessage") && HealthWireCodec.K_CAPABILITY.equals("capability_type")
            && HealthWireCodec.K_CAPABILITY_OLD.equals("message_type") && HealthWireCodec.K_ACTION.equals("action_message_type"));
        ok("capability / action type strings", HealthWireCodec.REQ_CAPABILITY.equals("com.samsung.shealth.REQUEST_CAPABILITY")
            && HealthWireCodec.RSP_CAPABILITY.equals("com.samsung.shealth.RESPONSE_CAPABILITY")
            && HealthWireCodec.REQ_ACTION.equals("com.samsung.health.REQ_ACTION_MESSAGE")
            && HealthWireCodec.RES_ACTION.equals("com.samsung.health.RES_ACTION_MESSAGE") && HealthWireCodec.TILE.equals("tileViewer"));

        // ---- COMP framing (HEALTH-WIRE 1.1; SHEALTH-SIDE 3: Samsung writes "COMP" 01 00 0B "gzip")
        System.out.println("COMP framing:");
        byte[] json = u("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\",\"x\":\"Ελλάδα ✓\"}");
        byte[] cg = HealthWireCodec.compress(json, "gzip");
        ok("gzip header bytes = COMP 01 00 0B gzip (SHEALTH-SIDE:302)", Arrays.equals(Arrays.copyOf(cg, 11), new byte[]{'C','O','M','P',1,0,11,'g','z','i','p'}));
        ok("gzip payload starts with gzip magic at headerLen", (cg[11] & 0xFF) == 0x1F && (cg[12] & 0xFF) == 0x8B);
        ok("gzip round trip (UTF-8 kept)", Arrays.equals(HealthWireCodec.decompress(cg), json));
        byte[] cz = HealthWireCodec.compress(json, "zlib");
        ok("zlib header bytes = COMP 01 00 0B zlib", Arrays.equals(Arrays.copyOf(cz, 11), new byte[]{'C','O','M','P',1,0,11,'z','l','i','b'}));
        ok("zlib round trip", Arrays.equals(HealthWireCodec.decompress(cz), json));
        byte[] samsungHdr = new byte[]{'C','O','M','P',1,0,0x0B,'g','z','i','p'};
        ok("Samsung Health's own encoder output (00 0B, external gzip) decodes", Arrays.equals(HealthWireCodec.decompress(cat(samsungHdr, gz(json))), json));
        byte[] pluginHdr = new byte[]{'C','O','M','P',1,1,1,'g','z','i','p'};
        ok("plugin a*10+b reading: COMP 01 01 01 -> headerLen 11 (HEALTH-WIRE:132,136)", Arrays.equals(HealthWireCodec.decompress(cat(pluginHdr, gz(json))), json));
        ok("empty payload round trip", HealthWireCodec.decompress(HealthWireCodec.compress(new byte[0], "gzip")).length == 0);
        ok("not COMP -> null (plain JSON passes through)", HealthWireCodec.decompress(json) == null);
        ok("empty input -> null", HealthWireCodec.decompress(new byte[0]) == null);
        ok("\"COMP\" shorter than 7 bytes -> null", HealthWireCodec.decompress(u("COMP")) == null && HealthWireCodec.decompress(new byte[]{'C','O','M','P',1,0}) == null);
        ok("lowercase comp -> null", HealthWireCodec.decompress(cat(u("comp"), new byte[]{1,0,11})) == null);
        ok("header length < 7 -> IOException", throwsIo(new byte[]{'C','O','M','P',1,0,3,'g','z','i','p'}));
        ok("header length > payload -> IOException", throwsIo(new byte[]{'C','O','M','P',1,0,40,'g','z','i','p'}));
        ok("header length bytes 0xFF 0xFF -> IOException (no negative index)", throwsIo(new byte[]{'C','O','M','P',1,(byte)0xFF,(byte)0xFF,'g','z','i','p'}));
        ok("header only, 7 bytes, empty codec -> IOException", throwsIo(new byte[]{'C','O','M','P',1,0,7}));
        ok("unknown codec -> IOException", throwsIo(cat(new byte[]{'C','O','M','P',1,0,10,'l','z','4'}, gz(json))));
        ok("gzip codec with garbage stream -> IOException", throwsIo(cat(samsungHdr, u("not gzip at all"))));
        ok("truncated gzip stream -> IOException", throwsIo(Arrays.copyOf(cg, cg.length - 10)));
        ok("gzip header with no stream -> IOException", throwsIo(Arrays.copyOf(cg, 11)));
        byte[] badZ = Arrays.copyOf(cz, cz.length); badZ[11] = 0x00; badZ[12] = 0x00;
        ok("corrupt zlib stream -> IOException", throwsIo(badZ));
        ok("truncated zlib stream -> IOException (like gzip)", throwsIo(Arrays.copyOf(cz, cz.length - 4)));
        byte[] zeros = new byte[17 << 20];
        ok("gzip bomb > 16 MiB -> IOException, not OOM", throwsIo(HealthWireCodec.compress(zeros, "gzip")));
        ok("zlib bomb > 16 MiB -> IOException, not OOM", throwsIo(HealthWireCodec.compress(zeros, "zlib")));
        zeros = null;

        // ---- classify (SyncManager.parseIncomingMessage order, HEALTH-WIRE 1.2)
        System.out.println("classify:");
        ok("envelope", HealthWireCodec.classify("{\"message\":\"REQUEST\",\"sequence_num\":1}") == Kind.ENVELOPE);
        ok("legacy response (Gear_SHealth_Sync)", HealthWireCodec.classify("{\"responseMessage\":\"Gear_SHealth_Sync\"}") == Kind.LEGACY_RESPONSE);
        ok("legacy request (Gear_Sync_Cmd)", HealthWireCodec.classify("{\"requestMessage\":\"Gear_Sync_Cmd\"}") == Kind.LEGACY_REQUEST);
        ok("capability via capability_type", HealthWireCodec.classify("{\"capability_type\":\"com.samsung.shealth.REQUEST_CAPABILITY\"}") == Kind.CAPABILITY);
        ok("capability via message_type only", HealthWireCodec.classify("{\"message_type\":\"com.samsung.android.app.shealth.REQUEST_CAPABILITY\"}") == Kind.CAPABILITY);
        ok("action message", HealthWireCodec.classify("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\"}") == Kind.ACTION);
        ok("array -> SADeviceInfo (4.2)", HealthWireCodec.classify("[{\"device_info\":[{\"device\":\"x\"}]}]") == Kind.DEVICE_INFO);
        ok("array with leading whitespace", HealthWireCodec.classify("  \n[{}]") == Kind.DEVICE_INFO);
        ok("order: message beats responseMessage", HealthWireCodec.classify("{\"responseMessage\":\"r\",\"message\":\"REQUEST\"}") == Kind.ENVELOPE);
        ok("order: responseMessage beats requestMessage", HealthWireCodec.classify("{\"requestMessage\":\"q\",\"responseMessage\":\"r\"}") == Kind.LEGACY_RESPONSE);
        ok("order: requestMessage beats capability_type", HealthWireCodec.classify("{\"capability_type\":\"c\",\"requestMessage\":\"q\"}") == Kind.LEGACY_REQUEST);
        ok("order: capability beats action", HealthWireCodec.classify("{\"action_message_type\":\"a\",\"capability_type\":\"c\"}") == Kind.CAPABILITY);
        ok("JSON null discriminator ignored (Gson null)", HealthWireCodec.classify("{\"message\":null,\"capability_type\":\"c\"}") == Kind.CAPABILITY);
        ok("{} -> UNKNOWN", HealthWireCodec.classify("{}") == Kind.UNKNOWN);
        ok("empty string -> UNKNOWN", HealthWireCodec.classify("") == Kind.UNKNOWN);
        ok("non-JSON -> UNKNOWN", HealthWireCodec.classify("garbage") == Kind.UNKNOWN);
        ok("truncated object -> UNKNOWN", HealthWireCodec.classify("{\"message\":\"REQ") == Kind.UNKNOWN);
        ok("bare number / string -> UNKNOWN", HealthWireCodec.classify("123") == Kind.UNKNOWN && HealthWireCodec.classify("\"message\"") == Kind.UNKNOWN);
        ok("binary garbage decoded as UTF-8 -> UNKNOWN", HealthWireCodec.classify(s(new byte[]{1, 2, 3, (byte) 0xFF})) == Kind.UNKNOWN);

        // ---- plugin capability (HEALTH-WIRE 2.2, CapabilitySyncConnector:40-41,77-105)
        System.out.println("wearable_manager capability:");
        ok("manager request recognised", HealthWireCodec.isManagerCapabilityRequest("{\"capability_type\":\"com.samsung.shealth.REQUEST_CAPABILITY\",\"receiver\":\"wearable_manager\",\"sender\":\"wearable\"}"));
        ok("receiver shealth -> not ours", !HealthWireCodec.isManagerCapabilityRequest("{\"capability_type\":\"com.samsung.wearable.app.shealth.REQUEST_CAPABILITY\",\"receiver\":\"shealth\"}"));
        ok("no receiver -> not ours", !HealthWireCodec.isManagerCapabilityRequest("{\"capability_type\":\"com.samsung.shealth.REQUEST_CAPABILITY\"}"));
        ok("receiver but no capability_type -> not ours", !HealthWireCodec.isManagerCapabilityRequest("{\"receiver\":\"wearable_manager\",\"message_type\":\"x\"}"));
        ok("receiver match is exact (case)", !HealthWireCodec.isManagerCapabilityRequest("{\"capability_type\":\"c\",\"receiver\":\"Wearable_Manager\"}"));
        ok("non-JSON / empty -> false, no throw", !HealthWireCodec.isManagerCapabilityRequest("nope") && !HealthWireCodec.isManagerCapabilityRequest(""));
        String cap = HealthWireCodec.capabilityResponse(true, 6241031);
        JSONObject c = new JSONObject(cap);
        ok("capability response: exactly the @Since(1.2) keys", keys(c).equals(new TreeSet<>(Arrays.asList("capability_type", "gear_plugin_version", "health_version",
            "message_feature", "os", "receiver", "sender", "status"))));
        ok("capability response values (installed)", c.getString("capability_type").equals("com.samsung.shealth.RESPONSE_CAPABILITY") && c.getInt("gear_plugin_version") == 0
            && c.getInt("health_version") == 6241031 && c.getString("os").equals("android") && c.getString("receiver").equals("wearable")
            && c.getString("sender").equals("wearable_manager") && c.getString("status").equals("installed"));
        ok("message_feature is a JSON *string* with the three flags", c.get("message_feature") instanceof String
            && eq(new JSONObject(c.getString("message_feature")), new JSONObject("{\"notification\":true,\"storeLink\":true,\"tileViewer\":true}")));
        JSONObject cu = new JSONObject(HealthWireCodec.capabilityResponse(false, 6241031));
        ok("uninstalled -> status uninstalled, health_version -1", cu.getString("status").equals("uninstalled") && cu.getInt("health_version") == -1);
        ok("own response is not itself a manager request (no loop)", !HealthWireCodec.isManagerCapabilityRequest(cap) && HealthWireCodec.classify(cap) == Kind.CAPABILITY);

        // ---- tile viewer (HEALTH-WIRE 2.5, 4.3)
        System.out.println("tile viewer:");
        ok("tile request exact (SyncManager.java:298-306)", HealthWireCodec.tileRequest().equals("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\","
            + "\"action_message_feature\":\"tileViewer\",\"data\":{\"message_info\":{\"action\":\"REQUEST_DATA\",\"version\":1000}},\"timeStamp\":0}"));
        ok("tile result completed exact", HealthWireCodec.tileResult(true).equals("{\"action_message_type\":\"com.samsung.health.RES_ACTION_MESSAGE\","
            + "\"action_message_feature\":\"tileViewer\",\"action_message_result\":\"completed\",\"timeStamp\":0}"));
        ok("tile result bad_request exact", HealthWireCodec.tileResult(false).equals("{\"action_message_type\":\"com.samsung.health.RES_ACTION_MESSAGE\","
            + "\"action_message_feature\":\"tileViewer\",\"action_message_result\":\"bad_request\",\"timeStamp\":0}"));
        ok("tile messages classify as ACTION", HealthWireCodec.classify(HealthWireCodec.tileRequest()) == Kind.ACTION && HealthWireCodec.classify(HealthWireCodec.tileResult(true)) == Kind.ACTION);
        ok("REQ tileViewer from watch recognised", HealthWireCodec.isTileRequestFromWatch(HealthWireCodec.tileRequest()));
        ok("RES_ACTION ignored (ActionMessageConnector:35)", !HealthWireCodec.isTileRequestFromWatch(HealthWireCodec.tileResult(true)));
        ok("other feature ignored", !HealthWireCodec.isTileRequestFromWatch("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\",\"action_message_feature\":\"storeLink\"}"));
        ok("missing feature / non-JSON -> false", !HealthWireCodec.isTileRequestFromWatch("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\"}")
            && !HealthWireCodec.isTileRequestFromWatch("x") && !HealthWireCodec.isTileRequestFromWatch(""));

        String sum = "{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\",\"action_message_feature\":\"tileViewer\",\"action_message_result\":\"\",\"timeStamp\":1795000000000,"
            + "\"data\":{\"message_info\":{\"action\":\"RESPONSE_DATA\",\"version\":1000,\"result\":\"SUCCESS\"},\"summary_data\":[{"
            + "\"id\":\"sum-1\",\"time\":1795000000000,\"time_offset\":-18000000,"
            + "\"steps\":{\"steps\":12345,\"goal\":8000},\"floor\":{\"floors\":12,\"goal\":10},\"hrm_last_value\":58,\"sleep_duration\":5000000000,\"sum_calorie\":2100,"
            + "\"water\":{\"water_value\":3,\"goal\":8},\"caffeine\":{\"caffeine_value\":1,\"goal\":2},"
            + "\"units\":{\"distance_unit\":\"km\",\"height_unit\":\"cm\",\"weight_unit\":\"kg\",\"temperature_unit\":\"C\"},"
            + "\"exercise_results\":[{\"id\":\"ex-1\",\"start_time\":1794990000000,\"end_time\":1794991800000,\"time_offset\":-18000000,\"exercise_type\":1001,"
            + "\"calorie\":150.25,\"distance\":2500.5,\"count\":3100,\"duration\":1800000},"
            + "{\"id\":\"ex-2\",\"start_time\":1794995000000,\"end_time\":1794996000000,\"time_offset\":-18000000,\"exercise_type\":11007,\"calorie\":80,\"distance\":9000,\"count\":0,\"duration\":1000000}]},"
            + "{\"id\":\"ignored-second\",\"steps\":{\"steps\":1}}]}}";
        HealthWireCodec.Summary m = HealthWireCodec.parseSummary(sum);
        ok("summary parsed from summary_data[0]", m != null && m.steps == 12345);
        ok("summary: goal, floors, last HR, kcal", m != null && m.stepGoal == 8000 && m.floors == 12 && m.lastHeartRate == 58 && m.calories == 2100);
        ok("summary: time epoch ms, negative ms offset kept", m != null && m.timeMs == 1795000000000L && m.offsetMs == -18000000);
        ok("summary: sleep_duration is ms, long beyond int range kept", m != null && m.sleepMs == 5000000000L);
        ok("summary: distance_unit km", m != null && "km".equals(m.distanceUnit));
        ok("summary: two exercises, order kept", m != null && m.exercises.size() == 2 && "ex-1".equals(m.exercises.get(0).id) && "ex-2".equals(m.exercises.get(1).id));
        HealthWireCodec.Exercise x = m == null || m.exercises.isEmpty() ? null : m.exercises.get(0);
        ok("exercise fields (ms UTC, ms offset, type, kcal, distance, count, duration)", x != null && x.startMs == 1794990000000L && x.endMs == 1794991800000L
            && x.offsetMs == -18000000 && x.type == 1001 && x.calories == 150.25 && x.distance == 2500.5 && x.count == 3100 && x.durationMs == 1800000L);
        HealthWireCodec.Summary e = HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[{\"time\":1}]}}");
        ok("absent fields -> sentinels (-1), no units, no exercises", e != null && e.steps == -1 && e.floors == -1 && e.lastHeartRate == -1 && e.sleepMs == -1
            && e.calories == -1 && e.distanceUnit == null && e.exercises.isEmpty() && e.offsetMs == 0);
        HealthWireCodec.Summary w = HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[{\"steps\":\"many\",\"floor\":5,\"units\":[],\"hrm_last_value\":\"x\",\"exercise_results\":{}}]}}");
        ok("wrong-typed sub-objects -> treated as absent", w != null && w.steps == -1 && w.floors == -1 && w.distanceUnit == null && w.lastHeartRate == -1 && w.exercises.isEmpty());
        HealthWireCodec.Summary sn = HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[{\"steps\":{\"steps\":\"8421\",\"goal\":\"6000\"}}]}}");
        ok("numeric strings accepted (Gson Integer coercion)", sn != null && sn.steps == 8421 && sn.stepGoal == 6000);
        HealthWireCodec.Summary ni = HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[{\"exercise_results\":[{\"start_time\":1}]}]}}");
        ok("exercise without id -> id null", ni != null && ni.exercises.size() == 1 && ni.exercises.get(0).id == null);
        ok("phone's own tile request (no summary_data) -> null", HealthWireCodec.parseSummary(HealthWireCodec.tileRequest()) == null);
        ok("no data -> null", HealthWireCodec.parseSummary("{\"action_message_type\":\"x\"}") == null);
        ok("empty summary_data -> null", HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[]}}") == null);
        ok("summary_data not an array -> null", HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":{\"steps\":{\"steps\":1}}}}") == null);
        ok("summary_data[0] not an object -> null", HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[42]}}") == null);
        ok("data not an object -> null", HealthWireCodec.parseSummary("{\"data\":\"x\"}") == null);
        ok("non-JSON / empty -> null, no throw", HealthWireCodec.parseSummary("garbage") == null && HealthWireCodec.parseSummary("") == null);
        ok("COMP gzip -> classify -> parseSummary round trip", HealthWireCodec.parseSummary(s(HealthWireCodec.decompress(HealthWireCodec.compress(u(sum), "gzip")))).steps == 12345);

                // One malformed exercise entry is skipped; the day's summary survives.
        { HealthWireCodec.Summary sm = HealthWireCodec.parseSummary("{\"data\":{\"summary_data\":[{\"steps\":{\"steps\":5},\"exercise_results\":[null,{\"id\":\"e1\"}]}]}}");
          ok("bad exercise entry skipped, summary kept", sm != null && sm.steps == 5 && sm.exercises.size() == 1); }
System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

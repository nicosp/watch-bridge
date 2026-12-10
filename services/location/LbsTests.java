import io.github.nicosp.watchbridge.services.LbsCodec;
import java.nio.charset.StandardCharsets;
import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/** LbsCodec against services/location/LOCATION.md (expected bytes come from the spec, not the code). */
public class LbsTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    interface Body { void run() throws Exception; }
    static boolean noThrow(Body r) { try { r.run(); return true; } catch (Throwable t) { System.out.println("    threw " + t); return false; } }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { System.out.println("    bad JSON: " + s(b)); return new JSONObject(); } }
    static LbsCodec.Req req(String json) { return LbsCodec.parseReq(json); }
    static final String RSP = "{\"msgId\":\"lbs-tracking-location-rsp\",";

    public static void main(String[] a) throws Exception {
        System.out.println("Location constants (LOCATION.md 2):");
        ok("msgIds", LbsCodec.LOC_REQ.equals("lbs-tracking-location-req") && LbsCodec.LOC_RSP.equals("lbs-tracking-location-rsp")
            && LbsCodec.SETTING_CHECK_REQ.equals("lbs-location-setting-check-req") && LbsCodec.SETTING_CHECK_RSP.equals("lbs-location-setting-check-rsp")
            && LbsCodec.SWITCH_REQ.equals("lbs-switch-location-setting-req") && LbsCodec.SWITCH_RSP.equals("lbs-switch-location-setting-rsp")
            && LbsCodec.NTP_REQ.equals("lbs-ntp-time-req") && LbsCodec.NTP_RSP.equals("lbs-ntp-time-rsp"));
        ok("methods: 1 GPS, 2 WPS, 3 batching (Model:142-143,151)", LbsCodec.GPS == 1 && LbsCodec.WPS == 2 && LbsCodec.BATCH == 3);
        ok("cmds: 1 START, 2 STOP, 3 CHANGE_INTERVAL, 4 CHANGE_BATCHING (Model:136-139)", LbsCodec.START == 1 && LbsCodec.STOP == 2 && LbsCodec.CHANGE_INTERVAL == 3 && LbsCodec.CHANGE_BATCHING == 4);
        ok("status reasons: 2 disabled, 3 enabled, 4 no service (Model:155-159)", LbsCodec.R_DISABLED == 2 && LbsCodec.R_ENABLED == 3 && LbsCodec.R_NO_SERVICE == 4);
        ok("settings: 1 disabled, 2 enabled (Model:131-135)", LbsCodec.SETTING_DISABLED == 1 && LbsCodec.SETTING_ENABLED == 2);

        System.out.println("lbs-tracking-location-req (LOCATION.md 2.1, LocReq.fromJSON):");
        LbsCodec.Req r = req("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":1}");
        ok("GPS START, interval default 5, batching default 0", r != null && r.method == 1 && r.cmd == 1 && r.interval == 5 && r.batching == 0);
        r = req("{\"msgId\":\"lbs-tracking-location-req\",\"method\":2,\"cmd\":1,\"batchingInterval\":60}");
        ok("WPS START, interval default 20, batching 60", r != null && r.method == 2 && r.interval == 20 && r.batching == 60);
        r = req("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":3,\"interval\":30}");
        ok("CHANGE_INTERVAL with explicit interval", r != null && r.cmd == 3 && r.interval == 30);
        r = req("{\"msgId\":\"lbs-tracking-location-req\",\"method\":2,\"cmd\":4,\"batchingInterval\":0}");
        ok("CHANGE_BATCHING to 0 (disables batching)", r != null && r.cmd == 4 && r.batching == 0 && r.interval == 20);
        r = req("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":2}");
        ok("STOP", r != null && r.cmd == 2 && r.method == 1);
        r = req("{\"method\":1,\"cmd\":1,\"interval\":0}");
        ok("explicit interval 0 is kept (not replaced by the default)", r != null && r.interval == 0);
        r = req("{\"method\":3,\"cmd\":1}");
        ok("unknown method: no default interval (0), still parsed", r != null && r.method == 3 && r.interval == 0);
        r = req("{\"cmd\":1,\"interval\":10,\"method\":2,\"batchingInterval\":5,\"msgId\":\"lbs-tracking-location-req\"}");
        ok("key order irrelevant", r != null && r.method == 2 && r.cmd == 1 && r.interval == 10 && r.batching == 5);
        r = req("{\"method\":1,\"cmd\":1,\"extra\":[1,2,{\"x\":null}]}");
        ok("unknown keys ignored", r != null && r.interval == 5);

        System.out.println("lbs-tracking-location-req malformed input:");
        ok("missing method -> null (getInt throws in Samsung too)", req("{\"cmd\":1}") == null);
        ok("missing cmd -> null", req("{\"method\":1}") == null);
        ok("non-JSON -> null", req("lbs-tracking-location-req") == null);
        ok("empty -> null", req("") == null);
        ok("null -> null, no throw", noThrow(() -> { if (req(null) != null) throw new AssertionError("non-null"); }));
        ok("truncated -> null", req("{\"method\":1,\"cmd\":") == null);
        ok("top-level array -> null", req("[1,1]") == null);
        ok("method not a number -> null", req("{\"method\":\"gps\",\"cmd\":1}") == null && req("{\"method\":true,\"cmd\":1}") == null && req("{\"method\":null,\"cmd\":1}") == null);
        ok("interval not a number -> null", req("{\"method\":1,\"cmd\":1,\"interval\":\"fast\"}") == null);
        r = req("{\"method\":\"2\",\"cmd\":\"1\"}");
        ok("numeric strings coerced like org.json getInt", r != null && r.method == 2 && r.cmd == 1 && r.interval == 20);
        r = req("{\"method\":1,\"cmd\":1,\"interval\":2.9}");
        ok("fractional interval truncated", r != null && r.interval == 2);
        ok("huge interval: no throw", noThrow(() -> req("{\"method\":1,\"cmd\":1,\"interval\":99999999999999999999,\"batchingInterval\":1e300}")));
        r = req("{\"method\":1,\"cmd\":1,\"interval\":-5}");
        ok("negative interval passed through (clamping is the caller's job, LOCATION.md 6)", r != null && r.interval == -5);

        System.out.println("lbs-tracking-location-rsp single fix (LOCATION.md 2.2a):");
        ok("spec example, byte-exact", s(LbsCodec.fix(new LbsCodec.Fix(1, 1763800000000L, 52.37, 4.89, 12.0, 0.0, 0.0, 8.5))).equals(
            "{\"msgId\":\"lbs-tracking-location-rsp\",\"result\":1,\"reason\":0,\"method\":1,\"timestamp\":1763800000000,\"latitude\":52.37,\"longitude\":4.89,\"altitude\":12.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":8.5,\"v_accuracy\":-1.0}"));
        LbsCodec.Fix syd = new LbsCodec.Fix(2, 1795000000123L, -33.8688197, 151.2092955, -3.25, 1.5f, 359.9f, 1234.5f);
        JSONObject fj = j(LbsCodec.fix(syd));
        ok("WPS fix: 12 keys, southern/eastern coords, negative altitude", fj.length() == 12 && fj.getInt("method") == 2 && fj.getLong("timestamp") == 1795000000123L
            && fj.getDouble("latitude") == -33.8688197 && fj.getDouble("longitude") == 151.2092955 && fj.getDouble("altitude") == -3.25);
        ok("float getters widened, values preserved (speed/bearing/accuracy)", fj.getDouble("speed") == (double) 1.5f && fj.getDouble("bearing") == (double) 359.9f && fj.getDouble("h_accuracy") == (double) 1234.5f);
        ok("v_accuracy always -1, result 1, reason 0", fj.getDouble("v_accuracy") == -1.0 && fj.getInt("result") == 1 && fj.getInt("reason") == 0);
        ok("no provider string (method replaces it)", !fj.has("provider"));
        ok("key order as LocRsp.toJSON", s(LbsCodec.fix(syd)).matches("\\{\"msgId\":[^,]+,\"result\":1,\"reason\":0,\"method\":2,\"timestamp\":\\d+,\"latitude\":[^,]+,\"longitude\":[^,]+,\"altitude\":[^,]+,\"speed\":[^,]+,\"bearing\":[^,]+,\"h_accuracy\":[^,]+,\"v_accuracy\":-1.0\\}"));
        JSONObject ex = j(LbsCodec.fix(new LbsCodec.Fix(1, 0, 90, -180, 8848.86, 0, 0, 0)));
        ok("extreme coordinates 90/-180", ex.getDouble("latitude") == 90.0 && ex.getDouble("longitude") == -180.0 && ex.getDouble("altitude") == 8848.86);
        double tiny = 1e-7, prec = 52.123456789012345;
        JSONObject pj = j(LbsCodec.fix(new LbsCodec.Fix(1, 0, prec, tiny, 1e15, 1e20, -0.0, 3.0)));
        ok("full double precision kept; exponent forms still valid JSON", pj.getDouble("latitude") == prec && pj.getDouble("longitude") == tiny && pj.getDouble("altitude") == 1e15 && pj.getDouble("speed") == 1e20);
        ok("-0.0 bearing stays a valid number", pj.getDouble("bearing") == 0.0);
        JSONObject nj = j(LbsCodec.fix(new LbsCodec.Fix(1, 5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, Double.NaN, Double.NaN)));
        ok("NaN / Infinity never reach the wire (sent as 0.0, valid JSON)", nj.length() == 12 && nj.getDouble("latitude") == 0.0 && nj.getDouble("longitude") == 0.0 && nj.getDouble("altitude") == 0.0 && nj.getDouble("h_accuracy") == 0.0);
        ok("Long.MAX_VALUE timestamp kept", j(LbsCodec.fix(new LbsCodec.Fix(1, Long.MAX_VALUE, 0, 0, 0, 0, 0, 0))).getLong("timestamp") == Long.MAX_VALUE);

        System.out.println("Status rsp: no fix / disabled / no provider (LOCATION.md 2.2a'):");
        String zeros = "\"timestamp\":0,\"latitude\":0.0,\"longitude\":0.0,\"altitude\":0.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":0.0,\"v_accuracy\":-1.0}";
        ok("enabled notice: result 2 reason 3 (sent on connect/START)", s(LbsCodec.status(LbsCodec.GPS, LbsCodec.R_ENABLED)).equals(RSP + "\"result\":2,\"reason\":3,\"method\":1," + zeros));
        ok("disabled (provider off or user toggle off): reason 2", s(LbsCodec.status(LbsCodec.WPS, LbsCodec.R_DISABLED)).equals(RSP + "\"result\":2,\"reason\":2,\"method\":2," + zeros));
        ok("no provider: reason 4", s(LbsCodec.status(LbsCodec.GPS, LbsCodec.R_NO_SERVICE)).equals(RSP + "\"result\":2,\"reason\":4,\"method\":1," + zeros));
        JSONObject sj = j(LbsCodec.status(1, 2));
        ok("status has the same 12 keys as a fix", sj.length() == 12 && sj.toString().replaceAll(":[^,}]+", "").equals(fj.toString().replaceAll(":[^,}]+", "")));

        System.out.println("Batch rsp (LOCATION.md 2.2b):");
        ok("empty batch (first flush fires immediately) is valid", s(LbsCodec.batch(new ArrayList<>(), true)).equals(RSP + "\"result\":1,\"reason\":0,\"method\":3,\"locationInfo\":[]}"));
        ok("provider disabled: result 2 reason 2", s(LbsCodec.batch(new ArrayList<>(), false)).equals(RSP + "\"result\":2,\"reason\":2,\"method\":3,\"locationInfo\":[]}"));
        LbsCodec.Fix g1 = new LbsCodec.Fix(1, 1000, 52.37, 4.89, 12.0, 0.0, 0.0, 8.5);
        ok("one entry exact: per-entry method, no msgId/result/reason inside", s(LbsCodec.batch(Arrays.asList(g1), true)).equals(RSP + "\"result\":1,\"reason\":0,\"method\":3,\"locationInfo\":["
            + "{\"method\":1,\"timestamp\":1000,\"latitude\":52.37,\"longitude\":4.89,\"altitude\":12.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":8.5,\"v_accuracy\":-1.0}]}"));
        List<LbsCodec.Fix> mixed = Arrays.asList(g1, syd, new LbsCodec.Fix(1, 3000, Double.NaN, 1, 1, 1, 1, 1));
        JSONObject bj = j(LbsCodec.batch(mixed, true));
        JSONArray li = bj.getJSONArray("locationInfo");
        ok("mixed GPS/WPS batch round trip", bj.getInt("method") == 3 && li.length() == 3 && li.getJSONObject(0).getInt("method") == 1 && li.getJSONObject(1).getInt("method") == 2
            && li.getJSONObject(1).getDouble("latitude") == -33.8688197 && li.getJSONObject(1).getLong("timestamp") == 1795000000123L && li.getJSONObject(0).length() == 9);
        ok("NaN inside a batch still valid JSON", li.getJSONObject(2).getDouble("latitude") == 0.0);
        List<LbsCodec.Fix> lots = new ArrayList<>();
        for (int i = 0; i < 5000; i++) lots.add(new LbsCodec.Fix(1, i, i * 1e-3, -i * 1e-3, i, 0, 0, 5));
        JSONObject lj = j(LbsCodec.batch(lots, true));
        ok("5000-fix batch parses, order kept", lj.getJSONArray("locationInfo").length() == 5000 && lj.getJSONArray("locationInfo").getJSONObject(4999).getLong("timestamp") == 4999);

        System.out.println("Setting check / switch / NTP (LOCATION.md 2.3-2.5):");
        ok("setting-check spec example (gps on, wps off)", s(LbsCodec.settingCheck(true, false)).equals("{\"msgId\":\"lbs-location-setting-check-rsp\",\"gpsSettings\":2,\"wpsSettings\":1}"));
        ok("setting-check both off / both on", s(LbsCodec.settingCheck(false, false)).equals("{\"msgId\":\"lbs-location-setting-check-rsp\",\"gpsSettings\":1,\"wpsSettings\":1}")
            && s(LbsCodec.settingCheck(true, true)).equals("{\"msgId\":\"lbs-location-setting-check-rsp\",\"gpsSettings\":2,\"wpsSettings\":2}"));
        ok("switch: always NOTSUPPORTED (3)", s(LbsCodec.switchNotSupported()).equals("{\"msgId\":\"lbs-switch-location-setting-rsp\",\"result\":3}"));
        System.out.println("GPS assistance (gps-plus):");
        LbsCodec.GpsPlusReq g = LbsCodec.parseGpsPlus("{\"msgId\": \"lbs-gps-plus-req\", \"method\":2}");   // as a Galaxy Watch3 sends it
        ok("gps-plus req: method 2, default timeout 60", g != null && g.method == 2 && g.timeout == 60);
        ok("gps-plus req: timeout read", LbsCodec.parseGpsPlus("{\"msgId\":\"lbs-gps-plus-req\",\"method\":1,\"timeout\":30}").timeout == 30);
        ok("gps-plus req: no method -> null", LbsCodec.parseGpsPlus("{\"msgId\":\"lbs-gps-plus-req\"}") == null);
        ok("gps-plus urls: Broadcom v5 (Watch3 plugin)", LbsCodec.gpsPlusUrls(2).length == 2 && LbsCodec.gpsPlusUrls(2)[0].equals("https://gllto1.glpals.com/4day/v5/latest/lto2.dat"));
        boolean allHttps = true; for (int m = 1; m <= 3; m++) for (String u : LbsCodec.gpsPlusUrls(m)) allHttps &= u.startsWith("https://");
        ok("gps-plus urls: all HTTPS", allHttps);
        ok("gps-plus urls: Qualcomm 3, LSI 1, unknown null", LbsCodec.gpsPlusUrls(1).length == 3 && LbsCodec.gpsPlusUrls(3).length == 1 && LbsCodec.gpsPlusUrls(4) == null);
        ok("gps-plus rsp ok exact (Samsung's key order)", s(LbsCodec.gpsPlus(0, 2)).equals("{\"msgId\":\"lbs-gps-plus-rsp\",\"method\":2,\"reason\":0,\"result\":1}"));
        ok("gps-plus rsp no network: result 2 reason 2", s(LbsCodec.gpsPlus(2, 2)).equals("{\"msgId\":\"lbs-gps-plus-rsp\",\"method\":2,\"reason\":2,\"result\":2}"));
        ok("ntp success exact", s(LbsCodec.ntp(1795000000123L, 42)).equals("{\"msgId\":\"lbs-ntp-time-rsp\",\"result\":1,\"reason\":1,\"method\":1,\"ntptime\":1795000000123,\"uncertainty\":42}"));
        ok("ntp failure exact (result 2, ntptime/uncertainty -1)", s(LbsCodec.ntp(-1, 99)).equals("{\"msgId\":\"lbs-ntp-time-rsp\",\"result\":2,\"reason\":2,\"method\":1,\"ntptime\":-1,\"uncertainty\":-1}"));
        ok("ntp time 0 (epoch) is still a success", j(LbsCodec.ntp(0, 0)).getInt("result") == 1);
        ok("ntp any negative time -> failure", j(LbsCodec.ntp(Long.MIN_VALUE, 0)).getInt("result") == 2);
        ok("all outputs plain UTF-8 JSON without header", noThrow(() -> {
            for (byte[] b : new byte[][]{ LbsCodec.fix(g1), LbsCodec.status(1, 3), LbsCodec.batch(mixed, false), LbsCodec.settingCheck(true, true), LbsCodec.switchNotSupported(), LbsCodec.ntp(1, 1) }) {
                if (b[0] != '{') throw new AssertionError("header byte"); new JSONObject(s(b)); }
        }));

        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

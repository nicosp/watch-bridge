import io.github.nicosp.watchbridge.services.FmpCodec;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class FmpTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static String kindSafe(byte[] p) { try { return FmpCodec.kind(p); } catch (Exception e) { return "THREW " + e; } }

    public static void main(String[] a) {
        // Spec: FmpCodec javadoc (from SAFindMyPhoneProviderServiceImpl), FINDINGS.md:878-882,
        // SAP-REGISTRY.md:14 and SERVICES.md:123 (channel 103).
        System.out.println("Find my phone (/system/fmp):");
        ok("channel 103 (SAP-REGISTRY.md:14)", FmpCodec.CHANNEL_ID == 103);
        ok("msgId constants", FmpCodec.START_REQ.equals("fmp-startalert-req") && FmpCodec.START_RSP.equals("fmp-startalert-rsp")
            && FmpCodec.STOP_REQ.equals("fmp-stopalert-req") && FmpCodec.STOP_RSP.equals("fmp-stopalert-rsp")
            && FmpCodec.FOUND_REQ.equals("fmp-founddevice-req") && FmpCodec.FOUND_RSP.equals("fmp-founddevice-rsp")
            && FmpCodec.LEGAL_REQ.equals("fmp-showlegalagreement-req"));
        ok("result codes 0 ok / 1 fail", FmpCodec.RESULT_SUCCESS == 0 && FmpCodec.RESULT_FAIL == 1);

        // phone -> watch
        ok("startalert-rsp success exact", s(FmpCodec.startAlertResponse(FmpCodec.RESULT_SUCCESS, 0))
            .equals("{\"msgId\":\"fmp-startalert-rsp\",\"result\":0,\"reason\":0}"));
        ok("startalert-rsp fail exact", s(FmpCodec.startAlertResponse(FmpCodec.RESULT_FAIL, 2))
            .equals("{\"msgId\":\"fmp-startalert-rsp\",\"result\":1,\"reason\":2}"));
        JSONObject st = j(FmpCodec.startAlertResponse(1, 3));
        ok("startalert-rsp result/reason are ints (FINDINGS.md:880)", st != null && st.opt("result") instanceof Integer && st.opt("reason") instanceof Integer);
        JSONObject ext = j(FmpCodec.startAlertResponse(Integer.MIN_VALUE, Integer.MAX_VALUE));
        ok("startalert-rsp extreme ints valid JSON", ext != null && ext.optInt("result") == Integer.MIN_VALUE && ext.optInt("reason") == Integer.MAX_VALUE);
        ok("stopalert-rsp exact (strings \"success\",\"0\")", s(FmpCodec.stopAlertResponse())
            .equals("{\"msgId\":\"fmp-stopalert-rsp\",\"result\":\"success\",\"reason\":\"0\"}"));
        JSONObject sp = j(FmpCodec.stopAlertResponse());
        ok("stopalert-rsp result/reason are strings (FINDINGS.md:881)", sp != null && sp.opt("result") instanceof String && sp.opt("reason") instanceof String);
        ok("founddevice-req exact", s(FmpCodec.foundDeviceRequest()).equals("{\"msgId\":\"fmp-founddevice-req\"}"));

        // watch -> phone
        ok("kind: startalert-req with time", FmpCodec.START_REQ.equals(kindSafe(u("{\"msgId\":\"fmp-startalert-req\",\"time\":\"30\"}"))));
        ok("kind: startalert-req without time", FmpCodec.START_REQ.equals(kindSafe(u("{\"msgId\":\"fmp-startalert-req\"}"))));
        ok("kind: stopalert-req", FmpCodec.STOP_REQ.equals(kindSafe(u("{\"msgId\":\"fmp-stopalert-req\"}"))));
        ok("kind: founddevice-rsp", FmpCodec.FOUND_RSP.equals(kindSafe(u("{\"msgId\":\"fmp-founddevice-rsp\",\"result\":\"success\"}"))));
        ok("kind: showlegalagreement-req", FmpCodec.LEGAL_REQ.equals(kindSafe(u("{\"msgId\":\"fmp-showlegalagreement-req\"}"))));
        ok("kind: msgId last, other id in an earlier value -> msgId wins",
            FmpCodec.START_REQ.equals(kindSafe(u("{\"time\":\"fmp-stopalert-req\",\"msgId\":\"fmp-startalert-req\"}"))));
        ok("kind: whitespace after colon", FmpCodec.STOP_REQ.equals(kindSafe(u("{\"msgId\": \"fmp-stopalert-req\"}"))));
        ok("kind: no \"msgId\": key, raw text still matched", FmpCodec.STOP_REQ.equals(kindSafe(u("{\"msgId\" : \"fmp-stopalert-req\"}")))
            && FmpCodec.START_REQ.equals(kindSafe(u("fmp-startalert-req"))));
        ok("kind: phone->watch ids ignored", kindSafe(u("{\"msgId\":\"fmp-startalert-rsp\",\"result\":0,\"reason\":0}")) == null
            && kindSafe(u("{\"msgId\":\"fmp-stopalert-rsp\"}")) == null && kindSafe(u("{\"msgId\":\"fmp-founddevice-req\"}")) == null);
        ok("kind: unknown msgId -> null", kindSafe(u("{\"msgId\":\"fmp-unknown\"}")) == null);
        ok("kind: empty -> null", kindSafe(new byte[0]) == null);
        ok("kind: {} -> null", kindSafe(u("{}")) == null);
        ok("kind: truncated after msgId: -> null", kindSafe(u("{\"msgId\":")) == null);
        ok("kind: truncated mid-value still matched", FmpCodec.START_REQ.equals(kindSafe(u("{\"msgId\":\"fmp-startalert-req"))));
        ok("kind: invalid UTF-8 -> null, no throw", kindSafe(new byte[]{ (byte) 0xff, (byte) 0xfe, (byte) 0x80, 0 }) == null);
        ok("kind: msgId not a string -> null", kindSafe(u("{\"msgId\":5}")) == null);
        StringBuilder big = new StringBuilder("{\"time\":\"");
        for (int i = 0; i < 1 << 20; i++) big.append('9');
        ok("kind: 1 MiB payload", FmpCodec.START_REQ.equals(kindSafe(u(big.append("\",\"msgId\":\"fmp-startalert-req\"}").toString()))));

        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

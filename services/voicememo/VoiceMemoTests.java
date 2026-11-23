import io.github.nicosp.watchbridge.services.VoiceMemoCodec;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class VoiceMemoTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static String kindSafe(String p) { try { return VoiceMemoCodec.kind(p); } catch (Exception e) { return "THREW " + e; } }
    static Object parse(String p) { try { return VoiceMemoCodec.parseSize(p); } catch (Exception e) { return e; } }
    static VoiceMemoCodec.SizeReq req(String p) { Object o = parse(p); return o instanceof VoiceMemoCodec.SizeReq ? (VoiceMemoCodec.SizeReq) o : null; }
    static boolean threw(String p) { return parse(p) instanceof Exception; }

    public static void main(String[] a) {
        System.out.println("Voice memo (/system/voicememo, VOICEMEMO.md):");
        ok("control channel 2738 (VOICEMEMO.md:29)", VoiceMemoCodec.CHANNEL == 2738);
        ok("msgIds (JM:9-22, VOICEMEMO.md:43-57)", VoiceMemoCodec.AUTO_REQ.equals("voicememo-autotransfer-req")
            && VoiceMemoCodec.AUTO_RSP.equals("voicememo-autotransfer-rsp") && VoiceMemoCodec.TRANSFER_NOW.equals("voicememo-transfernow-req")
            && VoiceMemoCodec.CNT.equals("voicememo-autotransfer_cnt-rsp") && VoiceMemoCodec.OK.equals("voicememo-autotransfer_ok-req")
            && VoiceMemoCodec.SIZE_REQ.equals("voicememo-autotransfer_filesize-req") && VoiceMemoCodec.SIZE_RSP.equals("voicememo-autotransfer_filesize-rsp")
            && VoiceMemoCodec.NO_FILES.equals("voicememo-transfer_no_files-res") && VoiceMemoCodec.CANCEL.equals("voicememo-cancel_transfer-req")
            && VoiceMemoCodec.STOP.equals("voicememo-service-stop-req-rsp") && VoiceMemoCodec.EMERGENCY_REQ.equals("voicememo-emergency-req")
            && VoiceMemoCodec.EMERGENCY_RSP.equals("voicememo-emergency-rsp"));
        ok("transfer_state 0 always / 1 charging / 2 off (VOICEMEMO.md:46)", VoiceMemoCodec.ALWAYS == 0 && VoiceMemoCodec.WHILE_CHARGING == 1 && VoiceMemoCodec.OFF == 2);
        ok("LOW_STORAGE_SAFTY_THRESHOLD 31457280 (SM:19)", VoiceMemoCodec.SAFETY == 31457280L);

        // phone -> watch (VOICEMEMO.md:150-159)
        ok("autotransfer-rsp exact (VOICEMEMO.md:151)", s(VoiceMemoCodec.autoRsp(0)).equals("{\"msgId\":\"voicememo-autotransfer-rsp\",\"transfer_state\":0}"));
        JSONObject ar = j(VoiceMemoCodec.autoRsp(VoiceMemoCodec.OFF));
        ok("autotransfer-rsp transfer_state is int", ar != null && ar.opt("transfer_state") instanceof Integer && ar.optInt("transfer_state") == 2);
        ok("autotransfer_ok-req exact (VOICEMEMO.md:152)", s(VoiceMemoCodec.ok()).equals("{\"msgId\":\"voicememo-autotransfer_ok-req\"}"));
        ok("transfernow-req exact (VOICEMEMO.md:159)", s(VoiceMemoCodec.transferNow()).equals("{\"msgId\":\"voicememo-transfernow-req\"}"));
        ok("emergency-rsp exact (VOICEMEMO.md:154)", s(VoiceMemoCodec.emergencyRsp()).equals("{\"msgId\":\"voicememo-emergency-rsp\"}"));
        ok("filesize-rsp exact (VOICEMEMO.md:153)", s(VoiceMemoCodec.sizeRsp("Voice 001.m4a", 123456789L))
            .equals("{\"msgId\":\"voicememo-autotransfer_filesize-rsp\",\"transfer_filepath\":\"Voice 001.m4a\",\"transfer_rest_memory\":123456789}"));
        JSONObject neg = j(VoiceMemoCodec.sizeRsp("/opt/usr/media/Voice 002.m4a", -5L));
        ok("filesize-rsp negative rest = no room (VOICEMEMO.md:51)", neg != null && neg.optLong("transfer_rest_memory") == -5L);
        JSONObject big = j(VoiceMemoCodec.sizeRsp("x", Long.MAX_VALUE));
        ok("filesize-rsp rest is a long", big != null && big.optLong("transfer_rest_memory") == Long.MAX_VALUE);
        String odd = "dir\\sub/\"q\"\n\u00e9\u4e2d.m4a";
        JSONObject oj = j(VoiceMemoCodec.sizeRsp(odd, 0));
        ok("filesize-rsp path with quotes/backslash/newline/unicode round-trips", oj != null && odd.equals(oj.optString("transfer_filepath")));

        // rest = free - (size + 30 MiB) (VOICEMEMO.md:51)
        long MiB = 1024L * 1024L;
        ok("rest: 100 MiB free, 10 MiB file -> 60 MiB", VoiceMemoCodec.rest(100 * MiB, 10 * MiB) == 60 * MiB);
        ok("rest: exactly fits -> 0", VoiceMemoCodec.rest(40 * MiB, 10 * MiB) == 0);
        ok("rest: too little -> negative", VoiceMemoCodec.rest(35 * MiB, 10 * MiB) < 0);
        ok("rest: zero free, zero size -> -30 MiB", VoiceMemoCodec.rest(0, 0) == -30 * MiB);
        ok("rest: huge size from watch -> negative (no room)", VoiceMemoCodec.rest(64L * 1024 * MiB, Long.MAX_VALUE) < 0
            && VoiceMemoCodec.rest(64L * 1024 * MiB, Long.MAX_VALUE - 1) < 0);

        // watch -> phone dispatch, Samsung order PI:270-345
        ok("kind: autotransfer-req", VoiceMemoCodec.AUTO_REQ.equals(kindSafe("{\"msgId\":\"voicememo-autotransfer-req\"}")));
        ok("kind: autotransfer_cnt-rsp", VoiceMemoCodec.CNT.equals(kindSafe("{\"msgId\":\"voicememo-autotransfer_cnt-rsp\",\"transfer_cnt\":3}")));
        ok("kind: cancel_transfer-req", VoiceMemoCodec.CANCEL.equals(kindSafe("{\"msgId\":\"voicememo-cancel_transfer-req\"}")));
        ok("kind: filesize-req", VoiceMemoCodec.SIZE_REQ.equals(kindSafe("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":10,\"stt_data\":\"hi\"}")));
        ok("kind: transfer_no_files-res", VoiceMemoCodec.NO_FILES.equals(kindSafe("{\"msgId\":\"voicememo-transfer_no_files-res\",\"stored_cnt\":0}")));
        ok("kind: service-stop-req-rsp", VoiceMemoCodec.STOP.equals(kindSafe("{\"msgId\":\"voicememo-service-stop-req-rsp\"}")));
        ok("kind: emergency-req", VoiceMemoCodec.EMERGENCY_REQ.equals(kindSafe("{\"msgId\":\"voicememo-emergency-req\"}")));
        ok("kind: order cnt before cancel (PI:289 < PI:319)", VoiceMemoCodec.CNT.equals(kindSafe("{\"msgId\":\"voicememo-autotransfer_cnt-rsp\",\"x\":\"voicememo-cancel_transfer-req\"}")));
        ok("kind: order cancel before filesize (PI:319 < PI:323)", VoiceMemoCodec.CANCEL.equals(kindSafe("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"x\":\"voicememo-cancel_transfer-req\"}")));
        ok("kind: phone->watch ids ignored", kindSafe("{\"msgId\":\"voicememo-autotransfer-rsp\",\"transfer_state\":0}") == null
            && kindSafe("{\"msgId\":\"voicememo-autotransfer_ok-req\"}") == null && kindSafe("{\"msgId\":\"voicememo-emergency-rsp\"}") == null
            && kindSafe("{\"msgId\":\"voicememo-transfernow-req\"}") == null && kindSafe("{\"msgId\":\"voicememo-autotransfer_filesize-rsp\"}") == null);
        ok("kind: version-check-req (P->W) ignored", kindSafe("{\"msgId\":\"voicememo-version-check-req\"}") == null);
        ok("kind: empty -> null", kindSafe("") == null);
        ok("kind: non-JSON with id still matched (substring)", VoiceMemoCodec.EMERGENCY_REQ.equals(kindSafe("voicememo-emergency-req")));
        ok("kind: garbage -> null", kindSafe("\u0000\uFFFD not json {") == null);

        // TransferFileSizeReqMsg.fromJSON (VOICEMEMO.md:50, 60-63)
        VoiceMemoCodec.SizeReq r = req("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":\"/opt/usr/media/Voice 001.m4a\",\"transfer_filesize\":2048,\"stt_data\":\"hello world\"}");
        ok("parseSize full", r != null && "/opt/usr/media/Voice 001.m4a".equals(r.path) && r.size == 2048 && "hello world".equals(r.stt));
        r = req("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":7}");
        ok("parseSize: stt_data missing is fine (VOICEMEMO.md:62-63)", r != null && "a.m4a".equals(r.path) && r.size == 7 && r.stt == null);
        r = req("{\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":7,\"stt_data\":\"\"}");
        ok("parseSize: empty stt_data kept as \"\"", r != null && "".equals(r.stt));
        r = req("{\"transfer_filepath\":\"a.m4a\"}");
        ok("parseSize: size missing -> path kept, size 0 (Samsung catches, PI:362-367)", r != null && "a.m4a".equals(r.path) && r.size == 0);
        r = req("{\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":\"x\"}");
        ok("parseSize: size not a number -> path kept, size 0", r != null && "a.m4a".equals(r.path) && r.size == 0);
        r = req("{\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":\"1234\"}");
        ok("parseSize: numeric string size coerced", r != null && r.size == 1234);
        r = req("{\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":3000000000}");
        ok("parseSize: size > int range kept as long", r != null && r.size == 3000000000L);
        ok("parseSize: path missing -> null", !threw("{\"transfer_filesize\":7}") && req("{\"transfer_filesize\":7}") == null);
        ok("parseSize: empty -> null", !threw("") && req("") == null);
        ok("parseSize: {} -> null", !threw("{}") && req("{}") == null);
        ok("parseSize: non-JSON -> null", !threw("voicememo-autotransfer_filesize-req") && req("voicememo-autotransfer_filesize-req") == null);
        ok("parseSize: truncated -> null", !threw("{\"transfer_filepath\":\"a.m4") && req("{\"transfer_filepath\":\"a.m4") == null);
        ok("parseSize: JSON array -> null", !threw("[1,2]") && req("[1,2]") == null);
        ok("parseSize: null -> null, no throw", !threw(null) && req(null) == null);
        StringBuilder huge = new StringBuilder("{\"transfer_filepath\":\"a.m4a\",\"transfer_filesize\":1,\"stt_data\":\"");
        for (int i = 0; i < 1 << 20; i++) huge.append('w');
        r = req(huge.append("\"}").toString());
        ok("parseSize: 1 MiB stt_data", r != null && r.stt != null && r.stt.length() == 1 << 20);

        // round trip: watch filesize-req -> our filesize-rsp echoes transfer_filepath
        String path = "Voice \"7\" \u00e9.m4a";
        r = req("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":" + JSONObject.quote(path) + ",\"transfer_filesize\":" + (5 * MiB) + "}");
        JSONObject rsp = r == null ? null : j(VoiceMemoCodec.sizeRsp(r.path, VoiceMemoCodec.rest(100 * MiB, r.size)));
        ok("round trip: filesize-req -> filesize-rsp echoes path, rest 65 MiB", rsp != null && path.equals(rsp.optString("transfer_filepath"))
            && rsp.optLong("transfer_rest_memory") == 65 * MiB && VoiceMemoCodec.SIZE_RSP.equals(rsp.optString("msgId")));

        // basename (VOICEMEMO.md:92, 156)
        ok("basename: unix path", "Voice 001.m4a".equals(VoiceMemoCodec.basename("/opt/usr/media/Recordings/Voice 001.m4a")));
        ok("basename: bare name", "Voice 001.m4a".equals(VoiceMemoCodec.basename("Voice 001.m4a")));
        ok("basename: backslash path", "x.amr".equals(VoiceMemoCodec.basename("C:\\a\\x.amr")));
        ok("basename: trailing slash -> \"\"", "".equals(VoiceMemoCodec.basename("/a/b/")));
        ok("basename: null -> null", VoiceMemoCodec.basename(null) == null);
        ok("basename: no traversal left", "..".equals(VoiceMemoCodec.basename("/a/../..")) && "evil".equals(VoiceMemoCodec.basename("../../evil")));

        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

import io.github.nicosp.watchbridge.services.HmJsonCodec;
import java.nio.charset.StandardCharsets;

/** Unit tests for the host-manager JSON envelope codec (VERIFIED parts:
 *  msgId carriage + peek). Field schemas are TODO(capture), not asserted. */
public class HmJsonTests {
    static int pass=0, fail=0;
    static void ok(String n, boolean c){ if(c){pass++;System.out.println("  PASS "+n);} else {fail++;System.out.println("  FAIL "+n);} }

    public static void main(String[] a){
        System.out.println("Host-manager JSON envelope:");
        byte[] p = HmJsonCodec.encodeRaw("{\"msgId\":\"mgr_wearable_status_req\"}");
        ok("peekMsgId finds msgId", "mgr_wearable_status_req".equals(HmJsonCodec.peekMsgId(p)));
        ok("body round-trips", HmJsonCodec.body(p).contains("mgr_wearable_status_req"));

        // peek is tolerant of extra fields / whitespace / ordering
        byte[] p2 = "{ \"battery\": 87 , \"msgId\" : \"mgr_battery_status_res\" }".getBytes(StandardCharsets.UTF_8);
        ok("peek tolerant of leading fields+spaces",
           "mgr_battery_status_res".equals(HmJsonCodec.peekMsgId(p2)));

        byte[] p3 = "{\"foo\":1}".getBytes(StandardCharsets.UTF_8);
        ok("peek returns null when absent", HmJsonCodec.peekMsgId(p3) == null);

        // utf-8 field values preserved
        byte[] p4 = "{\"msgId\":\"mgr_find_my_phone_req\",\"label\":\"café\"}".getBytes(StandardCharsets.UTF_8);
        ok("peek with utf-8 body", "mgr_find_my_phone_req".equals(HmJsonCodec.peekMsgId(p4)));
        ok("utf-8 body intact", HmJsonCodec.body(p4).contains("café"));

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail==0?0:1);
    }
}

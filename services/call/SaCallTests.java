import io.github.nicosp.watchbridge.services.SaCallCodec;
import java.nio.charset.StandardCharsets;

public class SaCallTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    public static void main(String[] a) {
        System.out.println("Call handler (plugin sacallhandler):");
        ok("channel 104", SaCallCodec.CHANNEL_ID == 104);
        ok("ringing state-change exact", new String(SaCallCodec.callStateChange(SaCallCodec.STATE_RINGING, "+301234", true), StandardCharsets.UTF_8)
            .equals("{\"identifier\":\"identifier_call_state_change\",\"call_state_change\":\"ringing\",\"call_state_change_number\":\"+301234\",\"acceptable\":true}"));
        ok("idle with no number omits the key (Samsung put(null))", !new String(SaCallCodec.callStateChange(SaCallCodec.STATE_IDLE, null, false), StandardCharsets.UTF_8).contains("number"));
        ok("state strings", SaCallCodec.STATE_WAITING.equals("waiting") && SaCallCodec.STATE_OFFHOOK.equals("offhook") && SaCallCodec.STATE_IDLE.equals("idle"));
        ok("answer command strings", SaCallCodec.CMD_ANSWER.equals("answer_call") && SaCallCodec.CMD_ANSWER_AS_VOICE.equals("answer_as_voice_call"));
        ok("kind: reject", SaCallCodec.kind(u("{\"identifier\":\"identifier_reject_call\",\"reject_call_number\":\"1\"}")).equals(SaCallCodec.ID_REJECT_CALL));
        ok("kind: control", SaCallCodec.kind(u("{\"identifier\":\"identifier_call_control_command\",\"call_control_command\":\"answer_call\"}")).equals(SaCallCodec.ID_CALL_CONTROL_COMMAND));
        ok("kind: request call", SaCallCodec.kind(u("{\"identifier\":\"identifier_request_call\",\"request_call_number\":\"5\"}")).equals(SaCallCodec.ID_REQUEST_CALL));
        ok("kind: general command", SaCallCodec.kind(u("{\"identifier\":\"general_command_id\",\"general_command\":\"SILENCE_RINGER\",\"general_command_extra\":\"\"}")).equals(SaCallCodec.ID_GENERAL_COMMAND));
        ok("identifierOf none -> null", SaCallCodec.identifierOf(u("{\"x\":1}")) == null);
        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}

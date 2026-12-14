// SPDX-License-Identifier: GPL-3.0-or-later
// Tests for Redactor: the log rules match capture/redact-diagnostics.py, and JSON keeps
// only its structure.

import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.Redactor;

public class RedactorTests extends Checks {

    @Test public void run() {
        System.out.println("Logs (as capture/redact-diagnostics.py):");
        ok("MAC keeps the vendor half", Redactor.redactLine("watch 34:14:5F:AB:CD:EF connected").equals("watch 34:14:5F:xx:xx:xx connected"));
        ok("MAC after a word character or a colon masked too",
            Redactor.redactLine("id SAMSUNG_ACCESSARY__34:14:5F:AB:CD:EF, watch:34:14:5F:AB:CD:EF")
                .equals("id SAMSUNG_ACCESSARY__34:14:5F:xx:xx:xx, watch:34:14:5F:xx:xx:xx"));
        ok("Android's masked MAC loses its last bytes", Redactor.redactLine("close() this: XX:XX:XX:XX:CD:EF, channel: 1")
            .equals("close() this: XX:XX:XX:XX:xx:xx, channel: 1"));
        ok("WSM identities on connecting masked",
            Redactor.redactLine("I WatchSvc: WSM identities: remote=SAMSUNG_ACCESSARY__34:14:5F:AB:CD:EF local=0f1e2d3c-1111-2222-3333-444455556666 (open-source WSM)")
                .equals("I WatchSvc: WSM identities: remote=<id> local=<id> (open-source WSM)"));
        ok("addresses in the feature exchange masked, other answers kept",
            Redactor.redactLine("I WatchSvc: feature exchange: watch sent [2/1/2 04, 1/5/2 626c7565, 2/6/2 00, 6/2/2 30323a30303a30303a30303a30303a3031, 2/7/2 2d36]")
                .equals("I WatchSvc: feature exchange: watch sent [2/1/2 04, 1/5/2 626c7565, 2/6/2 00, 6/2/2 <address>, 2/7/2 2d36]"));
        ok("e-mail masked", Redactor.redactLine("account ann.smith+x@example.co.uk").equals("account <email>"));
        ok("phone numbers masked, short numbers kept", Redactor.redactLine("SMS to +30 694 123 4567, retry 3 of 12345")
            .equals("SMS to <number>, retry 3 of 12345"));
        ok("IPv4 masked except loopback", Redactor.redactLine("proxy 192.168.1.20 via 127.0.0.1").equals("proxy <ip> via 127.0.0.1"));
        ok("WSM identity fingerprint masked", Redactor.redactLine("c.identity.1a2b3c4d s.identity.ffeeddcc").equals("c.identity.<id> s.identity.<id>"));
        ok("logcat columns kept (date, time, pid, tid are not phone numbers)",
            Redactor.redactLine("11-23 18:34:53.891  4322  4341 I SAP     : to +306941234567")
                .equals("11-23 18:34:53.891  4322  4341 I SAP     : to <number>"));
        ok("JSON text values in a log line masked, protocol identifiers kept",
            Redactor.redactLine("I WatchActions: watch calendar edit: {\"msgId\":\"calendar-gearchange-req\",\"count\":1,\"list\":[{\"SUMMARY\":\"Dentist\",\"ALLDAY\":\"0\"}]}")
                .equals("I WatchActions: watch calendar edit: {\"msgId\":\"calendar-gearchange-req\",\"count\":1,\"list\":[{\"SUMMARY\":\"<text 7>\",\"ALLDAY\":\"<text 1>\"}]}"));
        ok("JSON text cut short at the end of the line masked, escapes counted",
            Redactor.redactLine("music {\"msgId\":\"music-mediachanged-req\",\"title\":\"A \\\"B\\\" C…")
                .equals("music {\"msgId\":\"music-mediachanged-req\",\"title\":\"<text 10>"));
        ok("JSON text values in lists masked too",
            Redactor.redactLine("x {\"msgId\":\"mgr_text_template_update_req\",\"quick_response\":[\"On my way\",\"Call you later\"]}")
                .equals("x {\"msgId\":\"mgr_text_template_update_req\",\"quick_response\":[\"<text 9>\",\"<text 14>\"]}"));
        ok("quotes on a line without JSON kept", Redactor.redactLine("open \"settings\" failed").equals("open \"settings\" failed"));
        ok("text: every line", Redactor.redactText("a 34:14:5F:00:11:22\nb x@y.org").equals("a 34:14:5F:xx:xx:xx\nb <email>"));

        System.out.println("Watch messages (structure only):");
        String hm = Redactor.maskJson("{\"msgId\":\"mgr_watch_info_res\",\"deviceid\":\"34:14:5F:00:11:22\",\"model_name\":\"SM-R840\",\"sync_required\":0,\"is_initialed_watch\":false}");
        ok("msgId kept, other strings and numbers masked, booleans kept", hm != null && hm.contains("\"msgId\":\"mgr_watch_info_res\"")
            && hm.contains("\"deviceid\":\"<text 17>\"") && hm.contains("\"model_name\":\"<text 7>\"") && hm.contains("\"sync_required\":\"<number>\"")
            && hm.contains("\"is_initialed_watch\":false"));
        String sms = Redactor.maskJson("{\"action\":\"send_message\",\"recipients\":\"+306941234567\",\"body\":\"Running late, sorry Ann\"}");
        ok("SMS: action kept, number and text gone", sms.contains("\"action\":\"send_message\"") && !sms.contains("6941234567") && !sms.contains("Ann")
            && sms.contains("\"body\":\"<text 23>\""));
        ok("a protocol key whose value isn't an identifier is masked", Redactor.maskJson("{\"type\":\"Ann Smith's phone\"}").contains("\"type\":\"<text 17>\""));
        ok("protocol numbers kept (version, result)", Redactor.maskJson("{\"version\":5.03,\"result\":0,\"count\":123}").matches(".*\"version\":5\\.03.*")
            && Redactor.maskJson("{\"result\":0}").contains("\"result\":0") && Redactor.maskJson("{\"count\":123}").contains("\"count\":\"<number>\""));
        String nested = Redactor.maskJson("{\"message\":\"REQUEST\",\"body\":\"{\\\"SYNC_REQUEST\\\":[{\\\"device\\\":\\\"SM-R840\\\"}]}\"}");
        ok("JSON inside a string is masked too", nested.contains("\"message\":\"REQUEST\"") && nested.contains("SYNC_REQUEST") && !nested.contains("SM-R840"));
        String arr = Redactor.maskJson("[1,2,3,4,5,6,7,8]");
        ok("long arrays: first 5, then a count", arr.contains("\"<3 more>\"") && !arr.contains("8"));
        ok("not JSON -> null", Redactor.maskJson("hello there") == null && Redactor.maskJson("{broken") == null);
        ok("null and empty values", Redactor.maskJson("{\"a\":null,\"b\":\"\"}").contains("\"a\":null") && Redactor.maskJson("{\"b\":\"\"}").contains("\"b\":\"<text 0>\""));

    }
}

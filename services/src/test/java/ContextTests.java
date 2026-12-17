// SPDX-License-Identifier: GPL-3.0-or-later
import io.github.nicosp.watchbridge.services.ContextCodec;
import io.github.nicosp.watchbridge.services.ContextCodec.Kind;
import io.github.nicosp.watchbridge.services.ContextCodec.Request;
import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import java.nio.charset.StandardCharsets;

/** /system/context (docs/services/context/CONTEXT.md). ok() records a named check; all failures are listed at the end. */
public class ContextTests extends Checks {
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static String target(String json) { return ContextCodec.target(ContextCodec.parse(u(json))).toString(); }
    static String launch(String name, String type) {
        return "{\"msgId\":\"context-launchapplication-req\",\"name\":\"" + name + "\"" + (type != null ? ",\"type\":\"" + type + "\"" : "") + ",\"extraData\":[]}";
    }

    @Test public void run() {
        // replies, byte for byte as SAContextModel.ResponseMessage.toJSON
        ok("success reply", s(ContextCodec.response(ContextCodec.LAUNCH_RSP, ContextCodec.SUCCESS))
            .equals("{\"msgId\":\"context-launchapplication-rsp\",\"result\":\"success\",\"reason\":\"none\"}"));
        ok("failure reply carries the reason", s(ContextCodec.response(ContextCodec.WEB_RSP, ContextCodec.ERROR_NO_MATCHING))
            .equals("{\"msgId\":\"context-websearch-rsp\",\"result\":\"failure\",\"reason\":\"error-no-matching\"}"));
        ok("reply ids", ContextCodec.replyId(ContextCodec.LAUNCH_REQ).equals(ContextCodec.LAUNCH_RSP)
            && ContextCodec.replyId(ContextCodec.MOTION_REQ).equals("context_registermotion-rsp")
            && ContextCodec.replyId(ContextCodec.UNMOTION_REQ).equals("context_unregistermotion-rsp")
            && ContextCodec.replyId("context-registerevent-req").equals("unknown"));

        // parsing, as the Watch3's wnoti-service2 builds its requests
        Request r = ContextCodec.parse(u("{\"msgId\":\"CONTEXT-LaunchApplication-REQ\",\"name\":\"calendar\",\"type\":\"detail_view_event\",\"extraData\":[{\"item-id\":1234}]}"));
        ok("msgId lower-cased, type '_' -> '-'", r.msgId.equals(ContextCodec.LAUNCH_REQ) && r.type.equals("detail-view-event"));
        ok("item-id read", r.itemId == 1234);
        ok("item-id as a string", ContextCodec.parse(u("{\"msgId\":\"x\",\"extraData\":[{\"item-id\":\"77\"}]}")).itemId == 77);
        ok("broken JSON flagged", ContextCodec.parse(u("{\"msgId\":")).badJson);
        ok("non-numeric item-id flagged", ContextCodec.parse(u("{\"msgId\":\"x\",\"extraData\":[{\"item-id\":\"abc\"}]}")).badJson);
        ok("no msgId -> unknown", ContextCodec.parse(u("{}")).msgId.equals("unknown"));

        // targets
        ok("call log", target(launch("phone", "history")).equals("CALL_LOG"));
        ok("favorite contacts", target(launch("contacts", "favorites")).equals("CONTACTS"));
        ok("one contact", target("{\"msgId\":\"context-launchapplication-req\",\"name\":\"contacts\",\"type\":\"detail-view\",\"extraData\":[{\"item-id\":5}]}").equals("CONTACT 5"));
        ok("calendar event", target("{\"msgId\":\"context-launchapplication-req\",\"name\":\"calendar\",\"type\":\"detail-view-event\",\"extraData\":[{\"item-id\":9}]}").equals("CALENDAR_EVENT 9"));
        ok("calendar task -> the calendar", target("{\"msgId\":\"context-launchapplication-req\",\"name\":\"calendar\",\"type\":\"detail-view-task\",\"extraData\":[{\"item-id\":9}]}").equals("CALENDAR"));
        ok("event without an id -> the calendar", target(launch("calendar", "detail-view-event")).equals("CALENDAR"));
        ok("messages", target(launch("sms", "detail-view")).equals("MESSAGES") && target(launch("mms", "detail-view")).equals("MESSAGES"));
        ok("e-mail, also by Samsung's package", target(launch("email", "detail-view")).equals("EMAIL") && target(launch("com.samsung.android.email.provider", null)).equals("EMAIL"));
        ok("an app by package", target(launch("org.example.app", null)).equals("APP org.example.app"));
        ok("Samsung-only apps -> none", target(launch("wallet", "detail-view")).equals("NONE") && target(launch("accuweather", "detail-view")).equals("NONE"));
        ok("'more notifications' id -> none", target(launch("more.notification.ID.3", null)).equals("NONE"));
        ok("a package with a type -> none", target(launch("org.example.app", "detail-view")).equals("NONE"));
        ok("not a package name -> none", target(launch("not a package", null)).equals("NONE") && target(launch("single", null)).equals("NONE"));
        ok("no name -> none", target("{\"msgId\":\"context-launchapplication-req\"}").equals("NONE"));
        ok("web page gets http://", target("{\"msgId\":\"context-websearch-req\",\"url\":\"example.org/a\"}").equals("WEB http://example.org/a"));
        ok("https kept", target("{\"msgId\":\"context-websearch-req\",\"url\":\"https://example.org\"}").equals("WEB https://example.org"));
        ok("an address -> new mail", target("{\"msgId\":\"context-websearch-req\",\"url\":\"ann@example.org\"}").equals("MAIL_TO ann@example.org"));
        ok("other schemes refused", target("{\"msgId\":\"context-websearch-req\",\"url\":\"intent://x#Intent;end\"}").equals("NONE")
            && target("{\"msgId\":\"context-websearch-req\",\"url\":\"file:///sdcard/x\"}").equals("NONE"));
        ok("empty url -> none", target("{\"msgId\":\"context-websearch-req\",\"url\":\" \"}").equals("NONE"));
        Request m = ContextCodec.parse(u("{\"msgId\":\"context-registermotion-req\",\"timeout\":30,\"eventFilter\":[\"motion-smart-relay\"]}"));
        ok("motion request: timeout and events", m.timeout == 30 && m.events.size() == 1 && m.events.get(0).equals(ContextCodec.SMART_RELAY));
        ok("timeout as a string", ContextCodec.parse(u("{\"msgId\":\"x\",\"timeout\":\"30\"}")).timeout == 30);
        ok("motion event bytes", s(ContextCodec.motionEvent()).equals("{\"msgId\":\"context-motionevent-ind\",\"event\":\"motion-smart-relay\"}"));
        ok("motion request has no target", target("{\"msgId\":\"context-registermotion-req\"}").equals("NONE"));
    }
}

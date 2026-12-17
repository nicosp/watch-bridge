import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.MessagesCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;

/** MessagesCodec against docs/services/messages/MESSAGES.md (§1 framing, §2.1 dispatch, §2.2 replies, §3.3 send). */
public class MessagesTests extends Checks {
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static boolean noThrow(Runnable r) { try { r.run(); return true; } catch (Throwable t) { System.out.println("    threw " + t); return false; } }
    /** JSON string literal built independently of the codec (org.json's own quoting). */
    static String q(String v) { return JSONObject.quote(v); }
    static String send(String recipients, String body) { return "{\"action\":\"send_message\",\"recipients\":" + q(recipients) + ",\"body\":" + q(body) + ",\"msgid\":1,\"sendId\":2}"; }
    static MessagesCodec.Send ps(String recipients, String body) { return MessagesCodec.parseSend(send(recipients, body)); }
    static boolean bodyIntact(String body) { MessagesCodec.Send m = ps("+15551234", body); return m != null && body.equals(m.body); }
    static String act(String a) { return "{\"action\":" + q(a) + "}"; }

    @Test public void run() throws Exception {
        System.out.println("Constants (§2.1, §2.2):");
        ok("action strings", MessagesCodec.SEND.equals("send_message") && MessagesCodec.RETRY.equals("send_retry_message") && MessagesCodec.ATTACHED.equals("peer_attached")
            && MessagesCodec.SUPPORT.equals("support_features") && MessagesCodec.ACK.equals("notification_ack_status") && MessagesCodec.SHOW.equals("show_on_device_request")
            && MessagesCodec.STATUS.equals("respond_message_status") && MessagesCodec.INITIAL_SYNC.equals("InitialSyncTimeInd") && MessagesCodec.DEFAULT_REQ.equals("default_sms_application_request"));
        ok("status codes 2/5/7/8/9 (handleSmsSent)", MessagesCodec.ST_SENT == 2 && MessagesCodec.ST_FAILED == 5 && MessagesCodec.ST_RADIO_OFF == 7
            && MessagesCodec.ST_NO_SERVICE == 8 && MessagesCodec.ST_FDN == 9);

        System.out.println("Dispatch: action() (§1, §2.1 table, JX_SSM:855-967):");
        String[] table = { "send_message", "default_sms_application_request", "change_sms_application_request", "show_on_device_request", "NotificationUpdateParam",
            "send_retry_message", "NotificationUpdatedListMessageRequest", "peer_attached", "support_features", "notification_ack_status", "notification_file_transfer_req",
            "noti_clear_update", "RequestGroupChatRecipients", "StoreGearItemMessage", "notification_file_transfer_noti", "enabled_channel", "RequestGroupMessageEnable",
            "DeletedMessageListInd", "ResetMsgRsp", "ResetMsgInd", "FilePathReq" };
        boolean all = true; for (String t : table) if (!t.equals(MessagesCodec.action(act(t)))) { all = false; System.out.println("    not recognised: " + t); }
        ok("all 21 table actions recognised top-level", all);
        ok("nested NotificationUpdateParam wins over outer NotificationUpdateMessage",
            "NotificationUpdateParam".equals(MessagesCodec.action("{\"msgId\":1,\"param\":{\"application\":\"sms\",\"itemId\":[3],\"action\":\"NotificationUpdateParam\"},\"action\":\"NotificationUpdateMessage\"}")));
        ok("nested action found regardless of key order",
            "NotificationUpdateParam".equals(MessagesCodec.action("{\"action\":\"NotificationUpdateMessage\",\"param\":{\"action\":\"NotificationUpdateParam\"}}")));
        ok("action inside an array element found", "DeletedMessageListInd".equals(MessagesCodec.action("{\"x\":[{\"action\":\"DeletedMessageListInd\"}]}")));
        ok("substring match (Samsung contains())", "peer_attached".equals(MessagesCodec.action(act("xx_peer_attached_v2"))));
        ok("priority: send_message before peer_attached", "send_message".equals(MessagesCodec.action("{\"action\":\"peer_attached\",\"p\":{\"action\":\"send_message\"}}")));
        ok("send_retry_message is not send_message", "send_retry_message".equals(MessagesCodec.action("{\"action\":\"send_retry_message\",\"id\":3}")));
        ok("body text mentioning other actions does not change dispatch",
            "send_message".equals(MessagesCodec.action(send("+1", "\"action\":\"peer_attached\" ResetMsgInd"))));
        ok("action words in non-action values ignored", MessagesCodec.action("{\"action\":\"hello\",\"body\":\"send_message\"}") == null);
        ok("unknown action -> null", MessagesCodec.action(act("AlertNotificationItemMessage")) == null);
        ok("no action key -> null", MessagesCodec.action("{\"msgId\":\"send_message\"}") == null);
        ok("action of wrong type -> null", MessagesCodec.action("{\"action\":5}") == null && MessagesCodec.action("{\"action\":null}") == null
            && MessagesCodec.action("{\"action\":[\"send_message\"]}") == null);
        ok("case-sensitive (Samsung contains())", MessagesCodec.action(act("SEND_MESSAGE")) == null);
        ok("non-JSON / empty / truncated / array -> null", MessagesCodec.action("send_message") == null && MessagesCodec.action("") == null
            && MessagesCodec.action("{\"action\":\"send_mess") == null && MessagesCodec.action("[{\"action\":\"send_message\"}]") == null);
        ok("null input -> null, no throw", noThrow(() -> MessagesCodec.action(null)) && MessagesCodec.action(null) == null);
        StringBuilder deep = new StringBuilder("{\"action\":\"send_message\",\"x\":"); for (int i = 0; i < 20000; i++) deep.append("{\"a\":"); deep.append('1'); for (int i = 0; i < 20000; i++) deep.append('}'); deep.append('}');
        ok("deeply nested object does not throw", noThrow(() -> MessagesCodec.action(deep.toString())));

        System.out.println("send_message parsing (§2.1 field table, §3.3):");
        MessagesCodec.Send m = MessagesCodec.parseSend("{\"action\":\"send_message\",\"recipients\":\"+15551234;+15556789\",\"body\":\"On my way\",\"msgid\":12,\"sendId\":987654321,\"threadId\":44,\"simId\":1}");
        ok("all fields", m != null && m.recipients.size() == 2 && m.recipients.get(0).equals("+15551234") && m.recipients.get(1).equals("+15556789")
            && m.body.equals("On my way") && m.msgid == 12 && m.sendId == 987654321L && m.threadId == 44 && m.simId == 1);
        MessagesCodec.Send d = MessagesCodec.parseSend("{\"action\":\"send_message\",\"recipients\":\"5551234\",\"body\":\"x\"}");
        ok("defaults: msgid 0, sendId 0, threadId -1, simId -1", d != null && d.msgid == 0 && d.sendId == 0 && d.threadId == -1 && d.simId == -1);
        ok("sendId full long range (nanoTime-sized and Long.MAX)", MessagesCodec.parseSend("{\"recipients\":\"1\",\"body\":\"x\",\"sendId\":9223372036854775807}").sendId == Long.MAX_VALUE
            && MessagesCodec.parseSend("{\"recipients\":\"1\",\"body\":\"x\",\"sendId\":123456789012345}").sendId == 123456789012345L);
        ok("missing recipients -> null (getString, :67)", MessagesCodec.parseSend("{\"action\":\"send_message\",\"body\":\"x\"}") == null);
        ok("missing body -> null (getString, :68)", MessagesCodec.parseSend("{\"action\":\"send_message\",\"recipients\":\"+1\"}") == null);
        ok("empty recipients -> no recipients (router drops, JX_SSM:1378)", ps("", "x") != null && ps("", "x").recipients.isEmpty());
        ok("only separators/blanks -> no recipients", ps(" ; ;;", "x").recipients.isEmpty());
        ok("empty segments skipped, surrounding blanks trimmed", ps(";+15551234; ;+15556789;", "x").recipients.equals(Arrays.asList("+15551234", "+15556789")));
        ok("inner spaces/punctuation of a number kept", ps(" +44 20 7946 0958 ", "x").recipients.get(0).equals("+44 20 7946 0958")
            && ps("(555) 123-4567", "x").recipients.get(0).equals("(555) 123-4567"));
        ok("leading zeros, short codes, *#, alphanumeric kept as text", ps("00302101234567;12345;*#06#;MyBank", "x").recipients
            .equals(Arrays.asList("00302101234567", "12345", "*#06#", "MyBank")));
        ok("e-mail style recipient kept", ps("a.b@example.com", "x").recipients.get(0).equals("a.b@example.com"));
        ok("empty body allowed", bodyIntact(""));
        ok("ASCII punctuation / quotes / backslash", bodyIntact("He said \"hi\" \\ 'ok' {x}[y]: ;,/<>&%$#@!~`"));
        ok("newlines, CRLF, tabs", bodyIntact("line1\nline2\r\nline3\ttab\n"));
        ok("Greek, Cyrillic, CJK, Arabic, Hebrew", bodyIntact("Καλημέρα Привет 你好 こんにちは مرحبا שלום"));
        ok("emoji incl. surrogate pairs, ZWJ sequence, flags, skin tone", bodyIntact("😀👍🏽 👨‍👩‍👧 🇬🇷 ❤️"));
        ok("control chars, NUL, U+2028/2029, BOM, combining marks", bodyIntact("a\u0000b\u0001c\u001f  ﻿é"));
        ok("body that looks like JSON / contains 'recipients'", bodyIntact("{\"recipients\":\"+999\",\"body\":\"evil\"}"));
        StringBuilder lng = new StringBuilder(); for (int i = 0; i < 2000; i++) lng.append("Long message 😀 é ").append(i).append(' ');
        ok("long body (~40k chars, multipart)", bodyIntact(lng.toString()));
        ok("161-char body (just over one SMS)", bodyIntact(new String(new char[161]).replace('\0', 'x')));
        MessagesCodec.Send esc = MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"\\u00e9\\ud83d\\ude00\\n\\\"\\/\"}");
        ok("JSON escapes in body decoded (\\u, \\n, \\\", \\/)", esc != null && esc.body.equals("é😀\n\"/"));
        ok("body bytes from UTF-8 wire intact", MessagesCodec.parseSend(new String(("{\"recipients\":\"+1\",\"body\":\"üñîçødé 🎉\"}").getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).body.equals("üñîçødé 🎉"));
        ok("non-JSON / empty / truncated / null -> null, no throw", MessagesCodec.parseSend("hello") == null && MessagesCodec.parseSend("") == null
            && MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"cut") == null && noThrow(() -> MessagesCodec.parseSend(null)) && MessagesCodec.parseSend(null) == null);
        ok("msgid/sendId of wrong type -> defaults, still parsed", MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"x\",\"msgid\":\"abc\",\"sendId\":{}}") != null
            && MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"x\",\"msgid\":\"abc\",\"sendId\":{}}").msgid == 0
            && MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"x\",\"msgid\":\"abc\",\"sendId\":{}}").sendId == 0);
        ok("extra keys (sessionId, correlationTag...) ignored", MessagesCodec.parseSend("{\"recipients\":\"+1\",\"body\":\"x\",\"sessionId\":\"s\",\"correlationTag\":\"c\",\"objectId\":\"o\",\"creator\":\"w\"}") != null);

        System.out.println("peer_attached / support_features (§2.1, SAGearMessageSettingModel:74-104):");
        List<String> f = MessagesCodec.features("{\"action\":\"peer_attached\",\"status\":1,\"feature\":{\"features\":[\"supportReadAndDeleteAck\",\"GroupMessage\",\"supportResetMsg\"]}}");
        ok("feature.features list", f.size() == 3 && f.get(0).equals("supportReadAndDeleteAck") && f.contains("supportResetMsg"));
        ok("bare support_features with top-level features", MessagesCodec.features("{\"action\":\"support_features\",\"features\":[\"supportDeleteSync\"]}").equals(Arrays.asList("supportDeleteSync")));
        ok("no feature key -> empty", MessagesCodec.features("{\"action\":\"peer_attached\",\"status\":1}").isEmpty());
        ok("features wrong type -> empty", MessagesCodec.features("{\"feature\":{\"features\":\"GroupMessage\"}}").isEmpty() && MessagesCodec.features("{\"feature\":\"x\"}").isEmpty());
        ok("non-JSON / null -> empty, no throw", MessagesCodec.features("??").isEmpty() && noThrow(() -> MessagesCodec.features(null)) && MessagesCodec.features(null).isEmpty());
        ok("attachStatus 1", MessagesCodec.attachStatus("{\"action\":\"peer_attached\",\"status\":1}") == 1);
        ok("attachStatus missing / wrong type / non-JSON -> 0", MessagesCodec.attachStatus("{\"action\":\"peer_attached\"}") == 0
            && MessagesCodec.attachStatus("{\"status\":\"x\"}") == 0 && MessagesCodec.attachStatus("nope") == 0 && MessagesCodec.attachStatus(null) == 0);

        System.out.println("Phone -> watch (§2.2, §5):");
        ok("support_features with no features (§5 step 2; Samsung key order)", s(MessagesCodec.supportFeatures()).equals("{\"features\":[],\"action\":\"support_features\"}"));
        ok("InitialSyncTimeInd exact", s(MessagesCodec.initialSyncTime(1700000000000L)).equals("{\"action\":\"InitialSyncTimeInd\",\"time\":1700000000000}"));
        ok("ack with type (supportReadAndDeleteAck)", s(MessagesCodec.ack(987654321L, "send_message")).equals("{\"action\":\"notification_ack_status\",\"sendId\":987654321,\"type\":\"send_message\"}"));
        ok("ack without type", s(MessagesCodec.ack(5, null)).equals("{\"action\":\"notification_ack_status\",\"sendId\":5}"));
        ok("ack sendId Long.MAX exact", s(MessagesCodec.ack(Long.MAX_VALUE, null)).contains("\"sendId\":9223372036854775807}"));
        ok("respond_message_status exact (§2.2 key order)", s(MessagesCodec.status(12, 77, MessagesCodec.ST_SENT, "On my way", 301, 1700000000123L))
            .equals("{\"action\":\"respond_message_status\",\"id\":12,\"sendId\":77,\"status\":2,\"body\":\"On my way\",\"itemId\":301,\"application\":\"sms\",\"dateTime\":1700000000123}"));
        JSONObject st = j(MessagesCodec.status(3, 4, MessagesCodec.ST_NO_SERVICE, null, -1, 0));
        ok("status: null body -> \"\", itemId -1, status 8", st != null && "".equals(st.getString("body")) && st.getLong("itemId") == -1 && st.getInt("status") == 8);

        System.out.println("Round trips:");
        String hard = "Café \"quoted\" \\ back\nnew\tline 😀🇬🇷 中文 \u0000\u001f  </script>";
        JSONObject rt = j(MessagesCodec.status(1, 2, 5, hard, 3, 4));
        ok("status body survives JSON (unicode, emoji, quotes, controls)", rt != null && hard.equals(rt.getString("body")));
        ok("status body long text survives", lng.toString().equals(j(MessagesCodec.status(1, 2, 2, lng.toString(), 3, 4)).getString("body")));
        MessagesCodec.Send in = ps("+306912345678", hard);
        JSONObject echo = j(MessagesCodec.status(in.msgid, 99, 2, in.body, 7, 8));
        ok("watch body -> parseSend -> status body identical", echo != null && hard.equals(echo.getString("body")) && echo.getInt("id") == 1);
        ok("ack -> ackSendId", MessagesCodec.ackSendId(s(MessagesCodec.ack(123456789012345L, "send_message"))) == 123456789012345L);
        ok("ack type string survives", "AlertNotificationItemMessage".equals(j(MessagesCodec.ack(1, "AlertNotificationItemMessage")).getString("type")));
        ok("support_features / InitialSyncTimeInd dispatch back to themselves", "support_features".equals(MessagesCodec.action(s(MessagesCodec.supportFeatures())))
            && MessagesCodec.action(s(MessagesCodec.initialSyncTime(1))) == null);
        ok("ack dispatches as notification_ack_status", "notification_ack_status".equals(MessagesCodec.action(s(MessagesCodec.ack(1, "send_message")))));

        System.out.println("notification_ack_status from the watch (§2.1, NotiReceiveAck):");
        ok("ackSendId", MessagesCodec.ackSendId("{\"action\":\"notification_ack_status\",\"sendId\":555,\"type\":\"respond_message_status\"}") == 555);
        ok("ackSendId missing / wrong type / non-JSON / null -> -1", MessagesCodec.ackSendId("{\"action\":\"notification_ack_status\"}") == -1
            && MessagesCodec.ackSendId("{\"sendId\":\"x\"}") == -1 && MessagesCodec.ackSendId("x") == -1 && MessagesCodec.ackSendId(null) == -1);

                // Resend until acked only for Messaging/ProtocolVer >= 2 (isScsRetrySupported); unknown status = yes.
        { Map<String, String> pf = new HashMap<>();
          ok("retry: unknown watch status -> yes", MessagesCodec.retrySupported(null));
          ok("retry: feature absent -> no", !MessagesCodec.retrySupported(pf));
          pf.put("Messaging/ProtocolVer", "1"); boolean one = MessagesCodec.retrySupported(pf);
          pf.put("Messaging/ProtocolVer", "2"); boolean two = MessagesCodec.retrySupported(pf);
          pf.put("Messaging/ProtocolVer", "3"); boolean three = MessagesCodec.retrySupported(pf);
          ok("retry: ProtocolVer 1 no, 2 and 3 yes", !one && two && three); }

        System.out.println("AlertNotificationItemMessage (§2.2, the phone's texts):");
        MessagesCodec.Sms in1 = sms(11, 1, "+15551234", "Hello \"there\" \u00e9\ud83d\ude00", "Alex Example", false);
        MessagesCodec.Sms out1 = sms(12, 2, "+15551234", "On my way", null, true);
        JSONObject al = j(MessagesCodec.alert(Arrays.asList(in1, out1), true, MessagesCodec.REASON_ATTACH, 777));
        ok("header: msgId, count, acquainted, sync_reason, sendId, action, notification_status 3, noti_enable 2", al != null
            && al.getString("msgId").equals("noti-received-ind") && al.getInt("count") == 2 && al.getBoolean("acquainted") && al.getInt("sync_reason") == 2
            && al.getLong("sendId") == 777 && al.getString("action").equals("AlertNotificationItemMessage") && al.getInt("notification_status") == 3 && al.getInt("noti_enable") == 2);
        JSONObject i0 = al.getJSONArray("list").getJSONObject(0), i1 = al.getJSONArray("list").getJSONObject(1);
        ok("item: watch's required fields (itemId, dateTime, attachedNum, ddmType/Status, retrieving_noti)", i0.getLong("itemId") == 11 && i0.getLong("dateTime") == 1700000011000L
            && i0.getInt("attachedNum") == 0 && i0.getInt("ddmType") == -1 && i0.getInt("ddmStatus") == -1 && !i0.getBoolean("retrieving_noti"));
        ok("item: sms, text, contact name, thread, inbox, unread", i0.getString("application").equals("sms") && i0.getString("textMessage").equals(in1.body)
            && i0.getString("contactName").equals("Alex Example") && i0.getLong("threadId") == 5 && i0.getInt("folderType") == 1 && !i0.getBoolean("read")
            && i0.getString("action").equals("AlertNotificationItemList"));
        ok("item: number list", i0.getJSONArray("phoneNumber").getJSONObject(0).getString("number").equals("+15551234")
            && i0.getJSONArray("phoneNumber").getJSONObject(0).getString("action").equals("PhoneNumberList"));
        ok("sent item: folderType 2, read, no contact name when unknown", i1.getInt("folderType") == 2 && i1.getBoolean("read") && !i1.has("contactName"));
        MessagesCodec.Sms bare = new MessagesCodec.Sms(); bare.id = 1;
        JSONObject ib = j(MessagesCodec.alert(Arrays.asList(bare), false, MessagesCodec.REASON_DATA_CHANGED, 1)).getJSONArray("list").getJSONObject(0);
        ok("null address and body -> empty strings, no throw", ib.getString("textMessage").equals("") && ib.getJSONArray("phoneNumber").getJSONObject(0).getString("number").equals(""));
        ok("live: acquainted false, sync_reason 0", !j(MessagesCodec.alert(Arrays.asList(bare), false, MessagesCodec.REASON_DATA_CHANGED, 1)).getBoolean("acquainted"));
        ok("our push is not mistaken for a watch request", MessagesCodec.action(s(MessagesCodec.alert(Arrays.asList(in1), true, 2, 1))) == null);

        System.out.println("Splitting many texts:");
        List<MessagesCodec.Sms> many = new ArrayList<>();
        for (int k = 1; k <= 120; k++) many.add(sms(k, 1, "+1555000" + k, "text " + k, null, true));
        List<List<MessagesCodec.Sms>> parts = MessagesCodec.split(many, true, 2);
        int total = 0; boolean ordered = true, fits = true; long prev = 0;
        for (List<MessagesCodec.Sms> p : parts) {
            total += p.size();
            if (p.size() > MessagesCodec.ITEMS_PER_MESSAGE || MessagesCodec.alert(p, true, 2, Long.MAX_VALUE).length > MessagesCodec.BYTES_PER_MESSAGE) fits = false;
            for (MessagesCodec.Sms x : p) { if (x.id <= prev) ordered = false; prev = x.id; }
        }
        ok("120 short texts -> 3 messages of at most 50, all kept, in order", parts.size() == 3 && total == 120 && ordered && fits);
        StringBuilder big = new StringBuilder(); for (int k = 0; k < 3000; k++) big.append("long text ");
        List<MessagesCodec.Sms> large = new ArrayList<>();
        for (int k = 1; k <= 5; k++) large.add(sms(k, 1, "+15551234", big.toString(), null, true));
        List<List<MessagesCodec.Sms>> lp = MessagesCodec.split(large, true, 2);
        boolean under = true; int n = 0;
        for (List<MessagesCodec.Sms> p : lp) { n += p.size(); if (p.size() > 1 && MessagesCodec.alert(p, true, 2, Long.MAX_VALUE).length > MessagesCodec.BYTES_PER_MESSAGE) under = false; }
        ok("30 KB texts -> one per message, all kept", lp.size() == 5 && n == 5 && under);
        StringBuilder huge = new StringBuilder(); for (int k = 0; k < 5000; k++) huge.append("longer text ");
        ok("one text over the limit still goes, alone", MessagesCodec.split(Arrays.asList(sms(1, 1, "+1", huge.toString(), null, true)), true, 2).size() == 1);
        ok("no texts -> no messages", MessagesCodec.split(new ArrayList<>(), true, 2).isEmpty());

        System.out.println("Read and deleted (§2.2 NotificationCheckedMessage, noti_delete_update; §2.1 watch requests):");
        JSONObject ck = j(MessagesCodec.checked(Arrays.asList(11L, 12L), 55));
        ok("NotificationCheckedMessage: msgId, param (sms, ids, action), acquainted, sync_reason, sendId, action", ck != null
            && ck.getString("msgId").equals("noti-checked-ind") && ck.getString("action").equals("NotificationCheckedMessage") && ck.getLong("sendId") == 55
            && ck.getJSONObject("param").getString("application").equals("sms") && ck.getJSONObject("param").getString("action").equals("NotificationCheckedParam")
            && ck.getJSONObject("param").getJSONArray("itemId").length() == 2 && ck.getJSONObject("param").getJSONArray("itemId").getLong(1) == 12
            && ck.getBoolean("acquainted") && ck.getInt("sync_reason") == 0);
        ok("NotificationCheckedMessage without ack support: no sendId", !j(MessagesCodec.checked(Arrays.asList(11L), -1)).has("sendId"));
        JSONObject dl = j(MessagesCodec.deleted(Arrays.asList(7L)));
        ok("noti_delete_update: action, sms, ids", dl.getString("action").equals("noti_delete_update") && dl.getString("application").equals("sms")
            && dl.getJSONArray("itemId").getLong(0) == 7 && dl.getBoolean("acquainted"));
        ok("our read/delete pushes are not mistaken for watch requests", MessagesCodec.action(s(MessagesCodec.deleted(Arrays.asList(7L)))) == null
            && MessagesCodec.action(s(MessagesCodec.checked(Arrays.asList(7L), 1))) == null);
        ok("smsIds: NotificationUpdateMessage param", MessagesCodec.smsIds("{\"msgId\":1,\"param\":{\"application\":\"sms\",\"itemId\":[3,4],\"action\":\"NotificationUpdateParam\"},\"action\":\"NotificationUpdateMessage\"}")
            .equals(Arrays.asList(3L, 4L)));
        ok("smsIds: updatedList, sms only, no duplicates", MessagesCodec.smsIds("{\"count\":2,\"updatedList\":[{\"application\":\"sms\",\"itemId\":[5,5,6]},{\"application\":\"mms\",\"itemId\":[9]}],\"sendId\":8,\"action\":\"NotificationUpdatedListMessageRequest\"}")
            .equals(Arrays.asList(5L, 6L)));
        ok("smsIds: deletedList", MessagesCodec.smsIds("{\"deletedList\":[{\"application\":\"sms\",\"itemId\":[21]}],\"count\":1,\"action\":\"DeletedMessageListInd\"}").equals(Arrays.asList(21L)));
        ok("smsIds: bad input -> empty", MessagesCodec.smsIds("x").isEmpty() && MessagesCodec.smsIds("{}").isEmpty() && MessagesCodec.smsIds(null).isEmpty()
            && MessagesCodec.smsIds("{\"param\":{\"application\":\"sms\",\"itemId\":[\"a\",-2,0]}}").isEmpty());
    }

    static MessagesCodec.Sms sms(long id, int type, String address, String body, String name, boolean read) {
        MessagesCodec.Sms m = new MessagesCodec.Sms();
        m.id = id; m.type = type; m.address = address; m.body = body; m.contactName = name; m.read = read; m.threadId = 5; m.date = 1700000000000L + id * 1000;
        return m;
    }
}

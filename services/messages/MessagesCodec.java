package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * /app/minimessage (ch 674): the watch's Messages app. Plain UTF-8 JSON keyed by "action"
 * (SASapServiceManager). Spec: services/messages/MESSAGES.md. We implement what Samsung's plugin
 * does on a non-Samsung phone: handshake, send_message (reply/compose from the watch) with
 * status, show-on-phone; incoming SMS reach the watch as notifications.
 */
public final class MessagesCodec {
    public static final String SEND = "send_message", RETRY = "send_retry_message", ATTACHED = "peer_attached",
        SUPPORT = "support_features", ACK = "notification_ack_status", SHOW = "show_on_device_request",
        STATUS = "respond_message_status", INITIAL_SYNC = "InitialSyncTimeInd", DEFAULT_REQ = "default_sms_application_request";
    /** respond_message_status codes (SASmsReceiverService.handleSmsSent). */
    public static final int ST_SENT = 2, ST_FAILED = 5, ST_RADIO_OFF = 7, ST_NO_SERVICE = 8, ST_FDN = 9;
    /** Dispatch order of JX_SSM:855-967 (first match wins). */
    static final String[] ORDER = { SEND, DEFAULT_REQ, "change_sms_application_request", SHOW, "NotificationUpdateParam", RETRY,
        "NotificationUpdatedListMessageRequest", ATTACHED, SUPPORT, ACK, "notification_file_transfer_req", "noti_clear_update",
        "RequestGroupChatRecipients", "StoreGearItemMessage", "notification_file_transfer_noti", "enabled_channel",
        "RequestGroupMessageEnable", "DeletedMessageListInd", "ResetMsgRsp", "ResetMsgInd", "FilePathReq" };
    private MessagesCodec() {}

    /** Samsung matches substrings after the LAST "action": — we look at every action value (top level and nested)
     *  and pick by Samsung's priority. null = not one of ours. */
    public static String action(String json) {
        List<String> acts = new ArrayList<>();
        try { collect(new org.json.JSONObject(json), acts); } catch (Exception e) { return null; }
        for (String k : ORDER) for (String a : acts) if (a.contains(k)) return k;
        return null;
    }
    private static void collect(Object o, List<String> out) {
        if (o instanceof org.json.JSONObject) {
            org.json.JSONObject j = (org.json.JSONObject) o;
            if (j.opt("action") instanceof String) out.add(j.optString("action"));
            for (java.util.Iterator<String> it = j.keys(); it.hasNext(); ) collect(j.opt(it.next()), out);
        } else if (o instanceof org.json.JSONArray) {
            org.json.JSONArray a = (org.json.JSONArray) o; for (int i = 0; i < a.length(); i++) collect(a.opt(i), out);
        }
    }

    /** SAMessageTransactionDataModel.fromJSON: recipients + body required. */
    public static final class Send { public List<String> recipients = new ArrayList<>(); public String body; public int msgid; public long sendId, threadId = -1; public int simId = -1; }
    public static Send parseSend(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json); Send s = new Send();
            for (String r : o.getString("recipients").split(";")) if (!r.trim().isEmpty()) s.recipients.add(r.trim());
            s.body = o.getString("body"); s.msgid = o.optInt("msgid", 0); s.sendId = o.optLong("sendId", 0);
            s.threadId = o.optLong("threadId", -1); s.simId = o.optInt("simId", -1);
            return s;
        } catch (Exception e) { return null; }
    }
    /** peer_attached feature strings (substring match in Samsung). */
    public static List<String> features(String json) {
        List<String> f = new ArrayList<>();
        try {
            org.json.JSONObject o = new org.json.JSONObject(json), fe = o.optJSONObject("feature");
            org.json.JSONArray a = fe != null ? fe.optJSONArray("features") : o.optJSONArray("features");
            if (a != null) for (int i = 0; i < a.length(); i++) f.add(a.optString(i));
        } catch (Exception ignored) {}
        return f;
    }
    public static int attachStatus(String json) { try { return new org.json.JSONObject(json).optInt("status", 0); } catch (Exception e) { return 0; } }

    /** Our capability list: nothing optional (no MMS, group, delete sync, RCS). */
    public static byte[] supportFeatures() { return u("{\"features\":[],\"action\":\"support_features\"}"); }
    public static byte[] initialSyncTime(long ms) { return u("{\"action\":\"InitialSyncTimeInd\",\"time\":" + ms + "}"); }
    /** SmsSendAck / NotiReceiveAck: type only when the watch announced supportReadAndDeleteAck. */
    public static byte[] ack(long sendId, String type) {
        return u("{\"action\":\"notification_ack_status\",\"sendId\":" + sendId + (type != null ? ",\"type\":" + AlarmCodec.quote(type) : "") + "}");
    }
    public static byte[] status(int watchMsgId, long sendId, int status, String body, long itemId, long dateTime) {
        return u("{\"action\":\"respond_message_status\",\"id\":" + watchMsgId + ",\"sendId\":" + sendId + ",\"status\":" + status
            + ",\"body\":" + AlarmCodec.quote(body == null ? "" : body) + ",\"itemId\":" + itemId + ",\"application\":\"sms\",\"dateTime\":" + dateTime + "}");
    }
    /** The watch acks one of our messages: {sendId, type}. */
    public static long ackSendId(String json) { try { return new org.json.JSONObject(json).optLong("sendId", -1); } catch (Exception e) { return -1; } }

    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** Samsung resends a status until acked only when the watch's Messaging app lists
     *  Messaging/ProtocolVer >= 2 (SAAccessoryConfig.isScsRetrySupported); without the watch's
     *  status it assumes yes. @param appFeatures the watch's per-app features, or null if unknown */
    public static boolean retrySupported(java.util.Map<String, String> appFeatures) {
        if (appFeatures == null) return true;
        String v = appFeatures.get("Messaging/ProtocolVer");
        try { return v != null && Integer.parseInt(v.trim()) >= 2; } catch (NumberFormatException e) { return false; }
    }
}

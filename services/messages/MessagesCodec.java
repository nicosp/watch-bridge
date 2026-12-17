package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * /app/minimessage (ch 674): the watch's Messages app. Plain UTF-8 JSON keyed by "action"
 * (SASapServiceManager). Spec: docs/services/messages/MESSAGES.md. We implement what Samsung's plugin
 * does on a non-Samsung phone: handshake, send_message (reply/compose from the watch) with
 * status, show-on-phone; incoming SMS reach the watch as notifications.
 */
public final class MessagesCodec {
    public static final String SEND = "send_message", RETRY = "send_retry_message", ATTACHED = "peer_attached",
        SUPPORT = "support_features", ACK = "notification_ack_status", SHOW = "show_on_device_request",
        STATUS = "respond_message_status", INITIAL_SYNC = "InitialSyncTimeInd", DEFAULT_REQ = "default_sms_application_request",
        UPDATE = "NotificationUpdateParam", UPDATED_LIST = "NotificationUpdatedListMessageRequest", DELETED_LIST = "DeletedMessageListInd";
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
        try { collect(new JSONObject(json), acts); } catch (Exception e) { return null; }
        for (String k : ORDER) for (String a : acts) if (a.contains(k)) return k;
        return null;
    }
    private static void collect(Object o, List<String> out) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.opt("action") instanceof String) out.add(j.optString("action"));
            for (Iterator<String> it = j.keys(); it.hasNext(); ) collect(j.opt(it.next()), out);
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o; for (int i = 0; i < a.length(); i++) collect(a.opt(i), out);
        }
    }

    /** SAMessageTransactionDataModel.fromJSON: recipients + body required. */
    public static final class Send { public List<String> recipients = new ArrayList<>(); public String body; public int msgid; public long sendId, threadId = -1; public int simId = -1; }
    public static Send parseSend(String json) {
        try {
            JSONObject o = new JSONObject(json); Send s = new Send();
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
            JSONObject o = new JSONObject(json), fe = o.optJSONObject("feature");
            JSONArray a = fe != null ? fe.optJSONArray("features") : o.optJSONArray("features");
            if (a != null) for (int i = 0; i < a.length(); i++) f.add(a.optString(i));
        } catch (Exception ignored) {}
        return f;
    }
    public static int attachStatus(String json) { try { return new JSONObject(json).optInt("status", 0); } catch (Exception e) { return 0; } }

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
    public static long ackSendId(String json) { try { return new JSONObject(json).optLong("sendId", -1); } catch (Exception e) { return -1; } }

    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** One SMS from the phone's store (Telephony.Sms columns), for AlertNotificationItemMessage. */
    public static final class Sms {
        public long id, threadId, date;
        /** Telephony.Sms type: 1 inbox, 2 sent. */
        public int type = 1, protocol;
        public boolean read;
        public String address, body, contactName;
    }
    /** sync_reason (SASyncMsg): 0 a new message, 2 the watch attached. */
    public static final int REASON_DATA_CHANGED = 0, REASON_ATTACH = 2;
    /** Texts per message and bytes per message when sending many (Samsung: up to 300 SMS in one). */
    public static final int ITEMS_PER_MESSAGE = 50, BYTES_PER_MESSAGE = 32 * 1024;

    /** AlertNotificationItemList for one SMS (SAMessageNotiSyncModel :316-426, SAEvent fields for SMS). */
    static JSONObject item(Sms m) throws Exception {
        JSONObject o = new JSONObject();
        o.put("application", "sms").put("itemId", m.id).put("dateTime", m.date);
        if (m.contactName != null && !m.contactName.isEmpty()) o.put("contactName", m.contactName);
        o.put("textMessage", m.body == null ? "" : m.body).put("attachedNum", 0).put("ddmType", -1).put("ddmStatus", -1)
         .put("retrieving_noti", false).put("protocol", m.protocol).put("service_category", 0).put("expires", 0L)
         .put("folderType", m.type).put("read", m.read).put("threadId", m.threadId).put("ThreadMute", false).put("dnStatus", 0)
         .put("isGroupChat", false).put("sticker", "").put("group_id", -1L).put("hidden", false).put("action", "AlertNotificationItemList");
        JSONObject n = new JSONObject().put("number", m.address == null ? "" : m.address).put("type", "number").put("action", "PhoneNumberList");
        o.put("phoneNumber", new JSONArray().put(n));
        return o;
    }
    /**
     * AlertNotificationItemMessage (SAMessageNotiSyncModel :27-112). acquainted: the user already
     * knows these texts; the watch then stores them without alerting (msg-consumer-service: alertType 3,
     * else 1). notification_status 3 (sound and vibrate, a non-Samsung default app), noti_enable 2.
     */
    public static byte[] alert(List<Sms> list, boolean acquainted, int syncReason, long sendId) {
        try {
            JSONArray a = new JSONArray();
            for (Sms m : list) a.put(item(m));
            JSONObject o = new JSONObject();
            o.put("msgId", "noti-received-ind").put("count", list.size()).put("acquainted", acquainted).put("sync_reason", syncReason)
             .put("sendId", sendId).put("action", "AlertNotificationItemMessage").put("notification_status", 3).put("noti_enable", 2).put("list", a);
            return u(o.toString());
        } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
    /** NotificationCheckedMessage: texts read on the phone (SAMessageNotiSyncModel :825-882); sendId only
     *  when the watch announced supportReadAndDeleteAck (pass -1 otherwise). */
    public static byte[] checked(List<Long> itemIds, long sendId) {
        try {
            JSONObject param = new JSONObject().put("application", "sms").put("itemId", new JSONArray(itemIds)).put("action", "NotificationCheckedParam");
            JSONObject o = new JSONObject().put("msgId", "noti-checked-ind").put("param", param).put("acquainted", true).put("sync_reason", REASON_DATA_CHANGED);
            if (sendId >= 0) o.put("sendId", sendId);
            return u(o.put("action", "NotificationCheckedMessage").toString());
        } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
    /** noti_delete_update: texts deleted on the phone (SAMessageNotiSyncModel :1136-1176). */
    public static byte[] deleted(List<Long> itemIds) {
        try {
            return u(new JSONObject().put("action", "noti_delete_update").put("application", "sms").put("acquainted", true)
                .put("sync_reason", REASON_DATA_CHANGED).put("itemId", new JSONArray(itemIds)).toString());
        } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
    /**
     * The SMS ids in a watch request: NotificationUpdateMessage (param), NotificationUpdatedListMessageRequest
     * (updatedList) or DeletedMessageListInd (deletedList). Other applications (mms, chat ...) are left out.
     */
    public static List<Long> smsIds(String json) {
        List<Long> ids = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json);
            List<JSONObject> groups = new ArrayList<>();
            JSONObject param = o.optJSONObject("param");
            if (param != null) groups.add(param);
            for (String k : new String[]{ "updatedList", "deletedList" }) {
                JSONArray a = o.optJSONArray(k);
                if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject g = a.optJSONObject(i); if (g != null) groups.add(g); }
            }
            for (JSONObject g : groups) {
                if (!"sms".equals(g.optString("application"))) continue;
                JSONArray a = g.optJSONArray("itemId");
                if (a != null) for (int i = 0; i < a.length(); i++) { long v = a.optLong(i, -1); if (v > 0 && !ids.contains(v)) ids.add(v); }
            }
        } catch (Exception ignored) {}
        return ids;
    }

    /** Many texts, oldest first, split into groups that each fit one AlertNotificationItemMessage. */
    public static List<List<Sms>> split(List<Sms> list, boolean acquainted, int syncReason) {
        List<List<Sms>> out = new ArrayList<>();
        List<Sms> part = new ArrayList<>();
        for (Sms m : list) {
            part.add(m);
            if (part.size() > 1 && (part.size() > ITEMS_PER_MESSAGE || alert(part, acquainted, syncReason, Long.MAX_VALUE).length > BYTES_PER_MESSAGE)) {
                part.remove(part.size() - 1);
                out.add(part);
                part = new ArrayList<>(); part.add(m);
            }
        }
        if (!part.isEmpty()) out.add(part);
        return out;
    }

    /** Samsung resends a status until acked only when the watch's Messaging app lists
     *  Messaging/ProtocolVer >= 2 (SAAccessoryConfig.isScsRetrySupported); without the watch's
     *  status it assumes yes. @param appFeatures the watch's per-app features, or null if unknown */
    public static boolean retrySupported(Map<String, String> appFeatures) {
        if (appFeatures == null) return true;
        String v = appFeatures.get("Messaging/ProtocolVer");
        try { return v != null && Integer.parseInt(v.trim()) >= 2; } catch (NumberFormatException e) { return false; }
    }
}

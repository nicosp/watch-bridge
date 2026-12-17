// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * /system/context, channel 100 (docs/services/context/CONTEXT.md): "open on phone". Plain UTF-8 JSON
 * both ways, as Samsung's SAContextProviderImpl / SAContextModel. Pure Java, no Android classes.
 * The watch asks the phone to open something; the phone answers
 * {"msgId":"...-rsp","result":"success","reason":"none"} or "failure" with a reason.
 */
public final class ContextCodec {
    public static final int CHANNEL_ID = 100;
    public static final String LAUNCH_REQ = "context-launchapplication-req", LAUNCH_RSP = "context-launchapplication-rsp",
        WEB_REQ = "context-websearch-req", WEB_RSP = "context-websearch-rsp",
        MOTION_REQ = "context-registermotion-req", MOTION_RSP = "context_registermotion-rsp",
        UNMOTION_REQ = "context-unregistermotion-req", UNMOTION_RSP = "context_unregistermotion-rsp",
        MOTION_IND = "context-motionevent-ind", SMART_RELAY = "motion-smart-relay", UNKNOWN = "unknown";
    /** Samsung's reason codes (SAContextModel.ProfileRspCode). */
    public static final String SUCCESS = "success", ERROR_IN_JSON = "error-in-json", ERROR_NO_MATCHING = "error-no-matching",
        ERROR_ILLEGAL = "error-illegal-message", ERROR_UNKNOWN = "error-unknown";
    private ContextCodec() {}

    /** What the phone should open. */
    public enum Kind { CALL_LOG, CONTACTS, CONTACT, CALENDAR, CALENDAR_EVENT, MESSAGES, EMAIL, WEB, MAIL_TO, APP, NONE }

    public static final class Target {
        public final Kind kind; public final long id; public final String text;
        Target(Kind kind, long id, String text) { this.kind = kind; this.id = id; this.text = text; }
        @Override public String toString() { return kind + (id >= 0 ? " " + id : "") + (text != null ? " " + text : ""); }
    }

    /** One message from the watch. msgId is lower-cased like Samsung's ProfileMessage.getMessage. */
    public static final class Request {
        public String msgId = UNKNOWN, name, type, url; public long itemId = -1; public boolean badJson;
        /** context-registermotion-req: the events asked for, and how long to watch (s; -1 = not given). */
        public final List<String> events = new ArrayList<>(); public int timeout = -1;
    }

    public static Request parse(byte[] payload) {
        Request r = new Request();
        try {
            JSONObject o = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            r.msgId = o.optString("msgId", UNKNOWN).toLowerCase(Locale.US);
            if (o.has("name")) r.name = o.getString("name");
            // SAContextModel.RequestType.getType: '_' -> '-', lower case
            if (o.has("type")) r.type = o.getString("type").replace('_', '-').toLowerCase(Locale.US);
            if (o.has("url")) r.url = o.getString("url");
            if (o.has("timeout")) r.timeout = Integer.parseInt(o.get("timeout").toString().trim());
            JSONArray ev = o.optJSONArray("eventFilter");
            if (ev != null) for (int i = 0; i < ev.length(); i++) r.events.add(ev.getString(i));
            JSONArray extra = o.optJSONArray("extraData");
            if (extra != null) for (int i = 0; i < extra.length(); i++) {
                JSONObject e = extra.optJSONObject(i);
                if (e != null && e.has("item-id")) { r.itemId = Long.parseLong(e.get("item-id").toString().trim()); break; }
            }
        } catch (JSONException | NumberFormatException e) {
            r.badJson = true;
        }
        return r;
    }

    /** The reply's msgId for a request (Samsung keeps the underscores in the two motion replies). */
    public static String replyId(String msgId) {
        switch (msgId) {
            case LAUNCH_REQ: return LAUNCH_RSP;
            case WEB_REQ: return WEB_RSP;
            case MOTION_REQ: return MOTION_RSP;
            case UNMOTION_REQ: return UNMOTION_RSP;
            default: return UNKNOWN;
        }
    }

    /** The phone was picked up (SAContextModelImpl.MotionEventNotification: msgId, event). */
    public static byte[] motionEvent() {
        return ("{\"msgId\":\"" + MOTION_IND + "\",\"event\":\"" + SMART_RELAY + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    /** SAContextModel.ResponseMessage.toJSON: msgId, result, reason. */
    public static byte[] response(String replyId, String code) {
        boolean ok = SUCCESS.equals(code);
        return ("{\"msgId\":\"" + replyId + "\",\"result\":\"" + (ok ? "success" : "failure") + "\",\"reason\":\""
            + (ok ? "none" : code) + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * What a launch or web request asks for, mapped from Samsung's SAContextActivityHandler and
     * SAContextManager to things any Android phone has. Watch apps Samsung served only on its own
     * phones (accuweather, wallet, mobilemysingle, svoice) give NONE.
     */
    public static Target target(Request r) {
        if (WEB_REQ.equals(r.msgId)) {
            String u = r.url == null ? "" : r.url.trim();
            if (u.isEmpty()) return none();
            // SAContextManager.isEmail: an address opens a new mail, anything else is a web page
            if (u.matches("[^\\s@/:]+@[^\\s@/]+\\.[^\\s@/]+")) return new Target(Kind.MAIL_TO, -1, u);
            if (!u.contains("://")) u = "http://" + u;
            String scheme = u.substring(0, u.indexOf("://")).toLowerCase(Locale.US);
            return scheme.equals("http") || scheme.equals("https") ? new Target(Kind.WEB, -1, u) : none();
        }
        if (!LAUNCH_REQ.equals(r.msgId) || r.name == null) return none();
        String name = r.name.toLowerCase(Locale.US), type = r.type;
        switch (name) {
            case "phone": return new Target(Kind.CALL_LOG, -1, null);
            case "contacts":
                return "detail-view".equals(type) && r.itemId >= 0 ? new Target(Kind.CONTACT, r.itemId, null) : new Target(Kind.CONTACTS, -1, null);
            case "calendar":
                return "detail-view-event".equals(type) && r.itemId >= 0 ? new Target(Kind.CALENDAR_EVENT, r.itemId, null) : new Target(Kind.CALENDAR, -1, null);
            case "sms": case "mms": case "cb-msg": case "cmas": case "wap-push": case "directdisplaymessage":
                return new Target(Kind.MESSAGES, -1, null);
            case "email": return new Target(Kind.EMAIL, -1, null);
            case "accuweather": case "wallet": case "mobilemysingle": case "svoice": case "facebook": case UNKNOWN:
                return none();
            default:
                // SAContextApplicationMap: Samsung's e-mail packages mean "email"; any other name is a phone package
                if (name.startsWith("com.samsung.android.email.") || name.equals("com.android.email")) return new Target(Kind.EMAIL, -1, null);
                if (type == null && r.name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+") && !name.startsWith("more.notification.id."))
                    return new Target(Kind.APP, -1, r.name);
                return none();
        }
    }

    private static Target none() { return new Target(Kind.NONE, -1, null); }
}

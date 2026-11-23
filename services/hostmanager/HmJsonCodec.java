package io.github.nicosp.watchbridge.services;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/**
 * Host-manager JSON bus codec. VERIFIED envelope (from the plugin's JSONUtil /
 * jsoncontroller): every message is a UTF-8 JSON object carrying a "msgId"
 * string plus message-specific fields. One codec serves all 276 mgr_* messages
 * (see ../hostmanager-messages.txt for the catalog). Per-message field names are
 * TODO(capture).
 *
 * Output bytes are the service-channel payload: AppCipher.encrypt (proven) then
 * SAP transport (../../sap).
 */
public final class HmJsonCodec {
    public static final String KEY_MSG_ID = "msgId";
    private HmJsonCodec() {}

    /** Encode {"msgId": id, ...fields} to UTF-8 bytes. */
    public static byte[] encode(String msgId, JSONObject fields) {
        JSONObject o = (fields == null) ? new JSONObject() : fields;
        try { o.put(KEY_MSG_ID, msgId); } catch (Exception e) { throw new RuntimeException(e); }
        return o.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Encode from a ready JSON string that already contains "msgId" (no org.json). */
    public static byte[] encodeRaw(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    /** Extract the msgId from a received payload without a full JSON parse
     *  (tolerant of key ordering/whitespace). Returns null if absent. */
    public static String peekMsgId(byte[] payload) {
        String s = new String(payload, StandardCharsets.UTF_8);
        int k = s.indexOf("\"msgId\"");
        if (k < 0) return null;
        int c = s.indexOf(':', k); if (c < 0) return null;
        int q1 = s.indexOf('"', c); if (q1 < 0) return null;
        int q2 = s.indexOf('"', q1 + 1); if (q2 < 0) return null;
        return s.substring(q1 + 1, q2);
    }

    public static String body(byte[] payload) {
        return new String(payload, StandardCharsets.UTF_8);
    }
}

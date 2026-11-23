// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes personal data from what Watch Bridge shares in a report. Best effort, so the app shows the
 * result before it is sent.
 *
 * Logs (redactLine): the same rules as capture/redact-diagnostics.py: Bluetooth/MAC addresses keep
 * their vendor half, e-mail addresses, phone numbers (7+ digits), IPv4 addresses (except 127.x and 0.x)
 * and Samsung WSM identity fingerprints are masked; logcat's own date/time/pid/tid columns are kept.
 *
 * Watch messages (maskJson): only the structure survives. Field names, booleans and nulls are kept;
 * the values of a few protocol keys are kept when they look like protocol identifiers
 * ("mgr_watch_info_res", "ringing", "SYNC_DATA"); every other value becomes <text N> / <number>.
 * JSON nested inside a string is masked the same way.
 */
public final class Redactor {
    private Redactor() {}

    static final Pattern MAC = Pattern.compile("\\b([0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2})[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}[:-][0-9A-Fa-f]{2}\\b");
    static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    static final Pattern PHONE = Pattern.compile("(?<![\\w.:])\\+?\\d[\\d \\-()]{5,}\\d(?![\\w.])");
    static final Pattern WSM_ID = Pattern.compile("\\b([cs])\\.identity\\.[0-9a-fA-F]{8}\\b");
    static final Pattern IPV4 = Pattern.compile("\\b(?!127\\.|0\\.)(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b");
    static final Pattern LOGCAT_PREFIX = Pattern.compile("^(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d+\\s+\\d+\\s+\\d+\\s+[VDIWEF]\\s)");

    /** One log line with personal data masked. */
    public static String redactLine(String line) {
        Matcher m = LOGCAT_PREFIX.matcher(line);
        String head = m.find() ? m.group(1) : "", rest = line.substring(head.length());
        rest = MAC.matcher(rest).replaceAll("$1:xx:xx:xx");
        rest = EMAIL.matcher(rest).replaceAll("<email>");
        rest = WSM_ID.matcher(rest).replaceAll("$1.identity.<id>");
        rest = IPV4.matcher(rest).replaceAll("<ip>");
        Matcher p = PHONE.matcher(rest); StringBuffer b = new StringBuffer();
        while (p.find()) p.appendReplacement(b, Matcher.quoteReplacement(p.group().replaceAll("\\D", "").length() < 7 ? p.group() : "<number>"));
        p.appendTail(b);
        return head + b;
    }
    /** A whole text (log or status), line by line. */
    public static String redactText(String text) {
        StringBuilder b = new StringBuilder();
        for (String l : text.split("\n", -1)) { if (b.length() > 0) b.append('\n'); b.append(redactLine(l)); }
        return b.toString();
    }

    /** Keys whose values are protocol identifiers, kept when they look like one. */
    static final Set<String> PROTOCOL_KEYS = new HashSet<>(Arrays.asList(
        "msgId", "identifier", "action", "message", "type", "result", "status", "reason", "cmd", "command",
        "capability_type", "message_type", "sender", "receiver", "version", "message_version", "protocol_version",
        "call_state_change", "call_control_command", "general_command", "transfer_state", "value", "data_type", "mode"));
    static final Pattern IDENT = Pattern.compile("[A-Za-z][A-Za-z0-9_.\\-]{0,63}");

    /** JSON with only its structure: see the class comment. Not JSON: null. */
    public static String maskJson(String json) {
        try {
            String t = json.trim();
            Object v = t.startsWith("[") ? new org.json.JSONArray(t) : new org.json.JSONObject(t);
            return String.valueOf(mask(v, null));
        } catch (Exception e) { return null; }
    }
    static Object mask(Object v, String key) throws org.json.JSONException {
        if (v instanceof org.json.JSONObject) {
            org.json.JSONObject in = (org.json.JSONObject) v, out = new org.json.JSONObject();
            for (Iterator<String> i = in.keys(); i.hasNext(); ) { String k = i.next(); out.put(k, mask(in.get(k), k)); }
            return out;
        }
        if (v instanceof org.json.JSONArray) {
            org.json.JSONArray in = (org.json.JSONArray) v, out = new org.json.JSONArray();
            int n = Math.min(in.length(), 5);
            for (int i = 0; i < n; i++) out.put(mask(in.get(i), key));
            if (in.length() > n) out.put("<" + (in.length() - n) + " more>");
            return out;
        }
        if (v instanceof Boolean || v == null || v == org.json.JSONObject.NULL) return v;
        boolean protocolKey = key != null && PROTOCOL_KEYS.contains(key);
        if (v instanceof Number) return protocolKey ? v : "<number>";
        String s = String.valueOf(v);
        String st = s.trim();
        if ((st.startsWith("{") && st.endsWith("}")) || (st.startsWith("[") && st.endsWith("]"))) {   // JSON inside a string
            String inner = maskJson(st);
            if (inner != null) return "<json " + inner + ">";
        }
        if (protocolKey && IDENT.matcher(s).matches()) return s;
        return "<text " + s.length() + ">";
    }
}

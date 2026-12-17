package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/**
 * Health channel (/system/watch_pedometer, ch 999; phone = consumer) as the plugin's
 * shealthproviders (docs/services/health/HEALTH-WIRE.md): UTF-8 JSON, optionally wrapped
 * in a "COMP" header (gzip/zlib); the message kind is decided by which key field is
 * present (SyncManager.parseIncomingMessage order). Implements the parts the plugin
 * handles itself: capability answer for receiver "wearable_manager", and the
 * tile-viewer daily summary (today's totals, no Samsung Health needed).
 */
public final class HealthWireCodec {
    public static final int CHANNEL_ID = 999;
    public static final String K_ENVELOPE = "message", K_LEGACY_RSP = "responseMessage", K_LEGACY_REQ = "requestMessage",
        K_CAPABILITY = "capability_type", K_CAPABILITY_OLD = "message_type", K_ACTION = "action_message_type";
    public static final String REQ_CAPABILITY = "com.samsung.shealth.REQUEST_CAPABILITY", RSP_CAPABILITY = "com.samsung.shealth.RESPONSE_CAPABILITY",
        REQ_ACTION = "com.samsung.health.REQ_ACTION_MESSAGE", RES_ACTION = "com.samsung.health.RES_ACTION_MESSAGE", TILE = "tileViewer";
    public enum Kind { ENVELOPE, LEGACY_RESPONSE, LEGACY_REQUEST, CAPABILITY, ACTION, DEVICE_INFO, UNKNOWN }
    private HealthWireCodec() {}

    // ---------------------------------------------------------------- COMP
    /** DataCompressor: "COMP" u8 version, 2 length bytes (plugin reads a*10+b; Samsung Health writes big-endian
     *  u16 — identical for real headers such as 00 0B), ASCII codec name, stream. null = not COMP. */
    public static byte[] decompress(byte[] p) throws IOException {
        if (p.length < 7 || p[0] != 'C' || p[1] != 'O' || p[2] != 'M' || p[3] != 'P') return null;
        int headerLen = (p[5] & 0xFF) * 10 + (p[6] & 0xFF);
        if (headerLen < 7 || headerLen > p.length) throw new IOException("bad COMP header length " + headerLen);
        String codec = new String(p, 7, headerLen - 7, StandardCharsets.US_ASCII).trim();
        ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buf = new byte[8192];
        if (codec.equalsIgnoreCase("gzip")) {
            try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(p, headerLen, p.length - headerLen))) {
                int n; while ((n = g.read(buf)) > 0) { out.write(buf, 0, n); if (out.size() > 16 << 20) throw new IOException("COMP payload too large"); }
            }
        } else if (codec.equalsIgnoreCase("zlib")) {
            Inflater inf = new Inflater();
            try {
                inf.setInput(p, headerLen, p.length - headerLen);
                while (!inf.finished()) {
                    int n = inf.inflate(buf);
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("COMP zlib: truncated stream");
                    out.write(buf, 0, n); if (out.size() > 16 << 20) throw new IOException("COMP payload too large");
                }
            } catch (DataFormatException e) { throw new IOException("COMP zlib: " + e.getMessage()); }
            finally { inf.end(); }
        } else throw new IOException("unknown COMP codec " + codec);
        return out.toByteArray();
    }
    /** Build a COMP header (for tests / sending): "COMP", version 1, headerLen digits, codec. */
    public static byte[] compress(byte[] data, String codec) throws IOException {
        int headerLen = 7 + codec.length();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        // Samsung Health writes the header length as big-endian u16 (00 0B); the plugin's reader
        // (byte5*10 + byte6) decodes that the same, so this form satisfies both.
        o.write(new byte[]{ 'C', 'O', 'M', 'P', 1, (byte) (headerLen >> 8), (byte) headerLen });
        o.write(codec.getBytes(StandardCharsets.US_ASCII));
        if (codec.equals("gzip")) { try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(data); } }
        else { Deflater d = new Deflater(); d.setInput(data); d.finish(); byte[] b = new byte[8192];
               while (!d.finished()) { int n = d.deflate(b); o.write(b, 0, n); } d.end(); }
        return o.toByteArray();
    }

    // ---------------------------------------------------------------- classify
    /** SyncManager.parseIncomingMessage order: array -> device info; object -> first key present wins. */
    public static Kind classify(String json) {
        String t = json.trim();
        if (t.startsWith("[")) return Kind.DEVICE_INFO;
        try {
            JSONObject o = new JSONObject(t);
            if (!o.isNull(K_ENVELOPE)) return Kind.ENVELOPE;
            if (!o.isNull(K_LEGACY_RSP)) return Kind.LEGACY_RESPONSE;
            if (!o.isNull(K_LEGACY_REQ)) return Kind.LEGACY_REQUEST;
            if (!o.isNull(K_CAPABILITY) || !o.isNull(K_CAPABILITY_OLD)) return Kind.CAPABILITY;
            if (!o.isNull(K_ACTION)) return Kind.ACTION;
        } catch (Exception e) { return Kind.UNKNOWN; }
        return Kind.UNKNOWN;
    }

    // ---------------------------------------------------------------- capability
    /** Whether the plugin itself answers (receiver "wearable_manager"). */
    public static boolean isManagerCapabilityRequest(String json) {
        try { JSONObject o = new JSONObject(json); return "wearable_manager".equals(o.optString("receiver")) && !o.isNull(K_CAPABILITY); }
        catch (Exception e) { return false; }
    }
    /** CapabilitySyncConnector.getWdWmCapability, serialized as GsonBuilder.setVersion(1.2): exact keys, Gson's alphabetical field order not required. */
    public static String capabilityResponse(boolean healthInstalled, int healthVersionCode) {
        return "{\"capability_type\":\"" + RSP_CAPABILITY + "\",\"gear_plugin_version\":0,\"health_version\":" + (healthInstalled ? healthVersionCode : -1)
            + ",\"message_feature\":\"{\\\"notification\\\":true,\\\"storeLink\\\":true,\\\"tileViewer\\\":true}\",\"os\":\"android\","
            + "\"receiver\":\"wearable\",\"sender\":\"wearable_manager\",\"status\":\"" + (healthInstalled ? "installed" : "uninstalled") + "\"}";
    }

    // ---------------------------------------------------------------- tile summary
    public static String tileRequest() {
        return "{\"action_message_type\":\"" + REQ_ACTION + "\",\"action_message_feature\":\"" + TILE
            + "\",\"data\":{\"message_info\":{\"action\":\"REQUEST_DATA\",\"version\":1000}},\"timeStamp\":0}";
    }
    public static String tileResult(boolean ok) {
        return "{\"action_message_type\":\"" + RES_ACTION + "\",\"action_message_feature\":\"" + TILE
            + "\",\"action_message_result\":\"" + (ok ? "completed" : "bad_request") + "\",\"timeStamp\":0}";
    }
    public static boolean isTileRequestFromWatch(String json) {
        try { JSONObject o = new JSONObject(json); return REQ_ACTION.equals(o.optString(K_ACTION)) && TILE.equals(o.optString("action_message_feature")); }
        catch (Exception e) { return false; }
    }

    public static final class Exercise { public String id; public long startMs, endMs, durationMs; public int offsetMs, type, count; public double calories, distance; }
    public static final class Summary {
        public long timeMs; public int offsetMs, steps = -1, stepGoal, floors = -1, lastHeartRate = -1, calories = -1; public long sleepMs = -1;
        public String distanceUnit; public final List<Exercise> exercises = new ArrayList<>();
    }
    /** ActionMessage data.summary_data[0] (WearableSummaryActivity semantics). null if absent. */
    public static Summary parseSummary(String json) {
        try {
            JSONObject o = new JSONObject(json), d = o.optJSONObject("data"); if (d == null) return null;
            JSONArray arr = d.optJSONArray("summary_data"); if (arr == null || arr.length() == 0) return null;
            JSONObject s = arr.getJSONObject(0); Summary r = new Summary();
            r.timeMs = s.optLong("time"); r.offsetMs = s.optInt("time_offset");
            JSONObject st = s.optJSONObject("steps"); if (st != null) { r.steps = st.optInt("steps", -1); r.stepGoal = st.optInt("goal"); }
            JSONObject fl = s.optJSONObject("floor"); if (fl != null) r.floors = fl.optInt("floors", -1);
            r.lastHeartRate = s.optInt("hrm_last_value", -1); r.sleepMs = s.optLong("sleep_duration", -1); r.calories = s.optInt("sum_calorie", -1);
            JSONObject u = s.optJSONObject("units"); if (u != null) r.distanceUnit = u.optString("distance_unit", null);
            JSONArray ex = s.optJSONArray("exercise_results");
            if (ex != null) for (int i = 0; i < ex.length(); i++) {
                JSONObject e = ex.optJSONObject(i); if (e == null) continue;   // one bad entry mustn't lose the summary
                Exercise x = new Exercise();
                x.id = e.optString("id", null); x.startMs = e.optLong("start_time"); x.endMs = e.optLong("end_time"); x.offsetMs = e.optInt("time_offset");
                x.type = e.optInt("exercise_type"); x.calories = e.optDouble("calorie", 0); x.distance = e.optDouble("distance", 0);
                x.count = e.optInt("count"); x.durationMs = e.optLong("duration"); r.exercises.add(x);
            }
            return r;
        } catch (Exception e) { return null; }
    }
}

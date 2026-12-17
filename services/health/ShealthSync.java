package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Samsung Health's side of the Watch3 health sync (docs/services/health/SHEALTH-SIDE.md):
 * capability exchange, WearableMessage envelopes (type "DATA"), body codec, the
 * SYNC_REQUEST/SYNC_RESPONSE conversation, and table rows -> neutral records.
 * Pure Java + org.json; one instance per connected watch.
 */
public final class ShealthSync {
    public static final String SYNC_MANAGER = "com.samsung.android.app.shealth.wearable.syncmanager";
    public static final String NODE = "com.sec.android.app.shealth";
    public static final String T_STEPS = "com.samsung.shealth.tracker.pedometer_step_count", T_HR = "com.samsung.shealth.tracker.heart_rate",
        T_SLEEP = "com.samsung.shealth.sleep", T_STAGE = "com.samsung.health.sleep_stage", T_EXERCISE = "com.samsung.shealth.exercise",
        T_FLOORS = "com.samsung.health.floors_climbed", T_STRESS = "com.samsung.shealth.stress",
        T_SPO2 = "com.samsung.shealth.tracker.oxygen_saturation";   // a Watch3 sends this one (FINDINGS §71)

    // ---- negotiated per watch (from its capability)
    public double protocolVersion = 4.51, messageVersion = 5.03;
    /** The watch's protocol_version as sent (Samsung Health's "n"); below 4.51 the common sync is the older form. */
    public double watchProtocolVersion = 4.51;
    public boolean watchCompression, wmBodyKey = true, capabilityReceived, longTermSync;
    public String watchSyncAddress = "wearable", deviceType = "10050", deviceId;
    public long watchLastSyncTime = -1, phoneLastSyncTime;
    private int seq = 0;

    // ================================================================ capability
    /** Remember what the watch advertised (Samsung Health WearableDeviceCapability). */
    public void onCapability(String json) {
        try {
            JSONObject c = new JSONObject(json);
            watchProtocolVersion = c.optDouble("protocol_version", 4.51);
            protocolVersion = Math.min(4.51, watchProtocolVersion);
            if (c.has("device_type")) deviceType = String.valueOf(c.opt("device_type"));
            deviceId = c.optString("device_id", deviceId);
            JSONObject wm = obj(c, "wearable_message"), pf = obj(c, "protocol_feature");
            if (wm != null) { messageVersion = Math.min(5.03, wm.optDouble("message_version", 5.03)); watchCompression = wm.optBoolean("message_compression", false); }
            else {
                // No wearable_message (older watches): Samsung Health uses protocol_version as the message
                // version and protocol_feature.compression (WearableDeviceCapability.K / compression).
                messageVersion = Math.min(5.03, watchProtocolVersion);
                watchCompression = pf != null && "true".equalsIgnoreCase(String.valueOf(pf.opt("compression")));
            }
            if (pf != null) wmBodyKey = !"false".equals(String.valueOf(pf.opt("wm_body_key")));
            longTermSync = pf != null && "true".equalsIgnoreCase(String.valueOf(pf.opt("long_term_sync")));
            JSONObject sa = obj(c, "sync_address");
            if (sa != null && sa.has("common_sync")) watchSyncAddress = sa.optString("common_sync", watchSyncAddress);
            capabilityReceived = true;
        } catch (Exception ignored) {}
    }
    /** Sub-objects may be nested objects or JSON strings (Samsung re-parses with getString). */
    static JSONObject obj(JSONObject o, String k) {
        Object v = o.opt(k);
        if (v instanceof JSONObject) return (JSONObject) v;
        if (v instanceof String) try { return new JSONObject((String) v); } catch (Exception e) { return null; }
        return null;
    }

    /** Samsung Health's RESPONSE_CAPABILITY (W/capability/a.java builder). */
    public static String capabilityResponse(int shealthVersion, int sdkInt, String countryIso) { return capabilityResponse(shealthVersion, sdkInt, countryIso, false); }
    /** cycle: announce cycle tracking (tracker_feature.cycle_message, CycleSync), which the watch's Women's Health needs. */
    public static String capabilityResponse(int shealthVersion, int sdkInt, String countryIso, boolean cycle) {
        try {
            JSONObject c = new JSONObject();
            c.put("protocol_version", 4.51); c.put("shealth_version", shealthVersion);
            c.put("message_type", "com.samsung.android.app.shealth.RESPONSE_CAPABILITY");
            c.put("capability_type", "com.samsung.shealth.RESPONSE_CAPABILITY");
            c.put("sender", "shealth"); c.put("receiver", "wearable");
            c.put("binning", new JSONObject().put("pedometer", 4));
            c.put("protocol_feature", new JSONObject().put("wearable_messaging", true).put("compression", true).put("sync_duration", 30)
                    .put("wm_chunk_size", 10000).put("blob_compression", true));
            c.put("compression", new JSONObject().put("format", "gzip"));
            c.put("sync_address", new JSONObject().put("common_sync", SYNC_MANAGER));
            JSONObject tf = new JSONObject();
            tf.put("goal_support", new JSONObject().put("pedometer", 1).put("floor", 1).put("water", 0));
            tf.put("goal_backsync", new JSONObject()
                    .put("pedometer", new JSONObject().put("back_sync_support", true).put("default_target", 6000))
                    .put("floor", new JSONObject().put("back_sync_support", true).put("default_target", 10))
                    .put("water", new JSONObject().put("back_sync_support", true).put("default_target", 8)));
            tf.put("pedometer_sync", new JSONObject().put("support_wearable_all_step", true));
            tf.put("sleep_message", new JSONObject().put("sleep_message_version", 1001));
            tf.put("wm_caloric_balance", new JSONObject().put("formula", "dcn"));
            tf.put("daily_activity", new JSONObject().put("support", false));
            tf.put("gear_plugin_version", -1);        // Samsung Health: the gearoplugin package's versionCode, -1 when not installed (a.java:86-87)
            if (cycle) tf.put("cycle_message", CycleSync.capability());
            // "Show on phone": the screens the watch may ask the phone to open (Samsung Health lists its
            // own in both places, c50/c.java and c50/d.java). Only the cycle survey, which opens the
            // period picker; announced in both places, as the watch stores one support flag and list.
            if (cycle) tf.put("launch_support", launchSupport());
            c.put("tracker_feature", tf);
            c.put("config", new JSONObject().put("os", "android").put("os_version", String.valueOf(sdkInt)).put("country_iso", countryIso == null ? "" : countryIso));
            c.put("wearable_message", new JSONObject().put("message_version", 5.03).put("message_support", true).put("message_compression", true)
                    .put("message_compression_format", "gzip").put("message_size", 10000));
            if (cycle) c.put("launch_support", launchSupport());
            return c.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ================================================================ "show on phone"
    /** The watch's launch requests go to this receiver (Samsung Health's WearableLaunchManagerReceiver). */
    public static final String LAUNCH_RECEIVER = "com.samsung.android.app.shealth.wearable.launch";
    /** The one target Watch Bridge opens: the cycle survey, as the period picker. */
    public static final String TARGET_CYCLE_SURVEY = "tracker.cycle.survey";
    /** Samsung Health's answers (WearableLaunchManager). ILLEGAL_STATE: it won't open (Samsung on Android 10+). */
    public static final String LAUNCH_SUCCESS = "{\"result\": \"SUCCESS\"}", LAUNCH_ILLEGAL_ARGUMENT = "{\"result\": \"ILLEGAL_ARGUMENT\"}",
            LAUNCH_ILLEGAL_STATE = "{\"result\": \"ILLEGAL_STATE\"}";
    static JSONObject launchSupport() throws JSONException {
        return new JSONObject().put("support", true).put("target_list", TARGET_CYCLE_SURVEY);
    }
    public static boolean isLaunchRequest(Envelope e) { return e != null && e.receiver != null && e.receiver.endsWith(".wearable.launch"); }
    /** The target a launch body asks for (target_id), or null when Samsung Health would refuse it as
     *  ILLEGAL_ARGUMENT: device_id, action or target_id missing, or an action other than "view". */
    public static String launchTarget(String decodedBody) {
        try {
            JSONObject o = new JSONObject(decodedBody);
            if (o.isNull("device_id") || o.isNull("target_id") || !"view".equals(o.optString("action", null))) return null;
            return o.getString("target_id");
        } catch (Exception e) { return null; }
    }

    // ================================================================ body codec
    /** Samsung Health: compress when (v>=5.01 && watch advertised message_compression) or v<5.01 (sync layer). */
    public String encodeBody(String json) {
        boolean compress = messageVersion < 5.01 || watchCompression;
        if (!compress) return json;
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(json.getBytes(StandardCharsets.UTF_8)); }
            return Base64.getEncoder().encodeToString(o.toByteArray());
        } catch (IOException e) { return json; }
    }
    /** Try base64+gunzip, else the raw string (W/message/g.java). */
    public static String decodeBody(String body) {
        if (body == null) return "";
        String t = body.trim();
        if (t.startsWith("{") || t.startsWith("[")) return t;
        try {
            byte[] z = Base64.getDecoder().decode(t);
            try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(z))) {
                ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
                while ((n = g.read(b)) > 0) { o.write(b, 0, n); if (o.size() > 32 << 20) return body; }
                return o.toString("UTF-8");
            }
        } catch (Exception e) { return body; }
    }

    // ================================================================ envelopes
    public static final class Envelope { public String message, sender, receiver, device, type, body; public double version; public int seq; }
    public static Envelope parseEnvelope(String json) {
        try {
            JSONObject o = new JSONObject(json); Envelope e = new Envelope();
            e.message = o.optString("message"); e.sender = o.optString("sender", null); e.receiver = o.optString("receiver", null);
            e.device = o.isNull("device") ? null : String.valueOf(o.opt("device")); e.type = o.optString("type", null);
            // sequence_num is an int > 0 (HEALTH-WIRE.md 1.3); anything else is 0, not a wrapped value
            long sq = o.optLong("sequence_num"); e.seq = sq > 0 && sq <= Integer.MAX_VALUE ? (int) sq : 0;
            e.version = o.optDouble("version", 0); e.body = o.optString("body", "");
            return e;
        } catch (Exception ex) { return null; }
    }
    public static final String REMOTE_REQUEST = "com.samsung.android.shealth.REMOTE_REQUEST",
        REMOTE_RESPONSE = "com.samsung.android.shealth.REMOTE_RESPONSE";
    /** The fields the plugin serializes toward the watch (WearableMessageManager:233-242). For message
     *  version exactly 4.01 (older watches) the plugin renames REQUEST to REMOTE_REQUEST and anything
     *  else to REMOTE_RESPONSE (HEALTH-WIRE.md 1.3, WearableMessageManager:120-126). */
    static String envelope(String message, String sender, String receiver, double version, String device, int seq, String type, String body) {
        if (Math.abs(version - 4.01) < 1e-4) message = "REQUEST".equals(message) ? REMOTE_REQUEST : REMOTE_RESPONSE;
        try {
            return new JSONObject().put("message", message).put("sender", sender).put("receiver", receiver).put("version", version)
                .put("device", device).put("sequence_num", seq).put("type", type).put("body", body).toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    /** RESPONSE: swap sender/receiver, echo seq/type/version/device. */
    public String response(Envelope req, String bodyJson) {
        return envelope("RESPONSE", req.receiver != null ? req.receiver : SYNC_MANAGER, req.sender != null ? req.sender : watchSyncAddress,
                req.version > 0 ? req.version : messageVersion, req.device != null ? req.device : deviceType, req.seq, req.type != null ? req.type : "DATA",
                encodeBody(bodyJson));
    }
    public static final String GEAR_S2_SYNC_MANAGER = "com.samsung.tizengear.app.shealth.wearable.syncmanager";
    /** Below protocol 4.51 Samsung Health sends the watch no REQUEST_DATA (PROTOCOL_NOT_SUPPORT) and
     *  no requests at all below 4.01; it only answers the watch's SYNC_DATA (sync/m.java). */
    public boolean phoneRequestsSupported() { return watchProtocolVersion >= 4.51; }
    /** Phone REQUEST (e.g. REQUEST_DATA to start a sync). */
    public synchronized String request(String bodyJson) {
        seq = seq >= Integer.MAX_VALUE - 1 ? 1 : seq + 1;
        // Samsung Health hard-codes the Gear S2's (device type 10032) receiver and ignores sync_address (sync/m.java j()).
        String to = "10032".equals(deviceType) ? GEAR_S2_SYNC_MANAGER : watchSyncAddress;
        return envelope("REQUEST", SYNC_MANAGER, to, messageVersion, deviceType, seq, "DATA", encodeBody(bodyJson));
    }

    // ================================================================ sync bodies
    private JSONObject deviceInfo(String phoneModel) throws Exception {
        return new JSONObject().put("device", phoneModel).put("device_type", 0).put("version", 4.51).put("last_sync_time", phoneLastSyncTime);
    }
    private String wrap(String key, JSONArray parts) throws Exception {
        return wmBodyKey ? new JSONObject().put(key, parts).toString() : parts.toString();
    }
    public String requestDataBody(String phoneModel) {
        try {
            JSONArray a = new JSONArray().put(new JSONObject().put("device_info", new JSONArray().put(deviceInfo(phoneModel))))
                .put(new JSONObject().put("message_info", new JSONArray().put(new JSONObject().put("action", "REQUEST_DATA"))));
            return wrap("SYNC_REQUEST", a);
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    /** Our (empty) SYNC_DATA after the watch asks REQUEST_DATA: nothing from the phone, last chunk. */
    public String emptySyncDataBody(String phoneModel, long now) { return syncDataBody(phoneModel, now, null, null); }
    /**
     * Tables the phone sends the watch (cycle tracking), set by the app; null or empty: none.
     * They go in every SYNC_DATA the phone sends after the watch's REQUEST_DATA.
     */
    public volatile Map<String, JSONArray> phoneTables;
    /** Our SYNC_DATA with tables (null: none); modules = request_module_list ("CYCLE" after a cycle change), or null. */
    public String syncDataBody(String phoneModel, long now, Map<String, JSONArray> tables, String modules) {
        try {
            JSONObject di = deviceInfo(phoneModel).put("start_time", now).put("end_time", now).put("is_last_chunk", true);
            JSONObject mi = new JSONObject().put("action", "SYNC_DATA");
            if (modules != null) { di.put("request_module_list", modules); mi.put("request_module_list", modules); }
            JSONArray a = new JSONArray().put(new JSONObject().put("device_info", new JSONArray().put(di)))
                .put(new JSONObject().put("message_info", new JSONArray().put(mi)));
            if (tables != null) for (Map.Entry<String, JSONArray> t : tables.entrySet()) a.put(new JSONObject().put(t.getKey(), t.getValue()));
            return wrap("SYNC_REQUEST", a);
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    String responseBody(String action, String result, String phoneModel) {
        try {
            JSONArray a = new JSONArray().put(new JSONObject().put("device_info", new JSONArray().put(deviceInfo(phoneModel))))
                .put(new JSONObject().put("message_info", new JSONArray().put(new JSONObject().put("action", action).put("result", result))));
            return wrap("SYNC_RESPONSE", a);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** One decoded watch SYNC_REQUEST / SYNC_RESPONSE. */
    public static final class Sync {
        public String action, result; public boolean lastChunk = true; public long startTime, endTime, lastSyncTime = -1;
        public final Map<String, List<JSONObject>> tables = new LinkedHashMap<>();
        public final List<JSONObject> deleted = new ArrayList<>();
    }
    public static Sync parseSyncBody(String decoded) {
        try {
            String t = decoded.trim(); JSONArray parts;
            if (t.startsWith("[")) parts = new JSONArray(t);
            else { JSONObject o = new JSONObject(t); parts = o.optJSONArray("SYNC_REQUEST"); if (parts == null) parts = o.optJSONArray("SYNC_RESPONSE"); }
            if (parts == null) return null;
            Sync s = new Sync();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i); if (p == null) continue;
                for (Iterator<String> it = p.keys(); it.hasNext(); ) {
                    String k = it.next(); JSONArray rows = p.optJSONArray(k); if (rows == null) continue;
                    if (k.equals("device_info")) {
                        JSONObject d = rows.optJSONObject(0); if (d == null) continue;
                        s.lastChunk = d.optBoolean("is_last_chunk", true); s.startTime = d.optLong("start_time"); s.endTime = d.optLong("end_time");
                        if (d.has("last_sync_time")) s.lastSyncTime = d.optLong("last_sync_time");
                    } else if (k.equals("message_info")) {
                        JSONObject m = rows.optJSONObject(0); if (m != null) { s.action = m.optString("action", null); s.result = m.optString("result", null); }
                    } else if (k.equals("deleted_data")) { for (int j = 0; j < rows.length(); j++) if (rows.optJSONObject(j) != null) s.deleted.add(rows.optJSONObject(j)); }
                    else { List<JSONObject> l = s.tables.computeIfAbsent(k, x -> new ArrayList<>()); for (int j = 0; j < rows.length(); j++) if (rows.optJSONObject(j) != null) l.add(rows.optJSONObject(j)); }
                }
            }
            return s;
        } catch (Exception e) { return null; }
    }

    /** Result of handling one watch REQUEST. */
    /** refused: the watch can't sync this way (older protocol without long_term_sync): no reply, nothing stored. */
    public static final class Handled { public String responseEnvelope, followUpRequest; public Sync sync; public boolean syncComplete, refused; }
    /** Answer a watch DATA REQUEST (SYNC_DATA / REQUEST_DATA / CHECK_STATUS / LOG_DATA) — always SUCCESS, as Samsung Health. */
    public Handled onWatchRequest(Envelope req, String phoneModel, long now) {
        Handled h = new Handled();
        boolean older = watchProtocolVersion < 4.51;
        // Below 4.51 Samsung Health syncs only if the watch has protocol_feature.long_term_sync; otherwise it
        // stops before storing anything ("CommonSync is not support", sync/m.java n()), with no reply.
        if (older && !longTermSync) { h.refused = true; return h; }
        Sync s = parseSyncBody(decodeBody(req.body));
        h.sync = s;
        // Below 4.51 every request is SYNC_DATA (no message_info action) and the reply is just the result
        // string: {"SYNC_RESPONSE":"SUCCESS_REQUEST"} (sync/m.java m(), i(), l()).
        String action = older ? "SYNC_DATA" : s != null && s.action != null ? s.action : "SYNC_DATA";
        if (s != null && s.lastSyncTime >= 0) watchLastSyncTime = s.lastSyncTime;
        h.responseEnvelope = response(req, older ? olderResponseBody(s == null ? "PARSING_ERROR" : "SUCCESS_REQUEST")
                                                 : responseBody(action, s == null ? "PARSING_ERROR" : "SUCCESS", phoneModel));
        if (s != null && "SYNC_DATA".equals(action) && s.lastChunk) h.syncComplete = true;
        if (!older && s != null && "REQUEST_DATA".equals(action)) h.followUpRequest = request(syncDataBody(phoneModel, now, phoneTables, null));   // Samsung follows with its SYNC_DATA
        return h;
    }
    /** The watch's RESPONSE to one of our REQUESTs. When it accepts our SYNC_DATA, Samsung Health keeps
     *  the time as its last sync time (W/sync/h.java:746-751) and sends it from then on; with 0 the
     *  watch takes the phone for a reset one and resends 30 days every time (SHEALTH-SIDE.md 2.5).
     *  Returns true when phoneLastSyncTime was set to now. */
    public boolean onWatchResponse(Envelope res, long now) {
        if (res == null) return false;
        Sync s = parseSyncBody(decodeBody(res.body));
        if (s == null || !"SYNC_DATA".equals(s.action) || !"SUCCESS".equals(s.result)) return false;
        phoneLastSyncTime = now;
        return true;
    }

    /** A watch feature's own message (sleep start/stop, cycle, sound relay): a JSON object naming
     *  itself in "message", sent to Samsung Health's feature handlers, not to the sync. Its "message"
     *  value, or null for anything else (sync bodies have no such key). */
    public static String featureMessage(Envelope e) {
        if (e == null) return null;
        try {
            String b = decodeBody(e.body).trim();
            if (!b.startsWith("{")) return null;
            JSONObject o = new JSONObject(b);
            if (o.has("SYNC_REQUEST") || o.has("SYNC_RESPONSE")) return null;
            String m = o.optString("message", null);
            return m == null || m.isEmpty() ? null : m;
        } catch (Exception ex) { return null; }
    }
    /** The watch's sleep notice: {"message":"sleep_request","action":"notify_status","status":"start|stop",
     *  "has_sleep":0|1} (watch log, SleepFeatureController); "sleep start", "sleep stop (has sleep 1)"
     *  for the log, or null for another message. */
    public static String sleepNotice(Envelope e) {
        if (!"sleep_request".equals(featureMessage(e))) return null;
        try {
            JSONObject o = new JSONObject(decodeBody(e.body).trim());
            String st = o.optString("status", "?");
            return "sleep " + st + (o.has("has_sleep") ? " (has sleep " + o.opt("has_sleep") + ")" : "");
        } catch (Exception ex) { return null; }
    }

    /** Protocol below 4.51: {"SYNC_RESPONSE":"<result>"}, or the bare string when wm_body_key is false. */
    String olderResponseBody(String result) {
        try { return wmBodyKey ? new JSONObject().put("SYNC_RESPONSE", result).toString() : result; }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    // ================================================================ rows -> records
    public enum Kind { STEPS, DISTANCE, ACTIVE_CALORIES, HEART_RATE, SLEEP, EXERCISE, FLOORS, STRESS, OXYGEN }
    /** Neutral record; id = the watch row's datauuid (+ suffix) for Health Connect upsert. */
    public static final class Rec {
        public Kind kind; public String id; public long start, end; public int offsetMs; public double value; public int exerciseType;
        public final List<long[]> samples = new ArrayList<>();      // HR: {timeMs, bpm}; sleep: {start, end, stage}
        @Override public String toString() { return kind + " " + id + " " + start + ".." + end + " v=" + value + " n=" + samples.size(); }
    }
    public static List<Rec> records(Sync s) {
        List<Rec> out = new ArrayList<>();
        if (s == null) return out;
        Map<String, Rec> sleeps = new LinkedHashMap<>();
        for (Map.Entry<String, List<JSONObject>> t : s.tables.entrySet()) {
            for (JSONObject r : t.getValue()) {
                String id = r.optString("datauuid", null); if (id == null || id.isEmpty()) id = t.getKey() + ":" + r.optLong("start_time");
                long st = r.optLong("start_time"), en = r.optLong("end_time", st); int off = r.optInt("time_offset");
                switch (t.getKey()) {
                    case T_STEPS: {
                        // Samsung Health's manifest ranges (SHEALTH-SIDE.md): it rejects rows outside them.
                        long c = r.optLong("count"); if (c > 0 && c <= 12000) out.add(rec(Kind.STEPS, id, st, en, off, c));
                        double d = r.optDouble("distance", 0); if (d > 0 && d <= 18000) out.add(rec(Kind.DISTANCE, id + "#d", st, en, off, d));
                        double k = r.optDouble("calorie", 0); if (k > 0) out.add(rec(Kind.ACTIVE_CALORIES, id + "#c", st, en, off, k));
                        break;
                    }
                    case T_HR: {
                        Rec h = rec(Kind.HEART_RATE, id, st, en, off, r.optDouble("heart_rate", 0));
                        JSONArray bins = blobArray(r.opt("binning_data"));
                        if (bins != null) for (int i = 0; i < bins.length(); i++) {
                            JSONObject b = bins.optJSONObject(i); if (b == null) continue;
                            double bpm = b.optDouble("heart_rate", 0); if (bpm > 0 && bpm <= 300) h.samples.add(new long[]{ b.optLong("start_time", st), Math.round(bpm) });
                        }
                        if (h.samples.isEmpty() && h.value > 0 && h.value <= 300) h.samples.add(new long[]{ st, Math.round(h.value) });
                        if (!h.samples.isEmpty()) out.add(h);
                        break;
                    }
                    case T_SLEEP: {
                        // Stage rows may come first (no order in the body): fill in the record they started.
                        Rec z = sleeps.get(id);
                        if (z == null) { z = rec(Kind.SLEEP, id, st, en, off, 0); sleeps.put(id, z); out.add(z); }
                        z.value = r.optDouble("sleep_score", 0); z.offsetMs = off;
                        z.start = Math.min(z.start, st); z.end = Math.max(z.end, Math.max(en, st));
                        break;
                    }
                    case T_STAGE: {
                        String sid = r.optString("sleep_id", null); int stage = r.optInt("stage");
                        Rec z = sid == null ? null : sleeps.get(sid);
                        if (z == null && sid != null) { z = rec(Kind.SLEEP, sid, st, en, off, 0); sleeps.put(sid, z); out.add(z); }
                        if (z != null) { z.samples.add(new long[]{ st, en, stage }); z.start = Math.min(z.start, st); z.end = Math.max(z.end, en); }
                        break;
                    }
                    case T_EXERCISE: {
                        Rec x = rec(Kind.EXERCISE, id, st, en, off, r.optDouble("calorie", 0)); x.exerciseType = r.optInt("exercise_type"); out.add(x);
                        double d = r.optDouble("distance", 0); if (d > 0) out.add(rec(Kind.DISTANCE, id + "#d", st, en, off, d));
                        break;
                    }
                    case T_FLOORS: { double f = r.optDouble("floor", 0); if (f > 0 && f <= 10000) out.add(rec(Kind.FLOORS, id, st, en, off, f)); break; }
                    case T_STRESS: out.add(rec(Kind.STRESS, id, st, en, off, r.optDouble("score", 0))); break;
                    case T_SPO2: { double v = r.optDouble("spo2", 0); if (v > 0 && v <= 100) out.add(rec(Kind.OXYGEN, id, st, en, off, v)); break; }   // manifest: float 0..100
                    default: break;                                    // other tables: kept raw by the app
                }
            }
        }
        return out;
    }
    private static Rec rec(Kind k, String id, long st, long en, int off, double v) {
        Rec r = new Rec(); r.kind = k; r.id = id; r.start = st; r.end = Math.max(en, st); r.offsetMs = off; r.value = v; return r;
    }
    /** Blobs: base64(gzip(JSON)) when blob_compression, else plain JSON (string) or an inline array. */
    static JSONArray blobArray(Object v) {
        if (v instanceof JSONArray) return (JSONArray) v;
        if (!(v instanceof String)) return null;
        String s = decodeBody((String) v);
        try { return new JSONArray(s.trim()); } catch (Exception e) { return null; }
    }
}

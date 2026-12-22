package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The ECG service between a Tizen watch's ECG app and the phone (docs/services/ECG.md). On the watch
 * the ECG app records; on Samsung phones "Samsung Health Monitor" is the other end. Plain JSON
 * over SAP profile /app/health/samd/ecg (channel 992; the phone is the consumer).
 *
 * Every message is an envelope {message, sender, receiver, version, sequence_num, type, body} whose
 * body is a JSON object, gzip-compressed and Base64-encoded. type "MESSAGE" carries control
 * messages {type, action, data, result}; any other type carries data sync (SYNC_DATA) with
 * recordings. Pure Java; no Android.
 */
public final class EcgProtocol {
    public static final String PROFILE = "/app/health/samd/ecg";
    public static final int CHANNEL = 992;
    public static final String PHONE_ID = "com.samsung.mobile.app.health.samd.ecg.common";
    public static final String WATCH_ID = "com.samsung.wearable.app.health.samd.ecg.common";
    public static final String DATA_TYPE = "com.samsung.health.ecg";
    public static final String REQUEST = "REQUEST", RESPONSE = "RESPONSE", MESSAGE = "MESSAGE", SYNC_DATA = "SYNC_DATA";
    private EcgProtocol() {}

    // ---------------------------------------------------------------- envelope
    public static final class Envelope {
        public String message = REQUEST, sender = PHONE_ID, receiver = WATCH_ID, type = MESSAGE;
        public double version = 0.1;
        public int seq;
        public JSONObject body = new JSONObject();

        /** Why the body could not be unpacked (the kind of error), or null. */
        public String bodyError;
        public boolean isControl() { return MESSAGE.equals(type); }
        public boolean isRequest() { return REQUEST.equals(message); }

        public byte[] toBytes() {
            try {
                JSONObject o = new JSONObject();
                o.put("message", message).put("sender", sender).put("receiver", receiver).put("version", version)
                 .put("sequence_num", seq).put("type", type)
                 .put("body", Base64.getEncoder().encodeToString(gzip(body.toString().getBytes(StandardCharsets.UTF_8))));
                return o.toString().getBytes(StandardCharsets.UTF_8);
            } catch (Exception e) { throw new IllegalStateException(e); }
        }

        /** null if it isn't an envelope. A body that doesn't decode becomes {} (as Samsung's app). */
        public static Envelope parse(byte[] raw) {
            try {
                JSONObject o = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                Envelope e = new Envelope();
                e.message = o.optString("message", ""); e.sender = o.optString("sender", ""); e.receiver = o.optString("receiver", "");
                e.version = o.optDouble("version", 0.1); e.seq = o.optInt("sequence_num", 0); e.type = o.optString("type", "");
                e.body = new JSONObject();
                String b = o.optString("body", "");
                if (!b.isEmpty()) {
                    try {
                        byte[] bytes = Base64.getMimeDecoder().decode(b);
                        e.body = new JSONObject(new String(isGzip(bytes) ? gunzip(bytes) : bytes, StandardCharsets.UTF_8));
                    } catch (Exception x) { e.bodyError = x.getClass().getSimpleName(); }   // not its message: it can quote the body
                }
                return e;
            } catch (Exception notJson) { return null; }
        }

        /** The reply to this request: same sequence number, version and type, sender and receiver swapped. */
        public Envelope reply(JSONObject replyBody) {
            Envelope r = new Envelope();
            r.message = RESPONSE; r.sender = receiver; r.receiver = sender; r.version = version; r.seq = seq; r.type = type;
            r.body = replyBody;
            return r;
        }
    }

    /** A control request or response body {type, action, data, result}. */
    public static JSONObject control(String type, String action, JSONObject data) {
        try { return new JSONObject().put("type", type).put("action", action).put("data", data == null ? new JSONObject() : data).put("result", ""); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static String action(Envelope e) { return e.body.optString("action", ""); }
    public static JSONObject data(Envelope e) { JSONObject d = e.body.optJSONObject("data"); return d == null ? new JSONObject() : d; }

    /** A phone-initiated control request. */
    public static Envelope request(int seq, String action, JSONObject data) {
        Envelope e = new Envelope(); e.seq = seq; e.body = control("request", action, data); return e;
    }

    // ---------------------------------------------------------------- control messages
    /** What the watch says about itself in its "information" request. */
    public static final class WatchInfo {
        public String deviceId, deviceName, appVersion, wristPosition, systemWrist;
        public boolean termsAccepted;
        public static WatchInfo from(Envelope e) {
            JSONObject d = data(e);
            WatchInfo w = new WatchInfo();
            w.deviceId = d.optString("device_id", ""); w.deviceName = d.optString("device_name", "");
            w.appVersion = d.optString("app_version", ""); w.wristPosition = d.optString("wrist_position", "");
            w.systemWrist = d.optString("system_wrist", ""); w.termsAccepted = d.optBoolean("tnc", false);
            return w;
        }
    }

    /** The reply to the watch's "information" request (Samsung's ECGInformation): our app version, and
     *  reset=true tells the watch to forget its own onboarding (we never ask for that). */
    public static Envelope informationResponse(Envelope request, String ecgAppVersion) {
        try {
            JSONObject data = new JSONObject().put("ecg_app_version", ecgAppVersion).put("reset", false);
            return request.reply(control("response", "information", data));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** The user accepted the ECG terms on the phone: the watch's ECG app may then record. */
    public static Envelope termsAccepted(int seq) {
        try { return request(seq, "terms_and_condition", new JSONObject().put("status", "complete")); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** Which wrist the watch is on ("left"/"right"), when the watch has none set yet. */
    public static Envelope onboarding(int seq, boolean left) {
        try { return request(seq, "onboarding", new JSONObject().put("wrist_position", left ? "left" : "right")); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** The user's date of birth; the ECG feature is for adults 22 and older (is_valid_profile). Month 0-11. */
    public static Envelope profileUpdate(int seq, int birthYear, int birthMonth0, int birthDay, boolean validProfile) {
        try {
            return request(seq, "update", new JSONObject().put("is_valid_profile", validProfile)
                .put("birth_year", birthYear).put("birth_month", birthMonth0).put("birth_date", birthDay));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** 22 or older on the given day (Samsung's rule: DOB + 22 years <= today). Months 0-11. */
    public static boolean oldEnough(int birthYear, int birthMonth0, int birthDay, int year, int month0, int day) {
        int y = birthYear + 22;
        if (y != year) return y < year;
        if (birthMonth0 != month0) return birthMonth0 < month0;
        return birthDay <= day;
    }

    // ---------------------------------------------------------------- data sync
    /** For the log: a message whose content could not be unpacked (a recording may be missing). */
    public static String damaged(Envelope e, byte[] m) {
        return "damaged " + e.message + " type " + e.type + " seq " + e.seq + " from the watch, not read (" + m.length + " bytes, " + e.bodyError + ")";
    }
    public static boolean isSync(Envelope e) {
        JSONObject mi = e.body.optJSONObject("message_info");
        return !e.isControl() && mi != null && SYNC_DATA.equals(mi.optString("action"));
    }

    /** One recording as the watch sends it (Samsung's ElectroCardioGramData + EcgChartData). */
    public static final class Recording {
        public String uuid, deviceUuid, symptoms, appVersion, comment;
        public long startTime, createTime, updateTime, timeOffset;
        public double sampleRate;
        public int avgHeartRate, classification;
        public double[] samples = new double[0];      // the waveform: "report" -> "value", in mV
        public JSONObject raw;                         // the record as received (kept for export)
    }

    /** The recordings in a SYNC_DATA request: body.data = [ { "com.samsung.health.ecg": [records] }, ... ]. */
    public static List<Recording> recordings(Envelope e) {
        List<Recording> out = new ArrayList<>();
        JSONArray data = e.body.optJSONArray("data");
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject item = data.optJSONObject(i);
            JSONArray recs = item == null ? null : item.optJSONArray(DATA_TYPE);
            if (recs == null) continue;
            for (int j = 0; j < recs.length(); j++) {
                JSONObject r = recs.optJSONObject(j);
                if (r != null) out.add(recording(r));
            }
        }
        return out;
    }
    public static Recording recording(JSONObject r) {
        Recording x = new Recording();
        x.raw = r;
        x.uuid = r.optString("datauuid", ""); x.deviceUuid = r.optString("deviceuuid", "");
        x.startTime = r.optLong("start_time", 0); x.createTime = r.optLong("create_time", 0);
        x.updateTime = r.optLong("update_time", 0); x.timeOffset = r.optLong("time_offset", 0);
        x.sampleRate = r.optDouble("sample_rate", 0); x.avgHeartRate = r.optInt("avg_hr", 0);
        x.classification = r.optInt("classification", -1);
        x.symptoms = r.optString("symptoms", ""); x.appVersion = r.optString("ecg_app_version", ""); x.comment = r.optString("comment", "");
        x.samples = samples(r.opt("report"));
        return x;
    }
    /** "report" is a JSON string (or object) whose "value" is the sample array; tolerant of either form. */
    static double[] samples(Object report) {
        try {
            JSONObject rep = report instanceof JSONObject ? (JSONObject) report
                           : report instanceof String && !((String) report).isEmpty() ? new JSONObject((String) report) : null;
            if (rep == null) return new double[0];
            Object v = rep.opt("value");
            JSONArray a = v instanceof JSONArray ? (JSONArray) v : v instanceof String ? new JSONArray((String) v) : null;
            if (a == null) return new double[0];
            double[] s = new double[a.length()];
            for (int i = 0; i < s.length; i++) s[i] = a.optDouble(i, 0);
            return s;
        } catch (Exception e) { return new double[0]; }
    }

    /** The phone's reply to a SYNC_DATA request (Samsung's DataSync response). */
    public static Envelope syncResponse(Envelope request, boolean ok, String phoneModel, String appVersion, long now) {
        try {
            JSONObject mi = request.body.optJSONObject("message_info");
            JSONObject b = new JSONObject();
            b.put("message_info", new JSONObject().put("action", SYNC_DATA).put("type", RESPONSE)
                .put("id", mi == null ? 0 : mi.optInt("id", 0)).put("result", ok ? "SUCCESS" : "FAIL"));
            b.put("device_info", new JSONObject().put("device", phoneModel).put("device_type", 0)
                .put("version", appVersion).put("last_sync_time", now).put("is_last_sync", true));
            return request.reply(b);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Samsung's own label for a classification code (shown as the watch's result, never re-interpreted). */
    public static String classificationName(int c) {
        switch (c) {
            case 0: return "Poor recording";
            case 1: return "Sinus rhythm";
            case 2: return "AFib";
            case 3: return "Inconclusive";
            case 11: return "Sinus rhythm, high heart rate";
            case 12: return "AFib, high heart rate";
            default: return "Unknown (" + c + ")";
        }
    }

    // ---------------------------------------------------------------- the phone's side of the conversation
    /**
     * What the phone does with each message from the watch (as Samsung Health Monitor, ECG.md):
     * "information" -> reply, terms accepted, profile, wrist if unset; SYNC_DATA -> store, reply.
     * Nothing is answered unless the host says the user consented.
     */
    public static final class Phone {
        public interface Host {
            /** ECG on, terms accepted, old enough. */
            boolean active();
            /** {year, month 0-11, day} or null. */
            int[] dob();
            boolean oldEnough();
            boolean leftWrist();
            /** Keep a recording; false if it was already kept. */
            boolean store(Recording r) throws Exception;
            void send(byte[] message);
            /** New recordings were stored (after the reply went out). */
            void received(List<Recording> added, List<Recording> all);
            String phoneModel();
            default void log(String m) {}
        }
        public static final String APP_VERSION = "1.5.3.011";      // Samsung Health Monitor's; the watch may check it
        public static final int APP_VERSION_CODE = 1503011;         // its versionCode
        /** The phone app the watch's ECG and blood-pressure apps look for (mgr_validate_hostpackage_req). */
        public static final String PACKAGE = "com.samsung.android.shealthmonitor";
        private final Host host;
        private final AtomicInteger seq = new AtomicInteger(1);
        public Phone(Host host) { this.host = host; }

        public void onMessage(byte[] m) {
            if (!host.active()) { host.log("ECG is off; message ignored"); return; }
            Envelope e = Envelope.parse(m);
            if (e == null) { host.log("not an ECG envelope (" + m.length + " bytes)"); return; }
            if (e.bodyError != null) { host.log(damaged(e, m)); return; }   // not answered: the watch isn't told it arrived
            if (e.isControl()) control(e);
            else if (isSync(e)) sync(e);
            else host.log("unhandled " + e.message + " type " + e.type);
        }
        private void control(Envelope e) {
            String action = action(e);
            host.log(e.message + " " + action);
            if (!e.isRequest() || !"information".equals(action)) return;     // responses to ours: nothing to do
            WatchInfo w = WatchInfo.from(e);
            host.log("watch ECG app " + w.appVersion + ", terms on watch " + w.termsAccepted + ", wrist set " + !w.wristPosition.isEmpty());
            host.send(informationResponse(e, APP_VERSION).toBytes());
            host.send(termsAccepted(seq.getAndIncrement()).toBytes());
            int[] d = host.dob();
            if (d != null) host.send(profileUpdate(seq.getAndIncrement(), d[0], d[1], d[2], host.oldEnough()).toBytes());
            if (w.wristPosition.isEmpty()) host.send(onboarding(seq.getAndIncrement(), host.leftWrist()).toBytes());
        }
        private void sync(Envelope e) {
            List<Recording> recs = recordings(e), added = new ArrayList<>();
            boolean ok = true;
            for (Recording r : recs) {
                try { if (host.store(r)) added.add(r); }
                catch (Exception x) { ok = false; host.log("saving a recording: " + x); }
            }
            host.log("sync: " + recs.size() + " recording(s), " + added.size() + " new, saved " + ok);
            host.send(syncResponse(e, ok, host.phoneModel(), APP_VERSION, System.currentTimeMillis()).toBytes());
            if (!added.isEmpty()) host.received(added, recs);
        }
    }

    // ---------------------------------------------------------------- export
    /** The recording's start in its own time zone, ISO 8601 with offset (e.g. 2026-11-24T14:00:00+02:00). */
    public static String isoTime(long ms, long offsetMs) {
        ZoneOffset z = ZoneOffset.ofTotalSeconds((int) Math.max(-18 * 3600, Math.min(18 * 3600, offsetMs / 1000)));
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), z)
            .truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }
    public static double durationSeconds(Recording r) { return r.sampleRate > 0 ? r.samples.length / r.sampleRate : 0; }

    /** CSV: a few "key,value" lines about the recording, a blank line, then "time_s,mV" per sample. */
    public static String csv(Recording r) {
        StringBuilder b = new StringBuilder(r.samples.length * 16 + 512);
        b.append("Recorded,").append(isoTime(r.startTime, r.timeOffset)).append('\n');
        b.append("Classification (as reported by the watch),").append(csvField(classificationName(r.classification))).append('\n');
        b.append("Average heart rate (bpm),").append(r.avgHeartRate).append('\n');
        b.append("Sample rate (Hz),").append(fmt(r.sampleRate)).append('\n');
        b.append("Lead,I (watch)\n");
        if (!r.symptoms.isEmpty()) b.append("Symptoms,").append(csvField(r.symptoms)).append('\n');
        b.append("Watch ECG app version,").append(csvField(r.appVersion)).append('\n');
        b.append("Exported by,Watch Bridge (not a medical device)\n\n");
        b.append("time_s,mV\n");
        double dt = r.sampleRate > 0 ? 1 / r.sampleRate : 0;
        for (int i = 0; i < r.samples.length; i++)
            b.append(String.format(Locale.ROOT, "%.4f", i * dt)).append(',').append(fmt(r.samples[i])).append('\n');
        return b.toString();
    }
    static String csvField(String s) {
        return s.contains(",") || s.contains("\"") || s.contains("\n") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
    public static String fmt(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        return new BigDecimal(v).round(new MathContext(6)).stripTrailingZeros().toPlainString();
    }

    /** A FHIR R4 Observation for Health Connect's medical records (Android 16+): category vital-signs
     *  (accepted; "procedure" is rejected), LOINC 11524-6 EKG study, the waveform as SampledData in a
     *  lead-I component, the average heart rate as a component, and the watch's classification as text. */
    public static String fhirObservation(Recording r) {
        try {
            JSONObject coding = new JSONObject().put("system", "http://loinc.org").put("code", "11524-6").put("display", "EKG study");
            JSONObject o = new JSONObject().put("resourceType", "Observation").put("id", fhirId(r)).put("status", "final");
            o.put("category", new JSONArray().put(new JSONObject().put("coding", new JSONArray().put(new JSONObject()
                .put("system", "http://terminology.hl7.org/CodeSystem/observation-category").put("code", "vital-signs")))));
            o.put("code", new JSONObject().put("coding", new JSONArray().put(coding)).put("text", "ECG (single lead, watch)"));
            o.put("effectiveDateTime", isoTime(r.startTime, r.timeOffset));
            o.put("valueString", "Watch classification: " + classificationName(r.classification));
            JSONArray comp = new JSONArray();
            StringBuilder data = new StringBuilder(r.samples.length * 7);
            for (int i = 0; i < r.samples.length; i++) { if (i > 0) data.append(' '); data.append(fmt(r.samples[i])); }
            if (r.samples.length > 0 && r.sampleRate > 0)
                comp.put(new JSONObject()
                    .put("code", new JSONObject().put("coding", new JSONArray().put(new JSONObject()
                        .put("system", "urn:oid:2.16.840.1.113883.6.24").put("code", "131329").put("display", "MDC_ECG_ELEC_POTL_I"))))
                    .put("valueSampledData", new JSONObject()
                        .put("origin", new JSONObject().put("value", 0).put("unit", "mV").put("system", "http://unitsofmeasure.org").put("code", "mV"))
                        .put("period", 1000.0 / r.sampleRate).put("dimensions", 1).put("data", data.toString())));
            if (r.avgHeartRate > 0)
                comp.put(new JSONObject()
                    .put("code", new JSONObject().put("coding", new JSONArray().put(new JSONObject().put("system", "http://loinc.org").put("code", "8867-4").put("display", "Heart rate"))))
                    .put("valueQuantity", new JSONObject().put("value", r.avgHeartRate).put("unit", "/min").put("system", "http://unitsofmeasure.org").put("code", "/min")));
            if (comp.length() > 0) o.put("component", comp);
            return o.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** FHIR ids: [A-Za-z0-9-.]{1,64}; stable per recording so a second write replaces the first. */
    public static String fhirId(Recording r) {
        String base = r.uuid.isEmpty() ? Long.toString(r.startTime) : r.uuid;
        String id = "wb-ecg-" + base.replaceAll("[^A-Za-z0-9.-]", "-");
        return id.length() > 64 ? id.substring(0, 64) : id;
    }

    // ---------------------------------------------------------------- bytes
    static byte[] gzip(byte[] b) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) { g.write(b); }
        return bo.toByteArray();
    }
    static boolean isGzip(byte[] b) { return b.length > 2 && (b[0] & 0xFF) == 0x1f && (b[1] & 0xFF) == 0x8b; }
    static byte[] gunzip(byte[] b) throws Exception {
        try (GZIPInputStream g = new GZIPInputStream(new ByteArrayInputStream(b))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
            while ((n = g.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }
}

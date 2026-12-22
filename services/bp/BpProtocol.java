package io.github.nicosp.watchbridge.services;

import io.github.nicosp.watchbridge.services.EcgProtocol.Envelope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The watch's blood-pressure app (docs/services/BP.md), phone side, in place of Samsung Health Monitor.
 * BETA: protocol worked out from Samsung's phone app and the watch's strings, not yet tried on a real watch.
 *
 * SAP profile /app/health/samd/bp (channel 991; the phone is the consumer). The envelope is ECG's
 * (EcgProtocol.Envelope); BP has one id pair per part of the app: .common (information,
 * check_update), .measuring (terms, calibration) and .syncmanager (SYNC_DATA). Replies swap the
 * request's ids, so they need no care here.
 *
 * Calibration is the phone's to drive: 3 rounds, each a watch measurement taken while the user
 * measures with a cuff, then the cuff's values typed by the user. Watch Bridge never makes values
 * up and never interprets readings: it relays what the user typed and stores what the watch sent.
 */
public final class BpProtocol {
    public static final String PROFILE = "/app/health/samd/bp";
    public static final int CHANNEL = 991;
    public static final String PHONE = "com.samsung.mobile.app.health.samd.bp", WATCH = "com.samsung.wearable.app.health.samd.bp";
    public static final String COMMON = ".common", MEASURING = ".measuring", SYNC = ".syncmanager";
    public static final String TYPE_READING = "com.samsung.health.bp", TYPE_CALIBRATION = "com.samsung.health.bp.configuration";

    public static final String READY = "ready_calibration", START = "start_calibration", PREPARE = "prepare_calibration",
        UPDATE = "update_calibration", INITIAL = "initial_calibration", RE = "re_calibration", CANCEL = "cancel_calibration";
    public static final int ROUNDS = 3;
    /** Rounds 2 and 3 must finish within this time of round 1 (Samsung's phone app). */
    public static final long ROUND_WINDOW_MS = 30 * 60_000L;
    /** A calibration is valid this many days. */
    public static final int VALID_DAYS = 28;
    /** start_calibration's reply comes when the watch's measurement ends; other replies within 30 s. */
    public static final long START_TIMEOUT_MS = 120_000L, REPLY_TIMEOUT_MS = 30_000L;
    /** The cuff values Samsung's phone app accepts (mmHg). */
    public static final int SYS_MIN = 80, SYS_MAX = 170, DIA_MIN = 50, DIA_MAX = 110;
    private BpProtocol() {}

    public static boolean validCuff(int systolic, int diastolic) {
        return systolic >= SYS_MIN && systolic <= SYS_MAX && diastolic >= DIA_MIN && diastolic <= DIA_MAX && systolic > diastolic;
    }

    // ---------------------------------------------------------------- control messages
    /** A phone request on one part of the app (COMMON, MEASURING). */
    public static Envelope request(int seq, String part, String action, JSONObject data) {
        Envelope e = EcgProtocol.request(seq, action, data);
        e.sender = PHONE + part; e.receiver = WATCH + part;
        return e;
    }
    private static JSONObject obj(Object... kv) {
        try { JSONObject o = new JSONObject(); for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) o.put((String) kv[i], kv[i + 1]); return o; }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** What the watch says about itself in its "information" request. */
    public static final class WatchInfo {
        public String deviceId = "", appVersion = "";
        public boolean termsAccepted, needToRecal;
        public long calibrationTime = -1;
        public static WatchInfo from(Envelope e) {
            JSONObject d = EcgProtocol.data(e);
            WatchInfo w = new WatchInfo();
            w.deviceId = d.optString("device_id", ""); w.appVersion = d.optString("app_version", "");
            w.termsAccepted = d.optBoolean("tnc", false); w.needToRecal = d.optBoolean("need_to_recal", false);
            w.calibrationTime = d.optLong("calibration_time", -1);
            return w;
        }
    }
    /** The reply to "information": reset false (true would wipe the watch's BP data). */
    public static Envelope informationResponse(Envelope request) {
        return request.reply(EcgProtocol.control("response", "information", obj("reset", false)));
    }
    /** The reply to "check_update": data {}, result "success". */
    public static Envelope checkUpdateResponse(Envelope request) {
        JSONObject b = EcgProtocol.control("response", "check_update", null);
        try { b.put("result", "success"); } catch (Exception e) { throw new IllegalStateException(e); }
        return request.reply(b);
    }
    public static Envelope termsAccepted(int seq) { return request(seq, MEASURING, "terms_and_condition", obj("status", "complete")); }

    // calibration (all on .measuring, each answered by the watch)
    public static Envelope ready(int seq) { return request(seq, MEASURING, READY, null); }
    public static Envelope prepare(int seq) { return request(seq, MEASURING, PREPARE, null); }
    public static Envelope start(int seq) { return request(seq, MEASURING, START, null); }
    /** The cuff's values for round nth (1-3), with the watch's datauuid from that round's start reply. */
    public static Envelope update(int seq, int systolic, int diastolic, int nth, String dataUuid) {
        if (!validCuff(systolic, diastolic)) throw new IllegalArgumentException("cuff values out of range");
        if (nth < 1 || nth > ROUNDS) throw new IllegalArgumentException("round " + nth);
        return request(seq, MEASURING, UPDATE, obj("ref_systolic", systolic, "ref_diastolic", diastolic, "nth", nth,
            "datauuid", dataUuid == null || dataUuid.isEmpty() ? null : dataUuid));
    }
    /** After round 3: initial_calibration, or re_calibration when the watch was calibrated before. */
    public static Envelope finish(int seq, boolean recalibration) { return request(seq, MEASURING, recalibration ? RE : INITIAL, obj("status", "complete")); }
    /** Stop a calibration; nextAction "prepare_calibration" when the user will try the round again. */
    public static Envelope cancel(int seq, String nextAction) { return request(seq, MEASURING, CANCEL, obj("next_action", nextAction)); }

    /** "success", or the watch's error code ("sqi", "low_sqi", "nobeat", "detect_move", "wearoff", ...). */
    public static String result(Envelope e) { return e.body.optString("result", ""); }
    public static boolean ok(Envelope e) { return "success".equalsIgnoreCase(result(e)); }

    // ---------------------------------------------------------------- data sync
    /** One reading as the watch sends it (com.samsung.health.bp). */
    public static final class Reading {
        public String uuid = "", deviceUuid = "", calibrationUuid = "", comment = "";
        public long startTime, timeOffset;
        public int systolic, diastolic, pulse;
        public JSONObject raw = new JSONObject();
    }
    public static Reading reading(JSONObject r) {
        Reading x = new Reading();
        x.raw = r; x.uuid = r.optString("datauuid", ""); x.deviceUuid = r.optString("deviceuuid", "");
        x.calibrationUuid = r.optString("calibration_datauuid", ""); x.comment = r.optString("comment", "");
        x.startTime = r.optLong("start_time", 0); x.timeOffset = r.optLong("time_offset", 0);
        x.systolic = (int) Math.round(r.optDouble("systolic", 0)); x.diastolic = (int) Math.round(r.optDouble("diastolic", 0));
        x.pulse = (int) Math.round(r.optDouble("hr", 0));
        return x;
    }
    /** The records of one data type in a SYNC_DATA request: data [{type: [records]}]. */
    public static List<JSONObject> records(Envelope e, String type) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray data = e.body.optJSONArray("data");
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject group = data.optJSONObject(i);
            JSONArray rs = group == null ? null : group.optJSONArray(type);
            if (rs != null) for (int j = 0; j < rs.length(); j++) { JSONObject r = rs.optJSONObject(j); if (r != null) out.add(r); }
        }
        return out;
    }

    // ---------------------------------------------------------------- the phone's end
    public static final class Phone {
        public interface Host {
            /** BP on, terms accepted, old enough. */
            boolean active();
            void send(byte[] message);
            /** Keep a reading; false if it was already kept. */
            boolean store(Reading r) throws Exception;
            /** Keep one of the watch's calibration records (raw); false if it was already kept. */
            boolean storeCalibration(JSONObject raw) throws Exception;
            /** New readings were stored (after the reply went out). */
            void received(List<Reading> added);
            /** The watch's information (on every connection). */
            void watchInfo(WatchInfo w);
            /** The watch answered one of our requests (action, its result, its data). */
            void response(String action, String result, JSONObject data);
            String phoneModel();
            default void log(String m) {}
        }
        private final Host host;
        private final AtomicInteger seq = new AtomicInteger(1);
        private final Map<Integer, String> pending = Collections.synchronizedMap(new HashMap<>());
        public Phone(Host host) { this.host = host; }

        public void onMessage(byte[] m) {
            if (!host.active()) { host.log("BP is off; message ignored"); return; }
            Envelope e = Envelope.parse(m);
            if (e == null) { host.log("not a BP envelope (" + m.length + " bytes)"); return; }
            if (e.bodyError != null && !(e.isControl() && !e.isRequest())) { host.log(EcgProtocol.damaged(e, m)); return; }   // an answer to ours still counts as one
            if (e.isControl()) control(e);
            else if (EcgProtocol.isSync(e)) sync(e);
            else host.log("unhandled " + e.message + " type " + e.type);
        }
        private void control(Envelope e) {
            String action = EcgProtocol.action(e);
            if (!e.isRequest()) {                                       // the watch answers one of ours
                String asked = pending.remove(e.seq);
                if (action.isEmpty() && asked != null) action = asked;
                host.log("RESPONSE " + action + " " + result(e));
                host.response(action, result(e), EcgProtocol.data(e));
                return;
            }
            host.log("REQUEST " + action);
            if ("information".equals(action)) {
                WatchInfo w = WatchInfo.from(e);
                if (w.deviceId.isEmpty()) { host.log("information without device_id: not answered"); return; }
                host.log("watch BP app " + w.appVersion + ", terms on watch " + w.termsAccepted + ", calibrated " + (w.calibrationTime > 0)
                    + ", needs recalibration " + w.needToRecal);
                host.send(informationResponse(e).toBytes());
                send(termsAccepted(seq.getAndIncrement()));
                host.watchInfo(w);
            } else if ("check_update".equals(action)) {
                host.send(checkUpdateResponse(e).toBytes());
            }
        }
        private void sync(Envelope e) {
            List<Reading> added = new ArrayList<>();
            boolean ok = true;
            List<JSONObject> readings = records(e, TYPE_READING), cals = records(e, TYPE_CALIBRATION);
            for (JSONObject r : readings) {
                try { Reading x = reading(r); if (host.store(x)) added.add(x); }
                catch (Exception x) { ok = false; host.log("saving a reading: " + x); }
            }
            for (JSONObject c : cals) {
                try { host.storeCalibration(c); } catch (Exception x) { ok = false; host.log("saving a calibration: " + x); }
            }
            host.log("sync: " + readings.size() + " reading(s), " + added.size() + " new, " + cals.size() + " calibration record(s), saved " + ok);
            host.send(EcgProtocol.syncResponse(e, ok, host.phoneModel(), EcgProtocol.Phone.APP_VERSION, System.currentTimeMillis()).toBytes());
            if (!added.isEmpty()) host.received(added);
        }

        /** Send a request and remember its action for the reply; returns the sequence number. */
        private int send(Envelope e) { pending.put(e.seq, EcgProtocol.action(e)); host.send(e.toBytes()); return e.seq; }
        public int ready() { return send(BpProtocol.ready(seq.getAndIncrement())); }
        public int prepare() { return send(BpProtocol.prepare(seq.getAndIncrement())); }
        public int start() { return send(BpProtocol.start(seq.getAndIncrement())); }
        public int update(int systolic, int diastolic, int nth, String dataUuid) { return send(BpProtocol.update(seq.getAndIncrement(), systolic, diastolic, nth, dataUuid)); }
        public int finish(boolean recalibration) { return send(BpProtocol.finish(seq.getAndIncrement(), recalibration)); }
        public int cancel(String nextAction) { return send(BpProtocol.cancel(seq.getAndIncrement(), nextAction)); }
    }
}

import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Envelope;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

/** The ECG service (docs/services/ECG.md): envelope, control messages, data sync, waveform. */
public class EcgTests extends Checks {

    /** An envelope as Samsung's app builds it (gzip + Base64 body). */
    static byte[] samsung(String message, String sender, String receiver, int seq, String type, JSONObject body) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) { g.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        return new JSONObject().put("message", message).put("sender", sender).put("receiver", receiver).put("version", 0.1)
            .put("sequence_num", seq).put("type", type).put("body", Base64.getEncoder().encodeToString(bo.toByteArray()))
            .toString().getBytes(StandardCharsets.UTF_8);
    }

    /** A recording that arrives damaged: said in the log (without its content), and never answered as received. */
    @Test public void damagedMessages() throws Exception {
        final List<String> log = new ArrayList<>(); final int[] sent = { 0 };
        EcgProtocol.Phone ecg = new EcgProtocol.Phone(new EcgProtocol.Phone.Host() {
            public boolean active() { return true; } public int[] dob() { return null; } public boolean oldEnough() { return true; } public boolean leftWrist() { return true; }
            public boolean store(Recording r) { throw new AssertionError("stored"); }
            public void send(byte[] m) { sent[0]++; } public void received(List<Recording> added, List<Recording> all) {} public String phoneModel() { return "Pixel"; }
            public void log(String m) { log.add(m); }
        });
        String secret = "{\"heart\":SECRET";
        String[] bodies = { "not base64 !", java.util.Base64.getEncoder().encodeToString(secret.getBytes()),
            java.util.Base64.getEncoder().encodeToString(new byte[]{ 31, (byte) 139, 8, 0, 1, 2, 3 }) };   // gzip, cut off
        for (String b : bodies) {
            log.clear();
            ecg.onMessage(new JSONObject().put("message", "REQUEST").put("type", "DATA").put("sequence_num", 30).put("body", b).toString().getBytes());
            ok("damaged: one log line that says so: " + log, log.size() == 1 && log.get(0).startsWith("damaged REQUEST type DATA seq 30") && !log.get(0).contains("SECRET"));
        }
        ok("damaged: no answer", sent[0] == 0);
        log.clear(); ecg.onMessage(new JSONObject().put("message", "REQUEST").put("type", "DATA").toString().getBytes());
        ok("no body at all isn't damage: " + log, log.size() == 1 && log.get(0).startsWith("unhandled"));
    }

    @Test public void run() throws Exception {
        // --- envelope
        Envelope r = EcgProtocol.termsAccepted(7);
        Envelope back = Envelope.parse(r.toBytes());
        ok("envelope round-trip: REQUEST MESSAGE phone->watch, seq 7", back != null && back.isRequest() && back.isControl() && back.seq == 7
            && EcgProtocol.PHONE_ID.equals(back.sender) && EcgProtocol.WATCH_ID.equals(back.receiver) && back.version == 0.1);
        ok("terms: action terms_and_condition, data {status: complete}", "terms_and_condition".equals(EcgProtocol.action(back))
            && "complete".equals(EcgProtocol.data(back).optString("status")) && "request".equals(back.body.optString("type")));
        JSONObject outer = new JSONObject(new String(r.toBytes(), StandardCharsets.UTF_8));
        byte[] body = Base64.getDecoder().decode(outer.getString("body"));
        ok("body is gzip, then Base64 (as Samsung's)", (body[0] & 0xFF) == 0x1f && (body[1] & 0xFF) == 0x8b);
        ok("not JSON -> null", Envelope.parse("garbage".getBytes()) == null);
        Envelope plain = Envelope.parse(new JSONObject().put("message", "REQUEST").put("type", "MESSAGE")
            .put("body", Base64.getEncoder().encodeToString("{\"action\":\"information\"}".getBytes())).toString().getBytes());
        ok("an uncompressed body is still read", plain != null && "information".equals(EcgProtocol.action(plain)));

        // --- the watch's information request and our reply
        JSONObject info = EcgProtocol.control("request", "information", new JSONObject().put("device_id", "watch-1")
            .put("device_name", "Galaxy Watch3").put("tnc", false).put("wrist_position", "").put("system_wrist", "left"));
        Envelope req = Envelope.parse(samsung("REQUEST", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 12, "MESSAGE", info));
        EcgProtocol.WatchInfo w = EcgProtocol.WatchInfo.from(req);
        ok("information: device id, name, tnc, wrists", "watch-1".equals(w.deviceId) && "Galaxy Watch3".equals(w.deviceName)
            && !w.termsAccepted && w.wristPosition.isEmpty() && "left".equals(w.systemWrist));
        Envelope rep = Envelope.parse(EcgProtocol.informationResponse(req, "1.5.3.011").toBytes());
        ok("information reply: RESPONSE, same seq, sender/receiver swapped", rep.message.equals("RESPONSE") && rep.seq == 12
            && EcgProtocol.PHONE_ID.equals(rep.sender) && EcgProtocol.WATCH_ID.equals(rep.receiver) && rep.isControl());
        ok("information reply body: response, ecg_app_version, reset false", "response".equals(rep.body.optString("type"))
            && "information".equals(EcgProtocol.action(rep)) && "1.5.3.011".equals(EcgProtocol.data(rep).optString("ecg_app_version"))
            && !EcgProtocol.data(rep).optBoolean("reset", true));

        Envelope onb = Envelope.parse(EcgProtocol.onboarding(3, true).toBytes());
        ok("onboarding: wrist_position left", "onboarding".equals(EcgProtocol.action(onb)) && "left".equals(EcgProtocol.data(onb).optString("wrist_position")));
        Envelope prof = Envelope.parse(EcgProtocol.profileUpdate(4, 1980, 0, 1, true).toBytes());
        JSONObject pd = EcgProtocol.data(prof);
        ok("profile update: action update, 0-based month", "update".equals(EcgProtocol.action(prof)) && pd.optBoolean("is_valid_profile")
            && pd.optInt("birth_year") == 1980 && pd.optInt("birth_month") == 0 && pd.optInt("birth_date") == 1);
        ok("22 or older: on the 22nd birthday yes, the day before no",
            EcgProtocol.oldEnough(2004, 5, 10, 2026, 5, 10) && !EcgProtocol.oldEnough(2004, 5, 10, 2026, 5, 9) && !EcgProtocol.oldEnough(2010, 0, 1, 2026, 10, 24));

        // --- data sync: a recording, waveform in report.value
        JSONArray wave = new JSONArray(); for (int i = 0; i < 1500; i++) wave.put(Math.round(Math.sin(i / 10.0) * 1000) / 1000.0);
        JSONObject rec = new JSONObject().put("datauuid", "u-1").put("deviceuuid", "d-1").put("start_time", 1764000000000L)
            .put("create_time", 1764000030000L).put("update_time", 1764000030000L).put("time_offset", 7200000)
            .put("sample_rate", 500.0).put("avg_hr", 68).put("classification", 1).put("symptoms", "").put("ecg_app_version", "1.3.0")
            .put("report", new JSONObject().put("value", wave).toString());
        JSONObject sync = new JSONObject()
            .put("message_info", new JSONObject().put("action", "SYNC_DATA").put("type", "REQUEST").put("id", 42))
            .put("device_info", new JSONObject().put("device", "SM-R840").put("version", 1.0).put("last_sync_time", 0).put("is_last_chunk", true))
            .put("data", new JSONArray().put(new JSONObject().put("com.samsung.health.ecg", new JSONArray().put(rec))));
        Envelope s = Envelope.parse(samsung("REQUEST", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 30, "DATA", sync));
        ok("SYNC_DATA recognised (non-MESSAGE type)", EcgProtocol.isSync(s) && !EcgProtocol.isSync(req));
        List<Recording> recs = EcgProtocol.recordings(s);
        ok("one recording with its fields", recs.size() == 1 && "u-1".equals(recs.get(0).uuid) && recs.get(0).sampleRate == 500.0
            && recs.get(0).avgHeartRate == 68 && recs.get(0).classification == 1 && recs.get(0).startTime == 1764000000000L);
        ok("waveform: 1500 samples from report.value", recs.get(0).samples.length == 1500 && Math.abs(recs.get(0).samples[16] - Math.round(Math.sin(1.6) * 1000) / 1000.0) < 1e-9);
        rec.put("report", new JSONObject().put("value", wave));
        ok("report as an object also works", EcgProtocol.recording(rec).samples.length == 1500);
        rec.put("report", "not json");
        ok("a broken report -> no samples, no crash", EcgProtocol.recording(rec).samples.length == 0);

        Envelope sr = Envelope.parse(EcgProtocol.syncResponse(s, true, "Pixel 9", "1.5.3.011", 1764000099000L).toBytes());
        JSONObject mi = sr.body.optJSONObject("message_info"), di = sr.body.optJSONObject("device_info");
        ok("sync reply: RESPONSE, same seq and type", "RESPONSE".equals(sr.message) && sr.seq == 30 && "DATA".equals(sr.type));
        ok("sync reply message_info: SYNC_DATA, RESPONSE, id 42, SUCCESS", mi != null && "SYNC_DATA".equals(mi.optString("action"))
            && "RESPONSE".equals(mi.optString("type")) && mi.optInt("id") == 42 && "SUCCESS".equals(mi.optString("result")));
        ok("sync reply device_info: model, type 0, version, last_sync_time, is_last_sync", di != null && "Pixel 9".equals(di.optString("device"))
            && di.optInt("device_type", -1) == 0 && "1.5.3.011".equals(di.optString("version")) && di.optLong("last_sync_time") == 1764000099000L && di.optBoolean("is_last_sync"));
        ok("an empty or odd sync body -> no recordings", EcgProtocol.recordings(Envelope.parse(samsung("REQUEST", "w", "p", 1, "DATA", new JSONObject()))).isEmpty());

        ok("classification names (Samsung's)", EcgProtocol.classificationName(1).equals("Sinus rhythm") && EcgProtocol.classificationName(2).equals("AFib")
            && EcgProtocol.classificationName(0).equals("Poor recording") && EcgProtocol.classificationName(12).startsWith("AFib"));

        // --- export
        rec.put("report", new JSONObject().put("value", wave).toString()).put("symptoms", "dizzy, \"tired\"");
        Recording x = EcgProtocol.recording(rec);
        ok("time in the recording's zone", "2025-11-24T18:00:00+02:00".equals(EcgProtocol.isoTime(1764000000000L, 7200000)));
        ok("duration 3 s at 500 Hz", EcgProtocol.durationSeconds(x) == 3.0);
        String csv = EcgProtocol.csv(x);
        String[] lines = csv.split("\n");
        int head = Arrays.asList(lines).indexOf("time_s,mV");
        ok("CSV: metadata, then time_s,mV and one line per sample", head > 0 && lines.length == head + 1 + 1500
            && lines[head + 1].equals("0.0000,0") && lines[head + 2].startsWith("0.0020,"));
        ok("CSV: classification and quoted symptoms", csv.contains("Classification (as reported by the watch),Sinus rhythm\n")
            && csv.contains("Symptoms,\"dizzy, \"\"tired\"\"\"\n"));
        JSONObject fh = new JSONObject(EcgProtocol.fhirObservation(x));
        JSONObject sd = fh.getJSONArray("component").getJSONObject(0).getJSONObject("valueSampledData");
        ok("FHIR: Observation, vital-signs, LOINC 11524-6, time", "Observation".equals(fh.getString("resourceType"))
            && "vital-signs".equals(fh.getJSONArray("category").getJSONObject(0).getJSONArray("coding").getJSONObject(0).getString("code"))
            && "11524-6".equals(fh.getJSONObject("code").getJSONArray("coding").getJSONObject(0).getString("code"))
            && "2025-11-24T18:00:00+02:00".equals(fh.getString("effectiveDateTime")));
        ok("FHIR: SampledData period 2 ms, 1500 values, heart rate component", sd.getDouble("period") == 2.0 && sd.getString("data").split(" ").length == 1500
            && fh.getJSONArray("component").getJSONObject(1).getJSONObject("valueQuantity").getInt("value") == 68);
        ok("FHIR id is stable and valid", "wb-ecg-u-1".equals(fh.getString("id")) && EcgProtocol.fhirId(EcgProtocol.recording(new JSONObject().put("datauuid", "a/b c").put("start_time", 5))).equals("wb-ecg-a-b-c"));

        // --- the phone's conversation (EcgProtocol.Phone)
        final boolean[] active = { false };
        final List<Envelope> sent = new ArrayList<>();
        final Set<String> kept = new HashSet<>();
        final int[] notified = { 0 };
        EcgProtocol.Phone ph = new EcgProtocol.Phone(new EcgProtocol.Phone.Host() {
            public boolean active() { return active[0]; }
            public int[] dob() { return new int[]{ 1980, 4, 9 }; }
            public boolean oldEnough() { return true; }
            public boolean leftWrist() { return false; }
            public boolean store(Recording r) { return kept.add(r.uuid); }
            public void send(byte[] m) { sent.add(Envelope.parse(m)); }
            public void received(List<Recording> added, List<Recording> all) { notified[0] += added.size(); }
            public String phoneModel() { return "Pixel"; }
        });
        byte[] infoMsg = samsung("REQUEST", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 12, "MESSAGE", info);
        byte[] syncMsg = samsung("REQUEST", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 30, "DATA", sync);
        ph.onMessage(infoMsg); ph.onMessage(syncMsg);
        ok("consent off: nothing sent, nothing kept (terms never sent without consent)", sent.isEmpty() && kept.isEmpty());
        active[0] = true;
        ph.onMessage(infoMsg);
        ok("information -> reply, terms, profile, wrist (none set on the watch)", sent.size() == 4
            && "RESPONSE".equals(sent.get(0).message) && sent.get(0).seq == 12
            && "terms_and_condition".equals(EcgProtocol.action(sent.get(1))) && "update".equals(EcgProtocol.action(sent.get(2)))
            && EcgProtocol.data(sent.get(2)).optInt("birth_month") == 4 && "onboarding".equals(EcgProtocol.action(sent.get(3)))
            && "right".equals(EcgProtocol.data(sent.get(3)).optString("wrist_position")));
        ok("our requests get fresh sequence numbers", sent.get(1).seq != sent.get(2).seq && sent.get(2).seq != sent.get(3).seq);
        sent.clear();
        info.getJSONObject("data").put("wrist_position", "left");
        ph.onMessage(samsung("REQUEST", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 13, "MESSAGE", info));
        ok("wrist already set: no onboarding", sent.size() == 3);
        sent.clear();
        ph.onMessage(samsung("RESPONSE", EcgProtocol.WATCH_ID, EcgProtocol.PHONE_ID, 2, "MESSAGE", EcgProtocol.control("response", "terms_and_condition", null)));
        ok("the watch's responses: no reply", sent.isEmpty());
        ph.onMessage(syncMsg);
        ok("SYNC_DATA -> kept, SUCCESS reply, notified", kept.contains("u-1") && notified[0] == 1 && sent.size() == 1
            && "SUCCESS".equals(sent.get(0).body.getJSONObject("message_info").getString("result")));
        ph.onMessage(syncMsg);
        ok("the same recording again: replied, not notified twice", sent.size() == 2 && notified[0] == 1);
        ph.onMessage("not json".getBytes());
        ok("garbage: ignored", sent.size() == 2);

    }
}

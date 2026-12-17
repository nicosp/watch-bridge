import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.BpProtocol.Reading;
import io.github.nicosp.watchbridge.services.BpProtocol.WatchInfo;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Envelope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The blood-pressure service (docs/services/bp/BP.md, beta): ids, control messages, calibration, sync. */
public class BpTests extends Checks {
    static final String W_COMMON = BpProtocol.WATCH + BpProtocol.COMMON, P_COMMON = BpProtocol.PHONE + BpProtocol.COMMON;
    static final String W_MEAS = BpProtocol.WATCH + BpProtocol.MEASURING, P_MEAS = BpProtocol.PHONE + BpProtocol.MEASURING;

    /** A recording host: what goes to the watch, what was stored and reported. */
    static final class Host implements BpProtocol.Phone.Host {
        boolean on = true;
        final List<Envelope> sent = new ArrayList<>();
        final Set<String> kept = new HashSet<>(); final List<JSONObject> cals = new ArrayList<>();
        final List<Reading> received = new ArrayList<>(); WatchInfo info; final List<String> responses = new ArrayList<>();
        public boolean active() { return on; }
        public void send(byte[] m) { sent.add(Envelope.parse(m)); }
        public boolean store(Reading r) { return kept.add(r.uuid); }
        public boolean storeCalibration(JSONObject raw) { cals.add(raw); return true; }
        public void received(List<Reading> added) { received.addAll(added); }
        public void watchInfo(WatchInfo w) { info = w; }
        public void response(String action, String result, JSONObject data) { responses.add(action + "|" + result + "|" + data.optString("datauuid", data.optString("calibration_time", ""))); }
        public String phoneModel() { return "Pixel"; }
        Envelope last() { return sent.get(sent.size() - 1); }
    }

    static byte[] fromWatch(String message, String sender, String receiver, int seq, String type, JSONObject body) throws Exception {
        return EcgTests.samsung(message, sender, receiver, seq, type, body);
    }
    static JSONObject control(String type, String action, JSONObject data, String result) throws Exception {
        return new JSONObject().put("type", type).put("action", action).put("data", data).put("result", result);
    }

    @Test public void run() throws Exception {
        // --- ids and builders
        Envelope t = Envelope.parse(BpProtocol.termsAccepted(3).toBytes());
        ok("terms on .measuring, phone -> watch", P_MEAS.equals(t.sender) && W_MEAS.equals(t.receiver) && t.seq == 3 && t.isControl()
            && "terms_and_condition".equals(EcgProtocol.action(t)) && "complete".equals(EcgProtocol.data(t).optString("status")));
        Envelope u = Envelope.parse(BpProtocol.update(9, 121, 79, 2, "uuid-2").toBytes());
        JSONObject ud = EcgProtocol.data(u);
        ok("update_calibration: ref values, nth, datauuid", "update_calibration".equals(EcgProtocol.action(u)) && ud.optInt("ref_systolic") == 121
            && ud.optInt("ref_diastolic") == 79 && ud.optInt("nth") == 2 && "uuid-2".equals(ud.optString("datauuid")));
        ok("update_calibration without a uuid leaves it out", !EcgProtocol.data(Envelope.parse(BpProtocol.update(1, 120, 80, 1, null).toBytes())).has("datauuid"));
        ok("cuff limits as Samsung's (80-170 / 50-110, systolic above diastolic)", BpProtocol.validCuff(80, 50) && BpProtocol.validCuff(170, 110)
            && !BpProtocol.validCuff(79, 60) && !BpProtocol.validCuff(171, 60) && !BpProtocol.validCuff(120, 49) && !BpProtocol.validCuff(120, 111) && !BpProtocol.validCuff(100, 100));
        boolean threw = false; try { BpProtocol.update(1, 200, 80, 1, null); } catch (IllegalArgumentException e) { threw = true; }
        boolean threw2 = false; try { BpProtocol.update(1, 120, 80, 4, null); } catch (IllegalArgumentException e) { threw2 = true; }
        ok("out-of-range cuff values or round are never sent", threw && threw2);
        ok("finish: initial vs re", "initial_calibration".equals(EcgProtocol.action(BpProtocol.finish(1, false)))
            && "re_calibration".equals(EcgProtocol.action(BpProtocol.finish(1, true))));
        ok("cancel: next_action only when given", "prepare_calibration".equals(EcgProtocol.data(BpProtocol.cancel(1, "prepare_calibration")).optString("next_action"))
            && EcgProtocol.data(BpProtocol.cancel(1, null)).length() == 0);

        // --- the watch's information request
        Host h = new Host(); BpProtocol.Phone p = new BpProtocol.Phone(h);
        JSONObject info = new JSONObject().put("device_id", "dev1").put("tnc", true).put("need_to_recal", false).put("calibration_time", 1700000000000L).put("app_version", "1.1.0053");
        p.onMessage(fromWatch("REQUEST", W_COMMON, P_COMMON, 5, "MESSAGE", control("request", "information", info, "")));
        ok("information: a reply and the terms", h.sent.size() == 2);
        Envelope rep = h.sent.get(0);
        ok("reply swaps ids, keeps seq, reset false", !rep.isRequest() && P_COMMON.equals(rep.sender) && W_COMMON.equals(rep.receiver) && rep.seq == 5
            && "information".equals(EcgProtocol.action(rep)) && "response".equals(rep.body.optString("type"))
            && EcgProtocol.data(rep).has("reset") && !EcgProtocol.data(rep).optBoolean("reset", true) && "".equals(rep.body.optString("result", "x")));
        ok("then terms_and_condition on .measuring", "terms_and_condition".equals(EcgProtocol.action(h.sent.get(1))) && W_MEAS.equals(h.sent.get(1).receiver));
        ok("watch info passed on", h.info != null && h.info.termsAccepted && h.info.calibrationTime == 1700000000000L && !h.info.needToRecal);

        Host h2 = new Host(); BpProtocol.Phone p2 = new BpProtocol.Phone(h2);
        p2.onMessage(fromWatch("REQUEST", W_COMMON, P_COMMON, 1, "MESSAGE", control("request", "information", new JSONObject().put("tnc", true), "")));
        ok("information without device_id: no reply (as Samsung's)", h2.sent.isEmpty());

        Host off = new Host(); off.on = false; BpProtocol.Phone pOff = new BpProtocol.Phone(off);
        pOff.onMessage(fromWatch("REQUEST", W_COMMON, P_COMMON, 1, "MESSAGE", control("request", "information", info, "")));
        ok("BP off: nothing answered", off.sent.isEmpty() && off.info == null);

        p.onMessage(fromWatch("REQUEST", W_COMMON, P_COMMON, 6, "MESSAGE", control("request", "check_update", new JSONObject(), "")));
        ok("check_update: data {}, result success", "check_update".equals(EcgProtocol.action(h.last())) && "success".equals(h.last().body.optString("result"))
            && EcgProtocol.data(h.last()).length() == 0 && h.last().seq == 6);

        // --- calibration: requests and the watch's answers
        int s1 = p.ready();
        Envelope ready = h.last();
        ok("ready_calibration on .measuring with a new seq", "ready_calibration".equals(EcgProtocol.action(ready)) && W_MEAS.equals(ready.receiver) && ready.seq == s1);
        p.onMessage(fromWatch("RESPONSE", W_MEAS, P_MEAS, s1, "MESSAGE", control("response", "ready_calibration", new JSONObject(), "success")));
        int s2 = p.start();
        p.onMessage(fromWatch("RESPONSE", W_MEAS, P_MEAS, s2, "MESSAGE", control("response", "start_calibration", new JSONObject().put("datauuid", "u1"), "success")));
        int s3 = p.start();
        p.onMessage(fromWatch("RESPONSE", W_MEAS, P_MEAS, s3, "MESSAGE", new JSONObject().put("type", "response").put("result", "detect_move")));
        ok("responses reach the host with action, result and data", h.responses.size() == 3 && "ready_calibration|success|".equals(h.responses.get(0))
            && "start_calibration|success|u1".equals(h.responses.get(1)));
        ok("a reply without an action is matched by its seq", "start_calibration|detect_move|".equals(h.responses.get(2)));

        // --- sync
        JSONObject r1 = new JSONObject().put("datauuid", "b1").put("start_time", 1700000000000L).put("time_offset", 7200000).put("systolic", 118.0)
            .put("diastolic", 76.0).put("hr", 64).put("calibration_datauuid", "c1");
        JSONObject c1 = new JSONObject().put("datauuid", "c1").put("ref_systolic", 120).put("ref_diastolic", 80).put("hr", 66).put("feature", "1 2 3");
        JSONObject sync = new JSONObject()
            .put("message_info", new JSONObject().put("action", "SYNC_DATA").put("type", "REQUEST").put("id", 4))
            .put("device_info", new JSONObject().put("device", "SM-R850").put("is_last_chunk", true))
            .put("data", new JSONArray().put(new JSONObject().put(BpProtocol.TYPE_READING, new JSONArray().put(r1)))
                .put(new JSONObject().put(BpProtocol.TYPE_CALIBRATION, new JSONArray().put(c1))));
        String W_SYNC = BpProtocol.WATCH + BpProtocol.SYNC, P_SYNC = BpProtocol.PHONE + BpProtocol.SYNC;
        p.onMessage(fromWatch("REQUEST", W_SYNC, P_SYNC, 8, "DATA", sync));
        Envelope sr = h.last();
        ok("sync reply: SUCCESS, same id and seq, .syncmanager ids swapped", "SUCCESS".equals(sr.body.optJSONObject("message_info").optString("result"))
            && sr.body.optJSONObject("message_info").optInt("id") == 4 && sr.seq == 8 && W_SYNC.equals(sr.receiver) && P_SYNC.equals(sr.sender));
        ok("reading stored as sent, numbers rounded to mmHg", h.received.size() == 1 && h.received.get(0).systolic == 118 && h.received.get(0).diastolic == 76
            && h.received.get(0).pulse == 64 && "c1".equals(h.received.get(0).calibrationUuid) && h.received.get(0).timeOffset == 7200000);
        ok("calibration record stored", h.cals.size() == 1 && "c1".equals(h.cals.get(0).optString("datauuid")));
        int before = h.received.size();
        p.onMessage(fromWatch("REQUEST", W_SYNC, P_SYNC, 9, "DATA", sync));
        ok("the same reading again is not new", h.received.size() == before && "SUCCESS".equals(h.last().body.optJSONObject("message_info").optString("result")));
    }
}

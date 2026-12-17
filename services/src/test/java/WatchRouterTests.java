import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public class WatchRouterTests extends Checks {
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static final class Rec implements WatchRouter.Actions, WatchRouter.Replier {
        final List<String> ev = new ArrayList<>(); final List<String> replies = new ArrayList<>(); boolean canRing = true;
        public void notificationPacket(NotificationCodec.In in) { ev.add("noti:" + in.version + ":" + in.type + ":" + in.seq + (in.json != null ? ":" + in.json : "")); }
        public void answerCall(boolean voice) { ev.add("answer:" + voice); }
        public void rejectCall(String n) { ev.add("reject:" + n); }
        public void requestCall(String n) { ev.add("call:" + n); }
        public void callGeneralCommand(String c, String x) { ev.add("gc:" + c); }
        public boolean isVoicemailNumber(String n) { return "121".equals(n); }
        public int phoneType() { return 1; }
        public SaCallCodec.CallerImage callerImage(String n) { return "+30999".equals(n) ? new SaCallCodec.CallerImage(216, 216, "/9j/AA==", true) : null; }
        public boolean microphoneMuted() { return true; }
        public void ignored(String p, String what) { ev.add("ignored:" + p + ":" + what.split(" ")[0]); }
        public void declined(String p, String what) { ev.add("declined:" + p); }
        public void sendRejectMessage(String n, String t) { ev.add("rejectmsg:" + n + ":" + t); }
        public String contactName(String n) { return "+30999".equals(n) ? "Ann" : null; }
        boolean relay = true;
        public boolean smartRelay(int s) { ev.add("relay:" + s); return relay; }
        public void smartRelayStop() { ev.add("relay-stop"); }
        public String openOnPhone(ContextCodec.Target t) { ev.add("open:" + t); return t.kind == ContextCodec.Kind.APP && t.text.equals("org.example.gone") ? ContextCodec.ERROR_NO_MATCHING : ContextCodec.SUCCESS; }
        public boolean startRinging(String time) { ev.add("ring:" + time); return canRing; }
        public void stopRinging() { ev.add("stop"); }
        public void hostManager(String id, String j) { ev.add("hm:" + id); }
        public void pedometer(byte[] r) { ev.add("pedo:" + r.length); }
        HealthWireCodec.Summary summary; String healthKind;
        public void healthSummary(HealthWireCodec.Summary s) { summary = s; }
        public void healthMessage(HealthWireCodec.Kind k, String j) { healthKind = k.name(); }
        boolean shOn; final ShealthSync sh = new ShealthSync(); List<ShealthSync.Rec> recs = new ArrayList<>(); boolean syncDone;
        public boolean healthReportInstalled() { return shOn; }
        boolean cycleOn; int surveys;
        public boolean cycleSurvey() { if (!cycleOn) return false; surveys++; return true; }
        public ShealthSync shealthSync() { return sh; }
        public String phoneModel() { return "Pixel"; }
        public void healthRecords(List<ShealthSync.Rec> r, ShealthSync.Sync raw) { recs.addAll(r); }
        public void healthSyncComplete() { syncDone = true; }
        long phoneSync, phoneSynced; String sleepNotice;
        public long healthPhoneLastSync() { return phoneSync; }
        public void healthPhoneSynced(long t) { phoneSynced = t; }
        public void healthSleepNotice(String what) { sleepNotice = what; }
        public void unhandled(String p, String why, byte[] b) { ev.add("unhandled:" + p + ":" + why); }
        AlarmCodec.Ringing ringing; String alarmAct;
        public AlarmCodec.Ringing currentAlarm() { return ringing; }
        public void alarmAction(int id, String act) { alarmAct = id + ":" + act; }
        public void muteAlarm() { ev.add("mute"); }
        MusicControlCodec.NowPlaying np = new MusicControlCodec.NowPlaying(); Boolean subscribed; String key, vol, queueSel;
        public MusicControlCodec.NowPlaying nowPlaying() { return np; }
        public void musicSubscribed(boolean on) { subscribed = on; }
        public void musicKey(int k, boolean down) { key = k + (down ? ":down" : ":up"); }
        public void musicVolume(String mute, String v) { vol = mute + "/" + v; }
        String rs; int musicLogged;
        public void musicRepeatShuffle(String r, String s) { rs = r + "/" + s; }
        public void musicMessage(String json) { musicLogged++; }
        public void musicSelectQueueItem(String q) { queueSel = q; }
        Boolean weatherRefresh; byte[] weather = "{\"SETTING_INFO\":{}}".getBytes();
        public byte[] weatherData(boolean refresh) { weatherRefresh = refresh; return weather; }
        final CalendarCodec.Sync calSync = new CalendarCodec.Sync(); final List<CalendarCodec.Instance> cal = new ArrayList<>(); String calEdit; int updatesSent;
        public CalendarCodec.Sync calendarSync() { return calSync; }
        public List<CalendarCodec.Instance> calendarInstances(long s, long e) { List<CalendarCodec.Instance> o = new ArrayList<>(); for (CalendarCodec.Instance i : cal) if (i.end > s && i.begin < e) o.add(i); return o; }
        public TimeZone localZone() { return TimeZone.getTimeZone("Europe/Athens"); }
        public void calendarWatchEdit(String j) { calEdit = j; }
        String con = ""; Boolean crypt; String logs = "";
        public void logsInitialSync() { logs += "initial;"; }
        public List<Long> logIds() { return Arrays.asList(3L, 4L); }
        public void logRecords(List<Long> ids) { logs += "rec" + ids + ";"; }
        public void logsActivate(boolean on) { logs += "act" + on + ";"; }
        public byte[] contactsKey() { byte[] k = new byte[32]; k[0] = 7; return k; }
        public void contactsCrypt(boolean c) { crypt = c; }
        public void contactsConnected() { con += "conn;"; }
        public void contactsInitialSync() { con += "initial;"; }
        public boolean contactsResume() { con += "resume;"; return true; }
        public boolean contactsPhoto(long id, int size) { con += "photo" + id + "/" + size + ";"; return true; }
        public boolean contactsAdd(List<List<Map<String, String>>> l) { con += "add" + l.size() + ";"; return true; }
        public ContactsCodec.Buddies contactsBuddies(boolean raw) { con += "buddies" + raw + ";"; ContactsCodec.Buddies b = new ContactsCodec.Buddies(); b.contactIds.add(5L); return b; }
        public void contactsEditBuddies() { con += "editbuddies;"; }
        String gal = "", push = "";
        public void galleryIncoming(int n) { gal += "in" + n + ";"; }
        public void galleryIncomingDone(int r) { gal += "done" + r + ";"; }
        public void galleryOpenSendUi() { gal += "ui;"; }
        public void pushDuplicates(String p, List<String> f) { push += p + ":dup" + f + ";"; }
        public void pushEnded(String p) { push += p + ":end;"; }
        public void pushCancelled(String p, String r) { push += p + ":cancel:" + r + ";"; }
        boolean musicAuto; String musicWant = "";
        public boolean musicAutoSync() { return musicAuto; }
        public byte[] musicAutoStart() { return MusicTransferCodec.start(true, Arrays.asList(new MusicTransferCodec.Track("/m/a.mp3", "A", 10, 0))); }
        public void musicSendRequest(List<String> f) { musicWant += f + ";"; }
        String vmExpect, vmEv = ""; int vmState = 1;
        public int voiceMemoTransferState() { return vmState; }
        public long voiceMemoFreeBytes() { return 100_000_000L; }
        public void voiceMemoExpect(String p, long size, String t) { vmExpect = p + "|" + size + "|" + t; }
        public void voiceMemoEvent(String k, String j) { vmEv += k + ";"; }
        MessagesCodec.Send sms; List<String> feats; long msgAck = -1; String shown;
        public void smsSend(MessagesCodec.Send m) { sms = m; }
        public void messagesAttached(List<String> f) { feats = f; }
        int readyAfterReplies = -1; List<Long> readOnWatch, deletedOnWatch;
        public void smsReadOnWatch(List<Long> ids) { readOnWatch = ids; }
        public void smsDeletedOnWatch(List<Long> ids) { deletedOnWatch = ids; }
        public void messagesReady() { readyAfterReplies = replies.size(); }
        public boolean messagesFeature(String f) { return feats != null && feats.contains(f); }
        public long messagesInitialSyncTime() { return 1700000000000L; }
        public void messagesAcked(long id) { msgAck = id; }
        public void smsShowOnDevice(long id, String t, String n) { shown = id + "/" + t + "/" + n; }
        String lbs = ""; boolean lbsPerm = true; int lbsState = LbsCodec.R_ENABLED; Set<Integer> lbsOn = new HashSet<>();
        public void lbsStart(int m, int i, int b) { lbs += "start" + m + "/" + i + "/" + b + ";"; lbsOn.add(m); }
        public void lbsStop(int m) { lbs += "stop" + m + ";"; lbsOn.remove(m); }
        int gpsPlusReason = LbsCodec.GP_OK; final List<String> gpsPlus = new CopyOnWriteArrayList<>();
        public int lbsGpsPlusDownload(int m, int t) { gpsPlus.add("get" + m + "/" + t); return gpsPlusReason; }
        public void lbsGpsPlusSend(int m) { gpsPlus.add("send" + m); }
        public boolean isEmergencyNumber(String n) { return "112".equals(n); }
        public void lbsChangeInterval(int m, int i) { lbs += "int" + m + "/" + i + ";"; }
        public void lbsChangeBatching(int b) { lbs += "batch" + b + ";"; }
        public boolean lbsTracking(int m) { return lbsOn.contains(m); }
        public int lbsProviderState(int m) { return m == LbsCodec.WPS ? LbsCodec.R_DISABLED : lbsState; }
        public boolean lbsPermitted(int m) { return lbsPerm; }
        public long[] lbsNtp() { return new long[]{ 1000, 2000 }; }
        List<CalendarCodec.Edit> edits; boolean pushed; String alertAct;
        public void calendarApplyEdits(List<CalendarCodec.Edit> e) { edits = e; }
        public void calendarPushChanges() { pushed = true; }
        public void calendarAlertAction(long id, int n, boolean dismiss) { alertAct = id + ":" + n + ":" + dismiss; }
        public void reply(String p, byte[] b) { replies.add(p + " " + new String(b, StandardCharsets.UTF_8)); }
        final List<String> secureReplies = new ArrayList<>();
        public void reply(String p, byte[] b, boolean secure) { if (secure) secureReplies.add(p + " " + new String(b, StandardCharsets.ISO_8859_1)); reply(p, b); }
        String last() { return ev.isEmpty() ? "" : ev.get(ev.size() - 1); }
    }

    @Test public void run() throws Exception {
        Rec r = new Rec(); WatchRouter w = new WatchRouter(r, r);
        System.out.println("Notifications:");
        w.route(WatchRouter.P_NOTIFICATION, new byte[]{ 0x21, 0x03, (byte) 0x80, 0x02 });
        ok("dismissed on watch -> v2 REMOVED with seq", r.last().equals("noti:2:1:229378"));
        w.route(WatchRouter.P_NOTIFICATION, new byte[]{ 0x2A, 0x03, (byte) 0x80, 0x02, 0, 1, 0, 0 });
        ok("action request -> type 10", r.last().startsWith("noti:2:10:229378"));
        w.route(WatchRouter.P_NOTIFICATION, NotificationCodec.jsonControl("{\"msgId\":\"mgr_notification_gear_app_block_req\",\"package_name\":\"x\"}"));
        ok("v4 msgId JSON -> host-manager log + packet", r.ev.get(r.ev.size() - 2).equals("hm:mgr_notification_gear_app_block_req") && r.last().startsWith("noti:4:"));
        w.route(WatchRouter.P_NOTIFICATION, new byte[]{ 0x21, 1, 2 });
        ok("short v2 packet -> reported as unhandled (and still delivered)", r.ev.get(r.ev.size() - 2).contains("notification packet: short"));

        System.out.println("Calls (plugin sacallhandler: string commands, no codes):");
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_call_control_command\",\"call_control_command\":\"answer_call\"}"));
        ok("answer_call -> answer", r.last().equals("answer:false"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\": \"identifier_call_control_command\", \"call_control_command\": \"answer_as_voice_call\"}"));
        ok("answer_as_voice_call -> answer as voice", r.last().equals("answer:true"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_reject_call\",\"reject_call_number\":\"+301234\"}"));
        ok("reject/end -> reject with number", r.last().equals("reject:+301234"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_request_call\",\"request_call_number\":\"5551234\"}"));
        ok("request call -> place call", r.last().equals("call:5551234"));
        ok("request call: not an emergency number -> EMERGECY_NUMBER with \"\" first, securely", r.secureReplies.get(r.secureReplies.size() - 1)
            .equals("/system/callhandler {\"identifier\":\"general_command_id\",\"general_command\":\"EMERGECY_NUMBER\",\"general_command_extra\":\"\"}"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_request_call\",\"request_call_number\":\"112\"}"));
        ok("request call: emergency number -> EMERGECY_NUMBER with the number, then dial", r.last().equals("call:112") && r.secureReplies.get(r.secureReplies.size() - 1)
            .equals("/system/callhandler {\"identifier\":\"general_command_id\",\"general_command\":\"EMERGECY_NUMBER\",\"general_command_extra\":\"112\"}"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"send_reject_message_request\",\"reject_message_number\":\"+30999\",\"reject_message\":\"In a meeting\"}"));
        ok("Gear S reject with message -> SMS", r.last().equals("rejectmsg:+30999:In a meeting"));
        int sr = r.secureReplies.size();
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"check_contact_name\",\"contact_name_phone_number\":\"+30999\"}"));
        ok("Gear S check_contact_name -> secure name reply", r.secureReplies.size() == sr + 1 && r.secureReplies.get(sr).contains("\"contact_name\":\"Ann\""));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"check_contact_name\",\"contact_name_phone_number\":\"+30000\"}"));
        ok("no contact for the number -> no reply (as Samsung)", r.secureReplies.size() == sr + 1);
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"general_command_id\",\"general_command\":\"GET_INFO_MAKE_CALL\",\"general_command_extra\":\"+30999\"}"));
        ok("GET_INFO_MAKE_CALL -> name reply and the command still passed on", r.secureReplies.size() == sr + 2 && r.last().equals("gc:GET_INFO_MAKE_CALL"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"general_command_id\",\"general_command\":\"SILENCE_RINGER\",\"general_command_extra\":\"\"}"));
        ok("general SILENCE_RINGER", r.last().equals("gc:SILENCE_RINGER"));
        String gcPre = "{\"identifier\":\"general_command_id\",\"general_command\":\"";
        int s0 = r.secureReplies.size(), gcE0 = r.ev.size();
        w.route(WatchRouter.P_CALL, u(gcPre + "GET_INFO_DURING_CALL\",\"general_command_extra\":\"+30999\"}"));
        ok("GET_INFO_DURING_CALL: contact name then phone type, securely, not passed on", r.secureReplies.size() == s0 + 2 && r.ev.size() == gcE0
            && r.secureReplies.get(s0).contains("\"contact_name\":\"Ann\"")
            && r.secureReplies.get(s0 + 1).equals("/system/callhandler " + gcPre + "PHONE_TYPE\",\"general_command_extra\":\"PHONE_TYPE_GSM\"}"));
        s0 = r.secureReplies.size();
        w.route(WatchRouter.P_CALL, u(gcPre + "GET_INFO_DURING_CALL\",\"general_command_extra\":\"121\"}"));
        ok("GET_INFO_DURING_CALL voicemail: no name, VOICEMAIL_NUMBER, phone type", r.secureReplies.size() == s0 + 2
            && r.secureReplies.get(s0).equals("/system/callhandler " + gcPre + "VOICEMAIL_NUMBER\",\"general_command_extra\":\"121\"}"));
        s0 = r.secureReplies.size();
        w.route(WatchRouter.P_CALL, u(gcPre + "GET_INFO_DURING_CALL\",\"general_command_extra\":\"112\"}"));
        ok("GET_INFO_DURING_CALL emergency: EMERGECY_NUMBER, phone type", r.secureReplies.size() == s0 + 2 && r.secureReplies.get(s0).contains("EMERGECY_NUMBER\",\"general_command_extra\":\"112\""));
        s0 = r.secureReplies.size();
        w.route(WatchRouter.P_CALL, u(gcPre + "GET_CALL_IMAGE\",\"general_command_extra\":\"+30999\"}"));
        ok("GET_CALL_IMAGE: get_caller_ID_response, securely", r.secureReplies.size() == s0 + 1 && r.secureReplies.get(s0).equals("/system/callhandler "
            + "{\"identifier\":\"get_caller_ID_response\",\"phone_number\":\"+30999\",\"width\":216,\"height\":216,\"data\":\"/9j/AA==\",\"caller_image_exist\":true}"));
        w.route(WatchRouter.P_CALL, u(gcPre + "GET_CALL_IMAGE\",\"general_command_extra\":\"5550000\"}"));
        ok("GET_CALL_IMAGE without a contact: nothing (as Samsung)", r.secureReplies.size() == s0 + 1);
        int gcN0 = r.replies.size(); s0 = r.secureReplies.size();
        w.route(WatchRouter.P_CALL, u(gcPre + "MUTE_BUTTON_STATUS\",\"general_command_extra\":\"\"}"));
        ok("MUTE_BUTTON_STATUS query: status, not secure", r.replies.size() == gcN0 + 1 && r.secureReplies.size() == s0
            && r.replies.get(gcN0).equals("/system/callhandler " + gcPre + "MUTE_BUTTON_STATUS\",\"general_command_extra\":\"true\"}"));
        w.route(WatchRouter.P_CALL, u(gcPre + "MUTE_BUTTON_STATUS\",\"general_command_extra\":\"true\"}"));
        ok("MUTE_BUTTON_STATUS set: ignored, no reply", r.replies.size() == gcN0 + 1 && r.last().equals("ignored:/system/callhandler:MUTE_BUTTON_STATUS"));
        for (String c : new String[] { "REQ_EMERGENCY_NUMBER", "REQ_HDVOICE_INCOMING_STATUS", "REQ_HDVOICE_OUTGOING_STATUS", "REQ_CNAP_INFO", "UPDATE_SMARTCALL_ITEM" }) {
            w.route(WatchRouter.P_CALL, u(gcPre + c + "\",\"general_command_extra\":\"\"}"));
            ok(c + ": ignored quietly, no reply", r.replies.size() == gcN0 + 1 && r.last().equals("ignored:/system/callhandler:" + c));
        }
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_call_control_command\",\"call_control_command\":\"hold\"}"));
        ok("unknown control command -> unhandled (Samsung ignores)", r.last().contains("call control command hold"));
        w.route(WatchRouter.P_CALL, u("{\"identifier\":\"identifier_rtt_state\"}"));
        ok("other identifier -> unhandled", r.last().contains("identifier_rtt_state"));

        System.out.println("Open on phone (/system/context):");
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-launchapplication-req\",\"name\":\"calendar\",\"type\":\"detail-view-event\",\"extraData\":[{\"item-id\":42}]}"));
        ok("calendar event -> opened + success, plain send", r.last().equals("open:CALENDAR_EVENT 42")
            && r.replies.get(r.replies.size() - 1).equals("/system/context {\"msgId\":\"context-launchapplication-rsp\",\"result\":\"success\",\"reason\":\"none\"}")
            && r.secureReplies.stream().noneMatch(x -> x.startsWith("/system/context")));
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-launchapplication-req\",\"name\":\"org.example.gone\"}"));
        ok("app not installed -> failure error-no-matching", r.replies.get(r.replies.size() - 1).endsWith("\"result\":\"failure\",\"reason\":\"error-no-matching\"}"));
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-launchapplication-req\",\"name\":\"wallet\",\"type\":\"detail-view\"}"));
        ok("Samsung-only app -> ignored, error-no-matching", r.last().equals("declined:/system/context") && r.replies.get(r.replies.size() - 1).endsWith("\"reason\":\"error-no-matching\"}"));
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-registermotion-req\",\"timeout\":30,\"eventFilter\":[\"motion-smart-relay\"]}"));
        ok("smart relay watched for 31 s, success with Samsung's underscore msgId", r.last().equals("relay:31") && r.replies.get(r.replies.size() - 1).equals("/system/context {\"msgId\":\"context_registermotion-rsp\",\"result\":\"success\",\"reason\":\"none\"}"));
        r.relay = false; w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-registermotion-req\",\"eventFilter\":[\"motion-smart-relay\"]}"));
        ok("smart relay off -> declined, error-no-matching", r.last().equals("declined:/system/context") && r.replies.get(r.replies.size() - 1).endsWith("\"result\":\"failure\",\"reason\":\"error-no-matching\"}"));
        r.relay = true; w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-registermotion-req\",\"timeout\":30,\"eventFilter\":[\"motion-shake\"]}"));
        ok("other motion -> declined", r.last().equals("declined:/system/context"));
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-unregistermotion-req\"}"));
        ok("unregister -> stop + success", r.ev.get(r.ev.size() - 1).equals("relay-stop") && r.replies.get(r.replies.size() - 1).equals("/system/context {\"msgId\":\"context_unregistermotion-rsp\",\"result\":\"success\",\"reason\":\"none\"}"));
        w.route(WatchRouter.P_CONTEXT, u("{\"msgId\":\"context-registerevent-req\",\"event-filter\":[]}"));
        ok("registerevent -> unknown / error-illegal-message (as Samsung)", r.replies.get(r.replies.size() - 1).equals("/system/context {\"msgId\":\"unknown\",\"result\":\"failure\",\"reason\":\"error-illegal-message\"}"));
        w.route(WatchRouter.P_CONTEXT, u("not json"));
        ok("broken JSON -> error-in-json", r.replies.get(r.replies.size() - 1).endsWith("\"reason\":\"error-in-json\"}"));

        System.out.println("Find my phone (plugin protocol):");
        w.route(WatchRouter.P_FMP, u("{\"msgId\":\"fmp-startalert-req\",\"time\":\"30\"}"));
        ok("start -> ring + startalert-rsp result 0", r.last().equals("ring:30") && r.replies.get(r.replies.size() - 1).equals("/system/fmp {\"msgId\":\"fmp-startalert-rsp\",\"result\":0,\"reason\":0}"));
        r.canRing = false; w.route(WatchRouter.P_FMP, u("{\"msgId\":\"fmp-startalert-req\"}"));
        ok("can't ring -> result 1", r.replies.get(r.replies.size() - 1).contains("\"result\":1"));
        w.route(WatchRouter.P_FMP, u("{\"msgId\":\"fmp-stopalert-req\"}"));
        ok("stop -> stop + stopalert-rsp", r.last().equals("stop") && r.replies.get(r.replies.size() - 1).contains("fmp-stopalert-rsp\",\"result\":\"success\""));
        int n = r.ev.size(); w.route(WatchRouter.P_FMP, u("{\"msgId\":\"fmp-founddevice-rsp\",\"result\":\"success\"}"));
        ok("found-device ack -> no-op", r.ev.size() == n);
        ok("found-device request bytes", new String(FmpCodec.foundDeviceRequest(), StandardCharsets.UTF_8).equals("{\"msgId\":\"fmp-founddevice-req\"}"));

        System.out.println("Alarm (saalarm protocol):");
        int nr = r.replies.size();
        w.route(WatchRouter.P_ALARM, u("{\"msgId\":\"alarm-notification-req\",\"notiState\":\"on\",\"version\":100}"));
        ok("handshake -> rsp + off when nothing rings", r.replies.size() == nr + 2
            && r.replies.get(nr).equals("/system/alarm {\"msgId\":\"alarm-notification-rsp\",\"result\":\"success\",\"version\":100}")
            && r.replies.get(nr + 1).equals("/system/alarm {\"msgId\":\"alarm-alert-ind\",\"value\":\"off\",\"id\":0}"));
        AlarmCodec.Ringing ring = new AlarmCodec.Ringing(); ring.id = 12; ring.name = "Wake \"up\""; ring.hhmm = 730; ring.alertTimeMs = 1763795400000L; ring.nowMs = 1763795401234L;
        r.ringing = ring; w.route(WatchRouter.P_ALARM, u("{\"msgId\":\"alarm-notification-req\"}"));
        String on = r.replies.get(r.replies.size() - 1);
        ok("handshake while ringing -> full alert-ind on (14 keys, escaped name)", on.contains("\"value\":\"on\",\"id\":12,\"alarmName\":\"Wake \\\"up\\\"\",\"alarmTime\":730,\"active\":1,\"snz\":1,\"alertTime\":1763795400000")
            && on.contains("\"currentTime\":1763795401234,\"alarmSoundType\":0,\"unlimitedSnooze\":-1}"));
        w.route(WatchRouter.P_ALARM, u("{\"msgId\":\"alarm-action-req\",\"id\":12,\"action\":\"dismiss-alarm\"}"));
        ok("action -> handler + ack {id}", "12:dismiss-alarm".equals(r.alarmAct) && r.replies.get(r.replies.size() - 1).equals("/system/alarm {\"msgId\":\"alarm-action-rsp\",\"id\":12}"));
        nr = r.replies.size(); w.route(WatchRouter.P_ALARM, u("{\"msgId\":\"watch-mute-alarm-req\"}"));
        ok("watch mute -> handler, no reply", r.last().equals("mute") && r.replies.size() == nr);

        System.out.println("Music control (samusic protocol):");
        r.np.appId = "com.spotify.music"; r.np.appName = "Spotify"; r.np.title = "Song \"1\""; r.np.artist = "Artist"; r.np.album = "Album";
        r.np.durationMs = 215000; r.np.positionMs = 42000; r.np.playbackState = 3; r.np.volume = 7; r.np.artJpegBase64 = "/9j/4AAQ";
        MusicControlCodec.QueueItem qi = new MusicControlCodec.QueueItem(); qi.id = "5"; qi.title = "Next"; qi.artist = "B"; r.np.queue.add(qi);
        nr = r.replies.size();
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-mediachanged-req\",\"value\":\"true\",\"timeout\":3000}"));
        ok("subscribe -> media, state, queue, volume, appcount", r.subscribed && r.replies.size() == nr + 5
            && r.replies.get(nr).contains("music-mediachanged-ind") && r.replies.get(nr + 1).contains("music-playstatechange-rsp")
            && r.replies.get(nr + 2).contains("music-queuechanged-ind") && r.replies.get(nr + 3).contains("music-volumechange-rsp")
            && r.replies.get(nr + 4).contains("music-appcountchanged-ind\",\"result\":\"true\""));
        ok("media-ind exact head + fields", r.replies.get(nr).equals("/system/music {\"msgId\":\"music-mediachanged-ind\",\"result\":\"success\",\"reason\":0,\"appId\":\"com.spotify.music\",\"index\":\"-1\",\"audioId\":\"-1\",\"title\":\"Song \\\"1\\\"\",\"artist\":\"Artist\",\"album\":\"Album\",\"duration\":215000,\"image\":\"/9j/4AAQ\"}"));
        ok("state: playing 3 + position", r.replies.get(nr + 1).endsWith("\"playstate\":3,\"position\":42000}"));
        ok("queue list", r.replies.get(nr + 2).contains("\"appName\":\"Spotify\",\"count\":1,\"list\":[{\"queueID\":\"5\",\"title\":\"Next\",\"artist\":\"B\"}]"));
        ok("wire state mapping (paused/buffering/error -> 2, playing 3, next 10)", MusicControlCodec.wireState(0) == 2 && MusicControlCodec.wireState(6) == 2
            && MusicControlCodec.wireState(7) == 2 && MusicControlCodec.wireState(3) == 3 && MusicControlCodec.wireState(10) == 10);
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-mediachanged-req\",\"value\":false}"));
        ok("unsubscribe (JSON false) -> no snapshot", !r.subscribed);
        nr = r.replies.size();
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-remotecontrol-req\",\"action\":\"forward\",\"status\":\"pressed\"}"));
        ok("remote forward pressed -> KEYCODE_MEDIA_NEXT down, no ack", "87:down".equals(r.key) && r.replies.size() == nr);
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-remotecontrol-req\",\"action\":\"playpause\",\"status\":\"released\"}"));
        ok("playpause released -> 85 up", "85:up".equals(r.key));
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-setattribute-req\",\"volume\":\"up\"}"));
        ok("volume up -> handler + setattribute-rsp", "null/up".equals(r.vol) && r.replies.get(r.replies.size() - 1).contains("music-setattribute-rsp"));
        ok("music requests reach the log hook", r.musicLogged > 0);
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-setattribute-req\",\"repeat\":\"repeatall\",\"shuffle\":\"nochange\",\"mute\":\"nochange\",\"volume\":\"nochange\"}"));
        ok("repeat all -> repeat/shuffle handler", "repeatall/nochange".equals(r.rs));
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"capability-feature-ind\"}"));
        ok("capability -> volume max 15", r.replies.get(r.replies.size() - 1).contains("\"volumemax-state\":15"));
        w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-queueitemselected-req\",\"queueID\":\"5\"}"));
        ok("queue item select", "5".equals(r.queueSel));
        nr = r.replies.size(); w.route(WatchRouter.P_MUSIC_CONTROL, u("{\"msgId\":\"music-something-new\"}"));
        ok("unknown music msgId ignored silently", r.replies.size() == nr);

        System.out.println("Weather (saweather protocol):");
        nr = r.replies.size();
        w.route(WatchRouter.P_WEATHER, u("{\"REVISION\":2,\"WEATHER_ACK_SEQ\":1795000000123,\"WEATHER_REQUEST\":{\"FETCH_REQ\":1}}"));
        ok("FETCH_REQ -> ack echo, then cached data", r.replies.size() == nr + 2 && r.replies.get(nr).equals("/system/weather2 {\"WEATHER_ACK_SEQ\":1795000000123}")
            && r.replies.get(nr + 1).contains("SETTING_INFO") && Boolean.FALSE.equals(r.weatherRefresh));
        nr = r.replies.size();                                      // a Watch3 sends the number as a string
        w.route(WatchRouter.P_WEATHER, u("{ \"REVISION\": 2, \"WEATHER_ACK_SEQ\": \"1797010893\", \"WEATHER_REQUEST\": { \"FETCH_REQ\": 1 } }"));
        ok("quoted ack seq echoed", r.replies.size() > nr && r.replies.get(nr).equals("/system/weather2 {\"WEATHER_ACK_SEQ\":1797010893}"));
        w.route(WatchRouter.P_WEATHER, u("{\"WEATHER_ACK_SEQ\":5,\"WEATHER_REQUEST\":{\"FETCH_REQ\":0,\"UPDATED_BY_GEAR\":1}}"));
        ok("UPDATED_BY_GEAR -> refresh first", Boolean.TRUE.equals(r.weatherRefresh));
        r.weather = null; w.route(WatchRouter.P_WEATHER, u("{\"WEATHER_ACK_SEQ\":6,\"WEATHER_REQUEST\":{\"FETCH_REQ\":1}}"));
        ok("no data -> ERROR_STATE", r.replies.get(r.replies.size() - 1).contains("\"ERROR_STATE\":\"ERROR_STATE\""));
        nr = r.replies.size(); w.route(WatchRouter.P_WEATHER, u("{\"WEATHER_ACK_SEQ\":7}"));
        ok("watch ack (no WEATHER_REQUEST) -> ignored, no ack", r.replies.size() == nr);
        nr = r.replies.size(); w.route(WatchRouter.P_WEATHER, u("{\"WEATHER_ACK_SEQ\":8,\"WEATHER_REQUEST\":{\"FETCH_REQ\":0}}"));
        ok("no flag set -> ignored", r.replies.size() == nr);
        WeatherCodec.Request pr = WeatherCodec.parseRequest(u("{\"WEATHER_REQUEST\":{\"FETCH_REQ\":1,\"SHOW_ON_PHONE\":1}}"));
        ok("flag priority (SHOW_ON_PHONE beats FETCH_REQ, as Samsung)", pr != null && pr.flag.equals("SHOW_ON_PHONE"));

        System.out.println("Calendar (sacalendar protocol):");
        TimeZone ath = TimeZone.getTimeZone("Europe/Athens");
        CalendarCodec.Instance ev = new CalendarCodec.Instance(); ev.eventId = 42; ev.begin = 1795000000000L; ev.end = ev.begin + 3600000;
        ev.title = "Dentist"; ev.location = "Main St"; ev.description = "line1\nline2"; ev.color = -16738680; ev.timezone = "Europe/Athens";
        ev.selfAttendeeStatus = 1; ev.editable = true; ev.deletable = true; ev.organizer = "me@x"; ev.reminders.add(new int[]{1, 10}); ev.reminders.add(new int[]{1, 60});
        String v = CalendarCodec.vcs(ev, true, ath);
        ok("vcs byte-exact layout (VCalComposer order, CRLF, folded description, VALARM minutes desc)", v.equals(
            "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:42\r\nDESCRIPTION:line1\r\n line2\r\nDTEND:" + CalendarCodec.dateTime(ev.end, ath) + "\r\nDTSTART:" + CalendarCodec.dateTime(ev.begin, ath)
            + "\r\nLOCATION:Main St\r\nSUMMARY:Dentist\r\nCOLOR:-16738680\r\nALLDAY:0\r\nTIMEZONE:Europe/Athens\r\nSTATUS:CONFIRMED\r\nORIGINALSTART:1795000000000\r\n"
            + "BEGIN:VALARM\r\nACTION:1\r\nTRIGGER:-PT60M\r\nACTION:1\r\nTRIGGER:-PT10M\r\nEND:VALARM\r\nREPEAT:0\r\nEDITABLE:1\r\nDELETABLE:1\r\nORGANIZER:me@x\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n\r\n"));
        ok("local wall-clock time with a literal Z (Samsung quirk): 1795000000000 in Athens", CalendarCodec.dateTime(1795000000000L, ath).equals(CalendarCodec.dateTime(1795000000000L + 7200000L, TimeZone.getTimeZone("UTC"))));
        ok("no VALARM unless reminder:on", !CalendarCodec.vcs(ev, false, ath).contains("VALARM"));
        CalendarCodec.Instance lng = new CalendarCodec.Instance(); lng.eventId = 1; lng.title = "x".repeat(150); lng.organizer = null;
        ok("texts cut to 101; null organizer printed as 'null'", CalendarCodec.vcs(lng, false, ath).contains("SUMMARY:" + "x".repeat(101) + "\r\n") && CalendarCodec.vcs(lng, false, ath).contains("ORGANIZER:null"));
        List<CalendarCodec.Instance> many = new ArrayList<>();
        for (int i = 0; i < 5; i++) { CalendarCodec.Instance ci = new CalendarCodec.Instance(); ci.eventId = i; ci.allDay = true; many.add(ci); }
        for (int i = 0; i < 5; i++) { CalendarCodec.Instance ci = new CalendarCodec.Instance(); ci.eventId = 10 + i; ci.begin = i; many.add(ci); }
        List<CalendarCodec.Instance> sel = CalendarCodec.select(many, 6, 2);
        ok("caps: all-day first (2), then latest timed until total 6", sel.size() == 6 && sel.get(0).allDay && sel.get(1).allDay && !sel.get(2).allDay && sel.get(2).begin == 4);

        r.cal.add(ev); nr = r.replies.size();
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-sequence-req\"}"));
        ok("sequence -1 before first change-req", r.replies.get(r.replies.size() - 1).endsWith("\"sequence\":-1}"));
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-change-req\",\"supportSync\":\"on\"}"));
        ok("change-req -> reset + success", r.replies.get(r.replies.size() - 1).equals("/system/calendar {\"msgId\":\"calendar-change-rsp\",\"result\":\"success\",\"reason\":0}") && r.calSync.sequence == 0);
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-listwithoption-req\",\"startTime\":1794900000000,\"endTime\":1795600000000,\"maxEventCnt\":100,\"maxAlldayEventCnt\":50,\"reminder\":\"on\"}"));
        String lr = r.replies.get(r.replies.size() - 1);
        ok("list-rsp: count 1 + escaped vcs with VALARM", lr.contains("calendar-listwithoption-rsp\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":1") && lr.contains("UID:42\\r\\n") && lr.contains("VALARM"));
        nr = r.replies.size();
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-listwithoption-req\",\"startTime\":1,\"endTime\":2,\"maxEventCnt\":0,\"maxAlldayEventCnt\":5}"));
        ok("bad counts -> no reply (as Samsung)", r.replies.size() == nr);
        ev.title = "Dentist (moved)";
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-datechanged-req\",\"startTime\":1794900000000,\"endTime\":1795600000000}"));
        String ui = r.replies.get(r.replies.size() - 1);
        ok("datechanged -> rsp + update-ind (edit = deleted old + added new, sequence 1)", r.replies.get(r.replies.size() - 2).contains("calendar-datechanged-rsp\",\"result\":\"success\"")
            && ui.contains("\"count\":1,\"deleted_count\":1,\"sequence\":1") && ui.indexOf("\"vcs\"") < ui.indexOf("\"deleted_vcs\"") && ui.contains("Dentist (moved)"));
        ok("no change -> no update-ind", r.calSync.diff(WatchRouter.vcsFor(r, r.calSync, r.calSync.start, r.calSync.end)) == null);
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-firstdayofweek-req\"}"));
        ok("first day of week as string", r.replies.get(r.replies.size() - 1).matches(".*\"data\":\"[1-7]\"\\}"));
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-home-timezone-req\"}"));
        ok("home tz disabled", r.replies.get(r.replies.size() - 1).endsWith("\"preferences_home_tz_enabled\":false}"));
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-gearchange-req\",\"count\":3,\"list\":["
            + "{\"WATCHUID\":\"w-17\",\"TIMEZONE\":\"Europe/Athens\",\"ALLDAY\":0,\"DTSTART\":\"20261123T100000Z\",\"DTEND\":\"20261123T110000Z\",\"SUMMARY\":\"New from watch\",\"ALARM_LIST\":[{\"TRIGGER\":15,\"ACTION\":1}]},"
            + "{\"UID\":42,\"REPEAT\":0,\"DTSTART\":\"20261124T090000\",\"DTEND\":\"20261124T093000\",\"SUMMARY\":\"Dentist (edited)\"},"
            + "{\"UID\":7,\"ISDELETED\":\"1\",\"REPEAT\":1,\"ORIGINALSTART\":1795000000000}]}"));
        ok("watch edits -> success reply, then push", r.replies.get(r.replies.size() - 1).contains("calendar-gearchange-rsp\",\"result\":\"success\"") && r.pushed);
        CalendarCodec.Edit e0 = r.edits.get(0), e1 = r.edits.get(1), e2 = r.edits.get(2);
        ok("new event: no UID, watch id, Z time = UTC, alarm", e0.uid == -1 && "w-17".equals(e0.watchUid) && e0.start == 1795428000000L && e0.alarms.size() == 1 && e0.alarms.get(0)[1] == 15);
        ok("edit: UID 42, local time (no Z) in phone zone", e1.uid == 42 && !e1.deleted && e1.start == CalendarCodec.parseTime("20261124T090000", ath) && "Dentist (edited)".equals(e1.summary));
        ok("delete one instance of a recurring event", e2.deleted && e2.repeat && e2.originalStart == 1795000000000L);
        ok("all-day date parsed as UTC midnight", CalendarCodec.parseTime("20261125", ath) == 1795564800000L);
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-action-req\",\"action\":\"dismiss\",\"id\":42,\"notifyId\":9,\"isEvent\":true}"));
        ok("watch dismissed a reminder -> rsp + handler", "42:9:true".equals(r.alertAct) && r.replies.get(r.replies.size() - 1).contains("calendar-action-rsp"));
        CalendarCodec.Instance wi = new CalendarCodec.Instance(); wi.eventId = 99; wi.watchUid = "w-17"; wi.organizer = "o";
        ok("vcs carries WATCHUID after UID for watch-created events", CalendarCodec.vcs(wi, false, ath).startsWith("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:99\r\nWATCHUID:w-17\r\n"));
        w.route(WatchRouter.P_CALENDAR, u("{\"msgId\":\"calendar-gearchange-req\",\"list\":[{bad"));
        ok("malformed watch edit -> failure reply", r.replies.get(r.replies.size() - 1).contains("calendar-gearchange-rsp\",\"result\":\"failure\""));
        CalendarCodec.Sync cs = new CalendarCodec.Sync(); cs.reset(true);
        String v1 = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:42\r\nSUMMARY:A\r\n", v2 = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:42\r\nSUMMARY:B\r\n", o = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:420\r\n";
        cs.list(0, 10, Arrays.asList(v1, o));
        ok("conflict: unchanged phone copy -> apply", !cs.phoneChanged(42, Arrays.asList(v1, o + "X")));
        ok("conflict: phone changed it since sync -> drop watch edit", cs.phoneChanged(42, Arrays.asList(v2, o)));
        // ---- contacts
        int c0 = r.replies.size();
        w.onServiceConnected(WatchRouter.P_CONTACTS);
        ok("contacts connect: key sent SECURE right away", r.secureReplies.size() > 0 && r.secureReplies.get(r.secureReplies.size() - 1).startsWith("/system/b2contacts key :") && r.con.contains("conn;"));
        int k0 = r.secureReplies.size(), conns = r.con.split("conn;", -1).length;
        w.contactsKey();
        ok("key sent again: secure, without a second connect", r.secureReplies.size() == k0 + 1 && r.secureReplies.get(k0).startsWith("/system/b2contacts key :") && r.con.split("conn;", -1).length == conns);
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-getfeature-req\",\"requestId\":3,\"version\":\"1.30\",\"feature\":\"[{\\\"callMaxCount\\\":500}]\"}"));
        ok("getfeature -> rsp 1.35, requestId echoed as string; crypt on (msgId)", r.replies.get(r.replies.size() - 1).equals("/system/b2contacts {\"msgId\":\"contacts-getfeature-rsp\",\"requestId\":\"3\",\"version\":\"1.35\",\"feature\":[{\"supportLog\":false}],\"result\":\"success\"}") && r.crypt);
        w.route(WatchRouter.P_CONTACTS, u("Request_Initial_Sync_Contact"));
        ok("bare initial sync -> bare response first, then sync; crypt off", r.replies.get(r.replies.size() - 1).equals("/system/b2contacts Response_Initial_Sync_Contact") && r.con.endsWith("initial;") && !r.crypt);
        w.route(WatchRouter.P_CONTACTS, u("Request_Resume_Sync_Contact"));
        ok("resume, same watch -> Response_Resume_Sync_Contact", r.replies.get(r.replies.size() - 1).equals("/system/b2contacts Response_Resume_Sync_Contact"));
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-getphoto-req\",\"contactId\":11,\"requestId\":4,\"photoSize\":240}"));
        ok("getphoto -> app sends file, rsp success", r.con.contains("photo11/240;") && r.replies.get(r.replies.size() - 1).equals("/system/b2contacts {\"msgId\":\"contacts-getphoto-rsp\",\"contactId\":11,\"requestId\":\"4\",\"result\":\"success\"}"));
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-addcontacts-req\",\"requestId\":\"9\",\"rawContacts\":{\"raw_contact_list\":[{\"data_list\":[{\"data\":{\"first\":\"A\"}}]}]}}"));
        ok("contact created on the watch -> inserted, rsp success", r.con.contains("add1;") && r.replies.get(r.replies.size() - 1).equals("/system/b2contacts {\"msgId\":\"contacts-addcontacts-rsp\",\"requestId\":\"9\",\"result\":\"success\"}"));
        w.route(WatchRouter.P_CONTACTS, u("Initial_Sync_Logs"));
        ok("call logs: bare response then sync", r.replies.get(r.replies.size() - 1).equals("/system/b2contacts Response_Initial_Sync_Logs") && r.logs.contains("initial;"));
        w.route(WatchRouter.P_CONTACTS, u("Request_get_all_log_ids"));
        ok("call logs: all ids", r.replies.get(r.replies.size() - 1).equals("/system/b2contacts Response_get_all_log_ids:3,4,"));
        w.route(WatchRouter.P_CONTACTS, u("Request_get_log_records_for_ids:3,4"));
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"logs-activatesync-req\",\"requestId\":\"2\",\"value\":false}"));
        ok("call logs: records requested, sync switched off + rsp", r.logs.contains("rec[3, 4];") && r.logs.contains("actfalse;") && r.replies.get(r.replies.size() - 1).equals("/system/b2contacts {\"msgId\":\"logs-activatesync-rsp\",\"requestId\":\"2\",\"result\":\"success\"}"));
        int c1 = r.replies.size(); w.route(WatchRouter.P_CONTACTS, u("Request_Sync_Emergency_Contact"));
        ok("emergency contacts (Samsung-only): ignored", r.replies.size() == c1);
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-getfeature-req\"}"));
        ok("getfeature without requestId: no reply (Samsung throws)", r.replies.size() == c1);
        int s1 = r.secureReplies.size();
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-getbuddy-req\",\"requestId\":\"6\",\"withRawContact\":\"true\"}"));
        ok("buddy list: asked with raw contacts, answered SECURE with requestId as a number", r.con.endsWith("buddiestrue;") && r.secureReplies.size() == s1 + 1
            && r.secureReplies.get(s1).equals("/system/b2contacts {\"msgId\":\"contacts-getbuddy-rsp\",\"requestId\":6,\"buddyList\":[{\"contact_id\":5}]}"));
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-getbuddy-req\",\"requestId\":7}"));
        ok("buddy list: without raw contacts", r.con.endsWith("buddiesfalse;"));
        w.route(WatchRouter.P_CONTACTS, u("{\"msgId\":\"contacts-launchbuddy-req\"}"));
        ok("edit buddies: the phone shows its favourites, rsp plain", r.con.endsWith("editbuddies;") && r.replies.get(r.replies.size() - 1).equals("/system/b2contacts {\"msgId\":\"contacts-launchbuddy-rsp\"}"));
        ContactsCodec.Buddies pushed = new ContactsCodec.Buddies(); pushed.contactIds.add(8L); pushed.contactIds.add(3L);
        w.contactsBuddiesChanged(pushed);
        ok("changed favourites pushed SECURE with requestId 0", r.secureReplies.get(r.secureReplies.size() - 1).equals("/system/b2contacts {\"msgId\":\"contacts-getbuddy-rsp\",\"requestId\":0,\"buddyList\":[{\"contact_id\":8},{\"contact_id\":3}]}"));

        // ---- reminders (no Samsung Reminder app)
        w.route(WatchRouter.P_REMINDER, u("{\"msgId\":\"reminder-sync-supported-req\",\"specVersion\":3}"));
        ok("reminder: not supported, reason 2", r.replies.get(r.replies.size() - 1).equals("/system/reminder {\"msgId\":\"reminder-sync-supported-rsp\",\"support\":false,\"reason\":2}"));
        w.route(WatchRouter.P_REMINDER, u("{\"msgId\":\"reminder-gear-update-ind\"}"));
        ok("reminder: watch edit -> gear-update-ack unsupported", r.replies.get(r.replies.size() - 1).equals("/system/reminder {\"msgId\":\"reminder-gear-update-ack\",\"support\":false,\"reason\":2}"));
        int rn = r.replies.size(); w.route(WatchRouter.P_REMINDER, u("{\"x\":1}"));
        ok("reminder: no msgId -> dropped", r.replies.size() == rn);

        // ---- gallery + music transfer
        String G = "/app/gallery/receiver ", T = "/app/gallery/transfer ", M = "/system/musictransfer ";
        w.route(WatchRouter.P_GALLERY_RX, u("{\"msgId\":\"sacamera-transfer-cnt\",\"tID\":12,\"transfer_count\":3}"));
        ok("watch announces 3 pictures -> cnt-ack with tID", r.replies.get(r.replies.size() - 1).equals(G + "{\"msgId\":\"sacamera-transfer-cnt-ack\",\"tID\":12}") && r.gal.contains("in3;"));
        w.route(WatchRouter.P_GALLERY_RX, u("{\"msgId\":\"sacamera-transfer-done\",\"transfer_done_reason\":1,\"tID\":12}"));
        w.route(WatchRouter.P_GALLERY_RX, u("{\"msgId\":\"gallerytransfer-cmd-req\",\"tID\":5,\"key\":\"open-dialog-send-media\"}"));
        ok("done + cmd-req echoed, opens send UI", r.gal.contains("done1;") && r.gal.contains("ui;") && r.replies.get(r.replies.size() - 1).equals(G + "{\"msgId\":\"gallerytransfer-cmd-res\",\"tID\":5,\"key\":\"open-dialog-send-media\"}"));
        w.route(WatchRouter.P_GALLERY_RX, u("{\"msgId\":\"gallerytransfer-gear-manual-start-ind\",\"result\":\"success\",\"list\":[{\"filename\":\"a.jpg\",\"size\":3}]}"));
        ok("gear manual start -> nothing duplicated", r.replies.get(r.replies.size() - 1).equals(G + "{\"msgId\":\"gallerytransfer-gear-manual-start-rsp\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"version\":3}"));
        w.route(WatchRouter.P_GALLERY_TX, u("{\"msgId\":\"gallerytransfer-manual-start-rsp\",\"result\":\"success\",\"list\":[{\"filename\":\"/storage/emulated/0/DCIM/a.jpg\",\"size\":9}]}"));
        w.route(WatchRouter.P_GALLERY_TX, u("{\"msgId\":\"gallerytransfer-manual-end-rsp\"}"));
        ok("gallery send: duplicates and end reported", r.push.contains("/app/gallery/transfer:dup[/storage/emulated/0/DCIM/a.jpg];") && r.push.contains("/app/gallery/transfer:end;"));
        int before = r.replies.size();
        w.route(WatchRouter.P_GALLERY_TX, u("{\"msgId\":\"gallerytransfer-start-req\",\"tID\":7}"));
        ok("auto-sync request -> no answer (as Samsung with auto-sync off)", r.replies.size() == before && !String.join(";", r.ev).contains("gallerytransfer-start-req"));
        ok("manual-start-ind (no tID), face data empty, stop, end", new String(GalleryCodec.manualStartInd(Arrays.asList(new GalleryCodec.Item("/x/a.jpg", 5))), StandardCharsets.UTF_8)
                .equals("{\"msgId\":\"gallerytransfer-manual-start-ind\",\"result\":\"success\",\"reason\":\"enable\",\"list\":[{\"size\":5,\"filename\":\"/x/a.jpg\"}],\"version\":3}")
            && new String(GalleryCodec.faceDataEmpty(4, "/x/a.jpg"), StandardCharsets.UTF_8).equals("{\"msgId\":\"gallerytransfer-send-face-data\",\"tID\":4,\"filename\":\"/x/a.jpg\",\"orientation\":\"\",\"width\":\"\",\"height\":\"\",\"count\":\"0\",\"list\":[]}")
            && new String(GalleryCodec.sendStopInd(4, true), StandardCharsets.UTF_8).equals("{\"msgId\":\"gallerytransfer-send-stop-ind\",\"tID\":4,\"reason\":\"complete\"}")
            && new String(GalleryCodec.sendStartInd(-1), StandardCharsets.UTF_8).equals("{\"msgId\":\"gallerytransfer-send-start-ind\"}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"capability-feature-ind\",\"features\":[{\"id\":\"musictransfer/freeSpace\",\"freeSpace\":1000}]}"));
        ok("music capability -> setting-ind auto off", r.replies.get(r.replies.size() - 1).equals(M + "{\"msgId\":\"musictransfer-setting-ind\",\"auto\":\"off\"}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-manual-start-rsp\",\"list\":[{\"filename\":\"/m/a.mp3\",\"size\":1,\"title\":\"A\",\"albumid\":2}],\"sendDelay\":0}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-cancel-req\",\"reason\":\"cooldown\",\"success\":\"0\",\"fail\":\"0\"}"));
        ok("music duplicates + watch cancel", r.push.contains("/system/musictransfer:dup[/m/a.mp3];") && r.push.contains("/system/musictransfer:cancel:cooldown;"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-start-req\"}"));
        ok("music auto-sync -> start-rsp disable", r.replies.get(r.replies.size() - 1).equals(M + "{\"msgId\":\"musictransfer-start-rsp\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"playlist\":[],\"version\":2}"));
        int nm = r.replies.size();
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-send-req\",\"list\":[{\"filename\":\"/m/a.mp3\"}],\"result\":\"success\"}"));
        ok("music send-req ignored while auto-sync is off", r.musicWant.isEmpty() && r.replies.size() == nm);
        r.musicAuto = true;
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-setting-req\"}"));
        ok("music auto-sync on -> setting-rsp on", r.replies.get(r.replies.size() - 1).equals(M + "{\"msgId\":\"musictransfer-setting-rsp\",\"auto\":\"on\"}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-start-req\"}"));
        ok("music auto-sync on -> start-rsp enable with the list", r.replies.get(r.replies.size() - 1).equals(M
            + "{\"msgId\":\"musictransfer-start-rsp\",\"result\":\"success\",\"reason\":\"enable\",\"list\":[{\"size\":10,\"filename\":\"/m/a.mp3\",\"title\":\"A\",\"albumid\":0}],\"playlist\":[],\"version\":2}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-send-req\",\"list\":[{\"filename\":\"/m/a.mp3\"}],\"totalCount\":1,\"result\":\"success\"}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-send-req\",\"list\":[],\"exceedStorageLimit\":\"true\"}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-send-req\",\"result\":\"disable\"}"));
        ok("music send-req -> tracks asked for; empty and disable ignored", r.musicWant.equals("[/m/a.mp3];"));
        r.musicAuto = false;
        ok("music manual-start-ind track json; stop/cancel", new String(MusicTransferCodec.manualStartInd(Arrays.asList(new MusicTransferCodec.Track("/m/a.mp3", "A", 10, 3))), StandardCharsets.UTF_8)
                .equals("{\"msgId\":\"musictransfer-manual-start-ind\",\"list\":[{\"size\":10,\"filename\":\"/m/a.mp3\",\"title\":\"A\",\"albumid\":3}]}")
            && new String(MusicTransferCodec.sendStopInd(2), StandardCharsets.UTF_8).equals("{\"msgId\":\"musictransfer-send-stop-ind\",\"reason\":\"complete\",\"success\":\"2\",\"fail\":0}")
            && new String(MusicTransferCodec.cancelReq("user-cancel", 1, 0), StandardCharsets.UTF_8).equals("{\"msgId\":\"musictransfer-cancel-req\",\"reason\":\"user-cancel\",\"success\":\"1\",\"fail\":\"0\"}"));

        // ---- voice memo
        w.route(WatchRouter.P_VOICEMEMO, u("{\"msgId\":\"voicememo-autotransfer-req\"}"));
        ok("autotransfer-req -> rsp with the setting", r.replies.get(r.replies.size() - 1).equals("/system/voicememo {\"msgId\":\"voicememo-autotransfer-rsp\",\"transfer_state\":1}"));
        w.route(WatchRouter.P_VOICEMEMO, u("{\"msgId\":\"voicememo-autotransfer_cnt-rsp\",\"transfer_cnt\":2}"));
        ok("cnt -> ok-req", r.replies.get(r.replies.size() - 1).equals("/system/voicememo {\"msgId\":\"voicememo-autotransfer_ok-req\"}") && r.vmEv.contains("voicememo-autotransfer_cnt-rsp"));
        w.route(WatchRouter.P_VOICEMEMO, u("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":\"/opt/usr/media/Voice 001.m4a\",\"transfer_filesize\":12345,\"stt_data\":\"hello world\"}"));
        ok("filesize-req -> rest = free - size - 30 MiB, and expect the file", r.replies.get(r.replies.size() - 1).equals("/system/voicememo {\"msgId\":\"voicememo-autotransfer_filesize-rsp\",\"transfer_filepath\":\"/opt/usr/media/Voice 001.m4a\",\"transfer_rest_memory\":" + (100_000_000L - 12345 - 31457280L) + "}")
            && "/opt/usr/media/Voice 001.m4a|12345|hello world".equals(r.vmExpect));
        r.vmExpect = null;
        w.route(WatchRouter.P_VOICEMEMO, u("{\"msgId\":\"voicememo-autotransfer_filesize-req\",\"transfer_filepath\":\"big.m4a\",\"transfer_filesize\":99999999}"));
        ok("no room -> negative rest, not expected; stt optional", r.replies.get(r.replies.size() - 1).contains("\"transfer_rest_memory\":-") && r.vmExpect == null);
        w.route(WatchRouter.P_VOICEMEMO, u("{\"msgId\":\"voicememo-emergency-req\"}"));
        ok("emergency -> rsp", r.replies.get(r.replies.size() - 1).equals("/system/voicememo {\"msgId\":\"voicememo-emergency-rsp\"}"));
        ok("basename", VoiceMemoCodec.basename("/a/b/Voice 2.m4a").equals("Voice 2.m4a") && VoiceMemoCodec.basename("x.amr").equals("x.amr"));

        // ---- messages (minimessage)
        int m0 = r.replies.size();
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"peer_attached\",\"status\":1,\"feature\":{\"features\":[\"supportReadAndDeleteAck\",\"GroupMessage\"]}}"));
        ok("peer_attached -> support_features (none) + InitialSyncTimeInd", r.replies.size() == m0 + 2
            && r.replies.get(m0).equals("/app/minimessage {\"features\":[],\"action\":\"support_features\"}")
            && r.replies.get(m0 + 1).equals("/app/minimessage {\"action\":\"InitialSyncTimeInd\",\"time\":1700000000000}")
            && r.feats.contains("GroupMessage"));
        ok("peer_attached: messagesReady after both replies (texts follow the handshake)", r.readyAfterReplies == m0 + 2);
        int rd0 = r.replies.size();
        w.route(WatchRouter.P_MESSAGES, u("{\"msgId\":1,\"param\":{\"application\":\"sms\",\"itemId\":[3],\"action\":\"NotificationUpdateParam\"},\"action\":\"NotificationUpdateMessage\"}"));
        ok("read on the watch (no sendId) -> phone told, no ack", r.readOnWatch != null && r.readOnWatch.equals(Arrays.asList(3L)) && r.replies.size() == rd0);
        w.route(WatchRouter.P_MESSAGES, u("{\"count\":1,\"updatedList\":[{\"application\":\"sms\",\"itemId\":[4]}],\"sendId\":77,\"action\":\"NotificationUpdatedListMessageRequest\"}"));
        ok("read list with sendId -> ack with its type (watch supports it), phone told", r.readOnWatch.equals(Arrays.asList(4L)) && r.replies.size() == rd0 + 1
            && r.replies.get(rd0).equals("/app/minimessage {\"action\":\"notification_ack_status\",\"sendId\":77,\"type\":\"NotificationUpdatedListMessageRequest\"}"));
        w.route(WatchRouter.P_MESSAGES, u("{\"deletedList\":[{\"application\":\"sms\",\"itemId\":[21]}],\"count\":1,\"sendId\":78,\"action\":\"DeletedMessageListInd\"}"));
        ok("deleted on the watch -> ack, phone told", r.deletedOnWatch != null && r.deletedOnWatch.equals(Arrays.asList(21L)) && r.replies.size() == rd0 + 2
            && r.replies.get(rd0 + 1).contains("\"sendId\":78"));
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"send_message\",\"recipients\":\"+15551234;+15556789\",\"body\":\"On my way\",\"msgid\":12,\"sendId\":987654321}"));
        ok("send_message: immediate ack with type (watch supports it), then send", r.replies.get(r.replies.size() - 1).equals("/app/minimessage {\"action\":\"notification_ack_status\",\"sendId\":987654321,\"type\":\"send_message\"}")
            && r.sms != null && r.sms.recipients.size() == 2 && r.sms.recipients.get(1).equals("+15556789") && r.sms.body.equals("On my way") && r.sms.msgid == 12);
        r.sms = null; int m1 = r.replies.size();
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"enabled_channel\",\"x\":1}"));
        ok("messages enabled_channel: ignored quietly (as Samsung)", r.last().equals("ignored:/app/minimessage:enabled_channel"));
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"ResetMsgInd\"}"));
        ok("messages other unsupported action: still reported", r.last().startsWith("unhandled:/app/minimessage:"));
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"send_message\",\"recipients\":\"\",\"body\":\"x\"}"));
        ok("send_message without recipients: dropped silently", r.sms == null && r.replies.size() == m1);
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"notification_ack_status\",\"sendId\":555,\"type\":\"respond_message_status\"}"));
        ok("watch ack -> stop retry", r.msgAck == 555);
        r.readOnWatch = null;
        w.route(WatchRouter.P_MESSAGES, u("{\"msgId\":1,\"param\":{\"application\":\"sms\",\"itemId\":[9],\"action\":\"NotificationUpdateParam\"},\"action\":\"NotificationUpdateMessage\"}"));
        ok("mark-read (nested action) recognised and passed to the phone", r.readOnWatch != null && r.readOnWatch.equals(Arrays.asList(9L))
            && r.ev.stream().noneMatch(x -> x.contains("NotificationUpdateParam")));
        w.route(WatchRouter.P_MESSAGES, u("{\"action\":\"show_on_device_request\",\"msgid\":44,\"msgtype\":\"sms\",\"number\":\"+1555\"}"));
        ok("show on device", "44/sms/+1555".equals(r.shown));
        ok("respond_message_status json", new String(MessagesCodec.status(12, 77, 2, "On my way", 301, 1700000000123L), StandardCharsets.UTF_8)
            .equals("{\"action\":\"respond_message_status\",\"id\":12,\"sendId\":77,\"status\":2,\"body\":\"On my way\",\"itemId\":301,\"application\":\"sms\",\"dateTime\":1700000000123}"));

        // ---- camera remote: handed to the app as is (CameraRemote, tested in CameraTests)
        Rec rc = new Rec();
        new WatchRouter(rc, rc).route(WatchRouter.P_CAMERA, u("{\"msgId\":\"request-take-picture\"}"));
        ok("camera: without the app's handler -> unhandled", rc.ev.size() == 1 && rc.ev.get(0).startsWith("unhandled:/wearable/cameracontrol:camera remote not available"));

        // ---- location (lbs-server)
        int n0 = r.replies.size();
        w.onServiceConnected(WatchRouter.P_LBS);
        ok("lbs connect: status per method (gps enabled=3, wps disabled=2), result 2", r.replies.size() == n0 + 2
            && r.replies.get(n0).equals("/system/lbs-server {\"msgId\":\"lbs-tracking-location-rsp\",\"result\":2,\"reason\":3,\"method\":1,\"timestamp\":0,\"latitude\":0.0,\"longitude\":0.0,\"altitude\":0.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":0.0,\"v_accuracy\":-1.0}")
            && r.replies.get(n0 + 1).contains("\"reason\":2,\"method\":2"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":1}"));
        ok("start gps: default interval 5 s, status first", r.lbs.equals("start1/5/0;") && r.replies.get(r.replies.size() - 1).contains("\"reason\":3,\"method\":1"));
        int n1 = r.replies.size();
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":1,\"interval\":2}"));
        ok("start while running: ignored", r.lbs.equals("start1/5/0;") && r.replies.size() == n1);
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":3,\"interval\":10}"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":4,\"batchingInterval\":60}"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":2}"));
        ok("change interval, batching, stop", r.lbs.equals("start1/5/0;int1/10;batch60;stop1;"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":2,\"cmd\":1}"));
        ok("wps default interval 20 s", r.lbs.endsWith("start2/20/0;"));
        r.lbsPerm = false; int n2 = r.replies.size(); r.lbsOn.clear();
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-tracking-location-req\",\"method\":1,\"cmd\":1}"));
        ok("no permission: silent, nothing started", r.replies.size() == n2 && !r.lbsOn.contains(1));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-location-setting-check-req\"}"));
        ok("setting check: gps 2 enabled, wps 1 disabled", r.replies.get(r.replies.size() - 1).equals("/system/lbs-server {\"msgId\":\"lbs-location-setting-check-rsp\",\"gpsSettings\":2,\"wpsSettings\":1}"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-switch-location-setting-req\",\"method\":2}"));
        ok("switch setting: not supported (3)", r.replies.get(r.replies.size() - 1).equals("/system/lbs-server {\"msgId\":\"lbs-switch-location-setting-rsp\",\"result\":3}"));
        int gpR = r.replies.size();
        w.route(WatchRouter.P_LBS, u("{\"msgId\": \"lbs-gps-plus-req\", \"method\":2}"));     // as a Galaxy Watch3 sends it
        for (int k = 0; k < 50 && !r.gpsPlus.contains("send2"); k++) Thread.sleep(20);
        ok("gps-plus: download (default timeout 60), answer, then send", r.gpsPlus.equals(Arrays.asList("get2/60", "send2"))
            && r.replies.get(gpR).equals("/system/lbs-server {\"msgId\":\"lbs-gps-plus-rsp\",\"method\":2,\"reason\":0,\"result\":1}"));
        r.gpsPlus.clear(); r.gpsPlusReason = LbsCodec.GP_NO_NETWORK; gpR = r.replies.size();
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-gps-plus-req\",\"method\":2,\"timeout\":30}"));
        for (int k = 0; k < 50 && r.replies.size() == gpR; k++) Thread.sleep(20);
        Thread.sleep(50);
        ok("gps-plus failure: result 2 with the reason, no file", r.gpsPlus.equals(Arrays.asList("get2/30"))
            && r.replies.get(gpR).equals("/system/lbs-server {\"msgId\":\"lbs-gps-plus-rsp\",\"method\":2,\"reason\":2,\"result\":2}"));
        w.route(WatchRouter.P_LBS, u("{\"msgId\":\"lbs-ntp-time-req\",\"method\":1,\"timeout\":3000}"));
        for (int k = 0; k < 50 && !r.replies.get(r.replies.size() - 1).contains("lbs-ntp-time-rsp"); k++) Thread.sleep(20);   // answered asynchronously
        ok("ntp rsp", r.replies.get(r.replies.size() - 1).matches("/system/lbs-server \\{\"msgId\":\"lbs-ntp-time-rsp\",\"result\":1,\"reason\":1,\"method\":1,\"ntptime\":20\\d\\d,\"uncertainty\":\\d+\\}"));
        ok("fix json", new String(LbsCodec.fix(new LbsCodec.Fix(1, 1763800000000L, 52.37, 4.89, 12, 0, 0, 8.5)), StandardCharsets.UTF_8)
            .equals("{\"msgId\":\"lbs-tracking-location-rsp\",\"result\":1,\"reason\":0,\"method\":1,\"timestamp\":1763800000000,\"latitude\":52.37,\"longitude\":4.89,\"altitude\":12.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":8.5,\"v_accuracy\":-1.0}"));
        ok("batch json (method 3, locationInfo)", new String(LbsCodec.batch(Arrays.asList(new LbsCodec.Fix(1, 5, 1, 2, 3, 4, 5, 6)), true), StandardCharsets.UTF_8)
            .startsWith("{\"msgId\":\"lbs-tracking-location-rsp\",\"result\":1,\"reason\":0,\"method\":3,\"locationInfo\":[{\"method\":1,\"timestamp\":5,"));
        ok("action-ind", new String(CalendarCodec.actionInd(42, 9, "V"), StandardCharsets.UTF_8).equals("{\"msgId\":\"calendar-action-ind\",\"id\":42,\"notifyId\":9,\"vcs\":\"V\"}"));

        System.out.println("Others:");
        w.route(WatchRouter.P_HOSTMANAGER, u("{\"msgId\":\"mgr_status_battery\",\"level\":80}"));
        ok("host manager -> msgId", r.last().equals("hm:mgr_status_battery"));
        w.route(WatchRouter.P_HOSTMANAGER, u("garbage"));
        ok("host manager without msgId -> unhandled", r.last().startsWith("unhandled:/system/hostmanager"));
        System.out.println("Health (plugin shealthproviders):");
        w.route(WatchRouter.P_PEDOMETER, new byte[]{1, 2, 3, 4});
        ok("unrecognised health bytes -> raw handler", r.last().equals("pedo:4"));
        nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u("{\"capability_type\":\"com.samsung.shealth.REQUEST_CAPABILITY\",\"receiver\":\"wearable_manager\",\"sender\":\"wearable\"}"));
        ok("manager capability -> plugin's RESPONSE_CAPABILITY (uninstalled by default)", r.replies.size() == nr + 1
            && r.replies.get(nr).contains("\"capability_type\":\"com.samsung.shealth.RESPONSE_CAPABILITY\"") && r.replies.get(nr).contains("\"status\":\"uninstalled\"")
            && r.replies.get(nr).contains("\"health_version\":-1") && r.replies.get(nr).contains("tileViewer"));
        w.route(WatchRouter.P_PEDOMETER, u("{\"capability_type\":\"com.samsung.wearable.app.shealth.REQUEST_CAPABILITY\",\"receiver\":\"shealth\"}"));
        ok("capability for Samsung Health -> kept, not answered", "CAPABILITY".equals(r.healthKind));
        String tile = "{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\",\"action_message_feature\":\"tileViewer\",\"timeStamp\":0,"
            + "\"data\":{\"message_info\":{\"action\":\"RESPONSE_DATA\",\"version\":1000},\"summary_data\":[{\"id\":\"a\",\"time\":1795000000000,\"time_offset\":7200000,"
            + "\"steps\":{\"steps\":8421,\"goal\":6000},\"floor\":{\"floors\":7,\"goal\":10},\"hrm_last_value\":64,\"sleep_duration\":26100000,\"sum_calorie\":1830,"
            + "\"exercise_results\":[{\"id\":\"x1\",\"start_time\":1794990000000,\"end_time\":1794991800000,\"time_offset\":7200000,\"exercise_type\":1002,\"calorie\":210.5,\"distance\":4.2,\"count\":0,\"duration\":1800000}]}]}}";
        nr = r.replies.size(); w.route(WatchRouter.P_PEDOMETER, u(tile));
        ok("tile summary parsed (steps, goal, floors, HR, sleep ms, kcal, exercise)", r.summary != null && r.summary.steps == 8421 && r.summary.stepGoal == 6000
            && r.summary.floors == 7 && r.summary.lastHeartRate == 64 && r.summary.sleepMs == 26100000L && r.summary.calories == 1830
            && r.summary.exercises.size() == 1 && r.summary.exercises.get(0).type == 1002 && r.summary.exercises.get(0).calories == 210.5);
        ok("tile summary -> RES_ACTION completed", r.replies.get(nr).contains("com.samsung.health.RES_ACTION_MESSAGE") && r.replies.get(nr).contains("\"action_message_result\":\"completed\""));
        r.summary = null; w.route(WatchRouter.P_PEDOMETER, HealthWireCodec.compress(u(tile), "gzip"));
        ok("COMP/gzip-wrapped summary inflated + parsed", r.summary != null && r.summary.steps == 8421);
        r.summary = null; w.route(WatchRouter.P_PEDOMETER, HealthWireCodec.compress(u(tile), "zlib"));
        ok("COMP/zlib-wrapped summary inflated + parsed", r.summary != null && r.summary.steps == 8421);
        w.route(WatchRouter.P_PEDOMETER, u("{\"message\":\"REQUEST\",\"sender\":\"wearable\",\"receiver\":\"shealth\",\"version\":5.03,\"device\":\"10050\",\"sequence_num\":3,\"type\":\"DATA\",\"body\":\"{}\"}"));
        ok("WearableMessage envelope -> kept for Samsung Health decoding", "ENVELOPE".equals(r.healthKind));
        System.out.println("Samsung Health role (SHEALTH-SIDE):");
        r.shOn = true; r.phoneSync = 1795000000000L; nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u("{\"capability_type\":\"com.samsung.wearable.app.shealth.REQUEST_CAPABILITY\",\"sender\":\"wearable\",\"receiver\":\"shealth\","
            + "\"protocol_version\":4.51,\"device_type\":10050,\"device_id\":\"abc\",\"wearable_message\":\"{\\\"message_version\\\":5.03,\\\"message_support\\\":true,\\\"message_compression\\\":true}\","
            + "\"sync_address\":{\"common_sync\":\"com.samsung.wearable.shealth.syncmanager\"}}"));
        String capRsp = r.replies.get(nr), trig = r.replies.get(nr + 1);
        ok("capability -> Samsung Health RESPONSE_CAPABILITY (4.51, 5.03, message_support)", capRsp.contains("\"capability_type\":\"com.samsung.shealth.RESPONSE_CAPABILITY\"")
            && capRsp.contains("\"protocol_version\":4.51") && capRsp.contains("\"message_support\":true") && capRsp.contains("\"sender\":\"shealth\""));
        ok("watch capability stored (string sub-object, sync address, compression)", r.sh.capabilityReceived && r.sh.watchCompression
            && r.sh.watchSyncAddress.equals("com.samsung.wearable.shealth.syncmanager") && r.sh.deviceType.equals("10050"));
        ShealthSync.Envelope te = ShealthSync.parseEnvelope(trig.substring(trig.indexOf(' ') + 1));
        ok("then REQUEST_DATA to the watch's sync address, gzip+base64 body", te != null && te.message.equals("REQUEST") && te.type.equals("DATA")
            && te.receiver.equals("com.samsung.wearable.shealth.syncmanager") && !te.body.startsWith("{")
            && ShealthSync.decodeBody(te.body).contains("\"action\":\"REQUEST_DATA\""));
        ok("... carrying the phone's last sync time for this watch (0 makes the watch resend 30 days)", ShealthSync.decodeBody(te.body).contains("\"last_sync_time\":1795000000000"));
        // "show on phone" (WearableLaunchManager): view + target_id + device_id
        String launch = "{\"message\":\"REQUEST\",\"type\":\"MESSAGE\",\"version\":5.03,\"sequence_num\":9,\"device\":\"10050\","
            + "\"sender\":\"com.samsung.wearable.app.shealth.launch\",\"receiver\":\"com.samsung.android.app.shealth.wearable.launch\",\"body\":\"%s\"}";
        String survey = "{\\\"action\\\":\\\"view\\\",\\\"target_id\\\":\\\"tracker.cycle.survey\\\",\\\"device_id\\\":\\\"abc\\\"}";
        r.cycleOn = true; nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u(String.format(launch, survey)));
        ShealthSync.Envelope launchRsp = ShealthSync.parseEnvelope(r.replies.get(nr).substring(r.replies.get(nr).indexOf(' ') + 1));
        ok("show on phone, cycle survey -> period picker, RESPONSE SUCCESS with the same sequence", r.surveys == 1 && launchRsp != null
            && launchRsp.message.equals("RESPONSE") && launchRsp.seq == 9 && ShealthSync.decodeBody(launchRsp.body).contains("SUCCESS"));
        r.cycleOn = false; nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u(String.format(launch, survey)));
        ok("... with cycle tracking off -> ILLEGAL_STATE, nothing opened", r.surveys == 1 && launchResult(r.replies.get(nr)).contains("ILLEGAL_STATE"));
        nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u(String.format(launch, survey.replace("tracker.cycle.survey", "together.challenge"))));
        ok("show on phone, another target -> ILLEGAL_STATE (no such screen here)", launchResult(r.replies.get(nr)).contains("ILLEGAL_STATE"));
        nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u(String.format(launch, survey.replace("view", "edit"))));
        ok("show on phone, an action other than view -> ILLEGAL_ARGUMENT", launchResult(r.replies.get(nr)).contains("ILLEGAL_ARGUMENT"));
        String rows = "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"SM-R840\",\"is_last_chunk\":false,\"last_sync_time\":1795000000000}]},"
            + "{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},"
            + "{\"com.samsung.shealth.tracker.pedometer_step_count\":[{\"datauuid\":\"s1\",\"start_time\":1795000000000,\"end_time\":1795000059999,\"time_offset\":7200000,\"count\":87,\"distance\":61.5,\"calorie\":3.2}]},"
            + "{\"com.samsung.shealth.tracker.heart_rate\":[{\"datauuid\":\"h1\",\"start_time\":1795000000000,\"end_time\":1795000600000,\"heart_rate\":71,"
            + "\"binning_data\":\"[{\\\"heart_rate\\\":70,\\\"start_time\\\":1795000000000},{\\\"heart_rate\\\":73,\\\"start_time\\\":1795000300000}]\"}]},"
            + "{\"com.samsung.shealth.sleep\":[{\"datauuid\":\"z1\",\"start_time\":1794970000000,\"end_time\":1794995000000,\"sleep_score\":81}]},"
            + "{\"com.samsung.health.sleep_stage\":[{\"datauuid\":\"g1\",\"sleep_id\":\"z1\",\"start_time\":1794970000000,\"end_time\":1794971000000,\"stage\":40002},"
            + "{\"datauuid\":\"g2\",\"sleep_id\":\"z1\",\"start_time\":1794971000000,\"end_time\":1794972000000,\"stage\":40003}]},"
            + "{\"com.samsung.shealth.exercise\":[{\"datauuid\":\"e1\",\"start_time\":1794990000000,\"end_time\":1794991800000,\"exercise_type\":1002,\"calorie\":210,\"distance\":4200}]},"
            + "{\"com.samsung.health.floors_climbed\":[{\"datauuid\":\"f1\",\"start_time\":1795000000000,\"end_time\":1795003600000,\"floor\":3}]}]}";
        ShealthSync enc = new ShealthSync(); enc.watchCompression = true;
        String env = "{\"message\":\"REQUEST\",\"sender\":\"com.samsung.wearable.shealth.syncmanager\",\"receiver\":\"com.samsung.android.app.shealth.wearable.syncmanager\","
            + "\"version\":5.03,\"device\":\"10050\",\"sequence_num\":41,\"type\":\"DATA\",\"body\":" + AlarmCodec.quote(enc.encodeBody(rows)) + "}";
        nr = r.replies.size(); r.syncDone = false; w.route(WatchRouter.P_PEDOMETER, u(env));
        ShealthSync.Envelope re = ShealthSync.parseEnvelope(r.replies.get(nr).substring(r.replies.get(nr).indexOf(' ') + 1));
        ok("SYNC_DATA (gzip body) -> RESPONSE seq 41, swapped sender/receiver, SUCCESS", re != null && re.message.equals("RESPONSE") && re.seq == 41
            && re.receiver.equals("com.samsung.wearable.shealth.syncmanager") && ShealthSync.decodeBody(re.body).contains("\"result\":\"SUCCESS\"")
            && ShealthSync.decodeBody(re.body).contains("\"action\":\"SYNC_DATA\""));
        int st = 0, di = 0, ca = 0, hr = 0, sl = 0, ex = 0, fl = 0; ShealthSync.Rec hrRec = null, slRec = null;
        for (ShealthSync.Rec x : r.recs) switch (x.kind) { case STEPS: st++; break; case DISTANCE: di++; break; case ACTIVE_CALORIES: ca++; break;
            case HEART_RATE: hr++; hrRec = x; break; case SLEEP: sl++; slRec = x; break; case EXERCISE: ex++; break; case FLOORS: fl++; break; default: break; }
        ok("rows -> steps/distance(bin+exercise)/calories/HR/sleep/exercise/floors", st == 1 && di == 2 && ca == 1 && hr == 1 && sl == 1 && ex == 1 && fl == 1);
        ok("HR binning_data -> 2 samples", hrRec != null && hrRec.samples.size() == 2 && hrRec.samples.get(1)[1] == 73);
        ok("sleep session with 2 stages (light, deep) by sleep_id", slRec != null && slRec.samples.size() == 2 && slRec.samples.get(1)[2] == 40003);
        ok("not last chunk -> sync not complete; watch last_sync_time kept", !r.syncDone && r.sh.watchLastSyncTime == 1795000000000L);
        String last = rows.replace("\"is_last_chunk\":false", "\"is_last_chunk\":true");
        w.route(WatchRouter.P_PEDOMETER, u(env.replace(AlarmCodec.quote(enc.encodeBody(rows)), AlarmCodec.quote(last)).replace("\"sequence_num\":41", "\"sequence_num\":42")));
        ok("plain-JSON body accepted; last chunk -> sync complete", r.syncDone);
        nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u("{\"message\":\"REQUEST\",\"sender\":\"w\",\"receiver\":\"" + ShealthSync.SYNC_MANAGER + "\",\"version\":5.03,\"device\":\"10050\",\"sequence_num\":7,\"type\":\"DATA\","
            + "\"body\":\"{\\\"SYNC_REQUEST\\\":[{\\\"message_info\\\":[{\\\"action\\\":\\\"REQUEST_DATA\\\"}]}]}\"}"));
        ok("watch REQUEST_DATA -> SUCCESS + our (empty, last-chunk) SYNC_DATA", r.replies.size() == nr + 2
            && ShealthSync.decodeBody(ShealthSync.parseEnvelope(r.replies.get(nr + 1).substring(r.replies.get(nr + 1).indexOf(' ') + 1)).body).contains("\"is_last_chunk\":true"));
        // The watch accepting our SYNC_DATA: remember the time (Samsung Health), sent as last_sync_time from then on.
        String accepted = "{\"message\":\"RESPONSE\",\"sender\":\"w\",\"receiver\":\"" + ShealthSync.SYNC_MANAGER + "\",\"version\":5.03,\"device\":\"10050\",\"sequence_num\":9,\"type\":\"DATA\","
            + "\"body\":\"{\\\"SYNC_RESPONSE\\\":[{\\\"message_info\\\":[{\\\"action\\\":\\\"SYNC_DATA\\\",\\\"result\\\":\\\"SUCCESS\\\"}]}]}\"}";
        nr = r.replies.size(); r.phoneSynced = 0; long syncedAfter = System.currentTimeMillis();
        w.route(WatchRouter.P_PEDOMETER, u(accepted));
        ok("watch accepts our SYNC_DATA -> phone last sync time kept, no reply", r.phoneSynced >= syncedAfter && r.sh.phoneLastSyncTime == r.phoneSynced && r.replies.size() == nr);
        ok("... and sent as last_sync_time next time", r.sh.requestDataBody("P").contains("\"last_sync_time\":" + r.phoneSynced));
        r.phoneSynced = 0; w.route(WatchRouter.P_PEDOMETER, u(accepted.replace("SUCCESS", "FAIL")));
        ok("a failed SYNC_DATA -> last sync time unchanged", r.phoneSynced == 0);
        // The watch's feature messages (watch log): no sync reply (it used to get PARSING_ERROR).
        String sleepMsg = "{\"message\":\"REQUEST\",\"sender\":\"com.samsung.tizengear.app.shealth.sleep\",\"receiver\":\"com.samsung.android.app.shealth.sleep\",\"version\":5.03,\"device\":\"10050\",\"sequence_num\":5,\"type\":\"DATA\","
            + "\"body\":\"{\\\"version\\\":1000,\\\"message\\\":\\\"sleep_request\\\",\\\"action\\\":\\\"notify_status\\\",\\\"status\\\":\\\"stop\\\",\\\"has_sleep\\\":1}\"}";
        nr = r.replies.size(); w.route(WatchRouter.P_PEDOMETER, u(sleepMsg));
        ok("sleep stop notice -> logged, no reply", r.replies.size() == nr && "sleep stop (has sleep 1)".equals(r.sleepNotice));
        nr = r.replies.size();
        w.route(WatchRouter.P_PEDOMETER, u(sleepMsg.replace("sleep_request", "AskSoundRelayStatus")));
        ok("sound relay question -> no reply, not a sleep notice", r.replies.size() == nr && "sleep stop (has sleep 1)".equals(r.sleepNotice));
        r.shOn = false;

        ok("tile request we send", HealthWireCodec.tileRequest().equals("{\"action_message_type\":\"com.samsung.health.REQ_ACTION_MESSAGE\",\"action_message_feature\":\"tileViewer\",\"data\":{\"message_info\":{\"action\":\"REQUEST_DATA\",\"version\":1000}},\"timeStamp\":0}"));
        w.route(WatchRouter.P_MUSIC, u("{\"msgId\":\"musictransfer-bpm-ind\"}"));
        ok("unknown music transfer msgId -> unhandled", r.last().contains("unknown music transfer message musictransfer-bpm-ind"));
        w.route("/system/vrcontroller", u("{}"));
        ok("unknown service -> unhandled, no crash", r.last().contains("no handler"));
        w.route(WatchRouter.P_CALL, new byte[0]);
        ok("empty -> unhandled", r.last().contains("empty"));

        System.out.println();
    }
    /** The decoded body of a health RESPONSE reply ("<profile> <envelope>"). */
    static String launchResult(String reply) {
        ShealthSync.Envelope e = ShealthSync.parseEnvelope(reply.substring(reply.indexOf(' ') + 1));
        return e == null ? "" : ShealthSync.decodeBody(e.body);
    }
}

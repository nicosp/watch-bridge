package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONObject;

/**
 * Routes every complete message from the watch (after decrypt / inflate /
 * reassembly) to the right handler by SAP profile, and produces the protocol
 * replies the watch expects. Pure Java (no Android, no org.json at runtime) so it
 * is unit-tested; the app supplies {@link Actions} for the phone-side effects.
 */
public final class WatchRouter {
    /** The Samsung Health version Watch Bridge reports to the watch (6.24.1.031). */
    public static final int SHEALTH_VERSION_CODE = 6241031;
    public static final String P_NOTIFICATION = "/system/NotificationService", P_CALL = "/system/callhandler",
        P_FMP = "/system/fmp", P_HOSTMANAGER = "/system/hostmanager", P_MUSIC = "/system/musictransfer",
        P_PEDOMETER = "/system/watch_pedometer", P_ALARM = "/system/alarm", P_WEATHER = "/system/weather2",
        P_CALENDAR = "/system/calendar", P_MUSIC_CONTROL = "/system/music", P_LBS = "/system/lbs-server", P_WEBPROXY = "/system/webproxy", P_MESSAGES = "/app/minimessage", P_VOICEMEMO = "/system/voicememo", P_GALLERY_TX = "/app/gallery/transfer", P_GALLERY_RX = "/app/gallery/receiver", P_REMINDER = "/system/reminder", P_CONTACTS = "/system/b2contacts", P_CAMERA = "/wearable/cameracontrol", P_CONTEXT = "/system/context",
        P_ECG = "/app/health/samd/ecg", P_BP = "/app/health/samd/bp";

    /** Phone-side effects. Every method must return quickly (post to a handler). */
    public interface Actions {
        /** A notification-service packet from the watch (INIT, dismiss, action, show on phone, block...). */
        void notificationPacket(NotificationCodec.In packet);
        /** Watch "answer": asVoice=true for answer_as_voice_call. */
        void answerCall(boolean asVoice);
        /** Watch "reject" / "end" (same message). */
        void rejectCall(String number);
        /** Watch asks the phone to place a call. */
        default void requestCall(String number) {}
        /** Whether the network or SIM treats the number as an emergency number. */
        default boolean isEmergencyNumber(String number) { return false; }
        /** Whether the number is the SIM's voicemail number. */
        default boolean isVoicemailNumber(String number) { return false; }
        /** TelephonyManager.getPhoneType(), or -1 when unknown (no reply then). */
        default int phoneType() { return -1; }
        /** The contact photo for a number, or null when the number has no contact. */
        default SaCallCodec.CallerImage callerImage(String number) { return null; }
        /** Whether the phone's microphone is muted. */
        default boolean microphoneMuted() { return false; }
        /** SILENCE_RINGER, CLS_MISSED_NOTI_WITHOUT_DB, GET_INFO_DURING_CALL, ... */
        default void callGeneralCommand(String command, String extra) {}
        /** Gear S watches: reject the call with this text, sent by SMS. */
        default void sendRejectMessage(String number, String text) {}
        /** The phone's contact name for a number, or null / "" if none. */
        default String contactName(String number) { return null; }
        /** Find my phone. startRinging returns false if the phone can't ring now. */
        boolean startRinging(String time);
        void stopRinging();
        /** "Open on phone" (/system/context): open the target; returns ContextCodec.SUCCESS or a reason code. */
        default String openOnPhone(ContextCodec.Target target) { return ContextCodec.ERROR_NO_MATCHING; }
        /** Smart relay: tell the watch (ContextCodec.motionEvent) if the phone is picked up within seconds; false = can't. */
        default boolean smartRelay(int seconds) { return false; }
        default void smartRelayStop() {}
        void hostManager(String msgId, String json);
        void pedometer(byte[] raw);
        /** Health: report Samsung Health as installed in our capability answer (+ the versionCode to claim). */
        default boolean healthReportInstalled() { return false; }
        default int healthVersionCode() { return SHEALTH_VERSION_CODE; }
        /** Health: today's totals from the watch (tile viewer). */
        default void healthSummary(HealthWireCodec.Summary s) {}
        /** Health: a message meant for Samsung Health (envelope / capability / legacy) - kept for decoding. */
        default void healthMessage(HealthWireCodec.Kind kind, String json) {}
        /** Samsung Health role: per-watch sync state (null = role off). */
        default ShealthSync shealthSync() { return null; }
        default String phoneModel() { return "Phone"; }
        default int sdkInt() { return 34; }
        default String countryIso() { return ""; }
        /** Decoded watch history rows (+ the raw tables, for anything we don't map). */
        default void healthRecords(List<ShealthSync.Rec> recs, ShealthSync.Sync raw) {}
        default void healthSyncComplete() {}
        /** The phone's last sync time for this watch (0: never), sent as last_sync_time. */
        default long healthPhoneLastSync() { return 0; }
        /** The watch accepted our SYNC_DATA at this time: keep it for this watch. */
        default void healthPhoneSynced(long timeMs) {}
        /** The watch says its sleep detection started or stopped ("sleep stop (has sleep 1)"): log only. */
        default void healthSleepNotice(String what) {}
        /** Cycle tracking is on: announced to the watch (CycleSync). */
        default boolean cycleTracking() { return false; }
        /** "Show on phone" for the cycle survey: open the period picker; false when cycle tracking is off. */
        default boolean cycleSurvey() { return false; }
        /** The watch's message to the cycle receiver, decoded (e.g. set_start_period). */
        default void cycleMessage(String body) {}
        /** Host manager: per-watch session + reassembly (null = just log, the old behaviour). */
        default HostManagerSession hostManagerSession() { return null; }
        default HmFraming.Reader hostManagerReader() { return null; }
        /** The watch reports it was reset: we stopped talking; tell the user. */
        default void hostManagerStopped(String reason) {}
        /** First-time setup: ready for the user's confirmation (OOBE_WAIT_USER) or finished (OOBE_DONE). */
        default void hostManagerSetupState(HostManagerSession.State s) {}
        void unhandled(String profile, String reason, byte[] payload);
        /** A message Watch Bridge leaves unanswered on purpose (as Samsung, or Samsung-phone-only): logged quietly. */
        default void ignored(String profile, String what) {}
        /** A request Watch Bridge answers with a refusal on purpose (nothing on this phone does it). */
        default void declined(String profile, String what) {}
        /** The watch asked for call details (GET_INFO_DURING_CALL, GET_CALL_IMAGE, MUTE_BUTTON_STATUS); replies = messages sent. */
        default void callDetails(String command, int replies) {}
        /** Alarm: the phone alarm ringing right now, or null (handshake state replay). */
        default AlarmCodec.Ringing currentAlarm() { return null; }
        /** Alarm action from the watch (AlarmCodec.A_*). */
        default void alarmAction(int id, String action) {}
        default void muteAlarm() {}
        /** Music control: current now-playing state (never null; empty if no session). */
        default MusicControlCodec.NowPlaying nowPlaying() { return new MusicControlCodec.NowPlaying(); }
        /** The watch subscribed (true) / unsubscribed to now-playing pushes. */
        default void musicSubscribed(boolean on) {}
        /** Media key: android KeyEvent code, pressed=true for ACTION_DOWN. */
        default void musicKey(int keyCode, boolean pressed) {}
        /** mute "on"/"off"/null, volume "up"/"down"/null. */
        default void musicVolume(String mute, String volume) {}
        default void musicSelectQueueItem(String queueId) {}
        /** repeat "repeatoff"/"repeatone"/"repeatall", shuffle "on"/"off"; either may be "nochange" or null. */
        default void musicRepeatShuffle(String repeat, String shuffle) {}
        /** Reminder sync, or null when it is off (then the watch hears "not supported", as from Samsung's
         *  plugin without Samsung Reminder). The app keeps one, so its own pushes and these replies meet. */
        default ReminderSync reminderSync() { return null; }
        /** What a reminder message did, for the log. */
        default void reminderNote(String note) {}
        /** Every music-control message from the watch, for the log. */
        default void musicMessage(String json) {}
        default String deviceName() { return "Phone"; }
        /** Weather DATA message (WeatherCodec.data), refreshed first if asked; null = no data (sends ERROR_STATE). */
        default byte[] weatherData(boolean refresh) { return null; }
        /** SHOW_ON_PHONE / SHOW_SETTING_ON_DEVICE: open our weather screen on the phone. */
        default void weatherShowOnPhone(String flag) {}
        /** Calendar: per-watch sync state (lives as long as the app, not the message). */
        default CalendarCodec.Sync calendarSync() { return null; }
        /** vcs strings for all instances in [start,end] (selection + caps applied by the router). */
        default List<CalendarCodec.Instance> calendarInstances(long start, long end) { return new ArrayList<>(); }
        default TimeZone localZone() { return TimeZone.getDefault(); }
        default int firstDayOfWeek() { return Calendar.getInstance().getFirstDayOfWeek(); }
        /** Start the 5 s x3 retry of an update-ind until calendar-update-ack. */
        default void calendarUpdateSent(byte[] updateInd) {}
        default void calendarUpdateAcked() {}
        default void calendarOpenEvent(long eventId, long start, long end) {}
        /** The watch edited events (raw JSON, for logging). */
        default void calendarWatchEdit(String json) {}
        /** Apply watch edits to the phone calendar (after the reply, as Samsung). Without permission: ignore. */
        default void calendarApplyEdits(List<CalendarCodec.Edit> edits) {}
        /** After applying: diff and push update-ind (app handles the 5 s x3 retry). */
        default void calendarPushChanges() {}
        /** Location: start/stop/retune tracking (LocationBridge). Status rsps are the router's job. */
        default void lbsStart(int method, int intervalS, int batchingS) {}
        default void lbsStop(int method) {}
        default void lbsChangeInterval(int method, int intervalS) {}
        default void lbsChangeBatching(int batchingS) {}
        default boolean lbsTracking(int method) { return false; }
        /** Status reason: 2 disabled (or sharing off), 3 enabled, 4 no provider. */
        default int lbsProviderState(int method) { return LbsCodec.R_NO_SERVICE; }
        /** Location permission for this method (Samsung: missing = stay silent). */
        default boolean lbsPermitted(int method) { return false; }
        /** Messages: the watch attached (features), wants an SMS sent, or acked one of our messages. */
        default void messagesAttached(List<String> features) {}
        default boolean messagesFeature(String f) { return false; }
        default long messagesInitialSyncTime() { return System.currentTimeMillis(); }
        /** The handshake replies are queued: the phone may now send its texts. */
        default void messagesReady() {}
        /** Texts (phone SMS ids) read or deleted on the watch. */
        default void smsReadOnWatch(List<Long> ids) {}
        default void smsDeletedOnWatch(List<Long> ids) {}
        default void smsSend(MessagesCodec.Send s) {}
        default void smsRetry(int id) {}
        default void smsShowOnDevice(long msgid, String type, String number) {}
        default void messagesAcked(long sendId) {}
        /** Voice memo: auto-transfer setting (0 always, 1 charging, 2 off), free bytes, and events. */
        default int voiceMemoTransferState() { return VoiceMemoCodec.ALWAYS; }
        default long voiceMemoFreeBytes() { return 0; }
        /** The watch announced a recording (path, size, transcript or null): expect it over SAFT. */
        default void voiceMemoExpect(String path, long size, String transcript) {}
        default void voiceMemoEvent(String kind, String json) {}
        /** Gallery: the watch is about to send N pictures / finished (1 = ok) / wants the "send to watch" screen. */
        default void galleryIncoming(int count) {}
        default void galleryIncomingDone(int reason) {}
        default void galleryOpenSendUi() {}
        /** Replies to our phone -> watch sends (gallery and music): duplicates already on the watch, end, cancel. */
        default void pushDuplicates(String profile, List<String> filenames) {}
        default void pushEnded(String profile) {}
        default void pushCancelled(String profile, String reason) {}
        default void musicWatchInfo(String json) {}
        /** Music auto-sync: whether it is on, the start-rsp to answer the watch's start-req
         *  (null: answer as switched off), and the watch's request for tracks. */
        default boolean musicAutoSync() { return false; }
        default byte[] musicAutoStart() { return null; }
        default void musicSendRequest(List<String> filenames) {}
        /** Contacts: the per-watch AES key, the file mode set by the watch's last message, sync requests. */
        default byte[] contactsKey() { return new byte[32]; }
        default void contactsCrypt(boolean crypt) {}
        default void contactsConnected() {}
        default void contactsInitialSync() {}
        /** @return false if this is a different watch than last time (it must do an initial sync). */
        default boolean contactsResume() { return false; }
        default void contactsReset() {}
        /** Send the high-resolution photo file; @return false if there is none. */
        default boolean contactsPhoto(long rawContactId, int size) { return false; }
        /** Insert contacts created on the watch; @return success. */
        default boolean contactsAdd(List<List<Map<String, String>>> contacts) { return false; }
        default void contactsCreateOnPhone(String number) {}
        /** The watch's favourites (buddy list), at most ContactsCodec.BUDDY_MAX; raws filled only when asked. Null = none. */
        default ContactsCodec.Buddies contactsBuddies(boolean withRawContacts) { return null; }
        /** The watch's "edit favourites": show where the phone's favourites are chosen. */
        default void contactsEditBuddies() {}
        /** Call logs (part of the contacts service). */
        default void contactsWatchFeatures(String json) {}
        default void logsInitialSync() {}
        default List<Long> logIds() { return new ArrayList<>(); }
        default void logRecords(List<Long> ids) {}
        default void logsActivate(boolean on) {}
        /** Web proxy frame from the watch (stateful; the app owns the sockets). */
        default void webProxy(byte[] frame) {}
        /** SNTP {receive, transmit} server ms, or null. */
        default long[] lbsNtp() { return null; }
        /** GPS assistance: fetch the vendor file for the watch's chip; returns LbsCodec.GP_OK or the failure reason. */
        default int lbsGpsPlusDownload(int method, int timeoutS) { return LbsCodec.GP_UNAVAILABLE; }
        /** Send the file the last successful download left, by file transfer on /system/lbs-server. */
        default void lbsGpsPlusSend(int method) {}
        /** The watch dismissed (dismiss=true) or snoozed a reminder. */
        default void calendarAlertAction(long eventId, int notifyId, boolean dismiss) {}
        default void calendarAlertAcked() {}
        /** Camera remote: one message from the watch's Camera Controller (CameraRemote handles the protocol). */
        default void camera(byte[] message) { unhandled(P_CAMERA, "camera remote not available", message); }
        /** The watch's ECG app (docs/services/ecg/ECG.md): a JSON envelope; replies go out on the same service. */
        default void ecg(byte[] message) { unhandled(P_ECG, "ECG not available", message); }
        /** The watch's blood-pressure app (docs/services/bp/BP.md, beta): ECG's envelope, its own ids. */
        default void bp(byte[] message) { unhandled(P_BP, "blood pressure not available", message); }
    }

    /** Sends a reply on the same service the message arrived on. */
    public interface Replier {
        void reply(String profile, byte[] payload) throws Exception;
        /** secure=false: Samsung's plain send() (no 0x04 encryption); default keeps encrypting. */
        default void reply(String profile, byte[] payload, boolean secure) throws Exception { reply(profile, payload); }
    }

    private final Actions actions; private final Replier replier;
    public WatchRouter(Actions actions, Replier replier) { this.actions = actions; this.replier = replier; }

    public void route(String profile, byte[] p) throws Exception {
        if (p == null || p.length == 0) { actions.unhandled(profile, "empty message", p); return; }
        switch (profile) {
            case P_NOTIFICATION: notification(p); break;
            case P_WEBPROXY: actions.webProxy(p); break;
            case P_VOICEMEMO: voiceMemo(new String(p, StandardCharsets.UTF_8)); break;
            case P_MESSAGES: messages(new String(p, StandardCharsets.UTF_8)); break;
            case P_LBS: lbs(new String(p, StandardCharsets.UTF_8)); break;
            case P_CALL:         call(p); break;
            case P_FMP:          fmp(p); break;
            case P_HOSTMANAGER:  hostManager(p); break;
            case P_PEDOMETER:    health(p); break;
            case P_ALARM:        alarm(p); break;
            case P_MUSIC_CONTROL: music(p); break;
            case P_WEATHER:      weather(p); break;
            case P_CALENDAR:     calendar(p); break;
            case P_MUSIC:        musicTransfer(new String(p, StandardCharsets.UTF_8)); break;
            case P_CONTACTS:     contacts(new String(p, StandardCharsets.UTF_8)); break;
            case P_REMINDER:     reminder(new String(p, StandardCharsets.UTF_8)); break;
            case P_GALLERY_RX:   galleryReceiver(new String(p, StandardCharsets.UTF_8)); break;
            case P_GALLERY_TX:   galleryTransfer(new String(p, StandardCharsets.UTF_8)); break;
            case P_CAMERA:       actions.camera(p); break;
            case P_CONTEXT:      context(p); break;
            case P_ECG:          actions.ecg(p); break;
            case P_BP:           actions.bp(p); break;
            default:             actions.unhandled(profile, "no handler for this service", p);
        }
    }

    /** JSON boolean (true / "true"); false if absent or malformed. */
    static boolean boolField(String json, String k) {
        try { Object v = new JSONObject(json).opt(k); return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v)); } catch (Exception e) { return false; }
    }

    private void notification(byte[] p) {
        NotificationCodec.In in = NotificationCodec.parse(p);
        if (in.error != null) actions.unhandled(P_NOTIFICATION, "notification packet: " + in.error, p);
        if (in.version == NotificationCodec.V_JSON && in.json != null) {          // msgId control (block/unblock...)
            String id = HmJsonCodec.peekMsgId(in.json.getBytes(StandardCharsets.UTF_8));
            if (id != null) actions.hostManager(id, in.json);
        }
        actions.notificationPacket(in);
    }

    private void call(byte[] p) {
        String k = SaCallCodec.kind(p), s = utf8(p);
        if (SaCallCodec.ID_REJECT_CALL.equals(k)) actions.rejectCall(strField(s, SaCallCodec.F_REJECT_NUMBER));
        else if (SaCallCodec.ID_REQUEST_CALL.equals(k)) {
            String number = strField(s, SaCallCodec.F_REQUEST_NUMBER);   // as the Watch3 plugin: say whether it's an emergency number, then dial
            try { replier.reply(P_CALL, SaCallCodec.emergencyNumber(number != null && actions.isEmergencyNumber(number) ? number : ""), true); }
            catch (Exception e) { actions.unhandled(P_CALL, "emergency number reply: " + e, null); }
            actions.requestCall(number);
        }
        else if (SaCallCodec.ID_SEND_REJECT_MESSAGE.equals(k))
            actions.sendRejectMessage(strField(s, SaCallCodec.F_REJECT_MESSAGE_NUMBER), strField(s, SaCallCodec.F_REJECT_MESSAGE));
        else if (SaCallCodec.ID_CHECK_CONTACT_NAME.equals(k)) replyContactName(strField(s, SaCallCodec.F_CONTACT_NAME_NUMBER));
        else if (SaCallCodec.ID_CALL_CONTROL_COMMAND.equals(k)) {
            String cmd = strField(s, SaCallCodec.F_CTRL_COMMAND);
            if (SaCallCodec.CMD_ANSWER.equals(cmd)) actions.answerCall(false);
            else if (SaCallCodec.CMD_ANSWER_AS_VOICE.equals(cmd)) actions.answerCall(true);
            else actions.unhandled(P_CALL, "call control command " + cmd, p);      // Samsung ignores others
        } else if (SaCallCodec.ID_GENERAL_COMMAND.equals(k)) {
            String cmd = strField(s, SaCallCodec.F_GENERAL_COMMAND), extra = strField(s, SaCallCodec.F_GENERAL_EXTRA);
            if (SaCallCodec.GC_INFO_MAKE_CALL.equals(cmd)) replyContactName(extra);   // Gear S: the number the watch is calling
            else if (SaCallCodec.GC_INFO_DURING_CALL.equals(cmd)) { actions.callDetails(cmd, infoDuringCall(extra)); return; }
            else if (SaCallCodec.GC_CALL_IMAGE.equals(cmd)) { actions.callDetails(cmd, replyCallerImage(extra)); return; }
            else if (SaCallCodec.GC_MUTE_STATUS.equals(cmd)) {
                if (extra == null || extra.isEmpty()) { callReply(SaCallCodec.muteStatus(actions.microphoneMuted()), false); actions.callDetails(cmd, 1); }
                else actions.ignored(P_CALL, "MUTE_BUTTON_STATUS " + extra + ": another app can't mute the phone's call");
                return;
            }
            else if (SaCallCodec.GC_REQ_EMERGENCY_MODE_NUMBER.equals(cmd) || SaCallCodec.GC_HDVOICE_IN.equals(cmd) || SaCallCodec.GC_HDVOICE_OUT.equals(cmd)
                     || SaCallCodec.GC_CNAP.equals(cmd) || SaCallCodec.GC_SMARTCALL.equals(cmd)) {
                actions.ignored(P_CALL, cmd + " (Samsung phone software only)"); return;
            }
            actions.callGeneralCommand(cmd, extra);
        } else actions.unhandled(P_CALL, "call identifier " + k, p);
    }
    /** GET_INFO_DURING_CALL (Watch3 plugin): contact name, then emergency or voicemail number, then phone type. */
    private int infoDuringCall(String number) {
        int n = replyContactName(number) ? 1 : 0;
        if (number != null && !number.isEmpty()) {
            if (actions.isEmergencyNumber(number)) { callReply(SaCallCodec.emergencyNumber(number), true); n++; }
            else if (actions.isVoicemailNumber(number)) { callReply(SaCallCodec.voicemailNumber(number), true); n++; }
        }
        int t = actions.phoneType();
        if (t >= 0) { callReply(SaCallCodec.phoneType(t), true); n++; }
        return n;
    }
    /** GET_CALL_IMAGE: nothing when the number has no contact (as Samsung). */
    private int replyCallerImage(String number) {
        SaCallCodec.CallerImage i = number == null || number.isEmpty() ? null : actions.callerImage(number);
        if (i == null) return 0;
        callReply(SaCallCodec.callerImage(number, i.width, i.height, i.base64Jpeg, i.exists), true);
        return 1;
    }
    private void callReply(byte[] b, boolean secure) {
        try { replier.reply(P_CALL, b, secure); } catch (Exception e) { actions.unhandled(P_CALL, "call reply: " + e, null); }
    }
    /** Samsung sends the name securely, and nothing when the number has no contact. */
    private boolean replyContactName(String number) {
        if (number == null || number.isEmpty()) return false;
        String name = actions.contactName(number);
        if (name == null || name.isEmpty()) return false;
        try { replier.reply(P_CALL, SaCallCodec.contactName(number, name), true); return true; }
        catch (Exception e) { actions.unhandled(P_CALL, "contact name reply: " + e, null); return false; }
    }

    private void fmp(byte[] p) throws Exception {
        String kind = FmpCodec.kind(p);
        if (FmpCodec.START_REQ.equals(kind)) {
            boolean ok = actions.startRinging(strField(utf8(p), "time"));
            replier.reply(P_FMP, FmpCodec.startAlertResponse(ok ? FmpCodec.RESULT_SUCCESS : FmpCodec.RESULT_FAIL, ok ? 0 : -1));
        } else if (FmpCodec.STOP_REQ.equals(kind)) {
            actions.stopRinging();
            replier.reply(P_FMP, FmpCodec.stopAlertResponse());
        } else if (FmpCodec.FOUND_RSP.equals(kind) || FmpCodec.LEGAL_REQ.equals(kind)) {
            // ack of our found-device / one-time legal notice: nothing to do
        } else actions.unhandled(P_FMP, "unknown find-my-phone message", p);
    }

    /** "Open on phone": every request gets Samsung's reply (SAContextProviderImpl.composeResponse, plain send). */
    private void context(byte[] p) throws Exception {
        ContextCodec.Request r = ContextCodec.parse(p);
        String reply = ContextCodec.replyId(r.msgId), code;
        if (r.badJson) {
            code = ContextCodec.ERROR_IN_JSON;
            actions.unhandled(P_CONTEXT, "open on phone: bad JSON", p);
        } else if (ContextCodec.LAUNCH_REQ.equals(r.msgId) || ContextCodec.WEB_REQ.equals(r.msgId)) {
            ContextCodec.Target t = ContextCodec.target(r);
            if (t.kind == ContextCodec.Kind.NONE) {
                code = ContextCodec.ERROR_NO_MATCHING;
                actions.declined(P_CONTEXT, "open on phone: nothing on this phone for " + (r.name != null ? r.name : "the request"));
            } else code = actions.openOnPhone(t);
        } else if (ContextCodec.MOTION_REQ.equals(r.msgId)) {
            // smart relay: Samsung's 30 s window plus one second (SAContextMotionListener.handleTimer)
            if (!r.events.contains(ContextCodec.SMART_RELAY)) {
                code = ContextCodec.ERROR_NO_MATCHING;
                actions.declined(P_CONTEXT, "open on phone: motion events " + r.events + " are not supported");
            } else if (actions.smartRelay(r.timeout > 0 ? r.timeout + 1 : 31)) code = ContextCodec.SUCCESS;
            else {
                code = ContextCodec.ERROR_NO_MATCHING;
                actions.declined(P_CONTEXT, "smart relay is off on this phone");
            }
        } else if (ContextCodec.UNMOTION_REQ.equals(r.msgId)) {
            actions.smartRelayStop();
            code = ContextCodec.SUCCESS;
        } else {
            // Samsung answers anything else (context-registerevent-req too) this way
            code = ContextCodec.ERROR_ILLEGAL;
            actions.declined(P_CONTEXT, "open on phone: " + r.msgId + " is not a request Samsung's phone serves");
        }
        replier.reply(P_CONTEXT, ContextCodec.response(reply, code), false);
    }

    /** Send the contacts key again (the watch never asked for it in our tests: CONTACTS.md §1.3). */
    public void contactsKey() throws Exception {
        replier.reply(P_CONTACTS, ContactsCodec.keyMessage(actions.contactsKey()), true);
    }

    /** The phone's favourites changed: push the new buddy list (requestId 0, no raw contacts), as Samsung
     *  does when its buddy list is edited. */
    public void contactsBuddiesChanged(ContactsCodec.Buddies b) throws Exception {
        replier.reply(P_CONTACTS, ContactsCodec.buddyRsp("0", b), true);
    }

    /** The watch opened a service on us. For the host manager the phone speaks first. */
    public void onServiceConnected(String profile) throws Exception {
        if (P_CONTACTS.equals(profile)) {                           // sendKey() right after the connection (secureSend)
            replier.reply(P_CONTACTS, ContactsCodec.keyMessage(actions.contactsKey()), true);
            actions.contactsConnected();
            return;
        }
        if (P_LBS.equals(profile)) {                                // initLbsServerProvider: one status per method
            replier.reply(P_LBS, LbsCodec.status(LbsCodec.GPS, actions.lbsProviderState(LbsCodec.GPS)));
            replier.reply(P_LBS, LbsCodec.status(LbsCodec.WPS, actions.lbsProviderState(LbsCodec.WPS)));
            return;
        }
        if (!P_HOSTMANAGER.equals(profile)) return;
        HostManagerSession hm = actions.hostManagerSession();
        if (hm != null) sendHm(hm.onConnected());
    }

    private void hostManager(byte[] p) throws Exception {
        HmFraming.Reader rd = actions.hostManagerReader();
        byte[] json = p;
        if (rd != null) {                                           // strip / reassemble the 2-byte HM header
            json = rd.accept(p);
            if (rd.lastError != null) actions.unhandled(P_HOSTMANAGER, rd.lastError, p);
            if (json == null) return;
        }
        String id = HmJsonCodec.peekMsgId(json);
        if (id == null) { actions.unhandled(P_HOSTMANAGER, "host-manager message without msgId", json); return; }
        actions.hostManager(id, utf8(json));
        HostManagerSession hm = actions.hostManagerSession();
        if (hm == null) return;
        HostManagerSession.State before = hm.state;
        sendHm(hm.onMessage(utf8(json)));
        if ((hm.state == HostManagerSession.State.STOPPED_RESET || hm.state == HostManagerSession.State.STOPPED_LOCKED
                || hm.state == HostManagerSession.State.STOPPED_STANDALONE) && before != hm.state) actions.hostManagerStopped(hm.stopReason);
        if (hm.state != before && (hm.state == HostManagerSession.State.OOBE_WAIT_USER || hm.state == HostManagerSession.State.OOBE_DONE)) actions.hostManagerSetupState(hm.state);
    }
    /** Send host-manager messages built outside a watch message (e.g. the user confirmed first-time setup). */
    public void hostManagerSend(List<HostManagerSession.Out> outs) throws Exception { sendHm(outs); }
    private void sendHm(List<HostManagerSession.Out> outs) throws Exception {
        for (HostManagerSession.Out o : outs) {                      // second line of defence: the single HM send point
            String id = HmJsonCodec.peekMsgId(HostManagerSession.bytes(o));
            if (id == null) throw new SecurityException("refusing host-manager message without msgId");
            HostManagerSession hm = actions.hostManagerSession();
            if (hm != null) hm.checkOutgoing(id); else HostManagerSession.guard(id);
        }
        HostManagerSession hm = actions.hostManagerSession();
        for (HostManagerSession.Out o : outs) {
            for (byte[] chunk : HmFraming.frame(HostManagerSession.bytes(o))) replier.reply(P_HOSTMANAGER, chunk, o.secure);
            if (hm != null) hm.requests.sent(HmJsonCodec.peekMsgId(HostManagerSession.bytes(o)), System.currentTimeMillis());
        }
    }

    private void health(byte[] p) throws Exception {
        byte[] plain = HealthWireCodec.decompress(p);                  // in-payload "COMP" (separate from SAP 0x10)
        String json = utf8(plain != null ? plain : p);
        HealthWireCodec.Kind k = HealthWireCodec.classify(json);
        switch (k) {
            case CAPABILITY: {
                if (HealthWireCodec.isManagerCapabilityRequest(json)) { // the plugin answers these itself
                    replier.reply(P_PEDOMETER, utf8b(HealthWireCodec.capabilityResponse(actions.healthReportInstalled(), actions.healthVersionCode())));
                    break;
                }
                ShealthSync sh = actions.healthReportInstalled() ? actions.shealthSync() : null;
                if (sh == null) { actions.healthMessage(k, json); break; }   // Samsung Health role off: keep it
                sh.onCapability(json);                                      // we are Samsung Health: answer, then ask for data
                sh.phoneLastSyncTime = actions.healthPhoneLastSync();       // 0 would make the watch resend 30 days
                replier.reply(P_PEDOMETER, utf8b(ShealthSync.capabilityResponse(actions.healthVersionCode(), actions.sdkInt(), actions.countryIso(), actions.cycleTracking())));
                if (sh.phoneRequestsSupported()) replier.reply(P_PEDOMETER, utf8b(sh.request(sh.requestDataBody(actions.phoneModel()))));
                break;
            }
            case ENVELOPE: {
                ShealthSync sh = actions.healthReportInstalled() ? actions.shealthSync() : null;
                ShealthSync.Envelope e = ShealthSync.parseEnvelope(json);
                if (sh == null || e == null) { actions.healthMessage(k, json); break; }
                if (ShealthSync.isLaunchRequest(e)) {                       // "show on phone" (Samsung's WearableLaunchManager)
                    String target = ShealthSync.launchTarget(ShealthSync.decodeBody(e.body));
                    String result;
                    if (target == null) result = ShealthSync.LAUNCH_ILLEGAL_ARGUMENT;
                    else if (ShealthSync.TARGET_CYCLE_SURVEY.equals(target) && actions.cycleSurvey()) result = ShealthSync.LAUNCH_SUCCESS;
                    else { result = ShealthSync.LAUNCH_ILLEGAL_STATE; actions.ignored(P_PEDOMETER, "show on phone: " + target + " has no screen here"); }
                    if ("REQUEST".equals(e.message)) replier.reply(P_PEDOMETER, utf8b(sh.response(e, result)));
                    break;
                }
                if (CycleSync.isCycleMessage(e)) {                          // "period started" on the watch: no reply (as Samsung Health)
                    if (actions.cycleTracking()) actions.cycleMessage(ShealthSync.decodeBody(e.body));
                    else actions.ignored(P_PEDOMETER, "cycle message with cycle tracking off");
                    break;
                }
                String feature = ShealthSync.featureMessage(e);
                if (feature != null) {                                      // not a sync: no sync reply (that said PARSING_ERROR)
                    String sleep = ShealthSync.sleepNotice(e);
                    if (sleep != null) actions.healthSleepNotice(sleep);
                    else actions.ignored(P_PEDOMETER, "health feature message " + feature + " (not supported)");
                    break;
                }
                if ("REQUEST".equals(e.message) || "REQUEST_ONLY".equals(e.message)
                        || e.message.endsWith("REMOTE_REQUEST")) {
                    ShealthSync.Handled h = sh.onWatchRequest(e, actions.phoneModel(), System.currentTimeMillis());
                    if (h.refused) { actions.unhandled(P_PEDOMETER, "health sync: watch protocol " + sh.watchProtocolVersion + " without long_term_sync (Samsung Health doesn't sync it either)", p); break; }
                    if (h.sync != null && !h.sync.tables.isEmpty()) actions.healthRecords(ShealthSync.records(h.sync), h.sync);
                    replier.reply(P_PEDOMETER, utf8b(h.responseEnvelope));  // every REQUEST answered, same sequence_num
                    if (h.followUpRequest != null) replier.reply(P_PEDOMETER, utf8b(h.followUpRequest));
                    if (h.syncComplete) actions.healthSyncComplete();
                } else if ("RESPONSE".equals(e.message)) {
                    long now = System.currentTimeMillis();
                    if (sh.onWatchResponse(e, now)) actions.healthPhoneSynced(now);
                    else actions.ignored(P_PEDOMETER, "health RESPONSE");
                }
                else actions.healthMessage(k, json);                       // ERROR to our requests: log
                break;
            }
            case ACTION: {
                if (!HealthWireCodec.isTileRequestFromWatch(json)) break;   // RES_ACTION ignored (as the plugin)
                HealthWireCodec.Summary sum = HealthWireCodec.parseSummary(json);
                if (sum != null) actions.healthSummary(sum);
                replier.reply(P_PEDOMETER, utf8b(HealthWireCodec.tileResult(sum != null)));
                break;
            }
            case UNKNOWN: actions.unhandled(P_PEDOMETER, "health message not recognised", p); actions.pedometer(p); break;
            default: actions.healthMessage(k, json);                    // envelopes / legacy: Samsung Health's side (decoding pending)
        }
    }
    private static byte[] utf8b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private void alarm(byte[] p) throws Exception {
        String k = AlarmCodec.kind(p), s = utf8(p);
        if (AlarmCodec.NOTI_REQ.equals(k)) {                       // handshake: rsp + replay current state
            replier.reply(P_ALARM, AlarmCodec.notificationResponse());
            AlarmCodec.Ringing r = actions.currentAlarm();
            replier.reply(P_ALARM, r != null ? AlarmCodec.alertOn(r) : AlarmCodec.alertOff(0));
        } else if (AlarmCodec.ACTION_REQ.equals(k)) {
            int id = intField(s, "id"); String action = strField(s, "action");
            actions.alarmAction(id, action);
            replier.reply(P_ALARM, AlarmCodec.actionResponse(id < 0 ? 0 : id));   // always acked (no status)
        } else if (AlarmCodec.WATCH_MUTE_REQ.equals(k)) {
            actions.muteAlarm();                                    // no reply (as Samsung)
        } else actions.unhandled(P_ALARM, "unknown alarm message", p);
    }

    private void calendar(byte[] p) throws Exception {
        String s = utf8(p), id = strField(s, "msgId");
        CalendarCodec.Sync sync = actions.calendarSync();
        if (id == null || sync == null) { actions.unhandled(P_CALENDAR, "calendar message without msgId / no sync state", p); return; }
        switch (id) {
            case CalendarCodec.CHANGE_REQ:
                sync.reset("on".equals(strField(s, "supportSync")));
                replier.reply(P_CALENDAR, CalendarCodec.common(CalendarCodec.CHANGE_RSP, true)); break;
            case CalendarCodec.SEQUENCE_REQ:
                replier.reply(P_CALENDAR, CalendarCodec.sequence(sync.sequence)); break;
            case CalendarCodec.LIST_REQ: {
                long st = longField(s, "startTime"), en = longField(s, "endTime");
                int maxE = intField(s, "maxEventCnt"), maxA = intField(s, "maxAlldayEventCnt");
                if (maxE < 0) maxE = 0; if (maxA < 0) maxA = 0;
                if (!(maxE > 0 && maxE >= maxA)) { actions.unhandled(P_CALENDAR, "listwithoption: event count error (Samsung sends no reply)", p); break; }
                sync.reminders = "on".equals(strField(s, "reminder")); sync.maxEvents = maxE; sync.maxAllday = maxA;
                replier.reply(P_CALENDAR, CalendarCodec.list(sync.list(st, en, vcsFor(sync, st, en)))); break;
            }
            case CalendarCodec.DATECHANGED_REQ: {
                if (!sync.hasWindow()) { replier.reply(P_CALENDAR, CalendarCodec.common(CalendarCodec.DATECHANGED_RSP, false)); break; }
                sync.replaceWindow(longField(s, "startTime"), longField(s, "endTime"));
                replier.reply(P_CALENDAR, CalendarCodec.common(CalendarCodec.DATECHANGED_RSP, true));
                byte[] u = sync.diff(vcsFor(sync, sync.start, sync.end));
                if (u != null) replier.reply(P_CALENDAR, u);           // Samsung: plain send, no retry here
                break;
            }
            case CalendarCodec.UPDATE_ACK: actions.calendarUpdateAcked(); break;
            case CalendarCodec.FDOW_REQ: replier.reply(P_CALENDAR, CalendarCodec.firstDayOfWeek(actions.firstDayOfWeek())); break;
            case CalendarCodec.HOMETZ_REQ: replier.reply(P_CALENDAR, CalendarCodec.homeTimezone()); break;
            case CalendarCodec.INTENT_REQ:
                replier.reply(P_CALENDAR, CalendarCodec.common(CalendarCodec.INTENT_RSP, true));
                actions.calendarOpenEvent(longField(s, "eventid"), longField(s, "start"), longField(s, "end")); break;
            case CalendarCodec.ACTION_REQ:
                replier.reply(P_CALENDAR, CalendarCodec.common(CalendarCodec.ACTION_RSP, true));
                actions.calendarAlertAction(longField(s, "id"), intField(s, "notifyId"), String.valueOf(strField(s, "action")).contains("dis"));
                break;
            case CalendarCodec.ACTION_ACK: actions.calendarAlertAcked(); break;
            case CalendarCodec.GEARCHANGE_REQ: case CalendarCodec.RECONNECT_GEARCHANGE_REQ: {
                actions.calendarWatchEdit(s);
                String rsp = id.equals(CalendarCodec.GEARCHANGE_REQ) ? CalendarCodec.GEARCHANGE_RSP : CalendarCodec.RECONNECT_GEARCHANGE_RSP;
                List<CalendarCodec.Edit> edits = CalendarCodec.parseGearChange(s, actions.localZone());
                replier.reply(P_CALENDAR, CalendarCodec.common(rsp, edits != null));   // Samsung replies first, then applies
                if (edits != null && !edits.isEmpty()) { actions.calendarApplyEdits(edits); actions.calendarPushChanges(); }   // new events come back with UID + WATCHUID
                break;
            }
            default: break;                                         // other acks: nothing to retry yet
        }
    }

    /** Current vcs for the window (selection caps + reminder option from the last list request). */
    public static List<String> vcsFor(Actions actions, CalendarCodec.Sync sync, long start, long end) {
        List<String> out = new ArrayList<>();
        TimeZone tz = actions.localZone();
        for (CalendarCodec.Instance i : CalendarCodec.select(actions.calendarInstances(start, end), sync.maxEvents, sync.maxAllday))
            out.add(CalendarCodec.vcs(i, sync.reminders, tz));
        return out;
    }
    private List<String> vcsFor(CalendarCodec.Sync sync, long start, long end) { return vcsFor(actions, sync, start, end); }

    /** SAContactB2ContactProviderImpl.onDataAvailableonChannel, as on a non-Samsung phone. */
    private void contacts(String s) throws Exception {
        actions.contactsCrypt(ContactsCodec.cryptFlag(s));                // every message re-decides the file mode
        String k = ContactsCodec.kind(s);
        if (k == null) { actions.unhandled(P_CONTACTS, "contacts message", s.getBytes(StandardCharsets.UTF_8)); return; }
        String rid = ContactsCodec.requestId(s);
        switch (k) {
            case ContactsCodec.INITIAL: replier.reply(P_CONTACTS, ContactsCodec.bare(ContactsCodec.INITIAL_RSP)); actions.contactsInitialSync(); break;   // reply first, files follow
            case ContactsCodec.RESUME:
                if (actions.contactsResume()) replier.reply(P_CONTACTS, ContactsCodec.bare(ContactsCodec.RESUME_RSP));
                else replier.reply(P_CONTACTS, ContactsCodec.bare(ContactsCodec.INITIAL_REQUIRED));
                break;
            case ContactsCodec.RESET: actions.contactsReset(); break;
            case ContactsCodec.KEY_REQ: replier.reply(P_CONTACTS, ContactsCodec.keyMessage(actions.contactsKey()), true); break;
            case ContactsCodec.GET_FEATURE: actions.contactsWatchFeatures(s); if (rid != null) replier.reply(P_CONTACTS, ContactsCodec.featureRsp(rid)); break;   // requestId required
            case ContactsCodec.GET_PHOTO: {
                long id = longField(s, "contactId"); int size = s.contains("\"photoSize\"") ? intField(s, "photoSize") : 96;
                boolean ok = actions.contactsPhoto(id, size <= 0 ? 96 : size);
                replier.reply(P_CONTACTS, ContactsCodec.photoRsp(id, rid, ok)); break;
            }
            case ContactsCodec.GET_PROFILE_PHOTO: replier.reply(P_CONTACTS, ContactsCodec.rsp("contacts-getmyprofilephoto-rsp", rid, "failure")); break;
            case ContactsCodec.ADD: replier.reply(P_CONTACTS, ContactsCodec.rsp("contacts-addcontacts-rsp", rid, actions.contactsAdd(ContactsCodec.parseAdd(s)) ? "success" : "failure")); break;
            case ContactsCodec.CREATE: actions.contactsCreateOnPhone(strField(s, "number")); replier.reply(P_CONTACTS, ContactsCodec.rsp("contacts-createcontact-rsp", rid, "success")); break;
            case ContactsCodec.GET_BUDDY: {                               // Samsung answers with secureSend
                ContactsCodec.Buddies b = actions.contactsBuddies(ContactsCodec.buddyWithRawContacts(s));
                replier.reply(P_CONTACTS, ContactsCodec.buddyRsp(rid, b != null ? b : new ContactsCodec.Buddies()), true); break;
            }
            case ContactsCodec.LAUNCH_BUDDY: actions.contactsEditBuddies(); replier.reply(P_CONTACTS, ContactsCodec.launchBuddyRsp()); break;
            case ContactsCodec.MSG_LOGS: replier.reply(P_CONTACTS, ContactsCodec.rsp("contacts-getmessagelogssetting-rsp", rid, "true")); break;
            case ContactsCodec.LOGS_INITIAL: replier.reply(P_CONTACTS, ContactsCodec.bare(ContactsCodec.LOGS_INITIAL_RSP)); actions.logsInitialSync(); break;
            case ContactsCodec.LOG_IDS: replier.reply(P_CONTACTS, ContactsCodec.logIdsRsp(actions.logIds())); break;
            case ContactsCodec.LOG_RECORDS: actions.logRecords(ContactsCodec.logRecordIds(s)); break;
            case ContactsCodec.LOGS_ACTIVATE: actions.logsActivate(boolField(s, "value")); replier.reply(P_CONTACTS, ContactsCodec.rsp("logs-activatesync-rsp", rid, "success")); break;
            default: break;                                               // mark-as-read, emergency, launch log: Samsung-only / ignored
        }
    }

    /** SAReminderProviderImpl without Samsung Reminder: the plugin answers "not supported" (reason 2) itself. */
    private void reminder(String s) throws Exception {
        String id = strField(s, "msgId"); if (id == null) return;               // no msgId: dropped (as Samsung)
        ReminderSync sync = actions.reminderSync();
        if (sync != null) {
            List<ReminderSync.Out> outs;
            try { outs = sync.onMessage(s, System.currentTimeMillis()); }
            catch (Exception e) { actions.unhandled(P_REMINDER, "reminder " + id + ": " + e.getMessage(), s.getBytes(StandardCharsets.UTF_8)); return; }
            actions.reminderNote("watch: " + id);
            for (ReminderSync.Out o : outs) { replier.reply(P_REMINDER, o.payload, false); actions.reminderNote("phone: " + o.note); }
            return;
        }
        String rsp = null;
        if (id.equalsIgnoreCase("reminder-sync-supported-req")) rsp = "reminder-sync-supported-rsp";
        else if (id.equalsIgnoreCase("reminder-synctime-req")) rsp = "reminder-synctime-rsp";
        else if (id.equalsIgnoreCase("reminder-list-req")) rsp = "reminder-list-rsp";
        else if (id.equalsIgnoreCase("reminder-gear-update-ind")) rsp = "reminder-gear-update-ack";
        if (rsp != null) replier.reply(P_REMINDER, ("{\"msgId\":\"" + rsp + "\",\"support\":false,\"reason\":2}").getBytes(StandardCharsets.UTF_8));
        else actions.unhandled(P_REMINDER, "reminder message without Samsung Reminder: " + id, s.getBytes(StandardCharsets.UTF_8));
    }

    /** SAGalleryReceiverFTService: watch pictures to the phone. */
    private void galleryReceiver(String s) throws Exception {
        String id = strField(s, "msgId"); if (id == null) return; int tid = GalleryCodec.tidOf(s);
        switch (id) {
            case GalleryCodec.CNT: replier.reply(P_GALLERY_RX, GalleryCodec.cntAck(tid)); actions.galleryIncoming(intField(s, "transfer_count")); break;
            case GalleryCodec.DONE: actions.galleryIncomingDone(intField(s, "transfer_done_reason")); break;
            case GalleryCodec.START_REQ_CAM: actions.galleryOpenSendUi(); break;
            case GalleryCodec.CMD_REQ: {
                String key = strField(s, "key");
                replier.reply(P_GALLERY_RX, GalleryCodec.cmdRes(tid, key));
                if (GalleryCodec.OPEN_SEND_KEY.equals(key)) actions.galleryOpenSendUi();
                break;
            }
            case GalleryCodec.GEAR_MANUAL_IND: replier.reply(P_GALLERY_RX, GalleryCodec.gearManualRsp(new ArrayList<>())); break;
            default: actions.unhandled(P_GALLERY_RX, "unknown gallery receiver message " + id, s.getBytes(StandardCharsets.UTF_8));
        }
    }
    /** SAGalleryTransferFTService: replies to our sends; no auto-sync on our side. */
    private void galleryTransfer(String s) throws Exception {
        String id = strField(s, "msgId"); if (id == null) return;
        switch (id) {
            case GalleryCodec.MANUAL_START_RSP: { List<String> f = new ArrayList<>(); for (GalleryCodec.Item i : GalleryCodec.parseList(s)) f.add(i.filename); actions.pushDuplicates(P_GALLERY_TX, f); break; }
            // Auto-sync request (the watch also sends it during a manual send). With auto-sync off Samsung
            // never answers: it ignores it while sending, else closes the connection (TX:419-447). A
            // "disable" answer mid-send made a real Watch3 ignore the file that followed (GALLERY.md §6a).
            case GalleryCodec.START_REQ: break;
            case GalleryCodec.END_RSP: case GalleryCodec.MANUAL_END_RSP: actions.pushEnded(P_GALLERY_TX); break;
            case GalleryCodec.CANCEL_REQ: actions.pushCancelled(P_GALLERY_TX, strField(s, "reason")); break;
            case GalleryCodec.SEND_REQ: break;                              // auto-sync request: we offered nothing
            default: actions.unhandled(P_GALLERY_TX, "unknown gallery message " + id, s.getBytes(StandardCharsets.UTF_8));
        }
    }
    /** samusictransfer TransferService: manual sends are driven by the app; auto-sync mirrors the
     *  app's chosen folder (MUSIC-TRANSFER.md A.3.3). */
    private void musicTransfer(String s) throws Exception {
        String id = strField(s, "msgId"); if (id == null) return;
        switch (id) {
            case MusicTransferCodec.CAPABILITY: actions.musicWatchInfo(s); replier.reply(P_MUSIC, MusicTransferCodec.settingInd(actions.musicAutoSync())); break;
            case MusicTransferCodec.SETTING_REQ: replier.reply(P_MUSIC, MusicTransferCodec.settingRsp(actions.musicAutoSync())); break;
            case MusicTransferCodec.SPACE_RSP: actions.musicWatchInfo(s); break;
            case MusicTransferCodec.MANUAL_START_RSP: actions.pushDuplicates(P_MUSIC, MusicTransferCodec.filenames(s)); break;
            case MusicTransferCodec.START_REQ: { byte[] r = actions.musicAutoSync() ? actions.musicAutoStart() : null;
                replier.reply(P_MUSIC, r != null ? r : MusicTransferCodec.startRspDisabled()); break; }
            case MusicTransferCodec.SEND_REQ:                               // the auto-synced tracks the watch is missing
                if (actions.musicAutoSync() && MusicTransferCodec.sendReqWanted(s)) { List<String> f = MusicTransferCodec.filenames(s); if (!f.isEmpty()) actions.musicSendRequest(f); }
                break;
            case MusicTransferCodec.CANCEL_REQ: actions.pushCancelled(P_MUSIC, strField(s, "reason")); break;
            case MusicTransferCodec.LAUNCH_SETTING_REQ: actions.galleryOpenSendUi(); break;
            default: actions.unhandled(P_MUSIC, "unknown music transfer message " + id, s.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** SAVoiceRecorderProviderImpl.onDataReceivedThroughChannel; replies on ch 2738. */
    private void voiceMemo(String s) throws Exception {
        String k = VoiceMemoCodec.kind(s);
        if (k == null) { actions.unhandled(P_VOICEMEMO, "unknown voice memo message", s.getBytes(StandardCharsets.UTF_8)); return; }
        switch (k) {
            case VoiceMemoCodec.AUTO_REQ: replier.reply(P_VOICEMEMO, VoiceMemoCodec.autoRsp(actions.voiceMemoTransferState())); break;
            case VoiceMemoCodec.CNT: actions.voiceMemoEvent(k, s); replier.reply(P_VOICEMEMO, VoiceMemoCodec.ok()); break;
            case VoiceMemoCodec.SIZE_REQ: {
                VoiceMemoCodec.SizeReq r = VoiceMemoCodec.parseSize(s);
                if (r == null) return;
                long rest = VoiceMemoCodec.rest(actions.voiceMemoFreeBytes(), r.size);
                replier.reply(P_VOICEMEMO, VoiceMemoCodec.sizeRsp(r.path, rest));
                if (rest > 0) actions.voiceMemoExpect(r.path, r.size, r.stt);
                break;
            }
            case VoiceMemoCodec.EMERGENCY_REQ: replier.reply(P_VOICEMEMO, VoiceMemoCodec.emergencyRsp()); actions.voiceMemoEvent(k, s); break;
            default: actions.voiceMemoEvent(k, s);                     // no_files / cancel / stop: UI only
        }
    }

    /** SASapServiceManager, as it behaves on a non-Samsung phone (isSecDevice()==false). */
    private void messages(String s) throws Exception {
        String a = MessagesCodec.action(s);
        if (a == null) { actions.unhandled(P_MESSAGES, "invalid action", s.getBytes(StandardCharsets.UTF_8)); return; }
        switch (a) {
            case MessagesCodec.SEND: {
                MessagesCodec.Send m = MessagesCodec.parseSend(s);
                if (m == null || m.recipients.isEmpty()) return;          // Samsung: dropped silently
                replier.reply(P_MESSAGES, MessagesCodec.ack(m.sendId, actions.messagesFeature("supportReadAndDeleteAck") ? MessagesCodec.SEND : null));
                actions.smsSend(m);                                        // status follows from the radio
                return;
            }
            case MessagesCodec.RETRY: actions.smsRetry(intField(s, "id")); return;
            case MessagesCodec.ATTACHED: case MessagesCodec.SUPPORT: {
                List<String> f = MessagesCodec.features(s);
                actions.messagesAttached(f);
                replier.reply(P_MESSAGES, MessagesCodec.supportFeatures());
                replier.reply(P_MESSAGES, MessagesCodec.initialSyncTime(actions.messagesInitialSyncTime()));
                actions.messagesReady();                                   // the phone's texts, if that's on
                return;                                                    // default-app status / db sync: Samsung-only
            }
            case MessagesCodec.ACK: actions.messagesAcked(MessagesCodec.ackSendId(s)); return;
            case MessagesCodec.SHOW: actions.smsShowOnDevice(longField(s, "msgid"), strField(s, "msgtype"), strField(s, "number")); return;
            case MessagesCodec.UPDATE: case MessagesCodec.UPDATED_LIST: case MessagesCodec.DELETED_LIST: {
                long sendId = MessagesCodec.ackSendId(s);                  // Samsung acks these only with supportReadAndDeleteAck
                if (sendId >= 0 && actions.messagesFeature("supportReadAndDeleteAck")) replier.reply(P_MESSAGES, MessagesCodec.ack(sendId, a));
                List<Long> ids = MessagesCodec.smsIds(s);
                if (a.equals(MessagesCodec.DELETED_LIST)) actions.smsDeletedOnWatch(ids); else actions.smsReadOnWatch(ids);
                return;
            }
            case "enabled_channel": case "noti_clear_update":
                actions.ignored(P_MESSAGES, a + " (Samsung ignores it on a non-Samsung phone)"); return;
            default: actions.unhandled(P_MESSAGES, "not supported on a non-Samsung phone (as Samsung): " + a, s.getBytes(StandardCharsets.UTF_8));
        }
    }

    private final AtomicBoolean gpsPlusBusy = new AtomicBoolean();
    /** SALbsServerProviderImpl: dispatch by substring, in Samsung's order; unknown = ignored. */
    private void lbs(String s) throws Exception {
        if (s.contains(LbsCodec.LOC_REQ)) {
            LbsCodec.Req r = LbsCodec.parseReq(s);
            if (r == null || (r.method != LbsCodec.GPS && r.method != LbsCodec.WPS)) return;
            switch (r.cmd) {
                case LbsCodec.START: {
                    if (!actions.lbsPermitted(r.method) || actions.lbsTracking(r.method)) return;   // silent / already running
                    int st = actions.lbsProviderState(r.method);
                    replier.reply(P_LBS, LbsCodec.status(r.method, st));
                    if (st != LbsCodec.R_NO_SERVICE) actions.lbsStart(r.method, r.interval, r.batching);
                    return;
                }
                case LbsCodec.STOP: actions.lbsStop(r.method); return;
                case LbsCodec.CHANGE_INTERVAL:
                    if (!actions.lbsTracking(r.method)) return;
                    replier.reply(P_LBS, LbsCodec.status(r.method, actions.lbsProviderState(r.method)));
                    actions.lbsChangeInterval(r.method, r.interval); return;
                case LbsCodec.CHANGE_BATCHING:
                    if (actions.lbsTracking(LbsCodec.GPS) || actions.lbsTracking(LbsCodec.WPS)) actions.lbsChangeBatching(r.batching);
                    return;
                default: return;
            }
        }
        if (s.contains(LbsCodec.GPS_PLUS_REQ)) {
            LbsCodec.GpsPlusReq r = LbsCodec.parseGpsPlus(s);
            if (r == null || !gpsPlusBusy.compareAndSet(false, true)) return;   // one download at a time
            new Thread(() -> {                                              // a download: not on the router thread
                try {
                    int reason = actions.lbsGpsPlusDownload(r.method, r.timeout);
                    replier.reply(P_LBS, LbsCodec.gpsPlus(reason, r.method));   // the answer first, then the file (as Samsung)
                    if (reason == LbsCodec.GP_OK) actions.lbsGpsPlusSend(r.method);
                } catch (Exception e) { actions.unhandled(P_LBS, "gps-plus: " + e, new byte[0]); }
                finally { gpsPlusBusy.set(false); }
            }, "lbs-gps-plus").start();
            return;
        }
        if (s.contains(LbsCodec.SETTING_CHECK_REQ)) {
            replier.reply(P_LBS, LbsCodec.settingCheck(actions.lbsProviderState(LbsCodec.GPS) == LbsCodec.R_ENABLED,
                                                       actions.lbsProviderState(LbsCodec.WPS) == LbsCodec.R_ENABLED));
            return;
        }
        if (s.contains(LbsCodec.SWITCH_REQ)) { replier.reply(P_LBS, LbsCodec.switchNotSupported()); return; }
        if (s.contains(LbsCodec.NTP_REQ)) {
            new Thread(() -> {                                              // SNTP can take seconds: not on the router thread
                try { long t0 = System.currentTimeMillis(); long[] n = actions.lbsNtp(); long took = System.currentTimeMillis() - t0;
                      replier.reply(P_LBS, n == null ? LbsCodec.ntp(-1, -1) : LbsCodec.ntp(n[1] + took / 2, took)); }
                catch (Exception e) { actions.unhandled(P_LBS, "ntp reply: " + e, new byte[0]); }
            }, "lbs-ntp").start();
            return;
        }
        actions.unhandled(P_LBS, "lbs request not supported (here-map/exercise/pdc)", s.getBytes(StandardCharsets.UTF_8));
    }

    private void weather(byte[] p) throws Exception {
        WeatherCodec.Request r = WeatherCodec.parseRequest(p);
        if (r == null) return;                                      // e.g. the watch's own ack: Samsung ignores it
        replier.reply(P_WEATHER, WeatherCodec.ack(r.ackSeq));       // ack first, then data (as Samsung)
        switch (r.flag) {
            case WeatherCodec.FETCH_REQ: case WeatherCodec.UPDATED_BY_GEAR: case WeatherCodec.ADD_CURRENT_CITY: {
                byte[] d = actions.weatherData(!WeatherCodec.FETCH_REQ.equals(r.flag));
                replier.reply(P_WEATHER, d != null ? d : WeatherCodec.error(System.currentTimeMillis()));
                break;
            }
            case WeatherCodec.SHOW_ON_PHONE: case WeatherCodec.SHOW_SETTING_ON_DEVICE: actions.weatherShowOnPhone(r.flag); break;
            default: break;                                         // REMOVE_NOTIFICATION_ON_DEVICE: nothing to do
        }
    }

    private void music(byte[] p) throws Exception {
        String s = utf8(p), id = strField(s, "msgId");
        if (id == null) { actions.unhandled(P_MUSIC_CONTROL, "music message without msgId", p); return; }
        actions.musicMessage(s);
        MusicControlCodec.NowPlaying n;
        switch (id) {
            case MusicControlCodec.SUBSCRIBE_REQ: {
                String v = strField(s, "value"); if (v == null) v = s.contains("\"value\":true") ? "true" : "false";
                boolean on = "true".equalsIgnoreCase(v);
                actions.musicSubscribed(on);
                if (on) {                                           // full snapshot, then app count (Samsung order)
                    n = actions.nowPlaying();
                    replier.reply(P_MUSIC_CONTROL, MusicControlCodec.media(n));
                    replier.reply(P_MUSIC_CONTROL, MusicControlCodec.state(n));
                    replier.reply(P_MUSIC_CONTROL, MusicControlCodec.queue(n));
                    replier.reply(P_MUSIC_CONTROL, MusicControlCodec.volume(n));
                    replier.reply(P_MUSIC_CONTROL, MusicControlCodec.appCount(n));
                }
                break;
            }
            case MusicControlCodec.REMOTE_REQ: {
                int key = MusicControlCodec.keyCode(strField(s, "action")); String st = strField(s, "status");
                if (key != 0 && ("pressed".equals(st) || "released".equals(st))) actions.musicKey(key, "pressed".equals(st));
                break;                                              // no ack (as Samsung)
            }
            case MusicControlCodec.SETATTR_REQ:
                actions.musicVolume(strField(s, "mute"), strField(s, "volume"));
                actions.musicRepeatShuffle(strField(s, "repeat"), strField(s, "shuffle"));
                replier.reply(P_MUSIC_CONTROL, MusicControlCodec.setAttribute()); break;
            case MusicControlCodec.STATE_REQ:   replier.reply(P_MUSIC_CONTROL, MusicControlCodec.state(actions.nowPlaying())); break;
            case MusicControlCodec.QUEUE_REQ:   replier.reply(P_MUSIC_CONTROL, MusicControlCodec.queue(actions.nowPlaying())); break;
            case MusicControlCodec.CAP_REQ:     replier.reply(P_MUSIC_CONTROL, MusicControlCodec.capability(actions.nowPlaying())); break;
            case MusicControlCodec.GETATTR_REQ: replier.reply(P_MUSIC_CONTROL, MusicControlCodec.getAttribute(actions.nowPlaying())); break;
            case MusicControlCodec.APPLIST_REQ: replier.reply(P_MUSIC_CONTROL, MusicControlCodec.appList(actions.nowPlaying())); break;
            case MusicControlCodec.DEVNAME_REQ: replier.reply(P_MUSIC_CONTROL, MusicControlCodec.deviceName(actions.deviceName())); break;
            case MusicControlCodec.INSTALL_REQ: replier.reply(P_MUSIC_CONTROL, MusicControlCodec.installation()); break;
            case MusicControlCodec.SOUNDPATH_REQ: replier.reply(P_MUSIC_CONTROL, MusicControlCodec.soundPath()); break;
            case MusicControlCodec.QUEUE_SELECT_REQ: actions.musicSelectQueueItem(strField(s, "queueID")); break;
            default: break;                                         // unknown msgIds ignored silently (as Samsung)
        }
    }

    // ---- tolerant field peeks (no org.json dependency)
    static String utf8(byte[] p) { return new String(p, StandardCharsets.UTF_8); }
    static int intField(String s, String key) {
        int k = s.indexOf("\"" + key + "\""); if (k < 0) return -1;
        int c = s.indexOf(':', k); if (c < 0) return -1;
        int i = c + 1; while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '"')) i++;
        int j = i; if (j < s.length() && s.charAt(j) == '-') j++;
        while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
        try { return Integer.parseInt(s.substring(i, j)); } catch (NumberFormatException e) { return -1; }
    }
    static long longField(String s, String key) {
        int k = s.indexOf("\"" + key + "\""); if (k < 0) return -1;
        int c = s.indexOf(':', k); if (c < 0) return -1;
        int i = c + 1; while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '"')) i++;
        int j = i; if (j < s.length() && s.charAt(j) == '-') j++;
        while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
        try { return Long.parseLong(s.substring(i, j)); } catch (NumberFormatException e) { return -1; }
    }
    static String strField(String s, String key) {
        int k = s.indexOf("\"" + key + "\""); if (k < 0) return null;
        int c = s.indexOf(':', k); if (c < 0) return null;
        int q1 = s.indexOf('"', c); if (q1 < 0) return null;
        int nxt = s.indexOf(',', c); int br = s.indexOf('}', c);
        int end = Math.min(nxt < 0 ? Integer.MAX_VALUE : nxt, br < 0 ? Integer.MAX_VALUE : br);
        if (q1 > end) return null;                          // value is not a string
        int q2 = s.indexOf('"', q1 + 1); return q2 < 0 ? null : s.substring(q1 + 1, q2);
    }
}

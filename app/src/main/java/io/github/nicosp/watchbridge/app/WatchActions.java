package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;

import io.github.nicosp.watchbridge.services.Hex;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import io.github.nicosp.watchbridge.services.CalendarCodec;
import io.github.nicosp.watchbridge.services.ContextCodec;
import io.github.nicosp.watchbridge.services.ContactsCodec;
import io.github.nicosp.watchbridge.services.ReminderSync;
import io.github.nicosp.watchbridge.services.HealthWireCodec;
import io.github.nicosp.watchbridge.services.HmFraming;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.MessagesCodec;
import io.github.nicosp.watchbridge.services.MusicControlCodec;
import io.github.nicosp.watchbridge.services.NotificationCodec;
import io.github.nicosp.watchbridge.services.SaCallCodec;
import io.github.nicosp.watchbridge.services.CycleSync;
import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.services.VoiceMemoCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;
import io.github.nicosp.watchbridge.services.WeatherCodec;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.json.JSONArray;
import org.json.JSONObject;

/** Android side effects for everything the watch sends (WatchRouter.Actions). */
final class WatchActions implements WatchRouter.Actions {
    private static final String TAG = "WatchActions";
    private static final int MAX_RAW_DUMPS = 200;
    private final Context ctx;
    /** Latest host-manager message per msgId (watch status, settings) for UI/debug. */
    static final Map<String, String> hostStatus = new ConcurrentHashMap<>();

    WatchActions(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    @Override public void notificationPacket(NotificationCodec.In in) {
        handled("notification from watch: v" + in.version + " type " + in.type + (in.seq >= 0 ? " seq " + in.seq : "") + (in.error != null ? " (" + in.error + ")" : ""));
        NotificationForwarder.fromWatch(in);
    }
    @Override public void answerCall(boolean asVoice) { CallControl.answer(ctx, asVoice); }
    @Override public void rejectCall(String number) { CallControl.end(ctx); }
    @Override public void requestCall(String number) { CallControl.dial(ctx, number); }
    @Override public boolean isEmergencyNumber(String number) { return CallControl.isEmergencyNumber(ctx, number); }
    @Override public boolean isVoicemailNumber(String number) { return CallControl.isVoicemailNumber(ctx, number); }
    @Override public int phoneType() { return CallControl.phoneType(ctx); }
    @Override public SaCallCodec.CallerImage callerImage(String number) { return CallControl.callerImage(ctx, number); }
    @Override public boolean microphoneMuted() { return CallControl.microphoneMuted(ctx); }
    @Override public void callGeneralCommand(String command, String extra) { CallControl.general(ctx, command, extra); }
    @Override public void sendRejectMessage(String number, String text) { SmsBridge.sendPlain(ctx, number, text); }
    @Override public String contactName(String number) { return CallControl.contactName(ctx, number); }
    @Override public boolean startRinging(String time) { return FindPhoneRinger.start(ctx, time); }
    @Override public void stopRinging() { Log.i("FindPhone", "the watch asked to stop"); FindPhoneRinger.stop(ctx, false); }
    @Override public void hostManager(String msgId, String json) {
        hostStatus.put(msgId, json);
        handled("host manager " + msgId + " " + trim(json));
        if ("mgr_app_message_delivery_req".equals(msgId)) hideListSummary(json);
        if ("mgr-stopalert-rsq".equals(msgId)                                // find my watch stopped on the watch,
            || ("mgr-startalert-res".equals(msgId) && !json.contains("\"success\""))) FindWatch.stoppedOnWatch();   // or refused
        if ("mgr_launch_remote_browser_req".equals(msgId)) openHealthMonitorLink(json);
        String launch = null;
        try { launch = HostManagerSession.launchWatchfaceRequest(new JSONObject(json)); } catch (Exception ignored) {}
        if (launch != null) {                                          // "Edit on phone" on the watch
            Log.i(TAG, "watch: edit watch faces on the phone");
            try { ctx.startActivity(new Intent(ctx, WatchFacesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception e) { Log.w(TAG, "open watch faces: " + e.getMessage()); }
        }
    }
    @Override public void pedometer(byte[] raw) {
        // Wire format is TODO(capture): keep the raw bytes so they can be decoded later.
        handled("pedometer data " + raw.length + " B: " + hex(raw, 32));
        dump("pedometer", raw);
    }
    @Override public AlarmCodec.Ringing currentAlarm() { return AlarmMirror.current(); }
    @Override public void alarmAction(int id, String action) { AlarmMirror.action(ctx, id, action); }
    @Override public void muteAlarm() { AlarmMirror.mute(ctx); }
    @Override public MusicControlCodec.NowPlaying nowPlaying() { return MediaBridge.snapshot(ctx); }
    @Override public void musicSubscribed(boolean on) { MediaBridge.setSubscribed(on); }
    @Override public void musicKey(int keyCode, boolean pressed) { MediaBridge.key(ctx, keyCode, pressed); }
    @Override public void musicVolume(String mute, String volume) { MediaBridge.volume(ctx, mute, volume); }
    @Override public void musicSelectQueueItem(String id) { MediaBridge.selectQueueItem(id); }
    @Override public void musicRepeatShuffle(String repeat, String shuffle) { MediaBridge.repeatShuffle(repeat, shuffle); }
    @Override public void musicMessage(String json) { handled("music " + trim(json)); }
    @Override public ReminderSync reminderSync() { return ReminderBridge.sync(ctx); }
    @Override public void reminderNote(String note) { handled("reminders " + note); }
    @Override public String deviceName() {
        String n = Settings.Global.getString(ctx.getContentResolver(), "device_name");
        return n != null ? n : Build.MODEL;
    }
    @Override public byte[] weatherData(boolean refresh) { return WeatherSource.data(ctx, refresh); }
    /** The watch's "Add location" (SHOW_SETTING_ON_DEVICE) or "show on phone": Watch Bridge has no
     *  weather screen of its own, so both open the weather locations; "Add location" opens the
     *  "Add a city" box on it. */
    @Override public void weatherShowOnPhone(String flag) {
        Log.i(TAG, "watch asked to show weather on the phone (" + flag + ")");
        long asked = System.currentTimeMillis();
        ContextLauncher.openOwn(ctx, new Intent(ctx, WeatherCitiesActivity.class).putExtra(WeatherCitiesActivity.EXTRA_ADD, WeatherCodec.SHOW_SETTING_ON_DEVICE.equals(flag)), 7301, "weather locations", () -> WeatherCitiesActivity.resumedMs >= asked);
    }
    @Override public CalendarCodec.Sync calendarSync() { CalendarBridge.start(ctx, this); return CalendarBridge.SYNC; }
    @Override public List<CalendarCodec.Instance> calendarInstances(long start, long end) { return CalendarBridge.instances(ctx, start, end); }
    @Override public void calendarUpdateAcked() { CalendarBridge.acked(); }
    @Override public void camera(byte[] message) { CameraBridge.onMessage(ctx, this, message); }
    @Override public String openOnPhone(ContextCodec.Target target) { return ContextLauncher.open(ctx, target); }
    @Override public boolean smartRelay(int seconds) { return Features.smartRelay(ctx) && SmartRelay.start(ctx, seconds); }
    @Override public void smartRelayStop() { SmartRelay.stop(); }
    @Override public void ecg(byte[] message) { EcgBridge.onMessage(ctx, message); }
    @Override public void bp(byte[] message) { BpBridge.onMessage(ctx, message); }
    @Override public void calendarOpenEvent(long id, long start, long end) { CalendarBridge.open(ctx, id, start, end); }
    @Override public void messagesAttached(List<String> f) { SmsBridge.features.clear(); SmsBridge.features.addAll(f); handled("messages: watch features " + f); }
    @Override public boolean messagesFeature(String f) { return SmsBridge.features.contains(f); }
    @Override public long messagesInitialSyncTime() {
        return SmsHistory.initialSyncTime(ctx);                            // the watch skips texts older than this
    }
    @Override public void messagesReady() { SmsHistory.ready(ctx); }
    @Override public void smsReadOnWatch(List<Long> ids) { SmsHistory.readOnWatch(ctx, ids); }
    @Override public void smsDeletedOnWatch(List<Long> ids) { SmsHistory.deletedOnWatch(ctx, ids); }
    @Override public void smsSend(MessagesCodec.Send m) { SmsBridge.send(ctx, m); }
    @Override public void smsRetry(int id) { SmsBridge.retry(ctx, id); }
    @Override public void smsShowOnDevice(long id, String type, String number) { SmsBridge.showOnPhone(ctx, number); }
    @Override public void messagesAcked(long sendId) { SmsBridge.acked(sendId); SmsHistory.acked(ctx, sendId); }
    @Override public byte[] contactsKey() { return ContactsBridge.key(ctx); }
    @Override public void contactsCrypt(boolean c) { ContactsBridge.setCrypt(c); }
    @Override public void contactsConnected() { ContactsBridge.connected(ctx); }
    @Override public void contactsInitialSync() { ContactsBridge.initialSync(ctx); }
    @Override public boolean contactsResume() { return ContactsBridge.resume(ctx); }
    @Override public void contactsReset() { ContactsBridge.reset(ctx); }
    @Override public boolean contactsPhoto(long rawId, int size) { return ContactsBridge.photo(ctx, rawId, size); }
    @Override public boolean contactsAdd(List<List<Map<String, String>>> l) { return ContactsBridge.add(ctx, l); }
    @Override public void contactsCreateOnPhone(String number) { ContactsBridge.createOnPhone(ctx, number); }
    @Override public ContactsCodec.Buddies contactsBuddies(boolean withRaw) { return ContactsBridge.buddies(ctx, withRaw); }
    @Override public void contactsEditBuddies() { ContactsBridge.editBuddies(ctx); }
    @Override public void contactsWatchFeatures(String json) { CallLogBridge.setMaxCount(ContactsCodec.callMaxCount(json)); }
    @Override public void logsInitialSync() { CallLogBridge.initialSync(ctx); }
    @Override public List<Long> logIds() { return CallLogBridge.allIds(ctx); }
    @Override public void logRecords(List<Long> ids) { CallLogBridge.records(ctx, ids); }
    @Override public void logsActivate(boolean on) { CallLogBridge.setEnabled(ctx, on); }
    @Override public int voiceMemoTransferState() { return ctx.getSharedPreferences("voicememo", Context.MODE_PRIVATE).getInt("transfer_state", 0); }
    @Override public long voiceMemoFreeBytes() { return Environment.getExternalStorageDirectory().getUsableSpace(); }
    @Override public void voiceMemoExpect(String path, long size, String transcript) { Log.i(TAG, "voice memo coming: " + path + " (" + size + " B)"); MediaSaver.expectVoice(path, transcript); }
    @Override public void voiceMemoEvent(String kind, String json) {
        handled("voice memo: " + kind + " " + trim(json));
        if (kind.equals(VoiceMemoCodec.NO_FILES)) Notify.post(ctx, ctx.getString(io.github.nicosp.watchbridge.R.string.voice_none), "");
    }
    @Override public void galleryIncoming(int count) { Log.i(TAG, "watch sends " + count + " picture(s)"); SaftHub.expectCount(WatchRouter.P_GALLERY_RX, count); }
    @Override public void galleryIncomingDone(int reason) { SaftHub.expectCount(WatchRouter.P_GALLERY_RX, 0); Log.i(TAG, "watch pictures done, reason " + reason); }
    @Override public void galleryOpenSendUi() {
        try { ctx.startActivity(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { Log.w(TAG, "open UI: " + e.getMessage()); }
    }
    @Override public void pushDuplicates(String profile, List<String> f) { Log.i("MediaPush", "watch ready on " + profile + ", already has " + f.size() + " of the files"); MediaPush.onDuplicates(f); }
    @Override public void pushEnded(String profile) { MediaPush.onEnded(); }
    @Override public void pushCancelled(String profile, String reason) { MediaPush.onCancelled(reason); }
    @Override public void musicWatchInfo(String json) { handled("music transfer: " + trim(json)); }
    @Override public boolean musicAutoSync() { return MusicSync.on(ctx); }
    @Override public byte[] musicAutoStart() { return MusicSync.startRsp(ctx); }
    @Override public void musicSendRequest(List<String> f) { MusicSync.requested(ctx, f); }
    @Override public void webProxy(byte[] frame) { WatchService.webProxy(frame); }
    @Override public void lbsStart(int m, int i, int b) { LocationBridge.start(ctx, m, i, b); }
    @Override public void lbsStop(int m) { LocationBridge.stop(ctx, m); }
    @Override public void lbsChangeInterval(int m, int i) { LocationBridge.changeInterval(ctx, m, i); }
    @Override public void lbsChangeBatching(int b) { LocationBridge.setBatching(b); }
    @Override public boolean lbsTracking(int m) { return LocationBridge.tracking(m); }
    @Override public int lbsProviderState(int m) { return LocationBridge.state(ctx, m); }
    @Override public boolean lbsPermitted(int m) { return LocationBridge.permitted(ctx, m); }
    @Override public long[] lbsNtp() { return new AndroidHost(ctx, null).ntp(); }
    @Override public int lbsGpsPlusDownload(int method, int timeoutS) { return GpsPlus.download(ctx, method, timeoutS); }
    @Override public void lbsGpsPlusSend(int method) { GpsPlus.send(ctx, method); }
    @Override public void calendarWatchEdit(String json) { handled("watch calendar edit: " + trim(json)); }
    @Override public void calendarApplyEdits(List<CalendarCodec.Edit> e) { CalendarBridge.applyEdits(ctx, this, e); }
    @Override public void calendarPushChanges() { CalendarBridge.pushNow(); }
    @Override public void calendarAlertAction(long id, int notifyId, boolean dismiss) { CalendarBridge.alertAction(ctx, id, notifyId, dismiss); }
    @Override public void healthSummary(HealthWireCodec.Summary s) { HealthBridge.onSummary(ctx, s); }
    @Override public void healthMessage(HealthWireCodec.Kind kind, String json) {
        Log.i(TAG, "health " + kind + " for Samsung Health (not decoded yet): " + trim(json));
        dump("health-" + kind.name().toLowerCase(Locale.ROOT), json.getBytes(StandardCharsets.UTF_8));
    }
    @Override public boolean healthReportInstalled() { return Features.healthFull(ctx); }
    @Override public ShealthSync shealthSync() { return HealthBridge.SYNC; }
    @Override public String phoneModel() { return Build.MODEL; }
    @Override public int sdkInt() { return Build.VERSION.SDK_INT; }
    @Override public String countryIso() { return Locale.getDefault().getCountry().toLowerCase(Locale.ROOT); }
    @Override public void healthRecords(List<ShealthSync.Rec> recs, ShealthSync.Sync raw) {
        HealthBridge.onSyncRecords(ctx, recs);
        CycleBridge.fromWatch(ctx, raw);
        if (!raw.tables.isEmpty()) {
            StringBuilder b = new StringBuilder();                     // names and row counts only, never values
            for (Map.Entry<String, List<JSONObject>> t : raw.tables.entrySet()) b.append(b.length() == 0 ? "" : ", ").append(t.getKey()).append(" x").append(t.getValue().size());
            handled("watch health tables: " + b);
        }
        for (String table : raw.tables.keySet())                       // keep every table raw too (stress, oxygen, ...), not cycle data
            if (!CycleSync.isCycleTable(table)) dump("health-table-" + table, raw.tables.get(table).toString().getBytes(StandardCharsets.UTF_8));
    }
    @Override public void healthSyncComplete() {
        handled("watch health sync complete");
        ctx.getSharedPreferences("health_sync", Context.MODE_PRIVATE).edit().putLong("last_complete", System.currentTimeMillis()).apply();
    }
    /** Per watch, as Samsung Health keeps it: when the watch last accepted our SYNC_DATA. */
    @Override public long healthPhoneLastSync() {
        String w = healthWatch();
        return w == null ? 0 : ctx.getSharedPreferences("health_sync", Context.MODE_PRIVATE).getLong(PHONE_SYNC + w, 0);
    }
    @Override public void healthPhoneSynced(long timeMs) {
        String w = healthWatch();
        if (w != null) ctx.getSharedPreferences("health_sync", Context.MODE_PRIVATE).edit().putLong(PHONE_SYNC + w, timeMs).apply();
    }
    @Override public void healthSleepNotice(String what) { Log.i(TAG, "watch " + what); }
    private static final String PHONE_SYNC = "phone_last_sync_";
    /** The watch the health sync is with: the connected one, else (health starts while the session is
     *  still coming up) the last one used. */
    private String healthWatch() { String w = WatchService.connectedAddress(); return w != null ? w : WatchStore.lastUsed(ctx); }
    /** A forgotten watch starts from 0 again (the watch then sends its last 30 days). */
    static void forgetHealthSync(Context c, String watch) {
        c.getSharedPreferences("health_sync", Context.MODE_PRIVATE).edit().remove(PHONE_SYNC + watch).apply();
    }
    /** When the watch last finished a health sync (0: never), for the main screen. */
    static long lastHealthSync(Context c) { return c.getSharedPreferences("health_sync", Context.MODE_PRIVATE).getLong("last_complete", 0); }
    /** Told to the watch in the capability answer; the cycle tables are read now for the sync that follows. */
    @Override public boolean cycleTracking() { boolean on = CycleBridge.active(ctx); if (on) CycleBridge.refresh(ctx, false, true); return on; }
    @Override public boolean cycleSurvey() {
        if (!CycleBridge.active(ctx)) return false;
        handled("watch: show on phone, cycle survey");
        CycleBridge.openPeriodPicker(ctx);
        return true;
    }
    @Override public void cycleMessage(String body) {
        Long day = CycleSync.startPeriodDay(body);
        if (day != null) { handled("watch: period started"); CycleBridge.periodStarted(ctx, day); }
        else handled("watch cycle message not used (" + body.length() + " bytes)");
    }
    @Override public HostManagerSession hostManagerSession() { return WatchService.hostManagerSession(); }
    @Override public HmFraming.Reader hostManagerReader() { return WatchService.hostManagerReader(); }
    /** "Open the phone app" in the watch's ECG or blood-pressure app: a shealthmonitor:// link for
     *  Samsung Health Monitor. Watch Bridge takes that app's part (ECG.md, BP.md), so it opens its own
     *  screen: ECG for an ECG link, blood pressure otherwise. Other links are left alone. */
    private void openHealthMonitorLink(String json) {
        String url;
        try { url = new JSONObject(json).optString("url", ""); } catch (Exception e) { return; }
        if (!url.startsWith("shealthmonitor://")) return;
        boolean ecg = url.contains("target=ECG") || url.contains("type=ECG");
        Log.i(TAG, "watch: open the " + (ecg ? "ECG" : "blood pressure") + " screen");
        try { ctx.startActivity(new Intent(ctx, ecg ? EcgActivity.class : BpActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { Log.w(TAG, "open health screen: " + e.getMessage()); }
    }
    /** The main screen, the one already open if there is one (not another copy on top of it). */
    private Intent mainScreen() {
        return new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    /** What tapping a setup notification does. Its own request code: flags don't tell PendingIntents apart. */
    private PendingIntent openApp() { return PendingIntent.getActivity(ctx, 0x5E7, mainScreen(), PendingIntent.FLAG_IMMUTABLE); }
    @Override public void hostManagerStopped(String reason) {
        Log.e(TAG, "host manager stopped: " + reason);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel("watch_compat") == null)
            nm.createNotificationChannel(new NotificationChannel("watch_compat", ctx.getString(io.github.nicosp.watchbridge.R.string.channel_compat), NotificationManager.IMPORTANCE_HIGH));
        nm.notify(0x5E7, new Notification.Builder(ctx, "watch_compat").setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(ctx.getString(reason.contains("Reactivation") || reason.contains("lock state") ? io.github.nicosp.watchbridge.R.string.oobe_cant_set_up : io.github.nicosp.watchbridge.R.string.oobe_reset))
            .setContentText(reason).setStyle(new Notification.BigTextStyle().bigText(reason)).setContentIntent(openApp()).build());
        if (reason.contains("Reactivation") || reason.contains("lock state")) WatchStore.setNewWatch(ctx, null);   // don't retry a locked watch
    }
    @Override public void hostManagerSetupState(HostManagerSession.State st) {
        WatchService.onSetupState(st);
        boolean done = st == HostManagerSession.State.OOBE_DONE;
        Notify.post(ctx, ctx.getString(done ? io.github.nicosp.watchbridge.R.string.oobe_done_title : io.github.nicosp.watchbridge.R.string.oobe_ready_title), ctx.getString(done ? io.github.nicosp.watchbridge.R.string.oobe_done_text : io.github.nicosp.watchbridge.R.string.oobe_ready_text), openApp());
        if (!done) try { ctx.startActivity(mainScreen()); } catch (Exception ignored) {}
    }
    /** A message Watch Bridge understood and handled: logged only with the developer option on. */
    private void handled(String m) { if (Compat.logHandled(ctx)) Log.i(TAG, m); }
    @Override public void callDetails(String command, int replies) { handled("watch asked for " + command + ": " + replies + " repl" + (replies == 1 ? "y" : "ies")); }
    @Override public void ignored(String profile, String what) { handled("left unanswered on purpose, " + profile + ": " + what); }
    @Override public void declined(String profile, String what) { handled("declined, " + profile + ": " + what); }
    @Override public void unhandled(String profile, String reason, byte[] payload) {
        Log.w(TAG, "unhandled from watch on " + profile + ": " + reason + " (" + (payload == null ? 0 : payload.length) + " B) " + hex(payload, 48));
        if (payload != null) dump("unhandled-" + profile.replace('/', '_'), payload);
        Diag.error(profile, "not understood: " + reason);
    }

    private void dump(String kind, byte[] b) {
        try {
            File dir = new File(ctx.getFilesDir(), "watch-data");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File[] old = dir.listFiles();
            if (old != null && old.length >= MAX_RAW_DUMPS) return;
            try (FileOutputStream o = new FileOutputStream(new File(dir, kind + "-" + System.currentTimeMillis() + ".bin"))) { o.write(b); }
        } catch (Exception e) { Log.w(TAG, "dump " + kind + ": " + e); }
    }
    /** The watch's hidden-app list is long: log its size, its fields and the apps it doesn't show as "0". */
    private void hideListSummary(String json) {
        try {
            JSONObject in = new JSONObject(new JSONObject(json).optString("data", "{}"));
            if (!"mgr_hide_apps_res".equals(in.optString("msgId"))) return;
            JSONArray a = in.optJSONArray("data"); if (a == null) return;
            StringBuilder b = new StringBuilder("watch hidden-app list: " + a.length() + " apps");
            JSONObject first = a.optJSONObject(0);
            if (first != null) b.append(", fields ").append(first.names());
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i); if (o == null) continue;
                String h = o.optString("isHidden", "?");
                if (!"0".equals(h)) b.append("; ").append(o.optString("className")).append('=').append(h);
            }
            handled(b.toString());
        } catch (Exception ignored) {}
    }
    private static String trim(String s) { return s == null ? "" : (s.length() > 200 ? s.substring(0, 200) + "…" : s); }
    private static String hex(byte[] b, int max) { return b == null ? "" : Hex.of(b, max) + (b.length > max ? "…" : ""); }
}

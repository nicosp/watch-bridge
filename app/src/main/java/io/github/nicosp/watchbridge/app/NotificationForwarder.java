package io.github.nicosp.watchbridge.app;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.NotificationCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONObject;

/**
 * Phone notifications -> watch, as Samsung's NotiConstructor/ForwardManager (NOTIFICATION-WIRE.md):
 * v2 TLV packets, a new seq per forward, app name + 144x144 icon with an app's first notification
 * per connection (or when the watch asks: ADDITIONAL_INFO), images cached on the watch by URI,
 * nothing sent before the watch's INIT, then a re-sync. Everything runs on one thread.
 */
final class NotificationForwarder {
    private static final String TAG = "NotiForwarder";
    private static final ExecutorService EX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "noti-forward"); t.setDaemon(true); return t; });

    // process-wide (Samsung: in-memory DB)
    // The last seq survives a restart (Samsung keeps it in memory only): restarting at 229378 gave a
    // new notification the number of a card still on the watch, which then replaced that card.
    private static int seq = -1;
    private static final String STATE_PREFS = "noti_state", SEQ_KEY = "last_seq";
    private static final Map<Integer, String> seqToKey = new HashMap<>();
    private static final Map<String, Integer> keyToSeq = new HashMap<>();
    private static final Map<Integer, List<Notification.Action>> sentActions = new HashMap<>();
    private static final Map<String, Integer> pkgAppId = new HashMap<>();
    private static final Map<Integer, String> appIdPkg = new HashMap<>();
    private static long lastForward = 0;
    // per connection
    private static boolean initDone;
    private static final Set<Integer> appDataSent = new HashSet<>();
    private NotificationForwarder() {}

    static void onConnected() { EX.execute(() -> { initDone = false; appDataSent.clear(); NotificationImages.reset(); }); }
    static void onDisconnected() { EX.execute(() -> initDone = false); }

    // ------------------------------------------------------------------ phone -> watch
    static void posted(NotificationListenerService l, StatusBarNotification sbn, NotificationListenerService.Ranking rk) {
        EX.execute(() -> {
            if (forwardable(l, sbn)) noteSeen(l, sbn.getPackageName());    // Settings > Notifications > Apps, watch or not
            if (!initDone) return;                                       // the INIT re-sync will include it
            try { forward(l, sbn, rk, false, false); } catch (Exception e) { Log.w(TAG, "forward " + sbn.getKey() + ": " + e); }
        });
    }
    static void removed(StatusBarNotification sbn) {
        EX.execute(() -> {
            Integer s = keyToSeq.remove(sbn.getKey());
            if (s == null) return;
            seqToKey.remove(s); sentActions.remove(s);
            if (!initDone) return;                                       // the next INIT re-sync clears it
            Log.i(TAG, "-> watch seq " + s + " gone from the phone");
            send(NotificationCodec.read(s, sbn.getKey()));                  // Samsung: READ, not REMOVED
        });
    }

    /** Samsung's NotificationListener filter (PackageUtil / NotificationListener:244-271), and the per-app choice. */
    private static boolean shouldForward(Context ctx, StatusBarNotification sbn) {
        return forwardable(ctx, sbn) && !isBlocked(ctx, sbn.getPackageName());
    }
    /** Samsung's filter without the per-app choice: not ours, not media, not ongoing (except VoIP calls). */
    private static boolean forwardable(Context ctx, StatusBarNotification sbn) {
        if (ctx.getPackageName().equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification(); if (n == null) return false;
        String tpl = n.extras == null ? null : n.extras.getString(Notification.EXTRA_TEMPLATE);
        if (tpl != null && tpl.contains("MediaStyle")) return false;             // music: the music service shows it
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0 || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
        if (ongoing && !isVoipIncoming(ctx, sbn)) return false;
        return true;
    }
    /** The silent-notifications option changed: send or clear the low-importance ones now. */
    static void optionsChanged(Context ctx) {
        EX.execute(() -> {
            PhoneNotificationListener l = PhoneNotificationListener.instance();
            if (!initDone || l == null) return;                              // the next INIT re-sync applies it
            StatusBarNotification[] all; try { all = l.getActiveNotifications(); } catch (Exception e) { return; }
            for (StatusBarNotification sbn : all) {
                NotificationListenerService.Ranking rk = ranking(l, sbn);
                if (rk == null || rk.getImportance() > NotificationManager.IMPORTANCE_LOW) continue;
                try { forward(l, sbn, rk, true, false); } catch (Exception e) { Log.w(TAG, "option: " + e); }
            }
        });
    }
    /** Low-importance notifications (silent, no status-bar icon: "Physical keyboards configured", backup
     *  reminders) stay on the phone unless the user asks for them. Unknown importance: forward. */
    private static boolean skipQuiet(Context ctx, NotificationListenerService.Ranking rk) {
        if (rk == null || Features.forwardQuiet(ctx)) return false;
        int imp = rk.getImportance();
        return imp != NotificationManager.IMPORTANCE_UNSPECIFIED && imp <= NotificationManager.IMPORTANCE_LOW;
    }
    /** An incoming call from an app other than the phone dialer (the call service handles carrier calls). */
    private static boolean isVoipIncoming(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (!Notification.CATEGORY_CALL.equals(n.category)) return false;
        String tpl = n.extras.getString(Notification.EXTRA_TEMPLATE);
        if (tpl == null || !tpl.contains("CallStyle") || n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0) != 1) return false;   // 1 = incoming
        try { TelecomManager tm = ctx.getSystemService(TelecomManager.class);
              return tm == null || !sbn.getPackageName().equals(tm.getDefaultDialerPackage()); }
        catch (Exception e) { return true; }
    }

    private static void forward(NotificationListenerService l, StatusBarNotification sbn, NotificationListenerService.Ranking rk, boolean resync, boolean full) {
        Context ctx = l.getApplicationContext();
        if (!Features.enabled(ctx, WatchRouter.P_NOTIFICATION) || !shouldForward(ctx, sbn) || skipQuiet(ctx, rk)) {
            Integer was = keyToSeq.remove(sbn.getKey());                         // an update we no longer forward: clear the old card
            if (was != null) { seqToKey.remove(was); sentActions.remove(was); send(NotificationCodec.read(was, sbn.getKey())); }
            return;
        }
        Notification n = sbn.getNotification(); Bundle x = n.extras == null ? new Bundle() : n.extras;
        String key = sbn.getKey(), pkg = sbn.getPackageName();
        boolean update = keyToSeq.containsKey(key);
        Integer old = keyToSeq.get(key);                                      // swapped only once the new packet exists

        NotificationCodec.Noti m = new NotificationCodec.Noti();
        SharedPreferences sp = ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        if (seq < 0) seq = sp.getInt(SEQ_KEY, 0);
        do seq = NotificationCodec.nextSeq(seq); while (seqToKey.containsKey(seq));   // never reuse a live seq after wrapping
        sp.edit().putInt(SEQ_KEY, seq).apply();
        m.seq = seq; m.appId = appId(pkg);
        m.pkg = pkg; m.key = key; m.id = sbn.getId(); m.when = n.when != 0 ? n.when : sbn.getPostTime();
        m.hasContentIntent = n.contentIntent != null;
        if (full) appDataSent.remove(m.appId);
        ApplicationInfo ai = x.getParcelable("android.appInfo", ApplicationInfo.class);   // Notification.EXTRA_BUILDER_APPLICATION_INFO
        if (!appDataSent.contains(m.appId)) { m.includeAppData = true; m.appName = NotificationImages.appName(ctx, pkg, ai); m.thumbnail = NotificationImages.png(NotificationImages.appIcon(ctx, pkg, ai), 144, 144); appDataSent.add(m.appId); }

        // alert / popup (IsPopUp = alertType > 0; re-sync: no popup, no alert)
        int alert = resync ? 0 : alertType(ctx, n, rk);
        if (update && (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0) alert = 0;   // an update that shouldn't re-alert
        boolean summary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;          // Android's group alert rules (our choice)
        if (n.getGroup() != null && (summary ? n.getGroupAlertBehavior() == Notification.GROUP_ALERT_CHILDREN
                                             : n.getGroupAlertBehavior() == Notification.GROUP_ALERT_SUMMARY)) alert = 0;
        m.alertType = alert; m.popup = alert > 0;

        m.title = NotificationText.text(n.tickerText); m.body = "";                       // RemoteViews line1/line2: empty on modern Android
        if (Compat.notiFillTitleBody(ctx)) { m.title = NotificationText.text(x.getCharSequence(Notification.EXTRA_TITLE)); m.body = NotificationText.text(x.getCharSequence(Notification.EXTRA_TEXT)); }
        if (m.title == null) m.title = ""; if (m.body == null) m.body = "";
        m.contentTitle = NotificationText.text(x.getCharSequence(Notification.EXTRA_TITLE));
        m.contentText = NotificationText.text(x.getCharSequence(Notification.EXTRA_TEXT));
        CharSequence[] lines = x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        m.addLine = NotificationText.textLines(lines, m.contentText);
        m.summary = NotificationText.text(x.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        m.bigText = NotificationText.text(x.getCharSequence(Notification.EXTRA_BIG_TEXT));
        m.bigTitle = NotificationText.text(x.getCharSequence(Notification.EXTRA_TITLE_BIG));
        m.infoText = NotificationText.text(x.getCharSequence(Notification.EXTRA_INFO_TEXT));
        m.subText = NotificationText.text(x.getCharSequence(Notification.EXTRA_SUB_TEXT));
        m.groupKey = n.getGroup(); m.flags = n.flags; m.color = n.color;
        m.priority = n.priority; m.visibility = n.visibility;
        String tpl = x.getString(Notification.EXTRA_TEMPLATE);
        if (tpl != null && tpl.contains("$")) m.style = tpl.substring(tpl.lastIndexOf('$') + 1);
        m.category = n.category;
        if (Notification.CATEGORY_CALL.equals(m.category) && !isVoipIncoming(ctx, sbn)) m.category = "call_warning";

        // icons and pictures (cached on the watch by URI)
        Context pc = NotificationImages.packageContext(ctx, pkg, ai);
        if (n.getSmallIcon() != null) m.smallIcon = NotificationImages.image(NotificationImages.capSize(NotificationImages.drawableBitmap(n.getSmallIcon().loadDrawable(pc), 0), 192), full);
        Icon li = n.getLargeIcon();
        if (li != null) m.largeIcon = NotificationImages.image(NotificationImages.scaleWidth(NotificationImages.drawableBitmap(li.loadDrawable(pc), 0), 360), full);
        Bitmap pic = x.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
        if (pic == null) { Icon pi = x.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class); if (pi != null) pic = NotificationImages.drawableBitmap(pi.loadDrawable(pc), 0); }
        if (pic != null) m.bigPicture = NotificationImages.png(NotificationImages.scaleWidth(pic, 360));
        Icon bli = x.getParcelable(Notification.EXTRA_LARGE_ICON_BIG, Icon.class);
        if (bli != null) m.bigLargeIcon = NotificationImages.image(NotificationImages.scaleWidth(NotificationImages.drawableBitmap(bli.loadDrawable(pc), 0), 360), full);

        // actions (max 3, duplicate titles skipped, ids 0..2)
        List<Notification.Action> acts = new ArrayList<>(); Set<String> titles = new HashSet<>();
        if (n.actions != null) for (Notification.Action a : n.actions) {
            if (acts.size() == 3) break;
            String t = NotificationText.plain(a.title); if (t == null || !titles.add(t)) continue;
            acts.add(a);
            NotificationCodec.Action w = new NotificationCodec.Action(t);
            RemoteInput[] ri = a.getRemoteInputs();
            if (ri != null) for (RemoteInput r : ri) {
                w.remoteKey = r.getResultKey(); w.remoteLabel = NotificationText.plain(r.getLabel()); w.allowFreeInput = r.getAllowFreeFormInput();
                if (r.getChoices() != null) for (CharSequence c : r.getChoices()) if (c != null) w.choices.add(NotificationText.plain(c));
                break;
            }
            m.actions.add(w);
        }
        m.messagingStyle = NotificationText.messagingStyle(x);

        byte[] pkt = NotificationCodec.newNotification(m);
        if (old != null) { seqToKey.remove(old); sentActions.remove(old); }   // no READ for the old seq (Samsung)
        seqToKey.put(m.seq, key); keyToSeq.put(key, m.seq); sentActions.put(m.seq, acts);
        lastForward = Math.max(lastForward, sbn.getPostTime());
        send(pkt);
        Log.i(TAG, "-> watch seq " + m.seq + " " + key + (update ? " (update)" : "") + (m.popup ? " (popup)" : "") + " " + pkt.length + " bytes");
    }

    // ------------------------------------------------------------------ watch -> phone
    static void fromWatch(NotificationCodec.In in) { EX.execute(() -> { try { handle(in); } catch (Exception e) { Log.w(TAG, "watch packet: " + e); } }); }

    private static void handle(NotificationCodec.In in) throws Exception {
        PhoneNotificationListener l = PhoneNotificationListener.instance();
        if (in.version == NotificationCodec.V_INIT && in.init != null) { onInit(l, in.init); return; }
        if (in.version == NotificationCodec.V_JSON) { control(l, in.json); return; }
        if (in.version != NotificationCodec.V_B3) { Log.i(TAG, "watch packet v" + in.version + " type " + in.type + " ignored"); return; }
        String key = in.seq >= 0 ? seqToKey.get(in.seq) : null;
        switch (in.type) {
            case NotificationCodec.T_REMOVED: case NotificationCodec.T_READ:
                if (key != null) { forget(in.seq); if (l != null) l.cancelNotification(key); Log.i(TAG, "watch dismissed " + key); }
                return;
            case NotificationCodec.T_ADDITIONAL_INFO: {                       // resend that notification in full
                StatusBarNotification sbn = find(l, key);
                if (sbn != null) forward(l, sbn, ranking(l, sbn), true, true);
                return;
            }
            case NotificationCodec.T_SHOW_ON_DEVICE: {
                String launch = in.attrString(NotificationCodec.A_LAUNCH_APP);
                StatusBarNotification sbn = find(l, key);
                if (launch != null && !launch.isEmpty()) { Log.i(TAG, "watch: show on phone -> app " + launch); launchApp(launch); }
                else if (sbn != null && sbn.getNotification().contentIntent != null) { Log.i(TAG, "watch: show on phone -> " + key); sendIntent(sbn.getNotification().contentIntent, null); }
                else if (appIdPkg.containsKey(in.appId)) { Log.i(TAG, "watch: show on phone -> app " + appIdPkg.get(in.appId)); launchApp(appIdPkg.get(in.appId)); }
                else Log.i(TAG, "watch: show on phone for seq " + in.seq + ", nothing to open");
                return;
            }
            case NotificationCodec.T_LAUNCH_APP: if (appIdPkg.containsKey(in.appId)) launchApp(appIdPkg.get(in.appId)); return;
            case NotificationCodec.T_READ_ALL: case NotificationCodec.T_CLEAR_ALL:
                for (String k : new ArrayList<>(seqToKey.values())) if (l != null) l.cancelNotification(k);
                seqToKey.clear(); keyToSeq.clear(); sentActions.clear();
                Log.i(TAG, "watch cleared all"); return;
            case NotificationCodec.T_ACTION_REQUEST: action(l, in); return;
            case NotificationCodec.T_BLOCK_APP: {
                setBlocked(in.appId, true);                                     // we don't also clear the phone's copies
                String bp = appIdPkg.get(in.appId); if (bp != null && l != null) editSet(l, ALLOWED, bp, false);   // the watch's new choice wins
                send(NotificationCodec.blockAck(in.seq, in.appId));
                Log.i(TAG, "watch blocked app " + appIdPkg.getOrDefault(in.appId, "#" + in.appId)); return;
            }
            case NotificationCodec.T_SYNC_REQ: return;                         // mute-pending: nothing held back here
            default: Log.i(TAG, "watch notification type " + in.type + " ignored");
        }
    }

    private static void onInit(PhoneNotificationListener l, NotificationCodec.Init init) {
        Log.i(TAG, "watch INIT: features " + init.features + ", " + init.unread.size() + " unread, " + init.blockedAppIds.size() + " blocked"
            + (init.clearAll ? ", cleared all" : "") + (init.clearedPackages.isEmpty() ? "" : ", cleared apps " + init.clearedPackages)
            + (init.clearedSeqs.isEmpty() ? "" : ", cleared seqs " + init.clearedSeqs));
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null && NotificationCodec.isGearSModel(hm.watchModel)) {     // Gear S plugin: the create time, once per watch
            SharedPreferences sp = l.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
            String key = "create_time_sent_" + WatchService.connectedAddress();
            if (!sp.getBoolean(key, false)) {
                long created = sp.getLong("created", 0); if (created == 0) { created = System.currentTimeMillis(); sp.edit().putLong("created", created).apply(); }
                send(NotificationCodec.messageAfterInit(created)); sp.edit().putBoolean(key, true).apply();
            }
        } else send(NotificationCodec.messageAfterInit());                     // Watch3 and similar: every INIT, attribute 0 empty
        initDone = true;
        for (int a : init.blockedAppIds) setBlocked(a, true);
        if (init.clearAll) for (String k : new ArrayList<>(seqToKey.values())) cancel(l, k);
        for (String p : init.clearedPackages) for (Map.Entry<Integer, String> e : new ArrayList<>(seqToKey.entrySet())) if (e.getValue().contains("|" + p + "|")) cancel(l, e.getValue());
        for (int s : init.clearedSeqs) { String k = seqToKey.get(s); if (k != null) cancel(l, k); }
        for (int s : init.unread) if (!seqToKey.containsKey(s)) send(NotificationCodec.read(s, null));   // the watch shows one we don't know
        if (l == null) { Log.w(TAG, "notification access not granted: nothing to sync"); return; }
        Set<String> active = new HashSet<>();
        StatusBarNotification[] all; try { all = l.getActiveNotifications(); } catch (Exception e) { all = new StatusBarNotification[0]; }
        long since = lastForward;
        for (StatusBarNotification sbn : all) {
            active.add(sbn.getKey());
            if (sbn.getPostTime() > since || !keyToSeq.containsKey(sbn.getKey()))
                try { forward(l, sbn, ranking(l, sbn), true, false); } catch (Exception e) { Log.w(TAG, "resync: " + e); }
        }
        for (Map.Entry<String, Integer> e : new ArrayList<>(keyToSeq.entrySet()))   // gone while disconnected
            if (!active.contains(e.getKey())) { send(NotificationCodec.read(e.getValue(), e.getKey())); forget(e.getValue()); }
    }

    private static void action(PhoneNotificationListener l, NotificationCodec.In in) {
        String js = in.attrString(NotificationCodec.A_ACTION_REQUEST);
        if (js == null) { Log.i(TAG, "wear action request (not offered by us) ignored"); return; }
        int id = NotificationCodec.actionId(js);
        List<Notification.Action> acts = sentActions.get(in.seq);
        boolean ok = false;
        try {
            if (acts != null && id >= 0 && id < acts.size()) {
                Notification.Action a = acts.get(id);
                Map<String, String> res = NotificationCodec.actionResults(js);
                RemoteInput[] ri = a.getRemoteInputs();
                if (!res.isEmpty() && "null".equals(res.values().iterator().next())) {
                    String k = seqToKey.get(in.seq); StatusBarNotification sbn = find(l, k);
                    if (sbn != null) launchApp(sbn.getPackageName());
                } else if (!res.isEmpty() && ri != null && ri.length > 0) {       // quick reply typed / picked on the watch
                    Intent fill = new Intent(); Bundle b = new Bundle();
                    for (Map.Entry<String, String> e : res.entrySet()) b.putCharSequence(e.getKey(), e.getValue());
                    RemoteInput.addResultsToIntent(ri, fill, b);
                    sendIntent(a.actionIntent, fill);
                } else sendIntent(a.actionIntent, null);
                ok = true;
                Log.i(TAG, "watch action " + id + " (" + a.title + ") on seq " + in.seq + (res.isEmpty() ? "" : " with reply"));
            } else Log.w(TAG, "watch action " + id + " for unknown seq " + in.seq);
        } catch (Exception e) { Log.w(TAG, "action: " + e); }
        send(NotificationCodec.actionAck(in.seq, id, ok));
    }

    /** v4 msgId JSON from the watch (block / unblock / history). */
    private static void control(PhoneNotificationListener l, String json) {
        try {
            JSONObject o = new JSONObject(json); String id = o.optString("msgId"), pkg = o.optString("package_name", null);
            if (pkg == null) return;
            if (id.equals("mgr_notification_gear_app_block_req")) { setBlocked(appId(pkg), true); if (l != null) editSet(l, ALLOWED, pkg, false); }
            else if (id.equals("mgr_notification_gear_app_unblock_req")) { setBlocked(appId(pkg), false); if (l != null) editSet(l, BLOCKED_PKGS, pkg, false); }
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ helpers
    private static void forget(int s) { String k = seqToKey.remove(s); if (k != null) keyToSeq.remove(k); sentActions.remove(s); }
    private static void cancel(PhoneNotificationListener l, String key) { Integer s = keyToSeq.get(key); if (s != null) forget(s); if (l != null) l.cancelNotification(key); }
    private static StatusBarNotification find(NotificationListenerService l, String key) {
        if (l == null || key == null) return null;
        try { for (StatusBarNotification s : l.getActiveNotifications()) if (key.equals(s.getKey())) return s; } catch (Exception ignored) {}
        return null;
    }
    private static NotificationListenerService.Ranking ranking(NotificationListenerService l, StatusBarNotification sbn) {
        NotificationListenerService.Ranking r = new NotificationListenerService.Ranking();
        try { if (l.getCurrentRanking().getRanking(sbn.getKey(), r)) return r; } catch (Exception ignored) {}
        return null;
    }
    /** bit0 vibrate, bit1 sound, 4 muted (DND / silent channel still alerts as "muted"); low importance = no alert. */
    private static int alertType(Context ctx, Notification n, NotificationListenerService.Ranking rk) {
        NotificationChannel ch = rk != null ? rk.getChannel() : null;
        int imp = ch != null ? ch.getImportance() : NotificationManager.IMPORTANCE_DEFAULT;
        if (imp <= NotificationManager.IMPORTANCE_LOW) return 0;
        if (rk != null && !rk.matchesInterruptionFilter()) return NotificationCodec.ALERT_MUTED;
        int a = 0;
        if (ch != null) { if (ch.shouldVibrate()) a |= NotificationCodec.ALERT_VIBRATE; if (ch.getSound() != null) a |= NotificationCodec.ALERT_SOUND; }
        else a = NotificationCodec.ALERT_VIBRATE | NotificationCodec.ALERT_SOUND;
        return a == 0 ? NotificationCodec.ALERT_MUTED : a;
    }
    static synchronized int appId(String pkg) {
        Integer id = pkgAppId.get(pkg); if (id != null) return id;
        int a = NotificationCodec.appId(pkg);
        while (appIdPkg.containsKey(a) && !pkg.equals(appIdPkg.get(a))) a++;    // collision: +1 (Samsung)
        pkgAppId.put(pkg, a); appIdPkg.put(a, pkg); return a;
    }
    // ---------------------------------------------------------------- per-app choice (NotificationAppsActivity)
    // Three lists: the watch's blocks (appIds, "blocked": from the watch's INIT, which repeats them on
    // every connection, and its block requests), apps turned off on the phone ("blocked_pkgs"), and
    // apps turned back on on the phone although the watch blocks them ("allowed_pkgs": the phone's
    // choice wins over the watch's repeated INIT list until the watch blocks the app again).
    private static final String BLOCKED_PKGS = "blocked_pkgs", ALLOWED = "allowed_pkgs", SEEN_PREFS = "noti_apps";
    private static final long SEEN_REFRESH_MS = 60_000L;                  // "last notification" stays right to the minute

    /** Whether this app's notifications stay on the phone. */
    static boolean isBlocked(Context ctx, String pkg) {
        SharedPreferences p = ctx.getSharedPreferences("noti", Context.MODE_PRIVATE);
        if (p.getStringSet(BLOCKED_PKGS, Collections.emptySet()).contains(pkg)) return true;
        return blockedOnWatch(ctx, pkg) && !p.getStringSet(ALLOWED, Collections.emptySet()).contains(pkg);
    }
    /** The watch has blocked this app (its own list, whatever the phone says). */
    static boolean blockedOnWatch(Context ctx, String pkg) { return blocked(ctx).contains(appId(pkg)); }
    /** The phone's choice for one app: on sends its notifications to the watch, off keeps them on the
     *  phone. Its notifications showing now are sent or cleared on the watch at once. */
    static void setForwarded(Context ctx, String pkg, boolean on) {
        editSet(ctx, BLOCKED_PKGS, pkg, !on);
        editSet(ctx, ALLOWED, pkg, on && blockedOnWatch(ctx, pkg));
        EX.execute(() -> {
            PhoneNotificationListener l = PhoneNotificationListener.instance();
            if (!initDone || l == null) return;                              // the next INIT re-sync applies it
            StatusBarNotification[] all; try { all = l.getActiveNotifications(); } catch (Exception e) { return; }
            for (StatusBarNotification sbn : all) {
                if (!pkg.equals(sbn.getPackageName())) continue;
                try { forward(l, sbn, ranking(l, sbn), true, false); } catch (Exception e) { Log.w(TAG, "app choice: " + e); }
            }
        });
    }
    /** Apps that have posted a notification Watch Bridge could forward, newest first, with when. */
    static LinkedHashMap<String, Long> seenApps(Context ctx) {
        List<Map.Entry<String, ?>> e = new ArrayList<>(ctx.getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE).getAll().entrySet());
        e.sort((a, b) -> Long.compare(b.getValue() instanceof Long ? (Long) b.getValue() : 0L, a.getValue() instanceof Long ? (Long) a.getValue() : 0L));
        LinkedHashMap<String, Long> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> x : e) if (x.getValue() instanceof Long) out.put(x.getKey(), (Long) x.getValue());
        return out;
    }
    private static void noteSeen(Context ctx, String pkg) {
        SharedPreferences p = ctx.getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - p.getLong(pkg, 0) > SEEN_REFRESH_MS) p.edit().putLong(pkg, now).apply();   // not on every update
    }
    private static void editSet(Context ctx, String key, String pkg, boolean add) {
        SharedPreferences p = ctx.getSharedPreferences("noti", Context.MODE_PRIVATE);
        Set<String> s = new HashSet<>(p.getStringSet(key, Collections.emptySet()));
        if (add ? s.add(pkg) : s.remove(pkg)) p.edit().putStringSet(key, s).apply();
    }

    private static Set<Integer> blocked(Context ctx) {
        Set<Integer> out = new HashSet<>();
        for (String s : ctx.getSharedPreferences("noti", Context.MODE_PRIVATE).getStringSet("blocked", Collections.emptySet())) try { out.add(Integer.parseInt(s)); } catch (Exception ignored) {}
        return out;
    }
    private static void setBlocked(int appId, boolean on) {
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        Set<String> s = new HashSet<>(ctx.getSharedPreferences("noti", Context.MODE_PRIVATE).getStringSet("blocked", Collections.emptySet()));
        if (on) s.add(Integer.toString(appId)); else s.remove(Integer.toString(appId));
        ctx.getSharedPreferences("noti", Context.MODE_PRIVATE).edit().putStringSet("blocked", s).apply();
    }
    /** PendingIntent from the background: companion apps may start activities (opt in explicitly, API 34+). */
    private static void sendIntent(PendingIntent pi, Intent fill) throws Exception {
        Context ctx = WatchService.appContext();
        Bundle opts = Build.VERSION.SDK_INT >= 34      // before 14 there is nothing to opt in to
            ? ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() : null;
        pi.send(ctx, 0, fill, null, null, null, opts);
    }
    private static void launchApp(String pkg) {
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) { Log.i(TAG, pkg + " has no screen to open"); return; }
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { Log.w(TAG, "launch " + pkg + ": " + e.getMessage()); }
    }
    private static void send(byte[] p) {
        ServiceChannel ch = WatchService.notificationChannel();
        if (ch == null) { Log.i(TAG, "(no watch connected) " + summary(p)); return; }
        ch.send(p);
    }
    /** What a packet says, without its text (tests, no watch): type, seq, each attribute's id:length. */
    static String summary(byte[] p) {
        NotificationCodec.In in = NotificationCodec.parse(p);
        StringBuilder s = new StringBuilder("v" + in.version + " type " + in.type + " seq " + in.seq);
        if (!in.attrs.isEmpty()) { s.append(" attrs"); for (Map.Entry<Integer, byte[]> e : in.attrs.entrySet()) s.append(' ').append(e.getKey()).append(':').append(e.getValue().length); }
        return s.append(" (").append(p.length).append(" bytes)").toString();
    }
}

package io.github.nicosp.watchbridge.app;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import io.github.nicosp.watchbridge.services.NotificationCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    private static int seq = 0;
    private static final Map<Integer, String> seqToKey = new HashMap<>();
    private static final Map<String, Integer> keyToSeq = new HashMap<>();
    private static final Map<Integer, List<Notification.Action>> sentActions = new HashMap<>();
    private static final Map<String, Integer> pkgAppId = new HashMap<>();
    private static final Map<Integer, String> appIdPkg = new HashMap<>();
    private static long lastForward = 0;
    // per connection
    private static boolean initDone;
    private static final Set<Integer> appDataSent = new HashSet<>();
    private static final Map<String, String> imageUris = new HashMap<>();   // png hash -> uri cached on the watch
    private static int imageCounter = 0;
    private NotificationForwarder() {}

    static void onConnected() { EX.execute(() -> { initDone = false; appDataSent.clear(); imageUris.clear(); }); }
    static void onDisconnected() { EX.execute(() -> initDone = false); }

    // ------------------------------------------------------------------ phone -> watch
    static void posted(NotificationListenerService l, StatusBarNotification sbn, NotificationListenerService.Ranking rk) {
        EX.execute(() -> {
            if (!initDone) return;                                       // the INIT re-sync will include it
            try { forward(l, sbn, rk, false, false); } catch (Exception e) { Log.w(TAG, "forward " + sbn.getKey() + ": " + e); }
        });
    }
    static void removed(StatusBarNotification sbn) {
        EX.execute(() -> {
            Integer s = keyToSeq.remove(sbn.getKey());
            if (s == null) return;
            seqToKey.remove(s); sentActions.remove(s);
            if (initDone) send(NotificationCodec.read(s, sbn.getKey()));   // Samsung: READ, not REMOVED
        });
    }

    /** Samsung's NotificationListener filter (PackageUtil / NotificationListener:244-271), minus the per-app list. */
    private static boolean shouldForward(Context ctx, StatusBarNotification sbn) {
        if (ctx.getPackageName().equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification(); if (n == null) return false;
        String tpl = n.extras == null ? null : n.extras.getString(Notification.EXTRA_TEMPLATE);
        if (tpl != null && tpl.contains("MediaStyle")) return false;             // music: the music service shows it
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0 || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
        if (ongoing && !isVoipIncoming(ctx, sbn)) return false;
        if (blocked(ctx).contains(appId(sbn.getPackageName()))) return false;
        return true;
    }
    /** An incoming call from an app other than the phone dialer (the call service handles carrier calls). */
    private static boolean isVoipIncoming(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (!Notification.CATEGORY_CALL.equals(n.category)) return false;
        String tpl = n.extras.getString(Notification.EXTRA_TEMPLATE);
        if (tpl == null || !tpl.contains("CallStyle") || n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0) != 1) return false;   // 1 = incoming
        try { android.telecom.TelecomManager tm = ctx.getSystemService(android.telecom.TelecomManager.class);
              return tm == null || !sbn.getPackageName().equals(tm.getDefaultDialerPackage()); }
        catch (Exception e) { return true; }
    }

    private static void forward(NotificationListenerService l, StatusBarNotification sbn, NotificationListenerService.Ranking rk, boolean resync, boolean full) {
        Context ctx = l.getApplicationContext();
        if (!Features.enabled(ctx, WatchRouter.P_NOTIFICATION) || !shouldForward(ctx, sbn)) {
            Integer was = keyToSeq.remove(sbn.getKey());                         // an update we no longer forward: clear the old card
            if (was != null) { seqToKey.remove(was); sentActions.remove(was); send(NotificationCodec.read(was, sbn.getKey())); }
            return;
        }
        Notification n = sbn.getNotification(); Bundle x = n.extras == null ? new Bundle() : n.extras;
        String key = sbn.getKey(), pkg = sbn.getPackageName();
        boolean update = keyToSeq.containsKey(key);
        Integer old = keyToSeq.get(key);                                      // swapped only once the new packet exists

        NotificationCodec.Noti m = new NotificationCodec.Noti();
        do seq = NotificationCodec.nextSeq(seq); while (seqToKey.containsKey(seq));   // never reuse a live seq after wrapping
        m.seq = seq; m.appId = appId(pkg);
        m.pkg = pkg; m.key = key; m.id = sbn.getId(); m.when = n.when != 0 ? n.when : sbn.getPostTime();
        m.hasContentIntent = n.contentIntent != null;
        if (full) appDataSent.remove(m.appId);
        android.content.pm.ApplicationInfo ai = x.getParcelable("android.appInfo", android.content.pm.ApplicationInfo.class);   // Notification.EXTRA_BUILDER_APPLICATION_INFO
        if (!appDataSent.contains(m.appId)) { m.includeAppData = true; m.appName = appName(ctx, pkg, ai); m.thumbnail = png(appIcon(ctx, pkg, ai), 144, 144); appDataSent.add(m.appId); }

        // alert / popup (IsPopUp = alertType > 0; re-sync: no popup, no alert)
        int alert = resync ? 0 : alertType(ctx, n, rk);
        if (update && (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0) alert = 0;   // an update that shouldn't re-alert
        boolean summary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;          // Android's group alert rules (our choice)
        if (n.getGroup() != null && (summary ? n.getGroupAlertBehavior() == Notification.GROUP_ALERT_CHILDREN
                                             : n.getGroupAlertBehavior() == Notification.GROUP_ALERT_SUMMARY)) alert = 0;
        m.alertType = alert; m.popup = alert > 0;

        m.title = text(n.tickerText); m.body = "";                       // RemoteViews line1/line2: empty on modern Android
        if (Compat.notiFillTitleBody(ctx)) { m.title = text(x.getCharSequence(Notification.EXTRA_TITLE)); m.body = text(x.getCharSequence(Notification.EXTRA_TEXT)); }
        if (m.title == null) m.title = ""; if (m.body == null) m.body = "";
        m.contentTitle = text(x.getCharSequence(Notification.EXTRA_TITLE));
        m.contentText = text(x.getCharSequence(Notification.EXTRA_TEXT));
        CharSequence[] lines = x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        m.addLine = textLines(lines, m.contentText);
        m.summary = text(x.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        m.bigText = text(x.getCharSequence(Notification.EXTRA_BIG_TEXT));
        m.bigTitle = text(x.getCharSequence(Notification.EXTRA_TITLE_BIG));
        m.infoText = text(x.getCharSequence(Notification.EXTRA_INFO_TEXT));
        m.subText = text(x.getCharSequence(Notification.EXTRA_SUB_TEXT));
        m.groupKey = n.getGroup(); m.flags = n.flags; m.color = n.color;
        m.priority = n.priority; m.visibility = n.visibility;
        String tpl = x.getString(Notification.EXTRA_TEMPLATE);
        if (tpl != null && tpl.contains("$")) m.style = tpl.substring(tpl.lastIndexOf('$') + 1);
        m.category = n.category;
        if (Notification.CATEGORY_CALL.equals(m.category) && !isVoipIncoming(ctx, sbn)) m.category = "call_warning";

        // icons and pictures (cached on the watch by URI)
        Context pc = packageContext(ctx, pkg, ai);
        if (n.getSmallIcon() != null) m.smallIcon = image(capSize(drawableBitmap(n.getSmallIcon().loadDrawable(pc), 0), 192), full);
        Icon li = n.getLargeIcon();
        if (li != null) m.largeIcon = image(scaleWidth(drawableBitmap(li.loadDrawable(pc), 0), 360), full);
        Bitmap pic = x.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
        if (pic == null) { Icon pi = x.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class); if (pi != null) pic = drawableBitmap(pi.loadDrawable(pc), 0); }
        if (pic != null) m.bigPicture = png(scaleWidth(pic, 360));
        Icon bli = x.getParcelable(Notification.EXTRA_LARGE_ICON_BIG, Icon.class);
        if (bli != null) m.bigLargeIcon = image(scaleWidth(drawableBitmap(bli.loadDrawable(pc), 0), 360), full);

        // actions (max 3, duplicate titles skipped, ids 0..2)
        List<Notification.Action> acts = new ArrayList<>(); Set<String> titles = new HashSet<>();
        if (n.actions != null) for (Notification.Action a : n.actions) {
            if (acts.size() == 3) break;
            String t = plain(a.title); if (t == null || !titles.add(t)) continue;
            acts.add(a);
            NotificationCodec.Action w = new NotificationCodec.Action(t);
            RemoteInput[] ri = a.getRemoteInputs();
            if (ri != null) for (RemoteInput r : ri) {
                w.remoteKey = r.getResultKey(); w.remoteLabel = plain(r.getLabel()); w.allowFreeInput = r.getAllowFreeFormInput();
                if (r.getChoices() != null) for (CharSequence c : r.getChoices()) if (c != null) w.choices.add(plain(c));
                break;
            }
            m.actions.add(w);
        }
        m.messagingStyle = messagingStyle(x);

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
                if (launch != null && !launch.isEmpty()) launchApp(launch);
                else if (sbn != null && sbn.getNotification().contentIntent != null) sendIntent(sbn.getNotification().contentIntent, null);
                else if (appIdPkg.containsKey(in.appId)) launchApp(appIdPkg.get(in.appId));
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
                send(NotificationCodec.blockAck(in.seq, in.appId));
                Log.i(TAG, "watch blocked app " + appIdPkg.getOrDefault(in.appId, "#" + in.appId)); return;
            }
            case NotificationCodec.T_SYNC_REQ: return;                         // mute-pending: nothing held back here
            default: Log.i(TAG, "watch notification type " + in.type + " ignored");
        }
    }

    private static void onInit(PhoneNotificationListener l, NotificationCodec.Init init) {
        Log.i(TAG, "watch INIT: features " + init.features + ", " + init.unread.size() + " unread, " + init.blockedAppIds.size() + " blocked");
        io.github.nicosp.watchbridge.services.HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null && NotificationCodec.isGearSModel(hm.watchModel)) {     // Gear S plugin: the create time, once per watch
            android.content.SharedPreferences sp = l.getSharedPreferences("noti_state", Context.MODE_PRIVATE);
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
            org.json.JSONObject o = new org.json.JSONObject(json); String id = o.optString("msgId"), pkg = o.optString("package_name", null);
            if (pkg == null) return;
            if (id.equals("mgr_notification_gear_app_block_req")) setBlocked(appId(pkg), true);
            else if (id.equals("mgr_notification_gear_app_unblock_req")) setBlocked(appId(pkg), false);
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
    static int appId(String pkg) {
        Integer id = pkgAppId.get(pkg); if (id != null) return id;
        int a = NotificationCodec.appId(pkg);
        while (appIdPkg.containsKey(a) && !pkg.equals(appIdPkg.get(a))) a++;    // collision: +1 (Samsung)
        pkgAppId.put(pkg, a); appIdPkg.put(a, pkg); return a;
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
    /** CommonUtil text conversion: exact SpannableString -> marker + HTML; else toString; cap 2048. */
    /** CommonUtil.makeHtmlString(obj, true): SpannableString -> cut to 2047 chars, Html.toHtml, marker unless empty; else toString, cap. */
    static String text(CharSequence c) {
        if (c == null) return null;
        if (c.getClass().getSimpleName().equals("SpannableString")) {
            android.text.SpannableString sp = new android.text.SpannableString(c.length() > NotificationCodec.TEXT_CAP ? c.subSequence(0, NotificationCodec.TEXT_CAP - 1) : c);
            String html = android.text.Html.toHtml(sp, android.text.Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE);
            return sp.length() > 0 ? "<*#samsung.v1.span#>" + html : html;
        }
        return NotificationCodec.cap(c.toString());
    }
    /** Plain toString (Samsung: action titles, choices, labels, MessagingStyle text). */
    static String plain(CharSequence c) { return c == null ? null : NotificationCodec.cap(c.toString()); }
    /** NotificationUnitBuilder case 3 (EXTRA_TEXT_LINES): spans -> HTML per line, <span> stripped, marker on line 0 only, no separator;
     *  plain -> each line + "\n", cap 2047, dropped if equal to the content text. */
    static String textLines(CharSequence[] lines, String contentText) {
        if (lines == null || lines.length == 0) return null;
        StringBuilder b = new StringBuilder();
        if (lines[0] != null && lines[0].getClass().getSimpleName().equals("SpannableString")) {
            for (int i = 0; i < lines.length; i++) {
                CharSequence l = lines[i]; if (l == null) continue;
                String h;
                if (l.getClass().getSimpleName().equals("SpannableString")) {
                    android.text.SpannableString sp = new android.text.SpannableString(l.length() > NotificationCodec.TEXT_CAP ? l.subSequence(0, NotificationCodec.TEXT_CAP - 1) : l);
                    h = android.text.Html.toHtml(sp).replaceAll("(?i)<span[^>]*>", "").replaceAll("(?i)</span>", "");
                    if (i == 0) h = "<*#samsung.v1.span#>" + h;
                } else h = l.length() > NotificationCodec.TEXT_CAP ? l.toString().substring(0, NotificationCodec.TEXT_CAP - 1) : l.toString();
                b.append(h);
            }
            return b.toString();
        }
        for (CharSequence l : lines) b.append(l).append('\n');
        String str = b.length() > NotificationCodec.TEXT_CAP ? b.substring(0, NotificationCodec.TEXT_CAP - 1) : b.toString();
        return contentText != null && str.length() > 0 && contentText.equals(str.substring(0, str.length() - 1)) ? null : str;
    }
    private static String messagingStyle(Bundle x) {
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs == null || msgs.length == 0) return null;
        List<Object[]> out = new ArrayList<>();
        for (Parcelable p : msgs) {
            if (!(p instanceof Bundle)) continue; Bundle b = (Bundle) p;
            android.app.Person person = b.getParcelable("sender_person", android.app.Person.class);
            CharSequence sender = person != null ? person.getName() : b.getCharSequence("sender");
            out.add(new Object[]{ sender == null ? null : plain(sender), b.getLong("time"), plain(b.getCharSequence("text")) });
        }
        android.app.Person me = x.getParcelable(Notification.EXTRA_MESSAGING_PERSON, android.app.Person.class);
        CharSequence self = me != null ? me.getName() : x.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME);
        return NotificationCodec.messagingStyleJson(self == null ? null : self.toString(), text(x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)), out);
    }

    private static NotificationCodec.Image image(Bitmap b, boolean forceBytes) {
        byte[] p = png(b); if (p == null) return null;
        String h = Integer.toHexString(Arrays.hashCode(p)) + ":" + p.length;
        String uri = imageUris.get(h);
        if (uri != null && !forceBytes) return new NotificationCodec.Image(uri, null);   // the watch has it
        if (uri == null) { uri = NotificationCodec.URI_PREFIX + (++imageCounter); imageUris.put(h, uri); }
        return new NotificationCodec.Image(uri, p);
    }
    private static Context packageContext(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        try { return ctx.createPackageContext(pkg, 0); } catch (Exception e) { return ctx; }   // Icon.loadDrawable resolves other apps itself
    }
    private static String appName(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        if (ai != null) try { return ctx.getPackageManager().getApplicationLabel(ai).toString(); } catch (Exception ignored) {}
        return appName(ctx, pkg);
    }
    private static Bitmap appIcon(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        if (ai != null) try { return drawableBitmap(ctx.getPackageManager().getApplicationIcon(ai), 144); } catch (Exception ignored) {}
        return appIcon(ctx, pkg);
    }
    private static Bitmap capSize(Bitmap b, int max) {
        if (b == null || Math.max(b.getWidth(), b.getHeight()) <= max) return b;
        float k = (float) max / Math.max(b.getWidth(), b.getHeight());
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true);
    }
    private static String appName(Context ctx, String pkg) {
        try { return ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(pkg, 0)).toString(); } catch (Exception e) { return pkg; }
    }
    private static Bitmap appIcon(Context ctx, String pkg) { try { return drawableBitmap(ctx.getPackageManager().getApplicationIcon(pkg), 144); } catch (Exception e) { return null; } }
    private static Bitmap drawableBitmap(Drawable d, int size) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable && size == 0 && ((BitmapDrawable) d).getBitmap() != null) return ((BitmapDrawable) d).getBitmap();
        int w = size > 0 ? size : Math.max(1, Math.min(d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : 96, 512));
        int h = size > 0 ? size : Math.max(1, Math.min(d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : 96, 512));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b);
        d.setBounds(0, 0, w, h); d.draw(c); return b;
    }
    private static Bitmap scaleWidth(Bitmap b, int max) {
        if (b == null || b.getWidth() <= max) return b;
        return Bitmap.createScaledBitmap(b, max, Math.max(1, b.getHeight() * max / b.getWidth()), true);
    }
    private static byte[] png(Bitmap b, int w, int h) { return b == null ? null : png(b.getWidth() == w && b.getHeight() == h ? b : Bitmap.createScaledBitmap(b, w, h, true)); }
    private static byte[] png(Bitmap b) {
        if (b == null) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o); return o.toByteArray();
    }
    /** PendingIntent from the background: companion apps may start activities (opt in explicitly, API 34+). */
    private static void sendIntent(PendingIntent pi, Intent fill) throws Exception {
        Context ctx = WatchService.appContext();
        Bundle opts = android.os.Build.VERSION.SDK_INT >= 34      // before 14 there is nothing to opt in to
            ? ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() : null;
        pi.send(ctx, 0, fill, null, null, null, opts);
    }
    private static void launchApp(String pkg) {
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { Log.w(TAG, "launch " + pkg + ": " + e.getMessage()); }
    }
    private static void send(byte[] p) {
        ServiceChannel ch = WatchService.notificationChannel();
        if (ch == null) { Log.i(TAG, "(no watch connected) " + DebugInject.hexOf(p, 48)); return; }
        ch.send(p);
    }
}

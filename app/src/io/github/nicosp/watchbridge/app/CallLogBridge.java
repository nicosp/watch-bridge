package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.CallLog;
import android.telephony.PhoneNumberUtils;
import android.util.Log;

import io.github.nicosp.watchbridge.services.ContactsCodec;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONObject;

/**
 * Call history for the watch (part of /system/b2contacts), as SAContactB2LogsModelLoader on a
 * non-Samsung phone: CallLog.Calls newest first, up to callMaxCount; deltas = rows newer than the
 * last sync (insert / update), else id set difference (delete) and cached-name changes (update).
 * Needs READ_CALL_LOG: granted by the companion "watch" role, or with an adb install.
 */
final class CallLogBridge {
    private static final String TAG = "CallLogBridge";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "calllog"));
    private static volatile int maxCount = 500; private static volatile boolean synced;
    private static ContentObserver observer; private static Handler h;
    private CallLogBridge() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("calllog", Context.MODE_PRIVATE); }
    static void setMaxCount(int n) { if (n > 0) maxCount = n; }
    static boolean enabled(Context c) { return prefs(c).getBoolean("sync_log_enabled", true); }
    static void setEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("sync_log_enabled", on).apply(); }
    private static boolean allowed(Context c) {
        if (!Features.enabled(c, WatchRouter.P_CONTACTS) || !enabled(c)) return false;
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "READ_CALL_LOG not granted (associate the watch as a companion device, or install with adb)"); return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ reading
    private static List<ContactsCodec.LogRow> query(Context c, String sel, String[] args) {
        List<ContactsCodec.LogRow> out = new ArrayList<>();
        String[] proj = { CallLog.Calls._ID, CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME,
                          CallLog.Calls.DURATION, CallLog.Calls.NUMBER_PRESENTATION, CallLog.Calls.NEW };
        try (Cursor cu = c.getContentResolver().query(CallLog.Calls.CONTENT_URI, proj, sel, args, CallLog.Calls.DATE + " DESC")) {
            while (cu != null && cu.moveToNext() && out.size() < maxCount) {
                ContactsCodec.LogRow r = new ContactsCodec.LogRow();
                r.id = cu.getLong(0); r.date = cu.getLong(1); r.type = cu.getInt(2); r.number = cu.getString(3); r.name = cu.getString(4);
                r.duration = cu.getLong(5); r.presentation = cu.getInt(6); r.isNew = cu.getInt(7);
                r.emergency = r.number != null && PhoneNumberUtils.isEmergencyNumber(r.number);
                out.add(r);
            }
        } catch (SecurityException e) { Log.w(TAG, "call log: " + e.getMessage()); }
        return out;
    }
    /** id -> cached name the watch has. */
    private static Map<Long, String> sent(Context c) {
        Map<Long, String> m = new HashMap<>();
        try { JSONObject o = new JSONObject(prefs(c).getString("map", "{}"));
              for (Iterator<String> it = o.keys(); it.hasNext(); ) { String k = it.next(); m.put(Long.parseLong(k), o.getString(k)); } }
        catch (Exception ignored) {}
        return m;
    }
    private static void save(Context c, Map<Long, String> m, long lastTs) {
        JSONObject o = new JSONObject();
        try { for (Map.Entry<Long, String> e : m.entrySet()) o.put(Long.toString(e.getKey()), e.getValue()); } catch (Exception ignored) {}
        prefs(c).edit().putString("map", o.toString()).putLong("last_ts", lastTs).apply();
    }

    // ------------------------------------------------------------------ to the watch
    static void initialSync(Context c) {
        WORK.execute(() -> {
            if (!allowed(c)) { try { ContactsBridge.sendFile(c, "SALogsJSONFile", ContactsCodec.logsFile(new ArrayList<>(), null, null, 0)); } catch (Exception ignored) {} return; }
            List<ContactsCodec.LogRow> all = query(c, null, null);
            Map<Long, String> m = new HashMap<>(); for (ContactsCodec.LogRow r : all) m.put(r.id, r.name == null ? "" : r.name);
            save(c, m, all.isEmpty() ? 0 : all.get(0).date);                    // committed when queued (as Samsung)
            try { ContactsBridge.sendFile(c, "SALogsJSONFile", ContactsCodec.logsFile(all, null, null, all.size())); Log.i(TAG, "initial call-log sync: " + all.size() + " rows"); synced = true; }
            catch (Exception e) { Log.w(TAG, "initial: " + e); }
            startObserver(c);
        });
    }
    /** SAContactB2LogsModelLoader.fetchData(false). */
    static void delta(Context c) {
        WORK.execute(() -> {
            if (!allowed(c) || !prefs(c).contains("map") || WatchService.connectedAddress() == null) return;   // persisted state, survives reconnects
            SharedPreferences p = prefs(c); long lastTs = p.getLong("last_ts", 0);
            Map<Long, String> m = sent(c);
            List<ContactsCodec.LogRow> newer = query(c, CallLog.Calls.DATE + " > ?", new String[]{ Long.toString(lastTs) });
            List<ContactsCodec.LogRow> ins = new ArrayList<>(), upd = new ArrayList<>(); List<Long> del = new ArrayList<>();
            if (!newer.isEmpty()) {
                lastTs = newer.get(0).date;
                for (ContactsCodec.LogRow r : newer) { (m.containsKey(r.id) ? upd : ins).add(r); m.put(r.id, r.name == null ? "" : r.name); }
            } else {
                List<ContactsCodec.LogRow> all = query(c, null, null); Map<Long, ContactsCodec.LogRow> byId = new HashMap<>();
                for (ContactsCodec.LogRow r : all) byId.put(r.id, r);
                for (ContactsCodec.LogRow r : all) if (!m.containsKey(r.id)) { ins.add(r); m.put(r.id, r.name == null ? "" : r.name); }   // late-logged calls (start before last_ts)
                for (Iterator<Map.Entry<Long, String>> it = m.entrySet().iterator(); it.hasNext(); ) {
                    Map.Entry<Long, String> e = it.next(); ContactsCodec.LogRow r = byId.get(e.getKey());
                    if (r == null) { del.add(e.getKey()); it.remove(); continue; }
                    if (ins.contains(r)) continue;
                    else { String n = r.name == null ? "" : r.name; if (!n.equals(e.getValue())) { upd.add(r); e.setValue(n); } }
                }
            }
            if (ins.isEmpty() && upd.isEmpty() && del.isEmpty()) return;
            save(c, m, lastTs);
            try { ContactsBridge.sendFile(c, "SALogsJSONFile", ContactsCodec.logsFile(ins.isEmpty() ? null : ins, upd, del, ins.size() + upd.size()));
                  Log.i(TAG, "call-log delta: +" + ins.size() + " ~" + upd.size() + " -" + del.size()); }
            catch (Exception e) { Log.w(TAG, "delta: " + e); }
        });
    }
    static List<Long> allIds(Context c) {
        List<Long> ids = new ArrayList<>(); if (!allowed(c)) return ids;
        for (ContactsCodec.LogRow r : query(c, null, null)) ids.add(r.id);
        return ids;
    }
    static void records(Context c, List<Long> ids) {
        WORK.execute(() -> {
            if (!allowed(c) || ids.isEmpty()) return;
            StringBuilder in = new StringBuilder(); for (long id : ids) { if (in.length() > 0) in.append(','); in.append(id); }
            List<ContactsCodec.LogRow> rows = query(c, CallLog.Calls._ID + " IN (" + in + ")", null);
            try { ContactsBridge.sendFile(c, "SALogsJSONFile", ContactsCodec.logsRequestFile(rows)); } catch (Exception e) { Log.w(TAG, "records: " + e); }
        });
    }
    private static synchronized void startObserver(Context c) {
        if (observer != null) return;
        if (h == null) { HandlerThread t = new HandlerThread("calllog-obs"); t.start(); h = new Handler(t.getLooper()); }
        Runnable run = () -> delta(c);
        observer = new ContentObserver(h) { @Override public void onChange(boolean self) { h.removeCallbacks(run); h.postDelayed(run, 2000); } };
        try { c.getContentResolver().registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer); }
        catch (SecurityException e) { Log.w(TAG, "observer: " + e.getMessage()); observer = null; }   // retried next time: permission may come later
    }
    static void disconnected() { synced = false; }

    // ------------------------------------------------------------------ from the watch
    /** SALogsJSONFileUpload*.dat (plain JSON): delete by _id, insert rows; updates dropped (non-Samsung, as Samsung). */
    static void upload(Context c, File f) {
        try {
            Map<String, List<Map<String, String>>> up = ContactsCodec.parseLogUpload(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            if (c.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) { Log.w(TAG, "WRITE_CALL_LOG not granted: watch changes ignored"); return; }
            int d = 0, i = 0;
            for (Map<String, String> r : up.getOrDefault("delete", Collections.emptyList()))
                d += c.getContentResolver().delete(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID + "=?", new String[]{ r.get("_id") });
            for (Map<String, String> r : up.getOrDefault("insert", Collections.emptyList())) {
                if ("9".equals(r.get("type"))) continue;                                   // Samsung ignores type 9
                ContentValues v = new ContentValues();
                v.put(CallLog.Calls.DATE, parse(r.get("date"))); v.put(CallLog.Calls.TYPE, (int) parse(r.get("type")));
                v.put(CallLog.Calls.NUMBER, r.get("number")); v.put(CallLog.Calls.DURATION, parse(r.get("duration")));
                if (r.containsKey("presentation")) v.put(CallLog.Calls.NUMBER_PRESENTATION, (int) parse(r.get("presentation")));
                v.put(CallLog.Calls.NEW, 0);
                if (c.getContentResolver().insert(CallLog.Calls.CONTENT_URI, v) != null) i++;
            }
            Log.i(TAG, "watch call-log upload: " + d + " deleted, " + i + " inserted" + (up.containsKey("update") ? ", updates ignored" : ""));
        } catch (Exception e) { Log.w(TAG, "upload: " + e); }
        finally { f.delete(); }
    }
    private static long parse(String s) { try { return Long.parseLong(s); } catch (Exception e) { return 0; } }

    /** Where SaftHub puts files the watch sends on the contacts service. */
    static void registerSink(Context ctx) {
        SaftHub.sinks.put(WatchRouter.P_CONTACTS, new SaftHub.Sink() {
            public File target(Saft.Setup s) { return new File(new File(ctx.getExternalFilesDir(null), "receive"), "SALogsJSONFileUpload" + System.currentTimeMillis() + ".dat"); }
            public void received(Saft.Setup s, File f, boolean ok, int reason) { if (ok) upload(ctx, f); else f.delete(); }
        });
    }
}

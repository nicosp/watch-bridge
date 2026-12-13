package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.MessagesCodec;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Watch Messages app → SMS on the phone (SASmsSingleRecipientSender / SASmsReceiverService). */
final class SmsBridge {
    private static final String TAG = "SmsBridge", ACTION_SENT = "io.github.nicosp.watchbridge.SMS_SENT";
    private static final long RETRY_MS = 40_000; private static final int RETRIES = 3;   // ACKNOLEDGEMENT_WAIT_TIME, RETRY_SENDING_CHANCES
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Map<Long, byte[]> awaitingAck = new ConcurrentHashMap<>();          // our sendId -> status message
    private static final Map<Integer, MessagesCodec.Send> failed = new ConcurrentHashMap<>();  // watch msgid -> for send_retry_message
    static final Set<String> features = ConcurrentHashMap.newKeySet();
    private SmsBridge() {}

    static void send(Context ctx, MessagesCodec.Send m) {
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "watch wants to send an SMS but SEND_SMS is not granted"); status(ctx, m, m.recipients.isEmpty() ? "" : m.recipients.get(0), MessagesCodec.ST_FAILED); return;
        }
        SmsManager sm = ctx.getSystemService(SmsManager.class);
        if (sm == null) { status(ctx, m, "", MessagesCodec.ST_FAILED); return; }
        for (String to : m.recipients) {                                  // non-Samsung: one SMS per recipient
            ArrayList<String> parts = sm.divideMessage(m.body);
            ArrayList<PendingIntent> sent = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                Intent it = new Intent(ACTION_SENT).setClass(ctx, SentReceiver.class)
                    .putExtra("msgid", m.msgid).putExtra("sendId", m.sendId).putExtra("to", to).putExtra("body", m.body)
                    .putExtra("last", i == parts.size() - 1).setData(Uri.parse("wb-sms://" + m.sendId + "/" + to.hashCode() + "/" + i));
                sent.add(PendingIntent.getBroadcast(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
            }
            try { sm.sendMultipartTextMessage(to, null, parts, sent, null); Log.i(TAG, "sending SMS from the watch to " + to + " (" + parts.size() + " part(s))"); }   // no delivery reports, as Samsung
            catch (Exception e) { Log.w(TAG, "send: " + e); status(ctx, m, to, MessagesCodec.ST_FAILED); }
        }
    }
    /** A plain SMS with no status back to the watch (Gear S "reject with message", as SACallSmsManager.sendSms). */
    static void sendPlain(Context ctx, String to, String text) {
        if (to == null || to.isEmpty() || text == null || text.isEmpty()) return;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "watch wants to reject a call with a text but SEND_SMS is not granted"); return;
        }
        SmsManager sm = ctx.getSystemService(SmsManager.class);
        if (sm == null) return;
        try { sm.sendMultipartTextMessage(to, null, sm.divideMessage(text), null, null); Log.i(TAG, "call rejected with a text from the watch"); }
        catch (Exception e) { Log.w(TAG, "reject-with-text SMS: " + e); }
    }
    static void retry(Context ctx, int msgid) {
        MessagesCodec.Send m = failed.remove(msgid);
        if (m != null) send(ctx, m); else Log.i(TAG, "send_retry_message for unknown id " + msgid);
    }

    /** Sent callback: map the radio result to Samsung's status codes; resend every 40 s x3 until acked. */
    public static final class SentReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent i) {
            if (!i.getBooleanExtra("last", true)) return;
            int rc = getResultCode();
            int st = rc == Activity.RESULT_OK ? MessagesCodec.ST_SENT
                   : rc == SmsManager.RESULT_ERROR_RADIO_OFF ? MessagesCodec.ST_RADIO_OFF
                   : rc == SmsManager.RESULT_ERROR_NO_SERVICE ? MessagesCodec.ST_NO_SERVICE
                   : rc == 6 ? MessagesCodec.ST_FDN : MessagesCodec.ST_FAILED;   // 6 = RESULT_ERROR_FDN_CHECK_FAILURE
            MessagesCodec.Send m = new MessagesCodec.Send();
            m.msgid = i.getIntExtra("msgid", 0); m.sendId = i.getLongExtra("sendId", 0); m.body = i.getStringExtra("body");
            m.recipients.add(i.getStringExtra("to"));
            Log.i(TAG, "SMS to " + m.recipients.get(0) + ": radio result " + rc + " -> status " + st);
            status(ctx.getApplicationContext(), m, m.recipients.get(0), st);
        }
    }

    private static void status(Context ctx, MessagesCodec.Send m, String to, int st) {
        if (st != MessagesCodec.ST_SENT) {                                   // retry only the recipients that failed
            MessagesCodec.Send f = failed.computeIfAbsent(m.msgid, k -> { MessagesCodec.Send n = new MessagesCodec.Send(); n.msgid = m.msgid; n.sendId = m.sendId; n.body = m.body; n.threadId = m.threadId; n.simId = m.simId; return n; });
            synchronized (f) { if (to != null && !to.isEmpty() && !f.recipients.contains(to)) f.recipients.add(to); }
        }
        long sendId = System.nanoTime();
        // itemId: the sent text's row in the phone's SMS store, as Samsung. Looking it up needs READ_SMS,
        // granted only with "Message history on the watch" (SmsHistory, which also sends that row: the
        // watch matches the two by it); without it -1, which Samsung also sends when unknown.
        byte[] msg = MessagesCodec.status(m.msgid, sendId, st, m.body, st == MessagesCodec.ST_SENT ? sentRowId(ctx, to, m.body) : -1, System.currentTimeMillis());
        awaitingAck.put(sendId, msg); push(msg);
        HostManagerSession hm = WatchService.hostManagerSession();
        if (!MessagesCodec.retrySupported(hm == null || hm.watchStatusXml == null ? null : hm.appFeatures)) { awaitingAck.remove(sendId); return; }   // older watch: once
        for (int k = 1; k <= RETRIES; k++) H.postDelayed(() -> { byte[] p = awaitingAck.get(sendId); if (p != null) push(p); }, RETRY_MS * k);
        H.postDelayed(() -> awaitingAck.remove(sendId), RETRY_MS * (RETRIES + 1));
    }
    static void acked(long sendId) { awaitingAck.remove(sendId); }

    /** The platform stores SMS sent by a non-default app in sent; Samsung reports that row's _id. */
    private static long sentRowId(Context ctx, String to, String body) {
        if (!SmsHistory.on(ctx)) return -1;
        try (Cursor c = ctx.getContentResolver().query(Telephony.Sms.Sent.CONTENT_URI, new String[]{ Telephony.Sms._ID },
                Telephony.Sms.ADDRESS + "=? AND " + Telephony.Sms.BODY + "=?", new String[]{ to, body }, Telephony.Sms.DATE + " DESC LIMIT 1")) {
            return c != null && c.moveToFirst() ? c.getLong(0) : -1;
        } catch (Exception e) { return -1; }
    }

    private static void push(byte[] m) {
        ServiceChannel ch = WatchService.messagesChannel();
        if (ch == null) { Log.i(TAG, "(no watch connected) status not delivered (" + m.length + " bytes)"); return; }
        ch.send(m);
    }

    static void showOnPhone(Context ctx, String number) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("sms:" + (number == null ? "" : Uri.encode(number)))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(i); } catch (Exception e) { Log.w(TAG, "show on phone: " + e.getMessage()); }
    }
    /** First-attach time per watch (Samsung: lower bound of what it syncs). */
    static long initialSyncTime(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences("messages", Context.MODE_PRIVATE);
        long t = p.getLong("first_attach", 0);
        if (t == 0) { t = System.currentTimeMillis(); p.edit().putLong("first_attach", t).apply(); }
        return t;
    }
}

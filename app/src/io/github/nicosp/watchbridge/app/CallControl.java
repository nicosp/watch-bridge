package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.SaCallCodec;

/** Watch call controls -> TelecomManager, as the plugin's SACallJSONForNoModem. Needs ANSWER_PHONE_CALLS (+ CALL_PHONE to dial). */
final class CallControl {
    private static final String TAG = "CallControl";
    private CallControl() {}

    static void answer(Context ctx, boolean asVoice) {
        try {
            TelecomManager tm = ctx.getSystemService(TelecomManager.class);
            if (asVoice) tm.acceptRingingCall(0 /* VideoProfile.STATE_AUDIO_ONLY */); else tm.acceptRingingCall();
            Log.i(TAG, "answered from watch" + (asVoice ? " (voice only)" : ""));
        } catch (SecurityException e) { Log.w(TAG, "answering needs the 'Phone calls' permission: " + e.getMessage()); }
    }

    /** Reject a ringing call or end the active one (the watch uses one message for both). */
    @SuppressWarnings("deprecation")
    static void end(Context ctx) {
        try { boolean ok = ctx.getSystemService(TelecomManager.class).endCall(); Log.i(TAG, "reject/end from watch: " + ok); }
        catch (SecurityException e) { Log.w(TAG, "ending calls needs the 'Phone calls' permission: " + e.getMessage()); }
    }

    /** As the Watch3 plugin's sendIsEmergency: the SIM's and network's emergency numbers. */
    static boolean isEmergencyNumber(Context ctx, String number) {
        if (number == null || number.trim().isEmpty()) return false;
        try { return ctx.getSystemService(TelephonyManager.class).isEmergencyNumber(number.trim()); }
        catch (Exception e) { return PhoneNumberUtils.isEmergencyNumber(number.trim()); }   // no telephony service: the platform's list
    }

    static void dial(Context ctx, String number) {
        if (number == null || number.trim().isEmpty()) return;
        Intent i = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number.trim()))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // Android lets only the dialer place an emergency call: for one it opens the phone's dialer instead
        if (isEmergencyNumber(ctx, number)) Log.w(TAG, "the watch dialled an emergency number: Android shows it in the phone's dialer to call from there");
        try { ctx.startActivity(i); Log.i(TAG, "dialling from watch"); }
        catch (Exception e) { Log.w(TAG, "dial from watch: " + e.getMessage()); }
    }

    static void general(Context ctx, String cmd, String extra) {
        TelecomManager tm = ctx.getSystemService(TelecomManager.class);
        try {
            if (SaCallCodec.GC_SILENCE_RINGER.equals(cmd)) { tm.silenceRinger(); Log.i(TAG, "ringer silenced from watch"); }
            else if (SaCallCodec.GC_CLEAR_MISSED.equals(cmd)) tm.cancelMissedCallsNotification();
            else if (!SaCallCodec.GC_REQ_EMERGENCY_MODE_NUMBER.equals(cmd))   // Samsung's Emergency mode number: the Watch3 plugin ignores it
                Log.i(TAG, "call general command not handled yet: " + cmd);
        } catch (SecurityException e) { Log.w(TAG, cmd + ": " + e.getMessage()); }
    }

    /** The contact's display name for a phone number (READ_CONTACTS), or null. */
    static String contactName(Context ctx, String number) {
        if (number == null || number.isEmpty()
            || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor c = ctx.getContentResolver().query(u, new String[]{ ContactsContract.PhoneLookup.DISPLAY_NAME }, null, null, null)) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        } catch (Exception e) { Log.w(TAG, "contact lookup: " + e.getMessage()); return null; }
    }
}

package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.ContentUris;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.net.Uri;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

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
            else Log.i(TAG, "call general command not handled yet: " + cmd);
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

    /** As Samsung's sendPreDefinedName: the SIM's voicemail number (READ_PHONE_STATE). */
    static boolean isVoicemailNumber(Context ctx, String number) {
        try {
            String vm = ctx.getSystemService(TelephonyManager.class).getVoiceMailNumber();
            return vm != null && !vm.isEmpty() && PhoneNumberUtils.compare(vm, number);
        } catch (Exception e) { return false; }
    }

    static int phoneType(Context ctx) {
        try { return ctx.getSystemService(TelephonyManager.class).getPhoneType(); } catch (Exception e) { return -1; }
    }

    static boolean microphoneMuted(Context ctx) {
        try { return ctx.getSystemService(AudioManager.class).isMicrophoneMute(); } catch (Exception e) { return false; }
    }

    /** As Samsung's getImageFromContact: the contact's photo (the large one if there is one), scaled down
     *  towards 216x216 by a whole factor, JPEG quality 90, Base64 without line breaks. null when the number
     *  has no contact; 0x0 without data, still marked as existing, when the contact has no photo. */
    static SaCallCodec.CallerImage callerImage(Context ctx, String number) {
        if (number == null || number.isEmpty()
            || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        Uri contact;
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor c = ctx.getContentResolver().query(u, new String[]{ ContactsContract.PhoneLookup._ID }, null, null, null)) {
            if (c == null || !c.moveToFirst()) return null;
            contact = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, c.getLong(0));
        } catch (Exception e) { Log.w(TAG, "caller photo lookup: " + e.getMessage()); return null; }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            try (InputStream in = ContactsContract.Contacts.openContactPhotoInputStream(ctx.getContentResolver(), contact, true)) {
                if (in == null) return new SaCallCodec.CallerImage(0, 0, "", true);
                o.inJustDecodeBounds = true; BitmapFactory.decodeStream(in, null, o);
            }
            o.inSampleSize = sampleSize(o.outWidth, o.outHeight, 216, 216); o.inJustDecodeBounds = false;
            Bitmap b;
            try (InputStream in = ContactsContract.Contacts.openContactPhotoInputStream(ctx.getContentResolver(), contact, true)) {
                b = in == null ? null : BitmapFactory.decodeStream(in, null, o);
            }
            if (b == null) return new SaCallCodec.CallerImage(0, 0, "", true);
            ByteArrayOutputStream jpg = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 90, jpg);
            SaCallCodec.CallerImage r = new SaCallCodec.CallerImage(b.getWidth(), b.getHeight(), Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP), true);
            b.recycle();
            Log.i(TAG, "caller photo for the watch: " + r.width + "x" + r.height + ", " + jpg.size() + " B");
            return r;
        } catch (Exception e) { Log.w(TAG, "caller photo: " + e.getMessage()); return null; }
    }

    /** Samsung's calculateInSampleSize: the smaller of the rounded height and width ratios, 1 if it already fits. */
    static int sampleSize(int w, int h, int maxW, int maxH) {
        if (h <= maxH && w <= maxW) return 1;
        return Math.max(1, Math.min(Math.round((float) h / maxH), Math.round((float) w / maxW)));
    }
}

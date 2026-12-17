package io.github.nicosp.watchbridge.app;

import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Locale;
import java.util.TimeZone;

/** Phone facts for the host-manager session (values as the plugin's HostDevice / TimeJSONReceiver). */
final class AndroidHost implements HostManagerSession.Host {
    private final Context ctx; private final String phoneBtMac;
    AndroidHost(Context ctx, String phoneBtMac) { this.ctx = ctx.getApplicationContext(); this.phoneBtMac = phoneBtMac; }

    @Override public String phoneBtMac() { return phoneBtMac; }
    @Override public Boolean notiPref(String key) { return notiPref(ctx, key); }
    /** The watch's notification switches the phone keeps (HostManagerSession.NOTI_*): null until the user chose one. */
    static Boolean notiPref(Context c, String key) {
        android.content.SharedPreferences p = c.getSharedPreferences("watch_notifications", Context.MODE_PRIVATE);
        return p.contains(key) ? p.getBoolean(key, false) : null;
    }
    static void setNotiPref(Context c, String key, boolean on) {
        c.getSharedPreferences("watch_notifications", Context.MODE_PRIVATE).edit().putBoolean(key, on).apply();
    }
    @Override public boolean smartRelaySupported() { return Features.enabled(ctx, "/system/context"); }
    @Override public boolean smartRelayOn() { return Features.smartRelay(ctx); }                 // what Samsung sends (02:00... on non-Samsung)
    @Override public String phoneBtName() {
        try { String n = BluetoothAdapter.getDefaultAdapter().getName(); return n != null ? n : "none"; } catch (SecurityException e) { return "none"; }
    }
    @Override public String model() { return Build.MODEL; }
    @Override public String release() { return Build.VERSION.RELEASE; }
    @Override public String display() { return Build.DISPLAY; }
    @Override public int sdk() { return Build.VERSION.SDK_INT; }
    @Override public String resolution() { DisplayMetrics d = ctx.getResources().getDisplayMetrics(); return d.widthPixels + "x" + d.heightPixels; }
    /** The device status's vendor: "samsung" (as Samsung phones report it) by default; Developer
     *  options can pick this phone's maker or "Google" (Compat.hostVendor). */
    @Override public String manufacturer() { String v = Compat.hostVendor(ctx); return v != null ? v : Build.MANUFACTURER; }
    @Override public String locale() { String l = Locale.getDefault().toString(); return "fil_PH".equals(l) ? "tl_PH" : l; }
    @Override public TimeZone zone() { return TimeZone.getDefault(); }
    @Override public boolean is24h() { return DateFormat.is24HourFormat(ctx); }
    @Override public String dateFormat() {
        char[] o = DateFormat.getDateFormatOrder(ctx);
        return o.length > 0 && o[0] == 'M' ? "MM-dd-yyyy" : o.length > 0 && o[0] == 'y' ? "yyyy-MM-dd" : "dd-MM-yyyy";
    }
    /** Answers the watch's "is my phone app installed?". Samsung Health Monitor counts as installed
     *  while ECG or blood pressure is on: Watch Bridge then takes its part (docs/services/ecg/ECG.md, docs/services/bp/BP.md). */
    @Override public int packageVersion(String pkg) {
        if (EcgProtocol.Phone.PACKAGE.equals(pkg) && (EcgConsent.active(ctx) || BpConsent.active(ctx))) return EcgProtocol.Phone.APP_VERSION_CODE;
        try { return (int) ctx.getPackageManager().getPackageInfo(pkg, 0).getLongVersionCode(); } catch (Exception e) { return -1; }
    }
    /** The watch's Store "Show on phone": open the link where the phone has an app for it (Galaxy Store
     *  for its own links, any store or browser for market:// and https://); otherwise say why not. */
    @Override public void openStore(String link) {
        if (link != null) {
            try {
                ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Log.i("WatchStore", "watch store: opened " + link); return;
            } catch (ActivityNotFoundException e) { /* no app for it: say so below */ }
            catch (Exception e) { Log.w("WatchStore", "watch store: " + e.getMessage()); }
        }
        Log.i("WatchStore", "watch store: nothing on the phone opens " + link);
        Notify.post(ctx, ctx.getString(R.string.store_not_available_title),
            ctx.getString(R.string.store_not_available_text));
    }
    /** The watch's "open on phone" for one of its pages: quick replies and call-decline messages, backup (ours),
     *  and text-to-speech (Android's own settings). */
    @Override public boolean showOnPhone(String page) {
        long asked = System.currentTimeMillis();
        switch (page) {
            case HostManagerSession.SHOW_QUICK_REPLIES: case HostManagerSession.SHOW_CALL_DECLINES:
                ContextLauncher.openOwn(ctx, new Intent(ctx, QuickRepliesActivity.class), 7302, "quick replies", () -> QuickRepliesActivity.resumedMs >= asked);
                return true;
            case HostManagerSession.SHOW_BACKUP:
                ContextLauncher.openOwn(ctx, new Intent(ctx, BackupActivity.class), 7303, "backup", () -> BackupActivity.resumedMs >= asked);
                return true;
            case HostManagerSession.SHOW_TTS:
                return ContextLauncher.openOther(ctx, new Intent("com.android.settings.TTS_SETTINGS"), 7304, "text-to-speech settings");
            default:
                Log.i("OpenOnPhone", "watch asked to open " + page + ": nothing here for it");
                return false;
        }
    }
    @Override public int autoTime() { return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.AUTO_TIME, 1); }
    @Override public int batteryPercent() { BatteryManager b = ctx.getSystemService(BatteryManager.class); return b == null ? 0 : b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY); }
    @Override public int dataNetwork() {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        NetworkCapabilities c = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (c == null) return 0;
        return c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? 2 : c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? 1 : 0;
    }
    /** SNTP to pool.ntp.org with a 5 s timeout, as the plugin; {receive, transmit} server times in ms, or null. */
    @Override public long[] ntp() {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(5000);
            byte[] b = new byte[48]; b[0] = 0x1B;
            s.send(new DatagramPacket(b, b.length, InetAddress.getByName("pool.ntp.org"), 123));
            DatagramPacket r = new DatagramPacket(b, b.length); s.receive(r);
            return new long[]{ ntpTime(b, 32), ntpTime(b, 40) };
        } catch (Exception e) { return null; }
    }
    private static long ntpTime(byte[] b, int off) {
        long sec = 0, frac = 0; for (int i = 0; i < 4; i++) { sec = (sec << 8) | (b[off + i] & 0xFF); frac = (frac << 8) | (b[off + 4 + i] & 0xFF); }
        return (sec - 2208988800L) * 1000 + (frac * 1000 >>> 32);
    }
    @Override public String hmVersion() { return "2.2.09.24012551"; }              // the plugin version this protocol comes from
}

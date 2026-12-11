package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.util.Log;

import io.github.nicosp.watchbridge.services.OpenMeteo;
import io.github.nicosp.watchbridge.services.WeatherCodec;

import java.util.List;
import java.util.Locale;

/** Weather for the watch: coarse location -> Open-Meteo (no key/account) -> Samsung DATA message. */
final class WeatherSource {
    private static final String TAG = "WeatherSource";
    private static final long CACHE_MS = 30 * 60_000L;
    private static OpenMeteo.Weather cached; private static String city, state;
    private WeatherSource() {}

    /** Blocking; call off the main thread. null if there's no location / network. */
    static synchronized byte[] data(Context ctx, boolean refresh) {
        try {
            long now = System.currentTimeMillis();
            if (refresh || cached == null || now - cached.fetchedMs > CACHE_MS) {
                Location loc = lastLocation(ctx);
                if (loc == null) { Log.w(TAG, "no location (grant location permission / turn location on)"); return cached == null ? null : build(now); }
                cached = OpenMeteo.fetch(loc.getLatitude(), loc.getLongitude(), 7);
                geocode(ctx, loc);
                Log.i(TAG, "weather updated: " + OpenMeteo.describe(cached.code) + " " + cached.temp + "C in " + city);
            }
            return build(now);
        } catch (Exception e) { Log.w(TAG, "weather: " + e); return null; }
    }

    private static byte[] build(long now) throws Exception {
        boolean c = usesCelsius();
        Log.i(TAG, "weather for the watch in " + (c ? "Celsius" : "Fahrenheit") + " (format locale " + Locale.getDefault(Locale.Category.FORMAT).toLanguageTag() + ")");
        return WeatherCodec.data(cached, city, state, c, Build.VERSION.SDK_INT, now);
    }

    private static Location lastLocation(Context ctx) {
        try {
            LocationManager lm = ctx.getSystemService(LocationManager.class);
            Location best = null;
            for (String p : new String[]{ LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER }) {
                Location l; try { l = lm.getLastKnownLocation(p); } catch (IllegalArgumentException e) { continue; }
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best;
        } catch (SecurityException e) { return null; }
    }

    private static void geocode(Context ctx, Location loc) {
        try {
            if (!Geocoder.isPresent()) return;
            @SuppressWarnings("deprecation")
            List<Address> a = new Geocoder(ctx, Locale.getDefault()).getFromLocation(loc.getLatitude(), loc.getLongitude(), 1);
            if (a != null && !a.isEmpty()) {
                Address x = a.get(0);
                city = x.getLocality() != null ? x.getLocality() : x.getSubAdminArea();
                state = x.getAdminArea();
            }
        } catch (Exception e) { Log.d(TAG, "geocoder: " + e.getMessage()); }
    }

    /** Android's own choice first (Settings > System > Languages > Regional preferences >
     *  Temperature, stored as the locale's "mu" extension); otherwise Fahrenheit only where it's the
     *  everyday unit. */
    static boolean usesCelsius() {
        Locale fmt = Locale.getDefault(Locale.Category.FORMAT);
        String mu = fmt.getUnicodeLocaleType("mu");
        if ("celsius".equals(mu)) return true;
        if ("fahrenhe".equals(mu)) return false;
        String c = fmt.getCountry();
        return !("US".equals(c) || "LR".equals(c) || "MM".equals(c) || "BS".equals(c) || "KY".equals(c) || "PW".equals(c) || "FM".equals(c) || "MH".equals(c));
    }
}

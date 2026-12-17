package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.util.Log;

import io.github.nicosp.watchbridge.services.OpenMeteo;
import io.github.nicosp.watchbridge.services.WeatherCodec;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The weather locations the user added, after the current location (docs/services/weather/WEATHER.md
 * §8): kept on the phone, sent to the watch as extra cities. A Galaxy Watch3 counts itself full
 * above 10 cities (weather `MainViewData::GetIsReachedMaxNumberOfCities`), so 9 plus the current one.
 */
final class WeatherCities {
    private static final String TAG = "WeatherCities", PREF = "weather", KEY = "cities";
    static final int MAX = 9;
    private WeatherCities() {}

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }

    /** The saved cities, in the order the watch shows them. */
    static List<OpenMeteo.Place> list(Context c) {
        List<OpenMeteo.Place> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p(c).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new OpenMeteo.Place(o.getString("name"), o.optString("region"), o.optString("country"), o.getDouble("lat"), o.getDouble("lon")));
            }
        } catch (Exception e) { Log.w(TAG, "saved cities unreadable: " + e); }
        return out;
    }

    /** Save the list and send the watch fresh weather. */
    static void save(Context c, List<OpenMeteo.Place> cities) {
        JSONArray a = new JSONArray();
        try {
            for (OpenMeteo.Place pl : cities)
                a.put(new JSONObject().put("name", pl.name).put("region", pl.region).put("country", pl.country).put("lat", pl.lat).put("lon", pl.lon));
        } catch (Exception e) { Log.w(TAG, "save: " + e); return; }
        p(c).edit().putString(KEY, a.toString()).apply();
        Log.i(TAG, cities.size() + " weather location(s) saved");
        WatchService.weatherChanged();
    }

    /** Whether a place is already in the list (same rounded coordinates: the same city for the weather). */
    static boolean contains(List<OpenMeteo.Place> cities, OpenMeteo.Place pl) {
        String k = WeatherCodec.key(pl.lat, pl.lon);
        for (OpenMeteo.Place x : cities) if (WeatherCodec.key(x.lat, x.lon).equals(k)) return true;
        return false;
    }

    /**
     * Places matching a name. The phone's own geocoder when it has one, as for the current
     * location's name; Open-Meteo's place search when it has none or it fails (phones without
     * Google's services). Blocking: call off the main thread.
     */
    static List<OpenMeteo.Place> search(Context c, String name) throws Exception {
        Locale loc = Locale.getDefault();
        if (Geocoder.isPresent()) {
            try {
                @SuppressWarnings("deprecation")
                List<Address> found = new Geocoder(c, loc).getFromLocationName(name, 10);
                List<OpenMeteo.Place> out = new ArrayList<>();
                if (found != null) for (Address a : found) {
                    if (!a.hasLatitude() || !a.hasLongitude()) continue;
                    String n = a.getLocality() != null ? a.getLocality() : a.getFeatureName() != null ? a.getFeatureName() : name;
                    out.add(new OpenMeteo.Place(n, a.getAdminArea(), a.getCountryName(), a.getLatitude(), a.getLongitude()));
                }
                Log.i(TAG, "search: " + out.size() + " place(s) from the phone's geocoder");
                return out;
            } catch (Exception e) { Log.i(TAG, "phone's geocoder failed (" + e.getMessage() + "): asking Open-Meteo"); }
        }
        List<OpenMeteo.Place> out = OpenMeteo.search(name, loc.getLanguage());
        Log.i(TAG, "search: " + out.size() + " place(s) from Open-Meteo");
        return out;
    }
}

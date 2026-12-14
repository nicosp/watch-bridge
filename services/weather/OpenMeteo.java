package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Weather source: Open-Meteo (https://open-meteo.com) — free, no account, no API
 * key. Only the coarse location (rounded to 0.01 deg, ~1 km) leaves the phone.
 * Returns a neutral {@link Weather} model; the watch wire format is built
 * separately (WeatherCodec) from the plugin spec.
 */
public final class OpenMeteo {
    public static final String HOST = "https://api.open-meteo.com/v1/forecast";
    /** Place search by name (weather locations the user adds): only the typed name and language are sent. */
    public static final String GEOCODING = "https://geocoding-api.open-meteo.com/v1/search";

    public static final class Day {
        public long dateMs; public int code; public double tMax, tMin; public int precipProb; public long sunriseMs, sunsetMs;
    }
    public static final class Hour { public long timeMs; public int code; public double temp, windKmh; public int precipProb; public boolean isDay = true; }
    public static final class Weather {
        public double lat, lon; public long fetchedMs, observedMs; public String timezone; public int utcOffsetSec;
        public double temp, feelsLike, windKmh; public int humidity, code, windDir; public boolean isDay;
        public final List<Day> daily = new ArrayList<>(); public final List<Hour> hourly = new ArrayList<>();
    }

    private OpenMeteo() {}

    /** A place found by name: what the user picks, and what is kept. */
    public static final class Place {
        public final String name, region, country; public final double lat, lon;
        public Place(String name, String region, String country, double lat, double lon) {
            this.name = name; this.region = region == null ? "" : region; this.country = country == null ? "" : country; this.lat = lat; this.lon = lon;
        }
        /** "London, England, United Kingdom": to tell places of the same name apart. */
        public String label() {
            StringBuilder b = new StringBuilder(name);
            if (!region.isEmpty() && !region.equals(name)) b.append(", ").append(region);
            if (!country.isEmpty()) b.append(", ").append(country);
            return b.toString();
        }
    }

    /** Request URL (metric; the phone converts if the user prefers Fahrenheit). */
    public static String url(double lat, double lon, int days) { return url(new double[]{ lat }, new double[]{ lon }, days); }

    /** One request for several places: coordinates rounded to 0.01 degree (about 1 km), comma-separated. */
    public static String url(double[] lat, double[] lon, int days) {
        StringBuilder la = new StringBuilder(), lo = new StringBuilder();
        for (int i = 0; i < lat.length; i++) {
            if (i > 0) { la.append(','); lo.append(','); }
            la.append(String.format(Locale.ROOT, "%.2f", lat[i])); lo.append(String.format(Locale.ROOT, "%.2f", lon[i]));
        }
        return String.format(Locale.ROOT, "%s?latitude=%s&longitude=%s&timezone=auto&timeformat=unixtime&forecast_days=%d"
                + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,wind_direction_10m,is_day"
                + "&hourly=temperature_2m,weather_code,precipitation_probability,wind_speed_10m,is_day"
                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset",
                HOST, la, lo, Math.max(1, Math.min(16, days)));
    }

    /** Blocking fetch (call off the main thread). */
    public static Weather fetch(double lat, double lon, int days) throws Exception {
        return fetch(new double[]{ lat }, new double[]{ lon }, days).get(0);
    }

    /** Blocking fetch of several places in one request, in the order given. */
    public static List<Weather> fetch(double[] lat, double[] lon, int days) throws Exception {
        return parseAll(get(url(lat, lon, days)), System.currentTimeMillis());
    }

    /** Places matching a name, best first (Open-Meteo's geocoding; empty if none). Blocking. */
    public static List<Place> search(String name, String language) throws Exception {
        return parsePlaces(get(searchUrl(name, language)));
    }
    public static String searchUrl(String name, String language) {
        return GEOCODING + "?name=" + URLEncoder.encode(name.trim(), StandardCharsets.UTF_8) + "&count=10&format=json&language="
            + URLEncoder.encode(language == null || language.isEmpty() ? "en" : language, StandardCharsets.UTF_8);
    }
    /** A geocoding answer: {"results":[{name, admin1, country, latitude, longitude, ...}]}; no "results" when nothing matched. */
    public static List<Place> parsePlaces(String json) throws Exception {
        List<Place> out = new ArrayList<>();
        JSONArray r = new JSONObject(json).optJSONArray("results");
        if (r == null) return out;
        for (int i = 0; i < r.length(); i++) {
            JSONObject p = r.getJSONObject(i);
            if (!p.has("latitude") || !p.has("longitude") || p.optString("name").isEmpty()) continue;
            out.add(new Place(p.getString("name"), p.optString("admin1", ""), p.optString("country", ""), p.getDouble("latitude"), p.getDouble("longitude")));
        }
        return out;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000); c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", "WatchBridge");
        try {
            if (c.getResponseCode() != 200) throw new IOException("Open-Meteo HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        } finally { c.disconnect(); }
    }

    /** Parse an answer for one or several places: one object, or an array of them in request order. */
    public static List<Weather> parseAll(String json, long nowMs) throws Exception {
        List<Weather> out = new ArrayList<>();
        String t = json.trim();
        if (t.startsWith("[")) { JSONArray a = new JSONArray(t); for (int i = 0; i < a.length(); i++) out.add(parse(a.getJSONObject(i), nowMs)); }
        else out.add(parse(new JSONObject(t), nowMs));
        return out;
    }

    /** Parse an Open-Meteo response (timeformat=unixtime). */
    public static Weather parse(String json, long nowMs) throws Exception { return parse(new JSONObject(json), nowMs); }

    private static Weather parse(JSONObject o, long nowMs) throws Exception {
        Weather w = new Weather();
        w.lat = o.optDouble("latitude"); w.lon = o.optDouble("longitude"); w.timezone = o.optString("timezone", "UTC"); w.utcOffsetSec = o.optInt("utc_offset_seconds"); w.fetchedMs = nowMs;
        JSONObject cur = o.getJSONObject("current");
        w.observedMs = cur.optLong("time") * 1000; w.temp = cur.optDouble("temperature_2m"); w.feelsLike = cur.optDouble("apparent_temperature");
        w.humidity = cur.optInt("relative_humidity_2m"); w.code = cur.optInt("weather_code"); w.windKmh = cur.optDouble("wind_speed_10m");
        w.windDir = cur.optInt("wind_direction_10m"); w.isDay = cur.optInt("is_day", 1) == 1;
        JSONObject d = o.optJSONObject("daily");
        if (d != null) {
            JSONArray t = d.getJSONArray("time");
            for (int i = 0; i < t.length(); i++) {
                Day x = new Day(); x.dateMs = t.getLong(i) * 1000;
                x.code = d.getJSONArray("weather_code").optInt(i); x.tMax = d.getJSONArray("temperature_2m_max").optDouble(i);
                x.tMin = d.getJSONArray("temperature_2m_min").optDouble(i);
                x.precipProb = d.has("precipitation_probability_max") ? d.getJSONArray("precipitation_probability_max").optInt(i) : 0;
                x.sunriseMs = d.getJSONArray("sunrise").optLong(i) * 1000; x.sunsetMs = d.getJSONArray("sunset").optLong(i) * 1000;
                w.daily.add(x);
            }
        }
        JSONObject h = o.optJSONObject("hourly");
        if (h != null) {
            JSONArray t = h.getJSONArray("time");
            for (int i = 0; i < t.length(); i++) {
                long ms = t.getLong(i) * 1000; if (ms < nowMs - 3_600_000L) continue;     // past hours dropped
                Hour x = new Hour(); x.timeMs = ms; x.code = h.getJSONArray("weather_code").optInt(i);
                x.temp = h.getJSONArray("temperature_2m").optDouble(i);
                x.precipProb = h.has("precipitation_probability") ? h.getJSONArray("precipitation_probability").optInt(i) : 0;
                if (h.has("wind_speed_10m")) x.windKmh = h.getJSONArray("wind_speed_10m").optDouble(i);
                if (h.has("is_day")) x.isDay = h.getJSONArray("is_day").optInt(i, 1) == 1;
                w.hourly.add(x);
            }
        }
        return w;
    }

    /** WMO weather interpretation codes (Open-Meteo docs) -> short English text. */
    public static String describe(int wmo) {
        switch (wmo) {
            case 0: return "Clear"; case 1: return "Mainly clear"; case 2: return "Partly cloudy"; case 3: return "Overcast";
            case 45: case 48: return "Fog";
            case 51: case 53: case 55: return "Drizzle"; case 56: case 57: return "Freezing drizzle";
            case 61: case 63: case 65: return "Rain"; case 66: case 67: return "Freezing rain";
            case 71: case 73: case 75: return "Snow"; case 77: return "Snow grains";
            case 80: case 81: case 82: return "Rain showers"; case 85: case 86: return "Snow showers";
            case 95: return "Thunderstorm"; case 96: case 99: return "Thunderstorm with hail";
            default: return "Unknown";
        }
    }
    public static double toF(double c) { return c * 9 / 5 + 32; }
}

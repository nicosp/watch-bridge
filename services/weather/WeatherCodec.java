package io.github.nicosp.watchbridge.services;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Weather (/system/weather2, channel 109), as the plugin's saweather provider
 * (docs/services/weather/WEATHER.md): plain UTF-8 JSON, no msgId — messages are told
 * apart by top-level keys. Builds the full DATA message the stock phone sends
 * (every key it writes unconditionally, -999 for extras we don't have) from an
 * Open-Meteo forecast. Icons: SETTING_CP_TYPE "TWC" with TWC codes in *_ICON_NUM
 * and Samsung's internal 0..23 code in *_ICON_NUM_CONVERTED.
 */
public final class WeatherCodec {
    public static final int CHANNEL_ID = 109;
    public static final String FETCH_REQ = "FETCH_REQ", UPDATED_BY_GEAR = "UPDATED_BY_GEAR", ADD_CURRENT_CITY = "ADD_CURRENT_CITY",
        SHOW_ON_PHONE = "SHOW_ON_PHONE", SHOW_SETTING_ON_DEVICE = "SHOW_SETTING_ON_DEVICE", REMOVE_NOTIFICATION_ON_DEVICE = "REMOVE_NOTIFICATION_ON_DEVICE";
    /** Samsung's priority order (Mapper:19-35): the first flag == 1 wins. */
    static final String[] FLAG_ORDER = { SHOW_SETTING_ON_DEVICE, REMOVE_NOTIFICATION_ON_DEVICE, SHOW_ON_PHONE, ADD_CURRENT_CITY, UPDATED_BY_GEAR, FETCH_REQ };
    public static final int MIN_DAYS = 6;
    private WeatherCodec() {}

    public static final class Request { public String flag; public long ackSeq; }
    /** null if this is not a request (e.g. the watch's own ack): Samsung then does nothing. */
    public static Request parseRequest(byte[] p) {
        String s = new String(p, StandardCharsets.UTF_8);
        int k = s.indexOf("\"WEATHER_REQUEST\""); if (k < 0) return null;
        Request r = new Request();
        for (String f : FLAG_ORDER) if (flagIsOne(s, k, f)) { r.flag = f; break; }
        if (r.flag == null) return null;
        r.ackSeq = longField(s, "WEATHER_ACK_SEQ");
        return r;
    }
    public static byte[] ack(long seq) { return ("{\"WEATHER_ACK_SEQ\":" + seq + "}").getBytes(StandardCharsets.UTF_8); }
    public static byte[] error(long nowMs) { return ("{\"ERROR_STATE\":\"ERROR_STATE\",\"WEATHER_ACK_SEQ\":" + nowMs + "}").getBytes(StandardCharsets.UTF_8); }

    // ---- WMO (Open-Meteo) -> Samsung internal code (0..23) and TWC code (day, night)
    /** {internal, twcDay, twcNight} — our mapping, chosen from the spec's internal<->TWC table. */
    static int[] icon(int wmo) {
        switch (wmo) {
            case 0:  return new int[]{0, 32, 31};          // clear
            case 1:  return new int[]{0, 34, 33};          // mainly clear (fair)
            case 2:  return new int[]{1, 30, 29};          // partly cloudy
            case 3:  return new int[]{2, 26, 26};          // overcast
            case 45: case 48: return new int[]{3, 20, 20}; // fog
            case 51: case 53: case 55: return new int[]{5, 9, 9};          // drizzle -> showers
            case 56: case 57: case 66: case 67: return new int[]{16, 18, 18}; // freezing drizzle/rain -> sleet
            case 61: case 80: case 81: return new int[]{5, 11, 11};        // light rain / showers
            case 63: return new int[]{4, 12, 12};          // rain
            case 65: case 82: return new int[]{21, 40, 40};// heavy rain
            case 71: case 77: return new int[]{10, 14, 14};// light snow / grains -> flurries
            case 73: return new int[]{13, 42, 42};         // snow
            case 75: case 86: return new int[]{13, 43, 43};// heavy snow
            case 85: return new int[]{12, 41, 46};         // snow showers
            case 95: return new int[]{8, 3, 3};            // thunderstorm
            case 96: case 99: return new int[]{20, 4, 4};  // thunderstorm with hail
            default: return new int[]{-1, 44, 44};         // unknown (TWC 44 = not available)
        }
    }

    /** The current location's key (Samsung's `WXLocation.isCurrentLocation`). */
    public static final String CURRENT = "cityId:current";

    /** One city for the watch: its weather, name, and key (CURRENT for the current location). */
    public static final class City {
        public final OpenMeteo.Weather w; public final String name, state, key;
        public City(OpenMeteo.Weather w, String name, String state, String key) { this.w = w; this.name = name; this.state = state; this.key = key; }
        boolean current() { return CURRENT.equals(key); }
    }
    /** The key of a city the user added: its rounded coordinates, which also identify it here. */
    public static String key(double lat, double lon) { return String.format(Locale.ROOT, "%.2f,%.2f", lat, lon); }

    /** The full DATA message for one city (the current location). */
    public static byte[] data(OpenMeteo.Weather w, String city, String state, boolean celsius, int androidApi, long nowMs) throws Exception {
        return data(List.of(new City(w, city, state, CURRENT)), celsius, androidApi, nowMs);
    }

    /** The full DATA message for several cities, in the order the watch shows them (WEATHER.md 2.3):
     *  the watch keeps them in its own city list, one page each. A city with too short a forecast is
     *  left out; none left is an error. */
    public static byte[] data(List<City> cities, boolean celsius, int androidApi, long nowMs) throws Exception {
        JSONArray info = new JSONArray();
        boolean anyCurrent = false; String first = null;
        for (City city : cities) {
            if (city.w.daily.size() < MIN_DAYS) continue;
            info.put(city(city, info.length(), celsius, nowMs));
            anyCurrent |= city.current();
            if (first == null) first = city.key;
        }
        if (info.length() == 0) throw new IllegalArgumentException("need at least " + MIN_DAYS + " forecast days for a city");
        int scale = celsius ? 1 : 0;
        JSONObject o = new JSONObject();

        JSONObject st = new JSONObject();
        st.put("SETTING_TEMP_SCALE", scale); st.put("SETTING_AUTO_REFRESH_TIME", 1); st.put("SETTING_AUTO_REF_NEXT_TIME", 0L);
        st.put("SETTING_AUTO_SCROLL", 0); st.put("SETTING_REFRESH_ENTERIN", 0); st.put("SETTING_CHECK_CURRENT_CITY_LOCATION", anyCurrent ? 1 : 0);
        st.put("SETTING_LAST_SEL_LOCATION", first); st.put("SETTING_CURRENT_LOCATION_ERROR", 1);
        st.put("SETTING_CP_TYPE", "TWC"); st.put("SETTING_SHOW_USE_LOCATION_POPUP", 1); st.put("SETTING_NOTIFICATION", 1);
        st.put("SETTING_NOTIFICATION_SET_TIME", 0L); st.put("SETTING_NOTIFICATION_POPUP", 0); st.put("SETTING_LOCATION_ON", 1);
        st.put("SETTING_DAEMON_TYPE", "RI_DAEMON"); st.put("SETTING_GEAR_WEATHER_MODE", 3); st.put("IS_SUPPORT_BMANUAL_REFRESH", true);
        st.put("SETTING_WCN_API_VERSION", 1); st.put("SETTING_WNI_API_VERSION", 1); st.put("SETTING_WJP_API_VERSION", 1);
        st.put("SETTING_HUA_API_VERSION", 1); st.put("SETTING_ANDROID_API_LEVEL", androidApi);
        o.put("SETTING_INFO", st);
        o.put("WEATHER_INFO", info);
        o.put("WEATHER_ACK_SEQ", nowMs);
        return o.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static JSONObject city(City city, int order, boolean celsius, long nowMs) throws Exception {
        OpenMeteo.Weather w = city.w;
        int scale = celsius ? 1 : 0;
        TimeZone tz = TimeZone.getTimeZone(w.timezone == null ? "UTC" : w.timezone);
        JSONObject c = new JSONObject();
        String name = city.name == null || city.name.isEmpty() ? (city.current() ? "Current location" : city.key) : city.name, stt = city.state == null ? "" : city.state;
        c.put("CITY_NAME", name); c.put("CITY_NAME_ENG", name); c.put("CITY_STATE", stt); c.put("CITY_STATE_ENG", stt);
        c.put("CITY_LOC", city.key); c.put("CITY_REAL_LOCATION", key(w.lat, w.lon));
        c.put("CITY_ORDER_NUMBER", order); c.put("CITY_THEME_CODE", " "); c.put("SETTING_CHECK_CURRENT_CITY_LOCATION", city.current());

        JSONArray days = new JSONArray();
        for (OpenMeteo.Day d : w.daily) {
            int[] ic = icon(d.code);
            JSONObject x = new JSONObject();
            x.put("DAY_INFO_DATE", fmt("yyyyMMdd", d.dateMs, tz)); x.put("DAY_INFO_TEMP", t(d.tMax, celsius));
            x.put("DAY_INFO_ICON_NUM", ic[1]); x.put("DAY_INFO_ICON_NUM_CONVERTED", ic[0]);
            x.put("DAY_INFO_HIGH_TEMP", t(d.tMax, celsius)); x.put("DAY_INFO_LOW_TEMP", t(d.tMin, celsius));
            x.put("DAY_INFO_PROBABILITY_OF_PRECIPITATION", (double) d.precipProb);
            days.put(x);
        }
        c.put("DAY", days); c.put("DAY_INFO_SIZE", days.length()); c.put("DAY_INFO_TEMP_SCALE", scale);

        JSONArray hours = new JSONArray();
        for (OpenMeteo.Hour h : w.hourly) {
            if (hours.length() >= 24) break;
            int[] ic = icon(h.code);
            JSONObject x = new JSONObject();
            x.put("HOUR_INFO_DATE", fmt("yyyyMMdd", h.timeMs, tz)); x.put("HOUR_INFO_HOUR", fmt("HH", h.timeMs, tz));
            x.put("HOUR_INFO_TEMP", t(h.temp, celsius)); x.put("HOUR_INFO_ICON_NUM", h.isDay ? ic[1] : ic[2]);
            x.put("HOUR_INFO_ICON_NUM_CONVERTED", ic[0]); x.put("HOUR_INFO_RAIN_FORECAST", h.precipProb);
            x.put("HOUR_INFO_WIND_SPEED", (int) Math.round(h.windKmh)); x.put("HOUR_INFO_HIGH_TEMP", 0.0); x.put("HOUR_INFO_LOW_TEMP", 0.0);
            x.put("HOUR_INFO_IS_DAY", h.isDay);
            hours.put(x);
        }
        c.put("HOUR", hours); c.put("HOUR_INFO_SIZE", hours.length()); if (hours.length() > 0) c.put("HOUR_INFO_TEMP_SCALE", scale);

        OpenMeteo.Day today = w.daily.get(0);
        c.put("TODAY_UV_INDEX", -999.0); c.put("TODAY_UV_INDEX_TEXT", "-999");
        c.put("CITY_PRECIPITATION_TYPE", 1); c.put("CITY_PROBABILITY_OF_PRECIPITATION", today.precipProb);
        // The watch shows this with " m/s" (weather-consumer LifeIndexData::GetWindSpeedString, WEATHER.md); Open-Meteo gives km/h.
        c.put("CITY_TODAY_WINDSPEED", Math.round(w.windKmh / 3.6 * 10) / 10.0);

        int[] ci = icon(w.code);
        c.put("CITY_TIMEZONE", gmt(w.utcOffsetSec)); c.put("CITY_SUMMER_TIME", tz.inDaylightTime(new Date(nowMs)) ? 1 : 0);
        c.put("CITY_TEMP_SCALE", scale); c.put("CITY_UPDATE_DATE", w.fetchedMs); c.put("CITY_TODAY_DATE", String.valueOf(w.observedMs));
        c.put("CITY_TODAY_TEMP", t(w.temp, celsius)); c.put("CITY_TODAY_HIGH_TEMP", t(today.tMax, celsius)); c.put("CITY_TODAY_LOW_TEMP", t(today.tMin, celsius));
        c.put("CITY_TODAY_ICON_NUM", w.isDay ? ci[1] : ci[2]); c.put("CITY_TODAY_ICON_NUM_CONVERTED", ci[0]);
        c.put("CITY_TODAY_WEATHER_TEXT", OpenMeteo.describe(w.code)); c.put("CITY_TODAY_REALFELL", t(w.feelsLike, celsius));
        c.put("CITY_TODAY_SUNRISE_TIME", fmt("HH:mm", today.sunriseMs, tz)); c.put("CITY_TODAY_SUNSET_TIME", fmt("HH:mm", today.sunsetMs, tz));
        c.put("CITY_TODAY_IS_DAY", w.isDay);
        for (String part : new String[]{ "DAY", "NIGHT" })
            for (String kind : new String[]{ "PROBABILITY", "AMOUNT" })
                for (String type : new String[]{ "PRECIPITATION", "RAIN", "SNOW", "HAIL" }) {
                    String key = "CITY_TODAY_" + part + "_" + type + "_" + kind;
                    if (type.equals("PRECIPITATION")) c.put(key, part.equals("DAY") && kind.equals("PROBABILITY") ? (double) today.precipProb : 0.0);
                    else c.put(key, 0);
                }
        String[] n = { "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX" };
        for (int i = 0; i < 6; i++) {
            OpenMeteo.Day d = w.daily.get(i); int[] ic = icon(d.code); String p = "CITY_" + n[i] + "DAY_";
            c.put(p + "HIGH_TEMP", String.valueOf(t(d.tMax, celsius))); c.put(p + "LOW_TEMP", String.valueOf(t(d.tMin, celsius)));
            c.put(p + "ICON_NUM", w.isDay ? ic[1] : ic[2]); c.put(p + "ICON_NUM_CONVERTED", ic[0]); c.put(p + "DATE", fmt("yyyyMMdd", d.dateMs, tz));
        }
        for (String k : new String[]{ "CITY_TODAY_PM10", "CITY_TODAY_PM10_LEVEL", "CITY_TODAY_PM25", "CITY_TODAY_PM25_LEVEL", "CITY_TODAY_AQI", "CITY_TODAY_AQI_LEVEL" }) c.put(k, -999);
        c.put("CITY_TODAY_HUMIDITY", (double) w.humidity);
        return c;
    }

    static int t(double c, boolean celsius) { return (int) Math.round(celsius ? c : c * 1.8 + 32.0); }
    static String fmt(String pattern, long ms, TimeZone tz) { SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US); f.setTimeZone(tz); return f.format(new Date(ms)); }
    /** "GMT+hh:mm" (Samsung WXMapperUtil.createGmtOffsetString). */
    static String gmt(int offsetSec) {
        int m = Math.abs(offsetSec) / 60;
        return String.format(Locale.US, "GMT%s%02d:%02d", offsetSec < 0 ? "-" : "+", m / 60, m % 60);
    }
    private static boolean flagIsOne(String s, int from, String flag) {
        int k = s.indexOf("\"" + flag + "\"", from); if (k < 0) return false;
        int c = s.indexOf(':', k); if (c < 0) return false;
        int i = c + 1; while (i < s.length() && s.charAt(i) == ' ') i++;
        return i < s.length() && s.charAt(i) == '1' && (i + 1 >= s.length() || !Character.isDigit(s.charAt(i + 1)));
    }
    private static long longField(String s, String key) {
        int k = s.indexOf("\"" + key + "\""); if (k < 0) return 0;
        int c = s.indexOf(':', k); int i = c + 1;                 // a Watch3 quotes it: "WEATHER_ACK_SEQ": "1797010893"
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '"')) i++;
        int j = i; while (j < s.length() && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '-')) j++;
        try { return Long.parseLong(s.substring(i, j)); } catch (Exception e) { return 0; }
    }
}

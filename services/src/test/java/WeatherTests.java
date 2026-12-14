import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.*;
import org.json.*;
import java.nio.file.*;

public class WeatherTests extends Checks {

    static OpenMeteo.Weather withCode(OpenMeteo.Weather w, int code) { w.code = code; return w; }

    @Test public void run() throws Exception {
        String json = new String(Files.readAllBytes(Paths.get(System.getProperty("wb.weather.sample", root() + "/services/weather/sample-openmeteo.json"))));
        long now = 1795000000L * 1000;
        OpenMeteo.Weather w = OpenMeteo.parse(json, now);
        System.out.println("Open-Meteo parse:");
        ok("current", w.temp == 18.4 && w.humidity == 60 && w.code == 2 && w.isDay && w.utcOffsetSec == 7200);
        ok("7 days", w.daily.size() == 7 && w.daily.get(0).tMax == 19.4);
        ok("past hours dropped", w.hourly.size() > 0 && w.hourly.get(0).timeMs >= now - 3_600_000L);
        ok("URL has location rounded to 0.01 + no key", OpenMeteo.url(37.98321, 23.7275, 7).contains("latitude=37.98&longitude=23.73") && !OpenMeteo.url(1, 2, 7).contains("key"));

        System.out.println("DATA message (Samsung saweather layout):");
        JSONObject o = new JSONObject(new String(WeatherCodec.data(w, "Athens", "Attica", true, 36, now), "UTF-8"));
        JSONObject st = o.getJSONObject("SETTING_INFO");
        ok("SETTING_INFO: Celsius=1, TWC, mode 3, misspelled ENTERIN key", st.getInt("SETTING_TEMP_SCALE") == 1 && st.getString("SETTING_CP_TYPE").equals("TWC")
            && st.getInt("SETTING_GEAR_WEATHER_MODE") == 3 && st.has("SETTING_REFRESH_ENTERIN") && st.length() == 22);
        JSONObject c = o.getJSONArray("WEATHER_INFO").getJSONObject(0);
        ok("city: current location key", c.getString("CITY_LOC").equals("cityId:current") && c.getBoolean("SETTING_CHECK_CURRENT_CITY_LOCATION") && c.getString("CITY_THEME_CODE").equals(" "));
        ok("today: rounded temps, icons, misspelled REALFELL", c.getInt("CITY_TODAY_TEMP") == 18 && c.getInt("CITY_TODAY_HIGH_TEMP") == 19 && c.getInt("CITY_TODAY_LOW_TEMP") == 11
            && c.getInt("CITY_TODAY_ICON_NUM") == 30 && c.getInt("CITY_TODAY_ICON_NUM_CONVERTED") == 1 && c.getInt("CITY_TODAY_REALFELL") == 17);
        ok("timezone GMT+02:00, today date as string", c.getString("CITY_TIMEZONE").equals("GMT+02:00") && c.get("CITY_TODAY_DATE") instanceof String);
        ok("sunrise/sunset HH:mm in city zone", c.getString("CITY_TODAY_SUNRISE_TIME").matches("\\d\\d:\\d\\d") && c.getString("CITY_TODAY_SUNSET_TIME").matches("\\d\\d:\\d\\d"));
        ok("DAY[7] yyyyMMdd + size + scale", c.getJSONArray("DAY").length() == 7 && c.getInt("DAY_INFO_SIZE") == 7 && c.getInt("DAY_INFO_TEMP_SCALE") == 1
            && c.getJSONArray("DAY").getJSONObject(0).getString("DAY_INFO_DATE").matches("\\d{8}"));
        ok("HOUR[24] with HH", c.getJSONArray("HOUR").length() == 24 && c.getInt("HOUR_INFO_SIZE") == 24 && c.getJSONArray("HOUR").getJSONObject(0).getString("HOUR_INFO_HOUR").matches("\\d\\d"));
        boolean six = true; for (String n : new String[]{"ONE","TWO","THREE","FOUR","FIVE","SIX"}) six &= c.get("CITY_" + n + "DAY_HIGH_TEMP") instanceof String && c.has("CITY_" + n + "DAY_ICON_NUM_CONVERTED");
        ok("flat ONE..SIXDAY blocks, temps as strings", six);
        ok("today's wind in m/s, one decimal (the watch labels it m/s): " + w.windKmh + " km/h", w.windKmh > 0
            && Math.abs(c.getDouble("CITY_TODAY_WINDSPEED") - Math.round(w.windKmh / 3.6 * 10) / 10.0) < 1e-9);
        ok("16 precip/amount keys + -999 AQI extras + humidity", c.has("CITY_TODAY_NIGHT_HAIL_AMOUNT") && c.getInt("CITY_TODAY_AQI") == -999 && c.getDouble("CITY_TODAY_HUMIDITY") == 60.0);
        ok("ack seq present", o.getLong("WEATHER_ACK_SEQ") == now);
        JSONObject f = new JSONObject(new String(WeatherCodec.data(w, "Athens", "Attica", false, 36, now), "UTF-8")).getJSONArray("WEATHER_INFO").getJSONObject(0);
        ok("Fahrenheit: scale 0, converted (18.4C -> 65F)", f.getInt("CITY_TEMP_SCALE") == 0 && f.getInt("CITY_TODAY_TEMP") == 65);
        OpenMeteo.Weather few = OpenMeteo.parse(json, now); while (few.daily.size() > 5) few.daily.remove(few.daily.size() - 1);
        boolean threw = false; try { WeatherCodec.data(few, "x", "", true, 36, now); } catch (IllegalArgumentException e) { threw = true; }
        ok("fewer than 6 days refused (stock phone would send nothing)", threw);
        boolean all = true; for (int code : new int[]{0,1,2,3,45,48,51,53,55,56,57,61,63,65,66,67,71,73,75,77,80,81,82,85,86,95,96,99})
            all &= new JSONObject(new String(WeatherCodec.data(withCode(w, code), "x", "", true, 36, now), "UTF-8")).getJSONArray("WEATHER_INFO").getJSONObject(0).getInt("CITY_TODAY_ICON_NUM_CONVERTED") >= 0;
        ok("every WMO code Open-Meteo documents maps to a Samsung icon 0..23", all);

        System.out.println("Weather locations (several cities):");
        OpenMeteo.Weather w2 = OpenMeteo.parse(json, now), w3 = OpenMeteo.parse(json, now);
        JSONObject m = new JSONObject(new String(WeatherCodec.data(java.util.List.of(
            new WeatherCodec.City(w2, "Here", "", WeatherCodec.CURRENT),
            new WeatherCodec.City(w3, "Testville", "Region", WeatherCodec.key(10.004, -20.006))), true, 36, now), "UTF-8"));
        JSONArray cities = m.getJSONArray("WEATHER_INFO");
        ok("two cities in order, keys, order numbers, current flag", cities.length() == 2
            && cities.getJSONObject(0).getString("CITY_LOC").equals("cityId:current") && cities.getJSONObject(0).getInt("CITY_ORDER_NUMBER") == 0
            && cities.getJSONObject(0).getBoolean("SETTING_CHECK_CURRENT_CITY_LOCATION")
            && cities.getJSONObject(1).getString("CITY_LOC").equals("10.00,-20.01") && cities.getJSONObject(1).getInt("CITY_ORDER_NUMBER") == 1
            && !cities.getJSONObject(1).getBoolean("SETTING_CHECK_CURRENT_CITY_LOCATION") && cities.getJSONObject(1).getString("CITY_NAME").equals("Testville"));
        JSONObject ms = m.getJSONObject("SETTING_INFO");
        ok("settings: a current city, the first one selected", ms.getInt("SETTING_CHECK_CURRENT_CITY_LOCATION") == 1 && ms.getString("SETTING_LAST_SEL_LOCATION").equals("cityId:current"));
        JSONObject only = new JSONObject(new String(WeatherCodec.data(java.util.List.of(new WeatherCodec.City(w3, "Testville", "", "10.00,-20.01"), new WeatherCodec.City(few, "Short", "", "1.00,1.00")), true, 36, now), "UTF-8"));
        ok("no current location: flag 0, first city selected; a short forecast is left out", only.getJSONObject("SETTING_INFO").getInt("SETTING_CHECK_CURRENT_CITY_LOCATION") == 0
            && only.getJSONObject("SETTING_INFO").getString("SETTING_LAST_SEL_LOCATION").equals("10.00,-20.01") && only.getJSONArray("WEATHER_INFO").length() == 1);

        System.out.println("Open-Meteo, several places and place search:");
        ok("one request for two places, rounded", OpenMeteo.url(new double[]{ 10.004, 30.0 }, new double[]{ -20.006, 40.0 }, 7).contains("latitude=10.00,30.00&longitude=-20.01,40.00"));
        java.util.List<OpenMeteo.Weather> two = OpenMeteo.parseAll("[" + json + "," + json + "]", now);
        ok("an array answer parses in order; a single object too", two.size() == 2 && two.get(1).temp == 18.4 && OpenMeteo.parseAll(json, now).size() == 1);
        ok("search URL: the name encoded, nothing else about the user", OpenMeteo.searchUrl(" São Paulo ", "pt").equals(OpenMeteo.GEOCODING + "?name=S%C3%A3o+Paulo&count=10&format=json&language=pt"));
        java.util.List<OpenMeteo.Place> found = OpenMeteo.parsePlaces("{\"results\":[{\"id\":1,\"name\":\"Testville\",\"latitude\":10.5,\"longitude\":-20.25,"
            + "\"country\":\"Testland\",\"admin1\":\"North\",\"timezone\":\"UTC\"},{\"name\":\"Nowhere\"}],\"generationtime_ms\":0.1}");
        ok("places parsed; one without coordinates skipped; label", found.size() == 1 && found.get(0).lat == 10.5 && found.get(0).label().equals("Testville, North, Testland"));
        ok("nothing found: no results key", OpenMeteo.parsePlaces("{\"generationtime_ms\":0.1}").isEmpty());

        System.out.println();
    }
}

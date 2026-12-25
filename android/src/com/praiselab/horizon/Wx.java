package com.praiselab.horizon;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/** The weather of one place now, as Open-Meteo gives it. */
final class Wx {
    /** Older than this it is not today's weather any more. */
    static final long KEEP = 2 * 3600_000L;

    String text = "", detail = "", units = "";
    int glyph;
    boolean day = true;
    long time;

    static String url(double lat, double lon, String units) {
        return String.format(Locale.ROOT,
                "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto&temperature_unit=%s",
                lat, lon, "F".equals(units) ? "fahrenheit" : "celsius");
    }

    static Wx read(String body, String units) throws JSONException {
        JSONObject all = new JSONObject(body), c = all.getJSONObject("current"), d = all.optJSONObject("daily");
        Wx w = new Wx();
        int code = c.optInt("weather_code");
        w.day = c.optInt("is_day", 1) == 1;
        w.glyph = glyph(code, w.day);
        w.text = Math.round(c.getDouble("temperature_2m")) + "\u00b0";
        w.detail = condition(code, w.day);
        JSONArray hi = d == null ? null : d.optJSONArray("temperature_2m_max"), lo = d == null ? null : d.optJSONArray("temperature_2m_min");
        if (hi != null && lo != null) w.detail += "  H:" + Math.round(hi.getDouble(0)) + "\u00b0  L:" + Math.round(lo.getDouble(0)) + "\u00b0";
        w.units = units;
        w.time = System.currentTimeMillis();
        return w;
    }

    String save() { return time + "|" + units + "|" + glyph + "|" + (day ? 1 : 0) + "|" + text + "|" + detail; }

    /** What save() kept, if it is still about right and in these units; else null. */
    static Wx saved(String s, String units) {
        String[] p = s.split("\\|", 6);
        if (p.length != 6 || !p[1].equals(units)) return null;
        Wx w = new Wx();
        try {
            w.time = Long.parseLong(p[0]);
            w.glyph = Integer.parseInt(p[2]);
        } catch (NumberFormatException e) { return null; }
        w.units = units;
        w.day = p[3].equals("1");
        w.text = p[4];
        w.detail = p[5];
        return w.old() ? null : w;
    }

    boolean old() { return Math.abs(System.currentTimeMillis() - time) > KEEP; }

    private static int glyph(int code, boolean day) {
        return code == 0 ? (day ? Glyph.SUN : Glyph.MOON)
                : code <= 2 ? (day ? WeatherIcon.PARTLY_DAY : WeatherIcon.PARTLY_NIGHT)
                : code == 45 || code == 48 ? WeatherIcon.FOG
                : code >= 95 ? Glyph.FLASH
                : (code >= 71 && code <= 77) || code == 85 || code == 86 ? WeatherIcon.SNOW
                : (code >= 51 && code <= 67) || (code >= 80 && code <= 82) ? Glyph.RAIN : Glyph.CLOUD;
    }

    /** WMO weather code in plain words. */
    private static String condition(int c, boolean day) {
        if (c == 0) return day ? "Sunny" : "Clear";
        if (c <= 2) return "Partly cloudy";
        if (c == 3) return "Cloudy";
        if (c == 45 || c == 48) return "Fog";
        if (c >= 51 && c <= 57) return "Drizzle";
        if (c >= 61 && c <= 67) return "Rain";
        if (c >= 71 && c <= 77) return "Snow";
        if (c >= 80 && c <= 82) return "Showers";
        if (c >= 85 && c <= 86) return "Snow showers";
        if (c >= 95) return "Thunderstorms";
        return "Cloudy";
    }
}

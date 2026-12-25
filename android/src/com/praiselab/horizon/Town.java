package com.praiselab.horizon;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A town with its place on the map, for the weather in a second city (the clock's cities are time zones: see Cities).
 * The large ones of every country come with the app (assets/cities.txt); any other is looked up at Open-Meteo.
 * The chosen one is kept in "wx2" as "IN|Delhi|region|28.65|77.23".
 */
final class Town {
    final String cc, name, region;
    final double lat, lon;
    private final String words, plain;

    Town(String cc, String name, String region, double lat, double lon) {
        this.cc = cc;
        this.name = name.replace('|', ' ').trim();
        this.region = region.replace('|', ' ').trim();
        this.lat = lat;
        this.lon = lon;
        plain = Cities.plain(this.name).trim();
        words = " " + (plain + " " + ALSO.getOrDefault(cc + " " + plain, "") + " " + Cities.plain(this.region.replaceAll("(?i)\\b(parish|province|region|district|municipality|governorate|county)\\b", "") + " " + country()) + " " + ALIAS.getOrDefault(cc, "")).trim();
    }

    static Town parse(String s) {
        String[] p = s.split("\\|", -1);
        if (p.length != 5) return null;
        try { return new Town(p[0], p[1], p[2], Double.parseDouble(p[3]), Double.parseDouble(p[4])); }
        catch (NumberFormatException e) { return null; }
    }

    static Town chosen(SharedPreferences sp) { return parse(sp.getString("wx2", "")); }

    @Override public String toString() { return cc + "|" + name + "|" + region + "|" + String.format(Locale.ROOT, "%.2f|%.2f", lat, lon); }

    String country() { return new Locale("", cc).getDisplayCountry(); }

    /** "Madhya Pradesh, India": which of the towns of this name it is. */
    String where() {
        String c = country(), r = Cities.plain(region).trim(), n = Cities.plain(name).trim();
        if (r.isEmpty() || r.equals(n) || r.equals(Cities.plain(c).trim())) return c;
        return region + ", " + c;
    }

    /** The same town, whether from the app's own list or looked up. */
    boolean same(Town t) {
        return cc.equals(t.cc) && Math.abs(lat - t.lat) < 0.15 && Math.abs(lon - t.lon) < 0.15 && Cities.plain(name).equals(Cities.plain(t.name));
    }

    /** Whether this is another name of the town ("bangalore" for Bengaluru). */
    private boolean also(String typed) { return (" " + ALSO.getOrDefault(cc + " " + plain, "")).contains(" " + typed); }

    // ---------- the towns that come with the app ----------

    /** Older and local names of the app's own towns, in plain lower case. */
    private static final Map<String, String> ALSO = new HashMap<>();
    static {
        String[] a = {"IN bengaluru", "bangalore", "IN mumbai", "bombay", "IN kolkata", "calcutta", "IN chennai", "madras", "IN gurugram", "gurgaon", "IN mysuru", "mysore", "IN thiruvananthapuram", "trivandrum", "IN kochi", "cochin",
                "IN pune", "poona", "IN visakhapatnam", "vizag", "IN vadodara", "baroda", "IN varanasi", "banaras benares kashi", "IN panaji", "goa panjim", "IN jalandhar", "jullundur",
                "UA kyiv", "kiev", "UA odesa", "odessa", "UA kharkiv", "kharkov", "VN ho chi minh city", "saigon", "CN beijing", "peking", "CN guangzhou", "canton", "MM yangon", "rangoon", "KZ astana", "nur sultan",
                "DE cologne", "koln koeln", "DE munich", "munchen muenchen", "DE nuremberg", "nurnberg", "DE hanover", "hannover", "AT vienna", "wien", "CH geneva", "geneve genf", "CH lucerne", "luzern", "ES seville", "sevilla",
                "IT rome", "roma", "IT milan", "milano", "IT naples", "napoli", "IT turin", "torino", "IT florence", "firenze", "IT venice", "venezia", "IT genoa", "genova", "PT lisbon", "lisboa", "CZ prague", "praha", "PL warsaw", "warszawa",
                "DK copenhagen", "kobenhavn", "DK aarhus", "arhus", "SE gothenburg", "goteborg", "BE brussels", "bruxelles brussel", "BE antwerp", "antwerpen", "BE ghent", "gent", "BE bruges", "brugge", "NL the hague", "den haag", "GR athens", "athina",
                "RU moscow", "moskva", "RO bucharest", "bucuresti", "RS belgrade", "beograd", "TR istanbul", "constantinople", "MA marrakesh", "marrakech", "MA fes", "fez", "ZA port elizabeth", "gqeberha", "SA mecca", "makkah", "SA medina", "madinah",
                "US new york", "nyc", "US los angeles", "la", "US washington", "dc", "US san francisco", "sf", "US st louis", "saint louis", "MX mexico city", "cdmx", "PH manila", "metro manila", "MO macao", "macau"};
        for (int i = 0; i < a.length; i += 2) ALSO.put(a[i], a[i + 1]);
    }


    /** Other names people type for a country, in plain lower case. */
    private static final Map<String, String> ALIAS = new HashMap<>();
    static {
        String[] a = {"US", "usa us america united states of america", "GB", "uk great britain", "AE", "uae emirates", "KR", "korea south korea", "KP", "korea north korea", "CZ", "czech republic",
                "TR", "turkey turkiye", "CI", "ivory coast", "MM", "burma", "NL", "holland", "CD", "congo", "CG", "congo", "SZ", "swaziland", "MK", "macedonia", "CV", "cape verde", "HK", "hong kong", "MO", "macau macao", "TL", "east timor"};
        for (int i = 0; i < a.length; i += 2) ALIAS.put(a[i], a[i + 1]);
    }

    private static final String[] FIRST = {"IN|Delhi", "IN|Mumbai", "IN|Bengaluru", "US|New York", "US|San Francisco", "US|Chicago", "GB|London", "FR|Paris", "DE|Berlin", "AE|Dubai", "SG|Singapore", "JP|Tokyo", "AU|Sydney", "CA|Toronto"};
    private static volatile List<Town> own;
    /** Every country by its plain names. */
    private static volatile Map<String, String> countries;

    /** Reads the app's own list; takes a moment the first time: not on the main thread. */
    static synchronized void load(android.content.Context c) {
        if (own != null) return;
        try (InputStream in = c.getAssets().open("cities.txt")) { load(in); } catch (Exception e) { own = new ArrayList<>(); }
    }

    static synchronized void load(InputStream in) throws java.io.IOException {
        Map<String, String> m = new HashMap<>();
        for (String cc : Locale.getISOCountries()) {
            Locale l = new Locale("", cc);
            m.put(Cities.plain(l.getDisplayCountry()).trim(), cc);
            m.putIfAbsent(Cities.plain(l.getDisplayCountry(Locale.ENGLISH)).trim(), cc);
        }
        String[] a = {"usa", "US", "us", "US", "america", "US", "united states of america", "US", "uk", "GB", "great britain", "GB", "uae", "AE", "emirates", "AE", "korea", "KR", "south korea", "KR", "north korea", "KP", "czech republic", "CZ",
                "turkey", "TR", "turkiye", "TR", "ivory coast", "CI", "burma", "MM", "myanmar", "MM", "holland", "NL", "congo", "CD", "swaziland", "SZ", "macedonia", "MK", "cape verde", "CV", "hong kong", "HK", "macau", "MO", "macao", "MO", "east timor", "TL"};
        for (int i = 0; i < a.length; i += 2) m.put(a[i], a[i + 1]);
        countries = m;
        List<Town> out = new ArrayList<>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        for (String s; (s = r.readLine()) != null; ) { Town t = parse(s); if (t != null) out.add(t); }
        own = out;
    }

    static boolean ready() { return own != null; }

    /** Shown before you type. */
    static List<Town> first() {
        List<Town> out = new ArrayList<>();
        if (own != null) for (String f : FIRST) for (Town t : own) if (f.equals(t.cc + "|" + t.name)) { out.add(t); break; }
        return out;
    }

    /** The country these words name, or null. */
    static String countryOf(String typed) { return countries == null ? null : countries.get(Cities.plain(typed).trim()); }

    /** The app's own towns for what was typed: a country's large cities, or else those whose name, region or country has words starting with it. */
    static List<Town> find(String typed) {
        List<Town> a = new ArrayList<>(), b = new ArrayList<>();
        if (own == null) return a;
        String whole = Cities.plain(typed).trim(), cc = countryOf(typed);
        if (whole.isEmpty()) return a;
        String[] q = whole.split(" ");
        for (Town t : own) {
            if (cc != null) { if (t.cc.equals(cc)) a.add(t); continue; }
            boolean ok = true;
            for (String w : q) if (!t.words.contains(" " + w)) { ok = false; break; }
            if (ok) ((" " + t.plain).contains(" " + whole) || t.also(whole) ? a : b).add(t);
        }
        a.addAll(b);
        return a.size() > 60 ? new ArrayList<>(a.subList(0, 60)) : a;
    }

    // ---------- every other town ----------

    /** One question to Open-Meteo: a name, the country it must be in (or ""), and words its region or country must have (or ""). */
    static final class Ask {
        final String name, cc, in;
        Ask(String name, String cc, String in) { this.name = name; this.cc = cc; this.in = in; }

        String url() {
            return "https://geocoding-api.open-meteo.com/v1/search?name=" + android.net.Uri.encode(name) + "&count=" + (in.isEmpty() ? 30 : 100)
                    + "&language=en&format=json" + (cc.isEmpty() ? "" : "&countryCode=" + cc);
        }

        List<Town> read(String body) throws JSONException {
            List<Town> out = new ArrayList<>();
            JSONArray r = new JSONObject(body).optJSONArray("results");
            for (int i = 0; r != null && i < r.length(); i++) {
                JSONObject o = r.getJSONObject(i);
                String c = o.optString("country_code");
                if (!o.optString("feature_code").startsWith("PPL") || c.length() != 2) continue; // countries, parks, airports
                Town t = new Town(c, o.optString("name"), o.optString("admin1"), o.getDouble("latitude"), o.getDouble("longitude"));
                if (inside(t)) out.add(t);
            }
            return out;
        }

        boolean inside(Town t) {
            if (in.isEmpty()) return true;
            String w = " " + Cities.plain(t.region + " " + t.country()) + " " + ALIAS.getOrDefault(t.cc, "");
            for (String s : in.split(" ")) if (!w.contains(" " + s)) return false;
            return true;
        }

        @Override public String toString() { return name + "/" + cc + "/" + in; }
    }

    /**
     * What to look up for "Rewa", "Rewa, India", "paris france", "india rewa" or "springfield illinois": the best guess
     * first, at most three. Nothing for a country alone: its cities are in the app.
     */
    static List<Ask> asks(String typed) {
        List<Ask> out = new ArrayList<>();
        int comma = typed.indexOf(',');
        if (comma > 0) {
            String name = typed.substring(0, comma).trim(), in = Cities.plain(typed.substring(comma + 1)).trim(), cc = countryOf(in);
            if (name.length() >= 2) out.add(new Ask(name, cc == null ? "" : cc, cc == null ? in : ""));
            return out;
        }
        String s = typed.trim().replaceAll("\\s+", " ");
        if (s.length() < 2 || countryOf(s) != null && !find(s).isEmpty()) return out;
        out.add(new Ask(s, "", ""));
        String[] w = s.split(" ");
        if (w.length < 2) return out;
        for (int k = w.length - 1; k > 0; k--) { // the longest country name first
            String cc = countryOf(join(w, w.length - k, w.length));
            if (cc != null) { add(out, new Ask(join(w, 0, w.length - k), cc, "")); return out; }
            cc = countryOf(join(w, 0, k));
            if (cc != null) { add(out, new Ask(join(w, k, w.length), cc, "")); return out; }
        }
        String last = Cities.plain(w[w.length - 1]).trim();
        if (last.length() >= 2) add(out, new Ask(join(w, 0, w.length - 1), "", last));
        return out;
    }

    private static void add(List<Ask> out, Ask a) { if (a.name.length() >= 2) out.add(a); }

    private static String join(String[] w, int from, int to) { return String.join(" ", Arrays.copyOfRange(w, from, to)); }
}

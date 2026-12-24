package com.praiselab.horizon;

import android.content.SharedPreferences;
import android.text.format.DateFormat;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The cities of the clock card. Chosen ones are kept in "zone2", one per line, as a time zone id with the city's name
 * after a bar when it is not the zone's own ("America/Los_Angeles|Seattle"). Before 2.4.3 it held a single id.
 */
final class Cities {
    static final int MAX = 3; // what the square card has room for under the time and the next event

    final String zone, name, country;
    private final String words;

    private Cities(String zone, String name, String country) {
        this.zone = zone; this.name = name; this.country = country;
        words = " " + plain(name + " " + country + " " + zone.replace('/', ' ').replace('_', ' '));
    }

    static List<Cities> chosen(SharedPreferences sp) {
        List<Cities> out = new ArrayList<>();
        for (String s : sp.getString("zone2", "Asia/Kolkata").split("\n")) {
            int bar = s.indexOf('|');
            String id = bar < 0 ? s : s.substring(0, bar);
            if (!id.isEmpty() && out.size() < MAX) out.add(new Cities(id, bar < 0 ? GlanceView.cityOf(id) : s.substring(bar + 1), ""));
        }
        return out;
    }

    static String join(List<Cities> l) {
        StringBuilder b = new StringBuilder();
        for (Cities c : l) b.append(b.length() == 0 ? "" : "\n").append(c.zone).append(c.name.equals(GlanceView.cityOf(c.zone)) ? "" : "|" + c.name);
        return b.toString();
    }

    boolean same(Cities c) { return zone.equals(c.zone) && name.equals(c.name); }

    /** "2:49 AM  Tomorrow": the time there, and the day when it is another one than here. */
    String time(android.content.Context x) {
        TimeZone tz = TimeZone.getTimeZone(zone);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(DateFormat.is24HourFormat(x) ? "H:mm" : "h:mm a", Locale.getDefault());
        f.setTimeZone(tz);
        int diff = Calendar.getInstance(tz).get(Calendar.DAY_OF_YEAR) - Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if (Math.abs(diff) > 1) diff = -Integer.signum(diff); // across New Year
        return f.format(new Date()) + (diff > 0 ? "  Tomorrow" : diff < 0 ? "  Yesterday" : "");
    }

    // ---------- the list to choose from ----------

    /** Shown before you type. */
    private static final String[] FIRST = {"Asia/Kolkata|India|IN", "Europe/London|London|GB", "America/New_York|New York|US", "America/Los_Angeles|Los Angeles|US", "America/Chicago|Chicago|US", "America/Denver|Denver|US", "Europe/Paris|Paris|FR", "Europe/Berlin|Berlin|DE",
            "Asia/Dubai|Dubai|AE", "Asia/Singapore|Singapore|SG", "Asia/Hong_Kong|Hong Kong|HK", "Asia/Shanghai|Shanghai|CN", "Asia/Tokyo|Tokyo|JP", "Asia/Seoul|Seoul|KR", "Australia/Sydney|Sydney|AU", "UTC|UTC|"};
    /** Large cities that share another city's time zone, so Android's own list doesn't name them. */
    private static final String[] MORE = {"Asia/Kolkata|Mumbai,Delhi,New Delhi,Bengaluru,Bangalore,Hyderabad,Chennai,Kolkata,Pune,Ahmedabad,Chandigarh,Jaipur,Lucknow,Amritsar,Kochi,Goa|IN",
            "America/Los_Angeles|San Francisco,San Jose,San Diego,Seattle,Portland,Las Vegas,Sacramento,Berkeley,Pasadena|US",
            "America/Denver|Boulder,Colorado Springs,Fort Collins,Salt Lake City,Albuquerque,Santa Fe|US",
            "America/Chicago|Houston,Dallas,Austin,San Antonio,Minneapolis,St. Louis,New Orleans,Nashville,Kansas City,Milwaukee|US",
            "America/New_York|Boston,Washington DC,Philadelphia,Pittsburgh,Atlanta,Miami,Orlando,Charlotte,College Park,Baltimore,Cleveland,Ann Arbor|US",
            "America/Toronto|Montreal,Ottawa,Quebec City|CA", "America/Edmonton|Calgary|CA", "America/Sao_Paulo|Rio de Janeiro,Brasilia|BR", "America/Mexico_City|Guadalajara|MX",
            "Europe/London|Edinburgh,Manchester,Cambridge,Oxford,Birmingham,Glasgow|GB", "Europe/Berlin|Munich,Frankfurt,Hamburg,Cologne,Stuttgart|DE", "Europe/Paris|Lyon,Marseille,Nice|FR",
            "Europe/Madrid|Barcelona,Valencia,Seville|ES", "Europe/Rome|Milan,Florence,Venice,Naples|IT", "Europe/Zurich|Geneva,Bern,Lausanne|CH", "Europe/Amsterdam|Rotterdam,Delft,The Hague|NL",
            "Asia/Shanghai|Beijing,Shenzhen,Guangzhou,Hangzhou,Chengdu,Wuhan|CN", "Asia/Tokyo|Osaka,Kyoto,Yokohama,Nagoya,Sapporo|JP", "Asia/Seoul|Busan,Daejeon|KR", "Asia/Dubai|Abu Dhabi,Sharjah|AE",
            "Asia/Karachi|Lahore,Islamabad|PK", "Asia/Jerusalem|Tel Aviv,Haifa|IL", "Asia/Ho_Chi_Minh|Hanoi|VN", "Asia/Riyadh|Jeddah,Mecca|SA", "Australia/Sydney|Canberra|AU", "Pacific/Auckland|Wellington,Christchurch|NZ", "Africa/Johannesburg|Cape Town,Durban,Pretoria|ZA"};

    private static volatile List<Cities> all;

    private static String country(String cc) { return cc.length() != 2 ? "" : new Locale("", cc).getDisplayCountry(); }

    static List<Cities> first() {
        List<Cities> out = new ArrayList<>();
        for (String s : FIRST) { String[] p = s.split("\\|", -1); out.add(new Cities(p[0], p[1], p[1].equals(country(p[2])) ? "" : country(p[2]))); }
        return out;
    }

    /** Every city Android has a time zone for, and the large ones above. Takes a moment the first time: not on the main thread. */
    static synchronized void load() {
        if (all != null) return;
        List<Cities> out = first();
        for (String s : MORE) { String[] p = s.split("\\|"); for (String n : p[1].split(",")) out.add(new Cities(p[0], n, country(p[2]))); }
        try {
            android.icu.text.TimeZoneNames names = android.icu.text.TimeZoneNames.getInstance(Locale.getDefault());
            for (String id : android.icu.util.TimeZone.getAvailableIDs(android.icu.util.TimeZone.SystemTimeZoneType.CANONICAL_LOCATION, null, null)) {
                String n = names.getExemplarLocationName(id), cc = android.icu.util.TimeZone.getRegion(id);
                Cities c = new Cities(id, n != null ? n : GlanceView.cityOf(id), country(cc));
                boolean known = false;
                for (Cities o : out) if (plain(o.name).equals(plain(c.name)) && o.country.equals(c.country) || o.zone.equals(c.zone) && o.name.equals(c.name)) { known = true; break; }
                if (!known) out.add(c);
            }
        } catch (Exception ignored) { }
        all = out;
    }

    static boolean ready() { return all != null; }

    /** The cities whose name, country or zone has words starting with what was typed; names first. */
    static List<Cities> find(String typed) {
        String[] q = plain(typed).trim().split("\\s+");
        List<Cities> a = new ArrayList<>(), b = new ArrayList<>();
        String whole = plain(typed).trim();
        for (Cities c : all != null ? all : first()) {
            boolean ok = true;
            for (String w : q) if (!c.words.contains(" " + w)) { ok = false; break; }
            if (ok) (plain(c.name).startsWith(whole) ? a : b).add(c);
        }
        a.addAll(b);
        return a.size() > 40 ? a.subList(0, 40) : a;
    }

    private static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ");
    }
}

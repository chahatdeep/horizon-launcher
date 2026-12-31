package com.praiselab.horizon;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which apps you open around this time of day, for the suggestions on Home. It counts from the phone's own app usage when
 * Usage access is allowed, else from what you open in Horizon. Everything stays on the phone.
 */
final class Habits {
    private static final int KEEP = 600;
    private static final long DAY = 86400000L;

    private Habits() { }

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("habits", Context.MODE_PRIVATE); }

    /** An app was opened from Horizon: minutes since 1970 and its package, one per line, newest last. */
    static synchronized void note(Context c, String key) {
        int cut = key.indexOf('/');
        if (cut <= 0) return;
        String[] old = sp(c).getString("log", "").split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, old.length - KEEP + 1); i < old.length; i++) if (!old[i].isEmpty()) b.append(old[i]).append('\n');
        b.append(System.currentTimeMillis() / 60000).append(' ').append(key, 0, cut);
        sp(c).edit().putString("log", b.toString()).apply();
    }

    /** How much each package belongs to this moment. Reads up to ten days of events: not for the main thread. */
    static Map<String, Double> scores(Context c) {
        long now = System.currentTimeMillis();
        Map<String, Double> out = new HashMap<>();
        int n = 0;
        if (Usage.systemAllowed(c)) try {
            UsageEvents ev = c.getSystemService(UsageStatsManager.class).queryEvents(now - 10 * DAY, now);
            UsageEvents.Event e = new UsageEvents.Event();
            String last = "";
            while (ev != null && ev.getNextEvent(e)) {
                if (e.getEventType() != UsageEvents.Event.ACTIVITY_RESUMED) continue;
                String p = e.getPackageName();
                if (p.equals(last)) continue; // the next screen of the same app
                last = p;
                add(out, p, e.getTimeStamp(), now);
                n++;
            }
        } catch (Exception ignored) { }
        if (n >= 30) return out;
        out.clear();
        for (String s : sp(c).getString("log", "").split("\n")) {
            int cut = s.indexOf(' ');
            if (cut > 0) try { add(out, s.substring(cut + 1), Long.parseLong(s.substring(0, cut)) * 60000, now); } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /** Counts more the closer it was to this time of day, the more recent it is, and on the same kind of day. */
    private static void add(Map<String, Double> m, String pkg, long at, long now) {
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance();
        a.setTimeInMillis(at);
        b.setTimeInMillis(now);
        double d = Math.abs(minute(a) - minute(b)) / 60.0;
        d = Math.min(d, 24 - d);
        double w = (0.08 + Math.exp(-d * d / 4.5)) * Math.exp(-(now - at) / (double) DAY / 6) * (weekend(a) == weekend(b) ? 1 : 0.5);
        m.merge(pkg, w, Double::sum);
    }

    private static int minute(Calendar k) { return k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE); }
    private static boolean weekend(Calendar k) { int d = k.get(Calendar.DAY_OF_WEEK); return d == Calendar.SATURDAY || d == Calendar.SUNDAY; }

    static List<String> ranked(Map<String, Double> m) {
        List<String> out = new ArrayList<>(m.keySet());
        out.sort((a, b) -> Double.compare(m.get(b), m.get(a)));
        return out;
    }
}

package com.praiselab.horizon;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** A short wait before the apps you chose, with an easy way out. Only for apps opened from Horizon. */
final class Pause {
    static final String[] WHENS = {"always", "focus", "work"}, WHEN_NAMES = {"Always", "While a Focus mode is on", "Weekdays 9 to 5"};
    private static final long GRACE = 5 * 60000L; // straight back into an app you just let through: no second wait
    private static final int HABIT = 8;
    private static final Map<String, Long> let = new HashMap<>();

    private Pause() { }

    static Set<String> apps(SharedPreferences sp) { return new HashSet<>(sp.getStringSet("pauseApps", Collections.emptySet())); }

    static void set(SharedPreferences sp, String key, boolean on) {
        Set<String> s = apps(sp);
        if (on) s.add(key); else s.remove(key);
        sp.edit().putStringSet("pauseApps", s).remove("pauseRun:" + key).apply();
    }

    static String when(SharedPreferences sp) { return sp.getString("pauseWhen", "always"); }
    static int seconds(SharedPreferences sp) { try { return Integer.parseInt(sp.getString("pauseSecs", "5")); } catch (Exception e) { return 5; } }

    static boolean due(Context c, SharedPreferences sp, String key) {
        if (!sp.getStringSet("pauseApps", Collections.emptySet()).contains(key)) return false;
        Long at = let.get(key);
        if (at != null && SystemClock.elapsedRealtime() - at < GRACE) return false;
        String w = when(sp);
        if ("focus".equals(w)) return !Focus.on(c).isEmpty();
        if ("work".equals(w)) {
            Calendar k = Calendar.getInstance();
            int d = k.get(Calendar.DAY_OF_WEEK), h = k.get(Calendar.HOUR_OF_DAY);
            return d != Calendar.SATURDAY && d != Calendar.SUNDAY && h >= 9 && h < 17;
        }
        return true;
    }

    /** You went in, or turned back; true when you have gone in every time lately, so the wait does nothing for you. */
    static void answered(SharedPreferences sp, String key, boolean open) {
        if (open) let.put(key, SystemClock.elapsedRealtime());
        sp.edit().putInt("pauseRun:" + key, open ? sp.getInt("pauseRun:" + key, 0) + 1 : 0).apply();
    }

    static boolean useless(SharedPreferences sp, String key) { return sp.getInt("pauseRun:" + key, 0) >= HABIT; }
}

package com.praiselab.horizon;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.Calendar;

/**
 * Focus modes: one at a time, each with its own length, how quiet the phone gets (Android's Do Not Disturb), whether
 * Home hides its badges, and an app to open. Kept apart from Horizon's settings: a change here never rebuilds Home.
 */
final class Focus {
    static final String[] IDS = {"dnd", "sleep", "work", "sport", "create"};
    static final String[] NAMES = {"Do Not Disturb", "Sleep", "Work", "Workout", "Creativity"};
    static final String[] LINES = {"Only people you allow get through", "Relax and get some rest", "Get things done", "Move without interruptions", "Make something"};
    static final int[] GLYPHS = {Glyph.MOON, Glyph.BED, Glyph.CASE, Glyph.DUMBBELL, Glyph.BRUSH};

    static final String[] LENGTHS = {"0", "30", "60", "120", "240", "morning"};
    static final String[] LENGTH_NAMES = {"Until I turn it off", "30 minutes", "1 hour", "2 hours", "4 hours", "Until 7 in the morning"};
    static final String[] LEVELS = {"priority", "alarms", "none", "off"};
    static final String[] LEVEL_NAMES = {"Only people you allow", "Alarms only", "Total silence", "Leave sound as it is"};

    /** Home shows no badges or message previews while a mode asks for that. */
    static volatile boolean quiet;

    private Focus() { }

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("focus", Context.MODE_PRIVATE); }

    static int index(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return -1;
    }

    static String length(Context c, String id) { return sp(c).getString("len_" + id, "sleep".equals(id) ? "morning" : "0"); }
    static String level(Context c, String id) { return sp(c).getString("level_" + id, "sleep".equals(id) ? "alarms" : "priority"); }
    static boolean hides(Context c, String id) { return sp(c).getBoolean("hide_" + id, !"dnd".equals(id)); }
    static String app(Context c, String id) { return sp(c).getString("app_" + id, ""); }
    static void set(Context c, String key, Object v) {
        SharedPreferences.Editor e = sp(c).edit();
        if (v instanceof Boolean) e.putBoolean(key, (Boolean) v); else e.putString(key, String.valueOf(v));
        e.apply();
    }

    /** The mode that is on, or "". */
    static String on(Context c) { return sp(c).getString("on", ""); }
    static long until(Context c) { return sp(c).getLong("until", 0); }
    static long since(Context c) { return sp(c).getLong("since", 0); }

    static boolean allowed(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    static boolean needsAccess(Context c, String id) { return !"off".equals(level(c, id)) && !allowed(c); }

    static void start(Context c, String id) {
        long now = System.currentTimeMillis(), end = 0;
        String len = length(c, id);
        if ("morning".equals(len)) {
            Calendar k = Calendar.getInstance();
            if (k.get(Calendar.HOUR_OF_DAY) >= 7) k.add(Calendar.DAY_OF_MONTH, 1);
            k.set(Calendar.HOUR_OF_DAY, 7); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
            end = k.getTimeInMillis();
        } else if (!"0".equals(len)) end = now + Long.parseLong(len) * 60000L;
        sp(c).edit().putString("on", id).putLong("since", now).putLong("until", end).remove("wants").apply();
        filter(c, level(c, id));
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(alarm(c));
        if (end > 0) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, alarm(c));
        load(c);
    }

    /** An option of the mode that is on was changed. */
    static void changed(Context c, String key) {
        String id = on(c);
        if (key.startsWith("len_")) start(c, id);
        else if (key.startsWith("level_")) { sp(c).edit().putLong("since", System.currentTimeMillis()).apply(); filter(c, level(c, id)); }
        load(c);
    }

    static void stop(Context c) {
        String id = on(c);
        sp(c).edit().putString("on", "").putLong("until", 0).apply();
        c.getSystemService(AlarmManager.class).cancel(alarm(c));
        if (!id.isEmpty() && !"off".equals(level(c, id))) filter(c, "off");
        load(c);
    }

    private static void filter(Context c, String level) {
        if (!allowed(c)) return;
        int f = "priority".equals(level) ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                : "alarms".equals(level) ? NotificationManager.INTERRUPTION_FILTER_ALARMS
                : "none".equals(level) ? NotificationManager.INTERRUPTION_FILTER_NONE : NotificationManager.INTERRUPTION_FILTER_ALL;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        MAIN.removeCallbacksAndMessages(null);
        int now = nm.getCurrentInterruptionFilter();
        try {
            if (now == f) return;
            if (f == NotificationManager.INTERRUPTION_FILTER_ALL || now <= NotificationManager.INTERRUPTION_FILTER_ALL) { nm.setInterruptionFilter(f); return; }
            // from one kind of quiet to another: Android gives the ringer back only when Do Not Disturb ends in between
            // (straight from "alarms only" to another kind, the phone stayed silent for good)
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
            MAIN.postDelayed(() -> { try { nm.setInterruptionFilter(f); } catch (Exception ignored) { } }, 500);
        } catch (Exception ignored) { }
    }

    /** Holds only the second half of a change of quiet; any newer change drops it. */
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());

    static boolean silent(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.getCurrentInterruptionFilter() > NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    /** Ends a mode whose time is up, or whose Do Not Disturb was turned off elsewhere (quick settings, a schedule). */
    static void check(Context c) {
        String id = on(c);
        if (!id.isEmpty()) {
            long now = System.currentTimeMillis(), end = until(c);
            if (end > 0 && now >= end) stop(c);
            else if (!"off".equals(level(c, id)) && now - since(c) > 3000 && !silent(c)) stop(c);
        }
        load(c);
    }

    static void load(Context c) { String id = on(c); quiet = !id.isEmpty() && hides(c, id); }

    private static PendingIntent alarm(Context c) {
        return PendingIntent.getBroadcast(c, 41, new Intent(c, End.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The end of a timed mode, also when Horizon is not on screen. */
    public static final class End extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            check(c);
            if (Launcher.current != null) Launcher.current.focusChanged();
        }
    }
}

package com.praiselab.horizon;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Focus modes: one at a time, each with its own length, how quiet the phone gets (Android's Do Not Disturb), whether
 * Home hides its badges, and an app to open. Kept apart from Horizon's settings: a change here never rebuilds Home.
 */
final class Focus {
    static final String[] IDS = {"dnd", "sleep", "work", "sport", "create"};
    static final String[] NAMES = {"Do Not Disturb", "Sleep", "Work", "Workout", "Creativity"};
    static final int[] GLYPHS = {Glyph.MOON, Glyph.BED, Glyph.CASE, Glyph.DUMBBELL, Glyph.BRUSH};

    static final String[] LENGTHS = {"0", "30", "60", "120", "240", "evening", "morning"};
    static final String[] LENGTH_NAMES = {"Until I turn it off", "30 minutes", "1 hour", "2 hours", "4 hours", "Until 6 in the evening", "Until 7 in the morning"};
    static final String[] LEVELS = {"priority", "alarms", "none", "off"};
    static final String[] LEVEL_NAMES = {"Only people you allow", "Alarms only", "Total silence", "Sound stays on"};

    /** Home shows no badges or message previews while a mode asks for that. */
    static volatile boolean quiet;

    private Focus() { }

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("focus", Context.MODE_PRIVATE); }

    static int index(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return -1;
    }

    static String length(Context c, String id) { return sp(c).getString("len_" + id, "sleep".equals(id) ? "morning" : "work".equals(id) ? "evening" : "0"); }
    static String level(Context c, String id) { return sp(c).getString("level_" + id, "sleep".equals(id) || "create".equals(id) ? "alarms" : "sport".equals(id) ? "off" : "priority"); }
    static boolean dims(Context c, String id) { return sp(c).getBoolean("dim_" + id, "sleep".equals(id)); }

    /** What a mode does, in a few words: read from its options, so it is always true. */
    static String line(Context c, String id) {
        String lv = level(c, id), len = length(c, id);
        String s = "priority".equals(lv) ? "People you allow" : "alarms".equals(lv) ? "Alarms only" : "none".equals(lv) ? "Total silence" : "Sound on";
        if (dims(c, id) && Settings.System.canWrite(c)) s += ", dim screen";
        if ("morning".equals(len)) s += ", until 7 AM";
        else if ("evening".equals(len)) s += ", until 6 PM";
        else if (!"0".equals(len)) for (int i = 0; i < LENGTHS.length; i++) if (LENGTHS[i].equals(len)) s += ", " + LENGTH_NAMES[i];
        return s;
    }

    /** The apps a mode suggests until you choose: the first installed one of each group. */
    private static final String[][] SLEEP = {{"com.google.android.deskclock", "com.sec.android.app.clockpackage"}, {"com.spotify.music", "com.google.android.apps.youtube.music"},
            {"com.audible.application", "com.amazon.kindle"}, {"com.calm.android", "com.getsomeheadspace.android"}};
    private static final String[][] WORK = {{"com.microsoft.office.outlook", "com.google.android.gm"}, {"com.google.android.calendar", "com.samsung.android.calendar"},
            {"com.Slack", "com.microsoft.teams"}, {"notion.id", "com.google.android.keep", "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs"}};
    private static final String[][] SPORT = {{"com.spotify.music", "com.google.android.apps.youtube.music"}, {"com.sec.android.app.shealth", "com.fitbit.FitbitMobile", "com.google.android.apps.fitness", "com.strava"},
            {"com.google.android.apps.maps"}, {"com.google.android.deskclock", "com.sec.android.app.clockpackage"}};
    private static final String[][] CREATE = {{"com.sec.android.app.camera", "com.google.android.GoogleCamera", "com.android.camera2"}, {"com.samsung.android.app.notes", "com.google.android.keep"},
            {"com.google.android.apps.photos", "com.sec.android.gallery3d"}, {"com.adobe.lrmobile", "com.canva.editor", "com.google.android.youtube"}};
    static final int MAX_APPS = 4;

    static List<Apps.App> apps(Context c, Apps all, String id) {
        List<Apps.App> out = new ArrayList<>();
        String own = sp(c).getString("apps_" + id, null);
        if (own != null) {
            for (String k : own.split("\n")) { Apps.App a = all.get(k); if (a != null && out.size() < MAX_APPS) out.add(a); }
            return out;
        }
        String[][] g = "sleep".equals(id) ? SLEEP : "work".equals(id) ? WORK : "sport".equals(id) ? SPORT : "create".equals(id) ? CREATE : new String[0][];
        for (String[] any : g)
            for (String pkg : any) { Apps.App a = all.first(pkg); if (a != null) { out.add(a); break; } }
        return out;
    }

    /** The low light of a mode that dims; the brightness from before comes back when it ends. */
    private static final int LOW = 6;

    private static void dim(Context c, boolean on) {
        if (!Settings.System.canWrite(c)) return;
        android.content.ContentResolver r = c.getContentResolver();
        try {
            boolean dimmed = sp(c).contains("lightWas");
            if (on && !dimmed) {
                sp(c).edit().putInt("lightWas", Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS, 128))
                        .putInt("lightAuto", Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)).apply();
                Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, LOW);
            } else if (!on && dimmed) {
                // a brightness you set yourself in the meantime stays
                if (Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS, LOW) == LOW) Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, sp(c).getInt("lightWas", 128));
                Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, sp(c).getInt("lightAuto", 0));
                sp(c).edit().remove("lightWas").remove("lightAuto").apply();
            }
        } catch (Exception ignored) { }
    }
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
        begin(c, id);
        String next = sp(c).getString("next_" + id, "");
        if (!next.isEmpty()) Next.set(new Prefs(c).sp, next);
    }

    /** When a mode that began at this moment ends, by the clock where the phone is now (0: it has no end). */
    private static long end(String len, long from) {
        long end = 0;
        if ("morning".equals(len)) {
            Calendar k = Calendar.getInstance();
            k.setTimeInMillis(from);
            if (k.get(Calendar.HOUR_OF_DAY) >= 7) k.add(Calendar.DAY_OF_MONTH, 1);
            k.set(Calendar.HOUR_OF_DAY, 7); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
            end = k.getTimeInMillis();
        } else if ("evening".equals(len)) {
            Calendar k = Calendar.getInstance();
            k.setTimeInMillis(from);
            boolean late = k.get(Calendar.HOUR_OF_DAY) >= 18; // started after six: it ends with the day
            if (late) k.add(Calendar.DAY_OF_MONTH, 1);
            k.set(Calendar.HOUR_OF_DAY, late ? 0 : 18); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
            end = k.getTimeInMillis();
        } else if (!"0".equals(len)) end = from + Long.parseLong(len) * 60000L;
        return end;
    }

    private static void begin(Context c, String id) {
        long now = System.currentTimeMillis(), end = end(length(c, id), now);
        sp(c).edit().putString("on", id).putString("zone", java.util.TimeZone.getDefault().getID()).putString("ran", length(c, id)).putLong("began", now).putLong("since", now).putLong("until", end).remove("wants").apply();
        filter(c, level(c, id));
        dim(c, dims(c, id));
        arm(c, end);
        load(c);
    }

    /** You flew: "until 7 AM" is 7 AM where you are now. */
    private static void moved(Context c) {
        String zone = java.util.TimeZone.getDefault().getID(), was = sp(c).getString("zone", ""), len = sp(c).getString("ran", "");
        if (was.isEmpty() || was.equals(zone)) return;
        SharedPreferences.Editor e = sp(c).edit().putString("zone", zone);
        if ("morning".equals(len) || "evening".equals(len)) {
            long end = end(len, sp(c).getLong("began", since(c)));
            e.putLong("until", end);
            arm(c, end);
        }
        e.apply();
    }

    private static boolean armed;

    /** Wakes the phone when the mode is over (end 0: it has no end). */
    private static void arm(Context c, long end) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        am.cancel(alarm(c));
        if (end > 0) {
            // exact: the ordinary kind may come up to an hour late, and the phone stayed silent that long
            boolean exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, alarm(c));
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end, alarm(c));
        }
        armed = true;
    }

    /** "Dim the screen" was chosen for the mode that is on, and the permission for it came afterwards. */
    static void resumed(Context c) { String id = on(c); if (!id.isEmpty() && dims(c, id)) dim(c, true); }

    /** The options of every mode, without which one is on: what a backup keeps. */
    static boolean option(String key) { return key.matches("(len|level|dim|hide|app|apps|away|next)_.*"); }

    /** An option of the mode that is on was changed. */
    static void changed(Context c, String key) {
        String id = on(c);
        if (key.startsWith("len_")) begin(c, id); // the "Next" line you may have ticked off stays away
        else if (key.startsWith("level_")) { sp(c).edit().putLong("since", System.currentTimeMillis()).apply(); filter(c, level(c, id)); }
        else if (key.startsWith("dim_")) dim(c, dims(c, id));
        load(c);
    }

    static void stop(Context c) {
        String id = on(c);
        sp(c).edit().putString("on", "").putLong("until", 0).apply();
        c.getSystemService(AlarmManager.class).cancel(alarm(c));
        if (!id.isEmpty() && !"off".equals(level(c, id))) filter(c, "off");
        dim(c, false);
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
            moved(c);
            long now = System.currentTimeMillis(), end = until(c);
            if (end > 0 && now >= end) stop(c);
            else if (!"off".equals(level(c, id)) && now - since(c) > 3000 && !silent(c)) stop(c);
            else if (end > 0 && !armed) arm(c, end); // a restart of the phone drops alarms
        } else if (!swept && android.os.Build.VERSION.SDK_INT >= 35 && allowed(c)) {
            // a restart right after a mode ended can bring its Do Not Disturb back. Since Android 15 this ends Horizon's own only
            try { c.getSystemService(NotificationManager.class).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL); } catch (Exception ignored) { }
        }
        swept = true;
        load(c);
    }

    private static boolean swept;

    static void load(Context c) {
        String id = on(c);
        quiet = !id.isEmpty() && hides(c, id);
        java.util.Set<String> chosen = id.isEmpty() ? null : sp(c).getStringSet("away_" + id, null);
        if (!id.equals(mode) || !java.util.Objects.equals(chosen, away)) Usage.reset();
        away = chosen == null ? null : new java.util.HashSet<>(chosen);
        mode = id;
    }

    private static volatile String mode = "";
    private static volatile java.util.Set<String> away; // null: nothing chosen for this mode yet

    /** This app is off Home while the mode lasts. Until you choose, Work puts video and games away. */
    static boolean gone(Apps.App a) {
        if (a == null || mode.isEmpty()) return false;
        return away != null ? away.contains(a.key) : "work".equals(mode) && distracts(a);
    }

    private static final String[] FUN = {"youtube", "netflix", "twitch", "hulu", "disney", "prime video", "plex", "tiktok", "moretube", "crunchyroll", "hbo", "peacock", "paramount", "iptv", "game", "chess", "puzzle", "steam", "xbox", "playstation"};

    /** By its own category or its name (never the package name: "searchbox" has an HBO in it). */
    static boolean distracts(Apps.App a) {
        String s = a.label.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("music") || s.contains("studio")) return false;
        if (a.category == android.content.pm.ApplicationInfo.CATEGORY_GAME || a.category == android.content.pm.ApplicationInfo.CATEGORY_VIDEO) return true;
        for (String v : FUN) if (s.contains(v)) return true;
        return false;
    }

    /** The apps a mode puts away: yours, or what it starts with. */
    static java.util.Set<String> awayOf(Context c, Apps all, String id) {
        java.util.Set<String> s = sp(c).getStringSet("away_" + id, null);
        if (s != null) return new java.util.HashSet<>(s);
        s = new java.util.HashSet<>();
        if ("work".equals(id)) for (Apps.App a : all.all) if (distracts(a)) s.add(a.key);
        return s;
    }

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

package com.praiselab.horizon;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Things that are going on right now, read from the phone's ongoing notifications: a timer, a ride, a delivery, a
 * download, directions, a call. Everything stays on the phone.
 */
final class Live {
    static final class Info {
        /** lead: the one short thing to see first ("0.2 mi"), already taken out of the title. */
        String key, pkg, title = "", text = "", lead = "";
        /** The app's own picture of it, such as the arrow for the next turn. */
        android.graphics.Bitmap pic;
        boolean way;
        int progress, max, color;
        boolean endless, clock, down;
        long when, since;
        PendingIntent open;
        final List<Notification.Action> actions = new ArrayList<>();

        /** 0 to 100, or -1 when it doesn't say how far it is. */
        int percent() { return max > 0 && !endless ? Math.round(100f * Math.min(progress, max) / max) : -1; }

        private String sign() {
            StringBuilder b = new StringBuilder(key).append('|').append(lead).append('|').append(title).append('|').append(text).append('|').append(progress).append('/').append(max)
                    .append(endless).append(clock).append(down).append(clock ? when : 0);
            for (Notification.Action a : actions) b.append('|').append(a.title);
            return b.toString();
        }
    }

    static List<Info> now = new ArrayList<>();
    static Runnable listener;
    private static String signed = "";
    /** Cards you put away: gone until that notification ends. */
    private static final Set<String> closed = new HashSet<>();
    /** When each was first seen: an update must not change the order, and a timer's own time is when it ends. */
    private static final java.util.Map<String, Long> seen = new java.util.HashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int MOST = 3, PROMOTED = 0x40000; // Notification.FLAG_PROMOTED_ONGOING, Android 16
    private static final Set<String> KINDS = new HashSet<>(Arrays.asList(Notification.CATEGORY_PROGRESS, Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_STOPWATCH, Notification.CATEGORY_CALL, Notification.CATEGORY_WORKOUT));

    private Live() { }

    static boolean on(SharedPreferences sp) { return sp.getBoolean("liveCard", true); }
    static Set<String> off(SharedPreferences sp) { return new HashSet<>(sp.getStringSet("liveOff", Collections.emptySet())); }

    /** Runs with the notification counts. */
    static void read(Context c, SharedPreferences sp, StatusBarNotification[] all, NotificationListenerService.RankingMap rm) {
        List<Info> out = new ArrayList<>();
        if (on(sp)) {
            Set<String> off = off(sp);
            NotificationListenerService.Ranking r = new NotificationListenerService.Ranking();
            for (StatusBarNotification s : all) {
                if (s.getPackageName().equals(c.getPackageName()) || off.contains(s.getPackageName())) continue;
                boolean quiet = rm != null && rm.getRanking(s.getKey(), r) && r.getImportance() <= android.app.NotificationManager.IMPORTANCE_MIN;
                try { Info i = quiet ? null : info(c, s); if (i != null) out.add(i); } catch (RuntimeException ignored) { } // an app's odd extras
            }
        }
        final Set<String> keys = new HashSet<>();
        final long s0 = android.os.SystemClock.elapsedRealtime();
        for (Info i : out) keys.add(i.key);
        main.post(() -> {
            closed.retainAll(keys);
            seen.keySet().retainAll(keys);
            for (Info i : out) { seen.putIfAbsent(i.key, s0); i.since = seen.get(i.key); }
            out.sort((a, b) -> Long.compare(b.since, a.since)); // the newest is first
            out.removeIf(i -> closed.contains(i.key));
            publish(out.size() > MOST ? new ArrayList<>(out.subList(0, MOST)) : out);
        });
    }

    static void none() { main.post(() -> publish(new ArrayList<>())); }

    private static void publish(List<Info> l) {
        StringBuilder b = new StringBuilder();
        for (Info i : l) b.append(i.sign()).append('\n');
        if (b.toString().equals(signed)) return;
        signed = b.toString();
        now = l;
        if (listener != null) listener.run();
    }

    static void close(String key) {
        closed.add(key);
        List<Info> l = new ArrayList<>(now);
        l.removeIf(i -> i.key.equals(key));
        publish(l);
    }

    private static final java.util.regex.Pattern PARTS = java.util.regex.Pattern.compile("^(\\d.{0,10}?)\\s+[\u00b7\u2022|\u2013\u2014-]\\s+(.+)$");

    /** "0.2 mi \u00b7 Turn right" is a number and what to do there; so is a title that is only a number. */
    private static void split(Info i, boolean bar) {
        java.util.regex.Matcher m = PARTS.matcher(i.title);
        if (i.clock) return;
        if (m.matches()) { i.lead = m.group(1).trim(); i.title = m.group(2).trim(); }
        else if (i.title.length() <= 10 && !i.title.isEmpty() && Character.isDigit(i.title.charAt(0)) && !i.text.isEmpty()) { i.lead = i.title; i.title = i.text; i.text = ""; }
        else if (bar && i.percent() >= 0 && !i.title.matches(".*\\d.*")) i.lead = i.percent() + "%";
    }

    /** One that is nearly black would be lost on the dark card: it is drawn white. */
    private static android.graphics.Bitmap picture(Context c, Notification n) {
        try {
            android.graphics.drawable.Drawable d = n.getLargeIcon() == null ? null : n.getLargeIcon().loadDrawable(c);
            if (d == null) return null;
            int s = U.dp(52), w = Math.max(1, d.getIntrinsicWidth()), h = Math.max(1, d.getIntrinsicHeight());
            float k = Math.min((float) s / w, (float) s / h);
            android.graphics.Bitmap b = U.bitmap(d, Math.round(w * k), Math.round(h * k));
            int seen = 0, clear = 0, dark = 0;
            for (int y = 0; y < b.getHeight(); y += 3) for (int x = 0; x < b.getWidth(); x += 3) {
                int p = b.getPixel(x, y);
                if (p >>> 24 < 40) { clear++; continue; }
                seen++;
                if (Math.max(p >> 16 & 255, Math.max(p >> 8 & 255, p & 255)) < 110) dark++;
            }
            if (seen == 0) return null;
            if (clear > seen / 4 && dark > seen * 0.9f) {
                android.graphics.Bitmap o = android.graphics.Bitmap.createBitmap(b.getWidth(), b.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Paint p = new android.graphics.Paint();
                p.setColorFilter(new android.graphics.PorterDuffColorFilter(0xffffffff, android.graphics.PorterDuff.Mode.SRC_IN));
                new android.graphics.Canvas(o).drawBitmap(b, 0, 0, p);
                return o;
            }
            return b;
        } catch (RuntimeException e) { return null; }
    }

    private static Info info(Context c, StatusBarNotification s) {
        Notification n = s.getNotification();
        Bundle x = n.extras;
        boolean promoted = (n.flags & PROMOTED) != 0;
        if (!s.isOngoing() && !promoted || n.visibility == Notification.VISIBILITY_SECRET) return null;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 && !promoted) return null;
        if (x.containsKey(Notification.EXTRA_MEDIA_SESSION) || Notification.CATEGORY_TRANSPORT.equals(n.category)) return null; // Now Playing has it
        Info i = new Info();
        i.max = x.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        i.progress = x.getInt(Notification.EXTRA_PROGRESS, 0);
        i.endless = x.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        i.clock = x.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) && n.when > 0;
        i.down = x.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false);
        if (!promoted && i.max <= 0 && !i.endless && !i.clock && !KINDS.contains(n.category)) return null;
        i.key = s.getKey();
        i.pkg = s.getPackageName();
        i.title = text(x, Notification.EXTRA_TITLE);
        i.text = text(x, Notification.EXTRA_TEXT);
        if (i.text.isEmpty()) i.text = text(x, Notification.EXTRA_SUB_TEXT);
        // Samsung's own ongoing activities keep their words here when the notification draws itself
        if (i.title.isEmpty()) i.title = text(x, "android.ongoingActivityNoti.primaryInfo");
        if (i.text.isEmpty()) i.text = text(x, "android.ongoingActivityNoti.secondaryInfo");
        if (i.title.isEmpty()) { i.title = i.text; i.text = ""; }
        if (i.title.isEmpty() && i.max <= 0 && !i.clock) return null; // nothing to say
        i.color = n.color;
        i.when = n.when;
        i.way = Notification.CATEGORY_NAVIGATION.equals(n.category);
        split(i, !i.way);
        if (!i.clock) i.pic = picture(c, n);
        if (i.text.isEmpty()) { i.text = text(x, Notification.EXTRA_SUB_TEXT); if (i.text.equals(i.title)) i.text = ""; }
        i.open = n.contentIntent;
        if (n.actions != null) for (Notification.Action a : n.actions)
            if (i.actions.size() < 2 && a.actionIntent != null && a.getRemoteInputs() == null && a.title != null && a.title.length() > 0) i.actions.add(a);
        return i;
    }

    private static String text(Bundle x, String k) {
        CharSequence s = x.getCharSequence(k);
        return s == null ? "" : s.toString().replaceAll("\\s+", " ").trim();
    }

    /** Since Android 14 the app in front has to say that what it presses may open a screen. */
    static boolean send(Context c, PendingIntent p) {
        if (p == null) return false;
        try {
            ActivityOptions o = ActivityOptions.makeBasic();
            if (Build.VERSION.SDK_INT >= 34) o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            p.send(c, 0, null, null, null, null, o.toBundle());
            return true;
        } catch (Exception e) { return false; }
    }
}

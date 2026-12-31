package com.praiselab.horizon;

import android.app.Notification;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts notifications per app for badges, keeps each app's latest notification line for live tiles,
 * and gives access to media sessions for the Now Playing card. Everything stays on the phone.
 */
public class BadgeService extends NotificationListenerService {
    @Override public void onListenerConnected() { self = this; recount(); Media.start(this); }
    @Override public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) { soon(); }
    @Override public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap) { soon(); }
    @Override public void onNotificationRankingUpdate(RankingMap rankingMap) { soon(); }
    @Override public void onListenerDisconnected() { self = null; main.removeCallbacks(count); Badges.publish(new HashMap<>(), new HashMap<>()); Live.none(); }

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable count = this::recount;

    /** A download's notification changes many times a second: counted at most every quarter second. */
    private void soon() { if (!main.hasCallbacks(count)) main.postDelayed(count, 250); }

    private static BadgeService self;

    /** Which notifications count was changed in the settings. */
    static void refresh() { if (self != null) self.recount(); }

    private static final java.util.Set<String> CALENDARS = new java.util.HashSet<>(java.util.Arrays.asList("com.google.android.calendar", "com.samsung.android.calendar"));

    /** From a person or a calendar: messages, calls, events and reminders. News, offers and mailing lists stay quiet. */
    private static boolean needsYou(StatusBarNotification sbn, Ranking r) {
        Notification n = sbn.getNotification();
        String c = n.category;
        if (Notification.CATEGORY_MESSAGE.equals(c) || Notification.CATEGORY_CALL.equals(c) || Notification.CATEGORY_EVENT.equals(c) || Notification.CATEGORY_REMINDER.equals(c)
                || "missed_call".equals(c) || "voicemail".equals(c)) return true;
        return r != null && r.isConversation() || n.extras.containsKey(Notification.EXTRA_MESSAGES) || CALENDARS.contains(sbn.getPackageName());
    }

    private void recount() {
        StatusBarNotification[] active;
        try { active = getActiveNotifications(); } catch (Exception e) { return; }
        if (active == null) return;
        RankingMap rm = getCurrentRanking();
        Ranking r = new Ranking();
        UserManager um = getSystemService(UserManager.class);
        Map<String, Integer> m = new HashMap<>();
        Map<String, String> pv = new HashMap<>();
        Map<String, Long> when = new HashMap<>();
        android.content.SharedPreferences sp = new Prefs(this).sp;
        boolean people = Badges.people(sp);
        Live.read(this, sp, active, rm);
        InfoCard.read(active);
        for (StatusBarNotification sbn : active) {
            Notification n = sbn.getNotification();
            if (sbn.isOngoing() || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            boolean ranked = rm != null && rm.getRanking(sbn.getKey(), r);
            if (ranked && !r.canShowBadge()) continue;
            String own = Badges.rule(sp, sbn.getPackageName());
            boolean counts = own.equals("on") || own.isEmpty() && (!people || needsYou(sbn, ranked ? r : null));
            String key = sbn.getPackageName() + "#" + um.getSerialNumberForUser(sbn.getUser());
            if (counts) m.merge(key, n.number > 0 ? n.number : 1, Integer::sum);
            if (n.visibility == Notification.VISIBILITY_SECRET) continue;
            CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
            if (text == null && title == null) continue;
            Long prev = when.get(key);
            if (prev != null && prev > sbn.getPostTime()) continue;
            when.put(key, sbn.getPostTime());
            pv.put(key, title != null && text != null ? title + ": " + text : String.valueOf(text != null ? text : title));
        }
        Badges.publish(m, pv);
    }
}

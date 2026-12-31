package com.praiselab.horizon;

import android.Manifest;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.CalendarContract;
import android.service.notification.StatusBarNotification;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Horizon's small cards: the day as a ring, deadlines, drone weather, the sky, the battery, screen time, and who is waiting for an answer. */
final class InfoCard extends HoldFrame {
    static final String[] KINDS = {"day", "due", "fly", "sky", "battery", "screen", "waiting"};
    private static final int GREEN = 0xff30d158, ORANGE = 0xffff9f0a, RED = 0xffff453a, BLUE = 0xff0a84ff, YELLOW = 0xffffd60a;

    static String name(String kind) {
        switch (kind) {
            case "day": return "Day ring";
            case "due": return "Deadlines";
            case "fly": return "Drone weather";
            case "sky": return "Sky";
            case "battery": return "Battery";
            case "screen": return "Screen time";
            default: return "Waiting on you";
        }
    }

    private static final class Row { String title = "", sub = ""; long a, b; int color; String pkg; PendingIntent open; }

    /** What a card shows. Made off the main thread, then only read. */
    private static final class Data {
        final List<Row> rows = new ArrayList<>();
        /** Set: something is missing, and what a tap does about it. */
        String ask;
        long total, usual;
        int level = -1, temp;
        boolean charging;
        long until;
        double lat, lon;
        boolean placed;
        float[] gust = {}; int[] mark = {}; long[] hour = {}; String[] why = {};
        String unit = "mph";
    }

    private final Launcher l;
    final String kind;
    private final boolean demo;
    private final int ink, ink2;
    private Data d = new Data();
    private boolean ready, asking;
    private long at = -3600_000L;
    private final TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private float rowsTop, rowH;
    private float downX, downY;
    private long downAt;

    InfoCard(Launcher l, String kind, boolean demo) {
        super(l);
        this.l = l;
        this.kind = kind;
        this.demo = demo;
        ink = demo ? l.pal.fg : U.cardInk(l.pal, l.darkText);
        ink2 = demo ? l.pal.fg2 : U.cardInk2(l.pal, l.darkText);
        setWillNotDraw(false);
        if (demo) { sample(); return; }
        Sq.clip(this, U.dp(U.R_CARD));
        setBackground(U.card(l.pal, l.darkText));
        setContentDescription(name(kind));
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (!demo) { l.infoCards.add(this); update(true); } }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); l.infoCards.remove(this); }

    // ---------- what it knows ----------

    /** Every minute and whenever Home comes back; each card reads again only as often as it changes. */
    void update(boolean now) {
        if (demo) return;
        invalidate(); // "now" moves on
        long every = kind.equals("fly") || kind.equals("sky") ? 30 * 60_000L : kind.equals("screen") ? 60_000L : 0;
        if (asking || !now && SystemClock.elapsedRealtime() - at < every) return;
        if (kind.equals("fly") || kind.equals("sky")) { place(); return; }
        if (kind.equals("waiting")) { waiting(); return; }
        asking = true;
        new Thread(() -> {
            Data n = new Data();
            try {
                if (kind.equals("day")) day(n); else if (kind.equals("due")) due(n); else if (kind.equals("battery")) battery(n); else screen(n);
            } catch (RuntimeException ignored) { }
            post(() -> show(n));
        }, "card").start();
    }

    private void show(Data n) {
        asking = false;
        ready = true;
        at = SystemClock.elapsedRealtime();
        d = n;
        StringBuilder b = new StringBuilder(name(kind));
        if (n.ask != null) b.append(", ").append(n.ask);
        if (n.level >= 0) b.append(", ").append(n.level).append(" percent");
        if (kind.equals("screen") && n.ask == null) b.append(", ").append(span(n.total));
        if (n.why.length > 0) b.append(", ").append(verdict(n.mark[0]));
        for (int k = 0; k < Math.min(3, n.rows.size()); k++) b.append(", ").append(n.rows.get(k).title);
        setContentDescription(b);
        invalidate();
    }

    private boolean may(String permission) { return l.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED; }

    private void events(long from, long to, boolean allDay, java.util.function.Consumer<Row> each) {
        android.net.Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, from);
        ContentUris.appendId(b, to);
        String[] f = {CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
                CalendarContract.Instances.DISPLAY_COLOR, CalendarContract.Instances.ALL_DAY};
        try (Cursor c = l.getContentResolver().query(b.build(), f, CalendarContract.Instances.VISIBLE + "=1" + (allDay ? "" : " AND " + CalendarContract.Instances.ALL_DAY + "=0"),
                null, CalendarContract.Instances.BEGIN + " ASC")) {
            while (c != null && c.moveToNext()) {
                if (c.getInt(3) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue;
                Row e = new Row();
                e.title = c.isNull(0) || c.getString(0).isEmpty() ? "(No title)" : c.getString(0);
                String low = e.title.toLowerCase(Locale.ROOT);
                if (low.startsWith("canceled") || low.startsWith("cancelled")) continue;
                e.a = c.getLong(1);
                e.b = c.getLong(2);
                e.color = c.getInt(4) | 0xff000000;
                if (c.getInt(5) == 1) e.a = LocalDate.ofEpochDay(Math.floorDiv(e.a, 86400000L)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); // all-day events are kept in UTC
                each.accept(e);
            }
        } catch (Exception ignored) { }
    }

    private static long midnight(int plus) { return LocalDate.now().plusDays(plus).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); }

    private void day(Data n) {
        if (!may(Manifest.permission.READ_CALENDAR)) { n.ask = "Tap to allow calendar"; return; }
        long a = midnight(0), b = midnight(1);
        events(a, b - 1, false, e -> { if (e.b > a && e.a < b && e.b - e.a < 86400000L) n.rows.add(e); });
    }

    private static final Pattern DUE = Pattern.compile("\\b(deadline|due|submit|submission)\\b", Pattern.CASE_INSENSITIVE);

    private void due(Data n) {
        long today = LocalDate.now().toEpochDay();
        for (String s : l.prefs.sp.getString("due", "").split("\n")) {
            int cut = s.indexOf('|');
            if (cut <= 0) continue;
            Row e = new Row();
            try { e.a = Long.parseLong(s.substring(0, cut)); } catch (NumberFormatException x) { continue; }
            e.title = s.substring(cut + 1);
            if (e.a >= today) n.rows.add(e);
        }
        if (may(Manifest.permission.READ_CALENDAR)) events(System.currentTimeMillis(), midnight(180), true, e -> {
            if (!DUE.matcher(e.title).find()) return;
            Row x = new Row();
            x.title = e.title;
            x.a = Instant.ofEpochMilli(e.a).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay();
            for (Row o : n.rows) if (o.title.equalsIgnoreCase(x.title)) return; // the next time of a repeated one is enough
            if (x.a >= today) n.rows.add(x);
        });
        n.rows.sort((x, y) -> Long.compare(x.a, y.a));
    }

    private void battery(Data n) {
        Intent i = l.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) return;
        n.level = Math.round(100f * i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)));
        n.temp = Math.round(i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f);
        n.charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        long now = System.currentTimeMillis();
        if (n.charging) {
            long left = n.level >= 100 ? -1 : l.getSystemService(BatteryManager.class).computeChargeTimeRemaining();
            if (left > 0) n.until = now + left;
        } else if (Build.VERSION.SDK_INT >= 31) {
            java.time.Duration left = l.getSystemService(android.os.PowerManager.class).getBatteryDischargePrediction();
            if (left != null && left.toMinutes() >= 10) n.until = now + left.toMillis();
        }
    }

    /** Time per app today, and how long it usually is by this time of day (up to a week back). */
    private void screen(Data n) {
        if (!Usage.systemAllowed(l)) { n.ask = "Tap to allow Usage access"; return; }
        long now = System.currentTimeMillis(), since = now - midnight(0);
        android.app.usage.UsageEvents ev = l.getSystemService(android.app.usage.UsageStatsManager.class).queryEvents(midnight(-7), now);
        android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
        Map<String, Long> today = new HashMap<>();
        long[] days = new long[8];
        String cur = null;
        long from = 0;
        while (ev != null) {
            boolean more = ev.getNextEvent(e);
            int type = more ? e.getEventType() : android.app.usage.UsageEvents.Event.SCREEN_NON_INTERACTIVE;
            long time = more ? e.getTimeStamp() : now;
            if (type == android.app.usage.UsageEvents.Event.DEVICE_STARTUP) cur = null; // it went off without a word: nobody knows for how long the app was open
            boolean in = type == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED;
            boolean out = type == android.app.usage.UsageEvents.Event.SCREEN_NON_INTERACTIVE || type == android.app.usage.UsageEvents.Event.DEVICE_SHUTDOWN
                    || type == android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED && e.getPackageName().equals(cur);
            if (in || out) {
                if (cur != null && time > from && time - from < 12 * 3600_000L && !Usage.isLauncher(l, cur)) for (int k = 0; k < 8; k++) {
                    long s = midnight(-k), len = Math.min(time, s + since) - Math.max(from, s); // each day only up to this time of day
                    if (len <= 0) continue;
                    days[k] += len;
                    if (k == 0) today.merge(cur, len, Long::sum);
                }
                cur = in ? e.getPackageName() : null;
                from = time;
            }
            if (!more) break;
        }
        n.total = days[0];
        int had = 0;
        for (int k = 1; k < 8; k++) if (days[k] > 0) { n.usual += days[k]; had++; }
        if (had > 0) n.usual /= had;
        List<Map.Entry<String, Long>> all = new ArrayList<>(today.entrySet());
        all.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        for (Map.Entry<String, Long> a : all) {
            if (n.rows.size() >= 8 || a.getValue() < 60_000) break;
            Row x = new Row();
            x.pkg = a.getKey();
            x.a = a.getValue();
            n.rows.add(x);
        }
    }

    private void place() {
        if (!may(Manifest.permission.ACCESS_COARSE_LOCATION)) { Data n = new Data(); n.ask = "Tap to allow location"; show(n); return; }
        asking = true;
        postDelayed(() -> asking = false, 40_000); // an answer that never comes doesn't block the next try
        l.whereabouts(fix -> {
            if (fix == null) { post(() -> { asking = false; at = SystemClock.elapsedRealtime() - 28 * 60_000L; if (!ready) { d.ask = "No location yet"; invalidate(); } }); return; }
            Data n = new Data();
            n.lat = fix[0];
            n.lon = fix[1];
            n.placed = true;
            if (kind.equals("sky")) { post(() -> show(n)); return; }
            boolean metric = "C".equals(l.prefs.units());
            n.unit = metric ? "km/h" : "mph";
            String url = String.format(Locale.ROOT, "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&hourly=wind_speed_10m,wind_gusts_10m,precipitation_probability,temperature_2m,is_day"
                    + "&forecast_hours=12&timeformat=unixtime&timezone=auto&wind_speed_unit=mph&temperature_unit=fahrenheit", fix[0], fix[1]);
            l.fetch(url, (ok, body) -> {
                boolean good = false;
                try { if (ok) { forecast(n, body, metric); good = n.gust.length > 0; } } catch (Exception ignored) { }
                final boolean g = good;
                post(() -> {
                    if (g) { show(n); return; }
                    asking = false;
                    at = SystemClock.elapsedRealtime() - 28 * 60_000L; // again in about two minutes
                    if (!ready) { d.ask = "No forecast right now"; invalidate(); }
                });
            });
        });
    }

    /** 0 good, 1 with care, 2 no. The limits are for small drones: gusts of 15 and 25 mph. */
    private static void forecast(Data n, String body, boolean metric) throws org.json.JSONException {
        JSONObject h = new JSONObject(body).getJSONObject("hourly");
        JSONArray time = h.getJSONArray("time"), wind = h.getJSONArray("wind_speed_10m"), gust = h.getJSONArray("wind_gusts_10m"), rain = h.getJSONArray("precipitation_probability"),
                temp = h.getJSONArray("temperature_2m"), sun = h.getJSONArray("is_day");
        int k = time.length();
        n.gust = new float[k]; n.mark = new int[k]; n.hour = new long[k]; n.why = new String[k];
        for (int i = 0; i < k; i++) {
            double g = gust.optDouble(i, 0), w = wind.optDouble(i, 0), wet = rain.optDouble(i, 0), f = temp.optDouble(i, 60);
            boolean light = sun.optInt(i, 1) == 1;
            n.hour[i] = time.getLong(i) * 1000;
            n.gust[i] = (float) (metric ? g * 1.609 : g);
            n.mark[i] = g >= 25 || wet >= 50 ? 2 : g >= 15 || w >= 12 || wet >= 20 || !light || f <= 32 ? 1 : 0;
            String gusts = "Gusts " + Math.round(n.gust[i]) + " " + n.unit;
            n.why[i] = g >= 25 ? gusts : wet >= 50 ? "Rain likely, " + Math.round(wet) + "%" : g >= 15 || w >= 12 ? gusts : wet >= 20 ? "Chance of rain, " + Math.round(wet) + "%"
                    : !light ? "Dark. " + gusts : f <= 32 ? "Freezing: short battery life" : gusts + ", dry";
        }
    }

    private static String verdict(int mark) { return mark == 0 ? "Good to fly" : mark == 1 ? "Fly with care" : "Don't fly"; }

    // ---------- who is waiting for an answer: chats whose notification is still there ----------

    private static List<Row> chats = new ArrayList<>();

    /** Runs with the notification counts, on the listener's thread. */
    static void read(StatusBarNotification[] all) {
        Map<String, Row> by = new HashMap<>();
        for (StatusBarNotification s : all) try {
            Notification n = s.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || n.visibility == Notification.VISIBILITY_SECRET || s.isOngoing()) continue;
            android.os.Parcelable[] said = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (!Notification.CATEGORY_MESSAGE.equals(n.category) && said == null) continue;
            boolean reply = false;
            long sent = 0;
            if (n.actions != null) for (Notification.Action a : n.actions) if (a.getRemoteInputs() != null) reply = true;
            if (!reply) continue; // nothing to answer
            if (said != null && said.length > 0 && said[said.length - 1] instanceof android.os.Bundle) {
                android.os.Bundle last = (android.os.Bundle) said[said.length - 1];
                if (last.get("sender") == null && last.get("sender_person") == null) continue; // the last word was yours
                sent = last.getLong("time", 0);
            }
            CharSequence who = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE), text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
            if (who == null || who.length() == 0) who = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            if (who == null || who.length() == 0) continue;
            Row e = new Row();
            e.title = who.toString().trim();
            e.sub = text == null ? "" : text.toString().replaceAll("\\s+", " ").trim();
            e.a = sent > 0 ? sent : n.when > 0 ? n.when : s.getPostTime();
            e.pkg = s.getPackageName();
            e.open = n.contentIntent;
            Row o = by.get(e.pkg + e.title);
            if (o == null || o.a < e.a) by.put(e.pkg + e.title, e);
        } catch (RuntimeException ignored) { } // an app's odd extras
        List<Row> out = new ArrayList<>(by.values());
        out.sort((a, b) -> Long.compare(b.a, a.a));
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { chats = out; if (Launcher.current != null) Launcher.current.updateInfo("waiting"); });
    }

    private void waiting() {
        Data n = new Data();
        if (!Badges.allowed(l)) n.ask = "Tap to allow notification access";
        else if (!Focus.quiet) n.rows.addAll(chats);
        show(n);
    }

    // ---------- drawing ----------

    private float sp(float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics()); }

    private float say(Canvas c, String s, float x, float base, float size, int color, Typeface f, float max, Paint.Align al) {
        if (max <= 0) return 0;
        t.setTypeface(f);
        t.setTextSize(sp(size));
        t.setColor(color);
        t.setTextAlign(Paint.Align.LEFT);
        String q = TextUtils.ellipsize(s, t, max, TextUtils.TruncateAt.END).toString();
        float w = t.measureText(q);
        c.drawText(q, al == Paint.Align.CENTER ? x - w / 2 : al == Paint.Align.RIGHT ? x - w : x, base, t);
        return w;
    }

    private float left(Canvas c, String s, float x, float base, float size, int color, Typeface f, float max) { return say(c, s, x, base, size, color, f, max, Paint.Align.LEFT); }

    private String clock(long ms) { return DateFormat.getTimeFormat(l).format(new Date(ms)); }
    private static String span(long ms) { long m = ms / 60000; return m < 60 ? m + " min" : m / 60 + " h " + m % 60 + " min"; }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), pad = U.dp(16);
        rowH = 0;
        if (w == 0 || h == 0) return;
        if (d.ask != null) {
            left(c, name(kind), pad, pad + sp(13), 13, ink2, U.MEDIUM, w - 2 * pad);
            left(c, d.ask, pad, h / 2 + sp(5), 15, ink, U.MEDIUM, w - 2 * pad);
            return;
        }
        if (!ready) {
            left(c, name(kind), pad, pad + sp(13), 13, ink2, U.MEDIUM, w - 2 * pad);
            if (kind.equals("fly") || kind.equals("sky")) left(c, "Finding your location", pad, h / 2 + sp(5), 14, ink2, U.REGULAR, w - 2 * pad);
            return;
        }
        switch (kind) {
            case "day": drawDay(c, w, h, pad); break;
            case "due": drawDue(c, w, h, pad); break;
            case "fly": drawFly(c, w, h, pad); break;
            case "sky": drawSky(c, w, h, pad); break;
            case "battery": drawBattery(c, w, h, pad); break;
            case "screen": drawScreen(c, w, h, pad); break;
            default: drawWaiting(c, w, h, pad);
        }
    }

    private void ring(Canvas c, float cx, float cy, float rad, float thick, int color, float from, float sweep, boolean round) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(thick);
        p.setStrokeCap(round ? Paint.Cap.ROUND : Paint.Cap.BUTT);
        p.setColor(color);
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(r, from, sweep, false, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** Noon at the top, midnight at the bottom, as the sun goes. */
    private void drawDay(Canvas c, float w, float h, float pad) {
        long zero = demo ? 0 : midnight(0), now = demo ? 13 * 3600_000L + 20 * 60_000L : System.currentTimeMillis();
        float len = demo ? 86400000f : midnight(1) - zero; // 23 or 25 hours twice a year
        boolean wide = w > h * 1.35f, tall = h - w > U.dp(40);
        float D = Math.min(h, w) - 2 * pad, cx = wide ? pad + D / 2 : w / 2, cy = pad + D / 2 + (wide || tall ? 0 : (h - 2 * pad - D) / 2);
        float thick = Math.max(U.dp(8), D * 0.075f), rad = D / 2 - thick / 2;
        ring(c, cx, cy, rad, thick, U.alpha(ink, 0.13f), 0, 360, false);
        Row in = null, next = null;
        for (Row e : d.rows) {
            float a = Math.max(0, (e.a - zero) / len), b = Math.min(1, (e.b - zero) / len);
            ring(c, cx, cy, rad, thick, e.b <= now ? U.alpha(e.color, 0.35f) : e.color, 90 + a * 360 + 0.7f, Math.max(2, (b - a) * 360 - 1.4f), false);
            if (e.a <= now && e.b > now) in = in == null || e.b > in.b ? e : in; else if (e.a > now && next == null) next = e;
        }
        for (int k = 0; k < 24; k++) {
            double g = Math.toRadians(90 + k * 15);
            float out = rad - thick / 2 - U.dp(4), l0 = out - U.dp(k % 6 == 0 ? 6 : 3);
            p.setStrokeWidth(U.dp(1.2f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(U.alpha(ink, k % 6 == 0 ? 0.6f : 0.25f));
            c.drawLine(cx + out * (float) Math.cos(g), cy + out * (float) Math.sin(g), cx + l0 * (float) Math.cos(g), cy + l0 * (float) Math.sin(g), p);
        }
        double g = Math.toRadians(90 + (now - zero) / len * 360);
        float nx = cx + rad * (float) Math.cos(g), ny = cy + rad * (float) Math.sin(g);
        p.setColor(0x40000000);
        c.drawCircle(nx, ny, thick * 0.78f, p);
        p.setColor(0xffffffff);
        c.drawCircle(nx, ny, thick * 0.64f, p);
        float room = 2 * (rad - thick / 2) - U.dp(26);
        String big = in != null ? "Busy" : "Free", small = in != null ? "until " + time(in.b) : next != null ? "until " + time(next.a) : "for the day";
        say(c, big, cx, cy + sp(3), Math.min(26, D / U.density / 7f), ink, U.MEDIUM, room, Paint.Align.CENTER);
        say(c, small, cx, cy + sp(20), 13, ink2, U.REGULAR, room, Paint.Align.CENTER);
        float x = wide ? pad + D + U.dp(20) : pad, y = wide ? pad : pad + D + U.dp(10);
        if (!wide && !tall) return;
        int shown = 0;
        for (Row e : d.rows) {
            if (e.b <= now) continue;
            if (y + sp(34) > h - U.dp(8)) break;
            p.setColor(e.color);
            c.drawRoundRect(x, y + sp(2), x + U.dp(3), y + sp(32), U.dp(2), U.dp(2), p);
            left(c, e.title, x + U.dp(10), y + sp(14), 14, ink, U.MEDIUM, w - pad - x - U.dp(10));
            left(c, time(e.a), x + U.dp(10), y + sp(30), 12.5f, ink2, U.REGULAR, w - pad - x - U.dp(10));
            y += sp(34) + U.dp(8);
            shown++;
        }
        if (shown == 0) left(c, d.rows.isEmpty() ? "Nothing planned today" : "Nothing more today", x, y + sp(15), 14, ink2, U.REGULAR, w - pad - x);
    }

    private String time(long ms) { return demo ? (ms / 3600_000L - 12) + ":00 PM" : clock(ms); }

    private static int warm(long days, int ink) { return days <= 3 ? RED : days <= 10 ? ORANGE : ink; }

    private void drawDue(Canvas c, float w, float h, float pad) {
        float y = pad + sp(13);
        left(c, "Deadlines", pad, y, 13, ink2, U.MEDIUM, w - 2 * pad);
        if (d.rows.isEmpty()) {
            left(c, "None yet", pad, h / 2 + sp(2), 20, ink, U.MEDIUM, w - 2 * pad);
            left(c, "Tap to add one", pad, h / 2 + sp(20), 13, ink2, U.REGULAR, w - 2 * pad);
            return;
        }
        long today = LocalDate.now().toEpochDay();
        Row f = d.rows.get(0);
        long n = f.a - today;
        y += sp(46);
        if (n <= 1) left(c, n == 0 ? "Today" : "Tomorrow", pad, y, 32, warm(n, ink), U.MEDIUM, w - 2 * pad);
        else {
            float k = left(c, String.valueOf(n), pad, y, 44, warm(n, ink), U.LIGHT, w - 2 * pad);
            left(c, "days", pad + k + U.dp(6), y, 15, ink2, U.REGULAR, w - 2 * pad - k - U.dp(6));
        }
        y += sp(22);
        left(c, f.title, pad, y, 15, ink, U.MEDIUM, w - 2 * pad);
        y += sp(17);
        left(c, LocalDate.ofEpochDay(f.a).format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)), pad, y, 13, ink2, U.REGULAR, w - 2 * pad);
        y += U.dp(14);
        for (int k = 1; k < d.rows.size() && y + sp(18) < h - U.dp(10); k++) {
            Row e = d.rows.get(k);
            long m = e.a - today;
            float q = Math.max(sp(26), left(c, String.valueOf(m), pad, y + sp(14), 14, warm(m, ink), U.MEDIUM, w));
            left(c, e.title, pad + q + U.dp(6), y + sp(14), 14, ink, U.REGULAR, w - 2 * pad - q - U.dp(6));
            y += sp(18) + U.dp(5);
        }
    }

    private void drawFly(Canvas c, float w, float h, float pad) {
        int k0 = 0;
        long now = System.currentTimeMillis();
        if (!demo) while (k0 < d.hour.length - 1 && d.hour[k0 + 1] <= now) k0++;
        int n = Math.min(d.gust.length - k0, w > U.dp(300) ? 12 : 7), tone = d.mark[k0] == 0 ? GREEN : d.mark[k0] == 1 ? ORANGE : RED;
        float y = pad + sp(13);
        left(c, "Drone weather", pad, y, 13, ink2, U.MEDIUM, w - 2 * pad);
        y += sp(28);
        p.setColor(tone);
        c.drawCircle(pad + U.dp(5), y - sp(7), U.dp(5), p);
        left(c, verdict(d.mark[k0]), pad + U.dp(18), y, 20, ink, U.MEDIUM, w - 2 * pad - U.dp(18));
        y += sp(19);
        left(c, d.why[k0], pad, y, 13, ink2, U.REGULAR, w - 2 * pad);
        y += U.dp(14);
        float bottom = h - pad - sp(14), max = "km/h".equals(d.unit) ? 40 : 25, step = (w - 2 * pad) / n, bw = Math.min(step * 0.56f, U.dp(14));
        if (bottom - y < U.dp(24)) return;
        for (int k = 0; k < n; k++) max = Math.max(max, d.gust[k0 + k]);
        for (int k = 0; k < n; k++) {
            float x = pad + step * (k + 0.5f), top = bottom - Math.max(bw, (bottom - y) * d.gust[k0 + k] / max);
            int m = d.mark[k0 + k];
            p.setColor(m == 0 ? GREEN : m == 1 ? ORANGE : RED);
            c.drawRoundRect(x - bw / 2, top, x + bw / 2, bottom, bw / 2, bw / 2, p);
            if (k % (n > 7 ? 3 : 2) == 0) say(c, k == 0 ? "Now" : hour(d.hour[k0 + k], k), x, h - pad + sp(1), 11, ink2, U.REGULAR, step * 2, Paint.Align.CENTER);
        }
    }

    private String hour(long ms, int k) {
        if (demo) return String.valueOf(1 + k);
        java.util.Calendar q = java.util.Calendar.getInstance();
        q.setTimeInMillis(ms);
        int v = q.get(java.util.Calendar.HOUR_OF_DAY);
        return DateFormat.is24HourFormat(l) ? String.valueOf(v) : (v + 11) % 12 + 1 + (v < 12 ? " AM" : " PM");
    }

    /** The sun's height in degrees (low-precision almanac formula, good to a small fraction of a degree). */
    static double sun(double lat, double lon, long ms) {
        double n = ms / 86400000.0 + 2440587.5 - 2451545.0, g = Math.toRadians(357.529 + 0.98560028 * n), q = 280.459 + 0.98564736 * n;
        double L = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)), e = Math.toRadians(23.439 - 0.00000036 * n);
        double ra = Math.atan2(Math.cos(e) * Math.sin(L), Math.cos(L)), dec = Math.asin(Math.sin(e) * Math.sin(L));
        double ha = Math.toRadians(((18.697374558 + 24.06570982441908 * n) % 24) * 15 + lon) - ra, f = Math.toRadians(lat);
        return Math.toDegrees(Math.asin(Math.sin(f) * Math.sin(dec) + Math.cos(f) * Math.cos(dec) * Math.cos(ha)));
    }

    /** The next time the sun passes this height, going up or down; 0: not within two days (near the poles). */
    static long pass(double lat, double lon, long from, double height, boolean up) {
        double was = sun(lat, lon, from);
        for (long m = from + 300_000; m < from + 2 * 86400000L; m += 300_000) {
            double is = sun(lat, lon, m);
            if (up ? was < height && is >= height : was > height && is <= height) return m - (long) (300_000 * (is - height) / (is - was));
            was = is;
        }
        return 0;
    }

    private void drawSky(Canvas c, float w, float h, float pad) {
        long now = demo ? 1791400000000L : System.currentTimeMillis(), a = demo ? now - 9 * 3600_000L : midnight(0);
        long rise = pass(d.lat, d.lon, now, -0.833, true), set = pass(d.lat, d.lon, now, -0.833, false), gold = pass(d.lat, d.lon, now, 6, false);
        boolean up = sun(d.lat, d.lon, now) > -0.833;
        long next = up ? set : rise;
        float y = pad + sp(13);
        left(c, next == 0 ? "Sun" : up ? "Sunset" : "Sunrise", pad, y, 13, ink2, U.MEDIUM, w - 2 * pad);
        y += sp(29);
        left(c, next == 0 ? up ? "Up all day" : "Down all day" : clock(next), pad, y, 26, ink, U.LIGHT, w - 2 * pad);
        y += sp(18);
        boolean nowGold = up && sun(d.lat, d.lon, now) < 6;
        left(c, nowGold ? "Golden hour now" : gold > 0 && up && gold < set ? "Golden hour from " + clock(gold) : up ? "" : "Sunset " + clock(set), pad, y, 13, nowGold ? ORANGE : ink2, U.REGULAR, w - 2 * pad);
        // the sun's way through the day
        float foot = h - pad - U.dp(26), top = y + U.dp(14);
        if (foot - top > U.dp(20)) {
            double hi = -90, lo = 90;
            double[] v = new double[97];
            for (int k = 0; k < 97; k++) { v[k] = sun(d.lat, d.lon, a + k * 900_000L); hi = Math.max(hi, v[k]); lo = Math.min(lo, v[k]); }
            float mid = (float) (foot - (foot - top) * (-0.833 - lo) / (hi - lo));
            path.reset();
            for (int k = 0; k < 97; k++) {
                float x = pad + (w - 2 * pad) * k / 96f, q = (float) (foot - (foot - top) * (v[k] - lo) / (hi - lo));
                if (k == 0) path.moveTo(x, q); else path.lineTo(x, q);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(U.dp(2.5f));
            p.setColor(U.alpha(ink, 0.22f));
            c.drawPath(path, p);
            c.save();
            c.clipRect(0, 0, w, mid);
            p.setColor(YELLOW);
            c.drawPath(path, p);
            c.restore();
            p.setStrokeWidth(U.dp(1));
            p.setColor(U.alpha(ink, 0.3f));
            if (mid > top && mid < foot) c.drawLine(pad, mid, w - pad, mid, p);
            p.setStyle(Paint.Style.FILL);
            float x = pad + (w - 2 * pad) * U.clamp((now - a) / 86400000f, 0, 1), q = (float) (foot - (foot - top) * (sun(d.lat, d.lon, now) - lo) / (hi - lo));
            p.setColor(0x33000000);
            c.drawCircle(x, q, U.dp(8), p);
            p.setColor(up ? YELLOW : 0xffffffff);
            c.drawCircle(x, q, U.dp(6), p);
        }
        double f = ((now / 86400000.0 + 2440587.5 - 2451550.1) / 29.530588853) % 1;
        int lit = (int) Math.round(50 * (1 - Math.cos(2 * Math.PI * f)));
        float mr = U.dp(8), mx = pad + mr, my = h - pad - mr;
        moon(c, mx, my, mr, f);
        left(c, (lit >= 98 ? "Full moon" : lit <= 2 ? "New moon" : (f < 0.5 ? "Moon growing, " : "Moon shrinking, ") + lit + "%"), mx + mr + U.dp(8), my + sp(4.5f), 13, ink2, U.REGULAR, w - pad - mx - mr - U.dp(8));
    }

    private void moon(Canvas c, float x, float y, float rad, double f) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(U.alpha(ink, 0.22f));
        c.drawCircle(x, y, rad, p);
        boolean grows = f < 0.5; // north of the equator the lit side is right while it grows
        float k = (float) Math.cos(2 * Math.PI * f) * rad; // where the edge of the light crosses the middle
        path.reset();
        for (int i = 0; i <= 24; i++) { double g = -Math.PI / 2 + Math.PI * i / 24; float ex = rad * (float) Math.cos(g), ey = rad * (float) Math.sin(g); if (i == 0) path.moveTo(x, y + ey); else path.lineTo(x + (grows ? ex : -ex), y + ey); }
        for (int i = 24; i >= 0; i--) { double g = -Math.PI / 2 + Math.PI * i / 24; path.lineTo(x + (grows ? k : -k) * (float) Math.cos(g), y + rad * (float) Math.sin(g)); }
        path.close();
        p.setColor(0xfff4efe0);
        c.drawPath(path, p);
    }

    private void drawBattery(Canvas c, float w, float h, float pad) {
        boolean wide = w > h * 1.35f;
        float under = wide ? 0 : sp(38), D = Math.min(w - 2 * pad, h - 2 * pad - under), cx = wide ? pad + D / 2 : w / 2, cy = pad + D / 2 + (wide ? 0 : (h - 2 * pad - under - D) / 2);
        float thick = Math.max(U.dp(8), D * 0.085f), rad = D / 2 - thick / 2;
        int tone = d.charging ? GREEN : d.level <= 10 ? RED : d.level <= 20 ? ORANGE : GREEN;
        ring(c, cx, cy, rad, thick, U.alpha(ink, 0.13f), 0, 360, false);
        if (d.level > 0) ring(c, cx, cy, rad, thick, tone, -90, 3.6f * d.level, true);
        say(c, d.level + "%", cx, cy + sp(Math.min(34, D / U.density / 4.2f)) * 0.36f, Math.min(34, D / U.density / 4.2f), ink, U.LIGHT, D - 2 * thick, Paint.Align.CENTER);
        String a = d.charging ? d.level >= 100 ? "Charged" : "Charging" : d.until > 0 ? "Lasts until" : "On battery";
        boolean far = d.until - System.currentTimeMillis() > 20 * 3600_000L;
        String b = d.until <= 0 ? d.temp + "\u00b0C" : (d.charging ? "Full by " : "") + (far && !demo ? new java.text.SimpleDateFormat("EEE ", Locale.US).format(new Date(d.until)) : "") + clock(d.until);
        if (wide) {
            float x = pad + D + U.dp(20), m = w - pad - x;
            left(c, "Battery", x, pad + sp(13), 13, ink2, U.MEDIUM, m);
            left(c, a, x, cy + sp(2), 14, ink2, U.REGULAR, m);
            left(c, b, x, cy + sp(24), 20, ink, U.MEDIUM, m);
        } else {
            say(c, a, w / 2, h - pad - sp(19), 13, ink2, U.REGULAR, w - 2 * pad, Paint.Align.CENTER);
            say(c, b, w / 2, h - pad - sp(2), 15, ink, U.MEDIUM, w - 2 * pad, Paint.Align.CENTER);
        }
    }

    private void drawScreen(Canvas c, float w, float h, float pad) {
        float y = pad + sp(13);
        left(c, "Screen time", pad, y, 13, ink2, U.MEDIUM, w - 2 * pad);
        y += sp(29);
        left(c, span(d.total), pad, y, 26, ink, U.LIGHT, w - 2 * pad);
        y += sp(18);
        long off = d.total - d.usual;
        String s = d.usual == 0 ? "Today" : Math.abs(off) < 5 * 60_000 ? "About as usual by now" : span(Math.abs(off)) + (off > 0 ? " more" : " less") + (w > U.dp(200) ? " than usual" : "");
        left(c, s, pad, y, 13, d.usual > 0 && off > 30 * 60_000 ? ORANGE : ink2, U.REGULAR, w - 2 * pad);
        y += U.dp(12);
        float row = U.dp(30), most = d.rows.isEmpty() ? 1 : d.rows.get(0).a;
        for (int k = 0; k < d.rows.size() && y + row <= h - U.dp(8); k++) {
            Row e = d.rows.get(k);
            r.set(pad, y + U.dp(3), pad + U.dp(24), y + U.dp(27));
            Bitmap b = l.liveIcon(e.pkg);
            p.setColor(0xffffffff);
            if (b != null) c.drawBitmap(b, null, r, p);
            float x = pad + U.dp(32), tw = sp(62), bar = w - pad - tw - x;
            say(c, span(e.a), w - pad, y + U.dp(15) + sp(4.5f), 12.5f, ink2, U.REGULAR, tw, Paint.Align.RIGHT);
            if (bar > U.dp(16)) {
                p.setColor(U.alpha(ink, 0.13f));
                c.drawRoundRect(x, y + U.dp(12), x + bar, y + U.dp(18), U.dp(3), U.dp(3), p);
                p.setColor(BLUE);
                c.drawRoundRect(x, y + U.dp(12), x + Math.max(U.dp(6), bar * e.a / most), y + U.dp(18), U.dp(3), U.dp(3), p);
            }
            y += row;
        }
    }

    private void drawWaiting(Canvas c, float w, float h, float pad) {
        float y = pad + sp(13);
        float k0 = d.rows.isEmpty() ? 0 : say(c, String.valueOf(d.rows.size()), w - pad, y, 13, ink, U.MEDIUM, w / 3, Paint.Align.RIGHT);
        left(c, "Waiting on you", pad, y, 13, ink2, U.MEDIUM, w - 2 * pad - k0 - U.dp(6));
        if (d.rows.isEmpty()) { left(c, "Nobody", pad, h / 2 + sp(4), 20, ink, U.MEDIUM, w - 2 * pad); left(c, "Every chat is answered", pad, h / 2 + sp(22), 13, ink2, U.REGULAR, w - 2 * pad); return; }
        y += U.dp(8);
        rowsTop = y;
        rowH = sp(36) + U.dp(10);
        for (Row e : d.rows) {
            if (y + rowH > h - U.dp(4)) break;
            float s = U.dp(28), mid = y + rowH / 2;
            Bitmap b = l.liveIcon(e.pkg);
            r.set(pad, mid - s / 2, pad + s, mid + s / 2);
            p.setColor(0xffffffff);
            if (b != null) c.drawBitmap(b, null, r, p);
            float x = pad + s + U.dp(10);
            float q = say(c, ago(e.a), w - pad, mid - sp(3), 12, ink2, U.REGULAR, w / 3, Paint.Align.RIGHT);
            left(c, e.title, x, mid - sp(3), 14.5f, ink, U.MEDIUM, w - pad - x - q - U.dp(6));
            left(c, e.sub, x, mid + sp(14), 13, ink2, U.REGULAR, w - pad - x);
            y += rowH;
        }
    }

    private String ago(long ms) {
        long m = Math.max(0, demo ? ms : System.currentTimeMillis() - ms) / 60000;
        return m < 1 ? "now" : m < 60 ? m + " min" : m < 24 * 60 ? m / 60 + " h" : m / 1440 + " d";
    }

    // ---------- touch ----------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        super.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); downAt = e.getEventTime(); }
        else if (e.getActionMasked() == MotionEvent.ACTION_UP && Math.hypot(e.getX() - downX, e.getY() - downY) < U.dp(10)
                && e.getEventTime() - downAt < ViewConfiguration.getLongPressTimeout()) tap(e.getY());
        return true;
    }

    @Override public boolean performClick() { super.performClick(); tap(-1); return true; }

    private void tap(float y) {
        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        if (d.ask != null) { l.allowFor(kind); return; }
        switch (kind) {
            case "day": l.openCalendar(this); break;
            case "due": l.dueMenu(this); break;
            case "battery": l.startSafely(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)); break;
            case "waiting":
                int k = rowH > 0 && y >= rowsTop ? (int) ((y - rowsTop) / rowH) : -1;
                if (k >= 0 && k < d.rows.size() && rowsTop + (k + 1) * rowH <= getHeight() - U.dp(4)) {
                    Row e = d.rows.get(k);
                    if (!Live.send(l, e.open)) { Apps.App a = l.apps.first(e.pkg); if (a != null) l.launchNow(a, this); }
                }
                break;
            default: update(true);
        }
    }

    // ---------- a picture for the widget list ----------

    private void sample() {
        ready = true;
        if (kind.equals("day")) {
            int[][] e = {{9, 10, BLUE}, {11, 12, GREEN}, {14, 15, ORANGE}, {16, 18, 0xffbf5af2}};
            for (int[] x : e) { Row q = new Row(); q.a = x[0] * 3600_000L; q.b = x[1] * 3600_000L; q.color = x[2]; q.title = "Meeting"; d.rows.add(q); }
        } else if (kind.equals("due")) {
            String[] s = {"Proposal", "Paper draft", "Review"};
            int[] n = {9, 24, 41};
            for (int k = 0; k < 3; k++) { Row q = new Row(); q.title = s[k]; q.a = LocalDate.now().toEpochDay() + n[k]; d.rows.add(q); }
        } else if (kind.equals("fly")) {
            d.gust = new float[]{8, 9, 12, 16, 19, 27, 22};
            d.mark = new int[]{0, 0, 0, 1, 1, 2, 1};
            d.hour = new long[7];
            d.why = new String[7];
            d.why[0] = "Gusts 8 mph, dry";
        } else if (kind.equals("sky")) { d.lat = 40; d.lon = -105; }
        else if (kind.equals("battery")) { d.level = 72; d.temp = 28; }
        else if (kind.equals("screen")) {
            d.total = 132 * 60_000L;
            d.usual = 160 * 60_000L;
            for (Apps.App a : l.apps.all) if (d.rows.size() < 3 && !a.work) { Row q = new Row(); q.pkg = a.pkg; q.a = (50 - 15L * d.rows.size()) * 60_000L; d.rows.add(q); }
        } else {
            String[] who = {"Alex", "Sam"}, what = {"Are we still on for 3?", "Sent you the draft"};
            for (int k = 0; k < 2; k++) { Row q = new Row(); q.title = who[k]; q.sub = what[k]; q.a = (k * 100 + 12) * 60_000L; q.pkg = "com.google.android.apps.messaging"; d.rows.add(q); }
        }
    }

    static Bitmap picture(Launcher l, String kind) {
        InfoCard v = new InfoCard(l, kind, true);
        int s = MeasureSpec.makeMeasureSpec(U.dp(200), MeasureSpec.EXACTLY);
        v.measure(s, s);
        v.layout(0, 0, U.dp(200), U.dp(200));
        Bitmap b = Bitmap.createBitmap(U.dp(200), U.dp(200), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        return b;
    }
}

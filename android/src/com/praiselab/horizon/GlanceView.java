package com.praiselab.horizon;

import android.Manifest;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

/**
 * Clock and weather on a card the color of the sky. As a square: the date, the time, the second clock and the next
 * event, with the weather at the bottom. As a wide card: the clock at the left, the weather at the right.
 */
final class GlanceView extends HoldFrame {
    private static final Typeface THIN = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private static final int INK = 0xffffffff, INK2 = 0xe0ffffff;
    private final Launcher l;
    private final TextView date, time, zone, nextLine, place, temp, cond;
    private final ImageView icon;
    private final WeatherSky sky;
    private final LinearLayout outer;
    private int animatedGlyph = -2;
    private long eventId = -1;
    private int glyph = -1;
    private String detail = "", town = "";
    private boolean ask, square;
    private int sizedW, sizedH;

    GlanceView(Launcher l) {
        super(l);
        this.l = l;
        Sq.clip(this, U.dp(U.R_CARD));
        sky = new WeatherSky(l);
        sky.onTick = this::tickIcon;
        addView(sky, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        outer = new LinearLayout(l);
        addView(outer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        date = label(INK);
        time = number();
        zone = label(INK2);
        nextLine = label(INK2);
        icon = new ImageView(l);
        temp = number();
        place = label(INK);
        cond = label(INK2);

        // the clock opens Alarms, the date and the event the calendar, the weather the weather app
        for (View v : new View[]{time, zone}) v.setOnClickListener(x -> l.startSafely(new Intent(AlarmClock.ACTION_SHOW_ALARMS)));
        for (View v : new View[]{date, nextLine}) v.setOnClickListener(x -> l.openOutlookCalendar());
        for (View v : new View[]{place, icon, temp, cond}) v.setOnClickListener(x -> l.onWeatherTap());
        update();
    }

    private TextView label(int color) {
        TextView t = U.text(l, 13, color, U.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private TextView number() {
        TextView t = U.text(l, 38, INK, U.MEDIUM);
        t.setSingleLine(true);
        t.setLetterSpacing(-0.02f);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        if (w > 0 && h > 0 && (w != sizedW || h != sizedH)) { sizedW = w; sizedH = h; arrange(); } // before the lines are measured
        super.onMeasure(ws, hs);
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.topMargin = top;
        return p;
    }

    private LinearLayout group(int orientation, int gravity) {
        LinearLayout g = new LinearLayout(l);
        g.setOrientation(orientation);
        g.setGravity(gravity);
        g.setBaselineAligned(false);
        return g;
    }

    private static void px(TextView t, float size) { t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size); }

    /** Puts the pieces where this shape of card wants them; type follows the card's size. */
    private void arrange() {
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        for (View v : new View[]{date, time, zone, nextLine, icon, temp, place, cond})
            if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
        outer.removeAllViews();
        square = sizedW < sizedH * 1.35f;
        float k = square ? U.clamp(Math.min(sizedH / (float) U.dp(186), sizedW / (float) U.dp(172)), 0.7f, 1.7f)
                : U.clamp(sizedH / (float) U.dp(88), 0.8f, 1.7f);
        float small = U.dp(13) * Math.min(k, 1.25f);
        for (TextView t : new TextView[]{date, zone, nextLine, place, cond}) px(t, small);
        px(time, U.dp(square ? 47 : 35) * k);
        px(temp, U.dp(square ? 23 : 35) * k);
        int s = Math.round(U.dp(square ? 27 : 29) * k), line = Math.round(U.dp(3) * k);
        icon.setTranslationX(square ? -U.dp(2) : 0); // the symbol, not its box, starts at the text's edge
        temp.setPadding(U.dp(7), 0, 0, 0);
        place.setPadding(square ? U.dp(7) : 0, 0, 0, 0);
        LinearLayout now = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
        now.addView(icon, lp(s, s, 0, 0));
        now.addView(temp, lp(WRAP, WRAP, 0, 0));
        if (square) {
            int side = Math.round(U.dp(U.PAD) * Math.min(k, 1.2f));
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setGravity(Gravity.START);
            outer.setPadding(side, Math.round(side * 0.9f), Math.round(side * 0.7f), Math.round(side * 0.8f));
            outer.addView(date, lp(WRAP, WRAP, 0, 0));
            outer.addView(time, lp(WRAP, WRAP, 0, 0));
            outer.addView(zone, lp(WRAP, WRAP, 0, 0));
            outer.addView(nextLine, lp(FILL, WRAP, 0, line));
            outer.addView(new View(l), lp(1, 0, 1, 0));
            now.addView(place, lp(0, WRAP, 1, 0));
            outer.addView(now, lp(FILL, WRAP, 0, 0));
            outer.addView(cond, lp(FILL, WRAP, 0, line));
        } else {
            outer.setOrientation(LinearLayout.HORIZONTAL);
            outer.setGravity(Gravity.CENTER_VERTICAL);
            outer.setPadding(U.dp(U.PAD), 0, U.dp(U.PAD), 0);
            LinearLayout left = group(LinearLayout.VERTICAL, Gravity.START), right = group(LinearLayout.VERTICAL, Gravity.END);
            LinearLayout day = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
            zone.setPadding(U.dp(10), 0, 0, 0);
            day.addView(date, lp(WRAP, WRAP, 0, 0));
            day.addView(zone, lp(WRAP, WRAP, 0, 0));
            left.addView(time, lp(WRAP, WRAP, 0, 0));
            left.addView(day, lp(WRAP, WRAP, 0, line));
            left.addView(nextLine, lp(WRAP, WRAP, 0, line));
            right.addView(now, lp(WRAP, WRAP, 0, 0));
            right.addView(place, lp(WRAP, WRAP, 0, line));
            right.addView(cond, lp(WRAP, WRAP, 0, line));
            outer.addView(left, lp(0, WRAP, 1, 0));
            outer.addView(right, lp(WRAP, WRAP, 0, 0));
        }
        if (square) zone.setPadding(0, 0, 0, 0);
        showWeather();
    }

    /** iOS Weather colours: the sky follows the conditions and day / night. */
    void applyColors() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean night = hour < 6 || hour >= 19;
        int[] sky;
        int glyph = WeatherIcon.base(this.glyph); // partly cloudy, snow and fog share a sky with their base condition
        // deep enough that small white type stays easy to read on every one of them
        if (glyph == Glyph.SUN) sky = new int[]{0xff1b5aa6, 0xff3a80c2};
        else if (glyph == Glyph.MOON) sky = new int[]{0xff0d1534, 0xff2b3970};
        else if (glyph == Glyph.RAIN) sky = night ? new int[]{0xff141c2b, 0xff2e3d54} : new int[]{0xff344a63, 0xff56708a};
        else if (glyph == Glyph.FLASH) sky = new int[]{0xff1b1a2e, 0xff403b66};
        else if (glyph == Glyph.CLOUD) sky = night ? new int[]{0xff182743, 0xff3d5580} : new int[]{0xff3b6596, 0xff64809f};
        else sky = night ? new int[]{0xff0d1534, 0xff2b3970} : new int[]{0xff1b5aa6, 0xff3a80c2};
        boolean anim = l.prefs.sp.getBoolean("wxAnimated", false);
        this.sky.set(glyph, night, sky, anim);
        WeatherIcon wi = this.glyph >= 0 ? new WeatherIcon(this.glyph) : null;
        icon.setImageDrawable(wi);
        icon.setVisibility(this.glyph >= 0 ? VISIBLE : GONE);
        animateIcon(anim ? glyph : -1);
    }

    /** The small weather symbol moves with the sky's own frames (no extra animation running at full refresh). */
    private void tickIcon(float t) {
        if (animatedGlyph == Glyph.SUN) icon.setRotation(t * 15f % 360f);
        else if (animatedGlyph >= 0) icon.setTranslationY((float) Math.sin(t * 2.4) * U.dp(1.5f));
    }

    private void animateIcon(int g) {
        animatedGlyph = g;
        icon.setRotation(0f);
        icon.setTranslationY(0f);
    }

    void update() {
        Date now = new Date();
        boolean h24 = DateFormat.is24HourFormat(l);
        android.content.SharedPreferences sp = l.prefs.sp;
        Typeface face = "thin".equals(sp.getString("clockWeight", "bold")) ? THIN : U.MEDIUM;
        time.setTypeface(face);
        temp.setTypeface(face);
        time.setText(DateFormat.format(h24 ? "H:mm" : "h:mm", now));
        time.setContentDescription(DateFormat.getTimeFormat(l).format(now));
        String next = nextEvent();
        boolean events = sp.getBoolean("clockEvents", true), longDate = sp.getBoolean("dateLong", false);
        date.setText(DateFormat.format(longDate ? "EEEE, MMMM d" : "EEE, MMM d", now));
        nextLine.setText(next.startsWith("Today ") ? next.substring(6) : next); // a time alone means today
        nextLine.setVisibility(events && !next.isEmpty() ? VISIBLE : GONE);
        zone.setVisibility(sp.getBoolean("clockZone2", true) ? VISIBLE : GONE);
        showWeather();
        TimeZone tz = TimeZone.getTimeZone(l.prefs.sp.getString("zone2", "Asia/Kolkata"));
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(h24 ? "H:mm" : "h:mm a", java.util.Locale.getDefault());
        f.setTimeZone(tz);
        Calendar here = Calendar.getInstance(), there = Calendar.getInstance(tz);
        int diff = there.get(Calendar.DAY_OF_YEAR) - here.get(Calendar.DAY_OF_YEAR);
        if (Math.abs(diff) > 1) diff = -Integer.signum(diff);
        String day = diff > 0 ? "  Tomorrow" : diff < 0 ? "  Yesterday" : "";
        zone.setText(cityOf(tz.getID()) + "  " + f.format(now) + day);
        applyColors();
    }

    static String cityOf(String id) {
        String c = id.substring(id.lastIndexOf('/') + 1).replace('_', ' ');
        return c.equals("Kolkata") ? "India" : c;
    }

    /** text null hides the weather; askPermission shows a prompt to turn weather on. */
    void setWeather(String text, int g, boolean askPermission) {
        ask = askPermission;
        temp.setText(text == null || ask ? "" : text);
        glyph = text == null || ask ? -1 : g;
        temp.setContentDescription(text == null ? null : "Weather " + text);
        showWeather();
        applyColors();
    }

    void setWeatherDetail(String d) { detail = d == null ? "" : d.trim(); showWeather(); }

    void setPlace(String p) { town = p == null ? "" : p; showWeather(); }

    /** The town, and "Sunny  H:30°  L:13°" as "Sunny  30° / 13°". */
    private void showWeather() {
        android.content.SharedPreferences sp = l.prefs.sp;
        boolean known = temp.length() > 0;
        temp.setVisibility(known ? VISIBLE : GONE);
        place.setPadding(square && known ? U.dp(7) : 0, 0, 0, 0);
        place.setText(town);
        place.setVisibility(!ask && !town.isEmpty() && sp.getBoolean("wxTown", true) ? VISIBLE : GONE);
        cond.setText(ask ? "Tap for weather" : detail.replaceAll("\\s*H:\\s*(\\S+)\\s*L:\\s*(\\S+)", "  $1 / $2").trim());
        cond.setVisibility(ask || !detail.isEmpty() && sp.getBoolean("wxHiLo", true) ? VISIBLE : GONE);
    }

    private String nextEvent() {
        Object[] r = next(l);
        eventId = (Long) r[1];
        return (String) r[0];
    }

    /** {"In 25 min · Title", eventId} for the next timed event in the next 24 hours, or {"", -1}. */
    static Object[] next(android.content.Context l) {
        if (l.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return new Object[]{"", -1L};
        long now = System.currentTimeMillis();
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, now - 6 * 3600_000L);
        ContentUris.appendId(b, now + 7 * 24 * 3600_000L);
        String[] proj = {CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.SELF_ATTENDEE_STATUS};
        String sel = CalendarContract.Instances.VISIBLE + "=1 AND " + CalendarContract.Instances.ALL_DAY + "=0 AND "
                + CalendarContract.Instances.END + ">" + now;
        try (Cursor c = l.getContentResolver().query(b.build(), proj, sel, null, CalendarContract.Instances.BEGIN + " ASC")) {
            while (c != null && c.moveToNext()) {
                if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue;
                long id = c.getLong(0);
                String title = c.isNull(1) || c.getString(1).isEmpty() ? "(No title)" : c.getString(1);
                if (title.toLowerCase(java.util.Locale.ROOT).startsWith("canceled") || title.toLowerCase(java.util.Locale.ROOT).startsWith("cancelled")) continue;
                long begin = c.getLong(2);
                long mins = (begin - now) / 60_000L;
                String clock = DateFormat.getTimeFormat(l).format(new Date(begin));
                Calendar bc = Calendar.getInstance(), nc = Calendar.getInstance();
                bc.setTimeInMillis(begin);
                int days = bc.get(Calendar.DAY_OF_YEAR) - nc.get(Calendar.DAY_OF_YEAR) + (bc.get(Calendar.YEAR) - nc.get(Calendar.YEAR)) * 365;
                String when = begin <= now ? "Now" : mins < 60 ? "In " + Math.max(1, mins) + " min"
                        : days == 0 ? "Today " + clock : days == 1 ? "Tomorrow " + clock
                        : DateFormat.format("EEE", bc) + " " + clock;
                return new Object[]{when + " · " + title, id};
            }
        } catch (Exception ignored) { }
        return new Object[]{"", -1L};
    }
}

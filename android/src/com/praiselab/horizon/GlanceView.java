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
 * Clock and weather on the same glass card as every other Home widget. Three lines share their baselines across the
 * card: date, next event and place; the time and the temperature, big; the second clock and the conditions.
 */
final class GlanceView extends HoldFrame {
    private static final Typeface THIN = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Launcher l;
    private final TextView date, time, ampm, zone, place, temp, cond, nextLine;
    private final ImageView icon;
    private final WeatherSky sky;
    private final LinearLayout outer, head, mid, foot;
    private int animatedGlyph = -2;
    private long eventId = -1;
    private int glyph = -1;
    private String detail = "", town = "";
    private int ink, ink2;

    GlanceView(Launcher l) {
        super(l);
        this.l = l;
        Sq.clip(this, U.dp(U.R_CARD));
        sky = new WeatherSky(l);
        sky.onTick = this::tickIcon;
        addView(sky, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        outer = new LinearLayout(l);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER_VERTICAL);
        addView(outer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        head = line(Gravity.CENTER_VERTICAL);
        date = label();
        head.addView(date);
        nextLine = label(); // your next calendar event, between the date and the place
        nextLine.setGravity(Gravity.CENTER);
        nextLine.setPadding(U.dp(12), 0, U.dp(12), 0);
        head.addView(nextLine, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        place = label();
        head.addView(place);

        mid = line(Gravity.CENTER_VERTICAL);
        LinearLayout clock = new LinearLayout(l);
        clock.setBaselineAligned(true);
        time = number();
        clock.addView(time);
        ampm = label();
        ampm.setPadding(U.dp(4), 0, 0, 0);
        clock.addView(ampm);
        mid.addView(clock, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        icon = new ImageView(l);
        mid.addView(icon, new LinearLayout.LayoutParams(U.dp(30), U.dp(30)));
        temp = number();
        temp.setPadding(U.dp(8), 0, 0, 0);
        mid.addView(temp);

        foot = line(Gravity.CENTER_VERTICAL);
        zone = label();
        foot.addView(zone, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        cond = label();
        cond.setGravity(Gravity.END);
        cond.setPadding(U.dp(12), 0, 0, 0);
        foot.addView(cond);

        // the clock side opens Alarms, the date and the event the calendar, the weather side the weather app
        View.OnClickListener alarms = v -> l.startSafely(new Intent(AlarmClock.ACTION_SHOW_ALARMS));
        for (View v : new View[]{time, ampm, clock, zone}) v.setOnClickListener(alarms);
        for (View v : new View[]{date, nextLine}) v.setOnClickListener(x -> l.openOutlookCalendar());
        for (View v : new View[]{place, icon, temp, cond}) v.setOnClickListener(x -> l.onWeatherTap());
        boolean moving = l.prefs.sp.getBoolean("wxAnimated", false);
        look(moving);
        applyColors();
        update();
    }

    private boolean moving;

    /** Glass by default; the moving sky (Settings) replaces it, always under white type. */
    private void look(boolean anim) {
        moving = anim;
        sky.setVisibility(anim ? VISIBLE : GONE);
        setBackground(anim ? null : U.card(l.pal, l.darkText));
        ink = anim ? 0xffffffff : U.cardInk(l.pal, l.darkText);
        ink2 = anim ? 0xe6ffffff : U.cardInk2(l.pal, l.darkText);
        for (TextView t : new TextView[]{date, place, time, temp}) t.setTextColor(ink);
        for (TextView t : new TextView[]{nextLine, ampm, zone, cond}) t.setTextColor(ink2);
    }

    private LinearLayout line(int gravity) {
        LinearLayout r = new LinearLayout(l);
        r.setGravity(gravity);
        outer.addView(r, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private TextView label() {
        TextView t = U.text(l, 13, Color.WHITE, U.MEDIUM);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private TextView number() {
        TextView t = U.text(l, 38, Color.WHITE, THIN);
        t.setSingleLine(true);
        t.setLetterSpacing(-0.03f);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    /** Type follows the card's height, so the three lines always fill it with the same air above and below. */
    @Override
    protected void onMeasure(int ws, int hs) {
        int h = MeasureSpec.getSize(hs);
        if (h > 0 && h != sizedFor) fit(sizedFor = h); // before the lines are measured, so they are right at once
        super.onMeasure(ws, hs);
    }

    private int sizedFor;

    private void fit(int h) {
        float k = U.clamp(h / (float) U.dp(88), 0.8f, 1.7f), small = U.dp(13) * Math.min(k, 1.25f), big = U.dp(35) * k;
        for (TextView t : new TextView[]{date, nextLine, place, ampm, zone, cond}) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, small);
        for (TextView t : new TextView[]{time, temp}) t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, big);
        int s = Math.round(big * 0.8f);
        icon.getLayoutParams().width = s;
        icon.getLayoutParams().height = s;
        int side = U.dp(U.PAD);
        outer.setPadding(side, 0, side, 0);
        int air = h > U.dp(130) ? U.dp(8) : 0;
        mid.setPadding(0, air, 0, air);
    }

    /** iOS Weather colours: the sky follows the conditions and day / night. */
    void applyColors() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean night = hour < 6 || hour >= 19;
        int[] sky;
        int glyph = WeatherIcon.base(this.glyph); // partly cloudy, snow and fog share a sky with their base condition
        // dark-mode skies: deep, moody versions of each condition, so the card sits calmly on a dark Home
        if (glyph == Glyph.SUN) sky = new int[]{0xff0e2a5c, 0xff1a4a8f};
        else if (glyph == Glyph.MOON) sky = new int[]{0xff070d22, 0xff16214a};
        else if (glyph == Glyph.RAIN) sky = night ? new int[]{0xff0f141f, 0xff1d2738} : new int[]{0xff1e2938, 0xff34445a};
        else if (glyph == Glyph.FLASH) sky = new int[]{0xff100f17, 0xff26223a};
        else if (glyph == Glyph.CLOUD) sky = night ? new int[]{0xff12171f, 0xff252e3d} : new int[]{0xff283447, 0xff445269};
        else sky = night ? new int[]{0xff070d22, 0xff16214a} : new int[]{0xff0e2a5c, 0xff1a4a8f};
        boolean anim = l.prefs.sp.getBoolean("wxAnimated", false);
        if (anim != moving) look(anim);
        this.sky.set(glyph, night, sky, anim);
        WeatherIcon wi = this.glyph >= 0 ? new WeatherIcon(this.glyph) : null;
        if (wi != null) wi.onLight = GlassFx.lum(ink) < 0.5f;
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
        Typeface face = "bold".equals(sp.getString("clockWeight", "thin")) ? U.MEDIUM : THIN;
        time.setTypeface(face);
        temp.setTypeface(face);
        time.setText(DateFormat.format(h24 ? "H:mm" : "h:mm", now));
        ampm.setText(h24 ? "" : DateFormat.format("a", now).toString().toUpperCase(java.util.Locale.getDefault()));
        String next = nextEvent();
        // the date line becomes the next meeting when one is less than an hour away
        boolean events = sp.getBoolean("clockEvents", true), longDate = sp.getBoolean("dateLong", false);
        date.setText(DateFormat.format(longDate ? "EEEE, MMMM d" : "EEE, MMM d", now));
        nextLine.setText(events ? next : ""); // stays in the row: it keeps the date and the place at the two ends
        zone.setVisibility(sp.getBoolean("clockZone2", true) ? VISIBLE : GONE);
        place.setVisibility(sp.getBoolean("wxTown", true) ? VISIBLE : GONE);
        cond.setVisibility(sp.getBoolean("wxHiLo", true) ? VISIBLE : GONE);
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
        if (askPermission) { temp.setText(""); place.setText("Tap for weather"); glyph = -1; applyColors(); return; }
        temp.setText(text == null ? "" : text);
        glyph = text == null ? -1 : g;
        temp.setContentDescription(text == null ? null : "Weather " + text);
        applyColors();
    }

    /** "Sunny  H:30°  L:13°" -> "Sunny · H:30° L:13°" */
    void setWeatherDetail(String d) {
        detail = d == null ? "" : d.trim();
        cond.setText(detail.replaceAll("\\s+H:", "  H:").replaceAll("\\s+L:", " L:"));
        showPlace();
    }

    void setPlace(String p) { town = p == null ? "" : p; showPlace(); }

    private void showPlace() { place.setText(town.isEmpty() ? "My location" : town); }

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

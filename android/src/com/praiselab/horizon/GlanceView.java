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
import java.util.List;

/**
 * Two cards of one family. Weather: the town, a large thin temperature, and the conditions with the day's high and low
 * at the foot, on the color of the sky. Clock: the day, the time, the next event and the second clock.
 */
final class GlanceView extends HoldFrame {
    private static final int MARGIN = 16; // Apple's standard widget margin, the same on all four sides
    private final int INK, INK2;
    private final Launcher l;
    /** This is the clock card, or the weather in the second city; neither: the weather here. */
    final boolean clock, city;
    private final TextView date, time, nextLine, place, temp, cond, range;
    /** The other cities, a line each. */
    private final LinearLayout zone;
    private final TextView[] zones = new TextView[Cities.MAX];
    private final ImageView icon;
    /** The second city, small on this card: its name (null: none), figures and symbol, and what a tap opens. */
    private String town2;
    private final TextView name2, temp2;
    private final ImageView icon2;
    /** Width the second city takes beside the weather here, on a low wide card. */
    private float reserve;
    private final WeatherSky sky;
    private final LinearLayout outer;
    private int animatedGlyph = -2;
    private long eventId = -1;
    private int glyph = -1;
    private String detail = "", town = "";
    private boolean ask;
    /** It is night there, as the weather service says; the weather here goes by the clock. */
    private boolean dark;
    private int sizedW, sizedH;

    static boolean isClock(Item i) { return i.type == Item.GLANCE && "clock".equals(i.provider); }

    static boolean isCity(Item i) { return i.type == Item.GLANCE && "city".equals(i.provider); }

    GlanceView(Launcher l, Item item) {
        super(l);
        this.l = l;
        clock = isClock(item);
        city = isCity(item);
        boolean light = clock && !l.pal.dark; // the sky is always under white type; the clock follows light and dark
        INK = light ? 0xff000000 : 0xffffffff;
        INK2 = light ? 0x99000000 : 0xb8ffffff;
        Sq.clip(this, U.dp(U.R_CARD));
        sky = new WeatherSky(l);
        sky.onTick = this::tickIcon;
        if (clock) setBackground(light ? U.round(0xffffffff, U.R_CARD) : NowPlayingCard.plain());
        else addView(sky, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        outer = new LinearLayout(l);
        addView(outer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        date = label(INK);
        time = number();
        zone = new LinearLayout(l);
        zone.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < zones.length; i++) zone.addView(zones[i] = label(INK2), new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        nextLine = label(INK);
        icon = new ImageView(l);
        temp = number();
        temp.setTypeface(U.LIGHT);
        temp.setText("--"); // until the first weather arrives
        place = label(INK);
        cond = label(INK);
        range = label(INK);
        name2 = label(INK);
        temp2 = label(INK);
        icon2 = new ImageView(l);

        // the clock opens Alarms, the date and the event the calendar, the weather the weather app
        for (View v : new View[]{time, zone}) v.setOnClickListener(x -> l.startSafely(l.direct(new Intent(AlarmClock.ACTION_SHOW_ALARMS))));
        for (View v : new View[]{date, nextLine}) v.setOnClickListener(x -> l.openOutlookCalendar());
        View side = clock ? null : outer;
        if (side != null) side.setOnClickListener(x -> { if (city) l.onCityTap(); else l.onWeatherTap(); });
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

    /** The words do not fit beside the town and the temperature: the town gets the top line, the words up to two lines below. */
    private boolean tight;

    /** Puts the pieces where this shape of card wants them; type follows the card's size. */
    private void arrange() {
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        for (View v : new View[]{date, time, zone, nextLine, icon, temp, place, cond, range, name2, temp2, icon2})
            if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
        outer.removeAllViews();
        boolean square = sizedW < sizedH * 1.35f;
        // the second city: a line across the foot, or a column at the end of a low wide card with room for it
        boolean two = town2 != null && !clock && !city, foot = two && (square || sizedH > U.dp(130)), aside = two && !foot && sizedW >= U.dp(330);
        int footH = foot ? U.dp(square ? 40 : 44) : 0, high = sizedH - (square ? 0 : footH);
        float k = square ? U.clamp(Math.min(sizedH / (float) U.dp(186), sizedW / (float) U.dp(172)), 0.7f, 1.7f)
                : U.clamp(high / (float) U.dp(88), 0.8f, 1.7f), text = Math.min(k, 1.25f);
        reserve = 0;
        px(name2, U.dp(13) * text);
        px(temp2, U.dp(foot ? 16 : 19) * text);
        for (TextView t : new TextView[]{nextLine, cond, range, zones[0], zones[1], zones[2]}) px(t, U.dp(13) * text);
        zone.setGravity(square ? Gravity.START : Gravity.END);
        for (TextView t : new TextView[]{place, date}) px(t, U.dp(square ? 16 : 15) * text);
        px(time, timePx = U.dp(square ? 48 : 38) * k);
        zonePx = U.dp(13) * text;
        px(temp, tempPx = U.dp(square ? 54 : 42) * k);
        condPx = U.dp(13) * text;
        int s = Math.round(U.dp(square ? 23 : 21) * k), line = Math.round(U.dp(2.5f) * k), side = Math.round(U.dp(MARGIN) * Math.min(k, 1.2f));
        temp.setPadding(0, 0, 0, 0);
        temp.setTranslationX(-U.dp(2) * k); // large figures carry space at their left: bring them to the edge of the words
        time.setTranslationX(-U.dp(2) * k);
        icon.setTranslationX(square && !foot ? -U.dp(2) : 0);
        outer.setPadding(side, square ? side : 0, side, square ? side : 0);
        outer.setBaselineAligned(false);
        if (square && foot) { // what does not fit is taken from the large figures
            int need = 2 * side + footH + 2 * line + place.getLineHeight() + temp.getLineHeight() + cond.getLineHeight() + range.getLineHeight() + U.dp(8);
            if (need > sizedH) px(temp, tempPx *= U.clamp(1f - (need - sizedH) / (float) temp.getLineHeight(), 0.6f, 1f));
        }
        LinearLayout outer = this.outer; // the weather here; with a line under it, a part of the card
        if (foot && !square) {
            outer = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
            this.outer.setOrientation(LinearLayout.VERTICAL);
            this.outer.setPadding(side, high > U.dp(130) ? side : U.dp(8), side, U.dp(10));
            this.outer.addView(outer, lp(FILL, 0, 1, 0));
        }
        if (aside) {
            reserve = Math.min(sizedW * 0.3f, Math.max(width(name2), width(temp2) + U.dp(24) * text)) + 2 * side;
            tight = false;
            if (crowded()) { aside = false; reserve = 0; }
        }
        if (square) {
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setGravity(Gravity.START);
            if (foot) { // the symbol moves up beside the town and leaves its line to the second city
                LinearLayout top = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
                top.addView(place, lp(0, WRAP, 1, 0));
                top.addView(icon, lp(s, s, 0, 0));
                outer.addView(top, lp(FILL, WRAP, 0, 0));
            } else outer.addView(clock ? date : place, lp(FILL, WRAP, 0, 0));
            outer.addView(clock ? time : temp, lp(WRAP, WRAP, 0, clock ? line : 0));
            outer.addView(new View(l), lp(1, 0, 1, 0));
            if (!clock && !foot) outer.addView(icon, lp(s, s, 0, 0));
            outer.addView(clock ? nextLine : cond, lp(FILL, WRAP, 0, line));
            outer.addView(clock ? zone : range, lp(FILL, WRAP, 0, line));
        } else if (!clock && (tight = crowded())) {
            boolean tall = high > U.dp(130);
            if (tall && !foot) outer.setPadding(side, side, side, side);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout top = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL), low = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL),
                    words = group(LinearLayout.VERTICAL, Gravity.END);
            top.addView(place, lp(0, WRAP, 1, 0));
            top.addView(icon, lp(s, s, 0, 0));
            low.addView(temp, lp(WRAP, WRAP, 0, 0));
            words.addView(cond, lp(WRAP, WRAP, 0, 0));
            words.addView(range, lp(WRAP, WRAP, 0, line));
            LinearLayout.LayoutParams beside = lp(0, WRAP, 1, 0);
            beside.setMarginStart(U.dp(GAP));
            low.addView(words, beside);
            outer.addView(top, lp(FILL, WRAP, 0, 0));
            if (tall) outer.addView(new View(l), lp(1, 0, 1, 0));
            outer.addView(low, lp(FILL, WRAP, 0, 0));
        } else {
            outer.setOrientation(LinearLayout.HORIZONTAL);
            outer.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout left = group(LinearLayout.VERTICAL, Gravity.START), right = group(LinearLayout.VERTICAL, Gravity.END);
            left.addView(clock ? date : place, lp(WRAP, WRAP, 0, 0));
            left.addView(clock ? time : temp, lp(WRAP, WRAP, 0, 0));
            if (!clock) right.addView(icon, lp(s, s, 0, 0));
            right.addView(clock ? nextLine : cond, lp(WRAP, WRAP, 0, line));
            right.addView(clock ? zone : range, lp(WRAP, WRAP, 0, line));
            boolean tall = high > U.dp(130); // two rows: the halves sit in opposite corners instead of floating midway
            if (tall) {
                if (!foot) outer.setPadding(side, side, side, side);
                left.setGravity(Gravity.START | Gravity.TOP);
                right.setGravity(Gravity.END | Gravity.BOTTOM);
            }
            outer.addView(left, lp(0, tall ? FILL : WRAP, 1, 0));
            outer.addView(right, lp(WRAP, tall ? FILL : WRAP, 0, 0));
            nextLine.setMaxWidth(Math.round(sizedW * 0.5f));
        }
        if (foot || aside) second(foot, side, text);
        wide = !square;
        if (square) tight = false;
        if (!clock) { cond.setSingleLine(!tight); if (tight) cond.setMaxLines(2); cond.setGravity(tight ? Gravity.END : Gravity.START); }
        if (clock) showZones();
        showWeather();
    }

    /** The second city: "Delhi  (symbol) 18" under a hairline, or its name over them beside an upright one. */
    private void second(boolean foot, int side, float text) {
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        int s = Math.round(U.dp(foot ? 18 : 20) * text), hair = Math.max(1, U.dp(0.7f));
        View rule = new View(l);
        rule.setBackgroundColor(0x40ffffff);
        LinearLayout g = group(foot ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL, foot ? Gravity.CENTER_VERTICAL : Gravity.END), figures = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams at = lp(WRAP, WRAP, 0, 0);
        at.setMarginStart(U.dp(5));
        figures.addView(icon2, lp(s, s, 0, 0));
        figures.addView(temp2, at);
        g.addView(name2, foot ? lp(0, WRAP, 1, 0) : lp(WRAP, WRAP, 0, 0));
        g.addView(figures, lp(WRAP, WRAP, 0, foot ? 0 : U.dp(4)));
        g.setContentDescription(name2.getText() + ", " + temp2.getContentDescription());
        g.setOnClickListener(x -> l.onCityTap());
        if (foot) {
            g.setMinimumHeight(U.dp(28)); // easy to hit
            outer.addView(rule, lp(FILL, hair, 0, U.dp(7)));
            outer.addView(g, lp(FILL, WRAP, 0, U.dp(2)));
        } else {
            LinearLayout.LayoutParams r = lp(hair, Math.round(sizedH * 0.5f), 0, 0);
            r.setMarginStart(side);
            r.setMarginEnd(side);
            outer.addView(rule, r);
            name2.setMaxWidth(Math.round(sizedW * 0.3f));
            outer.addView(g, lp(WRAP, WRAP, 0, 0));
        }
        if (foot) name2.setMaxWidth(Integer.MAX_VALUE);
    }

    /** The weather in the second city, small on this card; name null: none. */
    void setCity(String name, Wx w) {
        if (name == null && town2 == null) return;
        town2 = name;
        name2.setText(name == null ? "" : name);
        temp2.setText(w == null ? "--" : w.text);
        temp2.setContentDescription(w == null ? "no weather yet" : w.text + " " + w.detail);
        icon2.setImageDrawable(w == null ? null : new WeatherIcon(w.glyph));
        icon2.setVisibility(w == null ? GONE : VISIBLE);
        if (sizedW > 0) arrange();
    }

    private static final int GAP = 8;
    private float tempPx, condPx;

    /** On a crowded card the figures, then the words, get a little smaller; words that still do not fit leave it to the icon. */
    private boolean wordsFit() {
        if (!tight) return true;
        float longest = 0;
        for (String w : cond.getText().toString().split(" ")) longest = Math.max(longest, cond.getPaint().measureText(w));
        if (longest <= besideTemp()) return true;
        px(temp, tempPx * 0.84f);
        if (longest <= besideTemp()) return true;
        px(cond, condPx * 0.88f);
        return longest * 0.88f <= besideTemp();
    }

    private static float width(TextView t) { return t.getPaint().measureText(t.getText().toString()); }

    /** What the temperature leaves beside it, inside the card. */
    private float besideTemp() { return sizedW - outer.getPaddingLeft() - outer.getPaddingRight() - U.dp(GAP) - width(temp) - reserve; }

    /** A wide weather card whose words would push into the town or the temperature. */
    private boolean crowded() {
        if (sizedW < U.dp(160)) return true;
        float words = Math.max(width(cond), l.prefs.sp.getBoolean("wxHiLo", true) ? width(range) : 0);
        return words > Math.min(besideTemp(), besideTemp() + width(temp) - (place.getVisibility() == VISIBLE ? width(place) : 0));
    }

    /** iOS Weather colours: the sky follows the conditions and day / night. */
    void applyColors() {
        if (clock) return;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean night = city && this.glyph >= 0 ? dark : hour < 6 || hour >= 19;
        int[] sky;
        int glyph = WeatherIcon.base(this.glyph); // partly cloudy, snow and fog share a sky with their base condition
        // deep enough that small white type stays easy to read on every one of them
        if (glyph == Glyph.SUN) sky = new int[]{0xff1a58a8, 0xff4186c8};
        else if (glyph == Glyph.MOON) sky = new int[]{0xff0b1130, 0xff38437c};
        else if (glyph == Glyph.RAIN) sky = night ? new int[]{0xff1b2740, 0xff465a7d} : new int[]{0xff35495f, 0xff5a728b};
        else if (glyph == Glyph.FLASH) sky = new int[]{0xff17172a, 0xff423e68};
        else if (glyph == Glyph.CLOUD) sky = night ? new int[]{0xff1a2645, 0xff4d6190} : new int[]{0xff3d6491, 0xff6c869f};
        else sky = night ? new int[]{0xff0b1130, 0xff38437c} : new int[]{0xff1a58a8, 0xff4186c8};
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
        Typeface face = "thin".equals(sp.getString("clockWeight", "bold")) ? U.LIGHT : U.MEDIUM;
        time.setTypeface(face);
        time.setText(DateFormat.format(h24 ? "H:mm" : "h:mm", now));
        time.setContentDescription(DateFormat.getTimeFormat(l).format(now));
        String next = nextEvent();
        boolean events = sp.getBoolean("clockEvents", true), longDate = sp.getBoolean("dateLong", false);
        date.setText(DateFormat.format(longDate ? "EEEE, MMM d" : "EEE, MMM d", now));
        nextLine.setText(next.startsWith("Today ") ? next.substring(6) : next); // a time alone means today
        nextLine.setVisibility(events && !next.isEmpty() ? VISIBLE : GONE);
        showWeather();
        if (clock) showZones();
        applyColors();
    }

    private boolean wide;

    /** As many of the chosen cities as this size of card has room for, at least one. */
    private void showZones() {
        android.content.SharedPreferences sp = l.prefs.sp;
        List<Cities> list = Cities.chosen(sp);
        int gap = U.dp(3), row = zones[0].getLineHeight() + gap, room = sizedH - outer.getPaddingTop() - outer.getPaddingBottom() - U.dp(6);
        if (!wide) room -= date.getLineHeight() + time.getLineHeight();
        if (nextLine.getVisibility() == VISIBLE) room -= nextLine.getLineHeight() + gap;
        int fit = sizedH == 0 ? 1 : Math.max(1, room / Math.max(1, row));
        // Beside your own time the lines first say "+1" for tomorrow, then both get a little smaller; only a name is ever cut.
        int n = Math.min(Math.min(fit, zones.length), list.size());
        boolean shown = sp.getBoolean("clockZone2", true);
        float space = sizedW - outer.getPaddingLeft() - outer.getPaddingRight();
        px(time, timePx);
        for (TextView t : zones) px(t, zonePx);
        float room1 = beside(space, true), widest = 0;
        boolean brief = false;
        for (int i = 0; i < n; i++) if (zones[i].getPaint().measureText(line(list.get(i), false)) > room1) brief = true;
        for (int i = 0; i < n; i++) widest = Math.max(widest, zones[i].getPaint().measureText(line(list.get(i), brief)));
        room1 = beside(space, false);
        if (shown && wide && sizedW > 0 && widest > room1) { px(time, timePx * 0.84f); room1 = beside(space, false); }
        if (sizedW > 0 && widest > room1) for (TextView t : zones) px(t, zonePx * Math.max(0.86f, room1 / widest * 0.99f));
        for (int i = 0; i < zones.length; i++) {
            zones[i].setVisibility(i < n ? VISIBLE : GONE);
            if (i >= n) continue;
            String all = line(list.get(i), brief), name = list.get(i).name, rest = all.substring(name.length());
            android.text.TextPaint p = zones[i].getPaint();
            zones[i].setText(sizedW > 0 && p.measureText(all) > room1 ? TextUtils.ellipsize(name, p, Math.max(0, room1 - p.measureText(rest) - 1), TextUtils.TruncateAt.END) + rest : all);
        }
        zone.setVisibility(sp.getBoolean("clockZone2", true) && !list.isEmpty() ? VISIBLE : GONE);
    }

    private float timePx, zonePx;

    /** The width left for the cities: the whole card, or what your own time (and the date over it) leaves. */
    private float beside(float space, boolean andDate) {
        if (!wide) return space;
        float mine = time.getPaint().measureText(time.getText().toString());
        if (andDate) mine = Math.max(mine, date.getPaint().measureText(date.getText().toString()));
        return space - U.dp(10) - mine;
    }

    private String line(Cities c, boolean brief) {
        String t = c.time(l);
        return c.name + "  " + (brief ? t.replace("  Tomorrow", " +1").replace("  Yesterday", " \u22121") : t);
    }

    static String cityOf(String id) {
        String c = id.substring(id.lastIndexOf('/') + 1).replace('_', ' ');
        return c.equals("Kolkata") ? "India" : c;
    }

    /** w null: no weather yet; askFirst shows a prompt to turn weather on (or to pick the second city). */
    void setWeather(Wx w, boolean askFirst) {
        ask = askFirst;
        temp.setText(ask ? "" : w == null ? "--" : w.text);
        glyph = w == null || ask ? -1 : w.glyph;
        dark = w != null && !w.day;
        detail = w == null ? "" : w.detail.trim();
        temp.setContentDescription(w == null ? null : "Weather " + w.text);
        showWeather();
        applyColors();
    }

    void setPlace(String p) { town = p == null ? "" : p; showWeather(); }

    /** The town, then "Sunny  H:30°  L:13°" on two lines. */
    private void showWeather() {
        android.content.SharedPreferences sp = l.prefs.sp;
        boolean named = city || sp.getBoolean("wxTown", true); // two cards need their names
        place.setText(city ? (town.isEmpty() ? "Second city" : town) : ask ? "Weather" : town.isEmpty() || !named ? "My location" : town);
        place.setVisibility(ask || named ? VISIBLE : GONE);
        int at = detail.indexOf("H:");
        cond.setText(ask ? (city ? "Tap to choose" : "Tap to turn on") : at < 0 ? detail : detail.substring(0, at).trim());
        range.setText(ask || at < 0 ? "" : detail.substring(at).replaceAll("\\s+L:", " L:"));
        boolean more = sp.getBoolean("wxHiLo", true);
        cond.setVisibility(ask || more && cond.length() > 0 ? VISIBLE : GONE);
        if (clock || sizedW == 0) return;
        px(temp, tempPx);
        px(cond, condPx);
        if (wide && crowded() != tight) { arrange(); return; } // it shows the weather again
        if (!wordsFit()) cond.setVisibility(GONE);
        boolean room = !tight || sizedW >= U.dp(160) && width(range) <= besideTemp() && (sizedH > U.dp(130) || width(cond) <= besideTemp());
        range.setVisibility(more && room && range.length() > 0 ? VISIBLE : GONE);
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
            Object[] running = null;
            boolean settled = false; // the running event has gone on for a quarter of an hour
            while (c != null && c.moveToNext()) {
                if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue;
                long id = c.getLong(0);
                String title = c.isNull(1) || c.getString(1).isEmpty() ? "(No title)" : c.getString(1);
                if (title.toLowerCase(java.util.Locale.ROOT).startsWith("canceled") || title.toLowerCase(java.util.Locale.ROOT).startsWith("cancelled")) continue;
                long begin = c.getLong(2);
                long mins = (begin - now) / 60_000L;
                if (begin <= now) { // under way: it gives way to a meeting that starts within the hour
                    running = new Object[]{"Now · " + title, id}; // the one that began last
                    settled = now - begin > 15 * 60_000L;
                    continue;
                }
                if (running != null && (!settled || mins >= 60)) return running;
                String clock = DateFormat.getTimeFormat(l).format(new Date(begin));
                Calendar bc = Calendar.getInstance();
                bc.setTimeInMillis(begin);
                long days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(), java.time.Instant.ofEpochMilli(begin).atZone(java.time.ZoneId.systemDefault()).toLocalDate());
                String when = mins < 60 ? "In " + Math.max(1, mins) + " min"
                        : days == 0 ? "Today " + clock : days == 1 ? "Tomorrow " + clock
                        : DateFormat.format("EEE", bc) + " " + clock;
                return new Object[]{when + " · " + title, id};
            }
            if (running != null) return running;
        } catch (Exception ignored) { }
        return new Object[]{"", -1L};
    }
}

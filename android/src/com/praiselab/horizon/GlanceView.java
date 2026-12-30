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
 * at the foot, on the color of the sky. Clock, in one of three designs: light digits on the color of the hour, a
 * calendar with a small dial, or one large dial; the first two carry the next event and the other cities.
 */
final class GlanceView extends HoldFrame {
    private static final int MARGIN = 16; // Apple's standard widget margin, the same on all four sides
    private final int INK, INK2;
    private final Launcher l;
    /** This is the clock card, or the weather in the second city; neither: the weather here. */
    final boolean clock, city;
    private final TextView date, time, place, temp, cond, range;
    /** On the clock: the next event, its title and time beside its calendar's color, and the other cities as rows. */
    private final LinearLayout event, cities;
    private final TextView evTitle, evWhen;
    private final View evBar;
    /** The clock's design (setting "clockCard"), its dial, and the calendar design's head. */
    private static final int DIGITS = 0, CALENDAR = 1, DIAL = 2;
    private final int design;
    /** The time in digits as well: in place of the calendar's dial, or on the large one. */
    private final boolean digital;
    private final ClockDial dial;
    private final TextView weekday, dayNumber;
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
        String look = l.prefs.clockCard();
        design = !clock ? DIGITS : look.startsWith("calendar") ? CALENDAR : look.startsWith("dial") ? DIAL : DIGITS;
        digital = look.endsWith("Digits");
        boolean light = design != DIGITS && !l.pal.dark; // the sky is always under white type; the dials follow light and dark
        INK = light ? 0xff000000 : 0xffffffff;
        INK2 = light ? 0x99000000 : 0xb8ffffff;
        Sq.clip(this, U.dp(U.R_CARD));
        sky = new WeatherSky(l);
        sky.onTick = this::tickIcon;
        if (design != DIGITS) setBackgroundColor(light ? 0xffffffff : 0xff1c1c1e);
        else if (!clock) addView(sky, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        outer = new LinearLayout(l);
        addView(outer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        date = label(INK);
        time = number();
        evTitle = label(INK);
        evWhen = label(INK2);
        evBar = new View(l);
        event = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
        LinearLayout words = group(LinearLayout.VERTICAL, Gravity.START);
        words.addView(evTitle, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0));
        words.addView(evWhen, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, U.dp(1)));
        LinearLayout.LayoutParams beside = lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1, 0);
        beside.setMarginStart(U.dp(7));
        event.addView(evBar, new LinearLayout.LayoutParams(U.dp(3), LinearLayout.LayoutParams.MATCH_PARENT));
        event.addView(words, beside);
        cities = group(LinearLayout.VERTICAL, Gravity.START);
        dial = design == DIGITS || design == CALENDAR && digital ? null : new ClockDial(l, !light, design == DIAL);
        weekday = label(light ? 0xffff3b30 : 0xffff6961);
        if (design == CALENDAR && digital) date.setTextColor(weekday.getCurrentTextColor());
        dayNumber = number();
        dayNumber.setTypeface(U.LIGHT);
        dayNumber.setLetterSpacing(-0.04f);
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
        for (View v : new View[]{time, cities}) v.setOnClickListener(x -> l.startSafely(l.direct(new Intent(AlarmClock.ACTION_SHOW_ALARMS))));
        if (dial != null) dial.setOnClickListener(x -> l.startSafely(l.direct(new Intent(AlarmClock.ACTION_SHOW_ALARMS))));
        for (View v : new View[]{date, event, weekday, dayNumber}) v.setOnClickListener(x -> l.openOutlookCalendar());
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
        if (clock) { layClock(); return; }
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        free(icon, temp, place, cond, range, name2, temp2, icon2);
        outer.removeAllViews();
        boolean square = sizedW < sizedH * 1.35f;
        // the second city: a line across the foot, or a column at the end of a low wide card with room for it
        boolean two = town2 != null && !city, foot = two && (square || sizedH > U.dp(130)), aside = two && !foot && sizedW >= U.dp(330);
        int footH = foot ? U.dp(square ? 40 : 44) : 0, high = sizedH - (square ? 0 : footH);
        float k = square ? U.clamp(Math.min(sizedH / (float) U.dp(186), sizedW / (float) U.dp(172)), 0.7f, 1.7f)
                : U.clamp(high / (float) U.dp(88), 0.8f, 1.7f), text = Math.min(k, 1.25f);
        reserve = 0;
        px(name2, U.dp(13) * text);
        px(temp2, U.dp(foot ? 16 : 19) * text);
        for (TextView t : new TextView[]{cond, range}) px(t, U.dp(13) * text);
        px(place, U.dp(square ? 16 : 15) * text);
        px(temp, tempPx = U.dp(square ? 54 : 42) * k);
        condPx = U.dp(13) * text;
        int s = Math.round(U.dp(square ? 23 : 21) * k), line = Math.round(U.dp(2.5f) * k), side = Math.round(U.dp(MARGIN) * Math.min(k, 1.2f));
        temp.setPadding(0, 0, 0, 0);
        temp.setTranslationX(-U.dp(2) * k); // large figures carry space at their left: bring them to the edge of the words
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
            } else outer.addView(place, lp(FILL, WRAP, 0, 0));
            outer.addView(temp, lp(WRAP, WRAP, 0, 0));
            outer.addView(new View(l), lp(1, 0, 1, 0));
            if (!foot) outer.addView(icon, lp(s, s, 0, 0));
            outer.addView(cond, lp(FILL, WRAP, 0, line));
            outer.addView(range, lp(FILL, WRAP, 0, line));
        } else if (tight = crowded()) {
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
            left.addView(place, lp(WRAP, WRAP, 0, 0));
            left.addView(temp, lp(WRAP, WRAP, 0, 0));
            right.addView(icon, lp(s, s, 0, 0));
            right.addView(cond, lp(WRAP, WRAP, 0, line));
            right.addView(range, lp(WRAP, WRAP, 0, line));
            boolean tall = high > U.dp(130); // two rows: the halves sit in opposite corners instead of floating midway
            if (tall) {
                if (!foot) outer.setPadding(side, side, side, side);
                left.setGravity(Gravity.START | Gravity.TOP);
                right.setGravity(Gravity.END | Gravity.BOTTOM);
            }
            outer.addView(left, lp(0, tall ? FILL : WRAP, 1, 0));
            outer.addView(right, lp(WRAP, tall ? FILL : WRAP, 0, 0));
        }
        if (foot || aside) second(foot, side, text);
        wide = !square;
        if (square) tight = false;
        cond.setSingleLine(!tight);
        if (tight) cond.setMaxLines(2);
        cond.setGravity(tight ? Gravity.END : Gravity.START);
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
        boolean thin = !"bold".equals(sp.getString("digitWeight", "thin"));
        time.setTypeface(thin ? U.LIGHT : U.MEDIUM);
        time.setLetterSpacing(thin ? -0.05f : -0.03f);
        time.setText(DateFormat.format(h24 ? "H:mm" : "h:mm", now));
        time.setContentDescription(DateFormat.getTimeFormat(l).format(now));
        String next = nextEvent();
        hasEvent = !next.isEmpty() && sp.getBoolean("clockEvents", true);
        int dot = next.indexOf(" \u00b7 ");
        String when = dot < 0 ? "" : next.substring(0, dot);
        evWhen.setText(when.startsWith("Today ") ? when.substring(6) : when); // a time alone means today
        evTitle.setText(dot < 0 ? next : next.substring(dot + 3));
        dayNumber.setText(DateFormat.format("d", now));
        if (dial != null) {
            dial.setDay(DateFormat.format("EEE d", now).toString());
            dial.setDigits(design == DIAL && digital ? time.getText().toString() : "");
            dial.setContentDescription(time.getContentDescription() + ", " + DateFormat.format("EEEE, MMM d", now));
        }
        paintEvent();
        if (clock && design == DIGITS) setBackground(hourSky());
        if (clock) layClock(); else showWeather();
        applyColors();
    }

    private boolean wide;

    /** The event sits in a block of its calendar's color, as in Apple's Calendar; on the colored sky it is frosted instead. */
    private void paintEvent() {
        boolean sky = design == DIGITS, dark = l.pal.dark;
        int far = dark ? 0xffffff : 0x000000;
        evBar.setBackground(U.round(eventColor, 1.5f));
        event.setBackground(U.round(sky ? 0x26ffffff : U.alpha(eventColor, dark ? 0.2f : 0.16f), 12));
        evTitle.setTextColor(sky ? 0xffffffff : U.over(eventColor, U.alpha(far, dark ? 0.72f : 0.6f)));
        evWhen.setTextColor(sky ? 0xd0ffffff : U.over(eventColor, U.alpha(far, dark ? 0.35f : 0.4f)));
    }

    /** Hour, then the sky's color at the top, the middle and the foot; deep enough for white type at every hour. */
    private static final int[][] SKY = {{0, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {5, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {7, 0xff2a3f86, 0xff6a5c98, 0xffa86a62}, {9, 0xff1a58a8, 0xff2c6cb6, 0xff3f80c0},
            {16, 0xff1a5199, 0xff2f69ab, 0xff4a7fb4}, {18, 0xff2b3a78, 0xff6d5a94, 0xffa8665f}, {20, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {24, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}};

    private static android.graphics.drawable.Drawable hourSky() {
        Calendar c = Calendar.getInstance();
        float h = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f;
        int i = 0;
        while (i < SKY.length - 2 && h >= SKY[i + 1][0]) i++;
        float f = (h - SKY[i][0]) / (SKY[i + 1][0] - SKY[i][0]);
        int[] at = new int[3];
        for (int k = 0; k < 3; k++) at[k] = U.over(SKY[i][k + 1], U.alpha(SKY[i + 1][k + 1], f));
        return new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, at);
    }

    private static void free(View... all) {
        for (View v : all) if (v != null && v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
    }

    private boolean hasEvent, fitEvent;
    private int fitLines, fitCities;

    /** What of the event (its title in full, up to three lines) and the cities goes into this height with at least so much to spare; returns the spare. */
    private int fit(int high, float least, int width, int most) {
        CharSequence title = evTitle.getText();
        int inside = width - event.getPaddingLeft() - event.getPaddingRight() - U.dp(3) - U.dp(7), room;
        int frame = event.getPaddingTop() + event.getPaddingBottom() + U.dp(1);
        fitEvent = hasEvent;
        fitLines = Math.max(1, Math.min(3, android.text.StaticLayout.Builder.obtain(title, 0, title.length(), evTitle.getPaint(), Math.max(1, inside)).build().getLineCount()));
        fitCities = Math.min(most, l.prefs.sp.getBoolean("clockZone2", true) ? Cities.chosen(l.prefs.sp).size() : 0);
        while (true) {
            room = high - (fitEvent ? fitLines * evTitle.getLineHeight() + evWhen.getLineHeight() + frame : 0) - (fitCities > 0 ? U.dp(7) + fitCities * rowH : 0);
            if (room >= least || fitCities == 0 && !fitEvent) return room;
            if (fitEvent && fitLines > 2) fitLines--;
            else if (fitCities > 1 || fitCities == 1 && !fitEvent) fitCities--;
            else if (fitLines > 1) fitLines--;
            else if (fitCities > 0) fitCities--;
            else fitEvent = false;
        }
    }

    private int rowH;

    /** Puts the clock's pieces where its design and this shape of card want them; the type follows the card's size. */
    private void layClock() {
        if (sizedH == 0) return;
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        free(date, time, event, cities, dial, weekday, dayNumber, icon2, temp2, name2);
        outer.removeAllViews();
        boolean square = sizedW < sizedH * 1.35f, tall = sizedH > U.dp(130);
        float k = square ? U.clamp(Math.min(sizedH / (float) U.dp(186), sizedW / (float) U.dp(172)), 0.7f, 1.7f) : U.clamp(sizedH / (float) U.dp(88), 0.8f, 1.7f), text = Math.min(k, 1.25f);
        int side = Math.round(U.dp(MARGIN) * Math.min(k, 1.2f)), edge = square || tall ? side : U.dp(9), pad = U.dp(square || tall ? 8 : 5);
        if (design == DIAL && square) {
            outer.setPadding(0, 0, 0, 0);
            outer.addView(dial, lp(FILL, FILL, 0, 0));
            dial.setCard(Math.round(U.dp(15) * Math.min(k, 1.2f)), hasWeather() ? glyph : -1, temp.getText().toString());
            return;
        }
        if (dial != null) { dial.setCard(0, -1, ""); if (!square) dial.setDigits(""); }
        px(date, U.dp(square ? 16 : 15) * text);
        px(temp2, U.dp(square ? 16 : 15) * text);
        px(evTitle, U.dp(13) * text);
        px(evWhen, U.dp(12) * text);
        event.setPadding(U.dp(8), pad, U.dp(8), pad);
        float small = U.dp(13) * text;
        rowH = Math.round(small * 1.75f);
        outer.setPadding(side, edge, side, edge);
        outer.setBaselineAligned(false);
        int width = sizedW - 2 * side, high = sizedH - 2 * edge, gap = U.dp(8);
        if (square) {
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setGravity(Gravity.START);
            if (dial == null) {
                float full = digits(width, U.dp(72) * k);
                int whole = time.getLineHeight(), room = fit(high - date.getLineHeight() - gap, Math.min(whole * 0.5f, U.dp(38) * text), width, Cities.MAX);
                if (room < whole) digits(width, full * Math.max(0.4f, room / (float) whole));
                outer.addView(head(width), lp(FILL, WRAP, 0, 0));
                outer.addView(time, lp(WRAP, WRAP, 0, 0));
            } else {
                int whole = Math.round(width * 0.435f), room = fit(high - gap, whole * 0.6f, width, Cities.MAX), d = Math.min(whole, Math.max(room, Math.round(whole * 0.4f)));
                LinearLayout top = group(LinearLayout.HORIZONTAL, Gravity.TOP);
                top.addView(day(width - d - gap, d), lp(0, WRAP, 1, 0));
                top.addView(dial, lp(d, d, 0, 0));
                outer.addView(top, lp(FILL, WRAP, 0, 0));
            }
            outer.addView(new View(l), lp(1, 0, 1, 0));
            if (fitEvent) outer.addView(event, lp(FILL, WRAP, 0, 0));
            if (fitCities > 0) outer.addView(cities, lp(FILL, WRAP, 0, U.dp(7)));
        } else {
            outer.setOrientation(LinearLayout.HORIZONTAL);
            outer.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout left = group(LinearLayout.VERTICAL, Gravity.START), right = group(LinearLayout.VERTICAL, Gravity.START);
            int d = Math.round(Math.min(high, width * 0.44f)), rest = width - d - side; // beside the dial
            if (dial != null && rest < U.dp(110)) { // two cells wide: the day beside the dial
                fit(0, 0, 1, 0);
                outer.addView(dial, lp(d, d, 0, 0));
                LinearLayout.LayoutParams p = lp(0, WRAP, 1, 0);
                p.setMarginStart(U.dp(10));
                outer.addView(day(width - d - U.dp(10), high), p);
                weekday.setText(digital ? time.getText() : DateFormat.format("EEE", new Date()));
                return;
            }
            boolean both = dial != null || width >= U.dp(230);
            int col = dial != null ? rest : both ? Math.round(width * 0.54f) : width, dateH = date.getLineHeight();
            int room;
            if (!both) { // two cells wide: the time, and a city if it fits
                boolean had = hasEvent;
                hasEvent = false;
                digits(width, U.dp(38) * k);
                room = fit(high - dateH, time.getLineHeight() * 0.8f, width, 1);
                hasEvent = had;
                if (room < time.getLineHeight()) digits(width, time.getTextSize() * room / time.getLineHeight());
                left.addView(head(width), lp(FILL, WRAP, 0, 0));
                left.addView(time, lp(WRAP, WRAP, 0, 0));
                if (fitCities > 0) left.addView(cities, lp(FILL, WRAP, 0, 0));
                outer.addView(left, lp(0, WRAP, 1, 0));
            } else if (dial == null) {
                fit(high, 0, col, Cities.MAX);
                boolean beside = fitEvent || fitCities > 0;
                int mine = beside ? width - col - side : width;
                digits(mine, Math.min(U.dp(72) * k, (high - dateH) * 0.8f));
                left.addView(head(mine), lp(FILL, WRAP, 0, 0));
                left.addView(time, lp(WRAP, WRAP, 0, 0));
                if (tall) { left.setGravity(Gravity.START | Gravity.TOP); }
                outer.addView(left, lp(beside ? mine : FILL, tall ? FILL : WRAP, 0, 0));
                if (beside) besides(right, side, tall);
            } else {
                fit(high - dateH - U.dp(5), 0, col, Cities.MAX);
                outer.addView(dial, lp(d, d, 0, 0));
                right.addView(head(rest), lp(FILL, WRAP, 0, 0));
                besides(right, side, tall);
            }
        }
        evTitle.setSingleLine(fitLines < 2);
        evTitle.setMaxLines(fitLines);
        evTitle.setEllipsize(TextUtils.TruncateAt.END);
        rows(small);
    }

    private boolean hasWeather() { return glyph >= 0 && l.prefs.sp.getBoolean("clockWeather", true); }

    /** The weather here, small: its symbol and the temperature, side by side or stacked. */
    private LinearLayout weather(boolean stacked) {
        LinearLayout g = group(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL, Gravity.CENTER);
        WeatherIcon w = new WeatherIcon(glyph);
        w.onLight = INK == 0xff000000;
        icon2.setImageDrawable(w);
        icon2.setVisibility(VISIBLE);
        temp2.setText(temp.getText());
        int s = Math.round(temp2.getTextSize() * 1.15f);
        LinearLayout.LayoutParams p = lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, stacked ? U.dp(2) : 0);
        if (!stacked) p.setMarginStart(U.dp(4));
        g.addView(icon2, lp(s, s, 0, 0));
        g.addView(temp2, p);
        g.setContentDescription("Weather " + temp.getText() + ", " + detail);
        g.setOnClickListener(x -> l.onWeatherTap());
        return g;
    }

    /** The top line of a clock: the day, and the weather at its end; the day gets shorter before anything is cut. */
    private LinearLayout head(int width) {
        Date now = new Date();
        LinearLayout g = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
        g.addView(date, lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1, 0));
        float room = width;
        if (hasWeather()) {
            LinearLayout.LayoutParams p = lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0);
            p.setMarginStart(U.dp(6));
            g.addView(weather(false), p);
            room -= width(temp2) + temp2.getTextSize() * 1.15f + U.dp(11);
        }
        boolean calendar = design == CALENDAR && digital;
        String mine = design == DIAL && digital ? time.getText() + "  " : "";
        String[] ways = calendar ? new String[]{"EEEE d", "EEE d"} : l.prefs.sp.getBoolean("dateLong", false) ? new String[]{"EEEE, MMM d", "EEE, MMM d", "EEE d"} : new String[]{"EEE, MMM d", "EEE d"};
        for (String way : ways) {
            date.setText(mine + DateFormat.format(way, now));
            if (width(date) <= room) return g;
        }
        if (!mine.isEmpty()) date.setText(mine.trim());
        return g;
    }

    /** The event over the cities, at the end of a wide card. */
    private void besides(LinearLayout right, int side, boolean tall) {
        final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT, FILL = LinearLayout.LayoutParams.MATCH_PARENT;
        if (fitEvent) right.addView(event, lp(FILL, WRAP, 0, right.getChildCount() > 0 ? U.dp(5) : 0));
        if (tall && fitCities > 0) right.addView(new View(l), lp(1, 0, 1, 0));
        if (fitCities > 0) right.addView(cities, lp(FILL, WRAP, 0, 0));
        LinearLayout.LayoutParams p = lp(0, tall && fitCities > 0 ? FILL : WRAP, 1, 0);
        p.setMarginStart(side);
        outer.addView(right, p);
    }

    /** The time as large as this width and size allow, measured with the widest hour, so that it stays the same all day. */
    private float digits(int width, float most) {
        px(time, 100);
        float size = Math.min(most, 100f * width / time.getPaint().measureText("00:00"));
        px(time, size);
        time.setTranslationX(-size * 0.045f);
        return size;
    }

    /** "Wednesday" in red over a large light 30, as on Apple's Calendar. */
    private LinearLayout day(int width, int high) {
        weekday.setText(DateFormat.format("EEEE", new Date()));
        float name = Math.min(U.dp(20), high * 0.2f);
        px(weekday, name);
        px(weekday, name * Math.min(1f, width / Math.max(1f, width(weekday))));
        float size = high * 0.68f;
        px(dayNumber, size);
        LinearLayout g = group(LinearLayout.VERTICAL, Gravity.START), low = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
        low.addView(dayNumber, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0));
        if (hasWeather()) { // stacked beside the date
            px(temp2, Math.min(high * 0.19f, width * 0.19f));
            LinearLayout.LayoutParams p = lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0);
            p.setMarginStart(U.dp(8));
            low.addView(weather(true), p);
            float left = width - U.dp(9) - Math.max(width(temp2), temp2.getTextSize() * 1.15f);
            if (width(dayNumber) > left) px(dayNumber, size *= Math.max(0.35f, left / width(dayNumber) * 0.98f));
        }
        dayNumber.setTranslationX(-size * 0.045f);
        g.addView(weekday, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0));
        g.addView(low, lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0));
        return g;
    }

    /** The other cities: the name, and the time there at the end of the line. */
    private void rows(float size) {
        cities.removeAllViews();
        List<Cities> list = Cities.chosen(l.prefs.sp);
        for (int i = 0; i < Math.min(fitCities, list.size()); i++) {
            LinearLayout g = group(LinearLayout.HORIZONTAL, Gravity.CENTER_VERTICAL);
            TextView name = label(INK2), at = label(INK);
            px(name, size);
            px(at, size * 14 / 13);
            at.setFontFeatureSettings("tnum");
            name.setText(list.get(i).name);
            String t = list.get(i).time(l);
            at.setText(t.replace("  Tomorrow", " +1").replace("  Yesterday", " \u22121"));
            LinearLayout.LayoutParams end = lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0);
            end.setMarginStart(U.dp(6));
            g.addView(name, lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1, 0));
            g.addView(at, end);
            g.setPadding(U.dp(2), 0, U.dp(2), 0);
            g.setContentDescription(list.get(i).name + ", " + t);
            cities.addView(g, lp(LinearLayout.LayoutParams.MATCH_PARENT, rowH, 0, 0));
        }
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
        if (clock) { layClock(); return; }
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
        int c = r.length > 2 ? (Integer) r[2] | 0xff000000 : INK2;
        // a dark calendar color would be lost on the dark card
        eventColor = r.length > 2 && (l.pal.dark || design == DIGITS) && Color.luminance(c) < 0.2f ? lighter(c) : c;
        return (String) r[0];
    }

    private int eventColor;

    private static int lighter(int c) { return Color.rgb((Color.red(c) + 255) / 2, (Color.green(c) + 255) / 2, (Color.blue(c) + 255) / 2); }

    /** {"In 25 min · Title", eventId, calendar color} for the next timed event of the week, or {"", -1}. */
    static Object[] next(android.content.Context l) {
        if (l.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return new Object[]{"", -1L};
        long now = System.currentTimeMillis();
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, now - 6 * 3600_000L);
        ContentUris.appendId(b, now + 7 * 24 * 3600_000L);
        String[] proj = {CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.DISPLAY_COLOR};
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
                    running = new Object[]{"Now · " + title, id, c.getInt(5)}; // the one that began last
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
                return new Object[]{when + " · " + title, id, c.getInt(5)};
            }
            if (running != null) return running;
        } catch (Exception ignored) { }
        return new Object[]{"", -1L};
    }
}

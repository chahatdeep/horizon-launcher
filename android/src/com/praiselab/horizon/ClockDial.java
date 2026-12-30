package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.Calendar;

/** An analog clock face like the iPhone's: ticks, rounded hands and an orange second hand that moves only while it can be seen. */
final class ClockDial extends View {
    private static final int ORANGE = 0xffff9f0a;
    private final int face, ink, quiet, second, red;
    /** The card around the dial has black type. */
    private final boolean light;
    private final boolean figures;
    private String day = "", digits = "", degrees = "";
    private WeatherIcon sky;
    private int margin;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Rect seen = new android.graphics.Rect();
    private final Runnable tick = this::beat;
    private boolean running;

    /** figures: 1 to 12 and the day on it (the large one). */
    ClockDial(Context c, ClockLook look, boolean figures) {
        super(c);
        boolean white = look.whiteFace;
        light = look.light;
        second = look.accent == 0 ? ORANGE : look.accent;
        red = look.day(true);
        face = white ? 0xffffffff : 0xff1c1c1e;
        ink = white ? 0xff111111 : 0xffffffff;
        quiet = white ? 0xff96969a : 0xff8e8e93;
        this.figures = figures;
        p.setTextAlign(Paint.Align.CENTER);
        p.setStrokeCap(Paint.Cap.ROUND);
    }

    /** The time in digits as well, under the hands; "" for none. */
    void setDigits(String s) { digits = s; invalidate(); }

    /** The dial fills a card, this far from its edges, and the weather goes into the card's upper corners, where no hand passes; glyph -1 for none. */
    void setCard(int margin, int glyph, String t) {
        this.margin = margin;
        sky = glyph < 0 ? null : new WeatherIcon(glyph);
        if (sky != null) sky.onLight = light;
        degrees = t;
        invalidate();
    }

    void setDay(String s) { if (!s.equals(day)) day = s; invalidate(); }

    private void beat() {
        if (!running) return;
        if (getGlobalVisibleRect(seen)) invalidate(); // on another page nothing needs drawing
        postDelayed(tick, 1000 - System.currentTimeMillis() % 1000);
    }

    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        removeCallbacks(tick);
        running = visible;
        if (visible) beat();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        running = false;
        removeCallbacks(tick);
    }

    @Override
    protected void onDraw(Canvas c) {
        float s = Math.min(getWidth(), getHeight()) - 2 * margin, r = s / 2f, x = getWidth() / 2f, y = getHeight() / 2f;
        if (s <= 0) return;
        p.setStyle(Paint.Style.FILL);
        p.setColor(face);
        c.drawCircle(x, y, r, p);
        for (int i = 0; i < 60; i++) {
            boolean hour = i % 5 == 0;
            ray(c, x, y, i * 6, r * 0.94f, r * (hour ? 0.86f : 0.90f), s * (hour ? 0.012f : 0.007f), hour ? ink : quiet);
        }
        Calendar now = Calendar.getInstance();
        float sec = now.get(Calendar.SECOND), min = now.get(Calendar.MINUTE) + sec / 60f, hr = now.get(Calendar.HOUR) + min / 60f;
        if (figures) {
            p.setTypeface(U.MEDIUM);
            p.setColor(ink);
            p.setTextSize(s * 0.105f);
            float drop = -(p.ascent() + p.descent()) / 2f;
            for (int i = 1; i <= 12; i++) {
                double a = Math.toRadians(i * 30);
                c.drawText(String.valueOf(i), x + r * 0.69f * (float) Math.sin(a), y - r * 0.69f * (float) Math.cos(a) + drop, p);
            }
            if (sky != null) corners(c, x, y, r);
            boolean both = !digits.isEmpty();
            // the digits keep to the lower half, unless a hand lies over them and the upper half is clearer
            float low = Math.min(off(hr * 30, 180), off(min * 6, 180)), top = Math.min(off(hr * 30, 0), off(min * 6, 0));
            float mid = both && low < 35 && top > low ? -0.37f : 0.36f;
            if (both) {
                p.setColor(ink);
                p.setTextSize(s * 0.1f);
                c.drawText(digits, x, y + r * mid, p);
            }
            p.setColor(red);
            p.setTextSize(s * (both ? 0.056f : 0.066f));
            c.drawText(day, x, y + r * (both ? mid + 0.145f : 0.37f), p);
        }
        hand(c, x, y, hr * 30, r * 0.50f, s, r);
        hand(c, x, y, min * 6, r * 0.80f, s, r);
        ray(c, x, y, sec * 6, -r * 0.18f, r * 0.86f, s * 0.009f, second);
        p.setColor(second);
        c.drawCircle(x, y, s * 0.022f, p);
        p.setColor(face);
        c.drawCircle(x, y, s * 0.009f, p);
    }

    /** Degrees between a hand and a direction. */
    private static float off(float hand, float way) { float d = Math.abs(hand - way) % 360; return Math.min(d, 360 - d); }

    /** The symbol and the temperature, each midway between the dial and a rounded corner of the card. */
    private void corners(Canvas c, float x, float y, float r) {
        float round = U.dp(U.R_CARD), dx = x - round, dy = y - round, far = (float) Math.hypot(dx, dy), free = far + round - r, at = r + free / 2f;
        float ox = dx / far * at, oy = dy / far * at, half = Math.min(free * 0.31f, r * 0.13f);
        sky.setBounds(Math.round(x - ox - half), Math.round(y - oy - half), Math.round(x - ox + half), Math.round(y - oy + half));
        sky.draw(c);
        p.setTypeface(U.MEDIUM);
        p.setColor(light ? 0xff000000 : 0xffffffff);
        p.setTextSize(Math.min(free * 0.42f, r * 0.17f));
        c.drawText(degrees, x + ox, y - oy - (p.ascent() + p.descent()) / 2f, p);
    }

    private void hand(Canvas c, float x, float y, float deg, float to, float s, float r) {
        ray(c, x, y, deg, 0, r * 0.18f, s * 0.014f, ink);
        ray(c, x, y, deg, r * 0.18f, to, s * 0.036f, ink);
    }

    private void ray(Canvas c, float x, float y, float deg, float from, float to, float w, int color) {
        double a = Math.toRadians(deg);
        float sin = (float) Math.sin(a), cos = (float) Math.cos(a);
        p.setStrokeWidth(w);
        p.setColor(color);
        c.drawLine(x + from * sin, y - from * cos, x + to * sin, y - to * cos, p);
    }
}

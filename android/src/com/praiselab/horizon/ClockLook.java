package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

import java.util.Calendar;

/** The colors of the clock card: its background, accent and dial, as chosen in Settings, and the text color that reads on them. */
final class ClockLook {
    static final String AUTO = "auto", WALLPAPER = "wallpaper", CUSTOM = "custom";
    /** Background and accent choices, as hex; the names are what Settings shows and says. */
    static final String[] PAPERS = {AUTO, WALLPAPER, "000000", "1c1c1e", "48484a", "ffffff", "f3ead7", "14213d", "1f5fbf", "0f766e", "2f6b3c", "5b3a8c", "8c2f4b", "b8501f", "cfb87c", CUSTOM};
    static final String[] PAPER_NAMES = {"Automatic", "Match the wallpaper", "Black", "Graphite", "Gray", "White", "Cream", "Navy", "Blue", "Teal", "Green", "Purple", "Berry", "Rust", "Gold", "Custom"};
    static final String[] ACCENTS = {AUTO, WALLPAPER, "ff453a", "ff9f0a", "ffd60a", "cfb87c", "30d158", "40c8e0", "0a84ff", "bf5af2", "ff6482", "ffffff", "000000"};
    static final String[] ACCENT_NAMES = {"Automatic", "Match the wallpaper", "Red", "Orange", "Yellow", "Gold", "Green", "Teal", "Blue", "Purple", "Pink", "White", "Black"};

    /** Black type reads better than white here. */
    final boolean light;
    /** A colored or see-through card: the event is frosted there, its calendar's own tint would fight with it. */
    final boolean frosted;
    /** The dial's face is white. */
    final boolean whiteFace;
    /** The chosen accent, or 0. */
    final int accent;
    private final boolean sky;
    private final int base, clear;

    ClockLook(Context c, Prefs prefs, boolean dark) {
        android.content.SharedPreferences sp = prefs.sp;
        String paper = sp.getString("clockBg", AUTO), tint = sp.getString("clockAccent", AUTO), face = sp.getString("clockFace", AUTO);
        boolean auto = paper.equals(AUTO);
        sky = auto && prefs.clockCard().equals("digits");
        base = auto ? dark ? 0xff1c1c1e : 0xffffffff : paper(c, sp, paper);
        clear = U.clampInt(sp.getInt("clockClear", 0), 0, 90);
        light = !sky && Color.luminance(base) > 0.36f;
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        frosted = sky || clear > 30 || hsv[1] > 0.16f && hsv[2] > 0.16f;
        accent = tint.equals(AUTO) ? 0 : tint.equals(WALLPAPER) ? c.getColor(light ? android.R.color.system_accent1_600 : android.R.color.system_accent1_200) : hex(tint, 0);
        whiteFace = face.equals("white") || !face.equals("black") && !light;
    }

    static int hex(String s, int otherwise) {
        try { return 0xff000000 | Integer.parseInt(s, 16); } catch (NumberFormatException e) { return otherwise; }
    }

    static int paper(Context c, android.content.SharedPreferences sp, String key) {
        if (key.equals(WALLPAPER)) return c.getColor(android.R.color.system_accent1_700);
        if (key.equals(CUSTOM)) return custom(sp.getInt("clockHue", 58), sp.getInt("clockTone", 35));
        return hex(key, 0xff1c1c1e);
    }

    /** hue and tone (dark to light) in percent. */
    static int custom(int hue, int tone) {
        float l = 0.1f + 0.8f * U.clampInt(tone, 0, 100) / 100f, s = 0.6f, v = l + s * Math.min(l, 1 - l);
        return Color.HSVToColor(new float[]{U.clampInt(hue, 0, 100) * 3.59f, 2 * (1 - l / v), v});
    }

    /** The day's name and the red line of the dial. */
    int day(boolean onFace) {
        if (accent != 0) return readable(accent, onFace ? whiteFace : light);
        if (onFace) return 0xffff3b30;
        return frosted ? ink() : light ? 0xffff3b30 : 0xffff6961;
    }

    /** The accent as type: a pale one gets deeper on white, a dark one lighter on black. */
    private static int readable(int c, boolean onLight) {
        for (int i = 0; i < 8 && (onLight ? Color.luminance(c) > 0.3f : Color.luminance(c) < 0.18f); i++) c = U.over(c, onLight ? 0x26000000 : 0x26ffffff);
        return c;
    }

    int ink() { return light ? 0xff000000 : 0xffffffff; }

    Drawable background() {
        int[] at = sky ? hourSky() : frosted ? new int[]{U.over(base, light ? 0x1fffffff : 0x14ffffff), U.over(base, light ? 0x0f000000 : 0x33000000)} : new int[]{base, base};
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, at);
        g.setAlpha(Math.round(255 * (100 - clear) / 100f));
        return g;
    }

    /** Hour, then the sky's color at the top, the middle and the foot; deep enough for white type at every hour. */
    private static final int[][] SKY = {{0, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {5, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {7, 0xff2a3f86, 0xff6a5c98, 0xffa86a62}, {9, 0xff1a58a8, 0xff2c6cb6, 0xff3f80c0},
            {16, 0xff1a5199, 0xff2f69ab, 0xff4a7fb4}, {18, 0xff2b3a78, 0xff6d5a94, 0xffa8665f}, {20, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}, {24, 0xff0f1533, 0xff3a3f78, 0xff7a5a86}};

    private static int[] hourSky() {
        Calendar c = Calendar.getInstance();
        float h = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60f;
        int i = 0;
        while (i < SKY.length - 2 && h >= SKY[i + 1][0]) i++;
        float f = (h - SKY[i][0]) / (SKY[i + 1][0] - SKY[i][0]);
        int[] at = new int[3];
        for (int k = 0; k < 3; k++) at[k] = U.over(SKY[i][k + 1], U.alpha(SKY[i + 1][k + 1], f));
        return at;
    }
}

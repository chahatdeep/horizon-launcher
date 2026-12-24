package com.praiselab.horizon;

import android.app.NotificationManager;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Swipe-down Control Center: separate glass modules on a four-column grid over a blurred Home. Connections and music
 * at the top, then Do Not Disturb, two tall sliders (brightness, volume), round buttons, and the look of Horizon.
 * White on dark in every look, as Home behind it is dimmed.
 */
final class QuickMenu extends FrameLayout {
    private static final int GLASS = 0x33ffffff, INK = 0xffffffff, INK2 = 0xb8ffffff,
            BLUE = 0xff0a84ff, ORANGE = 0xffff9f0a, INDIGO = 0xff5e5ce6;
    private static boolean torchOn;
    private static String torchId;
    private final Launcher l;
    private final FrameLayout grid;
    private final ScrollView scroll;
    private final CameraManager cams;
    private final AudioManager audio;
    private final List<Runnable> states = new ArrayList<>(); // each control reads its state again
    private final CameraManager.TorchCallback torchCb = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String id, boolean on) {
            if (id.equals(torchId)) { torchOn = on; post(QuickMenu.this::sync); }
        }
    };
    private final ContentObserver settings = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean self) { if (!sliding) sync(); } // the volume keys, or brightness set elsewhere
    };
    private final Spring blur = new Spring(260f, 1f);
    private float downY, blurred;
    private boolean sliding;
    private int cell, gap;

    QuickMenu(Launcher l) {
        super(l);
        this.l = l;
        cams = l.getSystemService(CameraManager.class);
        audio = l.getSystemService(AudioManager.class);
        if (torchId == null) torchId = findTorch();
        setWillNotDraw(false);
        setClickable(true);
        setOnClickListener(v -> l.closeQuickMenu());
        scroll = new ScrollView(l);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(0, l.insetTop + U.dp(10), 0, l.insetBottom + U.dp(16));
        grid = new FrameLayout(l);
        grid.setClipChildren(false);
        grid.setOnClickListener(v -> l.closeQuickMenu()); // the space between the modules
        scroll.addView(grid);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        build();
        setAlpha(0f);
        animate().alpha(1f).setDuration(200).withLayer().start();
        blur.start(0f, 1f, 0f, this::blur, null);
        if (Spring.feel != Spring.CALM) for (int i = 0; i < grid.getChildCount(); i++) { // the modules drop in, the upper ones first
            View v = grid.getChildAt(i);
            float y = ((LayoutParams) v.getLayoutParams()).topMargin / (float) U.dp(600);
            v.setTranslationY(-U.dp(36) - U.dp(50) * y);
            v.setScaleX(0.86f);
            v.setScaleY(0.86f);
            v.animate().translationY(0).scaleX(1f).scaleY(1f).setDuration(380).setStartDelay(Math.round(50 * y))
                    .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 1.25f, 0.3f, 1f)).start();
        }
    }

    /** The modules (they slide back up when the menu closes). */
    View panel() { return scroll; }

    private void blur(float p) { blurred = p; l.recede("control", p); }

    /** Home comes back into focus while the menu goes. */
    void leave(boolean animate) {
        if (animate) blur.start(blurred, 0f, 0f, this::blur, () -> l.recede("control", 0f));
        else { blur.cancel(); l.recede("control", 0f); }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        try { cams.registerTorchCallback(torchCb, null); } catch (Exception ignored) { }
        try { l.getContentResolver().registerContentObserver(Settings.System.CONTENT_URI, true, settings); } catch (Exception ignored) { }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        try { cams.unregisterTorchCallback(torchCb); } catch (Exception ignored) { }
        try { l.getContentResolver().unregisterContentObserver(settings); } catch (Exception ignored) { }
    }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) sync(); }

    private final Path all = new Path();
    private final RectF box = new RectF();

    /** The blurred wallpaper over the blurred Home, so its icons are only a hint of color. */
    @Override protected void onDraw(Canvas c) {
        if (!Glass.ready()) { c.drawColor(0xb8101014); return; }
        box.set(0, 0, getWidth(), getHeight());
        all.reset();
        all.addRect(box, Path.Direction.CW);
        int s = c.saveLayerAlpha(box, 222);
        Glass.body(c, all, box, this, 0x80101014);
        c.restoreToCount(s);
    }

    private String findTorch() {
        try {
            for (String id : cams.getCameraIdList()) {
                Boolean f = cams.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (f != null && f) return id;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** The glass of one module: a light fill and an edge that catches the light. */
    private static final class Module extends Drawable {
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF b = new RectF();
        final Glass.Rim rim = new Glass.Rim();
        final float r;
        Module(int color, float radius) { fill.setColor(color); r = radius; }
        @Override protected void onBoundsChange(Rect n) { b.set(n); b.inset(0.5f, 0.5f); Sq.path(path, b, r); }
        @Override public void draw(Canvas c) { c.drawPath(path, fill); Glass.rim(c, path, b, rim); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private float radius() { return cell * 0.5f; }

    private void place(View v, int col, int row, int w, int h) {
        LayoutParams lp = new LayoutParams(w * cell + (w - 1) * gap, h * cell + (h - 1) * gap);
        lp.leftMargin = col * (cell + gap);
        lp.topMargin = head + row * (cell + gap);
        grid.addView(v, lp);
    }

    private int head;

    void build() {
        grid.removeAllViews();
        states.clear();
        int width = Math.min(l.getResources().getDisplayMetrics().widthPixels, U.dp(420)) - U.dp(26) * 2;
        gap = U.dp(14);
        cell = (width - gap * 3) / 4;
        head = U.dp(56);
        ScrollView.LayoutParams glp = new ScrollView.LayoutParams(cell * 4 + gap * 3, ScrollView.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        grid.setLayoutParams(glp);

        // the day and the battery (the status bar above has the time), and Horizon's settings
        TextView date = U.text(l, 16, INK, U.MEDIUM);
        BatteryManager bm = l.getSystemService(BatteryManager.class);
        int batt = bm != null ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        date.setText(DateFormat.format("EEEE, MMMM d", new Date()) + (batt > 0 ? "  \u00b7  " + batt + "%" : ""));
        date.setGravity(Gravity.CENTER_VERTICAL);
        date.setSingleLine(true);
        date.setPadding(U.dp(4), 0, U.dp(52), 0);
        grid.addView(date, new LayoutParams(LayoutParams.MATCH_PARENT, U.dp(44)));
        ImageView gear = icon(Glyph.SETTINGS, INK, U.dp(11));
        gear.setBackground(new Module(GLASS, U.dp(22)));
        gear.setContentDescription("Horizon settings");
        press(gear, () -> open(new Intent(l, SettingsActivity.class)));
        grid.addView(gear, new LayoutParams(U.dp(44), U.dp(44), Gravity.END | Gravity.TOP));

        // connections
        FrameLayout net = new FrameLayout(l);
        net.setBackground(new Module(GLASS, radius()));
        net.setClickable(true);
        int in = U.dp(12), side = (cell * 2 + gap - in * 2 - U.dp(10)) / 2;
        WifiManager wm = l.getApplicationContext().getSystemService(WifiManager.class);
        BluetoothManager bt = l.getSystemService(BluetoothManager.class);
        LocationManager lm = l.getSystemService(LocationManager.class);
        round(net, side, 0, Glyph.AIRPLANE, "Airplane mode", ORANGE, () -> Settings.Global.getInt(l.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1, () -> open(new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)));
        round(net, side, 1, Glyph.LOCATION, "Location", BLUE, () -> lm != null && lm.isLocationEnabled(), () -> open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        round(net, side, 2, Glyph.WIFI, "Wi-Fi", BLUE, () -> wm != null && wm.isWifiEnabled(), () -> open(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
        round(net, side, 3, Glyph.BLUETOOTH, "Bluetooth", BLUE, () -> { try { return bt != null && bt.getAdapter() != null && bt.getAdapter().isEnabled(); } catch (Exception e) { return false; } }, () -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        place(net, 0, 0, 2, 2);

        // music
        NowPlayingCard media = new NowPlayingCard(l, true);
        media.setBackground(new Module(GLASS, radius()));
        Sq.clip(media, Math.round(radius()));
        place(media, 2, 0, 2, 2);

        place(quiet(), 0, 2, 2, 1);
        place(button(Glyph.FLASH, "Flashlight", BLUE, () -> torchOn, this::torch), 0, 3, 1, 1);
        place(button(Glyph.BELL, "Notifications", 0, null, () -> { l.closeQuickMenu(); l.expandShade(); }), 1, 3, 1, 1);
        place(new Tall(true), 2, 2, 1, 2);
        place(new Tall(false), 3, 2, 1, 2);

        place(button(Glyph.TIMER, "Timer", 0, null, () -> open(new Intent(android.provider.AlarmClock.ACTION_SHOW_TIMERS))), 0, 4, 1, 1);
        place(button(Glyph.CAMERA, "Camera", 0, null, () -> open(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))), 1, 4, 1, 1);
        place(button(Glyph.WALLPAPER, "Wallpaper", 0, null, () -> open(Intent.createChooser(new Intent(Intent.ACTION_SET_WALLPAPER), "Set wallpaper"))), 2, 4, 1, 1);
        place(button(Glyph.WIDGETS, "Widgets", 0, null, () -> { l.closeQuickMenu(); l.openWidgets(null, Item.PANEL); }), 3, 4, 1, 1);

        place(look(), 0, 5, 4, 2);
        grid.getChildAt(grid.getChildCount() - 1).getLayoutParams().height = LayoutParams.WRAP_CONTENT;
        sync();
    }

    /** Every control shows what the phone says now. */
    private void sync() { for (Runnable r : states) r.run(); }

    private interface State { boolean on(); }

    private ImageView icon(int glyph, int color, int pad) {
        ImageView v = new ImageView(l);
        v.setImageDrawable(new Glyph(glyph, color));
        v.setPadding(pad, pad, pad, pad);
        return v;
    }

    /** A control gives a little under the finger and springs back. */
    private void press(View v, Runnable r) {
        v.setOnClickListener(x -> { x.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); r.run(); });
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) x.animate().scaleX(0.93f).scaleY(0.93f).setStartDelay(0).setDuration(90).start();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)
                x.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(320).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 1.6f, 0.4f, 1f)).start();
            return false;
        });
    }

    /** One of the four round switches in the connections module: filled with its color while on. */
    private void round(FrameLayout into, int side, int at, int glyph, String name, int color, State state, Runnable tap) {
        ImageView v = icon(glyph, INK, Math.round(side * 0.27f));
        states.add(() -> {
            boolean on = state.on();
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(on ? color : 0x2effffff);
            v.setBackground(d);
            v.setContentDescription(name + (on ? ", on" : ", off"));
        });
        press(v, tap);
        LayoutParams lp = new LayoutParams(side, side);
        lp.leftMargin = U.dp(12) + (at % 2) * (side + U.dp(10));
        lp.topMargin = U.dp(12) + (at / 2) * (side + U.dp(10));
        into.addView(v, lp);
    }

    /** A round button of one cell; a switch turns white with a colored symbol while on. */
    private View button(int glyph, String name, int color, State state, Runnable tap) {
        ImageView v = icon(glyph, INK, Math.round(cell * 0.29f));
        v.setBackground(new Module(GLASS, cell / 2f));
        v.setContentDescription(name);
        if (state != null) states.add(() -> {
            boolean on = state.on();
            v.setImageDrawable(new Glyph(glyph, on ? color : INK));
            v.setBackground(new Module(on ? 0xf2ffffff : GLASS, cell / 2f));
            v.setContentDescription(name + (on ? ", on" : ", off"));
        });
        press(v, tap);
        return v;
    }

    /** Do Not Disturb: two cells wide, with its name. */
    private View quiet() {
        LinearLayout v = new LinearLayout(l);
        v.setGravity(Gravity.CENTER_VERTICAL);
        int pad = U.dp(10), side = cell - pad * 2;
        ImageView i = icon(Glyph.MOON, INK, Math.round(side * 0.25f));
        v.setPadding(pad, 0, pad, 0);
        v.addView(i, new LinearLayout.LayoutParams(side, side));
        TextView t = U.text(l, 14, INK, U.MEDIUM);
        t.setText("Do Not\nDisturb");
        t.setMaxLines(2);
        t.setPadding(U.dp(10), 0, 0, 0);
        v.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        states.add(() -> {
            NotificationManager nm = l.getSystemService(NotificationManager.class);
            boolean on = nm != null && nm.getCurrentInterruptionFilter() > NotificationManager.INTERRUPTION_FILTER_ALL;
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(on ? INDIGO : 0x2effffff);
            i.setBackground(d);
            t.setTextColor(on ? 0xff1c1c1e : INK);
            v.setBackground(new Module(on ? 0xf2ffffff : GLASS, cell / 2f));
            v.setContentDescription("Do Not Disturb" + (on ? ", on" : ", off"));
        });
        press(v, this::dnd);
        return v;
    }

    /** A tall slider, as in Control Center: drag anywhere on it, and it stretches a little past its ends. */
    private final class Tall extends View {
        final boolean light; // brightness; otherwise the media volume
        final Path path = new Path();
        final RectF b = new RectF();
        final Glass.Rim rim = new Glass.Rim();
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Glyph white, dark;
        final Spring back = new Spring(320f, 0.62f, 0.5f);
        float v, from, startY, pull;
        boolean held;

        Tall(boolean light) {
            super(l);
            this.light = light;
            white = new Glyph(light ? Glyph.SUN : Glyph.VOLUME, INK);
            dark = new Glyph(light ? Glyph.SUN : Glyph.VOLUME, 0xff6e6e73);
            setFocusable(true);
            states.add(() -> { if (!held) { v = read(); invalidate(); describe(); } });
        }

        private void describe() { setContentDescription((light ? "Brightness, " : "Volume, ") + Math.round(v * 100) + "%"); }

        private float read() {
            if (!light) return audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int x = Settings.System.getInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return (float) Math.pow(U.clamp(x / 255f, 0f, 1f), 1 / 2.2); // even steps to the eye
        }

        private void write() {
            try {
                if (light) {
                    Settings.System.putInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                    Settings.System.putInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.max(1, Math.round(255 * (float) Math.pow(v, 2.2))));
                } else {
                    int n = Math.round(v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    if (n != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0);
                }
            } catch (Exception ignored) { } // Do Not Disturb may refuse a change of volume
        }

        private boolean allowed() { return !light || Settings.System.canWrite(l); }

        private void ask() {
            U.toast(l, "Allow Horizon to change system settings to adjust brightness here");
            open(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + l.getPackageName())));
        }

        private void stretch(float p) { // p in pixels past an end: up is negative
            pull = p;
            float k = Math.abs(p) / Math.max(1f, getHeight());
            setPivotY(p < 0 ? getHeight() : 0);
            setScaleY(1f + k * 0.6f);
            setScaleX(1f - k * 0.25f);
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { b.set(0.5f, 0.5f, w - 0.5f, h - 0.5f); Sq.path(path, b, w / 2f); setPivotX(w / 2f); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    animate().cancel();
                    back.cancel();
                    held = sliding = true;
                    startY = e.getRawY();
                    from = v;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!allowed()) return true;
                    float at = from - (e.getRawY() - startY) / getHeight(), n = U.clamp(at, 0f, 1f);
                    float over = (at - n) * getHeight(), lim = U.dp(46);
                    stretch(-Math.signum(over) * lim * (1f - (float) Math.exp(-Math.abs(over) / (lim * 3))));
                    if (n != v) {
                        if (n == 0f || n == 1f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        v = n;
                        write();
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    held = sliding = false;
                    if (!allowed()) { if (e.getActionMasked() == MotionEvent.ACTION_UP) ask(); return true; }
                    describe();
                    if (pull != 0) back.start(pull, 0f, 0f, this::stretch, null);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setClassName("android.widget.SeekBar");
            i.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, v * 100));
            if (v < 1f) i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (v > 0f) i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int a, Bundle args) {
            if (a != AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && a != AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return super.performAccessibilityAction(a, args);
            if (!allowed()) { ask(); return true; }
            v = U.clamp(v + (a == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 0.1f : -0.1f), 0f, 1f);
            write();
            describe();
            invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), s = Math.round(w * 0.42f), x = (w - s) / 2, y = h - Math.round(w * 0.3f) - s;
            float top = h - h * v;
            int save = c.save();
            c.clipPath(path);
            c.drawColor(GLASS);
            fill.setColor(0xf2ffffff);
            c.drawRect(0, top, w, h, fill);
            white.setBounds(x, y, x + s, y + s);
            dark.setBounds(x, y, x + s, y + s);
            int in = c.save(); // the symbol is white on glass and gray on the white part
            c.clipRect(0, 0, w, top);
            white.draw(c);
            c.restoreToCount(in);
            c.clipRect(0, top, w, h);
            dark.draw(c);
            c.restoreToCount(save);
            Glass.rim(c, path, b, rim);
        }
    }

    /** How Horizon looks: a swatch per style, and light, dark or as the phone. */
    private View look() {
        LinearLayout look = new LinearLayout(l);
        look.setOrientation(LinearLayout.VERTICAL);
        look.setBackground(new Module(GLASS, radius()));
        look.setPadding(U.dp(14), U.dp(16), U.dp(14), U.dp(14));
        look.setClickable(true);
        String style = l.prefs.style(), mode = l.prefs.mode();
        LinearLayout styles = new LinearLayout(l);
        for (int i = 0; i < U.STYLES.length; i++) styles.addView(styleChip(U.STYLE_NAMES[i], U.STYLES[i], U.STYLES[i].equals(style)));
        look.addView(styles);
        LinearLayout seg = new LinearLayout(l);
        seg.setBackground(U.round(0x2effffff, 20));
        seg.setPadding(U.dp(3), U.dp(3), U.dp(3), U.dp(3));
        for (int i = 0; i < U.MODES.length; i++) {
            final String key = U.MODES[i];
            boolean on = key.equals(mode);
            TextView b = U.text(l, 14, on ? 0xff1c1c1e : INK, U.MEDIUM);
            b.setText(U.MODE_NAMES[i]);
            b.setGravity(Gravity.CENTER);
            b.setContentDescription(U.MODE_NAMES[i] + (on ? ", selected" : ""));
            if (on) b.setBackground(U.round(0xf2ffffff, 17));
            b.setOnClickListener(v -> l.setLook(null, key));
            seg.addView(b, new LinearLayout.LayoutParams(0, U.dp(36), 1));
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = U.dp(14);
        look.addView(seg, slp);
        return look;
    }

    private View styleChip(String name, String key, boolean on) {
        LinearLayout c = new LinearLayout(l);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout ring = new FrameLayout(l);
        GradientDrawable rg = new GradientDrawable();
        rg.setShape(GradientDrawable.OVAL);
        rg.setColor(0);
        rg.setStroke(U.dp(2.5f), on ? INK : 0);
        ring.setBackground(rg);
        View sw = new View(l);
        GradientDrawable g = swatch(key);
        g.setShape(GradientDrawable.OVAL);
        sw.setBackground(g);
        ring.addView(sw, new LayoutParams(U.dp(36), U.dp(36), Gravity.CENTER));
        c.addView(ring, new LinearLayout.LayoutParams(U.dp(46), U.dp(46)));
        TextView t = U.text(l, 12, on ? INK : INK2, on ? U.MEDIUM : U.REGULAR);
        t.setText(name.replace("Modern Android", "Android").replace("Material You", "Material"));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tl.topMargin = U.dp(5);
        c.addView(t, tl);
        c.setContentDescription(name + " look" + (on ? ", selected" : ""));
        c.setOnClickListener(v -> l.setLook(key, null));
        c.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return c;
    }

    private GradientDrawable swatch(String key) {
        int[] colors;
        switch (key) {
            case "glass": colors = new int[]{0xccffffff, 0x66ffffff}; break;
            case "spatial": colors = new int[]{0xff6c727c, 0xff3a3e45}; break;
            case "material": colors = new int[]{0xffd3e3fd, 0xff4f6f9f}; break;
            case "tiles": colors = new int[]{0xff0078d7, 0xffe81123}; break;
            default: colors = new int[]{0xfff1f3f6, 0xff2a2d36};
        }
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        g.setStroke(U.dp(1), 0x33ffffff);
        return g;
    }

    private void open(Intent i) {
        l.closeQuickMenu();
        l.startSafely(i);
    }

    private void torch() {
        if (torchId == null) { U.toast(l, "This phone has no flashlight"); return; }
        try { cams.setTorchMode(torchId, !torchOn); } catch (Exception e) { U.toast(l, "The flashlight is busy"); }
    }

    private void dnd() {
        NotificationManager nm = l.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (!nm.isNotificationPolicyAccessGranted()) {
            U.toast(l, "Allow Horizon to manage Do Not Disturb, then tap again");
            open(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            return;
        }
        boolean on = nm.getCurrentInterruptionFilter() > NotificationManager.INTERRUPTION_FILTER_ALL;
        nm.setInterruptionFilter(on ? NotificationManager.INTERRUPTION_FILTER_ALL : NotificationManager.INTERRUPTION_FILTER_PRIORITY);
        sync();
        postDelayed(() -> { if (isAttachedToWindow()) sync(); }, 400); // Android applies it a moment later: the tile follows
        // Android 15 lets an app end only the Do Not Disturb it started; one you or a schedule turned on stays on
        if (on) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (nm.getCurrentInterruptionFilter() <= NotificationManager.INTERRUPTION_FILTER_ALL) return;
            U.toast(l, "Do Not Disturb was turned on outside Horizon. Turn it off here.");
            open(new Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS));
        }, 400);
    }

    // a long swipe up anywhere but on a slider closes the menu (when there is nothing more to scroll)
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) downY = e.getY();
        if (a == MotionEvent.ACTION_UP && !sliding && e.getY() - downY < -U.dp(90) && !scroll.canScrollVertically(1)) {
            MotionEvent x = MotionEvent.obtain(e);
            x.setAction(MotionEvent.ACTION_CANCEL); // the control under the finger springs back, untapped
            super.dispatchTouchEvent(x);
            x.recycle();
            l.closeQuickMenu();
            return true;
        }
        return super.dispatchTouchEvent(e);
    }
}

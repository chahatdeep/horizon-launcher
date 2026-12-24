package com.praiselab.horizon;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.NotificationManager;
import android.bluetooth.BluetoothManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Control Center: glass modules on a four-column grid over a blurred Home, laid out as on an iPhone. It follows the
 * finger that pulls it down and springs from there. Connections, music, rotation lock, screen mirroring, Focus and two
 * tall sliders stay in place; the round controls below are yours to add and remove (the plus). Holding a module opens it
 * large: the flashlight's brightness, the list of connections or Focus modes, the player.
 */
final class QuickMenu extends FrameLayout {
    private static final int GLASS = 0x33ffffff, OFF = 0x2effffff, ON = 0xf5ffffff, INK = 0xffffffff, INK2 = 0xb3ffffff,
            BLUE = 0xff0a84ff, GREEN = 0xff30d158, ORANGE = 0xffff9f0a, INDIGO = 0xff5e5ce6, RED = 0xffff453a, YELLOW = 0xffffcc00;
    static final String PREF = "ccControls", USUAL = "flash,timer,calc,camera,bell,dark,wallpaper,widgets";

    private static boolean torchOn;
    private static String torchId;
    private static int torchLevel, torchMax = 1; // brightness steps; 1: this flash is only on or off
    private static volatile int torchWant;
    private static final ExecutorService torchWork = Executors.newSingleThreadExecutor();

    private final Launcher l;
    private final FrameLayout grid;
    private final ScrollView scroll;
    private final CameraManager cams;
    private final AudioManager audio;
    private final int slop;
    private final List<Runnable> states = new ArrayList<>(); // each control reads its state again
    private final CameraManager.TorchCallback torchCb = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String id, boolean on) {
            if (id.equals(torchId)) { torchOn = on; post(QuickMenu.this::sync); }
        }
        @Override public void onTorchStrengthLevelChanged(String id, int level) { // Android 13 and up
            if (id.equals(torchId)) { torchLevel = level; post(QuickMenu.this::sync); }
        }
    };
    private final ContentObserver settings = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean self) { if (!sliding) sync(); } // the volume keys, or brightness set elsewhere
    };
    private boolean sliding;
    private int cell, gap, head;
    private float k = 1f;

    QuickMenu(Launcher l) {
        super(l);
        this.l = l;
        cams = l.getSystemService(CameraManager.class);
        audio = l.getSystemService(AudioManager.class);
        slop = ViewConfiguration.get(l).getScaledTouchSlop();
        if (torchId == null) torchId = findTorch();
        setWillNotDraw(false);
        setClickable(true);
        setOnClickListener(v -> tapOutside());
        scroll = new ScrollView(l);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(0, l.insetTop + U.dp(6), 0, l.insetBottom + U.dp(16));
        grid = new FrameLayout(l);
        grid.setClipChildren(false);
        grid.setOnClickListener(v -> tapOutside()); // the space between the modules
        scroll.addView(grid);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        build();
        apply(0f);
    }

    private int dp(float v) { return U.dp(v * k); }

    /** Text as large as the modules, not as the phone's text size: it has to fit them. Larger text settings still count a little. */
    private TextView text(float size, int color, Typeface tf) {
        TextView t = U.text(l, size, color, tf);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(size) * U.clamp(getResources().getConfiguration().fontScale, 1f, 1.15f));
        return t;
    }

    // ---------- the panel's own motion ----------

    private final Spring spring = new Spring(210f, 0.8f), quick = new Spring(330f, 1f);
    private float at, pullFrom, pullY;
    private boolean leaving;

    /** Opened by a tap or a menu entry: it springs in by itself. */
    void open() { spring.start(at, 1f, 2f, this::apply, null); }

    private float reach() { return U.dp(300); }

    /** A finger takes the panel at height y (its opening swipe, or a swipe up that puts it away). */
    void grab(float y) { spring.cancel(); quick.cancel(); pullY = y; pullFrom = at; }

    void pull(float y) {
        float p = pullFrom + (y - pullY) / reach();
        apply(p <= 1f ? Math.max(0f, p) : 1f + 0.2f * (1f - (float) Math.exp(-(p - 1f) * 1.3f))); // past its place it stretches
    }

    void letGo(float vy) {
        float v = vy / reach();
        if (v < -1.3f || (at < 0.42f && v < 1f)) l.closeQuickMenu(v);
        else spring.start(at, 1f, U.clamp(v, -8f, 8f), this::apply, null);
    }

    /** Back up and out; end runs when nothing is left on screen. */
    void leave(float v, Runnable end) {
        leaving = true;
        spring.cancel();
        endWiggle();
        quick.start(at, 0f, U.clamp(v, -10f, 0f), this::apply, end);
    }

    void gone() {
        spring.cancel();
        quick.cancel();
        grow.cancel();
        endWiggle();
        if (l.quick == null || l.quick == this) l.recede("control", 0f);
    }

    /** p: 0 is Home, 1 is the open panel, a little more is the panel stretched. The upper modules arrive first. */
    private void apply(float p) {
        at = p;
        if (!leaving || l.quick == null) l.recede("control", U.clamp(p, 0f, 1f)); // one that is opened again meanwhile has Home's blur
        invalidate();
        float total = Math.max(1f, dp(620)), over = Math.max(0f, p - 1f), in = Math.min(p, 1f);
        boolean calm = Spring.feel == Spring.CALM;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            LayoutParams lp = (LayoutParams) v.getLayoutParams();
            float y = lp.topMargin + (lp.height > 0 ? lp.height : cell) / 2f, late = Math.min(1f, y / total) * 0.32f;
            float q = U.clamp((in - late) / (1f - 0.32f), 0f, 1f);
            if (in >= 1f) q = 1f;
            v.setAlpha(U.clamp(q * 1.6f, 0f, 1f));
            if (calm) { v.setTranslationY(0); continue; }
            float s = 0.62f + 0.38f * q;
            v.setTranslationY(-(1f - q) * (U.dp(56) + y * 0.42f) + over * y * 0.42f);
            v.setScaleX(s * (1f - over * 0.12f));
            v.setScaleY(s * (1f + over * 0.3f));
        }
    }

    // a swipe up anywhere but on a slider puts the panel away, following the finger; a pull down stretches it
    private float downX, downY, rawX, rawY;
    private boolean moving, dragged;
    private VelocityTracker vt;

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        heldY = e.getRawY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { rawX = e.getRawX(); rawY = heldY; dragged = false; }
        else if (Math.hypot(e.getRawX() - rawX, heldY - rawY) > slop) dragged = true;
        if (leaving) return true; // on its way out: a second tap must not open what is behind it
        return super.dispatchTouchEvent(e);
    }

    private void track(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { if (vt != null) vt.recycle(); vt = VelocityTracker.obtain(); }
        if (vt != null) vt.addMovement(e);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        track(e);
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); moving = false; return false; }
        return e.getActionMasked() == MotionEvent.ACTION_MOVE && takes(e);
    }

    private boolean takes(MotionEvent e) {
        if (moving) return true;
        float dx = e.getX() - downX, dy = e.getY() - downY;
        if (over != null || editing || Math.abs(dy) < slop || Math.abs(dy) < Math.abs(dx)) return false;
        if (scroll.canScrollVertically(dy < 0 ? 1 : -1)) return false;
        moving = true;
        grab(downY + Math.signum(dy) * slop); // from where the finger landed: a quick flick is only one or two events
        pull(e.getY());
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a != MotionEvent.ACTION_DOWN) track(e);
        if (a == MotionEvent.ACTION_MOVE && takes(e)) { setPressed(false); pull(e.getY()); return true; }
        if (moving && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)) {
            moving = false;
            float v = 0;
            if (vt != null) { vt.computeCurrentVelocity(1000); v = vt.getYVelocity(); }
            if (a == MotionEvent.ACTION_UP) pull(e.getY());
            letGo(a == MotionEvent.ACTION_UP ? v : 0);
            MotionEvent x = MotionEvent.obtain(e);
            x.setAction(MotionEvent.ACTION_CANCEL);
            super.onTouchEvent(x);
            x.recycle();
            return true;
        }
        return super.onTouchEvent(e);
    }

    private void tapOutside() { if (!dragged && !back()) // a drag that ends on empty space is not a tap
             l.closeQuickMenu(); }

    /** Back closes what is open inside the panel first. */
    boolean back() {
        if (over != null && !shrinking) { shrink(); return true; }
        if (editing) { edit(false); return true; }
        return false;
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
        if (vt != null) { vt.recycle(); vt = null; }
    }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) sync(); }

    private final Path all = new Path();
    private final RectF box = new RectF();

    /** The blurred wallpaper over the blurred Home, so its icons are only a hint of color. */
    @Override protected void onDraw(Canvas c) {
        float p = U.clamp(at, 0f, 1f);
        if (!Glass.ready()) { c.drawColor(U.alpha(0xff101014, 0.72f * p)); return; }
        box.set(0, 0, getWidth(), getHeight());
        all.reset();
        all.addRect(box, Path.Direction.CW);
        int s = c.saveLayerAlpha(box, Math.round(205 * p));
        Glass.body(c, all, box, this, 0x5c0c0c10);
        c.restoreToCount(s);
    }

    // ---------- modules ----------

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

    private static Drawable disc(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private float radius() { return cell * 0.5f; }

    private int span(int n) { return n * cell + (n - 1) * gap; }

    private LayoutParams spot(int col, int row, int w, int h) {
        LayoutParams lp = new LayoutParams(span(w), span(h));
        lp.leftMargin = col * (cell + gap);
        lp.topMargin = head + row * (cell + gap);
        return lp;
    }

    private void place(View v, int col, int row, int w, int h) { grid.addView(v, spot(col, row, w, h)); }

    private interface State { boolean on(); }

    void build() {
        shrinkNow();
        endWiggle();
        grid.removeAllViews();
        states.clear();
        android.util.DisplayMetrics dm = l.getResources().getDisplayMetrics();
        // the whole width of a phone, whatever its display size setting; on a wide screen, what its height has room for
        int width = Math.round(Math.min(dm.widthPixels * 0.87f, dm.heightPixels * 0.5f));
        k = 1f;
        k = U.clamp(width / (float) U.dp(360), 0.6f, 1.9f); // icons and text grow with the modules
        gap = dp(15);
        cell = (width - gap * 3) / 4;
        head = dp(50);
        grid.setLayoutParams(new ScrollView.LayoutParams(span(4), ScrollView.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        // plus: your own controls. Gear: Horizon's settings (an iPhone has its power button here, which Android keeps to itself)
        ImageView add = corner(Symbol.PLUS, "Edit controls", () -> edit(!editing));
        grid.addView(add, new LayoutParams(dp(44), dp(44), Gravity.START | Gravity.TOP));
        ImageView gear = corner(Symbol.GEAR, "Horizon settings", () -> open(new Intent(l, SettingsActivity.class)));
        grid.addView(gear, new LayoutParams(dp(44), dp(44), Gravity.END | Gravity.TOP));

        place(connections(), 0, 0, 2, 2);

        NowPlayingCard media = new NowPlayingCard(l, true);
        media.setBackground(new Module(GLASS, radius()));
        Sq.clip(media, Math.round(radius()));
        media.setOnLongClickListener(v -> {
            NowPlayingCard big = new NowPlayingCard(l, true);
            big.setBackground(new Module(GLASS, radius()));
            Sq.clip(big, Math.round(radius()));
            expand(media, big, span(4), dp(196));
            return true;
        });
        place(media, 2, 0, 2, 2);

        place(button(Symbol.LOCK, "Rotation lock", RED, this::locked, this::lock), 0, 2, 1, 1);
        place(button(Symbol.MIRROR, "Screen mirroring", 0, null, this::mirror), 1, 2, 1, 1);
        place(focus(), 0, 3, 2, 1);
        Tall light = new Tall(Tall.LIGHT, false), sound = new Tall(Tall.SOUND, false);
        place(light, 2, 2, 1, 2);
        place(sound, 3, 2, 1, 2);

        controls();
        base = states.size();
        sync();
        apply(at);
    }

    private ImageView corner(int symbol, String name, Runnable tap) {
        ImageView v = icon(symbol, INK, dp(11));
        v.setContentDescription(name);
        press(v, tap);
        return v;
    }

    /** Every control shows what the phone says now. */
    private void sync() { for (Runnable r : new ArrayList<>(states)) r.run(); }

    private ImageView icon(int symbol, int color, int pad) {
        ImageView v = new ImageView(l);
        v.setImageDrawable(new Symbol(symbol, color));
        v.setPadding(pad, pad, pad, pad);
        return v;
    }

    /** A control gives a little under the finger and springs back. */
    private void press(View v, Runnable r) {
        v.setOnClickListener(x -> { x.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); r.run(); });
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (handed(e)) return false; // the finger that held it now moves the large slider
            if (a == MotionEvent.ACTION_DOWN) x.animate().scaleX(0.92f).scaleY(0.92f).setDuration(110).start();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)
                x.animate().scaleX(1f).scaleY(1f).setDuration(360).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 1.7f, 0.4f, 1f)).start();
            return false;
        });
    }

    /** Airplane mode, Bluetooth and Wi-Fi, and a group of the smaller ones. Holding it lists them all by name. */
    private View connections() {
        FrameLayout net = new FrameLayout(l);
        net.setBackground(new Module(GLASS, radius()));
        int in = dp(13), between = dp(11), side = (span(2) - in * 2 - between) / 2;
        for (int i = 0; i < 3; i++) {
            Link n = link(i);
            ImageView v = icon(n.symbol, INK, Math.round(side * 0.25f));
            state(v, n);
            press(v, n.tap);
            hold(v, () -> openLinks(net));
            LayoutParams lp = new LayoutParams(side, side);
            lp.leftMargin = in + (i % 2) * (side + between);
            lp.topMargin = in + (i / 2) * (side + between);
            net.addView(v, lp);
        }
        FrameLayout few = new FrameLayout(l);
        int small = Math.round(side * 0.44f), rest = side - small * 2;
        for (int i = 0; i < 3; i++) {
            Link n = link(3 + i);
            ImageView v = icon(n.symbol, INK, Math.round(small * 0.22f));
            state(v, n);
            LayoutParams lp = new LayoutParams(small, small);
            lp.leftMargin = (i % 2) * (small + rest);
            lp.topMargin = (i / 2) * (small + rest);
            few.addView(v, lp);
        }
        few.setContentDescription("More connections");
        press(few, () -> openLinks(net));
        LayoutParams lp = new LayoutParams(side, side);
        lp.leftMargin = lp.topMargin = in + side + between;
        net.addView(few, lp);
        net.setContentDescription("Connections");
        press(net, () -> openLinks(net));
        hold(net, () -> openLinks(net));
        return net;
    }

    private static final class Link {
        final int symbol, color; final String name; final State state; final Runnable tap;
        Link(int symbol, String name, int color, State state, Runnable tap) { this.symbol = symbol; this.name = name; this.color = color; this.state = state; this.tap = tap; }
    }

    private Link link(int i) {
        ContentResolver r = l.getContentResolver();
        switch (i) {
            case 0: return new Link(Symbol.AIRPLANE, "Airplane Mode", ORANGE, () -> Settings.Global.getInt(r, Settings.Global.AIRPLANE_MODE_ON, 0) == 1, () -> open(new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)));
            case 1: return new Link(Symbol.BLUETOOTH, "Bluetooth", BLUE, () -> { BluetoothManager b = l.getSystemService(BluetoothManager.class); return b != null && b.getAdapter() != null && b.getAdapter().isEnabled(); }, () -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
            case 2: return new Link(Symbol.WIFI, "Wi-Fi", BLUE, () -> { WifiManager w = l.getApplicationContext().getSystemService(WifiManager.class); return w != null && w.isWifiEnabled(); }, () -> open(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
            case 3: return new Link(Symbol.CELLULAR, "Cellular Data", GREEN, () -> { TelephonyManager t = l.getSystemService(TelephonyManager.class); return t != null && t.isDataEnabled(); }, () -> open(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
            case 4: return new Link(Symbol.LOCATION, "Location", BLUE, () -> { LocationManager m = l.getSystemService(LocationManager.class); return m != null && m.isLocationEnabled(); }, () -> open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
            default: return new Link(Symbol.HOTSPOT, "Hotspot", GREEN, null, () -> open(new Intent("android.settings.TETHER_SETTINGS")));
        }
    }

    private static boolean ask(State s) { try { return s != null && s.on(); } catch (Exception e) { return false; } }

    private void state(ImageView v, Link n) {
        states.add(() -> {
            boolean on = ask(n.state);
            v.setBackground(disc(on ? n.color : OFF));
            v.setContentDescription(n.name + (n.state == null ? "" : on ? ", on" : ", off"));
        });
    }

    private void openLinks(View from) {
        FrameLayout f = new FrameLayout(l);
        f.setBackground(new Module(GLASS, radius()));
        f.setClickable(true);
        int in = dp(24), side = dp(62), w = span(4), colW = (w - in * 2) / 2, rowH = dp(124);
        for (int i = 0; i < 6; i++) {
            Link n = link(i);
            LinearLayout c = new LinearLayout(l);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView v = icon(n.symbol, INK, Math.round(side * 0.25f));
            state(v, n);
            c.addView(v, new LinearLayout.LayoutParams(side, side));
            TextView name = text(14, INK, U.MEDIUM), sub = text(13, INK2, U.REGULAR);
            name.setText(n.name);
            name.setPadding(0, dp(7), 0, 0);
            states.add(() -> sub.setText(n.state == null ? "Settings" : ask(n.state) ? "On" : "Off"));
            c.addView(name, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            c.addView(sub, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            press(c, n.tap);
            LayoutParams lp = new LayoutParams(colW, rowH);
            lp.leftMargin = in + (i % 2) * colW;
            lp.topMargin = in + (i / 2) * rowH;
            f.addView(c, lp);
        }
        expand(from, f, w, in * 2 + rowH * 3 - dp(10));
        sync();
    }

    /** A round button of one cell; a switch turns white with a colored symbol while on. */
    private View button(int symbol, String name, int color, State state, Runnable tap) {
        ImageView v = icon(symbol, INK, Math.round(cell * 0.28f));
        v.setBackground(new Module(GLASS, cell / 2f));
        v.setContentDescription(name);
        if (state != null) states.add(new Runnable() {
            int was = -1;
            @Override public void run() {
                boolean on = ask(state);
                if (was == (on ? 1 : 0)) return;
                was = on ? 1 : 0;
                v.setImageDrawable(new Symbol(symbol, on ? color : INK));
                v.setBackground(new Module(on ? ON : GLASS, cell / 2f));
                v.setContentDescription(name + (on ? ", on" : ", off"));
            }
        });
        press(v, tap);
        return v;
    }

    // ---------- rotation, mirroring ----------

    private boolean locked() { return Settings.System.getInt(l.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 0; }

    private void lock() {
        if (!Settings.System.canWrite(l)) { askWrite("lock the rotation"); return; }
        boolean to = !locked();
        try { Settings.System.putInt(l.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, to ? 0 : 1); } catch (Exception ignored) { }
        U.toast(l, to ? "Rotation Lock: On" : "Rotation Lock: Off");
        sync();
    }

    private void mirror() {
        Intent smart = new Intent("com.samsung.wfd.LAUNCH_WFD_PICKER_DLG"); // a Samsung's Smart View; others have Android's cast page
        open(smart.resolveActivity(l.getPackageManager()) != null ? smart : new Intent(Settings.ACTION_CAST_SETTINGS));
    }

    private void askWrite(String what) {
        U.toast(l, "Allow Horizon to change system settings to " + what + " here");
        open(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + l.getPackageName())));
    }

    // ---------- Focus ----------

    private static int symbolOf(int i) { return Focus.GLYPHS[i]; }

    private Drawable focusIcon(int i, int color) { return i <= 0 ? new Symbol(Symbol.MOON, color) : new Glyph(symbolOf(i), color); }

    /** The symbol turns the last mode on and off, the name opens the list. */
    private View focus() {
        LinearLayout v = new LinearLayout(l);
        v.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(11), side = cell - pad * 2;
        ImageView i = new ImageView(l);
        int in = Math.round(side * 0.24f);
        i.setPadding(in, in, in, in);
        v.setPadding(pad, 0, pad, 0);
        v.addView(i, new LinearLayout.LayoutParams(side, side));
        TextView t = text(15, INK, U.MEDIUM);
        t.setMaxLines(2);
        t.setPadding(dp(10), 0, 0, 0);
        v.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        states.add(() -> {
            String id = Focus.on(l);
            boolean on = !id.isEmpty() || Focus.silent(l);
            int n = Math.max(0, Focus.index(id));
            i.setImageDrawable(focusIcon(n, INK));
            i.setBackground(disc(on ? INDIGO : OFF));
            t.setText(on ? Focus.NAMES[n] : "Focus");
            t.setTextColor(on ? 0xff1c1c1e : INK);
            v.setBackground(new Module(on ? ON : GLASS, cell / 2f));
            v.setContentDescription(on ? Focus.NAMES[n] + ", on" : "Focus, off");
        });
        press(i, () -> {
            String id = Focus.on(l);
            if (!id.isEmpty() || Focus.silent(l)) endFocus(); else startFocus(l.prefs.sp.getString("ccFocus", "dnd"));
        });
        i.setContentDescription("Turn Focus on or off");
        press(v, () -> openFocus(v));
        hold(v, () -> openFocus(v));
        hold(i, () -> openFocus(v));
        return v;
    }

    private void startFocus(String id) {
        if (Focus.needsAccess(l, id)) {
            U.toast(l, "Allow Horizon to manage Do Not Disturb, then tap again");
            open(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            return;
        }
        l.prefs.sp.edit().putString("ccFocus", id).apply();
        Focus.start(l, id);
        l.focusChanged();
        later();
    }

    private void endFocus() {
        if (!Focus.on(l).isEmpty()) { Focus.stop(l); l.focusChanged(); later(); return; }
        NotificationManager nm = l.getSystemService(NotificationManager.class);
        if (nm == null || !Focus.allowed(l)) { open(new Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)); return; }
        try { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL); } catch (Exception ignored) { }
        later();
        // Android 15 lets an app end only the Do Not Disturb it started; one you or a schedule turned on stays on
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!Focus.silent(l)) return;
            U.toast(l, "Do Not Disturb was turned on outside Horizon. Turn it off here.");
            open(new Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS));
        }, 500);
    }

    /** Android applies some changes a moment later: the controls follow. */
    private void later() { sync(); postDelayed(() -> { if (isAttachedToWindow()) sync(); }, 700); }

    private void openFocus(View from) {
        LinearLayout list = new LinearLayout(l);
        list.setOrientation(LinearLayout.VERTICAL);
        int row = dp(66), space = dp(10), w = Math.round(span(4) * 0.86f);
        for (int n = 0; n < Focus.IDS.length; n++) {
            final int i = n;
            LinearLayout r = new LinearLayout(l);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12), 0, dp(18), 0);
            ImageView v = new ImageView(l);
            int side = dp(42), in = dp(10);
            v.setPadding(in, in, in, in);
            r.addView(v, new LinearLayout.LayoutParams(side, side));
            LinearLayout words = new LinearLayout(l);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(12), 0, 0, 0);
            TextView name = text(16, INK, U.MEDIUM), sub = text(12.5f, INK2, U.REGULAR);
            name.setText(Focus.NAMES[i]);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(name);
            words.addView(sub);
            r.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            states.add(() -> {
                boolean on = Focus.IDS[i].equals(Focus.on(l));
                r.setBackground(new Module(on ? ON : GLASS, row / 2f));
                v.setBackground(disc(on ? INDIGO : OFF));
                v.setImageDrawable(focusIcon(i, INK));
                name.setTextColor(on ? 0xff1c1c1e : INK);
                sub.setTextColor(on ? 0x991c1c1e : INK2);
                sub.setText(Focus.line(l, Focus.IDS[i]));
                r.setContentDescription(Focus.NAMES[i] + (on ? ", on" : ", off"));
            });
            press(r, () -> { if (Focus.IDS[i].equals(Focus.on(l))) endFocus(); else startFocus(Focus.IDS[i]); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, row);
            if (n > 0) lp.topMargin = space;
            list.addView(r, lp);
        }
        expand(from, list, w, row * Focus.IDS.length + space * (Focus.IDS.length - 1));
        sync();
    }

    // ---------- your own controls ----------

    private static final String[] KEYS = {"flash", "timer", "calc", "camera", "bell", "dark", "wallpaper", "widgets", "alarm", "silent", "battery", "light"};
    private final List<View> own = new ArrayList<>();
    private boolean editing;
    private View adder;

    private List<String> chosen() {
        List<String> out = new ArrayList<>();
        for (String s : l.prefs.sp.getString(PREF, USUAL).split(","))
            if (Arrays.asList(KEYS).contains(s) && !out.contains(s) && !("flash".equals(s) && torchId == null)) out.add(s);
        return out;
    }

    private void choose(List<String> keys) { l.prefs.sp.edit().putString(PREF, String.join(",", keys)).apply(); }

    private static String nameOf(String key) {
        switch (key) {
            case "flash": return "Flashlight";
            case "timer": return "Timer";
            case "calc": return "Calculator";
            case "camera": return "Camera";
            case "bell": return "Notifications";
            case "dark": return "Dark Mode";
            case "wallpaper": return "Wallpaper";
            case "widgets": return "Widgets";
            case "alarm": return "Alarms";
            case "silent": return "Silent Mode";
            case "battery": return "Low Power";
            default: return "Auto Brightness";
        }
    }

    private static int symbolOf(String key) {
        switch (key) {
            case "flash": return Symbol.FLASHLIGHT;
            case "timer": return Symbol.TIMER;
            case "calc": return Symbol.CALCULATOR;
            case "camera": return Symbol.CAMERA;
            case "bell": return Symbol.BELL;
            case "dark": return Symbol.DARK;
            case "wallpaper": return Symbol.PHOTO;
            case "widgets": return Symbol.GRID;
            case "alarm": return Symbol.ALARM;
            case "silent": return Symbol.SILENT;
            case "battery": return Symbol.BATTERY;
            default: return Symbol.AUTO;
        }
    }

    private View control(String key) {
        int s = symbolOf(key);
        String n = nameOf(key);
        switch (key) {
            case "flash": {
                View v = button(s, n, BLUE, () -> torchOn, this::toggleTorch);
                hold(v, () -> openSlider(v, Tall.TORCH));
                return v;
            }
            case "timer": return button(s, n, 0, null, () -> open(new Intent(AlarmClock.ACTION_SHOW_TIMERS)));
            case "alarm": return button(s, n, 0, null, () -> open(new Intent(AlarmClock.ACTION_SHOW_ALARMS)));
            case "calc": return button(s, n, 0, null, () -> open(calculator()));
            case "camera": return button(s, n, 0, null, () -> open(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)));
            case "bell": return button(s, n, 0, null, () -> { l.closeQuickMenu(); l.expandShade(); });
            case "dark": return button(s, n, 0xff1c1c1e, () -> l.pal.dark, () -> l.setLook(null, l.pal.dark ? "light" : "dark"));
            case "wallpaper": return button(s, n, 0, null, () -> open(Intent.createChooser(new Intent(Intent.ACTION_SET_WALLPAPER), "Set wallpaper")));
            case "widgets": return button(s, n, 0, null, () -> { l.closeQuickMenu(); l.openWidgets(null, Item.PANEL); });
            case "battery": return button(s, n, YELLOW, () -> l.getSystemService(PowerManager.class).isPowerSaveMode(), () -> open(new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)));
            case "silent": return button(s, n, RED, () -> audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL, this::silent);
            default: return button(s, n, ORANGE, this::autoLight, this::flipAuto);
        }
    }

    private Intent calculator() {
        Intent i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR);
        if (i.resolveActivity(l.getPackageManager()) != null) return i;
        for (String p : new String[]{"com.sec.android.app.popupcalculator", "com.google.android.calculator", "com.android.calculator2"}) {
            Intent a = l.getPackageManager().getLaunchIntentForPackage(p);
            if (a != null) return a;
        }
        return i;
    }

    private void silent() {
        try { audio.setRingerMode(audio.getRingerMode() == AudioManager.RINGER_MODE_NORMAL ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL); }
        catch (SecurityException e) { U.toast(l, "Do Not Disturb is on"); }
        later();
    }

    private boolean autoLight() { return Settings.System.getInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1; }

    private void flipAuto() {
        if (!Settings.System.canWrite(l)) { askWrite("adjust brightness"); return; }
        try { Settings.System.putInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, autoLight() ? 0 : 1); } catch (Exception ignored) { }
        later();
    }

    private void controls() {
        own.clear();
        List<String> keys = chosen();
        for (int i = 0; i < keys.size(); i++) {
            View v = control(keys.get(i));
            v.setTag(keys.get(i));
            if (editing) removable(v, keys.get(i));
            own.add(v);
            place(v, i % 4, 4 + i / 4, 1, 1);
        }
        adder = null;
        if (!editing) return;
        LinearLayout a = new LinearLayout(l);
        a.setGravity(Gravity.CENTER);
        a.setBackground(new Module(GLASS, dp(24)));
        ImageView plus = icon(Symbol.PLUS, INK, dp(2));
        a.addView(plus, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView t = text(15, INK, U.MEDIUM);
        t.setText("Add a Control");
        t.setPadding(dp(8), 0, 0, 0);
        a.addView(t);
        press(a, () -> gallery(a));
        LayoutParams lp = new LayoutParams(dp(190), dp(48));
        lp.leftMargin = (span(4) - lp.width) / 2;
        lp.topMargin = head + (4 + (keys.size() + 3) / 4) * (cell + gap) + dp(6);
        grid.addView(a, lp);
        adder = a;
    }

    private void edit(boolean on) {
        editing = on;
        build();
        if (on) {
            wiggle();
            scroll.post(() -> scroll.smoothScrollTo(0, grid.getHeight()));
        }
    }

    private void removable(View v, String key) {
        Drawable d = new LayerBadge(cell);
        v.setForeground(d);
        v.setContentDescription("Remove " + nameOf(key));
        v.setLongClickable(false);
        v.setOnClickListener(x -> {
            List<String> keys = chosen();
            keys.remove(key);
            choose(keys);
            x.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            edit(true);
        });
    }

    /** The minus at a control's upper left while you edit. */
    private static final class LayerBadge extends Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float r, at;
        final Symbol minus = new Symbol(Symbol.MINUS, 0xff1c1c1e);
        LayerBadge(int cell) { r = cell * 0.15f; at = cell * 0.13f; p.setColor(0xffd1d1d6); p.setShadowLayer(cell * 0.04f, 0, 0, 0x66000000); }
        @Override public void draw(Canvas c) {
            c.drawCircle(at, at, r, p);
            minus.setBounds(Math.round(at - r * 0.62f), Math.round(at - r * 0.62f), Math.round(at + r * 0.62f), Math.round(at + r * 0.62f));
            minus.draw(c);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private final List<ObjectAnimator> wiggles = new ArrayList<>();

    private void wiggle() {
        if (Spring.feel == Spring.CALM) return;
        for (int i = 0; i < own.size(); i++) {
            float d = i % 2 == 0 ? 1.7f : -1.7f;
            ObjectAnimator a = ObjectAnimator.ofFloat(own.get(i), View.ROTATION, -d, d);
            a.setDuration(125 + (i % 3) * 9);
            a.setRepeatMode(ValueAnimator.REVERSE);
            a.setRepeatCount(ValueAnimator.INFINITE);
            a.start();
            wiggles.add(a);
        }
    }

    private void endWiggle() {
        for (ObjectAnimator a : wiggles) a.cancel();
        wiggles.clear();
        for (View v : own) v.setRotation(0);
    }

    /** What you can still add. */
    private void gallery(View from) {
        List<String> have = chosen(), left = new ArrayList<>();
        for (String s : KEYS) if (!have.contains(s) && !("flash".equals(s) && torchId == null)) left.add(s);
        if (left.isEmpty()) { U.toast(l, "Every control is already here"); return; }
        FrameLayout f = new FrameLayout(l);
        f.setBackground(new Module(GLASS, radius()));
        f.setClickable(true);
        int in = dp(18), colW = (span(4) - in * 2) / 3, rowH = dp(106), side = dp(60);
        for (int i = 0; i < left.size(); i++) {
            String key = left.get(i);
            LinearLayout c = new LinearLayout(l);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView v = icon(symbolOf(key), INK, Math.round(side * 0.28f));
            v.setBackground(disc(OFF));
            c.addView(v, new LinearLayout.LayoutParams(side, side));
            TextView t = text(12.5f, INK, U.REGULAR);
            t.setText(nameOf(key));
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(2);
            t.setPadding(0, dp(7), 0, 0);
            c.addView(t);
            press(c, () -> { List<String> keys = chosen(); keys.add(key); choose(keys); edit(true); });
            LayoutParams lp = new LayoutParams(colW, rowH);
            lp.leftMargin = in + (i % 3) * colW;
            lp.topMargin = in + (i / 3) * rowH;
            f.addView(c, lp);
        }
        expand(from, f, span(4), in * 2 + (left.size() + 2) / 3 * rowH - dp(6));
    }

    // ---------- a module opened large ----------

    private final Spring grow = new Spring(300f, 0.8f);
    private FrameLayout over;
    private View big;
    private final RectF src = new RectF();
    private int bigW, bigH, bigX, bigY;
    private float grown;
    private Tall handedTo;
    private boolean shrinking;
    private int base; // the states of the panel itself come first in the list

    private void hold(View v, Runnable r) {
        v.setOnLongClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            r.run();
            x.animate().scaleX(1f).scaleY(1f).setDuration(200).start();
            return true;
        });
    }

    /** Grows the content out of a module to the middle of the screen; the others step back. */
    private void expand(View from, View content, int w, int h) {
        if (editing && from != adder) return;
        shrinkNow();
        for (View p = from; p != null && p != this; p = (View) p.getParent()) p.setPressed(false);
        Rect r = U.rectIn(from, this);
        src.set(r);
        int H = getHeight(), W = getWidth(), top = l.insetTop + dp(20), low = H - l.insetBottom - dp(20);
        bigW = w;
        bigH = Math.min(h, low - top);
        bigX = (W - w) / 2;
        bigY = Math.max(top, Math.min(low - bigH, Math.round(H * 0.44f - bigH / 2f)));
        over = new FrameLayout(l);
        over.setClipChildren(false);
        over.setOnClickListener(v -> { if (!dragged) shrink(); });
        big = content;
        content.setPivotX(0);
        content.setPivotY(0);
        LayoutParams lp = new LayoutParams(bigW, bigH);
        lp.leftMargin = bigX;
        lp.topMargin = bigY;
        over.addView(content, lp);
        addView(over, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        scroll.requestDisallowInterceptTouchEvent(true);
        grown(0f);
        grow.start(0f, 1f, 0f, this::grown, null);
    }

    private void grown(float g) {
        grown = g;
        if (big == null) return;
        float a = U.clamp(g, 0f, 1f);
        scroll.setAlpha(1f - a);
        float s = 1f - 0.08f * a;
        scroll.setScaleX(s);
        scroll.setScaleY(s);
        big.setScaleX((src.width() + (bigW - src.width()) * g) / bigW);
        big.setScaleY((src.height() + (bigH - src.height()) * g) / bigH);
        big.setTranslationX((src.left - bigX) * (1f - g));
        big.setTranslationY((src.top - bigY) * (1f - g));
        for (int i = 0; i < over.getChildCount(); i++) over.getChildAt(i).setAlpha(over.getChildAt(i) == big ? U.clamp(g * 2.4f, 0f, 1f) : U.clamp(g * 1.6f - 0.6f, 0f, 1f));
    }

    private void shrink() {
        if (over == null) return;
        handedTo = null;
        shrinking = true;
        grow.start(grown, 0f, 0f, this::grown, this::shrinkNow);
    }

    private void shrinkNow() {
        grow.cancel();
        shrinking = false;
        handedTo = null;
        if (over == null) return;
        removeView(over);
        over = null;
        big = null;
        grown = 0;
        scroll.setAlpha(1f);
        scroll.setScaleX(1f);
        scroll.setScaleY(1f);
        while (states.size() > base) states.remove(states.size() - 1); // what the opened module had added
        sync();
    }

    /** The finger that opened a slider by holding goes on to move it, without lifting. */
    private boolean handed(MotionEvent e) {
        if (handedTo == null) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_MOVE) handedTo.move(e.getRawY());
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { handedTo.end(false); handedTo = null; }
        return true;
    }

    private float heldY;

    private void openSlider(View from, int kind) {
        Tall t = new Tall(kind, true);
        expand(from, t, dp(136), dp(350));
        if (over == null) return;
        TextView name = text(17, INK, U.MEDIUM);
        name.setText(kind == Tall.LIGHT ? "Brightness" : kind == Tall.SOUND ? "Volume" : "Flashlight");
        name.setGravity(Gravity.CENTER);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = bigY - dp(48);
        over.addView(name, lp);
        if (kind == Tall.LIGHT) { // as under an iPhone's brightness: how it looks, and who sets it
            int side = dp(64);
            View dark = button(Symbol.DARK, "Dark Mode", 0xff1c1c1e, () -> l.pal.dark, () -> l.setLook(null, l.pal.dark ? "light" : "dark"));
            View auto = button(Symbol.AUTO, "Auto Brightness", ORANGE, this::autoLight, this::flipAuto);
            int at = 0;
            for (View v : new View[]{dark, auto}) {
                ((ImageView) v).setPadding(dp(18), dp(18), dp(18), dp(18));
                LayoutParams b = new LayoutParams(side, side);
                b.leftMargin = getWidth() / 2 + (at == 0 ? -side - dp(22) : dp(22));
                b.topMargin = bigY + bigH + dp(34);
                over.addView(v, b);
                at++;
            }
        }
        grown(0f);
        sync();
        t.begin(heldY);
        handedTo = t;
    }

    // ---------- sliders ----------

    /** A tall slider: drag anywhere on it, and it stretches a little past its ends. Holding it opens it large. */
    private final class Tall extends View {
        static final int LIGHT = 0, SOUND = 1, TORCH = 2;
        final int kind;
        final boolean large;
        final Path path = new Path();
        final RectF b = new RectF();
        final Glass.Rim rim = new Glass.Rim();
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Symbol white, dark;
        final Spring back = new Spring(320f, 0.62f, 0.5f);
        final Runnable settle = () -> { held = false; sync(); }, open = () -> {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            end(false);
            openSlider(this, kind());
        };
        float v, from, startY, lastY, pull;
        boolean held, moved;

        Tall(int kind, boolean large) {
            super(l);
            this.kind = kind;
            this.large = large;
            int s = kind == LIGHT ? Symbol.SUN : kind == SOUND ? Symbol.SPEAKER : Symbol.FLASHLIGHT;
            white = new Symbol(s, INK);
            dark = new Symbol(s, 0xff6e6e73);
            setFocusable(true);
            Runnable r = () -> { if (!held) { v = read(); invalidate(); describe(); } };
            states.add(r);
        }

        private int kind() { return kind; }

        private void describe() { setContentDescription((kind == LIGHT ? "Brightness, " : kind == SOUND ? "Volume, " : "Flashlight, ") + Math.round(v * 100) + "%"); }

        private float read() {
            if (kind == TORCH) return !torchOn ? 0f : torchMax > 1 ? U.clamp(torchLevel / (float) torchMax, 0f, 1f) : 1f;
            if (kind == SOUND) return audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int x = Settings.System.getInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return (float) Math.pow(U.clamp(x / 255f, 0f, 1f), 1 / 2.2); // even steps to the eye
        }

        private void write() {
            if (kind == TORCH) { torch(torchMax > 1 ? (v == 0 ? 0 : Math.max(1, Math.round(v * torchMax))) : v >= 0.5f ? 1 : 0); return; }
            try {
                if (kind == LIGHT) {
                    Settings.System.putInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                    Settings.System.putInt(l.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.max(1, Math.round(255 * (float) Math.pow(v, 2.2))));
                } else {
                    int n = Math.round(v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    if (n != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0);
                }
            } catch (Exception ignored) { } // Do Not Disturb may refuse a change of volume
        }

        private boolean allowed() { return kind != LIGHT || Settings.System.canWrite(l); }

        private void stretch(float p) { // p in pixels past an end: up is negative
            pull = p;
            float k = Math.abs(p) / Math.max(1f, getHeight());
            setPivotX(getWidth() / 2f);
            setPivotY(p < 0 ? getHeight() : 0);
            setScaleY(1f + k * 0.6f);
            setScaleX(1f - k * 0.25f);
        }

        /** Large: less round than a capsule, as the space inside is what counts. */
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { b.set(0.5f, 0.5f, w - 0.5f, h - 0.5f); Sq.path(path, b, large ? w * 0.36f : w / 2f); if (!large) setPivotX(w / 2f); }

        void begin(float y) {
            animate().cancel();
            back.cancel();
            removeCallbacks(settle);
            held = sliding = true;
            moved = false;
            startY = lastY = y;
            from = v;
        }

        void move(float y) {
            lastY = y;
            if (!moved) {
                if (Math.abs(y - startY) < slop * 0.6f) return; // still a tap or a hold
                moved = true;
                removeCallbacks(open);
                startY = y;
                if (large && grown < 0.98f) { grow.cancel(); grown(1f); } // the slider is where it belongs before it stretches
            }
            if (!allowed()) return;
            float at = from - (y - startY) / getHeight(), n = U.clamp(at, 0f, 1f);
            float past = (at - n) * getHeight(), lim = U.dp(46);
            stretch(-Math.signum(past) * lim * (1f - (float) Math.exp(-Math.abs(past) / (lim * 3))));
            if (n != v) {
                if (n == 0f || n == 1f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                v = n;
                write();
                invalidate();
            }
        }

        void end(boolean up) {
            removeCallbacks(open);
            sliding = false;
            if (kind == TORCH) {
                if (!moved && up) toggle();
                postDelayed(settle, 500); // the flash follows a moment later; until then the slider stays where you left it
            } else held = false;
            if (!allowed()) { if (moved) askWrite("adjust brightness"); return; }
            describe();
            if (pull != 0) back.start(pull, 0f, 0f, this::stretch, null);
        }

        private void toggle() {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            v = v > 0 ? 0f : lastLevel() / (float) torchMax;
            write();
            describe();
            invalidate();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (handed(e)) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (editing) return true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    begin(e.getRawY());
                    if (!large) postDelayed(open, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE: if (held) move(e.getRawY()); return true;
                case MotionEvent.ACTION_UP: if (held) end(true); return true;
                case MotionEvent.ACTION_CANCEL: if (held) end(false); return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(open); removeCallbacks(settle); back.cancel(); }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            i.setClassName("android.widget.SeekBar");
            i.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, v * 100));
            if (v < 1f) i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (v > 0f) i.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int a, Bundle args) {
            if (a != AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && a != AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return super.performAccessibilityAction(a, args);
            if (!allowed()) { askWrite("adjust brightness"); return true; }
            v = U.clamp(v + (a == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 0.1f : -0.1f), 0f, 1f);
            write();
            describe();
            invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), s = Math.round(w * (large ? 0.34f : 0.4f)), x = (w - s) / 2, y = h - Math.round(w * 0.3f) - s;
            float top = h - h * v;
            int save = c.save();
            c.clipPath(path);
            c.drawColor(GLASS);
            fill.setColor(ON);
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

    // ---------- flashlight ----------

    private String findTorch() {
        try {
            for (String id : cams.getCameraIdList()) {
                CameraCharacteristics c = cams.getCameraCharacteristics(id);
                Boolean f = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (f == null || !f) continue;
                if (Build.VERSION.SDK_INT >= 33) {
                    Integer max = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL), usual = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL);
                    torchMax = max == null ? 1 : Math.max(1, max);
                    torchLevel = usual == null ? torchMax : usual;
                }
                return id;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private int lastLevel() { return U.clampInt(l.prefs.sp.getInt("torchLevel", Math.max(1, torchLevel)), 1, torchMax); }

    /** On as bright as last time, or off. */
    private void toggleTorch() { torch(torchOn ? 0 : lastLevel()); }

    /** 0 is off. The flash answers slowly, so a drag sends only the newest level, off the main thread. */
    private void torch(int level) {
        if (level == torchWant && (level > 0) == torchOn) return;
        torchWant = level;
        if (level > 0) l.prefs.sp.edit().putInt("torchLevel", level).apply();
        final int max = torchMax;
        torchWork.execute(() -> {
            if (torchWant != level) return;
            try {
                if (level == 0 || max == 1 || Build.VERSION.SDK_INT < 33) cams.setTorchMode(torchId, level > 0);
                else cams.turnOnTorchWithStrengthLevel(torchId, level);
            } catch (Exception e) { post(() -> U.toast(l, "The flashlight is busy")); }
        });
    }

    private void open(Intent i) {
        l.closeQuickMenu();
        l.startSafely(i);
    }
}

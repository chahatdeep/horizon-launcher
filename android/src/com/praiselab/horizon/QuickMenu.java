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
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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
    private List<Runnable> states = new ArrayList<>(); // each control reads its state again; a slot being filled puts its own list here
    private final List<Slot> slots = new ArrayList<>();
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
        hold(grid, () -> edit(true));
        hold(this, () -> edit(true));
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
        // The grid grows as one piece from the top middle, so controls keep their distance at every moment; the lower
        // ones only appear a little later. (They used to move each by itself, and rows slid over each other.)
        float whole = 0.78f + 0.22f * in, mid = span(4) / 2f;
        boolean calm = Spring.feel == Spring.CALM;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View v = grid.getChildAt(i);
            LayoutParams lp = (LayoutParams) v.getLayoutParams();
            float y = lp.topMargin + (lp.height > 0 ? lp.height : cell) / 2f, late = Math.min(1f, y / total) * 0.32f;
            float q = U.clamp((in - late) / (1f - 0.32f), 0f, 1f);
            if (in >= 1f) q = 1f;
            v.setAlpha(U.clamp(q * 1.6f, 0f, 1f));
            if (calm) { v.setTranslationX(0); v.setTranslationY(0); v.setScaleX(1f); v.setScaleY(1f); continue; }
            float s = whole * (0.86f + 0.14f * q), w = lp.width > 0 ? lp.width : cell;
            float x = (lp.gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT ? span(4) - w / 2f : lp.leftMargin + w / 2f;
            v.setTranslationX((x - mid) * (whole - 1f));
            v.setTranslationY(y * (whole - 1f) - (1f - in) * U.dp(44) + over * y * 0.42f);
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

    /** While you edit: the control whose minus (or corner) a tap beside it was meant for. */
    private boolean nearSlot() {
        int[] g = new int[2];
        grid.getLocationOnScreen(g);
        for (Slot x : slots) {
            LayoutParams p = (LayoutParams) x.getLayoutParams();
            float px = rawX - g[0] - p.leftMargin, py = rawY - g[1] - p.topMargin;
            if (Math.hypot(px - cell * 0.13f, py - cell * 0.13f) < cell * 0.34f) { remove(x); return true; }
            if (Math.hypot(px - p.width + cell * 0.15f, py - p.height + cell * 0.15f) < cell * 0.34f) return true;
        }
        return false;
    }

    private void tapOutside() { if (!dragged && !(editing && over == null && nearSlot()) && !back()) // a drag that ends on empty space is not a tap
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

    private interface State { boolean on(); }

    private boolean stale;

    void build() {
        if (over != null) { stale = true; sync(); return; } // Dark Mode tapped under the large slider: that stays open, the rest follows after it
        stale = false;
        endWiggle();
        grid.removeAllViews();
        states.clear();
        slots.clear();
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

        String grid0 = l.prefs.sp.getString(PREF, null);
        if (!l.prefs.sp.getBoolean("torchBar", false)) { // 2.7.1: the flashlight became a bar, also in a layout arranged before
            if (grid0 != null && grid0.contains("flash,1,1")) { // the untouched old layout gives way to the new one; in any other it joins the volume
                boolean plain = grid0.equals("net,2,2;media,2,2;lock,1,1;mirror,1,1;bright,1,2;sound,1,2;focus,2,1;flash,1,1;timer,1,1;calc,1,1;camera,1,1;bell,1,1;dark,1,1;wallpaper,1,1;widgets,1,1");
                grid0 = plain ? null : !grid0.contains("sound,") ? grid0.replace("flash,1,1", "flash,1,2")
                        : grid0.replace(";flash,1,1", "").replace("flash,1,1;", "").replaceFirst("(sound,\\d,\\d)", "$1;flash,1,2");
            }
            l.prefs.sp.edit().putBoolean("torchBar", true).putString(PREF, grid0).apply();
        }
        for (String one : (grid0 == null ? before() : grid0).split(";")) {
            String[] p = one.split(",");
            if (p.length != 3 || !can(p[0]) || slot(p[0]) != null) continue;
            int[] size = sizes(p[0])[0];
            try { for (int[] z : sizes(p[0])) if (z[0] == Integer.parseInt(p[1]) && z[1] == Integer.parseInt(p[2])) size = z; } catch (NumberFormatException ignored) { }
            slots.add(new Slot(p[0], size[0], size[1]));
        }
        pack();
        for (Slot x : slots) grid.addView(x);
        pills();
        if (editing) wiggle();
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
    private void sync() {
        for (Slot x : slots) for (Runnable r : x.own) r.run();
        for (Runnable r : new ArrayList<>(states)) r.run();
    }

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
    private View connections(int w) {
        FrameLayout net = new FrameLayout(l);
        net.setBackground(new Module(GLASS, radius()));
        int in = dp(13), between = dp(11), side = (span(2) - in * 2 - between) / 2;
        int apart = w == 4 ? (span(4) - in * 2 - side) / 3 : side + between, across = w == 4 ? 4 : 2;
        for (int i = 0; i < (w == 4 ? LINKS : 3); i++) { // wide: all of them, large
            Link n = link(i);
            ImageView v = icon(n.symbol, INK, Math.round(side * 0.25f));
            state(v, n);
            press(v, n.tap);
            hold(v, () -> openLinks(net));
            LayoutParams lp = new LayoutParams(side, side);
            lp.leftMargin = in + (i % across) * apart;
            lp.topMargin = in + (i / across) * (side + between);
            net.addView(v, lp);
        }
        net.setContentDescription("Connections");
        press(net, () -> openLinks(net));
        hold(net, () -> openLinks(net));
        if (w == 4) return net;
        FrameLayout few = new FrameLayout(l);
        int small = Math.round(side * 0.44f), rest = side - small * 2;
        for (int i = 0; i < 4; i++) {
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
        hold(few, () -> openLinks(net));
        return net;
    }

    private static final class Link {
        final int symbol, color; final String name; final State state; final Runnable tap;
        Link(int symbol, String name, int color, State state, Runnable tap) { this.symbol = symbol; this.name = name; this.color = color; this.state = state; this.tap = tap; }
    }

    private static final int LINKS = 8;

    private boolean vpn() {
        ConnectivityManager m = l.getSystemService(ConnectivityManager.class);
        for (Network n : m.getAllNetworks()) {
            NetworkCapabilities c = m.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private Link link(int i) {
        ContentResolver r = l.getContentResolver();
        switch (i) {
            case 0: return new Link(Symbol.AIRPLANE, "Airplane Mode", ORANGE, () -> Settings.Global.getInt(r, Settings.Global.AIRPLANE_MODE_ON, 0) == 1, () -> open(new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)));
            case 1: return new Link(Symbol.BLUETOOTH, "Bluetooth", BLUE, () -> { BluetoothManager b = l.getSystemService(BluetoothManager.class); return b != null && b.getAdapter() != null && b.getAdapter().isEnabled(); }, () -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
            case 2: return new Link(Symbol.WIFI, "Wi-Fi", BLUE, () -> { WifiManager w = l.getApplicationContext().getSystemService(WifiManager.class); return w != null && w.isWifiEnabled(); }, () -> open(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
            case 3: return new Link(Symbol.CELLULAR, "Cellular Data", GREEN, () -> { TelephonyManager t = l.getSystemService(TelephonyManager.class); return t != null && t.isDataEnabled(); }, () -> open(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
            case 4: return new Link(Symbol.LOCATION, "Location", BLUE, () -> { LocationManager m = l.getSystemService(LocationManager.class); return m != null && m.isLocationEnabled(); }, () -> open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
            case 6: return new Link(Symbol.VPN, "VPN", BLUE, this::vpn, () -> open(new Intent(Settings.ACTION_VPN_SETTINGS)));
            case 7: return new Link(Symbol.SAVER, "Data Saver", ORANGE, () -> l.getSystemService(ConnectivityManager.class).getRestrictBackgroundStatus() != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED, () -> { Intent i1 = new Intent("android.settings.DATA_SAVER_SETTINGS"); open(i1.resolveActivity(l.getPackageManager()) != null ? i1 : new Intent(Settings.ACTION_WIRELESS_SETTINGS)); });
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
        int in = dp(24), side = dp(62), w = span(4), colW = (w - in * 2) / 2, rowH = dp(118);
        for (int i = 0; i < LINKS; i++) {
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
        expand(from, f, w, in * 2 + rowH * (LINKS / 2) - dp(10));
        sync();
    }

    private interface Art { Drawable in(int color); }

    /** One control's face: only its symbol on one cell; with its name, and what it is set to, where there is room. */
    private final class Face extends FrameLayout {
        final ImageView i = new ImageView(l);
        final int w;
        TextView name, line;

        Face(int w, int h) {
            super(l);
            this.w = w;
            int pad = dp(11), side = w == 1 ? cell : cell - pad * 2, in = Math.round(side * (w == 1 ? 0.28f : 0.25f));
            i.setPadding(in, in, in, in);
            LayoutParams il = new LayoutParams(side, side);
            if (w > 1) il.leftMargin = il.topMargin = h > 1 ? dp(14) : pad;
            addView(i, il);
            if (w == 1) return;
            LinearLayout words = new LinearLayout(l);
            words.setOrientation(LinearLayout.VERTICAL);
            name = text(h > 1 ? 16 : 14.5f, INK, U.MEDIUM);
            name.setMaxLines(2);
            line = text(13, INK2, U.REGULAR);
            line.setSingleLine(true);
            words.addView(name);
            words.addView(line);
            LayoutParams wl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, h > 1 ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL);
            wl.leftMargin = h > 1 ? dp(20) : pad + side + dp(10);
            wl.rightMargin = dp(12);
            if (h > 1) wl.bottomMargin = dp(18);
            addView(words, wl);
        }

        /** set: "On", "Off", or empty for a control that only opens something. */
        void show(Art art, String title, String set, boolean on, int color) {
            setBackground(new Module(on ? ON : GLASS, cell / 2f));
            setContentDescription(title + (set.isEmpty() ? "" : ", " + set.toLowerCase(java.util.Locale.US)));
            i.setImageDrawable(art.in(w == 1 && on ? color : INK));
            if (w == 1) return;
            i.setBackground(disc(on ? color : OFF));
            name.setText(title);
            name.setTextColor(on ? 0xff1c1c1e : INK);
            line.setText(set);
            line.setTextColor(on ? 0x991c1c1e : INK2);
            line.setVisibility(set.isEmpty() ? GONE : VISIBLE);
        }
    }

    /** A switch turns white with a colored symbol while on. */
    private View button(Slot at, int symbol, String name, int color, State state, Runnable tap) {
        Face v = at == null ? new Face(1, 1) : new Face(at.w, at.h); // null: under a large slider
        Art art = c -> new Symbol(symbol, c);
        if (state == null) v.show(art, name, "", false, 0);
        else states.add(new Runnable() {
            int was = -1;
            @Override public void run() {
                boolean on = ask(state);
                if (was == (on ? 1 : 0)) return;
                was = on ? 1 : 0;
                v.show(art, name, on ? "On" : "Off", on, color);
            }
        });
        press(v, tap);
        hold(v, () -> edit(true)); // nothing larger to open: arrange the controls, as when you hold an app on Home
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
        Intent smart = new Intent(Intent.ACTION_VIEW, Uri.parse("applink://com.samsung.android.smartmirroring/launchActivity")).setPackage("com.samsung.android.smartmirroring");
        open(smart.resolveActivity(l.getPackageManager()) != null ? smart : new Intent(Settings.ACTION_CAST_SETTINGS)); // Samsung's Smart View, or Android's cast page
    }

    private void askWrite(String what) {
        U.toast(l, "Allow Horizon to change system settings to " + what + " here");
        open(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + l.getPackageName())));
    }

    // ---------- Focus ----------

    private static int symbolOf(int i) { return Focus.GLYPHS[i]; }

    private Drawable focusIcon(int i, int color) { return i <= 0 ? new Symbol(Symbol.MOON, color) : new Glyph(symbolOf(i), color); }

    /** The symbol turns the last mode on and off, the name opens the list. */
    private View focus(Slot at) {
        Face v = new Face(at.w, at.h);
        states.add(() -> {
            String id = Focus.on(l);
            boolean on = !id.isEmpty() || Focus.silent(l);
            int n = Math.max(0, Focus.index(id));
            v.show(c -> focusIcon(n, c), on ? Focus.NAMES[n] : "Focus", at.h > 1 ? on ? "On" : "Off" : "", on, INDIGO);
        });
        Runnable flip = () -> {
            String id = Focus.on(l);
            if (!id.isEmpty() || Focus.silent(l)) endFocus(); else startFocus(l.prefs.sp.getString("ccFocus", "dnd"));
        };
        press(v, at.w == 1 ? flip : () -> openFocus(v));
        hold(v, () -> openFocus(v));
        if (at.w == 1) return v;
        v.i.setContentDescription("Turn Focus on or off");
        press(v.i, flip);
        hold(v.i, () -> openFocus(v));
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

    static final String PREF = "ccGrid"; // "key,width,height;..." in the order they fill the grid
    private static final String[] KEYS = {"net", "media", "lock", "mirror", "bright", "sound", "focus", "flash", "timer", "calc", "camera", "bell", "dark", "wallpaper", "widgets", "alarm", "silent", "battery", "light"};
    private static final String FIXED = "net,2,2;media,2,2;lock,1,1;bright,1,2;sound,1,2;flash,1,2;mirror,1,1;focus,2,1", // three bars side by side
            USUAL = "timer,calc,camera,bell,dark,widgets";
    private boolean editing;
    private View adder, reset;

    /** The grid of someone who has not arranged it: the usual one, with the controls chosen in Horizon 2.6. */
    private String before() {
        StringBuilder b = new StringBuilder(FIXED);
        for (String s : l.prefs.sp.getString("ccControls", USUAL).split(",")) b.append(';').append(s).append(",1,1");
        return b.toString();
    }

    private static boolean can(String key) { return Arrays.asList(KEYS).contains(key) && !("flash".equals(key) && torchId == null); }

    private Slot slot(String key) { for (Slot x : slots) if (x.key.equals(key)) return x; return null; }

    /** Width and height in cells; the first is the one it starts with. */
    private static int[][] sizes(String key) {
        switch (key) {
            case "net": return new int[][]{{2, 2}, {4, 2}};
            case "media": return new int[][]{{2, 2}, {4, 2}, {4, 1}};
            case "bright": case "sound": return new int[][]{{1, 2}, {1, 3}, {2, 2}};
            case "flash": return new int[][]{{1, 2}, {1, 1}, {1, 3}, {2, 1}, {2, 2}}; // upright it is a slider, like brightness
            case "focus": return new int[][]{{2, 1}, {1, 1}, {2, 2}};
            default: return new int[][]{{1, 1}, {2, 1}, {2, 2}};
        }
    }

    private void save() {
        StringBuilder b = new StringBuilder();
        for (Slot x : slots) b.append(b.length() == 0 ? "" : ";").append(x.key).append(',').append(x.w).append(',').append(x.h);
        l.prefs.sp.edit().putString(PREF, b.toString()).apply();
    }

    private int rows;

    /** Each control takes the first free place it fits, in order. */
    private void pack() {
        List<boolean[]> used = new ArrayList<>();
        rows = 0;
        for (Slot x : slots) {
            place:
            for (int r = 0; ; r++) {
                while (used.size() < r + x.h) used.add(new boolean[4]);
                for (int c = 0; c + x.w <= 4; c++) {
                    boolean free = true;
                    for (int i = r; i < r + x.h; i++) for (int j = c; j < c + x.w; j++) free &= !used.get(i)[j];
                    if (!free) continue;
                    for (int i = r; i < r + x.h; i++) for (int j = c; j < c + x.w; j++) used.get(i)[j] = true;
                    rows = Math.max(rows, r + x.h);
                    x.setLayoutParams(spot(c, r, x.w, x.h));
                    break place;
                }
            }
        }
    }

    private static final android.view.animation.Interpolator SOFT = new android.view.animation.PathInterpolator(0.25f, 1.15f, 0.35f, 1f);

    /** Packs again; what moved glides from where it was. The one under your finger stays there. */
    private void repack(Slot held) {
        float[][] was = new float[slots.size()][];
        for (int i = 0; i < was.length; i++) {
            LayoutParams p = (LayoutParams) slots.get(i).getLayoutParams();
            was[i] = p == null ? null : new float[]{p.leftMargin + slots.get(i).getTranslationX(), p.topMargin + slots.get(i).getTranslationY()};
        }
        pack();
        for (int i = 0; i < was.length; i++) {
            Slot x = slots.get(i);
            LayoutParams p = (LayoutParams) x.getLayoutParams();
            if (was[i] == null) continue;
            float dx = was[i][0] - p.leftMargin, dy = was[i][1] - p.topMargin;
            if (x == held) { x.setTranslationX(dx); x.setTranslationY(dy); continue; }
            if (dx == 0 && dy == 0) continue;
            x.animate().cancel();
            x.setTranslationX(dx);
            x.setTranslationY(dy);
            x.animate().translationX(0).translationY(0).setDuration(340).setInterpolator(SOFT).start();
        }
        if (adder != null) ((LayoutParams) adder.getLayoutParams()).topMargin = ((LayoutParams) reset.getLayoutParams()).topMargin = pillTop();
        grid.requestLayout();
    }

    /** The place of one control. While you edit, it takes the touches: drag to move, the corner to resize, the minus to remove. */
    private final class Slot extends FrameLayout {
        final String key;
        final List<Runnable> own = new ArrayList<>();
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Symbol minus = new Symbol(Symbol.MINUS, 0xff1c1c1e);
        int w, h, mode; // what the finger does: 0 nothing yet, 1 the minus, 2 move, 3 resize
        float x0, y0, left0, top0;
        Slot under;

        Slot(String key, int w, int h) {
            super(l);
            this.key = key;
            this.w = w;
            this.h = h;
            setClipChildren(false);
            fill();
        }

        void fill() {
            removeAllViews();
            own.clear();
            List<Runnable> kept = states;
            states = own;
            addView(control(this), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            states = kept;
            for (Runnable r : own) r.run();
            setContentDescription(editing ? nameOf(key) : null);
        }

        private float corner() { return cell * 0.46f; }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) { return editing; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!editing) return super.onTouchEvent(e);
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || mode == 0 && a == MotionEvent.ACTION_MOVE) { // MOVE: the hold that began editing goes on as a drag
                getParent().requestDisallowInterceptTouchEvent(true);
                x0 = e.getRawX();
                y0 = e.getRawY();
                LayoutParams lp = (LayoutParams) getLayoutParams();
                left0 = lp.leftMargin;
                top0 = lp.topMargin;
                under = null;
                boolean down = a == MotionEvent.ACTION_DOWN;
                mode = down && e.getX() < corner() && e.getY() < corner() ? 1
                        : down && e.getX() > getWidth() - corner() && e.getY() > getHeight() - corner() ? 3 : 2;
                if (mode != 1) lift(true);
                return true;
            }
            float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
            if (a == MotionEvent.ACTION_MOVE) {
                if (mode == 2) move(dx, dy); else if (mode == 3) size(dx, dy);
                return true;
            }
            if (a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL) return true;
            if (mode == 1 && a == MotionEvent.ACTION_UP && !dragged) remove(this);
            else if (mode > 1) {
                lift(false);
                animate().translationX(0).translationY(0).scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(SOFT).start();
                save();
            }
            mode = 0;
            return true;
        }

        private void lift(boolean up) {
            animate().cancel();
            setTranslationZ(up ? 10 : 0);
            if (up && mode == 2) animate().scaleX(1.06f).scaleY(1.06f).setDuration(140).start();
            if (up) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }

        private void move(float dx, float dy) {
            LayoutParams lp = (LayoutParams) getLayoutParams();
            setTranslationX(left0 + dx - lp.leftMargin);
            setTranslationY(top0 + dy - lp.topMargin);
            float cx = left0 + dx + getWidth() / 2f, cy = top0 + dy + getHeight() / 2f;
            Slot hit = null;
            for (Slot x : slots) {
                if (x == this) continue;
                LayoutParams p = (LayoutParams) x.getLayoutParams();
                if (cx >= p.leftMargin && cx < p.leftMargin + p.width && cy >= p.topMargin && cy < p.topMargin + p.height) hit = x;
            }
            boolean last = hit == null && cy > head + rows * (cell + gap) && slots.get(slots.size() - 1) != this;
            if (hit == under && !last) return; // each place it enters moves it once, so it can't flip back and forth
            under = hit;
            if (hit == null && !last) return;
            int to = last ? slots.size() - 1 : slots.indexOf(hit);
            slots.remove(this);
            slots.add(to, this);
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            repack(this);
        }

        /** The size nearest to where the corner is dragged. */
        private void size(float dx, float dy) {
            int[] best = null;
            float near = Float.MAX_VALUE;
            if (fromW == 0) { fromW = span(w); fromH = span(h); }
            for (int[] z : sizes(key)) {
                float d = (float) Math.hypot(fromW + dx - span(z[0]), fromH + dy - span(z[1]));
                if (d < near) { near = d; best = z; }
            }
            if (best[0] != w || best[1] != h) resize(best[0], best[1]);
        }

        float fromW, fromH;

        void resize(int nw, int nh) {
            float ow = span(w), oh = span(h);
            w = nw;
            h = nh;
            fill();
            repack(null);
            setPivotX(0);
            setPivotY(0);
            setScaleX(ow / span(w));
            setScaleY(oh / span(h));
            animate().scaleX(1f).scaleY(1f).translationX(0).translationY(0).setDuration(340).setInterpolator(SOFT).withEndAction(this::resetPivot).start();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) fromW = 0;
            return super.dispatchTouchEvent(e);
        }

        @Override protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            if (!editing) return;
            float r = cell * 0.15f, at = cell * 0.13f, R = cell / 2f - dp(1), x = getWidth() - cell / 2f, y = getHeight() - cell / 2f;
            p.setColor(0xffd1d1d6);
            p.setShadowLayer(cell * 0.04f, 0, 0, 0x66000000);
            c.drawCircle(at, at, r, p);
            minus.setBounds(Math.round(at - r * 0.62f), Math.round(at - r * 0.62f), Math.round(at + r * 0.62f), Math.round(at + r * 0.62f));
            minus.draw(c);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setColor(0xffffffff);
            arc.setStrokeWidth(dp(5));
            arc.setShadowLayer(cell * 0.04f, 0, 0, 0x80000000);
            c.drawArc(x - R, y - R, x + R, y + R, 22, 46, false, arc);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(i);
            if (!editing) return;
            i.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Change size"));
            i.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, "Remove"));
        }

        @Override public boolean performAccessibilityAction(int a, Bundle args) {
            if (editing && a == AccessibilityNodeInfo.ACTION_DISMISS) { remove(this); return true; }
            if (editing && a == AccessibilityNodeInfo.ACTION_CLICK) {
                int[][] all = sizes(key);
                for (int i = 0; i < all.length; i++) if (all[i][0] == w && all[i][1] == h) { int[] z = all[(i + 1) % all.length]; resize(z[0], z[1]); save(); break; }
                return true;
            }
            return super.performAccessibilityAction(a, args);
        }
    }

    private void remove(Slot x) {
        if (!slots.remove(x)) return;
        x.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        x.animate().cancel();
        x.animate().scaleX(0.4f).scaleY(0.4f).alpha(0f).setDuration(180).withEndAction(() -> grid.removeView(x)).start();
        repack(null);
        save();
    }

    private static String nameOf(String key) {
        switch (key) {
            case "net": return "Connections";
            case "media": return "Now Playing";
            case "lock": return "Rotation Lock";
            case "mirror": return "Screen Mirroring";
            case "bright": return "Brightness";
            case "sound": return "Volume";
            case "focus": return "Focus";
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
            case "net": return Symbol.WIFI;
            case "media": return Symbol.NOTE;
            case "lock": return Symbol.LOCK;
            case "mirror": return Symbol.MIRROR;
            case "bright": return Symbol.SUN;
            case "sound": return Symbol.SPEAKER;
            case "focus": return Symbol.MOON;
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

    private View player() {
        NowPlayingCard c = new NowPlayingCard(l, true);
        c.corner = radius();
        c.setBackground(new Module(GLASS, radius()));
        Sq.clip(c, radius());
        return c;
    }

    private View control(Slot at) {
        int s = symbolOf(at.key);
        String n = nameOf(at.key);
        switch (at.key) {
            case "net": return connections(at.w);
            case "media": {
                View v = player();
                hold(v, () -> expand(v, player(), span(4), dp(196)));
                return v;
            }
            case "bright": return new Tall(Tall.LIGHT, false);
            case "sound": return new Tall(Tall.SOUND, false);
            case "focus": return focus(at);
            case "lock": return button(at, s, n, RED, this::locked, this::lock);
            case "mirror": return button(at, s, n, 0, null, this::mirror);
            case "flash": {
                if (at.h > at.w) return new Tall(Tall.TORCH, false);
                View v = button(at, s, n, BLUE, () -> torchOn, this::toggleTorch);
                hold(v, () -> openSlider(v, Tall.TORCH));
                return v;
            }
            case "timer": return button(at, s, n, 0, null, () -> open(l.direct(new Intent(AlarmClock.ACTION_SHOW_TIMERS))));
            case "alarm": return button(at, s, n, 0, null, () -> open(l.direct(new Intent(AlarmClock.ACTION_SHOW_ALARMS))));
            case "calc": return button(at, s, n, 0, null, () -> open(calculator()));
            case "camera": return button(at, s, n, 0, null, () -> open(l.direct(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))));
            case "bell": return button(at, s, n, 0, null, () -> { l.closeQuickMenu(); l.expandShade(); });
            case "dark": return button(at, s, n, 0xff1c1c1e, () -> l.pal.dark, () -> l.setLook(null, l.pal.dark ? "light" : "dark"));
            case "wallpaper": return button(at, s, n, 0, null, () -> open(Intent.createChooser(new Intent(Intent.ACTION_SET_WALLPAPER), "Set wallpaper")));
            case "widgets": return button(at, s, n, 0, null, () -> { l.closeQuickMenu(); l.openWidgets(null, Item.PANEL); });
            case "battery": return button(at, s, n, YELLOW, () -> l.getSystemService(PowerManager.class).isPowerSaveMode(), () -> open(new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)));
            case "silent": return button(at, s, n, RED, () -> audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL, this::silent);
            default: return button(at, s, n, ORANGE, this::autoLight, this::flipAuto);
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

    private int pillTop() { return head + rows * (cell + gap) + dp(6); }

    /** Under the controls while you edit: add one, or go back to how it was. */
    private void pills() {
        adder = reset = null;
        if (!editing) return;
        adder = pill("Add a Control", Symbol.PLUS);
        reset = pill("Reset", 0);
        press(adder, () -> gallery(adder));
        press(reset, () -> {
            String was = l.prefs.sp.getString(PREF, null);
            l.prefs.sp.edit().remove(PREF).remove("ccControls").apply();
            build();
            if (was != null) U.toast(l, "Controls are back to how they were");
        });
        int a = dp(184), b = dp(92), top = pillTop(), left = (span(4) - a - b - dp(12)) / 2;
        LayoutParams al = new LayoutParams(a, dp(48)), bl = new LayoutParams(b, dp(48));
        al.topMargin = bl.topMargin = top;
        al.leftMargin = left;
        bl.leftMargin = left + a + dp(12);
        grid.addView(adder, al);
        grid.addView(reset, bl);
    }

    private View pill(String name, int symbol) {
        LinearLayout a = new LinearLayout(l);
        a.setGravity(Gravity.CENTER);
        a.setBackground(new Module(GLASS, dp(24)));
        if (symbol != 0) a.addView(icon(symbol, INK, dp(2)), new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView t = text(15, INK, U.MEDIUM);
        t.setText(name);
        t.setPadding(symbol != 0 ? dp(8) : 0, 0, 0, 0);
        a.addView(t);
        return a;
    }

    private void edit(boolean on) {
        if (editing == on || on && over != null) return;
        editing = on;
        if (adder != null) { grid.removeView(adder); grid.removeView(reset); }
        pills();
        for (Slot x : slots) { x.mode = 0; x.setContentDescription(on ? nameOf(x.key) : null); x.invalidate(); }
        if (on) wiggle(); else endWiggle();
    }

    private final List<ObjectAnimator> wiggles = new ArrayList<>();

    private void wiggle() {
        if (Spring.feel == Spring.CALM) return;
        for (int i = 0; i < slots.size(); i++) {
            Slot x = slots.get(i);
            float d = (i % 2 == 0 ? 1.6f : -1.6f) / Math.max(x.w, x.h); // the large ones turn less, so all edges move alike
            ObjectAnimator a = ObjectAnimator.ofFloat(x, View.ROTATION, -d, d);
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
        for (Slot x : slots) x.setRotation(0);
    }

    /** What you can still add. */
    private void gallery(View from) {
        List<String> left = new ArrayList<>();
        for (String s : KEYS) if (can(s) && slot(s) == null) left.add(s);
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
            press(c, () -> {
                if (slot(key) != null) return; // a second tap while it closes
                Slot x = new Slot(key, sizes(key)[0][0], sizes(key)[0][1]);
                slots.add(x);
                repack(null);
                grid.addView(x);
                save();
                endWiggle();
                wiggle();
                shrink();
                post(() -> scroll.smoothScrollTo(0, grid.getHeight()));
            });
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
        if (stale) post(this::build);
        states.clear(); // what the opened module had added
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
            int side = cell;
            View dark = button(null, Symbol.DARK, "Dark Mode", 0xff1c1c1e, () -> l.pal.dark, () -> l.setLook(null, l.pal.dark ? "light" : "dark"));
            View auto = button(null, Symbol.AUTO, "Auto Brightness", ORANGE, this::autoLight, this::flipAuto);
            int at = 0;
            for (View v : new View[]{dark, auto}) {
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
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { b.set(0.5f, 0.5f, w - 0.5f, h - 0.5f); Sq.path(path, b, large ? w * 0.36f : radius()); if (!large) setPivotX(w / 2f); }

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
            if (kind == LIGHT && moved) later(); // the Auto button beside it: a brightness of your own ends automatic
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
            int w = getWidth(), h = getHeight(), one = large ? w : cell, s = Math.round(one * (large ? 0.34f : 0.4f)), x = (w - s) / 2, y = h - Math.round(one * 0.3f) - s;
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

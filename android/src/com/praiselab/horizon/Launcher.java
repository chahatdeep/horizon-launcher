package com.praiselab.horizon;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.SearchManager;
import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.provider.Telephony;
import android.speech.RecognizerIntent;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Horizon home screen: Now feed ← vertically scrolling live tiles → Widgets page,
 * with a dock, search, app drawer, inline folders, a swipe-down Control menu and switchable looks.
 */
public class Launcher extends Activity implements Workspace.Listener {
    static final int REQ_CAL = 7, REQ_LOC = 8, REQ_BIND = 11, REQ_CONFIG = 12;
    static final int HOST_ID = 1024;
    private static final List<String> CALENDARS = Arrays.asList("com.google.android.calendar", "com.samsung.android.calendar", "com.android.calendar");
    static Launcher current;

    Prefs prefs;
    Store store;
    Apps apps;
    LauncherApps la;
    AppWidgetManager awm;
    AppWidgetHost host;
    U.Pal pal;
    boolean darkText;
    int insetTop, insetBottom, cols = 6, iconPx, dockPx;

    DragLayer root;
    WallpaperView wallpaper;
    Workspace workspace;
    ScrollView homeScroll;
    CellLayout home, hotseat;
    final List<WidgetPanel> panels = new ArrayList<>();
    LinearLayout bottom, searchBar, tray;
    PageIndicator indicator;
    AllAppsView allApps;
    FeedView feed;
    FocusPage focus;
    GlanceView glance;
    private GlanceView clockCard, cityCard;
    FolderPopup folder;
    View sheet;
    QuickMenu quick;
    /** Home is being edited (null: it isn't), and earlier layouts to go back to. */
    EditMode edit;
    final History history = new History(this);
    private LiveChip chip;
    private FrameLayout band;

    final Map<Long, View> views = new HashMap<>();
    private final Map<Long, Bitmap> shortcutIcons = new HashMap<>();
    private final Map<String, Integer> tileColors = new HashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Item inlineFolder;
    // tilt parallax
    private android.hardware.SensorManager sensors;
    private float[] tiltBase;
    private float tiltX, tiltY, drawnX, drawnY;
    private final android.hardware.SensorEventListener tilt = new android.hardware.SensorEventListener() {
        private final float[] rot = new float[9], ori = new float[3];
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            android.hardware.SensorManager.getRotationMatrixFromVector(rot, e.values);
            android.hardware.SensorManager.getOrientation(rot, ori); // ori[1] pitch, ori[2] roll, radians
            if (tiltBase == null) tiltBase = new float[]{ori[1], ori[2]};
            tiltBase[0] += (ori[1] - tiltBase[0]) * 0.015f; // slowly re-centre on how the phone is held
            tiltBase[1] += (ori[2] - tiltBase[1]) * 0.015f;
            float dx = U.clamp(ori[2] - tiltBase[1], -0.3f, 0.3f) / 0.3f, dy = U.clamp(ori[1] - tiltBase[0], -0.3f, 0.3f) / 0.3f;
            float nx = tiltX + (dx - tiltX) * 0.18f, ny = tiltY + (dy - tiltY) * 0.18f;
            // dead zone: sensor jitter while the phone is still must not redraw anything (idle = zero frames)
            if (Math.abs(nx - drawnX) < 0.004f && Math.abs(ny - drawnY) < 0.004f) { tiltX = nx; tiltY = ny; return; }
            tiltX = drawnX = nx;
            tiltY = drawnY = ny;
            applyTilt();
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
    };
    private Cloud cloud;
    /** The weather here and in the second city, as last read; when each was last asked for. */
    private Wx wx, cityWx;
    private long wxAt, cityAt;
    /** The town cityWx belongs to. */
    private String cityOf = "";
    private FolderPanel inlinePanel;
    private long prefStamp = -1;
    private float pagePos, drawerProgress;
    private Item pendingWidget;
    private AppWidgetProviderInfo pendingInfo;
    private LauncherApps.Callback appsCallback;
    private BroadcastReceiver tick;
    private WallpaperManager.OnColorsChangedListener wallpaperListener;

    // ====================================================================== lifecycle

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Prefs.scaled(base));
        sizeKey = new Prefs(base).sizeKey();
        android.content.res.Configuration c = base.getResources().getConfiguration();
        cfgDensity = c.densityDpi;
        cfgNight = c.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    }

    private int sizeKey;

    // ---------- the phone's light/dark, display size and resolution ----------
    // Horizon draws with a configuration fixed when it starts (Prefs.scaled adds its own sizes), so these changes
    // need a fresh start of Home. Only these: rotation and the keyboard are handled in place.

    private int cfgDensity, cfgNight;
    private boolean recreateWanted;

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        int night = c.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        boolean density = c.densityDpi != cfgDensity, mode = night != cfgNight && ("system".equals(prefs.mode()) || hasWidgets());
        if (!density && !mode) return; // nothing on Home depends on it (other apps' widgets do): no restart, no flash
        recreateWanted = true;
        maybeRecreate();
    }

    private boolean hasWidgets() { for (Item i : store.items) if (i.type == Item.WIDGET) return true; return false; }

    /** Restarts Home for a new configuration, but never while a widget is being added or a tile is held. */
    private void maybeRecreate() {
        if (!recreateWanted || pendingWidget != null || dragBusy() || isFinishing()) return;
        recreateWanted = false;
        recreate();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        T0 = android.os.SystemClock.uptimeMillis();
        current = this;
        U.init(this);
        Window w = getWindow();
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setNavigationBarContrastEnforced(false);
        w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;

        prefs = new Prefs(this);
        store = new Store(this);
        store.onSave = this::saved;
        apps = new Apps(this);
        la = getSystemService(LauncherApps.class);
        awm = AppWidgetManager.getInstance(this);
        host = new AppWidgetHost(this, HOST_ID);
        readWallpaperHints();
        if (!prefs.sp.getBoolean("iphone1", false)) // 2.0: rounded-square icons with a continuous corner (Settings > Look > Icon shape changes it back)
            prefs.sp.edit().putBoolean("iphone1", true).putString("iconShape", "squircle").apply();
        if (!prefs.sp.getBoolean("round1", false)) { // 2.6: round icons (Settings > Look > Icon shape); a shape picked by hand stays
            android.content.SharedPreferences.Editor e = prefs.sp.edit().putBoolean("round1", true);
            if ("squircle".equals(prefs.iconShape())) e.putString("iconShape", "circle");
            e.apply();
        }
        applyPrefs();
        mark("prefs+store");
        buildViews();
        mark("buildViews");
        apps.load();
        mark("apps.load");
        if (store.recoveredFrom != null) U.toast(this, store.recoveredFrom.equals("copy") ? "Home couldn't read its layout file and loaded the last saved copy" : "Home couldn't read its layout file and loaded the newest snapshot");
        if (store.items.isEmpty()) defaultLayout();
        keepDockSize();
        if (!prefs.sp.getBoolean("visionos2", false)) { // the Spatial look uses each app's real colours, like visionOS
            prefs.sp.edit().putBoolean("visionos2", true).putString("iconStyle", "color").apply();
            applyPrefs();
        }
        if (!prefs.sp.getBoolean("visionos1", false)) { // switch to the new Apple Spatial (visionOS) look
            prefs.sp.edit().putBoolean("visionos1", true).putString("style", "spatial").putString("mode", "dark").apply();
            applyPrefs();
        }
        if (!prefs.sp.getBoolean("themedBack1", false)) { // you prefer the soft themed icons on Home
            prefs.sp.edit().putBoolean("themedBack1", true).putBoolean("colorIcons1", true).putString("iconStyle", "themed").apply();
            applyPrefs();
        }
        if (!prefs.sp.getBoolean("stackClock3", false)) { // put the Horizon clock card in front of its stack
            prefs.sp.edit().putBoolean("stackClock3", true).apply();
            for (Item i : store.items)
                if (i.type == Item.GLANCE && store.byId(i.container) != null && store.byId(i.container).type == Item.STACK) StackView.remember(this, i.container, i.x);
        }
        if (!prefs.sp.getBoolean("apple1", false)) { // iOS look: original-colour icons
            prefs.sp.edit().putBoolean("apple1", true).putString("iconStyle", "color").apply();
            applyPrefs();
        }
        if (!prefs.sp.getBoolean("dark1", false)) { // 2.3: gold symbols on dark plates (Settings > Look > Icon style changes it back)
            prefs.sp.edit().putBoolean("dark1", true).putString("iconStyle", "dark").apply();
            applyPrefs();
        }
        if (!prefs.sp.getBoolean("hzClock1", false)) { // Horizon's own clock card replaces Google Clock in the top stack
            prefs.sp.edit().putBoolean("hzClock1", true).putBoolean("glanceOff", true).apply();
            Item clock = null;
            for (Item i : store.items)
                if (i.type == Item.WIDGET && i.provider.startsWith("com.google.android.deskclock/") && store.byId(i.container) != null
                        && store.byId(i.container).type == Item.STACK) clock = i;
            if (clock != null) {
                for (Item i : new ArrayList<>(store.items)) if (i.type == Item.GLANCE) store.items.remove(i);
                try { host.deleteAppWidgetId(clock.widgetId); } catch (Exception ignored) { }
                Item g = new Item();
                g.type = Item.GLANCE;
                g.container = clock.container;
                g.x = clock.x;
                store.items.remove(clock);
                store.add(g);
                StackView.remember(this, g.container, g.x);
                prefs.sp.edit().putBoolean("glance", true).apply();
                store.save();
            }
        }
        if (!prefs.sp.getBoolean("kbOff1", false)) { // keyboard only when you tap the search bar
            prefs.sp.edit().putBoolean("kbOff1", true).putBoolean("spotlight1", true).putBoolean("drawerKeyboard", false).apply();
        }
        if (!prefs.sp.getBoolean("spotlight1", false)) { // swipe up opens search with the keyboard, like Spotlight
            prefs.sp.edit().putBoolean("spotlight1", true).putBoolean("drawerKeyboard", true).apply();
        }
        if (!prefs.sp.getBoolean("packed1", false)) { // pack Home to the top so nothing needs scrolling
            prefs.sp.edit().putBoolean("packed1", true).apply();
            if (!store.items.isEmpty()) reflow(cols);
        }
        if (!prefs.sp.getBoolean("glanceOff", false)) { // you asked for no clock card on Home (Settings > Clock and date brings it back)
            prefs.sp.edit().putBoolean("glance", false).putBoolean("glanceOff", true).apply();
            ensureGlance();
        }
        if (!prefs.sp.contains("glassG")) { // 1.9: the glass slider starts where the old tile opacity choice pointed
            String op = prefs.tileOpacity();
            float g = "55".equals(op) ? 0.15f : "70".equals(op) ? 0.3f : "85".equals(op) ? 0.6f : "100".equals(op) ? 0.9f : 0.35f;
            prefs.sp.edit().putFloat("glassG", g).apply();
            GlassFx.g = g;
        }
        if (!prefs.sp.getBoolean("cols5", false)) { // one-time move to the 5-column grid
            int was = prefs.cols();
            prefs.sp.edit().putInt("cols", 5).putBoolean("cols5", true).apply();
            cols = 5;
            if (!store.items.isEmpty() && was != 5) reflow(was);
        }
        if (!store.items.isEmpty() && outOfGrid()) fixGrid();
        mark("migrations");
        bind();
        mark("bind");
        handler.postDelayed(() -> { if (edit == null && undoPill == null) freeWidgets(null); }, 5000);
        startGoogleFeed();
        mark("feed");
        handler.postDelayed(() -> allApps.prewarm(), 1500); // build the App Library quietly, after Home is up
        if (!prefs.sp.getBoolean("wxStill1", false)) { // a still weather scene by default: no battery cost
            prefs.sp.edit().putBoolean("wxStill1", true).putBoolean("wxAnimated", false).apply();
        }
        if (!prefs.sp.getBoolean("media1", false)) { // you chose a slim 5 x 1 Now Playing card
            prefs.sp.edit().putBoolean("media1", true).putBoolean("media2", true).putBoolean("media3", true).apply();
            boolean changed = false;
            for (Item i : store.items) if (i.type == Item.MEDIA && i.container == Item.DESKTOP && (i.spanY != 1 || i.spanX != cols)) { i.spanY = 1; i.spanX = cols; changed = true; }
            if (changed) { store.save(); home.post(this::anchorHome); }
        }
        if (!prefs.sp.getBoolean("media2", false)) { // back to two rows: the card is now compact enough
            prefs.sp.edit().putBoolean("media2", true).putBoolean("media3", true).apply();
            boolean changed = false;
            for (Item i : store.items) if (i.type == Item.MEDIA && i.container == Item.DESKTOP && i.spanY > 2) { i.spanY = 2; changed = true; }
            if (changed) { store.save(); home.post(this::anchorHome); }
        }
        boolean fresh = !prefs.sp.getBoolean("anchor1", false);
        if (!prefs.sp.getBoolean("pair1", false)) { // 2.1: the clock and Now Playing cards sit side by side as squares
            prefs.sp.edit().putBoolean("pair1", true).apply();
            if (pairCards(fresh)) { store.save(); if (!fresh) bind(); }
        }
        if (!prefs.sp.getBoolean("clock2", false)) { // 2.2: the weather has its card to itself; the clock is one swipe behind it
            prefs.sp.edit().putBoolean("clock2", true).apply();
            Item weather = null;
            for (Item i : store.items) if (i.type == Item.GLANCE) weather = i;
            if (weather != null && !GlanceView.isClock(weather)) { addClockBehind(weather); if (!fresh) bind(); }
        }
        if (fresh) { // icons gather at the bottom, widgets at the top
            prefs.sp.edit().putBoolean("anchor1", true).apply();
            home.post(this::anchorHome);
        }
        allApps.restyle(); // the look may have changed above (first start): the drawer's colours follow, then it filters

        appsCallback = new LauncherApps.Callback() {
            @Override public void onPackageRemoved(String pkg, UserHandle u) { whenIdle(() -> packageRemoved(pkg, u)); }
            @Override public void onPackageAdded(String pkg, UserHandle u) { whenCalm(() -> { handler.removeCallbacks(appsChangedNow); appsChanged(); autoAdd(pkg, u); }); }
            @Override public void onPackageChanged(String pkg, UserHandle u) { if (!sameEntries(pkg, u)) appsChangedSoon(); }
            @Override public void onPackagesAvailable(String[] p, UserHandle u, boolean r) { appsChangedSoon(); }
            @Override public void onPackagesUnavailable(String[] p, UserHandle u, boolean r) { appsChangedSoon(); }
        };
        la.registerCallback(appsCallback, handler);
        Badges.listener = this::refreshBadges;
        Live.listener = () -> liveChanged(true);
        Media.listeners.add(mediaMoved);
        Media.start(this); // also learns that notification access was taken away

        wallpaperListener = (colors, which) -> {
            if ((which & WallpaperManager.FLAG_SYSTEM) == 0) return;
            boolean before = darkText;
            readWallpaperHints();
            if (before != darkText) whenIdle(this::bind);
        };
        WallpaperManager.getInstance(this).addOnColorsChangedListener(wallpaperListener, handler);

        tick = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(i.getAction())) { GlassFx.readPowerSave(c); return; }
                if (!started) return; // nothing to see while Home is hidden; onStart/onResume bring it up to date
                updateCards();
                Media.refresh();
                thinkStacks(true);
                updateSuggested(false);
                updateInfo(null);
                refreshLive();
                refreshWeather(false); // every half hour, also while Home stays open
                if (feed != null) feed.minute();
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED); // battery saver: the simpler glass
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(tick, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(tick, f);

        handleAuth(getIntent());
        updates = new Updates(this);
        updates.started();
    }

    // ---------- updates (see Updates and Updater) ----------
    Updates updates;
    private boolean resumedNow;

    Handler handler() { return handler; }
    boolean isResumedNow() { return resumedNow; }

    /** Home is on screen with nothing open or moving: a good moment to offer an update or show What's new. */
    boolean quiet() {
        return resumedNow && root.state == DragLayer.IDLE && root.popup == null && root.resize == null && folder == null
                && sheet == null && quick == null && allApps.progress() == 0f && inlineFolder == null;
    }

    private boolean started;

    @Override protected void onStart() { super.onStart(); started = true; try { host.startListening(); } catch (Exception ignored) { } if (gfeed != null) gfeed.onStart(); if (feed != null) feed.onStart(); }

    // ---------- the real Google feed (Discover) on the left, when the Google app allows it ----------
    GoogleFeed gfeed;

    boolean googleFeedReady() { return gfeed != null && gfeed.available(); }

    /** Builds the left page's WebView once Home has drawn and the main thread is idle, well before the first swipe,
     *  so neither startup nor that swipe pays for starting the WebView. It is never built during a swipe: that
     *  stalls the finger-tracked page (seconds on a slow device). */
    /** Horizon's page lost its renderer and was taken down: build it again now if it is on screen, else when reached. */
    void onFeedRendererGone() {
        if (feed != null && workspace.current == workspace.feedPage()) warmFeedSoon();
    }

    private void warmFeedSoon() {
        final FeedView f = feed;
        handler.postDelayed(() -> android.os.Looper.myQueue().addIdleHandler(() -> {
            if (f == feed && f != null && workspace.settled() && !workspace.touching()) f.warm();
            else if (f == feed && f != null) warmFeedSoon(); // a finger is down or the pages move: try again later
            return false;
        }), 1000);
    }

    private void startGoogleFeed() {
        gfeed = new GoogleFeed(this, new GoogleFeed.Listener() {
            // rebind only when the left page has to change: Horizon's page out when Google shares its feed, back in when it stops
            @Override public void onFeedAvailable(boolean ok) { if (prefs.feed() && (feed != null) == ok) bind(); }
            @Override public void onFeedScroll(float p) {
                // Home slides and fades a little as the feed opens, like Pixel Launcher
                workspace.setTranslationX(p * U.dp(48));
                workspace.setAlpha(1f - p * 0.6f);
                bottom.setAlpha(Math.min(bottom.getAlpha(), 1f - p));
                if (p == 0f) updateBottom();
            }
        });
        // used only while Google shares its feed (Workspace drives it only when Horizon's own page is not there)
        workspace.overlay = new Workspace.Overlay() {
            @Override public boolean ready() { return prefs.feed() && googleFeedReady(); }
            @Override public void start() { gfeed.startScroll(); }
            @Override public void scroll(float p) { gfeed.scroll(p); }
            @Override public void end() { gfeed.endScroll(); }
        };
        gfeed.connect();
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (gfeed != null) gfeed.attach();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumedNow = false;
        hideUndo();
        finishEdit(true); // the Home button pauses Horizon first: the way back is still there after it
        stopTilt();
        if (gfeed != null) gfeed.onPause();
    }

    private boolean motionAllowed() {
        try { return Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f; }
        catch (Exception e) { return true; }
    }

    private void startTilt() {
        if (!(prefs.parallax() || prefs.tiltLight() && Glass.look) || !motionAllowed()) { stopTilt(); return; }
        if (sensors == null) sensors = getSystemService(android.hardware.SensorManager.class);
        android.hardware.Sensor s = sensors == null ? null : sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (s == null && sensors != null) s = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR);
        if (s == null) return;
        tiltBase = null;
        tiltOff = false;
        sensors.registerListener(tilt, s, android.hardware.SensorManager.SENSOR_DELAY_GAME);
    }

    private boolean tiltOff;

    /** Pauses the tilt sensor while the drawer covers the wallpaper (no reset of the wallpaper position). */
    private void stopTiltQuiet() {
        if (sensors != null && !tiltOff) { sensors.unregisterListener(tilt); tiltOff = true; }
    }

    private void stopTilt() {
        if (sensors != null) sensors.unregisterListener(tilt);
        tiltX = tiltY = 0;
        applyTilt();
    }

    /** Tilt moves only the wallpaper; icons and widgets never move. */
    private void applyTilt() {
        if (workspace == null) return;
        int pages = Math.max(1, workspace.getChildCount() - 1);
        if (wallpaper.active()) wallpaper.move(tiltX, tiltY, U.clamp(pagePos / pages, 0f, 1f));
        else updateWallpaper();
        if (prefs.tiltLight() && Glass.look) {
            // the glass edges catch light from the top left; tilting the phone swings it around
            float lx = -0.6f + tiltX * 0.9f, ly = -0.8f + tiltY * 0.9f, n = (float) Math.max(0.2, Math.hypot(lx, ly));
            GlassFx.lightX = lx / n;
            GlassFx.lightY = ly / n;
            Glass.invalidateAll();
        }
    }
    @Override protected void onStop() { super.onStop(); started = false; try { host.stopListening(); } catch (Exception ignored) { } if (gfeed != null) gfeed.onStop(); if (feed != null) feed.onStop(); }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs.sp.getBoolean("reloadStore", false)) { // a backup was restored
            prefs.sp.edit().remove("reloadStore").apply();
            store.load();
            rebindWidgets();
            prefStamp = -2;
            lastPrefs = null; // a full rebuild: the tiles on screen belong to the layout that was just replaced
            cols = prefs.cols(); // the restored layout is already in its own column count: no reflow
            if (outOfGrid()) fixGrid();
        }
        if (prefs.stamp() != prefStamp && prefs.sizeKey() != sizeKey) { recreate(); return; }
        Backup.daily(this);
        if (prefs.stamp() != prefStamp) onPrefsChanged();
        maybeImport();
        GlassFx.readPowerSave(this);
        loadGlass();
        mark("resume:glass");
        updateCards();
        liveChanged(false); // while you were away: already in place when you look
        updateSuggested(false);
        updateInfo(null);
        refreshWeather(false);
        if (feed != null && workspace.current == workspace.feedPage()) feed.refresh(); // otherwise it refreshes when you swipe to it
        if (feed != null && !feed.warmed()) warmFeedSoon(); // Android took it down while you were away: ready again before you swipe
        Media.start(this); // also learns that notification access was taken away
        if (focus != null) focus.resumed(); else { Focus.check(this); focusChanged(); }
        showNext();
        updateSystemBars();
        startTilt();
        if (gfeed != null) gfeed.onResume();
        resumedNow = true;
        if (updates != null) updates.resumed();
    }

    @Override
    protected void onDestroy() {
        try { la.unregisterCallback(appsCallback); } catch (Exception ignored) { }
        try { unregisterReceiver(tick); } catch (Exception ignored) { }
        try { WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperListener); } catch (Exception ignored) { }
        Badges.listener = null;
        Live.listener = null;
        Media.listeners.remove(mediaMoved);
        if (gfeed != null) gfeed.destroy(isChangingConfigurations());
        if (feed != null) { feed.destroy(); feed = null; } // its WebView, and the process-wide timers it may have paused
        if (current == this) current = null;
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Updater.handle(this, intent)) return; // the update's progress, not a press of Home
        if (intent.getBooleanExtra("checkUpdate", false)) { // Settings > Check for updates found one
            closeOverlays(false);
            updates.check(true, null);
            return;
        }
        setIntent(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (gfeed != null) gfeed.close();
            boolean asked = dialog != null && dialog.isShowing(), alreadyHome = hasWindowFocus() || asked; // a dialog of ours has the focus
            if (asked) dialog.dismiss();
            dialog = null;
            if (feed != null) feed.closeSheet(); // a sheet left open on the left page doesn't wait there for you
            boolean closed = closeAllOverlays(alreadyHome) || asked;
            if (edit != null) { closed = true; finishEdit(true); }
            if (inlineFolder != null) { closed = true; if (alreadyHome) closeInlineFolder(); else quietCloseInline(); }
            if (!closed && alreadyHome) {
                if (workspace.current != homeIndex()) workspace.snapTo(homeIndex());
                else homeScroll.smoothScrollTo(0, 0);
            } else if (!alreadyHome && workspace.current < homeIndex()) {
                workspace.setCurrentImmediate(homeIndex()); // Home from an app opened on the left page lands on Home, as the Google feed closes
            }
        }
        handleAuth(intent);
    }

    private void handleAuth(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u != null && "horizon".equals(u.getScheme())) {
            if (feed != null) feed.handleAuthRedirect(u);
            else U.toast(this, "Turn on the Now page in Horizon settings to use Microsoft sign-in.");
        }
    }

    @Override
    public void onBackPressed() {
        if (root.state != DragLayer.IDLE) return;
        if (root.popup != null || root.resize != null) { closeOverlays(true); return; } // the menu first, then the category under it
        if (sheet == null && quick == null && folder == null && allApps.progress() > 0f && allApps.back()) return;
        if (quick != null && quick.back()) return; // what is open inside the Control Center goes first; Home closes it all
        if (closeOverlays(true)) return;
        if (edit != null) { finishEdit(true); return; }
        if (inlineFolder != null) { closeInlineFolder(); return; }
        if (feed != null && workspace.current == workspace.feedPage()) {
            feed.back(r -> { if ("0".equals(r)) workspace.snapTo(homeIndex()); });
            return;
        }
        if (workspace.current != homeIndex()) { workspace.snapTo(homeIndex()); return; }
        if (homeScroll.getScrollY() > 0) { homeScroll.smoothScrollTo(0, 0); return; }
        if (!isDefaultHome()) super.onBackPressed();
    }

    /** The question that is open over Home; Home closes it. */
    android.app.Dialog dialog;

    /** Home closes every open layer (a menu over the drawer, the drawer, ...), not only the top one. */
    private boolean closeAllOverlays(boolean animate) {
        boolean any = false;
        for (int k = 0; k < 8 && closeOverlays(animate); k++) any = true;
        return any;
    }

    /** Closes the topmost open layer; returns true if anything was open. */
    private boolean closeOverlays(boolean animate) {
        if (root.popup != null) { root.closePopup(animate); return true; }
        if (root.resize != null) { root.closeResize(animate); return true; }
        if (quick != null) { closeQuickMenu(animate); return true; }
        if (sheet != null) { closeSheet(animate); return true; }
        if (folder != null) { closeFolder(animate); return true; }
        if (allApps.progress() > 0f) { if (animate) allApps.close(); else allApps.closeNow(); return true; }
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (feed != null) feed.onPermission(code, ok);
        updateCards();
        if (code == REQ_LOC) refreshWeather(true);
        updateInfo(null);
        refreshLive();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (pendingWidget == null) return;
        if (req == REQ_BIND) { if (res == RESULT_OK) configureOrFinishWidget(); else cancelWidget(); }
        else if (req == REQ_CONFIG) { if (res == RESULT_OK) finishWidget(); else cancelWidget(); }
    }

    // ====================================================================== setup

    private static long T0;
    static void mark(String what) { android.util.Log.i("HorizonPerf", what + " @" + (android.os.SystemClock.uptimeMillis() - T0) + "ms"); }

    private long glassStamp = -1;

    /** With All files access, Horizon can read the current wallpaper itself; saves a copy for parallax and glass. */
    private boolean copyWallpaper(java.io.File f) {
        if (!android.os.Environment.isExternalStorageManager()) return false;
        try {
            android.graphics.drawable.Drawable d = WallpaperManager.getInstance(this).getDrawable();
            if (d == null) return false;
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            float k = Math.min(1f, Math.max(dm.widthPixels * 1.3f / Math.max(1, d.getIntrinsicWidth()), dm.heightPixels * 1.3f / Math.max(1, d.getIntrinsicHeight())));
            Bitmap b = U.bitmap(d, Math.max(1, Math.round(d.getIntrinsicWidth() * k)), Math.max(1, Math.round(d.getIntrinsicHeight() * k)));
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 92, o); }
            return true;
        } catch (Throwable e) { return false; }
    }

    /** One-time prompt: parallax and Liquid Glass need a copy of the wallpaper. */
    private void askForWallpaper() {
        prefs.sp.edit().putBoolean("wallAsked", true).apply();
        handler.postDelayed(() -> new android.app.AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Turn on wallpaper motion and glass")
                .setMessage("Android only lets Horizon move and blur a wallpaper it has a copy of. Pick your wallpaper image once and the wallpaper will move as you tilt the phone, and the glass will show it behind every card.")
                .setPositiveButton("Choose wallpaper", (dd, w) -> startSafely(new Intent(this, SettingsActivity.class).putExtra("chooseWallpaper", true)))
                .setNegativeButton("Not now", null)
                .show(), 800);
    }

    /** (Re)loads the blurred wallpaper copy used by the Spatial look's glass, when it changes. */
    private void loadGlass() {
        java.io.File f = WallpaperView.file(this);
        // "Stop using the parallax image" is kept; a photo you picked is kept; a copy of the phone's wallpaper follows it
        boolean off = prefs.sp.contains("parallaxImage") && !prefs.sp.getBoolean("parallaxImage", true);
        boolean picked = prefs.sp.contains("wallSource") ? "user".equals(prefs.sp.getString("wallSource", "")) : prefs.sp.getBoolean("parallaxImage", false);
        int id = -1;
        try { id = WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_SYSTEM); } catch (Exception ignored) { }
        boolean live = false;
        try { live = WallpaperManager.getInstance(this).getWallpaperInfo() != null; } catch (Exception ignored) { }
        if (live && !picked) { off = true; if (f.exists()) f.delete(); } // a live wallpaper shows itself; a still copy would cover it
        boolean had = f.exists();
        boolean copied = prefs.sp.contains("wallSource");
        if (!off && !picked && (!had || id != prefs.sp.getInt("wallId", -2)) && copyWallpaper(f)) {
            prefs.sp.edit().putString("wallSource", "auto").putInt("wallId", id).apply();
            if (!had && !copied) { prefs.put("parallax", true); onPrefsChanged(); }
            else wallpaper.load(prefs.parallax()); // the phone's wallpaper changed: Home shows the new one
        }
        else if (!f.exists() && !off && prefs.parallax() && !prefs.sp.getBoolean("wallAsked", false)) askForWallpaper();
        long st = f.exists() ? f.lastModified() : 0;
        if (st == glassStamp) return;
        if (glassStamp != -1) wallpaper.load(prefs.parallax()); // another photo: Home shows it too, not only the glass
        glassStamp = st;
        android.graphics.Rect wb = getWindowManager().getCurrentWindowMetrics().getBounds();
        Glass.load(this, wb.width(), wb.height());
        GlassFx.load(this, () -> { // the copy is read: if Home's type should change with it, rebuild once
            boolean before = darkText;
            readWallpaperHints();
            if (before != darkText) whenIdle(this::bind);
        });
        Glass.invalidateAll();
    }

    /** The Look sheet's settings: glass, motion, light that follows tilt. None of them rebuilds Home. */
    void applyLook() {
        applyLookValues();
        if (resumedNow) startTilt();
        Glass.invalidateAll();
    }

    private void applyLookValues() {
        GlassFx.g = prefs.glass();
        String mo = prefs.motion();
        Spring.feel = !motionAllowed() || "calm".equals(mo) ? Spring.CALM : "lively".equals(mo) ? Spring.LIVELY : Spring.FLUID;
        if (!prefs.tiltLight()) { GlassFx.lightX = -0.6f; GlassFx.lightY = -0.8f; }
    }

    private void applyPrefs() {
        prefStamp = prefs.stamp();
        cols = prefs.cols();
        applyLookValues();
        iconPx = U.dp(56 * prefs.iconScale());
        TileView.scale = prefs.iconScale();
        // the dock's icons are exactly the size of Home's
        float cell = (getResources().getDisplayMetrics().widthPixels - 2 * (U.margin() - U.gap() / 2)) / (float) cols - U.gap();
        dockPx = Math.round(TileView.iconSide(cell, 10000, false));
        apps.iconPx = Math.max(dockPx, Math.round(iconPx * 1.16f)); // rendered at the largest size so nothing is upscaled
        apps.themed = prefs.themed();
        Apps.tintAll = prefs.themedAll();
        Apps.darkInk = prefs.darkIcons() ? DarkIcon.ink(this, prefs.iconInk()) : null;
        Apps.shape = prefs.iconShape();
        pal = U.pal(this);
    }

    private java.util.Map<String, ?> lastPrefs;
    /** Settings that never change how Home is drawn: applied without rebuilding every tile and widget. */
    private static final java.util.Set<String> LIGHT = new java.util.HashSet<>(java.util.Arrays.asList(
            "stamp", "swipeAction", "doubleTapAction", "drawerKeyboard", "autoAdd", "locked", "units", "statusBar",
            "folderStyle", "drawerCols", "hidden", "parallaxAmt", "zone2", "npOutput", "npExtras", "npArt", "wxAnimated", "digitWeight", "clockWeather", "dateLong", "clockEvents", "clockZone2", "wxTown", "wxHiLo", "wallAsked", "contactsAsked", "filesAsked", "smsAsked",
            "reloadStore", "tidy", "previews", "wxPlace", "wxLast", "wx2Last", "glassG", "motion", "tiltLight", "liveCard", "liveOff", "suggestOff", "due"));

    /** True when only "light" settings changed since the last apply; those are handled without a full rebuild. */
    private boolean lightChange() {
        java.util.Map<String, ?> now = new java.util.HashMap<>(prefs.sp.getAll());
        java.util.Map<String, ?> before = lastPrefs;
        lastPrefs = now;
        if (before == null) return false;
        java.util.Set<String> keys = new java.util.HashSet<>(now.keySet());
        keys.addAll(before.keySet());
        boolean any = false;
        for (String k : keys) {
            if (java.util.Objects.equals(now.get(k), before.get(k))) continue;
            if (k.startsWith("stackShown") || k.startsWith("panelName") || k.startsWith("stackStill")) continue;
            if (!LIGHT.contains(k)) return false;
            any = true;
        }
        return any || true;
    }

    private void onPrefsChanged() {
        if (lightChange()) {
            prefStamp = prefs.stamp();
            wallpaper.setStrength(prefs.sp.getInt("parallaxAmt", 35) / 100f);
            applyLook();
            updateCards();
            if (prefs.sp.getBoolean("tidy", false)) { prefs.sp.edit().remove("tidy").apply(); anchorHome(); }
            wxAt = cityAt = 0;
            refreshWeather(false); // units may have changed
            if (feed != null) feed.setLook(pal, darkText, prefs.units());
            allApps.restyle();
            updateSystemBars();
            BadgeService.refresh(); // the live card may have been switched on or off
            updateSuggested(true);
            return;
        }
        int oldCols = cols;
        applyPrefs();
        apps.clearIcons();
        shortcutIcons.clear();
        folderIcons.clear();
        tileColors.clear();
        wxAt = cityAt = 0; // units or look may have changed
        if (oldCols != cols) reflow(oldCols);
        if (prefs.sp.getBoolean("tidy", false)) { prefs.sp.edit().remove("tidy").apply(); home.post(this::anchorHome); }
        fixDock();
        ensureGlance();
        final Item city = ensureCity();
        if (root.bar != null) root.bar.hide();
        bind();
        if (city != null) { // show the card you just asked for
            Item at = store.byId(city.container) != null ? store.byId(city.container) : city;
            if (at.container == Item.DESKTOP) workspace.snapTo(homeIndex() + at.screen);
        }
        allApps.restyle();
        if (feed != null) feed.setLook(pal, darkText, prefs.units());
        if (quick != null) quick.build();
        updateSystemBars();
    }

    /** Switches the look (Material You, Glass, Spatial, Modern Android, Tiles) and/or mode right away. */
    void setLook(String style, String mode) {
        if (style != null) prefs.put("style", style);
        if (mode != null) prefs.put("mode", mode);
        onPrefsChanged();
    }

    private void readWallpaperHints() {
        try {
            WallpaperColors wc = WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
            darkText = wc != null && (wc.getColorHints() & WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0;
        } catch (Exception e) {
            darkText = false;
        }
        // when Home draws its own copy of the wallpaper (a picked photo may differ from the phone's wallpaper),
        // its type follows how light that copy is
        float lw = wallpaper != null && wallpaper.active() ? GlassFx.lumOver(null) : -1f;
        if (lw >= 0) darkText = lw > 0.3f;
        GlassFx.bright = darkText;
    }

    private void buildViews() {
        root = new DragLayer(this);
        wallpaper = new WallpaperView(this);
        root.addView(wallpaper, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        workspace = new Workspace(this);
        workspace.listener = this;
        root.addView(workspace, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Home never scrolls (only while a folder is open in place and pushes tiles down)
        homeScroll = new ScrollView(this) {
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) { return inlineFolder != null && super.onInterceptTouchEvent(e); }
            @Override public boolean onTouchEvent(android.view.MotionEvent e) { return inlineFolder != null && super.onTouchEvent(e); }
        };
        homeScroll.setVerticalScrollBarEnabled(false);
        homeScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        homeScroll.setClipChildren(false);
        home = new CellLayout(this, Item.DESKTOP, 0);
        home.tiles = true;
        home.setGrid(cols, 10);
        home.fitScreen = true;
        // only once the screen has settled: during start-up the grid briefly measures too few rows, and acting on
        // that moved (and saved) your icons on every restart
        home.onOverflow = () -> { handler.removeCallbacks(settledOverflow); handler.postDelayed(settledOverflow, 2000); };
        homeScroll.addView(home, new ScrollView.LayoutParams(ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        homeScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> updateWallpaper());
        homeScroll.addOnLayoutChangeListener((v, a, b, c, d, oa, ob, oc, od) -> { if (d - b != od - ob) home.requestLayout(); });

        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        indicator = new PageIndicator(this);
        // page dots sit in their own band with equal space above and below
        // the dots' band is as tall as before (34 dp, so Home keeps its rows); all of it takes the hold and slide
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(34));
        ilp.setMargins(0, 0, 0, 0);
        indicator.setPadding(0, U.dp(2), 0, U.dp(16)); // the dots sit where they did, lifted clear of the search bar
        indicator.scrub = new PageIndicator.Scrub() {
            @Override public void scrub(float pos) { workspace.scrub(pos); }
            @Override public void release(int page, float v) { workspace.release(page, v); }
        };
        indicator.onNote = done -> { if (done) setNext(""); else editNext(); };
        band = new FrameLayout(this);
        band.addView(indicator, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        chip = new LiveChip(this);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, U.dp(30), Gravity.END | Gravity.TOP);
        clp.setMargins(0, U.dp(-2), U.dp(20), 0);
        band.setClipChildren(false);
        bottom.setClipChildren(false);
        band.addView(chip, clp);
        bottom.addView(band, ilp);
        // one glass tray holds the search bar and the dock, its corners concentric with the bar inside it
        tray = new LinearLayout(this);
        tray.setOrientation(LinearLayout.VERTICAL);
        tray.setPadding(0, U.dp(8), 0, 0);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(U.dp(10), U.dp(4), U.dp(10), U.dp(10));
        bottom.addView(tray, tlp);
        searchBar = makeSearchBar();
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(56));
        slp.setMargins(U.dp(8), 0, U.dp(8), 0);
        tray.addView(searchBar, slp);
        hotseat = new CellLayout(this, Item.HOTSEAT, 0);
        hotseat.setGrid(4, 1);
        hotseat.setPadding(U.margin() - U.gap() / 2 - U.dp(10), 0, U.margin() - U.gap() / 2 - U.dp(10), 0); // dock icons under Home's columns
        tray.addView(hotseat, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(88)));
        root.addView(bottom, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.addView(root.bar, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        allApps = new AllAppsView(this);
        root.addView(allApps, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets s = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            insetTop = s.top;
            insetBottom = s.bottom;
            insetsKnown = true;
            bottom.setPadding(0, 0, 0, insetBottom);
            bottom.setBackground(null);
            root.bar.setPadding(U.dp(12), insetTop + U.dp(10), U.dp(12), U.dp(10));
            allApps.setInsets(insetTop, insetBottom);
            allApps.setIme(ins.getInsets(WindowInsets.Type.ime()).bottom);
            if (folder != null) folder.setIme(ins.getInsets(WindowInsets.Type.ime()).bottom);
            if (feed != null) { feed.setInsets(insetTop, insetBottom); feed.setIme(ins.getInsets(WindowInsets.Type.ime()).bottom); }
            applyPadding();
            return ins;
        });
    }

    /** One UI-style search bar: Search on the left; Galaxy AI, voice and camera search on the right. */
    private LinearLayout makeSearchBar() {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(U.dp(18), 0, U.dp(8), 0);
        b.setClickable(true);
        b.addView(new ImageView(this), new LinearLayout.LayoutParams(U.dp(20), U.dp(20)));
        TextView t = U.text(this, 16, 0, U.REGULAR);
        t.setText("Search");
        t.setPadding(U.dp(10), 0, 0, 0);
        b.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        b.addView(searchAction("Ask Claude", () -> askClaude(null)));
        b.addView(searchAction("Voice search", this::voiceSearch));
        b.setOnClickListener(v -> allApps.openFrom(U.rectIn(v, root), true)); // the bar grows into the search panel
        b.setContentDescription("Search apps and web");
        return b;
    }

    private ImageView searchAction(String desc, Runnable r) {
        ImageView iv = new ImageView(this);
        iv.setPadding(U.dp(10), U.dp(10), U.dp(10), U.dp(10));
        iv.setContentDescription(desc);
        iv.setOnClickListener(v -> r.run());
        iv.setLayoutParams(new LinearLayout.LayoutParams(U.dp(44), U.dp(44)));
        return iv;
    }

    /** Galaxy AI: the phone's assistant (Gemini or Bixby, whichever is set as default). */
    static final String CLAUDE = "com.anthropic.claude";

    /** The Claude app's own icon (full colour), or the AI sparkle if Claude isn't installed. */
    android.graphics.drawable.Drawable claudeIcon() {
        Apps.App c = apps.first(CLAUDE);
        if (c == null) return new AiSpark();
        // always Claude's real colours, whatever the icon style
        android.graphics.drawable.Drawable d;
        try { d = c.info.getIcon(getResources().getDisplayMetrics().densityDpi); } catch (Exception e) { return new AiSpark(); }
        int[] dark = Apps.darkInk;
        Apps.darkInk = null;
        try { return new android.graphics.drawable.BitmapDrawable(getResources(), Apps.render(this, d, apps.iconPx, false)); }
        finally { Apps.darkInk = dark; }
    }

    /** Opens Claude; with text, hands it to Claude as a new message. */
    void askClaude(String q) {
        Apps.App c = apps.first(CLAUDE);
        if (c == null) { if (q == null || q.isEmpty()) openAssistant(); else aiSearch(q); return; }
        if (q != null && !q.isEmpty()) {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, q).setPackage(CLAUDE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(getPackageManager()) != null) { startSafely(i); allApps.closeNow(); return; }
        }
        launchApp(c, searchBar);
    }

    void openAssistantPublic() { openAssistant(); allApps.closeNow(); }

    private void openAssistant() {
        Intent i = new Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (i.resolveActivity(getPackageManager()) == null) {
            Apps.App g = apps.first("com.google.android.apps.bard");
            if (g == null) g = apps.first("com.samsung.android.bixby.agent");
            if (g != null) { launchApp(g, searchBar); return; }
            i = new Intent(Intent.ACTION_VOICE_COMMAND);
        }
        startSafely(i);
    }

    /** Camera search with Google Lens; falls back to the Google app. */
    private void cameraSearch() {
        Intent lens = new Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")).setPackage("com.google.android.googlequicksearchbox");
        if (lens.resolveActivity(getPackageManager()) != null) { startSafely(lens); return; }
        Apps.App a = apps.first("com.google.ar.lens");
        if (a != null) { launchApp(a, searchBar); return; }
        openGoogleApp();
    }

    private void styleSearchBar() {
        // one glass for the panel and every widget: light under dark ink (bright wallpaper), dark under white ink
        int ink = darkText ? 0xff16171a : 0xffffffff;
        int glass = Glass.look ? U.glassColor(pal, darkText) : darkText ? U.alpha(0xffffffff, 0.42f) : U.alpha(0xffffffff, 0.16f);
        tray.setBackground(U.round(glass, U.R_TRAY).floatingUnder(ink, 7f)); // its corner = the bar's + the 8 dp inset: one center
        searchBar.setBackground(U.round(darkText ? U.alpha(0xffffffff, 0.5f) : U.alpha(0xffffffff, 0.13f), U.R_BAR).flat());
        ((ImageView) searchBar.getChildAt(0)).setImageDrawable(new Glyph(Glyph.SEARCH, ink));
        ((TextView) searchBar.getChildAt(1)).setTextColor(U.alpha(ink, Glass.look ? 0.92f : 0.75f)); // 4.5:1 on any glass
        ((ImageView) searchBar.getChildAt(2)).setImageDrawable(claudeIcon());
        ((ImageView) searchBar.getChildAt(3)).setImageDrawable(new Glyph(Glyph.MIC, ink));
        hotseat.setBackground(null);
    }

    private int bottomHeight() {
        return U.dp(34) + U.dp(22) + (prefs.searchBar() ? U.dp(56) : 0) + U.dp(88) + insetBottom;
    }

    private void applyPadding() {
        int side = U.margin() - U.gap() / 2;
        home.setPadding(side, insetTop + U.dp(8), side, U.dp(16));
        home.gap = U.gap();
        for (CellLayout g : extraHomes) { g.setPadding(side, insetTop + U.dp(8), side, U.dp(16)); g.gap = U.gap(); }
        for (FrameLayout w : extraWraps) w.setPadding(0, 0, 0, bottomHeight());
        // tiles stop above the search bar and dock instead of scrolling underneath them
        homeScroll.setPadding(0, 0, 0, bottomHeight());
        homeScroll.setClipToPadding(true);
        for (WidgetPanel p : panels) p.setInsets(insetTop, insetBottom);
        if (focus != null) focus.setInsets(insetTop, bottomHeight());
    }

    int homeIndex() { return workspace.firstHomePage(); }

    // ---------- more pages of apps (screen 1, 2, ... to the right of Home) ----------
    final List<CellLayout> extraHomes = new ArrayList<>();
    private final List<FrameLayout> extraWraps = new ArrayList<>();

    int lastHomeIndex() { return homeIndex() + extraHomes.size(); }

    boolean isHomePage(int page) { return page >= homeIndex() && page <= lastHomeIndex(); }

    /** The app grid for a home screen number (0 = the main Home page). */
    CellLayout homeAt(int screen) {
        if (screen <= 0) return home;
        while (extraHomes.size() < screen) addHomePage();
        return extraHomes.get(screen - 1);
    }

    /** The app grid of the page you're looking at, or null on Now / widget pages. */
    CellLayout curHome() {
        int p = workspace.current;
        return isHomePage(p) ? homeAt(p - homeIndex()) : null;
    }

    private CellLayout addHomePage() {
        int screen = extraHomes.size() + 1;
        CellLayout g = new CellLayout(this, Item.DESKTOP, screen);
        g.tiles = true;
        g.setGrid(cols, 10);
        g.aspect = home.aspect;
        g.fitScreen = true;
        g.onOverflow = home.onOverflow; // later pages fit the screen too
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(g, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        int side = U.margin() - U.gap() / 2;
        g.setPadding(side, insetTop + U.dp(8), side, U.dp(16));
        g.gap = U.gap();
        wrap.setPadding(0, 0, 0, bottomHeight());
        wrap.setClipToPadding(true);
        extraHomes.add(g);
        extraWraps.add(wrap);
        workspace.addView(wrap, lastHomeIndex());
        indicator.set(workspace.getChildCount(), workspace.feed != null);
        return g;
    }

    // ====================================================================== binding

    void bind() {
        Focus.load(this); // which icons are put away decides what folders draw
        root.closePopup();
        root.closeResize();
        if (folder != null) closeFolder();
        quietCloseInline();
        // the page you are on, by its kind: page numbers shift when a page comes or goes
        int cur = workspace.current, homeAt = 0, panelAt = -1;
        boolean onFocus = false, onFeed = false;
        if (workspace.getChildCount() > 0) {
            onFeed = workspace.feed != null && cur == workspace.feedPage();
            onFocus = !onFeed && cur < homeIndex();
            if (cur > lastHomeIndex()) panelAt = cur - firstPanelIndex(); else homeAt = Math.max(0, cur - homeIndex());
        }
        ensureCity();
        reconcileHome();
        final int panelY = panelAt >= 0 && panelAt < panels.size() ? panels.get(panelAt).getScrollY() : 0, panelWas = panelAt;
        views.clear();
        glance = null;
        clockCard = null;
        cityCard = null;
        workspace.removeAllViews();
        focus = null;
        if (!prefs.focusPage() && !Focus.on(this).isEmpty()) Focus.stop(this); // without its page a mode could not be turned off
        if (prefs.focusPage() && !googleFeedReady()) {
            focus = new FocusPage(this);
            workspace.addView(focus);
        }
        workspace.focus = focus;
        hotseat.removeAllViews();
        home.removeAllViews();

        // Horizon's own page left of Home, unless the Google app shares Discover (it gives it only to system
        // launchers since Dec 2026); GoogleFeed keeps trying, and onFeedAvailable swaps the page for the real feed
        if (prefs.feed() && !googleFeedReady()) {
            boolean fresh = feed == null;
            if (fresh) { feed = new FeedView(this); feed.setInsets(insetTop, insetBottom); }
            detach(feed);
            workspace.addView(feed);
            workspace.feed = feed;
            feed.setLook(pal, darkText, prefs.units());
            if (fresh) warmFeedSoon();
        } else {
            workspace.feed = null;
            if (feed != null) feed.destroy();
            feed = null;
        }
        detach(homeScroll);
        workspace.addView(homeScroll);
        extraHomes.clear();
        extraWraps.clear();
        store.compact();
        for (int s = 1; s <= pagesWanted(); s++) addHomePage();
        panels.clear();
        int pages = prefs.panelPages();
        for (Item i : store.items) if (i.container == Item.PANEL) pages = Math.max(pages, i.screen);
        for (int p = 0; p < pages; p++) {
            WidgetPanel wp = new WidgetPanel(this, p);
            wp.setInsets(insetTop, insetBottom);
            panels.add(wp);
            workspace.addView(wp);
        }

        home.setGrid(cols, 10);
        home.aspect = cols >= 6 ? 1.22f : 1.14f;
        hotseat.setGrid(prefs.dockCount(), 1);
        boolean own = wallpaper.load(prefs.parallax());
        wallpaper.setStrength(prefs.sp.getInt("parallaxAmt", 35) / 100f);
        wallpaper.setDim(prefs.dim());
        Glass.wallDim = prefs.dim() / 100f;
        root.setBackgroundColor(own ? 0 : U.alpha(0xff000000, prefs.dim() / 100f));
        for (Item i : new ArrayList<>(store.items)) {
            if (i.container == Item.DESKTOP) addItemView(homeAt(i.screen), i);
            else if (i.container == Item.HOTSEAT) addItemView(hotseat, i);
        }
        // Home first; widget pages (live widgets are the slowest thing to build) right after the first frame
        final List<WidgetPanel> later = new ArrayList<>(panels);
        root.post(() -> {
            for (WidgetPanel p : later) if (panels.contains(p)) p.rebuild();
            if (panelY > 0 && panelWas < later.size()) { // the page you were on stays where it was scrolled to
                WidgetPanel p = later.get(panelWas);
                p.post(() -> p.scrollTo(0, panelY));
            }
        });
        searchBar.setVisibility(prefs.searchBar() && edit == null ? View.VISIBLE : View.GONE);
        styleSearchBar();
        indicator.setColor(darkText ? 0xff1b1d22 : 0xffffffff);
        indicator.set(workspace.getChildCount(), workspace.feed != null);
        applyPadding();
        int target = onFocus && focus != null ? 0 : onFeed && workspace.feed != null ? workspace.feedPage()
                : panelAt >= 0 ? firstPanelIndex() + Math.min(panelAt, panels.size() - 1) : homeIndex() + Math.min(homeAt, extraHomes.size());
        workspace.setCurrentImmediate(target);
        refreshBadges();
        liveChanged(false);
        root.post(this::updateWallpaper);
    }

    private void addItemView(CellLayout cl, Item i) {
        View v = createView(i);
        if (v == null) return;
        cl.addView(v, new CellLayout.LP(i.x, i.y, i.spanX, i.spanY));
        views.put(i.id, v);
    }

    private void updateCards() {
        if (glance != null) glance.update();
        if (clockCard != null) clockCard.update();
        if (cityCard != null) cityCard.update();
    }

    private View glanceView(Item i) {
        GlanceView v = new GlanceView(this, i);
        if (v.clock) clockCard = v; else if (v.city) cityCard = v; else glance = v;
        handler.post(() -> refreshWeather(false));
        return v;
    }

    View createView(Item i) {
        View v;
        boolean dock = i.container == Item.HOTSEAT;
        switch (i.type) {
            case Item.APP:
            case Item.SHORTCUT:
            case Item.FOLDER: {
                if (i.type == Item.APP && apps.get(i.key()) == null) return null;
                if (dock) {
                    IconView iv = new IconView(this, dockPx);
                    iv.showLabel = false;
                    iv.bind(i, iconFor(i), labelFor(i));
                    v = iv;
                } else {
                    TileView t = new TileView(this);
                    t.showLabel = prefs.tileLabels();
                    t.setWall(darkText);
                    Bitmap ic = iconFor(i);
                    t.bind(i, ic, labelFor(i), pal, tileColor(i, ic));
                    if (i.type == Item.FOLDER) t.setMinis(minis(i));
                    v = t;
                }
                v.setOnClickListener(this::onItemClick);
                break;
            }
            case Item.WIDGET:
                v = widgetView(i);
                break;
            case Item.STACK:
                v = stackView(i);
                break;
            case Item.GLANCE:
                v = glanceView(i);
                break;
            case Item.MEDIA:
                v = new NowPlayingCard(this);
                break;
            case Item.SUGGEST:
                v = new SuggestCard(this, i);
                break;
            case Item.CARD:
                v = new InfoCard(this, i.provider, false);
                break;
            default:
                return null;
        }
        v.setTag(i);
        v.setOnLongClickListener(this::onItemLongClick);
        return v;
    }

    private Context widgetCtx;

    /** Widgets draw with the phone's own text and display size (not Horizon's extra scaling), like on One UI. */
    private Context widgetContext() {
        if (widgetCtx == null) {
            android.content.res.Configuration sys = new android.content.res.Configuration(getApplicationContext().getResources().getConfiguration());
            widgetCtx = new android.view.ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault);
            ((android.view.ContextThemeWrapper) widgetCtx).applyOverrideConfiguration(sys);
        }
        return widgetCtx;
    }

    /** After a restore: a widget removed since the backup has lost its id, so it gets a new one (its own settings start over). */
    private void rebindWidgets() {
        UserManager um = getSystemService(UserManager.class);
        boolean changed = false;
        for (Item i : store.items) {
            if (i.type != Item.WIDGET || i.provider == null || i.provider.isEmpty()) continue;
            if (i.widgetId >= 0 && awm.getAppWidgetInfo(i.widgetId) != null) continue;
            android.content.ComponentName cn = android.content.ComponentName.unflattenFromString(i.provider);
            UserHandle u = um == null ? null : um.getUserForSerialNumber(i.user);
            if (cn == null) continue;
            int id = host.allocateAppWidgetId();
            boolean ok = false;
            try { ok = awm.bindAppWidgetIdIfAllowed(id, u != null ? u : android.os.Process.myUserHandle(), cn, null); } catch (Exception ignored) { }
            if (ok) { i.widgetId = id; changed = true; } else host.deleteAppWidgetId(id);
        }
        if (changed) store.save();
    }

    private View widgetView(Item i) {
        WidgetFrame f = new WidgetFrame(this, i);
        AppWidgetProviderInfo info = i.widgetId >= 0 ? awm.getAppWidgetInfo(i.widgetId) : null;
        if (info == null) f.setPlaceholder("This widget isn't available. Long-press to remove it.", pal);
        else {
            AppWidgetHostView hv = host.createView(this, i.widgetId, info);
            f.setWidget(hv, info);
        }
        return f;
    }

    /** Several widgets on one card; swipe sideways to switch. */
    private View stackView(Item s) {
        List<View> kids = new ArrayList<>();
        for (Item c : store.children(s.id)) {
            View w;
            if (c.type == Item.GLANCE) {
                w = glanceView(c);
            } else if (c.type == Item.MEDIA) {
                w = new NowPlayingCard(this);
            } else if (c.type == Item.CARD) {
                w = new InfoCard(this, c.provider, false);
            } else w = widgetView(c);
            w.setTag(c);
            kids.add(w);
        }
        return new StackView(this, s, kids);
    }

    boolean touchInStack(float rx, float ry) {
        CellLayout g = curHome() != null ? curHome() : onPanelPage() ? currentPanel().grid : null;
        if (g == null || edit != null) return false; // while Home is edited a swipe turns the page
        int[] o = new int[2];
        for (int k = 0; k < g.getChildCount(); k++) {
            View v = g.getChildAt(k);
            if (!(v instanceof StackView) || ((StackView) v).count() < 2) continue;
            v.getLocationOnScreen(o);
            if (rx >= o[0] && ry >= o[1] && rx < o[0] + v.getWidth() && ry < o[1] + v.getHeight()) return true;
        }
        return false;
    }

    /** While dragging a widget, flips between widget pages; returns true if the page changed. */
    boolean dragFlip(Item it, int dir) {
        if (it.container != Item.PANEL && isHomePage(workspace.current) && workspace.settled()) {
            int to = workspace.current + dir;
            if (to < homeIndex()) return false;
            if (to > lastHomeIndex()) {
                // past the last page: make a new one (dropped there, it stays; left empty, it goes away)
                boolean hasItems = false;
                CellLayout last = homeAt(extraHomes.size());
                for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == last.screen && i != it) { hasItems = true; break; }
                if (!hasItems) return false;
                addHomePage();
                to = lastHomeIndex();
            }
            workspace.snapTo(to);
            return true;
        }
        if (it.container != Item.PANEL || !onPanelPage()) return false;
        int first = firstPanelIndex(), last = first + panels.size() - 1, to = workspace.current + dir;
        if (to < first || to > last) return false;
        workspace.snapTo(to);
        return true;
    }

    /** Moves a widget card to another widget page, into the first free spot. */
    private void moveToPage(Item it, int page) {
        it.screen = page + 1;
        int[] at = store.findFree(Item.PANEL, it.screen, 4, 400, it.spanX, it.spanY, it);
        it.x = at != null ? at[0] : 0;
        it.y = at != null ? at[1] : 0;
        store.save();
        reloadLayouts();
        workspace.snapTo(firstPanelIndex() + page);
    }

    private String pageName(int page) {
        String n = prefs.sp.getString("panelName" + page, "");
        return n.trim().isEmpty() ? (page == 0 ? "Widgets" : "Widgets " + (page + 1)) : n;
    }

    /** Stack actions, shown with the resize handles after a long-press on a widget or stack. */
    void showStackMenu(View v) {
        Item i = (Item) v.getTag();
        if (i == null || prefs.locked()) return;
        List<Object[]> rows = new ArrayList<>();
        // Horizon's own cards: their settings live in Horizon Settings
        if (i.type == Item.GLANCE || i.type == Item.MEDIA) {
            String section = i.type == Item.GLANCE ? "Weather and clock" : "Now Playing card";
            rows.add(new Object[]{Glyph.SETTINGS, "Edit widget", (Runnable) () -> { root.closeResize(); startSafely(new Intent(this, SettingsActivity.class).putExtra("section", section)); }});
            rows.add(new Object[]{Glyph.WIDGETS, "Stack a widget here", (Runnable) () -> { root.closeResize(); openWidgets(null, i.container, i.id); }});
        }
        Item ed0 = i.type == Item.WIDGET ? i : v instanceof StackView ? ((StackView) v).current() : null;
        final LiveCard going = v instanceof StackView ? ((StackView) v).liveFront() : null;
        if (going != null) {
            final Live.Info now = going.info;
            rows.add(new Object[]{Glyph.NEXT, "Open " + liveName(now.pkg), (Runnable) () -> { root.closeResize(); going.open(); }});
            rows.add(new Object[]{Glyph.HIDE, "No live cards from " + liveName(now.pkg), (Runnable) () -> {
                root.closeResize();
                Set<String> off = Live.off(prefs.sp);
                off.add(now.pkg);
                prefs.sp.edit().putStringSet("liveOff", off).apply();
                Live.close(now.key);
                U.toast(this, "Turn it back on in Settings, Notifications");
            }});
        }
        if (v instanceof SuggestCard && ((SuggestCard) v).held() != null) {
            final Item h = ((SuggestCard) v).held();
            rows.add(new Object[]{Glyph.HIDE, "Never suggest " + h.title, (Runnable) () -> {
                root.closeResize();
                Set<String> off = new java.util.HashSet<>(prefs.sp.getStringSet("suggestOff", new java.util.HashSet<>()));
                off.add(h.key());
                prefs.sp.edit().putStringSet("suggestOff", off).apply();
                updateSuggested(true);
            }});
        }
        if (ed0 != null && (ed0.type == Item.GLANCE || ed0.type == Item.MEDIA)) {
            // a Horizon card at the front of a stack: edit opens its settings
            String section = ed0.type == Item.GLANCE ? "Weather and clock" : "Now Playing card";
            rows.add(new Object[]{Glyph.SETTINGS, "Edit widget", (Runnable) () -> { root.closeResize(); startSafely(new Intent(this, SettingsActivity.class).putExtra("section", section)); }});
        }
        if (GlanceView.isClock(i) || ed0 != null && GlanceView.isClock(ed0)) {
            rows.add(new Object[]{Glyph.WIDGETS, "Clock design", (Runnable) () -> { root.closeResize(); startSafely(new Intent(this, SettingsActivity.class).putExtra("section", "pick:clockCard")); }});
            rows.add(new Object[]{Glyph.SUN, "Clock colors", (Runnable) () -> { root.closeResize(); startSafely(new Intent(this, SettingsActivity.class).putExtra("section", "Clock colors")); }});
        }
        Item front = ed0 != null ? ed0 : i;
        if (front.type == Item.MEDIA || front.type == Item.GLANCE && !GlanceView.isClock(front)) {
            String colors = front.type == Item.MEDIA ? "Now Playing colors" : "Weather colors";
            rows.add(new Object[]{Glyph.SUN, colors, (Runnable) () -> { root.closeResize(); startSafely(new Intent(this, SettingsActivity.class).putExtra("section", colors)); }});
        }
        final Item ed = ed0 != null && ed0.type == Item.WIDGET ? ed0 : null;
        if (ed != null && canEditWidget(ed)) rows.add(new Object[]{Glyph.SETTINGS, "Edit widget", (Runnable) () -> { root.closeResize(); editWidget(ed); }});
        if (front.type == Item.CARD && "due".equals(front.provider)) rows.add(new Object[]{Glyph.PLUS, "Add a deadline", (Runnable) () -> { root.closeResize(); addDue(); }});
        if (i.type == Item.WIDGET || i.type == Item.CARD) {
            rows.add(new Object[]{Glyph.WIDGETS, "Stack a widget here", (Runnable) () -> { root.closeResize(); openWidgets(null, i.container, i.id); }});
        } else if (v instanceof StackView) {
            StackView sv = (StackView) v;
            Item c = sv.current();
            rows.add(new Object[]{Glyph.PLUS, "Add a widget to this stack", (Runnable) () -> { root.closeResize(); openWidgets(null, i.container, i.id); }});
            if (c != null) {
                rows.add(new Object[]{Glyph.UP, "Take this widget out", (Runnable) () -> { root.closeResize(); unstack(i, c, false); }});
            }
            final boolean smart = sv.smart();
            rows.add(new Object[]{Glyph.TIMER, "Change by itself", (Runnable) () -> {
                root.closeResize();
                if (smart) prefs.sp.edit().putBoolean("stackStill" + i.id, true).apply(); else prefs.sp.edit().remove("stackStill" + i.id).apply();
                liveChanged(true);
                U.toast(this, smart ? "This stack only changes when you swipe it" : "This stack shows what fits the moment");
            }, smart});
        }
        if (i.container == Item.PANEL && panels.size() > 1) {
            for (int p = 0; p < panels.size(); p++) {
                if (p + 1 == i.screen) continue;
                final int to = p;
                rows.add(new Object[]{Glyph.NEXT, "Move to " + pageName(p), (Runnable) () -> { root.closeResize(); moveToPage(i, to); }});
            }
        }
        // every card can go, also widgets of other apps (they had no entry at all)
        boolean stack = v instanceof StackView;
        rows.add(new Object[]{Glyph.REMOVE, going != null ? "Put away for now" : "Remove widget", (Runnable) () -> removeCard(v, i), false, pal.danger});
        if (stack) rows.add(new Object[]{Glyph.TRASH, "Remove whole stack", (Runnable) () -> { root.closeResize(); removeItem(i); }, false, pal.danger});
        Rect r = U.rectIn(v, root);
        Popup menu = new Popup(this, rows.toArray(new Object[0][]));
        int[][] sizes = widgetSizes(v, i);
        if (sizes != null) menu.widgetSizes(i, sizes);
        root.showCardMenu(menu, r);
    }

    /** Takes a card away; of a stack, the widget that is in front. */
    void removeCard(View v, Item i) {
        root.closeResize();
        LiveCard going = v instanceof StackView ? ((StackView) v).liveFront() : null;
        if (going != null) { Live.close(going.info.key); return; } // no widget of yours: only this one goes
        Item front = v instanceof StackView ? ((StackView) v).current() : null;
        if (front == null) { removeItem(i); return; }
        History.Snap was = edit == null ? history.take() : null;
        unstack(i, front, true);
        offerUndo("Widget removed", was);
    }

    /** Small (half the width), medium (the full width) and large, for a widget or stack on Home; the ones an app's widget can't take are null. */
    private int[][] widgetSizes(View v, Item i) {
        if (i.container != Item.DESKTOP && i.container != Item.PANEL || i.type == Item.SUGGEST) return null;
        int cols = i.container == Item.PANEL ? 4 : this.cols;
        boolean right = i.x > 0 && i.x + i.spanX == cols && i.spanX < cols;
        int half = right ? cols / 2 : (cols + 1) / 2;
        int[][] s = {{half, 2}, {cols, 2}, {cols, 4}};
        Item front = v instanceof StackView ? ((StackView) v).current() : i;
        if (front != null && front.type == Item.GLANCE) s[2] = null; // little to say at that size
        if (v instanceof WidgetFrame && ((WidgetFrame) v).info != null) {
            AppWidgetProviderInfo info = ((WidgetFrame) v).info;
            CellLayout cl = layoutOf(i);
            if (cl == null || cl.cellW <= 0 || cl.cellH <= 0) return null;
            int n = 0;
            for (int k = 0; k < s.length; k++) {
                boolean ok = s[k][0] * cl.cellW >= info.minResizeWidth && s[k][1] * cl.cellH >= info.minResizeHeight;
                if (ok) n++; else s[k] = null;
            }
            if (n < 2) return null;
        }
        return s;
    }

    private boolean canEditWidget(Item w) {
        AppWidgetProviderInfo info = w.widgetId >= 0 ? awm.getAppWidgetInfo(w.widgetId) : null;
        return info != null && info.configure != null && Build.VERSION.SDK_INT >= 28;
    }

    /** Re-opens the widget's own settings screen (calendar, list, style...). */
    private void editWidget(Item w) {
        try {
            host.startAppWidgetConfigureActivityForResult(this, w.widgetId, 0, REQ_EDIT, configureOptions());
        } catch (Exception e) {
            U.toast(this, "This widget has no settings to change");
        }
    }

    private static final int REQ_EDIT = 77;

    /** Since Android 14 a launcher has to say that a widget's own settings screen may open. */
    private static Bundle configureOptions() {
        if (Build.VERSION.SDK_INT < 34) return null;
        return android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
    }

    /** Widgets, stacks and Horizon's own cards can all be dropped onto each other to make a stack. */
    private static boolean stackable(Item i) {
        return i.type == Item.WIDGET || i.type == Item.STACK || i.type == Item.GLANCE || i.type == Item.MEDIA || i.type == Item.CARD;
    }

    /** Put a widget (or every widget of a dragged stack) into a target widget or stack. */
    private void stackInto(Item target, Item it) {
        Item s = target;
        if (target.type != Item.STACK) {
            s = new Item();
            s.type = Item.STACK;
            s.container = target.container;
            s.screen = target.screen;
            s.x = target.x; s.y = target.y; s.spanX = target.spanX; s.spanY = target.spanY;
            store.add(s);
            target.container = s.id;
            target.x = 0; target.y = 0;
        }
        int n = store.children(s.id).size();
        List<Item> moving = new ArrayList<>();
        if (it.type == Item.STACK) { moving.addAll(store.children(it.id)); store.items.remove(it); }
        else moving.add(it);
        for (Item m : moving) { m.container = s.id; m.x = n++; m.y = 0; }
        store.save();
    }

    /** Takes a widget out of a stack (or deletes it); a stack left with one widget becomes that widget. */
    private void unstack(Item s, Item c, boolean delete) {
        if (delete) deleteItem(c);
        else {
            c.container = s.container;
            c.screen = s.screen;
            c.spanX = s.spanX;
            c.spanY = s.spanY;
            if (s.container == Item.DESKTOP) setSpot(c, findSpot(c, s.screen)); // Home doesn't scroll: a visible gap or another page
            else {
                CellLayout g = layoutOf(s);
                int cols = g != null ? g.cols : cols();
                int[] at = store.findFree(s.container, s.screen, cols, 400, c.spanX, c.spanY, c);
                c.x = at != null ? at[0] : 0;
                c.y = at != null ? at[1] : 0;
            }
        }
        List<Item> left = store.children(s.id);
        for (int k = 0; k < left.size(); k++) left.get(k).x = k;
        if (left.size() <= 1) {
            store.items.remove(s);
            for (Item r : left) {
                r.container = s.container; r.screen = s.screen;
                r.x = s.x; r.y = s.y; r.spanX = s.spanX; r.spanY = s.spanY;
            }
        }
        store.save();
        reloadLayouts();
        if (!delete && c.container == Item.DESKTOP) workspace.snapTo(homeIndex() + c.screen); // it may have found room on another page only
    }

    private int cols() { return cols; }

    private void reloadLayouts() {
        bind(); // makes new widget pages and builds them (rebuilding the old ones first made every widget twice)
    }

    /** A card on the Widgets page: an app widget or the Now Playing card, clipped to the look's corners. */
    View createPanelView(Item i) {
        View v;
        if (i.type == Item.MEDIA) v = new NowPlayingCard(this);
        else if (i.type == Item.CARD) v = new InfoCard(this, i.provider, false);
        else if (i.type == Item.WIDGET) {
            v = widgetView(i);
        } else if (i.type == Item.STACK) {
            v = stackView(i);
        } else return null;
        v.setTag(i);
        v.setOnLongClickListener(this::onItemLongClick);
        views.put(i.id, v);
        return v;
    }

    Bitmap iconFor(Item i) {
        if (i.type == Item.APP) {
            Apps.App a = apps.get(i.key());
            return a != null ? apps.icon(a) : Apps.render(this, getPackageManager().getDefaultActivityIcon(), iconPx, false);
        }
        if (i.type == Item.SHORTCUT) return shortcutBitmap(i);
        if (i.type == Item.FOLDER) return folderBitmap(i);
        return null;
    }

    String labelFor(Item i) {
        if (i.type == Item.APP) { Apps.App a = apps.get(i.key()); return a != null ? a.label : i.title; }
        return i.title;
    }

    private Bitmap shortcutBitmap(Item i) {
        Bitmap b = shortcutIcons.get(i.id);
        if (b != null) return b;
        ShortcutInfo si = apps.pinned(i.pkg, i.shortcutId, apps.user(i.user));
        if (si != null) b = apps.shortcutIcon(si);
        else { Apps.App a = apps.first(i.pkg); b = a != null ? apps.icon(a) : Apps.render(this, getPackageManager().getDefaultActivityIcon(), iconPx, false); }
        shortcutIcons.put(i.id, b);
        return b;
    }

    private List<Bitmap> minis(Item f) {
        List<Bitmap> out = new ArrayList<>();
        for (Item k : shownKids(f)) { Bitmap b = iconFor(k); if (b != null) out.add(b); }
        return out;
    }

    /** Dock folder icon: a soft circle with up to four app icons. */
    private final java.util.Map<String, Bitmap> folderIcons = new java.util.HashMap<>();

    private Bitmap folderBitmap(Item f) {
        StringBuilder key = new StringBuilder().append(f.id).append(':').append(iconPx).append(darkText).append(Sq.glassy).append(Apps.shape);
        for (Item k : shownKids(f)) key.append(',').append(k.key()).append(k.shortcutId);
        Bitmap hit = folderIcons.get(key.toString());
        if (hit != null) return hit;
        Bitmap made = drawFolderBitmap(f);
        folderIcons.put(key.toString(), made);
        return made;
    }

    private Bitmap drawFolderBitmap(Item f) {
        int s = Math.max(iconPx, dockPx);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColor(darkText ? 0x66ffffff : 0x40ffffff); // frosted folder, iOS style
        boolean round = "circle".equals(Apps.shape);
        android.graphics.Path plate = new android.graphics.Path();
        if (round) plate.addCircle(s / 2f, s / 2f, s / 2f, android.graphics.Path.Direction.CW);
        else Sq.path(plate, new RectF(0, 0, s, s), s * Apps.ICON_R);
        c.drawPath(plate, p);
        if (Sq.glassy) {
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setShader(new android.graphics.LinearGradient(0, 0, 0, s * 0.6f, 0x33ffffff, 0x00ffffff, android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(plate, g);
            g.setShader(new android.graphics.LinearGradient(0, 0, 0, s, 0x80ffffff, 0x1affffff, android.graphics.Shader.TileMode.CLAMP));
            g.setStyle(Paint.Style.STROKE);
            g.setStrokeWidth(U.dp(1));
            g.setStrokeWidth(U.dp(2)); // half of it falls outside and is cut
            c.save();
            c.clipPath(plate);
            c.drawPath(plate, g);
            c.restore();
        }
        p.setColor(0xffffffff); // full opacity for the app icons themselves
        List<Item> kids = shownKids(f);
        // 2 x 2 inside a circle, 3 x 3 inside a rounded square: the same preview as on Home
        int per = round ? 2 : 3;
        float gap = s * 0.06f, mini = round ? s * 0.32f : (s - s * 0.26f - gap * 2) / 3f;
        float x0 = (s - mini * per - gap * (per - 1)) / 2f, y0 = x0;
        for (int k = 0; k < Math.min(per * per, kids.size()); k++) {
            Item kid = kids.get(k);
            Bitmap ib = kid.type == Item.FOLDER ? null : iconFor(kid);
            if (ib == null) continue;
            float x = x0 + (k % per) * (mini + gap), y = y0 + (k / per) * (mini + gap);
            c.drawBitmap(ib, null, new RectF(x, y, x + mini, y + mini), p);
        }
        return b;
    }

    /** Tile background: the look's tile color, or the app's own color in the Tiles look. */
    private int tileColor(Item i, Bitmap icon) {
        if (!pal.colorTiles) return pal.tile;
        if (i.type == Item.FOLDER || icon == null) return pal.tile;
        String k = i.key() + i.shortcutId;
        Integer c = tileColors.get(k);
        if (c == null) { c = dominant(icon, k); tileColors.put(k, c); }
        String op = prefs.tileOpacity();
        return "auto".equals(op) ? c : U.alpha(c, Integer.parseInt(op) / 100f);
    }

    /** Windows Phone accent colors, used when an icon has no single dominant hue. */
    private static final int[] METRO = {0xff0078d7, 0xffe81123, 0xff00a300, 0xffff8c00, 0xff9a0089,
            0xff00aba9, 0xffe3008c, 0xff7a7574, 0xff1e7145, 0xff603cba, 0xffda532c, 0xff2d89ef};

    /** The icon's main hue as a deep tile color; multicolor icons get a stable accent from METRO. */
    private static int dominant(Bitmap b, String key) {
        Bitmap s = Bitmap.createScaledBitmap(b, 16, 16, true);
        float[] hsv = new float[3], bucket = new float[12], sat = new float[12], val = new float[12];
        float total = 0;
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) {
            int c = s.getPixel(x, y);
            if (Color.alpha(c) < 200) continue;
            Color.colorToHSV(c, hsv);
            if (hsv[1] < 0.3f || hsv[2] < 0.2f) continue;
            int k = Math.min(11, (int) (hsv[0] / 30f));
            float w = hsv[1] * hsv[2];
            bucket[k] += w; sat[k] += hsv[1] * w; val[k] += hsv[2] * w;
            total += w;
        }
        int top = 0;
        for (int k = 1; k < 12; k++) if (bucket[k] > bucket[top]) top = k;
        if (total <= 0 || bucket[top] / total < 0.5f) return METRO[Math.abs(key.hashCode()) % METRO.length];
        float[] pick = {top * 30f + 15f, U.clamp(sat[top] / bucket[top], 0.55f, 0.9f), U.clamp(val[top] / bucket[top], 0.4f, 0.6f)};
        return Color.HSVToColor(pick);
    }

    void refreshFolderIcon(Item f) {
        View v = views.get(f.id);
        if (v instanceof TileView) {
            TileView t = (TileView) v;
            t.bind(f, null, f.title, pal, tileColor(f, null));
            t.setMinis(minis(f));
        } else if (v instanceof IconView) {
            ((IconView) v).bind(f, folderBitmap(f), f.title);
        }
        refreshBadges();
    }

    int badgeFor(Item i) {
        if (i.type == Item.FOLDER) {
            int n = 0;
            for (Item k : store.children(i.id)) n += badgeFor(k);
            return n;
        }
        return i.type == Item.APP || i.type == Item.SHORTCUT ? Badges.get(i.pkg, i.user) : 0;
    }

    /** A focus mode started, ended or was changed. */
    void focusChanged() {
        if (focus != null) focus.update(true);
        for (Item f : new ArrayList<>(store.items)) { // a folder's little preview follows
            if (f.type != Item.FOLDER) continue;
            int n = shownKids(f).size();
            Integer was = kidsShown.put(f.id, n);
            if (was == null || was != n) refreshFolderIcon(f);
        }
        refreshBadges();
        showNext();
    }

    private final java.util.Map<Long, Integer> kidsShown = new java.util.HashMap<>();

    /** Off Home while the focus mode that is on lasts; a folder goes when everything in it does. */
    boolean gone(Item i) {
        if (i.type == Item.APP) return Focus.gone(apps.get(i.key()));
        if (i.type == Item.SHORTCUT) return Focus.gone(apps.first(i.pkg));
        if (i.type != Item.FOLDER) return false;
        List<Item> kids = store.children(i.id);
        for (Item k : kids) if (!gone(k)) return false;
        return !kids.isEmpty();
    }

    private List<Item> shownKids(Item f) {
        List<Item> all = store.children(f.id), out = new ArrayList<>();
        for (Item k : all) if (!gone(k)) out.add(k);
        return out.isEmpty() ? all : out;
    }

    private final Set<View> away = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private boolean awayShown;

    /** Icons that are put away keep their place; while something is dragged they show faintly, so the place isn't a riddle. */
    void showAway(boolean on) {
        if (awayShown == on) return;
        awayShown = on;
        for (View v : away) { v.setAlpha(on ? 0.3f : 1f); v.setVisibility(on ? View.VISIBLE : View.INVISIBLE); }
        if (!on) putAway();
    }

    private void putAway() {
        if (awayShown) return;
        for (View v : views.values()) {
            boolean g = gone((Item) v.getTag());
            if (g && away.add(v)) v.setVisibility(View.INVISIBLE);
            else if (!g && away.remove(v)) {
                v.setVisibility(View.VISIBLE);
                v.setAlpha(0f);
                v.animate().alpha(1f).setDuration(260).start();
            }
        }
    }

    /** The line "Next, I will ..." rests where the page dots are, until it is done or the day is over. */
    void showNext() { if (indicator != null) { indicator.setNote(Next.get(prefs.sp)); updateChip(); } }

    void setNext(String s) { Next.set(prefs.sp, s); showNext(); }

    void editNext() { Ask.line(this, pal.dark, "Next, I will", "Finish the review", Next.get(prefs.sp), this::setNext); }

    void refreshBadges() {
        String mode = prefs.badges();
        for (View v : views.values()) {
            if (v instanceof IconView) ((IconView) v).setBadge(badgeFor((Item) v.getTag()), mode);
        }
        putAway();
        refreshLive();
        if (edit != null) edit.dress(); // also what was just made
        if (allApps != null) allApps.refreshBadges();
    }

    /** Live tiles: counts, latest notification line, and today's date with the next event on calendar tiles. */
    void refreshLive() {
        String mode = prefs.badges();
        boolean pv = prefs.previews();
        String cal = null, day = null, week = null;
        for (View v : views.values()) {
            if (!(v instanceof TileView)) continue;
            TileView t = (TileView) v;
            Item i = (Item) v.getTag();
            String text = pv && i.type != Item.FOLDER ? Badges.preview(i.pkg, i.user) : null;
            t.setLive(badgeFor(i), mode, text);
            if (i.type == Item.APP && CALENDARS.contains(i.pkg)) {
                if (day == null) {
                    boolean ask = calendarOff();
                    Date now = new Date();
                    day = String.valueOf(DateFormat.format("d", now));
                    week = String.valueOf(DateFormat.format("EEEE", now));
                    cal = ask ? "Tap to show your events" : null;
                }
                if (cal == null && !t.small()) cal = (String) GlanceView.next(this)[0]; // a small tile has no room for it: no need to look it up
                t.setCalendar(day, week, cal);
            }
        }
    }

    // ====================================================================== clicks

    private boolean calAsked;

    private boolean calendarOff() { return checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED; }

    void onItemClick(View v) {
        Item i = (Item) v.getTag();
        if (i == null) return;
        if (edit != null) { edit.toggle(v); return; }
        switch (i.type) {
            case Item.APP:
                if (v instanceof TileView && !((TileView) v).small() && CALENDARS.contains(i.pkg) && calendarOff() && !calAsked) {
                    calAsked = true; // once; after that the tile opens the calendar either way
                    requestPermissions(new String[]{android.Manifest.permission.READ_CALENDAR}, REQ_CAL);
                    break;
                }
                launchApp(apps.get(i.key()), v);
                break;
            case Item.SHORTCUT: startPinnedShortcut(i, v); break;
            case Item.FOLDER: {
                // medium and large folders open the tapped app straight away, like iOS large folders
                int k = v instanceof TileView ? ((TileView) v).miniAt() : -1;
                List<Item> kids = k >= 0 ? shownKids(i) : null;
                if (kids != null && k < kids.size()) {
                    Item c = kids.get(k);
                    if (c.type == Item.APP) { launchApp(apps.get(c.key()), v); break; }
                    if (c.type == Item.SHORTCUT) { startPinnedShortcut(c, v); break; }
                }
                if (i.container == Item.DESKTOP && i.screen == 0 && "inline".equals(prefs.folderStyle())) toggleInlineFolder(i); else openFolder(i);
                break;
            }
        }
    }

    private Bundle launchOptions(View v) {
        return ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.getWidth(), v.getHeight()).toBundle(); // the app grows out of its icon
    }

    private Rect screenRect(View v) {
        int[] p = new int[2];
        v.getLocationOnScreen(p);
        return new Rect(p[0], p[1], p[0] + v.getWidth(), p[1] + v.getHeight());
    }

    void launchApp(Apps.App a, View v) {
        if (a != null && Pause.due(this, prefs.sp, a.key)) showSheet(pauseSheet(a, v)); else launchNow(a, v);
    }

    /** "Open YouTube?": a few seconds, how often today, an easy way out. */
    private View pauseSheet(Apps.App a, View from) {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x99000000);
        scrim.setClickable(true);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        Sq bg = U.round(pal.solid, U.R_SHEET + 2).floating(pal.fg);
        if (pal.rim != 0) bg.setStroke(U.dp(1), pal.rim);
        card.setBackground(bg);
        card.setPadding(U.dp(20), U.dp(26), U.dp(20), U.dp(18));
        card.setClickable(true);
        ImageView icon = new ImageView(this);
        icon.setImageBitmap(apps.icon(a));
        card.addView(icon, new LinearLayout.LayoutParams(U.dp(68), U.dp(68)));
        TextView t = U.text(this, 21, pal.fg, U.MEDIUM), s = U.text(this, 15, pal.fg2, U.REGULAR);
        t.setText("Open " + a.label + "?");
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, U.dp(16), 0, 0);
        int n = Usage.today(this, a.key);
        s.setText(n == 0 ? "First time today" : n == 1 ? "Opened once today" : "Opened " + n + " times today");
        s.setGravity(Gravity.CENTER);
        s.setPadding(0, U.dp(6), 0, U.dp(20));
        card.addView(t);
        card.addView(s);
        int secs = Pause.seconds(prefs.sp);
        TextView no = Ask.button(this, "Not now", pal.dark ? 0xff0a84ff : 0xff007aff, 0xffffffff, () -> { Pause.answered(prefs.sp, a.key, false); closeSheet(); });
        TextView yes = Ask.button(this, "Open in " + secs, U.alpha(pal.fg, 0.1f), pal.fg, () -> {
            Pause.answered(prefs.sp, a.key, true);
            closeSheet(false);
            launchNow(a, from.isAttachedToWindow() ? from : root);
        });
        yes.setEnabled(false);
        yes.setAlpha(0.5f);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(52)), yl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(52));
        yl.topMargin = U.dp(10);
        card.addView(no, nl);
        card.addView(yes, yl);
        if (Pause.useless(prefs.sp, a.key)) { // you always go in: the wait only costs you time
            TextView stop = Ask.button(this, "Stop asking for " + a.label, 0, pal.fg2, () -> { Pause.set(prefs.sp, a.key, false); closeSheet(false); launchNow(a, from.isAttachedToWindow() ? from : root); });
            stop.setTextSize(14);
            card.addView(stop, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(44)));
        }
        long end = android.os.SystemClock.uptimeMillis() + secs * 1000L;
        yes.post(new Runnable() {
            @Override public void run() {
                if (!yes.isAttachedToWindow()) return;
                long left = end - android.os.SystemClock.uptimeMillis();
                yes.setText(left > 0 ? "Open in " + (left + 999) / 1000 : "Open");
                if (left > 0) yes.postDelayed(this, 100 + (left - 1) % 1000 / 2); else { yes.setEnabled(true); yes.animate().alpha(1f).setDuration(200).start(); }
            }
        });
        scrim.setOnClickListener(v -> { Pause.answered(prefs.sp, a.key, false); closeSheet(); });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(U.dp(10), 0, U.dp(10), insetBottom + U.dp(10));
        scrim.addView(card, lp);
        return scrim;
    }

    void launchNow(Apps.App a, View v) {
        if (a == null) { U.toast(this, "That app isn't installed anymore"); return; }
        try {
            la.startMainActivity(a.cn, a.user, screenRect(v), launchOptions(v));
            Usage.count(this, a.key);
            if (allApps.progress() > 0f) handler.postDelayed(() -> allApps.closeNow(), 400);
            if (folder != null) handler.postDelayed(this::closeFolder, 300);
        } catch (Exception e) {
            U.toast(this, "Couldn't open " + a.label);
        }
    }

    void startShortcut(ShortcutInfo si, View v) {
        try { la.startShortcut(si, screenRect(v), launchOptions(v)); }
        catch (Exception e) { U.toast(this, "Couldn't open that shortcut"); }
    }

    private void startPinnedShortcut(Item i, View v) {
        try { la.startShortcut(i.pkg, i.shortcutId, screenRect(v), launchOptions(v), apps.user(i.user)); }
        catch (Exception e) { U.toast(this, "That shortcut isn't available. Long-press to remove it."); }
    }

    /** Two apps that can do it (Samsung's and Google's clock) used to bring up a chooser: the usual one, or the phone's own. */
    Intent direct(Intent i) {
        android.content.pm.PackageManager pm = getPackageManager();
        android.content.pm.ResolveInfo usual = pm.resolveActivity(i, 0);
        if (usual == null || !"android".equals(usual.activityInfo.packageName)) return i;
        String pick = null;
        for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            String p = r.activityInfo.packageName;
            boolean system = (r.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
            if (p.startsWith("com.sec.") || p.startsWith("com.samsung.")) { pick = p; break; }
            if (pick == null && system) pick = p;
        }
        return pick == null ? i : i.setPackage(pick);
    }

    void startSafely(Intent i) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { U.toast(this, "No app can open this"); }
    }

    /** Asks AI about the query: Google AI Mode (Gemini), the same assistant Galaxy AI search uses. */
    void aiSearch(String q) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?udm=50&q=" + Uri.encode(q)));
        if (apps.first(GoogleFeed.GSA) != null) i.setPackage(GoogleFeed.GSA);
        if (i.resolveActivity(getPackageManager()) == null) i.setPackage(null);
        startSafely(i);
        handler.postDelayed(() -> allApps.closeNow(), 400);
    }

    /** Searches you've sent to the web, newest first (kept on the phone, up to 50). */
    java.util.List<String> searchHistory() {
        java.util.List<String> h = new java.util.ArrayList<>();
        for (String s : prefs.sp.getString("searchHist", "").split("\n")) if (!s.isEmpty()) h.add(s);
        return h;
    }

    void forgetSearch(String q) {
        java.util.List<String> h = searchHistory();
        h.removeIf(s -> s.equalsIgnoreCase(q));
        prefs.sp.edit().putString("searchHist", String.join("\n", h)).apply();
    }

    void webSearch(String q) {
        if (prefs.sp.getBoolean("searchHistOn", true) && !q.trim().isEmpty()) {
            java.util.List<String> h = searchHistory();
            h.removeIf(s -> s.equalsIgnoreCase(q.trim()));
            h.add(0, q.trim());
            while (h.size() > 50) h.remove(h.size() - 1);
            prefs.sp.edit().putString("searchHist", String.join("\n", h)).apply();
        }
        Intent i = new Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q);
        if (i.resolveActivity(getPackageManager()) == null)
            i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)));
        startSafely(i);
        handler.postDelayed(() -> allApps.closeNow(), 400);
    }

    private void voiceSearch() {
        Intent i = new Intent(RecognizerIntent.ACTION_WEB_SEARCH);
        if (i.resolveActivity(getPackageManager()) == null) i = new Intent(Intent.ACTION_VOICE_COMMAND);
        startSafely(i);
    }

    void openGoogleApp() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.google.android.googlequicksearchbox");
        if (i == null) U.toast(this, "The Google app isn't installed");
        else startSafely(i);
    }

    // ====================================================================== long-press and drag

    private boolean onItemLongClick(View v) {
        if (root.state != DragLayer.IDLE) return false;
        Item i = (Item) v.getTag();
        if (prefs.locked()) {
            if (i.isIcon()) root.showPopup(new Popup(this, i, DragLayer.FROM_HOME, v), U.rectIn(v, root));
            else U.toast(this, "Home layout is locked. Unlock it in Horizon settings.");
            return true;
        }
        if (v instanceof IconView) {
            IconView iv = (IconView) v;
            root.beginDrag(v, i, DragLayer.FROM_HOME, iv.icon, iv.iconRectIn(root));
            if (edit == null) root.showPopup(new Popup(this, i, DragLayer.FROM_HOME, v), iv.iconRectIn(root));
        } else {
            Rect r = U.rectIn(v, root);
            if (!root.finger && !i.isIcon()) { root.widgetMenu(v, i); return true; }
            root.beginDrag(v, i, DragLayer.FROM_HOME, U.snapshot(v), r);
            if (i.isIcon() && edit == null) root.showPopup(new Popup(this, i, DragLayer.FROM_HOME, v), r);
        }
        return true;
    }

    boolean onDrawerLongClick(IconView v) {
        if (root.state != DragLayer.IDLE) return false;
        Item it = v.item.copy();
        it.spanX = 1;
        it.spanY = 1;
        if (!prefs.locked()) root.beginDrag(v, it, DragLayer.FROM_DRAWER, v.icon, v.iconRectIn(root));
        root.showPopup(new Popup(this, it, DragLayer.FROM_DRAWER, v), v.iconRectIn(root));
        return true;
    }

    boolean onFolderChildLongClick(IconView v) {
        if (root.state != DragLayer.IDLE) return false;
        if (!prefs.locked()) root.beginDrag(v, v.item, DragLayer.FROM_FOLDER, v.icon, v.iconRectIn(root));
        root.showPopup(new Popup(this, v.item, DragLayer.FROM_FOLDER, v), v.iconRectIn(root));
        return true;
    }

    void onDragStart(Item item, int from) {
        hideUndo();
        home.expand = true;
        home.requestLayout();
        for (WidgetPanel p : panels) { p.grid.expand = true; p.grid.requestLayout(); }
        if (from == DragLayer.FROM_DRAWER) allApps.animateTo(0f);
        if (from == DragLayer.FROM_HOME && inlineFolder != null) quietCloseInline(); // it would stay behind when its folder moves or goes
        // from a folder: it stays open so the app can be moved around inside it; leaving the card takes it out
        if (from == DragLayer.FROM_FOLDER) {
            folderDrag = folder != null ? folder : inlinePanel;
            folderOrder = new ArrayList<>(store.children(item.container));
            if (folderDrag == null) { closeFolder(); quietCloseInline(); }
        }
        boolean dockAway = from == DragLayer.FROM_HOME && item.container == Item.HOTSEAT; // the dock is on the focus page too
        if ((from != DragLayer.FROM_HOME || dockAway) && from != DragLayer.FROM_FOLDER && !isHomePage(workspace.current)) workspace.snapTo(homeIndex());
        for (CellLayout g : extraHomes) { g.expand = true; g.requestLayout(); }
    }

    static void hover(View v, boolean on) {
        if (v instanceof IconView) ((IconView) v).setFolderHover(on);
        else if (v instanceof TileView) ((TileView) v).setFolderHover(on);
        else if (v instanceof WidgetFrame || v instanceof StackView || v instanceof GlanceView || v instanceof NowPlayingCard || v instanceof InfoCard) {
            v.animate().scaleX(on ? 0.95f : 1f).scaleY(on ? 0.95f : 1f).alpha(on ? 0.75f : 1f).setDuration(120).start();
        }
    }

    boolean touchInWidget(float x, float y) {
        CellLayout g = curHome() != null ? curHome() : onPanelPage() ? currentPanel().grid : null;
        if (g == null) return false;
        for (int k = 0; k < g.getChildCount(); k++) {
            View v = g.getChildAt(k);
            if (v instanceof WidgetFrame && U.rectIn(v, root).contains((int) x, (int) y) && ((WidgetFrame) v).scrollable()) return true;
            if (v instanceof StackView && U.rectIn(v, root).contains((int) x, (int) y) && ((StackView) v).scrollable()) return true;
        }
        return false;
    }

    private boolean still() {
        return root.state == DragLayer.IDLE && edit == null && folder == null && sheet == null && quick == null && allApps.progress() == 0f && workspace.settled();
    }

    private boolean idle() { return still() && isHomePage(workspace.current); }

    /** The app drawer opens with a swipe up that starts on the dock or search bar (Home itself scrolls). */
    /** Home doesn't scroll, so a swipe up anywhere on it opens search (only the dock area while a folder is open). */
    boolean canSwipeUp(float y) {
        boolean onDock = y >= root.getHeight() - bottom.getHeight() - U.dp(8);
        if (focus != null && workspace.current == 0) return still() && onDock; // the focus page has the dock as well
        return idle() && (inlineFolder == null || onDock);
    }

    boolean canSwipeDown() { return idle() && homeScroll.getScrollY() == 0; }

    void onSwipeDown() {
        switch (prefs.swipeAction()) {
            case "shade": expandShade(); break;
            case "search": allApps.open(true); break;
            case "none": break;
            default: showQuickMenu(false);
        }
    }

    boolean overHome(float x, float y) {
        return isHomePage(workspace.current) && y < root.getHeight() - bottom.getHeight();
    }

    int firstPanelIndex() { return lastHomeIndex() + 1; }

    boolean onPanelPage() { return workspace.settled() && workspace.current >= firstPanelIndex(); }

    /** The widget page on screen, or the first one when Home or Now is showing. */
    WidgetPanel currentPanel() {
        int p = workspace.current - firstPanelIndex();
        return panels.get(Math.max(0, Math.min(panels.size() - 1, p)));
    }

    private WidgetPanel panelOf(Item i) { return panels.get(Math.max(0, Math.min(panels.size() - 1, i.screen - 1))); }

    void addPanelPage() {
        int n = prefs.panelPages() + 1;
        prefs.sp.edit().putInt("panelPages", n).apply();
        bind();
        workspace.snapTo(firstPanelIndex() + n - 1);
    }

    void removePanelPage(int page) {
        if (page == 0 || !store.on(Item.PANEL, page + 1).isEmpty()) return;
        for (Item i : store.items) if (i.container == Item.PANEL && i.screen > page + 1) i.screen--;
        android.content.SharedPreferences.Editor e = prefs.sp.edit().putInt("panelPages", Math.max(1, prefs.panelPages() - 1));
        for (int p = page; p < panels.size(); p++) { // the names move up with their pages
            String next = prefs.sp.getString("panelName" + (p + 1), "");
            if (next.isEmpty()) e.remove("panelName" + p); else e.putString("panelName" + p, next);
        }
        e.apply();
        store.save();
        bind();
        workspace.snapTo(firstPanelIndex() + Math.max(0, page - 1));
    }

    /** Over a page that scrolls while dragging (Home or the Widgets page). */
    boolean overPage(float x, float y) { return overHome(x, y) || onPanelPage(); }

    int homeTop() { return insetTop; }
    int homeBottom() { return onPanelPage() ? root.getHeight() : root.getHeight() - bottom.getHeight(); }

    boolean autoScroll(int dir) {
        ScrollView s = onPanelPage() ? currentPanel() : homeScroll;
        int before = s.getScrollY();
        s.scrollBy(0, dir * U.dp(14));
        return s.getScrollY() != before;
    }

    private int homeRowsFor(int sy) { return rowsFor(home, sy); }

    private int rowsFor(CellLayout g, int sy) {
        if (g.container == Item.DESKTOP && g.fitRows > 0) return g.fitRows; // Home pages fit the screen; nothing goes below
        int m = 0;
        for (Item i : store.on(g.container, g.screen)) m = Math.max(m, i.y + i.spanY);
        return Math.max(g.rows, m) + sy + 1;
    }

    private FolderView folderDrag;
    private List<Item> folderOrder;

    /** Dragged out of the folder's card: close it and carry on as a normal home-screen drag. */
    private void leaveFolderDrag() {
        if (folderDrag == null) return;
        folderDrag = null;
        folderOrder = null;
        closeFolder();
        quietCloseInline();
        if (!isHomePage(workspace.current)) workspace.snapTo(homeIndex());
    }

    DragLayer.Target findTarget(float x, float y, Item item, View src, float left, float top) {
        DragLayer.Target t = new DragLayer.Target();
        int b = root.bar.targetAt(x, y);
        if (b >= 0) { t.bar = b; return t; }
        if (folderDrag != null) {
            if (folderDrag.cardRect().contains((int) x, (int) y)) {
                int at = folderOrder.indexOf(item), slot = folderDrag.slotAt(x, y);
                if (slot >= 0 && slot < folderOrder.size() && slot != at && at >= 0) {
                    // the others shuffle over to make room, like any phone's folder
                    folderOrder.remove(at);
                    folderOrder.add(slot, item);
                    folderDrag.showOrder(folderOrder, item.id);
                    root.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    at = slot;
                }
                t.folderSlot = Math.max(0, at);
                t.valid = true;
                return t;
            }
            leaveFolderDrag();
        }
        CellLayout cl = null;
        if (item.isIcon() && bottom.getAlpha() > 0.5f && U.rectIn(hotseat, root).contains((int) x, (int) y)) cl = hotseat;
        else if (item.container == Item.PANEL && onPanelPage()) cl = currentPanel().grid;
        else if (item.container != Item.PANEL && overHome(x, y)) cl = curHome();
        if (cl == null) return t;
        int sx = cl == hotseat ? 1 : item.spanX, sy = cl == hotseat ? 1 : item.spanY;
        Rect r = U.rectIn(cl, root);
        boolean one = sx == 1 && sy == 1;
        float px = one ? x - r.left : left + cl.cellW / 2f - r.left;
        float py = one ? y - r.top : top + cl.cellH / 2f - r.top;
        int[] c = cl.cellAt(px, py);
        t.layout = cl;
        if (item.type == Item.APP || item.type == Item.SHORTCUT) {
            int[] fc = cl.cellAt(x - r.left, y - r.top);
            View v = cl.childAt(fc[0], fc[1]);
            if (v != null && v != src && (v instanceof TileView || v instanceof IconView)) {
                Item ti = (Item) v.getTag();
                Rect vr = U.rectIn(v, root);
                float rad = Math.min(vr.width(), vr.height()) * 0.34f;
                if (ti.isIcon() && Math.hypot(x - vr.centerX(), y - vr.centerY()) < rad) {
                    t.merge = ti;
                    t.mergeView = v;
                    t.valid = true;
                    t.x = ti.x;
                    t.y = ti.y;
                    return t;
                }
            }
        }
        if (stackable(item) && cl != hotseat) {
            for (int k = 0; k < cl.getChildCount(); k++) {
                View v = cl.getChildAt(k);
                if (v == src || !(v instanceof WidgetFrame || v instanceof StackView || v instanceof GlanceView || v instanceof NowPlayingCard || v instanceof InfoCard)) continue;
                Item ti = (Item) v.getTag();
                if (ti == null || ti.id == item.id) continue;
                Rect vr = U.rectIn(v, root);
                Rect core = new Rect(vr);
                core.inset(vr.width() / 4, vr.height() / 4);
                if (core.contains((int) x, (int) y)) {
                    t.merge = ti; t.mergeView = v; t.valid = true; t.x = ti.x; t.y = ti.y;
                    return t;
                }
            }
        }
        if (sx > cl.cols) return t;
        int rows = cl == hotseat ? 1 : rowsFor(cl, sy);
        int cx = Math.max(0, Math.min(c[0], cl.cols - sx)), cy = Math.max(0, Math.min(c[1], rows - sy));
        boolean[][] g = store.grid(cl.container, cl.screen, cl.cols, rows, item);
        if (Store.fits(g, cx, cy, sx, sy)) {
            t.x = cx; t.y = cy; t.valid = true;
        } else {
            int[] near = store.nearestFree(cl.container, cl.screen, cl.cols, rows, sx, sy, item, cx, cy);
            if (near != null) { t.x = near[0]; t.y = near[1]; t.valid = true; }
        }
        return t;
    }

    Rect onDrop(Item item, int from, View src, DragLayer.Target t) {
        List<Item> with = edit != null && from == DragLayer.FROM_HOME ? edit.with(item) : new ArrayList<>();
        boolean off = t != null && t.bar == DropBar.REMOVE && from != DragLayer.FROM_DRAWER, lands = t != null && t.bar < 0 && t.valid && t.layout != null;
        History.Snap was = off && edit == null ? history.take() : null;
        Rect r = dropOne(item, from, src, t);
        if (was != null) offerUndo(removed(item), was);
        if (edit != null) edit.putDown();
        if (off && !with.isEmpty()) takeAway(with);
        else if (lands && !with.isEmpty()) follow(with, item);
        return r;
    }

    private Rect dropOne(Item item, int from, View src, DragLayer.Target t) {
        Item parent = from == DragLayer.FROM_FOLDER ? store.byId(item.container) : null;
        if (folderDrag != null) {
            FolderView fd = folderDrag;
            if (t != null && t.folderSlot >= 0 && t.bar < 0) {
                // dropped inside the folder: keep the new order
                for (int k = 0; k < folderOrder.size(); k++) folderOrder.get(k).x = k;
                store.save();
                if (parent != null) refreshFolderIcon(parent);
                Rect r = fd.slotRect(t.folderSlot);
                return r;
            }
            if (t == null || t.bar < 0) {
                // let go somewhere that isn't a place: everything back as it was
                fd.showOrder(store.children(item.container), -1);
                folderDrag = null;
                folderOrder = null;
                return null;
            }
            // over Remove / App info / Uninstall: close the folder and let the bar handle it
            leaveFolderDrag();
        }
        if (t != null && t.bar == DropBar.REMOVE) {
            if (from == DragLayer.FROM_DRAWER) { restore(src); return null; }
            if (from == DragLayer.FROM_HOME) { views.remove(item.id); detach(src); }
            deleteItem(item);
            fixFolder(parent);
            store.save();
            return null;
        }
        if (t != null && t.bar == DropBar.INFO) { appInfo(item); return revert(from, src); }
        if (t != null && t.bar == DropBar.UNINSTALL) { uninstall(item); return revert(from, src); }
        if (t == null || t.layout == null || !t.valid) return revert(from, src);

        Rect mergeRect = t.mergeView != null ? U.rectIn(t.mergeView, root) : null;
        Item it = from == DragLayer.FROM_DRAWER ? store.add(item.copy()) : item;
        if (from == DragLayer.FROM_DRAWER) restore(src);
        long oldContainer = it.container;
        View view = from == DragLayer.FROM_HOME ? src : null;
        if (view != null) detach(view);
        Rect dest;
        if (t.merge != null && !t.merge.isIcon() && stackable(t.merge)) {
            if (view != null) views.remove(it.id);
            stackInto(t.merge, it);
            handler.post(this::reloadLayouts);
            return mergeRect;
        }
        if (t.merge != null) {
            Item target = t.merge;
            if (view != null) views.remove(it.id);
            if (target.type == Item.FOLDER) {
                it.container = -1;
                it.x = store.children(target.id).size();
                it.container = target.id;
                it.y = 0;
                it.spanX = it.spanY = 1;
                refreshFolderIcon(target);
            } else {
                Item f = new Item();
                f.type = Item.FOLDER;
                f.container = target.container;
                f.screen = target.screen; // (was left at 0: a folder made on page 2 jumped to page 1 after the next rebuild)
                f.x = target.x;
                f.y = target.y;
                f.spanX = target.spanX;
                f.spanY = target.spanY;
                f.title = folderName(target, it);
                store.add(f);
                View tv = views.remove(target.id);
                detach(tv);
                target.container = f.id; target.x = 0; target.y = 0; target.spanX = target.spanY = 1;
                it.container = f.id; it.x = 1; it.y = 0; it.spanX = it.spanY = 1;
                addItemView(t.layout, f);
            }
            dest = mergeRect;
        } else {
            if (t.layout == hotseat) { it.spanX = 1; it.spanY = 1; }
            it.container = t.layout.container;
            it.screen = 0;
            it.x = t.x;
            it.y = t.y;
            it.screen = t.layout.screen;
            if (view == null || oldContainer != it.container) {
                if (view != null) views.remove(it.id);
                view = it.container == Item.PANEL ? createPanelView(it) : createView(it);
            } else {
                ((CellLayout.LP) view.getLayoutParams()).sx = it.spanX;
            }
            if (view == null) {
                if (it.type == Item.APP) { it.away = true; fixFolder(parent); } // turned off right now: it waits here until it is back
                else store.remove(it);
                store.save();
                return null;
            }
            views.put(it.id, view);
            t.layout.addView(view, new CellLayout.LP(it.x, it.y, it.spanX, it.spanY));
            view.setVisibility(View.INVISIBLE);
            dest = t.layout == hotseat ? iconDest(hotseat, it.x) : cellDest(t.layout, it);
        }
        fixFolder(parent);
        store.save();
        if (it.type == Item.SHORTCUT) apps.syncPins(store);
        refreshBadges();
        return dest;
    }

    void onDropDone(Item item) {
        if (folderDrag != null) { // show the moved app in its new spot
            folderDrag.showOrder(store.children(item.container), -1);
            folderDrag = null;
            folderOrder = null;
        }
        if (home.expand) { home.expand = false; home.requestLayout(); }
        for (CellLayout g : extraHomes) if (g.expand) { g.expand = false; g.requestLayout(); }
        boolean moved = store.compact();
        if (moved || extraHomes.size() != pagesWanted()) { store.save(); handler.post(this::bind); } // empty pages disappear
        for (WidgetPanel p : panels) if (p.grid.expand) { p.grid.expand = false; p.grid.requestLayout(); }
        for (WidgetPanel p : panels) p.refreshIfEmptied();
        View v = views.get(item.id);
        if (v != null) v.setVisibility(View.VISIBLE);
        runAfterDrag();
    }

    // ====================================================================== editing Home (see EditMode)

    /** Pages of apps after the first; while Home is edited there is an empty one at the end to move things to. */
    private int pagesWanted() { return store.screens() - 1 + (edit != null ? 1 : 0); }

    /** first: what was held to get here; it is picked already. */
    void startEdit(Item first) {
        if (edit != null || root.state != DragLayer.IDLE) return;
        if (prefs.locked()) { U.toast(this, "Home layout is locked. Unlock it in Horizon settings."); return; }
        hideUndo();
        root.closeResize();
        if (folder != null) closeFolder();
        quietCloseInline();
        if (!isHomePage(workspace.current)) workspace.snapTo(homeIndex());
        boolean slim = !prefs.searchBar();
        history.begin();
        edit = new EditMode(this, first, slim);
        history.changed = () -> { if (edit != null) edit.dress(); };
        if (slim) {
            indicator.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, U.dp(40), Gravity.CENTER_VERTICAL);
            lp.setMargins(U.dp(8), 0, U.dp(8), 0);
            band.addView(edit.bar, lp);
            edit.bar.setBackground(U.round(pal.solid, 20).floating(pal.fg)); // no tray behind it here
        } else {
            searchBar.setVisibility(View.GONE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(56));
            lp.setMargins(U.dp(8), 0, U.dp(8), 0);
            tray.addView(edit.bar, tray.indexOfChild(searchBar), lp);
        }
        edit.bar.setAlpha(0f);
        edit.bar.animate().alpha(1f).setDuration(200).start();
        addHomePage();
        edit.dress();
        updateChip();
        if (motionAllowed() && !"calm".equals(prefs.motion())) edit.sway(true);
    }

    /** offer: with a way back to how Home was before all of it. */
    void finishEdit(boolean offer) {
        if (edit == null) return;
        EditMode e = edit;
        History.Snap was = history.start();
        edit = null;
        history.end();
        e.undress();
        detach(e.bar);
        indicator.setVisibility(View.VISIBLE);
        searchBar.setVisibility(prefs.searchBar() ? View.VISIBLE : View.GONE);
        if (extraHomes.size() > pagesWanted()) { // the empty page at the end
            int page = lastHomeIndex(), cur = workspace.current;
            extraHomes.remove(extraHomes.size() - 1);
            workspace.removeView(extraWraps.remove(extraWraps.size() - 1));
            indicator.set(workspace.getChildCount(), workspace.feed != null);
            if (cur >= page) workspace.setCurrentImmediate(cur - 1);
        }
        if (offer && was != null) offerUndo("Home changed", was); else freeWidgets(null);
        thinkStacks(true);
        updateChip();
    }

    private void moveItem(Item k, long container, int screen, int x, int y) {
        View v = views.remove(k.id);
        boolean same = v != null && k.container == container;
        detach(v);
        if (k.container == Item.HOTSEAT || container == Item.HOTSEAT) k.spanX = k.spanY = 1;
        k.container = container; k.screen = screen; k.x = x; k.y = y;
        if (!same) { addItemView(layoutOf(k), k); return; }
        layoutOf(k).addView(v, new CellLayout.LP(k.x, k.y, k.spanX, k.spanY));
        views.put(k.id, v);
    }

    /** The first gap from this cell on in reading order, then from the top. */
    private int[] gapFrom(Item k, int screen, int fx, int fy) {
        int rows = pageRows(screen), sx = Math.min(k.container == Item.HOTSEAT ? 1 : k.spanX, cols), sy = k.container == Item.HOTSEAT ? 1 : k.spanY;
        boolean[][] g = store.grid(Item.DESKTOP, screen, cols, rows, k);
        for (int n = 0, from = fy * cols + fx, all = cols * rows; n < all; n++) {
            int at = (from + n) % all;
            if (Store.fits(g, at % cols, at / cols, sx, sy)) return new int[]{at % cols, at / cols};
        }
        return null;
    }

    /** Puts these on a Home page, in order, from a cell on; what doesn't fit stays where it was. Returns how many that were. */
    private int gather(List<Item> all, int screen, int fx, int fy) {
        CellLayout g = homeAt(screen);
        glide(g);
        java.util.Map<Item, int[]> was = new java.util.LinkedHashMap<>();
        for (Item k : all) { was.put(k, new int[]{k.x, k.y}); if (k.container == Item.DESKTOP) k.x = -100; } // their own places are free too
        int left = 0;
        for (Item k : all) {
            int[] at = gapFrom(k, screen, fx, fy);
            if (at != null) { moveItem(k, Item.DESKTOP, screen, at[0], at[1]); continue; }
            left++;
            int[] w = was.get(k);
            k.x = w[0]; k.y = w[1];
            if (k.container != Item.DESKTOP || Store.fits(store.grid(Item.DESKTOP, k.screen, cols, pageRows(k.screen), k), k.x, k.y, k.spanX, k.spanY)) continue;
            int[] s = findSpot(k, k.screen); // one that did fit has its place now
            k.spanX = s[3]; k.spanY = s[4];
            moveItem(k, Item.DESKTOP, s[0], s[1], s[2]);
        }
        return left;
    }

    private void intoFolder(Item k, Item f) {
        detach(views.remove(k.id));
        k.container = -1;
        k.x = store.children(f.id).size();
        k.y = 0;
        k.spanX = k.spanY = 1;
        k.container = f.id;
        k.away = false;
    }

    private static boolean foldable(Item i) { return i.type == Item.APP || i.type == Item.SHORTCUT; }

    /** The other picked ones go where the dragged one went: into its folder, beside it in the dock, or after it on its page. */
    private void follow(List<Item> with, Item lead) {
        Item into = store.byId(lead.container);
        int left = 0;
        if (into != null && into.type == Item.FOLDER) {
            for (Item k : with) if (foldable(k)) intoFolder(k, into); else left++;
            refreshFolderIcon(into);
        } else if (lead.container == Item.HOTSEAT) {
            for (Item k : with) {
                if (k.container == Item.HOTSEAT) continue;
                int[] at = k.isIcon() ? store.nearestFree(Item.HOTSEAT, 0, prefs.dockCount(), 1, 1, 1, k, lead.x, 0) : null;
                if (at == null) left++; else moveItem(k, Item.HOTSEAT, 0, at[0], at[1]);
            }
        } else if (lead.container == Item.DESKTOP) left = gather(with, lead.screen, lead.x, lead.y);
        store.save();
        refreshBadges();
        if (left > 0) U.toast(this, left == 1 ? "One didn't fit and stayed where it was" : left + " didn't fit and stayed where they were");
    }

    /** After the bar moved or removed things: emptied pages go. */
    private void afterEdit() {
        boolean moved = store.compact();
        store.save();
        refreshBadges();
        if (moved || extraHomes.size() != pagesWanted()) handler.postDelayed(() -> whenIdle(this::bind), 240);
    }

    void folderOf(List<Item> all) {
        Item into = null;
        List<Item> in = new ArrayList<>();
        for (Item i : all) if (i.type == Item.FOLDER) into = i; else if (foldable(i)) in.add(i);
        if (in.isEmpty() || into == null && in.size() < 2) return;
        if (into == null) {
            CellLayout cur = curHome();
            Item a = in.get(0);
            for (Item i : in) if (cur != null && i.container == Item.DESKTOP && i.screen == cur.screen) { a = i; break; } // it appears where you look
            in.remove(a);
            into = new Item();
            into.type = Item.FOLDER;
            into.container = a.container; into.screen = a.screen;
            into.x = a.x; into.y = a.y; into.spanX = a.spanX; into.spanY = a.spanY;
            into.title = folderName(a, in.get(0));
            store.add(into);
            intoFolder(a, into);
            for (Item k : in) intoFolder(k, into);
            glide(layoutOf(into));
            addItemView(layoutOf(into), into);
        } else for (Item k : in) intoFolder(k, into);
        refreshFolderIcon(into);
        if (edit != null) edit.clear();
        afterEdit();
    }

    void bringHere(List<Item> all) {
        CellLayout cur = curHome();
        if (cur == null) return;
        List<Item> go = new ArrayList<>();
        for (Item i : all) if (i.container != Item.DESKTOP || i.screen != cur.screen) go.add(i);
        int last = -1; // after the last one there
        for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == cur.screen) last = Math.max(last, (i.y + i.spanY - 1) * cols + i.x + i.spanX - 1);
        last = (last + 1) % Math.max(1, cols * pageRows(cur.screen));
        int left = gather(go, cur.screen, last % cols, last / cols);
        if (edit != null) edit.clear();
        afterEdit();
        if (left > 0) U.toast(this, left == go.size() ? "No room on this page" : "No room for " + left + " of them");
    }

    void removeAll(List<Item> all) {
        for (Item i : all) if (i.container == Item.DESKTOP) glide(homeAt(i.screen)); else glide(hotseat);
        takeAway(all);
        if (edit != null) edit.clear();
        afterEdit();
    }

    private void takeAway(List<Item> all) {
        for (Item i : all) { detach(views.remove(i.id)); deleteItem(i); }
        store.save();
    }

    // ---------- undo after something is removed ----------

    private View undoPill;
    private long undoAt;
    private final Runnable undoGone = this::hideUndo;

    /** The layout was saved. */
    private void saved() {
        history.saved();
        // something else changed since: going back would take that away too
        if (undoPill != null && android.os.SystemClock.uptimeMillis() - undoAt > 900) hideUndo();
    }

    private String removed(Item i) {
        return (i.type == Item.FOLDER ? "Folder" : i.type == Item.STACK ? "Stack" : i.isIcon() ? labelFor(i) : "Widget") + " removed";
    }

    /** "Clock removed. Undo", above the dock for a few seconds. */
    void offerUndo(String text, History.Snap was) {
        if (was == null || edit != null) return;
        dropPill();
        freeWidgets(was.items); // of the time before this one
        LinearLayout p = new LinearLayout(this);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(U.dp(20), 0, U.dp(8), 0);
        p.setBackground(U.round(pal.solid, 24).floating(pal.fg));
        p.setElevation(U.dp(8));
        p.setClickable(true);
        TextView t = U.text(this, 15, pal.fg, U.REGULAR), u = U.text(this, 15, pal.dark || Glass.look ? 0xff64b5ff : 0xff007aff, U.MEDIUM);
        t.setText(text);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(U.dp(230));
        u.setText("Undo");
        u.setGravity(Gravity.CENTER);
        u.setPadding(U.dp(16), 0, U.dp(14), 0);
        u.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            dropPill();
            history.put(was);
            freeWidgets(null);
        });
        p.addView(t);
        p.addView(u, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, U.dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = isHomePage(workspace.current) ? bottom.getHeight() - U.dp(4) : insetBottom + U.dp(24);
        root.addView(p, lp);
        p.setAlpha(0f);
        p.setTranslationY(U.dp(16));
        p.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        p.announceForAccessibility(text + ". Undo is above the dock.");
        undoPill = p;
        undoAt = android.os.SystemClock.uptimeMillis();
        android.view.accessibility.AccessibilityManager am = getSystemService(android.view.accessibility.AccessibilityManager.class);
        handler.postDelayed(undoGone, am == null ? 7000 : am.getRecommendedTimeoutMillis(7000, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS));
    }

    private void dropPill() {
        handler.removeCallbacks(undoGone);
        if (undoPill == null) return;
        View p = undoPill;
        undoPill = null;
        p.setEnabled(false);
        p.animate().alpha(0f).translationY(U.dp(12)).setDuration(160).withEndAction(() -> detach(p)).start();
    }

    void hideUndo() {
        if (undoPill == null) return;
        dropPill();
        if (edit == null) freeWidgets(null);
    }

    /** A removed widget keeps its number until it can't be asked back anymore: with a new one it would have lost its settings. */
    private void letGo(int id) {
        android.content.SharedPreferences sp = getSharedPreferences("history", MODE_PRIVATE);
        Set<String> gone = new java.util.HashSet<>(sp.getStringSet("gone", new java.util.HashSet<>()));
        gone.add(String.valueOf(id));
        sp.edit().putStringSet("gone", gone).apply();
    }

    /** Gives back the numbers of removed widgets; keep: a layout that may still return. */
    private void freeWidgets(String keep) {
        android.content.SharedPreferences sp = getSharedPreferences("history", MODE_PRIVATE);
        Set<String> gone = sp.getStringSet("gone", new java.util.HashSet<>()), rest = new java.util.HashSet<>();
        if (gone.isEmpty()) return;
        for (String s : gone) {
            int id = Integer.parseInt(s);
            boolean used = false;
            for (Item i : store.items) if (i.widgetId == id) used = true;
            if (used) continue;
            if (keep != null && keep.contains("\"widgetId\":" + id + ",")) { rest.add(s); continue; }
            try { host.deleteAppWidgetId(id); } catch (Exception ignored) { }
        }
        sp.edit().putStringSet("gone", rest).apply();
    }

    // ====================================================================== what fits the moment (see Live, StackView, SuggestCard)

    private final Runnable thinkSoon = () -> thinkStacks(true);
    /** Between two songs a player stops for a moment: the stack waits before it turns away. */
    private final Media.Listener mediaMoved = () -> {
        handler.removeCallbacks(thinkSoon);
        handler.postDelayed(thinkSoon, Media.playing() ? 600 : 4000);
    };

    /** The stack that shows what is going on: the first one on Home that may change by itself. */
    private StackView liveHost() {
        StackView best = null;
        int at = Integer.MAX_VALUE;
        for (View v : views.values()) {
            if (!(v instanceof StackView) || !((StackView) v).smart()) continue;
            Item i = (Item) v.getTag();
            int k = i.screen * 1000 + i.y * 10 + i.x;
            if (i.container == Item.DESKTOP && k < at) { at = k; best = (StackView) v; }
        }
        return best;
    }

    void liveChanged(boolean animate) {
        if (workspace == null) return;
        StackView on = liveHost();
        for (View v : views.values()) if (v instanceof StackView) ((StackView) v).setLive(v == on ? Live.now : new ArrayList<>(), animate && resumedNow);
        thinkStacks(animate);
        updateChip();
    }

    /** Beside the page dots, on pages where no live card is in sight. */
    private void updateChip() {
        if (chip == null || workspace.getChildCount() == 0) return;
        StackView on = liveHost();
        CellLayout cur = curHome();
        boolean seen = on != null && cur != null && ((Item) on.getTag()).screen == cur.screen;
        chip.show(Live.now.isEmpty() || seen || cur == null || edit != null ? null : Live.now.get(0), !Next.get(prefs.sp).isEmpty());
    }

    static boolean showsEvents(Item i) {
        if (i.type == Item.WIDGET) return CALENDARS.contains(i.provider.split("/")[0]);
        if (i.type == Item.CARD) return "day".equals(i.provider);
        return GlanceView.isClock(i) && current != null && current.prefs.sp.getBoolean("clockEvents", true);
    }

    void thinkStacks(boolean animate) {
        if (edit != null || dragBusy()) return;
        boolean soon = false, asked = false;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        for (View v : views.values()) {
            if (!(v instanceof StackView)) continue;
            StackView s = (StackView) v;
            if (!asked && s.smart() && s.wantsEvents()) {
                asked = true;
                Object[] e = GlanceView.next(this);
                long in = e.length > 3 ? (Long) e[3] - System.currentTimeMillis() : Long.MAX_VALUE;
                soon = in < 30 * 60000L && in > -10 * 60000L; // from half an hour before until it is under way
            }
            s.think(Media.playing(), soon, hour, animate && resumedNow);
        }
    }

    private final Map<String, Bitmap> liveIcons = new HashMap<>();

    Bitmap liveIcon(String pkg) {
        Apps.App a = apps.first(pkg);
        if (a != null) return apps.icon(a);
        Bitmap b = liveIcons.get(pkg);
        if (b != null) return b;
        android.graphics.drawable.Drawable d;
        try { d = getPackageManager().getApplicationIcon(pkg); } catch (Exception e) { d = new Glyph(Glyph.DOWN, 0xffffffff); }
        liveIcons.put(pkg, b = U.bitmap(d, U.dp(40), U.dp(40)));
        return b;
    }

    String liveName(String pkg) {
        Apps.App a = apps.first(pkg);
        if (a != null) return a.label;
        try { return String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))); }
        catch (Exception e) { return pkg.contains("download") ? "Downloads" : "this app"; }
    }

    void openLive(Live.Info i, View v) {
        if (Live.send(this, i.open)) return;
        Apps.App a = apps.first(i.pkg);
        if (a != null) launchNow(a, v);
    }

    void updateSuggested(boolean now) { for (View v : views.values()) if (v instanceof SuggestCard) ((SuggestCard) v).update(now); }

    private void addSuggested() {
        for (Item i : store.items) if (i.type == Item.SUGGEST) { workspace.snapTo(homeIndex() + i.screen); U.toast(this, "Suggested apps are already on Home"); return; }
        Item s = new Item();
        s.type = Item.SUGGEST;
        s.spanX = cols;
        s.spanY = 1;
        place(s, true);
    }

    // ---------- app installs, updates and removals wait while a tile is being dragged ----------

    private final List<Runnable> afterDrag = new ArrayList<>();

    /** A drag (or its drop glide) is under way: Home must not be rebuilt under the finger. */
    private boolean dragBusy() { return root != null && (root.state != DragLayer.IDLE || root.settling); }

    private void whenIdle(Runnable r) {
        if (dragBusy()) { if (!afterDrag.contains(r)) afterDrag.add(r); return; }
        r.run();
    }

    /** As whenIdle, and not while you swipe, or have a folder, a menu or a resize outline open: a rebuild would end it. */
    private void whenCalm(Runnable r) {
        if (edit != null || resumedNow && (folder != null || inlineFolder != null || root.popup != null || root.resize != null
                || workspace.touching() || !workspace.settled())) handler.postDelayed(() -> whenCalm(r), 1000);
        else whenIdle(r);
    }

    void runAfterDrag() {
        handler.post(this::maybeRecreate);
        if (afterDrag.isEmpty()) return;
        handler.post(() -> {
            if (dragBusy()) return; // another drag began: its end runs them
            List<Runnable> todo = new ArrayList<>(afterDrag);
            afterDrag.clear();
            for (Runnable r : todo) r.run();
        });
    }

    /** Bursts of package events (an update sends several) rebuild Home once, about 300 ms after the last. */
    private final Runnable appsChangedRun = this::appsChanged;
    private final Runnable appsChangedNow = () -> whenCalm(appsChangedRun);

    private void appsChangedSoon() {
        handler.removeCallbacks(appsChangedNow);
        handler.postDelayed(appsChangedNow, 300);
    }

    /**
     * True when what Horizon shows for a package (its launcher entries, names and APK) is the same as before: a
     * component switched on or off inside an app sends onPackageChanged too, and needs no rebuild.
     */
    private boolean sameEntries(String pkg, UserHandle u) {
        long serial = apps.serial(u);
        List<String> now = new ArrayList<>(), was = new ArrayList<>();
        try {
            for (android.content.pm.LauncherActivityInfo i : la.getActivityList(pkg, u))
                now.add(entry(i.getComponentName().flattenToString() + "#" + serial, String.valueOf(i.getLabel()), i.getApplicationInfo()));
        } catch (Exception e) { return false; }
        for (Apps.App a : apps.all) if (a.pkg.equals(pkg) && a.serial == serial) was.add(entry(a.key, a.label, a.info.getApplicationInfo()));
        java.util.Collections.sort(now);
        java.util.Collections.sort(was);
        return now.equals(was);
    }

    private static String entry(String key, String label, android.content.pm.ApplicationInfo ai) {
        String src = ai == null ? null : ai.sourceDir;
        return key + "|" + label + "|" + src + "|" + (src == null ? 0 : new java.io.File(src).lastModified()) + "|" + (ai != null && ai.enabled);
    }

    private Rect revert(int from, View src) {
        if (from == DragLayer.FROM_HOME && src != null && src.getParent() != null) {
            return src instanceof IconView ? ((IconView) src).iconRectIn(root) : U.rectIn(src, root);
        }
        restore(src);
        return null;
    }

    private void restore(View v) { if (v != null) v.setVisibility(View.VISIBLE); }

    private Rect iconDest(CellLayout cl, int x) {
        Rect r = U.rectIn(cl, root), cell = cl.cellRect(x, 0, 1, 1);
        int cx = r.left + cell.centerX(), cy = r.top + cell.centerY();
        return new Rect(cx - iconPx / 2, cy - iconPx / 2, cx + iconPx / 2, cy + iconPx / 2);
    }

    private Rect cellDest(CellLayout cl, Item it) {
        Rect r = U.rectIn(cl, root), cell = cl.cellRect(it.x, it.y, it.spanX, it.spanY);
        cell.offset(r.left, r.top);
        return cell;
    }

    private static void detach(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    private void deleteItem(Item i) {
        if (i.type == Item.WIDGET && i.widgetId >= 0) letGo(i.widgetId);
        if (i.type == Item.STACK) for (Item c : store.children(i.id)) if (c.widgetId >= 0) letGo(c.widgetId);
        boolean glanceGone = i.type == Item.GLANCE;
        if (i.type == Item.STACK) for (Item c : store.children(i.id)) if (c.type == Item.GLANCE) glanceGone = true;
        boolean cityGone = GlanceView.isCity(i);
        if (i.type == Item.STACK) for (Item c : store.children(i.id)) if (GlanceView.isCity(c)) cityGone = true;
        if (!prefs.cityApart()) { // it was on the weather card that goes
            List<Item> going = i.type == Item.STACK ? store.children(i.id) : java.util.Collections.singletonList(i);
            for (Item c : going) if (c.type == Item.GLANCE && !GlanceView.isClock(c)) cityGone = true;
        }
        if (cityGone) prefs.sp.edit().remove("wx2").remove("wx2Last").apply(); // the setting follows the card
        store.remove(i);
        // the Horizon Now card removed in any way (dragged to Remove, inside a stack) stays removed: the setting follows
        if (glanceGone) {
            boolean left = false;
            for (Item k : store.items) if (k.type == Item.GLANCE && !GlanceView.isCity(k)) left = true;
            if (!left && !GlanceView.isCity(i)) prefs.sp.edit().putBoolean("glance", false).apply();
        }
    }

    /** Re-ranks a folder after a change; a folder left with one app turns back into that app. */
    private void fixFolder(Item f) {
        if (f == null || store.byId(f.id) == null) return;
        List<Item> kids = store.children(f.id);
        for (int k = 0; k < kids.size(); k++) kids.get(k).x = k;
        if (kids.size() > 1) { refreshFolderIcon(f); return; }
        CellLayout cl = layoutOf(f);
        View fv = views.remove(f.id);
        detach(fv);
        store.items.remove(f);
        if (kids.size() == 1) {
            Item c = kids.get(0);
            c.container = f.container; c.screen = f.screen; c.x = f.x; c.y = f.y;
            c.spanX = f.container == Item.HOTSEAT ? 1 : f.spanX;
            c.spanY = f.container == Item.HOTSEAT ? 1 : f.spanY;
            if (cl != null) addItemView(cl, c);
        }
    }

    private CellLayout layoutOf(Item i) {
        if (i.container == Item.HOTSEAT) return hotseat;
        if (i.container == Item.PANEL) return panelOf(i).grid;
        if (i.container == Item.DESKTOP) return homeAt(i.screen);
        return null;
    }

    private String folderName(Item a, Item b) {
        Apps.App x = apps.get(a.key()), y = apps.get(b.key());
        String n1 = x != null ? categoryName(x.category) : null, n2 = y != null ? categoryName(y.category) : null;
        if (n1 != null && n1.equals(n2)) return n1;
        return n1 != null ? n1 : n2 != null ? n2 : "Folder";
    }

    private static String categoryName(int c) {
        switch (c) {
            case 0: return "Games";
            case 1: case 2: case 3: return "Media";
            case 4: return "Social";
            case 5: return "News";
            case 6: return "Travel";
            case 7: return "Productivity";
            case 8: return "Tools";
            default: return null;
        }
    }

    /**
     * The next change to this grid animates: tiles glide to their new place and size, new ones fade in and
     * removed ones fade out (instead of everything jumping on the next frame).
     */
    static void glide(ViewGroup g) {
        if (g == null || !g.isAttachedToWindow()) return;
        android.transition.TransitionSet t = new android.transition.TransitionSet()
                .addTransition(new android.transition.ChangeBounds())
                .addTransition(new android.transition.Fade())
                .setOrdering(android.transition.TransitionSet.ORDERING_TOGETHER);
        t.setDuration(220);
        t.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        android.transition.TransitionManager.beginDelayedTransition(g, t);
    }

    /** The rows the other widgets on this Widgets page start at. */
    java.util.Map<Item, Integer> panelRows(Item i) {
        java.util.Map<Item, Integer> m = new java.util.HashMap<>();
        for (Item k : store.on(Item.PANEL, i.screen)) if (k != i) m.put(k, k.y);
        return m;
    }

    /**
     * Widgets pages scroll, so a widget that grows moves the ones in its way down, each only as far as needed;
     * when it shrinks, the ones below follow it up. start: the rows they were in; bottom: the row its lower edge was at.
     */
    void pushDown(Item grown, java.util.Map<Item, Integer> start, int bottom) {
        int up = Math.min(0, grown.y + grown.spanY - bottom);
        java.util.Map<Item, Integer> from = new java.util.HashMap<>();
        for (Item k : start.keySet()) from.put(k, start.get(k) >= bottom ? start.get(k) + up : start.get(k));
        List<Item> rest = new ArrayList<>(from.keySet());
        rest.sort((a, b) -> { int d = Integer.compare(from.get(a), from.get(b)); return d != 0 ? d : Integer.compare(a.x, b.x); });
        List<Item> done = new ArrayList<>();
        done.add(grown);
        for (Item k : rest) {
            k.y = from.get(k);
            for (int n = 0; n < done.size(); n++) {
                Item o = done.get(n);
                if (k.x < o.x + o.spanX && o.x < k.x + k.spanX && k.y < o.y + o.spanY && o.y < k.y + k.spanY) { k.y = o.y + o.spanY; n = -1; }
            }
            done.add(k);
        }
        CellLayout g = layoutOf(grown);
        glide(g.getParent() instanceof ViewGroup ? (ViewGroup) g.getParent() : g); // what is under the grid moves along
        for (Item k : done) {
            View v = views.get(k.id);
            if (v == null || !(v.getLayoutParams() instanceof CellLayout.LP)) continue;
            CellLayout.LP lp = (CellLayout.LP) v.getLayoutParams();
            lp.x = k.x; lp.y = k.y; lp.sx = k.spanX; lp.sy = k.spanY;
            v.requestLayout();
            v.invalidate();
        }
    }

    /** Small / Medium / Wide / Large: keeps the tile in place if it fits, otherwise moves it to the nearest gap. */
    void resizeTile(Item i, int sx, int sy) {
        if (i.container == Item.PANEL) {
            CellLayout g = layoutOf(i);
            java.util.Map<Item, Integer> from = panelRows(i);
            int bottom = i.y + i.spanY;
            i.x = Math.max(0, Math.min(i.x, g.cols - sx));
            i.spanX = sx;
            i.spanY = sy;
            pushDown(i, from, bottom);
            store.save();
            return;
        }
        sx = Math.min(sx, cols);
        // the tile's own page (page 2's tiles were checked against Home's, so they could overlap or refuse to grow)
        int rows = rowsFor(homeAt(i.screen), sy);
        boolean[][] g = store.grid(Item.DESKTOP, i.screen, cols, rows, i);
        int x = Math.min(i.x, cols - sx), y = i.y;
        if (!Store.fits(g, x, y, sx, sy)) {
            int[] n = store.nearestFree(Item.DESKTOP, i.screen, cols, rows, sx, sy, i, i.x, i.y);
            if (n == null) { U.toast(this, "No room for that size here"); return; }
            x = n[0];
            y = n[1];
        }
        i.x = x; i.y = y; i.spanX = sx; i.spanY = sy;
        View v = views.get(i.id);
        if (v != null) {
            if (v.getParent() instanceof ViewGroup) glide((ViewGroup) v.getParent());
            CellLayout.LP lp = (CellLayout.LP) v.getLayoutParams();
            lp.x = x; lp.y = y; lp.sx = sx; lp.sy = sy;
            if (v instanceof TileView) ((TileView) v).restyle();
            v.requestLayout();
            v.invalidate();
        }
        store.save();
    }

    // ====================================================================== popup actions

    void appInfo(Item i) {
        try {
            if (i.type == Item.APP) la.startAppDetailsActivity(ComponentName.unflattenFromString(i.cmp), apps.user(i.user), null, null);
            else startSafely(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + i.pkg)));
        } catch (Exception e) {
            startSafely(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + i.pkg)));
        }
    }

    boolean canUninstall(Item i) {
        Apps.App a = i.type == Item.APP ? apps.get(i.key()) : null;
        return a != null && !a.system && !a.work;
    }

    void uninstall(Item i) { startSafely(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + i.pkg))); }

    void removeItem(Item i) {
        final History.Snap was = edit == null ? history.take() : null;
        if (inlineFolder != null && inlineFolder.id == i.id) quietCloseInline();
        View v = views.remove(i.id);
        if (v != null && v.getParent() instanceof ViewGroup) glide((ViewGroup) v.getParent()); // fades away
        detach(v);
        deleteItem(i);
        boolean pageGone = store.compact() || extraHomes.size() != pagesWanted();
        store.save();
        handler.postDelayed(() -> { // once it has faded
            if (pageGone) whenIdle(this::bind); // an empty page disappears
            else for (WidgetPanel p : panels) p.refreshIfEmptied();
        }, 240);
        offerUndo(removed(i), was);
    }

    void removeFromFolder(Item i) {
        Item parent = store.byId(i.container);
        closeFolder();
        quietCloseInline();
        i.container = Item.DESKTOP;
        i.spanX = i.spanY = 1;
        place(i, false, parent != null && parent.container == Item.DESKTOP ? parent.screen : 0); // next to its folder when there's room
        fixFolder(parent);
        store.save();
    }

    void hideApp(Item i) {
        Set<String> h = prefs.hidden();
        h.add(i.key());
        prefs.setHidden(h);
        prefStamp = prefs.stamp();
        allApps.filter();
        U.toast(this, "Hidden from the app list. Unhide it in Horizon settings.");
    }

    void addToHome(Item drawerItem) {
        Item it = drawerItem.copy();
        it.id = 0;
        it.container = Item.DESKTOP;
        place(it, true);
        allApps.close();
        U.toast(this, "Added to Home");
    }

    void pinShortcutToHome(ShortcutInfo si) {
        Item it = new Item();
        it.type = Item.SHORTCUT;
        it.pkg = si.getPackage();
        it.shortcutId = si.getId();
        it.user = apps.serial(si.getUserHandle());
        it.title = String.valueOf(si.getShortLabel() != null ? si.getShortLabel() : si.getLongLabel());
        place(it, true);
        apps.syncPins(store);
        U.toast(this, "Added “" + it.title + "” to Home");
    }

    /** Called by AddItemActivity when another app asks to pin a shortcut or widget. */
    void addPinnedItem(Item it) {
        place(it, true);
        apps.syncPins(store);
    }

    /** Applies a layout copied from another launcher (see Importer), once. */
    private void maybeImport() {
        java.io.File f = Importer.file(this);
        if (!f.exists()) return;
        try {
            Importer im = new Importer(this);
            im.apply(new org.json.JSONObject(Importer.read(f)));
            ensureCity();
            f.renameTo(new java.io.File(f.getParentFile(), "import-done.json"));
            onPrefsChanged();
            String msg = "Imported " + im.apps + " apps and " + im.folders + " folders from One UI";
            if (im.missing > 0) msg += ". Not installed here: " + String.join(", ", im.notFound);
            U.toast(this, msg);
        } catch (Exception e) {
            U.toast(this, "Couldn't read the imported layout");
        }
    }

    /** Restore list from an import: removes the entry for a package once one of its widgets is added. */
    void clearPendingWidget(String pkg) {
        try {
            org.json.JSONArray a = new org.json.JSONArray(prefs.sp.getString("pendingWidgets", "[]")), out = new org.json.JSONArray();
            for (int k = 0; k < a.length(); k++) if (!pkg.equals(a.getJSONObject(k).optString("pkg"))) out.put(a.getJSONObject(k));
            prefs.sp.edit().putString("pendingWidgets", out.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** Settings → Reset Home layout. Apps stay installed; widgets are released. */
    void resetLayout() {
        for (Item i : new ArrayList<>(store.items))
            if (i.type == Item.WIDGET && i.widgetId >= 0) { try { host.deleteAppWidgetId(i.widgetId); } catch (Exception ignored) { } }
        store.items.clear();
        store.nextId = 1;
        prefs.sp.edit().remove("wx2").remove("wx2Last").apply(); // its card is gone with the rest
        defaultLayout();
        bind();
    }

    /** Puts an item in the first gap on Home (top to bottom), shows it and scrolls to it. */
    private void place(Item it, boolean isNew) { place(it, isNew, 0); }

    /** Puts an item in the first gap on the given Home page, else on a later page, else on a new page, and shows it. */
    private void place(Item it, boolean isNew, int page) { place(it, isNew, page, true); }

    /** show false: it came by itself (an app you installed), so the page you are on stays. */
    private void place(Item it, boolean isNew, int page, boolean show) {
        it.container = Item.DESKTOP;
        setSpot(it, findSpot(it, page));
        if (isNew) store.add(it);
        store.save();
        CellLayout g = homeAt(it.screen);
        glide(g); // the new tile fades in
        addItemView(g, it);
        if (show) workspace.snapTo(homeIndex() + it.screen);
        if (show && it.screen == 0) {
            final int row = it.y;
            homeScroll.post(() -> homeScroll.smoothScrollTo(0, Math.max(0, home.getPaddingTop() + row * home.cellH - homeScroll.getHeight() / 3)));
        }
        refreshBadges();
    }

    /** Rows a Home page shows; 400 while it hasn't been measured yet (the overflow check fixes that up after layout). */
    private int pageRows(int screen) {
        CellLayout g = screen == 0 ? home : screen - 1 < extraHomes.size() ? extraHomes.get(screen - 1) : null;
        if (g != null && g.fitRows > 0) return g.fitRows;
        return home.fitRows > 0 ? home.fitRows : 400;
    }

    /**
     * Where an item fits on Home, as {screen, x, y, spanX, spanY}: the visible rows of the given page first, then each
     * other page from the first, then a new page at the end. The item keeps its size; it is only clipped to the grid.
     */
    private int[] findSpot(Item it, int page) {
        int n = store.screens(), sx = Math.max(1, Math.min(it.spanX, cols));
        for (int k = -1; k < n; k++) {
            int s = k < 0 ? page : k;
            if (k >= 0 && s == page || s < 0 || s >= n) continue;
            int rows = pageRows(s), sy = Math.max(1, Math.min(it.spanY, rows));
            int[] at = store.findFree(Item.DESKTOP, s, cols, rows, sx, sy, it);
            if (at != null) return new int[]{s, at[0], at[1], sx, sy};
        }
        int sy = Math.max(1, Math.min(it.spanY, pageRows(n)));
        return new int[]{n, 0, 0, sx, sy};
    }

    private static void setSpot(Item it, int[] at) {
        it.screen = at[0]; it.x = at[1]; it.y = at[2]; it.spanX = at[3]; it.spanY = at[4];
    }

    // ====================================================================== folders

    void toggleInlineFolder(Item f) {
        if (inlineFolder != null && inlineFolder.id == f.id) { closeInlineFolder(); return; }
        glide(home); // the folder opens in place and the tiles below slide down
        quietCloseInline();
        inlinePanel = new FolderPanel(this, f);
        inlineFolder = f;
        home.setPanel(inlinePanel, f.y + f.spanY);
        final View panel = inlinePanel;
        // once Home has grown to hold the panel (a post alone ran before that layout, when there was nothing to
        // scroll yet): bring all of the panel above the dock
        home.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l0, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (inlinePanel != panel) { home.removeOnLayoutChangeListener(this); return; }
                if (panel.getHeight() <= 0 || home.getHeight() < panel.getBottom()) return; // not there yet
                home.removeOnLayoutChangeListener(this);
                homeScroll.postDelayed(() -> {
                    if (inlinePanel != panel) return;
                    int top = panel.getTop(), bot = panel.getBottom(), vis = homeScroll.getHeight() - homeScroll.getPaddingBottom();
                    int y = homeScroll.getScrollY();
                    if (bot > y + vis) homeScroll.smoothScrollTo(0, Math.max(0, Math.min(top - U.dp(80), bot - vis + U.dp(16))));
                }, 260); // after the glide: it animates Home's own height, and a scroll before it ends finds no room
            }
        });
    }

    void onEmptyTap() {
        if (edit != null) { edit.emptyTap(); return; }
        if (inlineFolder != null) closeInlineFolder();
        else if (folder != null) closeFolder();
    }

    void closeInlineFolder() {
        if (inlinePanel != null) glide(home); // the tiles below slide back up
        quietCloseInline();
    }

    private void quietCloseInline() {
        if (inlinePanel != null) {
            inlinePanel.saveTitle();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(inlinePanel.getWindowToken(), 0);
        }
        home.clearPanel();
        inlinePanel = null;
        inlineFolder = null;
    }

    void openFolder(Item f) {
        closeFolder();
        root.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        View fv = views.get(f.id);
        folder = new FolderPopup(this, f, fv != null && fv.isAttachedToWindow() ? U.rectIn(fv, root) : null);
        root.addView(folder, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        updateSystemBars();
    }

    // ---------- Home steps back behind an open layer ----------
    private final java.util.Map<String, Float> back = new java.util.HashMap<>();

    /**
     * A layer opening over Home (a folder, a menu, the search panel) at progress p, 0..1: Home shrinks a little
     * and softens, and the bottom panel gives way. Never while the drawer is up: blurring Home and the drawer at
     * once froze the first swipe in the mock-up.
     */
    private boolean wallBlur;

    void recede(String who, float p) {
        if (p <= 0.001f) back.remove(who); else back.put(who, p);
        float m = 0;
        for (float v : back.values()) m = Math.max(m, v);
        if (drawerProgress > 0f) m = 0;
        float s = 1f - 0.055f * U.clamp(m, 0f, 1.05f);
        workspace.setPivotX(workspace.getWidth() / 2f);
        workspace.setPivotY(workspace.getHeight() * 0.46f);
        workspace.setScaleX(s);
        workspace.setScaleY(s);
        if (Build.VERSION.SDK_INT >= 31) {
            Float control = drawerProgress > 0f ? null : back.get("control"); // the Control Center blurs Home deeply, its wallpaper too
            float r = Math.max(U.clamp(m, 0f, 1f) * U.dp(9), control == null ? 0 : U.clamp(control, 0f, 1f) * U.dp(26));
            android.graphics.RenderEffect fx = r < 0.5f ? null : android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP);
            workspace.setRenderEffect(fx);
            if (wallpaper != null && (control != null || wallBlur)) { wallpaper.setRenderEffect(control == null ? null : fx); wallBlur = control != null; }
        }
        backPanel = U.clamp(1f - m * 1.6f, 0f, 1f);
        if (root.resize != null) root.resize.invalidate(); // the outline stays around the tile while Home comes back
        updateBottom();
    }

    /** How much of the bottom panel shows while a layer is open over Home (1 = all). */
    private float backPanel = 1f;

    void closeFolder() { closeFolder(true); }

    /** The folder was dragged down and let go: it goes back into its icon at the finger's speed. */
    void closeFolderFrom(FolderPopup f, float velocity) {
        if (folder != f) return;
        folder.saveTitle();
        folder = null;
        f.leaveAt(velocity);
        updateSystemBars();
    }

    void closeFolder(boolean animate) {
        if (folder == null) return;
        folder.saveTitle();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(folder.getWindowToken(), 0);
        folder.leave(animate); // shrinks back into the folder it came from
        folder = null;
        updateSystemBars();
    }

    // ====================================================================== sheets and menus

    void showSheet(View v) {
        closeSheet();
        sheet = v;
        root.addView(v, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        View card = sheetCard(v);
        // the picker slides its own card up; other sheets rise a little as the dim fades in
        root.enter(v, card, card == null || card.getTranslationY() != 0 ? 0 : U.dp(56));
        updateSystemBars();
    }

    /** A sheet's card: its last child (the scrim itself is the sheet). */
    private static View sheetCard(View sheet) {
        return sheet instanceof ViewGroup && ((ViewGroup) sheet).getChildCount() > 0 ? ((ViewGroup) sheet).getChildAt(((ViewGroup) sheet).getChildCount() - 1) : null;
    }

    void closeSheet() { closeSheet(true); }

    void closeSheet(boolean animate) {
        if (sheet == null) return;
        View card = sheetCard(sheet);
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(sheet.getWindowToken(), 0);
        // tall sheets (the widget picker) slide all the way down; small cards drop a little as they fade
        float dy = card == null ? 0 : card.getHeight() > root.getHeight() / 2 ? card.getHeight() : U.dp(40);
        root.dismiss(sheet, card, dy, 1f, animate);
        sheet = null;
        updateSystemBars();
    }

    void showQuickMenu() { showQuickMenu(true); }

    /** self: it opens by itself; otherwise the finger that pulls it down moves it. */
    private void showQuickMenu(boolean self) {
        closeQuickMenu(false);
        quick = new QuickMenu(this);
        root.addView(quick, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (self) quick.open();
        updateSystemBars();
    }

    void closeQuickMenu() { closeQuickMenu(true); }

    /** Back up at the finger's speed (screens a second, up is negative). */
    void closeQuickMenu(float v) {
        if (quick == null) return;
        QuickMenu q = quick;
        quick = null;
        q.leave(v, () -> { q.gone(); root.removeView(q); });
        updateSystemBars();
    }

    void closeQuickMenu(boolean animate) {
        if (quick == null) return;
        if (animate && root.isShown()) { closeQuickMenu(0f); return; }
        QuickMenu q = quick;
        quick = null;
        q.gone();
        root.removeView(q);
        updateSystemBars();
    }

    void onEmptyLongPress() {
        if (root.state != DragLayer.IDLE || edit != null) return;
        if (prefs.locked()) { U.toast(this, "Home layout is locked. Unlock it in Horizon settings."); return; }
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        showSheet(lookSheet());
    }

    /**
     * The Look sheet (hold an empty spot on Home): the glass slider from clear to frosted with a live preview,
     * motion, light that follows tilt, and everything the long press offered before.
     */
    private View lookSheet() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Glass.look ? 0x29000000 : pal.scrim); // light: the glass changes on Home behind it too
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> closeSheet());
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        Sq bg = U.round(pal.solid, U.R_SHEET + 2).floating(pal.fg);
        if (pal.rim != 0) bg.setStroke(U.dp(1), pal.rim);
        card.setBackground(bg);
        card.setPadding(U.dp(16), 0, U.dp(16), U.dp(6));
        card.setClickable(true);
        View grab = new View(this);
        grab.setBackground(U.round(U.alpha(pal.fg, 0.42f), 3));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(U.dp(38), U.dp(5));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.setMargins(0, U.dp(8), 0, U.dp(2));
        card.addView(grab, glp);
        FrameLayout head = new FrameLayout(this);
        TextView h = U.text(this, 17, pal.fg, U.MEDIUM);
        h.setText("Customize");
        head.addView(h, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        head.addView(orb(Symbol.GEAR, "Horizon settings", 38, () -> { closeSheet(); startSafely(new Intent(this, SettingsActivity.class)); }), new FrameLayout.LayoutParams(U.dp(38), U.dp(38), Gravity.START | Gravity.CENTER_VERTICAL));
        head.addView(orb(Symbol.CLOSE, "Close", 38, this::closeSheet), new FrameLayout.LayoutParams(U.dp(38), U.dp(38), Gravity.END | Gravity.CENTER_VERTICAL));
        card.addView(head, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(48)));

        LinearLayout r1 = new LinearLayout(this);
        r1.setPadding(0, U.dp(14), 0, U.dp(18));
        r1.addView(tile(Symbol.GRID, "Widgets", () -> openWidgets(null, Item.DESKTOP)));
        r1.addView(tile(Symbol.STACK, "My widgets", this::showCustomWidgets));
        r1.addView(tile(Symbol.NOTE, "Now Playing", this::addMediaTile));
        r1.addView(tile(Symbol.PHOTO, "Wallpaper", () -> startSafely(Intent.createChooser(new Intent(Intent.ACTION_SET_WALLPAPER), "Set wallpaper"))));
        r1.addView(tile(Symbol.PALETTE, "Style", () -> startSafely(new Intent(this, SettingsActivity.class).putExtra("section", SettingsActivity.APPEARANCE))));
        card.addView(r1);

        if (Glass.look) {
            LinearLayout g = group(card);
            String say = null;
            if (Glass.enabled) {
                LinearLayout ends = new LinearLayout(this);
                ends.setGravity(Gravity.CENTER_VERTICAL);
                TextView a = U.text(this, 15, pal.fg2, U.REGULAR), b = U.text(this, 15, pal.fg2, U.REGULAR);
                a.setText("Clear");
                b.setText("Frosted");
                ends.addView(a);
                ends.addView(glassSlider(), new LinearLayout.LayoutParams(0, U.dp(54), 1));
                ends.addView(b);
                g.addView(ends);
                if (!GlassFx.active()) say = !GlassFx.supported() ? "Clear to frosted glass needs Android 13 or later."
                        : !WallpaperView.file(this).exists() ? "Glass shows your wallpaper once Horizon has a copy of it: Wallpaper, above."
                        : "Battery saver is on, so the glass is simpler for now.";
            } else say = "Liquid Glass is off in Horizon settings, so panels are plain.";
            if (say != null) {
                TextView n = U.text(this, 13, pal.fg2, U.REGULAR);
                n.setText(say);
                n.setPadding(0, Glass.enabled ? 0 : U.dp(14), 0, U.dp(14));
                g.addView(n);
            }
        }
        LinearLayout ed = group(card);
        ed.addView(plainRow("Edit Home", () -> { closeSheet(); startEdit(null); }));
        LinearLayout nx = group(card);
        LinearLayout nr = new LinearLayout(this);
        nr.setGravity(Gravity.CENTER_VERTICAL);
        nr.setMinimumHeight(U.dp(54));
        TextView nt = U.text(this, 16, pal.fg, U.REGULAR);
        String todo = Next.get(prefs.sp);
        nt.setText(todo.isEmpty() ? "Next, I will\u2026" : "Next: " + todo);
        nt.setSingleLine(true);
        nt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nr.addView(nt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        ImageView nc = new ImageView(this);
        nc.setImageDrawable(new Glyph(Glyph.CHEVRON, pal.fg2));
        nr.addView(nc, new LinearLayout.LayoutParams(U.dp(18), U.dp(18)));
        nr.setOnClickListener(v -> { closeSheet(); editNext(); });
        nx.addView(nr);
        LinearLayout g = group(card);
        String mo = motionAllowed() ? prefs.motion() : "calm";
        g.addView(lookRow("Motion", new String[]{"Calm", "Fluid", "Lively"}, "calm".equals(mo) ? 0 : "lively".equals(mo) ? 2 : 1, i -> {
            prefs.sp.edit().putString("motion", new String[]{"calm", "fluid", "lively"}[i]).apply();
            applyLook();
            if (!motionAllowed()) U.toast(this, "Animations are off on this phone, so motion stays calm");
        }));
        if (Glass.look) {
            View line = new View(this);
            line.setBackgroundColor(U.alpha(pal.fg, 0.12f));
            g.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, U.dp(0.7f))));
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(U.dp(54));
            TextView t = U.text(this, 16, pal.fg, U.REGULAR);
            t.setText("Light follows tilt");
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            IosSwitch sw = new IosSwitch(this, pal.dark);
            sw.set(prefs.tiltLight());
            sw.setContentDescription("Light follows tilt");
            sw.setOnCheckedChangeListener((b, on) -> { prefs.sp.edit().putBoolean("tiltLight", on).apply(); applyLook(); });
            row.setOnClickListener(v -> sw.toggle());
            row.addView(sw);
            g.addView(row);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(U.dp(10), 0, U.dp(10), insetBottom + U.dp(10));
        scrim.addView(card, lp);
        return scrim;
    }

    /** A line of text that leads somewhere. */
    private View plainRow(String label, Runnable r) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(U.dp(54));
        TextView t = U.text(this, 16, pal.fg, U.REGULAR);
        t.setText(label);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        ImageView c = new ImageView(this);
        c.setImageDrawable(new Glyph(Glyph.CHEVRON, pal.fg2));
        row.addView(c, new LinearLayout.LayoutParams(U.dp(18), U.dp(18)));
        row.setOnClickListener(v -> r.run());
        return row;
    }

    /** Clear to frosted: the glass follows the thumb live; the value is saved when you let go. */
    private android.widget.SeekBar glassSlider() {
        android.widget.SeekBar s = new android.widget.SeekBar(this);
        s.setMax(100);
        s.setProgress(Math.round(GlassFx.g * 100));
        s.setContentDescription("Glass, from clear to frosted");
        android.graphics.drawable.GradientDrawable track = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, new int[]{U.alpha(pal.fg, 0.2f), U.alpha(pal.fg, 0.2f)}),
                full = new android.graphics.drawable.GradientDrawable();
        track.setCornerRadius(U.dp(3));
        full.setCornerRadius(U.dp(3));
        full.setColor(pal.dark ? 0xff0a84ff : 0xff007aff);
        android.graphics.drawable.LayerDrawable bar = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{track,
                new android.graphics.drawable.ClipDrawable(full, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        for (int i = 0; i < 2; i++) { bar.setLayerHeight(i, U.dp(6)); bar.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL); }
        bar.setId(0, android.R.id.background);
        bar.setId(1, android.R.id.progress); // iOS: blue up to the thumb
        s.setProgressDrawable(bar);
        android.graphics.drawable.GradientDrawable thumb = new android.graphics.drawable.GradientDrawable();
        thumb.setColor(0xffffffff);
        thumb.setCornerRadius(U.dp(13));
        thumb.setSize(U.dp(38), U.dp(26));
        s.setThumb(thumb);
        s.setSplitTrack(false);
        s.setThumbOffset(U.dp(19));
        s.setPadding(U.dp(19), 0, U.dp(19), 0);
        s.setBackground(null);
        s.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                GlassFx.g = p / 100f;
                Glass.invalidateAll();
                s.setStateDescription(p < 15 ? "Clear" : p > 85 ? "Frosted" : p + " percent frosted");
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { prefs.sp.edit().putFloat("glassG", GlassFx.g).apply(); }
        });
        return s;
    }

    /** A label and a segmented choice, like the mock-up's Motion row. Each choice is a 48 dp target. */
    private View lookRow(String label, String[] options, int selected, java.util.function.IntConsumer pick) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(U.dp(58));
        TextView t = U.text(this, 16, pal.fg, U.REGULAR);
        t.setText(label);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout seg = new LinearLayout(this);
        seg.setBackground(U.round(pal.dark || Glass.look ? 0x3d000000 : 0x14000000, 24));

        TextView[] b = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int k = i;
            b[i] = U.text(this, 15, pal.fg, U.MEDIUM);
            b[i].setText(options[i]);
            b[i].setGravity(Gravity.CENTER);
            b[i].setMinWidth(U.dp(60));
            b[i].setPadding(U.dp(12), 0, U.dp(12), 0);
            b[i].setClickable(true);
            b[i].setOnClickListener(v -> {
                for (int j = 0; j < b.length; j++) markSeg(b[j], label, j == k);
                pick.accept(k);
            });
            markSeg(b[i], label, i == selected);
            seg.addView(b[i], new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(48)));
        }
        row.addView(seg);
        row.setMinimumHeight(U.dp(52));
        return row;
    }

    private void markSeg(TextView b, String group, boolean on) {
        b.setBackground(on ? new android.graphics.drawable.InsetDrawable(U.round(U.alpha(pal.fg, 0.24f), 18), U.dp(4)) : null);
        b.setSelected(on);
        b.setContentDescription(group + ": " + b.getText() + (on ? ", selected" : ""));
    }

    /** An inset group on the sheet, like a section of iOS settings. */
    private LinearLayout group(LinearLayout card) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setPadding(U.dp(16), 0, U.dp(12), 0);
        // on glass, a darker well under the white type (a lighter one lowered its contrast below 4.5:1)
        g.setBackground(U.round(Glass.look ? 0x2e000000 : pal.sunk, 26).flat());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = U.dp(12);
        card.addView(g, lp);
        return g;
    }

    /** A round button with a filled symbol, as in the Control Center. */
    private ImageView orb(int symbol, String name, int size, Runnable r) {
        ImageView v = new ImageView(this);
        int in = Math.round(U.dp(size) * (size < 50 ? 0.29f : 0.27f));
        v.setImageDrawable(new Symbol(symbol, pal.fg));
        v.setPadding(in, in, in, in);
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        d.setColor(U.alpha(pal.fg, 0.14f));
        v.setBackground(d);
        v.setContentDescription(name);
        if (r != null) v.setOnClickListener(x -> r.run());
        return v;
    }

    private View tile(int symbol, String label, Runnable r) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView o = orb(symbol, null, 58, null);
        t.addView(o, new LinearLayout.LayoutParams(U.dp(58), U.dp(58)));
        TextView tv = U.text(this, 12, pal.fg, U.REGULAR);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, U.dp(7), 0, 0);
        t.addView(tv);
        t.setOnClickListener(v -> { if (sheet != null) closeSheet(); r.run(); });
        t.setOnTouchListener((v, e) -> { // gives under the finger and springs back
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) o.animate().scaleX(0.9f).scaleY(0.9f).setDuration(110).start();
            else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)
                o.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 1.7f, 0.4f, 1f)).start();
            return false;
        });
        t.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return t;
    }

    private void addMediaTile() {
        Item m = new Item();
        m.type = Item.MEDIA;
        m.spanX = Math.min(4, cols);
        m.spanY = 2;
        place(m, true);
    }

    // ====================================================================== weather on the clock header

    /** Current conditions from Open-Meteo at your approximate location (and in the second city), refreshed at most every 30 minutes. */
    void refreshWeather(boolean force) {
        refreshCity(force);
        if (glance == null && clockCard == null) return;
        if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            showWeather(null, true);
            return;
        }
        final String units = prefs.units();
        if (wx != null && !units.equals(wx.units)) wx = null; // the other unit's number
        if (wx == null) wx = Wx.saved(prefs.sp.getString("wxLast", ""), units); // just started: the last weather, if it is still about right, until the new one is here
        showWeather(wx, false);
        String knownTown = prefs.sp.getString("wxPlace", "");
        if (glance != null && !knownTown.isEmpty()) glance.setPlace(knownTown); // remembered across restarts
        if (!force && System.currentTimeMillis() - wxAt < 30 * 60_000L) return;
        wxAt = System.currentTimeMillis();
        if (cloud == null) cloud = new Cloud(this);
        cloud.locate(fix -> {
            if (fix == null) { runOnUiThread(this::weatherFailed); return; }
            cloud.fetchText(Wx.url(fix[0], fix[1], units), (ok, body) -> runOnUiThread(() -> {
                if (!ok) { weatherFailed(); return; }
                if (!units.equals(prefs.units())) return; // changed meanwhile: the answer in the new unit is on its way
                try {
                    wx = Wx.read(body, units);
                    prefs.sp.edit().putString("wxLast", wx.save()).apply();
                    showWeather(wx, false);
                } catch (Exception e) { weatherFailed(); }
            }));
        }, place -> {
            String town = place == null ? "" : String.valueOf(place).trim();
            if (town.isEmpty()) return; // no name for this spot: keep the town we know
            prefs.sp.edit().putString("wxPlace", town).apply();
            runOnUiThread(() -> { if (glance != null) glance.setPlace(town); });
        });
    }

    /** On the weather card, and small on the clock. */
    private void showWeather(Wx w, boolean ask) {
        if (glance != null) glance.setWeather(w, ask);
        if (clockCard != null) clockCard.setWeather(w, ask);
    }

    /** No weather this time (no fix, offline, a bad answer): try again in about a minute, while Home is on screen. */
    private void weatherFailed() {
        if (wx != null && wx.old()) { // last night's weather is not today's
            wx = null;
            showWeather(null, false);
        }
        wxAt = System.currentTimeMillis() - 29 * 60_000L;
        retryWeather();
    }

    private void retryWeather() {
        handler.removeCallbacks(weatherRetry);
        handler.postDelayed(weatherRetry, 61_000L);
    }

    private final Runnable weatherRetry = () -> { if (resumedNow) refreshWeather(false); };

    /** The weather in the city picked in Settings. It needs no location: the town's place on the map is kept with its name. */
    private void refreshCity(boolean force) {
        final Town t = Town.chosen(prefs.sp);
        if (glance != null && (t == null || cityCard != null)) glance.setCity(null, null);
        if (cityCard == null && (glance == null || t == null)) return;
        if (cityCard != null) cityCard.setPlace(t == null ? "" : t.name);
        if (t == null) { cityCard.setWeather(null, true); return; }
        final String key = t.toString(), units = prefs.units();
        if (!key.equals(cityOf) || cityWx != null && !units.equals(cityWx.units)) { cityWx = null; cityAt = 0; }
        cityOf = key;
        if (cityWx == null) {
            String[] s = prefs.sp.getString("wx2Last", "").split("\n", 2);
            if (s.length == 2 && s[0].equals(key)) cityWx = Wx.saved(s[1], units);
        }
        showCity(t);
        if (!force && System.currentTimeMillis() - cityAt < 30 * 60_000L) return;
        cityAt = System.currentTimeMillis();
        if (cloud == null) cloud = new Cloud(this);
        cloud.fetchText(Wx.url(t.lat, t.lon, units), (ok, body) -> runOnUiThread(() -> {
            if (!key.equals(cityOf) || !units.equals(prefs.units())) return; // another city or unit meanwhile: its answer is on its way
            try {
                if (!ok) throw new java.io.IOException(body);
                cityWx = Wx.read(body, units);
                prefs.sp.edit().putString("wx2Last", key + "\n" + cityWx.save()).apply();
            } catch (Exception e) {
                if (cityWx != null && cityWx.old()) cityWx = null;
                cityAt = System.currentTimeMillis() - 29 * 60_000L;
                retryWeather();
            }
            showCity(t);
        }));
    }

    /** On its own card if there is one, else small on the weather card. */
    private void showCity(Town t) {
        if (cityCard != null) cityCard.setWeather(cityWx, false);
        else if (glance != null) glance.setCity(t.name, cityWx);
    }

    /** The second city's forecast; before one is picked, the list to pick it from. */
    void onCityTap() {
        Town t = Town.chosen(prefs.sp);
        if (t == null) { pickCity(); return; }
        startSafely(new Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, "weather " + t.name + ", " + t.where()));
    }

    private void pickCity() { startSafely(new Intent(this, SettingsActivity.class).putExtra("section", SettingsActivity.SECOND_CITY)); }

    /** Set once the phone has said how tall its bars are (the lower one can be 0, with its gesture hint hidden). */
    private boolean insetsKnown;

    void onWeatherTap() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
        } else openWeatherApp();
    }

    /** Samsung Weather first, then any other weather app installed, then a weather search. */
    void openWeatherApp() {
        Intent[] tries = {
                new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("samsungweather://")).setPackage("com.sec.android.daemonapp"),
                getPackageManager().getLaunchIntentForPackage("net.oneplus.weather"),
                getPackageManager().getLaunchIntentForPackage("wangdaye.com.geometricweather"),
                getPackageManager().getLaunchIntentForPackage("com.google.android.apps.weather"),
        };
        for (Intent i : tries) if (tryStart(i)) return;
        startSafely(new Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, "weather"));
    }

    /** Google Clock if it is installed, else the phone's own clock app. */
    void openClock() {
        if (tryStart(getPackageManager().getLaunchIntentForPackage("com.google.android.deskclock"))) return;
        startSafely(direct(new Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)));
    }

    /** The calendar in Outlook (where the meetings live), else whatever calendar app is set. */
    void openOutlookCalendar() {
        android.net.Uri today = android.provider.CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(String.valueOf(System.currentTimeMillis())).build();
        if (tryStart(new Intent(Intent.ACTION_VIEW).setDataAndType(today, "time/epoch").setPackage("com.microsoft.office.outlook"))) return;
        if (tryStart(getPackageManager().getLaunchIntentForPackage("com.microsoft.office.outlook"))) return;
        startSafely(new Intent(Intent.ACTION_VIEW, today));
    }

    private boolean tryStart(Intent i) {
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); return true; } catch (Exception e) { return false; }
    }

    void onDoubleTap() {
        if (edit != null) return;
        switch (prefs.doubleTapAction()) {
            case "lock":
                if (!LockService.lock()) {
                    U.toast(this, "Turn on Horizon in Accessibility to lock with a double-tap");
                    startSafely(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                }
                break;
            case "menu": showQuickMenu(); break;
            case "drawer": allApps.open(false); break;
            default: break;
        }
    }

    void expandShade() {
        try {
            Object sbm = getSystemService("statusbar");
            sbm.getClass().getMethod("expandNotificationsPanel").invoke(sbm);
        } catch (Exception ignored) { }
    }

    // ====================================================================== Widgets page

    // ====================================================================== widgets

    boolean hasWidgets(Apps.App a) {
        try {
            for (AppWidgetProviderInfo w : awm.getInstalledProvidersForProfile(a.user))
                if (w.provider.getPackageName().equals(a.pkg)) return true;
        } catch (Exception ignored) { }
        return false;
    }

    /**
     * Horizon's own widgets. Each entry: {glyph, name, what it adds}. New custom widgets are added to this list.
     */
    /** Horizon's own cards, in the widget list by themselves. */
    void showCustomWidgets() { openWidgets(getPackageName(), Item.DESKTOP); }

    /** The ones that have a place of their own: {symbol, name, what it does}. */
    Object[][] customWidgets() {
        return new Object[][]{
                {Glyph.APPS, "Suggested apps", (Runnable) this::addSuggested},
                {Glyph.SUN, "Weather and clock", (Runnable) this::addClockCard},
                {Glyph.CLOUD, "Weather in a second city", (Runnable) this::pickCity},
                {Glyph.MUSIC, "Now Playing", (Runnable) this::addMediaTile},
        };
    }

    /** One of Horizon's small cards (see InfoCard) goes where a picked widget would go. */
    void addCard(String kind, long target, long stack) {
        closeSheet();
        cancelWidget();
        Item it = new Item();
        it.type = Item.CARD;
        it.provider = kind;
        it.container = target;
        it.spanX = target == Item.PANEL ? 2 : (cols + 1) / 2;
        it.spanY = 2;
        pendingStack = stack;
        pendingWidget = it;
        finishWidget();
        if (edit != null) afterEdit();
    }

    /** The ones on Home, in stacks and on the Widgets page. */
    final java.util.Set<InfoCard> infoCards = new java.util.HashSet<>();

    /** kind null: all of them. */
    void updateInfo(String kind) {
        for (InfoCard c : new ArrayList<>(infoCards)) if (kind == null || kind.equals(c.kind)) c.update(kind != null);
    }

    private double[] lastFix;
    private long fixAt;

    /** Where the phone is, roughly; two cards that ask together share one answer. */
    void whereabouts(java.util.function.Consumer<double[]> to) {
        if (lastFix != null && android.os.SystemClock.elapsedRealtime() - fixAt < 15 * 60_000L) { to.accept(lastFix); return; }
        if (cloud == null) cloud = new Cloud(this);
        cloud.locate(fix -> { if (fix != null) { lastFix = fix; fixAt = android.os.SystemClock.elapsedRealtime(); } to.accept(fix != null ? fix : lastFix); }, place -> { });
    }

    void fetch(String url, Cloud.Reply r) {
        if (cloud == null) cloud = new Cloud(this);
        cloud.fetchText(url, r);
    }

    /** A card can't show anything yet: asks for what it needs. */
    void allowFor(String kind) {
        switch (kind) {
            case "day": askOr(android.Manifest.permission.READ_CALENDAR, REQ_CAL); break;
            case "fly": case "sky":
                if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) updateInfo(kind);
                else askOr(android.Manifest.permission.ACCESS_COARSE_LOCATION, REQ_LOC);
                break;
            case "screen": startSafely(new Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)); break;
            case "waiting": startSafely(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); break;
        }
    }

    /** Android stops showing its question after two times no: then the app's settings page has the switch. */
    private void askOr(String permission, int code) {
        String key = "asked:" + permission;
        android.content.SharedPreferences sp = getSharedPreferences("history", MODE_PRIVATE);
        if (sp.getBoolean(key, false) && !shouldShowRequestPermissionRationale(permission))
            startSafely(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        else requestPermissions(new String[]{permission}, code);
        sp.edit().putBoolean(key, true).apply();
    }

    void openCalendar(View v) {
        for (String c : CALENDARS) { Apps.App a = apps.first(c); if (a != null) { launchNow(a, v); return; } }
        startSafely(new Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis())));
    }

    private List<String> dues() {
        List<String> out = new ArrayList<>();
        long today = java.time.LocalDate.now().toEpochDay();
        for (String s : prefs.sp.getString("due", "").split("\n"))
            try { if (s.indexOf('|') > 0 && Long.parseLong(s.substring(0, s.indexOf('|'))) >= today) out.add(s); } catch (NumberFormatException ignored) { }
        return out; // past ones go when the list is saved next
    }

    private void saveDues(List<String> all) {
        prefs.sp.edit().putString("due", String.join("\n", all)).apply();
        updateInfo("due");
    }

    void dueMenu(View v) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{Glyph.PLUS, "Add a deadline", (Runnable) this::addDue});
        List<String> all = dues();
        java.util.Collections.sort(all, (a, b) -> Long.compare(Long.parseLong(a.substring(0, a.indexOf('|'))), Long.parseLong(b.substring(0, b.indexOf('|')))));
        for (String s : all.subList(0, Math.min(8, all.size())))
            rows.add(new Object[]{Glyph.CHECK, "Done: " + s.substring(s.indexOf('|') + 1), (Runnable) () -> { List<String> now = dues(); now.remove(s); saveDues(now); }});
        root.showPopup(new Popup(this, rows.toArray(new Object[0][])), U.rectIn(v, root));
    }

    void addDue() {
        Ask.line(this, pal.dark, "What is due?", "NSF proposal", "", name -> {
            if (name.isEmpty()) return;
            java.time.LocalDate t = java.time.LocalDate.now();
            android.app.DatePickerDialog p = new android.app.DatePickerDialog(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert, (x, y, m, d) -> {
                List<String> all = dues();
                all.add(java.time.LocalDate.of(y, m + 1, d).toEpochDay() + "|" + name.replace('\n', ' '));
                saveDues(all);
            }, t.getYear(), t.getMonthValue() - 1, t.getDayOfMonth());
            p.getDatePicker().setMinDate(System.currentTimeMillis() - 1000);
            p.show();
            dialog = p;
        });
    }

    /** Puts the clock & weather card back at the top of Home (or says where it already is). */
    private void addClockCard() {
        Item weather = null, clock = null;
        for (Item i : store.items) if (i.type == Item.GLANCE && !GlanceView.isCity(i)) { if (GlanceView.isClock(i)) clock = i; else weather = i; }
        if (weather != null && clock != null) { workspace.snapTo(homeIndex()); U.toast(this, "Weather and clock are already on Home"); return; }
        if (weather != null) { addClockBehind(weather); bind(); workspace.snapTo(homeIndex()); return; }
        if (clock != null) { // only the clock is there: it becomes the weather card, with a new clock behind it
            clock.provider = "";
            addClockBehind(clock);
            bind();
            workspace.snapTo(homeIndex());
            return;
        }
        prefs.sp.edit().putBoolean("glance", true).apply();
        Item g = new Item(); // into the first gap, as any other card: the icons stay where you put them
        g.type = Item.GLANCE;
        g.spanX = cols;
        g.spanY = 2;
        place(g, true);
        final int page = g.screen;
        addClockBehind(g);
        bind();
        workspace.snapTo(homeIndex() + page);
    }

    void openWidgets(String pkg, long target) { openWidgets(pkg, target, 0); }

    /** stack: the stack (or widget) a picked widget joins; it belongs to this picker only, so a cancelled one leaves nothing behind. */
    void openWidgets(String pkg, long target, long stack) {
        closeQuickMenu();
        showSheet(new WidgetPicker(this, pkg, target, stack));
    }

    int[] spanFor(AppWidgetProviderInfo info) { return spanFor(info, home); }

    /** A widget's natural size in cells of the given grid, from the size the app asks for. */
    int[] spanFor(AppWidgetProviderInfo info, CellLayout g) {
        int width = (root.getWidth() > 0 ? root.getWidth() : getResources().getDisplayMetrics().widthPixels) - U.dp(28);
        int cw = g.cellW > 1 ? g.cellW : Math.max(1, width / g.cols);
        int ch = g.cellH > 1 ? g.cellH : Math.round(cw * g.aspect);
        int sx, sy;
        if (info.minWidth > 0 && info.minHeight > 0) {
            sx = (int) Math.ceil((info.minWidth + U.dp(8)) / (double) cw);
            sy = (int) Math.ceil((info.minHeight + U.dp(8)) / (double) ch);
        } else if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0) {
            sx = info.targetCellWidth * g.cols / 4;
            sy = info.targetCellHeight;
        } else {
            sx = g.cols;
            sy = 2;
        }
        return new int[]{Math.max(1, Math.min(g.cols, sx)), Math.max(1, Math.min(6, sy))};
    }

    /** Natural size on the Widgets page for an item saved before the page became a grid. */
    int[] panelSpanFor(Item it) {
        if (it.type == Item.MEDIA) return new int[]{4, 2};
        AppWidgetProviderInfo info = it.widgetId >= 0 ? awm.getAppWidgetInfo(it.widgetId) : null;
        return info != null ? spanFor(info, panels.get(0).grid) : new int[]{4, 2};
    }

    void addWidget(AppWidgetProviderInfo info, long target) { addWidget(info, target, 0); }

    void addWidget(AppWidgetProviderInfo info, long target, long stack) {
        closeSheet();
        cancelWidget(); // an earlier add still waiting on a system screen is dropped, not merged into this one
        pendingStack = stack;
        int[] span = spanFor(info, target == Item.PANEL ? currentPanel().grid : home);
        Item it = new Item();
        it.type = Item.WIDGET;
        it.container = target;
        it.spanX = span[0];
        it.spanY = span[1];
        it.provider = info.provider.flattenToString();
        it.pkg = info.provider.getPackageName();
        it.user = apps.serial(info.getProfile());
        int id = host.allocateAppWidgetId();
        it.widgetId = id;
        pendingWidget = it;
        pendingInfo = info;
        boolean bound;
        try { bound = awm.bindAppWidgetIdIfAllowed(id, info.getProfile(), info.provider, null); } catch (Exception e) { bound = false; }
        if (bound) {
            configureOrFinishWidget();
        } else {
            Intent i = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.getProfile());
            try { startActivityForResult(i, REQ_BIND); } catch (Exception e) { cancelWidget(); U.toast(this, "Couldn't add that widget"); }
        }
    }

    private void configureOrFinishWidget() {
        AppWidgetProviderInfo info = pendingInfo;
        boolean optional = Build.VERSION.SDK_INT >= 28
                && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0;
        if (info.configure != null && !optional) {
            try {
                host.startAppWidgetConfigureActivityForResult(this, pendingWidget.widgetId, 0, REQ_CONFIG, configureOptions());
                return;
            } catch (Exception ignored) { }
        }
        finishWidget();
    }

    private long pendingStack;

    private void finishWidget() {
        Item it = pendingWidget;
        pendingWidget = null;
        pendingInfo = null;
        clearPendingWidget(it.pkg);
        if (allApps.progress() > 0f) allApps.close(); // chosen from an app's menu in the drawer: show where it went
        Item st = pendingStack != 0 ? store.byId(pendingStack) : null;
        pendingStack = 0;
        handler.post(this::maybeRecreate);
        if (st != null && stackable(st)) {
            store.add(it);
            stackInto(st, it);
            StackView.remember(this, it.container, it.x); // in front, so you see it arrive
            reloadLayouts();
            return;
        }
        if (it.container == Item.PANEL) {
            WidgetPanel wp = currentPanel();
            it.screen = wp.page + 1;
            int[] at = store.findFree(Item.PANEL, it.screen, 4, rowsFor(wp.grid, it.spanY), it.spanX, it.spanY, it);
            it.x = at != null ? at[0] : 0;
            it.y = at != null ? at[1] : rowsFor(wp.grid, 0);
            store.add(it);
            store.save();
            wp.rebuild();
            workspace.snapTo(firstPanelIndex() + wp.page);
            final int y = it.y;
            wp.post(() -> wp.smoothScrollTo(0, Math.max(0, wp.grid.getTop() + y * wp.grid.cellH - wp.getHeight() / 3)));
        } else {
            place(it, true);
        }
    }

    private void cancelWidget() {
        if (pendingWidget != null) { try { host.deleteAppWidgetId(pendingWidget.widgetId); } catch (Exception ignored) { } }
        pendingWidget = null;
        pendingInfo = null;
        pendingStack = 0;
        handler.post(this::maybeRecreate);
    }

    /** Resize handles for any tile, widget or card on Home or the Widgets page. */
    void showResize(View v) {
        Item i = (Item) v.getTag();
        if (i == null || prefs.locked()) return;
        CellLayout cl = layoutOf(i);
        if (cl == null || cl == hotseat) return;
        int minX = 1, minY = 1; // every widget resizes both ways, also one whose app only announces sideways
        if (v instanceof WidgetFrame && ((WidgetFrame) v).info != null) {
            AppWidgetProviderInfo info = ((WidgetFrame) v).info;
            if (info.minResizeWidth > 0 && cl.cellW > 0) minX = (int) Math.ceil(info.minResizeWidth / (double) cl.cellW);
            if (info.minResizeHeight > 0 && cl.cellH > 0) minY = (int) Math.ceil(info.minResizeHeight / (double) cl.cellH);
        }
        if (i.type == Item.GLANCE) { minX = 2; minY = 1; }
        root.showResize(new ResizeFrame(this, v, i, cl, Math.min(minX, i.spanX), Math.min(minY, i.spanY)));
    }

    // ====================================================================== system integration

    boolean isDefaultHome() {
        Intent h = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo r = getPackageManager().resolveActivity(h, PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    @Override
    public void onPageScroll(float pos, float feedP) {
        pagePos = pos;
        // the page left of Home is opaque (the app library's colors): past halfway, the status bar follows it
        boolean onPage = feed != null && Math.abs(pos - workspace.feedPage()) < 0.5f;
        if (onPage != onFeedPage) { onFeedPage = onPage; updateSystemBars(); }
        indicator.setPos(pos);
        updateBottom();
        if (wallpaper.active()) applyTilt(); else updateWallpaper();
    }

    /** Parallax: the wallpaper pans with the pages and drifts gently with Home scrolling. */
    private void updateWallpaper() {
        android.os.IBinder token = root.getWindowToken();
        if (token == null) return;
        WallpaperManager wm = WallpaperManager.getInstance(this);
        int pages = Math.max(1, workspace.getChildCount());
        try {
            if (prefs.parallax() && pages > 1) {
                wm.setWallpaperOffsetSteps(1f / (pages - 1), 1f);
                int max = Math.max(1, home.getHeight() - homeScroll.getHeight());
                float y = 0.5f + 0.3f * (Math.min(1f, homeScroll.getScrollY() / (float) max) - 0.5f) + tiltY * 0.06f;
                wm.setWallpaperOffsets(token, U.clamp(pagePos / (pages - 1) + (prefs.parallax() ? tiltX : 0f) * 0.03f, 0f, 1f), U.clamp(y, 0f, 1f));
            } else {
                wm.setWallpaperOffsetSteps(1f, 1f);
                wm.setWallpaperOffsets(token, 0.5f, 0.5f);
            }
        } catch (Exception ignored) { }
    }

    @Override
    public void onPageChanged(int page) {
        if (feed != null && page == workspace.feedPage()) { if (feed.warmed()) feed.refresh(); else warmFeedSoon(); } // reached before the warm-up
        if (feed != null && page != workspace.feedPage()) feed.pageLeft(); // no pull-to-refresh gap left on a page you can't see
        if (page != homeIndex()) quietCloseInline();
        if (edit != null) edit.dress(); // "Move here" depends on the page
        updateChip();
        updateSystemBars();
    }

    private boolean drawerAnimating, drawerOver;

    /** Asks the variable-refresh display for its top rate while something moves (it otherwise idles as low as 20 Hz,
     *  which makes a sliding drawer judder and look doubled). Back to the system default when still. */
    void fast(boolean on) {
        if (Build.VERSION.SDK_INT < 35) return;
        if (!on && drawerAnimating) return;
        float r = on ? View.REQUESTED_FRAME_RATE_CATEGORY_HIGH : View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT;
        root.setRequestedFrameRate(r);
        allApps.setRequestedFrameRate(r);
        workspace.setRequestedFrameRate(r);
    }

    void onDrawerProgress(float p) {
        drawerProgress = p;
        // While the drawer slides, Home and the drawer are drawn from cached layers: fading a screen full of
        // widgets otherwise redraws everything off-screen every frame and the animation drops frames (ghosting).
        boolean anim = p > 0f && p < 1f;
        if (anim != drawerAnimating) {
            drawerAnimating = anim;
            int t = anim ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
            workspace.setLayerType(t, null);
            bottom.setLayerType(t, null);
            // the drawer's content is cached; its glass background is drawn fresh, so it shows what is behind it now
            if (Glass.look) for (int i = 0; i < allApps.getChildCount(); i++) allApps.getChildAt(i).setLayerType(t, null);
            else allApps.setLayerType(t, null);
            fast(anim);
        }
        workspace.setVisibility(p >= 1f ? View.INVISIBLE : View.VISIBLE); // fully covered: don't draw Home at all
        // redraw the whole screen while the drawer moves: partial redraws left stale copies of the drawer on the
        // display (visible to the eye, never in screenshots, because a screenshot redraws everything)
        root.invalidate();
        if (wallpaper != null) wallpaper.invalidate();
        workspace.setAlpha(1f - p);
        float s = 1f - 0.04f * p;
        workspace.setScaleX(s);
        workspace.setScaleY(s);
        updateBottom();
        boolean over = p > 0.5f;
        if (over != drawerOver || p == 0f || p == 1f) { drawerOver = over; updateSystemBars(); }
        // back on Home: the tilt starts again, but not while an app opened from the drawer is in front (onResume does it)
        if (p == 1f) stopTiltQuiet(); else if (p == 0f && sensors != null && tiltOff && resumedNow) startTilt();
    }

    private void updateBottom() {
        float away = Math.min(1f, pagePos < homeIndex() ? homeIndex() - pagePos : pagePos > lastHomeIndex() ? pagePos - lastHomeIndex() : 0f);
        if (focus != null) away = Math.min(away, Math.max(0f, pagePos)); // the panel is back on the focus page
        float a = (1f - away) * (1f - drawerProgress) * backPanel;
        bottom.setAlpha(a);
        bottom.setTranslationY(away * U.dp(56));
        bottom.setVisibility(a < 0.02f ? View.INVISIBLE : View.VISIBLE);
    }

    private boolean onFeedPage;

    private void updateSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null || root == null) return;
        boolean overPanel = drawerProgress > 0.5f || sheet != null || quick != null || folder != null || onFeedPage;
        boolean light = quick != null ? false : overPanel ? Color.luminance(pal.solid | 0xff000000) > 0.5f : darkText;
        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        c.setSystemBarsAppearance(light ? mask : 0, mask);
        if (prefs.statusBar() || overPanel) c.show(WindowInsets.Type.statusBars());
        else {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.statusBars());
        }
    }

    /** Dock size changed: apps that no longer fit move to Home. */
    private void fixDock() {
        int n = prefs.dockCount();
        for (Item i : new ArrayList<>(store.items)) {
            if (i.container != Item.HOTSEAT || i.x < n) continue;
            i.container = Item.DESKTOP;
            i.spanX = i.spanY = 1;
            setSpot(i, findSpot(i, 0));
        }
        store.save();
    }

    /** Clock and date header on or off. Turning it on makes room at the top. */
    private void ensureGlance() {
        Item g = null;
        for (Item i : store.items) if (i.type == Item.GLANCE && !GlanceView.isCity(i)) g = i;
        if (!prefs.glance()) {
            if (g != null) {
                for (Item i : new ArrayList<>(store.items)) if (i.type == Item.GLANCE && !GlanceView.isCity(i)) { store.items.remove(i); tidyStack(store.byId(i.container)); }
                // close the gap the card left at the top
                int top = Integer.MAX_VALUE;
                for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == 0) top = Math.min(top, i.y);
                if (top != Integer.MAX_VALUE && top > 0) for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == 0) i.y -= top;
                store.save();
            }
            return;
        }
        if (g != null) return;
        int h = 2;
        for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == 0) i.y += h; // other pages are untouched
        g = new Item();
        g.type = Item.GLANCE;
        g.spanX = cols;
        g.spanY = h;
        store.add(g);
        addClockBehind(g);
        store.save();
    }

    private void autoAdd(String pkg, UserHandle u) {
        if (!prefs.autoAdd()) return;
        long serial = apps.serial(u);
        for (Item i : store.items) if (pkg.equals(i.pkg) && i.user == serial) return;
        for (Apps.App a : apps.all) {
            if (!a.pkg.equals(pkg) || a.serial != serial) continue;
            place(Item.app(a), true, 0, false);
            return;
        }
    }

    // ====================================================================== app changes

    private void appsChanged() {
        apps.load();
        apps.clearIcons();
        shortcutIcons.clear();
        tileColors.clear();
        folderIcons.clear(); // dock folders draw their apps' icons: an updated icon shows there too
        bind();
        allApps.filter();
    }

    /**
     * Home tiles whose app isn't in the app list (Horizon misses removals and updates that happen while it isn't
     * running). A renamed launcher activity is followed and the tile keeps its place; an app uninstalled for that
     * profile leaves Home (folders collapse as in packageRemoved). Any other unshown app (disabled, profile paused)
     * stays but is marked away, so its cell takes drops; when it comes back to a cell something else has taken,
     * it moves to the nearest free cell.
     */
    private void reconcileHome() {
        boolean changed = false;
        List<Item> gone = new ArrayList<>();
        UserManager um = getSystemService(UserManager.class);
        for (Item i : store.items) {
            if (i.type != Item.APP || apps.get(i.key()) != null) continue;
            UserHandle u = um == null ? null : um.getUserForSerialNumber(i.user);
            if (u == null) continue; // profile not known right now: leave it
            try {
                List<android.content.pm.LauncherActivityInfo> acts = la.getActivityList(i.pkg, u);
                if (acts != null && !acts.isEmpty()) {
                    String cmp = acts.get(0).getComponentName().flattenToString();
                    if (!cmp.equals(i.cmp)) { i.cmp = cmp; i.title = String.valueOf(acts.get(0).getLabel()); changed = true; }
                    continue;
                }
                la.getApplicationInfo(i.pkg, 0, u); // still installed (disabled, or its profile is paused): keep
            } catch (PackageManager.NameNotFoundException e) {
                gone.add(i); // uninstalled for this profile
            } catch (Exception ignored) { } // can't tell: keep
        }
        List<Item> folders = new ArrayList<>();
        for (Item i : gone) {
            Item parent = store.byId(i.container);
            if (parent != null && parent.type == Item.FOLDER && !folders.contains(parent)) folders.add(parent);
            store.remove(i);
            changed = true;
        }
        collapseFolders(folders);
        // away flags, and room for an app that is back where something else now sits
        for (Item i : store.items) {
            boolean away = i.type == Item.APP && (i.container == Item.DESKTOP || i.container == Item.HOTSEAT) && apps.get(i.key()) == null;
            if (i.away && !away) {
                i.away = false;
                int c = i.container == Item.HOTSEAT ? prefs.dockCount() : cols, r = i.container == Item.HOTSEAT ? 1 : 400;
                if (!Store.fits(store.grid(i.container, i.screen, c, r, i), i.x, i.y, i.spanX, i.spanY)) {
                    int[] at = store.nearestFree(i.container, i.screen, c, r, i.spanX, i.spanY, i, i.x, i.y);
                    if (at == null && i.container == Item.HOTSEAT) { i.container = Item.DESKTOP; i.screen = 0; c = cols; r = 400; at = store.findFree(Item.DESKTOP, 0, c, r, 1, 1, i); }
                    if (at != null) { i.x = at[0]; i.y = at[1]; }
                }
                changed = true;
            } else if (away != i.away) { i.away = away; changed = true; }
        }
        if (changed) store.save();
    }

    /** A folder left with one app becomes that app; an empty one goes. */
    private void collapseFolders(List<Item> folders) {
        for (Item f : folders) {
            List<Item> kids = store.children(f.id);
            if (kids.isEmpty()) store.items.remove(f);
            else if (kids.size() == 1) {
                Item c = kids.get(0);
                c.container = f.container; c.screen = f.screen; c.x = f.x; c.y = f.y;
                c.spanX = f.container == Item.HOTSEAT ? 1 : f.spanX;
                c.spanY = f.container == Item.HOTSEAT ? 1 : f.spanY;
                store.items.remove(f);
            }
        }
    }

    private void packageRemoved(String pkg, UserHandle u) {
        long serial = apps.serial(u);
        List<Item> gone = new ArrayList<>();
        for (Item i : store.items)
            if ((i.type == Item.APP || i.type == Item.SHORTCUT || i.type == Item.WIDGET) && pkg.equals(i.pkg) && i.user == serial) gone.add(i);
        List<Item> folders = new ArrayList<>();
        for (Item i : gone) {
            Item parent = store.byId(i.container);
            if (parent != null && (parent.type == Item.FOLDER || parent.type == Item.STACK) && !folders.contains(parent)) folders.add(parent);
            deleteItem(i);
        }
        for (Item s : folders) tidyStack(s); // (does nothing to a folder)
        folders.removeIf(f -> f.type != Item.FOLDER);
        collapseFolders(folders);
        store.save();
        apps.load();
        bind();
        allApps.filter();
    }

    /** A dock set up before the 4-app default keeps its size (up to 5). */
    private void keepDockSize() {
        int max = -1;
        for (Item i : store.items) if (i.container == Item.HOTSEAT) max = Math.max(max, i.x);
        if (max >= prefs.dockCount() && !prefs.sp.contains("dockCount")) prefs.sp.edit().putInt("dockCount", Math.min(5, max + 1)).apply();
    }

    /** True when something on Home or the dock sits outside its grid (or on top of another tile), so fixGrid must run. */
    private boolean outOfGrid() {
        for (Item i : store.items) if (i.container == Item.DESKTOP && (i.x < 0 || i.y < 0 || i.x + i.spanX > cols)) return true;
        for (Item i : store.items) if (i.container == Item.HOTSEAT && i.x >= prefs.dockCount()) return true;
        for (int s = 0; s < store.screens(); s++) {
            java.util.Set<Long> taken = new java.util.HashSet<>();
            for (Item i : store.on(Item.DESKTOP, s)) {
                if (i.away) continue;
                for (int x = i.x; x < i.x + i.spanX; x++)
                    for (int y = i.y; y < i.y + i.spanY; y++) if (!taken.add(((long) x << 32) | (y & 0xffffffffL))) return true;
            }
        }
        return false;
    }

    /** Moves anything that ended up below the screen into the nearest free space that is visible. */
    private final Runnable settledOverflow = this::fixOverflow;

    /**
     * Each Home page: what sits below the screen moves to the nearest visible gap on its page at its own size, else to
     * the first page with room, else to a new page. Nothing is shrunk and nothing stays out of sight.
     */
    private void fixOverflow() {
        if (!home.isLaidOut() || !insetsKnown || root.state != DragLayer.IDLE) return;
        boolean moved = false;
        for (int s = 0; s < store.screens(); s++) {
            CellLayout g = s == 0 ? home : s - 1 < extraHomes.size() ? extraHomes.get(s - 1) : null;
            int fit = g != null && g.isLaidOut() ? g.fitRows : 0;
            if (fit <= 0) continue;
            List<Item> desk = store.on(Item.DESKTOP, s);
            int maxRow = 0;
            for (Item i : desk) if (!i.away) maxRow = Math.max(maxRow, i.y + i.spanY);
            if (maxRow <= fit) continue; // it fits now that the screen has settled: leave your layout alone
            desk.sort((a, b) -> a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x));
            for (Item i : desk) {
                if (i.away || i.y + i.spanY <= fit) continue;
                int sy = Math.min(i.spanY, fit);
                int[] at = store.nearestFree(Item.DESKTOP, s, cols, fit, i.spanX, sy, i, i.x, Math.min(i.y, fit - sy));
                if (at != null) { i.x = at[0]; i.y = at[1]; i.spanY = sy; }
                else setSpot(i, findSpot(i, s + 1 < store.screens() ? s + 1 : s));
                moved = true;
            }
        }
        if (moved) { store.save(); bind(); }
    }

    /**
     * Home the Pixel / One UI way: cards and widgets stacked from the top, app icons and folders gathered at the
     * bottom right above the dock, where the thumb is. Order is kept in both groups.
     */
    /** The clock card shares the weather's place: it is the next one when you swipe. */
    private void addClockBehind(Item weather) { addBehind(weather, "clock"); }

    /** The second city's own card (when it is not on the weather card) follows its setting: a new one goes behind the weather, or into the first gap when there is none. Returns a card it added. */
    private Item ensureCity() {
        Item have = null, weather = null;
        for (Item i : store.items) {
            if (GlanceView.isCity(i)) have = i;
            else if (i.type == Item.GLANCE && !GlanceView.isClock(i)) weather = i;
        }
        boolean want = Town.chosen(prefs.sp) != null && (weather == null || prefs.cityApart()); // else it is small on the weather card
        if (want == (have != null)) return null;
        if (!want) {
            store.items.remove(have);
            tidyStack(store.byId(have.container));
            store.compact();
            store.save();
            return null;
        }
        if (weather != null) {
            Item c = addBehind(weather, "city");
            StackView.remember(this, c.container, store.children(c.container).indexOf(c)); // in front, so you see it arrive
            return c;
        }
        Item c = new Item();
        c.type = Item.GLANCE;
        c.provider = "city";
        c.spanX = (cols + 1) / 2;
        c.spanY = 2;
        c.container = Item.DESKTOP;
        setSpot(c, findSpot(c, 0));
        store.add(c);
        store.save();
        return c;
    }

    private Item addBehind(Item weather, String kind) {
        Item c = new Item();
        c.type = Item.GLANCE;
        c.provider = kind;
        Item s = store.byId(weather.container);
        if (s == null || s.type != Item.STACK) {
            s = new Item();
            s.type = Item.STACK;
            s.container = weather.container; s.screen = weather.screen;
            s.x = weather.x; s.y = weather.y; s.spanX = weather.spanX; s.spanY = weather.spanY;
            store.add(s);
            weather.container = s.id;
            weather.x = weather.y = 0;
        }
        for (Item k : store.children(s.id)) if (k.x > weather.x) k.x++;
        c.container = s.id;
        c.x = weather.x + 1;
        store.add(c);
        StackView.remember(this, s.id, store.children(s.id).indexOf(weather));
        store.save();
        return c;
    }

    /** After cards were taken out of a stack: an empty one goes, one with a single card becomes that card. */
    private void tidyStack(Item s) {
        if (s == null || s.type != Item.STACK) return;
        List<Item> left = store.children(s.id);
        for (int k = 0; k < left.size(); k++) left.get(k).x = k;
        if (left.size() > 1) return;
        store.items.remove(s);
        for (Item r : left) {
            r.container = s.container; r.screen = s.screen;
            r.x = s.x; r.y = s.y; r.spanX = s.spanX; r.spanY = s.spanY;
        }
    }

    private Item cardOf(int type) {
        for (Item i : store.items) {
            if (i.type != type) continue;
            Item at = i.container == Item.DESKTOP ? i : store.byId(i.container);
            if (at != null && at.container == Item.DESKTOP && (at == i || at.type == Item.STACK)) return at;
        }
        return null;
    }

    /** Two full-width, one-row cards on top of each other become two squares in the same two rows. */
    private boolean pairCards(boolean fresh) {
        Item a = cardOf(Item.GLANCE), b = cardOf(Item.MEDIA);
        if (a == null || b == null || a == b || a.screen != b.screen || cols != 5 || a.spanX != cols || b.spanX != cols) return false;
        if (!fresh && (a.spanY != 1 || b.spanY != 1 || Math.abs(a.y - b.y) != 1)) return false;
        a.y = b.y = Math.min(a.y, b.y);
        a.x = 0;
        a.spanX = 3; // CellLayout draws 3 + 2 as equal halves
        b.x = 3;
        b.spanX = 2;
        a.spanY = b.spanY = 2;
        return true;
    }

    void anchorHome() {
        int fit = home.fitRows;
        if (fit <= 0) { home.post(this::anchorHome); return; }
        List<Item> big = new ArrayList<>(), small = new ArrayList<>();
        for (Item i : store.items) if (i.container == Item.DESKTOP && i.screen == 0) (i.isIcon() && i.spanX == 1 && i.spanY == 1 ? small : big).add(i);
        java.util.Comparator<Item> order = (a, b) -> a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x);
        big.sort(order);
        small.sort(order);
        for (Item i : big) { i.x = -100; i.y = -100; }
        for (Item i : small) { i.x = -100; i.y = -100; }
        List<Item> left = new ArrayList<>(); // no room on Home: they go to the next page (or a new one), never out of sight
        for (Item i : big) {
            int sx = Math.min(i.spanX, cols), sy = Math.min(i.spanY, fit);
            int[] at = store.findFree(Item.DESKTOP, 0, cols, fit, sx, sy, i);
            if (at == null) { left.add(i); continue; }
            i.x = at[0]; i.y = at[1]; i.spanX = sx; i.spanY = sy;
        }
        int rows = (small.size() + cols - 1) / cols, start = Math.max(0, fit - rows);
        for (int k = 0; k < small.size(); k++) {
            Item i = small.get(k);
            int tx = k % cols, ty = start + k / cols;
            boolean[][] g = store.grid(Item.DESKTOP, 0, cols, fit, i);
            if (ty < fit && Store.fits(g, tx, ty, 1, 1)) { i.x = tx; i.y = ty; continue; }
            int[] at = store.nearestFree(Item.DESKTOP, 0, cols, fit, 1, 1, i, tx, Math.min(ty, fit - 1));
            if (at != null) { i.x = at[0]; i.y = at[1]; }
            else left.add(i);
        }
        for (Item i : left) { i.screen = -1; } // not counted on page 1 while the others look for room
        for (Item i : left) setSpot(i, findSpot(i, 1));
        store.save();
        bind();
    }

    /**
     * After a column change, re-packs each Home page in reading order so the new grid fills without gaps. Sizes are
     * kept (full-width cards stay full width); what no longer fits on the screen moves on once it is measured
     * (fixOverflow).
     */
    private void reflow(int oldCols) {
        for (int s = 0; s < store.screens(); s++) {
            List<Item> desk = store.on(Item.DESKTOP, s);
            desk.sort((a, b) -> a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x));
            for (Item i : desk) { i.x = -100; i.y = -100; } // out of the way while placing
            for (Item i : desk) {
                if (i.spanX >= oldCols) i.spanX = cols; // full-width cards stay full width
                i.spanX = Math.min(i.spanX, cols);
                int[] at = store.findFree(Item.DESKTOP, s, cols, 400, i.spanX, i.spanY, i);
                i.x = at != null ? at[0] : 0;
                i.y = at != null ? at[1] : 0;
            }
        }
        store.save();
    }

    /**
     * Keeps every Home page's tiles inside its grid (after a column change, or a layout left damaged by an older
     * version: tiles parked at negative positions or piled on each other) and moves overlaps to the nearest gap on
     * the same page. Anything that ends up below the screen moves on once Home is measured (fixOverflow). Also puts
     * dock apps beyond the dock's size on Home.
     */
    private void fixGrid() {
        for (int s = 0; s < store.screens(); s++) {
            List<Item> desk = store.on(Item.DESKTOP, s);
            // tiles in good spots keep them: reading order, the older tile first on a shared spot, parked ones last
            desk.sort((a, b) -> (a.x < 0 || a.y < 0) != (b.x < 0 || b.y < 0) ? (a.x < 0 || a.y < 0 ? 1 : -1)
                    : a.y != b.y ? Integer.compare(a.y, b.y) : a.x != b.x ? Integer.compare(a.x, b.x) : Long.compare(a.id, b.id));
            List<Item> done = new ArrayList<>();
            for (Item i : desk) {
                i.spanX = Math.min(i.spanX, cols);
                i.x = Math.max(0, Math.min(i.x, cols - i.spanX));
                if (i.away) continue;
                // checked against the tiles already settled, so of two tiles on one spot the first keeps it
                int rows = 400;
                boolean[][] g = new boolean[cols][rows];
                for (Item d : done) for (int x = d.x; x < d.x + d.spanX && x < cols; x++) for (int y = Math.max(0, d.y); y < d.y + d.spanY && y < rows; y++) g[x][y] = true;
                if (i.y < 0 || !Store.fits(g, i.x, i.y, i.spanX, i.spanY)) {
                    int[] best = null;
                    double bd = Double.MAX_VALUE;
                    for (int y = 0; y + i.spanY <= rows; y++)
                        for (int x = 0; x + i.spanX <= cols; x++) {
                            if (!Store.fits(g, x, y, i.spanX, i.spanY)) continue;
                            double d = Math.hypot(x - i.x, (y - Math.max(0, i.y)) * 1.001);
                            if (d < bd) { bd = d; best = new int[]{x, y}; }
                        }
                    if (best != null) { i.x = best[0]; i.y = best[1]; }
                }
                done.add(i);
            }
        }
        fixDock();
        store.save();
    }

    // ====================================================================== first run

    private void defaultLayout() {
        if (prefs.glance()) {
            Item g = new Item();
            g.type = Item.GLANCE;
            g.spanX = cols;
            g.spanY = 2;
            store.add(g);
        }

        Item media = new Item();
        media.type = Item.MEDIA;
        media.spanX = Math.min(4, cols);
        media.spanY = 2;
        putNext(media);

        List<Apps.App> dock = new ArrayList<>();
        addDistinct(dock, apps.defaultFor(new Intent(Intent.ACTION_DIAL)));
        addDistinct(dock, apps.first(Telephony.Sms.getDefaultSmsPackage(this)));
        addDistinct(dock, apps.defaultFor(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))));
        addDistinct(dock, apps.defaultFor(new Intent(MediaStore.ACTION_IMAGE_CAPTURE)));
        addDistinct(dock, apps.defaultFor(new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))));
        List<String> used = new ArrayList<>();
        for (int k = 0; k < Math.min(5, dock.size()); k++) {
            Item it = Item.app(dock.get(k));
            it.container = Item.HOTSEAT;
            it.x = k;
            store.add(it);
            used.add(dock.get(k).key);
        }

        String[] favorites = {"com.google.android.calendar", "com.samsung.android.calendar", "com.microsoft.office.outlook", "com.google.android.gm",
                "com.microsoft.teams", "com.Slack", "com.microsoft.todos", "com.google.android.apps.tasks", "com.spotify.music",
                "com.whatsapp", "com.google.android.apps.docs", "com.google.android.keep", "com.google.android.apps.maps", "com.google.android.apps.photos"};
        int count = 0;
        for (String p : favorites) {
            Apps.App a = apps.first(p);
            if (a == null || used.contains(a.key) || count >= 8) continue;
            Item it = Item.app(a);
            putNext(it);
            used.add(a.key);
            count++;
        }

        Map<String, List<Apps.App>> byCat = new LinkedHashMap<>();
        for (Apps.App a : apps.all) {
            String n = categoryName(a.category);
            if (n == null || used.contains(a.key) || a.work) continue;
            byCat.computeIfAbsent(n, k -> new ArrayList<>()).add(a);
        }
        for (Map.Entry<String, List<Apps.App>> e : byCat.entrySet()) {
            if (e.getValue().size() < 2) continue;
            Item f = new Item();
            f.type = Item.FOLDER;
            f.title = e.getKey();
            putNext(f);
            int rank = 0;
            for (Apps.App a : e.getValue()) {
                Item it = Item.app(a);
                it.container = f.id;
                it.x = rank++;
                store.add(it);
            }
        }

        Item pm = new Item();
        pm.type = Item.MEDIA;
        pm.container = Item.PANEL;
        pm.spanY = 1;
        store.add(pm);
        store.save();
    }

    private void putNext(Item it) {
        int[] at = store.findFree(Item.DESKTOP, 0, cols, homeRowsFor(it.spanY) + 40, it.spanX, it.spanY, it);
        it.container = Item.DESKTOP;
        it.x = at != null ? at[0] : 0;
        it.y = at != null ? at[1] : 0;
        store.add(it);
    }

    private static void addDistinct(List<Apps.App> list, Apps.App a) {
        if (a == null) return;
        for (Apps.App b : list) if (b.key.equals(a.key)) return;
        list.add(a);
    }
}

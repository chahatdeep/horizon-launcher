package com.praiselab.horizon;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Horizon settings, laid out like Settings on an iPhone: a list of topics, one screen for each, and choices as lists with
 * a checkmark. Every change applies to Home as soon as you go back. All rows are built each time and the ones that
 * belong to the open screen (or match the search) are shown, so search covers every topic.
 */
public class SettingsActivity extends Activity {
    private static final List<String> INT_KEYS = java.util.Arrays.asList("cols", "dim", "drawerCols", "dockCount");
    private static final String MAIN = "main", PICK = "pick:", BY_APP = "Badges by app", COLORS = "Clock colors", WX_COLORS = "Weather colors", NP_COLORS = "Now Playing colors";
    static final String SECOND_CITY = PICK + "wx2", APPEARANCE = "Appearance";

    private List<Apps.App> appList;

    /** Read once for as long as this screen is open. */
    private List<Apps.App> appList() {
        if (appList == null) { Apps a = new Apps(this); a.load(); appList = a.all; }
        return appList;
    }

    private static final int BAR = 48;
    private Prefs prefs;
    private U.Pal pal;
    private LinearLayout col;
    private ScrollView scroll;
    private FrameLayout bar;
    private View barBack;
    private TextView barTitle, barFrom, large;
    private ImageView barArrow;
    private int insetTop;

    /** The open screens under the main list, the last one in front. */
    private final ArrayList<String> stack = new ArrayList<>();
    /** How far each screen under the open one was scrolled, for the way back; and where the next one drawn starts (-1: stay). */
    private final ArrayList<Integer> scrolls = new ArrayList<>();
    private int startAt = -1;
    /** Opened at a topic from a card on Home: Back returns there. */
    private boolean direct;

    // iOS grouped-list colors
    private boolean dark;
    private int page, card, ink, ink2, ink3, line, blue;

    /** A rounded group of rows: the screen it belongs to, a small heading above and a note below. */
    private static final class Group { String page, title; TextView head, foot; Card card; }
    private final List<Group> groups = new ArrayList<>();
    private String building = MAIN, pickTitle = "";

    @Override
    protected void attachBaseContext(android.content.Context base) { super.attachBaseContext(Prefs.scaled(base)); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        prefs = new Prefs(this);
        getWindow().setDecorFitsSystemWindows(false);
        if (b != null) {
            stack.addAll(b.getStringArrayList("stack"));
            direct = b.getBoolean("direct");
        } else {
            start(getIntent());
        }
        FrameLayout root = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col);
        root.addView(scroll);
        bar = new FrameLayout(this);
        root.addView(bar, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> barFollows());
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets s = ins.getInsets(WindowInsets.Type.systemBars()), k = ins.getInsets(WindowInsets.Type.ime());
            insetTop = s.top;
            bar.setPadding(0, s.top, 0, 0);
            col.setPadding(U.dp(16), s.top + U.dp(BAR), U.dp(16), Math.max(s.bottom, k.bottom) + U.dp(28));
            return ins;
        });
    }

    /** The first screen: the topic list, or the topic a card on Home asked for. */
    private void start(Intent i) {
        String s = i.getStringExtra("section");
        if ("Now Playing card".equalsIgnoreCase(s)) s = "Now Playing";
        if (i.getBooleanExtra("chooseWallpaper", false)) s = "Wallpaper";
        stack.clear();
        direct = s != null;
        if (direct) stack.add(s);
    }

    /** Opened again from Home while still running: show what was asked for, not the screen left behind. */
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        start(i);
        if (search != null) search.setText("");
        scrolls.clear();
        startAt = 0;
        if (i.getBooleanExtra("chooseWallpaper", false)) scroll.post(this::chooseParallax);
    }

    @Override
    protected void onPostCreate(Bundle b) {
        super.onPostCreate(b);
        if (getIntent().getBooleanExtra("chooseWallpaper", false) && b == null) { pal = U.pal(this); chooseParallax(); } // Home's prompt
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putStringArrayList("stack", stack);
        b.putBoolean("direct", direct);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    /** Opens a screen of the phone's own settings; false if this phone has no such screen. */
    private boolean go(Intent i) {
        try { startActivity(i); return true; } catch (Exception e) { return false; }
    }

    // ---------- moving between screens ----------

    private String here() { return stack.isEmpty() ? MAIN : stack.get(stack.size() - 1); }

    private void open(String name) {
        scrolls.add(scroll.getScrollY());
        hideKeyboard();
        stack.add(name);
        startAt = 0;
        render();
        slide(1);
    }

    private void back() {
        if (stack.isEmpty() || (direct && stack.size() == 1)) { finish(); return; }
        stack.remove(stack.size() - 1);
        startAt = scrolls.isEmpty() ? 0 : scrolls.remove(scrolls.size() - 1);
        render();
        slide(-1);
    }

    /** The new screen comes in from the side it belongs to. */
    private void slide(int dir) {
        for (View v : new View[]{col, bar}) {
            v.animate().cancel();
            v.setTranslationX(v == col ? dir * scroll.getWidth() * 0.32f : 0);
            v.setAlpha(v == col ? 0f : 0.3f);
            v.animate().translationX(0).alpha(1f).setDuration(320).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1f)).start();
        }
    }

    @Override public void onBackPressed() {
        if (stack.isEmpty() && search != null && search.length() > 0) { search.setText(""); hideKeyboard(); return; }
        back();
    }

    private void hideKeyboard() {
        if (search != null) search.clearFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(scroll.getWindowToken(), 0);
    }

    /** The small title and the bar's backing appear as the large title scrolls under it. */
    private void barFollows() {
        if (large == null || barTitle == null) return;
        int y = scroll.getScrollY();
        float k = U.clamp((y - large.getHeight() * 0.45f) / U.dp(18), 0f, 1f), b = U.clamp(y / (float) U.dp(12), 0f, 1f);
        barTitle.setAlpha(k);
        bar.setBackgroundColor(U.alpha(page, 0.96f * b));
    }

    private void buildBar(String title) {
        bar.removeAllViews();
        LinearLayout from = new LinearLayout(this);
        from.setGravity(Gravity.CENTER_VERTICAL);
        from.setPadding(U.dp(8), 0, U.dp(14), 0);
        barArrow = new ImageView(this);
        barArrow.setImageDrawable(new Glyph(Glyph.CHEVRON, blue));
        barArrow.setRotation(180);
        from.addView(barArrow, new LinearLayout.LayoutParams(U.dp(26), U.dp(26)));
        barFrom = U.text(this, 17, blue, U.REGULAR);
        String up = stack.isEmpty() || (direct && stack.size() == 1) ? "Home" : stack.size() == 1 ? "Settings" : stack.get(stack.size() - 2);
        barFrom.setText(up);
        from.addView(barFrom);
        from.setContentDescription("Back to " + up);
        from.setOnClickListener(v -> back());
        bar.addView(from, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, U.dp(BAR), Gravity.START));
        barTitle = U.text(this, 17, ink, U.MEDIUM);
        barTitle.setText(title);
        barTitle.setGravity(Gravity.CENTER);
        barTitle.setSingleLine(true);
        barTitle.setEllipsize(TextUtils.TruncateAt.END);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, U.dp(BAR));
        tl.leftMargin = tl.rightMargin = U.dp(120);
        bar.addView(barTitle, tl);
    }

    // ---------- the screens ----------

    private void render() {
        pal = U.pal(this);
        dark = pal.dark;
        page = dark ? 0xff000000 : 0xfff2f2f7;
        card = dark ? 0xff1c1c1e : 0xffffffff;
        ink = dark ? 0xffffffff : 0xff000000;
        ink2 = dark ? 0x99ebebf5 : 0x993c3c43;
        ink3 = dark ? 0x4debebf5 : 0x4d3c3c43;
        line = dark ? 0xff38383a : 0xffd1d1d6;
        blue = dark ? 0xff0a84ff : 0xff007aff;
        getWindow().setBackgroundDrawable(new ColorDrawable(page));
        getWindow().setStatusBarColor(0);
        getWindow().setNavigationBarColor(0);
        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (getWindow().getInsetsController() != null) getWindow().getInsetsController().setSystemBarsAppearance(dark ? 0 : light, light);
        final int y = startAt >= 0 ? startAt : scroll.getScrollY();
        startAt = -1;
        col.removeAllViews();
        groups.clear();
        pickTitle = "";

        large = U.text(this, 34, ink, U.BOLD);
        large.setPadding(U.dp(4), U.dp(4), U.dp(4), U.dp(12));
        col.addView(large);
        if (stack.isEmpty()) col.addView(searchBox());

        mainList();

        building = APPEARANCE;
        Card c = group("Look");
        choice(c, "Style", U.STYLES, U.STYLE_NAMES, "style", prefs.style());
        choice(c, "Mode", U.MODES, U.MODE_NAMES, "mode", prefs.mode());
        boolean liquid = prefs.sp.getBoolean("liquidGlass", true);
        c = group("Glass");
        toggle(c, "Liquid Glass", null, "liquidGlass", liquid);
        if (("spatial".equals(prefs.style()) || "glass".equals(prefs.style())) && liquid)
            slider(c, "Glass", "Clear", "Frosted", Math.round(prefs.glass() * 100), v -> prefs.put("glassG", v / 100f));
        note("Your wallpaper, blurred, behind the bottom panel, folders, menus and the app drawer, in the Spatial and Glass styles.");
        c = group("Text and size");
        choice(c, "Font", new String[]{"inter", "system"}, new String[]{"Inter", "The phone's font"}, "font", prefs.font());
        choice(c, "Text size", new String[]{"80", "90", "100", "110", "120"}, new String[]{"Smallest (80%)", "Small (90%)", "Default (100%)", "Large (110%)", "Largest (120%)"}, "textSize", String.valueOf(prefs.textPct()));
        choice(c, "Content size", new String[]{"85", "92", "100", "108"}, new String[]{"Compact (85%)", "Smaller (92%)", "Default (100%)", "Larger (108%)"}, "uiSize", String.valueOf(prefs.uiPct()));
        c = group("Tiles");
        choice(c, "Tile opacity", new String[]{"auto", "55", "70", "85", "100"}, new String[]{"Match the look", "55% (most see-through)", "70%", "85%", "100% (solid)"}, "tileOpacity", prefs.tileOpacity());
        toggle(c, "Names on tiles", null, "tileLabels", prefs.tileLabels());

        building = "App icons";
        c = group(null);
        choice(c, "Icon style", new String[]{"dark", "color", "themed", "themedAll"},
                new String[]{"Dark, one color", "Original colors", "Themed (apps that support it)", "Themed, all apps"}, "iconStyle", prefs.sp.getString("iconStyle", "color"));
        if (prefs.darkIcons()) choice(c, "Dark icon color", new String[]{"gold", "silver", "wallpaper"}, new String[]{"Gold", "Silver", "Match the wallpaper"}, "iconInk", prefs.iconInk());
        c = group(null);
        choice(c, "Icon shape", new String[]{"circle", "squircle", "square"}, new String[]{"Circle", "Squircle", "Rounded square"}, "iconShape", prefs.iconShape());
        choice(c, "Icon size", new String[]{"0.85", "1.0", "1.15"}, new String[]{"Small", "Medium", "Large"}, "iconScale", String.valueOf(prefs.iconScale()));

        building = "Wallpaper";
        c = group(null);
        row(c, "Change wallpaper", null, () -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SET_WALLPAPER), "Set wallpaper")));
        row(c, "Use on lock screen too", null, this::homeToLock);
        choice(c, "Dim wallpaper", new String[]{"0", "10", "20", "30", "40"}, new String[]{"Off", "10%", "20%", "30%", "40% (most readable)"}, "dim", String.valueOf(prefs.dim()));
        boolean has = WallpaperView.file(this).exists();
        c = group("Motion and glass");
        toggle(c, "Parallax", null, "parallax", prefs.parallax());
        if (prefs.parallax()) slider(c, "Parallax strength", "Still", "Far", prefs.sp.getInt("parallaxAmt", 35), v -> prefs.put("parallaxAmt", v));
        value(c, "Wallpaper for glass and parallax", has ? "Set" : "Not set", this::chooseParallax);
        if (has) row(c, "Stop using the parallax image", null, () -> { WallpaperView.file(this).delete(); prefs.put("parallaxImage", false); render(); });
        note("With parallax the wallpaper moves as you tilt the phone and swipe pages. Horizon needs a copy of your wallpaper to move it, and to blur it behind glass.");

        building = "Home screen";
        c = group("Layout");
        choice(c, "Tile grid", new String[]{"6", "5", "4"}, new String[]{"6 columns (more, smaller tiles)", "5 columns", "4 columns (bigger tiles)"}, "cols", String.valueOf(prefs.cols()));
        choice(c, "Dock", new String[]{"5", "4"}, new String[]{"5 apps", "4 apps"}, "dockCount", String.valueOf(prefs.dockCount()));
        choice(c, "Folders open", new String[]{"inline", "popup"}, new String[]{"In place", "As a pop-up"}, "folderStyle", prefs.folderStyle());
        toggle(c, "Search bar", null, "searchBar", prefs.searchBar());
        toggle(c, "Status bar", null, "statusBar", prefs.statusBar());
        c = group("Pages to the left");
        toggle(c, "Now page", "Weather, your calendar, tasks and headlines", "feed", prefs.feed());
        toggle(c, "Focus page", "Do Not Disturb, Sleep, Work and more", "focusPage", prefs.focusPage());
        c = group("Tiles and widgets");
        toggle(c, "Weather and clock", "Swipe the weather card to see the clock", "glance", prefs.glance());
        toggle(c, "Live tile previews", "The latest notification on larger tiles", "previews", prefs.previews());
        toggle(c, "Add new apps to Home", null, "autoAdd", prefs.autoAdd());
        Set<String> never = new HashSet<>(prefs.sp.getStringSet("suggestOff", new HashSet<>()));
        value(c, "Never suggested", never.isEmpty() ? "None" : String.valueOf(never.size()), () -> Ask.apps(this, dark, "Never suggested", appList(), never,
                s -> { prefs.sp.edit().putStringSet("suggestOff", new HashSet<>(s)).putLong("stamp", System.nanoTime()).apply(); render(); }));
        note("Suggested apps is a card: hold an empty spot on Home, then My widgets. It learns from the time of day, on this phone only. A widget stack shows what fits the moment; hold it to turn that off.");
        c = group("Editing");
        toggle(c, "Lock Home layout", null, "locked", prefs.locked());
        row(c, "Tidy up Home", null, () -> { prefs.put("tidy", true); U.toast(this, "Home tidied up"); });
        note("Locking stops tiles and widgets from being moved, resized or removed by accident. Tidy up puts widgets at the top and icons just above the dock, without gaps.");

        building = "App drawer";
        c = group(null);
        choice(c, "Columns", new String[]{"5", "4"}, new String[]{"5", "4"}, "drawerCols", String.valueOf(prefs.drawerCols()));
        toggle(c, "Open with keyboard", null, "drawerKeyboard", prefs.drawerKeyboard());
        value(c, "Hidden apps", prefs.hidden().isEmpty() ? "None" : String.valueOf(prefs.hidden().size()), this::hiddenApps);
        value(c, "Recent apps from everywhere", Usage.systemAllowed(this) ? "On" : "Off",
                () -> { if (!go(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).setData(android.net.Uri.parse("package:" + getPackageName())))) go(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); });
        note("With Usage access, Recent also counts apps you open outside Horizon.");
        c = group("Search");
        toggle(c, "Google suggestions", null, "googleSuggest", prefs.sp.getBoolean("googleSuggest", true));
        toggle(c, "Search history", null, "searchHistOn", prefs.sp.getBoolean("searchHistOn", true));
        action(c, "Clear search history", blue, () -> { prefs.sp.edit().remove("searchHist").apply(); U.toast(this, "Search history cleared"); });
        note("With Google suggestions, what you type is sent to Google. The history stays on this phone; hold a search to remove it.");

        building = "Weather and clock";
        c = group("Weather");
        choice(c, "Temperature units", new String[]{"C", "F"}, new String[]{"\u00b0C", "\u00b0F"}, "units", prefs.units());
        toggle(c, "Town name", null, "wxTown", prefs.sp.getBoolean("wxTown", true));
        toggle(c, "Conditions and high / low", null, "wxHiLo", prefs.sp.getBoolean("wxHiLo", true));
        toggle(c, "Animated weather", "Moving sky. Uses some battery", "wxAnimated", prefs.sp.getBoolean("wxAnimated", false));
        colorsRow(c, WX_COLORS, CardLook.WEATHER);
        secondCity(c);
        if (prefs.glance() && Town.chosen(prefs.sp) != null)
            choice(c, "Show second city", new String[]{"one", "own"}, new String[]{"On the weather card", "On its own card"}, "wx2Card", prefs.cityApart() ? "own" : "one");
        c = group("Clock");
        String design = prefs.clockCard();
        choice(c, "Clock design", new String[]{"digits", "calendar", "calendarDigits", "dial", "dialDigits"},
                new String[]{"Light digits", "Calendar and dial", "Calendar and digits", "Full dial", "Full dial and digits"}, "clockCard", design);
        colorsRow(c, COLORS, CardLook.CLOCK);
        if (design.equals("digits") || design.equals("calendarDigits")) choice(c, "Digits", new String[]{"thin", "bold"}, new String[]{"Thin", "Bold"}, "digitWeight", prefs.sp.getString("digitWeight", "thin"));
        if (design.equals("digits")) toggle(c, "Long date", null, "dateLong", prefs.sp.getBoolean("dateLong", false));
        toggle(c, "Weather on the clock", null, "clockWeather", prefs.sp.getBoolean("clockWeather", true));
        toggle(c, "Upcoming meetings", null, "clockEvents", prefs.sp.getBoolean("clockEvents", true));
        toggle(c, "World clocks", "The time in other cities, under yours", "clockZone2", prefs.sp.getBoolean("clockZone2", true));
        if (prefs.sp.getBoolean("clockZone2", true)) cities(c);
        if (here().equals(COLORS)) cardColors(COLORS, CardLook.CLOCK);
        if (here().equals(WX_COLORS)) cardColors(WX_COLORS, CardLook.WEATHER);

        building = "Now Playing";
        c = group(null);
        toggle(c, "Album cover", "The cover, and a card in its color", "npArt", prefs.sp.getBoolean("npArt", true));
        colorsRow(c, NP_COLORS, CardLook.PLAYER);
        toggle(c, "Audio output button", "Switch to headphones or speakers", "npOutput", prefs.sp.getBoolean("npOutput", true));
        toggle(c, "Shuffle and save buttons", "When the music app offers them", "npExtras", prefs.sp.getBoolean("npExtras", true));
        if (here().equals(NP_COLORS)) cardColors(NP_COLORS, CardLook.PLAYER);

        building = "Gestures";
        c = group(null);
        choice(c, "Swipe down on Home", new String[]{"menu", "shade", "search", "none"}, new String[]{"Control menu", "Notifications", "Search", "Nothing"}, "swipeAction", prefs.swipeAction());
        choice(c, "Double-tap empty space", new String[]{"none", "lock", "menu", "drawer"}, new String[]{"Nothing", "Lock the phone", "Control menu", "App drawer"}, "doubleTapAction", prefs.doubleTapAction());
        note("Swipe up from the dock or search bar to open all apps. Swipe right for your stories and Focus, left for Widgets.");

        building = "Notifications";
        c = group(null);
        choice(c, "App badges", new String[]{"count", "dot", "off"}, new String[]{"Count", "Dot", "Off"}, "badges", prefs.badges());
        if (!"off".equals(prefs.badges())) {
            choice(c, "Badges for", new String[]{"people", "all"}, new String[]{"People and calendar", "Every notification"}, "badgeWho", prefs.sp.getString("badgeWho", "people"));
            value(c, "Badges by app", null, () -> open(BY_APP));
        }
        toggle(c, "Live card", "Timers, rides, deliveries and downloads while they run", "liveCard", Live.on(prefs.sp));
        if (Live.on(prefs.sp)) {
            Set<String> off = Live.off(prefs.sp), keys = new HashSet<>();
            for (Apps.App a : appList()) if (off.contains(a.pkg)) keys.add(a.key);
            value(c, "No live card from", off.isEmpty() ? "None" : String.valueOf(off.size()), () -> Ask.apps(this, dark, "No live card from", appList(), keys, s -> {
                Set<String> pk = new HashSet<>();
                for (Apps.App a : appList()) if (s.contains(a.key)) pk.add(a.pkg);
                prefs.sp.edit().putStringSet("liveOff", pk).putLong("stamp", System.nanoTime()).apply();
                render();
            }));
        }
        value(c, "Notification access", Badges.allowed(this) ? "Allowed" : "Off",
                () -> { if (!go(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(this, BadgeService.class).flattenToString()))) go(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); });
        note("People and calendar means messages, calls, events and reminders. Badges, live tile previews, the live card and Now Playing need notification access. The live card comes to the front of the first widget stack on Home; without a stack, a small one sits beside the page dots.");
        if (here().equals(BY_APP)) {
            building = BY_APP;
            c = group(null);
            Set<String> seen = new HashSet<>();
            for (Apps.App a : appList()) {
                if (!seen.add(a.pkg)) continue;
                String r = Badges.rule(prefs.sp, a.pkg);
                value(c, a.label, r.equals("on") ? "Always" : r.equals("off") ? "Never" : "Automatic", () -> {
                    prefs.put("badgeApp:" + a.pkg, r.isEmpty() ? "on" : r.equals("on") ? "off" : "");
                    BadgeService.refresh();
                    render();
                });
            }
            note("Tap an app to change it: automatic, always, never.");
        }

        building = "Focus and pause";
        c = group("Pause before opening");
        Set<String> paused = Pause.apps(prefs.sp);
        value(c, "Apps", paused.isEmpty() ? "None" : String.valueOf(paused.size()), () -> Ask.apps(this, dark, "Pause before opening", appList(), paused, s -> { prefs.sp.edit().putStringSet("pauseApps", s).apply(); render(); }));
        choice(c, "When", Pause.WHENS, Pause.WHEN_NAMES, "pauseWhen", Pause.when(prefs.sp));
        choice(c, "Wait", new String[]{"3", "5", "10"}, new String[]{"3 seconds", "5 seconds", "10 seconds"}, "pauseSecs", String.valueOf(Pause.seconds(prefs.sp)));
        note("A moment to think before the apps you pick, then Not now or Open. It works for apps opened from Horizon, not from notifications or widgets.");
        c = group("Stories");
        choice(c, "Stop after", new String[]{"15", "30", "0"}, new String[]{"15 stories", "30 stories", "Never"}, "feedStop", prefs.sp.getString("feedStop", "15"));
        note("At the end you can still ask for more.");
        c = group("Home");
        String todo = Next.get(prefs.sp);
        value(c, "Next, I will", todo.isEmpty() ? "Not set" : todo, () -> Ask.line(this, dark, "Next, I will", "Finish the review", todo, s -> { Next.set(prefs.sp, s); render(); }));
        note("One line where the page dots rest. Tap its circle when it is done; it clears itself overnight. You can also type \u201cnext\u201d and the task in Horizon's search. Each Focus mode can hide apps from Home: hold the mode to choose them.");

        building = "Backup";
        c = group(null);
        row(c, "Back up now", null, () -> {
            String name = "horizon-backup-" + android.text.format.DateFormat.format("yyyy-MM-dd", System.currentTimeMillis()) + ".json";
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, name), REQ_BACKUP);
        });
        row(c, "Restore from a file", null, () ->
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE));
        note("A backup is one file with your Home layout and every Horizon setting.");
        c = group(null);
        java.io.File[] snaps = Backup.list(this);
        value(c, "Restore an earlier layout", snaps.length == 0 ? "None yet" : String.valueOf(snaps.length), this::chooseSnapshot);
        note("Horizon saves a snapshot of Home on this phone each day.");

        building = "General";
        c = group(null);
        LinearLayout ur = rowBase(c, "Check for updates", "Horizon " + Updater.installedName(this));
        TextView us = (TextView) ((LinearLayout) ur.getChildAt(0)).getChildAt(1);
        press(ur);
        ur.setOnClickListener(x -> {
            us.setText("Checking…");
            Updater.check(new android.os.Handler(getMainLooper()), (info, err) -> {
                if (isFinishing() || isDestroyed()) return;
                if (info == null) { us.setText(err); return; }
                if (info.code <= Updater.installed(this)) { us.setText("Horizon " + Updater.installedName(this) + " · you're up to date"); return; }
                us.setText("Horizon " + info.name + " is available");
                // Home offers it, downloads it and hands it to Android's installer
                startActivity(new Intent(this, Launcher.class).putExtra("checkUpdate", true));
            });
        });
        row(c, "Default home app", null, () -> go(new Intent(Settings.ACTION_HOME_SETTINGS)));
        c = group(null);
        action(c, "Reset Home layout", dark ? 0xffff453a : 0xffff3b30, this::confirmReset);
        note("Starts over with the suggested tiles, folders and widgets.");

        if (!stack.isEmpty() && !exists(here())) { // a name no screen has: show the one above it, never an empty page
            stack.remove(stack.size() - 1);
            if (!scrolls.isEmpty()) scrolls.remove(scrolls.size() - 1);
            if (stack.isEmpty()) direct = false;
            startAt = 0;
            render();
            return;
        }
        String title = stack.isEmpty() ? "Settings" : here().startsWith(PICK) ? pickTitle : here();
        large.setText(title);
        buildBar(title);
        applyFilter();
        scroll.post(() -> { scroll.scrollTo(0, y); barFollows(); });
    }

    /** Whether the open screen was drawn: a picker names itself, any other screen has a group. */
    private boolean exists(String name) {
        if (name.startsWith(PICK)) return !pickTitle.isEmpty();
        for (Group g : groups) if (g.page.equals(name)) return true;
        return false;
    }

    private void mainList() {
        building = MAIN;
        Card c = group(null);
        LinearLayout me = new LinearLayout(this);
        me.setGravity(Gravity.CENTER_VERTICAL);
        me.setPadding(U.dp(16), U.dp(13), U.dp(12), U.dp(13));
        ImageView app = new ImageView(this);
        app.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        Sq.clip(app, U.dp(29));
        me.addView(app, new LinearLayout.LayoutParams(U.dp(58), U.dp(58)));
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(U.dp(14), 0, 0, 0);
        TextView t = U.text(this, 21, ink, U.MEDIUM), s = U.text(this, 14, ink2, U.REGULAR);
        t.setText("Horizon");
        s.setText("Version " + Updater.installedName(this) + ", updates and reset");
        s.setPadding(0, U.dp(4), 0, 0);
        w.addView(t);
        w.addView(s);
        me.addView(w, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        me.addView(chevron());
        press(me);
        me.setOnClickListener(v -> open("General"));
        c.addView(me);

        c = group(null);
        c.inset = 65;
        topic(c, APPEARANCE, Symbol.PALETTE, 0xff0a84ff, name(U.MODES, U.MODE_NAMES, prefs.mode()));
        topic(c, "App icons", Symbol.APPS, 0xff5e5ce6, prefs.darkIcons() ? name(new String[]{"gold", "silver", "wallpaper"}, new String[]{"Gold", "Silver", "Wallpaper"}, prefs.iconInk()) : null);
        topic(c, "Wallpaper", Symbol.PHOTO, 0xff32ade6, null);
        c = group(null);
        c.inset = 65;
        topic(c, "Home screen", Symbol.HOUSE, 0xff0a84ff, null);
        topic(c, "App drawer", Symbol.STACK, 0xffff9f0a, null);
        topic(c, "Weather and clock", Symbol.SUNCLOUD, 0xff32ade6, null);
        topic(c, "Now Playing", Symbol.NOTE, 0xffff375f, null);
        c = group(null);
        c.inset = 65;
        topic(c, "Notifications", Symbol.BELL, 0xffff453a, Badges.allowed(this) ? null : "Off");
        topic(c, "Focus and pause", Symbol.TIMER, 0xff5e5ce6, null);
        topic(c, "Gestures", Symbol.TOUCH, 0xff8e8e93, null);
        topic(c, "Backup", Symbol.CLOUD, 0xff30b050, null);
        note("Everything stays on this phone except weather, stories, search suggestions, Microsoft sign-in and the update check with GitHub.");
    }

    private void topic(Card c, String name, int glyph, int color, String value) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(U.dp(16), 0, U.dp(12), 0);
        r.setMinimumHeight(U.dp(54));
        ImageView i = new ImageView(this);
        i.setImageDrawable(new Symbol(glyph, 0xffffffff));
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{lighter(color, 0.2f), color}); // lit from above, like Apple's
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        i.setBackground(d);
        i.setPadding(U.dp(7.5f), U.dp(7.5f), U.dp(7.5f), U.dp(7.5f));
        r.addView(i, new LinearLayout.LayoutParams(U.dp(36), U.dp(36)));
        TextView t = U.text(this, 17, ink, U.REGULAR);
        t.setText(name);
        t.setPadding(U.dp(13), 0, U.dp(8), 0);
        r.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (value != null) r.addView(gray(value));
        r.addView(chevron());
        press(r);
        r.setOnClickListener(v -> open(name));
        c.addView(r);
    }

    private static int lighter(int c, float k) {
        int r = 0xff;
        for (int s = 16; s >= 0; s -= 8) r = r << 8 | Math.round((c >> s & 255) + (255 - (c >> s & 255)) * k);
        return r;
    }

    private static String name(String[] keys, String[] names, String k) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(k)) return names[i];
        return names[0];
    }

    // ---------- search ----------
    private android.widget.EditText search;
    private TextView noMatch;
    private static final java.util.Map<String, String> EXTRA = new java.util.HashMap<>();
    static {
        EXTRA.put("Glass", "clear frosted blur transparent");
        EXTRA.put("Dark icon color", "gold silver tint");
        EXTRA.put("Icon style", "dark themed original color gold");
        EXTRA.put("Reset Home layout", "start over");
        EXTRA.put("Temperature units", "celsius fahrenheit weather");
        EXTRA.put("Focus page", "do not disturb sleep work workout creativity");
        EXTRA.put("Text size", "font scale bigger smaller");
        EXTRA.put("Content size", "dpi density display zoom scale compact");
        EXTRA.put("Style", "theme look material glass spatial android tiles");
        EXTRA.put("Mode", "theme dark light black night auto");
        EXTRA.put("Parallax", "tilt motion gyro move");
        EXTRA.put("Wallpaper for glass and parallax", "photo picture image blur");
        EXTRA.put("Dock", "hotseat bottom apps");
        EXTRA.put("Tile grid", "columns rows grid layout apps per row");
        EXTRA.put("Now page", "google discover feed left news");
        EXTRA.put("Status bar", "notification bar clock top");
        EXTRA.put("Icon shape", "circle round squircle square");
        EXTRA.put("App badges", "dots count notification");
        EXTRA.put("Lock Home layout", "lock edit move");
        EXTRA.put("Hidden apps", "hide");
        EXTRA.put("Default home app", "launcher");
        EXTRA.put("Check for updates", "update upgrade new version download install");
        EXTRA.put("Second city", "weather country town another place temperature");
        EXTRA.put("Cities", "second clock time zone world clock");
        EXTRA.put("Weather and clock", "clock time weather at a glance second clock calendar event");
    }

    private View searchBox() {
        if (search == null) {
            search = new android.widget.EditText(this);
            search.setSingleLine(true);
            search.setHint("Search");
            search.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
            search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(android.text.Editable s) { applyFilter(); }
            });
        }
        if (search.getParent() != null) ((android.view.ViewGroup) search.getParent()).removeView(search);
        styleSearch(search);
        return search;
    }

    private void styleSearch(android.widget.EditText search) {
        search.setTextColor(ink);
        search.setHintTextColor(ink2);
        search.setTextSize(17);
        Glyph g = new Glyph(Glyph.SEARCH, ink2);
        g.setBounds(0, 0, U.dp(19), U.dp(19));
        search.setCompoundDrawables(g, null, null, null);
        search.setCompoundDrawablePadding(U.dp(8));
        search.setPadding(U.dp(13), 0, U.dp(13), 0);
        search.setBackground(U.round(dark ? 0xff1c1c1e : 0xffe3e3e9, 22).flat());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(44));
        search.setLayoutParams(lp);
    }

    /** Shows the groups of the open screen or, while searching, every row that matches under its topic's name. */
    private void applyFilter() {
        String q = search == null || !stack.isEmpty() ? "" : search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
        boolean filtering = !q.isEmpty(), any = false;
        String last = "";
        for (Group g : groups) {
            int shown = 0;
            boolean mine = g.page.equals(here());
            for (int k = 0; k < g.card.getChildCount(); k++) {
                View r = g.card.getChildAt(k);
                Object t = r.getTag();
                boolean match = filtering ? t instanceof String && matches(t + " " + g.page.toLowerCase(java.util.Locale.ROOT), q) : mine;
                r.setVisibility(match ? View.VISIBLE : View.GONE);
                if (match) shown++;
            }
            boolean see = shown > 0;
            any |= see;
            g.card.setVisibility(see ? View.VISIBLE : View.GONE);
            String h = filtering ? (g.page.equals(last) ? null : g.page) : g.title;
            if (see) last = g.page;
            g.head.setText(h == null ? "" : h);
            g.head.setVisibility(see ? View.VISIBLE : View.GONE);
            g.head.setTextSize(h == null ? 1 : 14);
            g.head.setPadding(U.dp(16), U.dp(h == null ? 18 : 22), U.dp(16), h == null ? 0 : U.dp(8));
            if (g.foot != null) g.foot.setVisibility(see && !filtering ? View.VISIBLE : View.GONE);
        }
        if (noMatch == null) noMatch = U.text(this, 16, ink2, U.REGULAR);
        if (noMatch.getParent() == null) col.addView(noMatch);
        noMatch.setGravity(Gravity.CENTER);
        noMatch.setPadding(U.dp(8), U.dp(48), U.dp(8), 0);
        noMatch.setTextColor(ink2);
        noMatch.setText("No results for \u201c" + q + "\u201d");
        noMatch.setVisibility(filtering && !any ? View.VISIBLE : View.GONE);
    }

    private static boolean matches(String text, String q) {
        for (String w : q.split("\\s+")) if (!text.contains(w)) return false;
        return true;
    }

    // ---------- groups and rows ----------

    /** A rounded group; hairlines between the rows that are showing. */
    private final class Card extends LinearLayout {
        int inset = 16;
        private final Paint p = new Paint();
        Card() {
            super(SettingsActivity.this);
            setOrientation(VERTICAL);
            setBackground(U.round(card, 26).flat());
            Sq.clip(this, U.dp(26));
        }
        @Override protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            p.setColor(line);
            View prev = null;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getVisibility() != VISIBLE) continue;
                if (prev != null) c.drawRect(U.dp(inset), v.getTop(), getWidth() - U.dp(16), v.getTop() + Math.max(1, U.dp(0.5f)), p);
                prev = v;
            }
        }
    }

    private Card group(String title) {
        Group g = new Group();
        g.page = building;
        g.title = title;
        g.head = U.text(this, 14, ink2, U.MEDIUM);
        g.card = new Card();
        col.addView(g.head);
        col.addView(g.card, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        groups.add(g);
        return g.card;
    }

    /** The gray explanation under the last group. */
    private void note(String s) {
        TextView t = U.text(this, 13, ink2, U.REGULAR);
        t.setText(s);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(U.dp(16), U.dp(8), U.dp(16), 0);
        groups.get(groups.size() - 1).foot = t;
        col.addView(t);
    }

    private void press(View v) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x24ffffff : 0x17000000), null, new ColorDrawable(0xffffffff)));
        v.setClickable(true);
    }

    private ImageView chevron() {
        ImageView v = new ImageView(this);
        v.setImageDrawable(new Glyph(Glyph.CHEVRON, ink3));
        v.setLayoutParams(new LinearLayout.LayoutParams(U.dp(20), U.dp(20)));
        return v;
    }

    private TextView gray(String s) {
        TextView v = U.text(this, 17, ink2, U.REGULAR);
        v.setText(s);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(U.dp(170));
        v.setPadding(U.dp(8), 0, U.dp(4), 0);
        return v;
    }

    private LinearLayout rowBase(LinearLayout card, String title, String sub) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(U.dp(16), U.dp(10), U.dp(12), U.dp(10));
        r.setMinimumHeight(U.dp(54));
        LinearLayout tc = new LinearLayout(this);
        tc.setOrientation(LinearLayout.VERTICAL);
        TextView t = U.text(this, 17, ink, U.REGULAR);
        t.setText(title);
        tc.addView(t);
        if (sub != null) {
            TextView s = U.text(this, 13.5f, ink2, U.REGULAR);
            s.setText(sub);
            s.setPadding(0, U.dp(4), 0, 0);
            tc.addView(s);
        }
        r.addView(tc, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        String extra = EXTRA.get(title);
        r.setTag((title + " " + (sub == null ? "" : sub) + " " + (extra == null ? "" : extra)).toLowerCase(java.util.Locale.ROOT));
        card.addView(r);
        return r;
    }

    private void row(LinearLayout card, String title, String sub, Runnable r) {
        LinearLayout v = rowBase(card, title, sub);
        v.addView(chevron());
        press(v);
        v.setOnClickListener(x -> r.run());
    }

    private void value(LinearLayout card, String title, String value, Runnable r) {
        LinearLayout v = rowBase(card, title, null);
        v.addView(gray(value));
        v.addView(chevron());
        press(v);
        v.setOnClickListener(x -> r.run());
    }

    /** A row that does something at once, in the color of a button. */
    private void action(LinearLayout card, String title, int color, Runnable r) {
        LinearLayout v = rowBase(card, title, null);
        ((TextView) ((LinearLayout) v.getChildAt(0)).getChildAt(0)).setTextColor(color);
        press(v);
        v.setOnClickListener(x -> r.run());
    }

    private final Runnable again = this::render;

    private void toggle(LinearLayout card, String title, String sub, String key, boolean on) {
        LinearLayout r = rowBase(card, title, sub);
        IosSwitch s = new IosSwitch(this, dark);
        s.set(on);
        s.setContentDescription(title);
        s.setOnCheckedChangeListener((b, v) -> {
            prefs.put(key, v);
            scroll.removeCallbacks(again);
            scroll.postDelayed(again, 380); // rows that depend on it appear once the knob has landed
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(U.dp(51), U.dp(31));
        lp.leftMargin = U.dp(12);
        lp.rightMargin = U.dp(4);
        r.addView(s, lp);
        r.setOnClickListener(x -> s.toggle());
    }

    /** A choice shows its value and opens a list with a checkmark. */
    private void choice(LinearLayout card, String title, String[] keys, String[] names, String pref, String current) {
        value(card, title, name(keys, names, current).replaceAll(" \\(.*\\)$", ""), () -> open(PICK + pref));
        if (!here().equals(PICK + pref)) return;
        pickTitle = title;
        String was = building;
        building = PICK + pref;
        Card list = group(null);
        for (int i = 0; i < keys.length; i++) {
            final String k = keys[i];
            LinearLayout r = rowBase(list, names[i], null);
            r.setTag(null); // not a setting of its own: search leaves it out
            boolean on = k.equals(current);
            if (on) {
                ImageView c = new ImageView(this);
                c.setImageDrawable(new Glyph(Glyph.CHECK, blue));
                r.addView(c, new LinearLayout.LayoutParams(U.dp(22), U.dp(22)));
            }
            r.setContentDescription(names[i] + (on ? ", selected" : ""));
            press(r);
            r.setOnClickListener(x -> { if (!on) choose(pref, k); });
        }
        building = was;
    }

    private android.widget.EditText citySearch, townSearch;

    // ---------- the weather in a second city ----------

    private static Cloud cloud;
    /** Goes up with every change of the search: answers to an older one are dropped. */
    private int townAsk;
    private String townNote = "";

    /** The second city for the weather: any town on the map, found by its name or its country. */
    private void secondCity(LinearLayout card) {
        Town on = Town.chosen(prefs.sp);
        value(card, "Second city", on == null ? "None" : on.name, () -> { townSearch = null; open(SECOND_CITY); });
        townAsk++;
        if (!here().equals(SECOND_CITY)) return;
        pickTitle = "Second city";
        String typed = townSearch == null ? "" : townSearch.getText().toString();
        townSearch = new android.widget.EditText(this);
        townSearch.setSingleLine(true);
        townSearch.setHint("City or country");
        townSearch.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        townSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        townSearch.setText(typed);
        styleSearch(townSearch);
        col.addView(townSearch);
        LinearLayout lists = new LinearLayout(this);
        lists.setOrientation(LinearLayout.VERTICAL);
        col.addView(lists);
        final android.widget.EditText field = townSearch;
        final Runnable look = () -> lookUp(lists, field);
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                townAsk++;
                boolean more = !Town.asks(s.toString()).isEmpty();
                townNote = more ? "Searching\u2026" : "";
                townLists(lists, Town.find(s.toString()));
                lists.removeCallbacks(look);
                if (more) lists.postDelayed(look, 350); // once you pause, not for every letter
            }
        });
        townNote = "";
        townLists(lists, Town.find(typed));
        if (typed.trim().length() > 1) look.run();
        if (!Town.ready()) new Thread(() -> {
            Town.load(this);
            runOnUiThread(() -> { if (lists.isAttachedToWindow() && field == townSearch) { townLists(lists, Town.find(field.getText().toString())); if (field.length() > 1) look.run(); } });
        }).start();
    }

    /** Adds the smaller towns, which are not in the app, to what the app's own list found. */
    private void lookUp(LinearLayout into, android.widget.EditText field) {
        String typed = field.getText().toString();
        List<Town.Ask> asks = Town.asks(typed);
        if (asks.isEmpty()) return;
        final int mine = ++townAsk;
        if (cloud == null) cloud = new Cloud(getApplicationContext());
        final List<List<Town>> got = new ArrayList<>();
        final int[] state = {asks.size(), 0}; // still out, failed
        for (Town.Ask a : asks) {
            List<Town> slot = new ArrayList<>();
            got.add(slot);
            cloud.fetchText(a.url(), (ok, body) -> runOnUiThread(() -> {
                if (mine != townAsk || !into.isAttachedToWindow()) return;
                try { if (!ok) throw new java.io.IOException(body); slot.addAll(a.read(body)); } catch (Exception e) { state[1]++; }
                if (--state[0] > 0) return;
                List<Town> all = Town.find(typed);
                for (List<Town> l : got) for (Town t : l) {
                    boolean known = false;
                    for (Town o : all) if (o.same(t)) { known = true; break; }
                    if (!known && all.size() < 60) all.add(t);
                }
                townNote = state[1] > 0 ? "Smaller towns can't be searched right now. Check the connection."
                        : all.isEmpty() ? "No town found. Check the spelling, or type its country to see the large cities there." : "";
                townLists(into, all);
            }));
        }
    }

    private void townLists(LinearLayout into, List<Town> found) {
        into.removeAllViews();
        Town on = Town.chosen(prefs.sp);
        String q = townSearch.getText().toString().trim();
        if (on != null) townRow(into, cityCard(into, "On Home"), on, true);
        List<Town> rest = new ArrayList<>();
        for (Town t : q.isEmpty() ? Town.first() : found) if (on == null || !on.same(t)) rest.add(t);
        if (!rest.isEmpty()) {
            String cc = Town.countryOf(q);
            Card c = cityCard(into, q.isEmpty() ? "Suggestions" : rest.get(0).cc.equals(cc) ? new java.util.Locale("", cc).getDisplayCountry() : "Results");
            for (Town t : rest) townRow(into, c, t, false);
        }
        String n = !townNote.isEmpty() ? townNote : q.isEmpty() || Town.countryOf(q) != null
                ? "Type a country to see its large cities, or a town and its country, such as \u201cRewa, India\u201d. The search is sent to Open-Meteo. Places from GeoNames." : "";
        TextView t = U.text(this, 13, ink2, U.REGULAR);
        t.setText(n);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(U.dp(16), U.dp(rest.isEmpty() ? 24 : 10), U.dp(16), 0);
        into.addView(t);
    }

    private void townRow(LinearLayout into, Card c, Town t, boolean chosen) {
        LinearLayout r = rowBase(c, t.name, t.where());
        r.setTag(null);
        ImageView m = new ImageView(this);
        if (chosen) m.setImageDrawable(new Glyph(Glyph.CHECK, blue));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(U.dp(22), U.dp(22));
        lp.leftMargin = U.dp(10);
        r.addView(m, lp);
        r.setContentDescription(t.name + ", " + t.where() + (chosen ? ", on Home. Tap to remove" : ". Tap to show its weather on Home"));
        press(r);
        r.setOnClickListener(x -> {
            prefs.put("wx2", chosen ? "" : t.toString());
            hideKeyboard();
            U.toast(this, chosen ? t.name + " removed from Home" : t.name + (!prefs.glance() ? " is on Home" : prefs.cityApart() ? " is on Home. Swipe the weather card to switch." : " is on your weather card"));
            if (chosen) render(); else back();
        });
    }

    // ---------- the clock's cities ----------

    /** The cities on the clock card: those chosen, and a search over all the others. */
    private void cities(LinearLayout card) {
        List<Cities> on = Cities.chosen(prefs.sp);
        StringBuilder b = new StringBuilder();
        for (Cities k : on) b.append(b.length() == 0 ? "" : ", ").append(k.name);
        value(card, "Cities", on.isEmpty() ? "None" : b.toString(), () -> { citySearch = null; open(PICK + "zone2"); });
        if (!here().equals(PICK + "zone2")) return;
        pickTitle = "Cities";
        String typed = citySearch == null ? "" : citySearch.getText().toString();
        citySearch = new android.widget.EditText(this);
        citySearch.setSingleLine(true);
        citySearch.setHint("City or country");
        citySearch.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        citySearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        citySearch.setText(typed);
        styleSearch(citySearch);
        col.addView(citySearch);
        LinearLayout lists = new LinearLayout(this);
        lists.setOrientation(LinearLayout.VERTICAL);
        col.addView(lists);
        cityLists(lists);
        citySearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void afterTextChanged(android.text.Editable s) { cityLists(lists); }
        });
        if (!Cities.ready()) new Thread(() -> { Cities.load(); runOnUiThread(() -> { if (lists.isAttachedToWindow() && citySearch != null && citySearch.length() > 0) cityLists(lists); }); }).start();
    }

    private void cityLists(LinearLayout into) {
        into.removeAllViews();
        List<Cities> on = Cities.chosen(prefs.sp);
        String q = citySearch.getText().toString().trim();
        if (!on.isEmpty()) {
            Card c = cityCard(into, "On the clock");
            for (Cities k : on) cityRow(into, c, k, on, true);
        }
        List<Cities> rest = new ArrayList<>();
        for (Cities k : q.isEmpty() ? Cities.first() : Cities.find(q)) {
            boolean chosen = false;
            for (Cities o : on) if (o.same(k)) chosen = true;
            if (!chosen) rest.add(k);
        }
        if (rest.isEmpty()) {
            TextView t = U.text(this, 15, ink2, U.REGULAR);
            t.setText(q.isEmpty() ? "" : "No other city found. Try its country, or a larger city nearby.");
            t.setPadding(U.dp(16), U.dp(24), U.dp(16), 0);
            into.addView(t);
            return;
        }
        Card c = cityCard(into, q.isEmpty() ? "Add a city" : "Results");
        for (Cities k : rest) cityRow(into, c, k, on, false);
    }

    private Card cityCard(LinearLayout into, String title) {
        TextView h = U.text(this, 14, ink2, U.REGULAR);
        h.setText(title);
        h.setPadding(U.dp(16), U.dp(22), U.dp(16), U.dp(8));
        into.addView(h);
        Card c = new Card();
        into.addView(c, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return c;
    }

    private void cityRow(LinearLayout into, Card c, Cities k, List<Cities> on, boolean chosen) {
        LinearLayout r = rowBase(c, k.name, k.country.isEmpty() || chosen ? null : k.country);
        r.setTag(null);
        r.addView(gray(k.time(this)));
        ImageView m = new ImageView(this);
        if (chosen) m.setImageDrawable(new Glyph(Glyph.CHECK, blue));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(U.dp(22), U.dp(22));
        lp.leftMargin = U.dp(10);
        r.addView(m, lp);
        r.setContentDescription(k.name + ", " + k.time(this) + (chosen ? ", on the clock. Tap to remove" : ". Tap to add"));
        press(r);
        r.setOnClickListener(x -> {
            List<Cities> now = new ArrayList<>(on);
            if (chosen) now.removeIf(o -> o.same(k));
            else if (now.size() >= Cities.MAX) { U.toast(this, "The card has room for " + Cities.MAX + " cities. Tap one above to remove it first."); return; }
            else now.add(k);
            prefs.put("zone2", Cities.join(now));
            cityLists(into);
        });
    }

    private void choose(String pref, String k) {
        if (INT_KEYS.contains(pref)) prefs.put(pref, Integer.parseInt(k));
        else if (pref.equals("iconScale")) prefs.put(pref, Float.parseFloat(k));
        else prefs.put(pref, k);
        if (pref.equals("badgeWho")) BadgeService.refresh();
        if (pref.equals("textSize") || pref.equals("uiSize") || pref.equals("font")) { recreate(); return; }
        if (pref.equals("doubleTapAction") && k.equals("lock") && !LockService.ready()) {
            U.toast(this, "Turn on Horizon under Accessibility so it can lock the screen");
            go(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
        render();
    }

    /** The way to a card's color page, saying whether anything on it was changed. */
    private void colorsRow(LinearLayout c, String page, String card) {
        android.content.SharedPreferences sp = prefs.sp;
        boolean plain = sp.getString(card + "Bg", CardLook.AUTO).equals(CardLook.AUTO) && sp.getString(card + "Accent", CardLook.AUTO).equals(CardLook.AUTO)
                && sp.getInt(card + "Clear", 0) == 0 && (!card.equals(CardLook.CLOCK) || sp.getString("clockFace", CardLook.AUTO).equals(CardLook.AUTO));
        value(c, page, plain ? "Automatic" : "Custom", () -> open(page));
    }

    /** Background, transparency and accent of one card, under a small sample of it; the clock's dial too. */
    private void cardColors(String page, String card) {
        building = page;
        android.content.SharedPreferences sp = prefs.sp;
        boolean clock = card.equals(CardLook.CLOCK), weather = card.equals(CardLook.WEATHER);
        CardLook look = new CardLook(this, prefs, card, U.dark(this));
        Card c = group(null);
        LinearLayout stage = new LinearLayout(this), sample = new LinearLayout(this);
        stage.setGravity(Gravity.CENTER);
        stage.setPadding(0, U.dp(18), 0, U.dp(18));
        // what a see-through card would lie on
        stage.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, dark ? new int[]{0xff2a2a30, 0xff0d0d10} : new int[]{0xffc9d3e2, 0xff93a3bb}));
        sample.setGravity(Gravity.CENTER_VERTICAL);
        sample.setPadding(U.dp(18), U.dp(14), U.dp(16), U.dp(14));
        sample.setBackground(look.background());
        Sq.clip(sample, U.dp(U.R_CARD));
        if (clock) clockSample(sample, look); else if (weather) weatherSample(sample, look); else playerSample(sample, look);
        stage.addView(sample, new LinearLayout.LayoutParams(U.dp(260), LinearLayout.LayoutParams.WRAP_CONTENT));
        c.addView(stage);

        c = group("Background");
        String paper = sp.getString(card + "Bg", CardLook.AUTO);
        swatches(c, card, card + "Bg", CardLook.PAPERS, CardLook.PAPER_NAMES, paper);
        if (paper.equals(CardLook.CUSTOM)) {
            slider(c, "Color", "Red", "Pink", sp.getInt(card + "Hue", 58), v -> { prefs.put(card + "Hue", v); render(); });
            slider(c, "Brightness", "Dark", "Light", sp.getInt(card + "Tone", 35), v -> { prefs.put(card + "Tone", v); render(); });
        }
        slider(c, "Transparency", "Solid", "Clear", sp.getInt(card + "Clear", 0), v -> { prefs.put(card + "Clear", Math.min(v, 90)); render(); });
        String own = clock ? "" : weather ? "Automatic is the sky, by the weather and the hour. " : "Automatic takes its color from the album cover. ";
        note(own + "Text turns black or white by itself to stay readable.");
        c = group("Accent");
        swatches(c, card, card + "Accent", CardLook.ACCENTS, CardLook.ACCENT_NAMES, sp.getString(card + "Accent", CardLook.AUTO));
        note(clock ? "Colors the date and the second hand." : weather ? "Colors the temperature." : "Colors the play button and the progress bar.");
        if (clock) {
            c = group("Dial");
            choice(c, "Clock face", new String[]{"auto", "white", "black"}, new String[]{"Automatic", "White", "Black"}, "clockFace", sp.getString("clockFace", "auto"));
        }
        c = group(null);
        action(c, "Reset " + (clock ? "clock" : weather ? "weather" : "Now Playing") + " colors", blue, () -> {
            android.content.SharedPreferences.Editor e = sp.edit();
            for (String k : new String[]{"Bg", "Hue", "Tone", "Clear", "Accent"}) e.remove(card + k);
            if (clock) e.remove("clockFace");
            e.putLong("stamp", System.nanoTime()).apply(); // the stamp tells Home
            render();
        });
    }

    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;

    /** Two lines of text for a sample. */
    private LinearLayout lines(TextView first, String a, TextView second, String b) {
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        first.setText(a);
        second.setText(b);
        for (TextView t : new TextView[]{first, second}) { t.setSingleLine(true); words.addView(t); }
        return words;
    }

    private void clockSample(LinearLayout sample, CardLook look) {
        java.util.Date now = new java.util.Date();
        int day = look.accent != 0 || !prefs.clockCard().equals("digits") ? look.day(false) : look.ink();
        sample.addView(lines(U.text(this, 15, day, U.MEDIUM), android.text.format.DateFormat.format("EEE, MMM d", now).toString(),
                U.text(this, 44, look.ink(), U.LIGHT), android.text.format.DateFormat.format(android.text.format.DateFormat.is24HourFormat(this) ? "H:mm" : "h:mm", now).toString()), new LinearLayout.LayoutParams(0, WRAP, 1));
        sample.addView(new ClockDial(this, look, false), new LinearLayout.LayoutParams(U.dp(72), U.dp(72)));
    }

    private void weatherSample(LinearLayout sample, CardLook look) {
        String town = prefs.sp.getString("wxPlace", "");
        sample.addView(lines(U.text(this, 15, look.ink(), U.MEDIUM), town.isEmpty() ? "Your town" : town,
                U.text(this, 44, look.strong(), U.LIGHT), prefs.units().equals("F") ? "72\u00b0" : "22\u00b0"), new LinearLayout.LayoutParams(0, WRAP, 1));
        ImageView sun = new ImageView(this);
        WeatherIcon w = new WeatherIcon(Glyph.SUN);
        w.onLight = look.light;
        sun.setImageDrawable(w);
        sample.addView(sun, new LinearLayout.LayoutParams(U.dp(40), U.dp(40)));
    }

    private void playerSample(LinearLayout sample, CardLook look) {
        sample.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(this), bar = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView cover = new ImageView(this), play = new ImageView(this);
        cover.setImageDrawable(new Glyph(Glyph.MUSIC, U.alpha(look.ink(), 0.7f)));
        cover.setBackground(U.round(U.alpha(look.ink(), 0.12f), 10));
        cover.setPadding(U.dp(14), U.dp(14), U.dp(14), U.dp(14));
        top.addView(cover, new LinearLayout.LayoutParams(U.dp(52), U.dp(52)));
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, WRAP, 1);
        wide.setMarginStart(U.dp(12));
        top.addView(lines(U.text(this, 16, look.ink(), U.MEDIUM), "Song", U.text(this, 13, U.alpha(look.ink(), 0.7f), U.REGULAR), "Artist"), wide);
        play.setImageDrawable(new Glyph(Glyph.PLAY, look.strong()));
        top.addView(play, new LinearLayout.LayoutParams(U.dp(32), U.dp(32)));
        sample.addView(top, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP));
        View done = new View(this), left = new View(this);
        done.setBackground(U.round(look.strong(), 2.5f));
        left.setBackground(U.round(U.alpha(look.ink(), 0.24f), 2.5f));
        bar.addView(done, new LinearLayout.LayoutParams(0, U.dp(5), 2));
        bar.addView(left, new LinearLayout.LayoutParams(0, U.dp(5), 3));
        LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP);
        under.topMargin = U.dp(12);
        sample.addView(bar, under);
    }

    /** Round color samples, the chosen one with a ring around it and its name on top. */
    private void swatches(LinearLayout into, String card, String pref, String[] keys, String[] names, String current) {
        LinearLayout all = rowBase(into, name(keys, names, current), null);
        View head = all.getChildAt(0);
        all.removeAllViews();
        all.setOrientation(LinearLayout.VERTICAL);
        all.setGravity(Gravity.START);
        all.setPadding(U.dp(12), U.dp(14), U.dp(12), U.dp(12));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.setMargins(U.dp(4), 0, 0, U.dp(6));
        all.addView(head, hp);
        final int each = 7;
        LinearLayout line = null;
        for (int i = 0; i < keys.length; i++) {
            if (i % each == 0) all.addView(line = new LinearLayout(this));
            final String k = keys[i];
            boolean on = k.equals(current);
            GradientDrawable dot = new GradientDrawable(), ring = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            ring.setShape(GradientDrawable.OVAL);
            if (k.equals(CardLook.AUTO)) { dot.setOrientation(GradientDrawable.Orientation.TL_BR); dot.setColors(new int[]{0xff3a3f78, 0xff7a5a86, 0xffa86a62}); }
            else if (k.equals(CardLook.CUSTOM) && !on) {
                dot.setGradientType(GradientDrawable.SWEEP_GRADIENT);
                dot.setColors(new int[]{0xffff453a, 0xffffd60a, 0xff30d158, 0xff40c8e0, 0xff0a84ff, 0xffbf5af2, 0xffff453a});
            } else dot.setColor(pref.endsWith("Accent") && k.equals(CardLook.WALLPAPER) ? getColor(android.R.color.system_accent1_400) : CardLook.paper(this, prefs.sp, card, k));
            dot.setStroke(Math.max(1, U.dp(0.7f)), dark ? 0x40ffffff : 0x26000000);
            ring.setColor(0);
            if (on) ring.setStroke(U.dp(2.5f), blue);
            LayerDrawable both = new LayerDrawable(new Drawable[]{ring, dot});
            both.setLayerInset(1, U.dp(5), U.dp(5), U.dp(5), U.dp(5));
            View v = new View(this);
            v.setBackground(both);
            android.widget.FrameLayout cell = new android.widget.FrameLayout(this);
            cell.addView(v, new android.widget.FrameLayout.LayoutParams(U.dp(42), U.dp(42), Gravity.CENTER));
            cell.setContentDescription(names[i] + (on ? ", selected" : ""));
            cell.setOnClickListener(x -> { if (!on) choose(pref, k); });
            line.addView(cell, new LinearLayout.LayoutParams(0, U.dp(48), 1));
        }
        for (int i = keys.length; i % each != 0; i++) line.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    }

    private interface Percent { void set(int v); }

    /** An iOS slider: a thin track, a white knob, and what each end means. */
    private void slider(LinearLayout card, String title, String low, String high, int value, Percent done) {
        LinearLayout r = rowBase(card, title, null);
        TextView now = gray(value + "%");
        View words = r.getChildAt(0);
        r.removeAllViews();
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(U.dp(16), U.dp(14), U.dp(16), U.dp(10));
        LinearLayout top = new LinearLayout(this), under = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(words);
        top.addView(now);
        r.addView(top, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        under.setGravity(Gravity.CENTER_VERTICAL);
        TextView a = U.text(this, 13.5f, ink2, U.REGULAR), b = U.text(this, 13.5f, ink2, U.REGULAR);
        a.setText(low);
        b.setText(high);
        SeekBar s = new SeekBar(this);
        s.setMax(100);
        GradientDrawable knob = new GradientDrawable(), back = new GradientDrawable(), fill = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setColor(0xffffffff);
        knob.setSize(U.dp(26), U.dp(26));
        if (!dark) knob.setStroke(Math.max(1, U.dp(0.5f)), 0x26000000);
        back.setCornerRadius(U.dp(3));
        back.setColor(dark ? 0xff39393d : 0xffe0e0e5);
        fill.setCornerRadius(U.dp(3));
        fill.setColor(blue);
        LayerDrawable track = new LayerDrawable(new Drawable[]{back, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        s.setProgressDrawable(track);
        s.setMinHeight(U.dp(5));
        s.setMaxHeight(U.dp(5));
        s.setThumb(knob);
        s.setThumbOffset(U.dp(13));
        s.setSplitTrack(false);
        s.setBackground(null);
        s.setPadding(U.dp(15), 0, U.dp(15), 0);
        s.setProgress(value);
        s.setContentDescription(title + ", from " + low + " to " + high);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar x, int v, boolean user) { now.setText(v + "%"); }
            @Override public void onStartTrackingTouch(SeekBar x) { }
            @Override public void onStopTrackingTouch(SeekBar x) { done.set(x.getProgress()); }
        });
        under.addView(a);
        under.addView(s, new LinearLayout.LayoutParams(0, U.dp(44), 1));
        under.addView(b);
        r.addView(under, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static final int REQ_PICK = 21, REQ_BACKUP = 22, REQ_RESTORE = 23;

    private void chooseSnapshot() {
        java.io.File[] f = Backup.list(this);
        if (f.length == 0) { U.toast(this, "No snapshots yet"); return; }
        new AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Restore an earlier layout")
                .setItems(Backup.labels(f).toArray(new String[0]), (d, w) -> {
                    try { Backup.restoreFile(this, f[w]); U.toast(this, "Restored. Your current layout was saved first."); finish(); }
                    catch (Exception e) { U.toast(this, "Couldn't restore that snapshot"); }
                })
                .show();
    }

    /** Copies the Home wallpaper (Horizon's parallax image if set, else the phone's) to the lock screen. */
    private void homeToLock() {
        android.widget.Toast.makeText(this, "Setting lock screen wallpaper\u2026", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = false;
            try {
                android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(this);
                java.io.File f = WallpaperView.file(this);
                if (f.exists()) {
                    try (java.io.InputStream in = new java.io.FileInputStream(f)) { wm.setStream(in, null, true, android.app.WallpaperManager.FLAG_LOCK); }
                    ok = true;
                } else {
                    android.graphics.drawable.Drawable dr = wm.getDrawable();
                    if (dr instanceof android.graphics.drawable.BitmapDrawable) {
                        wm.setBitmap(((android.graphics.drawable.BitmapDrawable) dr).getBitmap(), null, true, android.app.WallpaperManager.FLAG_LOCK);
                        ok = true;
                    }
                }
            } catch (Exception e) { android.util.Log.w("Horizon", "lock wallpaper", e); }
            final boolean done = ok;
            runOnUiThread(() -> android.widget.Toast.makeText(this, done ? "Lock screen wallpaper set" : "Couldn't read the Home wallpaper. Set it with \"Wallpaper for glass and parallax\" first.", android.widget.Toast.LENGTH_LONG).show());
        }).start();
    }

    private void chooseParallax() {
        new AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Parallax image")
                .setItems(new String[]{"Use my current wallpaper", "Pick a photo"}, (d, w) -> {
                    if (w == 0) useCurrentWallpaper(); else pickPhoto();
                })
                .show();
    }

    /** Needs All files access on Android 13+; Horizon only reads the wallpaper with it. */
    private void useCurrentWallpaper() {
        try {
            android.graphics.drawable.Drawable d = android.app.WallpaperManager.getInstance(this).getDrawable();
            if (d == null) throw new SecurityException();
            int w = Math.max(1, d.getIntrinsicWidth()), h = Math.max(1, d.getIntrinsicHeight());
            save(U.bitmap(d, w, h), true);
        } catch (Throwable e) {
            new AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                    .setTitle("Allow Horizon to read your wallpaper")
                    .setMessage("Android only shares the current wallpaper with apps that have All files access. Horizon uses it only to read the wallpaper image. Turn it on for Horizon, come back, and tap Use my current wallpaper again. Or pick the photo from your gallery instead, which needs no permission.")
                    .setPositiveButton("Open setting", (dd, ww) -> startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("Pick a photo", (dd, ww) -> pickPhoto())
                    .show();
        }
    }

    private void pickPhoto() {
        Intent i = new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*");
        try { startActivityForResult(i, REQ_PICK); }
        catch (Exception e) { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_PICK); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == REQ_BACKUP) {
            try { Backup.write(this, data.getData()); U.toast(this, "Backup saved"); } catch (Exception e) { U.toast(this, "Couldn't save the backup"); }
            return;
        }
        if (req == REQ_RESTORE) {
            try { Backup.read(this, data.getData()); U.toast(this, "Restored. Your previous layout was saved as a snapshot."); finish(); }
            catch (Exception e) { U.toast(this, "That file isn't a Horizon backup"); }
            return;
        }
        if (req != REQ_PICK) return;
        try {
            // read at the size it is kept in (a 200 MP photo does not fit in memory), and turned the way it was taken
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            save(android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(getContentResolver(), data.getData()), (d, info, src) -> {
                d.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                float s = Math.min(1f, Math.max(dm.widthPixels * 1.3f / w, dm.heightPixels * 1.3f / h));
                d.setTargetSize(Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)));
            }), false);
        } catch (Throwable e) {
            U.toast(this, "Couldn't open that image");
        }
    }

    /** Stores a screen-sized-plus copy so the launcher can draw and move it smoothly. */
    /** phone: the copy is of the phone's own wallpaper, so Home copies it again when that changes; else your photo stays. */
    private void save(android.graphics.Bitmap b, boolean phone) {
        if (b == null) { U.toast(this, "Couldn't read that image"); return; }
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float s = Math.min(1f, Math.max(dm.widthPixels * 1.3f / b.getWidth(), dm.heightPixels * 1.3f / b.getHeight()));
        android.graphics.Bitmap out = s < 1f ? android.graphics.Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * s), Math.round(b.getHeight() * s), true) : b;
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(WallpaperView.file(this))) {
            out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, fo);
            int id = -1;
            try { id = android.app.WallpaperManager.getInstance(this).getWallpaperId(android.app.WallpaperManager.FLAG_SYSTEM); } catch (Exception ignored) { }
            prefs.sp.edit().putString("wallSource", phone ? "auto" : "user").putInt("wallId", id).apply();
            prefs.put("parallaxImage", true);
            prefs.put("parallax", true);
            U.toast(this, "Parallax image set");
            render();
        } catch (Exception e) {
            U.toast(this, "Couldn't save the image");
        }
    }

    private void hiddenApps() {
        Apps apps = new Apps(this);
        apps.load();
        List<Apps.App> all = apps.all;
        String[] names = new String[all.size()];
        boolean[] checked = new boolean[all.size()];
        Set<String> hidden = prefs.hidden();
        for (int i = 0; i < all.size(); i++) { names[i] = all.get(i).label; checked[i] = hidden.contains(all.get(i).key); }
        new AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Hide from the app list")
                .setMultiChoiceItems(names, checked, (d, w, on) -> checked[w] = on)
                .setPositiveButton("Save", (d, w) -> {
                    Set<String> out = new HashSet<>();
                    for (int i = 0; i < all.size(); i++) if (checked[i]) out.add(all.get(i).key);
                    prefs.setHidden(out);
                    render();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmReset() {
        new AlertDialog.Builder(this, pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Reset Home layout?")
                .setMessage("Your tiles, folders and widgets are replaced with the suggested layout. Apps are not uninstalled.")
                .setPositiveButton("Reset", (d, w) -> {
                    if (Launcher.current != null) Launcher.current.resetLayout();
                    finish();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}

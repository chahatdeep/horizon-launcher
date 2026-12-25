package com.praiselab.horizon;

import android.Manifest;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;

/**
 * The page left of Home: stories, with weather, your calendar and tasks in a row above them.
 * It is the bundled web page in feed mode; this class supplies calendar, location,
 * network and Microsoft sign-in to it. The WebView is built by warm(), after Home is up.
 *
 * Pull to refresh is done here, natively, not in the page: moving a native view follows the finger every frame
 * (the page would trail it), and this view sees every touch even after the WebView has started to scroll, so a
 * pull that reaches the top with the finger still down can take over. The page only refreshes and reports back.
 */
final class FeedView extends FrameLayout {
    private static final String HOST = "horizon.app";
    private final Launcher act;
    private WebView web;
    private final Cloud cloud;
    private final Previews previews;
    private int insetTop, insetBottom, ime;
    private String look, units = "C";
    private boolean dark;
    private int toolbar;
    /** Corner radius of the page's cards (the page works out the inner corners from it). */
    private static final int CARD_R = 26;
    private boolean stopped;
    private final Speaker speaker;

    // ---------- pull to refresh ----------
    private final PullIndicator indicator;
    private final Spring spring = new Spring(420f, 0.9f, 0.5f); // pixels
    private final int slop;
    private VelocityTracker vt;
    private float downX, downY, prevY, pullStartY, offset;
    private int axis; // 0 undecided, 1 vertical, 2 sideways: decided once per touch
    private boolean pulling, armed, refreshing, displaced;
    /** A sheet covers the page: Home keeps its hands off, and nothing here pulls or pages. */
    boolean sheetOpen;
    private int activeId;
    // the page's row of topics scrolls sideways: where it is (page pixels) and which ways it can still go
    private volatile int sideTop, sideBottom;
    private volatile boolean sideBack, sideOn;
    private boolean sideways;
    private final Runnable refreshTimeout = () -> endRefresh("Refreshing took too long. Try again later.");

    FeedView(Launcher a) {
        super(a);
        act = a;
        cloud = new Cloud(a);
        previews = new Previews(a);
        speaker = new Speaker(a);
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        indicator = new PullIndicator(a);
        indicator.setAlpha(0f);
        int s = U.dp(40);
        addView(indicator, new LayoutParams(s, s, android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL));
    }

    private float maxPull() { return U.dp(150); }   // the page never moves further than this
    private float trigger() { return U.dp(76); }    // released past this (slowly), it refreshes
    private float hold() { return U.dp(64); }       // where the page waits while refreshing

    /** Finger distance to page offset: one to one at first, then more and more resistance (never past maxPull). */
    private float resist(float d) { return d <= 0 ? 0 : maxPull() * (1f - (float) Math.exp(-d / maxPull())); }
    private float unresist(float o) { return o <= 0 ? 0 : -maxPull() * (float) Math.log(1f - Math.min(o, maxPull() - 1) / maxPull()); }

    private boolean atTop() { return web != null && web.getScrollY() <= 0; }

    private void track(MotionEvent e) {
        if (vt == null) return;
        MotionEvent c = MotionEvent.obtain(e);
        c.setLocation(e.getRawX(), e.getRawY()); // screen coordinates: the page moves under the finger
        vt.addMovement(c);
        c.recycle();
    }

    private float rawX(MotionEvent e, int i) { return e.getRawX(i); }
    private float rawY(MotionEvent e, int i) { return e.getRawY(i); }

    /**
     * When the page is displaced (resting while it refreshes, or settling), a finger that lands only holds it where
     * it is, and the first clear move decides: a tap reaches the page, a sideways swipe goes to Home's paging, and a
     * vertical move takes over from the current offset. Pushing up closes the gap first, then the rest of the same
     * movement scrolls the page while the refresh carries on. One finger (by pointer id) drives the pull.
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (web == null) return super.dispatchTouchEvent(e);
        int a = e.getActionMasked();
        switch (a) {
            case MotionEvent.ACTION_DOWN: {
                if (vt != null) vt.recycle();
                vt = VelocityTracker.obtain(); // speed from the first touch, not from when the pull is noticed
                track(e);
                activeId = e.getPointerId(0);
                downX = e.getRawX(); downY = e.getRawY(); prevY = downY; axis = 0; pulling = false;
                displaced = offset > 0.5f;
                if (displaced) spring.cancel(); // the finger catches the page where it is; a move decides the rest
                float py = e.getY() - offset + web.getScrollY();
                int near = U.dp(9); // a finger a little above or below the row means the row
                sideways = sheetOpen || (sideBack || sideOn) && py >= sideTop - near && py < sideBottom + near;
                if (sideways && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true); // until the first move says which way
                return super.dispatchTouchEvent(e); // taps still reach the page
            }
            case MotionEvent.ACTION_POINTER_UP: {
                track(e);
                int up = e.getActionIndex();
                if (e.getPointerId(up) == activeId) { // the driving finger lifted: another one carries on, no jump
                    int keep = up == 0 ? 1 : 0;
                    activeId = e.getPointerId(keep);
                    prevY = rawY(e, keep);
                    if (pulling) pullStartY = prevY - unresist(offset);
                    // not decided yet: measure from the finger that stays, or the gap between the two fingers
                    // reads as a sideways swipe and the pull never starts
                    else if (axis == 0) { downX = rawX(e, keep); downY = prevY; }
                }
                if (pulling) return true;
                return super.dispatchTouchEvent(e);
            }
            case MotionEvent.ACTION_MOVE: {
                track(e);
                int i = e.findPointerIndex(activeId);
                if (i < 0) i = 0;
                float rx = rawX(e, i), ry = rawY(e, i);
                if (pulling) {
                    if (ry < pullStartY && atTop()) { // pushed back past where the page rests: the rest scrolls it
                        pulling = false; displaced = false;
                        setOffset(0);
                        MotionEvent d = MotionEvent.obtain(e.getEventTime(), e.getEventTime(), MotionEvent.ACTION_DOWN, e.getX(i), e.getY(i), 0);
                        super.dispatchTouchEvent(d);
                        d.recycle();
                        prevY = ry;
                        return true;
                    }
                    follow(ry);
                    prevY = ry;
                    return true;
                }
                float dx = rx - downX, dy = ry - downY;
                if (axis == 0 && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                    axis = Math.abs(dy) > Math.abs(dx) ? 1 : 2;
                    // the topic row keeps every sideways swipe, also at its ends (Home used to change pages there); so does an open sheet
                    if (sideways && getParent() != null && axis == 1) {
                        sideways = false;
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    if (axis == 2 && displaced) { displaced = false; settle(0); } // sideways: Home pages as usual
                }
                boolean take = axis == 1 && !sheetOpen && ime == 0 && e.getPointerCount() == 1
                        && (displaced || (ry > prevY && atTop())); // a displaced page, or a pull at the top
                if (take) {
                    spring.cancel(); // the finger, not a settling spring, moves the page from here
                    pulling = true;
                    armed = offset >= trigger();
                    pullStartY = ry - unresist(offset); // from where the page is now
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel); // the page lets go of this touch
                    cancel.recycle();
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    follow(ry);
                    prevY = ry;
                    return true;
                }
                prevY = ry;
                return super.dispatchTouchEvent(e);
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                track(e);
                if (pulling) {
                    release(a == MotionEvent.ACTION_UP);
                    pulling = false;
                    displaced = false;
                    return true;
                }
                if (displaced) { displaced = false; settle(0); } // a tap: the page goes back where it belongs
                return super.dispatchTouchEvent(e);
            }
            default:
                if (pulling) return true;
                return super.dispatchTouchEvent(e);
        }
    }

    private void follow(float ry) {
        setOffset(resist(ry - pullStartY));
        if (!refreshing) {
            if (!armed && offset >= trigger()) { armed = true; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); }
            else if (armed && offset < trigger() * 0.9f) armed = false;
        }
    }

    private void setOffset(float o) {
        offset = Math.max(0f, o);
        if (web != null) web.setTranslationY(offset);
        float s = indicator.getHeight() > 0 ? indicator.getHeight() : U.dp(40);
        indicator.setTranslationY(insetTop + offset / 2f - s / 2f); // in the middle of the gap the page leaves
        indicator.setAlpha(U.clamp(offset / (trigger() * 0.45f), 0f, 1f)); // fades with the gap, refreshing or not
        if (!refreshing) indicator.setProgress(offset / trigger());
        else if (offset > 0.5f) indicator.invalidate(); // a spinner that was faded out turns again, not a still frame
    }

    /** Back to where the page rests: the hold height while refreshing, otherwise the top. */
    private void settle(float velocity) {
        spring.start(offset, refreshing ? hold() : 0, velocity, this::setOffset, null);
    }

    private void release(boolean up) {
        float vy = 0;
        if (vt != null) { vt.computeCurrentVelocity(1000); vy = vt.getYVelocity(activeId); } // screen px/s, down is positive
        float flick = U.dp(650), back = -U.dp(450);
        float target;
        if (refreshing) target = vy < back || offset < hold() * 0.5f ? 0 : hold(); // pushed away: the refresh carries on unseen
        else {
            // distance or speed: a quick flick down counts after a short pull; a flick up never counts
            boolean go = up && vy > back && (offset >= trigger() || (vy > flick && offset >= U.dp(26)));
            if (go) startRefresh();
            target = go ? hold() : 0;
        }
        armed = false;
        float ov = vy * (float) Math.exp(-unresist(offset) / maxPull()); // the finger's speed, through the same resistance
        spring.start(offset, target, ov, this::setOffset, null);
    }

    /** Home took the screen (or the page scrolled away from view): no gap or spinner left behind. */
    void pageLeft() {
        removeCallbacks(refreshPage);
        js("window.hz&&hz.left&&hz.left()");
        if (pulling) return;
        spring.cancel();
        setOffset(0);
    }

    private void startRefresh() {
        refreshing = true;
        indicator.setAlpha(1f);
        indicator.setSpinning(true);
        js("window.hz&&hz.pullRefresh?hz.pullRefresh():HorizonNative.refreshDone('')");
        removeCallbacks(refreshTimeout);
        postDelayed(refreshTimeout, 16_000);
    }

    /** The page has refreshed (message empty) or explains in a few words why not. */
    private void endRefresh(String message) {
        if (!refreshing) return;
        refreshing = false;
        removeCallbacks(refreshTimeout);
        indicator.setSpinning(false);
        if (message != null && !message.isEmpty()) js("window.hz&&hz.toast&&hz.toast(" + JSONObject.quote(message) + ")");
        if (!pulling) spring.start(offset, 0, 0, this::setOffset, null);
    }

    private void resetPull() {
        spring.cancel();
        removeCallbacks(refreshTimeout);
        refreshing = false; pulling = false; armed = false;
        indicator.setSpinning(false);
        setOffset(0);
    }

    boolean warmed() { return web != null; }

    /** Builds the WebView and loads the page (once). */
    void warm() {
        if (web != null) return;
        web = new WebView(act);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        // draw the page while it waits off-screen, so the first swipe slides in a finished page, not a blank one
        s.setOffscreenPreRaster(true);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.addJavascriptInterface(new Bridge(), "HorizonNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = u.getPath() == null ? "/" : u.getPath();
                if (path.equals("/") || path.equals("/index.html")) {
                    try { return new WebResourceResponse("text/html", "utf-8", act.getAssets().open("index.html")); }
                    catch (IOException e) { return null; }
                }
                if (path.equals("/inter.ttf") && "inter".equals(act.prefs.font())) {
                    try { return new WebResourceResponse("font/ttf", null, act.getAssets().open("fonts/inter.ttf")); }
                    catch (IOException e) { return null; }
                }
                if (path.equals("/img")) return previews.image(u); // story pictures and site icons, scaled down (WebView thread)
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                if (HOST.equals(req.getUrl().getHost())) return false;
                act.startSafely(new Intent(Intent.ACTION_VIEW, req.getUrl()));
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pushInsets();
                if (look != null) js("window.hz&&hz.setLook&&hz.setLook(" + look + ")");
                if (act.workspace != null && act.workspace.current == act.workspace.feedPage()) refresh(); // you got here before the page did
            }

            /** The page's renderer died (out of memory, or it crashed): Home stays up; the page is built again. */
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                if (view != web) { try { view.destroy(); } catch (Exception ignored) { } return true; }
                destroy();
                sheetOpen = false;
                displaced = false;
                act.onFeedRendererGone();
                return true;
            }
        });
        addView(web, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); // under the pull indicator
        web.loadUrl("https://" + HOST + "/index.html?mode=feed&units=" + units);
        if (stopped) { web.onPause(); web.pauseTimers(); }
        else web.resumeTimers(); // timers are process-wide: an earlier page (before a restart of Home) may have paused them
    }

    /** Horizon left the screen: no page timers or work in the background. */
    void onStop() {
        stopped = true;
        resetPull();
        previews.pause();
        if (web != null) { web.onPause(); web.pauseTimers(); }
    }

    void onStart() {
        stopped = false;
        previews.resume();
        if (web != null) { web.resumeTimers(); web.onResume(); }
        js("window.hz&&hz.previewsResume&&hz.previewsResume()"); // asks again for previews dropped while away
        js("window.hz&&hz.prepare&&hz.prepare()"); // after half an hour away, new stories are made ready before you swipe here
    }

    /** The page is gone for good (turned off in settings, or the Google feed took its place). */
    void destroy() {
        resetPull();
        speaker.stop();
        removeCallbacks(refreshPage);
        sideBack = sideOn = false;
        if (web == null) return;
        if (stopped) web.resumeTimers(); // timers are process-wide: don't leave them paused for a later WebView
        removeView(web);
        web.destroy();
        web = null;
    }

    void setInsets(int top, int bottom) {
        insetTop = top;
        insetBottom = bottom;
        pushInsets();
    }

    /** Keyboard height: Horizon's window does not resize for it, so the page keeps a field above it itself. */
    void setIme(int bottom) {
        if (bottom == ime) return;
        ime = bottom;
        js("window.hz&&hz.setKeyboard&&hz.setKeyboard(" + (ime / U.density) + ")");
    }

    void js(String code) { act.runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); }); }

    private void pushInsets() {
        float d = U.density;
        js("if(document.documentElement){document.documentElement.style.setProperty('--sat','" + (insetTop / d) + "px');"
                + "document.documentElement.style.setProperty('--sab','" + (insetBottom / d) + "px')}");
    }

    /** The page is updated once the swipe to it has settled: no layout or drawing of it while it moves. */
    private final Runnable refreshPage = new Runnable() {
        @Override public void run() {
            if (act.workspace == null || act.workspace.current != act.workspace.feedPage()) return;
            if (!act.workspace.settled()) postDelayed(this, 80);
            else js("window.hz&&hz.refresh()");
        }
    };

    /** A minute has passed while the page is on screen. */
    void minute() { if (act.workspace != null && act.workspace.current == act.workspace.feedPage()) js("window.hz&&hz.minute&&hz.minute()"); }

    void refresh() {
        removeCallbacks(refreshPage);
        postDelayed(refreshPage, 80);
    }

    /** Hands the launcher's active look (palette, corner radius, mode), the ink that reads on the wallpaper
     *  and the weather units to the page. */
    void setLook(U.Pal p, boolean darkInk, String units) {
        this.units = "F".equals(units) ? "F" : "C";
        // the app library's own colors (AllAppsView.restyle), so the page and the drawer always match
        int page = p.solid | 0xff000000;
        int tray = U.over(page, p.dark ? 0x14ffffff : 0x0d000000);
        int field = U.over(tray, p.dark ? 0x29ffffff : 0x14000000);
        setBackgroundColor(page); // what shows above the page while it is pulled down
        indicator.setColors(tray, p.accent);
        dark = p.dark;
        toolbar = page;
        String before = look;
        try {
            look = new JSONObject().put("dark", p.dark).put("black", p.black).put("style", p.style)
                    .put("ink", darkInk).put("units", this.units)
                    .put("page", css(page)).put("tray", css(tray)).put("field", css(field))
                    .put("trayR", CARD_R).put("fieldR", CARD_R - 16)
                    .put("bg", css(p.solid | 0xff000000)).put("surface", css(p.surface)).put("solid", css(p.solid | 0xff000000)).put("sunk", css(p.sunk)) // bg and solid opaque: sheets must not show the page through
                    .put("chip", css(p.chip)).put("fg", css(p.fg)).put("fg2", css(p.fg2)).put("fg3", css(p.fg3))
                    .put("accent", css(p.accent)).put("accentSoft", css(U.alpha(p.accent, 0.16f))).put("onAccent", css(p.onAccent))
                    .put("line", css(p.line)).put("danger", css(p.danger)).put("rim", p.rim == 0 ? "transparent" : css(p.rim))
                    .put("radius", p.radius).toString();
            if (!look.equals(before)) js("window.hz&&hz.setLook&&hz.setLook(" + look + ")");
        } catch (Exception ignored) { }
    }

    private static String css(int c) {
        return "rgba(" + Color.red(c) + "," + Color.green(c) + "," + Color.blue(c) + "," + (Color.alpha(c) / 255f) + ")";
    }

    /** Home was pressed: a sheet open on the page closes (the page keeps its place). */
    void closeSheet() { js("window.hz&&hz.closeSheet&&hz.closeSheet()"); }

    void back(ValueCallback<String> cb) {
        if (web == null) cb.onReceiveValue("0");
        else web.evaluateJavascript("window.hz?hz.back():0", cb);
    }

    void onPermission(int code, boolean ok) {
        if (code == Launcher.REQ_CAL) js("window.hz&&hz.onCalendarPermission(" + ok + ")");
        if (code == Launcher.REQ_LOC) js("window.hz&&hz.onLocationPermission(" + ok + ")");
    }

    /** Microsoft sends the browser back to horizon://auth?code=... after sign-in. */
    void handleAuthRedirect(Uri u) {
        if (u == null || !Cloud.REDIRECT.equals(u.getScheme() + "://" + u.getHost())) return;
        cloud.finishSignIn(u, (ok, msg) -> js("window.hz&&hz.onMsAuth(" + ok + "," + JSONObject.quote(msg) + ")"));
    }

    private Cloud.Reply replyTo(String id) {
        return (ok, body) -> js("window.hz&&hz.onFetch(" + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(body) + ")");
    }

    /** Exposed to the page as window.HorizonNative. */
    private final class Bridge {
        @JavascriptInterface
        public String apps() {
            JSONArray a = new JSONArray();
            for (Apps.App x : act.apps.all) {
                try {
                    a.put(new JSONObject().put("label", x.label).put("pkg", x.pkg).put("cmp", x.cn.flattenToString()).put("cat", x.category));
                } catch (Exception ignored) { }
            }
            return a.toString();
        }

        @JavascriptInterface
        public void launch(String cmp) {
            act.runOnUiThread(() -> {
                ComponentName cn = ComponentName.unflattenFromString(cmp);
                if (cn == null) return;
                Apps.App a = act.apps.first(cn.getPackageName());
                if (a != null) act.launchApp(a, web != null ? web : FeedView.this);
            });
        }

        @JavascriptInterface
        public void appInfo(String pkg) {
            act.startSafely(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
        }

        @JavascriptInterface
        public void uninstall(String pkg) {
            act.startSafely(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
        }

        @JavascriptInterface
        public boolean calendarAllowed() {
            return act.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public void requestCalendar() {
            act.runOnUiThread(() -> act.requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, Launcher.REQ_CAL));
        }

        @JavascriptInterface
        public String events(int days) {
            JSONArray a = new JSONArray();
            if (!calendarAllowed()) return a.toString();
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
            cal.set(java.util.Calendar.MINUTE, 0);
            cal.set(java.util.Calendar.SECOND, 0);
            long start = cal.getTimeInMillis() - 24L * 3600 * 1000;
            long end = start + (days + 2L) * 24 * 3600 * 1000;
            Uri.Builder ub = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(ub, start);
            ContentUris.appendId(ub, end);
            String[] proj = {
                    CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.DISPLAY_COLOR, CalendarContract.Instances.SELF_ATTENDEE_STATUS
            };
            try (Cursor cur = act.getContentResolver().query(ub.build(), proj,
                    CalendarContract.Instances.VISIBLE + "=1", null, CalendarContract.Instances.BEGIN + " ASC")) {
                while (cur != null && cur.moveToNext()) {
                    if (cur.getInt(7) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue;
                    a.put(new JSONObject().put("id", cur.getLong(0)).put("title", cur.isNull(1) ? "" : cur.getString(1))
                            .put("begin", cur.getLong(2)).put("end", cur.getLong(3)).put("allDay", cur.getInt(4) == 1)
                            .put("loc", cur.isNull(5) ? "" : cur.getString(5)).put("color", cur.getInt(6)));
                }
            } catch (Exception ignored) { }
            return a.toString();
        }

        @JavascriptInterface
        public void openEvent(String id) { openEventAt(id, "0", "0"); }

        /** Opens the occurrence that was tapped: a repeating event otherwise opens on its first date. */
        @JavascriptInterface
        public void openEventAt(String id, String begin, String end) {
            long b, e, eid;
            try { eid = Long.parseLong(id); b = Long.parseLong(begin); e = Long.parseLong(end); } catch (NumberFormatException x) { return; }
            Intent i = new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid));
            if (b > 0) i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, b);
            if (e > 0) i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e);
            act.startSafely(i);
        }

        @JavascriptInterface
        public void newEvent() { act.startSafely(new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)); }

        @JavascriptInterface
        public void webSearch(String q) { act.runOnUiThread(() -> act.webSearch(q)); }

        @JavascriptInterface
        public void vibrate() {
            Vibrator v = act.getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[]{0, 160, 120, 160, 120, 260}, -1));
        }

        @JavascriptInterface
        public void homeSettings() { act.startSafely(new Intent(Settings.ACTION_HOME_SETTINGS)); }

        @JavascriptInterface
        public boolean isHome() { return act.isDefaultHome(); }

        @JavascriptInterface
        public int stories() { try { return Integer.parseInt(act.prefs.sp.getString("feedStop", "15")); } catch (Exception e) { return 15; } }

        @JavascriptInterface
        public boolean time24() { return android.text.format.DateFormat.is24HourFormat(act); }

        @JavascriptInterface
        public void openUrl(String url) {
            Uri u = Uri.parse(url);
            if ("https".equals(u.getScheme()) || "http".equals(u.getScheme())) act.startSafely(new Intent(Intent.ACTION_VIEW, u));
        }

        /** A story opens as a Custom Tab in your browser, in the page's colors; browsers without them open it as usual. */
        @JavascriptInterface
        public void openStory(String url) {
            Uri u = Uri.parse(url);
            if (!"https".equals(u.getScheme())) return;
            android.os.Bundle b = new android.os.Bundle();
            b.putBinder("android.support.customtabs.extra.SESSION", null); // this is what asks for a Custom Tab
            b.putInt("android.support.customtabs.extra.TOOLBAR_COLOR", toolbar);
            b.putInt("androidx.browser.customtabs.extra.COLOR_SCHEME", dark ? 2 : 1);
            b.putInt("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
            b.putInt("androidx.browser.customtabs.extra.SHARE_STATE", 1);
            b.putBoolean("android.support.customtabs.extra.ENABLE_URLBAR_HIDING", true);
            Intent i = new Intent(Intent.ACTION_VIEW, u).putExtras(b);
            act.runOnUiThread(() -> act.startSafely(i));
        }

        /** Where the row of topics is on the page (CSS pixels) and whether it can scroll back or on. */
        @JavascriptInterface
        public void sideScroll(int top, int bottom, boolean back, boolean on) {
            sideTop = Math.round(top * U.density);
            sideBottom = Math.round(bottom * U.density);
            sideBack = back;
            sideOn = on;
        }

        @JavascriptInterface
        public void openGoogleFeed() { act.runOnUiThread(act::openGoogleApp); }

        @JavascriptInterface
        public void fetchText(String id, String url) { cloud.fetchText(url, replyTo(id)); }

        /** The page finished a pull to refresh: an empty message means all is fresh, otherwise it says why not. */
        @JavascriptInterface
        public void refreshDone(String message) { act.runOnUiThread(() -> endRefresh(message == null ? "" : message)); }

        @JavascriptInterface
        public void haptic() { act.runOnUiThread(() -> performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)); }

        /** A sheet is open on the page: no pull to refresh under it. */
        @JavascriptInterface
        public void sheetOpen(boolean open) { act.runOnUiThread(() -> sheetOpen = open); }

        /** A story's picture, summary, site name and icon; only Google News article links are accepted. */
        @JavascriptInterface
        public void preview(String key, String url) {
            if (stopped) return;
            previews.preview(url, json -> js("window.hz&&hz.onPreview(" + JSONObject.quote(key) + "," + (json == null ? "null" : json) + ")"));
        }

        /** Reads these texts aloud, one after another; an empty list stops. hz.onSpeak hears which one, or -1 at the end. */
        @JavascriptInterface
        public void speak(String json) {
            java.util.List<String> t = new java.util.ArrayList<>();
            try { org.json.JSONArray a = new org.json.JSONArray(json); for (int i = 0; i < Math.min(12, a.length()); i++) { String s = a.getString(i); t.add(s.substring(0, Math.min(600, s.length()))); } }
            catch (Exception e) { return; }
            act.runOnUiThread(() -> {
                if (t.isEmpty() || web == null) speaker.stop();
                else speaker.speak(t, i -> js("window.hz&&hz.onSpeak&&hz.onSpeak(" + i + ")"));
            });
        }

        /** All stories of a section (Top stories, World...) with their pictures, in one request. */
        @JavascriptInterface
        public void section(String topic) {
            if (stopped) return;
            previews.section(topic, json -> js("window.hz&&hz.onSection&&hz.onSection(" + JSONObject.quote(topic) + "," + (json == null ? "null" : json) + ")"));
        }

        @JavascriptInterface
        public void share(String title, String url) {
            Uri u = Uri.parse(url);
            if (!"https".equals(u.getScheme())) return;
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url);
            if (title != null && !title.isEmpty()) i.putExtra(Intent.EXTRA_SUBJECT, title);
            act.startSafely(Intent.createChooser(i, null));
        }

        @JavascriptInterface
        public boolean locationAllowed() {
            return act.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }

        @JavascriptInterface
        public void requestLocation() {
            act.runOnUiThread(() -> act.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, Launcher.REQ_LOC));
        }

        @JavascriptInterface
        public void requestLocationFix() {
            act.runOnUiThread(() -> {
                final double[][] fix = new double[1][];
                cloud.locate(
                        f -> { fix[0] = f; if (f == null) js("window.hz&&hz.onLocation(null)"); },
                        place -> js("window.hz&&hz.onLocation(" + fix[0][0] + "," + fix[0][1] + "," + JSONObject.quote(place) + ")"));
            });
        }

        @JavascriptInterface
        public String msStatus() {
            try { return new JSONObject().put("signedIn", cloud.signedIn()).put("name", cloud.accountName()).toString(); }
            catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface public String msGetClientId() { return cloud.clientId(); }
        @JavascriptInterface public void msSetClientId(String id) { cloud.setClientId(id); }

        @JavascriptInterface
        public void msSignIn() {
            if (!cloud.clientId().isEmpty()) act.startSafely(new Intent(Intent.ACTION_VIEW, cloud.authorizeUri()));
        }

        @JavascriptInterface public void msSignOut() { cloud.signOut(); }

        @JavascriptInterface
        public void msGraph(String id, String method, String path, String body) { cloud.graph(method, path, body, replyTo(id)); }
    }
}

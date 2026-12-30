package com.praiselab.horizon;

import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/** Hosts one app widget on the home screen and keeps it told about its real size. */
final class WidgetFrame extends HoldFrame {
    final Item item;
    AppWidgetHostView hv;
    AppWidgetProviderInfo info;
    private int lastW, lastH;

    WidgetFrame(Launcher l, Item item) {
        super(l);
        this.item = item;
        setTag(item);
        setWillNotDraw(false);
    }

    private final android.graphics.Path mask = new android.graphics.Path();
    private final android.graphics.RectF box = new android.graphics.RectF();

    /** Clips every widget to the same rounded corners, whatever the app draws, over the card it sits on. */
    @Override
    protected void dispatchDraw(android.graphics.Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) { super.dispatchDraw(c); return; }
        box.set(0, 0, w, h);
        mask.reset();
        Sq.path(mask, box, U.dp(U.R_CARD));
        int sc = c.save();
        c.clipPath(mask);
        if (back != 0) c.drawColor(back);
        super.dispatchDraw(c);
        c.restoreToCount(sc);
    }

    static final int DARK_CARD = 0xff1c1c1e, LIGHT_CARD = 0xfff4f4f6;
    /** The card behind the widget; 0: none, the widget fills its frame with a picture of its own. */
    private int back;
    private final Runnable seat = this::seat;

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (hv == null) return;
        removeCallbacks(seat);
        postDelayed(seat, 250); // once the app's content has settled
    }

    /**
     * Looks at what the app drew. A widget with its own plate gets a card of that plate's color, so it runs to the
     * frame's edges and corners; one without a plate gets Horizon's card and an even margin.
     */
    private void seat() {
        int w = getWidth(), h = getHeight();
        if (hv == null || w == 0 || h == 0) return;
        int bw = 96, bh = U.clampInt(Math.round(96f * h / w), 12, 192);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.scale(bw / (float) w, bh / (float) h);
        c.translate(hv.getLeft(), hv.getTop());
        try { hv.draw(c); }
        catch (RuntimeException e) { // a picture that can't be drawn this way: the plates alone will do
            b.eraseColor(0);
            c = new android.graphics.Canvas(b);
            c.scale(bw / (float) w, bh / (float) h);
            c.translate(hv.getLeft(), hv.getTop());
            try { plates(hv, c); } catch (RuntimeException ignored) { return; }
        }
        int[] px = new int[bw * bh];
        b.getPixels(px, 0, bw, 0, 0, bw, bh);
        int solid = 0, some = 0, gray = 0;
        float light = 0;
        for (int p : px) {
            int a = p >>> 24;
            if (a > 230) solid++;
            if (a > 40) some++;
            int r = p >> 16 & 255, g = p >> 8 & 255, bl = p & 255;
            if (a > 100 && Math.max(r, Math.max(g, bl)) - Math.min(r, Math.min(g, bl)) < 40) { gray++; light += (r + g + bl) / 765f; }
        }
        if (some < px.length / 300) return; // still empty
        int color;
        boolean margin = false;
        if (solid > px.length * 0.55f) color = plateColor(px, bw, bh);
        else {
            color = gray > 0 && light / gray < 0.4f ? LIGHT_CARD : DARK_CARD; // the card its text can be read on
            margin = some < px.length * 0.5f;
        }
        if (color != back) { back = color; invalidate(); }
        if (margin && getPaddingLeft() == 0) {
            int in = U.dp(8);
            setPadding(in, in, in, in);
            post(this::updateSize);
        }
    }

    /** The plate's color just inside its four sides; 0 when they differ (a photo, a map). */
    private static int plateColor(int[] px, int w, int h) {
        int[][] from = {{0, h / 2, 1, 0}, {w - 1, h / 2, -1, 0}, {w / 2, 0, 0, 1}, {w / 2, h - 1, 0, -1}};
        int[] lo = {255, 255, 255}, hi = {0, 0, 0}, sum = {0, 0, 0};
        int n = 0;
        for (int[] f : from) {
            int x = f[0], y = f[1];
            while (x >= 0 && y >= 0 && x < w && y < h && px[y * w + x] >>> 24 <= 230) { x += f[2]; y += f[3]; }
            x += f[2]; y += f[3];
            if (x < 0 || y < 0 || x >= w || y >= h) continue;
            int p = px[y * w + x];
            for (int k = 0; k < 3; k++) {
                int v = p >> (16 - 8 * k) & 255;
                lo[k] = Math.min(lo[k], v);
                hi[k] = Math.max(hi[k], v);
                sum[k] += v;
            }
            n++;
        }
        if (n < 3) return 0;
        for (int k = 0; k < 3; k++) if (hi[k] - lo[k] > 36) return 0;
        return 0xff000000 | sum[0] / n << 16 | sum[1] / n << 8 | sum[2] / n;
    }

    /** Draws only the backgrounds of the views that make up the widget's plate. */
    private void plates(View v, android.graphics.Canvas c) {
        if (v.getVisibility() != VISIBLE || v.getWidth() < getWidth() * 0.6f || v.getHeight() < getHeight() * 0.6f) return;
        if (v.getBackground() != null) v.getBackground().draw(c);
        if (!(v instanceof ViewGroup)) return;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View k = ((ViewGroup) v).getChildAt(i);
            int s = c.save();
            c.translate(k.getLeft(), k.getTop());
            plates(k, c);
            c.restoreToCount(s);
        }
    }

    void setWidget(AppWidgetHostView v, AppWidgetProviderInfo info) {
        this.hv = v;
        this.info = info;
        v.setPadding(0, 0, 0, 0); // Android insets older widgets; Horizon's grid already spaces them
        addView(v, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void setPlaceholder(String text, U.Pal p) {
        TextView t = U.text(getContext(), 14, 0xccffffff, U.REGULAR);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setPadding(U.dp(12), U.dp(12), U.dp(12), U.dp(12));
        back = DARK_CARD;
        addView(t, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (hv != null && w > 0 && h > 0 && (w != lastW || h != lastH)) {
            lastW = w;
            lastH = h;
            post(this::updateSize);
        }
    }

    private static final String COLUMNS = "semAppWidgetColumnSpan", ROWS = "semAppWidgetRowSpan";

    private void updateSize() {
        float d = U.density; // Horizon's dp: widgets draw with Horizon's content size, so report sizes in the same units
        int wd = Math.round((getWidth() - getPaddingLeft() - getPaddingRight()) / d);
        int hd = Math.round((getHeight() - getPaddingTop() - getPaddingBottom()) / d);
        Bundle o = new Bundle();
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wd);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wd);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hd);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hd);
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                ArrayList<SizeF> sizes = new ArrayList<>();
                sizes.add(new SizeF(wd, hd));
                hv.updateAppWidgetSize(o, sizes);
            } else {
                hv.updateAppWidgetSize(o, wd, hd, wd, hd);
            }
            // Samsung's widgets choose their layout by grid cells, as its own Home counts them, and draw the smallest without.
            // Sent apart: Android passes the options above on only when the size itself has changed.
            AppWidgetManager m = AppWidgetManager.getInstance(getContext());
            Bundle had = m.getAppWidgetOptions(hv.getAppWidgetId()), n = new Bundle();
            n.putInt(COLUMNS, cells(getWidth()));
            n.putInt(ROWS, cells(getHeight()));
            if (had.getInt(COLUMNS) != n.getInt(COLUMNS) || had.getInt(ROWS) != n.getInt(ROWS)) m.updateAppWidgetOptions(hv.getAppWidgetId(), n);
        } catch (Exception ignored) { }
    }

    /** How many cells of a usual four-column Home a side covers: half the screen is 2, all of it 4. */
    private int cells(int px) {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return Math.max(1, Math.round(px / (Math.min(m.widthPixels, m.heightPixels) * 0.225f)));
    }

    /** Widgets with their own scrolling lists keep vertical swipes instead of opening the app drawer. */
    boolean scrollable() { return hasScroller(this); }

    private static boolean hasScroller(View v) {
        if (v instanceof AbsListView || v instanceof ScrollView) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (hasScroller(g.getChildAt(i))) return true;
        }
        return false;
    }
}

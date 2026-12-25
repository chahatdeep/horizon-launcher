package com.praiselab.horizon;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Drag handles around a tile, widget or card. Snaps to whole cells and shows the size as you
 * drag. On Home it only grows into free space; on a Widgets page the widgets below make room.
 */
final class ResizeFrame extends View {
    private static final int LEFT = 0, TOP = 1, RIGHT = 2, BOTTOM = 3, MINUS = 4;
    final View target;
    private final Launcher l;
    private final CellLayout cl;
    private final Item item;
    private final int minX, minY, maxY;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), knob = new Paint(Paint.ANTI_ALIAS_FLAG),
            ring = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG), pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint minus = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int handle = -1;
    private float sx, sy;
    private int ox, oy, osx, osy;

    ResizeFrame(Launcher l, View target, Item item, CellLayout cl, int minX, int minY) {
        super(l);
        this.l = l;
        this.target = target;
        this.item = item;
        this.cl = cl;
        this.minX = Math.max(1, minX);
        this.minY = Math.max(1, minY);
        this.maxY = cl.container == Item.PANEL ? 12 : 8;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(U.dp(2));
        stroke.setColor(l.pal.accent);
        knob.setColor(l.pal.accent);
        ring.setColor(0xffffffff);
        pill.setColor(0xe6000000);
        label.setColor(0xffffffff);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(U.dp(13));
        label.setTypeface(U.MEDIUM);
    }

    private java.util.Map<Item, Integer> from; // Widgets page: the rows the others were in when the drag began

    private android.animation.ValueAnimator follow;

    /** The handles follow the card while it glides to its new size. */
    private void followTarget() {
        if (follow != null) follow.cancel();
        follow = android.animation.ValueAnimator.ofFloat(0f, 1f).setDuration(260);
        follow.addUpdateListener(a -> invalidate());
        follow.start();
    }

    private RectF box() {
        Rect r = U.rectIn(target, this);
        RectF f = new RectF(r);
        f.inset(U.dp(2), U.dp(2));
        return f;
    }

    private float[][] knobs() {
        RectF b = box();
        return new float[][]{{b.left, b.centerY()}, {b.centerX(), b.top}, {b.right, b.centerY()}, {b.centerX(), b.bottom}, {b.left + U.dp(5), b.top + U.dp(5)}};
    }

    private final java.util.List<Rect> kept = new java.util.ArrayList<>();

    /** The side handles of a wide widget sit at the screen's edge: pulling one there is not Android's Back swipe. */
    private void keepEdges(float[][] k) {
        java.util.List<Rect> now = new java.util.ArrayList<>();
        int r = U.dp(34);
        for (int i : new int[]{LEFT, RIGHT}) now.add(new Rect(Math.round(k[i][0]) - r, Math.round(k[i][1]) - r, Math.round(k[i][0]) + r, Math.round(k[i][1]) + r));
        if (now.equals(kept)) return;
        kept.clear();
        kept.addAll(now);
        setSystemGestureExclusionRects(now);
    }

    private int pid;

    int handleAt(float x, float y) {
        float[][] k = knobs();
        int best = -1;
        double bd = U.dp(34);
        for (int i = 0; i < k.length; i++) {
            double d = Math.hypot(x - k[i][0], y - k[i][1]);
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    @Override
    protected void onDraw(Canvas c) {
        RectF b = box();
        c.drawRoundRect(b, U.dp(18), U.dp(18), stroke);
        float[][] k = knobs();
        keepEdges(k);
        for (int i = 0; i < 4; i++) {
            c.drawCircle(k[i][0], k[i][1], U.dp(11), ring);
            c.drawCircle(k[i][0], k[i][1], U.dp(8), knob);
        }
        // the minus of Home's cards and the Control Center: takes the card away
        float mx = k[MINUS][0], my = k[MINUS][1];
        minus.setColor(0xffd1d1d6);
        c.drawCircle(mx, my, U.dp(12), minus);
        minus.setColor(0xff1c1c1e);
        c.drawRoundRect(mx - U.dp(5.5f), my - U.dp(1.1f), mx + U.dp(5.5f), my + U.dp(1.1f), U.dp(1.1f), U.dp(1.1f), minus);
        String t = item.spanX + " × " + item.spanY;
        float w = label.measureText(t) + U.dp(20), h = U.dp(26), cx = b.centerX(), cy = b.top - U.dp(22);
        if (cy - h / 2 < l.insetTop) cy = b.bottom + U.dp(22);
        c.drawRoundRect(new RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), h / 2, h / 2, pill);
        c.drawText(t, cx, cy - (label.ascent() + label.descent()) / 2, label);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) pid = e.getPointerId(0);
        int p = e.findPointerIndex(pid); // the finger on the handle; any other one is ignored
        if (a == MotionEvent.ACTION_POINTER_UP && p == e.getActionIndex()) a = MotionEvent.ACTION_UP;
        p = Math.max(0, p);
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                handle = handleAt(e.getX(), e.getY());
                if (handle < 0) return false;
                sx = e.getX(); sy = e.getY();
                ox = item.x; oy = item.y; osx = item.spanX; osy = item.spanY;
                from = item.container == Item.PANEL ? l.panelRows(item) : null;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (handle < 0) return false;
                if (handle == MINUS) return true;
                int dx = Math.round((e.getX(p) - sx) / cl.cellW), dy = Math.round((e.getY(p) - sy) / cl.cellH);
                int nx = ox, ny = oy, nsx = osx, nsy = osy;
                if (handle == LEFT) { nx = Math.min(ox + osx - minX, Math.max(0, ox + dx)); nsx = osx + (ox - nx); }
                if (handle == RIGHT) nsx = Math.max(minX, Math.min(cl.cols - ox, osx + dx));
                if (handle == TOP) { ny = Math.min(oy + osy - minY, Math.max(0, oy + dy)); nsy = osy + (oy - ny); }
                if (handle == BOTTOM) nsy = Math.max(minY, Math.min(maxY, osy + dy));
                // Home pages never scroll: a card may only grow as far as the last row on screen (it used to grow
                // past it, and two seconds later the overflow fix moved it somewhere else)
                boolean fixed = cl.container == Item.DESKTOP && cl.fitRows > 0;
                int rows = fixed ? cl.fitRows : Math.max(cl.rows, ny + nsy + 1);
                boolean push = from != null && handle != TOP; // upward it only takes free rows
                if (push && (nx != item.x || nsx != item.spanX || nsy != item.spanY)) {
                    item.x = nx; item.spanX = nsx; item.spanY = nsy;
                    followTarget();
                    l.pushDown(item, from, oy + osy);
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    post(this::invalidate);
                    return true;
                }
                if (!push && (nx != item.x || ny != item.y || nsx != item.spanX || nsy != item.spanY)
                        && Store.fits(l.store.grid(item.container, item.screen, cl.cols, rows, item), nx, ny, nsx, nsy)) {
                    item.x = nx; item.y = ny; item.spanX = nsx; item.spanY = nsy;
                    Launcher.glide(cl); // the card grows to its new size instead of jumping
                    followTarget();
                    if (target instanceof TileView) ((TileView) target).restyle();
                    CellLayout.LP lp = (CellLayout.LP) target.getLayoutParams();
                    lp.x = nx; lp.y = ny; lp.sx = nsx; lp.sy = nsy;
                    target.requestLayout();
                    target.invalidate();
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    post(this::invalidate);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (handle == MINUS) {
                    handle = -1;
                    if (a == MotionEvent.ACTION_UP && Math.hypot(e.getX(p) - sx, e.getY(p) - sy) < U.dp(24)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        l.removeCard(target, item);
                    }
                    return true;
                }
                if (handle >= 0) l.store.save();
                handle = -1;
                return true;
        }
        return false;
    }
}

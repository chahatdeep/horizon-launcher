package com.praiselab.horizon;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

/**
 * The home tile grid (square cells, grows downward, scrolls vertically) or the dock (one fixed row).
 * A home folder opens inline: its panel is inserted under the folder and the tiles below shift down.
 */
final class CellLayout extends ViewGroup {
    static final class LP extends ViewGroup.LayoutParams {
        int x, y, sx, sy;
        LP(int x, int y, int sx, int sy) { super(MATCH_PARENT, MATCH_PARENT); this.x = x; this.y = y; this.sx = sx; this.sy = sy; }
    }

    final Launcher l;
    final long container;
    int screen, cols = 4, rows = 6, cellW, cellH;
    boolean tiles;
    int minRows = 10;
    /** Tile mode: cell height as a multiple of cell width; spare empty rows kept below the last item. */
    float aspect = 1f;
    int extraRows = 3;
    /** Home: only as many rows as fill the screen (plus spare rows while dragging), so empty space never scrolls. */
    boolean fitScreen, expand, spareWhileDragging;
    /** Home: how many rows fit on screen (0 until measured). */
    int fitRows;
    Runnable onOverflow;
    private int fitFor = -1;
    /** Space between neighbouring items (half on each side of every cell), so all gaps are equal. */
    int gap;
    View panel;
    int panelRow = -1;
    private int panelH;
    private Rect hint;
    private final Paint hf = new Paint(Paint.ANTI_ALIAS_FLAG), hs = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GestureDetector gd;

    CellLayout(Launcher l, long container, int screen) {
        super(l);
        this.l = l;
        this.container = container;
        this.screen = screen;
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        hf.setColor(0x26ffffff);
        hs.setColor(0x99ffffff);
        hs.setStyle(Paint.Style.STROKE);
        hs.setStrokeWidth(U.dp(1.5f));
        gd = new GestureDetector(l, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public void onLongPress(MotionEvent e) {
                int[] c = cellAt(e.getX(), e.getY());
                if (childAt(c[0], c[1]) == null) l.onEmptyLongPress();
            }
            @Override public boolean onDoubleTap(MotionEvent e) { l.onDoubleTap(); return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                // a tap on empty space closes an open folder (but not a tap inside the folder itself)
                if (panel != null && e.getY() >= panel.getTop() && e.getY() <= panel.getBottom()) return false;
                int[] c = cellAt(e.getX(), e.getY());
                if (childAt(c[0], c[1]) == null) l.onEmptyTap();
                return false;
            }
        });
    }

    void setGrid(int cols, int rows) { this.cols = cols; this.rows = rows; requestLayout(); }

    @Override
    protected void onMeasure(int ws, int hs2) {
        int w = MeasureSpec.getSize(ws);
        cellW = Math.max(1, (w - getPaddingLeft() - getPaddingRight()) / cols);
        int h;
        if (tiles) {
            cellH = Math.round(cellW * aspect);
            int maxRow = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v == panel) continue;
                LP lp = (LP) v.getLayoutParams();
                maxRow = Math.max(maxRow, lp.y + lp.sy);
            }
            rows = Math.max(minRows, maxRow + (spareWhileDragging && !expand ? 0 : extraRows));
            panelH = 0;
            if (panel != null) {
                panel.measure(MeasureSpec.makeMeasureSpec(w - getPaddingLeft() - getPaddingRight(), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                panelH = panel.getMeasuredHeight();
            }
            int visible = 0;
            if (fitScreen && getParent() instanceof View) {
                View sc = (View) getParent();
                visible = sc.getHeight() - sc.getPaddingTop() - sc.getPaddingBottom();
                if (visible <= 0) { if (fitFor != 0) { fitFor = 0; post(this::requestLayout); } visible = 0; }
                else {
                    fitFor = visible;
                    // the rows fill the screen; an open folder adds its own height below its row, and Home then
                    // scrolls to show it (taking it out of the rows' room squeezed the lower rows under the dock)
                    int avail = visible - getPaddingTop() - getPaddingBottom();
                    int fit = Math.max(1, avail / cellH);
                    // share the leftover height between rows, so the last row sits right above the dock
                    cellH = Math.max(cellH, avail / fit);
                    fitRows = fit;
                    // Home never scrolls: nothing may sit below the screen
                    rows = fit;
                    if (maxRow > fit && panel == null && !expand && onOverflow != null) post(onOverflow);
                }
            }
            h = Math.max(visible, getPaddingTop() + rows * cellH + getPaddingBottom() + panelH);
        } else {
            h = MeasureSpec.getSize(hs2);
            cellH = Math.max(1, (h - getPaddingTop() - getPaddingBottom()) / rows);
        }
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v == panel) continue;
            LP lp = (LP) v.getLayoutParams();
            int half = half(v, lp);
            v.measure(MeasureSpec.makeMeasureSpec(Math.max(1, half > 0 ? half : lp.sx * cellW - gap - 2 * edge(v, lp)), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.max(1, lp.sy * cellH - gap), MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l0, int t0, int r0, int b0) {
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v == panel) {
                int top = getPaddingTop() + panelRow * cellH;
                v.layout(getPaddingLeft(), top, getWidth() - getPaddingRight(), top + panelH);
                continue;
            }
            LP lp = (LP) v.getLayoutParams();
            int x = getPaddingLeft() + lp.x * cellW + gap / 2, y = getPaddingTop() + lp.y * cellH + shift(lp.y) + gap / 2;
            int e = edge(v, lp), half = half(v, lp);
            if (half > 0) {
                int from = lp.x == 0 ? x + e : getPaddingLeft() + cols * cellW - gap / 2 - e - half;
                v.layout(from, y, from + half, y + lp.sy * cellH - gap);
                continue;
            }
            v.layout(x + e, y, x + lp.sx * cellW - gap - e, y + lp.sy * cellH - gap);
        }
    }

    /** Home: a widget or larger tile is drawn in at both sides, so its edges sit on the same lines as the icons'. */
    private int edge(View v, LP lp) {
        if (!tiles || container != Item.DESKTOP || (lp.sx == 1 && lp.sy == 1)) return 0;
        float w = cellW - gap;
        return Math.max(0, Math.round((w - TileView.iconSide(w, cellH - gap, true)) / 2f));
    }

    /**
     * Five columns can't be split in two, so two widgets that fill a row between them as 3 + 2 columns are drawn as
     * equal halves. The width of a half, or 0 when this item isn't part of such a pair.
     */
    private int half(View v, LP lp) {
        if (!tiles || container != Item.DESKTOP || cols % 2 == 0 || !(v instanceof HoldFrame) || Math.abs(lp.sx * 2 - cols) != 1) return 0;
        for (int i = 0; i < getChildCount(); i++) {
            View o = getChildAt(i);
            if (o == v || !(o instanceof HoldFrame)) continue;
            LP p = (LP) o.getLayoutParams();
            if (p.y == lp.y && p.sy == lp.sy && p.sx + lp.sx == cols && (lp.x == 0 ? p.x == lp.sx : p.x == 0 && lp.x == p.sx))
                return (cols * cellW - gap - 2 * edge(v, lp) - gap) / 2;
        }
        return 0;
    }

    private int shift(int row) { return panel != null && row >= panelRow ? panelH : 0; }

    /** Opens a panel (an expanded folder) below the given row; the rows from there on move down. */
    void setPanel(View p, int row) {
        clearPanel();
        panel = p;
        panelRow = row;
        addView(p, new LP(0, row, cols, 0));
    }

    void clearPanel() {
        if (panel != null) removeView(panel);
        panel = null;
        panelRow = -1;
        panelH = 0;
    }

    @Override protected boolean checkLayoutParams(ViewGroup.LayoutParams p) { return p instanceof LP; }

    int[] cellAt(float px, float py) {
        if (panel != null) {
            float top = getPaddingTop() + panelRow * cellH;
            if (py >= top + panelH) py -= panelH;
            else if (py >= top) py = top - 1;
        }
        int x = (int) Math.floor((px - getPaddingLeft()) / cellW), y = (int) Math.floor((py - getPaddingTop()) / cellH);
        return new int[]{Math.max(0, Math.min(cols - 1, x)), Math.max(0, Math.min(rows - 1, y))};
    }

    Rect cellRect(int x, int y, int sx, int sy) {
        int l0 = getPaddingLeft() + x * cellW, t0 = getPaddingTop() + y * cellH + shift(y);
        return new Rect(l0, t0, l0 + sx * cellW, t0 + sy * cellH);
    }

    View childAt(int cx, int cy) {
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v == panel) continue;
            LP lp = (LP) v.getLayoutParams();
            if (cx >= lp.x && cx < lp.x + lp.sx && cy >= lp.y && cy < lp.y + lp.sy) return v;
        }
        return null;
    }

    /** Where a dragged item would land. The outline glides from cell to cell instead of jumping, and fades in and out. */
    void setHint(Rect cells) {
        if (cells == null ? hint == null : cells.equals(hint)) return; // unchanged: no redraw on every finger move
        hint = cells == null ? null : new Rect(cells);
        if (hint != null) {
            Rect r = cellRect(hint.left, hint.top, hint.width(), hint.height());
            hintTo.set(r);
            hintTo.inset(gap / 2f, gap / 2f);
            if (hintAlpha <= 0.01f) hintNow.set(hintTo); // appears in place
        }
        hintFrom.set(hintNow);
        fromAlpha = hintAlpha;
        if (hintAnim != null) hintAnim.cancel();
        hintAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        hintAnim.setDuration(hint == null ? 120 : 150);
        hintAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        final float toAlpha = hint == null ? 0f : 1f;
        hintAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            if (hint != null) {
                hintNow.set(hintFrom.left + (hintTo.left - hintFrom.left) * t, hintFrom.top + (hintTo.top - hintFrom.top) * t,
                        hintFrom.right + (hintTo.right - hintFrom.right) * t, hintFrom.bottom + (hintTo.bottom - hintFrom.bottom) * t);
            }
            hintAlpha = fromAlpha + (toAlpha - fromAlpha) * t;
            invalidate();
        });
        hintAnim.start();
    }

    private final RectF hintFrom = new RectF(), hintTo = new RectF(), hintNow = new RectF();
    private float hintAlpha, fromAlpha;
    private android.animation.ValueAnimator hintAnim;
    private final android.graphics.Path hintPath = new android.graphics.Path();

    @Override
    protected void onDraw(Canvas c) {
        if (hintAlpha <= 0.01f || hintNow.isEmpty()) return;
        Sq.path(hintPath, hintNow, U.dp(U.R_CARD));
        hf.setAlpha(Math.round(0x26 * hintAlpha));
        hs.setAlpha(Math.round(0x99 * hintAlpha));
        c.drawPath(hintPath, hf);
        c.drawPath(hintPath, hs);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        gd.onTouchEvent(e);
        return true;
    }
}

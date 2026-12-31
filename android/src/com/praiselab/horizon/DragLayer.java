package com.praiselab.horizon;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Root of the home screen. Owns drag and drop, the swipe-up gesture for the app drawer,
 * and transient overlays (long-press menu, widget resize handles).
 */
final class DragLayer extends FrameLayout {
    static final int IDLE = 0, PENDING = 1, DRAGGING = 2;
    static final int FROM_HOME = 0, FROM_DRAWER = 1, FROM_FOLDER = 2;

    /** Where a drag would land right now. */
    static final class Target {
        int bar = -1;
        CellLayout layout;
        int x, y;
        Item merge;
        View mergeView;
        boolean valid;
        int folderSlot = -1; // a new place inside the open folder
    }

    final Launcher l;
    final DropBar bar;
    int state = IDLE;
    /** True while a dropped tile glides to its place (state is already IDLE then). */
    boolean settling;
    Item dragItem;
    View dragSource;
    int dragFrom;
    View popup;
    ResizeFrame resize;

    /** A finger is on the screen. A long press from TalkBack, Voice Access or a keyboard has none: nothing would end its drag. */
    boolean finger;
    private final int slop;
    private ImageView dragView;
    private int dragW, dragH;
    private float offX, offY, startX, startY, lastX, lastY;
    private int dragId;
    private Target hover;
    private int gesture; // 0 undecided, 1 drawer drag, 2 swipe-down done, 3 swallowed, 4 left to a widget
    private float gx, gy;
    private VelocityTracker vt;
    private int scrollDir;
    private final Runnable autoScroll = new Runnable() {
        @Override public void run() {
            if (state == DRAGGING && scrollDir != 0 && l.autoScroll(scrollDir)) {
                updateHover(lastX, lastY);
                postOnAnimation(this);
            }
        }
    };

    DragLayer(Launcher l) {
        super(l);
        this.l = l;
        slop = ViewConfiguration.get(l).getScaledTouchSlop();
        setMotionEventSplittingEnabled(false);
        bar = new DropBar(l);
    }

    private final android.view.ViewTreeObserver.OnPreDrawListener glass = GlassFx::keepUp;

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); getViewTreeObserver().addOnPreDrawListener(glass); }

    @Override protected void onDetachedFromWindow() { getViewTreeObserver().removeOnPreDrawListener(glass); super.onDetachedFromWindow(); }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        // the finger that began a drag keeps it: a palm or a second finger neither moves nor drops the icon
        if (state == IDLE) dragId = e.getPointerId(a == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == 0 ? 1 : 0);
        int p = Math.max(0, e.findPointerIndex(dragId));
        lastX = e.getX(p);
        lastY = e.getY(p);
        if (a == MotionEvent.ACTION_DOWN) finger = true;
        boolean r = super.dispatchTouchEvent(e);
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) finger = false;
        return r;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (state != IDLE) {
            // a finger that lifts without moving after a long press: this lift is the first event taken over here, and
            // it never reaches onTouchEvent. Missed, the icon stayed picked up and the next touch dragged it.
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_UP) onDrag(e);
            return true;
        }
        if (a == MotionEvent.ACTION_DOWN) {
            gesture = 0;
            gx = e.getX();
            gy = e.getY();
            // a menu or card on its way out takes no taps (a second tap used to run its action twice)
            for (View v : leaving) if (hit(v, gx, gy)) { gesture = 3; return true; }
            if (popup != null && hit(popup, gx, gy)) return false;
            if (resize != null && resize.handleAt(gx, gy) < 0) { closeResize(); closePopup(); gesture = 3; return true; }
            if (popup != null && resize != null) { closePopup(); return false; } // on a handle: the same touch pulls it
            if (popup != null && !hit(popup, gx, gy)) { closePopup(); gesture = 3; return true; }
            if (l.touchInWidget(gx, gy)) gesture = 4; // scrolling widgets keep vertical swipes
        }
        if (a == MotionEvent.ACTION_MOVE && gesture == 0 && !l.workspace.covered() && popup == null && resize == null) {
            float dx = e.getX() - gx, dy = e.getY() - gy;
            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                if (dy < 0 && l.canSwipeUp(gy)) {
                    gesture = 1;
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    l.allApps.prepare();
                    return true;
                }
                if (dy > 0 && l.canSwipeDown()) {
                    gesture = 2;
                    l.onSwipeDown();
                    if (l.quick != null) { // the panel comes down with the finger
                        vt = VelocityTracker.obtain();
                        vt.addMovement(e);
                        l.quick.grab(e.getY() - dy); // counted from where the finger landed, or a quick flick would open nothing
                        l.quick.pull(e.getY());
                    }
                    // take the rest of the swipe: the tile it started on gets a cancel, not a click (a short swipe
                    // down on a tile used to open the Control menu and launch that app too)
                    return true;
                }
                gesture = 4;
            }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (state != IDLE) { onDrag(e); return true; }
        if (gesture == 1) {
            vt.addMovement(e);
            float p = U.clamp((gy - e.getY()) / (getHeight() * 0.7f), 0f, 1f);
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_MOVE) l.allApps.setProgress(p);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                vt.computeCurrentVelocity(1000);
                float vy = vt.getYVelocity();
                boolean open = a == MotionEvent.ACTION_UP && (vy < -600 || (vy < 600 && p > 0.25f));
                l.allApps.animateTo(open ? 1f : 0f, -vy / Math.max(1f, getHeight() * 0.7f));
                vt.recycle();
                vt = null;
                gesture = 0;
            }
            return true;
        }
        if (gesture == 2 && vt != null) {
            int a = e.getActionMasked();
            vt.addMovement(e);
            if (l.quick != null && a == MotionEvent.ACTION_MOVE) l.quick.pull(e.getY());
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                vt.computeCurrentVelocity(1000);
                if (l.quick != null && a == MotionEvent.ACTION_UP) l.quick.pull(e.getY());
                if (l.quick != null) l.quick.letGo(a == MotionEvent.ACTION_UP ? vt.getYVelocity() : 0);
                vt.recycle();
                vt = null;
                gesture = 0;
            }
            return true;
        }
        return gesture == 2 || gesture == 3;
    }

    // ---------- drag and drop ----------

    void beginDrag(View src, Item item, int from, Bitmap bmp, Rect r) {
        if (state != IDLE || bmp == null || !finger) return;
        closeResize();
        state = PENDING;
        dragItem = item;
        dragSource = src;
        dragFrom = from;
        startX = lastX;
        startY = lastY;
        dragW = Math.max(1, r.width());
        dragH = Math.max(1, r.height());
        dragView = new ImageView(getContext());
        dragView.setImageBitmap(bmp);
        dragView.setScaleType(ImageView.ScaleType.FIT_XY);
        addView(dragView, new LayoutParams(dragW, dragH));
        dragView.setX(r.left);
        dragView.setY(r.top);
        offX = lastX - r.left;
        offY = lastY - r.top;
        int more = l.edit != null && from == FROM_HOME ? l.edit.with(item).size() : 0;
        if (more > 0) dragView.setForeground(new EditMode.Count(more + 1));
        dragView.animate().scaleX(1.08f).scaleY(1.08f).setDuration(150).start();
        src.setVisibility(INVISIBLE);
        src.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private void onDrag(MotionEvent e) {
        int p = e.findPointerIndex(dragId), a = e.getActionMasked();
        if (a == MotionEvent.ACTION_POINTER_UP && p == e.getActionIndex()) { gesture = 3; a = MotionEvent.ACTION_UP; } // let go; the other finger does nothing more
        p = Math.max(0, p);
        float x = e.getX(p), y = e.getY(p);
        switch (a) {
            case MotionEvent.ACTION_MOVE:
                if (state == PENDING) {
                    if (Math.hypot(x - startX, y - startY) < slop * 1.5f) return;
                    state = DRAGGING;
                    closePopup();
                    l.showAway(true);
                    l.onDragStart(dragItem, dragFrom);
                    boolean app = dragItem.type == Item.APP;
                    boolean many = l.edit != null && dragFrom == FROM_HOME && !l.edit.with(dragItem).isEmpty();
                    if (many) l.edit.carry(dragItem);
                    bar.show(l.pal, dragFrom != FROM_DRAWER, !many && (app || dragItem.type == Item.SHORTCUT), !many && app && l.canUninstall(dragItem));
                    bar.bringToFront();
                    dragView.bringToFront();
                }
                dragView.setX(x - offX);
                dragView.setY(y - offY);
                updateHover(x, y);
                break;
            case MotionEvent.ACTION_UP:
                if (state == PENDING) cancelPending(); else drop(false);
                break;
            case MotionEvent.ACTION_CANCEL:
                if (state == PENDING) cancelPending(); else drop(true);
                break;
        }
    }

    /** A widget held and let go: its outline and its menu. */
    void widgetMenu(View src, Item it) {
        l.showResize(src);
        if (it.type == Item.STACK || it.type == Item.WIDGET || it.type == Item.GLANCE || it.type == Item.MEDIA || it.type == Item.SUGGEST || it.type == Item.CARD || it.container == Item.PANEL) l.showStackMenu(src);
    }

    private void cancelPending() {
        View src = dragSource;
        Item it = dragItem;
        if (popup != null && liftView == null) {
            // the menu stays open: the held icon stays lifted and sharp above Home, which is softened behind it
            liftView = dragView;
            liftSrc = src;
        } else {
            removeView(dragView);
            src.setVisibility(VISIBLE);
        }
        dragView = null;
        state = IDLE;
        dragItem = null;
        dragSource = null;
        if (popup == null && !it.isIcon()) widgetMenu(src, it);
        l.runAfterDrag();
    }

    private void updateHover(float x, float y) {
        Target t = l.findTarget(x, y, dragItem, dragSource, dragView.getX(), dragView.getY());
        Target old = hover;
        hover = t;
        // only what changed is updated, so the landing outline can glide and hovered cards don't restart their motion
        if (old != null) {
            if (old.mergeView != null && old.mergeView != t.mergeView) Launcher.hover(old.mergeView, false);
            if (old.layout != null && (old.layout != t.layout || t.mergeView != null || !t.valid)) old.layout.setHint(null);
        }
        bar.highlight(t.bar);
        if (t.mergeView != null) { if (old == null || old.mergeView != t.mergeView) Launcher.hover(t.mergeView, true); }
        else if (t.layout != null && t.valid) {
            int sx = t.layout.container == Item.HOTSEAT ? 1 : dragItem.spanX, sy = t.layout.container == Item.HOTSEAT ? 1 : dragItem.spanY;
            t.layout.setHint(new Rect(t.x, t.y, t.x + sx, t.y + sy));
        }
        int edge = x < U.dp(28) ? -1 : x > getWidth() - U.dp(28) ? 1 : 0;
        if (edge != flipDir) {
            removeCallbacks(flip);
            flipDir = edge;
            if (edge != 0) postDelayed(flip, 450);
        }
        int dir = 0;
        if (t.bar < 0 && l.overPage(x, y)) {
            if (y < l.homeTop() + U.dp(64)) dir = -1;
            else if (y > l.homeBottom() - U.dp(56)) dir = 1;
        }
        if (dir != scrollDir) {
            removeCallbacks(autoScroll);
            scrollDir = dir;
            if (dir != 0) postOnAnimation(autoScroll);
        }
    }

    private void clearHover() {
        if (hover == null) return;
        if (hover.mergeView != null) Launcher.hover(hover.mergeView, false);
        if (hover.layout != null) hover.layout.setHint(null);
    }

    private int flipDir;
    /** Holding a dragged widget at the screen edge flips to the next widget page. */
    private final Runnable flip = new Runnable() {
        @Override public void run() {
            if (state != DRAGGING || flipDir == 0 || dragItem == null) return;
            if (l.dragFlip(dragItem, flipDir)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            postDelayed(this, 900);
            postDelayed(DragLayer.this::hoverAgain, 480);
        }
    };

    /** The page changed under a finger that holds still. */
    private void hoverAgain() { if (state == DRAGGING && dragItem != null && dragView != null) updateHover(lastX, lastY); }

    private void drop(boolean cancelled) {
        if (!cancelled && !l.workspace.settled()) { // let go while a page is sliding in: it lands on that page, where the finger is
            l.workspace.setCurrentImmediate(l.workspace.current);
            hoverAgain();
        }
        removeCallbacks(flip);
        flipDir = 0;
        removeCallbacks(autoScroll);
        scrollDir = 0;
        Target t = cancelled ? null : hover;
        clearHover();
        hover = null;
        bar.hide();
        final ImageView dv = dragView;
        final Item it = dragItem;
        final int w = dragW, h = dragH;
        Rect dest = l.onDrop(it, dragFrom, dragSource, t);
        dragView = null;
        state = IDLE;
        dragItem = null;
        dragSource = null;
        l.showAway(false);
        settling = true;
        if (dest == null) {
            dv.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(180)
                    .withEndAction(() -> { removeView(dv); settling = false; l.onDropDone(it); }).start();
            return;
        }
        dv.animate().x(dest.centerX() - w / 2f).y(dest.centerY() - h / 2f)
                .scaleX(dest.width() / (float) w).scaleY(dest.height() / (float) h)
                .setDuration(220).setInterpolator(new DecelerateInterpolator(1.6f))
                .withEndAction(() -> { removeView(dv); settling = false; l.onDropDone(it); }).start();
    }

    // ---------- overlays ----------

    // ---------- overlays come in and go out with motion, never a jump ----------

    private final java.util.List<View> leaving = new java.util.ArrayList<>();
    private static final android.view.animation.Interpolator OUT = new android.view.animation.AccelerateInterpolator(1.4f);

    /**
     * Takes an overlay off screen: it fades (and its card, if given, drifts by dy and shrinks to scale) and is then
     * removed. animate = false removes it at once (for example when Home is pressed in another app).
     */
    void dismiss(View v, View card, float dy, float scale, boolean animate) {
        if (v == null || v.getParent() != this || leaving.contains(v)) return;
        if (!animate || !isAttachedToWindow() || !isShown()) { v.animate().cancel(); removeView(v); return; }
        leaving.add(v);
        if (card != null && card != v) {
            card.animate().cancel();
            card.animate().translationY(card.getTranslationY() + dy).scaleX(scale).scaleY(scale)
                    .setDuration(170).setInterpolator(OUT).start();
            v.animate().alpha(0f).setDuration(170).setInterpolator(OUT).withLayer()
                    .withEndAction(() -> { leaving.remove(v); removeView(v); }).start();
        } else {
            v.animate().alpha(0f).translationY(v.getTranslationY() + dy).scaleX(scale).scaleY(scale)
                    .setDuration(140).setInterpolator(OUT).withLayer()
                    .withEndAction(() -> { leaving.remove(v); removeView(v); }).start();
        }
    }

    /** Brings in a full-screen overlay: the dim fades up while its card rises a little into place. */
    void enter(View v, View card, float dy) {
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(200).setInterpolator(new DecelerateInterpolator(1.5f)).withLayer().start();
        // dy 0: the card runs its own entrance (the widget picker); a new animation here would cancel it mid-air
        if (card != null && card != v && dy != 0) {
            card.setTranslationY(card.getTranslationY() + dy);
            card.animate().translationY(card.getTranslationY() - dy).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
    }

    private boolean menuSharp; // the menu of a card that is being resized: Home stays as it is, so you see what you do

    /** The menu under or over a card with resize handles, never on top of them; over a very tall card, between two of them. */
    void showCardMenu(View p, Rect card) {
        showPopup(p, card);
        LayoutParams lp = (LayoutParams) p.getLayoutParams();
        int low = getHeight() - lp.height - U.dp(12) - l.insetBottom, y = card.bottom + U.dp(22);
        if (y > low) y = card.top - lp.height - U.dp(44);
        if (y < l.insetTop + U.dp(8)) y = Math.min(low, card.centerY() + Math.max(U.dp(18), (card.height() / 2 - lp.height) / 2));
        lp.topMargin = Math.max(l.insetTop + U.dp(8), y);
        p.setLayoutParams(lp);
        p.setPivotY(card.centerY() < lp.topMargin ? 0 : lp.height);
    }

    void showPopup(View p, Rect anchor) {
        closePopup(false); // one spring drives the menu: an old one goes at once,
        endMenu();         // also one still on its way out (left behind, it kept taking the touches where it was)
        popup = p;
        p.measure(MeasureSpec.makeMeasureSpec(getWidth() - U.dp(24), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.AT_MOST));
        int w = p.getMeasuredWidth(), h = p.getMeasuredHeight();
        int x = Math.max(U.dp(12), Math.min(getWidth() - w - U.dp(12), anchor.centerX() - w / 2));
        int y = anchor.top - h - U.dp(10);
        if (y < l.insetTop + U.dp(8)) y = anchor.bottom + U.dp(10);
        y = Math.max(l.insetTop + U.dp(8), Math.min(getHeight() - h - U.dp(12) - l.insetBottom, y));
        LayoutParams lp = new LayoutParams(w, h);
        lp.leftMargin = x;
        lp.topMargin = y;
        addView(p, lp);
        // grows out of what was pressed (that stays sharp above Home, which softens behind the menu)
        p.setPivotX(U.clamp(anchor.centerX() - x, 0, w));
        p.setPivotY(anchor.centerY() < y ? 0 : h);
        menuView = p;
        menuSharp = resize != null;
        menuP = 0f;
        menuApply(0f);
        menuSpring.start(0f, 1f, 0f, this::menuApply, null);
    }

    private final Spring menuSpring = new Spring(420f, 0.86f, 0.002f);
    private View liftView, liftSrc;

    /** Puts the lifted icon back in its place on Home. */
    private void dropLift() {
        if (liftView != null) removeView(liftView);
        if (liftSrc != null) liftSrc.setVisibility(VISIBLE);
        liftView = null;
        liftSrc = null;
    }
    private View menuView;
    private float menuP;

    private void menuApply(float v) {
        menuP = v;
        if (menuView == null) return;
        float s = 0.3f + 0.7f * v;
        menuView.setScaleX(s);
        menuView.setScaleY(s);
        menuView.setAlpha(U.clamp(v * 2.5f, 0f, 1f));
        l.recede("menu", menuSharp ? 0f : v);
    }

    /** The menu is gone: its view, the lifted icon and Home's step back are all put away. */
    private void endMenu() {
        if (menuView == null) return;
        menuSpring.cancel();
        leaving.remove(menuView);
        removeView(menuView);
        menuView = null;
        dropLift();
        l.recede("menu", 0f);
    }

    void closePopup() { closePopup(true); }

    void closePopup(boolean animate) {
        if (popup == null) return;
        View p = popup;
        popup = null;
        if (!animate || !isAttachedToWindow()) { endMenu(); return; }
        leaving.add(p); // takes no taps on its way out
        menuSpring.start(menuP, 0f, 0f, this::menuApply, this::endMenu);
    }

    void showResize(ResizeFrame r) {
        closeResize();
        resize = r;
        addView(r, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        r.setAlpha(0f);
        r.animate().alpha(1f).setDuration(150).start();
    }

    void closeResize() { closeResize(true); }

    void closeResize(boolean animate) {
        if (resize != null) { dismiss(resize, null, 0, 1f, animate); resize = null; }
    }

    private static boolean hit(View v, float x, float y) {
        return x >= v.getLeft() && x <= v.getRight() && y >= v.getTop() && y <= v.getBottom();
    }
}

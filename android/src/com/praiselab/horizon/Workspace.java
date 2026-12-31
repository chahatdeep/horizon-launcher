package com.praiselab.horizon;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

/** Horizontally paged container: Now feed (optional) ← Home tiles → Widgets page. */
final class Workspace extends ViewGroup {
    interface Listener {
        void onPageScroll(float pagePos, float feedProgress);
        void onPageChanged(int page);
    }

    interface Overlay { boolean ready(); void start(); void scroll(float p); void end(); }

    Listener listener;
    /** The Google feed: swiping right on the first page drives it instead of paging. */
    Overlay overlay;
    private boolean overlayDrag;
    View feed;
    /** The focus page, left of the stories. */
    View focus;
    int current;
    private final OverScroller scroller;
    private VelocityTracker vt;
    private final int slop, minFling;
    private float downX, downY, lastX;
    private boolean scrolling;

    Workspace(Context c) {
        super(c);
        scroller = new OverScroller(c, new DecelerateInterpolator(2.2f));
        ViewConfiguration vc = ViewConfiguration.get(c);
        slop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity() * 4;
        setClipChildren(false);
    }

    int feedPage() { return feed == null ? -1 : focus != null ? 1 : 0; }
    int firstHomePage() { return (focus != null ? 1 : 0) + (feed != null ? 1 : 0); }
    boolean onFeed() { return feed != null && current == feedPage() && scroller.isFinished() && !scrolling; }
    boolean settled() { return scroller.isFinished() && !scrolling && !spring.running(); }

    private boolean touching;
    /** A finger is on the pages (even before it has moved far enough to page). */
    boolean touching() { return touching; }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) touching = true;
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) touching = false;
        else if (a == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == 0 && e.getPointerCount() > 1) {
            // the first finger lifted while another stays: measure from that one (it is index 0 from now on), or the
            // distance between the two fingers reads as a sideways swipe and pages
            downX = lastX = e.getX(1);
            downY = e.getY(1);
        }
        return super.dispatchTouchEvent(e);
    }

    private EditMode edit() { return getContext() instanceof Launcher ? ((Launcher) getContext()).edit : null; }
    /** While Home is edited only the Home pages can be reached. */
    private int lo() { return edit() != null ? firstHomePage() : 0; }
    private int hi() { return edit() != null ? Math.min(getChildCount() - 1, ((Launcher) getContext()).lastHomeIndex()) : getChildCount() - 1; }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        for (int i = 0; i < getChildCount(); i++)
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).layout(i * w, 0, (i + 1) * w, h);
        if (scroller.isFinished() && !scrolling && !spring.running() && getScrollX() != current * w) scrollTo(current * w, 0);
    }

    private boolean inStack;

    /** A sheet or menu opened under this finger (a long press): what the finger still does must not move the pages behind it. */
    boolean covered() {
        if (!(getContext() instanceof Launcher)) return false;
        Launcher l = (Launcher) getContext();
        return l.sheet != null || l.root.popup != null || (l.feed != null && l.feed.sheetOpen && current == feedPage());
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (spring.running()) { spring.cancel(); scrolling = true; downX = lastX = e.getX(); downY = e.getY(); startTracking(e); return true; }
                downX = lastX = e.getX();
                downY = e.getY();
                inStack = getContext() instanceof Launcher && ((Launcher) getContext()).touchInStack(e.getRawX(), e.getRawY());
                if (!scroller.isFinished()) { scroller.abortAnimation(); scrolling = true; startTracking(e); return true; }
                scrolling = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scrolling && covered()) return false;
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!scrolling && !inStack && feed == null && current == 0 && dx > slop && Math.abs(dx) > Math.abs(dy) * 1.3f
                        && overlay != null && overlay.ready() && edit() == null) {
                    overlayDrag = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    overlay.start();
                    return true;
                }
                if (!scrolling && !inStack && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    scrolling = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    startTracking(e);
                    scrollBy(Math.round(-dx), 0);
                    lastX = e.getX();
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!scrolling) break;
                return true;
        }
        return scrolling;
    }

    private void startTracking(MotionEvent e) {
        if (getContext() instanceof Launcher) ((Launcher) getContext()).fast(true);
        if (vt == null) vt = VelocityTracker.obtain();
        vt.clear();
        vt.addMovement(e);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (overlayDrag) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_MOVE) overlay.scroll((e.getX() - downX) / Math.max(1f, getWidth()));
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { overlay.end(); overlayDrag = false; }
            return true;
        }
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(e);
        int w = getWidth();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = e.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scrolling && covered()) return true;
                if (!scrolling && Math.abs(e.getX() - downX) > slop && Math.abs(e.getX() - downX) > Math.abs(e.getY() - downY)) {
                    scrolling = true;
                    lastX = e.getX();
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (scrolling) follow(e.getX());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (scrolling) {
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) follow(e.getX()); // where it lifted counts too: after a dropped frame it can be well past the last move
                    vt.computeCurrentVelocity(1000);
                    float v = vt.getXVelocity();
                    flingV = -v; // scroll position moves opposite to the finger
                    float moved = getScrollX() - current * (float) w;
                    int target = v < -minFling ? (int) Math.floor(getScrollX() / (float) w) + 1
                            : v > minFling ? (int) Math.ceil(getScrollX() / (float) w) - 1
                            : Math.abs(moved) > w * 0.25f ? current + (moved > 0 ? 1 : -1)
                            : Math.round(getScrollX() / (float) Math.max(1, w));
                    snapTo(target);
                }
                scrolling = false;
                return true;
        }
        return true;
    }

    /** The pages move with the finger. */
    private void follow(float x) {
        float d = lastX - x, nx = getScrollX() + d;
        if (nx < lo() * getWidth() || nx > hi() * getWidth()) d *= 0.35f; // rubber band at the ends
        scrollBy(Math.round(d), 0);
        lastX = x;
    }

    private final Spring spring = new Spring(320f, 0.92f, 0.5f); // pixels
    private float flingV;

    void snapTo(int page) {
        page = Math.max(lo(), Math.min(hi(), page));
        scroller.abortAnimation();
        boolean changed = page != current;
        current = page;
        final int target = page * getWidth();
        if (getContext() instanceof Launcher) ((Launcher) getContext()).fast(true);
        // the page carries on with the swipe's speed and settles like iOS, with a light tick when it lands
        spring.start(getScrollX(), target, flingV, v -> scrollTo(Math.round(v), 0), () -> {
            scrollTo(target, 0);
            if (getContext() instanceof Launcher) ((Launcher) getContext()).fast(false);
            Glass.invalidateAll(); // glass catches up once the page has settled
        });
        flingV = 0;
        if (changed) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        if (changed && listener != null) listener.onPageChanged(page);
    }

    boolean springing() { return spring.running(); }

    /** The page dots are held and slid: pages follow, a little past the ends with resistance. */
    void scrub(float pagePos) {
        spring.cancel();
        scroller.abortAnimation();
        float min = lo(), max = hi(), p = pagePos;
        if (p < min) p = min - (1f - 1f / (1f + (min - p) * 0.9f)) * 0.32f;
        else if (p > max) p = max + (1f - 1f / (1f + (p - max) * 0.9f)) * 0.32f;
        scrollTo(Math.round(p * getWidth()), 0);
    }

    /** Lets go of a scrub: settles on the page, carrying the slide's speed (pages per second). */
    void release(int page, float pagesPerSecond) {
        flingV = pagesPerSecond * getWidth() * 0.3f;
        snapTo(page);
    }

    void setCurrentImmediate(int page) {
        current = Math.max(0, Math.min(getChildCount() - 1, page));
        scroller.abortAnimation();
        spring.cancel();
        int before = getScrollX();
        scrollTo(current * getWidth(), 0);
        // the same place can be another page now (one was added or removed): the dock, dots and bars follow it all the same
        if (getScrollX() == before) report(before);
        if (listener != null) listener.onPageChanged(current);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), 0);
            postInvalidateOnAnimation();
        } else if (!scrolling && getContext() instanceof Launcher) {
            ((Launcher) getContext()).fast(false);
        }
    }

    @Override
    protected void onScrollChanged(int l, int t, int ol, int ot) {
        super.onScrollChanged(l, t, ol, ot);
        report(l);
    }

    private void report(int l) {
        if (listener == null || getWidth() == 0) return;
        float pos = l / (float) getWidth();
        listener.onPageScroll(pos, feed != null ? U.clamp(1f - Math.abs(pos - feedPage()), 0f, 1f) : 0f);
    }
}

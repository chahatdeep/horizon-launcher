package com.praiselab.horizon;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A widget stack: several widgets share one card, and a sideways swipe switches between them.
 * Dots at the bottom show which one is in front.
 */
final class StackView extends HoldFrame {
    private static final Map<Long, Integer> shown = new HashMap<>();
    final Item item;
    final List<View> cards = new ArrayList<>();
    /** The card in front. The first ones are the stack's own; what is going on right now (Live) comes after them. */
    private int cur;
    /** The card you left in front, where the stack goes back to after it changed by itself. */
    private int own;
    private final List<LiveCard> live = new ArrayList<>();
    /** When you last swiped a stack: it then stays as it is for a while. */
    private static final Map<Long, Long> touched = new HashMap<>();
    private static final long LEAVE = 15 * 60000L;
    private int incoming = -1; // the card a slide by itself brings in; -1: the neighbour
    private boolean byItself;
    private final int slop;
    private float downX, downY, offset;
    private boolean swiping;
    private VelocityTracker vt;
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG), pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pr = new RectF();
    /** The page dots only show while swiping (and briefly after), so the card stays clean. */
    private float dots;
    private final Runnable hideDots = () -> animateDots(0f);

    private android.animation.ValueAnimator dotsAnim, settleAnim;
    private int settleDir;

    private void animateDots(float to) {
        if (dotsAnim != null) dotsAnim.cancel(); // one at a time: a show and a hide used to fight over the dots
        dotsAnim = android.animation.ValueAnimator.ofFloat(dots, to);
        dotsAnim.setDuration(220);
        dotsAnim.addUpdateListener(an -> { dots = (float) an.getAnimatedValue(); invalidate(); });
        dotsAnim.start();
    }

    /**
     * A finger on the card while it is still sliding catches it where it is (the card it was sliding to becomes
     * the current one if it was already past halfway), instead of the old slide finishing under the new swipe.
     */
    private void catchSettle() {
        if (settleAnim == null || !settleAnim.isRunning()) return;
        settleAnim.removeAllListeners();
        settleAnim.cancel();
        settleAnim = null;
        int w = Math.max(1, getWidth());
        if (settleDir != 0 && Math.abs(offset) > w / 2f) {
            cur = incoming >= 0 ? incoming : wrap(cur + settleDir);
            offset += settleDir * w;
            landed();
        }
        incoming = -1;
        byItself = false;
        layoutCards();
    }

    StackView(Launcher l, Item item, List<View> kids) {
        super(l);
        this.item = item;
        slop = ViewConfiguration.get(l).getScaledTouchSlop();
        for (View k : kids) {
            k.setLongClickable(false);
            cards.add(k);
            addView(k, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        Integer s = shown.get(item.id);
        if (s == null) s = l.prefs.sp.getInt("stackShown" + item.id, 0); // remember the front card across restarts
        cur = own = s != null && s < cards.size() ? s : 0;
        pill.setColor(0x59000000);
        setWillNotDraw(false);
        Sq.clip(this, U.dp(U.R_CARD)); // cards slide within the stack, never over what is beside it
        layoutCards();
    }

    /** The widget in front (its Item). */
    static void show(long stackId, int index) { shown.put(stackId, index); }
    static void remember(Launcher l, long stackId, int index) { show(stackId, index); l.prefs.sp.edit().putInt("stackShown" + stackId, index).apply(); }

    Item current() { return cards.isEmpty() ? null : (Item) cards.get(cur).getTag(); }

    /** What is going on, if that is in front (it is no widget of yours: current() is null then). */
    LiveCard liveFront() { return !cards.isEmpty() && cards.get(cur) instanceof LiveCard ? (LiveCard) cards.get(cur) : null; }

    private int real() { return cards.size() - live.size(); }

    /** A card came to rest in front. Only your own choice is remembered. */
    private void landed() {
        if (byItself) return;
        touched.put(item.id, android.os.SystemClock.elapsedRealtime());
        if (cur >= real()) return;
        own = cur;
        shown.put(item.id, cur);
        ((Launcher) getContext()).prefs.sp.edit().putInt("stackShown" + item.id, cur).apply();
    }

    private boolean moving() { return swiping || settleAnim != null && settleAnim.isRunning(); }

    /** The cards for what is going on, after the stack's own. A new one comes to the front (see think). */
    void setLive(List<Live.Info> now, boolean animate) {
        if (cards.isEmpty() || now.isEmpty() && live.isEmpty()) return;
        if (moving()) { postDelayed(() -> { if (isAttachedToWindow()) ((Launcher) getContext()).liveChanged(true); }, 500); return; }
        View front = cards.get(cur);
        for (LiveCard c : new ArrayList<>(live)) {
            boolean there = false;
            for (Live.Info i : now) if (i.key.equals(c.info.key)) there = true;
            if (there) continue;
            live.remove(c);
            cards.remove(c);
            removeView(c);
            if (front == c) front = null;
        }
        for (Live.Info i : now) {
            LiveCard c = null;
            for (LiveCard k : live) if (k.info.key.equals(i.key)) c = k;
            if (c != null) { c.set(i); continue; }
            c = new LiveCard((Launcher) getContext(), i);
            c.setLongClickable(false);
            c.setVisibility(INVISIBLE);
            live.add(c);
            cards.add(c);
            addView(c, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            touched.remove(item.id);
        }
        cur = front != null ? cards.indexOf(front) : Math.min(own, real() - 1);
        layoutCards();
        if (front == null && animate) { View v = cards.get(cur); v.setAlpha(0f); v.animate().alpha(1f).setDuration(260).start(); }
    }

    boolean smart() { return !((Launcher) getContext()).prefs.sp.getBoolean("stackStill" + item.id, false); }

    /** True when a card in this stack changes with what you do or with the time of day. */
    boolean wantsEvents() {
        for (int k = 0; k < real(); k++) if (Launcher.showsEvents((Item) cards.get(k).getTag())) return true;
        return false;
    }

    /**
     * Brings the card that fits this moment to the front: what is going on, then the player while music plays, then the
     * next event when it is close, then the weather in the morning; otherwise the one you left there.
     */
    void think(boolean playing, boolean eventSoon, int hour, boolean animate) {
        if (cards.size() < 2 || moving()) return;
        Long t = touched.get(item.id);
        if (t != null && android.os.SystemClock.elapsedRealtime() - t < LEAVE) return;
        int want = own;
        if (smart()) {
            int media = -1, event = -1, weather = -1;
            for (int k = real() - 1; k >= 0; k--) {
                Item i = (Item) cards.get(k).getTag();
                if (i.type == Item.MEDIA) media = k;
                if (Launcher.showsEvents(i) && (event < 0 || i.type == Item.WIDGET)) event = k;
                if (i.type == Item.GLANCE && !GlanceView.isClock(i) && !GlanceView.isCity(i)) weather = k;
            }
            if (!live.isEmpty()) {
                want = cards.indexOf(live.get(0));
                for (LiveCard c : live) if (!Live.now.isEmpty() && c.info.key.equals(Live.now.get(0).key)) want = cards.indexOf(c);
            }
            else if (playing && media >= 0) want = media;
            else if (eventSoon && event >= 0) want = event;
            else if (hour >= 5 && hour < 9 && weather >= 0) want = weather;
        }
        want = Math.min(want, cards.size() - 1);
        if (want == cur) return;
        if (!animate || !isShown() || getWidth() == 0) { cur = want; offset = 0; layoutCards(); return; }
        incoming = want;
        byItself = true;
        settle(1);
    }

    int count() { return cards.size(); }

    boolean scrollable() {
        View c = cards.isEmpty() ? null : cards.get(cur);
        return c instanceof WidgetFrame && ((WidgetFrame) c).scrollable();
    }

    private int wrap(int i) { int n = cards.size(); return ((i % n) + n) % n; }

    private void layoutCards() {
        int w = Math.max(1, getWidth());
        for (int k = 0; k < cards.size(); k++) {
            View c = cards.get(k);
            float tx;
            if (k == cur) tx = offset;
            else if (cards.size() > 1 && k == (incoming >= 0 ? incoming : wrap(cur + 1)) && offset < 0) tx = offset + w;
            else if (cards.size() > 1 && k == (incoming >= 0 ? incoming : wrap(cur - 1)) && offset > 0) tx = offset - w;
            else { c.setVisibility(INVISIBLE); continue; }
            c.setVisibility(VISIBLE);
            c.setTranslationX(tx);
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layoutCards();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        boolean held = super.onInterceptTouchEvent(e);
        if (held) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                swiping = false;
                if (settleAnim != null && settleAnim.isRunning()) {
                    catchSettle();
                    startSwipe(e);
                    downX = e.getX() - offset; // carry on from where the card is
                    return true;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (cards.size() > 1 && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    startSwipe(e);
                    return true;
                }
                break;
        }
        return false;
    }

    private void startSwipe(MotionEvent e) {
        swiping = true;
        cancelHold(); // a swipe between cards is not a long-press
        removeCallbacks(hideDots);
        animateDots(1f);
        getParent().requestDisallowInterceptTouchEvent(true);
        if (vt == null) vt = VelocityTracker.obtain();
        vt.clear();
        vt.addMovement(e);
        downX = e.getX();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        super.onTouchEvent(e);
        if (!swiping) {
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && cards.size() > 1) {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f) startSwipe(e);
            }
            return true;
        }
        vt.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                offset = e.getX() - downX;
                layoutCards();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                vt.computeCurrentVelocity(1000);
                float v = vt.getXVelocity(), w = getWidth();
                int dir = 0;
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (offset < -w * 0.25f || v < -800) dir = 1;
                    else if (offset > w * 0.25f || v > 800) dir = -1;
                }
                settle(dir);
                swiping = false;
                break;
        }
        return true;
    }

    private void settle(int dir) {
        float from = offset, to = dir == 0 ? 0 : -dir * getWidth();
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(from, to);
        settleAnim = a;
        settleDir = dir;
        // the closer the card already is, the shorter the slide
        a.setDuration(byItself ? 420 : Math.max(120, Math.round(260 * Math.abs(to - from) / Math.max(1f, getWidth()))));
        a.setInterpolator(new DecelerateInterpolator(1.6f));
        a.addUpdateListener(an -> { offset = (float) an.getAnimatedValue(); layoutCards(); });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator an) {
                if (dir != 0) {
                    cur = incoming >= 0 ? incoming : wrap(cur + dir);
                    landed();
                    if (!byItself) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                }
                incoming = -1;
                byItself = false;
                offset = 0;
                layoutCards();
                removeCallbacks(hideDots);
                postDelayed(hideDots, 1200);
            }
        });
        a.start();
    }

    @Override
    protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        int n = cards.size();
        if (n < 2 || dots <= 0.01f) return;
        pill.setAlpha(Math.round(0x59 * dots));
        float r = U.dp(3), gap = U.dp(7), w = (n - 1) * gap + n * r * 2, cx = getWidth() / 2f, cy = getHeight() - U.dp(9);
        pr.set(cx - w / 2 - U.dp(6), cy - r - U.dp(4), cx + w / 2 + U.dp(6), cy + r + U.dp(4));
        c.drawRoundRect(pr, pr.height() / 2, pr.height() / 2, pill);
        float x = cx - w / 2 + r;
        for (int k = 0; k < n; k++) {
            dot.setColor(k == cur ? 0xffffffff : 0x80ffffff);
            dot.setAlpha(Math.round((k == cur ? 255 : 128) * dots));
            c.drawCircle(x, cy, r, dot);
            x += r * 2 + gap;
        }
    }
}

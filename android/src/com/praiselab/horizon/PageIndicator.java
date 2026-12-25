package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * The page dots. The current page is a bright dot that stretches toward the next page as you swipe. Hold the dots and
 * slide to run through the pages.
 */
final class PageIndicator extends View {
    /** Drives the pages while the dots are held. */
    interface Scrub { void scrub(float pos); void release(int page, float velocity); }

    private int count;
    private boolean feed;
    private float pos;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), held = new Paint(Paint.ANTI_ALIAS_FLAG);
    Scrub scrub;
    private float heldP;
    private final Spring heldSpring = new Spring(500f, 1f, 0.004f);

    PageIndicator(Context c) {
        super(c);
        held.setColor(0x9e222429);
        setContentDescription("Pages. Hold and slide to change pages");
        setFocusable(true);
    }

    void set(int count, boolean feed) { this.count = count; this.feed = feed; invalidate(); }
    void setPos(float pos) {
        if (Math.abs(pos - this.pos) > 0.002f) quiet(); // pages move: the dots come back for a moment
        this.pos = pos;
        invalidate();
    }

    // ---------- "Next, I will ...", in the dots' place while nothing moves ----------
    java.util.function.Consumer<Boolean> onNote; // true: done, false: change it
    private String note = "", shownNote = "";
    private float noteP, noteL, noteR;
    private final Spring noteSpring = new Spring(320f, 0.95f, 0.004f);
    private final android.text.TextPaint ink = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable rest = () -> fade(1f);

    void setNote(String s) {
        if (s.equals(note)) return;
        boolean had = !note.isEmpty();
        note = s;
        removeCallbacks(rest);
        if (!s.isEmpty()) { shownNote = s; if (had) noteP = 0.4f; fade(1f); } else fade(0f);
        setContentDescription(s.isEmpty() ? "Pages. Hold and slide to change pages" : "Next: " + s + ". Tap to change it, or the circle when it is done");
    }

    private void fade(float to) { noteSpring.start(noteP, note.isEmpty() ? 0f : to, 0f, v -> { noteP = v; invalidate(); }, null); }

    private void quiet() {
        if (note.isEmpty()) return;
        removeCallbacks(rest);
        if (noteP > 0f && !leavingNote) { leavingNote = true; fade(0f); }
        postDelayed(rest, 900);
        postDelayed(() -> leavingNote = false, 300);
    }
    private boolean leavingNote;

    private boolean onCapsule(float x) { return !note.isEmpty() && noteP > 0.6f && x >= noteL - U.dp(6) && x <= noteR + U.dp(6); }

    private void drawNote(Canvas c, float cy) {
        float k = U.clamp(noteP, 0f, 1f), hh = U.dp(13) * (0.8f + 0.2f * k), d = U.dp(15);
        boolean dark = (p.getColor() & 0xff) < 0x80; // dark dots: a light wallpaper
        int col = dark ? 0xff1b1d22 : 0xffffffff;
        ink.setTypeface(U.MEDIUM);
        ink.setTextSize(U.dp(12.5f));
        ink.setColor(U.alpha(col, k));
        String t = android.text.TextUtils.ellipsize(shownNote, ink, getWidth() - U.dp(110), android.text.TextUtils.TruncateAt.END).toString();
        float w = U.dp(9) + d + U.dp(7) + ink.measureText(t) + U.dp(13), x = (getWidth() - w) / 2f;
        noteL = x;
        noteR = x + w;
        ring.setStyle(Paint.Style.FILL);
        ring.setColor(dark ? 0xffffffff : 0xff222429);
        ring.setAlpha(Math.round((dark ? 170 : 150) * k));
        c.drawRoundRect(x, cy - hh, x + w, cy + hh, hh, hh, ring);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(U.dp(1.6f));
        ring.setColor(col);
        ring.setAlpha(Math.round(220 * k));
        c.drawCircle(x + U.dp(9) + d / 2f, cy, d / 2f - U.dp(1), ring);
        c.drawText(t, x + U.dp(9) + d + U.dp(7), cy - (ink.ascent() + ink.descent()) / 2f, ink);
    }
    void setColor(int c) { p.setColor(c); invalidate(); }

    private float x0() { return getWidth() / 2f - (count - 1) * U.dp(17) / 2f; }

    @Override
    protected void onDraw(Canvas c) {
        if (noteP > 0.01f) drawNote(c, getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom()) / 2f + U.dp(2));
        if (count <= 1 || noteP > 0.99f) return;
        float dots = 1f - U.clamp(noteP * 1.4f, 0f, 1f);
        float gap = U.dp(17), r = U.dp(3.6f), x0 = x0(), cy = getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom()) / 2f;
        if (heldP > 0.01f) { // held: a dark pill behind the dots shows they follow the finger
            float half = (count - 1) * gap / 2f + U.dp(14) + heldP * U.dp(6), hh = U.dp(13);
            held.setAlpha(Math.round(158 * U.clamp(heldP, 0f, 1f)));
            c.drawRoundRect(getWidth() / 2f - half, cy - hh, getWidth() / 2f + half, cy + hh, hh, hh, held);
        }
        for (int i = 0; i < count; i++) {
            float cx = x0 + i * gap;
            p.setAlpha(Math.round(255 * 0.42f * dots));
            c.drawCircle(cx, cy, r, p);
        }
        // the current page: a bright dot that stretches between two pages while they move
        float f = pos - (float) Math.floor(pos), stretch = (float) Math.sin(f * Math.PI) * gap * 0.5f;
        float cx = x0 + U.clamp(pos, 0f, count - 1) * gap, half = r + stretch;
        p.setAlpha(Math.round(255 * 0.95f * dots));
        c.drawRoundRect(cx - half, cy - r, cx + half, cy + r, r, r, p);
    }

    // ---------- hold and slide ----------
    private float downX, startPos;
    private boolean holding, swiping, onNoteDown;
    private android.view.VelocityTracker vt;
    private final Runnable hold = () -> {
        holding = true;
        quiet();
        startPos = pos;
        getParent().requestDisallowInterceptTouchEvent(true); // a drift up must not open the drawer
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        heldSpring.start(heldP, 1f, 0f, v -> { heldP = v; invalidate(); }, null);
    };

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        if (count <= 1 && note.isEmpty() || scrub == null) return false;
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                downX = e.getX();
                holding = swiping = false;
                if (vt != null) vt.recycle();
                vt = android.view.VelocityTracker.obtain();
                vt.addMovement(e);
                onNoteDown = onCapsule(downX);
                if (count > 1) postDelayed(hold, onNoteDown ? 420 : 170);
                return true;
            case android.view.MotionEvent.ACTION_MOVE:
                vt.addMovement(e);
                if (holding) scrub.scrub(U.clamp(startPos + (e.getX() - downX) / U.dp(46), -0.2f, count - 0.8f));
                else if (swiping) scrub.scrub(startPos - (e.getX() - downX) / getWidth());
                else if (count > 1 && Math.abs(e.getX() - downX) > U.dp(12)) { // an ordinary page swipe that began on the dots
                    removeCallbacks(hold);
                    swiping = true;
                    startPos = pos;
                    downX = e.getX();
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                removeCallbacks(hold);
                if (holding) {
                    vt.computeCurrentVelocity(1000);
                    scrub.release(Math.round(U.clamp(pos, 0f, count - 1)), vt.getXVelocity() / U.dp(46));
                    heldSpring.start(heldP, 0f, 0f, v -> { heldP = v; invalidate(); }, null);
                } else if (swiping) {
                    vt.computeCurrentVelocity(1000);
                    float v = -vt.getXVelocity() / getWidth(); // pages per second
                    int from = Math.round(startPos), to = Math.abs(v) > 0.6f ? from + (v > 0 ? 1 : -1) : Math.round(pos);
                    scrub.release(Math.max(0, Math.min(count - 1, to)), v / 0.3f);
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    if (onNoteDown && onNote != null && onCapsule(e.getX())) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK);
                        onNote.accept(downX < noteL + U.dp(34));
                    }
                    performClick();
                }
                holding = swiping = false;
                if (vt != null) { vt.recycle(); vt = null; }
                return true;
        }
        return false;
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override
    public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setStateDescription("Page " + (Math.round(pos) + 1) + " of " + count);
        if (Math.round(pos) < count - 1) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        if (Math.round(pos) > 0) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override
    public boolean performAccessibilityAction(int action, android.os.Bundle args) {
        if (scrub != null && (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            scrub.release(Math.round(pos) + (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1), 0f);
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }
}

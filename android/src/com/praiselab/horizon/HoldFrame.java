package com.praiselab.horizon;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/** Detects a long-press over content that handles its own touches (widgets, the at-a-glance header). */
class HoldFrame extends FrameLayout {
    private final int slop;
    private float dx, dy;
    private boolean fired;
    private final Runnable hold = () -> { fired = true; performLongClick(); };

    /** Where the finger came down, for a card whose menu depends on what was held. */
    float heldX() { return dx; }
    float heldY() { return dy; }

    /** While Home is edited a card is picked or dragged as a whole; its own buttons and swipes rest. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        EditMode edit = getContext() instanceof Launcher ? ((Launcher) getContext()).edit : null;
        if (edit == null || !edit.covers(this)) return super.dispatchTouchEvent(e);
        track(e);
        if (e.getActionMasked() == MotionEvent.ACTION_UP && !fired && Math.hypot(e.getX() - dx, e.getY() - dy) < slop) edit.toggle(this);
        return true;
    }

    HoldFrame(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setLongClickable(true);
    }

    private void track(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                fired = false;
                dx = e.getX();
                dy = e.getY();
                removeCallbacks(hold);
                postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(e.getX() - dx, e.getY() - dy) > slop) removeCallbacks(hold);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(hold);
                break;
        }
    }

    /** Stops a pending long-press: the touch now belongs to something else (a slider, a swipe through a stack). */
    protected void cancelHold() { removeCallbacks(hold); }

    /**
     * A child that takes the touch (a seek bar) stops this frame from seeing the rest of it, so the hold timer
     * would fire with the finger on the slider or already lifted: cancel it here.
     */
    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        if (disallow) cancelHold();
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        track(e);
        return fired;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        track(e);
        return true;
    }
}

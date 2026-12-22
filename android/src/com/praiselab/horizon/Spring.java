package com.praiselab.horizon;

import android.view.Choreographer;

/**
 * A critically-damped-ish spring, iOS style: it starts with the finger's velocity and settles naturally,
 * instead of a fixed-length eased animation. One small physics step per frame.
 */
final class Spring implements Choreographer.FrameCallback {
    interface Listener { void onValue(float v); }

    private final float stiffness, ratio;

    /**
     * The feel chosen in the Look sheet: CALM settles without overshoot, FLUID (the default) as each spring was
     * tuned, LIVELY a little quicker with more bounce. The phone's remove-animations setting means CALM.
     */
    static final int CALM = 0, FLUID = 1, LIVELY = 2;
    static int feel = FLUID;
    private float x, v, target;
    private long last;
    private boolean running;
    /** Settled when this close to the target (in the spring's own units) and nearly still. */
    private final float precision;
    private Listener listener;
    private Runnable end;

    /** dampingRatio 1 = no bounce; 0.8 = a hint of overshoot. */
    Spring(float stiffness, float dampingRatio) { this(stiffness, dampingRatio, 0.001f); }

    /** precision: how close counts as there, in the units animated (0.5 for pixels, 0.001 for a 0..1 progress). */
    Spring(float stiffness, float dampingRatio, float precision) {
        this.precision = precision;
        this.stiffness = stiffness;
        this.ratio = dampingRatio;
    }

    /** Animates from 'from' toward 'to', starting at 'velocity' (units per second). */
    void start(float from, float to, float velocity, Listener l, Runnable onEnd) {
        x = from; target = to; v = velocity; listener = l; end = onEnd;
        last = 0;
        if (!running) { running = true; Choreographer.getInstance().postFrameCallback(this); }
    }

    void cancel() {
        if (running) { running = false; Choreographer.getInstance().removeFrameCallback(this); }
    }

    boolean running() { return running; }

    float target() { return target; }

    @Override
    public void doFrame(long now) {
        if (!running) return;
        if (last == 0) last = now - 16_000_000L;
        float dt = Math.min(0.032f, (now - last) / 1e9f);
        last = now;
        float k = feel == CALM ? stiffness * 0.9f : feel == LIVELY ? stiffness * 1.12f : stiffness;
        float z = feel == CALM ? Math.max(1f, ratio) : feel == LIVELY ? ratio * 0.74f : ratio;
        float damping = 2f * z * (float) Math.sqrt(k), stiffness = k;
        // a few sub-steps keep stiff springs stable
        for (int i = 0; i < 4; i++) {
            float h = dt / 4f;
            float a = -stiffness * (x - target) - damping * v;
            v += a * h;
            x += v * h;
        }
        // an absolute threshold: one relative to the target never settled near 0 (Home is page 0), so the page
        // spring ran on for most of a second after it had visibly stopped and blocked swipes until then
        if (Math.abs(x - target) < precision && Math.abs(v) < precision * 20f) {
            x = target;
            running = false;
            listener.onValue(x);
            if (end != null) end.run();
            return;
        }
        listener.onValue(x);
        Choreographer.getInstance().postFrameCallback(this);
    }
}

package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** The pull-to-refresh mark: a flat disc whose arc grows with the pull, then turns while the page refreshes. */
final class PullIndicator extends View {
    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float progress;
    private boolean spinning;
    private long spinStart;

    PullIndicator(Context c) {
        super(c);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setStrokeWidth(U.dp(3));
        setColors(0xff2a2d36, 0xff8ab4f8);
    }

    void setColors(int bg, int accent) { disc.setColor(bg); arc.setColor(accent); invalidate(); }

    /** 0..1 while pulling (1 = far enough to refresh). */
    void setProgress(float p) { progress = Math.max(0f, p); invalidate(); }

    void setSpinning(boolean on) {
        if (on == spinning) return;
        spinning = on;
        spinStart = System.nanoTime();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f;
        c.drawCircle(w / 2f, h / 2f, r, disc);
        float in = U.dp(11);
        box.set(w / 2f - r + in, h / 2f - r + in, w / 2f + r - in, h / 2f + r - in);
        if (spinning) {
            float t = (System.nanoTime() - spinStart) / 1e9f;
            float sweep = 150f + 110f * (float) Math.sin(t * 4.2f); // breathes while it turns
            c.drawArc(box, (t * 400f) % 360f, sweep, false, arc);
            postInvalidateOnAnimation();
        } else {
            float p = Math.min(1f, progress);
            arc.setAlpha(Math.round(255 * (0.35f + 0.65f * p)));
            c.drawArc(box, -90f + p * 140f, Math.max(4f, p * 280f), false, arc);
            arc.setAlpha(255);
        }
    }
}

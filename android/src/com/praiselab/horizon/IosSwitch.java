package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.CompoundButton;

/** An iOS switch: a green track, a white knob that slides with a spring and widens under the finger. */
final class IosSwitch extends CompoundButton {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Spring spring = new Spring(420f, 0.86f, 0.002f);
    private final int on, off;
    private float at;

    IosSwitch(Context c, boolean dark) {
        super(c);
        on = dark ? 0xff30d158 : 0xff34c759;
        off = dark ? 0xff39393d : 0xffe9e9ea;
        setBackground(null);
        setButtonDrawable(null);
        setMinimumWidth(0);
        setMinimumHeight(0);
    }

    void set(boolean v) { setChecked(v); spring.cancel(); at = v ? 1f : 0f; invalidate(); }

    @Override public void setChecked(boolean v) {
        boolean was = isChecked();
        super.setChecked(v);
        if (spring == null || was == v) return; // called by the superclass before the fields exist
        if (isLaidOut()) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            spring.start(at, v ? 1f : 0f, 0f, x -> { at = x; invalidate(); }, null);
        } else at = v ? 1f : 0f;
    }

    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(U.dp(51), U.dp(31)); }
    @Override public void setPressed(boolean b) { super.setPressed(b); invalidate(); }
    @Override public CharSequence getAccessibilityClassName() { return "android.widget.Switch"; }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) { super.onInitializeAccessibilityNodeInfo(i); i.setClassName("android.widget.Switch"); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = h / 2f, in = U.dp(2), k = U.clamp(at, 0f, 1f);
        p.setColor(blend(off, on, k));
        c.drawRoundRect(0, 0, w, h, r, r, p);
        float d = h - 2 * in, wide = d + (isPressed() ? U.dp(5) : 0), x = in + (w - 2 * in - wide) * k;
        p.setColor(0xffffffff);
        p.setShadowLayer(U.dp(3), 0, U.dp(1.5f), 0x33000000);
        c.drawRoundRect(x, in, x + wide, in + d, d / 2, d / 2, p);
        p.clearShadowLayer();
    }

    private static int blend(int a, int b, float k) {
        int r = 0xff;
        for (int s = 16; s >= 0; s -= 8) r = r << 8 | Math.round((a >> s & 255) + ((b >> s & 255) - (a >> s & 255)) * k);
        return r;
    }
}

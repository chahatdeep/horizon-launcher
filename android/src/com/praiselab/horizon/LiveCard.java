package com.praiselab.horizon;

import android.app.Notification;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Chronometer;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One thing that is going on (see Live), as a card in a widget stack: who, what, how far, and the app's own buttons. */
final class LiveCard extends HoldFrame {
    private final Launcher l;
    Live.Info info;
    private final LinearLayout head, acts;
    private final ImageView icon;
    private final TextView app, pct, title, text;
    private final Chronometer clock;
    private final Bar bar;
    private float downX, downY;
    private long downAt;

    LiveCard(Launcher l, Live.Info i) {
        super(l);
        this.l = l;
        Sq.clip(this, U.dp(U.R_CARD));
        setBackground(NowPlayingCard.plain());
        LinearLayout col = new LinearLayout(l);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        col.setPadding(U.dp(16), U.dp(12), U.dp(16), U.dp(12));
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        head = new LinearLayout(l);
        head.setGravity(Gravity.CENTER_VERTICAL);
        icon = new ImageView(l);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(U.dp(22), U.dp(22));
        il.rightMargin = U.dp(8);
        head.addView(icon, il);
        app = line(13, 0xb8ffffff, U.MEDIUM);
        head.addView(app, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        pct = line(13, 0xffffffff, U.MEDIUM);
        head.addView(pct);
        col.addView(head);
        col.addView(new View(l), new LinearLayout.LayoutParams(1, 0, 1)); // what is left goes between who and what
        clock = new Chronometer(l);
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 34);
        clock.setTypeface(U.LIGHT);
        clock.setTextColor(0xffffffff);
        clock.setFontFeatureSettings("tnum");
        clock.setIncludeFontPadding(false);
        col.addView(clock);
        title = line(17, 0xffffffff, U.MEDIUM);
        col.addView(title);
        text = line(13, 0xb8ffffff, U.REGULAR);
        text.setPadding(0, U.dp(3), 0, 0);
        col.addView(text);
        bar = new Bar();
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(6));
        bl.topMargin = U.dp(10);
        col.addView(bar, bl);
        acts = new LinearLayout(l);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(36));
        al.topMargin = U.dp(10);
        col.addView(acts, al);
        set(i);
    }

    private TextView line(float sp, int color, android.graphics.Typeface f) {
        TextView t = U.text(l, sp, color, f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    void set(Live.Info i) {
        info = i;
        icon.setImageBitmap(l.liveIcon(i.pkg));
        app.setText(l.liveName(i.pkg));
        int p = i.percent();
        pct.setText(p >= 0 ? p + "%" : "");
        title.setText(i.title);
        text.setText(i.text);
        clock.setCountDown(i.down);
        clock.setBase(SystemClock.elapsedRealtime() - (System.currentTimeMillis() - i.when));
        if (i.clock) clock.start(); else clock.stop();
        bar.color = tone(i.color);
        bar.to(p, i.endless);
        acts.removeAllViews();
        for (Notification.Action a : i.actions) {
            TextView b = line(14, 0xffffffff, U.MEDIUM);
            b.setText(a.title);
            b.setGravity(Gravity.CENTER);
            b.setPadding(U.dp(8), 0, U.dp(8), 0);
            b.setBackground(U.round(0x2effffff, 18).flat());
            b.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); Live.send(l, a.actionIntent); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (acts.getChildCount() > 0) lp.leftMargin = U.dp(8);
            acts.addView(b, lp);
        }
        setContentDescription(l.liveName(i.pkg) + ", " + i.title + (p >= 0 ? ", " + p + " percent" : ""));
        fit(getHeight());
    }

    /** What fits decides what shows. */
    private void fit(int h) {
        if (info == null) return;
        boolean one = h > 0 && h < U.dp(124), room = h == 0 || h >= U.dp(info.clock ? 190 : 168);
        head.setVisibility(one ? GONE : VISIBLE);
        clock.setVisibility(info.clock ? VISIBLE : GONE);
        title.setVisibility(info.title.isEmpty() || one && info.clock && info.text.isEmpty() ? GONE : VISIBLE);
        text.setVisibility(info.text.isEmpty() || info.clock && (one || !room) ? GONE : VISIBLE);
        bar.setVisibility(info.max > 0 || info.endless ? VISIBLE : GONE);
        acts.setVisibility(room && !info.actions.isEmpty() ? VISIBLE : GONE);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); post(() -> fit(h)); }

    /** The app's color where it can be seen on the dark card, else blue. */
    static int tone(int c) { return c != 0 && Color.luminance(c | 0xff000000) > 0.12f ? c | 0xff000000 : 0xff0a84ff; }

    void open() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        l.openLive(info, this);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        super.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); downAt = e.getEventTime(); }
        else if (e.getActionMasked() == MotionEvent.ACTION_UP && Math.hypot(e.getX() - downX, e.getY() - downY) < U.dp(10)
                && e.getEventTime() - downAt < ViewConfiguration.getLongPressTimeout()) open();
        return true;
    }

    /** How far it is; a light band runs along when the app doesn't say. */
    private final class Bar extends View {
        int color = 0xff0a84ff;
        private float at;
        private boolean endless;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private android.animation.ValueAnimator move;
        Bar() { super(l); }

        void to(int percent, boolean endless) {
            this.endless = endless;
            float to = Math.max(0, percent) / 100f;
            if (move != null) move.cancel();
            move = null;
            if (!endless && isShown() && Math.abs(to - at) > 0.001f) {
                move = android.animation.ValueAnimator.ofFloat(at, to).setDuration(350);
                move.addUpdateListener(a -> { at = (float) a.getAnimatedValue(); invalidate(); });
                move.start();
            } else at = to;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f;
            p.setColor(0x33ffffff);
            c.drawRoundRect(0, 0, w, h, r, r, p);
            p.setColor(color);
            if (endless) {
                float t = (SystemClock.uptimeMillis() % 1600) / 1600f, x = -w * 0.35f + t * w * 1.35f;
                c.drawRoundRect(Math.max(0, x), 0, Math.min(w, x + w * 0.35f), h, r, r, p);
                if (isShown() && l.isResumedNow()) postInvalidateDelayed(32);
            } else if (at > 0) c.drawRoundRect(0, 0, Math.max(h, w * at), h, r, r, p);
        }
    }
}

/** The same in the smallest form, beside the page dots, where no live card is in sight: a ring around the app's icon and one number. */
final class LiveChip extends LinearLayout {
    private final Launcher l;
    private final Ring ring;
    private final TextView say;
    private final Chronometer clock;
    private Live.Info info;

    LiveChip(Launcher l) {
        super(l);
        this.l = l;
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(U.dp(3), 0, U.dp(3), 0);
        setBackground(U.round(0xd91c1c1e, 15).flat());
        ring = new Ring();
        addView(ring, new LayoutParams(U.dp(24), U.dp(24)));
        say = U.text(l, 13, 0xffffffff, U.MEDIUM);
        clock = new Chronometer(l);
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        clock.setTypeface(U.MEDIUM);
        clock.setTextColor(0xffffffff);
        clock.setFontFeatureSettings("tnum");
        clock.setIncludeFontPadding(false);
        for (TextView t : new TextView[]{say, clock}) { t.setPadding(U.dp(6), 0, U.dp(8), 0); addView(t); }
        setOnClickListener(v -> { if (info != null) l.openLive(info, this); });
        setVisibility(GONE);
    }

    /** small: only the ring, because your own line is beside it. */
    void show(Live.Info i, boolean small) {
        info = i;
        if (i == null) { clock.stop(); setVisibility(GONE); return; }
        ring.icon = l.liveIcon(i.pkg);
        ring.percent = i.percent();
        ring.color = LiveCard.tone(i.color);
        ring.invalidate();
        clock.setCountDown(i.down);
        clock.setBase(SystemClock.elapsedRealtime() - (System.currentTimeMillis() - i.when));
        if (i.clock) clock.start(); else clock.stop();
        clock.setVisibility(i.clock && !small ? VISIBLE : GONE);
        say.setText(i.percent() >= 0 ? i.percent() + "%" : "");
        say.setVisibility(!i.clock && i.percent() >= 0 && !small ? VISIBLE : GONE);
        setContentDescription(l.liveName(i.pkg) + ", " + i.title);
        if (getVisibility() != VISIBLE) { setAlpha(0f); setVisibility(VISIBLE); animate().alpha(1f).setDuration(220).start(); }
    }

    private final class Ring extends View {
        Bitmap icon;
        int percent = -1, color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.RectF b = new android.graphics.RectF();
        Ring() { super(l); }
        @Override protected void onDraw(Canvas c) {
            float in = U.dp(percent >= 0 ? 4 : 2), h = U.dp(1.2f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xffffffff);
            b.set(in, in, getWidth() - in, getHeight() - in);
            if (icon != null) c.drawBitmap(icon, null, b, p);
            if (percent < 0) return;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(h * 2);
            p.setStrokeCap(Paint.Cap.ROUND);
            b.set(h, h, getWidth() - h, getHeight() - h);
            p.setColor(0x40ffffff);
            c.drawOval(b, p);
            p.setColor(color);
            c.drawArc(b, -90, 3.6f * percent, false, p);
        }
    }
}

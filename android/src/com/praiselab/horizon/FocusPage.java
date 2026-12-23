package com.praiselab.horizon;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** The page left of the stories: focus modes as glass capsules, the one that is on filled white. */
final class FocusPage extends FrameLayout {
    private final Launcher l;
    private final LinearLayout col;
    private final Pill[] pills = new Pill[Focus.IDS.length];
    private final ImageView mark;
    private final TextView title, state, date, alarm;
    private final int ink, ink2;

    FocusPage(Launcher a) {
        super(a);
        l = a;
        ink = l.darkText ? 0xff16171a : 0xffffffff;
        ink2 = U.alpha(ink, 0.78f);
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int w = Math.min(U.dp(330), Math.round(getResources().getDisplayMetrics().widthPixels * 0.8f));
        addView(col, new LayoutParams(w, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        mark = new ImageView(a);
        mark.setBackground(U.round(ink, 20));
        mark.setPadding(U.dp(9), U.dp(9), U.dp(9), U.dp(9));
        head.addView(mark, new LinearLayout.LayoutParams(U.dp(40), U.dp(40)));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        title = shaded(U.text(a, 21, ink, U.MEDIUM));
        title.setText("Focus");
        state = shaded(U.text(a, 13, ink2, U.REGULAR));
        state.setPadding(0, U.dp(3), 0, 0);
        state.setSingleLine(true);
        state.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title);
        words.addView(state);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        wl.leftMargin = U.dp(12);
        head.addView(words, wl);
        ImageView set = new ImageView(a);
        set.setImageDrawable(new Glyph(Glyph.SETTINGS, ink));
        set.setPadding(U.dp(11), U.dp(11), U.dp(11), U.dp(11));
        set.setContentDescription("Who can reach you: the phone's Do Not Disturb settings");
        set.setOnClickListener(v -> l.startSafely(new Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)));
        head.addView(set, new LinearLayout.LayoutParams(U.dp(46), U.dp(46)));
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hl.leftMargin = U.dp(12);
        hl.bottomMargin = U.dp(20);
        col.addView(head, hl);

        for (int i = 0; i < pills.length; i++) {
            pills[i] = new Pill(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, U.dp(64));
            lp.bottomMargin = U.dp(11);
            col.addView(pills[i], lp);
        }

        date = shaded(U.text(a, 16, ink, U.MEDIUM));
        date.setGravity(Gravity.CENTER);
        date.setPadding(0, U.dp(20), 0, 0);
        alarm = shaded(U.text(a, 13, ink2, U.REGULAR));
        alarm.setGravity(Gravity.CENTER);
        alarm.setPadding(0, U.dp(5), 0, 0);
        col.addView(date, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(alarm, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        update(false);
    }

    private TextView shaded(TextView t) {
        if (!l.darkText) t.setShadowLayer(U.dp(4), 0, U.dp(1), 0x73000000);
        return t;
    }

    void setInsets(int top, int bottomPanel) { setPadding(0, top, 0, bottomPanel); }

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String was = Focus.on(l);
            Focus.check(l);
            if (!was.equals(Focus.on(l))) l.focusChanged(); else update(true);
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        IntentFilter f = new IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        l.registerReceiver(changes, f);
        update(false);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        try { l.unregisterReceiver(changes); } catch (Exception ignored) { }
    }

    private String time(long t) { return DateFormat.getTimeFormat(l).format(new Date(t)); }

    void update(boolean animate) {
        String on = Focus.on(l);
        int k = Focus.index(on);
        for (Pill p : pills) p.show(p.i == k, animate);
        mark.setImageDrawable(new Glyph(k < 0 ? Glyph.MOON : Focus.GLYPHS[k], l.darkText ? 0xffffffff : 0xff16171a));
        long end = Focus.until(l);
        state.setText(k < 0 ? "Tap a mode to start it" : Focus.NAMES[k] + (end > 0 ? " until " + time(end) : " since " + time(Focus.since(l))));
        date.setText(DateFormat.format(DateFormat.getBestDateTimePattern(getResources().getConfiguration().getLocales().get(0), "EEEEMMMMd"), new Date()));
        AlarmManager.AlarmClockInfo next = l.getSystemService(AlarmManager.class).getNextAlarmClock();
        boolean soon = next != null && next.getTriggerTime() - System.currentTimeMillis() < 24 * 3600000L;
        alarm.setText(soon ? "Alarm at " + time(next.getTriggerTime()) : "");
        alarm.setVisibility(soon ? VISIBLE : GONE);
    }

    private void toggle(int i) {
        String id = Focus.IDS[i];
        if (id.equals(Focus.on(l))) {
            boolean ours = !"off".equals(Focus.level(l, id));
            Focus.stop(l);
            // Android lets an app end only the Do Not Disturb it started; one you or a schedule turned on stays on
            if (ours) postDelayed(() -> {
                if (Focus.on(l).isEmpty() && Focus.silent(l)) U.toast(l, "Do Not Disturb is also on outside Horizon");
            }, 700);
        } else if (Focus.needsAccess(l, id)) {
            Focus.set(l, "wants", id); // starts by itself when you come back with the access given
            U.toast(l, "Turn on Horizon in this list, then come back");
            l.startSafely(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            return;
        } else begin(id);
        l.focusChanged();
    }

    private void begin(String id) {
        Focus.start(l, id);
        Apps.App a = l.apps.get(Focus.app(l, id));
        if (a != null) postDelayed(() -> l.launchApp(a, pills[Focus.index(id)]), 350); // after the capsule has filled
    }

    /** Back from another screen: the mode you tapped starts if Do Not Disturb access was given. */
    void resumed() {
        String id = Focus.sp(l).getString("wants", "");
        if (!id.isEmpty()) {
            Focus.sp(l).edit().remove("wants").apply();
            if (!Focus.needsAccess(l, id)) begin(id);
        }
        Focus.check(l);
        l.focusChanged();
    }

    // ---------- a mode's options ----------

    private void options(int i) {
        String id = Focus.IDS[i];
        Apps.App a = l.apps.get(Focus.app(l, id));
        menu(i, new Object[][]{
                {Glyph.TIMER, name(Focus.LENGTHS, Focus.LENGTH_NAMES, Focus.length(l, id)), (Runnable) () -> pick(i, "len_", Focus.LENGTHS, Focus.LENGTH_NAMES, Focus.length(l, id))},
                {Glyph.BELL, name(Focus.LEVELS, Focus.LEVEL_NAMES, Focus.level(l, id)), (Runnable) () -> pick(i, "level_", Focus.LEVELS, Focus.LEVEL_NAMES, Focus.level(l, id))},
                {Glyph.APPS, a == null ? "Open an app when it starts" : "Opens " + a.label, (Runnable) () -> pickApp(i)},
                {Glyph.HIDE, "Hide badges on Home", (Runnable) () -> set(i, "hide_", !Focus.hides(l, id)), Focus.hides(l, id)}});
    }

    private static String name(String[] keys, String[] names, String k) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(k)) return names[i];
        return names[0];
    }

    private void pick(int i, String key, String[] keys, String[] names, String now) {
        Object[][] rows = new Object[keys.length][];
        for (int k = 0; k < keys.length; k++) {
            final String v = keys[k];
            rows[k] = new Object[]{key.startsWith("len") ? Glyph.TIMER : Glyph.BELL, names[k], (Runnable) () -> set(i, key, v), v.equals(now)};
        }
        menu(i, rows);
    }

    /** A change to the mode that is on takes effect at once. */
    private void set(int i, String key, Object v) {
        Focus.set(l, key + Focus.IDS[i], v);
        if (Focus.IDS[i].equals(Focus.on(l))) Focus.changed(l, key);
        l.focusChanged();
    }

    private void pickApp(int i) {
        String id = Focus.IDS[i], now = Focus.app(l, id);
        List<String> names = new ArrayList<>(), keys = new ArrayList<>();
        names.add("None");
        keys.add("");
        int sel = 0;
        for (Apps.App a : l.apps.all) {
            if (a.key.equals(now)) sel = names.size();
            names.add(a.label);
            keys.add(a.key);
        }
        new android.app.AlertDialog.Builder(l, l.pal.dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("Open with " + Focus.NAMES[i])
                .setSingleChoiceItems(names.toArray(new String[0]), sel, (d, k) -> { Focus.set(l, "app_" + id, keys.get(k)); d.dismiss(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void menu(int i, Object[][] rows) { l.root.showPopup(new Popup(l, rows), U.rectIn(pills[i], l.root)); }

    /** One mode: glass when it is off; a white capsule grows over it when it is on. */
    private final class Pill extends FrameLayout {
        final int i;
        private final View fill;
        private final ImageView icon, more;
        private final TextView name, line;
        private final Spring spring = new Spring(380f, 0.82f, 0.002f);
        private float p;
        private boolean on;

        Pill(int i) {
            super(l);
            this.i = i;
            setBackground(Glass.look ? U.round(U.glassColor(l.pal, l.darkText), 32).floatingUnder(U.cardInk(l.pal, l.darkText), 7f) : U.round(U.glassColor(l.pal, l.darkText), 32));
            U.softShadow(this);
            fill = new View(l);
            fill.setBackground(U.round(0xf7ffffff, 32));
            fill.setAlpha(0f);
            addView(fill, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            icon = new ImageView(l);
            LayoutParams il = new LayoutParams(U.dp(25), U.dp(25), Gravity.START | Gravity.CENTER_VERTICAL);
            il.leftMargin = U.dp(22);
            addView(icon, il);
            LinearLayout words = new LinearLayout(l);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setGravity(Gravity.CENTER);
            name = U.text(l, 16, 0, U.MEDIUM);
            line = U.text(l, 12.5f, 0, U.REGULAR);
            for (TextView t : new TextView[]{name, line}) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); t.setGravity(Gravity.CENTER); }
            line.setPadding(0, U.dp(4), 0, 0);
            name.setText(Focus.NAMES[i]);
            line.setText(Focus.LINES[i]);
            words.addView(name);
            words.addView(line);
            LayoutParams wl = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            wl.leftMargin = wl.rightMargin = U.dp(56);
            addView(words, wl);
            more = new ImageView(l);
            more.setPadding(U.dp(16), U.dp(20), U.dp(16), U.dp(20));
            more.setContentDescription(Focus.NAMES[i] + " options");
            more.setOnClickListener(v -> options(i));
            addView(more, new LayoutParams(U.dp(56), LayoutParams.MATCH_PARENT, Gravity.END));
            setOnClickListener(v -> { performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); toggle(i); });
            setOnLongClickListener(v -> { options(i); return true; });
            apply(0f);
        }

        void show(boolean now, boolean animate) {
            setContentDescription(Focus.NAMES[i] + (now ? ", on. Tap to turn off" : ", off. Tap to turn on"));
            if (now == on) return;
            on = now;
            if (animate && isAttachedToWindow()) spring.start(p, now ? 1f : 0f, 0f, this::apply, null);
            else { spring.cancel(); apply(now ? 1f : 0f); }
        }

        private void apply(float v) {
            p = v;
            float k = U.clamp(v, 0f, 1f);
            fill.setAlpha(k);
            fill.setScaleX(0.86f + 0.14f * v);
            int c = k > 0.5f ? 0xff16171a : U.cardInk(l.pal, l.darkText);
            if (icon.getDrawable() == null || name.getCurrentTextColor() != c) {
                name.setTextColor(c);
                line.setTextColor(U.alpha(c, 0.74f));
                icon.setImageDrawable(new Glyph(Focus.GLYPHS[i], c));
                more.setImageDrawable(new Glyph(Glyph.MORE, c));
            }
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) animate().scaleX(0.965f).scaleY(0.965f).setDuration(110).start();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
            return super.dispatchTouchEvent(e);
        }
    }
}

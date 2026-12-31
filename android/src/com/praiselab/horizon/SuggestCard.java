package com.praiselab.horizon;

import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A card of apps you are likely to want now, in Home's own columns. Apps already on this page or in the dock are left out. */
final class SuggestCard extends HoldFrame {
    private static final long STAY = 20 * 60000L; // the apps don't change places every time you look
    private final Launcher l;
    private final Item item;
    private final List<IconView> icons = new ArrayList<>();
    private final TextView empty;
    private List<String> shown;
    private long at = -STAY;
    private boolean asking;

    SuggestCard(Launcher l, Item item) {
        super(l);
        this.l = l;
        this.item = item;
        Sq.clip(this, U.dp(U.R_CARD));
        setBackground(U.card(l.pal, l.darkText));
        setContentDescription("Suggested apps");
        empty = U.text(l, 14, U.cardInk2(l.pal, l.darkText), U.REGULAR);
        empty.setText("Apps you use will show up here");
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(GONE);
        addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); post(() -> update(true)); }

    /** now: also when it was filled a moment ago. */
    void update(boolean now) {
        if (getWidth() == 0 || asking || !now && SystemClock.elapsedRealtime() - at < STAY) return;
        asking = true;
        new Thread(() -> {
            Map<String, Double> m = Habits.scores(l.getApplicationContext());
            post(() -> { asking = false; at = SystemClock.elapsedRealtime(); fill(m); });
        }, "habits").start();
    }

    private void fill(Map<String, Double> m) {
        if (!isAttachedToWindow() || getWidth() == 0) return;
        Set<String> skip = l.prefs.hidden();
        skip.addAll(l.prefs.sp.getStringSet("suggestOff", new HashSet<>()));
        for (Item i : l.store.items)
            if (i.type == Item.APP && (i.container == Item.HOTSEAT || i.container == Item.DESKTOP && i.screen == item.screen)) skip.add(i.key());
        int n = item.spanX * item.spanY;
        List<Apps.App> out = new ArrayList<>();
        Set<String> have = new HashSet<>();
        for (String p : Habits.ranked(m)) if (out.size() < n && !Usage.isLauncher(l, p)) take(l.apps.first(p), skip, have, out);
        for (Apps.App a : Usage.recent(l, l.apps, l.prefs.hidden(), 10)) if (out.size() < n) take(a, skip, have, out);
        for (String k : Usage.top(l, 30)) if (out.size() < n) take(l.apps.get(k), skip, have, out);
        List<String> keys = new ArrayList<>();
        for (Apps.App a : out) keys.add(a.key);
        keys.add(getWidth() + "x" + getHeight() + "/" + item.spanX);
        if (keys.equals(shown)) return;
        shown = keys;
        for (View v : icons) removeView(v);
        icons.clear();
        empty.setVisibility(out.isEmpty() ? VISIBLE : GONE);
        float w = getWidth() / (float) item.spanX, h = (getHeight() - U.dp(12)) / (float) item.spanY;
        int px = Math.round(Math.min(l.dockPx, TileView.iconSide(w, h - U.dp(6), true)));
        for (int k = 0; k < out.size(); k++) {
            Apps.App a = out.get(k);
            IconView v = new IconView(l, px);
            v.setLabelColor(U.cardInk(l.pal, l.darkText), false);
            v.bind(Item.app(a), l.apps.icon(a), a.label);
            v.setLongClickable(false); // holding is the card's
            v.setOnClickListener(x -> l.launchApp(a, x));
            LayoutParams lp = new LayoutParams(Math.round(w), Math.round(h));
            lp.leftMargin = Math.round(w * (k % item.spanX));
            lp.topMargin = U.dp(6) + Math.round(h * (k / item.spanX));
            v.setAlpha(0f);
            v.animate().alpha(1f).setDuration(220).start();
            addView(v, lp);
            icons.add(v);
        }
    }

    private void take(Apps.App a, Set<String> skip, Set<String> have, List<Apps.App> out) {
        if (a != null && !skip.contains(a.key) && !Focus.gone(a) && have.add(a.key)) out.add(a);
    }

    /** The app that was held, or null. */
    Item held() {
        for (IconView v : icons) if (heldX() >= v.getLeft() && heldX() < v.getRight() && heldY() >= v.getTop() && heldY() < v.getBottom()) return v.item;
        return null;
    }
}

package com.praiselab.horizon;

import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** Earlier states of the Home layout: undo and redo while Home is edited, and one step back after something is removed. */
final class History {
    /** Settings that go with a card when it is removed, so they come back with it. */
    private static final String[] KEYS = {"wx2", "wx2Last", "glance"};
    private static final int MOST = 40;

    static final class Snap {
        String items;
        final Map<String, Object> prefs = new HashMap<>();
    }

    private final Launcher l;
    private final ArrayDeque<Snap> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private Snap last, first;
    private long pushedAt;
    private boolean busy;
    Runnable changed;

    History(Launcher l) { this.l = l; }

    Snap take() {
        Snap s = new Snap();
        s.items = l.store.text();
        Map<String, ?> all = l.prefs.sp.getAll();
        for (String k : KEYS) s.prefs.put(k, all.get(k));
        return s;
    }

    /** Puts a layout back and draws it. */
    void put(Snap s) {
        busy = true;
        try {
            if (!l.store.set(s.items)) return;
            SharedPreferences.Editor e = l.prefs.sp.edit();
            for (String k : KEYS) {
                Object v = s.prefs.get(k);
                if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
                else if (v instanceof String) e.putString(k, (String) v);
                else e.remove(k);
            }
            e.apply();
            l.store.save();
            l.bind();
        } finally { busy = false; }
    }

    // ---------- while Home is edited ----------

    void begin() { undo.clear(); redo.clear(); first = last = take(); pushedAt = 0; }

    void end() { undo.clear(); redo.clear(); first = last = null; changed = null; }

    boolean recording() { return last != null; }
    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    /** The layout as it was when editing began, or null when it is the same now. */
    Snap start() { return first != null && !first.items.equals(l.store.text()) ? first : null; }

    /** The layout was saved. One move can save more than once (an emptied page goes a moment later): that is one step. */
    void saved() {
        if (last == null || busy) return;
        Snap now = take();
        if (now.items.equals(last.items)) return;
        long t = SystemClock.uptimeMillis();
        if (undo.isEmpty() || t - pushedAt > 700) {
            undo.push(last);
            if (undo.size() > MOST) undo.removeLast();
            pushedAt = t;
        }
        redo.clear();
        last = now;
        if (changed != null) changed.run();
    }

    void back() { step(undo, redo); }
    void forth() { step(redo, undo); }

    private void step(ArrayDeque<Snap> from, ArrayDeque<Snap> to) {
        if (from.isEmpty() || last == null) return;
        to.push(last);
        Snap s = from.pop();
        put(s);
        last = take();
        pushedAt = 0;
        if (changed != null) changed.run();
    }
}

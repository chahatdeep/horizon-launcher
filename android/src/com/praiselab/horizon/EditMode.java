package com.praiselab.horizon;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Editing Home: tap apps and widgets to pick several, also on different pages, then drag them together, put them in a
 * folder, move them to the page you are on or take them away. Every step can be undone. Its bar takes the search
 * bar's place, so nothing on Home moves.
 */
final class EditMode {
    private static final int BLUE = 0xff0a84ff;
    private final Launcher l;
    private final LinkedHashSet<Long> picked = new LinkedHashSet<>();
    final LinearLayout bar;
    private final ImageView undo, redo;
    private final TextView say, folder, here, remove, add;
    private final List<View> shaking = new ArrayList<>();
    private ValueAnimator shake;
    private List<Item> carried = new ArrayList<>();

    EditMode(Launcher l, Item first, boolean slim) {
        this.l = l;
        int h = U.dp(slim ? 32 : 40);
        bar = new LinearLayout(l);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(U.dp(6), 0, U.dp(6), 0);
        undo = arrow(false, "Undo", h, () -> l.history.back());
        redo = arrow(true, "Redo", h, () -> l.history.forth());
        LinearLayout mid = new LinearLayout(l);
        mid.setGravity(Gravity.CENTER);
        bar.addView(mid, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        say = U.text(l, 14, l.pal.fg2, U.REGULAR);
        say.setSingleLine(true);
        say.setEllipsize(android.text.TextUtils.TruncateAt.END);
        say.setPadding(0, 0, U.dp(8), 0);
        mid.addView(say);
        add = chip(mid, h, l.pal.fg, () -> l.openWidgets(null, Item.DESKTOP));
        add.setText("Add widget");
        folder = chip(mid, h, l.pal.fg, () -> l.folderOf(items()));
        here = chip(mid, h, l.pal.fg, () -> l.bringHere(items()));
        remove = chip(mid, h, l.pal.danger, () -> l.removeAll(items()));
        folder.setText("Folder");
        here.setText("Move here");
        TextView done = U.text(l, 15, 0xffffffff, U.MEDIUM);
        done.setText("Done");
        done.setGravity(Gravity.CENTER);
        done.setPadding(U.dp(16), 0, U.dp(16), 0);
        done.setBackground(U.round(BLUE, h / U.density / 2f).flat());
        done.setOnClickListener(v -> l.finishEdit(true));
        bar.addView(done, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, h));
        if (first != null) picked.add(first.id);
    }

    private ImageView arrow(boolean forth, String name, int h, Runnable r) {
        ImageView v = new ImageView(l);
        v.setImageDrawable(new Arrow(forth, l.pal.fg));
        int in = Math.round(h * 0.25f);
        v.setPadding(in, in, in, in);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(U.alpha(l.pal.fg, 0.14f));
        v.setBackground(d);
        v.setContentDescription(name);
        v.setOnClickListener(x -> { x.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); r.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(h, h);
        lp.rightMargin = U.dp(6);
        bar.addView(v, lp);
        return v;
    }

    private TextView chip(LinearLayout into, int h, int color, Runnable r) {
        TextView t = U.text(l, 14, color, U.MEDIUM);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(U.dp(12), 0, U.dp(12), 0);
        t.setBackground(U.round(U.alpha(l.pal.fg, 0.14f), h / U.density / 2f).flat());
        t.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); r.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, h);
        lp.setMargins(U.dp(3), 0, U.dp(3), 0);
        into.addView(t, lp);
        return t;
    }

    // ---------- picking ----------

    private static boolean onHome(Item i) { return i != null && (i.container == Item.DESKTOP || i.container == Item.HOTSEAT); }

    /** This card is on Home and only picked or moved now: its own buttons rest. */
    boolean covers(View v) { return v.getParent() instanceof CellLayout && v.getTag() instanceof Item && onHome((Item) v.getTag()); }

    void toggle(View v) {
        Item i = (Item) v.getTag();
        if (!onHome(i)) return;
        if (!picked.remove(i.id)) picked.add(i.id);
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        dress();
    }

    /** A tap beside everything: first it lets go of what is picked, then it ends editing. */
    void emptyTap() { if (picked.isEmpty()) l.finishEdit(true); else clear(); }

    void clear() { picked.clear(); dress(); }

    /** What is picked, in reading order. */
    List<Item> items() {
        List<Item> out = new ArrayList<>();
        for (long id : picked) { Item i = l.store.byId(id); if (onHome(i)) out.add(i); }
        out.sort((a, b) -> a.container != b.container ? Long.compare(b.container, a.container) : a.screen != b.screen ? Integer.compare(a.screen, b.screen)
                : a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x));
        return out;
    }

    /** What moves along when this one is dragged: the other picked ones, if it is picked too. */
    List<Item> with(Item lead) {
        if (!picked.contains(lead.id)) return new ArrayList<>();
        List<Item> out = items();
        out.removeIf(i -> i.id == lead.id);
        return out;
    }

    void carry(Item lead) {
        carried = with(lead);
        for (Item i : carried) { View v = l.views.get(i.id); if (v != null) v.animate().alpha(0.35f).setDuration(160).start(); }
    }

    void putDown() {
        for (Item i : carried) { View v = l.views.get(i.id); if (v != null) { v.animate().cancel(); v.setAlpha(1f); } }
        carried = new ArrayList<>();
    }

    // ---------- how it looks ----------

    /** Marks everything on Home (also what was just made) and brings the bar up to date. */
    void dress() {
        picked.removeIf(id -> !onHome(l.store.byId(id)));
        shaking.clear();
        for (View v : l.views.values()) {
            Item i = (Item) v.getTag();
            if (!onHome(i)) continue;
            boolean on = picked.contains(i.id);
            if (v.getForeground() instanceof Mark) ((Mark) v.getForeground()).set(on); else v.setForeground(new Mark(v, on));
            v.setStateDescription(on ? "Selected" : "Not selected");
            if (v instanceof IconView || v instanceof TileView && ((TileView) v).small()) shaking.add(v);
        }
        int n = picked.size(), apps = 0, folders = 0;
        boolean away = false;
        CellLayout cur = l.curHome();
        for (Item i : items()) {
            if (i.type == Item.APP || i.type == Item.SHORTCUT) apps++; else if (i.type == Item.FOLDER) folders++;
            if (cur != null && !(i.container == Item.DESKTOP && i.screen == cur.screen)) away = true;
        }
        say.setText("Tap to select");
        add.setVisibility(n <= 1 && !away ? View.VISIBLE : View.GONE);
        say.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        folder.setVisibility(apps >= 2 && folders == 0 || apps >= 1 && folders == 1 ? View.VISIBLE : View.GONE);
        here.setVisibility(n > 0 && away ? View.VISIBLE : View.GONE);
        remove.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        remove.setText(n > 1 ? "Remove " + n : "Remove");
        enable(undo, l.history.canUndo());
        enable(redo, l.history.canRedo());
    }

    private static void enable(View v, boolean on) { v.setEnabled(on); v.setAlpha(on ? 1f : 0.35f); }

    /** Icons sway a little, as on an iPhone. Glass cards stay still: they would be drawn again on every frame. */
    void sway(boolean on) {
        if (shake != null) shake.cancel();
        shake = null;
        if (!on) return;
        shake = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
        shake.setDuration(300);
        shake.setRepeatCount(ValueAnimator.INFINITE);
        shake.setInterpolator(null);
        shake.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int k = 0; k < shaking.size(); k++) {
                View v = shaking.get(k);
                if (v.isShown()) v.setRotation(1.1f * (float) Math.sin(t + k * 1.9f));
            }
        });
        shake.start();
    }

    void undress() {
        sway(false);
        putDown();
        for (View v : l.views.values()) {
            if (!(v.getForeground() instanceof Mark)) continue;
            v.setForeground(null);
            v.setStateDescription(null);
            if (v.getRotation() != 0) v.animate().rotation(0f).setDuration(160).start();
        }
    }

    /** The round tick at an icon's top left corner or a card's top right one. */
    private static final class Mark extends Drawable {
        private final View v;
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        Mark(View v, boolean on) { this.v = v; this.on = on; }

        void set(boolean on) { if (this.on != on) { this.on = on; invalidateSelf(); } }

        @Override public void draw(Canvas c) {
            float r = U.dp(10.5f), x, y;
            RectF b = v instanceof IconView ? ((IconView) v).box() : v instanceof TileView && ((TileView) v).small() ? ((TileView) v).box() : null;
            if (b != null) { x = b.left + U.dp(6); y = b.top + U.dp(6); }
            else { x = v.getWidth() - U.dp(18); y = U.dp(18); } // a card: away from its title
            x = Math.max(x, r + U.dp(1));
            y = Math.max(y, r + U.dp(1));
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? BLUE : 0x73000000);
            c.drawCircle(x, y, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(0xffffffff);
            p.setStrokeWidth(U.dp(1.6f));
            c.drawCircle(x, y, r - U.dp(0.8f), p);
            if (!on) return;
            p.setStrokeWidth(U.dp(2));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            tick.reset();
            tick.moveTo(x - r * 0.42f, y + r * 0.02f);
            tick.lineTo(x - r * 0.1f, y + r * 0.34f);
            tick.lineTo(x + r * 0.44f, y - r * 0.32f);
            c.drawPath(tick, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** How many are being dragged, on the one under the finger. */
    static final class Count extends Drawable {
        private final String n;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Count(int n) { this.n = String.valueOf(n); }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float r = U.dp(12), x = b.right - r, y = b.top + r;
            p.setColor(BLUE);
            c.drawCircle(x, y, r, p);
            p.setColor(0xffffffff);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(U.MEDIUM);
            p.setTextSize(U.dp(13));
            c.drawText(n, x, y - (p.ascent() + p.descent()) / 2f, p);
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A curved arrow: back (undo) or forth (redo). */
    static final class Arrow extends Drawable {
        private final boolean forth;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        Arrow(boolean forth, int color) {
            this.forth = forth;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            path.moveTo(8.2f, 4);
            path.lineTo(3.6f, 8.6f);
            path.lineTo(8.2f, 13.2f);
            path.moveTo(4, 8.6f);
            path.lineTo(14.6f, 8.6f);
            path.arcTo(new RectF(8.9f, 8.6f, 20.3f, 20), -90, 180);
            path.lineTo(10, 20);
        }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            c.save();
            c.translate(b.left, b.top);
            c.scale(b.width() / 24f, b.height() / 24f);
            if (forth) c.scale(-1, 1, 12, 12);
            p.setStrokeWidth(2.3f);
            c.drawPath(path, p);
            c.restore();
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

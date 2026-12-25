package com.praiselab.horizon;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;

import java.util.List;

/** An open folder: editable name above a grid of its apps. Tap outside to close. */
final class FolderPopup extends FrameLayout implements FolderView {
    final Item folder;
    private final Launcher l;
    private final EditText title;
    private final List<Item> kids;
    private LinearLayout card;
    private GridView grid;
    private BaseAdapter adapter;
    private long hidden = -1;

    FolderPopup(Launcher l, Item folder, android.graphics.Rect anchor) {
        super(l);
        this.l = l;
        this.folder = folder;
        this.kids = new java.util.ArrayList<>(l.store.children(folder.id));
        U.Pal p = l.pal;
        setBackgroundColor(0x59000000);
        setClickable(true);
        setOnClickListener(v -> l.closeFolder());

        int n = Math.max(1, kids.size());
        int cols = n <= 9 ? 3 : 4;
        int rows = (int) Math.ceil(n / (double) cols);
        int screenW = l.getResources().getDisplayMetrics().widthPixels;
        int cardW = screenW - U.dp(24) * 2;
        int icon = Math.round(l.iconPx * 1.12f);
        int cellW = (cardW - U.dp(16) * 2) / cols, cellH = icon + U.dp(40);

        card = new LinearLayout(l);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(U.round(p.surface, U.R_SHEET).floating(p.fg));
        card.setPadding(U.dp(16), U.dp(14), U.dp(16), U.dp(14));
        card.setElevation(U.dp(10));
        card.setClickable(true);

        title = new EditText(l);
        title.setText(folder.title);
        title.setTextSize(22);
        title.setTypeface(U.MEDIUM);
        title.setTextColor(p.fg);
        title.setHint("Folder name");
        title.setHintTextColor(p.fg3);
        title.setGravity(Gravity.CENTER);
        title.setSingleLine(true);
        title.setBackground(null);
        title.setImeOptions(EditorInfo.IME_ACTION_DONE);
        title.setOnEditorActionListener((v, id, e) -> {
            InputMethodManager imm = l.getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            v.clearFocus();
            saveTitle();
            return true;
        });
        card.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        grid = new GridView(l);
        grid.setNumColumns(cols);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(adapter = new BaseAdapter() {
            @Override public int getCount() { return kids.size(); }
            @Override public Object getItem(int i) { return kids.get(i); }
            @Override public long getItemId(int i) { return kids.get(i).id; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                IconView v = new IconView(l, icon);
                v.setLayoutParams(new AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, cellH));
                Item it = kids.get(i);
                v.setLabelColor(p.fg, false);
                v.bind(it, l.iconFor(it), l.labelFor(it));
                v.setBadge(l.badgeFor(it), l.prefs.badges());
                v.setOnClickListener(x -> l.onItemClick(x));
                v.setOnLongClickListener(x -> l.onFolderChildLongClick((IconView) x));
                if (l.gone(it)) v.setAlpha(0.32f); // put away by the focus mode that is on
                if (it.id == hidden) v.setVisibility(INVISIBLE);
                return v;
            }
        });
        int visibleRows = Math.min(rows, 4);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(cols * cellW, visibleRows * cellH);
        glp.topMargin = U.dp(6);
        card.addView(grid, glp);

        LayoutParams clp = new LayoutParams(cardW, LayoutParams.WRAP_CONTENT, anchor != null ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER);
        addView(card, clp);
        from = anchor;
        folderIcon = l.views.get(folder.id);
        dim = new android.graphics.drawable.ColorDrawable(0x59000000);
        setBackground(dim);
        apply(0f);
        // open right next to the folder (below it when there is room, otherwise above), growing out of its icon
        card.post(() -> {
            if (anchor != null) {
                int h = card.getHeight(), H = getHeight(), gap = U.dp(10);
                int top = anchor.bottom + gap;
                if (top + h > H - l.insetBottom - U.dp(16)) top = anchor.top - h - gap;
                top = Math.max(l.insetTop + U.dp(8), Math.min(H - l.insetBottom - h - U.dp(8), top));
                ((LayoutParams) card.getLayoutParams()).topMargin = top;
                card.requestLayout();
            }
            card.post(() -> grow.start(prog, 1f, 0f, this::apply, null));
        });
    }

    // ---------- motion: the folder's icon becomes the panel; drag it down to put it back ----------
    private final Spring grow = new Spring(380f, 0.84f, 0.001f);
    private final android.graphics.Rect from;
    private final View folderIcon;
    private final android.graphics.drawable.ColorDrawable dim;
    private float prog = 0f;
    private boolean leaving;

    private void apply(float v) {
        prog = v;
        float w = card.getWidth(), h = card.getHeight();
        if (from != null && w > 0 && h > 0) {
            float iw = Math.min(from.width(), from.height()); // the icon itself, not its label
            float sx = lerp(iw / w, 1f, v), sy = lerp(iw / h, 1f, v);
            card.setPivotX(0);
            card.setPivotY(0);
            card.setScaleX(sx);
            card.setScaleY(sy);
            card.setTranslationX(lerp(from.centerX() - iw / 2f - card.getLeft(), 0f, v));
            card.setTranslationY(lerp(from.top - card.getTop(), 0f, v));
            card.setAlpha(U.clamp(v * 4f, 0f, 1f));
        } else {
            float s = lerp(0.85f, 1f, v);
            card.setScaleX(s);
            card.setScaleY(s);
            card.setAlpha(U.clamp(v * 1.6f, 0f, 1f));
        }
        float inner = U.clamp(v * 1.8f - 0.35f, 0f, 1f);
        for (int i = 0; i < card.getChildCount(); i++) card.getChildAt(i).setAlpha(inner);
        dim.setAlpha(Math.round(255 * U.clamp(v, 0f, 1f)));
        if (folderIcon != null) folderIcon.setAlpha(U.clamp(1f - v * 5f, 0f, 1f));
        l.recede("fold", v);
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    /** Closes: the panel shrinks back into the folder it came from, from wherever it is (and at the finger's speed). */
    void leave(boolean animate) { leave(animate, 0f); }

    private void leave(boolean animate, float velocity) {
        leaving = true;
        setClickable(false);
        Runnable done = () -> {
            if (folderIcon != null) folderIcon.setAlpha(1f);
            l.recede("fold", 0f);
            if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
        };
        if (!animate || !isAttachedToWindow()) { grow.cancel(); done.run(); return; }
        grow.start(prog, 0f, velocity, this::apply, done);
    }

    private float downX, downY, startP;
    private boolean dragging, caught;
    private android.view.VelocityTracker vt;

    @Override
    public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
        if (leaving) return true;
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                downX = e.getRawX(); downY = e.getRawY(); dragging = caught = false;
                if (vt != null) vt.recycle();
                vt = android.view.VelocityTracker.obtain();
                vt.addMovement(e);
                // caught mid-way; once it is nearly open a tap is a tap (on an app, or its name)
                if (grow.running() && prog < 0.9f) { grow.cancel(); startP = prog; dragging = caught = true; return true; }
                break;
            case android.view.MotionEvent.ACTION_MOVE:
                if (vt != null) vt.addMovement(e);
                float dy = e.getRawY() - downY, dx = e.getRawX() - downX;
                if (dy > U.dp(10) && dy > Math.abs(dx) * 1.2f && !grid.canScrollVertically(-1)) {
                    dragging = true; startP = prog; downY = e.getRawY();
                    return true;
                }
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        if (leaving) return false; // on its way out: the touch belongs to Home below
        if (!dragging) return super.onTouchEvent(e);
        if (vt != null) vt.addMovement(e);
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_MOVE:
                grow.cancel();
                apply(U.clamp(startP - (e.getRawY() - downY) / U.dp(330), 0.02f, 1.06f));
                break;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
                float vv = 0f;
                if (vt != null) { vt.computeCurrentVelocity(1000); vv = -vt.getYVelocity() / U.dp(330); vt.recycle(); vt = null; }
                dragging = false;
                // touched while it opened and let go without moving it: it goes on opening
                boolean still = caught && Math.abs(vv) < 0.9f && Math.abs(e.getRawY() - downY) < U.dp(10);
                if (!still && (vv < -0.9f || (vv < 0.9f && prog < 0.6f))) l.closeFolderFrom(this, vv);
                else grow.start(prog, 1f, vv, this::apply, null);
                break;
            }
        }
        return true;
    }

    /** The keyboard covers a folder low on the screen: the card moves up until its name can be seen. */
    void setIme(int bottom) {
        int over = bottom <= 0 ? 0 : Math.max(0, card.getTop() + title.getBottom() + U.dp(24) - (getHeight() - bottom));
        if (over == raised) return;
        raised = over;
        android.animation.ObjectAnimator.ofInt(this, "scrollY", getScrollY(), over).setDuration(220).start();
    }
    private int raised;

    void leaveAt(float velocity) { leave(true, velocity); }

    @Override public android.graphics.Rect cardRect() { return U.rectIn(card, l.root); }

    @Override public int slotAt(float x, float y) {
        android.graphics.Rect g = U.rectIn(grid, l.root);
        int pos = grid.pointToPosition(Math.round(x - g.left), Math.round(y - g.top));
        return pos == GridView.INVALID_POSITION ? -1 : pos;
    }

    @Override public void showOrder(List<Item> order, long hide) {
        kids.clear();
        kids.addAll(order);
        hidden = hide;
        adapter.notifyDataSetChanged();
    }

    @Override public android.graphics.Rect slotRect(int n) {
        View c = grid.getChildAt(n - grid.getFirstVisiblePosition());
        return c instanceof IconView ? ((IconView) c).iconRectIn(l.root) : c != null ? U.rectIn(c, l.root) : null;
    }

    void saveTitle() {
        String t = title.getText().toString().trim();
        if (t.isEmpty()) t = "Folder";
        if (!t.equals(folder.title)) {
            folder.title = t;
            l.store.save();
            l.refreshFolderIcon(folder);
        }
    }
}

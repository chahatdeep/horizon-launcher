package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;

/** An app, shortcut or folder: round icon, one-line label, optional notification badge. */
final class IconView extends View {
    Item item;
    Bitmap icon;
    String label = "";
    boolean showLabel = true;
    private int badge;
    private String badgeMode = "count";
    private boolean folderHover;
    final int iconPx;
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ip = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint btp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF(), badgeBox = new RectF();
    private String shown;
    private int shownW = -1;

    IconView(Context c, int iconPx) {
        super(c);
        this.iconPx = iconPx;
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(U.MEDIUM);
        tp.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12.5f, c.getResources().getDisplayMetrics()));
        btp.setTextAlign(Paint.Align.CENTER);
        btp.setTypeface(U.MEDIUM);
        btp.setColor(0xffffffff);
        btp.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, c.getResources().getDisplayMetrics()));
        setClickable(true);
        setLongClickable(true);
        setFocusable(true);
    }

    void bind(Item item, Bitmap icon, String label) {
        this.item = item;
        this.icon = icon;
        this.label = label == null ? "" : label;
        setTag(item);
        setContentDescription(this.label);
        shownW = -1;
        invalidate();
    }

    /** White text with a soft shadow on wallpaper, or a plain palette color inside panels. */
    void setLabelColor(int color, boolean shadow) {
        tp.setColor(color);
        if (shadow) tp.setShadowLayer(U.dp(3), 0, U.dp(0.5f), 0x73000000); else tp.clearShadowLayer();
        invalidate();
    }

    void setBadge(int n, String mode) {
        if (n == badge && mode.equals(badgeMode)) return;
        badge = n;
        badgeMode = mode;
        invalidate();
    }

    void setFolderHover(boolean on) {
        if (folderHover != on) { folderHover = on; invalidate(); }
    }

    /** Where the icon was drawn. */
    RectF box() { return dst; }

    int contentHeight() {
        return iconPx + (showLabel ? U.dp(6) + Math.round(tp.descent() - tp.ascent()) : 0);
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int height = MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED ? contentHeight() + U.dp(20) : MeasureSpec.getSize(h);
        setMeasuredDimension(width, height);
    }

    private float iconTop() { return (getHeight() - contentHeight()) / 2f; }

    /** Where the icon itself sits, relative to an ancestor (for drag and launch animations). */
    Rect iconRectIn(View ancestor) {
        Rect r = U.rectIn(this, ancestor);
        int left = r.left + (getWidth() - iconPx) / 2, top = r.top + Math.round(iconTop());
        return new Rect(left, top, left + iconPx, top + iconPx);
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, top = iconTop(), cy = top + iconPx / 2f;
        if (folderHover) {
            bp.setColor(0x66ffffff);
            c.drawCircle(cx, cy, iconPx * 0.66f, bp);
        }
        if (icon != null) {
            dst.set(cx - iconPx / 2f, top, cx + iconPx / 2f, top + iconPx);
            c.drawBitmap(icon, null, dst, ip);
        }
        drawBadge(c, cx, top);
        if (showLabel && getWidth() > 0) {
            if (shownW != getWidth()) {
                shown = TextUtils.ellipsize(label, tp, getWidth() - U.dp(6), TextUtils.TruncateAt.END).toString();
                shownW = getWidth();
            }
            c.drawText(shown, cx, top + iconPx + U.dp(6) - tp.ascent(), tp);
        }
    }

    private void drawBadge(Canvas c, float cx, float top) {
        if (badge <= 0 || "off".equals(badgeMode)) return;
        float bx = cx + iconPx / 2f - U.dp(3), by = top + U.dp(3);
        bp.setColor(0xffff3b30);
        if ("dot".equals(badgeMode)) {
            bx = Math.min(bx, getWidth() - U.dp(5.5f));
            by = Math.max(by, U.dp(5.5f));
            c.drawCircle(bx, by, U.dp(5.5f), bp);
            return;
        }
        String t = badge > 99 ? "99+" : String.valueOf(badge);
        float h = U.dp(21), w = Math.max(h, btp.measureText(t) + U.dp(11));
        bx = Math.min(bx, getWidth() - w / 2f); // whole, also where the icon fills its view (the drawer's groups)
        by = Math.max(by, h / 2f);
        badgeBox.set(bx - w / 2f, by - h / 2f, bx + w / 2f, by + h / 2f);
        c.drawRoundRect(badgeBox, h / 2f, h / 2f, bp);
        c.drawText(t, bx, by - (btp.ascent() + btp.descent()) / 2f, btp);
    }

    /** Pressed icons shrink a little, around the icon (not the label), using the view's own render-thread scale. */
    @Override
    public void setPressed(boolean pressed) {
        boolean was = isPressed();
        super.setPressed(pressed);
        if (was == pressed) return;
        setPivotX(getWidth() / 2f);
        setPivotY(iconTop() + iconPx / 2f);
        float to = pressed ? 0.9f : 1f;
        animate().scaleX(to).scaleY(to).setDuration(pressed ? 120 : 240)
                .setInterpolator(pressed ? new android.view.animation.DecelerateInterpolator() : new android.view.animation.OvershootInterpolator(1.6f)).start();
    }
}

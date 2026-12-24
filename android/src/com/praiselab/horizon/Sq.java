package com.praiselab.horizon;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * Continuous-corner ("squircle") shape in the Apple style: the curve starts earlier and eases into the
 * straight edge, instead of a circular arc meeting it abruptly. Used for every surface in Horizon.
 */
final class Sq extends Drawable {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float radius;
    private final Path path = new Path();
    private final RectF box = new RectF();

    Sq(int color, float radiusPx) {
        fill.setColor(color);
        stroke.setStyle(Paint.Style.STROKE);
        radius = radiusPx;
    }

    // the setters do nothing when nothing changes: one called while drawing must not ask for another draw, endlessly
    void setColor(int c) { if (fill.getColor() != c) { fill.setColor(c); invalidateSelf(); } }

    /**
     * Marks a floating surface (bottom panel, folder, menu, sheet, drawer): in the Spatial and Glass looks it is
     * drawn as glass. ink: the color of the text on it, so the glass keeps that text readable.
     */
    Sq floating(int inkColor) { floating = true; ink = inkColor; invalidateSelf(); return this; }

    /** The search bar's lighter shape sits on the bottom panel's glass: the glass leaves room for it (7:1 under it). */
    Sq floatingUnder(int inkColor, float ratio) { this.ratio = ratio; return floating(inkColor); }

    /** A shape that sits inside a glass surface: just its fill, no second edge inside the first one. */
    Sq flat() { flat = true; return this; }

    private boolean flat;
    private float ratio = 4.5f;

    /** Glass only where the shader runs; otherwise the plain solid fill (the app drawer: Home never shows through). */
    Sq floatingOrSolid(int inkColor) { solidElse = true; return floating(inkColor); }

    private boolean floating, solidElse;
    private int ink = 0xffffffff;
    private GlassFx.Surface fx;

    void setStroke(int widthPx, int color) {
        if (stroke.getStrokeWidth() == widthPx && stroke.getColor() == color) return;
        stroke.setStrokeWidth(widthPx);
        stroke.setColor(color);
        invalidateSelf();
    }

    void setCornerRadius(float r) { if (radius != r) { radius = r; invalidateSelf(); } }

    /**
     * Continuous-corner path: the curve Apple draws for cornerCurve = .continuous. radius is the visual corner size.
     * The curve starts 1.53 radii along each edge; where a side is too short for that (a capsule) it tightens
     * step by step into a plain round end, so every size keeps a clean outline.
     */
    static Path path(Path p, RectF b, float r) {
        p.reset();
        float half = Math.min(b.width(), b.height()) / 2f;
        r = Math.max(0, Math.min(r, half));
        if (r < 0.5f) { p.addRect(b, Path.Direction.CW); return p; }
        float e = Math.min(1.528665f, half / r), t = (e - 1f) / 0.528665f; // t: 1 fully continuous, 0 a plain arc
        float c1 = r * (0.8868f + (1.08849296f - 0.8868f) * t), c2 = r * (0.7767f + (0.86840694f - 0.7767f) * t),
                c2y = r * 0.0279f * (1f - t), ex = r * e;
        float ax = r * 0.66993427f, ay = r * 0.065496f, bx = r * 0.63149399f, by = r * 0.074911f, dx = r * 0.37282392f, dy = r * 0.16905899f;
        if (e <= 1.001f) { p.addRoundRect(b, r, r, Path.Direction.CW); return p; } // a circle or a capsule: true arcs (the curves below left flat spots on them)
        float l = b.left, tp = b.top, rt = b.right, bt = b.bottom;
        p.moveTo(l + ex, tp);
        p.lineTo(rt - ex, tp);
        p.cubicTo(rt - c1, tp, rt - c2, tp + c2y, rt - ax, tp + ay);
        p.lineTo(rt - bx, tp + by);
        p.cubicTo(rt - dx, tp + dy, rt - dy, tp + dx, rt - by, tp + bx);
        p.lineTo(rt - ay, tp + ax);
        p.cubicTo(rt - c2y, tp + c2, rt, tp + c1, rt, tp + ex);
        p.lineTo(rt, bt - ex);
        p.cubicTo(rt, bt - c1, rt - c2y, bt - c2, rt - ay, bt - ax);
        p.lineTo(rt - by, bt - bx);
        p.cubicTo(rt - dy, bt - dx, rt - dx, bt - dy, rt - bx, bt - by);
        p.lineTo(rt - ax, bt - ay);
        p.cubicTo(rt - c2, bt - c2y, rt - c1, bt, rt - ex, bt);
        p.lineTo(l + ex, bt);
        p.cubicTo(l + c1, bt, l + c2, bt - c2y, l + ax, bt - ay);
        p.lineTo(l + bx, bt - by);
        p.cubicTo(l + dx, bt - dy, l + dy, bt - dx, l + by, bt - bx);
        p.lineTo(l + ay, bt - ax);
        p.cubicTo(l + c2y, bt - c2, l, bt - c1, l, bt - ex);
        p.lineTo(l, tp + ex);
        p.cubicTo(l, tp + c1, l + c2y, tp + c2, l + ay, tp + ax);
        p.lineTo(l + by, tp + bx);
        p.cubicTo(l + dy, tp + dx, l + dx, tp + dy, l + bx, tp + by);
        p.lineTo(l + ax, tp + ay);
        p.cubicTo(l + c2, tp + c2y, l + c1, tp, l + ex, tp);
        p.close();
        return p;
    }

    static Path path(RectF b, float r) { return path(new Path(), b, r); }

    /** Clips a view to the same continuous corners (widgets, artwork, cards). */
    static void clip(View v, float radiusPx) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setPath(path(new RectF(0, 0, view.getWidth(), view.getHeight()), radiusPx));
            }
        });
        v.setClipToOutline(true);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float inset = stroke.getStrokeWidth() > 0 ? stroke.getStrokeWidth() / 2f : 0;
        box.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        path(path, box, radius);
        if (floating && Glass.look && fill.getAlpha() > 0 && (fill.getAlpha() < 250 || solidElse)) {
            android.view.View host = getCallback() instanceof android.view.View ? (android.view.View) getCallback() : null;
            if (GlassFx.active() && c.isHardwareAccelerated()) { // Android 13+: the slider's glass, drawn by one shader
                Glass.track(host);
                if (fx == null) fx = GlassFx.surface();
                GlassFx.draw(c, path, box, host, radius, fill.getColor(), ink, ratio, fx);
                return;
            }
        }
        if (floating && glassy && !solidElse && fill.getAlpha() > 0 && fill.getAlpha() < 250) {
            // older Android, battery saver, no wallpaper copy: the blurred copy (if any), a tint, light-catching edges
            android.view.View host = getCallback() instanceof android.view.View ? (android.view.View) getCallback() : null;
            Glass.track(host);
            int tint = Glass.ready() && host != null ? U.alpha(fill.getColor() | 0xff000000, 0.28f) : fill.getColor();
            Glass.body(c, path, box, host, tint);
            if (rim == null) rim = new Glass.Rim();
            Glass.rim(c, path, box, rim);
            return;
        }
        c.drawPath(path, fill);
        if (stroke.getStrokeWidth() > 0 && stroke.getColor() != 0) c.drawPath(path, stroke);
        if (glassy && !flat && fill.getAlpha() > 0) glass(c, box);
    }

    /** visionOS glass: set by the Spatial look. Every surface gets a soft top sheen and a light-catching edge. */
    static boolean glassy;
    private Glass.Rim rim;
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float shaderTop = -1, shaderBottom = -1;

    private void glass(Canvas c, RectF b) {
        if (b.height() < U.dp(12)) return;
        if (shaderTop != b.top || shaderBottom != b.bottom) {
            shaderTop = b.top;
            shaderBottom = b.bottom;
            float h = Math.min(b.height(), U.dp(90));
            sheen.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.top + h, 0x1fffffff, 0x00ffffff, android.graphics.Shader.TileMode.CLAMP));
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(U.dp(1));
            edge.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.bottom, 0x66ffffff, 0x14ffffff, android.graphics.Shader.TileMode.CLAMP));
        }
        c.drawPath(path, sheen);
        c.drawPath(path, edge);
    }

    @Override
    public void getOutline(Outline o) {
        Rect b = getBounds();
        o.setPath(path(new RectF(b), radius));
    }

    @Override public void setAlpha(int a) { fill.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

package com.praiselab.horizon;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Filled symbols for the Control Center, drawn for Horizon on the same 24-unit grid as Glyph's line icons. */
final class Symbol extends Drawable {
    static final int AIRPLANE = 0, WIFI = 1, BLUETOOTH = 2, CELLULAR = 3, HOTSPOT = 4, LOCATION = 5, MOON = 6, SUN = 7, SPEAKER = 8,
            FLASHLIGHT = 9, TIMER = 10, CALCULATOR = 11, CAMERA = 12, LOCK = 13, MIRROR = 14, BELL = 15, DARK = 16, PHOTO = 17,
            GRID = 18, GEAR = 19, ALARM = 20, SILENT = 21, BATTERY = 22, PLUS = 23, MINUS = 24, AUTO = 25, VPN = 26, SAVER = 27, NOTE = 28, CLOSE = 29, PALETTE = 30, STACK = 31, HOUSE = 32, CLOUD = 33, SUNCLOUD = 34, TOUCH = 35, APPS = 36;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path solid = new Path(), open = new Path(); // built once: these icons move with every frame of the panel

    Symbol(int type, int color) {
        fill.setColor(color);
        line.setColor(color);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2f);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        make(type);
    }

    private static Path box(float l, float t, float r, float b, float c) { Path p = new Path(); p.addRoundRect(new RectF(l, t, r, b), c, c, Path.Direction.CW); return p; }
    private static Path disc(float x, float y, float r) { Path p = new Path(); p.addCircle(x, y, r, Path.Direction.CW); return p; }
    private static Path poly(float... xy) { Path p = new Path(); p.moveTo(xy[0], xy[1]); for (int i = 2; i < xy.length; i += 2) p.lineTo(xy[i], xy[i + 1]); p.close(); return p; }
    private void cut(Path p) { solid.op(p, Path.Op.DIFFERENCE); }
    private void add(Path p) { solid.op(p, Path.Op.UNION); }
    private void stroke(float... xy) { open.moveTo(xy[0], xy[1]); for (int i = 2; i < xy.length; i += 2) open.lineTo(xy[i], xy[i + 1]); }
    private void arc(float x, float y, float r, float from, float sweep) { open.addArc(new RectF(x - r, y - r, x + r, y + r), from, sweep); }

    private static Path cloud(float x, float y, float s) {
        Path p = box(x, y + 5.6f * s, x + 17 * s, y + 13 * s, 3.7f * s);
        p.op(disc(x + 7 * s, y + 5.4f * s, 5.2f * s), Path.Op.UNION);
        p.op(disc(x + 12.4f * s, y + 7.2f * s, 3.7f * s), Path.Op.UNION);
        return p;
    }

    /** Rounds the corners of a sharp shape. */
    private void soft(float w) { fill.setStyle(Paint.Style.FILL_AND_STROKE); fill.setStrokeWidth(w); fill.setStrokeJoin(Paint.Join.ROUND); }

    private void bell() {
        solid.moveTo(4.6f, 17.4f);
        solid.cubicTo(4.6f, 16.4f, 6.2f, 15.6f, 6.4f, 12.6f);
        solid.cubicTo(6.6f, 9, 7.4f, 6.2f, 10.2f, 5.2f);
        solid.cubicTo(10.4f, 3.9f, 11, 3.2f, 12, 3.2f);
        solid.cubicTo(13, 3.2f, 13.6f, 3.9f, 13.8f, 5.2f);
        solid.cubicTo(16.6f, 6.2f, 17.4f, 9, 17.6f, 12.6f);
        solid.cubicTo(17.8f, 15.6f, 19.4f, 16.4f, 19.4f, 17.4f);
        solid.cubicTo(19.4f, 18, 19, 18.2f, 18.4f, 18.2f);
        solid.lineTo(5.6f, 18.2f);
        solid.cubicTo(5, 18.2f, 4.6f, 18, 4.6f, 17.4f);
        solid.close();
        Path clapper = disc(12, 19, 2.4f), above = new Path();
        above.addRect(0, 0, 24, 19.3f, Path.Direction.CW);
        clapper.op(above, Path.Op.DIFFERENCE);
        add(clapper);
    }

    private void make(int type) {
        switch (type) {
            case AIRPLANE: // nose to the right
                solid.set(poly(21.6f, 12, 19.6f, 13.3f, 14.8f, 13.3f, 10.2f, 21, 8.2f, 21, 10.4f, 13.3f, 6, 13.3f, 4.2f, 15.8f, 2.8f, 15.8f, 3.8f, 12,
                        2.8f, 8.2f, 4.2f, 8.2f, 6, 10.7f, 10.4f, 10.7f, 8.2f, 3, 10.2f, 3, 14.8f, 10.7f, 19.6f, 10.7f));
                soft(0.9f);
                break;
            case WIFI: {
                line.setStrokeWidth(2.7f);
                line.setStrokeCap(Paint.Cap.BUTT);
                arc(12, 19.6f, 13.4f, -132, 84);
                arc(12, 19.6f, 8.6f, -132, 84);
                solid.moveTo(12, 19.9f);
                solid.arcTo(new RectF(7.2f, 14.8f, 16.8f, 24.4f), -132, 84);
                solid.close();
                break;
            }
            case BLUETOOTH:
                line.setStrokeWidth(1.9f);
                stroke(6.8f, 7.6f, 16.6f, 16.2f, 12, 20.6f, 12, 3.4f, 16.6f, 7.8f, 6.8f, 16.4f);
                break;
            case CELLULAR:
                line.setStrokeWidth(1.9f);
                solid.set(disc(12, 9.6f, 2.1f));
                stroke(12, 10, 12, 20.6f);
                arc(12, 9.6f, 5, -48, 96); arc(12, 9.6f, 5, 132, 96);
                arc(12, 9.6f, 8.6f, -48, 96); arc(12, 9.6f, 8.6f, 132, 96);
                break;
            case HOTSPOT: {
                line.setStrokeWidth(2.2f);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setRotate(-45, 12, 12);
                Path a = new Path();
                a.addArc(new RectF(1.6f, 8.2f, 9.2f, 15.8f), 50, 260);
                a.moveTo(7.8f, 12); a.lineTo(16.2f, 12);
                a.addArc(new RectF(14.8f, 8.2f, 22.4f, 15.8f), -130, 260);
                a.transform(m);
                open.addPath(a);
                break;
            }
            case LOCATION:
                solid.set(poly(20.2f, 3.8f, 3.8f, 11, 11.2f, 12.8f, 13, 20.2f));
                soft(1.6f);
                break;
            case MOON:
                solid.set(disc(11.4f, 12.6f, 8.8f));
                cut(disc(16.2f, 7.8f, 7.2f));
                soft(0.8f);
                break;
            case SUN:
                solid.set(disc(12, 12, 4.7f));
                for (int k = 0; k < 8; k++) {
                    float x = (float) Math.cos(Math.PI / 4 * k), y = (float) Math.sin(Math.PI / 4 * k);
                    stroke(12 + 7.7f * x, 12 + 7.7f * y, 12 + 9.4f * x, 12 + 9.4f * y);
                }
                break;
            case SPEAKER:
                line.setStrokeWidth(1.8f);
                solid.set(poly(2.4f, 9.6f, 5.2f, 9.6f, 9.6f, 5.8f, 9.6f, 18.2f, 5.2f, 14.4f, 2.4f, 14.4f));
                soft(1.4f);
                arc(9.4f, 12, 4, -42, 84);
                arc(9.4f, 12, 7.6f, -44, 88);
                arc(9.4f, 12, 11.2f, -44, 88);
                break;
            case FLASHLIGHT:
                solid.set(box(7, 2.4f, 17, 5, 1));
                Path cup = new Path();
                cup.moveTo(7, 6.3f); cup.lineTo(17, 6.3f);
                cup.cubicTo(17, 9.4f, 14.8f, 9.8f, 14.8f, 12.4f);
                cup.lineTo(14.8f, 20.2f);
                cup.quadTo(14.8f, 21.8f, 13.2f, 21.8f);
                cup.lineTo(10.8f, 21.8f);
                cup.quadTo(9.2f, 21.8f, 9.2f, 20.2f);
                cup.lineTo(9.2f, 12.4f);
                cup.cubicTo(9.2f, 9.8f, 7, 9.4f, 7, 6.3f);
                cup.close();
                add(cup);
                cut(box(11.1f, 11.6f, 12.9f, 15.4f, 0.9f));
                break;
            case TIMER:
                line.setStrokeWidth(1.9f);
                arc(12, 12, 8.8f, -90, 318);
                stroke(12, 3.2f, 12, 6.6f);
                stroke(12, 12, 8.4f, 8.4f);
                solid.set(disc(12, 12, 1.7f));
                break;
            case CALCULATOR:
                solid.set(box(5, 2.4f, 19, 21.6f, 3));
                cut(box(7.6f, 5, 16.4f, 8.8f, 1));
                for (int r = 0; r < 3; r++) for (int k = 0; k < 3; k++) cut(disc(8.7f + 3.3f * k, 12 + 3.1f * r, 1.1f));
                break;
            case CAMERA:
                solid.set(box(2, 6.6f, 22, 19.6f, 3.2f));
                add(poly(7, 7.4f, 8.6f, 4.8f, 9.6f, 4.3f, 14.4f, 4.3f, 15.4f, 4.8f, 17, 7.4f));
                cut(disc(12, 12.9f, 4.7f));
                add(disc(12, 12.9f, 3.2f));
                cut(disc(18.7f, 9.6f, 0.9f));
                break;
            case LOCK: // the screen's rotation
                line.setStrokeWidth(1.8f);
                arc(12, 12, 9.2f, -28, 290);
                solid.set(box(8.3f, 11.2f, 15.7f, 16.6f, 1.4f));
                add(poly(11.2f, -0.6f, 16.6f, 2.8f, 11.2f, 6.2f)); // the arrow at the ring's end

                Path hoop = box(9.4f, 6.8f, 14.6f, 14, 2.6f);
                hoop.op(box(10.9f, 8.3f, 13.1f, 14, 1.1f), Path.Op.DIFFERENCE);
                add(hoop);
                break;
            case MIRROR: {
                solid.set(box(7.4f, 4.4f, 22, 14.6f, 2.4f));
                cut(box(9.1f, 6.1f, 20.3f, 12.9f, 1));
                cut(box(0.6f, 8, 17.4f, 21, 3.2f));
                add(box(2, 9.4f, 16, 19.6f, 2.4f));
                break;
            }
            case BELL: bell(); break;
            case SILENT: {
                bell();
                Path gap = poly(2.6f, 3.4f, 4.6f, 1.4f, 22.6f, 19.4f, 20.6f, 21.4f);
                cut(gap);
                stroke(3.8f, 3.6f, 20.4f, 20.2f);
                break;
            }
            case DARK:
                arc(12, 12, 8.8f, 0, 360);
                solid.addArc(new RectF(5.6f, 5.6f, 18.4f, 18.4f), -90, 180);
                solid.close();
                break;
            case PHOTO:
                solid.set(box(2.4f, 4.6f, 21.6f, 19.4f, 3));
                cut(box(4.1f, 6.3f, 19.9f, 17.7f, 1.4f));
                add(disc(8.2f, 9.8f, 1.7f));
                Path hills = poly(3.6f, 17.4f, 8.6f, 12.8f, 11, 15, 15.4f, 10.6f, 20.4f, 15.6f, 20.4f, 18.2f, 3.6f, 18.2f);
                add(hills);
                break;
            case GRID:
                solid.set(box(3.4f, 3.4f, 11, 11, 2.2f));
                add(box(13, 3.4f, 20.6f, 11, 2.2f));
                add(box(3.4f, 13, 11, 20.6f, 2.2f));
                add(box(13, 13, 20.6f, 20.6f, 2.2f));
                break;
            case GEAR:
                solid.set(disc(12, 12, 7.2f));
                for (int k = 0; k < 8; k++) {
                    Path t = box(10.5f, 2.4f, 13.5f, 7, 0.9f);
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.setRotate(45 * k, 12, 12);
                    t.transform(m);
                    add(t);
                }
                cut(disc(12, 12, 3.2f));
                break;
            case ALARM:
                line.setStrokeWidth(1.9f);
                arc(12, 13, 7.6f, 0, 360);
                stroke(12, 8.8f, 12, 13, 14.9f, 14.7f);
                stroke(3.2f, 6.6f, 6.6f, 3.6f);
                stroke(20.8f, 6.6f, 17.4f, 3.6f);
                break;
            case BATTERY:
                line.setStrokeWidth(1.7f);
                open.addPath(box(2.2f, 7.2f, 19.6f, 16.8f, 3));
                solid.set(box(4.6f, 9.6f, 10.6f, 14.4f, 1.2f));
                stroke(22, 10.8f, 22, 13.2f);
                break;
            case PLUS:
                stroke(12, 4.6f, 12, 19.4f); stroke(4.6f, 12, 19.4f, 12);
                break;
            case MINUS:
                line.setStrokeWidth(3f);
                stroke(6, 12, 18, 12);
                break;
            case VPN: // a key
                solid.set(disc(7.4f, 12, 5.4f));
                add(box(10, 10.4f, 22, 13.6f, 1));
                add(box(18.6f, 11, 21.4f, 17.2f, 0.9f));
                add(box(14.4f, 11, 17, 16.2f, 0.9f));
                cut(disc(7.4f, 12, 2.1f));
                break;
            case SAVER:
                line.setStrokeWidth(2.4f);
                arc(12, 12, 8.8f, -60, 300);
                stroke(12, 8.4f, 12, 15.6f); stroke(8.4f, 12, 15.6f, 12);
                break;
            case NOTE:
                line.setStrokeWidth(2.2f);
                solid.set(disc(7, 17.8f, 3)); add(disc(17.4f, 15.6f, 3));
                stroke(8.9f, 17.6f, 8.9f, 6.2f, 19.3f, 4, 19.3f, 15.4f);
                break;
            case CLOSE:
                line.setStrokeWidth(2.4f);
                stroke(6.4f, 6.4f, 17.6f, 17.6f); stroke(17.6f, 6.4f, 6.4f, 17.6f);
                break;
            case PALETTE:
                solid.set(disc(12, 12, 9.6f));
                cut(disc(16.6f, 17.6f, 3.4f));
                cut(box(16.6f, 14.2f, 24, 21, 1));
                cut(disc(6.9f, 12.6f, 1.6f)); cut(disc(9.2f, 7.6f, 1.6f)); cut(disc(14.4f, 6.8f, 1.6f)); cut(disc(17.8f, 10.8f, 1.5f));
                break;
            case STACK:
                solid.set(box(3, 9.6f, 21, 21.4f, 3.2f));
                line.setStrokeWidth(1.9f);
                stroke(5.2f, 6.6f, 18.8f, 6.6f); stroke(7.4f, 3.2f, 16.6f, 3.2f);
                break;
            case HOUSE:
                solid.set(poly(12, 3.4f, 21, 11.4f, 18.6f, 11.4f, 18.6f, 20, 5.4f, 20, 5.4f, 11.4f, 3, 11.4f));
                cut(box(9.9f, 14, 14.1f, 22, 1));
                soft(1.1f);
                break;
            case CLOUD:
                solid.set(cloud(2, 4.4f, 1.18f));
                cut(poly(12, 8.6f, 15.4f, 12.4f, 13, 12.4f, 13, 16.6f, 11, 16.6f, 11, 12.4f, 8.6f, 12.4f));
                break;
            case SUNCLOUD:
                line.setStrokeWidth(1.8f);
                solid.set(disc(15, 9, 4.2f));
                for (int k = 0; k < 5; k++) {
                    double t = Math.PI * (-1 + k * 0.29);
                    stroke(15 + 6.4f * (float) Math.cos(t), 9 + 6.4f * (float) Math.sin(t), 15 + 7.6f * (float) Math.cos(t), 9 + 7.6f * (float) Math.sin(t));
                }
                cut(cloud(0.9f, 7.9f, 1.02f));
                add(cloud(2, 9, 0.9f));
                break;
            case TOUCH: // a fingertip and the ring it makes
                line.setStrokeWidth(1.8f);
                arc(10.6f, 7.4f, 5.4f, 150, 240);
                solid.set(box(8.9f, 5.8f, 12.3f, 17, 1.7f));
                add(box(8.9f, 11.6f, 19, 21.8f, 4));
                add(poly(9.4f, 21, 5, 15.4f, 6.8f, 13.8f, 10, 16.4f));
                break;
            case APPS:
                for (int k = 0; k < 4; k++) add(disc(k % 2 == 0 ? 7.2f : 16.8f, k < 2 ? 7.2f : 16.8f, 3.9f));
                break;
            case AUTO:
                solid.set(disc(12, 12, 4.7f));
                line.setStrokeWidth(1.8f);
                arc(12, 12, 8.8f, -150, 120); arc(12, 12, 8.8f, 30, 120);
                break;
        }
    }

    @Override public int getIntrinsicWidth() { return U.dp(24); }
    @Override public int getIntrinsicHeight() { return U.dp(24); }

    @Override public void draw(Canvas c) {
        float s = Math.min(getBounds().width(), getBounds().height()) / 24f;
        int save = c.save();
        c.translate(getBounds().exactCenterX() - 12 * s, getBounds().exactCenterY() - 12 * s);
        c.scale(s, s);
        if (!solid.isEmpty()) c.drawPath(solid, fill);
        if (!open.isEmpty()) c.drawPath(open, line);
        c.restoreToCount(save);
    }

    @Override public void setAlpha(int a) { fill.setAlpha(a); line.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter f) { fill.setColorFilter(f); line.setColorFilter(f); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

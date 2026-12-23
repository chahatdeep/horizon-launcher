package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;

/**
 * The dark icon style: a charcoal plate with the app's symbol in one metal-like color. Apps with a themed (monochrome)
 * layer use it; for the others the symbol is lifted off the app's own background. Artwork with no clear symbol
 * (photos, game art) keeps its picture, in shades of the same color.
 */
final class DarkIcon {
    private static final int PLATE_TOP = 0xff363638, PLATE_END = 0xff161617;

    /** The symbol's color at its top and bottom. */
    static int[] ink(Context c, String name) {
        if ("silver".equals(name)) return new int[]{0xffffffff, 0xffb4b4ba};
        if ("wallpaper".equals(name) && Build.VERSION.SDK_INT >= 31)
            return new int[]{c.getColor(android.R.color.system_accent1_100), c.getColor(android.R.color.system_accent1_300)};
        return new int[]{0xfff4e8c1, 0xffc2ad76};
    }

    /** A square picture of how strongly each pixel takes the ink (0 to 1), and the part of it in use. */
    private static final class Mask {
        float[] v; int n; Rect box; boolean picture;
    }

    static Bitmap draw(Drawable d, int size, Path outline, int[] ink) {
        Mask m = mask(d, size);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, size, PLATE_TOP, PLATE_END, Shader.TileMode.CLAMP));
        c.drawPath(outline, p);
        p.setShader(null);
        if (m != null) {
            int bw = m.box.width(), bh = m.box.height();
            int[] px = new int[bw * bh];
            float sum = 0;
            for (int y = 0; y < bh; y++) {
                int col = mix(ink[0], ink[1], bh < 2 ? 0 : y / (float) (bh - 1)) & 0xffffff;
                for (int x = 0; x < bw; x++) {
                    float v = m.v[(y + m.box.top) * m.n + x + m.box.left];
                    sum += v;
                    px[y * bw + x] = Math.round(v * 255) << 24 | col;
                }
            }
            Bitmap g = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888);
            // one visual size for every symbol: solid shapes a little smaller than open or narrow ones
            float solid = sum / (bw * bh);
            float side = m.picture ? size : size * (solid > 0.7f ? 0.58f : 0.65f), s = side / Math.max(bw, bh);
            float w = bw * s, h = bh * s;
            RectF to = new RectF((size - w) / 2f, (size - h) / 2f, (size + w) / 2f, (size + h) / 2f);
            if (m.picture) {
                Bitmap full = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                new Canvas(full).drawBitmap(g, null, to, p);
                p.setShader(new android.graphics.BitmapShader(full, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                c.drawPath(outline, p);
                p.setShader(null);
            } else c.drawBitmap(g, null, to, p);
        }
        // a hairline of light on the upper edge keeps the plate readable on a black wallpaper
        c.save();
        c.clipPath(outline);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, size * 0.018f));
        p.setShader(new LinearGradient(0, 0, 0, size, 0x40ffffff, 0x0dffffff, Shader.TileMode.CLAMP));
        c.drawPath(outline, p);
        c.restore();
        return out;
    }

    private static Mask mask(Drawable d, int size) {
        if (d instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
            int vis = Math.round(size * 1.34f), pad = vis / 4; // the visible 72 of the layer's 108 dp
            Drawable mono = Build.VERSION.SDK_INT >= 33 ? a.getMonochrome() : null;
            if (mono != null) {
                mono = mono.mutate();
                mono.setTint(Color.WHITE);
                Mask m = byAlpha(pixels(vis, pad, mono), vis);
                if (m != null && !blob(m)) return m;
            }
            Drawable bg = a.getBackground(), fg = a.getForeground();
            if (fg != null) {
                int[] px = pixels(vis, pad, fg);
                if (covered(px) < 0.8f) {
                    Mask m = lift(px, vis);
                    if (m != null && !blob(m)) return m;
                }
            }
            Mask all = lift(pixels(vis, pad, bg, fg), vis);
            if (all != null && !all.picture) return all;
            Mask own = mono != null ? byAlpha(pixels(vis, pad, mono), vis) : fg != null ? lift(pixels(vis, pad, fg), vis) : null;
            return own != null ? own : all;
        }
        int n = Math.round(size * 1.34f);
        return lift(pixels(n, 0, d), n);
    }

    private static int[] pixels(int n, int pad, Drawable... layers) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        for (Drawable l : layers) {
            if (l == null) continue;
            l = l.mutate();
            l.setBounds(-pad, -pad, n + pad, n + pad);
            l.draw(c);
        }
        int[] px = new int[n * n];
        b.getPixels(px, 0, n, 0, 0, n, n);
        b.recycle();
        return px;
    }

    private static float covered(int[] px) {
        int k = 0;
        for (int p : px) if ((p >>> 24) > 128) k++;
        return k / (float) px.length;
    }

    /** A themed layer: its alpha is the symbol. Null if it is empty or a plain plate. */
    private static Mask byAlpha(int[] px, int n) {
        float cov = covered(px);
        if (cov < 0.004f || cov > 0.85f) return null;
        float[] v = new float[px.length];
        for (int i = 0; i < px.length; i++) v[i] = (px[i] >>> 24) / 255f;
        return boxed(v, n, false);
    }

    /** Finds the symbol in full-color artwork. */
    private static Mask lift(int[] px, int n) {
        Rect b = bounds(px, n);
        if (b == null) return null;
        int w = b.width(), h = b.height();
        boolean plate = w > n * 0.5f && Math.abs(w - h) < n * 0.08f;
        int ix = Math.max(1, w / 12), iy = Math.max(1, h / 12), cx = b.centerX(), cy = b.centerY();
        int l = at(px, n, b.left + ix, cy), r = at(px, n, b.right - 1 - ix, cy), t = at(px, n, cx, b.top + iy), e = at(px, n, cx, b.bottom - 1 - iy);
        plate &= alpha(l) > 230 && alpha(r) > 230 && alpha(t) > 230 && alpha(e) > 230;
        // a plate is one color or an even gradient; four unlike edges are a many-colored logo (Chrome, Calendar)
        for (int sh = 0; plate && sh <= 16; sh += 8)
            if (Math.abs(ch(l, sh) + ch(r, sh) - ch(t, sh) - ch(e, sh)) > 70) plate = false;
        if (!plate && covered(px) > 0.9f) return picture(px, n, b);
        if (plate) {
            // the background may be a gradient: each point is compared with what the four edges say it should be there
            float[] v = new float[px.length];
            int in = 0, all = 0;
            for (int y = b.top; y < b.bottom; y++) {
                float fy = (y - b.top) / (float) h;
                for (int x = b.left; x < b.right; x++) {
                    int p = px[y * n + x];
                    if (alpha(p) < 40) continue;
                    all++;
                    float fx = (x - b.left) / (float) w, far = 0;
                    for (int sh = 16; sh >= 0; sh -= 8) {
                        float lr = ch(l, sh) + (ch(r, sh) - ch(l, sh)) * fx, tb = ch(t, sh) + (ch(e, sh) - ch(t, sh)) * fy;
                        float mid = (ch(l, sh) + ch(r, sh) + ch(t, sh) + ch(e, sh)) / 4f;
                        far = Math.max(far, Math.abs(ch(p, sh) - (lr + tb - mid)));
                    }
                    float edge = Math.min(Math.min(x - b.left, b.right - 1 - x), Math.min(y - b.top, b.bottom - 1 - y));
                    float k = edge < w * 0.04f ? 0 : step(far / 255f, 0.14f, 0.34f); // the plate's own rim is not part of the symbol
                    v[y * n + x] = k;
                    if (k > 0.5f) in++;
                }
            }
            float share = in / (float) Math.max(1, all);
            if (share > 0.015f && share < 0.62f) { shade(v, px); return boxed(v, n, false); }
            // no clear symbol: the whole picture in shades of the ink
            return picture(px, n, b);
        }
        float[] v = new float[px.length];
        for (int i = 0; i < px.length; i++) v[i] = step(alpha(px[i]) / 255f, 0.3f, 0.75f); // soft shadows drop out
        shade(v, px);
        return boxed(v, n, false);
    }

    private static Mask picture(int[] px, int n, Rect b) {
        Mask m = new Mask();
        m.v = new float[px.length];
        for (int i = 0; i < px.length; i++) m.v[i] = alpha(px[i]) < 40 ? 0 : 0.04f + 0.78f * (float) Math.pow(lum(px[i]), 1.5);
        m.n = n; m.picture = true;
        int cut = Math.round(b.width() * 0.04f);
        m.box = new Rect(b.left + cut, b.top + cut, b.right - cut, b.bottom - cut);
        return m;
    }

    /** A plain disc or square with nothing in it: the app's real symbol is on another layer. */
    private static boolean blob(Mask m) {
        int w = m.box.width(), h = m.box.height();
        if (m.picture || Math.abs(w - h) > w * 0.06f) return false;
        float cx = (m.box.left + m.box.right - 1) / 2f, cy = (m.box.top + m.box.bottom - 1) / 2f, r = w * 0.44f;
        int in = 0, full = 0;
        for (int y = m.box.top; y < m.box.bottom; y++)
            for (int x = m.box.left; x < m.box.right; x++)
                if (Math.hypot(x - cx, y - cy) < r) { in++; if (m.v[y * m.n + x] > 0.93f) full++; }
        return full > in * 0.985f;
    }

    /** Parts of the symbol that are darker than the rest take less ink, so its details stay visible. */
    private static void shade(float[] v, int[] px) {
        int[] hist = new int[64];
        int total = 0;
        for (int i = 0; i < v.length; i++) if (v[i] > 0.6f) { hist[Math.min(63, (int) (lum(px[i]) * 64))]++; total++; }
        if (total == 0) return;
        float lo = part(hist, total * 0.06f), hi = part(hist, total * 0.94f);
        if (hi - lo < 0.16f) return;
        for (int i = 0; i < v.length; i++) if (v[i] > 0) v[i] *= 0.48f + 0.52f * Math.max(0, Math.min(1, (lum(px[i]) - lo) / (hi - lo)));
    }

    private static float part(int[] hist, float upTo) {
        float k = 0;
        for (int i = 0; i < hist.length; i++) { k += hist[i]; if (k >= upTo) return i / 63f; }
        return 1;
    }

    private static Mask boxed(float[] v, int n, boolean picture) {
        int l = n, t = n, r = -1, b = -1;
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++)
                if (v[y * n + x] > 0.12f) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y; }
        if (r < 0) return null;
        Mask m = new Mask();
        m.v = v; m.n = n; m.picture = picture;
        m.box = new Rect(Math.max(0, l - 1), Math.max(0, t - 1), Math.min(n, r + 2), Math.min(n, b + 2)); // room for the soft edge
        return m;
    }

    private static Rect bounds(int[] px, int n) {
        int l = n, t = n, r = -1, b = -1;
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++)
                if (alpha(px[y * n + x]) > 60) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y; }
        return r < 0 ? null : new Rect(l, t, r + 1, b + 1);
    }

    private static int at(int[] px, int n, int x, int y) { return px[Math.max(0, Math.min(n - 1, y)) * n + Math.max(0, Math.min(n - 1, x))]; }
    private static int alpha(int c) { return c >>> 24; }
    private static int ch(int c, int shift) { return c >> shift & 255; }
    private static float lum(int c) { return (0.299f * ch(c, 16) + 0.587f * ch(c, 8) + 0.114f * ch(c, 0)) / 255f; }
    private static float step(float x, float a, float b) { float k = Math.max(0, Math.min(1, (x - a) / (b - a))); return k * k * (3 - 2 * k); }
    private static int mix(int a, int b, float k) {
        return Color.rgb(Math.round(ch(a, 16) + (ch(b, 16) - ch(a, 16)) * k), Math.round(ch(a, 8) + (ch(b, 8) - ch(a, 8)) * k), Math.round(ch(a, 0) + (ch(b, 0) - ch(a, 0)) * k));
    }
}

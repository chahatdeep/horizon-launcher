package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;

/**
 * Glass for the floating parts of Home (bottom panel, folders, menus, sheets, the app drawer), Android 13 and up.
 *
 * One value g (0 clear, 1 frosted) drives everything: blur 3 to 36 dp, tint 12 to 62 %, edge light from strong to
 * faint, and edge refraction from strongest to none. The wallpaper copy is blurred once per wallpaper, at three
 * strengths, off the main thread; a surface then draws itself with one AGSL shader that mixes those by g, bends
 * what is behind its rim, adds saturation, tint and the light-catching edge. Nothing is blurred per frame, so a
 * surface that moves (the drawer, a folder growing) only re-runs that shader.
 *
 * Text on glass keeps a contrast of at least 4.5:1: per pixel, the tint is raised as far as the ink needs.
 *
 * Off (Glass.java's older path takes over) below Android 13, without a wallpaper copy, and in battery saver.
 */
final class GlassFx {
    /** The slider: 0 clear, 1 frosted. */
    static float g = 0.35f;
    /** Light direction (edge light), from the tilt when "Light follows tilt" is on; x right, y down. */
    static float lightX = -0.6f, lightY = -0.8f;
    /** Bright wallpaper behind Home: extra dimming of the glass, most at Clear. */
    static boolean bright;

    private static final float[] LEVELS_DP = {3f, 12f, 36f};
    private static Bitmap[] levels;
    private static BitmapShader[] shaders;
    private static long madeFor = -1;
    private static int scale = 4;
    private static boolean saver;
    private static final int[] loc = new int[2];

    static boolean supported() { return Build.VERSION.SDK_INT >= 33; }

    private static int[] probe;
    private static volatile int[] probeNext;
    private static volatile int nextW, nextH;
    private static int probeW, probeH; // always those of probe: all three change together, on the main thread

    /**
     * How light the wallpaper copy is (relative luminance, 0..1) under a rectangle on screen, or over all of it
     * (null); -1 when Horizon has no copy (only the system wallpaper, which it cannot read).
     */
    static float lumOver(RectF screen) {
        int[] px = probe;
        if (px == null || Glass.dst.width() <= 0) return -1f;
        int x0 = 0, y0 = 0, x1 = probeW, y1 = probeH;
        if (screen != null) {
            float sx = probeW / Glass.dst.width(), sy = probeH / Glass.dst.height();
            x0 = Math.max(0, (int) ((screen.left - Glass.dst.left) * sx)); x1 = Math.min(probeW, (int) Math.ceil((screen.right - Glass.dst.left) * sx));
            y0 = Math.max(0, (int) ((screen.top - Glass.dst.top) * sy)); y1 = Math.min(probeH, (int) Math.ceil((screen.bottom - Glass.dst.top) * sy));
        }
        double sum = 0;
        int n = 0;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { sum += lum(px[y * probeW + x] | 0xff000000); n++; }
        return n == 0 ? -1f : (float) (sum / n) * (1f - Glass.wallDim);
    }

    /** True when the shader path draws glass right now. */
    static boolean active() { return supported() && Glass.enabled && levels != null && !saver && Glass.dst.width() > 0; }

    static void setPowerSave(boolean on) {
        if (saver == on) return;
        saver = on;
        Glass.invalidateAll();
    }

    static void readPowerSave(Context c) {
        PowerManager pm = c.getSystemService(PowerManager.class);
        setPowerSave(pm != null && pm.isPowerSaveMode());
    }

    /** Blur radius in dp for a g. */
    static float blurDp(float g) { return 3f + g * 33f; }

    /** Blurs the wallpaper copy at the three strengths, once per copy (its file time), in the background. */
    static void load(Context c, Runnable done) {
        if (!supported()) return;
        java.io.File f = WallpaperView.file(c);
        long stamp = f.exists() ? f.lastModified() ^ f.length() : 0;
        if (stamp == madeFor && (levels != null || stamp == 0)) return;
        madeFor = stamp;
        if (stamp == 0) { levels = null; shaders = null; return; }
        final Context app = c.getApplicationContext();
        final int screenW = c.getResources().getDisplayMetrics().widthPixels;
        final float density = c.getResources().getDisplayMetrics().density;
        new Thread(() -> {
            Bitmap[] out = null;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), o);
                // about a quarter of the screen's width: plenty for a blur of 3 dp and up
                int target = Math.max(160, screenW / 4), sample = 1;
                while (o.outWidth / (sample * 2) >= target * 2) sample *= 2;
                o.inJustDecodeBounds = false;
                o.inSampleSize = sample;
                Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
                if (b != null) {
                    int w = Math.max(1, Math.min(b.getWidth(), target)), h = Math.max(1, Math.round(b.getHeight() * (w / (float) b.getWidth())));
                    Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
                    // screen pixels per work pixel: the wallpaper covers the screen, about as wide as it is
                    float perPx = screenW / (float) w;
                    // a tiny copy for reading how light the wallpaper is under a card or the clock
                    Bitmap tiny = Bitmap.createScaledBitmap(small, 48, Math.max(1, Math.round(48f * small.getHeight() / small.getWidth())), true);
                    int[] px = new int[tiny.getWidth() * tiny.getHeight()];
                    tiny.getPixels(px, 0, tiny.getWidth(), 0, 0, tiny.getWidth(), tiny.getHeight());
                    probeNext = px;
                    nextW = tiny.getWidth();
                    nextH = tiny.getHeight();
                    out = new Bitmap[LEVELS_DP.length];
                    for (int i = 0; i < LEVELS_DP.length; i++) {
                        Bitmap l = small.copy(Bitmap.Config.ARGB_8888, true);
                        int r = Math.max(1, Math.round(LEVELS_DP[i] * density / perPx / 1.7f));
                        for (int k = 0; k < 3; k++) boxBlur(l, r); // three box passes: close to a Gaussian
                        // held by the GPU from here on: an ordinary (mutable) bitmap was uploaded again on frames
                        Bitmap hw = Build.VERSION.SDK_INT >= 26 ? l.copy(Bitmap.Config.HARDWARE, false) : null;
                        out[i] = hw != null ? hw : l;
                    }
                }
            } catch (Throwable ignored) { out = null; }
            final Bitmap[] made = out;
            new Handler(Looper.getMainLooper()).post(() -> {
                levels = made;
                probe = made != null ? probeNext : null;
                probeW = nextW;
                probeH = nextH;
                if (probe != null) bright = lumOver(null) > 0.32f;
                shaders = null;
                if (made != null) {
                    shaders = new BitmapShader[made.length];
                    for (int i = 0; i < made.length; i++) shaders[i] = new BitmapShader(made[i], Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                }
                Glass.invalidateAll();
                if (done != null) done.run();
            });
        }, "horizon-glass").start();
    }

    // ---------- drawing ----------

    private static final String AGSL =
            "uniform shader w0; uniform shader w1;\n" +             // the two blur levels either side of g
            "uniform float2 origin; uniform float2 scl; uniform float2 size; uniform float radius;\n" +
            "uniform float2 wallAt; uniform float2 wallScale;\n" +  // screen to blurred-wallpaper pixels
            "uniform float mixA;\n" +
            "uniform float sat; uniform float3 tint; uniform float fill; uniform float inkLum; uniform float ratio; uniform float dim;\n" +
            "uniform float refr; uniform float band; uniform float edge; uniform float rimW; uniform float2 light;\n" +
            // linear light, close enough for the contrast floor (x^2.2 within 1%, no branches)
            "float lum(half3 c) { half3 l = pow(c, half3(2.2)); return 0.2126 * l.r + 0.7152 * l.g + 0.0722 * l.b; }\n" +
            "half4 main(float2 p) {\n" +
            "  float2 c = p - size * 0.5;\n" +
            "  float2 q = abs(c) - size * 0.5 + radius;\n" +
            "  float sd = min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;\n" +
            "  float inside = -sd;\n" +
            "  float2 n;\n" +                                       // outward normal of the rounded box
            "  if (q.x > 0.0 && q.y > 0.0) n = normalize(q) * sign(c);\n" +
            "  else if (q.x > q.y) n = float2(sign(c.x), 0.0); else n = float2(0.0, sign(c.y));\n" +
            "  float k = clamp(1.0 - inside / band, 0.0, 1.0); k = k * k;\n" +
            "  float2 s = (origin + (p - n * k * refr) * scl - wallAt) * wallScale;\n" + // the rim bends what is behind it inward
            "  half4 a = mix(w0.eval(s), w1.eval(s), mixA);\n" +
            "  a.rgb *= (1.0 - dim);\n" +
            "  float l = dot(a.rgb, half3(0.2126, 0.7152, 0.0722));\n" +
            "  a.rgb = clamp(mix(half3(l), a.rgb, sat), 0.0, 1.0);\n" +
            // the least tint that keeps the ink at 4.5:1 over this pixel (light ink: darken; dark ink: lighten)
            "  float lw = lum(a.rgb), lt = lum(half3(tint)), need = 0.0;\n" +
            "  if (inkLum > 0.5) { float t = (inkLum + 0.05) / ratio - 0.05; if (lw > t && lw > lt) need = (lw - t) / (lw - lt); }\n" +
            "  else { float t = ratio * (inkLum + 0.05) - 0.05; if (lw < t && lt > lw) need = (t - lw) / (lt - lw); }\n" +
            "  float f = clamp(max(fill, need + 0.03), 0.0, 1.0);\n" +
            // mixed in linear light, so the luminance the contrast floor counted on is the one shown
            "  a.rgb = pow(mix(pow(a.rgb, half3(2.2)), pow(half3(tint), half3(2.2)), f), half3(1.0 / 2.2));\n" +
            // edge light: a thin rim, brightest where it faces the light
            "  float rim = clamp(rimW - inside + 0.5, 0.0, 1.0) * step(0.0, inside);\n" +
            "  float face = 0.5 + 0.5 * dot(n, -light);\n" +
            "  a.rgb = mix(a.rgb, half3(1.0), rim * mix(0.08, edge, face * face));\n" +
            "  return half4(a.rgb, 1.0);\n" +
            "}\n";

    /** A surface's own shader and paint (uniforms differ per surface). */
    static final class Surface {
        final RuntimeShader shader;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        BitmapShader[] bound;
        int lo = -1;
        int lastX, lastY;
        float lastSx, lastSy;
        Surface() {
            shader = new RuntimeShader(AGSL);
            paint.setShader(shader);
        }
    }

    /** The surfaces that drew glass, by their view. */
    private static final java.util.WeakHashMap<View, Surface> drawn = new java.util.WeakHashMap<>();

    /**
     * Before each frame: a surface that moved or grew since it was drawn draws again in this same frame. Moving a
     * view does not redraw it by itself, so its glass would go on showing the wallpaper from where it was.
     */
    static boolean keepUp() {
        if (!drawn.isEmpty() && active()) for (java.util.Map.Entry<View, Surface> e : drawn.entrySet()) {
            View v = e.getKey();
            Surface s = e.getValue();
            if (v == null || !v.isShown()) continue;
            v.getLocationOnScreen(loc);
            if (loc[0] != s.lastX || loc[1] != s.lastY || v.getScaleX() != s.lastSx || v.getScaleY() != s.lastSy) v.invalidate();
        }
        return true;
    }

    static Surface surface() { return supported() ? new Surface() : null; }

    /**
     * Draws glass inside the path. box: the surface in the canvas's coordinates (the host view's own).
     * tint: the look's glass color; ink: the text color drawn on it (for the contrast floor).
     */
    static void draw(Canvas c, Path path, RectF box, View host, float radius, int tint, int ink, Surface s) { draw(c, path, box, host, radius, tint, ink, 4.5f, s); }

    /** ratio: the contrast the ink needs; more than 4.5 where a lighter shape sits on the glass under the text. */
    static void draw(Canvas c, Path path, RectF box, View host, float radius, int tint, int ink, float ratio, Surface s) {
        if (host != null) host.getLocationOnScreen(loc); else { loc[0] = 0; loc[1] = 0; }
        // host scale (a folder growing out of its icon): sample where the surface really is on screen
        float sx = host != null ? host.getScaleX() : 1f, sy = host != null ? host.getScaleY() : 1f;
        if (host != null) { // where it was drawn: keepUp() draws it again once it is somewhere else
            s.lastX = loc[0]; s.lastY = loc[1]; s.lastSx = sx; s.lastSy = sy;
            if (drawn.get(host) != s) drawn.put(host, s);
        }
        RuntimeShader sh = s.shader;
        float blur = blurDp(g), a;
        int lo = blur <= LEVELS_DP[1] ? 0 : 1;
        a = U.clamp((blur - LEVELS_DP[lo]) / (LEVELS_DP[lo + 1] - LEVELS_DP[lo]), 0f, 1f);
        if (s.bound != shaders || s.lo != lo) { // only the two levels either side of g are sampled
            s.bound = shaders;
            s.lo = lo;
            sh.setInputShader("w0", shaders[lo]);
            sh.setInputShader("w1", shaders[lo + 1]);
        }
        // where the wallpaper is on screen now (it moves with tilt and pages)
        sh.setFloatUniform("wallAt", Glass.dst.left, Glass.dst.top);
        sh.setFloatUniform("wallScale", levels[0].getWidth() / Glass.dst.width(), levels[0].getHeight() / Glass.dst.height());
        sh.setFloatUniform("origin", loc[0] + box.left * sx, loc[1] + box.top * sy);
        sh.setFloatUniform("scl", sx, sy);
        sh.setFloatUniform("size", box.width(), box.height());
        sh.setFloatUniform("radius", Math.min(radius, Math.min(box.width(), box.height()) / 2f));
        sh.setFloatUniform("mixA", a);
        sh.setFloatUniform("sat", 1.45f);
        sh.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f);
        float dim = bright ? 1f : 0f;
        sh.setFloatUniform("fill", 0.12f + g * 0.5f + dim * (1f - g) * 0.26f);
        sh.setFloatUniform("inkLum", lum(ink));
        sh.setFloatUniform("ratio", ratio);
        sh.setFloatUniform("dim", Glass.wallDim);
        boolean sheet = radius < 1f; // edge to edge (the app drawer): its edges are the screen's, so no rim there
        float refr = sheet ? 0f : (1f - g) * (1f - g) * U.dp(35);
        sh.setFloatUniform("refr", refr);
        sh.setFloatUniform("band", Math.max(1f, Math.min(U.dp(24), box.height() / 2f)));
        sh.setFloatUniform("edge", 0.62f - g * 0.34f);
        sh.setFloatUniform("rimW", sheet ? -2f : U.dp(1.4f));
        sh.setFloatUniform("light", lightX, lightY);
        int save = c.save();
        c.translate(box.left, box.top); // the shader works in the surface's own coordinates
        path.offset(-box.left, -box.top);
        c.drawPath(path, s.paint);
        path.offset(box.left, box.top);
        c.restoreToCount(save);
    }

    /**
     * The content layer's plain dark material (Now Playing): not glass, a little denser as the glass is frosted,
     * like the mock-up's cards. Redrawn with the glass when the slider moves.
     */
    static final class Material extends android.graphics.drawable.Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF b = new RectF(), on = new RectF();
        private final float radius;
        Material(float radiusPx) { radius = radiusPx; }
        @Override public void draw(Canvas c) {
            if (getCallback() instanceof View) Glass.track((View) getCallback());
            float a = 0.46f + g * 0.3f;
            b.set(getBounds());
            if (getCallback() instanceof View) { // over a light wallpaper: dense enough for white type at 4.5:1
                View v = (View) getCallback();
                v.getLocationOnScreen(loc);
                on.set(loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight());
                float lw = lumOver(on);
                if (lw > 0.183f) a = Math.max(a, (lw - 0.183f) / (lw - 0.012f) + 0.05f);
            }
            paint.setColor(U.alpha(0xff1c1d21, Math.min(1f, a)));
            c.drawPath(Sq.path(path, b, radius), paint);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** Relative luminance of a color (0 black, 1 white). */
    static float lum(int color) {
        return (float) (0.2126 * lin(Color.red(color) / 255.0) + 0.7152 * lin(Color.green(color) / 255.0) + 0.0722 * lin(Color.blue(color) / 255.0));
    }

    private static double lin(double c) { return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); }

    /** Box blur in place, horizontal then vertical, edges clamped. */
    private static void boxBlur(Bitmap b, int r) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h], out = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) {
            boolean horiz = pass == 0;
            int n = horiz ? h : w, len = horiz ? w : h, d = r * 2 + 1;
            for (int line = 0; line < n; line++) {
                int ra = 0, ga = 0, ba = 0;
                for (int k = -r; k <= r; k++) {
                    int c = px[idx(horiz, line, Math.max(0, Math.min(len - 1, k)), w)];
                    ra += (c >> 16) & 255; ga += (c >> 8) & 255; ba += c & 255;
                }
                for (int i = 0; i < len; i++) {
                    out[idx(horiz, line, i, w)] = 0xff000000 | ((ra / d) << 16) | ((ga / d) << 8) | (ba / d);
                    int add = px[idx(horiz, line, Math.min(len - 1, i + r + 1), w)];
                    int sub = px[idx(horiz, line, Math.max(0, i - r), w)];
                    ra += ((add >> 16) & 255) - ((sub >> 16) & 255);
                    ga += ((add >> 8) & 255) - ((sub >> 8) & 255);
                    ba += (add & 255) - (sub & 255);
                }
            }
            int[] t = px; px = out; out = t;
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static int idx(boolean horiz, int line, int i, int w) { return horiz ? line * w + i : i * w + line; }
}

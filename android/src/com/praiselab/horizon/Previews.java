package com.praiselab.horizon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.Html;
import android.webkit.WebResourceResponse;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Link previews for the stories on the page left of Home: the picture, summary, site name and site icon of a
 * Google News story, the way Discover shows them.
 *
 * A Google News link (news.google.com/rss/articles/ID) hides the publisher's address. Google's own article page
 * carries a signature for it, and Google's batchexecute endpoint trades ID + signature for the address. Then
 * the publisher page's head gives og:image, og:description and the icon.
 *
 * Many publishers refuse such a request, so the sections (Top stories, World...) come from Google News' own section
 * page first: one request gives the publisher's address, picture, summary, icon and the event for some 300 stories.
 *
 * Limits, on purpose (this is not a general fetcher, and Cloud's allowlist is untouched):
 * only Google News article links go in; https only, on every redirect; no cookies, credentials or personal
 * data in any request; short timeouts; byte caps (publisher pages are read only up to the end of head or
 * 400 KB); at most 3 previews at a time; at most 24 link lookups at once and then one every 12 seconds, however far
 * the list is scrolled, and none for 15 minutes after Google says too many requests; image
 * addresses must be https. Results are cached in memory and on disk for 3 days. Nothing new starts while
 * Horizon is in the background.
 */
final class Previews {
    interface Reply { void send(String json); }

    private static final Pattern GNEWS = Pattern.compile("^https://news\\.google\\.com/rss/articles/([A-Za-z0-9_-]{20,600})(\\?.*)?$");
    private static final String GOOGLE_UA = "Horizon/1.0 (Android)";
    // publishers turn away unknown clients, so their pages are asked for as a generic phone browser would
    private static final String WEB_UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";
    private static final long TTL = 3L * 24 * 3600 * 1000, FAIL_TTL = 30L * 60 * 1000;
    private static final int PAGE_CAP = 400 * 1024, GOOGLE_CAP = 2 * 1024 * 1024, IMAGE_CAP = 5 * 1024 * 1024;
    private static final long DISK_CAP = 40L * 1024 * 1024;

    private final File dir;
    private final Map<String, String> mem = Collections.synchronizedMap(new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 300; }
    });
    private final Map<String, Long> failedAt = Collections.synchronizedMap(new HashMap<>());
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final Semaphore images = new Semaphore(4);
    /** Google answered 429 (too many requests): no more link decoding until then. */
    private static volatile long googleQuietUntil;
    /** Link lookups Google can still be asked for (it says 429 after about 60 in a few minutes). */
    private static double tokens = 24;
    private static long tokensAt;
    /** Story ID to the publisher's address: a page that timed out is tried again without asking Google twice. */
    private final Map<String, String> urls = Collections.synchronizedMap(new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 300; }
    });
    private int running;
    private boolean paused;
    private int writes;

    private final Context ctx;

    /** A section's page is close to 1 MB: on mobile data it is fetched far less often. */
    private long sectionTtl() {
        android.net.ConnectivityManager cm = ctx.getSystemService(android.net.ConnectivityManager.class);
        return cm != null && cm.isActiveNetworkMetered() ? 3 * 3600_000L : SECTION_TTL;
    }

    Previews(Context c) {
        ctx = c.getApplicationContext();
        dir = new File(c.getCacheDir(), "previews");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
    }

    /** The story's preview as JSON {url, image, description, siteName, icon}, or null; reply on a worker thread. */
    void preview(String gnewsUrl, Reply reply) {
        Matcher m = gnewsUrl == null ? null : GNEWS.matcher(gnewsUrl);
        if (m == null || !m.matches()) { reply.send(null); return; }
        String id = m.group(1);
        String hit = mem.get(id);
        if (hit != null) { reply.send(hit); return; }
        Long failed = failedAt.get(id);
        if (failed != null && System.currentTimeMillis() - failed < FAIL_TTL) { reply.send(null); return; }
        enqueue(() -> {
            String json = readCache(id);
            if (json == null) {
                json = fetch(id);
                if (json == RETRY) { reply.send(RETRY); return; } // offline or Google's pause: not this story's fault
                if (json != null) writeCache(id, json);
                else failedAt.put(id, System.currentTimeMillis());
            }
            if (json != null) mem.put(id, json);
            reply.send(json);
        });
    }

    private static final java.util.Map<String, Long> sectionAt = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long SECTION_TTL = 20 * 60_000L;
    private static final Object SECTION = new Object();

    /** The stories of a section as a JSON array, or null; at most one request per section every 20 minutes. */
    void section(String topic, Reply reply) {
        if (topic == null || !topic.matches("top|[A-Z]{3,20}")) { reply.send(null); return; }
        enqueue(() -> {
            String out = null;
            try { synchronized (SECTION) { // one after another
                File f = new File(dir, "s2_" + topic);
                long age = System.currentTimeMillis() - f.lastModified();
                boolean have = f.exists() && age < TTL;
                Long tried = sectionAt.get(topic);
                boolean ask = !(have && age < sectionTtl()) && (tried == null || System.currentTimeMillis() - tried > 3 * 60_000L)
                        && System.currentTimeMillis() > googleQuietUntil;
                if (ask) {
                    sectionAt.put(topic, System.currentTimeMillis());
                    try {
                        String at = "top".equals(topic) ? "topics/CAAqJggKIiBDQkFTRWdvSUwyMHZNRFZxYUdjU0FtVnVHZ0pWVXlnQVAB" : "headlines/section/topic/" + topic;
                        Page p = get("https://news.google.com/" + at + "?hl=en-US&gl=US&ceid=US:en", "GET", null, null, WEB_UA, SECTION_CAP, null, false, true);
                        out = stories(p.bytes);
                        if (out != null) {
                            File part = new File(dir, "s2_" + topic + ".part");
                            try (FileOutputStream o = new FileOutputStream(part)) { o.write(out.getBytes(StandardCharsets.UTF_8)); }
                            //noinspection ResultOfMethodCallIgnored
                            part.renameTo(f);
                            written();
                        }
                    } catch (Throwable ignored) { out = null; } // the feed and the single lookups still work
                }
                if (out == null && have) try { out = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (Exception ignored) { }
            } } catch (Throwable t) { android.util.Log.w("Horizon", "stories section", t); } // the page always hears back
            reply.send(out);
        });
    }

    private static final int SECTION_CAP = 9 * 1024 * 1024;

    /** Reads the stories out of the page's data block. Any other shape of page gives null. */
    static String stories(byte[] page) throws Exception {
        byte[] mark = "AF_initDataCallback({key:".getBytes(StandardCharsets.US_ASCII), end = "</script>".getBytes(StandardCharsets.US_ASCII);
        int best = -1, size = 0;
        for (int i = indexOf(page, mark, 0); i >= 0; i = indexOf(page, mark, i + mark.length)) {
            int e = indexOf(page, end, i);
            if (e < 0) e = page.length;
            if (e - i > size) { size = e - i; best = i; }
        }
        if (best < 0) return null;
        String s = new String(page, best, size, StandardCharsets.UTF_8);
        int d = s.indexOf("data:");
        if (d < 0) return null;
        Object root = new org.json.JSONTokener(s.substring(d + 5)).nextValue();
        org.json.JSONArray out = new org.json.JSONArray();
        if (root instanceof org.json.JSONArray) collect((org.json.JSONArray) root, out, 0);
        return out.length() == 0 ? null : out.toString();
    }

    private static void collect(org.json.JSONArray n, org.json.JSONArray out, int depth) {
        if (depth > 40 || out.length() >= 320) return;
        org.json.JSONArray id = n.length() > 11 && n.optInt(0) == 13 ? n.optJSONArray(1) : null;
        if (id != null && id.optString(1).matches("[A-Za-z0-9_-]{20,600}") && n.opt(2) instanceof String) {
            try {
                org.json.JSONArray at = n.optJSONArray(4), pics = n.optJSONArray(8), pic = pics == null ? null : pics.optJSONArray(0), pub = n.optJSONArray(10), ev = n.optJSONArray(11);
                String url = n.optString(6);
                if (!url.startsWith("https://") || pub == null) return;
                JSONObject o = new JSONObject().put("id", id.optString(1)).put("title", n.optString(2)).put("url", url).put("src", pub.optString(2)).put("at", at == null ? 0 : at.optLong(0) * 1000L);
                if (n.opt(3) instanceof String) o.put("description", clip(n.optString(3), 240));
                org.json.JSONArray ic = pub.optJSONArray(3);
                if (ic != null && ic.optString(0).startsWith("https://")) o.put("icon", ic.optString(0));
                if (pic != null && pic.optString(0).matches("api/attachments/[A-Za-z0-9_-]+")) {
                    int w = Math.min(1080, Math.max(1, pic.optInt(2))), h = Math.max(1, Math.round(pic.optInt(3) * (w / (float) Math.max(1, pic.optInt(2)))));
                    String kept = "https://news.google.com/" + pic.optString(0) + "=-w" + w + "-h" + h + "-p-df", own = pic.optString(13);
                    boolean good = own.startsWith("https://"); // the publisher's is larger; Google's copy when it is refused
                    o.put("image", good ? own : kept);
                    if (good) o.put("alt", kept);
                }
                org.json.JSONArray e = ev == null ? null : ev.optJSONArray(0), eid = e == null ? null : e.optJSONArray(1);
                if (eid != null && eid.opt(1) instanceof String && e.opt(2) instanceof String) o.put("ev", eid.optString(1)).put("evt", e.optString(2));
                out.put(o);
            } catch (org.json.JSONException ignored) { }
            return;
        }
        for (int i = 0; i < n.length(); i++) if (n.opt(i) instanceof org.json.JSONArray) collect(n.optJSONArray(i), out, depth + 1);
    }

    /** Horizon went to the background: queued previews are dropped (the page asks again when it is back). */
    synchronized void pause() { paused = true; queue.clear(); }
    synchronized void resume() { paused = false; }

    private synchronized void enqueue(Runnable r) {
        if (paused) return;
        queue.add(r);
        pump();
    }

    private synchronized void pump() {
        while (running < 3 && !queue.isEmpty()) {
            Runnable r = queue.poll();
            running++;
            Thread t = new Thread(() -> {
                try { r.run(); } catch (Throwable ignored) { }
                synchronized (Previews.this) { running--; pump(); }
            }, "horizon-preview");
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        }
    }

    // ---------- fetching ----------

    /** The answer for a preview that could not be tried properly (no connection, Google's pause): ask again later. */
    static final String RETRY = "{\"retry\":true}";

    private static synchronized boolean mayAsk() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (tokensAt > 0) tokens = Math.min(24, tokens + (now - tokensAt) / 12_000.0);
        tokensAt = now;
        if (tokens < 1) return false;
        tokens--;
        return true;
    }

    private String fetch(String id) {
        try {
            String url = urls.get(id);
            if (url == null) {
                if (System.currentTimeMillis() < googleQuietUntil || !mayAsk()) return RETRY;
                url = publisherUrl(id);
                if (url == null) return null;
                urls.put(id, url);
            }
            Page p;
            try { p = get(url, "GET", null, null, WEB_UA, PAGE_CAP, "</head>", false); }
            catch (java.io.IOException e) { throw e; }
            catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                if (!m.startsWith("HTTP 4") || m.equals("HTTP 429")) throw e;
                // the publisher turns previews away: still its address, and its icon for the text card
                return new JSONObject().put("url", url).put("icon", https(url, "/favicon.ico")).toString();
            }
            String head = p.body;
            int end = head.toLowerCase(java.util.Locale.ROOT).indexOf("</head>");
            if (end > 0) head = head.substring(0, end);
            JSONObject o = new JSONObject().put("url", p.url);
            String img = https(p.url, meta(head, "og:image:secure_url", "og:image", "twitter:image", "twitter:image:src"));
            if (img != null) o.put("image", img);
            String d = meta(head, "og:description", "description", "twitter:description");
            if (d != null) o.put("description", clip(d, 300));
            String site = meta(head, "og:site_name", "application-name");
            if (site != null) o.put("siteName", clip(site, 60));
            String icon = icon(head, p.url);
            if (icon != null) o.put("icon", icon);
            return o.toString();
        } catch (java.io.IOException e) {
            return RETRY; // no connection, a timeout: try this story again later
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            return m.equals("HTTP 429") || m.startsWith("HTTP 5") ? RETRY : null;
        }
    }

    /** Google News article ID to the publisher's address (https only), or null. */
    private String publisherUrl(String id) throws Exception {
        Page art = get("https://news.google.com/rss/articles/" + id + "?hl=en-US&gl=US&ceid=US:en", "GET", null, null,
                GOOGLE_UA, GOOGLE_CAP, "data-n-a-sg=\"", false);
        Matcher sg = Pattern.compile("data-n-a-sg=\"([^\"]+)\"").matcher(art.body);
        Matcher ts = Pattern.compile("data-n-a-ts=\"([0-9]+)\"").matcher(art.body);
        if (!sg.find() || !ts.find()) return null;
        String inner = "[\"garturlreq\",[[\"X\",\"X\",[\"X\",\"X\"],null,null,1,1,\"US:en\",null,1,null,null,null,null,null,0,1],"
                + "\"X\",\"X\",1,[1,1,1],1,1,null,0,0,null,0]," + JSONObject.quote(id) + "," + ts.group(1) + "," + JSONObject.quote(sg.group(1)) + "]";
        String freq = "[[[\"Fbv4je\"," + JSONObject.quote(inner) + ",null,\"generic\"]]]";
        Page r = get("https://news.google.com/_/DotsSplashUi/data/batchexecute", "POST", "f.req=" + Uri.encode(freq),
                "application/x-www-form-urlencoded;charset=UTF-8", GOOGLE_UA, 128 * 1024, null, false);
        Matcher u = Pattern.compile("garturlres\\\\\",\\\\\"(.*?)\\\\\"").matcher(r.body);
        if (!u.find()) return null;
        String url = new JSONObject("{\"u\":\"" + u.group(1) + "\"}").getString("u"); // unescape \\u003d and friends
        return url.startsWith("https://") ? url : null;
    }

    private static final class Page { String url, body; byte[] bytes; String type; }

    /**
     * One request: https on every hop (redirects followed by hand, at most 5), no cookies or caches, short timeouts.
     * Reads until cap bytes, or a little past stop when it appears. An image over the cap is refused, not cut.
     */
    private static Page get(String url, String method, String body, String type, String ua, int cap, String stop, boolean image) throws Exception {
        return get(url, method, body, type, ua, cap, stop, image, false);
    }

    private static Page get(String url, String method, String body, String type, String ua, int cap, String stop, boolean image, boolean raw) throws Exception {
        for (int hop = 0; hop < 6; hop++) {
            if (!url.startsWith("https://")) throw new Exception("not https");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", image ? "image/*" : "text/html,application/xhtml+xml,*/*;q=0.8");
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9"); // the feed's own locale, the same for everyone
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new Exception("redirect without location");
                url = new URL(new URL(url), loc).toString();
                if (code == 303) { method = "GET"; body = null; }
                continue;
            }
            if (code == 429 && url.startsWith("https://news.google.com/")) googleQuietUntil = System.currentTimeMillis() + 15 * 60_000L; // back off, don't hammer
            if (code >= 400) { c.disconnect(); throw new Exception("HTTP " + code); }
            if (image && c.getContentLengthLong() > cap) { c.disconnect(); throw new Exception("too big"); }
            Page p = new Page();
            p.url = c.getURL().toString();
            p.type = c.getContentType();
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                byte[] marker = stop == null ? null : stop.getBytes(StandardCharsets.US_ASCII);
                byte[] tail = new byte[0];
                boolean found = false;
                int n;
                while (out.size() < cap && (n = in.read(buf, 0, Math.min(buf.length, cap - out.size()))) > 0) {
                    out.write(buf, 0, n);
                    if (found) break; // one more chunk after the marker, so the value after it is complete
                    if (marker != null) {
                        byte[] win = new byte[tail.length + n];
                        System.arraycopy(tail, 0, win, 0, tail.length);
                        System.arraycopy(buf, 0, win, tail.length, n);
                        if (indexOf(win, marker) >= 0) found = true;
                        tail = java.util.Arrays.copyOfRange(win, Math.max(0, win.length - marker.length), win.length);
                    }
                }
                if (image && in.read() != -1) throw new Exception("too big");
                p.bytes = out.toByteArray();
            } finally { c.disconnect(); }
            p.body = image || raw ? null : new String(p.bytes, StandardCharsets.UTF_8);
            return p;
        }
        throw new Exception("too many redirects");
    }

    private static int indexOf(byte[] b, byte[] m) { return indexOf(b, m, 0); }

    private static int indexOf(byte[] b, byte[] m, int from) {
        outer:
        for (int i = from; i <= b.length - m.length; i++) {
            for (int j = 0; j < m.length; j++) if (b[i + j] != m[j]) continue outer;
            return i;
        }
        return -1;
    }

    // ---------- reading the head ----------

    private static String meta(String head, String... names) {
        for (String n : names) {
            String q = Pattern.quote(n);
            Pattern a = Pattern.compile("<meta[^>]+(?:property|name)\\s*=\\s*[\"']" + q + "[\"'][^>]*content\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
            Pattern a2 = Pattern.compile("<meta[^>]+(?:property|name)\\s*=\\s*[\"']" + q + "[\"'][^>]*content\\s*=\\s*'([^']*)'", Pattern.CASE_INSENSITIVE);
            Pattern b = Pattern.compile("<meta[^>]+content\\s*=\\s*\"([^\"]*)\"[^>]*(?:property|name)\\s*=\\s*[\"']" + q + "[\"']", Pattern.CASE_INSENSITIVE);
            for (Pattern p : new Pattern[]{a, a2, b}) {
                Matcher m = p.matcher(head);
                if (m.find()) {
                    String v = unescape(m.group(1)).trim();
                    if (!v.isEmpty()) return v;
                }
            }
        }
        return null;
    }

    /** The site's own icon: apple-touch-icon, then a PNG/ICO icon link, then /favicon.ico. */
    private static String icon(String head, String base) {
        String best = null;
        int bestRank = 0;
        Matcher m = Pattern.compile("<link[^>]+>", Pattern.CASE_INSENSITIVE).matcher(head);
        while (m.find()) {
            String tag = m.group();
            Matcher rel = Pattern.compile("rel\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(tag);
            Matcher href = Pattern.compile("href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(tag);
            if (!rel.find() || !href.find()) continue;
            String r = rel.group(1).toLowerCase(java.util.Locale.ROOT), h = unescape(href.group(1));
            if (h.toLowerCase(java.util.Locale.ROOT).endsWith(".svg")) continue; // can't be drawn as a bitmap
            int rank = r.contains("apple-touch-icon") ? 3 : r.equals("icon") || r.equals("shortcut icon") ? 2 : 0;
            if (rank > bestRank) { bestRank = rank; best = h; }
        }
        String u = https(base, best);
        if (u != null) return u;
        try { return https(base, "/favicon.ico"); } catch (Exception e) { return null; }
    }

    /** Resolves against base; only https addresses come back. */
    private static String https(String base, String href) {
        if (href == null || href.isEmpty() || href.startsWith("data:")) return null;
        try {
            String u = new URL(new URL(base), href).toString();
            return u.startsWith("https://") ? u : null;
        } catch (Exception e) { return null; }
    }

    private static String unescape(String s) {
        return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString();
    }

    private static String clip(String s, int n) {
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() <= n ? s : s.substring(0, n - 1).trim() + "\u2026";
    }

    // ---------- pictures for the page (https://horizon.app/img?u=...&w=...) ----------

    /**
     * Fetches an https picture under the same rules, scales it down to w pixels wide (so the page never holds
     * a full-size photo) and caches the result. Runs on WebView's network threads, never the main thread.
     */
    WebResourceResponse image(Uri req) {
        String u = req.getQueryParameter("u");
        int w;
        try { w = Math.max(32, Math.min(1080, Integer.parseInt(req.getQueryParameter("w")))); } catch (Exception e) { w = 720; }
        if (u == null || !u.startsWith("https://")) return error();
        File f = new File(dir, "img_" + sha1(u + "|" + w));
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < TTL) return ok(f);
        synchronized (this) { if (paused) return error(); }
        try {
            images.acquire();
            try {
                byte[] out = picture(u, w);
                String alt = req.getQueryParameter("a"); // Google's copy, for a publisher that refuses
                if (out == null && alt != null && alt.startsWith("https://news.google.com/api/attachments/")) out = picture(alt, w);
                if (out == null) return error();
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(out); }
                written();
                return new WebResourceResponse(out.length > 1 && (out[0] & 0xff) == 0x89 ? "image/png" : "image/jpeg", null,
                        new ByteArrayInputStream(out));
            } finally { images.release(); }
        } catch (Exception e) {
            return error();
        }
    }

    private static byte[] picture(String u, int w) {
        try {
            Page p = get(u, "GET", null, null, WEB_UA, IMAGE_CAP, null, true);
            return p.type != null && !p.type.startsWith("image/") ? null : scale(p.bytes, w);
        } catch (Exception e) { return null; }
    }

    private static byte[] scale(byte[] data, int w) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= w) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (b == null) return null;
        if (b.getWidth() > w) {
            Bitmap s = Bitmap.createScaledBitmap(b, w, Math.max(1, Math.round(b.getHeight() * (w / (float) b.getWidth()))), true);
            if (s != b) b.recycle();
            b = s;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean alpha = b.hasAlpha() && w <= 192; // site icons keep their transparency; photos become JPEG
        b.compress(alpha ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 82, out);
        b.recycle();
        return out.toByteArray();
    }

    private static WebResourceResponse ok(File f) {
        try {
            byte[] head = new byte[1];
            try (FileInputStream in = new FileInputStream(f)) { if (in.read(head) != 1) return error(); }
            return new WebResourceResponse((head[0] & 0xff) == 0x89 ? "image/png" : "image/jpeg", null, new FileInputStream(f));
        } catch (Exception e) { return error(); }
    }

    private static WebResourceResponse error() {
        // "no content": the page's picture fails quietly and the card shows text only (a 404 is logged as a console error)
        return new WebResourceResponse("text/plain", "utf-8", 204, "No Content", null, new ByteArrayInputStream(new byte[0]));
    }

    // ---------- disk cache ----------

    private String readCache(String id) {
        File f = new File(dir, "p_" + sha1(id));
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > TTL) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 16384)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : null;
        } catch (Exception e) { return null; }
    }

    private void writeCache(String id, String json) {
        try (FileOutputStream o = new FileOutputStream(new File(dir, "p_" + sha1(id)))) {
            o.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
        written();
    }

    /** Every so often: drop expired files, then the oldest until the cache is under 40 MB. */
    private void written() {
        synchronized (this) { if (++writes % 25 != 0) return; }
        File[] fs = dir.listFiles();
        if (fs == null) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long total = 0;
        for (File f : fs) total += f.length();
        long now = System.currentTimeMillis();
        for (File f : fs) {
            if (now - f.lastModified() > TTL || total > DISK_CAP) {
                total -= f.length();
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    private static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(java.util.Locale.ROOT, "%02x", x));
            return b.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }
}

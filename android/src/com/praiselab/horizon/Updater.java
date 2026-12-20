package com.praiselab.horizon;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Handler;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates, the same way MoreTube does them: Horizon asks GitHub (chahatdeep/my-apps) for the newest version,
 * downloads it into an install session and hands it to Android's own installer, which asks "Update this app?".
 */
final class Updater {
    static final String MANIFEST = "https://raw.githubusercontent.com/chahatdeep/my-apps/main/horizon/version.json";
    static final String PAGES = "https://chahatdeep.github.io/my-apps/horizon/version.json";
    /** Play Protect stopped it: the website's copy installs the same update (with "Install anyway"). */
    static final String BLOCKED = "Play Protect blocked the update. Get it from the website instead.";
    static final String RELEASES = "https://github.com/chahatdeep/my-apps/releases/download/";
    static final String SITE = "https://chahatdeep.github.io/my-apps/";
    static final String ACTION_STATUS = "com.praiselab.horizon.UPDATE_STATUS";

    /** Test builds only (build.ps1 -TestUpdates): read the version file from, and accept APKs from, this base. */
    private static final String TEST = BuildInfo.TEST_BASE;

    static final class Info {
        int code;
        String name, apk, notes;
    }

    interface Checked { void done(Info newest, String error); }
    interface Progress { void at(int percent); }
    interface Finished { void done(String error); }

    static long installed(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
        catch (Exception e) { return 0; }
    }

    static String installedName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    /** An update is only ever one of the project's own GitHub releases. */
    static boolean trusted(String apk) {
        if (TEST != null) return apk.startsWith(TEST);
        return apk.startsWith(RELEASES);
    }

    /** Fetches the newest version's details (off the main thread; the answer comes back on it). */
    static void check(Handler main, Checked cb) {
        new Thread(() -> {
            try {
                // raw.githubusercontent.com caches for ~5 minutes; GitHub Pages updates right away. Newest wins.
                Info i = null;
                String[] from = TEST != null ? new String[]{TEST + "version.json"} : new String[]{PAGES, MANIFEST};
                for (String url : from) {
                    try {
                        HttpURLConnection h = open(url + "?t=" + System.currentTimeMillis());
                        ByteArrayOutputStream b = new ByteArrayOutputStream();
                        try (InputStream in = h.getInputStream()) { copy(in, b, -1, null); }
                        JSONObject j = new JSONObject(b.toString("UTF-8"));
                        Info n = new Info();
                        n.code = j.getInt("versionCode");
                        n.name = j.optString("versionName", String.valueOf(n.code));
                        n.apk = j.getString("apk");
                        if (!trusted(n.apk)) continue;
                        n.notes = j.optString("notes", "");
                        if (i == null || n.code > i.code) i = n;
                    } catch (Exception ignored) { }
                }
                if (i == null) throw new java.io.IOException("no manifest");
                final Info newest = i;
                main.post(() -> cb.done(newest, null));
            } catch (Exception e) {
                android.util.Log.w("HorizonUpdate", "check failed: " + e);
                main.post(() -> cb.done(null, "Couldn't reach the update server"));
            }
        }, "update-check").start();
    }

    /** Downloads the APK straight into an install session, then asks Android to install it. */
    static void install(Context ctx, Info info, Handler main, Progress progress, Finished finished) {
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            int id = -1;
            try {
                if (!trusted(info.apk)) throw new Exception("untrusted");
                HttpURLConnection h = open(info.apk);
                long total = h.getContentLengthLong();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(app.getPackageName());
                if (total > 0) sp.setSize(total);
                id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("base.apk", 0, total)) {
                        copy(in, out, total, p -> main.post(() -> progress.at(p)));
                        s.fsync(out);
                    }
                    final int sid = id;
                    listen(app, sid, finished); // before commit: Android can answer within milliseconds
                    // if Android never answers (no confirmation, no result), don't sit on "Installing..." forever
                    main.postDelayed(() -> {
                        if (pendingId != sid || confirmShownAt != 0) return;
                        try { pi.abandonSession(sid); } catch (Exception ignored) { }
                        finish(app, "Android didn't respond. Try again.", false);
                    }, 60000);
                    Intent i = new Intent(ACTION_STATUS).setPackage(app.getPackageName());
                    PendingIntent pend = statusActivity != null
                            // straight to the visible Home screen: arrives in onNewIntent, and opens the confirmation from there
                            // (newer Android silently drops a confirmation started from the background)
                            ? PendingIntent.getActivity(app, id, new Intent(app, statusActivity).setAction(ACTION_STATUS), PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                            : PendingIntent.getBroadcast(app, id, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    s.commit(pend.getIntentSender());
                }
            } catch (Exception e) {
                android.util.Log.w("HorizonUpdate", "download failed", e);
                if (id >= 0) try { pi.abandonSession(id); } catch (Exception ignored) { }
                main.post(() -> finished.done("Download failed. Check your connection and try again."));
            }
        }, "update-download").start();
    }

    /** Set by the screen showing the update: Android's confirmation is opened from there (a visible activity). */
    static java.util.function.Consumer<Intent> onConfirm;
    /** If set, Android reports the install's progress to this activity (onNewIntent -> handle) instead of a broadcast. */
    static Class<?> statusActivity;
    private static Context appCtx;
    private static int pendingId = -1;
    private static Finished pendingDone;
    private static BroadcastReceiver pendingReceiver;
    private static long confirmShownAt;

    static boolean busy() { return pendingId >= 0; }

    /** The screen opened Android's confirmation itself. */
    static void confirmShown() { confirmShownAt = System.currentTimeMillis(); }

    /** Call from onResume: an install still waiting after the confirmation went away is treated as cancelled. */
    static void resumed(Context ctx, Handler main, java.util.function.BooleanSupplier inFront) {
        if (pendingId < 0 || confirmShownAt == 0) return;
        if (System.currentTimeMillis() - confirmShownAt < 1500) return; // the confirmation is only just opening
        final int id = pendingId;
        main.postDelayed(() -> {
            if (pendingId != id) return; // finished meanwhile
            if (!inFront.getAsBoolean()) return; // the confirmation (or something else) is on top: still deciding
            Context app = ctx.getApplicationContext();
            try { app.getPackageManager().getPackageInstaller().abandonSession(id); } catch (Exception ignored) { }
            finish(app, "Update cancelled", true);
        }, 4000);
    }

    private static void finish(Context app, String err, boolean cancelled) {
        Finished f = pendingDone;
        if (pendingReceiver != null) try { app.unregisterReceiver(pendingReceiver); } catch (Exception ignored) { }
        pendingReceiver = null; pendingDone = null; pendingId = -1; confirmShownAt = 0; onConfirm = null;
        if (f != null) f.done(err);
    }

    private static void listen(Context app, int sessionId, Finished finished) {
        pendingId = sessionId;
        pendingDone = finished;
        confirmShownAt = 0;
        appCtx = app;
        if (statusActivity != null) return; // answers come through handle()
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { handle(c, i); }
        };
        pendingReceiver = r;
        app.registerReceiver(r, new IntentFilter(ACTION_STATUS), Context.RECEIVER_NOT_EXPORTED);
    }

    /** Android's answer about the install (from the receiver, or the activity's onNewIntent). Returns true if it was one. */
    static boolean handle(Context c, Intent i) {
        if (i == null || !ACTION_STATUS.equals(i.getAction())) return false;
        Context app = appCtx != null ? appCtx : c.getApplicationContext();
        int sessionId = pendingId;
        if (sessionId < 0 || i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) return true;
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @SuppressWarnings("deprecation") Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                if (onConfirm != null) { onConfirm.accept(confirm); return true; }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { c.startActivity(confirm); confirmShownAt = System.currentTimeMillis(); }
                catch (Exception e) { finish(app, "Couldn't open Android's installer", false); }
            }
            return true;
        }
        String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_SUCCESS) finish(app, null, false);
        else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) finish(app, "Update cancelled", true);
        else if (status == PackageInstaller.STATUS_FAILURE_BLOCKED || (msg != null && msg.toLowerCase(java.util.Locale.ROOT).contains("verif")))
            finish(app, BLOCKED, false);
        else finish(app, "Couldn't install the update", false);
        return true;
    }

    private static HttpURLConnection open(String url) throws Exception {
        // GitHub download links redirect (github.com -> objects.githubusercontent.com): follow them by hand,
        // and only ever over https
        for (int hops = 0; hops < 6; hops++) {
            if (!url.startsWith("https://") && !(TEST != null && url.startsWith(TEST))) throw new Exception("not https");
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(20000);
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            h.setRequestProperty("User-Agent", "Horizon-updater");
            int code = h.getResponseCode();
            if (code >= 300 && code < 400 && h.getHeaderField("Location") != null) { url = new URL(new URL(url), h.getHeaderField("Location")).toString(); h.disconnect(); continue; }
            if (code != 200) throw new Exception("HTTP " + code);
            return h;
        }
        throw new Exception("too many redirects");
    }

    private static void copy(InputStream in, OutputStream out, long total, Progress p) throws Exception {
        byte[] buf = new byte[64 * 1024];
        long done = 0;
        int last = -1, n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            done += n;
            if (p != null && total > 0) {
                int pct = (int) (done * 100 / total);
                if (pct != last) { last = pct; p.at(pct); }
            }
        }
    }
}

package com.praiselab.horizon;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Home's side of updates: checks GitHub when Horizon starts and about hourly after that, offers a newer
 * version in a card on Home, downloads and installs it (see Updater), and shows "What's new" once afterwards.
 */
final class Updates {
    private static final long CHECK_EVERY = 3600_000L, LATER = 24 * 3600_000L;
    private final Launcher l;
    /** Kept apart from the launcher settings, so update bookkeeping never makes Home rebuild. */
    private final SharedPreferences sp;
    private boolean updating;
    /** The offer card while it is on screen. */
    private View offerCard;

    Updates(Launcher l) {
        this.l = l;
        sp = l.getSharedPreferences("updates", android.content.Context.MODE_PRIVATE);
    }

    /** At start: once Home has settled, always check (and show What's new if Horizon was just updated). */
    void started() {
        sp.edit().putLong("checked", 0).apply(); // a fresh start always checks (whichever of these runs first)
        l.handler().postDelayed(() -> {
            if (!whatsNewFromDownload()) check(false, null);
        }, 2500); // (before the first resume check, at 3 s)
    }

    /** On every return to Home: Android's confirmation may have been dismissed; check again if an hour has passed. */
    void resumed() {
        Updater.resumed(l, l.handler(), l::isResumedNow);
        l.handler().postDelayed(() -> { if (l.isResumedNow() && !updating && !offering()) check(false, null); }, 3000);
    }

    /**
     * Asks GitHub for the newest Horizon. asked = from Settings: always checks, always shows an offer.
     * status, if given, hears a one-line result.
     */
    void check(boolean asked, java.util.function.Consumer<String> status) {
        long now = System.currentTimeMillis();
        if (!asked && now - sp.getLong("checked", 0) < CHECK_EVERY) return;
        sp.edit().putLong("checked", now).apply();
        Updater.check(l.handler(), (info, err) -> {
            if (l.isFinishing() || l.isDestroyed()) return;
            if (info == null) { if (status != null) status.accept(err); return; }
            if (info.code <= Updater.installed(l)) {
                if (status != null) status.accept("Horizon " + Updater.installedName(l) + " · you're up to date");
                if (!asked) maybeWhatsNew(info.code, info.notes);
                return;
            }
            if (!asked && now < sp.getLong("later" + info.code, 0)) return;
            if (status != null) status.accept("Horizon " + info.name + " is available");
            if (!asked && !l.quiet()) { sp.edit().putLong("checked", 0).apply(); return; } // busy on Home: ask next time
            offer(info);
        });
    }

    // ---------- What's new ----------

    /** After an update installed from Home: the notes were saved when it was downloaded. */
    private boolean whatsNewFromDownload() {
        int mine = (int) Updater.installed(l);
        if (sp.getInt("dlCode", 0) != mine) return false;
        return maybeWhatsNew(mine, sp.getString("dlNotes", ""));
    }

    /** Once per version, right after an update (never on a first install). */
    private boolean maybeWhatsNew(int code, String notes) {
        int mine = (int) Updater.installed(l);
        if (code != mine || sp.getInt("seen", 0) == mine) return false;
        boolean fresh = false;
        try {
            android.content.pm.PackageInfo pi = l.getPackageManager().getPackageInfo(l.getPackageName(), 0);
            fresh = pi.firstInstallTime == pi.lastUpdateTime;
        } catch (Exception ignored) { }
        if (fresh || notes == null || notes.isEmpty()) { sp.edit().putInt("seen", mine).apply(); return false; }
        if (!l.quiet()) return false; // next time Home is idle
        sp.edit().putInt("seen", mine).apply();
        U.Pal p = l.pal;
        LinearLayout card = card("What's new", "Horizon " + Updater.installedName(l));
        card.addView(notes(notes, p));
        LinearLayout row = buttons();
        row.addView(button("Got it", true, v -> l.closeSheet()), weight());
        card.addView(row);
        show(card);
        return true;
    }

    // ---------- the offer ----------

    private void offer(Updater.Info info) {
        if (updating && offerCard != null) { // on its way already: the same card again, with its progress (a new one had a dead button)
            View scrim = (View) offerCard.getParent();
            if (offering() || scrim == null) return;
            if (scrim.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) scrim.getParent()).removeView(scrim);
            scrim.setAlpha(1f);
            offerCard.setAlpha(1f);
            offerCard.setScaleX(1f);
            offerCard.setScaleY(1f);
            offerCard.setTranslationY(0);
            l.showSheet(scrim);
            return;
        }
        U.Pal p = l.pal;
        LinearLayout card = card("Update available", "Horizon " + info.name + " is ready (you have " + Updater.installedName(l) + ")");
        if (info.notes != null && !info.notes.isEmpty()) card.addView(notes(info.notes, p));
        ProgressBar bar = new ProgressBar(l, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(p.accent));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(U.alpha(p.fg, 0.2f)));
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(6));
        bl.setMargins(U.dp(6), U.dp(14), U.dp(6), 0);
        card.addView(bar, bl);
        TextView state = U.text(l, 13.5f, p.fg2, U.REGULAR);
        state.setPadding(U.dp(6), U.dp(8), U.dp(6), 0);
        state.setVisibility(View.GONE);
        card.addView(state);

        LinearLayout row = buttons();
        TextView later = button("Later", false, v -> {
            sp.edit().putLong("later" + info.code, System.currentTimeMillis() + LATER).apply();
            l.closeSheet();
        });
        TextView get = button("Download", true, null);
        View.OnClickListener[] download = new View.OnClickListener[1];
        download[0] = v -> {
            if (updating) return;
            updating = true;
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            sp.edit().putInt("dlCode", info.code).putString("dlNotes", info.notes == null ? "" : info.notes).apply();
            get.setText("Downloading…");
            get.setAlpha(0.6f);
            later.setVisibility(View.GONE);
            state.setVisibility(View.GONE);
            bar.setVisibility(View.VISIBLE);
            bar.setProgress(0);
            // Android's "Update this app?" confirmation: opened from Home, and a tap on Install opens it again
            Updater.statusActivity = Launcher.class;
            Updater.onConfirm = confirm -> {
                get.setText("Install");
                get.setAlpha(1f);
                get.setOnClickListener(w -> { try { l.startActivity(confirm); Updater.confirmShown(); } catch (Exception ignored) { } });
                try { l.startActivity(confirm); Updater.confirmShown(); } catch (Exception ignored) { }
            };
            Updater.install(l, info, l.handler(), pct -> {
                bar.setProgress(pct);
                if (pct >= 100) get.setText("Installing…");
            }, err -> {
                updating = false;
                if (err == null) return; // installed: Android restarts Horizon on the new version
                bar.setVisibility(View.GONE);
                get.setAlpha(1f);
                later.setVisibility(View.VISIBLE);
                if (Updater.BLOCKED.equals(err)) {
                    get.setText("Open website");
                    get.setOnClickListener(w -> { l.closeSheet(); l.startSafely(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Updater.SITE))); });
                } else { get.setText("Try again"); get.setOnClickListener(download[0]); }
                state.setText(err);
                state.setVisibility(View.VISIBLE);
                if (!get.isAttachedToWindow()) U.toast(l, err); // the card was closed meanwhile
            });
        };
        get.setOnClickListener(download[0]);
        LinearLayout.LayoutParams l1 = weight();
        l1.rightMargin = U.dp(10);
        row.addView(later, l1);
        row.addView(get, weight());
        card.addView(row);
        show(card);
        offerCard = card;
    }

    private boolean offering() { return offerCard != null && offerCard.isAttachedToWindow(); }

    /** While downloading, a tap outside the card doesn't close it (Back and Home still do; the download carries on). */
    boolean holdsSheet() { return updating && offering(); }

    // ---------- the card, in Home's own sheet style ----------

    private LinearLayout card(String title, String sub) {
        U.Pal p = l.pal;
        LinearLayout card = new LinearLayout(l);
        card.setOrientation(LinearLayout.VERTICAL);
        Sq bg = U.round(p.solid, p.radius);
        if (p.rim != 0) bg.setStroke(U.dp(1), p.rim);
        card.setBackground(bg);
        card.setPadding(U.dp(18), U.dp(20), U.dp(18), U.dp(16));
        card.setClickable(true);
        TextView h = U.text(l, 20, p.fg, U.MEDIUM);
        h.setText(title);
        h.setPadding(U.dp(6), 0, U.dp(6), 0);
        card.addView(h);
        TextView s = U.text(l, 14, p.fg2, U.REGULAR);
        s.setText(sub);
        s.setPadding(U.dp(6), U.dp(4), U.dp(6), U.dp(10));
        card.addView(s);
        return card;
    }

    private View notes(String text, U.Pal p) {
        TextView n = U.text(l, 15, p.fg, U.REGULAR);
        n.setText(text.replace("\\n", "\n"));
        n.setLineSpacing(U.dp(3), 1f);
        n.setPadding(U.dp(6), U.dp(4), U.dp(6), U.dp(4));
        ScrollView sv = new ScrollView(l);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(n);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sv.setLayoutParams(lp);
        // long notes scroll instead of pushing the buttons off screen
        sv.addOnLayoutChangeListener((v, a, b, c, d, oa, ob, oc, od) -> {
            int max = Math.round(l.root.getHeight() * 0.45f);
            if (v.getHeight() > max && lp.height != max) { lp.height = max; v.post(v::requestLayout); }
        });
        return sv;
    }

    private LinearLayout buttons() {
        LinearLayout row = new LinearLayout(l);
        row.setPadding(0, U.dp(16), 0, 0);
        return row;
    }

    private static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, U.dp(48), 1f); }

    private TextView button(String text, boolean primary, View.OnClickListener click) {
        U.Pal p = l.pal;
        TextView b = U.text(l, 15, primary ? p.onAccent : p.fg, U.MEDIUM);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setBackground(U.round(primary ? p.accent : p.chip, 24));
        b.setClickable(true);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private void show(LinearLayout card) {
        FrameLayout scrim = new FrameLayout(l);
        scrim.setBackgroundColor(l.pal.scrim);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> { if (!holdsSheet()) l.closeSheet(); });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.setMargins(U.dp(12), 0, U.dp(12), l.insetBottom + U.dp(12));
        scrim.addView(card, lp);
        l.showSheet(scrim);
    }
}

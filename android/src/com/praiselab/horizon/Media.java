package com.praiselab.horizon;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/** Tracks the most relevant media session (Spotify or any player) for the Now Playing card. */
final class Media {
    interface Listener { void onMedia(); }

    static final List<Listener> listeners = new ArrayList<>();
    static MediaController current;
    static boolean allowed;
    private static MediaSessionManager msm;
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** Every player's session is followed, not only the one shown: another app that starts playing takes the card over. */
    private static final class Watch extends MediaController.Callback {
        final MediaController m;
        Watch(MediaController m) { this.m = m; }
        @Override public void onPlaybackStateChanged(PlaybackState s) {
            if (m != current && playing(s) && !playing()) { current = m; changed(); return; }
            if (m != current) return;
            if (!playing(s)) for (Watch w : watched) if (w.m != m && playing(w.m.getPlaybackState())) { current = w.m; break; }
            changed();
        }
        @Override public void onMetadataChanged(android.media.MediaMetadata d) { if (m == current) changed(); }
        @Override public void onSessionDestroyed() {
            watched.remove(this);
            if (m != current) return;
            current = null;
            for (Watch w : watched) if (current == null || playing(w.m.getPlaybackState())) current = w.m;
            changed();
        }
    }
    private static final List<Watch> watched = new ArrayList<>();
    private static boolean playing(PlaybackState s) { return s != null && s.getState() == PlaybackState.STATE_PLAYING; }
    private static final MediaSessionManager.OnActiveSessionsChangedListener sessions = Media::pick;

    private Media() { }

    static void start(Context c) {
        Context app = c.getApplicationContext();
        if (msm == null) msm = app.getSystemService(MediaSessionManager.class);
        ComponentName cn = new ComponentName(app, BadgeService.class);
        try {
            msm.removeOnActiveSessionsChangedListener(sessions);
            msm.addOnActiveSessionsChangedListener(sessions, cn, main);
            allowed = true;
            pick(msm.getActiveSessions(cn));
        } catch (SecurityException e) {
            boolean had = allowed || current != null;
            allowed = false;
            for (Watch w : watched) try { w.m.unregisterCallback(w); } catch (Exception ignored) { }
            watched.clear();
            current = null;
            if (had) changed();
        }
    }

    private static void pick(List<MediaController> list) {
        List<Watch> before = new ArrayList<>(watched);
        watched.clear();
        if (list != null) for (MediaController m : list) {
            Watch w = null;
            for (Watch b : before) if (b.m.getSessionToken().equals(m.getSessionToken())) w = b;
            if (w != null) before.remove(w); else { w = new Watch(m); m.registerCallback(w, main); }
            watched.add(w);
        }
        for (Watch gone : before) gone.m.unregisterCallback(gone);
        MediaController best = null;
        for (Watch w : watched) {
            if (playing(w.m.getPlaybackState())) { best = w.m; break; }
            if (best == null) best = w.m;
        }
        current = best;
        changed();
    }

    /**
     * Skips a track. Some players ignore the skip command in certain modes, so if the song hasn't changed half a
     * second later the headset media key is sent; if there is simply nothing queued after it, the player's own
     * "radio" for this song keeps the music going.
     */
    static void skip(Launcher l, android.view.View v, boolean forward) {
        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        MediaController m = current;
        String before = title(m);
        if (m != null) { if (forward) m.getTransportControls().skipToNext(); else m.getTransportControls().skipToPrevious(); }
        // Previous has no fallback: an unchanged title is the song starting over, as the player meant (a media key
        // on top went back one more). Next falls back to the media key only when the player is idle on the same song.
        if (!forward) return;
        main.postDelayed(() -> {
            MediaController now = current;
            if (m != null && before != null && !before.equals(title(now))) return;
            if (busy(now)) return; // still loading the next one: a second skip would jump past it
            int key = android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
            if (now != null) {
                now.dispatchMediaButtonEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key));
                now.dispatchMediaButtonEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key));
                main.postDelayed(() -> radioIfStuck(l, before), 900);
            }
        }, 1500);
    }

    private static boolean busy(MediaController m) {
        PlaybackState s = m != null ? m.getPlaybackState() : null;
        if (s == null) return false;
        int st = s.getState();
        return st == PlaybackState.STATE_BUFFERING || st == PlaybackState.STATE_CONNECTING
                || st == PlaybackState.STATE_SKIPPING_TO_NEXT || st == PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM;
    }

    private static String title(MediaController m) {
        return m != null && m.getMetadata() != null ? String.valueOf(m.getMetadata().getDescription().getTitle()) : null;
    }

    private static void radioIfStuck(Launcher l, String before) {
        MediaController m = current;
        if (m == null || m.getPlaybackState() == null || before == null || !before.equals(title(m))) return;
        for (PlaybackState.CustomAction a : m.getPlaybackState().getCustomActions()) {
            if (String.valueOf(a.getName()).toLowerCase(java.util.Locale.ROOT).contains("radio")) {
                m.getTransportControls().sendCustomAction(a, null);
                U.toast(l, "No next song queued, so playing radio based on this one");
                return;
            }
        }
    }

    static boolean playing() {
        return current != null && playing(current.getPlaybackState());
    }

    /** Redraw every Now Playing card (after its settings change). */
    static void refresh() { changed(); }

    private static void changed() {
        for (Listener l : new ArrayList<>(listeners)) l.onMedia();
    }
}

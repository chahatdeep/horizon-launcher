package com.praiselab.horizon;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Now Playing on the same glass card as every other Home widget: artwork at the left with corners concentric to the
 * card's, and at its right the title and artist, a draggable seek bar with times and the output device where there is
 * room, and shuffle / previous / play / next / save. Every control talks to the player's own media session; extras
 * (shuffle, save) appear only when the player offers them.
 */
final class NowPlayingCard extends HoldFrame implements Media.Listener {
    private final Launcher l;
    private final ImageView art, shuffle, prev, play, next, save, outputIcon, appIcon;
    private final TextView output, title, tL, tR;
    private final Seek seek;
    private final LinearLayout row, col, top, titleRow, times, controls;
    private final int ink, ink2;
    private PlaybackState.CustomAction shuffleAction, saveAction;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (isShown()) progress();
            if (Media.playing() && isAttachedToWindow()) postDelayed(this, isShown() ? 1000 : 3000);
        }
    };

    NowPlayingCard(Launcher l) { this(l, false); }

    /** menu: the copy inside the Control menu, on the menu's own card color instead of glass. */
    NowPlayingCard(Launcher l, boolean menu) {
        super(l);
        this.l = l;
        U.Pal p = l.pal;
        ink = menu ? p.fg : U.cardInk(p, l.darkText);
        ink2 = menu ? p.fg2 : U.cardInk2(p, l.darkText);
        Sq.clip(this, U.dp(U.R_CARD));
        setBackground(menu ? U.round(U.alpha(p.fg, p.dark ? 0.06f : 0.05f), U.R_CARD) : U.card(p, l.darkText));

        row = new LinearLayout(l);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        art = new ImageView(l);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Sq.clip(art, U.dp(U.R_CARD - U.PAD_ART));
        row.addView(art, new LinearLayout.LayoutParams(U.dp(64), U.dp(64)));

        col = new LinearLayout(l);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));

        // output device (tap to switch speakers / headphones)
        top = new LinearLayout(l);
        top.setGravity(Gravity.CENTER_VERTICAL);
        output = U.text(l, 13, ink2, U.MEDIUM);
        output.setText("This phone");
        top.addView(output, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        outputIcon = new ImageView(l);
        outputIcon.setImageDrawable(new Icon(Icon.OUTPUT, ink));
        outputIcon.setPadding(U.dp(7), U.dp(7), U.dp(7), U.dp(7));
        outputIcon.setContentDescription("Choose where audio plays");
        top.addView(outputIcon, new LinearLayout.LayoutParams(U.dp(30), U.dp(30)));
        col.addView(top);
        top.setOnClickListener(v -> openOutput());
        outputIcon.setOnClickListener(v -> openOutput());

        // title and artist, with the player's icon at the end of the line
        titleRow = new LinearLayout(l);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        title = U.text(l, 16, ink, U.MEDIUM);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        appIcon = new ImageView(l);
        LinearLayout.LayoutParams ail = new LinearLayout.LayoutParams(U.dp(18), U.dp(18));
        ail.leftMargin = U.dp(8);
        titleRow.addView(appIcon, ail);
        col.addView(titleRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // seek bar with the times at its ends
        seek = new Seek();
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, U.dp(22));
        sl.topMargin = U.dp(4);
        col.addView(seek, sl);
        times = new LinearLayout(l);
        tL = U.text(l, 12, ink2, U.REGULAR);
        tR = U.text(l, 12, ink2, U.REGULAR);
        tR.setGravity(Gravity.END);
        times.addView(tL, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        times.addView(tR, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        col.addView(times);

        // shuffle, previous, play, next, save: spread evenly, no discs behind them
        controls = new LinearLayout(l);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        shuffle = button(new Icon(Icon.SHUFFLE, ink), "Shuffle", 0.27f);
        prev = button(new Icon(Icon.PREV, ink), "Previous track", 0.24f);
        play = button(new Glyph(Glyph.PLAY, ink), "Play", 0.13f);
        next = button(new Icon(Icon.NEXT, ink), "Next track", 0.24f);
        save = button(new Icon(Icon.ADD, ink), "Save to your library", 0.27f);
        for (View b : new View[]{shuffle, prev, play, next, save}) {
            android.widget.FrameLayout cell = new android.widget.FrameLayout(l);
            cell.addView(b, new LayoutParams(U.dp(40), U.dp(40), Gravity.CENTER));
            controls.addView(cell, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        col.addView(controls, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        play.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            MediaController m = Media.current;
            if (m == null) { openPlayer(); return; }
            // right after a press the player may not have reported its new state yet: trust the last press
            boolean playingNow = android.os.SystemClock.uptimeMillis() - lastToggle < 1500 ? lastWantPlaying : Media.playing();
            if (playingNow) m.getTransportControls().pause(); else m.getTransportControls().play();
            lastWantPlaying = !playingNow;
            lastToggle = android.os.SystemClock.uptimeMillis();
            play.setImageDrawable(new Glyph(lastWantPlaying ? Glyph.PAUSE : Glyph.PLAY, ink));
        });
        prev.setOnClickListener(v -> Media.skip(l, v, false));
        next.setOnClickListener(v -> Media.skip(l, v, true));
        shuffle.setOnClickListener(v -> custom(v, shuffleAction));
        save.setOnClickListener(v -> custom(v, saveAction));
        setOnClickListener(v -> openPlayer());
        setClickable(true);
    }

    private float downX, downY;
    private long lastToggle;
    private boolean lastWantPlaying;
    private long downAt;

    /** A plain tap anywhere on the card (outside the buttons) opens the music app. */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        super.onTouchEvent(e); // long-press detection
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); downAt = e.getEventTime();
                break;
            case MotionEvent.ACTION_UP:
                boolean still = Math.hypot(e.getX() - downX, e.getY() - downY) < U.dp(10);
                boolean quick = e.getEventTime() - downAt < android.view.ViewConfiguration.getLongPressTimeout();
                if (still && quick) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); openPlayer(); }
                break;
        }
        return true;
    }

    /** inset: the empty border around the symbol, as a part of the button (its touch area stays the whole button). */
    private ImageView button(Drawable icon, String desc, float inset) {
        ImageView b = new ImageView(l);
        b.setImageDrawable(icon);
        b.setContentDescription(desc);
        b.setTag(inset);
        return b;
    }

    @Override
    protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        if (w != sizedW || h != sizedH) { sizedW = w; sizedH = h; applySize(); } // before the rows are measured
        super.onMeasure(ws, hs);
    }

    private int sizedW, sizedH;

    private boolean idleNow;

    /**
     * What fits decides what shows: everything at ~170dp; shorter cards drop the output row, then the times and the
     * seek bar, so the song title and the buttons are never cut.
     */
    private void applySize() {
        int h = sizedH, w = sizedW;
        if (h == 0) return;
        int pad = U.dp(U.PAD_ART), side = Math.max(U.dp(40), Math.min(h - pad * 2, Math.round(w * 0.32f)));
        LinearLayout.LayoutParams al = (LinearLayout.LayoutParams) art.getLayoutParams();
        al.width = al.height = side;
        al.leftMargin = pad;
        if (blank) plate(side);
        col.setPadding(U.dp(14), h > U.dp(110) ? pad : 0, U.dp(U.PAD), h > U.dp(110) ? pad : 0);
        top.setVisibility(h < U.dp(150) || !l.prefs.sp.getBoolean("npOutput", true) ? GONE : VISIBLE);
        int shown = idleNow ? GONE : VISIBLE;
        controls.setVisibility(shown); // nothing playing: just the two lines; a tap opens the player
        seek.setVisibility(h < U.dp(104) ? GONE : shown);
        times.setVisibility(h < U.dp(124) ? GONE : shown);
        int b = h < U.dp(78) ? U.dp(34) : h < U.dp(150) ? U.dp(40) : U.dp(48);
        for (View v : new View[]{shuffle, prev, play, next, save}) {
            v.getLayoutParams().width = v.getLayoutParams().height = b;
            int in = Math.round(b * (float) v.getTag());
            v.setPadding(in, in, in, in);
        }
        requestLayout();
    }

    private boolean blank;

    private void plate(int side) { int in = Math.round(side * 0.3f); art.setPadding(in, in, in, in); }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Media.listeners.add(this);
        onMedia();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        Media.listeners.remove(this);
        removeCallbacks(ticker);
    }

    @Override
    public void onMedia() {
        MediaController m = Media.current;
        MediaMetadata md = m != null ? m.getMetadata() : null;
        boolean has = md != null && md.getString(MediaMetadata.METADATA_KEY_TITLE) != null;
        if (!Media.allowed && !Badges.allowed(l)) {
            idle("See what's playing", "Allow notification access for Horizon");
            return;
        }
        if (!has) {
            Apps.App sp = l.apps.first("com.spotify.music");
            idle("Nothing playing", sp != null ? "Tap to open Spotify" : "Play music in any app");
            return;
        }
        Bitmap a = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (a == null) a = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        cover(a);
        String t = md.getString(MediaMetadata.METADATA_KEY_TITLE), ar = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        title.setSingleLine(true);
        title.setText(two(t, "  ", ar));
        Apps.App app = l.apps.first(m.getPackageName());
        appIcon.setImageBitmap(app != null ? l.apps.icon(app) : null);
        appIcon.setVisibility(app != null ? VISIBLE : GONE);
        seek.setColor(ink);
        play.setImageDrawable(new Glyph(Media.playing() ? Glyph.PAUSE : Glyph.PLAY, ink));
        play.setContentDescription(Media.playing() ? "Pause" : "Play");
        // extras the player offers (Spotify: shuffle and add/remove from library)
        shuffleAction = action(m, "shuffle");
        saveAction = action(m, "collection", "like", "favorite", "heart", "save");
        boolean extras = l.prefs.sp.getBoolean("npExtras", true);
        shuffle.setVisibility(extras && shuffleAction != null ? VISIBLE : INVISIBLE);
        save.setVisibility(extras && saveAction != null ? VISIBLE : INVISIBLE);
        boolean saved = saveAction != null && String.valueOf(saveAction.getName()).toLowerCase(Locale.ROOT).contains("remove");
        save.setImageDrawable(new Icon(saved ? Icon.SAVED : Icon.ADD, ink));
        save.setContentDescription(saved ? "Remove from your library" : "Save to your library");
        for (View v : new View[]{prev, next}) v.setVisibility(VISIBLE);
        idleNow = false;
        applySize();
        output.setText(outputName(m));
        progress();
        removeCallbacks(ticker);
        if (Media.playing()) postDelayed(ticker, 1000);
    }

    /** "Title  Artist" on one line: the title in ink, the artist quieter. */
    private CharSequence two(String main, String gap, String sub) {
        if (sub == null || sub.isEmpty()) return main;
        android.text.SpannableString s = new android.text.SpannableString(main + gap + sub);
        int at = main.length();
        s.setSpan(new android.text.style.ForegroundColorSpan(ink2), at, s.length(), 0);
        s.setSpan(new android.text.style.TypefaceSpan(U.REGULAR), at, s.length(), 0);
        return s;
    }

    /** The artwork, or a quiet music symbol on a plate of the same shape. */
    private void cover(Bitmap a) {
        if (!l.prefs.sp.getBoolean("npArt", true)) a = null;
        blank = a == null;
        if (a != null) {
            art.setPadding(0, 0, 0, 0);
            art.setBackground(null);
            art.setImageBitmap(a);
        } else {
            art.setBackgroundColor(U.alpha(ink, 0.12f));
            plate(art.getLayoutParams().width);
            art.setImageDrawable(new Glyph(Glyph.MUSIC, ink2));
        }
    }

    private void idle(String head, String sub) {
        cover(null);
        title.setSingleLine(false);
        title.setMaxLines(2);
        title.setText(two(head, "\n", sub));
        appIcon.setVisibility(GONE);
        for (View v : new View[]{prev, next, shuffle, save}) v.setVisibility(INVISIBLE);
        idleNow = true;
        applySize();
        play.setImageDrawable(new Glyph(Glyph.PLAY, ink));
        output.setText("This phone");
    }

    private void progress() {
        MediaController m = Media.current;
        PlaybackState s = m != null ? m.getPlaybackState() : null;
        MediaMetadata md = m != null ? m.getMetadata() : null;
        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
        if (s == null || dur <= 0) { seek.set(0); tL.setText(""); tR.setText(""); return; }
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING)
            pos += (long) ((android.os.SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        pos = Math.max(0, Math.min(dur, pos));
        if (!seek.dragging) seek.set(pos / (float) dur);
        tL.setText(time(seek.dragging ? (long) (seek.value * dur) : pos));
        tR.setText(time(dur));
    }

    private static String time(long ms) {
        long s = ms / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
    }

    private static PlaybackState.CustomAction action(MediaController m, String... words) {
        PlaybackState s = m.getPlaybackState();
        if (s == null) return null;
        for (PlaybackState.CustomAction a : s.getCustomActions()) {
            String n = String.valueOf(a.getName()).toLowerCase(Locale.ROOT);
            for (String w : words) if (n.contains(w)) return a;
        }
        return null;
    }

    private void custom(View v, PlaybackState.CustomAction a) {
        MediaController m = Media.current;
        if (m == null || a == null) return;
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        m.getTransportControls().sendCustomAction(a, null);
    }

    /** "This phone", the Bluetooth device's name, or "Casting". */
    private String outputName(MediaController m) {
        if (m.getPlaybackInfo() != null && m.getPlaybackInfo().getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return "Casting";
        AudioManager am = l.getSystemService(AudioManager.class);
        if (am != null) {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                    CharSequence n = d.getProductName();
                    return n != null && n.length() > 0 ? n.toString() : "Headphones";
                }
            }
        }
        return "This phone";
    }

    /** The system's "play on" picker (speakers, earbuds, cast); Bluetooth settings if the phone doesn't offer it. */
    private void openOutput() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        // Android 14+: the system's own "play on" picker (the same one the notification shade opens)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            try { if (android.media.MediaRouter2.getInstance(l).showSystemOutputSwitcher()) return; } catch (Exception ignored) { }
        }
        Intent i = new Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", Media.current != null ? Media.current.getPackageName() : l.getPackageName());
        try { l.startActivity(i); }
        catch (Exception e) { l.startSafely(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
    }

    private void openPlayer() {
        MediaController m = Media.current;
        if (!Media.allowed && !Badges.allowed(l)) {
            l.startSafely(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(l, BadgeService.class).flattenToString()));
            return;
        }
        if (m != null && m.getSessionActivity() != null) {
            try {
                // Android 14+: Horizon is in front, so it vouches for the player opening itself
                android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
                if (android.os.Build.VERSION.SDK_INT >= 34)
                    o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                m.getSessionActivity().send(l, 0, null, null, null, null, o.toBundle());
                return;
            } catch (Exception ignored) { }
        }
        Apps.App a = l.apps.first(m != null ? m.getPackageName() : "com.spotify.music");
        if (a != null) l.launchApp(a, this);
    }

    /** Draggable seek bar: drag the thumb (or tap the track) to jump within the song. */
    private final class Seek extends View {
        float value;
        boolean dragging;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Seek() {
            super(l);
            track.setColor(U.alpha(ink, 0.24f));
            fill.setColor(ink);
            setContentDescription("Song position");
        }

        void setColor(int c) { fill.setColor(c); invalidate(); }
        void set(float v) { value = U.clamp(v, 0f, 1f); invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            // no knob: the bar itself thickens under the finger
            float h = U.dp(dragging ? 9 : 5), cy = getHeight() / 2f, w = getWidth(), x = Math.max(h, w * value);
            c.drawRoundRect(0, cy - h / 2, w, cy + h / 2, h / 2, h / 2, track);
            c.drawRoundRect(0, cy - h / 2, x, cy + h / 2, h / 2, h / 2, fill);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float v = U.clamp(e.getX() / Math.max(1f, getWidth()), 0f, 1f);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = true;
                    set(v);
                    progress();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    set(v);
                    progress();
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    MediaController m = Media.current;
                    MediaMetadata md = m != null ? m.getMetadata() : null;
                    long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
                    if (m != null && dur > 0) {
                        m.getTransportControls().seekTo((long) (v * dur));
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
            }
            return false;
        }
    }

    /** Line icons the stock glyph set doesn't have: shuffle, output device, add and saved. */
    private static final class Icon extends Drawable {
        static final int SHUFFLE = 0, OUTPUT = 1, ADD = 2, SAVED = 3, PREV = 4, NEXT = 5;
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        private final int ink;

        Icon(int kind, int ink) {
            this.kind = kind;
            this.ink = ink;
            p.setColor(ink);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height()), x = b.left, y = b.top;
            p.setStrokeWidth(s * 0.09f);
            path.reset();
            switch (kind) {
                case SHUFFLE:
                    path.moveTo(x + s * 0.1f, y + s * 0.28f); path.cubicTo(x + s * 0.5f, y + s * 0.28f, x + s * 0.5f, y + s * 0.72f, x + s * 0.88f, y + s * 0.72f);
                    path.moveTo(x + s * 0.1f, y + s * 0.72f); path.cubicTo(x + s * 0.5f, y + s * 0.72f, x + s * 0.5f, y + s * 0.28f, x + s * 0.88f, y + s * 0.28f);
                    path.moveTo(x + s * 0.74f, y + s * 0.14f); path.lineTo(x + s * 0.88f, y + s * 0.28f); path.lineTo(x + s * 0.74f, y + s * 0.42f);
                    path.moveTo(x + s * 0.74f, y + s * 0.58f); path.lineTo(x + s * 0.88f, y + s * 0.72f); path.lineTo(x + s * 0.74f, y + s * 0.86f);
                    c.drawPath(path, p);
                    break;
                case PREV:
                case NEXT: {
                    // a filled triangle against a bar: skip to start / skip to end
                    boolean fwd = kind == NEXT;
                    p.setStyle(Paint.Style.FILL);
                    float bx = fwd ? x + s * 0.74f : x + s * 0.18f;
                    c.drawRoundRect(bx, y + s * 0.2f, bx + s * 0.09f, y + s * 0.8f, s * 0.04f, s * 0.04f, p);
                    if (fwd) { path.moveTo(x + s * 0.2f, y + s * 0.2f); path.lineTo(x + s * 0.68f, y + s * 0.5f); path.lineTo(x + s * 0.2f, y + s * 0.8f); }
                    else { path.moveTo(x + s * 0.8f, y + s * 0.2f); path.lineTo(x + s * 0.32f, y + s * 0.5f); path.lineTo(x + s * 0.8f, y + s * 0.8f); }
                    path.close();
                    c.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                }
                case OUTPUT:
                    c.drawCircle(x + s * 0.5f, y + s * 0.5f, s * 0.4f, p);
                    p.setStyle(Paint.Style.FILL);
                    path.moveTo(x + s * 0.42f, y + s * 0.34f); path.lineTo(x + s * 0.66f, y + s * 0.5f); path.lineTo(x + s * 0.42f, y + s * 0.66f); path.close();
                    c.drawPath(path, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case ADD:
                    c.drawCircle(x + s * 0.5f, y + s * 0.5f, s * 0.42f, p);
                    c.drawLine(x + s * 0.5f, y + s * 0.3f, x + s * 0.5f, y + s * 0.7f, p);
                    c.drawLine(x + s * 0.3f, y + s * 0.5f, x + s * 0.7f, y + s * 0.5f, p);
                    break;
                default: // SAVED: filled circle with a check
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(x + s * 0.5f, y + s * 0.5f, s * 0.44f, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(GlassFx.lum(ink) > 0.5f ? 0xff111111 : 0xffffffff);
                    path.moveTo(x + s * 0.3f, y + s * 0.52f); path.lineTo(x + s * 0.44f, y + s * 0.65f); path.lineTo(x + s * 0.71f, y + s * 0.37f);
                    c.drawPath(path, p);
                    p.setColor(ink);
            }
        }

        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}

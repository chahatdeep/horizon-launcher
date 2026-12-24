package com.praiselab.horizon;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.List;
import java.util.Locale;

/** Reads the top stories aloud with the phone's own voice. It goes on when you leave Home, and stops for other audio. */
final class Speaker {
    /** The story being read, or -1 when it is over; called on the main thread. */
    interface Listener { void at(int index); }

    private final Context c;
    private final AudioManager am;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private AudioFocusRequest focus;
    private Listener on;
    private int run; // an older run's callbacks are ignored

    Speaker(Context c) { this.c = c.getApplicationContext(); am = c.getSystemService(AudioManager.class); }

    /** Main thread. */
    void speak(List<String> texts, Listener l) {
        stop();
        final int mine = ++run;
        on = l;
        AudioAttributes attrs = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(ch -> { if (ch < 0) stop(); }, main).build();
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { focus = null; stop(); return; }
        tts = new TextToSpeech(c, status -> main.post(() -> {
            if (mine != run || tts == null) return;
            if (status != TextToSpeech.SUCCESS) { U.toast(c, "This phone has no voice for reading aloud"); stop(); return; }
            tts.setAudioAttributes(attrs);
            tts.setLanguage(Locale.US); // the stories are in English
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { main.post(() -> { if (mine == run && on != null) on.at(Integer.parseInt(id)); }); }
                @Override public void onDone(String id) { if (Integer.parseInt(id) == texts.size() - 1) main.post(() -> { if (mine == run) stop(); }); }
                @Override public void onError(String id) { main.post(() -> { if (mine == run) stop(); }); }
            });
            for (int i = 0; i < texts.size(); i++) {
                tts.speak(texts.get(i), TextToSpeech.QUEUE_ADD, null, String.valueOf(i));
            }
        }));
    }

    void stop() {
        run++;
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { } tts = null; }
        if (focus != null) { am.abandonAudioFocusRequest(focus); focus = null; }
        Listener l = on;
        on = null;
        if (l != null) l.at(-1);
    }
}

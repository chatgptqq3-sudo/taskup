package ir.aqa.livesub;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/** Keeps the speech recognizer listening until stopped. Main thread only. */
final class Ear implements RecognitionListener {
    interface Listener {
        void onPartial(String text);
        void onLine(String text);
        void onStatus(String text);
        void onFatal(String text);
    }

    private final Context context;
    private final Listener out;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable restart = this::listen;
    private SpeechRecognizer rec;
    private String partial = "";
    private boolean running, muted;
    private int failures;

    Ear(Context context, Listener out) {
        this.context = context;
        this.out = out;
    }

    boolean running() { return running; }

    void start() {
        running = true;
        failures = 0;
        mute(true);
        listen();
    }

    void stop() {
        running = false;
        ui.removeCallbacks(restart);
        release();
        mute(false);
    }

    private void release() {
        if (rec != null) {
            rec.destroy();
            rec = null;
        }
    }

    // Silences the recognizer's start beep; leaves a stream the user muted as it was.
    private void mute(boolean on) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (on == muted || (on && audio.isStreamMute(AudioManager.STREAM_MUSIC))) return;
        muted = on;
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
    }

    private void listen() {
        if (!running) return;
        partial = "";
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(context);
            rec.setRecognitionListener(this);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        rec.startListening(i);
    }

    private void again(long delay) {
        ui.removeCallbacks(restart);
        if (running) ui.postDelayed(restart, delay);
    }

    private static String first(Bundle b) {
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() ? "" : r.get(0).trim();
    }

    @Override
    public void onPartialResults(Bundle b) {
        String text = first(b);
        if (running && !text.isEmpty()) {
            partial = text;
            out.onPartial(text);
        }
    }

    @Override
    public void onResults(Bundle b) {
        if (!running) return;
        failures = 0;
        String line = first(b);
        if (!line.isEmpty()) out.onLine(line);
        again(20);
    }

    @Override
    public void onError(int error) {
        if (!running) return;
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            out.onFatal("دسترسی میکروفون داده نشده.");
            return;
        }
        boolean quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
        // Words already heard are not thrown away when the session ends without a final result.
        if (quiet && !partial.isEmpty()) out.onLine(partial);
        release();
        if (quiet) {
            failures = 0;
            again(60);
        } else if (++failures > 8) {
            out.onFatal("تشخیص صدا کار نمی‌کنه (خطا " + error + "). برنامه Google و فیلترشکن رو چک کن.");
        } else {
            out.onStatus("خطای تشخیص صدا " + error + "، دوباره تلاش می‌کنم...");
            again(Math.min(8000, 500L << Math.min(failures - 1, 4)));
        }
    }

    @Override public void onReadyForSpeech(Bundle b) { if (running) out.onStatus("دارم گوش میدم..."); }
    @Override public void onBeginningOfSpeech() { }
    @Override public void onRmsChanged(float v) { }
    @Override public void onBufferReceived(byte[] b) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onEvent(int t, Bundle b) { }
}

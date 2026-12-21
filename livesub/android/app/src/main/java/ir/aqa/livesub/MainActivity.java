package ir.aqa.livesub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Scanner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements RecognitionListener {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Runnable restart = this::listen;
    private SharedPreferences prefs;
    private SpeechRecognizer rec;
    private LinearLayout lines;
    private ScrollView scroll;
    private TextView status, english;
    private Button go;
    private boolean running, muted;
    private float size;
    private volatile Subs subs;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        size = prefs.getFloat("size", 26);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);

        LinearLayout bar = new LinearLayout(this);
        go = button(bar, "شروع", v -> { if (running) stop(); else start(); });
        button(bar, "A−", v -> resize(-3));
        button(bar, "A+", v -> resize(3));
        button(bar, "کلید AI", v -> askKey());
        root.addView(bar);
        button(root, "انتخاب فایل زیرنویس (zip / pak)", v -> pick()).setLayoutParams(new LinearLayout.LayoutParams(-1, -2));

        status = text(root, 14, Color.GRAY);
        status.setText("گوشی رو نزدیک اسپیکر بذار و شروع رو بزن.");

        scroll = new ScrollView(this);
        lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(lines);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        english = text(root, 14, Color.GRAY);
        setContentView(root);
        net.execute(this::loadSaved);
    }

    private void pick() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != 2 || result != RESULT_OK || data == null) return;
        android.net.Uri uri = data.getData();
        net.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] bytes = Subs.readAll(in);
                Subs loaded = new Subs(Subs.parse(bytes));
                try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "sub"))) {
                    out.write(bytes);
                }
                ready(loaded);
            } catch (Exception e) {
                ui.post(() -> status.setText("این فایل زیرنویس خونده نشد."));
            }
        });
    }

    private void loadSaved() {
        try (InputStream in = new FileInputStream(new File(getFilesDir(), "sub"))) {
            ready(new Subs(Subs.parse(Subs.readAll(in))));
        } catch (Exception ignored) {
            // هنوز فایلی انتخاب نشده
        }
    }

    private void ready(Subs loaded) {
        subs = loaded;
        ui.post(() -> status.setText("زیرنویس آماده‌ست (" + loaded.size() + " خط). شروع رو بزن."));
    }

    private Button button(LinearLayout bar, String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        return b;
    }

    private TextView text(LinearLayout parent, float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(24, 12, 24, 12);
        parent.addView(t);
        return t;
    }

    private void resize(int step) {
        size = Math.max(16, Math.min(56, size + step));
        prefs.edit().putFloat("size", size).apply();
        for (int i = 0; i < lines.getChildCount(); i++) ((TextView) lines.getChildAt(i)).setTextSize(size);
    }

    private void askKey() {
        EditText input = new EditText(this);
        input.setText(prefs.getString("key", ""));
        new AlertDialog.Builder(this)
                .setTitle("کلید Gemini (اختیاری)")
                .setView(input)
                .setPositiveButton("ذخیره", (d, w) ->
                        prefs.edit().putString("key", input.getText().toString().trim()).apply())
                .setNegativeButton("لغو", null)
                .show();
    }

    private void start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.setText("سرویس تشخیص صدا نیست. برنامه Google رو نصب یا فعال کن.");
            return;
        }
        running = true;
        go.setText("توقف");
        status.setText("دارم گوش میدم...");
        mute(true);
        listen();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) start();
        else status.setText("دسترسی میکروفون داده نشد.");
    }

    // صدای بوق شروع تشخیص روی هر بار تکرار قطع می‌شود
    private void mute(boolean on) {
        if (on == muted) return;
        muted = on;
        ((AudioManager) getSystemService(AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
    }

    private void listen() {
        if (!running) return;
        if (rec != null) rec.destroy();
        rec = SpeechRecognizer.createSpeechRecognizer(this);
        rec.setRecognitionListener(this);
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        rec.startListening(i);
    }

    private void again(long delay) {
        ui.removeCallbacks(restart);
        if (running) ui.postDelayed(restart, delay);
    }

    private void stop() {
        running = false;
        ui.removeCallbacks(restart);
        if (rec != null) { rec.destroy(); rec = null; }
        mute(false);
        go.setText("شروع");
        status.setText("متوقف شد.");
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (running) stop();
    }

    private static String first(Bundle b) {
        java.util.ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() ? "" : r.get(0).trim();
    }

    @Override public void onPartialResults(Bundle b) { english.setText(first(b)); }

    @Override
    public void onResults(Bundle b) {
        String line = first(b);
        if (!line.isEmpty()) {
            english.setText(line);
            String key = prefs.getString("key", "");
            net.execute(() -> translate(line, key));
        }
        again(50);
    }

    @Override
    public void onError(int error) {
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            stop();
            status.setText("دسترسی میکروفون داده نشده.");
            return;
        }
        boolean quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
        if (!quiet) status.setText("خطای تشخیص صدا " + error + " (اینترنت/فیلترشکن رو چک کن)");
        again(quiet ? 100 : 1500);
    }

    @Override public void onReadyForSpeech(Bundle b) { }
    @Override public void onBeginningOfSpeech() { status.setText("دارم گوش میدم..."); }
    @Override public void onRmsChanged(float v) { }
    @Override public void onBufferReceived(byte[] b) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onEvent(int t, Bundle b) { }

    private void translate(String line, String key) {
        String out, note = null;
        boolean fromFile = false;
        try {
            if (key.isEmpty()) {
                out = google(line);
            } else {
                try {
                    out = gemini(line, key);
                } catch (Exception e) {
                    note = "کلید AI خطا داد، مترجم رایگان استفاده شد.";
                    out = google(line);
                }
            }
            Subs s = subs;
            if (s != null) {
                List<Subs.Match> found = s.top(out, 15);
                String best = null;
                if (!key.isEmpty() && note == null && !found.isEmpty()) {
                    try {
                        best = choose(line, found, key);
                    } catch (Exception e) {
                        note = "کلید AI خطا داد.";
                    }
                }
                if (best == null && !found.isEmpty() && found.get(0).score >= 0.5) best = found.get(0).line;
                if (best != null) {
                    out = best;
                    fromFile = true;
                }
            }
        } catch (Exception e) {
            ui.post(() -> status.setText("ترجمه نشد، اینترنت یا فیلترشکن رو چک کن."));
            return;
        }
        String fa = out, warn = note;
        boolean exact = fromFile || subs == null;
        ui.post(() -> {
            if (warn != null) status.setText(warn);
            show(fa, exact);
        });
    }

    // سفید: خط زیرنویس، زرد: ترجمه ماشینی
    private void show(String fa, boolean exact) {
        for (int i = 0; i < lines.getChildCount(); i++) lines.getChildAt(i).setAlpha(0.4f);
        text(lines, size, exact ? Color.WHITE : Color.YELLOW).setText(fa);
        if (lines.getChildCount() > 20) lines.removeViewAt(0);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private static String read(HttpURLConnection c) throws Exception {
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8")) {
            return s.useDelimiter("\\A").next();
        } finally {
            c.disconnect();
        }
    }

    private static String google(String line) throws Exception {
        URL url = new URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fa&dt=t&q="
                + URLEncoder.encode(line, "UTF-8"));
        JSONArray parts = new JSONArray(read((HttpURLConnection) url.openConnection())).getJSONArray(0);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) out.append(parts.getJSONArray(i).getString(0));
        return out.toString();
    }

    private static String gemini(String line, String key) throws Exception {
        return ask("Translate this line of spoken dialogue from the game Silent Hill 2 into natural "
                + "colloquial Persian. Output only the Persian: " + line, key);
    }

    private static String choose(String line, List<Subs.Match> found, String key) throws Exception {
        StringBuilder prompt = new StringBuilder("A speech recognizer heard this English line from the game "
                + "Silent Hill 2 (it may contain mistakes): \"" + line + "\"\nWhich Persian subtitle below is "
                + "that line? Answer with its number only, or 0 if none match.\n");
        for (int i = 0; i < found.size(); i++) prompt.append(i + 1).append(". ").append(found.get(i).line).append('\n');
        int n = Integer.parseInt(ask(prompt.toString(), key).replaceAll("[^0-9]", ""));
        return n >= 1 && n <= found.size() ? found.get(n - 1).line : null;
    }

    private static String ask(String prompt, String key) throws Exception {
        URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-goog-api-key", key);
        c.setDoOutput(true);
        JSONObject body = new JSONObject().put("contents", new JSONArray().put(new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.toString().getBytes("UTF-8"));
        }
        return new JSONObject(read(c)).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text").trim();
    }

    @Override
    protected void onDestroy() {
        net.shutdownNow();
        super.onDestroy();
    }
}

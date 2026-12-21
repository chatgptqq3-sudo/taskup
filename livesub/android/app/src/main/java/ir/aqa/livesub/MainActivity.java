package ir.aqa.livesub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity implements Ear.Listener {
    private static final int MUTED = Color.rgb(128, 128, 138);
    private static final int PANEL = Color.rgb(22, 22, 25);
    private static final int MAX_LINES = 20;

    private final ExecutorService files = Executors.newSingleThreadExecutor();
    // One line at a time, in order; if the network is slow the oldest waiting line is dropped.
    private final ThreadPoolExecutor net = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(3), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Translator translator = new Translator();
    private SharedPreferences prefs;
    private Ear ear;
    private LinearLayout lines;
    private ScrollView scroll;
    private TextView status, english, go, hint;
    private volatile Subs subs;
    private float size;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("p", MODE_PRIVATE);
        size = prefs.getFloat("size", 26);
        ear = new Ear(this, this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(build());
        files.execute(this::loadSaved);
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(16), dp(8), dp(16), dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.icon);
        header.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = label(17, Color.WHITE);
        title.setText("زیرنویس زنده");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setPadding(dp(8), 0, dp(8), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        chip(header, "فایل", "انتخاب فایل زیرنویس", v -> pick());
        chip(header, "کلید AI", "وارد کردن کلید Gemini", v -> askKey());
        root.addView(header);

        status = label(13, MUTED);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(12), 0, dp(4));
        status.setText("گوشی رو نزدیک اسپیکر بذار و شروع رو بزن.");
        root.addView(status);

        FrameLayout stage = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setGravity(Gravity.BOTTOM);
        scroll.addView(lines);
        stage.addView(scroll);
        hint = label(20, Color.rgb(96, 96, 104));
        hint.setGravity(Gravity.CENTER);
        hint.setText("دیالوگ‌ها اینجا نشون داده میشن");
        stage.addView(hint, new FrameLayout.LayoutParams(-1, -1));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        english = label(13, MUTED);
        english.setGravity(Gravity.CENTER);
        english.setTextDirection(View.TEXT_DIRECTION_LTR);
        english.setMaxLines(2);
        english.setPadding(0, dp(8), 0, dp(12));
        root.addView(english);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        chip(bar, "A−", "کوچک‌تر", v -> resize(-3));
        go = label(18, Color.BLACK);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        go.setGravity(Gravity.CENTER);
        go.setOnClickListener(v -> { if (ear.running()) stop("متوقف شد."); else start(); });
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(0, dp(60), 1);
        big.setMarginStart(dp(8));
        bar.addView(go, big);
        chip(bar, "A+", "بزرگ‌تر", v -> resize(3));
        root.addView(bar);
        paintGo();
        return root;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private RippleDrawable pill(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(30));
        return new RippleDrawable(ColorStateList.valueOf(Color.rgb(110, 110, 120)), d, null);
    }

    private TextView label(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private void chip(LinearLayout parent, String name, String description, View.OnClickListener click) {
        TextView t = label(14, Color.WHITE);
        t.setText(name);
        t.setContentDescription(description);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(52));
        t.setPadding(dp(14), 0, dp(14), 0);
        t.setBackground(pill(PANEL));
        t.setOnClickListener(click);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(48));
        p.setMarginStart(dp(8));
        parent.addView(t, p);
    }

    private void paintGo() {
        boolean on = ear.running();
        go.setText(on ? "توقف" : "شروع");
        go.setTextColor(on ? Color.WHITE : Color.BLACK);
        go.setBackground(pill(on ? Color.rgb(190, 40, 55) : Color.WHITE));
    }

    private void resize(int step) {
        size = Math.max(16, Math.min(56, size + step));
        prefs.edit().putFloat("size", size).apply();
        for (int i = 0; i < lines.getChildCount(); i++) ((TextView) lines.getChildAt(i)).setTextSize(size);
        status.setText("اندازه متن: " + (int) size);
    }

    private void askKey() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(prefs.getString("key", "").isEmpty() ? "کلید رو Paste کن" : "کلید ذخیره شده؛ برای تغییر Paste کن");
        new AlertDialog.Builder(this)
                .setTitle("کلید Gemini (اختیاری)")
                .setView(input)
                .setPositiveButton("ذخیره", (d, w) -> {
                    String key = input.getText().toString().trim();
                    if (!key.isEmpty()) {
                        prefs.edit().putString("key", key).apply();
                        status.setText("کلید ذخیره شد.");
                    }
                })
                .setNeutralButton("حذف کلید", (d, w) -> {
                    prefs.edit().remove("key").apply();
                    status.setText("کلید حذف شد.");
                })
                .setNegativeButton("لغو", null)
                .show();
    }

    private void pick() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2);
        } catch (android.content.ActivityNotFoundException e) {
            status.setText("برنامه انتخاب فایل روی گوشی نیست.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != 2 || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        status.setText("دارم فایل رو می‌خونم...");
        files.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                Subs loaded = new Subs(Subs.parse(Subs.readAll(in)));
                save(loaded);
                ready(loaded);
            } catch (IOException | RuntimeException e) {
                say("این فایل زیرنویس خونده نشد.");
            }
        });
    }

    // Only the dialogue lines are kept, so later launches skip unzipping and parsing the pak.
    private void save(Subs s) throws IOException {
        File tmp = new File(getFilesDir(), "lines.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(String.join("\0", s.lines).getBytes(StandardCharsets.UTF_8));
        }
        Files.move(tmp.toPath(), new File(getFilesDir(), "lines").toPath(), StandardCopyOption.REPLACE_EXISTING);
        new File(getFilesDir(), "sub").delete();
    }

    private void loadSaved() {
        File saved = new File(getFilesDir(), "lines");
        File old = new File(getFilesDir(), "sub"); // written by version 2
        try {
            if (saved.exists()) {
                ready(new Subs(Arrays.asList(
                        new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8).split("\0"))));
            } else if (old.exists()) {
                try (InputStream in = new FileInputStream(old)) {
                    Subs loaded = new Subs(Subs.parse(Subs.readAll(in)));
                    save(loaded);
                    ready(loaded);
                }
            }
        } catch (IOException | RuntimeException e) {
            say("فایل ذخیره‌شده خراب بود، دوباره انتخابش کن.");
        }
    }

    private void ready(Subs loaded) {
        subs = loaded;
        say("زیرنویس آماده‌ست (" + loaded.size() + " خط).");
    }

    private void say(String text) {
        runOnUiThread(() -> status.setText(text));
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
        ear.start();
        paintGo();
        status.setText("دارم گوش میدم...");
    }

    private void stop(String why) {
        ear.stop();
        net.getQueue().clear();
        paintGo();
        status.setText(why);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) start();
        else status.setText("دسترسی میکروفون داده نشد. از تنظیمات برنامه فعالش کن.");
    }

    @Override public void onPartial(String text) { english.setText(text); }
    @Override public void onStatus(String text) { status.setText(text); }
    @Override public void onFatal(String text) { stop(text); }

    @Override
    public void onLine(String line) {
        english.setText(line);
        String key = prefs.getString("key", "");
        net.execute(() -> {
            try {
                Translator.Result r = translator.translate(line, subs, key);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    if (r.warning != null) status.setText(r.warning);
                    show(r.text, r.fromFile || subs == null);
                });
            } catch (Exception e) {
                say("ترجمه نشد، اینترنت یا فیلترشکن رو چک کن.");
            }
        });
    }

    /** White: line from the subtitle file (or no file loaded). Yellow: machine translation. */
    private void show(String text, boolean exact) {
        int count = lines.getChildCount();
        if (count > 0) {
            TextView last = (TextView) lines.getChildAt(count - 1);
            if (last.getText().toString().equals(text)) return;
            last.setAlpha(0.3f);
        }
        hint.setVisibility(View.GONE);
        // Follow new lines only if the user has not scrolled up to reread.
        boolean atBottom = !scroll.canScrollVertically(1);
        TextView t = label(size, exact ? Color.WHITE : Color.rgb(255, 204, 92));
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(10), 0, dp(10));
        lines.addView(t);
        t.setAlpha(0f);
        t.animate().alpha(1f).setDuration(150);
        if (lines.getChildCount() > MAX_LINES) lines.removeViewAt(0);
        if (atBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (ear.running()) stop("متوقف شد.");
    }

    @Override
    protected void onDestroy() {
        ear.stop();
        net.shutdownNow();
        files.shutdown();
        super.onDestroy();
    }
}

package ir.aqa.livesub;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Turns a heard English line into a subtitle. Used from a single background thread. */
final class Translator {
    static final class Result {
        final String text;
        final boolean fromFile;
        final String warning;
        Result(String text, boolean fromFile, String warning) {
            this.text = text;
            this.fromFile = fromFile;
            this.warning = warning;
        }
    }

    private static final String GEMINI =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-lite-latest:generateContent";
    private String badKey = "";
    private long pausedUntil;

    Result translate(String english, Subs subs, String key) throws IOException, JSONException {
        String google = null;
        IOException googleError = null;
        try {
            google = google(english);
        } catch (IOException | JSONException e) {
            googleError = new IOException(e);
        }
        List<Subs.Match> found = subs == null || google == null
                ? java.util.Collections.emptyList() : subs.top(google, 12);

        // A near-exact match needs no AI call: saves time and free-tier quota.
        if (!found.isEmpty() && found.get(0).score >= 0.82) return new Result(found.get(0).line, true, null);

        String warning = null;
        if (!key.isEmpty() && !key.equals(badKey) && System.currentTimeMillis() >= pausedUntil) {
            try {
                Subs.Choice c = Subs.parseChoice(gemini(prompt(english, found), key));
                if (c.number >= 1 && c.number <= found.size())
                    return new Result(found.get(c.number - 1).line, true, null);
                if (!c.translation.isEmpty()) return new Result(c.translation, false, null);
            } catch (HttpError e) {
                if (e.code == 429) {
                    pausedUntil = System.currentTimeMillis() + 60_000;
                    warning = "سهمیه کلید AI پر شد، یک دقیقه مترجم رایگان.";
                } else if (e.code == 400 || e.code == 401 || e.code == 403) {
                    badKey = key;
                    warning = "کلید AI قبول نشد (" + e.code + "). کلید رو عوض کن.";
                } else {
                    warning = "کلید AI خطا داد (" + e.code + ").";
                }
            } catch (IOException | JSONException e) {
                warning = "AI جواب نداد، مترجم رایگان.";
            }
        }
        if (google == null) throw googleError;
        if (!found.isEmpty() && found.get(0).score >= 0.5) return new Result(found.get(0).line, true, warning);
        return new Result(google, false, warning);
    }

    private static String prompt(String english, List<Subs.Match> found) {
        StringBuilder p = new StringBuilder("A speech recognizer heard this line from the game Silent Hill 2 "
                + "(it may contain mistakes): \"").append(english).append("\"\n");
        if (found.isEmpty()) {
            return p.append("Reply exactly as 0|<natural colloquial Persian translation>.").toString();
        }
        p.append("If one Persian subtitle below is that line, reply with its number only. "
                + "Otherwise reply as 0|<natural colloquial Persian translation>.\n");
        for (int i = 0; i < found.size(); i++) p.append(i + 1).append(". ").append(found.get(i).line).append('\n');
        return p.toString();
    }

    private static final class HttpError extends IOException {
        final int code;
        HttpError(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    // Streams are closed but the connection is not disconnected, so it is reused for the next line.
    private static String read(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code >= 300) {
            try (InputStream err = c.getErrorStream()) {
                if (err != null) Subs.readAll(err);
            }
            throw new HttpError(code);
        }
        try (InputStream in = c.getInputStream()) {
            return new String(Subs.readAll(in), StandardCharsets.UTF_8);
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(7000);
        return c;
    }

    private static String google(String english) throws IOException, JSONException {
        JSONArray parts = new JSONArray(read(open(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fa&dt=t&q="
                        + URLEncoder.encode(english, "UTF-8")))).getJSONArray(0);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) out.append(parts.getJSONArray(i).getString(0));
        return out.toString();
    }

    private static String gemini(String prompt, String key) throws IOException, JSONException {
        HttpURLConnection c = open(GEMINI);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("x-goog-api-key", key);
        c.setDoOutput(true);
        JSONObject body = new JSONObject().put("contents", new JSONArray().put(new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        return new JSONObject(read(c)).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text").trim();
    }
}

package ir.aqa.livesub;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads dialogue lines from a subtitle pak (or a zip holding one) and finds the closest line. */
final class Subs {
    static final class Match {
        final String line;
        final double score;
        Match(String line, double score) { this.line = line; this.score = score; }
    }

    private final List<String> lines = new ArrayList<>();
    private final List<Set<String>> grams = new ArrayList<>();

    Subs(List<String> source) {
        for (String s : source) {
            if (s.startsWith("(") || s.trim().isEmpty()) continue;
            lines.add(s);
            grams.add(grams(s));
        }
    }

    int size() { return lines.size(); }

    List<Match> top(String persian, int count) {
        Set<String> q = grams(persian);
        List<Match> all = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Set<String> g = grams.get(i);
            int common = 0;
            for (String x : q) if (g.contains(x)) common++;
            if (common > 0) all.add(new Match(lines.get(i), 2.0 * common / (q.size() + g.size())));
        }
        all.sort((a, b) -> Double.compare(b.score, a.score));
        return all.subList(0, Math.min(count, all.size()));
    }

    private static Set<String> grams(String s) {
        String n = " " + s.replace('ي', 'ی').replace('ك', 'ک').replace('\u200c', ' ')
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim() + " ";
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 3 <= n.length(); i++) out.add(n.substring(i, i + 3));
        return out;
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 60_000_000) throw new IOException("file too large");
        }
        return out.toByteArray();
    }

    static List<String> parse(byte[] data) throws IOException {
        if (data.length > 4 && data[0] == 'P' && data[1] == 'K') {
            try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(data))) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    if (e.getName().toLowerCase().endsWith(".pak")) return parsePak(readAll(zip));
                }
            }
            throw new IOException("no pak in zip");
        }
        return parsePak(data);
    }

    // Unreal legacy pak v3 with uncompressed entries
    private static List<String> parsePak(byte[] d) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int footer = d.length - 44;
        if (footer < 0 || b.getInt(footer) != 0x5A6F12E1 || b.getInt(footer + 4) != 3)
            throw new IOException("unsupported pak");
        b.position((int) b.getLong(footer + 8));
        string(b);
        for (int i = b.getInt(); i > 0; i--) {
            String name = string(b);
            int offset = (int) b.getLong();
            b.getLong();
            b.getLong();
            int compression = b.getInt();
            b.position(b.position() + 25);
            if (name.endsWith("Dialog.locres")) {
                if (compression != 0) throw new IOException("compressed pak");
                return parseLocres(b, offset + 53);
            }
        }
        throw new IOException("no Dialog.locres");
    }

    private static List<String> parseLocres(ByteBuffer b, int start) {
        int version = b.get(start + 16);
        b.position(start + (int) b.getLong(start + 17));
        List<String> out = new ArrayList<>();
        for (int i = b.getInt(); i > 0; i--) {
            out.add(string(b));
            if (version >= 2) b.getInt();
        }
        return out;
    }

    private static String string(ByteBuffer b) {
        int n = b.getInt();
        if (n == 0) return "";
        byte[] raw = new byte[n < 0 ? -n * 2 : n];
        b.get(raw);
        return new String(raw, 0, raw.length - (n < 0 ? 2 : 1),
                n < 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
    }
}

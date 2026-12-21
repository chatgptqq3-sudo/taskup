package ir.aqa.livesub;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Dialogue lines from a subtitle pak, with a trigram index for fast closest-line search. */
final class Subs {
    static final class Match {
        final String line;
        final double score;
        Match(String line, double score) { this.line = line; this.score = score; }
    }

    static final class Choice {
        final int number;
        final String translation;
        Choice(int number, String translation) { this.number = number; this.translation = translation; }
    }

    private static final int MAX_BYTES = 60_000_000;
    private static final Pattern CHOICE = Pattern.compile("^\\P{Nd}{0,3}?(\\p{Nd}{1,3})\\s*(?:[|:]\\s*(.*))?", Pattern.DOTALL);

    final List<String> lines = new ArrayList<>();
    private final int[] gramCount;
    private final Map<Long, int[]> index = new HashMap<>();

    Subs(List<String> source) {
        for (String s : source) {
            // captions such as "(footsteps)" are never spoken
            if (!s.startsWith("(") && !s.trim().isEmpty()) lines.add(s);
        }
        gramCount = new int[lines.size()];
        Map<Long, List<Integer>> build = new HashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            long[] grams = grams(lines.get(i));
            gramCount[i] = grams.length;
            for (long g : grams) build.computeIfAbsent(g, k -> new ArrayList<>()).add(i);
        }
        for (Map.Entry<Long, List<Integer>> e : build.entrySet()) {
            index.put(e.getKey(), e.getValue().stream().mapToInt(Integer::intValue).toArray());
        }
    }

    int size() { return lines.size(); }

    /** Best matches first, scored with the Dice coefficient of character trigrams. */
    List<Match> top(String persian, int count) {
        long[] q = grams(persian);
        int[] common = new int[lines.size()];
        for (long g : q) {
            int[] ids = index.get(g);
            if (ids != null) for (int id : ids) common[id]++;
        }
        List<Match> best = new ArrayList<>(count + 1);
        for (int i = 0; i < common.length; i++) {
            if (common[i] == 0) continue;
            double score = 2.0 * common[i] / (q.length + gramCount[i]);
            if (best.size() == count && score <= best.get(count - 1).score) continue;
            int at = best.size();
            while (at > 0 && best.get(at - 1).score < score) at--;
            best.add(at, new Match(lines.get(i), score));
            if (best.size() > count) best.remove(count);
        }
        return best;
    }

    private static long[] grams(String s) {
        StringBuilder n = new StringBuilder(s.length() + 2).append(' ');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 'ي') c = 'ی';
            else if (c == 'ك') c = 'ک';
            if (Character.isLetterOrDigit(c)) n.append(c);
            else if (n.charAt(n.length() - 1) != ' ') n.append(' ');
        }
        if (n.charAt(n.length() - 1) != ' ') n.append(' ');
        long[] all = new long[Math.max(0, n.length() - 2)];
        for (int i = 0; i < all.length; i++) {
            all[i] = ((long) n.charAt(i) << 32) | ((long) n.charAt(i + 1) << 16) | n.charAt(i + 2);
        }
        return java.util.Arrays.stream(all).distinct().toArray();
    }

    /** Parses the model reply: "3" picks candidate 3, "0|text" means no match, with a translation. */
    static Choice parseChoice(String reply) {
        Matcher m = CHOICE.matcher(reply.trim());
        if (!m.find()) return new Choice(0, "");
        String text = m.group(2) == null ? "" : m.group(2).trim();
        int number = 0;
        for (char c : m.group(1).toCharArray()) number = number * 10 + Character.digit(c, 10);
        return new Choice(number, text);
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("file too large");
        }
        return out.toByteArray();
    }

    static List<String> parse(byte[] data) throws IOException {
        try {
            if (data.length > 4 && data[0] == 'P' && data[1] == 'K') {
                try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                    for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                        if (e.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".pak")) return parsePak(readAll(zip));
                    }
                }
                throw new IOException("no pak in zip");
            }
            return parsePak(data);
        } catch (RuntimeException e) {
            throw new IOException("damaged file", e);
        }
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

    private static List<String> parseLocres(ByteBuffer b, int start) throws IOException {
        int version = b.get(start + 16);
        b.position(start + (int) b.getLong(start + 17));
        int count = b.getInt();
        if (count < 0 || count > b.remaining() / 4) throw new IOException("bad count");
        List<String> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(string(b));
            if (version >= 2) b.getInt();
        }
        return out;
    }

    private static String string(ByteBuffer b) throws IOException {
        int n = b.getInt();
        if (n == 0) return "";
        long size = n < 0 ? -2L * n : n;
        if (size > b.remaining()) throw new IOException("bad string");
        byte[] raw = new byte[(int) size];
        b.get(raw);
        return new String(raw, 0, raw.length - (n < 0 ? 2 : 1),
                n < 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
    }
}

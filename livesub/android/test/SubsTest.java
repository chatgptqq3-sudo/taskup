package ir.aqa.livesub;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Plain-JDK tests; the pak is built here, so no game data is needed. */
public class SubsTest {
    static int checks;
    static void check(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    static ByteBuffer le(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }
    static void str(ByteArrayOutputStream o, String s) throws IOException {
        byte[] b = (s + "\0").getBytes(StandardCharsets.UTF_16LE);
        o.write(le(4).putInt(-b.length / 2).array()); o.write(b);
    }

    static byte[] pak(List<String> lines) throws IOException {
        ByteArrayOutputStream loc = new ByteArrayOutputStream();
        loc.write(new byte[16]); loc.write(3); loc.write(le(8).putLong(25).array());
        loc.write(le(4).putInt(lines.size()).array());
        for (String s : lines) { str(loc, s); loc.write(le(4).putInt(1).array()); }
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(new byte[53]); p.write(loc.toByteArray());
        int indexAt = p.size();
        str(p, "../../../x/"); p.write(le(4).putInt(1).array()); str(p, "Localization/Dialog/en/Dialog.locres");
        p.write(le(53).putLong(0).putLong(loc.size()).putLong(loc.size()).array());
        int size = p.size() - indexAt;
        p.write(0);
        p.write(le(44).putInt(0x5A6F12E1).putInt(3).putLong(indexAt).putLong(size).array());
        return p.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        List<String> src = List.of("سلام، حالت چطوره؟", "(صدای پا)", "من باید برم خونه.", "کلید کجاست؟", "");
        byte[] pak = pak(src);
        check(Subs.parse(pak).equals(src), "parse pak");
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) { z.putNextEntry(new ZipEntry("a_P.pak")); z.write(pak); }
        check(Subs.parse(zip.toByteArray()).equals(src), "parse zip");

        Subs s = new Subs(src);
        check(s.size() == 3, "captions and blanks skipped");
        check(s.top("من باید برم خانه", 2).get(0).line.equals("من باید برم خونه."), "fuzzy match");
        check(s.top("كليد كجاست", 1).get(0).score > 0.99, "arabic letters normalised");
        check(s.top("qqqq", 5).isEmpty(), "no match");
        check(s.top("", 5).isEmpty(), "empty query");

        check(Subs.parseChoice("3").number == 3, "number");
        check(Subs.parseChoice("۲").number == 2, "persian digit");
        Subs.Choice c = Subs.parseChoice("0|بریم");
        check(c.number == 0 && c.translation.equals("بریم"), "translation");
        check(Subs.parseChoice("no idea").number == 0, "garbage");

        Random r = new Random(1);
        for (int i = 0; i < 3000; i++) {
            byte[] bad = i % 2 == 0 ? Arrays.copyOf(pak, r.nextInt(pak.length)) : pak.clone();
            if (i % 2 == 1) for (int k = 0; k < 8; k++) bad[r.nextInt(bad.length)] = (byte) r.nextInt();
            try { Subs.parse(bad); } catch (IOException expected) { }
        }
        check(true, "damaged files never crash");
        System.out.println("OK " + checks + " checks");
    }
}

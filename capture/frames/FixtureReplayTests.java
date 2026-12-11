// SPDX-License-Identifier: GPL-3.0-or-later
//
// Replays real watch messages (services/*/fixtures/*.txt) through Watch Bridge's WatchRouter, so a
// change that breaks a message a real watch sends fails here. Each fixture holds the messages from
// the watch in one recording, one per line (FrameDecoder.fixtureLine), made with
//   capture/make-fixture.sh frames-....txt PROFILE services/<name>/fixtures/<what>.txt
// and reviewed for personal data before it was committed.
//
// A message fails the test when the router throws, or when it ends in unhandled(...) and no
// "# allow-unhandled: <text>" line in the file names part of that call. One router per file, so
// state carries from message to message as in the recording.
//
//   java FixtureReplayTests <repo root>

import io.github.nicosp.watchbridge.services.FrameDecoder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

public class FixtureReplayTests {
    static int pass, fail;
    static void ok(String what, boolean good) {
        if (good) pass++; else { fail++; System.out.println("  FAIL " + what); }
    }

    public static void main(String[] a) throws IOException {
        // the line format is exact both ways
        byte[] hm = { 0, 0, '{', '"', 'a', '"', ':', '1', '}' };
        ok("fixture line: prefix as hex, then the text", FrameDecoder.fixtureLine("/p", hm).equals("/p\t0000\t{\"a\":1}"));
        ok("fixture line round trip (text)", Arrays.equals(FrameDecoder.fixturePayload(FrameDecoder.fixtureLine("/p", hm)), hm));
        byte[] bin = { 4, 2, 1, '{', 10, (byte) 0xff };
        ok("fixture line round trip (binary)", FrameDecoder.fixtureLine("/p", bin).endsWith("\t") && Arrays.equals(FrameDecoder.fixturePayload(FrameDecoder.fixtureLine("/p", bin)), bin));
        byte[] utf = "{\"t\":\"café\"}".getBytes(StandardCharsets.UTF_8);
        ok("fixture line round trip (UTF-8 text)", Arrays.equals(FrameDecoder.fixturePayload(FrameDecoder.fixtureLine("/p", utf)), utf));
        ok("not a fixture line", FrameDecoder.fixturePayload("# a comment") == null && FrameDecoder.fixturePayload("/p\tzz\t") == null);

        Path root = Paths.get(a.length > 0 ? a[0] : ".");
        List<Path> files;
        try (Stream<Path> s = Files.walk(root.resolve("services"))) {
            files = s.filter(p -> p.getParent() != null && p.getParent().getFileName().toString().equals("fixtures")
                                  && p.toString().endsWith(".txt")).sorted().collect(Collectors.toList());
        }
        ok("there are fixtures", !files.isEmpty());
        int messages = 0;
        for (Path f : files) {
            String name = root.relativize(f).toString();
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            List<String> allowed = new ArrayList<>();
            for (String l : lines) if (l.startsWith("# allow-unhandled:")) allowed.add(l.substring(18).trim());
            FrameDecoder d = new FrameDecoder(new PrintStream(OutputStream.nullOutputStream()));
            int n = 0, bad = 0;
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i);
                if (l.isEmpty() || l.startsWith("#")) continue;
                byte[] p = FrameDecoder.fixturePayload(l);
                if (p == null) { ok(name + ":" + (i + 1) + " is a fixture line", false); bad++; continue; }
                n++;
                String profile = l.substring(0, l.indexOf('\t'));
                List<String> calls = d.replay(profile, p);
                for (String c : calls) {
                    boolean good = !c.startsWith("error: ")
                        && (!c.startsWith("unhandled(") || allowed.stream().anyMatch(c::contains));
                    if (!good) { ok(name + ":" + (i + 1) + " " + c, false); bad++; }
                }
            }
            ok(name + ": " + n + " messages", n > 0 && bad == 0);
            messages += n;
        }
        System.out.println("  FixtureReplayTests: " + files.size() + " fixtures, " + messages + " watch messages");
        System.out.println("  FixtureReplayTests: RESULT pass=" + pass + " fail=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}

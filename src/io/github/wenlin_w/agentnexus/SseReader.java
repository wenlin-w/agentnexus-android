package io.github.wenlin_w.agentnexus;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Reads a text/event-stream (no Android dependencies, so it can be tested on the JVM). */
final class SseReader {
    /** id: the event's id, or the last one an earlier event gave ("" if none). */
    interface Handler { void onEvent(String event, String data, String id) throws IOException; }

    private SseReader() {}

    /** Calls handler for every event until the stream ends or fails. */
    static void read(InputStream in, Handler handler) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String event = "message", id = "";
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) {
            if (line.isEmpty()) { // end of one event
                if (data.length() > 0) {
                    handler.onEvent(event, data.toString(), id);
                }
                event = "message";
                data.setLength(0);
            } else if (line.startsWith(":")) {
                // comment (keep-alive ping)
            } else if (line.startsWith("id:")) {
                id = line.substring(3).trim();
            } else if (line.startsWith("event:")) {
                event = line.substring(6).trim();
            } else if (line.startsWith("data:")) {
                if (data.length() > 0) data.append('\n');
                String d = line.substring(5);
                data.append(d.startsWith(" ") ? d.substring(1) : d);
            }
        }
    }

    /** "1.2.10" vs "1.2.9": positive if a is newer. Non-numeric parts count as 0;
     *  a release sorts after its release candidates (1.2.3-rc1), which sort
     *  after its development builds (1.2.3-dev4); rc2 after rc1. */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("-", 2), pb = b.split("-", 2);
        String[] x = pa[0].split("\\."), y = pb[0].split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        String ra = pa.length > 1 ? pa[1] : "", rb = pb.length > 1 ? pb[1] : "";
        if (ra.equals(rb)) return 0;
        if (ra.isEmpty()) return 1;
        if (rb.isEmpty()) return -1;
        boolean xa = ra.startsWith("rc"), xb = rb.startsWith("rc");
        if (xa != xb) return xa ? 1 : -1;
        int c = Integer.compare(num(ra.replaceAll("^[^0-9]*", "")), num(rb.replaceAll("^[^0-9]*", "")));
        return c != 0 ? c : ra.compareTo(rb);
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9].*$", "")); } catch (NumberFormatException e) { return 0; }
    }
}

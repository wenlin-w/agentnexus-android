package io.github.wenlin_w.agentnexus;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.CookieManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** App-wide settings and HTTP helpers. */
final class Nexus {
    static final String VERSION = BuildInfo.VERSION;
    static final String PREFS = "nexus";

    private Nexus() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The server origin, e.g. https://nexus.example.com ("" until set up). */
    static String server(Context c) {
        return prefs(c).getString("server", "");
    }

    static void setServer(Context c, String origin) {
        prefs(c).edit().putString("server", origin).remove("noteLastId").apply(); // (ids are the server's)
    }

    /** Normalizes user input to an origin: adds https://, drops path and trailing slash. */
    static String normalize(String input) {
        String s = input.trim();
        if (s.isEmpty()) return "";
        if (!s.contains("://")) s = "https://" + s;
        Uri u = Uri.parse(s);
        if (u.getHost() == null || u.getHost().isEmpty()) return "";
        String scheme = u.getScheme() == null ? "https" : u.getScheme().toLowerCase();
        if (!scheme.equals("https") && !scheme.equals("http")) return "";
        return scheme + "://" + u.getHost().toLowerCase() + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    /** The login cookie the WebView holds for the server (HttpOnly cookies included). */
    static String cookie(Context c) {
        String server = server(c);
        if (server.isEmpty()) return null;
        try {
            String v = CookieManager.getInstance().getCookie(server);
            return v == null || !v.contains("nx_sid=") ? null : v;
        } catch (Exception e) { // WebView provider missing or updating
            return null;
        }
    }

    static String userAgent() {
        return "AgentNexusApp/" + VERSION + " (Android " + android.os.Build.VERSION.RELEASE + ")";
    }

    static HttpURLConnection open(Context c, String path, String method) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(server(c) + path).openConnection();
        h.setRequestMethod(method);
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setRequestProperty("User-Agent", userAgent());
        String ck = cookie(c);
        if (ck != null) h.setRequestProperty("Cookie", ck);
        if (!"GET".equals(method)) h.setRequestProperty("Origin", server(c)); // the server checks it on writes
        return h;
    }

    /** POSTs JSON; returns the HTTP status. */
    static int postJson(Context c, String path, String json) throws IOException {
        HttpURLConnection h = open(c, path, "POST");
        try {
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            h.setFixedLengthStreamingMode(body.length);
            try (OutputStream o = h.getOutputStream()) { o.write(body); }
            return h.getResponseCode();
        } finally {
            h.disconnect();
        }
    }

    /** GETs a JSON (or any text) body; null unless 200. */
    static String getText(Context c, String path) throws IOException {
        HttpURLConnection h = open(c, path, "GET");
        try {
            if (h.getResponseCode() != 200) return null;
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < (1 << 20)) b.write(buf, 0, n);
                return b.toString("UTF-8");
            }
        } finally {
            h.disconnect();
        }
    }
}

package io.github.wenlin_w.agentnexus;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Keeps what happened before the app died: the stack trace of an uncaught
 * exception, plus notes such as the WebView renderer going away. The next
 * start shows it so it can be copied and reported.
 */
final class CrashLog {
    private CrashLog() {}

    private static boolean installed;

    private static File file(Context c) { return new File(c.getApplicationContext().getFilesDir(), "crash.txt"); }

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                append(app, "崩溃（线程 " + t.getName() + "）：\n" + sw);
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** Adds a line (with time and versions) to the log. */
    static synchronized void append(Context c, String what) {
        String head = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                + " · App " + Nexus.VERSION + " · Android " + Build.VERSION.RELEASE + " · " + Build.MANUFACTURER + " " + Build.MODEL;
        try (FileOutputStream out = new FileOutputStream(file(c), true)) {
            out.write((head + "\n" + what + "\n\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    /** The log since it was last shown (null if empty), and clears it. */
    static synchronized String take(Context c) {
        File f = file(c);
        if (!f.exists()) return null;
        try {
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            f.delete();
            if (s.length() > 20000) s = s.substring(s.length() - 20000);
            return s.trim().isEmpty() ? null : s;
        } catch (Throwable e) {
            f.delete();
            return null;
        }
    }
}

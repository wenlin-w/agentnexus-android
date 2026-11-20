package io.github.wenlin_w.agentnexus;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads text aloud with the phone's own TTS engine (Android WebView has no
 * speechSynthesis). The page hands over chunks with a language each; when the
 * last chunk of a run finishes (or fails, or is cut off) {@link Listener#done}
 * fires with that run's id.
 */
final class Speaker {
    interface Listener { void done(int run, String state); }

    private final Context ctx;
    private final Listener listener;
    private TextToSpeech tts;
    private boolean ready;
    private final List<String[]> pending = new ArrayList<>(); // chunks waiting for the engine to start
    private int run, pendingRun;
    private String lastId;

    Speaker(Context ctx, Listener listener) { this.ctx = ctx.getApplicationContext(); this.listener = listener; }

    synchronized int speak(String json) {
        List<String[]> chunks = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String t = o.optString("text").trim();
                if (!t.isEmpty()) chunks.add(new String[]{t, o.optString("lang", "zh-CN")});
            }
        } catch (Exception e) { return 0; }
        stopLocked();
        run++;
        if (chunks.isEmpty()) return run;
        if (tts == null) {
            tts = new TextToSpeech(ctx, status -> onInit(status));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { finished(id, "end"); }
                @Override public void onError(String id) { finished(id, "error"); }
                @Override public void onStop(String id, boolean interrupted) { finished(id, "stop"); }
            });
        }
        if (!ready) { pending.clear(); pending.addAll(chunks); pendingRun = run; return run; }
        queue(run, chunks);
        return run;
    }

    synchronized void stop() { stopLocked(); }

    synchronized void shutdown() {
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        ready = false;
        pending.clear();
    }

    private void stopLocked() {
        int was = run;
        boolean active = lastId != null || !pending.isEmpty();
        pending.clear();
        lastId = null;
        if (tts != null && ready) tts.stop();
        if (active) listener.done(was, "stop");
    }

    private synchronized void onInit(int status) {
        if (tts == null) return;
        if (status != TextToSpeech.SUCCESS) {
            int r = pendingRun;
            boolean had = !pending.isEmpty();
            tts.shutdown(); tts = null; pending.clear();
            if (had) listener.done(r, "error");
            return;
        }
        ready = true;
        if (!pending.isEmpty() && pendingRun == run) queue(run, new ArrayList<>(pending));
        pending.clear();
    }

    private void queue(int r, List<String[]> chunks) {
        Locale current = null;
        int max = TextToSpeech.getMaxSpeechInputLength() - 1;
        int n = 0;
        for (String[] c : chunks) {
            Locale want = Locale.forLanguageTag(c[1]);
            if (!want.equals(current)) {
                int res = tts.setLanguage(want);
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale.getDefault());
                current = want;
            }
            String t = c[0];
            for (int i = 0; i < t.length(); i += max) {
                String id = r + ":" + (n++);
                tts.speak(t.substring(i, Math.min(t.length(), i + max)), TextToSpeech.QUEUE_ADD, new Bundle(), id);
                lastId = id;
            }
        }
    }

    private void finished(String id, String state) {
        int r;
        synchronized (this) {
            boolean last = id.equals(lastId);
            if (!last && "end".equals(state)) return; // a middle chunk
            if (!id.startsWith(run + ":") || lastId == null) return; // an old run, already reported
            lastId = null;
            r = run;
        }
        listener.done(r, state);
    }
}

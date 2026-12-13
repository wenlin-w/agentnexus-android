package io.github.wenlin_w.agentnexus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/**
 * Keeps one connection to the server's notification stream (/v1/notify/stream)
 * and shows what arrives as system notifications. It runs as a foreground
 * service so it works on phones without Google services; the ongoing
 * "connected" notification can be hidden in the system settings.
 */
public class NotifyService extends Service {
    static final String TAG = "AgentNexus";
    static final String CH_STATUS = "status", CH_ALERT = "alert", CH_DONE = "done";
    static final int ID_STATUS = 1;

    /** Last connection state, shown in the app's settings page. */
    static volatile String state = "未启动";
    static volatile long connectedSince = 0;

    private volatile boolean running;
    private volatile HttpURLConnection conn;
    private Thread worker;
    private final Object wake = new Object();
    private ConnectivityManager.NetworkCallback netCallback;

    static void start(Context c) {
        if (Nexus.server(c).isEmpty()) return;
        Intent i = new Intent(c, NotifyService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception e) { // e.g. not allowed from the background right now
            Log.w(TAG, "start service", e);
        }
    }

    /** Reconnect now (after login, a server change or the network coming back). */
    static void kick(Context c) {
        Intent i = new Intent(c, NotifyService.class).setAction("kick");
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception e) {
            Log.w(TAG, "kick service", e);
        }
    }

    static void createChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel st = new NotificationChannel(CH_STATUS, "后台连接", NotificationManager.IMPORTANCE_MIN);
        st.setDescription("保持与 AgentNexus 的连接（可以在这里把它隐藏）");
        st.setShowBadge(false);
        NotificationChannel alert = new NotificationChannel(CH_ALERT, "授权和错误", NotificationManager.IMPORTANCE_HIGH);
        alert.setDescription("agent 请求授权、提问或出错");
        NotificationChannel done = new NotificationChannel(CH_DONE, "完成和其他", NotificationManager.IMPORTANCE_DEFAULT);
        done.setDescription("agent 完成一轮、新机器申请接入、测试通知");
        nm.createNotificationChannel(st);
        nm.createNotificationChannel(alert);
        nm.createNotificationChannel(done);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        createChannels(this);
        goForeground("正在连接…");
        running = true;
        worker = new Thread(this::loop, "nexus-notify");
        worker.start();
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        netCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { wakeUp(); }
        };
        try { cm.registerDefaultNetworkCallback(netCallback); } catch (Exception e) { netCallback = null; }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground(state); // every startForegroundService() must be followed by startForeground()
        if (intent != null && "kick".equals(intent.getAction())) {
            HttpURLConnection c = conn;
            if (c != null) c.disconnect(); // drop the old stream; the loop reconnects
            wakeUp();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (netCallback != null) {
            try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(netCallback); } catch (Exception ignored) {}
        }
        HttpURLConnection c = conn;
        if (c != null) c.disconnect();
        wakeUp();
        state = "已停止";
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void wakeUp() {
        synchronized (wake) { wake.notifyAll(); }
    }

    private void sleep(long ms) {
        synchronized (wake) {
            try { wake.wait(ms); } catch (InterruptedException ignored) {}
        }
    }

    private void loop() {
        long backoff = 2000;
        while (running) {
            if (Nexus.server(this).isEmpty()) { setState("未设置服务器"); sleep(60000); continue; }
            if (Nexus.cookie(this) == null) { setState("请在 App 里登录"); sleep(30000); continue; }
            setState("正在连接…");
            long started = System.currentTimeMillis();
            try {
                stream();
            } catch (IOException e) {
                Log.i(TAG, "stream ended: " + e);
            } catch (Exception e) {
                Log.w(TAG, "stream failed", e);
            } finally {
                conn = null;
                connectedSince = 0;
            }
            if (!running) break;
            if (System.currentTimeMillis() - started > 60000) backoff = 2000; // it was up for a while: retry soon
            setState("连接断开，" + (backoff / 1000) + " 秒后重试");
            sleep(backoff);
            backoff = Math.min(backoff * 2, 60000);
        }
    }

    private void stream() throws IOException {
        HttpURLConnection h = Nexus.open(this, "/v1/notify/stream", "GET");
        h.setReadTimeout(75000); // the server pings every 25 s
        h.setRequestProperty("Accept", "text/event-stream");
        // the last notification seen: the server sends what came after it
        // (missed while reconnecting or asleep)
        String last = Nexus.prefs(this).getString("noteLastId", "");
        if (!last.isEmpty()) h.setRequestProperty("Last-Event-ID", last);
        conn = h;
        int code = h.getResponseCode();
        if (code == 401) {
            setState("登录已失效，请在 App 里重新登录");
            sleep(30000);
            return;
        }
        if (code != 200) throw new IOException("HTTP " + code);
        try (InputStream in = h.getInputStream()) {
            SseReader.read(in, (event, data, id) -> {
                if ("hello".equals(event)) {
                    connectedSince = System.currentTimeMillis();
                    setState("已连接到 " + h.getURL().getHost());
                } else if ("note".equals(event)) {
                    try { show(new JSONObject(data)); } catch (Exception e) { Log.w(TAG, "bad note", e); }
                    if (!id.isEmpty()) Nexus.prefs(this).edit().putString("noteLastId", id).apply();
                } else if ("retract".equals(event)) { // answered elsewhere, or over
                    try {
                        getSystemService(NotificationManager.class).cancel(notificationId(new JSONObject(data).optString("tag")));
                    } catch (Exception e) { Log.w(TAG, "bad retract", e); }
                }
            });
        } finally {
            h.disconnect();
        }
    }

    private void setState(String s) {
        if (s.equals(state)) return;
        state = s;
        goForeground(s);
    }

    private void goForeground(String text) {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = builder(CH_STATUS)
                .setContentTitle("AgentNexus")
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
            else startForeground(ID_STATUS, n);
        } catch (Exception e) {
            Log.w(TAG, "startForeground", e);
        }
    }

    private Notification.Builder builder(String channel) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_stat).setColor(0xff5b5bd6);
    }

    /** One notification from the server (the same payload Web Push gets). */
    private void show(JSONObject n) {
        String kind = n.optString("kind"), tag = n.optString("tag", kind);
        String sid = n.optString("sessionId"), reqId = n.optString("requestId");
        int id = notificationId(tag);
        boolean alert = "permission".equals(kind) || "error".equals(kind);
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("path", n.optString("url", "/"));
        PendingIntent pi = PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String body = n.optString("body");
        Notification.Builder b = builder(alert ? CH_ALERT : CH_DONE)
                .setContentTitle(n.optString("title", "AgentNexus"))
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(alert ? Notification.CATEGORY_MESSAGE : Notification.CATEGORY_STATUS);
        if (n.has("badge")) b.setNumber(n.optInt("badge"));
        JSONArray actions = n.optJSONArray("actions");
        if (actions != null && !sid.isEmpty() && !reqId.isEmpty()) {
            for (int i = 0; i < actions.length(); i++) {
                JSONObject a = actions.optJSONObject(i);
                if (a == null) continue;
                String act = a.optString("action");
                if (!"allow".equals(act) && !"deny".equals(act)) continue;
                Intent ai = new Intent(this, ActionReceiver.class)
                        .putExtra("decision", act).putExtra("sessionId", sid).putExtra("requestId", reqId).putExtra("notificationId", id);
                PendingIntent api = PendingIntent.getBroadcast(this, id * 2 + i, ai, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                b.addAction(new Notification.Action.Builder(null, a.optString("title", act), api).build());
            }
        }
        try {
            getSystemService(NotificationManager.class).notify(id, b.build());
        } catch (SecurityException e) { // notifications not allowed
            Log.w(TAG, "notify", e);
        }
    }

    /** Same tag, same notification (a newer one replaces it); never the status id. */
    static int notificationId(String tag) {
        int h = tag.hashCode() & 0x7fffffff;
        return h == ID_STATUS ? 2 : h;
    }
}

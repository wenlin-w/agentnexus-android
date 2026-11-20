package io.github.wenlin_w.agentnexus;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

/** 允许 / 拒绝 buttons on a permission notification. */
public class ActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult pending = goAsync();
        final Context c = context.getApplicationContext();
        final String decision = intent.getStringExtra("decision");
        final String sid = intent.getStringExtra("sessionId"), reqId = intent.getStringExtra("requestId");
        final int id = intent.getIntExtra("notificationId", 0);
        new Thread(() -> {
            String result;
            try {
                JSONObject body = new JSONObject().put("decision", decision);
                int code = Nexus.postJson(c, "/v1/sessions/" + sid + "/permissions/" + reqId, body.toString());
                result = code == 200 ? ("allow".equals(decision) ? "✓ 已允许" : "✓ 已拒绝")
                        : code == 404 || code == 409 ? "这个请求已经处理过了" : "操作失败（HTTP " + code + "），请打开 App 处理";
            } catch (Exception e) {
                Log.w(NotifyService.TAG, "permission action", e);
                result = "操作失败：" + e.getMessage();
            }
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, NotifyService.CH_DONE) : new Notification.Builder(c);
            nm.notify(id, b.setSmallIcon(R.drawable.ic_stat).setColor(0xff5b5bd6)
                    .setContentTitle("AgentNexus").setContentText(result).setAutoCancel(true)
                    .setTimeoutAfter(8000).build());
            pending.finish();
        }, "nexus-action").start();
    }
}

package io.github.wenlin_w.agentnexus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the notification connection after a reboot or an app update. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        NotifyService.start(context);
    }
}

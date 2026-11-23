package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts WatchService on boot so a remembered watch reconnects silently without
 * the user opening the app. The service's reconnect loop handles the rest.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
            || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)
            || "android.intent.action.MY_PACKAGE_REPLACED".equals(a)) {
            ctx.startForegroundService(new Intent(ctx, WatchService.class));
        }
    }
}

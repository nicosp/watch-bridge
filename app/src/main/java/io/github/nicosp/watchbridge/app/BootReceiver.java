package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Starts WatchService on boot so a remembered watch reconnects silently without
 * the user opening the app. The service's reconnect loop handles the rest. Only once a watch
 * has been set up: before that the service has nothing to do, and Android would refuse to run it
 * as a "connected device" service without the permissions setup grants.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
            || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)
            || "android.intent.action.MY_PACKAGE_REPLACED".equals(a)) {
            // the ring stays muted if the phone restarted while the watch had muted a call (RingerMute);
            // its setting is in credential-protected storage, readable once the phone is unlocked
            if (!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)) {
                SelfStart.settled(ctx);
                try { RingerMute.restore(ctx); } catch (RuntimeException e) { Log.w("BootReceiver", "ring volume: " + e); }
            }
            if (!WatchStore.hasRemembered(ctx)) return;
            ctx.startForegroundService(new Intent(ctx, WatchService.class));
        }
    }
}

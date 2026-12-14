package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.os.Build;

import io.github.nicosp.watchbridge.services.HealthWireCodec;
import io.github.nicosp.watchbridge.services.ShealthSync;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * What the phone sends on its own schedule while a watch is connected, as the stock phone does:
 * the weather every hour (opening /system/weather2 if the watch hasn't), and every 30 minutes
 * today's health summary plus, as Samsung Health, a history request.
 */
final class PeriodicPushes {
    private final Context ctx;
    private final BooleanSupplier connected;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> weather, health;

    PeriodicPushes(Context ctx, BooleanSupplier connected) { this.ctx = ctx; this.connected = connected; }

    /** (Re)starts for a new connection. healthOn: the phone can store health data (Features.available). */
    synchronized void start(ServiceChannel weatherCh, ServiceChannel healthCh, boolean healthOn) {
        if (weather != null) weather.cancel(false);
        weather = timer.scheduleWithFixedDelay(() -> {
            if (weatherCh == null || !connected.getAsBoolean()) return;
            byte[] d = WeatherSource.data(ctx, true);
            if (d != null) weatherCh.send(d);                            // opens /system/weather2 if the watch hasn't
        }, 60, 60, TimeUnit.MINUTES);
        if (health != null) { health.cancel(false); health = null; }
        if (!healthOn) return;                                           // no Health Connect: no health sync at all
        health = timer.scheduleWithFixedDelay(() -> {
            if (healthCh == null || !connected.getAsBoolean()) return;
            ShealthSync sh = HealthBridge.SYNC;
            // The summary request is for watches without the full sync: a Watch3 that sent its health
            // capability doesn't know it ("UNKNOW MESSAGE", HEALTH-WIRE.md) and never answers.
            if (!sh.capabilityReceived) healthCh.send(HealthWireCodec.tileRequest().getBytes(StandardCharsets.UTF_8));
            if (Features.healthFull(ctx) && sh.capabilityReceived)       // ask for history, as Samsung Health's periodic job
                healthCh.send(sh.request(sh.requestDataBody(Build.MODEL)).getBytes(StandardCharsets.UTF_8));
        }, 1, 30, TimeUnit.MINUTES);
    }

    void shutdown() { timer.shutdownNow(); }
}

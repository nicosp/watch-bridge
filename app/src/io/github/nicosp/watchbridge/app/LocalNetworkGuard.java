package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WebProxy;

/**
 * The web proxy's policy on top of WebProxy's own (public addresses, web ports): also refuse
 * anything on the phone's own networks, i.e. on-link routes (e.g. an IPv6 home LAN) and the
 * phone's own addresses, so watch apps can't reach the user's local devices through the phone.
 */
final class LocalNetworkGuard {
    private LocalNetworkGuard() {}

    static WebProxy.Policy wrap(Context ctx, WebProxy.Policy base) {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        return (a, port) -> {
            if (!base.allowed(a, port)) return false;
            try {
                for (Network n : cm.getAllNetworks()) {
                    LinkProperties lp = cm.getLinkProperties(n); if (lp == null) continue;
                    for (RouteInfo r : lp.getRoutes()) if (!r.hasGateway() && r.matches(a)) return false;
                    for (LinkAddress la : lp.getLinkAddresses()) if (la.getAddress().equals(a)) return false;
                }
            } catch (Exception e) {                                       // unsure: refuse, and say why
                Log.w("WebProxy", "local network check failed, refusing " + a.getHostAddress() + ": " + e);
                return false;
            }
            return true;
        };
    }
}

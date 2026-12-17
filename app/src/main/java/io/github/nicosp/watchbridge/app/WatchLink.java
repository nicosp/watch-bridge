package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.transport.SapConnection;

/**
 * One SAP link to the watch, whatever carries it. The Bluetooth link is always there while the
 * watch is connected; others (Wi-Fi Direct, docs/re/WIFI-DIRECT.md) come and go for file transfers.
 * Code that moves files asks SaftHub for the preferred link and never needs to know which it is.
 */
interface WatchLink {
    /** The SAP connection on this link. */
    SapConnection sap();
    /** For logs: "Bluetooth", "Wi-Fi Direct". */
    String name();
    /** Files prefer the link with the highest preference that offers the service. */
    int preference();
    /** This transport's SAFT sender settings (chunk size, pacing, timeouts). */
    Saft.Settings saftSettings();
}

package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.transport.SapConnection;

/** The SAP link over Bluetooth RFCOMM: every service, for as long as the watch is connected. */
final class BluetoothLink implements WatchLink {
    private final SapConnection sap;
    BluetoothLink(SapConnection sap) { this.sap = sap; }
    @Override public SapConnection sap() { return sap; }
    @Override public String name() { return "Bluetooth"; }
    @Override public int preference() { return 0; }
    @Override public Saft.Settings saftSettings() { return Saft.Settings.BLUETOOTH; }
}

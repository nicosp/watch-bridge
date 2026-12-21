package io.github.nicosp.watchbridge.app;

import android.bluetooth.BluetoothDevice;
import android.os.ParcelUuid;

import io.github.nicosp.watchbridge.transport.SapProtocol;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Whether a Bluetooth device is a Tizen watch Watch Bridge can use, as Samsung's apps tell
 * (docs/services/hostmanager/OOBE-WEARABLE.md §1.2, §1.3, §1.11): the model name without its
 * "(XXXX)" ending, and on Samsung phones the manufacturer data. Neither knows a renamed watch on
 * another phone, so the Bluetooth service Samsung Accessory Service connects to counts too.
 */
final class WatchDetector {
    private WatchDetector() {}

    private static final String MODELS = "Gear S2|Gear S3|Gear Sport|Galaxy Watch|Galaxy Watch Active|Galaxy Watch Active2|Galaxy Watch ?3";
    /** A supported model's name, with or without an ending in brackets; also the filter for the system's search dialog. */
    static final Pattern NAME = Pattern.compile("^\\s*(" + MODELS + ")\\s*(\\(.*)?$", Pattern.CASE_INSENSITIVE);
    /** Samsung devices that say by name that they are something else, whatever services they offer. */
    private static final Pattern OTHER = Pattern.compile(
        "^\\s*(Galaxy Watch ?([4-9]|\\d{2,}|FE|Ultra).*|Galaxy (Buds|Fit|Ring|Aero).*|Gear (Fit|IconX|Circle).*|(Galaxy )?Gear( 2( Neo| Lite)?| S)?\\s*(\\(.*)?)$",
        Pattern.CASE_INSENSITIVE);

    /** Any of the three may be null or empty: not known. */
    static boolean isWatch(String name, byte[] manufacturerData, Collection<UUID> services) {
        if (name != null && NAME.matcher(name).matches()) return true;
        if (name != null && OTHER.matcher(name).matches()) return false;
        return isTizenWatchData(manufacturerData) || (services != null && services.contains(SapProtocol.SAP_RFCOMM_UUID));
    }

    /** Samsung's manufacturer data with its 4-byte header: version 1, service 2, plugin 1. Type 0xFF
     *  says a device id follows, which only the Wear OS watches have. */
    static boolean isTizenWatchData(byte[] d) {
        return d != null && d.length > 9 && d[4] == 1 && d[5] == 0 && d[6] == 2 && d[7] == 0 && d[8] == 1
            && (d.length == 10 || d[10] != (byte) 0xFF);
    }

    /** Needs BLUETOOTH_CONNECT (SecurityException without it). */
    static boolean isWatch(BluetoothDevice d) {
        Set<UUID> services = new HashSet<>();
        ParcelUuid[] uuids = d.getUuids();                                  // as Android stored them when pairing
        if (uuids != null) for (ParcelUuid u : uuids) if (u != null) services.add(u.getUuid());
        return isWatch(d.getName(), manufacturerData(d), services);
    }

    /** Only Samsung's Android has this call; null elsewhere, or when it isn't allowed. */
    private static byte[] manufacturerData(BluetoothDevice d) {
        if (!"samsung".equals(android.os.Build.MANUFACTURER.toLowerCase(Locale.ROOT))) return null;
        try { return (byte[]) BluetoothDevice.class.getMethod("semGetManufacturerData").invoke(d); }
        catch (ReflectiveOperationException | RuntimeException e) { return null; }
    }
}

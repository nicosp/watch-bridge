// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.transport;

/**
 * What each SAP protocol version adds, in one place. The version is the one agreed in the peer
 * handshake (SapProtocol.negotiateVersion); the transport asks these instead of comparing numbers.
 *
 * <pre>
 *   512   oldest version a Tizen watch speaks (older: refused)
 *   513   CRC on every frame, and sequence numbers on every reliable one, whatever the modes
 *   518   peer description carries a 36-byte unique id
 *   769   peer description carries the device category; the classic handshake ends with SUCCESS
 *   770   WSM identities are the unique ids, not Bluetooth addresses; session ids up to 1021
 *   771   compression flag and service count in the peer description; the reserved capability
 *         session (1020); session ids up to 992
 *   773   WSM authentication protocol 2
 *   774   role flags in capability answers
 *   1025  1-byte length fields (small CSDU); SAP-Lite accessories; security can be skipped
 * </pre>
 */
public final class SapVersion {
    public static final int MIN_SUPPORTED = 512, FIXED_FRAMING = 513, UNIQUE_ID = 518, DEVICE_CATEGORY = 769,
        UNIQUE_ID_IDENTITY = 770, COMPRESSION_FIELDS = 771, AUTH_V2 = 773, CAP_ROLE_FLAGS = 774, SHORT_LENGTHS = 1025;
    private SapVersion() {}

    /** The watch's version is one a Tizen watch speaks. */
    public static boolean supported(int v) { return v >= MIN_SUPPORTED; }
    /** The peer description has the 36-byte unique id. */
    public static boolean hasUniqueId(int v) { return v >= UNIQUE_ID; }
    /** The peer description has the device category byte. */
    public static boolean hasDeviceCategory(int v) { return v >= DEVICE_CATEGORY; }
    /** The classic handshake ends with a SUCCESS byte. */
    public static boolean classicConfirm(int v) { return v >= DEVICE_CATEGORY; }
    /** WSM identifies each side by its unique id (else by Bluetooth address). */
    public static boolean wsmUsesUniqueIds(int v) { return v >= UNIQUE_ID_IDENTITY; }
    /** The peer description has the compression flag and the service count. */
    public static boolean hasCompressionFields(int v) { return v >= COMPRESSION_FIELDS; }
    /** Capabilities are exchanged on the reserved session 1020. */
    public static boolean reservedCapabilitySession(int v) { return v >= COMPRESSION_FIELDS; }
    /** WSM authentication protocol: 2 from 773, else 1. */
    public static int authProtocol(int v) { return v >= AUTH_V2 ? 2 : 1; }
    /** Capability answers carry role flags (socket, MEX). */
    public static boolean capabilityRoleFlags(int v) { return v >= CAP_ROLE_FLAGS; }
    /** 1-byte length fields are possible (with a CSDU of at most 256). */
    public static boolean shortLengths(int v) { return v >= SHORT_LENGTHS; }
    /** Highest session id the watch accepts. */
    public static int sessionIdLimit(int v) { return v >= COMPRESSION_FIELDS ? 992 : v >= UNIQUE_ID_IDENTITY ? 1021 : 1022; }
}

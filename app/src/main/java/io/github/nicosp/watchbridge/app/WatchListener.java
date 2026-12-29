package io.github.nicosp.watchbridge.app;

import org.json.JSONObject;

/**
 * What the watch did or answered, for whoever shows it (WatchEvents). Every screen (Screen) is one
 * while it is on: it overrides what it needs. The values are in WatchService.hostManagerSession().
 */
interface WatchListener {
    // ---- watch faces
    /** The list of faces, their pictures, or the one showing. */
    default void facesChanged() {}
    /** The watch's order after ours was sent: whether it took it. */
    default void faceOrderAnswered(boolean took) {}
    default void faceRemoved(String packageName, boolean removed) {}
    /** The watch's picture of a face with the options asked for (JPEG). */
    default void facePreviewed(String packageName, byte[] jpeg) {}
    /** The watch's answer to saving a face's options. */
    default void faceModified(String packageName) {}

    // ---- apps and tiles
    default void appsChanged() {}
    /** The watch answered a change of its app screen's sorting (HostManagerSession.setSortByRecents). */
    default void appSortAnswered(boolean took) {}
    /** The watch's order after ours was sent (tiles, else apps): whether it took it. */
    default void appOrderAnswered(boolean tiles, boolean took) {}
    default void appHideAnswered(String className, boolean took) {}
    default void appRemoved(String packageName, boolean removed) {}
    /** The watch's answer to opening an app, as sent. */
    default void appLaunched(String result) {}

    // ---- settings and status
    default void settingsChanged() {}
    /** Battery, storage, worn, notifications on or off, power saving, quick replies. */
    default void statusChanged() {}
    /** A storage or memory answer: its msgId (HostManagerSession.care has the values). */
    default void careAnswered(String msgId) {}
    /** The watch's location, or that it found none (HostManagerSession.care.location). */
    default void located() {}

    // ---- photos for the photo faces
    /** The photos the phone knows of changed. */
    default void galleryChanged() {}
    /** The watch's answer to a photo sent (add) or removed. */
    default void galleryAnswered(boolean add, boolean ok) {}

    // ---- health
    default void ecgChanged() {}
    default void bpChanged() {}
    /** The watch's answer to a step of the blood pressure calibration. */
    default void bpCalibrationAnswered(String action, String result, JSONObject data) {}

    /** Developer options: WatchLogs.state. */
    default void watchLogsChanged() {}
}

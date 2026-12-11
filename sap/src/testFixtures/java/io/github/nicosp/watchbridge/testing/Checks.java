// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.testing;

import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;

/**
 * Base of the unit tests: named checks that don't stop at the first failure. A test makes many
 * small checks with ok("what", condition); when it ends, every check that failed is reported by
 * name, so one run shows everything that broke (the protocol tests check long message sequences,
 * where the first failure rarely explains the rest).
 *
 * Tests in one JVM run one at a time (Gradle's default; JUnitCore on Android), so the record is
 * shared; checks made from other threads (local servers) are recorded too.
 */
public abstract class Checks {
    private static final List<String> FAILED = new ArrayList<>();
    private static int passed;

    /** One named check. */
    public static synchronized void ok(String what, boolean good) {
        if (good) passed++;
        else { FAILED.add(what); System.out.println("  FAIL " + what); }
    }
    /** Numbers equal; the failure names both. */
    public static void eq(String what, long got, long expected) { ok(what + " (got " + got + ", expected " + expected + ")", got == expected); }
    public static void eq(String what, double got, double expected) { ok(what + " (got " + got + ", expected " + expected + ")", got == expected); }

    @Before public final void startChecks() { synchronized (Checks.class) { FAILED.clear(); passed = 0; } }
    @After public final void reportChecks() {
        synchronized (Checks.class) {
            if (!FAILED.isEmpty()) fail(FAILED.size() + " of " + (passed + FAILED.size()) + " checks failed:\n  " + String.join("\n  ", FAILED));
        }
    }

    /** The repository's top folder (Gradle passes it; else the working folder). */
    public static String root() { return System.getProperty("repo.root", "."); }
}

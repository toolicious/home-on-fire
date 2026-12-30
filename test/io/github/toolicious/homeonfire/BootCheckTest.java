// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.BootCheck.Decision;
import io.github.toolicious.homeonfire.FrontCheck.Answer;

/**
 * Plays boots on Fire OS 6 through {@link BootCheck}. On the stick BOOT_COMPLETED arrived
 * 75 and 81 s after power-on, and our own task was ready 0.35 s later (2026-12-30).
 * build.ps1 runs it after javac and stops on a failure.
 */
public final class BootCheckTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static final long BOOT = 75_000L;
    private static final long READY = BOOT + 350L;

    private static BootCheck booted() {
        BootCheck b = new BootCheck();
        b.onBootCompleted(BOOT);
        check("boot: pending", b.pending(READY));
        return b;
    }

    public static void main(String[] args) {
        BootCheck b = booted();
        check("Amazon home in front: starts",
                b.decide(true, true, Answer.YES, READY) == Decision.START);
        check("only once", !b.pending(READY)
                && b.decide(true, true, Answer.YES, READY + 100) == Decision.NONE);

        b = booted();
        check("an app opened before: left alone",
                b.decide(true, true, Answer.NO, READY) == Decision.LEFT_ALONE);
        check("Amazon home later on does not start it",
                b.decide(true, true, Answer.YES, READY + 3_000) == Decision.NONE);

        check("unknown front: no start",
                booted().decide(true, true, Answer.UNKNOWN, READY) == Decision.UNKNOWN);
        check("launch on boot off",
                booted().decide(false, true, Answer.YES, READY) == Decision.OFF);
        check("no target", booted().decide(true, false, Answer.YES, READY) == Decision.OFF);

        b = booted();
        b.onHomePress();
        check("Home pressed first: the press decides", !b.pending(READY)
                && b.decide(true, true, Answer.YES, READY) == Decision.NONE);

        // Home pressed 2 s before BOOT_COMPLETED: our own task waits for the end of the 5 s.
        check("own task 3 s late: still starts",
                booted().decide(true, true, Answer.YES, BOOT + 3_000) == Decision.START);
        check("own task much later: too late",
                booted().decide(true, true, Answer.YES, BOOT + BootCheck.WAIT_MS) == Decision.NONE);
        check("waits longer than Android holds a start", BootCheck.WAIT_MS > AlarmLaunch.LOCK_MS);

        BootCheck update = new BootCheck();
        check("no boot, for example after an update", !update.pending(READY)
                && update.decide(true, true, Answer.YES, READY) == Decision.NONE);

        System.out.println("BootCheckTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}

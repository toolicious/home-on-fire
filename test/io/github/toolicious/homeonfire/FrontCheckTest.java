// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.FrontCheck.Answer;

/**
 * What {@link FrontCheck} makes of the first task Android returns. build.ps1 runs it after
 * javac and stops on a failure.
 */
public final class FrontCheckTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static final int FIRE_OS_5 = 22;
    private static final int FIRE_OS_6 = 25;

    public static void main(String[] args) {
        check("Amazon home first", FrontCheck.amazonHome(FIRE_OS_6, true, true, true) == Answer.YES);
        check("own task first: another app is in front",
                FrontCheck.amazonHome(FIRE_OS_6, true, true, false) == Answer.NO);
        // Without our own task Android returns the home screen no matter what is in front.
        check("no own task, Amazon home first",
                FrontCheck.amazonHome(FIRE_OS_6, false, true, true) == Answer.UNKNOWN);
        check("no own task, something else first",
                FrontCheck.amazonHome(FIRE_OS_6, false, true, false) == Answer.UNKNOWN);
        check("empty list", FrontCheck.amazonHome(FIRE_OS_6, true, false, false) == Answer.UNKNOWN);
        check("empty list, no own task",
                FrontCheck.amazonHome(FIRE_OS_6, false, false, false) == Answer.UNKNOWN);
        // Android 5 sorts by the last use, so Amazon home can come first behind an app.
        check("Fire OS 5, Amazon home first",
                FrontCheck.amazonHome(FIRE_OS_5, true, true, true) == Answer.UNKNOWN);
        check("Fire OS 5, own task first",
                FrontCheck.amazonHome(FIRE_OS_5, true, true, false) == Answer.UNKNOWN);
        check("Android 6 puts the task in front first",
                FrontCheck.amazonHome(23, true, true, true) == Answer.YES);
        System.out.println("FrontCheckTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}

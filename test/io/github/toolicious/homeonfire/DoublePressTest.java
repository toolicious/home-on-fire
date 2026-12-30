// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Checks {@link DoublePress} against the gaps measured in the TV test of 2026-12-30.
 * build.ps1 runs it after javac and stops on a failure.
 */
public final class DoublePressTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    /** Escape on, after a Home redirect, nothing pressed in between unless stated. */
    private static boolean held(long sinceLaunch) {
        return DoublePress.holdsArrival(sinceLaunch, true, true, false, false, false);
    }

    public static void main(String[] args) {
        // Presses 912 and 1186 ms apart: the second Amazon home came 1373 and 1586 ms
        // after our launch. Both went back to the launcher before.
        check("912 ms gap, arrival at 1373 ms", held(1373));
        check("1186 ms gap, arrival at 1586 ms", held(1586));
        // Fast double presses inside the old window keep working.
        check("arrival at 650 ms", held(650));
        check("arrival at 990 ms", held(990));
        // Two separate presses.
        check("arrival at 2000 ms redirects", !held(2000));
        check("arrival at 3500 ms redirects", !held(3500));

        // A key in the launcher between the two presses makes the second a fresh press.
        check("D-pad at 1.2 s, arrival at 1.6 s redirects",
                !DoublePress.holdsArrival(1600, true, true, false, true, false));
        // Inside the first second only Back counts, as before.
        check("D-pad, arrival at 0.8 s held",
                DoublePress.holdsArrival(800, true, true, false, true, false));
        check("Back, arrival at 0.8 s redirects",
                !DoublePress.holdsArrival(800, true, true, true, true, false));
        check("Back, arrival at 1.5 s redirects",
                !DoublePress.holdsArrival(1500, true, true, true, true, false));
        // Keys we could not see (issue #14): today's result, which is a redirect.
        check("unseen keys, arrival at 0.8 s redirects",
                !DoublePress.holdsArrival(800, true, true, false, false, true));
        check("unseen keys, arrival at 1.5 s redirects",
                !DoublePress.holdsArrival(1500, true, true, false, false, true));

        // After a mapped button or OK on the Home tab, the longer window does not apply.
        check("after a button launch, arrival at 1.5 s redirects",
                !DoublePress.holdsArrival(1500, true, false, false, false, false));
        check("after a button launch, arrival at 0.8 s held",
                DoublePress.holdsArrival(800, true, false, false, false, false));

        // Escape off: only the 300 ms guard against repeat events.
        check("escape off, arrival at 250 ms held",
                DoublePress.holdsArrival(250, false, true, false, false, false));
        check("escape off, arrival at 400 ms redirects",
                !DoublePress.holdsArrival(400, false, true, false, false, false));
        check("escape off, arrival at 1.4 s redirects",
                !DoublePress.holdsArrival(1400, false, true, false, false, false));
        check("escape off, Back, arrival at 250 ms redirects",
                !DoublePress.holdsArrival(250, false, true, true, true, false));

        System.out.println("DoublePressTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}

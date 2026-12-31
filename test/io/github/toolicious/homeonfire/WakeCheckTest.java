// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.WakeCheck.Answer;

/**
 * Plays sleeps on Fire OS 6 through {@link WakeCheck}. build.ps1 runs it after javac and
 * stops on a failure.
 */
public final class WakeCheckTest {

    private static final int FIRE_OS_5 = 22;
    private static final int FIRE_OS_6 = 25;
    private static final boolean AWAKE = true;
    private static final boolean ASLEEP = false;
    private static final long NO_PRESS = Long.MIN_VALUE / 2;
    private static final long LONG = WakeCheck.AMAZON_HOME_MS + WakeCheck.RESERVE_MS;

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    /** One sleep of that length, with nobody pressing Home. */
    private static Answer sleep(int sdk, long ms) {
        WakeCheck w = new WakeCheck(sdk);
        w.onAsleep(50_000);
        return w.onScreenOn(AWAKE, NO_PRESS, 50_000 + ms);
    }

    public static void main(String[] args) {
        // The sleeps on the stick, 2026-12-30.
        for (long s : new long[] {3321, 4952, 4619}) {
            check("Amazon home came during " + s + " s", sleep(FIRE_OS_6, s * 1000) == Answer.LAUNCH);
        }
        for (long s : new long[] {44, 54, 130, 315, 441}) {
            check("no Amazon home during " + s + " s",
                    sleep(FIRE_OS_6, s * 1000) == Answer.TOO_SHORT);
        }

        // Around ten minutes. Amazon home came up to 0.32 s late.
        check("ten minutes: not sure yet", sleep(FIRE_OS_6, 600_320) == Answer.TOO_SHORT);
        check("just before the limit", sleep(FIRE_OS_6, LONG - 1) == Answer.TOO_SHORT);
        check("at the limit", sleep(FIRE_OS_6, LONG) == Answer.LAUNCH);
        check("the limit is above ten minutes", LONG > 600_000L);

        check("Android 6.0", sleep(23, LONG) == Answer.LAUNCH);
        check("Fire OS 5, long", sleep(FIRE_OS_5, 8 * 3_600_000L) == Answer.NOT_MEASURED);
        check("Fire OS 5, short", sleep(FIRE_OS_5, 5_000) == Answer.NOT_MEASURED);

        // Android sends a SCREEN_ON right before the first SCREEN_OFF after a boot.
        WakeCheck w = new WakeCheck(FIRE_OS_6);
        check("first sleep: nothing", w.onScreenOn(ASLEEP, NO_PRESS, 1_000_000) == Answer.ASLEEP);
        w.onAsleep(1_000_400);
        check("the sleep after it counts",
                w.onScreenOn(AWAKE, NO_PRESS, 1_000_400 + LONG) == Answer.LAUNCH);
        check("its length", w.slept() == LONG);

        // The device goes back to sleep before SCREEN_ON arrives.
        w.onAsleep(2_000_000);
        check("already asleep again: nothing",
                w.onScreenOn(ASLEEP, NO_PRESS, 2_000_000 + LONG) == Answer.ASLEEP);
        check("the sleep goes on", w.onScreenOn(AWAKE, NO_PRESS, 2_000_000 + LONG + 5_000)
                == Answer.LAUNCH && w.slept() == LONG + 5_000);

        // Each sleep counts once and by itself.
        check("a second SCREEN_ON", w.onScreenOn(AWAKE, NO_PRESS, 9_000_000) == Answer.TOO_SHORT);
        check("its sleep is unknown", w.slept() == WakeCheck.UNKNOWN);
        w.onAsleep(9_100_000);
        check("a short sleep after a long one",
                w.onScreenOn(AWAKE, NO_PRESS, 9_160_000) == Answer.TOO_SHORT);
        check("its length", w.slept() == 60_000);

        // The service starts during a sleep: that start is all it knows.
        w = new WakeCheck(FIRE_OS_6);
        w.onAsleep(4_950_700);
        check("started 3:36 min before the wake-up",
                w.onScreenOn(AWAKE, NO_PRESS, 4_950_700 + 216_000) == Answer.TOO_SHORT);
        w = new WakeCheck(FIRE_OS_6);
        w.onAsleep(4_950_700);
        check("started long before the wake-up",
                w.onScreenOn(AWAKE, NO_PRESS, 4_950_700 + LONG) == Answer.LAUNCH);

        // Woken up with Home. SCREEN_ON arrives after the press or during it.
        w = new WakeCheck(FIRE_OS_6);
        w.onAsleep(1_000_000);
        long on = 1_000_000 + LONG + 60_000;
        check("the press came first", w.onScreenOn(AWAKE, on - 150, on) == Answer.HOME_PRESS);
        w.onAsleep(5_000_000);
        on = 5_000_000 + LONG + 60_000;
        check("the button is still down", w.onScreenOn(AWAKE, NO_PRESS, on) == Answer.LAUNCH);
        w.onAsleep(7_000_000);
        check("a press before the sleep does not count",
                w.onScreenOn(AWAKE, 6_999_000, 7_000_000 + LONG) == Answer.LAUNCH);
        w.onAsleep(8_000_000);
        check("a press after a short sleep",
                w.onScreenOn(AWAKE, 8_019_850, 8_020_000) == Answer.TOO_SHORT);

        System.out.println("WakeCheckTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}

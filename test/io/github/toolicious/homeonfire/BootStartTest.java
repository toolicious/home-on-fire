// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.BootStart.Front;
import io.github.toolicious.homeonfire.BootStart.Receiver;
import io.github.toolicious.homeonfire.BootStart.Stage;

/**
 * Plays the boots from the TV test of 2026-12-30 through {@link BootStart}. The clock is
 * the time since power-on in ms. build.ps1 runs it after javac and stops on a failure.
 */
public final class BootStartTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    /** A boot whose service connected at {@code at}, with launch on boot and a target. */
    private static BootStart connected(long at) {
        BootStart b = new BootStart();
        check("connect at " + at + ": no start yet", b.sinceBootLaunch(at) > 3_600_000L);
        check("connect at " + at + ": takes the start", b.onServiceConnected(true, true, false, at));
        return b;
    }

    public static void main(String[] args) {
        amazonHomeAlreadyInFront();
        amazonHomeWindowAfterConnect();
        secondStartByBootCompleted();
        amazonHomeAfterBootCompleted();
        lateWindowOfAmazonHome();
        bootCompletedWithoutServiceStart();
        whoTakesTheStart();
        userEndsTheWindow();
        frontChecks();
        System.out.println("BootStartTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    /**
     * Finding 1, Replace Home off (17:00 and 17:02): Amazon home was up before the service
     * connected and sent no window, so the launcher came only with BOOT_COMPLETED 41 s
     * after Amazon home. Now the check after connect starts it.
     */
    private static void amazonHomeAlreadyInFront() {
        BootStart b = connected(20_000);
        check("in front: no active window yet",
                b.onFrontCheck(false, false, false, 21_000) == Front.WAIT);
        check("in front: Amazon home found",
                b.onFrontCheck(true, false, false, 22_000) == Front.LAUNCH);
        b.onBootLaunched(22_000);
        b.onTargetLaunched(22_000);
        check("in front: 1.5 s since that start", b.sinceBootLaunch(23_500) == 1_500);
        check("in front: no more checks", b.onFrontCheck(true, false, false, 23_000) == Front.STOP);
        check("in front: late window of the start", b.takeAmazonHome(false, 22_400) == Stage.NONE);
        check("in front: Amazon home covers it 10 s later",
                b.takeAmazonHome(false, 32_000) == Stage.RECOVER);
        check("in front: only once", b.takeAmazonHome(false, 40_000) == Stage.NONE);
        check("in front: BOOT_COMPLETED finds the target",
                b.onBootCompleted(true, false, false, true, 61_000) == Receiver.TARGET_IN_FRONT);
    }

    /** Replace Home on or off, Amazon home shows its window after the service connected. */
    private static void amazonHomeWindowAfterConnect() {
        BootStart b = connected(15_000);
        check("window: starts the target", b.takeAmazonHome(false, 16_000) == Stage.START);
        b.onBootLaunched(16_000);
        check("window: the checks stop", b.onFrontCheck(true, false, false, 17_000) == Front.STOP);
        check("window: recovery armed", b.pending(17_000) == Stage.RECOVER);
        check("window: recovery ends after 30 s", b.pending(46_000) == Stage.NONE);
        check("window: Amazon home after that is left alone", b.takeAmazonHome(false, 47_000) == Stage.NONE);

        BootStart late = connected(15_000);
        check("window: 2 min after connect it no longer counts",
                late.takeAmazonHome(false, 15_000 + BootStart.START_MS) == Stage.NONE);
    }

    /**
     * Finding 2, Replace Home on (16:56): the service started the launcher, the user went
     * to the device settings, and BOOT_COMPLETED 36 s later started the launcher again.
     */
    private static void secondStartByBootCompleted() {
        BootStart b = connected(14_000);
        b.takeAmazonHome(false, 25_000);
        b.onBootLaunched(25_000);
        b.onTargetLaunched(25_000);
        b.onUserAction(36_000); // keys on the way to the settings
        check("settings: BOOT_COMPLETED leaves it",
                b.onBootCompleted(false, false, false, true, 61_000) == Receiver.LEFT_TO_SERVICE);
        check("settings: also with Amazon home in front after a key",
                b.onBootCompleted(false, false, true, true, 61_000) == Receiver.LEFT_TO_SERVICE);

        BootStart covered = connected(14_000);
        covered.takeAmazonHome(false, 25_000);
        covered.onBootLaunched(25_000);
        covered.onTargetLaunched(25_000);
        check("covered: Amazon home in front, no key since, starts again",
                covered.onBootCompleted(false, false, true, true, 61_000) == Receiver.LAUNCH);
        covered.onBootLaunched(61_000);
        check("covered: one recovery after that", covered.takeAmazonHome(false, 70_000) == Stage.RECOVER);
        check("covered: no loop", covered.takeAmazonHome(false, 75_000) == Stage.NONE);

        BootStart home = connected(14_000);
        home.onTargetLaunched(25_000);
        home.onUserAction(40_000); // a Home press, double press to Amazon home
        check("Home press: BOOT_COMPLETED leaves Amazon home",
                home.onBootCompleted(false, false, true, true, 61_000) == Receiver.LEFT_TO_SERVICE);
        check("app: an app in front stays",
                home.onBootCompleted(false, true, false, true, 61_000) == Receiver.APP_IN_FRONT);
    }

    /** The service started the target at 25 s, and nobody has pressed a key. */
    private static BootStart started() {
        BootStart b = connected(14_000);
        b.takeAmazonHome(false, 25_000);
        b.onBootLaunched(25_000);
        b.onTargetLaunched(25_000);
        return b;
    }

    /** BOOT_COMPLETED at 65 s finds the target in front. */
    private static void bootCompleted(String name, BootStart b, boolean homeAnnounced) {
        check(name + ": BOOT_COMPLETED finds the target",
                b.onBootCompleted(true, false, false, homeAnnounced, 65_000)
                        == Receiver.TARGET_IN_FRONT);
    }

    /**
     * PR #17: Amazon home comes over the target about 10 s after BOOT_COMPLETED. By then the
     * 30 s after the start by the service are over.
     */
    private static void amazonHomeAfterBootCompleted() {
        BootStart b = started();
        bootCompleted("covered late", b, true);
        check("covered late: starts again", b.takeAmazonHome(false, 75_000) == Stage.RECOVER);
        check("covered late: only once", b.takeAmazonHome(false, 80_000) == Stage.NONE);

        BootStart over = started();
        bootCompleted("30 s after BOOT_COMPLETED", over, true);
        check("30 s after BOOT_COMPLETED: left alone",
                over.takeAmazonHome(false, 95_000) == Stage.NONE);

        BootStart before = started();
        before.onUserAction(40_000);
        bootCompleted("key before BOOT_COMPLETED", before, true);
        check("key before BOOT_COMPLETED: left alone",
                before.takeAmazonHome(false, 75_000) == Stage.NONE);

        BootStart after = started();
        bootCompleted("key after BOOT_COMPLETED", after, true);
        after.onUserAction(70_000);
        check("key after BOOT_COMPLETED: left alone",
                after.takeAmazonHome(false, 75_000) == Stage.NONE);

        BootStart app = started();
        bootCompleted("app after BOOT_COMPLETED", app, true);
        app.onAppOpened();
        check("app after BOOT_COMPLETED: left alone",
                app.takeAmazonHome(false, 75_000) == Stage.NONE);

        BootStart old = started();
        bootCompleted("old Home method", old, false);
        check("old Home method: the first Home press counts",
                old.takeAmazonHome(false, 75_000) == Stage.NONE);
    }

    /** Amazon home sends a window while the target is in front, and covers it later. */
    private static void lateWindowOfAmazonHome() {
        BootStart b = started();
        check("late window: starts nothing", b.takeAmazonHome(true, 28_000) == Stage.NONE);
        check("late window: recovery still armed",
                b.takeAmazonHome(false, 35_000) == Stage.RECOVER);

        BootStart after = started();
        bootCompleted("late window after BOOT_COMPLETED", after, true);
        check("late window after BOOT_COMPLETED: starts nothing",
                after.takeAmazonHome(true, 67_000) == Stage.NONE);
        check("late window after BOOT_COMPLETED: recovery still armed",
                after.takeAmazonHome(false, 75_000) == Stage.RECOVER);
    }

    /** The service did not start the target: BOOT_COMPLETED as before. */
    private static void bootCompletedWithoutServiceStart() {
        BootStart b = new BootStart();
        check("fallback: launches", b.onBootCompleted(false, false, true, true, 61_000) == Receiver.LAUNCH);
        check("fallback: unknown front launches", b.onBootCompleted(false, false, false, true, 61_000)
                == Receiver.LAUNCH);
        check("fallback: target in front", b.onBootCompleted(true, false, false, true, 61_000)
                == Receiver.TARGET_IN_FRONT);
        check("fallback: app in front", b.onBootCompleted(false, true, false, true, 61_000)
                == Receiver.APP_IN_FRONT);
        b.onBootLaunched(60_000);
        check("fallback: recovery as in PR #17", b.takeAmazonHome(false, 70_000) == Stage.RECOVER);
    }

    private static void whoTakesTheStart() {
        check("launch on boot off", !new BootStart().onServiceConnected(false, true, false, 20_000));
        check("no target", !new BootStart().onServiceConnected(true, false, false, 20_000));
        check("same boot, connected again", !new BootStart().onServiceConnected(true, true, true, 60_000));
        check("4 min after power-on", new BootStart().onServiceConnected(true, true, false, 240_000));
        check("6 min after power-on", !new BootStart().onServiceConnected(true, true, false, 360_000));
        BootStart none = new BootStart();
        none.onServiceConnected(false, true, false, 20_000);
        check("not taken: Amazon home window does nothing", none.takeAmazonHome(false, 25_000) == Stage.NONE);
        check("not taken: no checks", none.onFrontCheck(true, false, false, 21_000) == Front.STOP);
    }

    /** Keys, Home, a mapped button, the long press and an opened app end the window. */
    private static void userEndsTheWindow() {
        BootStart key = connected(20_000);
        key.onUserAction(21_000);
        check("key: no start", key.takeAmazonHome(false, 22_000) == Stage.NONE);
        check("key: no checks", key.onFrontCheck(true, false, false, 22_000) == Front.STOP);

        BootStart app = connected(20_000);
        app.onAppOpened();
        check("app: no start when Amazon home comes later", app.takeAmazonHome(false, 30_000) == Stage.NONE);

        // Replace Home off: the target came up, the user goes to Amazon home with Home.
        BootStart back = connected(20_000);
        back.takeAmazonHome(false, 21_000);
        back.onBootLaunched(21_000);
        back.onUserAction(25_000);
        check("Home in the target: not pulled back", back.takeAmazonHome(false, 25_300) == Stage.NONE);
    }

    private static void frontChecks() {
        BootStart target = connected(20_000);
        check("check: target already in front",
                target.onFrontCheck(false, true, false, 21_000) == Front.TARGET_IN_FRONT);
        check("check: then nothing pending", target.pending(21_000) == Stage.NONE);

        BootStart app = connected(20_000);
        check("check: an app in front", app.onFrontCheck(false, false, true, 21_000)
                == Front.APP_IN_FRONT);
        check("check: then no start", app.takeAmazonHome(false, 22_000) == Stage.NONE);

        BootStart boot = connected(20_000);
        check("check: boot screens wait", boot.onFrontCheck(false, false, false, 21_000)
                == Front.WAIT);
        check("check: still pending", boot.pending(21_000) == Stage.START);
    }
}

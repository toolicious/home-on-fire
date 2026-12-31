// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.AlarmLaunch.Result;

/**
 * Plays alarm starts through {@link AlarmLaunch} with a made-up clock. build.ps1 runs it
 * after javac and stops on a failure.
 */
public final class AlarmLaunchTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static final long T = 100_000L;

    private static AlarmLaunch started() {
        AlarmLaunch launch = new AlarmLaunch();
        launch.begin(true, T);
        return launch;
    }

    public static void main(String[] args) {
        alarmOrDirect();
        loadingScreen();
        comesUp();
        loadsForLong();
        alarmDoesNotFire();
        coveredByAmazonHome();
        userMovesOn();
        nothingStarted();
        resultForTheLogScreen();
        System.out.println("AlarmLaunchTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    private static void alarmOrDirect() {
        check("right after Home", AlarmLaunch.wanted(true, 100));
        check("4.9 s after Home", AlarmLaunch.wanted(true, 4_900));
        check("5 s after Home nothing is held", !AlarmLaunch.wanted(true, 5_000));
        check("no Home yet", !AlarmLaunch.wanted(true, 1_800_000_000_000L));
        check("alarms do not fire at once", !AlarmLaunch.wanted(false, 100));
    }

    /** The loading screen is only there for a wait Android imposes. */
    private static void loadingScreen() {
        check("mask: not after an alarm start", !AlarmLaunch.mayBeHeld(true, true, 100));
        check("mask: not without a Home press", !AlarmLaunch.mayBeHeld(true, false, 5_000));
        check("mask: alarm refused right after Home", AlarmLaunch.mayBeHeld(true, false, 100));
        check("mask: slow start", AlarmLaunch.mayBeHeld(false, false, 100));
        check("mask: slow start, as before", AlarmLaunch.mayBeHeld(false, false, 60_000));
    }

    private static void comesUp() {
        AlarmLaunch l = started();
        check("up: on its way", l.isOnItsWay(T + 100) && !l.isHeld(T + 100));
        check("up: first window", l.onWindow());
        check("up: only the first one", !l.onWindow());
        check("up: not on its way any more", !l.isOnItsWay(T + 300));
        check("up: alarm fired", !l.onFireCheck(true));
        check("up: Amazon home later", !l.onLastCheck(true));
    }

    /** 2.5 s without a window, then the launcher shows: one start. */
    private static void loadsForLong() {
        AlarmLaunch l = started();
        check("slow: alarm fired", !l.onFireCheck(true));
        check("slow: still on its way", l.isOnItsWay(T + 2_400));
        l.onWindow();
        check("slow: no second start", !l.onLastCheck(true));
    }

    private static void alarmDoesNotFire() {
        AlarmLaunch l = started();
        check("no alarm: start directly", l.onFireCheck(false));
        check("no alarm: held now", l.isHeld(T + 600) && !l.isOnItsWay(T + 600));
        check("no alarm: once", !l.onFireCheck(false)
                && !l.onLastCheck(true));
        l.onWindow();
        check("no alarm: came up", !l.isHeld(T + 5_000));

        // Home pressed in the launcher: its last window event has nothing to do with the
        // start that never went out.
        AlarmLaunch inside = started();
        inside.onWindow();
        check("no alarm: an old window does not count",
                inside.onFireCheck(false) && inside.isHeld(T + 600));

        AlarmLaunch never = started();
        never.onFireCheck(false);
        check("no alarm: not held forever", !never.isHeld(T + AlarmLaunch.GIVE_UP_MS));
    }

    private static void coveredByAmazonHome() {
        AlarmLaunch l = started();
        l.onFireCheck(true);
        check("covered: start once more", l.onLastCheck(true));
        check("covered: never again", !l.onLastCheck(true)
                && !l.onFireCheck(false));

        AlarmLaunch other = started();
        other.onFireCheck(true);
        check("covered: something else in front", !other.onLastCheck(false));
        check("covered: keeps waiting", other.isOnItsWay(T + 4_100));

        AlarmLaunch again = new AlarmLaunch();
        again.begin(false, T);
        again.onFireCheck(true);
        check("second launch of a press: no third", !again.onLastCheck(true));

        AlarmLaunch againFailed = new AlarmLaunch();
        againFailed.begin(false, T);
        check("second launch: a failed alarm is replaced",
                againFailed.onFireCheck(false));
    }

    private static void userMovesOn() {
        AlarmLaunch l = started();
        l.onFireCheck(true);
        l.onKey();
        check("key: not started again", !l.onLastCheck(true));
        check("key: over", !l.isOnItsWay(T + 4_100));

        AlarmLaunch ended = started();
        ended.end();
        check("ended: nothing", !ended.onFireCheck(false)
                && !ended.onLastCheck(true) && !ended.isOnItsWay(T + 100));
    }

    private static void nothingStarted() {
        AlarmLaunch l = new AlarmLaunch();
        check("idle", !l.isOnItsWay(T) && !l.isHeld(T) && !l.onWindow()
                && !l.onFireCheck(false) && !l.onLastCheck(true));
    }

    private static void resultForTheLogScreen() {
        check("result: nothing started", new AlarmLaunch().result() == Result.NONE);

        AlarmLaunch l = started();
        check("result: not clear yet", l.result() == Result.NONE);
        l.onFireCheck(true);
        check("result: an alarm alone says nothing", l.result() == Result.NONE);
        l.onWindow();
        check("result: worked", l.result() == Result.WORKED);
        l.end();
        l.begin(true, T + 20_000);
        check("result: stays until the next one", l.result() == Result.WORKED);

        l.onWindow();
        l.onFireCheck(false);
        check("result: an old window does not count", l.result() == Result.NOT_FIRED);
        l.onWindow();
        check("result: nor the direct start", l.result() == Result.NOT_FIRED);

        l.begin(true, T + 40_000);
        l.onFireCheck(true);
        l.onLastCheck(true);
        check("result: Amazon home stayed in front", l.result() == Result.COVERED);

        AlarmLaunch second = new AlarmLaunch();
        second.begin(false, T);
        second.onFireCheck(true);
        second.onLastCheck(true);
        check("result: also on the second launch", second.result() == Result.COVERED);

        AlarmLaunch key = started();
        key.onFireCheck(true);
        key.onKey();
        key.onLastCheck(true);
        check("result: a key explains Amazon home", key.result() == Result.NONE);
        key.begin(true, T + 20_000);
        key.onLastCheck(true);
        check("result: the key counts for one start", key.result() == Result.COVERED);
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.HomePress.Kind;
import io.github.toolicious.homeonfire.HomePress.Outcome;

/**
 * Plays Home presses on Fire OS 6 through {@link TaskLaunch}, together with
 * {@link HomePress} the way {@link HomeService} uses it. The clock is the uptime in ms.
 * build.ps1 runs it after javac and stops on a failure.
 */
public final class TaskLaunchTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static final String APP = "com.leanbitlab.ltvL";
    private static final long T = 84_000L;

    public static void main(String[] args) {
        taskComesUp();
        taskIsMissing();
        taskComesUpLate();
        pressTakesItBack();
        newerRequest();
        startsPerPress();
        restoreAfterTheLock();
        startsTooLate();
        check("asks again well before the fallback", TaskLaunch.RETRY_MS * 3 < TaskLaunch.WAIT_MS);
        System.out.println("TaskLaunchTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    private static void taskComesUp() {
        TaskLaunch t = new TaskLaunch();
        check("nothing asked: the task just goes back", t.onTaskInFront() == null);
        check("nothing asked: no second call", !t.isOpen());
        t.begin(APP);
        check("not in front yet: asks again", t.isOpen());
        check("in front: starts the launcher", APP.equals(t.onTaskInFront()));
        check("in front: does not ask again", !t.isOpen());
        check("in front again: no second start", t.onTaskInFront() == null);
        check("timeout after that: no fallback", t.onTimeout() == null);
        check("not a fallback", !t.fellBack());
    }

    private static void taskIsMissing() {
        TaskLaunch t = new TaskLaunch();
        t.begin(APP);
        check("missing: falls back", APP.equals(t.onTimeout()));
        check("missing: does not ask again after that", !t.isOpen());
        check("missing: only once", t.onTimeout() == null);
        check("missing: remembered for the log screen", t.fellBack());
        t.begin(APP);
        t.onTaskInFront();
        check("next launch works: no longer a fallback", !t.fellBack());
    }

    /** The direct start is on its way already, so the late task must not add another one. */
    private static void taskComesUpLate() {
        TaskLaunch t = new TaskLaunch();
        t.begin(APP);
        t.onTimeout();
        check("late task: goes back without a start", t.onTaskInFront() == null);
        check("late task: still counts as a fallback", t.fellBack());
    }

    private static void pressTakesItBack() {
        TaskLaunch t = new TaskLaunch();
        t.begin(APP);
        t.cancel();
        check("canceled: does not ask again", !t.isOpen());
        check("canceled: the task goes back", t.onTaskInFront() == null);
        check("canceled: no fallback", t.onTimeout() == null && !t.fellBack());
    }

    private static void newerRequest() {
        TaskLaunch t = new TaskLaunch();
        t.begin("old");
        t.begin(APP);
        check("newer request wins", APP.equals(t.onTaskInFront()));
        check("and is the only one", t.onTaskInFront() == null && t.onTimeout() == null);
    }

    private static HomePress pressed(long at) {
        HomePress p = new HomePress();
        Outcome o = p.decide(p.onMessage("homekey", true, at), true, true, false, false, false,
                false, at);
        check("press: launches 100 ms later", o == Outcome.LAUNCH);
        return p;
    }

    private static void startsPerPress() {
        // The launcher came up. The check a second later finds it and does nothing.
        TaskLaunch t = new TaskLaunch();
        HomePress p = pressed(T);
        t.begin(APP);
        t.onTaskInFront();
        p.onLaunched(T + 250);
        check("check due 1 s after the launch", p.recheckAt() == T + 1_250);
        check("check runs once", p.takeRecheck(T + 1_250) && !p.takeRecheck(T + 1_250));

        // Amazon home is still in front then. One more launch, and no check after that one.
        p = pressed(T);
        p.onLaunched(T + 250);
        check("Amazon home in front: the check may start it again", p.takeRecheck(T + 1_250));
        p.onRelaunched();
        check("no third start", !p.recheckArmed() && !p.takeRecheck(T + 3_000));

        // A fallback does not arm the check: Android still holds the start then.
        t = new TaskLaunch();
        p = pressed(T);
        t.begin(APP);
        check("fallback: starts directly", APP.equals(t.onTimeout()));
        check("fallback: no check", !p.recheckArmed());

        // Double press before the fallback goes out, 100 + 1000 ms after the first press.
        t = new TaskLaunch();
        p = pressed(T);
        t.begin(APP);
        long second = T + 900;
        Kind kind = p.onMessage("homekey", true, second);
        t.cancel();
        check("double press: stays on Amazon home", kind == Kind.DOUBLE
                && p.decide(kind, true, true, false, false, false, false, second) == Outcome.ESCAPE);
        check("double press: takes the fallback back", t.onTimeout() == null);
        check("the fallback comes after the longest double press",
                HomePress.LAUNCH_DELAY_MS + TaskLaunch.WAIT_MS > HomePress.DOUBLE_MS);
    }

    /** A double press right when the launcher starts, 152 to 249 ms after the first press. */
    private static void startsTooLate() {
        TaskLaunch t = new TaskLaunch();
        check("no launch yet", !t.overlaps(T));
        t.onStarted(T + 114);
        check("started 3 ms after the press", t.overlaps(T + 111));
        check("started 10 ms before the press", t.overlaps(T + 124));
        check("started long before the press", !t.overlaps(T + 400));
        t.cancel();
        check("a press does not make it forget the start", t.overlaps(T + 111));
    }

    /** A start of our own task inside those 5 s would only wait in Android's queue. */
    private static void restoreAfterTheLock() {
        check("own task back after the 5 s", TaskLaunch.RESTORE_MS > AlarmLaunch.LOCK_MS);
    }
}

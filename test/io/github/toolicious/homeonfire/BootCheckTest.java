// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.BootCheck.Reason;

/**
 * Plays boots on Fire OS 6 through {@link BootCheck}. build.ps1 runs it after javac and
 * stops on a failure.
 */
public final class BootCheckTest {

    private static final boolean LOCKED_BOOT = false;
    private static final boolean BOOT_COMPLETED = true;

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    /** LOCKED_BOOT_COMPLETED came, with that value of the setting. */
    private static BootCheck locked(String setting) {
        BootCheck b = new BootCheck();
        check("LOCKED_BOOT_COMPLETED never starts", b.onBoot(LOCKED_BOOT, setting) == null
                && b.isWaiting());
        return b;
    }

    /** Nothing starts any more, whatever comes. */
    private static void checkOver(String name, BootCheck b) {
        check(name, !b.isWaiting() && b.onChange("0") == null && b.onChange("1") == null
                && b.onBoot(BOOT_COMPLETED, "1") == null && b.onTimeout() == null);
    }

    public static void main(String[] args) {
        // The normal boot: Fire OS set the value back before.
        BootCheck b = locked("0");
        check("waits as long as Fire OS", b.waitMs() == BootCheck.WAIT_MS);
        check("another value is no signal", b.onChange("2") == null && b.isWaiting());
        check("signal: starts", b.onChange("1") == Reason.SIGNAL);
        checkOver("signal: only once", b);

        b = locked("0");
        check("BOOT_COMPLETED before the signal does not start",
                b.onBoot(BOOT_COMPLETED, "0") == null && b.isWaiting());
        check("not even if it reads the new value first",
                b.onBoot(BOOT_COMPLETED, "1") == null && b.isWaiting());
        check("the signal does", b.onChange("1") == Reason.SIGNAL);

        b = locked("0");
        check("no signal: starts after the wait", b.onTimeout() == Reason.LONGEST_WAIT);
        checkOver("no signal: only once", b);

        // The value of the last boot is still there.
        b = locked("1");
        check("old value: short wait", b.waitMs() == BootCheck.SHORT_WAIT_MS);
        check("old value: starts with BOOT_COMPLETED",
                b.onBoot(BOOT_COMPLETED, "1") == Reason.BOOT_COMPLETED && !b.isWaiting());
        check("no signal after that: nothing", b.onTimeout() == null);
        checkOver("old value: only once", b);

        b = locked("1");
        check("old value, no BOOT_COMPLETED: starts after the wait",
                b.onTimeout() == Reason.LONGEST_WAIT);
        checkOver("old value, no BOOT_COMPLETED: only once", b);

        b = locked("1");
        check("Fire OS sets it back during the wait", b.onChange("0") == null && b.isWaiting()
                && b.waitMs() == BootCheck.WAIT_MS);
        check("then BOOT_COMPLETED does not start", b.onBoot(BOOT_COMPLETED, "0") == null);
        check("and the signal does", b.onChange("1") == Reason.SIGNAL);
        checkOver("set back: only once", b);

        b = locked("1");
        check("old value and an early BOOT_COMPLETED",
                b.onBoot(BOOT_COMPLETED, "1") == Reason.BOOT_COMPLETED);
        check("Amazon home comes up over the launcher and sends the signal: starts again",
                b.onChange("0") == null && b.onChange("1") == Reason.SIGNAL);
        checkOver("at most two starts", b);

        // Without LOCKED_BOOT_COMPLETED.
        b = new BootCheck();
        check("only BOOT_COMPLETED, value there: starts",
                b.onBoot(BOOT_COMPLETED, "1") == Reason.BOOT_COMPLETED);
        b = new BootCheck();
        check("only BOOT_COMPLETED, no value yet: waits",
                b.onBoot(BOOT_COMPLETED, "0") == null && b.isWaiting());
        check("signal after that: starts", b.onChange("1") == Reason.SIGNAL);

        // Fire OS 5, or another version without the setting.
        b = new BootCheck();
        check("no setting: waits", b.onBoot(BOOT_COMPLETED, null) == null && b.isWaiting()
                && b.waitMs() == BootCheck.SHORT_WAIT_MS);
        check("no setting: starts after the wait", b.onTimeout() == Reason.LONGEST_WAIT);
        checkOver("no setting: only once", b);
        b = locked(null);
        check("the setting appears with the signal", b.onChange("1") == Reason.SIGNAL);

        // Home presses.
        b = locked("0");
        check("launch on boot decides", b.wantsLauncher(true) && !b.wantsLauncher(false));
        check("Home during the wait starts nothing itself", b.onHomePress(true)
                && b.isWaiting());
        check("the launcher follows, also without launch on boot", b.wantsLauncher(false));
        check("double press during the wait: stays on Amazon home", b.onHomePress(false)
                && !b.wantsLauncher(true));
        check("the wait goes on", b.onChange("1") == Reason.SIGNAL);
        check("Home after the start is a normal press", !b.onHomePress(true));

        b = locked("1");
        b.onBoot(BOOT_COMPLETED, "1");
        check("Home after an early start is a normal press", !b.onHomePress(true));
        checkOver("and nothing starts over it", b);

        b = new BootCheck();
        check("no boot, for example after an update", !b.onHomePress(true));
        check("no boot: nothing starts", !b.isWaiting() && b.onChange("1") == null
                && b.onTimeout() == null);

        System.out.println("BootCheckTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * The start of the launcher after a boot on Fire OS 6 ({@link HomeService}).
 *
 * BOOT_COMPLETED arrives 75 to 81 s after power-on there (2026-12-30), and the app does not
 * run before that. Whoever opened an app by then keeps it, so the launcher only starts if
 * Amazon home is surely in front. That is decided once per boot, as soon as our own task is
 * in place, because {@link FrontCheck} needs it.
 *
 * Plain Java without Android classes, so test/BootCheckTest.java can drive it. Times are
 * {@code SystemClock.uptimeMillis()} values.
 */
final class BootCheck {

    enum Decision {
        /** Nothing to decide: no boot, decided before, or Home was pressed. */
        NONE,
        START,
        /** Launch on boot is off, or no target is set. */
        OFF,
        /** Something else is in front and stays there. */
        LEFT_ALONE,
        /** {@link FrontCheck} cannot tell. */
        UNKNOWN,
    }

    /**
     * How long after BOOT_COMPLETED the decision may still come. A Home press right before it
     * holds our own task back for up to 5 s.
     */
    static final long WAIT_MS = 10_000L;

    private static final long NEVER = Long.MIN_VALUE / 2;

    private long until = NEVER;

    void onBootCompleted(long now) {
        until = now + WAIT_MS;
    }

    /** A Home press starts the launcher by itself, or stays on Amazon home on purpose. */
    void onHomePress() {
        until = NEVER;
    }

    boolean pending(long now) {
        return now < until;
    }

    Decision decide(boolean launchOnBoot, boolean hasTarget, FrontCheck.Answer amazonHome,
                    long now) {
        if (!pending(now)) return Decision.NONE;
        until = NEVER;
        if (!launchOnBoot || !hasTarget) return Decision.OFF;
        switch (amazonHome) {
            case YES:
                return Decision.START;
            case NO:
                return Decision.LEFT_ALONE;
            default:
                return Decision.UNKNOWN;
        }
    }
}

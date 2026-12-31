// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Whether the launcher starts when the device wakes up on Fire OS 6 ({@link HomeService}).
 *
 * Fire OS 6 opens Amazon home ten minutes after the screen went off, while the device
 * sleeps. On the stick (2026-12-30) it did so in all three sleeps that were long enough,
 * after 600.0 to 600.3 s, and in none of the five shorter ones. There is no message about a
 * Home press then. So after a longer sleep Amazon home is in front. After a shorter one the
 * same app as before is, and if that is Amazon home, the user opened it.
 *
 * Only the length of the sleep decides. Fire OS 6 does not tell an app that Amazon home is
 * in front: the stick left it out of {@code ActivityManager.getRunningTasks} (2026-12-31).
 *
 * Plain Java without Android classes, so test/WakeCheckTest.java can drive it. Times are
 * {@code SystemClock.uptimeMillis()} values. If a device suspends, that clock stops, and the
 * sleep only looks shorter than it was. The stick does not suspend.
 */
final class WakeCheck {

    /** What to do on a SCREEN_ON. */
    enum Answer {
        /** Nothing, the device is asleep. */
        ASLEEP,
        /** Nothing on Fire OS 5. Nobody has measured what it does during a sleep. */
        NOT_MEASURED,
        /** Nothing, Fire OS has not opened Amazon home. */
        TOO_SHORT,
        /** Nothing, a Home press came first and starts the launcher itself. */
        HOME_PRESS,
        /** Start the launcher. */
        LAUNCH,
    }

    /** Android 6.0, the first version after Fire OS 5. */
    static final int FIRST_SDK = 23;
    /** When Fire OS 6 opens Amazon home, counted from the moment the screen goes off. */
    static final long AMAZON_HOME_MS = 600_000L;
    /**
     * In case that start comes late. On the stick SCREEN_OFF reached us 0.2 to 0.6 s after
     * the screen went off, which adds to this.
     */
    static final long RESERVE_MS = 3_000L;

    static final long UNKNOWN = -1L;
    private static final long NEVER = Long.MIN_VALUE / 2;

    private final int sdk;
    private long asleepAt = NEVER;
    private long slept = UNKNOWN;

    /** @param sdk Android version of the device */
    WakeCheck(int sdk) {
        this.sdk = sdk;
    }

    /** SCREEN_OFF came, or the service started while the device was asleep already. */
    void onAsleep(long now) {
        asleepAt = now;
    }

    /**
     * SCREEN_ON came. Android also sends one right before the first SCREEN_OFF after a boot.
     *
     * @param awake   whether the device really is awake
     * @param pressAt the last Home press. Presses during the sleep do not count, so one after
     *                {@link #onAsleep} came after the wake-up. On the stick SCREEN_ON takes 0.2
     *                to 0.3 s to reach us, and a short press is over by then.
     */
    Answer onScreenOn(boolean awake, long pressAt, long now) {
        if (!awake) return Answer.ASLEEP;
        long since = asleepAt;
        asleepAt = NEVER;
        slept = since == NEVER ? UNKNOWN : now - since;
        if (sdk < FIRST_SDK) return Answer.NOT_MEASURED;
        if (slept < AMAZON_HOME_MS + RESERVE_MS) return Answer.TOO_SHORT;
        return pressAt > since ? Answer.HOME_PRESS : Answer.LAUNCH;
    }

    /** How many ms the device slept before the last SCREEN_ON, or {@link #UNKNOWN}. */
    long slept() {
        return slept;
    }
}

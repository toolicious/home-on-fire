// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * One start of an app through an alarm (Fire OS 7, {@link AlarmStarter}), and what happens
 * if the app does not show up:
 *  - {@link #FIRE_MS} after the start: the alarm did not fire. It is canceled, and the app
 *    is started directly, as without the alarm. Android holds that start until 5 s after
 *    Home, so the loading screen comes up.
 *  - {@link #LAST_CHECK_MS}: the alarm fired, but the app has no window yet and Amazon home
 *    is in front. Amazon home went over our start, so the app is started once more.
 *
 * In between, a missing window means that the app takes long to load. Nothing holds it
 * back, so there is no loading screen, as on Fire OS 8, and no second start (#11).
 *
 * So a Home press gets one start through the alarm and at most one more.
 *
 * Plain Java without Android classes, so test/AlarmLaunchTest.java can drive it. Times are
 * {@code System.currentTimeMillis()} values.
 */
final class AlarmLaunch {

    /**
     * How long Android 9 holds back starts after a Home press
     * ({@code ActivityManagerService.APP_SWITCH_DELAY_TIME}).
     */
    static final long LOCK_MS = 5_000L;
    /**
     * An alarm that may fire right away takes a few ms, but a slow stick can be busy with
     * Amazon home. The wait costs nothing: a direct start is held until 5 s after Home, no
     * matter when it goes out.
     */
    static final long FIRE_MS = 1_000L;
    /**
     * Longer than a launcher needs to load, also on a slow stick. Until then a missing
     * window can just mean that it is still loading.
     */
    static final long LAST_CHECK_MS = 4_000L;
    /** After that a start that never showed a window no longer counts as on its way. */
    static final long GIVE_UP_MS = 10_000L;

    private static final long NEVER = Long.MIN_VALUE / 2;

    /** How the last start through an alarm turned out. For the log screen. */
    enum Result {
        /** There was none yet. */
        NONE,
        /** The app came up. */
        WORKED,
        /** The alarm did not fire. */
        NOT_FIRED,
        /** The alarm fired, but Amazon home stayed in front. */
        COVERED,
    }

    private long startedAt = NEVER;
    private boolean direct;
    private boolean shown;
    private boolean mayRestart;
    private boolean keySince;
    private Result result = Result.NONE;

    /**
     * Whether a start has to go through an alarm.
     *
     * @param ready     alarms may fire right away on this device
     * @param sinceHome ms since the last Home press or Amazon home window
     */
    static boolean wanted(boolean ready, long sinceHome) {
        return ready && sinceHome < LOCK_MS;
    }

    /**
     * Whether Android can hold a start back, so that the loading screen has a wait to cover.
     * Where alarms do not fire right away, every start counts, as before.
     *
     * @param sent this start went to the alarm service
     */
    static boolean mayBeHeld(boolean ready, boolean sent, long sinceHome) {
        return !sent && (!ready || sinceHome < LOCK_MS);
    }

    /** The alarm is set. */
    void begin(boolean mayRestart, long now) {
        startedAt = now;
        direct = false;
        shown = false;
        keySince = false;
        this.mayRestart = mayRestart;
    }

    /** Nothing to watch any more: a newer press, an escape, another app. */
    void end() {
        startedAt = NEVER;
        direct = false;
        shown = false;
        mayRestart = false;
    }

    /** The app came to the front. True the first time. */
    boolean onWindow() {
        if (startedAt == NEVER || shown) return false;
        shown = true;
        if (!direct) result = Result.WORKED;
        return true;
    }

    /** A key went down since the start: the user is doing something else. */
    void onKey() {
        mayRestart = false;
        keySince = true;
    }

    /** Started through an alarm, and no window yet. */
    boolean isOnItsWay(long now) {
        return !direct && isWaiting(now);
    }

    /** Started directly because the alarm failed, and no window yet: Android holds it. */
    boolean isHeld(long now) {
        return direct && isWaiting(now);
    }

    private boolean isWaiting(long now) {
        return startedAt != NEVER && !shown && now - startedAt < GIVE_UP_MS;
    }

    /**
     * After {@link #FIRE_MS}. True: cancel the alarm and start the app directly. Whether the
     * app already showed a window does not count here: without the alarm that window was
     * there before the start.
     */
    boolean onFireCheck(boolean fired) {
        if (startedAt == NEVER || direct || fired) return false;
        direct = true;
        shown = false;
        result = Result.NOT_FIRED;
        return true;
    }

    /** After {@link #LAST_CHECK_MS}. True: start the app directly. */
    boolean onLastCheck(boolean amazonHomeInFront) {
        if (startedAt == NEVER || direct || shown || !amazonHomeInFront) return false;
        if (!keySince) result = Result.COVERED;
        if (!mayRestart) {
            // The user moved on, or this was the second start already.
            end();
            return false;
        }
        direct = true;
        return true;
    }

    /** Of the last start that got that far. A key or a new press can cut one short. */
    Result result() {
        return result;
    }
}

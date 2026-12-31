// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Home presses as Fire OS announces them to every open window.
 *
 * On a Home press the window manager tells each window to close its system dialogs, with
 * the reason "homekey" ({@code View.onCloseSystemDialogs}, see {@link HomeKeyWindow}). On a
 * Fire OS 8.1.8.6 TV that message came with 10 of 10 presses, 1 to 77 ms before Amazon
 * home was started (TV test of 2026-12-30). The broadcast with the same content is kept
 * from third-party apps by a signature permission. Before this, Home on Fire took Amazon
 * home coming to the front as a Home press, which lags the press by 0.4 to 1.7 s and also
 * happens without one (Back, the Apps button, Settings, an input picked).
 *
 * Without any message since the service started, everything stays as before
 * ({@link Arrival#LEGACY}), except for the limit in {@link #takeRestart}. Once one came, a
 * press is decided here from the message:
 *  - Fire OS 8, and Fire OS 7 with the alarm start ({@link AlarmStarter}): the target
 *    starts {@link #LAUNCH_DELAY_MS} after the message, without waiting for Amazon home.
 *    The Amazon home windows of that press then start nothing. One check
 *    {@link #RECHECK_MS} after our launch starts it once more if Amazon home still ended
 *    up in front. After an alarm start that check waits until the target showed a window,
 *    and {@link AlarmLaunch} covers the time before that.
 *  - Fire OS 7 without the alarm start: the system holds the launch anyway, so it still
 *    starts when Amazon home comes up. If Amazon home is already in front, no window
 *    follows, and it starts after {@link #LAUNCH_DELAY_MS} as well.
 *  - A second press at most {@link #DOUBLE_MS} after the first, from message to message,
 *    is the double-press escape. The press after that counts as a single one again.
 *  - Our own GLOBAL_ACTION_HOME sends the same message; the first one after it is ours.
 *
 * Plain Java without Android classes, so test/HomePressTest.java can drive it with a
 * made-up clock. Times are {@code System.currentTimeMillis()} values.
 */
final class HomePress {

    /** What a message was. */
    enum Kind {
        /** Another reason, such as "dream" from the screensaver. */
        OTHER,
        /** The message our own GLOBAL_ACTION_HOME caused. */
        OWN,
        /** A second message for the same press. */
        REPEAT,
        SINGLE,
        DOUBLE,
    }

    /** What to do about a real press. */
    enum Outcome {
        /** Not a real press. */
        NONE,
        /** Start the target {@link #LAUNCH_DELAY_MS} after the message. */
        LAUNCH,
        /** Slow start: start the target when Amazon home comes up, as before. */
        AWAIT_WINDOW,
        /** Double press: stay on Amazon home. */
        ESCAPE,
        /** The same while the system held our launch. This press put it below Amazon home. */
        HELD_BY_SYSTEM,
        /** Replace Home is off or no target is set. */
        OFF,
        /** A button is being learned, or something asked to hold the redirect. */
        LEFT_ALONE,
    }

    /** What an Amazon home window is. */
    enum Arrival {
        /** The device has sent no message yet: decide as before. */
        LEGACY,
        /** It belongs to a press that is already taken care of. */
        PRESS,
        /** Slow start: the window the press waited for. Start the target now. */
        PRESS_LAUNCH,
        /** The device sends messages, and none came for this window. */
        NO_MESSAGE,
    }

    /** What to do with an Amazon home window without a message, soon after our launch. */
    enum Quiet {
        /** Decide as for any other window. */
        CONTINUE,
        /** A late window while an app has the screen (#11). Start nothing. */
        LATE_EVENT,
        /** Check again after {@link #VERIFY_MS}, and start something then if needed. */
        VERIFY,
    }

    /**
     * From the message to our launch. On Fire OS 8, Amazon home was started at most 85 ms
     * after the message (34 presses on 2026-12-30), and a launch after its start lands on
     * top of it. Android 9 holds a launch until then, and the start of Amazon home puts
     * everything held so far below itself.
     */
    static final long LAUNCH_DELAY_MS = 100L;
    /** Longest gap between two messages that still makes a double press. */
    static final long DOUBLE_MS = 1_000L;
    /** Two messages this close are one press, in case a device sends twice. */
    static final long REPEAT_MS = 80L;
    /**
     * How long after our GLOBAL_ACTION_HOME its own message may come. Measured 0.84 and
     * 1.24 s on the TV, probably later while the remote's Home button is still held.
     */
    static final long OWN_ACTION_MS = 5_000L;
    /** From our launch to the check whether Amazon home ended up in front after all. */
    static final long RECHECK_MS = 1_000L;
    /** A window of the press after that point moves the check to this long after it. */
    static final long LATE_RECHECK_MS = 300L;
    /** How long after a press an Amazon home window still belongs to it. Late ones: 4 s. */
    static final long OWNS_MS = 5_000L;
    /** See {@link Quiet#VERIFY}. */
    static final long VERIFY_MS = 700L;
    /** An Apps grid window this soon after a press comes from an Apps press before it. */
    static final long APPS_LATE_MS = 300L;
    /** See {@link #takeRestart}. */
    static final long RESTART_MS = 30_000L;
    /** The same while no message came: this many, each this soon after our last launch. */
    static final int LEGACY_RESTARTS = 3;
    static final long LEGACY_ROW_MS = 10_000L;

    /** Not 0: the clock of a test can start there. */
    private static final long NEVER = Long.MIN_VALUE / 2;

    private boolean announces;
    private long ownActionAt = NEVER;
    private long lastPressAt = NEVER;
    private boolean lastWasDouble;

    /** The last real press, and whether its Amazon home windows belong to it. */
    private long pressAt = NEVER;
    private boolean owns;
    private boolean awaitingWindow;
    /** Our launch for that press, and the one check that may start it again. */
    private boolean launched;
    private boolean relaunched;
    /** It went out through an alarm, and the target has not shown a window since. */
    private boolean targetLoading;
    private long recheckAt = NEVER;
    /** The last start that no press and no key asked for, its app, and how many in a row. */
    private long restartAt = NEVER;
    private String restartApp;
    private int restarts;
    /** The last of them went out while Fire OS 7 held our launch. */
    private boolean heldRestart;

    /** Whether a real press came since the service started. */
    boolean announces() {
        return announces;
    }

    /** Whether the last real press came less than {@code ms} ago. */
    boolean pressWithin(long now, long ms) {
        return now - lastPressAt < ms;
    }

    /** ms since the last real press, or -1 without one. */
    long sinceLastPress(long now) {
        return lastPressAt == NEVER ? -1L : now - lastPressAt;
    }

    /** A message reached the window. */
    Kind onMessage(String reason, boolean escapeOn, long now) {
        if (!"homekey".equals(reason)) return Kind.OTHER;
        if (ownActionAt != NEVER) {
            boolean ours = now - ownActionAt <= OWN_ACTION_MS;
            ownActionAt = NEVER;
            if (ours) return Kind.OWN;
        }
        if (now - lastPressAt < REPEAT_MS) return Kind.REPEAT;
        announces = true;
        boolean isDouble = escapeOn && !lastWasDouble && now - lastPressAt <= DOUBLE_MS;
        lastWasDouble = isDouble;
        lastPressAt = now;
        return isDouble ? Kind.DOUBLE : Kind.SINGLE;
    }

    /**
     * Decides a real press and takes over its Amazon home windows.
     *
     * @param held           a button is being learned, or the redirect is on hold
     * @param slowStart      Fire OS 7 holds a launch after Home, because the alarm start
     *                       is not available. The next two only matter then
     * @param amazonHomeInFront Amazon home is in front, so it sends no window for this press
     * @param launchHeld     the system still holds our last launch
     */
    Outcome decide(Kind kind, boolean hijackOn, boolean hasTarget, boolean held,
                   boolean slowStart, boolean amazonHomeInFront, boolean launchHeld, long now) {
        if (kind != Kind.SINGLE && kind != Kind.DOUBLE) return Outcome.NONE;
        pressAt = now;
        owns = false;
        awaitingWindow = false;
        launched = false;
        relaunched = false;
        targetLoading = false;
        recheckAt = NEVER;
        restarts = 0;
        if (held) return Outcome.LEFT_ALONE;
        if (!hijackOn || !hasTarget) return Outcome.OFF;
        owns = true;
        if (kind == Kind.DOUBLE) {
            return slowStart && launchHeld ? Outcome.HELD_BY_SYSTEM : Outcome.ESCAPE;
        }
        if (!slowStart || amazonHomeInFront) return Outcome.LAUNCH;
        awaitingWindow = true;
        return Outcome.AWAIT_WINDOW;
    }

    /** Our launch for the current press went out. Arms the one check after it. */
    void onLaunched(long now) {
        if (!owns) return;
        launched = true;
        awaitingWindow = false;
        recheckAt = now + RECHECK_MS;
    }

    /**
     * The same after an alarm start (Fire OS 7). No check yet: a launcher that takes longer
     * than a second to load would get a second start on top of the first one.
     */
    void onAlarmLaunched() {
        if (!owns) return;
        launched = true;
        awaitingWindow = false;
        targetLoading = true;
        recheckAt = NEVER;
    }

    /** The target showed its own window. An Amazon home window after that covers it. */
    void onTargetShown() {
        targetLoading = false;
    }

    /** Whether a check is armed. */
    boolean recheckArmed() {
        return recheckAt != NEVER;
    }

    /** When the armed check is due. */
    long recheckAt() {
        return recheckAt;
    }

    /**
     * Whether the check may look now. Too early (a late window moved it) leaves it armed,
     * so the caller posts it again. Otherwise it is used up; a later window of the press
     * can arm it once more.
     */
    boolean takeRecheck(long now) {
        if (recheckAt == NEVER || now < recheckAt) return false;
        recheckAt = NEVER;
        return owns && launched && !relaunched;
    }

    /** The check started the target again. It never does so twice for one press. */
    void onRelaunched() {
        relaunched = true;
        recheckAt = NEVER;
    }

    /** Amazon home came to the front. */
    Arrival onAmazonHome(long now) {
        if (!announces) return Arrival.LEGACY;
        if (!owns || now - pressAt > OWNS_MS) return Arrival.NO_MESSAGE;
        if (awaitingWindow) {
            awaitingWindow = false;
            return Arrival.PRESS_LAUNCH;
        }
        // A window this late can come after the check already looked, so look again.
        if (launched && !relaunched && !targetLoading
                && (recheckAt == NEVER || recheckAt < now + LATE_RECHECK_MS)) {
            recheckAt = now + LATE_RECHECK_MS;
        }
        return Arrival.PRESS;
    }

    /** A key went down: whatever Amazon home shows up next comes from that, not the press. */
    void onKey() {
        owns = false;
        restarts = 0;
    }

    /**
     * Amazon home is in front without a press or a key since our last launch, so the app we
     * launched closed by itself. Whether {@code app} may start now: only once in a row,
     * because a launcher that crashes right away would keep starting forever.
     *
     * While no message came, it can also be a Home press. So {@link #LEGACY_RESTARTS} in a
     * row are allowed then. From {@link #LEGACY_ROW_MS} after our last launch on, it always
     * counts as a press.
     *
     * @param held Fire OS 7 may still hold that launch, and a second press puts it below
     *             Amazon home. Without messages, the first start for that is not counted
     */
    boolean takeRestart(String app, long sinceLaunch, boolean held, long now) {
        if (announces) {
            if (now - restartAt >= RESTART_MS) restarts = 0;
        } else {
            if (sinceLaunch >= LEGACY_ROW_MS) return true;
            boolean free = held && !heldRestart;
            heldRestart = held;
            if (free) return true;
        }
        if (!app.equals(restartApp)) restarts = 0;
        if (restarts >= (announces ? 1 : LEGACY_RESTARTS)) return false;
        restarts++;
        restartAt = now;
        restartApp = app;
        return true;
    }

    /** An app other than the target and Amazon home came to the front. */
    void onOtherApp() {
        owns = false;
    }

    /** While no message came: restarts from here on are not in a row with earlier ones. */
    void endLegacyRow() {
        if (!announces) restarts = 0;
    }

    /**
     * Amazon's Apps grid came up, and Amazon home comes next from there. Its window lagged
     * the Apps button by up to 1.2 s on the TV, so Home can have been pressed in between.
     */
    void onAppsGrid(long now) {
        if (now - pressAt >= APPS_LATE_MS) owns = false;
    }

    /** We sent GLOBAL_ACTION_HOME. Its message is ours, and the user wants Amazon home. */
    void onOwnHomeAction(long now) {
        ownActionAt = now;
        owns = false;
    }

    /**
     * An Amazon home window without a message, {@code sinceLaunch} ms after one of our
     * launches. Inside the first second and without a Back it used to count as the second
     * press of a double press; with messages it never does.
     *
     * @param maybeBack  Back was the last key since that launch, or we missed keys
     * @param keySince   any key came since that launch
     * @param appInFront the query names an app, whether we launched it or the user opened it
     */
    static Quiet noMessageArrival(long sinceLaunch, boolean maybeBack, boolean keySince,
                                  boolean appInFront) {
        if (appInFront) {
            // It stays. But the query can still name an app that just closed, so check again.
            // Not after OK in the target: Amazon home then leads to Settings (#12).
            return keySince && !maybeBack ? Quiet.LATE_EVENT : Quiet.VERIFY;
        }
        return sinceLaunch >= DoublePress.GUARD_MS || maybeBack ? Quiet.CONTINUE : Quiet.VERIFY;
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * When the launcher starts after a boot on Fire OS 6 ({@link HomeService}).
 *
 * Fire OS 6 keeps its boot animation on the screen until Amazon home signals that it is
 * ready, or for 60 s without a signal. The signal is the secure setting {@link #SETTING}. A
 * launcher that covers Amazon home before that could keep the signal from coming, so it
 * starts right after the signal. The animation still runs then. On the stick (2026-12-31)
 * the times after power-on were:
 *  - 24.3 s: the user is unlocked.
 *  - 24.6 s: Fire OS opens Amazon home. A launcher that is already there would end up behind
 *    it.
 *  - 24.8 s: the service runs.
 *  - 27.5 s: Amazon home sends the signal.
 *  - 27.7 s: the launcher starts.
 *  - 30.0 s: the animation ends, as in a boot without our start (29.8 s). Nobody can have
 *    opened an app before that, so nothing has to check what is in front.
 *  - 35.3 s: BOOT_COMPLETED arrives.
 *
 * The setting survives a boot. The stick had already set it back when the service looked.
 * Another device may do that later, so only a change to {@link #READY} counts as the signal.
 * If the value is there from the beginning, the launcher starts with BOOT_COMPLETED or after
 * {@link #SHORT_WAIT_MS}, and once more if the signal comes after all.
 *
 * Plain Java without Android classes, so test/BootCheckTest.java can drive it.
 */
final class BootCheck {

    /** Why the launcher starts. For the log. */
    enum Reason { SIGNAL, BOOT_COMPLETED, LONGEST_WAIT }

    static final String SETTING = "bootanim.real_home_ready";
    static final String READY = "1";

    /** How long to wait for the signal. Fire OS gives up after that time as well. */
    static final long WAIT_MS = 60_000L;
    /**
     * The same if there may be no signal: the setting does not exist, as on Fire OS 5, or
     * it has been {@link #READY} from the beginning.
     */
    static final long SHORT_WAIT_MS = 10_000L;

    private boolean seen;
    private boolean waiting;
    private boolean launched;
    /** The last value of the setting. */
    private String value;
    /** What a Home press during the wait asked for. Null without one. */
    private Boolean pressed;

    /**
     * A boot message came: LOCKED_BOOT_COMPLETED, and later on BOOT_COMPLETED.
     *
     * @param completed it is BOOT_COMPLETED
     * @param setting   the value of {@link #SETTING}, null if it does not exist
     * @return why to start the launcher now, or null
     */
    Reason onBoot(boolean completed, String setting) {
        if (!seen) {
            seen = true;
            waiting = true;
            value = setting;
        }
        if (!completed || !isWaiting() || !READY.equals(value)) return null;
        launched = true;
        return Reason.BOOT_COMPLETED;
    }

    /** Whether a boot message came before. */
    boolean seen() {
        return seen;
    }

    /** The setting changed. Returns why to start the launcher now, or null. */
    Reason onChange(String setting) {
        if (!waiting) return null;
        value = setting;
        if (!READY.equals(setting)) return null;
        waiting = false;
        launched = true;
        return Reason.SIGNAL;
    }

    /** The wait is over. Returns why to start the launcher now, or null. */
    Reason onTimeout() {
        boolean start = isWaiting();
        waiting = false;
        launched = true;
        return start ? Reason.LONGEST_WAIT : null;
    }

    /** How long to wait from now on, with the last value of the setting. */
    long waitMs() {
        return value == null || READY.equals(value) ? SHORT_WAIT_MS : WAIT_MS;
    }

    /** Whether the launcher and our own task still have to stay away from Amazon home. */
    boolean isWaiting() {
        return waiting && !launched;
    }

    /**
     * A Home press. During the wait it only decides whether the launcher starts afterwards.
     *
     * @param launch the press asks for the launcher, and not for Amazon home
     * @return whether that is all there is to do
     */
    boolean onHomePress(boolean launch) {
        if (!isWaiting()) {
            waiting = false;
            return false;
        }
        pressed = launch;
        return true;
    }

    /** Whether the start wants the launcher at all. A Home press overrides the option. */
    boolean wantsLauncher(boolean launchOnBoot) {
        return pressed != null ? pressed : launchOnBoot;
    }
}

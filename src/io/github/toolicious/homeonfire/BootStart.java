// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Who starts the target after a boot, and when. Plain Java, so the decisions run in
 * tests without a device. {@link HijackService} and {@link BootReceiver} feed it with
 * {@code SystemClock.elapsedRealtime()}, the time since power-on, as the clock.
 *
 * Measured on Fire OS 8.1.8.6 (2026-12-30): the service connects about 10 s after Amazon
 * home starts, BOOT_COMPLETED arrives about 40 s after that. So the service takes the
 * start: once connected, it starts the target on the first Amazon home window, or right
 * away if Amazon home is already in front and sends no window. After that start Amazon
 * home may cover the target once more (PR #17), and one more start is allowed for that.
 * BOOT_COMPLETED stays as the fallback, and holds back once the service has started the
 * target. In PR #17 Amazon home came about 10 s after it, so it allows one more start too.
 *
 * A key, a Home press, a mapped button, the long press or an app that comes to the front
 * ends the window, so nobody who went to Amazon home on purpose is pulled back.
 */
final class BootStart {

    /** The service takes the start only if it connects this soon after power-on. */
    static final long BOOT_WINDOW_MS = 5 * 60_000L;
    /** How long after the service connects the first Amazon home window starts the target. */
    static final long START_MS = 2 * 60_000L;
    /** How long after a boot start Amazon home may cover it and get it started once more. */
    static final long RECOVERY_MS = 30_000L;
    /** An Amazon home window this soon after a boot start belongs to that start. */
    static final long RECOVERY_GUARD_MS = 1_000L;
    /** Interval of the checks for Amazon home already being in front at connect. */
    static final long CHECK_MS = 1_000L;
    /** How many of those checks, for a launcher that reports no active window yet. */
    static final int CHECKS = 20;

    static final long NEVER = Long.MIN_VALUE / 2;

    /** What the pending window is for. */
    enum Stage {
        NONE,
        /** The service connected after a boot and starts the target. */
        START,
        /** The target was started for the boot, Amazon home may cover it once. */
        RECOVER,
    }

    /** One check for Amazon home already being in front after the service connected. */
    enum Front { STOP, WAIT, LAUNCH, TARGET_IN_FRONT, APP_IN_FRONT }

    /** What BOOT_COMPLETED does. */
    enum Receiver { LAUNCH, TARGET_IN_FRONT, APP_IN_FRONT, LEFT_TO_SERVICE }

    private Stage stage = Stage.NONE;
    private long until = NEVER;
    private long launchAt = NEVER;
    private long targetLaunchedAt = NEVER;
    private long actionAt = NEVER;

    /**
     * The service connected. Returns true if it takes the start for this boot: launch on
     * boot on, a target set, not taken by an earlier connection in the same boot, and the
     * device up for less than {@link #BOOT_WINDOW_MS}.
     */
    boolean onServiceConnected(boolean launchOnBoot, boolean hasTarget, boolean takenThisBoot,
                               long now) {
        if (!launchOnBoot || !hasTarget || takenThisBoot || now >= BOOT_WINDOW_MS) return false;
        arm(Stage.START, now + START_MS);
        return true;
    }

    /** The pending stage, without using it up. */
    Stage pending(long now) {
        return now < until ? stage : Stage.NONE;
    }

    /**
     * An Amazon home window. Returns the stage it uses up. A window right after a boot
     * start belongs to that start and leaves the recovery armed. So does a late one, with
     * the target still in front.
     */
    Stage takeAmazonHome(boolean targetInFront, long now) {
        Stage s = pending(now);
        if (s == Stage.RECOVER
                && (targetInFront || now - launchAt < RECOVERY_GUARD_MS)) {
            return Stage.NONE;
        }
        cancel();
        return s;
    }

    /** One check after connect: what is in front, as far as the service can see. */
    Front onFrontCheck(boolean amazonHome, boolean target, boolean appInFront, long now) {
        if (pending(now) != Stage.START) return Front.STOP;
        if (amazonHome) return Front.LAUNCH;
        if (target) {
            cancel();
            return Front.TARGET_IN_FRONT;
        }
        if (appInFront) {
            cancel();
            return Front.APP_IN_FRONT;
        }
        return Front.WAIT;
    }

    /** The target was started for the boot, by the service or by BOOT_COMPLETED. */
    void onBootLaunched(long now) {
        launchAt = now;
        arm(Stage.RECOVER, now + RECOVERY_MS);
    }

    /** ms since the last start for the boot, or a very large number without one. */
    long sinceBootLaunch(long now) {
        return now - launchAt;
    }

    /** The service started the target, for whatever reason. */
    void onTargetLaunched(long now) {
        targetLaunchedAt = now;
    }

    /** A key, a Home press, a mapped button or the long press. */
    void onUserAction(long now) {
        actionAt = now;
        cancel();
    }

    /** An app other than the target came to the front. It stays there. */
    void onAppOpened() {
        cancel();
    }

    void cancel() {
        stage = Stage.NONE;
        until = NEVER;
    }

    /**
     * BOOT_COMPLETED. Once the service has started the target, it starts it again only if
     * Amazon home is in front and nobody pressed a key or Home since that start. With the
     * target in front, it arms the recovery, unless somebody pressed a key since the boot.
     *
     * @param homeAnnounced a Home press reaches us before Amazon home does. Without that,
     *                      the recovery would undo the first Home press
     */
    Receiver onBootCompleted(boolean targetInFront, boolean appInFront,
                             boolean amazonHomeInFront, boolean homeAnnounced, long now) {
        if (targetInFront) {
            if (homeAnnounced && actionAt == NEVER) arm(Stage.RECOVER, now + RECOVERY_MS);
            return Receiver.TARGET_IN_FRONT;
        }
        if (appInFront) return Receiver.APP_IN_FRONT;
        if (targetLaunchedAt != NEVER
                && !(amazonHomeInFront && actionAt < targetLaunchedAt)) {
            return Receiver.LEFT_TO_SERVICE;
        }
        return Receiver.LAUNCH;
    }

    private void arm(Stage s, long deadline) {
        stage = s;
        until = deadline;
    }
}

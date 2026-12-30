// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * One start of the launcher through our own task (Fire OS 6, {@link JumpActivity}), and
 * what happens if that task does not come to the front.
 *
 * {@link #begin} asks for the start and the service brings the task to the front, again every
 * {@link #RETRY_MS} while the request is open. Whichever comes first uses the request up:
 *  - {@link #onTaskInFront}: the task is in front and starts the launcher.
 *  - {@link #onTimeout}, {@link #WAIT_MS} later: the launcher is started directly. Android
 *    holds that start until 5 s after Home.
 *
 * So a request leads to one start, and a task that shows up late only goes back. The direct
 * start waits those {@link #WAIT_MS} even if there is no task at all. It would be held
 * anyway, and until then a second press can still take it back.
 *
 * Plain Java without Android classes, so test/TaskLaunchTest.java can drive it. Times are
 * {@code SystemClock.uptimeMillis()} values.
 */
final class TaskLaunch {

    static final long WAIT_MS = 1_000L;
    /**
     * On the stick the task was in front 20 to 80 ms after the request (2026-12-30). Android 7.1
     * can lose a request, though: {@code AppTaskImpl.moveToFront} locks itself and not the
     * activity manager, and if Amazon home reports its pause at that moment, our activity is
     * never resumed. In the emulator that hit one press in seven. With resumeWhilePausing in the
     * manifest Amazon home no longer reports the pause, and it stopped. If it ever happens
     * anyway, asking once more makes up for it.
     */
    static final long RETRY_MS = 200L;
    /**
     * How long after a Home press our own task may be put back in place. Until then Android
     * holds that start as well ({@link AlarmLaunch#LOCK_MS}).
     */
    static final long RESTORE_MS = AlarmLaunch.LOCK_MS + 500L;
    /**
     * A start that went out this short before a Home press may still have been too late for it:
     * the window hears about the press a few ms after Android starts to hold new starts back.
     */
    static final long OVERLAP_MS = 50L;

    private static final long NEVER = Long.MIN_VALUE / 2;

    private long startedAt = NEVER;
    private String app;
    private boolean fellBack;

    /** Asks for a start of {@code app}. Replaces a request that is still open. */
    void begin(String app) {
        this.app = app;
    }

    /** Takes the request back: a newer press, or the service ends. */
    void cancel() {
        app = null;
    }

    /** The task has not come to the front yet, so asking again makes sense. */
    boolean isOpen() {
        return app != null;
    }

    /** Our own task is in front. Returns the app to start, or null if it should just go back. */
    String onTaskInFront() {
        String wanted = app;
        app = null;
        if (wanted != null) fellBack = false;
        return wanted;
    }

    /** The task did not come in time. Returns the app to start directly, or null. */
    String onTimeout() {
        String wanted = app;
        app = null;
        if (wanted != null) fellBack = true;
        return wanted;
    }

    /** The launcher was started from our own task. */
    void onStarted(long now) {
        startedAt = now;
    }

    /**
     * Whether the last start may have come too late for the double press at {@code pressAt}.
     * Android then holds it and brings the launcher up 5 s later, over Amazon home.
     */
    boolean overlaps(long pressAt) {
        return startedAt > pressAt - OVERLAP_MS;
    }

    /** Whether the last start had to go out directly. For the log screen. */
    boolean fellBack() {
        return fellBack;
    }
}

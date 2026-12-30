// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Whether Amazon home is in front, for {@link HomeService}, which has no accessibility
 * service to ask.
 *
 * Since Android 5, {@code ActivityManager.getRunningTasks} only returns an app's own tasks
 * and the home screen. In the Android 7.1.2 source ({@code ActivityStack.getTasksLocked})
 * the first entry comes from the stack in front:
 *  - Amazon home is in front: the home screen comes first.
 *  - Any other app is in front: it is left out, and our own task from the same stack comes
 *    first. Without a task of our own the home screen would come first here too, so then
 *    the answer is {@link Answer#UNKNOWN}.
 *
 * On the stick the answer was {@link Answer#NO} with Amazon home in front (2026-12-30, the
 * only case so far), so Fire OS 6 may leave the home screen out. HomeService logs the whole
 * list to find that out.
 *
 * Android 5 sorts the entries by when they were last used, whatever is in front, so there
 * the answer is always {@link Answer#UNKNOWN}.
 *
 * Plain Java without Android classes, so test/FrontCheckTest.java can drive it.
 */
final class FrontCheck {
    private FrontCheck() {}

    enum Answer { YES, NO, UNKNOWN }

    /** The first Android version (6.0) that puts the task in front first. */
    static final int FIRST_SDK = 23;

    /**
     * @param sdk             Android version of the device
     * @param ownTask         our own task ({@link JumpActivity}) exists
     * @param anyTask         the list is not empty
     * @param amazonHomeFirst its first entry shows Amazon's home package
     */
    static Answer amazonHome(int sdk, boolean ownTask, boolean anyTask, boolean amazonHomeFirst) {
        if (sdk < FIRST_SDK || !ownTask || !anyTask) return Answer.UNKNOWN;
        return amazonHomeFirst ? Answer.YES : Answer.NO;
    }
}

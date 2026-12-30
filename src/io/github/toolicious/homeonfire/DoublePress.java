// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * Whether an Amazon home arrival shortly after one of our launches is left alone: either
 * a second Home press that asks to stay on Amazon home (the double-press escape), or a
 * repeat event of the press that already redirected.
 *
 * Fire OS shows the Home key to no app, so the time from our launch to the next Amazon
 * home arrival is the only measure of a double press. That arrival lags the press by
 * 0.4 to 1.5 s on a Fire OS 8 TV. In the TV test of 2026-12-30, presses 912 and 1186 ms
 * apart put the second arrival 1373 and 1586 ms after our launch, so a one-second window
 * sent both back to the launcher.
 *
 * Plain Java without Android classes, so test/DoublePressTest.java can drive it.
 */
final class DoublePress {

    /**
     * Inside this span after our launch the arrival is held unless a Back came in between
     * (or keys went by unseen, issue #14). Also used by HijackService as its general
     * double-launch debounce.
     */
    static final long GUARD_MS = 1_000L;

    /**
     * Up to this long after a Home redirect, an arrival still counts as the escape when no
     * key at all came in between. A key means the user did something in the launcher, so
     * the Home press after it is a fresh one.
     */
    static final long ESCAPE_MS = 2_000L;

    /**
     * Used instead when the double-press escape is off: long enough to swallow the repeat
     * events a single Home press produces, short enough that a deliberate second press
     * still redirects.
     */
    static final long DUPLICATE_MS = 300L;

    private DoublePress() {}

    /**
     * @param sinceLaunch       ms since our last launch
     * @param escapeOn          the double-press escape switch
     * @param afterHomeRedirect our last launch answered a Home press. After a mapped
     *                          button or OK on the Home tab, only {@link #GUARD_MS} applies
     * @param backSince         the last key since that launch was Back
     * @param keySince          any key went down since that launch
     * @param keysUnseen        keys may have gone by unseen since that launch
     */
    static boolean holdsArrival(long sinceLaunch, boolean escapeOn, boolean afterHomeRedirect,
                                boolean backSince, boolean keySince, boolean keysUnseen) {
        // Unseen keys may have held a Back, which would make this a return to Amazon home.
        boolean maybeBack = backSince || keysUnseen;
        if (!escapeOn) return sinceLaunch < DUPLICATE_MS && !maybeBack;
        if (sinceLaunch < GUARD_MS) return !maybeBack;
        if (sinceLaunch < ESCAPE_MS && afterHomeRedirect) return !keySince && !keysUnseen;
        return false;
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Decides when the service's key filter ({@code FLAG_REQUEST_FILTER_KEY_EVENTS}) is on,
 * for the "Don't read buttons in other apps" option (issue #14). While any service filters
 * keys, held keys lose their repeats on some TVs (volume moves one step only), and some
 * apps lose their sound. With the option on, the filter is only on in the target, on
 * Amazon's own screens and while a button is being learned.
 *
 * Switching the filter resets the input state, so an OFF waits until no key seen going
 * down is still held. An ON cannot wait: with the filter off no key is seen.
 *
 * Plain Java without Android classes, so test/KeyFilterGateTest.java can drive it with a
 * made-up clock. Times are {@code System.currentTimeMillis()} values. The state here is
 * the decided one. {@link KeyFilter} applies it to the system a moment later.
 */
final class KeyFilterGate {

    /** What the window in front asks for. */
    enum Need { ON, OFF, KEEP }

    /** What a request did. */
    enum Step {
        /** Nothing changed. */
        NONE,
        /** The decided state changed and has to be applied. */
        SWITCH,
        /** OFF is held back until the keys still down come up. */
        HELD,
    }

    /**
     * A key that went down longer ago than this no longer holds an OFF back, in case its
     * key-up got lost. Held keys deliver no repeats while the filter is on, so a missing
     * repeat says nothing.
     */
    static final long HELD_MAX_MS = 10_000L;

    /** Not 0: the clock of a test can start there. */
    private static final long NEVER = Long.MIN_VALUE / 2;

    private boolean on = true;
    private boolean offPending;
    /** When the filter last came back on after being off. */
    private long onSince = NEVER;
    /** Keys seen going down and not up yet, with the time they went down. */
    private final Map<Integer, Long> down = new HashMap<Integer, Long>();

    /** Starts over from what the system reports. */
    void reset(boolean systemOn) {
        on = systemOn;
        offPending = false;
        onSince = NEVER;
        down.clear();
    }

    boolean isOn() {
        return on;
    }

    /** A window, the option or the service start asks for {@code need}. */
    Step request(Need need, long now) {
        if (need == Need.KEEP) return Step.NONE;
        if (need == Need.ON) {
            offPending = false;
            if (on) return Step.NONE;
            on = true;
            onSince = now;
            down.clear();
            return Step.SWITCH;
        }
        if (!on) return Step.NONE;
        if (anyDown(now)) {
            if (offPending) return Step.NONE; // already held back, logged once
            offPending = true;
            return Step.HELD;
        }
        switchOff();
        return Step.SWITCH;
    }

    /**
     * A key event seen while the filter is on. Returns {@link Step#SWITCH} when it was the
     * last key holding back an OFF.
     */
    Step onKey(int code, boolean isDown, int repeat, long now) {
        if (isDown) {
            if (repeat == 0) down.put(code, now);
            return Step.NONE;
        }
        down.remove(code);
        if (offPending && !anyDown(now)) {
            switchOff();
            return Step.SWITCH;
        }
        return Step.NONE;
    }

    /** A key still holding back an OFF, or -1. For the log. */
    int heldKey() {
        for (Integer code : down.keySet()) return code;
        return -1;
    }

    /**
     * Whether some keys since {@code t} went past the service unseen: the filter is off,
     * or came back on after {@code t}. Always false while the filter was never off.
     */
    boolean keysUnseenSince(long t) {
        return !on || onSince > t;
    }

    private void switchOff() {
        on = false;
        offPending = false;
        down.clear();
    }

    private boolean anyDown(long now) {
        Iterator<Map.Entry<Integer, Long>> it = down.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue() >= HELD_MAX_MS) it.remove();
        }
        return !down.isEmpty();
    }
}

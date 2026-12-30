// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.KeyFilterGate.Need;
import io.github.toolicious.homeonfire.KeyFilterGate.Step;

/**
 * Plays window and key sequences for the "Don't read buttons in other apps" option
 * (issue #14) through {@link KeyFilterGate} with a made-up clock. build.ps1 runs it after
 * javac and stops on a failure.
 */
public final class KeyFilterGateTest {

    private static final int OK = 23;
    private static final int BACK = 4;
    private static final int RED = 183;
    private static final int VOLUME_UP = 24;

    private static int checks;
    private static int failures;

    /** The target or Amazon home in front, then an app: the filter goes off once. */
    private static void offInAppOnlyOnce() {
        KeyFilterGate g = new KeyFilterGate();
        check("starts on", g.isOn());
        check("target keeps it on", g.request(Need.ON, 1_000) == Step.NONE);
        check("app switches it off", g.request(Need.OFF, 2_000) == Step.SWITCH);
        check("off", !g.isOn());
        check("second window of the app changes nothing", g.request(Need.OFF, 2_100) == Step.NONE);
        check("container window changes nothing", g.request(Need.KEEP, 2_200) == Step.NONE);
        check("still off", !g.isOn());
    }

    /** Back to the target: on again, and only once. */
    private static void onAgainInTarget() {
        KeyFilterGate g = new KeyFilterGate();
        g.request(Need.OFF, 1_000);
        check("target switches it on", g.request(Need.ON, 5_000) == Step.SWITCH);
        check("on", g.isOn());
        check("focus event in the target changes nothing", g.request(Need.ON, 5_100) == Step.NONE);
    }

    /** A key still down when the app comes up holds the OFF back until it is released. */
    private static void offWaitsForKeyUp() {
        KeyFilterGate g = new KeyFilterGate();
        // A mapped red button in the target starts the app on key-down.
        g.onKey(RED, true, 0, 1_000);
        check("held back", g.request(Need.OFF, 1_100) == Step.HELD);
        check("still on while held", g.isOn());
        check("held key named", g.heldKey() == RED);
        check("next window of the app reports nothing new", g.request(Need.OFF, 1_200) == Step.NONE);
        check("up of the held key switches off", g.onKey(RED, false, 0, 1_400) == Step.SWITCH);
        check("off after the key came up", !g.isOn());
    }

    /** Two keys down: the OFF waits for the second one too. */
    private static void offWaitsForAllKeys() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(OK, true, 0, 1_000);
        g.onKey(VOLUME_UP, true, 0, 1_050);
        check("held back by two keys", g.request(Need.OFF, 1_100) == Step.HELD);
        check("first up is not enough", g.onKey(OK, false, 0, 1_200) == Step.NONE);
        check("still on", g.isOn());
        check("second up switches off", g.onKey(VOLUME_UP, false, 0, 1_300) == Step.SWITCH);
        check("off", !g.isOn());
    }

    /** Back in the target before the held key came up: the held-back OFF is dropped. */
    private static void onCancelsHeldOff() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(OK, true, 0, 1_000);
        g.request(Need.OFF, 1_100);
        check("target in front again changes nothing", g.request(Need.ON, 1_200) == Step.NONE);
        check("key up does not switch off any more", g.onKey(OK, false, 0, 1_300) == Step.NONE);
        check("on", g.isOn());
    }

    /** A container window while the OFF is held back keeps it held back. */
    private static void keepKeepsHeldOff() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(OK, true, 0, 1_000);
        g.request(Need.OFF, 1_100);
        g.request(Need.KEEP, 1_150);
        check("up still switches off", g.onKey(OK, false, 0, 1_300) == Step.SWITCH);
    }

    /** A key-up that never came holds the OFF back for {@link KeyFilterGate#HELD_MAX_MS} at most. */
    private static void lostKeyUpExpires() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(OK, true, 0, 1_000);
        check("held back right after", g.request(Need.OFF, 2_000) == Step.HELD);
        check("given up on later", g.request(Need.OFF, 1_000 + KeyFilterGate.HELD_MAX_MS) == Step.SWITCH);
    }

    /** Repeats and plain key-ups do not count as keys going down. */
    private static void repeatsAndStrayUpsDoNotHold() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(VOLUME_UP, true, 3, 1_000);
        check("repeat without its first down holds nothing", g.request(Need.OFF, 1_100) == Step.SWITCH);
        g.request(Need.ON, 2_000);
        g.onKey(VOLUME_UP, false, 0, 2_050);
        check("stray up holds nothing", g.request(Need.OFF, 2_100) == Step.SWITCH);
    }

    /** With the option off nothing ever switches, and no key counts as unseen. */
    private static void neverOffMeansAllSeen() {
        KeyFilterGate g = new KeyFilterGate();
        g.onKey(BACK, true, 0, 1_000);
        g.onKey(BACK, false, 0, 1_100);
        check("nothing unseen", !g.keysUnseenSince(Long.MIN_VALUE / 4));
    }

    /**
     * Home in an app: Amazon home switches on before the redirect stamps its time, so a
     * second Home right after still reads as a double press (no Back unseen since).
     */
    private static void doublePressAfterHomeFromApp() {
        KeyFilterGate g = new KeyFilterGate();
        g.request(Need.OFF, 1_000);              // app in front
        g.request(Need.ON, 5_000);               // Amazon home arrives
        long lastHijackAt = 5_010;               // redirect to the target
        check("no keys unseen since the redirect", !g.keysUnseenSince(lastHijackAt));
    }

    /**
     * A mapped key starts an app, and Back in that app within the guard brings Amazon home
     * up. Back was unseen, so it must not read as a double press.
     */
    private static void backInAppAfterMappedLaunch() {
        KeyFilterGate g = new KeyFilterGate();
        long lastHijackAt = 1_000;               // the app was launched
        g.request(Need.OFF, 1_200);              // its window came up
        check("keys unseen while off", g.keysUnseenSince(lastHijackAt));
        g.request(Need.ON, 1_800);               // Amazon home after the unseen Back
        check("keys unseen until it came back on", g.keysUnseenSince(lastHijackAt));
    }

    /** The service starts while the system still has the filter off from before. */
    private static void resetFromSystemState() {
        KeyFilterGate g = new KeyFilterGate();
        g.reset(false);
        check("off after reset", !g.isOn());
        check("keys unseen", g.keysUnseenSince(0));
        check("app keeps it off", g.request(Need.OFF, 1_000) == Step.NONE);
        g.reset(true);
        check("on after reset", g.isOn());
        check("nothing unseen after reset to on", !g.keysUnseenSince(0));
    }

    public static void main(String[] args) {
        offInAppOnlyOnce();
        onAgainInTarget();
        offWaitsForKeyUp();
        offWaitsForAllKeys();
        onCancelsHeldOff();
        keepKeepsHeldOff();
        lostKeyUpExpires();
        repeatsAndStrayUpsDoNotHold();
        neverOffMeansAllSeen();
        doublePressAfterHomeFromApp();
        backInAppAfterMappedLaunch();
        resetFromSystemState();

        System.out.println("KeyFilterGateTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }
}

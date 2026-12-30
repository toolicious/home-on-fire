// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

/**
 * A visit to Amazon's own UI that did not start with a Home press.
 *
 * Fire OS shows the Home key to no app, so Home on Fire takes Amazon home
 * ({@code HomeActivity_vNext}) coming to the front as a Home press. Amazon routes other
 * trips through that same window. Settings opened from an app runs
 * {@code CTSDummySettingsHandler}, then {@code HomeActivity_vNext}, then
 * {@code MainSettingsActivity} up to 2.5 s later on Fire OS 8 (issue #12). On Fire OS 7
 * the Settings tab is part of {@code HomeActivity_vNext} itself. The Input key of a TV
 * opens its input list there too, and an input picked on Amazon home hands back to
 * {@code HomeActivity_vNext} before the HDMI picture comes up (issue #13). A visit starts
 * with such a trip, or with an escape to Amazon home, and ends when another app's window
 * comes up or when Home on Fire launches something.
 *
 * While a visit runs, an Amazon home arrival right after OK or Back is a move inside
 * Amazon's UI, and a second arrival with no other window in between is Amazon repeating
 * itself. A Home press leaves no key behind, so it still redirects. The focus-based Home
 * inference stays quiet for a few seconds after each sign of the visit, because Amazon
 * home moves its focus to the Home tab by itself after it comes up.
 *
 * Plain Java without Android classes, so test/ShellVisitTest.java can drive it with a
 * made-up clock. Times are {@code System.currentTimeMillis()} values.
 *
 * Taking OK in the target right before Amazon home as the start of a Settings trip comes
 * from kavie87's patch in issue #12. The pause after the HDMI picture, in which Amazon home
 * does not count as a Home press, comes from DesignMike's patch in issue #13 and was tested
 * on a TCL TV with Fire OS 14.
 */
final class ShellVisit {

    /** What to do with an Amazon home arrival. */
    enum Decision {
        /** Not part of a visit. The usual checks decide. */
        NONE,
        /** OK in the target or the Input key brought Amazon home up. A visit starts, no redirect. */
        START,
        /** A move inside the running visit, or Amazon repeating its last arrival. No redirect. */
        STAY,
        /** Back out of the Settings main page of a visit that began in the target. */
        BACK_TO_ORIGIN,
        /** Amazon handing back to its home right after the HDMI picture came up. No redirect. */
        TAIL,
    }

    /** What a window other than Amazon home belongs to. */
    enum Kind {
        /** Amazon's own UI: launcher screens, Settings, Quick Settings. */
        SHELL,
        /** Any app, the target included. */
        CONTENT,
        /** The HDMI picture. Ends the visit, but Amazon home may still come up behind it. */
        PASSTHROUGH,
    }

    /** What a window did to the visit, for the log. */
    enum Change { NONE, STARTED, ENDED }

    /**
     * How long OK or Back still explains an Amazon home arrival. Same span as
     * {@code HijackService.AMAZON_SHELL_NAV_WINDOW_MS}.
     */
    static final long KEY_MS = 2_000L;
    /**
     * How long after an arrival a second one, with no other window in between, is Amazon
     * repeating itself. Measured 0.6 to 4 s after the first (issue #11).
     */
    static final long REPEAT_ARRIVAL_MS = 5_000L;
    /**
     * How long the focus inference stays quiet after a sign of the visit. Amazon home put
     * its focus on the Home tab by itself 0.2 to 0.8 s after arriving (TV test of
     * 2026-11-17), up to 2.4 s on slow devices.
     */
    static final long FOCUS_QUIET_MS = 3_000L;
    /**
     * How long after the HDMI picture came up an Amazon home arrival is still Amazon's
     * hand-back. Taken from DesignMike's patch in issue #13, tested on a TCL TV with
     * Fire OS 14. A Home press in that time only reaches Amazon home.
     */
    static final long PASSTHROUGH_TAIL_MS = 3_000L;

    // KeyEvent codes, repeated here so this class needs no Android classes.
    static final int KEYCODE_BACK = 4;
    static final int KEYCODE_DPAD_CENTER = 23;
    static final int KEYCODE_ENTER = 66;
    static final int KEYCODE_NUMPAD_ENTER = 160;
    static final int KEYCODE_TV_INPUT = 178;
    /** KEYCODE_TV_INPUT_HDMI_1 to KEYCODE_TV_INPUT_VGA_1, all inputs in one range. */
    static final int KEYCODE_TV_INPUT_HDMI_1 = 243;
    static final int KEYCODE_TV_INPUT_VGA_1 = 251;

    /** The Settings main page on Fire OS 8, and the entry that opens it. */
    static final String MAIN_SETTINGS_CLASS = "com.amazon.tv.launcher.ui.MainSettingsActivity";
    static final String SETTINGS_CLASS = "com.amazon.tv.launcher.ui.SettingsActivity";

    /** Not 0: the clock of a test can start there. */
    private static final long NEVER = Long.MIN_VALUE / 2;

    private boolean active;
    /** Package the visit began in, or null when it began in Amazon's UI. */
    private String origin;
    private String reason;
    /** Last sign of the visit, for the focus inference. */
    private long signalAt = NEVER;
    private long lastArrivalAt = NEVER;
    private boolean windowSinceArrival = true;
    /** Until when an arrival is Amazon's hand-back after the HDMI picture. */
    private long tailUntil = NEVER;

    boolean isActive() {
        return active;
    }

    String origin() {
        return origin;
    }

    String reason() {
        return reason;
    }

    /** Starts a visit, replacing any running one. */
    void begin(String origin, String reason, long now) {
        active = true;
        this.origin = origin;
        this.reason = reason;
        signalAt = now;
        lastArrivalAt = NEVER;
        windowSinceArrival = true;
    }

    /** Starts a visit at an Amazon home arrival, so a repeat of that arrival is known. */
    void beginAtArrival(String origin, String reason, long now) {
        begin(origin, reason, now);
        lastArrivalAt = now;
        windowSinceArrival = false;
    }

    /** Ends the visit. Returns whether one was running. */
    boolean end() {
        boolean was = active;
        active = false;
        origin = null;
        reason = null;
        lastArrivalAt = NEVER;
        windowSinceArrival = true;
        return was;
    }

    /** OK or Enter: the keys that open something. */
    static boolean isOpenKey(int code) {
        return code == KEYCODE_DPAD_CENTER || code == KEYCODE_ENTER || code == KEYCODE_NUMPAD_ENTER;
    }

    /**
     * The Input key and the keys for one input. Only seen while Home on Fire reads keys in
     * the app in front.
     */
    static boolean isInputKey(int code) {
        return code == KEYCODE_TV_INPUT
                || (code >= KEYCODE_TV_INPUT_HDMI_1 && code <= KEYCODE_TV_INPUT_VGA_1);
    }

    /** The keys a deliberate move through Amazon's UI leaves behind. */
    static boolean isMoveKey(int code) {
        return isOpenKey(code) || code == KEYCODE_BACK || isInputKey(code);
    }

    /** {@code com.amazon.tv.inputpreference.service/.player.PassthroughPlayerActivity}. */
    static boolean isPassthroughClass(String cls) {
        return cls != null && cls.endsWith("PassthroughPlayerActivity");
    }

    /** The Settings main page on Fire OS 8, or its entry point. */
    static boolean isSettingsMainClass(String cls) {
        return MAIN_SETTINGS_CLASS.equals(cls) || SETTINGS_CLASS.equals(cls);
    }

    /**
     * Whether Amazon's UI coming up now starts a visit: no visit runs, and the last key,
     * less than {@link #KEY_MS} ago, was OK in the target or the Input key in any app. A
     * Home press leaves no key behind.
     */
    boolean startsVisit(String prevPkg, boolean prevIsShell, String target,
                        int lastKey, long lastKeyAt, long now) {
        if (active || prevPkg == null || prevIsShell) return false;
        if (now - lastKeyAt >= KEY_MS) return false;
        return (isOpenKey(lastKey) && prevPkg.equals(target)) || isInputKey(lastKey);
    }

    /**
     * A window other than Amazon home came to the front.
     *
     * @param prevPkg the window in front before this one
     */
    Change onWindow(Kind kind, String prevPkg, boolean prevIsShell, String target,
                    int lastKey, long lastKeyAt, long now) {
        windowSinceArrival = true;
        if (kind == Kind.PASSTHROUGH) {
            tailUntil = now + PASSTHROUGH_TAIL_MS;
        }
        if (kind != Kind.SHELL) {
            return end() ? Change.ENDED : Change.NONE;
        }
        // Settings can come up before Amazon home reports its own window (SanG7GH, #12).
        if (startsVisit(prevPkg, prevIsShell, target, lastKey, lastKeyAt, now)) {
            begin(prevPkg, "Amazon UI opened from " + prevPkg
                    + (isInputKey(lastKey) ? " by the Input key" : " after OK"), now);
            return Change.STARTED;
        }
        return Change.NONE;
    }

    /**
     * Amazon home came to the front.
     *
     * @param prevPkg  the window in front before it
     * @param prevCls  that window's class
     * @param mayStart false when this arrival can be a late event of Home on Fire's own last
     *                 launch, which must not start a visit
     */
    Decision onAmazonHome(String prevPkg, String prevCls, boolean prevIsShell, String target,
                          int lastKey, long lastKeyAt, boolean mayStart, long now) {
        boolean keyRecent = now - lastKeyAt < KEY_MS;
        Decision d;
        if (now < tailUntil) {
            d = Decision.TAIL;
        } else if (active) {
            if (keyRecent && lastKey == KEYCODE_BACK && target != null
                    && target.equals(origin) && isSettingsMainClass(prevCls)) {
                // Only the main page: on Fire OS 7, Back from a Settings sub-page lands on
                // the Settings tab inside Amazon home and has to stay there.
                d = Decision.BACK_TO_ORIGIN;
            } else if (keyRecent && isMoveKey(lastKey)) {
                d = Decision.STAY;
            } else if (!windowSinceArrival && now - lastArrivalAt < REPEAT_ARRIVAL_MS) {
                d = Decision.STAY;
            } else {
                d = Decision.NONE;
            }
        } else if (mayStart && startsVisit(prevPkg, prevIsShell, target, lastKey, lastKeyAt, now)) {
            begin(prevPkg, "Amazon home opened from " + prevPkg
                    + (isInputKey(lastKey) ? " by the Input key" : " after OK"), now);
            d = Decision.START;
        } else {
            d = Decision.NONE;
        }
        lastArrivalAt = now;
        windowSinceArrival = false;
        if (d != Decision.NONE && d != Decision.BACK_TO_ORIGIN) signalAt = now;
        return d;
    }

    /**
     * A key went down while Amazon's UI was in front. OK or the Input key starts a visit if
     * none runs, for an Amazon home reached some other way than through Home on Fire.
     * Returns whether a visit started.
     */
    boolean onShellKey(int code, long now) {
        if (!isMoveKey(code)) return false;
        signalAt = now;
        if (active || code == KEYCODE_BACK) return false;
        begin(null, isInputKey(code) ? "Input key in Amazon's UI" : "OK in Amazon's UI", now);
        return true;
    }

    /** Whether a focus jump to the Home tab must not count as a Home press right now. */
    boolean suppressFocusInference(long now) {
        return active && now - signalAt < FOCUS_QUIET_MS;
    }
}

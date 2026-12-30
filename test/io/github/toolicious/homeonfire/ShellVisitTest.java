// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.ShellVisit.Decision;
import io.github.toolicious.homeonfire.ShellVisit.Kind;

/**
 * Plays the window and key sequences from issues #11 to #13 through {@link ShellVisit}
 * with a made-up clock. build.ps1 runs it after javac and stops on a failure.
 */
public final class ShellVisitTest {

    private static final String TARGET = "com.leanbitlab.ltvL";
    private static final String TARGET_CLS = "com.leanbitlab.ltvL.MainActivity";
    private static final String LAUNCHER = "com.amazon.tv.launcher";
    private static final String HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final String MENU = "com.amazon.tv.launcher.navigation.NavigationActivity";
    private static final String SETTINGS_PKG = "com.amazon.tv.settings.v2";
    private static final String SETTINGS_SUBPAGE = "com.amazon.tv.settings.v2.tv.device.DeviceActivity";
    private static final String NETFLIX = "com.netflix.ninja";
    private static final String NETFLIX_CLS = "com.netflix.ninja.MainActivity";
    private static final String INPUTS = "com.amazon.tv.inputpreference.service";
    private static final String START_INPUT =
            "com.amazon.tv.inputpreference.service.StartAmazonInputActivity";
    private static final String HDMI_PICTURE =
            "com.amazon.tv.inputpreference.service.player.PassthroughPlayerActivity";

    private static final int OK = ShellVisit.KEYCODE_DPAD_CENTER;
    private static final int BACK = ShellVisit.KEYCODE_BACK;
    private static final int DPAD_DOWN = 20;
    private static final int INPUT = ShellVisit.KEYCODE_TV_INPUT;
    private static final int HDMI_1 = ShellVisit.KEYCODE_TV_INPUT_HDMI_1;

    private static int checks;
    private static int failures;

    /**
     * One device: the visit plus the foreground and key tracking HijackService feeds it.
     * The tracker moves only when the window differs from the one in front, as in
     * onAccessibilityEvent.
     */
    private static final class Tv {
        final ShellVisit visit = new ShellVisit();
        int lastKey = -1;
        long lastKeyAt = Long.MIN_VALUE / 2;
        String prevPkg, prevCls, curPkg, curCls;

        Tv(String pkg, String cls) {
            curPkg = pkg;
            curCls = cls;
        }

        static boolean isShell(String pkg, String cls) {
            return pkg != null && pkg.startsWith("com.amazon.tv.")
                    && !ShellVisit.isPassthroughClass(cls);
        }

        boolean shellInFront() {
            return isShell(curPkg, curCls);
        }

        void key(int code, long t) {
            lastKey = code;
            lastKeyAt = t;
            if (shellInFront()) visit.onShellKey(code, t);
        }

        void window(String pkg, String cls, long t) {
            if (pkg.equals(curPkg) && cls.equals(curCls)) return;
            prevPkg = curPkg;
            prevCls = curCls;
            curPkg = pkg;
            curCls = cls;
            Kind kind = ShellVisit.isPassthroughClass(cls) ? Kind.PASSTHROUGH
                    : isShell(pkg, cls) ? Kind.SHELL : Kind.CONTENT;
            visit.onWindow(kind, prevPkg, isShell(prevPkg, prevCls), TARGET, lastKey, lastKeyAt, t);
        }

        Decision home(long t) {
            return home(t, true);
        }

        Decision home(long t, boolean mayStart) {
            if (!(LAUNCHER.equals(curPkg) && HOME.equals(curCls))) {
                prevPkg = curPkg;
                prevCls = curCls;
                curPkg = LAUNCHER;
                curCls = HOME;
            }
            return visit.onAmazonHome(prevPkg, prevCls, isShell(prevPkg, prevCls), TARGET,
                    lastKey, lastKeyAt, mayStart, t);
        }

        /** What HijackService does when the arrival falls in the double-press guard. */
        Decision escape(long t) {
            Decision d = home(t);
            visit.beginAtArrival(null, "double-press escape", t);
            return d;
        }

        /** What a successful launch of the target does to the visit. */
        void launchTarget(long t) {
            visit.end();
            window(TARGET, TARGET_CLS, t);
        }
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static void is(String name, Decision expected, Decision actual) {
        check(name + " (expected " + expected + ", got " + actual + ")", expected == actual);
    }

    public static void main(String[] args) {
        settingsFromTarget();
        settingsRepeatedArrivalOnSlowDevice();
        settingsWindowBeforeAmazonHome();
        settingsFromTargetFireOs7();
        backFromSettingsMainPage();
        backFromSettingsSubPageFireOs7();
        homeFromSettings();
        settingsFromAmazonMenu();
        escapeThenNothing();
        escapeRepeatedArrival();
        escapeThenHomeLater();
        okInTargetThenHome();
        homeFromTarget();
        lateEventAfterOwnLaunch();
        appEndsVisit();
        backFromSettingsAfterEscape();
        okInAmazonUiStartsVisit();
        inputKeyFromApp();
        inputKeyWithoutAmazonHome();
        inputPickedOnAmazonHome();
        homeWhileHdmiRuns();
        hdmiKeyFromApp();
        inputKeyInAmazonUiStartsVisit();

        System.out.println("ShellVisitTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    /** #12, Fire OS 8: OK in the target, Amazon home, then MainSettingsActivity. */
    private static void settingsFromTarget() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        is("settings: Amazon home after OK", Decision.START, tv.home(10_050));
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 10_250);
        check("settings: visit runs", tv.visit.isActive());
        check("settings: origin is the target", TARGET.equals(tv.visit.origin()));
        check("settings: focus inference quiet", tv.visit.suppressFocusInference(10_400));
    }

    /** SanG7GH: MainSettingsActivity up to 2.5 s late, Amazon home repeating meanwhile. */
    private static void settingsRepeatedArrivalOnSlowDevice() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        is("slow settings: first arrival", Decision.START, tv.home(10_100));
        is("slow settings: repeat 2.3 s after OK", Decision.STAY, tv.home(12_300));
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 12_500);
        check("slow settings: visit runs", tv.visit.isActive());
    }

    /** SanG7GH: MainSettingsActivity reported before Amazon home. */
    private static void settingsWindowBeforeAmazonHome() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 10_100);
        check("settings first: visit started by the window", tv.visit.isActive());
        is("settings first: Amazon home after it", Decision.STAY, tv.home(10_300));
        check("settings first: origin is the target", TARGET.equals(tv.visit.origin()));
    }

    /** toasteddpotato, Fire OS 7: the Settings tab is Amazon home itself. */
    private static void settingsFromTargetFireOs7() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        is("fos7 settings: Amazon home after OK", Decision.START, tv.home(10_700));
        is("fos7 settings: repeat", Decision.STAY, tv.home(11_500));
    }

    /** Arbaj, case 2: Back from the Settings main page goes to the target. */
    private static void backFromSettingsMainPage() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        tv.home(10_050);
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 10_250);
        tv.key(DPAD_DOWN, 15_000);
        tv.key(BACK, 20_000);
        is("back from settings", Decision.BACK_TO_ORIGIN, tv.home(20_100));
    }

    /** Fire OS 7: Back from a sub-page lands on the Settings tab and stays there. */
    private static void backFromSettingsSubPageFireOs7() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        tv.home(10_100);
        tv.key(OK, 14_000);
        tv.window(SETTINGS_PKG, SETTINGS_SUBPAGE, 14_300);
        tv.key(BACK, 20_000);
        is("back from sub-page", Decision.STAY, tv.home(20_100));
    }

    /** Home from Settings: no key before the arrival, so it redirects. */
    private static void homeFromSettings() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        tv.home(10_050);
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 10_250);
        tv.key(DPAD_DOWN, 15_000);
        is("home from settings", Decision.NONE, tv.home(30_000));
        // Also right after Settings came up, since that window came in between.
        Tv quick = new Tv(TARGET, TARGET_CLS);
        quick.key(OK, 10_000);
        quick.home(10_050);
        quick.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 10_250);
        is("home from settings within 5 s", Decision.NONE, quick.home(13_000));
    }

    /** Arbaj, case 3: Settings from the menu of Amazon home, after an escape. */
    private static void settingsFromAmazonMenu() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        tv.key(DPAD_DOWN, 15_000);
        tv.window(LAUNCHER, MENU, 16_000);
        tv.key(OK, 20_000);
        is("menu settings: Amazon home after OK", Decision.STAY, tv.home(20_300));
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 21_000);
        check("menu settings: focus quiet", tv.visit.suppressFocusInference(21_200));
        check("menu settings: visit runs", tv.visit.isActive());
    }

    /** TV test 2026-11-17: focus jumps to the Home tab 0.3 s after an escape. */
    private static void escapeThenNothing() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        is("escape: arrival itself", Decision.NONE, tv.escape(5_000));
        check("escape: focus jump after 0.4 s ignored", tv.visit.suppressFocusInference(5_400));
    }

    /** A late repeat of the escape's arrival (#11 timing) must not redirect. */
    private static void escapeRepeatedArrival() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        is("escape: repeat after 0.6 s", Decision.STAY, tv.home(5_600));
        is("escape: repeat after 4 s", Decision.STAY, tv.home(9_500));
    }

    /** Home on Amazon home 4 s after an escape: the focus inference redirects again. */
    private static void escapeThenHomeLater() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        check("escape: focus jump after 4 s counts", !tv.visit.suppressFocusInference(9_000));
    }

    /** OK in the target, Home right after, then Home again 4 s later. */
    private static void okInTargetThenHome() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        is("ok then home: lands on Amazon home", Decision.START, tv.home(10_500));
        check("ok then home: second Home after 4 s counts",
                !tv.visit.suppressFocusInference(14_500));
    }

    /** A plain Home press in the target. */
    private static void homeFromTarget() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(DPAD_DOWN, 10_000);
        is("home from target", Decision.NONE, tv.home(10_500));
        check("home from target: no visit", !tv.visit.isActive());
        Tv late = new Tv(TARGET, TARGET_CLS);
        late.key(OK, 10_000);
        is("home 2 s after OK", Decision.NONE, late.home(12_100));
    }

    /** #11: a late event of our own launch, with the target in front, starts nothing. */
    private static void lateEventAfterOwnLaunch() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.key(OK, 10_000);
        is("late event after launch", Decision.NONE, tv.home(10_300, false));
        check("late event: no visit", !tv.visit.isActive());
    }

    /** An app's window ends the visit, and Home from that app redirects. */
    private static void appEndsVisit() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        tv.key(OK, 8_000);
        tv.window(NETFLIX, NETFLIX_CLS, 8_500);
        check("app ends visit", !tv.visit.isActive());
        is("home from that app", Decision.NONE, tv.home(12_000));
        Tv launched = new Tv(TARGET, TARGET_CLS);
        launched.escape(5_000);
        launched.launchTarget(7_000);
        check("our launch ends visit", !launched.visit.isActive());
        is("home from the target after it", Decision.NONE, launched.home(9_000));
    }

    /** Back from Settings of a visit that began on Amazon home stays on Amazon home. */
    private static void backFromSettingsAfterEscape() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        tv.key(OK, 8_000);
        tv.window(LAUNCHER, ShellVisit.MAIN_SETTINGS_CLASS, 8_300);
        tv.key(BACK, 12_000);
        is("back from settings after escape", Decision.STAY, tv.home(12_100));
    }

    /** OK in Amazon's UI without a visit (Amazon home reached another way) starts one. */
    private static void okInAmazonUiStartsVisit() {
        Tv tv = new Tv(LAUNCHER, HOME);
        tv.key(OK, 5_000);
        check("ok in Amazon UI: visit runs", tv.visit.isActive());
        check("ok in Amazon UI: no origin", tv.visit.origin() == null);
        tv.key(BACK, 6_000);
        check("back in Amazon UI: starts nothing more", tv.visit.isActive());
    }

    /** #13 case A: the Input key in an app opens the input list on Amazon home. */
    private static void inputKeyFromApp() {
        Tv tv = new Tv(NETFLIX, NETFLIX_CLS);
        tv.key(INPUT, 10_000);
        is("input key: Amazon home", Decision.START, tv.home(10_300));
        check("input key: origin is the app", NETFLIX.equals(tv.visit.origin()));
        tv.key(DPAD_DOWN, 12_000);
        tv.key(OK, 15_000);
        is("input key: hand-back after picking HDMI", Decision.STAY, tv.home(15_300));
        tv.window(INPUTS, HDMI_PICTURE, 15_500);
        check("input key: HDMI picture ends the visit", !tv.visit.isActive());
        is("input key: Amazon home after the picture", Decision.TAIL, tv.home(15_700));
    }

    /** TCL with Fire OS 8.1.8.6: the input list is an overlay, Amazon home never comes. */
    private static void inputKeyWithoutAmazonHome() {
        Tv tv = new Tv(NETFLIX, NETFLIX_CLS);
        tv.key(INPUT, 10_000);
        is("input overlay: Home 3 s later", Decision.NONE, tv.home(13_000));
    }

    /** #13 case B: an input picked on Amazon home after an escape. */
    private static void inputPickedOnAmazonHome() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.escape(5_000);
        tv.key(OK, 10_000);
        tv.window(INPUTS, START_INPUT, 10_100);
        check("input on Amazon home: switch screen keeps the visit", tv.visit.isActive());
        is("input on Amazon home: hand-back", Decision.STAY, tv.home(10_200));
        tv.window(INPUTS, HDMI_PICTURE, 10_400);
        is("input on Amazon home: late hand-back", Decision.TAIL, tv.home(10_600));
        check("input on Amazon home: visit over", !tv.visit.isActive());
    }

    /** Home while the HDMI picture runs, also right after OK for the HDMI device. */
    private static void homeWhileHdmiRuns() {
        Tv tv = new Tv(TARGET, TARGET_CLS);
        tv.window(INPUTS, HDMI_PICTURE, 10_000);
        is("hdmi: Home within the tail", Decision.TAIL, tv.home(12_000));
        Tv later = new Tv(TARGET, TARGET_CLS);
        later.window(INPUTS, HDMI_PICTURE, 10_000);
        later.key(OK, 20_000);
        is("hdmi: Home after OK on the picture", Decision.NONE, later.home(20_500));
    }

    /** An HDMI key in an app goes straight to the picture. */
    private static void hdmiKeyFromApp() {
        Tv tv = new Tv(NETFLIX, NETFLIX_CLS);
        tv.key(HDMI_1, 10_000);
        tv.window(INPUTS, HDMI_PICTURE, 10_200);
        is("hdmi key: Amazon home behind the picture", Decision.TAIL, tv.home(10_400));
    }

    /** The Input key on Amazon home without a visit starts one. */
    private static void inputKeyInAmazonUiStartsVisit() {
        Tv tv = new Tv(LAUNCHER, HOME);
        tv.key(INPUT, 5_000);
        check("input key in Amazon UI: visit runs", tv.visit.isActive());
        is("input key in Amazon UI: list opens", Decision.STAY, tv.home(5_300));
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.HomePress.Arrival;
import io.github.toolicious.homeonfire.HomePress.Kind;
import io.github.toolicious.homeonfire.HomePress.Outcome;
import io.github.toolicious.homeonfire.HomePress.Quiet;

/**
 * Plays Home presses from the TV tests of 2026-12-30 through {@link HomePress} with a
 * made-up clock. build.ps1 runs it after javac and stops on a failure.
 */
public final class HomePressTest {

    private static final String TARGET = "com.leanbitlab.ltvL";
    private static final int OK = ShellVisit.KEYCODE_DPAD_CENTER;

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    /**
     * One device as HijackService drives it: a press decides at once, a LAUNCH goes out
     * {@link HomePress#LAUNCH_DELAY_MS} later unless a newer press dropped it.
     */
    private static final class Tv {
        final HomePress hp = new HomePress();
        boolean escapeOn = true;
        boolean hijackOn = true;
        boolean hasTarget = true;
        boolean held;
        /** Fire OS 7 without the alarm start. */
        boolean fireOs7;
        /** Fire OS 7 with it: launches go out through an alarm. */
        boolean alarmStart;
        boolean amazonHomeInFront;
        boolean launchHeld;
        long launchDueAt = Long.MIN_VALUE;
        int launches;
        Kind kind;

        /** Runs a press launch that is due by {@code t}. */
        void at(long t) {
            if (launchDueAt != Long.MIN_VALUE && launchDueAt <= t) {
                // A launch the system holds gets no check.
                if (!fireOs7) {
                    if (alarmStart) hp.onAlarmLaunched();
                    else hp.onLaunched(launchDueAt);
                }
                launches++;
                launchDueAt = Long.MIN_VALUE;
            }
        }

        Outcome press(long t) {
            at(t);
            kind = hp.onMessage("homekey", escapeOn, t);
            launchDueAt = Long.MIN_VALUE;
            Outcome o = hp.decide(kind, hijackOn, hasTarget, held, fireOs7, amazonHomeInFront,
                    launchHeld, t);
            if (o == Outcome.LAUNCH) launchDueAt = t + HomePress.LAUNCH_DELAY_MS;
            return o;
        }

        Arrival amazonHome(long t) {
            at(t);
            Arrival a = hp.onAmazonHome(t);
            if (a == Arrival.PRESS_LAUNCH) launches++;
            return a;
        }

        boolean recheck(long t) {
            at(t);
            return hp.takeRecheck(t);
        }

        /** A press long ago, so the device counts as announcing. */
        Tv announcing() {
            press(0);
            at(HomePress.LAUNCH_DELAY_MS);
            return this;
        }
    }

    public static void main(String[] args) {
        singlePressWithLateWindows();
        doublePresses();
        threePressesInARow();
        repeatedMessage();
        escapeOff();
        homeOnAmazonHomeAndAppsScreen();
        okInTargetThenHome();
        okInTargetThenSettings();
        appsButtonThenHome();
        appsButtonRightAfterHome();
        ownMessageAfterEscape();
        launcherClosedWithoutMessage();
        lateWindowOverAnApp();
        launcherKeepsClosing();
        launcherKeepsClosingBeforeAMessage();
        learnModeAndReplaceHomeOff();
        neverAMessage();
        fireOs7();
        fireOs7WithAlarmStart();
        recheckGivesWay();
        System.out.println("HomePressTest: " + (checks - failures) + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }

    /** #11: one press, Amazon home windows after 0.5 s and again a second later. */
    private static void singlePressWithLateWindows() {
        Tv tv = new Tv();
        check("single: launch", tv.press(10_000) == Outcome.LAUNCH && tv.kind == Kind.SINGLE);
        check("single: announces", tv.hp.announces());
        check("single: first window belongs to the press", tv.amazonHome(10_600) == Arrival.PRESS);
        check("single: one launch", tv.launches == 1);
        check("single: check 1 s after the launch", tv.hp.recheckAt() == 11_100);
        check("single: not before", !tv.recheck(11_000));
        check("single: check looks", tv.recheck(11_100));
        // The late window of #11, after the check already looked: it starts nothing, and
        // the check looks once more 300 ms later.
        check("single: late window belongs to the press", tv.amazonHome(11_700) == Arrival.PRESS);
        check("single: check armed again", tv.hp.recheckAt() == 12_000);
        check("single: check looks again", tv.recheck(12_000));
        tv.hp.onRelaunched();
        check("single: after a relaunch no more checks",
                tv.amazonHome(13_000) == Arrival.PRESS && !tv.hp.recheckArmed());
        check("single: still one launch from the press", tv.launches == 1);
        check("single: 5 s later a window is on its own",
                tv.amazonHome(15_001) == Arrival.NO_MESSAGE);
    }

    /** Gaps from the TV tests: 181, 437 and 450 ms got lost before, so did 183 to 990. */
    private static void doublePresses() {
        for (long gap : new long[]{181, 437, 450, 183, 650, 990, 1000}) {
            Tv tv = new Tv();
            tv.press(20_000);
            Outcome o = tv.press(20_000 + gap);
            check("double " + gap + " ms: escape", o == Outcome.ESCAPE && tv.kind == Kind.DOUBLE);
            check("double " + gap + " ms: its window starts nothing",
                    tv.amazonHome(20_000 + gap + 400) == Arrival.PRESS && !tv.hp.recheckArmed());
            check("double " + gap + " ms: no check", !tv.recheck(20_000 + gap + 2_000));
        }
        // 90 ms: past the repeat filter, before the first launch went out.
        Tv fast = new Tv();
        fast.press(20_000);
        check("double 90 ms: escape", fast.press(20_090) == Outcome.ESCAPE);
        fast.at(20_200);
        check("double 90 ms: the first launch was dropped", fast.launches == 0);

        Tv two = new Tv();
        two.press(30_000);
        check("1186 ms: two single presses", two.press(31_186) == Outcome.LAUNCH
                && two.kind == Kind.SINGLE);
        Tv slow = new Tv();
        slow.press(30_000);
        check("1001 ms: two single presses", slow.press(31_001) == Outcome.LAUNCH);
    }

    /** The press after a double press is a single one again. */
    private static void threePressesInARow() {
        Tv tv = new Tv();
        check("three: first", tv.press(40_000) == Outcome.LAUNCH);
        check("three: second escapes", tv.press(40_400) == Outcome.ESCAPE);
        check("three: third launches", tv.press(40_800) == Outcome.LAUNCH
                && tv.kind == Kind.SINGLE);
        check("three: fourth escapes again", tv.press(41_200) == Outcome.ESCAPE);
    }

    /** A device that sends twice for one press. */
    private static void repeatedMessage() {
        Tv tv = new Tv();
        tv.press(50_000);
        check("repeat: 40 ms later", tv.hp.onMessage("homekey", true, 50_040) == Kind.REPEAT);
        check("repeat: a real second press still escapes", tv.press(50_500) == Outcome.ESCAPE);
    }

    private static void escapeOff() {
        Tv tv = new Tv();
        tv.escapeOn = false;
        tv.press(60_000);
        check("escape off: 183 ms launches again", tv.press(60_183) == Outcome.LAUNCH);
        check("escape off: 437 ms launches again", tv.press(60_620) == Outcome.LAUNCH);
    }

    /** Point 4: Home while Amazon home or its Apps screen is already in front. */
    private static void homeOnAmazonHomeAndAppsScreen() {
        Tv tv = new Tv().announcing();
        tv.amazonHomeInFront = true;
        check("on Amazon home: launch", tv.press(70_000) == Outcome.LAUNCH);
        // Apps screen: the window from the Apps button comes without a message.
        tv.hp.onOtherApp();
        check("Apps screen: window without a message",
                tv.amazonHome(72_000) == Arrival.NO_MESSAGE);
        check("Apps screen: Home launches", tv.press(73_000) == Outcome.LAUNCH);
    }

    /** OK in the target, Home 0.5 s later: a press, whatever the 2 s rule after OK said. */
    private static void okInTargetThenHome() {
        Tv tv = new Tv().announcing();
        ShellVisit visit = new ShellVisit();
        tv.hp.onKey();
        check("OK then Home: launch", tv.press(80_500) == Outcome.LAUNCH);
        check("OK then Home: the window belongs to the press",
                tv.amazonHome(81_000) == Arrival.PRESS);
        check("OK then Home: ShellVisit alone would have started a visit",
                visit.startsVisit(TARGET, false, TARGET, OK, 80_000, 81_000));
    }

    /** OK in the target opens Settings through Amazon home, with no message. */
    private static void okInTargetThenSettings() {
        Tv tv = new Tv().announcing();
        ShellVisit visit = new ShellVisit();
        tv.hp.onKey();
        check("Settings: window without a message",
                tv.amazonHome(90_700) == Arrival.NO_MESSAGE);
        check("Settings: visit starts", visit.onAmazonHome(TARGET, TARGET + ".MainActivity",
                false, TARGET, OK, 90_000, true, 90_700) == ShellVisit.Decision.START);
    }

    /** Apps button, mapped or not, then Home a second later. */
    private static void appsButtonThenHome() {
        Tv tv = new Tv().announcing();
        tv.hp.onOtherApp(); // the Apps grid, or the app mapped to it
        check("Apps: hand-over without a message", tv.amazonHome(100_300) == Arrival.NO_MESSAGE);
        check("Apps then Home: launch", tv.press(101_000) == Outcome.LAUNCH);
        check("Apps then Home: window belongs to it", tv.amazonHome(101_500) == Arrival.PRESS);
    }

    /** Home, then the Apps button within 5 s: its window is the button's, not the press's. */
    private static void appsButtonRightAfterHome() {
        Tv tv = new Tv();
        tv.press(110_000);
        tv.hp.onAppsGrid(111_800);
        check("Home then Apps: Apps window is on its own",
                tv.amazonHome(112_300) == Arrival.NO_MESSAGE);
        check("Home then Apps: no check that would leave the Apps screen", !tv.recheck(113_000));

        // The grid's window can lag the button by more than a second. Pressed before Home,
        // it does not take the press back.
        Tv late = new Tv();
        late.press(115_000);
        late.hp.onAppsGrid(115_200);
        check("Apps, Home, late Apps window: Amazon home belongs to Home",
                late.amazonHome(115_600) == Arrival.PRESS);
        check("Apps, Home, late Apps window: check looks", late.recheck(116_100));
    }

    /** Our GLOBAL_ACTION_HOME sends a message too, 0.84 and 1.24 s after the call. */
    private static void ownMessageAfterEscape() {
        Tv tv = new Tv().announcing();
        tv.press(120_000);
        tv.hp.onOwnHomeAction(121_000);
        check("own: the escape ends the press", tv.amazonHome(121_300) == Arrival.NO_MESSAGE);
        check("own: 0.84 s later", tv.hp.onMessage("homekey", true, 121_840) == Kind.OWN);
        check("own: real press 2 s after the escape launches",
                tv.press(123_000) == Outcome.LAUNCH && tv.kind == Kind.SINGLE);

        Tv late = new Tv().announcing();
        late.hp.onOwnHomeAction(130_000);
        check("own: 1.24 s later", late.hp.onMessage("homekey", true, 131_240) == Kind.OWN);

        Tv expired = new Tv().announcing();
        expired.hp.onOwnHomeAction(140_000);
        check("own: after 5 s it is a real press",
                expired.press(145_001) == Outcome.LAUNCH);
        // Known limit: a device that sends nothing for GLOBAL_ACTION_HOME loses the first
        // real press in the 5 s after the escape.
        Tv silent = new Tv().announcing();
        silent.hp.onOwnHomeAction(150_000);
        check("own: limit, first press within 5 s counts as ours",
                silent.hp.onMessage("homekey", true, 153_000) == Kind.OWN);
    }

    /** 14:08:21: the launcher closed for its update, Amazon home 0.4 s after our launch. */
    private static void launcherClosedWithoutMessage() {
        check("closed: target not in front, look again",
                HomePress.noMessageArrival(400, false, false, false) == Quiet.VERIFY);
        check("closed: target still named, look again",
                HomePress.noMessageArrival(400, false, false, true) == Quiet.VERIFY);
        check("closed: Back since our launch, as before",
                HomePress.noMessageArrival(400, true, true, false) == Quiet.CONTINUE);
        check("closed: after a second, as before",
                HomePress.noMessageArrival(1_200, false, false, false) == Quiet.CONTINUE);
    }

    /** The late window of a Home press, with the user in an app already. */
    private static void lateWindowOverAnApp() {
        for (long since : new long[] {400, 1_800, 4_900}) {
            check("late window: app opened with OK stays, " + since + " ms",
                    HomePress.noMessageArrival(since, false, true, true) == Quiet.LATE_EVENT);
            check("late window: Back and the app still named, look again, " + since + " ms",
                    HomePress.noMessageArrival(since, true, true, true) == Quiet.VERIFY);
            check("late window: Back and Amazon home in front, launch, " + since + " ms",
                    HomePress.noMessageArrival(since, true, true, false) == Quiet.CONTINUE);
        }
    }

    /** A launcher that crashes right after each start. */
    private static void launcherKeepsClosing() {
        Tv tv = new Tv().announcing();
        check("crash: one restart", tv.hp.takeRestart(TARGET, 1_500, false, 140_000));
        check("crash: not a second one", !tv.hp.takeRestart(TARGET, 1_500, false, 141_500));
        check("crash: nor a bit later", !tv.hp.takeRestart(TARGET, 1_500, false, 160_000));
        check("crash: again after 30 s", tv.hp.takeRestart(TARGET, 1_500, false, 170_000));
        tv.hp.onKey();
        check("crash: again after a key", tv.hp.takeRestart(TARGET, 1_500, false, 171_000));
        check("crash: a new press launches", tv.press(172_000) == Outcome.LAUNCH);
        check("crash: again after a press", tv.hp.takeRestart(TARGET, 1_500, false, 173_500));

        Tv button = new Tv().announcing();
        check("crash: app of a mapped button, one restart",
                button.hp.takeRestart("org.xbmc.kodi", 1_500, false, 180_000));
        check("crash: then the launcher", button.hp.takeRestart(TARGET, 1_500, false, 182_000));
        check("crash: the launcher once as well", !button.hp.takeRestart(TARGET, 1_500, false, 183_500));
    }

    /** The same before the first message, where Amazon home can also mean a Home press. */
    private static void launcherKeepsClosingBeforeAMessage() {
        // Started for a boot at 10.0 s, it closes 1.5 s after each start.
        HomePress boot = new HomePress();
        boot.endLegacyRow();
        check("no message, crash: 1st restart", boot.takeRestart(TARGET, 1_500, false, 11_500));
        check("no message, crash: 2nd restart", boot.takeRestart(TARGET, 1_500, false, 13_000));
        check("no message, crash: 3rd restart", boot.takeRestart(TARGET, 1_500, false, 14_500));
        check("no message, crash: not a 4th", !boot.takeRestart(TARGET, 1_500, false, 16_000));
        check("no message, crash: nor 9.9 s after the start",
                !boot.takeRestart(TARGET, 9_900, false, 24_400));
        // BOOT_COMPLETED starts it 30 s later without the service, and it closes again.
        check("no message, crash: nor after BOOT_COMPLETED",
                !boot.takeRestart(TARGET, 1_500, false, 47_000));
        check("no message, crash: another app may start",
                boot.takeRestart("org.xbmc.kodi", 1_500, false, 48_000));

        HomePress later = exhausted();
        check("no message: 10 s after the start it is a press",
                later.takeRestart(TARGET, 10_000, false, 26_000));
        // HijackService starts it, and that start begins a new row.
        later.endLegacyRow();
        check("no message: three more after that", later.takeRestart(TARGET, 3_000, false, 29_000)
                && later.takeRestart(TARGET, 3_000, false, 32_000)
                && later.takeRestart(TARGET, 3_000, false, 35_000));

        HomePress key = exhausted();
        key.onKey();
        check("no message: again after a key", key.takeRestart(TARGET, 3_000, false, 19_000));

        HomePress app = exhausted();
        app.endLegacyRow();
        check("no message: again after another app", app.takeRestart(TARGET, 3_000, false, 19_000));

        // Home three times, 3 s apart, no other key: the launcher comes each time.
        HomePress presses = new HomePress();
        check("no message: 1st press", presses.takeRestart(TARGET, 3_600_000, false, 100_000));
        check("no message: 2nd press", presses.takeRestart(TARGET, 3_000, false, 103_000));
        check("no message: 3rd press", presses.takeRestart(TARGET, 3_000, false, 106_000));

        // Fire OS 7 holds the start for 5 s. A repeated window of the press starts it once
        // more, and that must not use up the presses after it.
        HomePress held = new HomePress();
        boolean ok = true;
        for (long t = 200_000; t < 224_000; t += 8_000) {
            ok &= held.takeRestart(TARGET, t == 200_000 ? 3_600_000 : 7_000, false, t);
            ok &= held.takeRestart(TARGET, 1_500, true, t + 1_500);
        }
        check("no message, held start: three presses 8 s apart", ok);
        HomePress blank = new HomePress();
        int starts = 0;
        for (int i = 0; i < 10; i++) {
            if (blank.takeRestart(TARGET, 1_500, true, 300_000 + i * 1_500)) starts++;
        }
        check("no message, held start: closes without a window", starts == 4);

        // The first message ends all that: one restart, whatever came before.
        Tv tv = new Tv();
        check("message: launches", tv.press(400_000) == Outcome.LAUNCH);
        check("message: one restart", tv.hp.takeRestart(TARGET, 1_500, false, 401_600));
        tv.hp.endLegacyRow();
        check("message: not a second one", !tv.hp.takeRestart(TARGET, 1_500, false, 403_100));
        check("message: nor 10 s after the start",
                !tv.hp.takeRestart(TARGET, 10_000, false, 411_600));
        check("message: nor for a held start", !tv.hp.takeRestart(TARGET, 1_500, true, 413_100));
    }

    /** Without a message: three restarts used up, the last start at 14.5 s. */
    private static HomePress exhausted() {
        HomePress hp = new HomePress();
        for (long t = 11_500; t <= 14_500; t += 1_500) hp.takeRestart(TARGET, 1_500, false, t);
        check("no message: used up", !hp.takeRestart(TARGET, 1_500, false, 16_000));
        return hp;
    }

    private static void learnModeAndReplaceHomeOff() {
        Tv learn = new Tv().announcing();
        int learnBefore = learn.launches;
        learn.held = true;
        check("learn: left alone", learn.press(160_000) == Outcome.LEFT_ALONE);
        check("learn: its window is decided as before",
                learn.amazonHome(160_500) == Arrival.NO_MESSAGE);
        check("learn: nothing launched", learn.launches == learnBefore);

        Tv off = new Tv().announcing();
        int before = off.launches;
        off.hijackOn = false;
        check("off: nothing starts", off.press(170_000) == Outcome.OFF);
        off.at(170_500);
        check("off: no launch", off.launches == before);
        check("off: window decided as before", off.amazonHome(170_600) == Arrival.NO_MESSAGE);

        Tv none = new Tv().announcing();
        none.hasTarget = false;
        check("no target: nothing starts", none.press(180_000) == Outcome.OFF);
    }

    /** No message ever: every window is decided exactly as before. */
    private static void neverAMessage() {
        Tv tv = new Tv();
        check("never: Amazon home as before", tv.amazonHome(1_000) == Arrival.LEGACY);
        check("never: screensaver message", tv.hp.onMessage("dream", true, 2_000) == Kind.OTHER);
        check("never: still as before", tv.amazonHome(3_000) == Arrival.LEGACY);
        check("never: not announcing", !tv.hp.announces());
        check("never: no check", !tv.recheck(5_000));
    }

    private static void fireOs7() {
        Tv quiet = new Tv();
        quiet.fireOs7 = true;
        check("FOS7 without messages: as before", quiet.amazonHome(1_000) == Arrival.LEGACY);

        Tv tv = new Tv();
        tv.fireOs7 = true;
        check("FOS7: waits for Amazon home", tv.press(200_000) == Outcome.AWAIT_WINDOW);
        check("FOS7: launches on its window", tv.amazonHome(200_500) == Arrival.PRESS_LAUNCH);
        check("FOS7: once", tv.amazonHome(201_000) == Arrival.PRESS && tv.launches == 1);
        check("FOS7: no check after the launch", !tv.hp.recheckArmed());

        Tv front = new Tv();
        front.fireOs7 = true;
        front.amazonHomeInFront = true;
        check("FOS7: Amazon home in front, launch", front.press(210_000) == Outcome.LAUNCH);
        front.at(210_050);
        check("FOS7: not before Amazon home has started", front.launches == 0);
        check("FOS7: a window after that starts nothing",
                front.amazonHome(210_400) == Arrival.PRESS && front.launches == 1);

        Tv held = new Tv();
        held.fireOs7 = true;
        held.press(220_000);
        held.amazonHome(220_500);
        held.launchHeld = true;
        check("FOS7: double press while the launch is held",
                held.press(220_700) == Outcome.HELD_BY_SYSTEM);
        check("FOS7: its window starts nothing", held.amazonHome(221_000) == Arrival.PRESS);

        Tv escape = new Tv();
        escape.fireOs7 = true;
        escape.press(230_000);
        check("FOS7: double press otherwise escapes", escape.press(230_600) == Outcome.ESCAPE);
    }

    /** Decides like Fire OS 8, but leaves a launcher that is still loading alone. */
    private static void fireOs7WithAlarmStart() {
        Tv tv = new Tv();
        tv.alarmStart = true;
        // Amazon home in front only matters for the slow start.
        tv.amazonHomeInFront = true;
        check("alarm: launch", tv.press(300_000) == Outcome.LAUNCH);
        check("alarm: not before 100 ms", tv.launches == 0);
        tv.at(300_100);
        check("alarm: launched", tv.launches == 1);
        check("alarm: no check after a second", !tv.hp.recheckArmed());

        // A launcher that loads for 2.5 s. Amazon home windows come up meanwhile, the
        // second one late, as on a slow stick.
        check("alarm: window of the press", tv.amazonHome(300_600) == Arrival.PRESS);
        check("alarm: loading, no check", !tv.hp.recheckArmed());
        check("alarm: late window of the press", tv.amazonHome(301_700) == Arrival.PRESS);
        check("alarm: still loading, no check", !tv.recheck(302_000) && !tv.recheck(302_500));
        tv.hp.onTargetShown();
        check("alarm: one launch", tv.launches == 1);

        // Amazon home over the finished launcher: one check, one more launch.
        check("alarm: covered", tv.amazonHome(303_000) == Arrival.PRESS);
        check("alarm: check soon", tv.hp.recheckAt() == 303_000 + HomePress.LATE_RECHECK_MS);
        check("alarm: check looks", tv.recheck(303_300));
        tv.hp.onRelaunched();
        tv.amazonHome(303_600);
        check("alarm: never a third launch", !tv.hp.recheckArmed() && !tv.recheck(304_000));

        for (long gap : new long[] {150, 400, 900, 1_000}) {
            Tv dbl = new Tv();
            dbl.alarmStart = true;
            dbl.press(310_000);
            check("alarm: double press, " + gap + " ms", dbl.press(310_000 + gap) == Outcome.ESCAPE);
            check("alarm: its window starts nothing", dbl.amazonHome(310_600 + gap) == Arrival.PRESS
                    && !dbl.hp.recheckArmed());
        }
        Tv slow = new Tv();
        slow.alarmStart = true;
        slow.press(320_000);
        check("alarm: 1.2 s apart are two presses", slow.press(321_200) == Outcome.LAUNCH);

        // The alarm did not fire and the direct start is held: the slow rules apply.
        Tv failed = new Tv();
        failed.alarmStart = true;
        failed.press(330_000);
        failed.at(330_100);
        failed.hp.onRelaunched();
        failed.hp.onTargetShown();
        failed.amazonHome(331_500);
        check("alarm failed: no further launch", !failed.hp.recheckArmed());
        failed.fireOs7 = true;
        failed.launchHeld = true;
        failed.amazonHomeInFront = true;
        check("alarm failed: next press", failed.press(332_000) == Outcome.LAUNCH);
        check("alarm failed: double press", failed.press(332_500) == Outcome.HELD_BY_SYSTEM);
    }

    /** A key or another app after our launch: the check does not look. */
    private static void recheckGivesWay() {
        Tv key = new Tv();
        key.press(240_000);
        key.at(240_100);
        key.hp.onKey();
        check("check: key since the launch", !key.recheck(241_100));

        Tv app = new Tv();
        app.press(250_000);
        app.at(250_100);
        app.hp.onOtherApp();
        check("check: another app since the launch", !app.recheck(251_100));

        Tv own = new Tv();
        own.press(260_000);
        own.at(260_100);
        own.hp.onOwnHomeAction(260_600);
        check("check: escape since the launch", !own.recheck(261_100));
    }
}

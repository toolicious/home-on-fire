// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Accessibility service that redirects the Fire TV's Home button to
 * the user's chosen target launcher.
 *
 * Why an accessibility service: Fire OS 8 intercepts KEYCODE_HOME
 * inside FireTVKeyPolicyManager (Android's PhoneWindowManager) before
 * any user-space app sees it, and the amazon.intent.action.HOME_PRESSED
 * and CLOSE_SYSTEM_DIALOGS broadcasts are signature-gated. What does
 * reach us is the message every window gets on a Home press
 * ({@link HomeKeyWindow}, decided in {@link HomePress}), and the Amazon
 * launcher's home activity becoming foreground. From either we launch
 * the target on top, so Amazon's home only flashes briefly.
 *
 * Hijack triggers (each described in its handler's javadoc):
 *  - {@link #onSystemDialogsClosed}: Fire OS announced a Home press →
 *    launch target right away. Fire OS 7 holds back a launch after Home,
 *    so there it goes through an alarm ({@link AlarmStarter}), or without
 *    that when Amazon home comes up. Once a device has announced a press,
 *    Amazon home without a message no longer counts as a double press,
 *    and the focus inference below is off. "Use the old Home method" on
 *    the log screen turns all of this off.
 *  - {@link #handleAmazonHomeArrival}: a fresh HomeActivity_vNext
 *    foreground transition → launch target. Suppressed for Amazon-
 *    area sub-page returns, the long-press bypass window, and
 *    detected double-presses.
 *  - {@link #handleQuickSettingsLongPress}: the Quick-Settings panel
 *    appearing is Fire OS's only observable signal for a long-press
 *    of Home. From target → escape to Amazon home; from Amazon → open
 *    target; from third-party apps → do nothing (they may use that
 *    gesture for their own menus).
 *  - {@link #tryBackOrCenterHijack}: Back/OK on the Amazon-home
 *    Home tab → launch target. Reaches us because Fire OS does NOT
 *    intercept Back/OK at firmware level.
 *  - {@link #maybeInferHomePress}: focus jumps to the Home tab on
 *    the Amazon launcher → fire hijack (catches the case where the
 *    user pressed Home from elsewhere on Amazon home; the Home key
 *    itself is invisible to us but its side-effect on focus is not).
 *
 * Escape paths (so the user CAN reach the real Amazon home):
 *  - Long-press Home in the target opens Amazon home with a
 *    bypass window ({@link #LONGPRESS_REDIRECT_BYPASS_MS}) during
 *    which the auto-hijack is suspended.
 *  - Double-press Home: a second Amazon-home arrival soon after the
 *    redirect, with no Back (or no key at all, past the first second)
 *    in between, is left alone, see {@link DoublePress}. The key check
 *    keeps back-induced exits firing the hijack normally.
 *  - {@link #requestBypass}: MainActivity can call this before
 *    firing an intent that might briefly transit through the
 *    Amazon launcher.
 *
 * Activity-class filter: only HomeActivity_vNext is hijacked. Other
 * launcher-package activities (settings sub-screens, etc.) pass
 * through so D-pad navigation inside Amazon's UI keeps working.
 */
// AccessibilityNodeInfo.recycle() was deprecated in API 33 in favour
// of an auto-managed lifecycle. We still target API levels where the
// explicit recycle is the documented contract and the auto-managed
// path is unavailable, so the calls stay. The warnings are
// suppressed class-wide.
@SuppressWarnings("deprecation")
public class HijackService extends AccessibilityService {

    static final String TAG = "HomeOnFire";

    /** Package whose foreground appearance we want to intercept. */
    private static final String AMAZON_LAUNCHER = "com.amazon.tv.launcher";

    /**
     * The specific Activity in the launcher package that represents the
     * actual home screen. Other activities in the package (such as its
     * settings page) should not be hijacked.
     */
    private static final String AMAZON_LAUNCHER_HOME_ACTIVITY =
            "com.amazon.tv.launcher.ui.HomeActivity_vNext";

    /**
     * Amazon Kids home shell, shown inside a child profile. A child profile is its own
     * Android user with separate app storage and secure settings, so Home on Fire only
     * runs there if it was installed AND its accessibility service enabled for that user.
     * Both are deliberate acts, which is why this needs no extra opt-in switch.
     *
     * Kept as a fixed second entry rather than resolving "whatever is currently home":
     * the target launcher declares CATEGORY_HOME as well, so a dynamic lookup could
     * mistake our own target for Amazon's home and redirect it onto itself.
     */
    private static final String KIDS_LAUNCHER = "com.amazon.tahoe";
    private static final String KIDS_LAUNCHER_HOME_ACTIVITY =
            "com.amazon.tahoe.ftv.HomeActivity";

    /** True for either Amazon home surface: the regular launcher or the kids launcher. */
    private static boolean isAmazonHomeWindow(String pkg, String cls) {
        if (pkg == null || cls == null) return false;
        return (AMAZON_LAUNCHER.equals(pkg) && AMAZON_LAUNCHER_HOME_ACTIVITY.equals(cls))
                || (KIDS_LAUNCHER.equals(pkg) && KIDS_LAUNCHER_HOME_ACTIVITY.equals(cls));
    }

    /**
     * Fire OS shows this overlay panel when the user holds the Home
     * button on the remote. Detecting its appearance is the only way
     * we can react to a long-press of Home. The key event itself is
     * intercepted by the system before reaching any service.
     */
    private static final String QUICKSETTINGS_PKG = "com.amazon.tv.quicksettings.ui";

    /**
     * Older equivalent of the Quick-Settings panel: where
     * {@link #QUICKSETTINGS_PKG} does not exist, a long-press of Home opens the settings
     * HUD overlay instead, which is why the long-press gestures never fired there (issue
     * #7, originally reported in #3).
     *
     * Matched on the ACTIVITY, never on the package: {@code com.amazon.tv.settings.v2} also
     * hosts the ordinary Settings screens, and treating those as a long-press would make
     * every trip into Settings jump to the launcher. Verified on Fire OS 6.7.1.1 that the
     * two are distinct: a long-press starts {@code .hud.HudActivity} (action
     * {@code SHOW_HUD}), while entering Settings normally starts {@code .tv.*} activities
     * ({@code .tv.device.DeviceActivity}, {@code .tv.preferences.PreferencesActivity}).
     */
    private static final String AMAZON_SETTINGS_PKG = "com.amazon.tv.settings.v2";
    private static final String HUD_ACTIVITY_SUFFIX = "hud.HudActivity";

    /**
     * Whether this device ships the new Fire TV UI, i.e. has {@link #QUICKSETTINGS_PKG}.
     * Cached because a package cannot appear without an OTA, which restarts us anyway.
     * {@code null} until first queried.
     */
    private Boolean quickSettingsUiPresent;

    /**
     * The long-press panel is one window or the other, never both, and which one it is
     * follows the UI generation rather than the Fire OS major version:
     *
     *  - New UI ({@link #QUICKSETTINGS_PKG} installed, Fire OS 8.1.8.0 and up): Quick
     *    Settings is the long-press panel, and the HUD is what the profile switch shows
     *    after the PIN. Treating the HUD as a long-press there yanks the user out of the
     *    profile switch (reported for the Amazon Kids launcher in issue #7).
     *  - Older UI (no such package, Fire OS 7 and Fire OS 8.1.1.6 and older): the HUD is
     *    the long-press panel. The remote's settings button opens the very same window, so
     *    the two are indistinguishable from here; the user decides via the long-press
     *    escape switch whether that is worth it.
     */
    private boolean hasQuickSettingsUi() {
        if (quickSettingsUiPresent == null) {
            boolean present;
            try {
                getPackageManager().getPackageInfo(QUICKSETTINGS_PKG, 0);
                present = true;
            } catch (Exception e) {
                // NameNotFound on older builds. Note this needs the matching
                // <queries><package> entry in the manifest, or package visibility
                // filtering hides it on API 30+ even when it is installed.
                present = false;
            }
            quickSettingsUiPresent = present;
            Log.i(TAG, "Long-press panel source: " + (present
                    ? QUICKSETTINGS_PKG + " (new Fire TV UI; settings HUD left alone)"
                    : AMAZON_SETTINGS_PKG + " HUD (no " + QUICKSETTINGS_PKG + " on this build)"));
        }
        return quickSettingsUiPresent;
    }

    /** The long-press HUD overlay, on builds where the HUD is what a long-press opens. */
    private boolean isHudPanel(String pkg, String cls) {
        if (hasQuickSettingsUi()) return false;
        return AMAZON_SETTINGS_PKG.equals(pkg) && cls != null && cls.endsWith(HUD_ACTIVITY_SUFFIX);
    }

    /** The long-press panel of whichever UI generation this device runs. */
    private boolean isLongPressPanel(String pkg, String cls) {
        return QUICKSETTINGS_PKG.equals(pkg) || isHudPanel(pkg, cls);
    }

    /**
     * Amazon's Appstore, whose {@code AppsGridLauncherActivity} is what the remote's
     * Apps button opens. We cannot see the Apps key itself (it is system-handled), so a
     * slot mapped to Apps is driven off this window appearing, matched via the
     * {@link Prefs#APPS_WINDOW} sentinel in {@link #windowMatches}.
     */
    private static final String AMAZON_APPS_GRID = "com.amazon.venezia";

    /**
     * Amazon's input switching (issue #13, TCL with Fire OS 14). An input picked on Amazon
     * home runs {@code StartAmazonInputActivity} in the first package, hands back to
     * {@code HomeActivity_vNext}, then shows {@code .player.PassthroughPlayerActivity}, the
     * HDMI picture, in that same package. Apps cannot switch inputs themselves
     * ({@code Permission Denial}), so Home on Fire has to stay out of that flow. Names from
     * DesignMike's patch in #13.
     */
    private static final String INPUT_PREFERENCE_PKG = "com.amazon.tv.inputpreference.service";
    private static final String INPUT_SWITCH_PKG = "com.amazon.android.amazoninputswitch";

    /** Callback the config screen registers to learn an assignable remote key. */
    public interface KeyLearnListener {
        void onKeyLearned(int keyCode);
    }

    /**
     * Non-null while the config screen is waiting for the user to press a
     * button to bind as the launch key. Set/cleared via {@link #startLearning}
     * / {@link #stopLearning}; the service and the Activity share one process.
     */
    private static volatile KeyLearnListener sLearnListener;

    /**
     * Callback the config screen registers to learn a branded-button window.
     * Branded remote buttons (Apps, Live TV, Guide, ...) emit no keycode, so
     * {@link KeyLearnListener} can't reach them; we capture the app window the
     * button opens instead. Beta universal-redirect feature.
     */
    public interface WindowLearnListener {
        void onWindowLearned(String pkg, String activity);
    }

    /** Non-null while the config screen waits for the user to press a branded button. */
    private static volatile WindowLearnListener sWindowLearnListener;

    /**
     * Live service instance, so static callers (the config screen) can ask the service
     * to bring the config activity back to the front after a learned app-button opened
     * its app. The service always outlives the config Activity, and its startActivity is
     * exempt from Android's background-activity-start limits while the a11y service is
     * bound, so this succeeds even when a heavy app (e.g. Prime) destroyed the Activity.
     */
    private static volatile HijackService sInstance;

    /**
     * The app the service last saw in front, or null while the service is not connected
     * or has not seen one yet. Only real content windows count (see the foreground
     * tracking in onAccessibilityEvent), so framework decor shown during boot does not.
     */
    static String trackedFrontPackage() {
        HijackService svc = sInstance;
        return svc != null ? svc.currentForegroundPkg : null;
    }

    /** Whether Fire OS has started this service. {@link HomeService} stands in if not. */
    static boolean isConnected() {
        return sInstance != null;
    }

    /** True for the package of either Amazon home surface. */
    static boolean isAmazonHomePackage(String pkg) {
        return AMAZON_LAUNCHER.equals(pkg) || KIDS_LAUNCHER.equals(pkg);
    }

    /** How long we suppress our own hijack after a long-press redirect. */
    private static final long LONGPRESS_REDIRECT_BYPASS_MS = 5_000L;

    /** Threshold above which we treat a Menu key as a long press. */
    private static final long MENU_LONG_PRESS_THRESHOLD_MS = 500L;

    /** Handler on the main looper, used to schedule Menu long-press fires. */
    private android.os.Handler mainHandler;

    /**
     * Single Prefs instance for the lifetime of the service. The
     * SharedPreferences object inside is itself singleton-cached by
     * the framework, so this just spares us repeatedly wrapping it.
     * Initialized in {@link #onServiceConnected}.
     */
    private Prefs prefs;

    /** The "Fix volume or sound problems" option (issue #14). Set in onServiceConnected. */
    private KeyFilter keyFilter;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        HomeService.sync(this, "accessibility service connected");
        prefs = new Prefs(this);
        // Not gated on verbose logging: a shared logcat dump has to name
        // the build that produced it even when the tester only turned
        // verbose on later (or never).
        AppInfo.logIdentity(this, TAG, "Service connected");
        mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (AlarmStarter.USABLE) alarmStarter = new AlarmStarter(this, mainHandler);
        AlarmStarter.syncSetting(this, prefs, true);
        if (MASK_SUPPORTED) Log.i(TAG, "Home delay: " + homeDelay(this, prefs));
        // A fresh service instance must not inherit a suppression window
        // left in the static bypassUntil by a previous instance. The
        // instance timing fields (lastHijackAt, lastKeyTime, lastKeyCode)
        // reset implicitly; bypassUntil is static (so requestBypass can
        // stay a static entry point) and therefore needs an explicit clear.
        bypassUntil = 0L;
        holdUntil = 0L;
        consumedDownKey = -1;
        cancelMask();
        schedulePrewarm();
        // Seed foreground tracking from whatever is on screen now so a
        // long-press immediately after service start (e.g. right after
        // an install or accessibility toggle) has a valid prev to work
        // with, instead of leaving both trackers as null and falling
        // through every match in the QS long-press handler.
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            try {
                CharSequence pkg = root.getPackageName();
                if (pkg != null) {
                    currentForegroundPkg = pkg.toString();
                }
            } finally {
                root.recycle();
            }
        }
        keyFilter = new KeyFilter(this, prefs, mainHandler);
        keyFilter.onConnected(keyNeedForPackage(currentForegroundPkg));
        registerScreenOnReceiver();
        takeBootStart();
        if (!prefs.isOldHomeMethod()) startHomeKeyWindow();
        // Delayed so whatever is on screen has finished building its tree.
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() { logSectionProbe(); }
        }, SECTION_PROBE_DELAY_MS);
    }

    private void startHomeKeyWindow() {
        homeKeyWindow = new HomeKeyWindow(this, windowManager, mainHandler,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                new HomeKeyWindow.Listener() {
                    @Override
                    public void onSystemDialogsClosed(String reason, long at, long uptimeAt) {
                        HijackService.this.onSystemDialogsClosed(reason, at, uptimeAt);
                    }
                });
        homeKeyWindow.start();
    }

    /**
     * Replace Home or "Use the old Home method" was switched. Takes effect right away.
     */
    static void onHomeOptionsChanged(android.content.Context ctx) {
        HijackService svc = sInstance;
        if (svc != null) {
            svc.applyHomeOptions();
        } else {
            AlarmStarter.syncSetting(ctx, new Prefs(ctx), false);
        }
    }

    private void applyHomeOptions() {
        boolean old = prefs.isOldHomeMethod();
        if (old && homeKeyWindow != null) {
            homeKeyWindow.stop();
            homeKeyWindow = null;
            cancelPressLaunch();
            // Without a message, Amazon home windows and the focus decide again.
            homePress = new HomePress();
            announceLogged = false;
            Log.i(TAG, "Old Home method on, waiting for Amazon home from now on");
        } else if (!old && homeKeyWindow == null) {
            startHomeKeyWindow();
            Log.i(TAG, "Old Home method off");
        }
        if (old || !prefs.isHijackEnabled()) endAlarmLaunch();
        AlarmStarter.syncSetting(this, prefs, true);
    }

    /** Checks left for Amazon home already being in front after a boot, see {@link #checkBootFront}. */
    private int bootChecksLeft;

    private final Runnable bootFrontCheck = new Runnable() {
        @Override public void run() { checkBootFront(); }
    };

    /**
     * Right after a boot the service starts the target, not BOOT_COMPLETED, which comes
     * about 40 s later (2026-12-30). This holds with the Home replacement off too. The
     * first Amazon home window starts it, see {@link #handleAmazonHomeArrival}, and
     * {@link #checkBootFront} covers an Amazon home that came up before we connected.
     */
    private void takeBootStart() {
        String target = prefs.getTargetPackage();
        boolean hasTarget = target != null && !target.isEmpty() && !target.equals(getPackageName());
        int count = bootCount();
        long sinceBoot = SystemClock.elapsedRealtime();
        if (!BootReceiver.BOOT.onServiceConnected(prefs.getLaunchOnBoot(), hasTarget,
                count >= 0 && count == prefs.getBootStartCount(), sinceBoot)) {
            return;
        }
        if (count >= 0) prefs.setBootStartCount(count);
        Log.i(TAG, "Boot (service): connected " + sinceBoot / 1000 + " s after power-on, "
                + "starting " + target + " when Amazon home shows");
        bootChecksLeft = BootStart.CHECKS;
        mainHandler.removeCallbacks(bootFrontCheck);
        mainHandler.postDelayed(bootFrontCheck, BootStart.CHECK_MS);
    }

    /** {@code Settings.Global.BOOT_COUNT}, or -1 where Fire OS does not have it. */
    private int bootCount() {
        if (Build.VERSION.SDK_INT < 24) return -1;
        try {
            return android.provider.Settings.Global.getInt(getContentResolver(),
                    android.provider.Settings.Global.BOOT_COUNT, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * Amazon home can be up before the service connects and send no window after that
     * (2026-12-30 17:00 and 17:02). Looks once a second whether it is in front, as long as
     * the boot start is pending.
     */
    private void checkBootFront() {
        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) return;
        String front = currentForegroundPackage();
        boolean amazonHome = front != null && isAmazonHomePackage(front);
        boolean isTarget = target.equals(front);
        boolean appInFront = front != null && !amazonHome && !isTarget
                && isLeanbackLaunchable(front);
        switch (BootReceiver.BOOT.onFrontCheck(amazonHome, isTarget, appInFront,
                SystemClock.elapsedRealtime())) {
            case LAUNCH:
                launchForBoot(target, "Boot (service): Amazon home was already in front");
                break;
            case TARGET_IN_FRONT:
                Log.i(TAG, "Boot (service): " + target + " already in front");
                break;
            case APP_IN_FRONT:
                Log.i(TAG, "Boot (service): " + front + " is in front, skipping the boot launch");
                break;
            case WAIT:
                if (--bootChecksLeft > 0) {
                    mainHandler.postDelayed(bootFrontCheck, BootStart.CHECK_MS);
                }
                break;
            default:
                break;
        }
    }

    /** Starts the target for the boot. No loading screen: without Home nothing is held back. */
    private void launchForBoot(String target, String reason) {
        if (System.currentTimeMillis() < bypassUntil || System.currentTimeMillis() < holdUntil) {
            BootReceiver.BOOT.cancel();
            return;
        }
        if (launchTarget(target, reason, false, Start.BOOT)) {
            BootReceiver.BOOT.onBootLaunched(SystemClock.elapsedRealtime());
        } else {
            BootReceiver.BOOT.cancel();
        }
    }

    /**
     * Amazon home sent a window after the boot start, with the Home replacement off. If it
     * covered the target, the target starts once more. It sends only one window, and the
     * query can lag behind that, so with the target in front this looks again.
     */
    private void recoverBootStart(final String target, boolean secondLook) {
        String front = currentForegroundPackage();
        if (secondLook) {
            correctFront(front);
            if (!isAmazonHomePackage(front)) return;
        }
        boolean targetInFront = target.equals(front);
        BootStart.Stage boot = BootReceiver.BOOT.takeAmazonHome(targetInFront,
                SystemClock.elapsedRealtime());
        if (boot == BootStart.Stage.RECOVER && prefs.getLaunchOnBoot()
                && System.currentTimeMillis() >= bypassUntil) {
            launchTarget(target, "Boot: Amazon Home covered the boot launch", false, Start.BOOT);
        } else if (targetInFront) {
            mainHandler.postDelayed(new Runnable() {
                @Override public void run() { recoverBootStart(target, true); }
            }, HomePress.VERIFY_MS);
        }
    }

    /** Home presses as Fire OS announces them, see {@link HomePress}. */
    private HomePress homePress = new HomePress();
    /** The window that hears about them. Null with the old Home method. */
    private HomeKeyWindow homeKeyWindow;
    /** The launch waiting {@link HomePress#LAUNCH_DELAY_MS} after a press. */
    private Runnable pendingPressLaunch;
    /** {@link #lastHijackAt} of the launch for the current press. */
    private long pressLaunchAt = 0L;
    /** See {@link #scheduleVerify}. */
    private Runnable pendingVerify;
    /** Whether "Fire OS announces Home presses" was logged since the service started. */
    private boolean announceLogged;

    /**
     * Wall-clock deadline of a hold that a Home press does not override either, set by
     * {@link #requestBypass} and by the learn capture. {@link #bypassUntil} on its own, as
     * our escape to Amazon home sets it, gives way to a real press.
     */
    private static volatile long holdUntil = 0L;

    /** How long after a Home press the wake-from-standby check leaves the launch to it. */
    private static final long WAKE_PRESS_MS = 2_000L;

    /** Log screen: whether Fire OS announced a Home press since the service started. */
    static boolean homePressAnnounced() {
        HijackService svc = sInstance;
        return svc != null && svc.homePress.announces();
    }

    /**
     * True while the config screen waits for a button. Its question about that button does
     * not count: it stays open after the user has left the screen with Home.
     */
    private static boolean isLearning() {
        return sLearnListener != null || sWindowLearnListener != null;
    }

    /**
     * A message from {@link HomeKeyWindow}, on the main thread. {@code at} and
     * {@code uptimeAt} say when it reached the window, which can be well before now.
     */
    private void onSystemDialogsClosed(String reason, long at, long uptimeAt) {
        if (prefs == null || mainHandler == null || homeKeyWindow == null) return;
        boolean verbose = prefs.isVerboseLogging();
        long gap = homePress.sinceLastPress(at);
        HomePress.Kind kind = homePress.onMessage(reason, prefs.isEscapeDoublePress(), at);
        if (kind == HomePress.Kind.OTHER) {
            if (verbose) Log.i(TAG, "System dialogs closed, reason=" + reason);
            return;
        }
        homeMessageAt = at;
        if (kind == HomePress.Kind.OWN) {
            if (verbose) Log.i(TAG, "Home message from our own GLOBAL_ACTION_HOME, ignored");
            return;
        }
        if (kind == HomePress.Kind.REPEAT) {
            if (verbose) Log.i(TAG, "Home message repeated after " + gap + "ms, ignored");
            return;
        }
        if (!announceLogged) {
            announceLogged = true;
            Log.i(TAG, "Fire OS announces Home presses");
        }
        // A real press. The guesses about Amazon home give way to it: a button launch in
        // its grace window, the Apps hand-over, the boot recovery.
        BootReceiver.onUserAction();
        pendingButtonApp = null;
        if (pendingReassert != null) mainHandler.removeCallbacks(pendingReassert);
        pendingReassert = null;
        lastAppsGridAt = 0L;
        // After Home the target or Amazon home is in front, and both need the keys.
        keyFilter.onWindow(KeyFilterGate.Need.ON, "Home press");
        cancelPressLaunch();

        final String target = prefs.getTargetPackage();
        boolean hasTarget = target != null && !target.isEmpty()
                && !target.equals(getPackageName());
        boolean held = at < holdUntil || isLearning();
        // The launch follows 100 ms later. By then the alarm service has read the setting.
        AlarmStarter.syncSetting(this, prefs, true);
        boolean slowStart = isSlowStart();
        // A start that is still on its way belongs to an earlier press. This one decides anew.
        if (!slowStart) endAlarmLaunch();
        // With Amazon home already in front, no window follows. Its last one may lie behind a
        // window of our loading screen or a panel, and after a standby it may not send any.
        boolean amazonHome = slowStart && (isAmazonHomeTracked()
                || isAmazonHomePackage(currentForegroundPackage()));
        HomePress.Outcome outcome = homePress.decide(kind, prefs.isHijackEnabled(), hasTarget,
                held, slowStart, amazonHome, launchPending(target), at);
        String second = kind == HomePress.Kind.DOUBLE ? " " + gap + "ms after the last" : "";
        switch (outcome) {
            case LAUNCH:
                pendingPressLaunch = new Runnable() {
                    @Override public void run() {
                        pendingPressLaunch = null;
                        launchForPress(target);
                    }
                };
                mainHandler.postAtTime(pendingPressLaunch, uptimeAt + HomePress.LAUNCH_DELAY_MS);
                break;
            case AWAIT_WINDOW:
                if (verbose) Log.i(TAG, "Home press: launching when Amazon home comes up");
                break;
            case HELD_BY_SYSTEM:
                // Nothing comes up any more that the loading screen could wait for.
                cancelMask();
                // fall through
            case ESCAPE:
                // Any key ends the press, and Amazon home can report its window after that.
                bypassUntil = System.currentTimeMillis() + LONGPRESS_REDIRECT_BYPASS_MS;
                visit.begin(null, "double-press escape", System.currentTimeMillis());
                Log.i(TAG, "Home press" + second + ": staying on Amazon home (double-press escape)");
                break;
            case OFF:
                Log.i(TAG, "Home press: Replace Home is off or no target is set");
                break;
            case LEFT_ALONE:
                Log.i(TAG, "Home press: a button is being learned or the redirect is on hold");
                break;
            default:
                break;
        }
    }

    /** Starts the target for a press Fire OS announced. */
    private void launchForPress(String target) {
        if (target == null || !prefs.isHijackEnabled()) return;
        if (!launchTarget(target, "Home press")) return;
        homeRedirectAt = lastHijackAt;
        if (alarmLaunch.isOnItsWay(lastHijackAt)) {
            pressLaunchAt = lastHijackAt;
            homePress.onAlarmLaunched();
        } else if (!MASK_SUPPORTED) {
            pressLaunchAt = lastHijackAt;
            homePress.onLaunched(lastHijackAt);
            scheduleRecheck();
        }
        // Otherwise Fire OS 7 holds the launch for seconds, and a check after one second
        // would only stack another launch behind it.
    }

    private final Runnable pressRecheck = new Runnable() {
        @Override public void run() { recheckAfterPress(); }
    };

    /** Posts the check after a press launch for when {@link HomePress} wants it. */
    private void scheduleRecheck() {
        if (mainHandler == null) return;
        mainHandler.removeCallbacks(pressRecheck);
        if (!homePress.recheckArmed()) return;
        long delay = homePress.recheckAt() - System.currentTimeMillis();
        mainHandler.postDelayed(pressRecheck, Math.max(0L, delay));
    }

    /**
     * About a second after our launch for a press: if Amazon home ended up in front after
     * all, start the target once more. Asks for the active window only when the window
     * events leave it open, because a node query holds up the remote while we filter keys.
     * After a key it only corrects the tracked window.
     */
    private void recheckAfterPress() {
        long now = System.currentTimeMillis();
        boolean mayStart = homePress.takeRecheck(now);
        if (homePress.recheckArmed()) {
            // Moved by a late window.
            scheduleRecheck();
            return;
        }
        if (lastHijackAt != pressLaunchAt || now < bypassUntil || now < holdUntil
                || !prefs.isHijackEnabled()) {
            return;
        }
        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) return;
        if (target.equals(currentForegroundPkg) && !onAmazonHomeActivity) return;
        if (!mayStart && !isAmazonHomeTracked()) return;
        String front = currentForegroundPackage();
        correctFront(front);
        if (!mayStart || !isAmazonHomePackage(front)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Home press check: " + front + " in front, nothing to do");
            }
            return;
        }
        homePress.onRelaunched();
        if (launchTarget(target, "Amazon home still in front " + (now - pressLaunchAt)
                + "ms after our launch for the Home press", true, Start.AGAIN)) {
            homeRedirectAt = lastHijackAt;
        }
    }

    /** Drops a press launch that has not gone out yet, and the checks after a launch. */
    private void cancelPressLaunch() {
        if (mainHandler == null) return;
        if (pendingPressLaunch != null) mainHandler.removeCallbacks(pendingPressLaunch);
        pendingPressLaunch = null;
        mainHandler.removeCallbacks(pressRecheck);
        if (pendingVerify != null) mainHandler.removeCallbacks(pendingVerify);
        pendingVerify = null;
    }

    /**
     * Amazon home sent a window without a Home message soon after our launch. An app that is
     * in front, or still coming up, stays there. But Amazon home can also have covered it (the
     * launcher closed for its update, 2026-12-30 14:08:21), or it came up after Back and the
     * query lags behind. Looks again after {@link HomePress#VERIFY_MS} and starts {@code app}
     * if Amazon home is in front then.
     */
    private void scheduleVerify(final String app, String front, long sinceLaunch) {
        if (mainHandler == null) return;
        final long launchAt = lastHijackAt;
        final long keyAt = lastKeyTime;
        if (pendingVerify != null) mainHandler.removeCallbacks(pendingVerify);
        pendingVerify = new Runnable() {
            @Override public void run() {
                pendingVerify = null;
                long now = System.currentTimeMillis();
                if (app == null || lastHijackAt != launchAt || lastKeyTime != keyAt
                        || now < bypassUntil || now < holdUntil || !prefs.isHijackEnabled()) {
                    return;
                }
                String front = currentForegroundPackage();
                correctFront(front);
                if (!isAmazonHomePackage(front) || !mayRestart(app, now)) return;
                launchTarget(app, "Amazon home came up without a Home press soon after"
                        + " our launch and stayed", true, Start.AGAIN);
            }
        };
        mainHandler.postDelayed(pendingVerify, HomePress.VERIFY_MS);
        if (prefs.isVerboseLogging()) {
            Log.i(TAG, "Amazon home without a Home message " + sinceLaunch
                    + "ms after our launch, " + front + " in front, looking again in "
                    + HomePress.VERIFY_MS + "ms");
        }
    }

    /** {@link HomePress#takeRestart}, unless a key since our last launch explains Amazon home. */
    private boolean mayRestart(String app, long now) {
        // BOOT_COMPLETED starts the target without this service.
        long sinceLaunch = Math.min(now - lastHijackAt,
                BootReceiver.BOOT.sinceBootLaunch(SystemClock.elapsedRealtime()));
        if (lastKeyTime > lastHijackAt || keyFilter.keysUnseenSince(lastHijackAt)
                || homePress.takeRestart(app, sinceLaunch, launchPending(app), now)) {
            return true;
        }
        Log.i(TAG, "Amazon home came back after restarting " + app + ", staying there");
        return false;
    }

    /** Starts apps past the wait Fire OS 7 adds after Home. Null on Fire OS 8. */
    private AlarmStarter alarmStarter;
    /** The last start that went through it, and its app. */
    private final AlarmLaunch alarmLaunch = new AlarmLaunch();
    private String alarmLaunchPkg;
    /** When Fire OS last announced Home, for our own GLOBAL_ACTION_HOME as well. */
    private long homeMessageAt = 0L;
    /** When Amazon home last showed a window. */
    private long amazonHomeAt = 0L;

    private final Runnable alarmFireCheck = new Runnable() {
        @Override public void run() {
            if (alarmLaunch.onFireCheck(alarmStarter.wentOut())) {
                startDirectly("The alarm did not fire within " + AlarmLaunch.FIRE_MS + "ms");
            } else if (alarmLaunch.isOnItsWay(System.currentTimeMillis())) {
                noticeAlarmLaunch(currentForegroundPackage());
            }
        }
    };

    private final Runnable alarmLastCheck = new Runnable() {
        @Override public void run() { checkAlarmLaunch(); }
    };

    /** Fire OS 7: whether a launch right after Home can go through an alarm. */
    private boolean isAlarmStartReady() {
        return alarmStarter != null && prefs.isHijackEnabled() && !prefs.isOldHomeMethod()
                && AlarmStarter.firesAtOnce(this);
    }

    /**
     * Fire OS 7 holds a launch after Home for up to 5 s: the alarm start is not available,
     * or it just failed and the direct start in its place is still waiting.
     */
    private boolean isSlowStart() {
        return MASK_SUPPORTED && (!isAlarmStartReady()
                || alarmLaunch.isHeld(System.currentTimeMillis()));
    }

    /** Log screen: how long a launch after Home takes on Fire OS 7. */
    static String homeDelay(android.content.Context ctx, Prefs prefs) {
        if (prefs.isOldHomeMethod()) return "up to 5 s (old Home method)";
        if (!prefs.isHijackEnabled() || !AlarmStarter.firesAtOnce(ctx)) {
            return AccessibilityHelper.hasWriteSecureSettings(ctx)
                    ? "up to 5 s" : "up to 5 s (no grant)";
        }
        HijackService svc = sInstance;
        switch (svc != null ? svc.alarmLaunch.result() : AlarmLaunch.Result.NONE) {
            case WORKED:
                return "skipped by alarm start";
            case NOT_FIRED:
                return "up to 5 s (alarm did not fire)";
            case COVERED:
                return "up to 5 s (Amazon home stayed in front)";
            default:
                return "alarm start ready, not used yet";
        }
    }

    private void watchAlarmLaunch(String pkg, boolean mayRestart) {
        alarmLaunchPkg = pkg;
        alarmLaunch.begin(mayRestart, System.currentTimeMillis());
        mainHandler.postDelayed(alarmFireCheck, AlarmLaunch.FIRE_MS);
        mainHandler.postDelayed(alarmLastCheck, AlarmLaunch.LAST_CHECK_MS);
    }

    /** Takes back an alarm that did not fire yet, and stops watching the last start. */
    private void endAlarmLaunch() {
        if (alarmStarter == null) return;
        alarmStarter.drop();
        alarmLaunch.end();
        if (mainHandler != null) {
            mainHandler.removeCallbacks(alarmFireCheck);
            mainHandler.removeCallbacks(alarmLastCheck);
        }
    }

    /** The alarm did not bring the app up, so the same start goes out from here. */
    private void startDirectly(String why) {
        String pkg = alarmLaunchPkg;
        alarmStarter.drop();
        homePress.onRelaunched();
        try {
            if (!TargetIntents.start(this, pkg, pkg.equals(prefs.getTargetPackage()), true)) {
                Log.w(TAG, why + ". " + pkg + " is not installed or not launchable");
                return;
            }
            Log.i(TAG, why + ". Started " + pkg + " directly");
            if (AlarmLaunch.mayBeHeld(true, false, sinceHome(Start.AGAIN))) armMask(pkg);
        } catch (Exception e) {
            Log.e(TAG, why + ". Failed to start " + pkg + " directly", e);
        }
    }

    /** A while after an alarm start whose app showed no window, see {@link AlarmLaunch}. */
    private void checkAlarmLaunch() {
        long now = System.currentTimeMillis();
        if (!alarmLaunch.isOnItsWay(now)) return;
        String front = currentForegroundPackage();
        if (noticeAlarmLaunch(front)) return;
        // The user went to Amazon home on purpose, or a button is being learned.
        if (now < bypassUntil || now < holdUntil) alarmLaunch.onKey();
        boolean amazonHome = front != null ? isAmazonHomePackage(front) : onAmazonHomeActivity;
        if (alarmLaunch.onLastCheck(amazonHome)) {
            startDirectly("Amazon home still in front " + AlarmLaunch.LAST_CHECK_MS
                    + "ms after the alarm start");
        }
    }

    /**
     * Home pressed in the target: the alarm start can be so fast that the target never loses
     * the focus, and then no window event says that it is in front.
     */
    private boolean noticeAlarmLaunch(String front) {
        if (!alarmLaunchPkg.equals(front)) return false;
        correctFront(front);
        alarmLaunch.onWindow();
        if (front.equals(prefs.getTargetPackage())) homePress.onTargetShown();
        timedPkg = null;
        if (prefs.isVerboseLogging()) Log.i(TAG, front + " is in front without a window event");
        return true;
    }

    /**
     * ms since Fire OS 7 last had a reason to hold launches back. On a device without Home
     * messages every Amazon home window can come from a Home press. After a boot it does not.
     */
    private long sinceHome(Start how) {
        long home = how == Start.BOOT ? homeMessageAt : Math.max(homeMessageAt, amazonHomeAt);
        return System.currentTimeMillis() - home;
    }

    /** Fire OS 7: the launch whose duration goes to the log once its app shows. */
    private String timedPkg;
    private long timedLaunchAt;
    private boolean timedEmptyWindow;
    /** A window later than this belongs to something else. */
    private static final long TIMED_MS = 30_000L;

    /**
     * Logs how long the app took. Many apps first show an empty container for up to 1.5 s,
     * so that one and the app's own window get a line each.
     */
    private void logLaunchTime(CharSequence cls) {
        long now = System.currentTimeMillis();
        if (now - timedLaunchAt > TIMED_MS) {
            timedPkg = null;
            return;
        }
        boolean own = isRealContentClass(cls);
        if (!own && timedEmptyWindow) return;
        // Only if Home caused this launch, not a mapped button right after it.
        boolean afterPress = homeRedirectAt == timedLaunchAt && homeMessageAt != 0L
                && timedLaunchAt - homeMessageAt < AlarmLaunch.LOCK_MS;
        Log.i(TAG, timedPkg + (own ? " came up " : " shows an empty window ")
                + (afterPress ? (now - homeMessageAt) + "ms after the Home press, " : "")
                + (now - timedLaunchAt) + "ms after the launch, cls=" + cls);
        if (own) timedPkg = null;
        else timedEmptyWindow = true;
    }

    /** For the arrival log: how long ago the last Home message came. */
    private String homekeyAgo(long now) {
        long since = homePress.sinceLastPress(now);
        return since < 0 ? "none" : since + "ms ago";
    }

    /** Set while a screen-on receiver is registered; cleared on unbind. */
    private android.content.BroadcastReceiver screenOnReceiver;

    /**
     * On wake from standby, Fire OS often surfaces Amazon's home
     * activity instead of restoring whatever the user had foreground
     * before. The WSE-based auto-hijack does not always fire here
     * (state may be preserved silently, or the prev tracker has gone
     * stale during standby), so we hook ACTION_SCREEN_ON explicitly
     * and re-launch the target if Amazon home is what shows up.
     *
     * ACTION_SCREEN_ON can only be registered dynamically (manifest
     * registration is silently ignored on Android 7+).
     */
    private void registerScreenOnReceiver() {
        if (screenOnReceiver != null) return;
        screenOnReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context context,
                                  android.content.Intent intent) {
                handleWakeFromStandby();
            }
        };
        registerReceiver(screenOnReceiver,
                new android.content.IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    /**
     * Brings the target back to foreground if the device woke into
     * Amazon home. Gated by the launch-on-boot preference (same
     * conceptual surface: device coming alive). Delays the check
     * briefly so Fire OS's wake animation has time to settle and the
     * post-wake activity is actually visible to {@link #isCurrentlyOnAmazonLauncher}.
     */
    private void handleWakeFromStandby() {
        if (!prefs.isHijackEnabled()) return;
        if (!prefs.getLaunchOnBoot()) return;
        final String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) return;
        if (mainHandler == null) {
            mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                // Honor an active long-press / external bypass window so a
                // deliberate escape to Amazon home isn't undone if the
                // screen cycles off and on within that window. launchTarget
                // arms lastHijackAt itself, so a racing WSE / focus event
                // is debounced.
                if (System.currentTimeMillis() < bypassUntil) return;
                // A Home press right before starts the target by itself.
                if (homePress.pressWithin(System.currentTimeMillis(), WAKE_PRESS_MS)) return;
                // An Amazon home window since then already started it. While no Home message
                // came, a second start would only use up one of HomePress.LEGACY_RESTARTS.
                // That window was no Home press, so a press after it is not a double press.
                if (!homePress.announces()
                        && System.currentTimeMillis() - lastHijackAt < WAKE_LAUNCH_DELAY_MS) {
                    homeRedirectAt = 0L;
                    return;
                }
                if (isCurrentlyOnAmazonLauncher()) {
                    launchTarget(target, "Wake from standby, Amazon home foreground");
                }
            }
        }, WAKE_LAUNCH_DELAY_MS);
    }

    /** Delay between SCREEN_ON and our wake-foreground check. */
    private static final long WAKE_LAUNCH_DELAY_MS = 500L;

    /**
     * Pending Menu-long-press fire, or {@code null} if no Menu key is
     * currently held. Scheduled on ACTION_DOWN of the Menu key, ran
     * after {@link #MENU_LONG_PRESS_THRESHOLD_MS} unless canceled by
     * an earlier ACTION_UP. Firing during the press (rather than on
     * release) makes the shortcut feel immediate.
     */
    private Runnable pendingMenuLongPress = null;

    /**
     * Set when the Menu long-press shortcut has actually committed
     * (openSelf fired). While true, {@link #onKeyEvent} swallows the
     * remaining events of that same Menu press (repeat DOWNs and the
     * trailing UP) so the launcher underneath does not also act on the
     * Menu key. Reset when the press ends or a new one starts.
     */
    private boolean menuLongPressFired = false;

    /**
     * How long after one of our launches a window or focus event may not launch again
     * (mapped buttons, the focus inference). The double-press escape has its own rules
     * in {@link DoublePress}, which starts from the same second.
     */
    private static final long HIJACK_DEBOUNCE_MS = DoublePress.GUARD_MS;

    /**
     * How long after a launch of ours an Amazon home event is first checked against the
     * window in front before it may redirect again. Covers the late repeat event that can
     * arrive after {@link DoublePress#DUPLICATE_MS} has already run out, see
     * {@link #handleAmazonHomeArrival}. Measured: 0.6 s after a Home redirect, 4.0 s after
     * the relaunch of an app bound to the Apps button.
     */
    private static final long LATE_HOME_EVENT_WINDOW_MS = 5_000L;

    /**
     * How long after a window-triggered redirect an arrival on the branded surface still
     * counts as that launch chain (Prime opens further activities right after) instead of
     * the user coming back out of the app we opened.
     */
    private static final long LAUNCH_CHAIN_MS = 3_000L;

    /**
     * How long a Back press still explains a return to the branded surface. Pressing the
     * button again from inside the app it opened looks identical from here, so the Back
     * is what tells the two apart: these buttons send no key code of their own.
     */
    private static final long BACK_OUT_WINDOW_MS = 3_000L;

    /**
     * Wall-clock deadline (System.currentTimeMillis()) until which the
     * hijack is suspended. Set by {@link #requestBypass} only. The
     * double-press path does NOT set a lingering bypass; the next Home
     * press re-engages the hijack normally.
     */
    private static volatile long bypassUntil = 0L;

    /** Wall-clock time of the most recent hijack we performed. */
    private long lastHijackAt = 0L;

    /**
     * {@link #lastHijackAt} of the last launch that answered a Home press (the redirect
     * from Amazon home or the focus inference). Only after those does the longer
     * double-press window of {@link DoublePress#ESCAPE_MS} apply.
     */
    private long homeRedirectAt = 0L;

    /**
     * Package started at {@link #lastHijackAt}: the Home target, or the app a mapped
     * button launched.
     */
    private String lastLaunchedPkg = null;

    /** The re-assert scheduled by the last window-triggered redirect, so a new one can cancel it. */
    private Runnable pendingReassert = null;
    /** When that redirect ran, to tell its launch chain from a later return by the user. */
    private long lastWindowLaunchAt = 0L;
    /** The branded package whose window triggered that redirect. */
    private String lastWindowLaunchBranded = null;

    /**
     * The Appstore screen that starts an app for a branded button whose app is installed
     * through the store (Disney+ on Fire OS 8.1.8.5, 2026-11-17). It comes up after a
     * bare venezia window that looks the same as the Apps grid's.
     */
    private static final String STORE_APP_LAUNCH_CLASS = "com.amazon.venezia.pdi.AppLaunchActivity";
    /**
     * App a mapped button launched; the launch time is {@link #lastWindowLaunchAt}. For {@link #BUTTON_LAUNCH_GRACE_MS} after
     * that launch an Amazon home arrival comes from the button's own screen closing, not
     * from a Home press, and the auto-hijack must not start the launcher over the app.
     * A fixed time window on purpose: Amazon's home can show up once or twice, before or
     * after the app's first window, so the app having shown a window proves nothing.
     */
    private String pendingButtonApp = null;
    private int pendingButtonRelaunches = 0;
    private static final long BUTTON_LAUNCH_GRACE_MS = 5_000L;
    private static final int BUTTON_MAX_RELAUNCHES = 2;
    /** When the last relaunch of that app was issued, so a second Amazon home right after does not stack another. */
    private long pendingRelaunchAt = 0L;
    private static final long RELAUNCH_IN_FLIGHT_MS = 1_500L;

    /**
     * When the Apps grid last put up a window. The grid is the ONE surface that starts
     * Amazon home by itself: venezia fires {@code HomeActivity_vNext} with
     * {@code cat=[HOME]} a few hundred ms after the grid (measured 2026-09-15 on Fire
     * OS 8: 230 ms to just under a second). Prime Video, Netflix and Disney+ never do
     * this, so only the grid needs the guard.
     *
     * The primary signal, and the more reliable one. Measured 2026-09-15 over six Apps
     * presses, it was right every time, while the window content still read as the Home
     * screen on four of them. {@link #scanActiveWindow} only adds to it. It covers a slow
     * device whose hand-over arrives after {@link #APPS_HANDOVER_MS}. Any other app coming
     * to the front clears the timestamp, see the reset in onAccessibilityEvent.
     *
     * Not enough on its own for two reasons: the grid does not always announce a window,
     * and its hand-over can produce more than one Amazon-home arrival (measured: a second
     * arrival 145 ms after the first), so the guard has to be a time span rather than a
     * single token.
     */
    private long lastAppsGridAt = 0L;
    /**
     * How long that hand-over may take. Sized against the measured worst case of just
     * under a second, with room to spare, because the two mistakes are not equally bad:
     * too short brings back the wrong redirect on EVERY Apps press, too long costs one
     * Home press in the rare case where the hand-over never arrives at all.
     */
    private static final long APPS_HANDOVER_MS = 2_000L;

    /**
     * How long after the Apps grid an "Apps screen" reading is still taken as proof that
     * the user pressed Apps. Longer than {@link #APPS_HANDOVER_MS} because the reading is
     * evidence in its own right, so it can cover a press whose grid window never reached
     * us. Bounded all the same: the launcher goes on showing the Apps screen indefinitely
     * once it is up, and without a bound a real Home press landing on that leftover screen
     * would be swallowed with no second chance, since a launcher that is already in front
     * fires no further window event.
     */
    private static final long APPS_SECTION_TRUST_MS = 10_000L;

    /** {@link #scanActiveWindow}: the launcher shows its Apps screen. */
    private static final int SECTION_APPS = 1;
    /** {@link #scanActiveWindow}: the launcher shows its Home screen. */
    private static final int SECTION_HOME = 2;
    /** {@link #scanActiveWindow}: no marker matched, so we do not know this launcher. */
    private static final int SECTION_UNKNOWN = 0;

    /**
     * View-id prefixes that name the launcher's Apps screen, and the ones that name its
     * Home screen. Amazon's launcher rebuilds its top navigation bar per screen, so which
     * tabs are present says which screen this is, independent of language, of tab order
     * and of how fast the device is.
     *
     * Observed on Fire OS 8 (2026-09-15, Compose UI): the Apps screen carries
     * {@code nav-tab-apps_for_you_tab} and {@code nav-tab-apps_categories_tab}, the Home
     * screen carries {@code nav-tab-movies_and_tv_home_tab} plus movies, shows, free,
     * guide and sports. Only the burger and the search tab appear on both, so they are
     * not listed. Prefixes rather than whole ids, so a renamed or added tab inside the
     * same family still matches.
     *
     * Several launcher generations can sit here side by side: every entry is tried and
     * the first hit wins. Supporting another Fire OS build is one more string, not a code
     * change, and a build that matches nothing falls back to {@link #APPS_HANDOVER_MS}.
     *
     * Only the Apps table decides anything. A Home reading is written to the log and
     * nothing else, because the launcher has not repainted when we read it and still
     * reports the previous screen; see {@link #handleAmazonHomeArrival}. The Home entries
     * earn their place by telling "this launcher is one we know, and it is not on Apps"
     * apart from "we cannot read this launcher at all" in a report.
     */
    private static final String[] APPS_SECTION_VIEW_IDS = {
            "nav-tab-apps",
    };
    private static final String[] HOME_SECTION_VIEW_IDS = {
            "nav-tab-movies_and_tv",
            // The reduced bar Amazon home shows when its services are blocked (Fire OS
            // 8.1.8.5, 2026-11-17): only nav-tab-menu-tab and nav-tab-offline_home_tab_id.
            "nav-tab-offline_home",
    };

    /**
     * Depth cap for that scan. The launcher's tree is 11 levels deep on Fire OS 8 and the
     * tabs sit near the top, so this only stops a pathological tree from costing us the
     * main thread.
     */
    private static final int SECTION_SCAN_MAX_DEPTH = 14;

    /**
     * Wall-clock time and code of the most recent key event we saw,
     * used to disambiguate "long-press Home opened the Quick-Settings
     * overlay" from "the user pressed OK on a tile that happens to
     * live in the same com.amazon.tv.quicksettings.ui package" (e.g.
     * the Sound & Display settings entry on Amazon's home settings
     * tab opens an activity in that very package).
     */
    private volatile long lastKeyTime = 0L;
    private volatile int lastKeyCode = -1;

    /**
     * KeyCode whose ACTION_DOWN {@link #tryBackOrCenterHijack}
     * consumed, so we can also swallow its matching ACTION_UP and
     * avoid delivering a torn (UP-without-DOWN) event to the app that
     * the hijack just brought to the foreground. {@code -1} = none.
     */
    private volatile int consumedDownKey = -1;

    /**
     * Set by {@link #onKeyEvent} on every d-pad navigation DOWN and
     * consumed by the next launcher focus event in
     * {@link #handleFocusEvent}. While true, the focus change that
     * follows is attributed to the d-pad rather than to a Home press.
     * After consumption it stays false until the next d-pad key, so
     * any further spontaneous focus jumps to the Home tab fire the
     * home-press inference normally.
     */
    private volatile boolean dpadDrivenFocusPending = false;


    /** How recent an OK press has to be to count as a tile-open trigger. */
    private static final long RECENT_OK_WINDOW_MS = 1_500L;

    /**
     * How recently an OK/Back must have been seen for an Amazon-home arrival out of
     * Amazon's own shell to count as deliberate navigation rather than a Home press
     * (see {@link #handleAmazonHomeArrival}). Sized against the real thing: picking
     * "Inputs" from the navigation drawer put the arrival ~0.7s after the OK, so this
     * leaves generous headroom for a slower hand-off.
     */
    private static final long AMAZON_SHELL_NAV_WINDOW_MS = 2_000L;

    /**
     * Set by the window-state handler whenever a foreground change is
     * observed. Read by {@link #onKeyEvent} to decide whether to
     * intercept Back. {@code volatile} because the two callbacks may
     * run on different threads.
     */
    private volatile boolean onAmazonHomeActivity = false;

    /**
     * Foreground package the user just came from. We need this to
     * recognize the "user held Home inside the target app" pattern:
     * Quick-Settings appears with the target as the immediately
     * preceding foreground. {@code volatile} because the field is
     * read by code paths that may run on different threads than the
     * accessibility event delivery.
     */
    private volatile String previousForegroundPkg = null;
    private volatile String currentForegroundPkg = null;

    /**
     * Activity class of those same two foregrounds. Tracked alongside the
     * package because Amazon's home shell keeps HomeActivity_vNext and its
     * navigation drawer (com.amazon.tv.launcher.navigation.NavigationActivity)
     * in ONE package. With package-only tracking, a return from the drawer
     * leaves prev pointing at the last real app, so
     * {@link #handleAmazonHomeArrival} reads it as "Amazon home came up from
     * the target launcher", i.e. a Home press, and fires a redirect the user
     * never asked for (seen when picking "Inputs" from the drawer).
     */
    private volatile String previousForegroundCls = null;
    private volatile String currentForegroundCls = null;

    /**
     * Bounds of the launcher's Home tab. Captured once per service
     * lifetime when we first see a plausibly tab-shaped focused node
     * inside the Amazon launcher, then left alone: the launcher
     * layout is stable between sessions, and re-capturing after a
     * sub-page return could land on the wrong element. Service
     * restart (reboot, accessibility toggle, app update) is the
     * authoritative way to refresh.
     */
    private volatile android.graphics.Rect cachedHomeTabBounds = null;

    /**
     * Armed when we expect a Home-tab capture to land (fresh arrival
     * at HomeActivity_vNext while the cache is empty, or right after
     * we triggered a long-press redirect). Cleared by the next
     * plausible capture, or when the user leaves the Amazon ecosystem
     * for a non-transient destination ({@link #updateCaptureFlagsFromWse}
     * keeps the flag alive across Quick-Settings overlays and the
     * generic FrameLayout/ViewGroup/LinearLayout WSEs that fire
     * during activity hand-off).
     */
    private volatile boolean pendingHomeTabCapture = false;

    /**
     * Set once {@link #tryCaptureFromCurrentFocus} finds the input focus on a plain View
     * covering the launcher's whole window. The newer Compose launcher reports every
     * focus that way, so no retry can read a tab there. Each attempt still has to wait
     * for the launcher and holds up the Home redirect behind it (measured 2026-09-23 on
     * Fire OS 8.1.8.2: 0.3 to 1.1 s per arrival). The older View-based launcher answered
     * the same read with the tab itself within 20 ms, so it keeps the path. Fire OS 7 without
     * the alarm start is left out, since it holds the redirect far longer anyway. The
     * focus-event path in {@link #handleFocusEvent} keeps capturing either way.
     */
    private boolean windowCaptureUseless = false;

    /** The running visit to Amazon's own UI (Settings, its menu, an escape), see {@link ShellVisit}. */
    private final ShellVisit visit = new ShellVisit();

    /** Per package, whether it has a Leanback launcher entry. Asked for every new window. */
    private final java.util.HashMap<String, Boolean> leanbackCache =
            new java.util.HashMap<String, Boolean>();

    /**
     * Allows other components (typically MainActivity) to temporarily
     * suspend the hijack. Useful right before firing an intent that
     * might pass through the Amazon launcher.
     *
     * @param ms suspension duration in milliseconds
     */
    public static void requestBypass(long ms) {
        bypassUntil = System.currentTimeMillis() + ms;
        holdUntil = bypassUntil;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;

        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            // Amazon home can come back without a window event, its focus events still come.
            if (prefs.isSkipKeysInApps()) {
                CharSequence focusPkg = event.getPackageName();
                String p = focusPkg != null ? focusPkg.toString() : null;
                keyFilter.onWindow(keyNeedForPackage(p), "focus in " + p);
            }
            handleFocusEvent(event);
            return;
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;

        CharSequence pkg = event.getPackageName();
        CharSequence cls = event.getClassName();
        String pkgStr = pkg != null ? pkg.toString() : null;

        // Foreground tracking, at activity granularity rather than package:
        // a move inside a single package (Amazon's drawer back to its home)
        // has to be visible here, otherwise it reads as a fresh arrival from
        // whatever real app came before the whole visit. Transient container
        // windows (the android.* decor that fires mid-handoff, and our own
        // overlay) are skipped so they cannot shift the trackers either.
        String clsStr = cls != null ? cls.toString() : null;
        boolean frontChanged = false;
        if (pkgStr != null && isRealContentClass(clsStr)
                && (!pkgStr.equals(currentForegroundPkg)
                    || !clsStr.equals(currentForegroundCls))) {
            previousForegroundPkg = currentForegroundPkg;
            previousForegroundCls = currentForegroundCls;
            currentForegroundPkg = pkgStr;
            currentForegroundCls = clsStr;
            frontChanged = true;
        }
        if (frontChanged && !isAmazonHomePackage(pkgStr)
                && !pkgStr.equals(prefs.getTargetPackage())) {
            // Whatever Amazon home shows up next comes from that app, not from a Home press.
            homePress.onOtherApp();
            // Without Home messages, the user can leave that app with a press nobody sees.
            if (!homePress.announces() && isLeanbackLaunchable(pkgStr)) homePress.endLegacyRow();
            // An app opened right after a boot stays in front.
            if (BootReceiver.isBootStartPending() && isLeanbackLaunchable(pkgStr)) {
                BootReceiver.BOOT.onAppOpened();
                Log.i(TAG, "Boot (service): " + pkgStr + " opened, no boot launch over it");
            }
            // Same for an app opened while an alarm start is on its way.
            if (alarmLaunch.isOnItsWay(System.currentTimeMillis())
                    && !pkgStr.equals(alarmLaunchPkg) && isLeanbackLaunchable(pkgStr)) {
                endAlarmLaunch();
            }
        }
        if (prefs.isSkipKeysInApps()) {
            keyFilter.onWindow(keyNeedForWindow(pkgStr, clsStr), pkgStr + "/" + clsStr);
        }

        // Learn mode (beta universal redirect): the config screen asked us to capture
        // the next app window so the user can teach a branded button (Apps, Live TV, ...)
        // that emits no keycode. Filter by PACKAGE, not class: some apps open with an
        // android.* window class (Amazon's Apps grid is com.amazon.venezia showing an
        // android.widget.FrameLayout), so a class filter would wrongly skip them. We only
        // skip our own screen and pure framework/system decor packages.
        if (sWindowLearnListener != null && pkgStr != null
                && !pkgStr.equals(getPackageName())
                && !isSystemDecorPkg(pkgStr)) {
            final WindowLearnListener learn = sWindowLearnListener;
            sWindowLearnListener = null;
            // Suppress the auto-hijack for a moment: the branded app we just captured can
            // collapse back to Amazon home right after (e.g. an app that fails to load),
            // which would otherwise redirect us to the launcher instead of letting the
            // config screen return to the front to show the result.
            bypassUntil = System.currentTimeMillis() + LONGPRESS_REDIRECT_BYPASS_MS;
            holdUntil = bypassUntil;
            final String learnedPkg = pkgStr;
            final String learnedCls = clsStr;
            mainHandler.post(new Runnable() {
                @Override public void run() { learn.onWindowLearned(learnedPkg, learnedCls); }
            });
            return;
        }

        // Drive the masking-overlay teardown from the target's window events. We wait
        // for the target's real content window (an app-specific class) rather than the
        // first transitional one, so the mask is not lifted before the launcher has
        // painted. maskArmed / maskTeardownPending are only set on Fire OS 6/7, so this
        // is a no-op on Fire OS 8. The same goes for the timing and the alarm start.
        if (pkgStr != null && pkgStr.equals(timedPkg)) logLaunchTime(cls);
        if (pkgStr != null && pkgStr.equals(alarmLaunchPkg)) {
            alarmLaunch.onWindow();
            if (isRealContentClass(cls) && pkgStr.equals(prefs.getTargetPackage())) {
                homePress.onTargetShown();
            }
        }
        if ((maskArmed || maskTeardownPending) && pkgStr != null
                && pkgStr.equals(maskTargetPkg)) {
            onMaskTargetEvent(cls);
        }

        boolean isAmazonHome = isAmazonHomeWindow(pkgStr, clsStr);
        onAmazonHomeActivity = isAmazonHome;
        if (isAmazonHome) amazonHomeAt = System.currentTimeMillis();
        // Every other window that newly comes to the front moves the visit to Amazon's UI
        // on: an app ends it, Settings opened from the target can start it. Amazon home
        // itself is decided in handleAmazonHomeArrival.
        if (frontChanged && !isAmazonHome && !isSystemDecorPkg(pkgStr)) {
            onVisitWindow(pkgStr, clsStr);
        }
        // Deliberately the regular launcher only: this gates the Home-tab bounds capture
        // for the Back/OK-on-Home-tab gesture, and the kids launcher has no such tab.
        boolean inAmazonLauncher = AMAZON_LAUNCHER.equals(pkgStr);

        if (prefs.isVerboseLogging()) {
            Log.i(TAG, "verbose win pkg=" + pkg + " cls=" + cls
                    + " prev=" + previousForegroundPkg
                    + " prevCls=" + previousForegroundCls
                    + " amazonHome=" + isAmazonHome
                    + " cached=" + (cachedHomeTabBounds == null
                            ? "null"
                            : cachedHomeTabBounds.flattenToString()));
        }

        updateCaptureFlagsFromWse(isAmazonHome, inAmazonLauncher, pkgStr, cls);
        if (inAmazonLauncher && pendingHomeTabCapture) {
            tryCaptureFromCurrentFocus();
        }

        if (isLongPressPanel(pkgStr, clsStr)) {
            BootReceiver.onUserAction();
            handleQuickSettingsLongPress();
            return;
        }
        if (pkgStr != null && clsStr != null) {
            // Names the store screen we just refused to treat as the Apps grid, so a
            // report tells us straight away when Amazon renames or reshapes it.
            if (AMAZON_APPS_GRID.equals(pkgStr) && !isAppsGridWindow(clsStr)
                    && prefs.isLaunchKeyEnabled() && prefs.isVerboseLogging()) {
                Log.i(TAG, "Appstore screen ignored, not the Apps grid: " + clsStr);
            }
            // The Apps grid and the store's app launch both open with the same bare
            // venezia window. Log what else that event carries, so a report can show
            // whether the two differ there already.
            if (AMAZON_APPS_GRID.equals(pkgStr) && prefs.isVerboseLogging()) {
                Log.i(TAG, "verbose venezia cls=" + clsStr
                        + " text=" + event.getText()
                        + " desc=" + event.getContentDescription()
                        + " title=" + windowTitle(event.getWindowId()));
            }
            if (AMAZON_APPS_GRID.equals(pkgStr) && STORE_APP_LAUNCH_CLASS.equals(clsStr)) {
                dropAppsButtonLaunch();
            }
            // Remember the Apps grid whether or not a slot is bound to it, so the Amazon
            // home it hands over to can be told from a Home press in both cases.
            if (AMAZON_APPS_GRID.equals(pkgStr) && isAppsGridWindow(clsStr)) {
                lastAppsGridAt = System.currentTimeMillis();
                // On Fire OS 8 this window only has a container class, so the tracking
                // above does not count it as an app.
                homePress.onAppsGrid(lastAppsGridAt);
            } else if (lastAppsGridAt != 0L && isRealContentClass(clsStr)
                    && !AMAZON_APPS_GRID.equals(pkgStr)
                    && !AMAZON_LAUNCHER.equals(pkgStr) && !KIDS_LAUNCHER.equals(pkgStr)) {
                // Another app came to the front after the grid. Whatever Amazon home shows
                // up next cannot be the grid's hand-over any more. Starting an app from
                // Amazon's Apps screen passes through a bare venezia window that counts as
                // the grid. Without this reset a Home press from that app would fall inside
                // APPS_SECTION_TRUST_MS and be swallowed whenever the launcher still showed
                // the Apps tabs (measured 2026-09-15: sinceGrid=4442ms at such a Home press).
                lastAppsGridAt = 0L;
            }
            boolean mapOn = prefs.isLaunchKeyEnabled();
            String launchWin = prefs.getLaunchWindow();
            boolean matchLaunch = windowMatches(pkgStr, clsStr, launchWin);
            boolean matchAmazon = !matchLaunch && windowMatches(pkgStr, clsStr, prefs.getAmazonWindow());
            if ((matchLaunch || matchAmazon) && prefs.isVerboseLogging()) {
                Log.i(TAG, "window-match pkg=" + pkgStr + " cls=" + clsStr
                        + " mapEnabled=" + mapOn + " launch=" + matchLaunch
                        + " amazon=" + matchAmazon + " launchWin=" + launchWin);
            }
            if (mapOn && matchLaunch) {
                handleWindowLaunch(pkgStr);
                return;
            }
            if (mapOn && matchAmazon) {
                handleWindowAmazon();
                return;
            }
            if (mapOn) {
                String customApp = customAppForWindow(pkgStr, clsStr);
                if (customApp != null) {
                    handleWindowLaunch(pkgStr, customApp, "Redirect from custom button");
                    return;
                }
            }
        }
        if (isAmazonHome) {
            handleAmazonHomeArrival();
        }
    }

    /**
     * Manages {@link #pendingHomeTabCapture} across window-state events.
     * Arm on fresh HomeActivity_vNext arrival while the cache is empty
     * (the launcher layout is stable, so re-capturing later can only
     * poison the cache with sub-page focus). Clear when we leave the
     * Amazon ecosystem, but treat the Quick-Settings overlay and
     * transient container WSEs (FrameLayout/ViewGroup/LinearLayout)
     * as in-flight states that should not invalidate the pending flag.
     */
    private void updateCaptureFlagsFromWse(boolean isAmazonHome,
                                            boolean inAmazonLauncher,
                                            String pkgStr,
                                            CharSequence cls) {
        if (isAmazonHome && cachedHomeTabBounds == null) {
            pendingHomeTabCapture = true;
        }
        boolean isTransientContainerWse = cls != null
                && ("android.widget.FrameLayout".equals(cls.toString())
                    || "android.view.ViewGroup".equals(cls.toString())
                    || "android.widget.LinearLayout".equals(cls.toString()));
        if (!inAmazonLauncher
                && !isLongPressPanel(pkgStr, cls == null ? null : cls.toString())
                && !isTransientContainerWse) {
            pendingHomeTabCapture = false;
        }
    }

    /**
     * Reacts to the Quick-Settings overlay appearance: Fire OS's
     * only observable side-effect of a long-press of Home (the key
     * event itself is firmware-intercepted).
     *
     *  - long-press in target        -> escape to Amazon home
     *  - long-press in Amazon area   -> open target
     *  - long-press in third-party   -> do NOTHING (the app may use
     *                                    that gesture for its own menu)
     *
     * QS also hosts genuine settings activities (e.g. Sound & Display
     * reachable from the Amazon home Settings tab). To avoid treating
     * a tile click as a long-press, skip when an OK key was pressed
     * within the last RECENT_OK_WINDOW_MS.
     */
    private void handleQuickSettingsLongPress() {
        if (!prefs.isHijackEnabled()) return;
        // Turned off, the panel is left alone entirely, so it stays on screen with its
        // tiles (profiles, sleep, mirroring) and a remote's settings button, which opens
        // the very same window and is indistinguishable from a long-press, stops
        // switching launchers. The system broadcast that WOULD tell the two apart
        // (com.amazon.tv.action.HOME_LONGPRESSED) is guarded by a signature-level
        // permission, so no amount of detection can separate them from here.
        if (!prefs.isEscapeLongPress()) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Long-press panel ignored: long-press escape is off");
            }
            return;
        }

        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) return;

        // Which app is under the Quick-Settings panel?
        //
        // The live window list is authoritative when the platform exposes it,
        // so try that first. Several Fire OS 8 builds return nothing useful
        // here (findUnderlyingAppPkg == null), and then we fall back to the
        // last tracked *current* foreground, NOT the previous one: the panel
        // paints an android.* window, which the class-gated foreground tracking
        // deliberately ignores (see onAccessibilityEvent), so the panel never
        // advances the trackers. The app underneath is therefore still
        // currentForegroundPkg. previousForegroundPkg points one app further
        // back and, right after an app is opened from the target launcher,
        // still holds the target, which made a long-press Home inside a
        // third-party app read as "long-press Home in target" and bounce to
        // Amazon home (issue #5). Reading current restores the pre-class-gate
        // behavior. If a future device does track the panel as a real class,
        // current would be the panel itself, so fall back to the previous
        // foreground in that one case.
        String prev = findUnderlyingAppPkg();
        if (prev == null) {
            prev = currentForegroundPkg;
            // Unlike the Fire OS 8 panel (an untracked android.* window), the Fire OS 6/7
            // HUD has a real activity class and therefore DOES advance the foreground
            // tracker, so "current" is the panel itself; step back one in that case. The
            // class check keeps genuine Settings screens (.tv.*) out of this fallback.
            if (QUICKSETTINGS_PKG.equals(prev)
                    || isHudPanel(currentForegroundPkg, currentForegroundCls)) {
                prev = previousForegroundPkg;
            }
        }

        // A genuine tile click (e.g. the Sound & Display entry on the
        // Amazon home Settings tab opens an activity inside the
        // quicksettings.ui package) only ever happens while the
        // underlying app IS the Amazon UI. Only there should a recent OK
        // make us treat this QS appearance as a tile open rather than a
        // long-press Home. Scoping it this way is load-bearing: the
        // real Home key is firmware-intercepted and never refreshes
        // lastKeyCode/lastKeyTime, so an OK pressed inside the target
        // shortly before a genuine long-press-Home escape would
        // otherwise be misread as a tile click and swallow the escape.
        long now = System.currentTimeMillis();
        boolean recentOk =
                (lastKeyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || lastKeyCode == KeyEvent.KEYCODE_ENTER)
                && (now - lastKeyTime) < RECENT_OK_WINDOW_MS;
        boolean tileClickInAmazon = recentOk
                && prev != null && prev.startsWith("com.amazon.")
                && !target.equals(prev);
        if (tileClickInAmazon) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "quicksettings.ui after recent OK in Amazon ("
                        + (now - lastKeyTime) + "ms ago). Treating as tile click");
            }
            return;
        }

        if (prefs.isVerboseLogging()) {
            Log.i(TAG, "QS long-press handler: prev=" + prev
                    + " (current=" + currentForegroundPkg
                    + " tracked=" + previousForegroundPkg
                    + ") target=" + target);
        }

        // Inside a kids profile the panel is the only way out. Amazon disables
        // com.amazon.tv.launcher there by policy, so the tiles behind this panel
        // (switch profile, exit the kids profile) are the single route back, and
        // the profile has no reachable Settings at all. Consuming the panel here
        // strands the user: long-press in the target escapes to the kids home,
        // and a long-press there would bounce straight back to the target. That
        // loop is only escapable by switching the Home replacement off in our own
        // config screen, which is exactly what a kids profile is meant to prevent
        // a child from reaching (issue #7). So leave the panel alone and let the
        // profile switch through. A short Home press is unaffected and still
        // opens the target from the kids home.
        if (KIDS_LAUNCHER.equals(prev)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Long-press panel left alone: kids launcher underneath"
                        + " (profile switch would otherwise be unreachable)");
            }
            return;
        }

        if (target.equals(prev)) {
            redirectToAmazonHome("Long-press Home in target");
            return;
        }
        // Only Amazon's own home shell (launcher, Settings, Quick-Settings, none
        // of which expose a Leanback launcher entry) opens the target from here.
        // Amazon content apps such as Prime Video (com.amazon.firebat) DO have a
        // Leanback entry, so they are content apps like any other and left alone,
        // matching the isLeanbackLaunchable split in handleAmazonHomeArrival.
        // Without this the panel over Prime yanked the user to the launcher.
        if (prev != null && prev.startsWith("com.amazon.") && !isLeanbackLaunchable(prev)) {
            launchTarget(target, "Long-press Home in Amazon area (prev=" + prev + ")");
        }
        // No fallback for third-party apps (Amazon content apps included): a
        // long-press Home there is deliberately NOT hijacked so the app keeps
        // its own menu.
    }

    /**
     * Auto-hijack when Amazon home appears as a fresh foreground.
     * In the order the code checks them:
     *  - a window that belongs to a Home press Fire OS announced ({@link HomePress}): the
     *    press already launched the target, or with a slow start launches it now
     *  - an active bypass ends a mapped button's grace window (the pending app is dropped)
     *  - inside that grace window the arrival is the button's own screen closing: the app
     *    is launched again (masked on Fire OS 7, at most twice, not while a relaunch is
     *    still in flight)
     *  - the launcher showing its Apps screen up to 10 s after an Apps grid window, with a
     *    slot bound to the Apps button that has not just run: the slot runs from here
     *  - the Home replacement being off, or no target, ends it here, unless the boot
     *    launch is still waiting for Amazon home to cover it
     *  - an Apps press rather than a Home press, by section marker or by the grid window
     *    that came just before: left alone on Amazon's Apps screen
     *  - with the Home replacement off, the boot launch is restored once and nothing
     *    else happens
     *  - a launch that has not brought its app up yet, because Fire OS 7 holds it (mask
     *    armed) or the app is still loading after an alarm start: skipped
     *  - a visit to Amazon's UI ({@link ShellVisit}): OK in the target or the Input key in
     *    any app right before starts one (Settings #12, inputs #13) unless the target
     *    already owns the window after our own launch; inside a visit a recent
     *    OK/Back/Input, or a repeat of the last arrival with no other window in between,
     *    is left alone; so is Amazon home right after the HDMI picture came up; Back out
     *    of the Settings main page of a visit that began in the target launches the target
     *  - arrivals from within Amazon's own home shell (launcher, settings,
     *    quicksettings, none of which expose a Leanback launcher entry) after a recent
     *    OK/Back; returning from a full Amazon app such as Prime Video still redirects
     *  - active long-press bypass window
     *  - detected double-presses, see {@link DoublePress} (Fire OS firmware-intercepts
     *    the Home key, so anything we DO see between hijacks can only be a non-Home
     *    press; absence of a Back key, or of any key past the first second, implies
     *    the user pressed Home twice). With the escape on, this starts a visit
     *  - a late repeat event of our last launch, once the app we started (target or
     *    a mapped button's app) already owns the active window. With Home messages any app
     *    counts, and a second look follows
     *  - the target keeps closing by itself, see {@link HomePress#takeRestart}
     */
    private void handleAmazonHomeArrival() {
        String prev = previousForegroundPkg;
        long now = System.currentTimeMillis();
        // A window of a press Fire OS announced. No node query before the launch.
        HomePress.Arrival role = homePress.onAmazonHome(now);
        if (role == HomePress.Arrival.PRESS) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Amazon home arrival belongs to the Home press " + homekeyAgo(now));
            }
            // The alarm failed and Fire OS holds the direct start: cover Amazon home.
            if (alarmLaunch.isHeld(now) && maskArmed) showMask();
            scheduleRecheck();
            return;
        }
        if (role == HomePress.Arrival.PRESS_LAUNCH) {
            String t = prefs.getTargetPackage();
            if (t != null && !t.isEmpty() && !t.equals(getPackageName())) launchForPress(t);
            return;
        }
        // Which screen the launcher is actually showing. Read once per arrival and reused
        // below, because it walks the node tree.
        // With verbose logging on, the same walk also collects the distinct view ids, so
        // a report from a launcher we have no markers for still shows what it calls its
        // tabs. Short of that sample there is no way to learn another Fire OS build's
        // navigation bar, since we cannot read that device ourselves.
        //
        // The walk holds up the Home redirect below, because the launcher answers node
        // queries slowly while it is still building its screen (measured in logs from
        // 2026-09-15 to 2026-09-22: up to 1.2 s on a TV, 1.1 s on a Fire TV Stick). Its
        // answer only counts within APPS_SECTION_TRUST_MS of an Apps grid window, so
        // outside of that the walk is skipped unless verbose logging wants it for the log.
        boolean verbose = prefs.isVerboseLogging();
        boolean sectionCounts = now - lastAppsGridAt < APPS_SECTION_TRUST_MS;
        SectionScan scan = verbose || sectionCounts ? scanActiveWindow(verbose) : null;
        int section = scan == null ? SECTION_UNKNOWN : scan.section;
        // Apps press or Home press. The Apps button and the Home key both end in
        // HomeActivity_vNext, since venezia starts that activity itself, so the window
        // event cannot separate them.
        //
        // The section is read the instant that window arrives, BEFORE the launcher has
        // repainted, so right after an Apps press it often still reports the Home screen
        // (measured 2026-09-15: four of six presses). A Home reading therefore carries no
        // information and must never cancel the grid window, which had all six right.
        //
        // An Apps reading does carry information, because nothing but an Apps press puts
        // those tabs up. It still gets a time bound: the launcher keeps showing Apps long
        // after the press (measured: 7.8 s later), and an unbounded reading would swallow a
        // real Home press that lands on that leftover screen. So without any venezia window
        // in that time, an Apps press counts as Home.
        boolean appsSection = section == SECTION_APPS && sectionCounts;
        boolean appsHandover = appsSection || now - lastAppsGridAt < APPS_HANDOVER_MS;
        if (verbose) {
            // pkg is the window we actually WALKED, which is not always Amazon's: a
            // second arrival can land after our own redirect has already put the target
            // launcher in front, and then these counts describe that instead.
            Log.i(TAG, "Amazon home arrival: homekey=" + homekeyAgo(now)
                    + " section="
                    + sectionName(section)
                    + " appsSection=" + appsSection
                    + " appsHandover=" + appsHandover
                    + " sinceGrid=" + (now - lastAppsGridAt) + "ms"
                    + " pkg=" + (scan == null ? "none" : scan.pkg)
                    + " nodes=" + (scan == null ? -1 : scan.nodes)
                    + " withViewId=" + (scan == null ? -1 : scan.withViewId)
                    + " focus=" + shellFocus(scan)
                    + " ids=[" + shellIdSample(scan) + "]");
            // The launcher is still building its tree here, so those ids are the content
            // rows and nothing else. Measured 2026-09-15: the navigation bar was missing
            // from every arrival, and two of them handed us no window at all. Look again
            // once it has settled, for the log only.
            scheduleSettledScan();
        }
        // A mapped button launched an app a moment ago. This Amazon home comes from the
        // button's own screen (the Apps grid) closing, not from a Home press, and it can
        // arrive before or after the app's first window, once or twice. Hijacking would
        // start the launcher over the app, so launch the app again. This belongs to the
        // mapping, not to the Home replacement, so it runs even with that switched off.
        if (pendingButtonApp != null && now < bypassUntil) {
            // An explicit escape to Amazon home (mapped key, long-press panel, learn mode)
            // outranks the grace window.
            pendingButtonApp = null;
        }
        if (pendingButtonApp != null && now - lastWindowLaunchAt < BUTTON_LAUNCH_GRACE_MS) {
            String app = pendingButtonApp;
            if ((maskArmed && app.equals(maskTargetPkg))
                    || (pendingButtonRelaunches > 0 && launchPending(app))
                    || now - pendingRelaunchAt < RELAUNCH_IN_FLIGHT_MS) {
                // Fire OS 7 keeps the mask armed while the relaunch sits in the app-switch
                // lock, or the relaunch went through an alarm and is still loading. Fire OS 8
                // has neither, so a short time window stands in for them.
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "Amazon home appeared, relaunch of " + app + " still pending");
                }
                return;
            } else if (pendingButtonRelaunches < BUTTON_MAX_RELAUNCHES) {
                pendingButtonRelaunches++;
                pendingRelaunchAt = now;
                if (pendingReassert != null && mainHandler != null) {
                    mainHandler.removeCallbacks(pendingReassert);
                }
                // The relaunch can land in the app-switch lock like a Home redirect does,
                // so it gets the same treatment on Fire OS 7.
                if (launchTarget(app, "Amazon home appeared while " + app
                        + " was starting, launching it again (" + pendingButtonRelaunches
                        + ")", true)) {
                    return;
                }
                // The app is gone (uninstalled meanwhile): nothing to bring back, let the
                // arrival count as a Home press instead of waiting out the window.
                pendingButtonApp = null;
            } else {
                Log.i(TAG, "Amazon home keeps covering " + app + ", leaving it");
                pendingButtonApp = null;
            }
        }

        // An Apps press with a slot bound to it that sent no venezia window (measured
        // 2026-09-15: one of six), a few seconds after one that did. The section says it was
        // Apps, so run the slot from here instead of letting the press fall through to the
        // Home redirect. Belongs to the mapping, not to the Home replacement, so it runs
        // with the replacement switched off too.
        if (appsSection && pendingButtonApp == null && now >= bypassUntil
                && now - lastWindowLaunchAt >= BUTTON_LAUNCH_GRACE_MS
                && prefs.isLaunchKeyEnabled() && dispatchAppsSlot()) {
            return;
        }

        // With the Home replacement off, only the boot start can still bring the target
        // (BootStart). It waits for the mapped-button checks above and the Apps check
        // below, because neither button leaves a key press behind that would have
        // canceled it.
        boolean hijackOn = prefs.isHijackEnabled();
        if (!hijackOn && !BootReceiver.isBootStartPending()) return;

        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty() || target.equals(getPackageName())) return;

        // The Apps button with nothing bound to it. The user asked for Amazon's Apps
        // screen, not for Home, so leave them there.
        if (appsHandover) {
            BootReceiver.onUserAction();
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Apps screen, not a Home press ("
                        + (appsSection ? "section markers, " : "")
                        + "grid " + (now - lastAppsGridAt) + "ms ago)");
            }
            return;
        }

        // The first Amazon home window after the service connected at boot starts the
        // target, with the Home replacement on or off (BootStart). Fire OS can put Amazon
        // home over that start, or over the one from BOOT_COMPLETED, about 10 s later
        // (Fire OS 7.7.1.8, PR #17). With the Home replacement on, the redirect below
        // covers that like any Home press, so the pending recovery is only used up here.
        long sinceBoot = SystemClock.elapsedRealtime();
        if (!hijackOn && BootReceiver.BOOT.pending(sinceBoot) == BootStart.Stage.RECOVER) {
            recoverBootStart(target, false);
            return;
        }
        BootStart.Stage boot = BootReceiver.BOOT.takeAmazonHome(false, sinceBoot);
        if (boot == BootStart.Stage.START && prefs.getLaunchOnBoot()) {
            launchForBoot(target, "Boot (service): Amazon home came up");
            return;
        }
        if (!hijackOn) return;

        // The last launch has not brought its app up yet. Another start would queue up
        // behind it in the app-switch lock, or run into it while the app is loading.
        boolean alarmOnItsWay = alarmLaunch.isOnItsWay(now);
        if (alarmOnItsWay || launchPending(target)) {
            // On a device without Home messages, this window can also be the second press of
            // a double press. That is decided further down.
            boolean maybeDouble = alarmOnItsWay && role == HomePress.Arrival.LEGACY
                    && alarmStarter.wentOut();
            if (!maybeDouble) {
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "Auto-hijack skipped: launch of "
                            + (alarmOnItsWay ? alarmLaunchPkg : target) + " still pending");
                }
                return;
            }
        }
        // A visit to Amazon's own UI, see ShellVisit. Settings opened from the target comes
        // through this window first (#12), with OK in the target as the last key.
        String prevCls = previousForegroundCls;
        boolean prevIsShell = isShellWindow(prev, prevCls);
        boolean mayStart = true;
        if (visit.startsVisit(prev, prevIsShell, target, lastKeyCode, lastKeyTime, now)
                && now - lastHijackAt < LATE_HOME_EVENT_WINDOW_MS && lastLaunchedPkg != null) {
            // A late event of our own last launch (#11) looks the same once the user has
            // pressed OK in the target. It is told apart by the target owning the window.
            String front = scan != null ? scan.pkg : currentForegroundPackage();
            mayStart = !lastLaunchedPkg.equals(front);
        }
        ShellVisit.Decision visitDecision = visit.onAmazonHome(prev, prevCls, prevIsShell,
                target, lastKeyCode, lastKeyTime, mayStart, now);
        switch (visitDecision) {
            case START:
                Log.i(TAG, "Amazon UI visit started: " + visit.reason() + ", not a Home press");
                return;
            case STAY:
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "Auto-hijack skipped: inside the Amazon UI visit ("
                            + visit.reason() + ", key=" + lastKeyCode + " "
                            + (now - lastKeyTime) + "ms ago)");
                }
                return;
            case BACK_TO_ORIGIN:
                launchTarget(target, "Back out of Amazon Settings, back to the target");
                return;
            case TAIL:
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "Auto-hijack skipped: Amazon home right after the HDMI picture");
                }
                return;
            default:
                break;
        }
        // Arrivals out of Amazon's own home shell (launcher / settings / quicksettings,
        // none of which expose a Leanback launcher entry; a full Amazon app such as Prime
        // Video does have one and redirects like any other app).
        //
        // Only a DELIBERATE move through that shell should be left alone, and every such
        // move leaves a visible key behind: Back to leave a settings page, OK to pick an
        // entry in the navigation drawer. A Home press leaves none, because the firmware
        // eats KEYCODE_HOME before any service sees it. So the ABSENCE of a recent OK/Back
        // is what identifies a Home press, and Home has to reach the target from inside
        // Amazon's settings just like it does everywhere else. D-pad keys deliberately do
        // not count: navigating to an entry and then pressing Home is still a Home press.
        // The HDMI picture lives in an Amazon package too, but it shows another device, and
        // OK there goes to that device (#13).
        if (prev != null && prev.startsWith("com.amazon.") && !isLeanbackLaunchable(prev)
                && !ShellVisit.isPassthroughClass(prevCls) && isRecentShellNavKey(now)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Auto-hijack skipped: deliberate move inside the Amazon shell"
                        + " (prev=" + prev + " key=" + lastKeyCode
                        + " " + (now - lastKeyTime) + "ms ago)");
            }
            return;
        }

        if (now < bypassUntil) return;

        // This window serves two purposes at once, which is why turning the gesture off
        // shortens it instead of removing it:
        //  - technical: one Home press can produce several Amazon-home events, and
        //    without a guard each would launch the target again;
        //  - the feature: a deliberate second press within the full window means
        //    "leave me on Amazon home", i.e. the double-press escape.
        // With the escape off we keep only the short technical guard, so a deliberate
        // second press (well over 300 ms after the first) redirects again instead of
        // stranding the user on Amazon home. See DoublePress for the windows.
        boolean escapeOn = prefs.isEscapeDoublePress();
        long sinceLaunch = now - lastHijackAt;
        boolean keySince = lastKeyTime > lastHijackAt;
        boolean backSince = keySince && lastKeyCode == KeyEvent.KEYCODE_BACK;
        boolean afterHomeRedirect = lastHijackAt != 0L && homeRedirectAt == lastHijackAt;
        // Keys we did not see (other app in front, issue #14) may have held a Back.
        boolean unseen = keyFilter.keysUnseenSince(lastHijackAt);
        if (role == HomePress.Arrival.NO_MESSAGE) {
            // Fire OS announces Home presses here, and none came for this window, so it is
            // never the second press of a double press. Soon after our launch it can be late,
            // with the user in the target or in another app already (#11), or Amazon home
            // covers what we launched.
            if (sinceLaunch < LATE_HOME_EVENT_WINDOW_MS) {
                String front = scan != null ? scan.pkg : currentForegroundPackage();
                correctFront(front);
                boolean appInFront = isAppInFront(front);
                HomePress.Quiet quiet = HomePress.noMessageArrival(sinceLaunch,
                        backSince || unseen, keySince, appInFront);
                if (quiet == HomePress.Quiet.LATE_EVENT) {
                    if (prefs.isVerboseLogging()) {
                        Log.i(TAG, "Auto-hijack skipped: no Home message, " + front
                                + " is in front " + sinceLaunch + "ms after our launch");
                    }
                    return;
                }
                if (quiet == HomePress.Quiet.VERIFY) {
                    scheduleVerify(appInFront ? target : lastLaunchedPkg, front, sinceLaunch);
                    return;
                }
            }
        } else if (DoublePress.holdsArrival(sinceLaunch, escapeOn, afterHomeRedirect,
                backSince, keySince, unseen)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Auto-hijack skipped: " + sinceLaunch + "ms after our launch,"
                        + " no " + (sinceLaunch < HIJACK_DEBOUNCE_MS ? "Back" : "key")
                        + " since (double-press escape " + (escapeOn ? "on" : "off")
                        + ", after a Home redirect: " + afterHomeRedirect + ")");
            }
            // The user stays on Amazon home, so a visit starts. Amazon home then moves
            // its focus to the Home tab by itself, which pulled the user back into the
            // target (TV test of 2026-11-17). A second event of the press that already
            // redirected finds the target in front and starts nothing.
            if (escapeOn) {
                String front = scan != null ? scan.pkg : currentForegroundPackage();
                if (lastLaunchedPkg == null || !lastLaunchedPkg.equals(front)) {
                    if (alarmOnItsWay) endAlarmLaunch();
                    visit.beginAtArrival(null, "double-press escape", now);
                    Log.i(TAG, "Amazon UI visit started: double-press escape");
                }
            }
            return;
        }
        if (alarmOnItsWay) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Auto-hijack skipped: launch of " + alarmLaunchPkg + " still pending");
            }
            return;
        }
        // A late event of the same press. Amazon's launcher can send another window event
        // about a second after the redirect, while it is still loading (measured on Fire OS
        // 8.1.8.5, #11). Past the guard above it started the target a second time. By then
        // the target already owns the active window, which a real second press would have
        // handed back to Amazon home.
        // The same happens after a mapped button: on 2026-11-17 an Apps press relaunched
        // the bound app once, and a last Amazon home event came 4.0 s after that relaunch,
        // with the bound app already in front. So compare against whatever we launched
        // last, not only the target.
        // With Home messages that is decided above.
        if (role != HomePress.Arrival.NO_MESSAGE
                && now - lastHijackAt < LATE_HOME_EVENT_WINDOW_MS && lastLaunchedPkg != null) {
            String front = scan != null ? scan.pkg : currentForegroundPackage();
            correctFront(front);
            if (lastLaunchedPkg.equals(front)) {
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "Auto-hijack skipped: " + lastLaunchedPkg
                            + " is already in front, " + (now - lastHijackAt)
                            + "ms after the last launch");
                }
                return;
            }
        }
        if (!mayRestart(target, now)) return;
        // lastHijackAt is armed inside launchTarget on success.
        if (launchTarget(target, "Redirected Home (from " + prev + ")")) {
            homeRedirectAt = lastHijackAt;
        }
    }

    /** Framework/system packages whose windows are transient decor, never a learn target. */
    private boolean isSystemDecorPkg(String pkg) {
        return pkg.equals("android") || pkg.startsWith("com.android.");
    }

    /**
     * True if the current foreground package satisfies a slot's window binding. Matched
     * by PACKAGE, not activity: opening an app produces several activities (e.g. Prime's
     * DeepLinkRouting then Landing, or Amazon's Apps grid showing a bare FrameLayout),
     * so the exact activity seen at learn time may not be the one that appears on a later
     * press. The {@link Prefs#APPS_WINDOW} sentinel is simply the venezia package. The
     * startsWith clause keeps any legacy "package/activity" bindings working.
     */
    private boolean windowMatches(String pkgStr, String clsStr, String binding) {
        if (binding == null || binding.isEmpty() || pkgStr == null) return false;
        if (!(binding.equals(pkgStr) || binding.startsWith(pkgStr + "/"))) return false;
        // The Apps binding covers the whole venezia package, and Amazon's store lives in
        // that same package. Only the grid may fire, see isAppsGridWindow.
        if (AMAZON_APPS_GRID.equals(pkgStr)) {
            if (!isAppsGridWindow(clsStr)) return false;
            // A bare container while a store screen is the registered foreground is a
            // transition inside the store, not the grid arriving.
            if (!isRealContentClass(clsStr) && AMAZON_APPS_GRID.equals(currentForegroundPkg)
                    && !isAppsGridWindow(currentForegroundCls)) {
                return false;
            }
        }
        return true;
    }

    /**
     * True for a venezia window that can be the Apps grid. The grid reports either an
     * AppsGrid activity or, on Fire OS 8, nothing but a bare framework container. Every
     * other class in that package is a store screen (app details, categories, deeplinks,
     * settings, install dialogs), and matching those would throw the user into the mapped
     * app while browsing the store.
     *
     * A whitelist on purpose: Amazon adds and renames store screens, and every one they
     * add would otherwise start firing until we notice.
     */
    static boolean isAppsGridWindow(String cls) {
        // No class name at all: nothing to reject on, and the old check let it through.
        if (cls == null) return true;
        // "AppsGrid" and not just "Grid": CategoryGridActivity is store browsing.
        return cls.contains("AppsGrid") || !isRealContentClass(cls);
    }

    /**
     * A "Map custom buttons" slot bound to an app window (Apps, Live TV, Guide, ...)
     * instead of a keycode: the branded button opened its app, so we redirect to the
     * target launcher. Instant apart from the brief window flash that is unavoidable,
     * since the system opens the branded app before we can react. The first launch is
     * unmasked; a relaunch after Amazon home covered the app (see
     * {@link #handleAmazonHomeArrival}) is masked, because that one can land in the
     * app-switch lock.
     */
    private void handleWindowLaunch(final String brandedPkg) {
        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty() || target.equals(getPackageName())) {
            if (prefs.isVerboseLogging()) Log.i(TAG, "windowLaunch skip: no/invalid target");
            return;
        }
        handleWindowLaunch(brandedPkg, target, "Redirect from mapped app button");
    }

    /**
     * @param appToLaunch what the button should open: the target launcher for the fixed
     *   slot, any installed app for a custom mapping.
     */
    private void handleWindowLaunch(final String brandedPkg, final String appToLaunch,
                                    String reason) {
        // Deliberately NOT gated by bypassUntil: a mapped button is an explicit user
        // action and must redirect even right after an escape-to-Amazon-home (which sets
        // the bypass to hold back the AUTO hijack, not explicit presses). The debounce
        // only dedups the several window events a single press emits.
        BootReceiver.onUserAction();
        long now = System.currentTimeMillis();
        if (now - lastHijackAt < HIJACK_DEBOUNCE_MS) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "windowLaunch skip: debounce " + (now - lastHijackAt) + "ms since last");
            }
            return;
        }
        // Leaving the app this button opens drops the user back onto the branded surface
        // that opened it, and redirecting again would lock them inside that app with no
        // way out. The surface only moves the foreground trackers when it reports a real
        // content class, so the app they came from is in one tracker or the other. A fresh
        // Back is required as well, otherwise pressing the button again from inside the
        // app would toggle between the app and the launcher instead of just reopening it.
        String cameFrom = brandedPkg != null && brandedPkg.equals(currentForegroundPkg)
                ? previousForegroundPkg
                : currentForegroundPkg;
        // Unseen keys (issue #14) count as a Back, otherwise Back would loop into the app.
        // A second press of the same button inside its app then opens the target instead.
        boolean backedOut = (lastKeyCode == KeyEvent.KEYCODE_BACK
                && now - lastKeyTime < BACK_OUT_WINDOW_MS)
                || keyFilter.keysUnseenSince(now - BACK_OUT_WINDOW_MS);
        if (appToLaunch.equals(cameFrom) && backedOut
                && now - lastWindowLaunchAt >= LAUNCH_CHAIN_MS) {
            String target = prefs.getTargetPackage();
            if (target == null || target.isEmpty()) {
                if (prefs.isVerboseLogging()) {
                    Log.i(TAG, "windowLaunch skip: back out of " + appToLaunch + ", no target set");
                }
                return;
            }
            launchTarget(target, "Back out of " + appToLaunch + " onto " + brandedPkg
                    + ", going to the target", false);
            return;
        }
        // Nothing to re-assert after a launch that never happened (target uninstalled).
        if (!launchTarget(appToLaunch, reason, false)) return;
        lastWindowLaunchAt = now;
        lastWindowLaunchBranded = brandedPkg;
        // Only the Apps grid gets the grace window. It is the one surface that starts
        // Amazon home by itself, so only there can an arrival be the button rather than
        // the user. Measured 2026-09-15 with Prime Video, Netflix and Disney+ all mapped:
        // every single Amazon home after those three followed a real Home key, so a grace
        // window there did nothing but swallow Home presses, up to three in a row.
        pendingButtonApp = AMAZON_APPS_GRID.equals(brandedPkg) ? appToLaunch : null;
        pendingButtonRelaunches = 0;
        pendingRelaunchAt = 0L;
        // Some branded apps keep launching activities that re-cover the target right
        // after (e.g. Prime: DeepLinkRouting then Landing). Re-assert the target ONLY if
        // that same branded app is what came back to the front, so we win the launch-chain
        // race without yanking the user back if they deliberately navigated elsewhere in
        // the meantime (or if the redirect was already clean and the target is up).
        if (mainHandler != null && brandedPkg != null) {
            // Drop the previous press's re-asserts: they aim at an older branded package
            // and target, and letting both sets run stacks launches on a slow device.
            if (pendingReassert != null) mainHandler.removeCallbacks(pendingReassert);
            pendingReassert = new Runnable() {
                @Override public void run() {
                    if (brandedPkg.equals(currentForegroundPkg)) {
                        launchTarget(appToLaunch, "Redirect re-assert", false);
                    }
                }
            };
            mainHandler.postDelayed(pendingReassert, 700);
            mainHandler.postDelayed(pendingReassert, 1500);
        }
    }

    /** As {@link #handleWindowLaunch} but the slot's action is "go to Amazon home". */
    private void handleWindowAmazon() {
        BootReceiver.onUserAction();
        long now = System.currentTimeMillis();
        if (now - lastHijackAt < HIJACK_DEBOUNCE_MS) return;
        redirectToAmazonHome("Mapped app button to Amazon home");
    }

    /**
     * The app a custom mapping wants opened for this window, or null if no mapping
     * covers it. Same trigger semantics as the two fixed slots, so a button that opens
     * an Amazon app (Live TV, Prime, ...) can point anywhere the user likes.
     */
    private String customAppForWindow(String pkgStr, String clsStr) {
        for (CustomMap m : prefs.getCustomMaps()) {
            if (m.app.isEmpty() || m.window.isEmpty()) continue;
            // A mapping onto its own app would redirect the app to itself; the config
            // screen refuses to create one, and an imported/edited setting can't either.
            if (m.app.equals(pkgStr)) continue;
            if (windowMatches(pkgStr, clsStr, m.window)) return m.app;
        }
        return null;
    }

    /** The app a custom mapping binds to this key code, or null if none does. */
    private String customAppForKey(int keyCode) {
        for (CustomMap m : prefs.getCustomMaps()) {
            if (m.app.isEmpty() || m.keyCode == Prefs.DEFAULT_LAUNCH_KEYCODE) continue;
            if (m.keyCode == keyCode) return m.app;
        }
        return null;
    }

    /**
     * True when the last key we saw was an OK or a Back within
     * {@link #AMAZON_SHELL_NAV_WINDOW_MS}. Those are the only keys a deliberate move
     * through Amazon's home shell can leave behind (Back to leave a settings page, OK to
     * pick a drawer entry). A Home press leaves none, since the firmware intercepts it,
     * so a {@code false} here means the arrival we are looking at was a Home press.
     */
    private boolean isRecentShellNavKey(long now) {
        boolean isNavKey = lastKeyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || lastKeyCode == KeyEvent.KEYCODE_ENTER
                || lastKeyCode == KeyEvent.KEYCODE_BACK;
        return isNavKey && (now - lastKeyTime) < AMAZON_SHELL_NAV_WINDOW_MS;
    }

    /**
     * True if {@code pkg} exposes a Leanback launcher entry, i.e. it is a user-facing
     * Fire TV app (Prime Video, Netflix, ...). Amazon's home-shell components (the
     * launcher, Settings, Quick Settings) have no Leanback entry, so this tells a content
     * app apart from the home shell without hardcoding package names.
     */
    private boolean isLeanbackLaunchable(String pkg) {
        try {
            return getPackageManager().getLeanbackLaunchIntentForPackage(pkg) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * True for a window of Amazon's own UI (launcher screens, Settings, Quick Settings):
     * a {@code com.amazon.} package without a Leanback launcher entry, the same split as
     * in {@link #handleAmazonHomeArrival}. The Appstore counts as an app here, so the
     * Apps button ends a visit like any other app would. So does the HDMI picture, which
     * shares its package with the input switch screens (#13).
     */
    private boolean isShellWindow(String pkg, String cls) {
        if (pkg == null || !pkg.startsWith("com.amazon.") || AMAZON_APPS_GRID.equals(pkg)
                || ShellVisit.isPassthroughClass(cls)) {
            return false;
        }
        if (INPUT_PREFERENCE_PKG.equals(pkg) || INPUT_SWITCH_PKG.equals(pkg)) return true;
        Boolean leanback = leanbackCache.get(pkg);
        if (leanback == null) {
            leanback = isLeanbackLaunchable(pkg);
            leanbackCache.put(pkg, leanback);
        }
        return !leanback;
    }

    /**
     * Whether this window needs the remote's keys, for the "Fix volume or sound problems"
     * option (issue #14). On in the target, our own screens, Amazon home and the rest
     * of Amazon's own UI, and while a button is being learned. Off in any other app, Amazon
     * apps with a Leanback entry and the HDMI picture included. Decor, containers, the
     * long-press panel and the Appstore leave it as it is.
     */
    private KeyFilterGate.Need keyNeedForWindow(String pkg, String cls) {
        KeyFilterGate.Need byPkg = keyNeedForPackage(pkg);
        if (byPkg != KeyFilterGate.Need.KEEP || pkg == null) return byPkg;
        if (isSystemDecorPkg(pkg) || isLongPressPanel(pkg, cls) || AMAZON_APPS_GRID.equals(pkg)
                || !isRealContentClass(cls)) {
            return KeyFilterGate.Need.KEEP;
        }
        return isShellWindow(pkg, cls) ? KeyFilterGate.Need.ON : KeyFilterGate.Need.OFF;
    }

    /** The windows that need keys whatever their class: ON for those, else KEEP. */
    private KeyFilterGate.Need keyNeedForPackage(String pkg) {
        if (isLearning()) {
            return KeyFilterGate.Need.ON;
        }
        if (pkg != null && (pkg.equals(getPackageName()) || isAmazonHomePackage(pkg)
                || pkg.equals(prefs.getTargetPackage()))) {
            return KeyFilterGate.Need.ON;
        }
        return KeyFilterGate.Need.KEEP;
    }

    /** Log screen: the "Fix volume or sound problems" switch changed. */
    static void onKeyFilterOptionChanged() {
        HijackService svc = sInstance;
        if (svc != null && svc.keyFilter != null) svc.keyFilter.onOptionChanged();
    }

    /** Hands a window that newly came to the front, other than Amazon home, to the visit. */
    private void onVisitWindow(String pkg, String cls) {
        ShellVisit.Kind kind = ShellVisit.isPassthroughClass(cls) ? ShellVisit.Kind.PASSTHROUGH
                : isShellWindow(pkg, cls) ? ShellVisit.Kind.SHELL : ShellVisit.Kind.CONTENT;
        String prev = previousForegroundPkg;
        String reason = visit.reason();
        ShellVisit.Change change = visit.onWindow(kind, prev,
                isShellWindow(prev, previousForegroundCls), prefs.getTargetPackage(),
                lastKeyCode, lastKeyTime, System.currentTimeMillis());
        if (change == ShellVisit.Change.STARTED) {
            Log.i(TAG, "Amazon UI visit started: " + visit.reason() + " (" + cls + ")");
        } else if (change == ShellVisit.Change.ENDED) {
            Log.i(TAG, "Amazon UI visit ended (" + reason + "): " + pkg + " came to the front");
        }
    }

    /**
     * Sends the user to Amazon home by dispatching a system-level
     * Home press ({@code GLOBAL_ACTION_HOME}). Sets the long-press
     * bypass window so the upcoming Amazon-home WSE doesn't trigger
     * our auto-hijack right back into the target, and pre-arms the
     * Home-tab capture so the launcher's focus event can land bounds
     * without waiting for the WSE. Used to honour the long-press-
     * Home-from-target gesture.
     *
     * GLOBAL_ACTION_HOME is preferred over starting the home activity
     * directly because the latter surfaces the launcher with whatever
     * tab the previous Amazon-home visit ended on, which breaks our
     * Back/OK-on-Home-tab return-to-target gesture.
     */
    private void redirectToAmazonHome(String reason) {
        bypassUntil = System.currentTimeMillis() + LONGPRESS_REDIRECT_BYPASS_MS;
        pendingHomeTabCapture = true;
        // Asking for Amazon home outranks a button launch still in its grace window, and
        // a loading screen for that launch must not cover the Amazon home asked for.
        pendingButtonApp = null;
        endAlarmLaunch();
        cancelMask();
        // The user asked for Amazon home, so the focus inference must not pull them back.
        visit.begin(null, reason, System.currentTimeMillis());
        // Its Home message is ours, and no launch for an earlier press may follow it.
        homePress.onOwnHomeAction(System.currentTimeMillis());
        cancelPressLaunch();
        boolean ok = performGlobalAction(GLOBAL_ACTION_HOME);
        Log.i(TAG, reason + ". Dispatched GLOBAL_ACTION_HOME ok=" + ok);
    }

    /**
     * Key-event entry point. Dispatches to four concerns:
     *  - {@link #trackKeyState} stores the last key for downstream
     *    disambiguators (QS / double-press).
     *  - {@link #handleMenuKey} schedules the Menu long-press shortcut.
     *  - Opportunistic Home-tab capture, when one is still pending.
     *  - {@link #tryBackOrCenterHijack} fires the Back/OK-on-Home-tab
     *    return-to-target gesture.
     *
     * We deliberately do NOT consume Back when the target is in
     * front. Many launchers (LtvLauncher, FLauncher) draw overflow
     * menus and sub-screens inside the same activity with no extra
     * windows, so we can't tell from outside whether a Back closes
     * a menu (wanted) or exits the launcher (handled by the auto-
     * hijack on the resulting Amazon-home arrival).
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int keyCode = event.getKeyCode();
        boolean isDown = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean isUp = event.getAction() == KeyEvent.ACTION_UP;

        if (isDown) {
            BootReceiver.onUserAction();
            trackKeyState(keyCode);
        }
        keyFilter.onKey(event);

        // Learn mode: the config screen asked us to capture the next assignable
        // key so the user can bind it as the launch key (same-process handoff).
        // While waiting we also swallow the navigation keys (d-pad, OK, Menu,
        // Home) so the config UI can't move focus or activate anything mid-learn.
        // Back is deliberately left alone so the row's own handler can cancel.
        if (sLearnListener != null && isDown) {
            if (event.getRepeatCount() == 0 && isAssignableKey(keyCode)) {
                final KeyLearnListener learn = sLearnListener;
                sLearnListener = null;
                final int captured = keyCode;
                mainHandler.post(new Runnable() {
                    @Override public void run() { learn.onKeyLearned(captured); }
                });
                consumedDownKey = keyCode;
                return true;
            }
            if (keyCode != KeyEvent.KEYCODE_BACK) {
                consumedDownKey = keyCode; // swallow the paired UP as well
                return true;
            }
        }

        // Capture the swallow decision BEFORE handleMenuKey, whose UP
        // branch clears the pending Menu state.
        boolean swallowMenu = keyCode == KeyEvent.KEYCODE_MENU && menuLongPressFired;
        handleMenuKey(event, keyCode);
        if (swallowMenu) {
            // The long-press shortcut already opened our config screen.
            // Swallow the remaining repeat DOWNs and the trailing UP of
            // this Menu press so the launcher underneath doesn't also
            // fire its own Menu action.
            if (isUp) menuLongPressFired = false;
            return true;
        }

        if (prefs.isVerboseLogging() && isDown) {
            Log.i(TAG, "verbose key code=" + keyCode
                    + " amazonHome=" + onAmazonHomeActivity);
            logFocusedNode("key:" + keyCode);
        }
        if (isDown && pendingHomeTabCapture) {
            // Opportunistic capture: when the launcher's WSE is
            // delayed and no focus event fires either, the cache
            // stays null. Reading the current focus on each key
            // DOWN gives us another chance to land the bounds.
            tryCaptureFromCurrentFocus();
        }

        if (!isDown) {
            // Swallow the UP that pairs with a DOWN we consumed, so the
            // app the hijack just foregrounded doesn't receive a torn
            // (UP-without-DOWN) Back/OK event.
            if (keyCode == consumedDownKey) {
                consumedDownKey = -1;
                return true;
            }
            return false;
        }

        // Custom launch key: a user-assigned button opens the target directly.
        // It never routes through Home, so no app-switch lock and no FOS7 mask.
        // Re-assignment uses OK on the config box (handled by the learn hook
        // above, which swallows keys), so the bound key does not need to be
        // suppressed on our own screen; it just launches everywhere.
        int launchKey = prefs.getLaunchKeycode();
        if (prefs.isLaunchKeyEnabled()
                && launchKey != Prefs.DEFAULT_LAUNCH_KEYCODE && keyCode == launchKey
                && event.getRepeatCount() == 0) {
            String launchKeyTarget = prefs.getTargetPackage();
            if (launchKeyTarget != null && !launchKeyTarget.isEmpty()
                    && !launchKeyTarget.equals(getPackageName())) {
                launchTarget(launchKeyTarget, "Launch key " + keyCode, false);
                consumedDownKey = keyCode;
                return true;
            }
        }

        // Amazon-home key: reaches the stock Amazon launcher, arming the bypass
        // so our own Home redirect doesn't send it straight back to the target.
        int amazonKey = prefs.getAmazonKeycode();
        if (prefs.isLaunchKeyEnabled()
                && amazonKey != Prefs.DEFAULT_LAUNCH_KEYCODE && keyCode == amazonKey
                && event.getRepeatCount() == 0) {
            redirectToAmazonHome("Amazon key " + keyCode);
            consumedDownKey = keyCode;
            return true;
        }

        // Custom mappings: the same instant path, but each one opens its own app.
        // Swallowed only when the app really started, so a key bound to a since-removed
        // app keeps working as whatever the system makes of it.
        if (prefs.isLaunchKeyEnabled() && event.getRepeatCount() == 0) {
            String customApp = customAppForKey(keyCode);
            if (customApp != null
                    && launchTarget(customApp, "Custom key " + keyCode, false)) {
                consumedDownKey = keyCode;
                return true;
            }
        }

        boolean consumed = tryBackOrCenterHijack(keyCode);
        // OK, Back or Input inside Amazon's UI: keeps the focus inference quiet for a moment,
        // and OK or Input opens a visit if none runs (Amazon's menu, reached without an
        // escape). The Input key in an app is only seen while this service reads the keys
        // of the app in front, see ShellVisit.isInputKey.
        if (!consumed && event.getRepeatCount() == 0
                && (onAmazonHomeActivity
                    || isShellWindow(currentForegroundPkg, currentForegroundCls))
                && visit.onShellKey(keyCode, System.currentTimeMillis())) {
            Log.i(TAG, "Amazon UI visit started: " + visit.reason());
        }
        // Arm the UP-swallow only for a consumed DOWN; clear otherwise so
        // a stale value (e.g. if a paired UP was ever lost) can't swallow
        // an unrelated later key's UP. The matching UP has no intervening
        // DOWN, so this is safe.
        consumedDownKey = consumed ? keyCode : -1;
        return consumed;
    }

    /**
     * Updates the key-state trackers used by other parts of the
     * service. lastKeyCode + lastKeyTime feed the QS disambiguator
     * (recent-OK vs. real long-press Home) and the auto-hijack
     * double-press detector. dpadDrivenFocusPending feeds the
     * focus-based Home-press inference.
     */
    private void trackKeyState(int keyCode) {
        lastKeyTime = System.currentTimeMillis();
        lastKeyCode = keyCode;
        homePress.onKey();
        alarmLaunch.onKey();
        if (isDpadNavKey(keyCode)) {
            dpadDrivenFocusPending = true;
        }
    }

    /**
     * Menu long-press scheduling. Fires on threshold (not on release)
     * so the shortcut feels responsive. The pending Runnable is
     * canceled when Menu UPs before the threshold passes.
     */
    private void handleMenuKey(KeyEvent event, int keyCode) {
        if (keyCode != KeyEvent.KEYCODE_MENU) return;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            scheduleMenuLongPress();
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            cancelMenuLongPress();
        }
    }

    /**
     * Back/OK on the Amazon-home Home tab → launch target. Other
     * focused elements (other tabs, content tiles) are deliberately
     * not intercepted. Returns true iff we consumed the event.
     */
    private boolean tryBackOrCenterHijack(int keyCode) {
        boolean isBack = keyCode == KeyEvent.KEYCODE_BACK;
        boolean isCenter = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER;
        if (!isBack && !isCenter) return false;
        if (!prefs.isHijackEnabled()) return false;

        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty() || target.equals(getPackageName())) return false;

        // Asked live: the target can cover Amazon home while that is still the tracked window,
        // and then this key belongs to the target.
        String front = currentForegroundPackage();
        correctFront(front);
        if (!AMAZON_LAUNCHER.equals(front) || !isHomeTabFocused()) return false;

        // launchTarget arms lastHijackAt on success, so a TYPE_VIEW_FOCUSED
        // event firing right after this Back/OK (e.g. the Amazon launcher
        // re-focusing its Home tab during the transition) is debounced and
        // doesn't also trigger the focus-based inference (double-launch).
        String reason = isBack ? "Back on Home tab" : "OK on Home tab";
        return launchTarget(target, reason);
    }

    /**
     * Resolves the target package to a launchable Intent and starts it.
     *
     * Two flag choices that matter here:
     *  - FLAG_ACTIVITY_NEW_TASK only (no CLEAR_TOP) so that an already
     *    running instance of the target is brought to the front rather
     *    than re-created. Avoids unnecessary "loading" screens when the
     *    user repeatedly hops between the launcher and other apps.
     *  - CATEGORY_HOME (added if the target advertises it) makes the
     *    target act as the system home activity from this call onwards.
     *    Effect: pressing Back inside the target stops there instead of
     *    falling back through the activity stack into the Amazon launcher
     *    again, which would otherwise create a back-and-forth loop.
     */
    private boolean launchTarget(String target, String reasonForLog) {
        return launchTarget(target, reasonForLog, true);
    }

    /**
     * @param withMask whether a launch Fire OS 7 holds back gets the masking overlay. Key-code shortcuts
     *   and the first launch of a mapped app button pass {@code false}: no Home press,
     *   no app-switch lock, nothing to cover. A relaunch of a button app after Amazon
     *   home covered it passes {@code true}, since that start can be held like a Home
     *   redirect.
     */
    private boolean launchTarget(String target, String reasonForLog, boolean withMask) {
        return launchTarget(target, reasonForLog, withMask, Start.NORMAL);
    }

    /** What a launch is for. Only matters on Fire OS 7. */
    private enum Start {
        NORMAL,
        /** The second launch for the same Home press. There is no third one. */
        AGAIN,
        /** After a boot. Fire OS only holds that launch if Home was pressed just before. */
        BOOT,
    }

    /**
     * On Fire OS 7 the launch goes through an alarm if the system may hold it, see
     * {@link AlarmStarter}. {@link AlarmLaunch} watches whether the app comes up.
     */
    private boolean launchTarget(String target, String reasonForLog, boolean withMask,
                                 Start how) {
        // The configured target opens on its home page. A mapped button's app opens on its
        // launcher entry, since the button opens an app and not a home screen. If the
        // package declares a home activity, the launch carries CATEGORY_HOME so
        // back-stack handling treats it as such.
        boolean asTarget = target.equals(prefs.getTargetPackage());
        boolean alarmReady = isAlarmStartReady();
        // Too late for this launch, but not for the next one.
        if (!alarmReady) AlarmStarter.syncSetting(this, prefs, true);
        long sinceHome = sinceHome(how);
        boolean viaAlarm = AlarmLaunch.wanted(alarmReady, sinceHome);
        endAlarmLaunch();
        try {
            if (viaAlarm) {
                Intent intent = TargetIntents.intentFor(this, target, asTarget, true);
                viaAlarm = intent != null && alarmStarter.send(intent);
            }
            if (!viaAlarm && !TargetIntents.start(this, target, asTarget, true)) {
                Log.w(TAG, "Target package not installed or not launchable: " + target);
                return false;
            }
            // Do NOT clear cachedHomeTabBounds here. Amazon home can
            // resurface without firing a fresh HomeActivity_vNext WSE
            // (e.g. when Fire OS resumes it from the back stack after
            // the user backs out of the target), and clearing the
            // cache would strand the user on Amazon home with no
            // working Back/OK return because isHomeTabFocused()
            // requires the bounds to be set. The launcher layout is
            // stable between sessions; if it really changes, the next
            // WSE-triggered capture overwrites the cache anyway.
            pendingHomeTabCapture = false;
            // Arm the double-launch debounce centrally for every launch
            // path (auto-hijack, Back/OK, focus inference, wake) so a
            // near-simultaneous WSE / focus event is suppressed and no
            // caller can forget to set it.
            long now = System.currentTimeMillis();
            if (now - lastHijackAt >= HomePress.LEGACY_ROW_MS) homePress.endLegacyRow();
            lastHijackAt = now;
            lastLaunchedPkg = target;
            // BOOT_COMPLETED holds back once the service has started the target.
            if (asTarget) BootReceiver.BOOT.onTargetLaunched(SystemClock.elapsedRealtime());
            // Clear any active long-press bypass window. We've just
            // explicitly taken the user back into the target, so the
            // "stay on Amazon home" intent from a prior long-press is
            // over. Without this clear, a subsequent Back inside the
            // target (which may exit it back to Amazon home) would
            // hit the still-active bypass and strand the user there.
            bypassUntil = 0L;
            // Launching anything else ends a button launch's grace window, otherwise that
            // window could pull the earlier app back over this one.
            if (pendingButtonApp != null && !pendingButtonApp.equals(target)) {
                pendingButtonApp = null;
            }
            String visitReason = visit.reason();
            if (visit.end()) {
                Log.i(TAG, "Amazon UI visit ended (" + visitReason + "): launching " + target);
            }
            Log.i(TAG, reasonForLog + ". Launched " + target
                    + (viaAlarm ? " through an alarm" : ""));
            if (viaAlarm) {
                // Nothing holds this launch, whatever an earlier one was waiting for.
                cancelMask();
                watchAlarmLaunch(target, asTarget && withMask && how == Start.NORMAL);
            }
            if (MASK_SUPPORTED) {
                timedPkg = target;
                timedLaunchAt = lastHijackAt;
                timedEmptyWindow = false;
            }
            if (withMask && AlarmLaunch.mayBeHeld(alarmReady, viaAlarm, sinceHome)) {
                armMask(target);
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch " + target, e);
            return false;
        }
    }

    /**
     * The Appstore is starting an app for another branded button (Disney+), not opening
     * the Apps grid. Its first bare venezia window already ran the Apps button's slot
     * (2026-11-17: the bound app came up, then a re-assert started it again 0.7 s later).
     * Drop the re-assert and the grace window so the store's app can come up. The app
     * the slot launched stays in front until then.
     */
    private void dropAppsButtonLaunch() {
        if (!AMAZON_APPS_GRID.equals(lastWindowLaunchBranded)
                || System.currentTimeMillis() - lastWindowLaunchAt >= BUTTON_LAUNCH_GRACE_MS) {
            return;
        }
        if (pendingReassert != null && mainHandler != null) {
            mainHandler.removeCallbacks(pendingReassert);
        }
        pendingReassert = null;
        pendingButtonApp = null;
        lastWindowLaunchBranded = null;
        Log.i(TAG, "Appstore is starting another app, dropped the Apps button launch");
    }

    /** Title of the window with this id, or null. Verbose logging only. */
    private CharSequence windowTitle(int windowId) {
        if (android.os.Build.VERSION.SDK_INT < 24) return null;
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) return null;
        CharSequence title = null;
        for (android.view.accessibility.AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            if (title == null && win.getId() == windowId) title = win.getTitle();
            win.recycle();
        }
        return title;
    }

    /**
     * Walks the live window stack and returns the package of the
     * topmost {@link android.view.accessibility.AccessibilityWindowInfo#TYPE_APPLICATION TYPE_APPLICATION}
     * window that is NOT Quick-Settings. Used as a fallback for
     * detecting "what was foreground before the long-press triggered
     * the QS overlay" when our cached previousForegroundPkg is null
     * (service just started) or stale (QS overlay appeared without an
     * intervening activity change).
     *
     * Requires {@code flagRetrieveInteractiveWindows} in the
     * accessibility config so getWindows() returns the full stack.
     */
    private String findUnderlyingAppPkg() {
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = getWindows();
        if (windows == null) return null;
        for (android.view.accessibility.AccessibilityWindowInfo win : windows) {
            if (win == null) continue;
            try {
                if (win.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = win.getRoot();
                if (root == null) continue;
                try {
                    CharSequence pkg = root.getPackageName();
                    if (pkg == null) continue;
                    String pkgStr = pkg.toString();
                    // Skip the long-press panel itself; we want the app underneath it.
                    // Matched by PACKAGE on purpose: a window root node reports a View
                    // class (android.widget.FrameLayout, ...), never the activity, so an
                    // activity-level test could never match here. Skipping all of
                    // com.amazon.tv.settings.v2 also means a long-press while genuinely
                    // inside Settings falls back to the app before it, which is the same
                    // treatment the Fire OS 8 panel has always had.
                    if (QUICKSETTINGS_PKG.equals(pkgStr) || AMAZON_SETTINGS_PKG.equals(pkgStr)) {
                        continue;
                    }
                    return pkgStr;
                } finally {
                    root.recycle();
                }
            } finally {
                win.recycle();
            }
        }
        return null;
    }

    /**
     * Live query for the package of the currently active window.
     * Returns null if the system does not let us see the window or
     * there is no active window. Requires canRetrieveWindowContent
     * in the accessibility config.
     */
    private String currentForegroundPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        try {
            CharSequence pkg = root.getPackageName();
            return pkg != null ? pkg.toString() : null;
        } finally {
            root.recycle();
        }
    }

    /**
     * Takes Amazon home back as the tracked window when a query found another app in front.
     * Its window event can come after the one of the launcher that covers it, and then it
     * stayed tracked (8 of 26 Home presses on a TV, 2026-12-30).
     *
     * @param front what {@link #currentForegroundPackage} returned
     */
    private void correctFront(String front) {
        if (!isAmazonHomeTracked() || !isAppInFront(front)) return;
        // Same state as if that app had sent its window event now. Its class is only known
        // if it was the window before.
        String cls = front.equals(previousForegroundPkg) ? previousForegroundCls : null;
        previousForegroundPkg = currentForegroundPkg;
        previousForegroundCls = currentForegroundCls;
        currentForegroundPkg = front;
        currentForegroundCls = cls;
        onAmazonHomeActivity = false;
    }

    /** Whether a query found something other than Amazon's launcher in front. */
    private boolean isAppInFront(String front) {
        return front != null && !isAmazonHomePackage(front) && !isSystemDecorPkg(front);
    }

    /** Whether the window events say that Amazon's launcher is in front. */
    private boolean isAmazonHomeTracked() {
        return onAmazonHomeActivity || isAmazonHomePackage(currentForegroundPkg);
    }

    /**
     * Convenience wrapper around {@link #currentForegroundPackage}.
     * Used as a fallback when the cached foreground tracker is out
     * of date.
     */
    private boolean isCurrentlyOnAmazonLauncher() {
        return AMAZON_LAUNCHER.equals(currentForegroundPackage());
    }

    /** What one walk of the active window found. See {@link #scanForSection}. */
    private static final class SectionScan {
        /**
         * Keep walking past the first marker, so the counts and the id sample below cover
         * the whole tree. Set whenever verbose logging is on, because that sample is the
         * only way to see what a launcher we have no markers for calls its own tabs.
         */
        final boolean full;
        int section = SECTION_UNKNOWN;
        String pkg;
        int nodes;
        int withViewId;
        /**
         * Distinct view ids, in the order first seen. A set rather than a list: the
         * launcher reports the same tile id once per tile on screen, and twenty copies of
         * it used to fill the sample before the walk ever reached the navigation bar.
         */
        final java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<String>();
        /**
         * View id of the node that holds input focus, first one wins. The launcher marks
         * its active tab that way, so this says which SECTION of a screen is open where
         * the set of tabs alone cannot: the Live hub and the home screen carry the same
         * nav bar and differ only in which tab is focused. Diagnosis only so far.
         */
        String focusedId;
        SectionScan(boolean full) { this.full = full; }
    }

    /**
     * Which screen the Amazon launcher is showing right now, from the view ids in its
     * live node tree. See {@link #APPS_SECTION_VIEW_IDS} for what is matched and why.
     *
     * {@code full} decides whether the walk stops at the first section marker, which is
     * all the redirect itself needs, or covers the whole tree and collects the distinct
     * ids for the log. The first marker found wins either way, so the section does not
     * depend on which mode ran.
     *
     * Returns null only when the system hands us no window at all, and leaves the section
     * {@link #SECTION_UNKNOWN} when the tree is not up yet or this launcher build carries
     * none of our markers. Callers have to keep working in both cases. A walk that throws
     * part way still returns what it had by then, because a node can go stale mid-walk
     * while the launcher is still building its tree.
     */
    private SectionScan scanActiveWindow(boolean full) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        SectionScan scan = new SectionScan(full);
        try {
            CharSequence pkg = root.getPackageName();
            scan.pkg = pkg != null ? pkg.toString() : null;
            scanForSection(root, 0, scan);
        } catch (Exception ignored) {
            // A partial answer beats none.
        } finally {
            root.recycle();
        }
        return scan;
    }

    /** Depth-first hunt for a section marker, see {@link #scanActiveWindow}. */
    private void scanForSection(AccessibilityNodeInfo node, int depth, SectionScan scan) {
        if (node == null || depth > SECTION_SCAN_MAX_DEPTH) return;
        scan.nodes++;
        // Empty counts as no id at all. Some launchers hand out "" for every node instead
        // of null (measured 2026-09-15: 47 of 49 nodes), which used to count as an id and
        // then collapse to one blank entry in the set, so the log read "47 ids" next to an
        // empty sample. No effect on the matching, since "" starts with no prefix.
        CharSequence rawId = node.getViewIdResourceName();
        if (rawId != null && rawId.length() > 0) {
            scan.withViewId++;
            if (scan.full && scan.ids.size() < SECTION_ID_SAMPLE_MAX) {
                scan.ids.add(rawId.toString());
            }
            if (scan.section == SECTION_UNKNOWN) {
                scan.section = sectionForViewId(rawId.toString());
            }
            if (scan.focusedId == null && node.isFocused()) {
                scan.focusedId = rawId.toString();
            }
        }
        if (!scan.full && scan.section != SECTION_UNKNOWN) return;
        int children = node.getChildCount();
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                scanForSection(child, depth + 1, scan);
            } finally {
                child.recycle();
            }
            if (!scan.full && scan.section != SECTION_UNKNOWN) return;
        }
    }

    /** The section a single view id names, or {@link #SECTION_UNKNOWN} for any other. */
    private static int sectionForViewId(String viewId) {
        // Compose test tags arrive bare ("nav-tab-apps_for_you_tab"), real View ids fully
        // qualified ("com.amazon.tv.launcher:id/nav_container"). Compare on the part after
        // the last slash so one prefix covers both shapes.
        int slash = viewId.lastIndexOf('/');
        String id = slash >= 0 ? viewId.substring(slash + 1) : viewId;
        for (String p : APPS_SECTION_VIEW_IDS) {
            if (id.startsWith(p)) return SECTION_APPS;
        }
        for (String p : HOME_SECTION_VIEW_IDS) {
            if (id.startsWith(p)) return SECTION_HOME;
        }
        return SECTION_UNKNOWN;
    }

    /**
     * True when a view id names one of the Apps screen's tabs. The Apps screen puts its
     * first tab exactly where the home screen has its Home tab. The Home-tab checks go by
     * position and need this to tell the two apart.
     */
    private static boolean isAppsTabViewId(CharSequence viewId) {
        return viewId != null && viewId.length() > 0
                && sectionForViewId(viewId.toString()) == SECTION_APPS;
    }

    /**
     * True when a focus at the Home tab position belongs to the Apps screen. Either the
     * focused node's id names an Apps tab, or the Apps grid came up moments ago with no
     * other app in front since. The second test does not depend on which node the
     * launcher reports as focused. It covers the case measured on 2026-09-22, a focus
     * event 3.1 s after the grid, even if that node carried no id.
     */
    private boolean focusIsOnAppsScreen(CharSequence viewId) {
        if (isAppsTabViewId(viewId)) return true;
        return System.currentTimeMillis() - lastAppsGridAt < APPS_SECTION_TRUST_MS;
    }

    /** View id prefixes of the launcher's Home tab, the one the Back/OK gesture acts on. */
    private static final String[] HOME_TAB_VIEW_IDS = {
            "nav-tab-movies_and_tv_home",
            // Same tab in the reduced bar without Amazon's services.
            "nav-tab-offline_home",
    };

    /** True when a view id names the launcher's Home tab. */
    private static boolean isHomeTabViewId(String viewId) {
        int slash = viewId.lastIndexOf('/');
        String id = slash >= 0 ? viewId.substring(slash + 1) : viewId;
        for (String p : HOME_TAB_VIEW_IDS) {
            if (id.startsWith(p)) return true;
        }
        return false;
    }

    /**
     * View id of the first focused node in the active window that carries one, or null.
     * Amazon's Compose launcher marks its active tab this way, while findFocus only
     * returns the full-screen host view. A node that is focused but has no id is walked
     * past, since the host view itself counts as focused.
     */
    private String focusedViewId() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        try {
            return findFocusedViewId(root, 0);
        } catch (Exception e) {
            // A node can go stale mid-walk while the launcher is redrawing.
            return null;
        } finally {
            root.recycle();
        }
    }

    /** Depth-first search for {@link #focusedViewId}. */
    private String findFocusedViewId(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > SECTION_SCAN_MAX_DEPTH) return null;
        if (node.isFocused()) {
            CharSequence id = node.getViewIdResourceName();
            if (id != null && id.length() > 0) return id.toString();
        }
        int children = node.getChildCount();
        for (int i = 0; i < children; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                String found = findFocusedViewId(child, depth + 1);
                if (found != null) return found;
            } finally {
                child.recycle();
            }
        }
        return null;
    }

    /** Log-friendly name for a {@link #scanActiveWindow} section result. */
    private static String sectionName(int section) {
        if (section == SECTION_APPS) return "apps";
        if (section == SECTION_HOME) return "home";
        return "unknown";
    }

    /** How long after service start {@link #logSectionProbe} looks at the screen. */
    private static final long SECTION_PROBE_DELAY_MS = 1_200L;
    /**
     * Cap on how many DISTINCT view ids a log line carries. Generous, because the point of
     * the sample is to show the navigation bar of a launcher we have no markers for, and
     * duplicates no longer eat the budget. One logcat message holds about 4000 bytes.
     */
    private static final int SECTION_ID_SAMPLE_MAX = 40;

    /**
     * Writes one line saying whether view ids reach us on this device at all, and what
     * {@link #scanActiveWindow} makes of whatever is on screen at service start.
     *
     * Verbose only, and the walk is skipped with it off. What it answers, whether this
     * device hands us view ids at all, is the first thing to establish when a report says
     * the Apps button opens the wrong thing, and asking for verbose logging is part of
     * that conversation anyway. Every Amazon-home arrival logs the same sample, so a
     * tester who presses Home and Apps does not need to restart the service for this.
     *
     * Whatever happens to be on screen at service start is usually not Amazon's, so the
     * ids are withheld there (see {@link #shellIdSample}). The counts still answer the
     * question that matters, since {@code withViewId=0} says this device hands out no
     * view ids no matter which app is in front.
     */
    private void logSectionProbe() {
        if (prefs == null || !prefs.isVerboseLogging()) return;
        SectionScan scan = scanActiveWindow(true);
        if (scan == null) {
            Log.i(TAG, "Section probe: no active window");
            return;
        }
        Log.i(TAG, "Section probe: pkg=" + scan.pkg
                + " nodes=" + scan.nodes + " withViewId=" + scan.withViewId
                + " section=" + sectionName(scan.section)
                + " focus=" + shellFocus(scan)
                + " ids=[" + shellIdSample(scan) + "]");
    }

    /**
     * How long after an Amazon-home arrival {@link #scheduleSettledScan} looks again. The
     * arrival fires while the launcher is still drawing, and its navigation bar is not in
     * the tree yet (measured 2026-09-15: a Home press showed six content ids and no nav
     * entry at all). Long enough for the bar to appear, short enough that the user has
     * probably not moved on yet.
     */
    private static final long SECTION_SETTLED_SCAN_MS = 700L;

    /** The pending settled scan, so a burst of arrivals logs once instead of three times. */
    private Runnable settledScanRunnable = null;

    /**
     * Logs what the launcher looks like once it has finished drawing. Diagnosis only:
     * nothing here feeds a decision, since by the time it runs the redirect is long made.
     * It earns its place because the navigation bar is the one spot where a launcher names
     * its own sections, and a device we cannot read ourselves has to tell us through a log.
     */
    private void scheduleSettledScan() {
        if (mainHandler == null) return;
        if (settledScanRunnable != null) mainHandler.removeCallbacks(settledScanRunnable);
        settledScanRunnable = new Runnable() {
            @Override
            public void run() {
                settledScanRunnable = null;
                if (prefs == null || !prefs.isVerboseLogging()) return;
                SectionScan scan = scanActiveWindow(true);
                if (scan == null) {
                    Log.i(TAG, "Amazon home settled: no active window");
                    return;
                }
                Log.i(TAG, "Amazon home settled: pkg=" + scan.pkg
                        + " nodes=" + scan.nodes + " withViewId=" + scan.withViewId
                        + " section=" + sectionName(scan.section)
                        + " focus=" + shellFocus(scan)
                        + " ids=[" + shellIdSample(scan) + "]");
            }
        };
        mainHandler.postDelayed(settledScanRunnable, SECTION_SETTLED_SCAN_MS);
    }

    /** The focused view id, for Amazon's own shell only. See {@link #shellIdSample}. */
    private static String shellFocus(SectionScan scan) {
        if (scan == null) return "none";
        if (!AMAZON_LAUNCHER.equals(scan.pkg) && !KIDS_LAUNCHER.equals(scan.pkg)) {
            return "skipped";
        }
        return scan.focusedId == null ? "none" : scan.focusedId;
    }

    /**
     * The id sample, but written out for Amazon's own shell only. Any other package means
     * we redirected before the scan ran, and that app's full id list would bury the line
     * worth reading and put its internals into a log the reporter pastes in public
     * (measured 2026-09-15: a file manager contributed 97 of them).
     */
    private static String shellIdSample(SectionScan scan) {
        if (scan == null) return "";
        if (!AMAZON_LAUNCHER.equals(scan.pkg) && !KIDS_LAUNCHER.equals(scan.pkg)) {
            return "not Amazon's shell, skipped";
        }
        return idSample(scan);
    }

    /** The distinct view ids of a scan as one space-separated line for the log. */
    private static String idSample(SectionScan scan) {
        if (scan == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : scan.ids) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(id);
        }
        return sb.toString();
    }

    /**
     * Runs whatever slot is bound to the Apps button, standing in for the window handler
     * when venezia sent no window for the press. Returns true when a slot took the press.
     *
     * A slot set to "go to Amazon home" needs no action, because venezia has already put
     * us there; reporting it as taken is what keeps the Home redirect off it.
     */
    private boolean dispatchAppsSlot() {
        if (windowMatches(AMAZON_APPS_GRID, null, prefs.getLaunchWindow())) {
            handleWindowLaunch(AMAZON_APPS_GRID);
            return true;
        }
        if (windowMatches(AMAZON_APPS_GRID, null, prefs.getAmazonWindow())) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Apps slot points at Amazon home, already there");
            }
            return true;
        }
        String customApp = customAppForWindow(AMAZON_APPS_GRID, null);
        if (customApp != null) {
            handleWindowLaunch(AMAZON_APPS_GRID, customApp, "Redirect from custom button");
            return true;
        }
        return false;
    }

    /**
     * Returns true when the focused node's screen bounds match the
     * Home tab bounds we captured the last time Amazon home was
     * freshly foregrounded with default focus.
     *
     * Returns false (and the Back/OK intercept stays silent) whenever
     * the cache is empty. E.g. on the very first Amazon home visit
     * after install / service restart, or after a hijack invalidated
     * the cache.
     */
    private boolean isHomeTabFocused() {
        // Amazon's Compose launcher reports only its full-screen host view as input focus
        // (measured 2026-09-22 on Fire OS 8.1.8.2). The Home tab bounds rarely get cached
        // there either. The position check below therefore never matched. The gesture did
        // nothing. The launcher does mark its active tab as focused, with an id that names
        // it.
        String focusedId = focusedViewId();
        if (focusedId != null) {
            boolean home = isHomeTabViewId(focusedId);
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "Back/OK on Amazon home: focused " + focusedId
                        + (home ? " is" : " is not") + " the Home tab");
            }
            return home;
        }
        android.graphics.Rect cached = cachedHomeTabBounds;
        if (cached == null) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null) focused = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            if (focused == null) return false;
            try {
                // Same position trap as in maybeInferHomePress. OK on the Apps screen's
                // "For you" tab has to select it instead of leaving for the launcher.
                if (focusIsOnAppsScreen(focused.getViewIdResourceName())) return false;
                android.graphics.Rect b = new android.graphics.Rect();
                focused.getBoundsInScreen(b);
                return Math.abs(b.centerX() - cached.centerX()) <= TAB_MATCH_TOLERANCE_PX
                        && Math.abs(b.centerY() - cached.centerY()) <= TAB_MATCH_TOLERANCE_PX;
            } finally {
                focused.recycle();
            }
        } finally {
            root.recycle();
        }
    }

    /**
     * TYPE_VIEW_FOCUSED handler. Does two things:
     *
     *  1. Bounds capture: when we're still waiting for a Home-tab
     *     capture inside the Amazon launcher, store the focused
     *     node's bounds (overwriting any previous cache value so the
     *     most recent arrival wins).
     *
     *  2. Home-press inference: Fire OS intercepts KEYCODE_HOME at
     *     firmware level so we never see the key event, but if the
     *     user presses Home while already on Amazon home with a
     *     non-default tab selected, focus jumps back to the Home tab.
     *     That focus jump is a strong proxy for a Home press: if it
     *     happens without any recent d-pad navigation, treat it as
     *     the user asking for the target launcher.
     *
     * Known limitation: when the user has navigated Down from the
     * top tab row into a content row, the launcher's OS-level focus
     * stays pinned on the Home-tab container while content selection
     * moves internally (Amazon's launcher uses a non-focus selection
     * mechanism for content). A Home press in that state generates
     * no accessibility event at all (verified by subscribing to
     * typeAllMask: no focus, no WSE, no selected, no scrolled, no
     * content-change attributable to the Home press). The inference
     * cannot help there. Workaround for the user: press Back instead
     * (Back fires our isHomeTabFocused() path because OS focus is on
     * the Home tab container) or use long-press Home.
     */
    private void handleFocusEvent(AccessibilityEvent event) {
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !AMAZON_LAUNCHER.equals(pkg.toString())) return;

        // Consume the d-pad-attribution flag exactly once per launcher
        // focus event. The d-pad press that caused this event (if any)
        // is now "spent"; subsequent focus events without a fresh
        // d-pad press cannot be attributed to navigation.
        boolean wasDpadDriven = dpadDrivenFocusPending;
        dpadDrivenFocusPending = false;

        AccessibilityNodeInfo src = event.getSource();
        if (src == null) {
            if (pendingHomeTabCapture && prefs.isVerboseLogging()) {
                Log.i(TAG, "focus event in launcher: src=null");
            }
            return;
        }
        try {
            android.graphics.Rect b = new android.graphics.Rect();
            src.getBoundsInScreen(b);
            if (prefs.isVerboseLogging()) {
                // Which node the launcher reports as focused, with its id. Shows whether the
                // Apps screen's "For you" tab carries its id on the focus event itself.
                Log.i(TAG, "launcher focus id=" + src.getViewIdResourceName()
                        + " bounds=" + b.flattenToString() + " dpad=" + wasDpadDriven
                        + " cached=" + (cachedHomeTabBounds == null
                                ? "null" : cachedHomeTabBounds.flattenToString()));
            }
            if (pendingHomeTabCapture) {
                storeBoundsIfPlausible(b, src.getClassName(), "focus path");
                return;
            }
            maybeInferHomePress(b, wasDpadDriven, src.getViewIdResourceName());
        } finally {
            src.recycle();
        }
    }

    /**
     * Home-press inference on a launcher focus event. Fires the
     * hijack when the focus is on the cached Home tab and no d-pad
     * press caused this focus change.
     *
     * Note: We do NOT additionally require the previous focus to
     * have been somewhere else. On Amazon launcher the OS-level
     * focus often stays pinned on the Home-tab container even while
     * the user has visually selected a tile in a row below (the
     * launcher uses an internal selection mechanism for content
     * rows, not OS focus). When the user then presses Home, the
     * only signal we can observe is a re-focus event for the same
     * Home tab; suppressing that as "no real jump" would lose the
     * signal entirely for the lower-row case.
     */
    private void maybeInferHomePress(android.graphics.Rect b, boolean wasDpadDriven,
                                     CharSequence viewId) {
        android.graphics.Rect cached = cachedHomeTabBounds;
        if (cached == null) return;
        boolean matchesHomeTab =
                Math.abs(b.centerX() - cached.centerX()) <= TAB_MATCH_TOLERANCE_PX
                && Math.abs(b.centerY() - cached.centerY()) <= TAB_MATCH_TOLERANCE_PX;
        if (!matchesHomeTab) return;
        // The Apps screen focuses its first tab, "For you", when it comes up. That tab sits
        // exactly where the home screen has its Home tab. Once Fire OS 8.1.8.2 let the Home
        // tab bounds get cached, that focus event passed for a Home press and sent every
        // Apps press on to the launcher (measured 2026-09-22). See focusIsOnAppsScreen for
        // how the two are told apart.
        if (focusIsOnAppsScreen(viewId)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "focus at the Home tab position is on the Apps screen (" + viewId
                        + ", grid " + (System.currentTimeMillis() - lastAppsGridAt)
                        + "ms ago), not a Home press");
            }
            return;
        }
        if (!shouldInferHomePress(wasDpadDriven)) {
            if (prefs.isVerboseLogging()) {
                Log.i(TAG, "focus on Home tab, but inference suppressed"
                        + " (dpadDriven=" + wasDpadDriven
                        + (visit.suppressFocusInference(System.currentTimeMillis())
                                ? ", Amazon UI visit: " + visit.reason() : "")
                        + ")");
            }
            return;
        }
        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty() || target.equals(getPackageName())) return;
        // Amazon home also puts its focus there by itself after the target crashed.
        if (!mayRestart(target, System.currentTimeMillis())) return;
        // lastHijackAt is armed inside launchTarget on success.
        if (launchTarget(target,
                "Inferred Home press from focus event on Home tab (" + viewId + ")")) {
            homeRedirectAt = lastHijackAt;
        }
    }

    /**
     * Returns true if a focus jump to the cached Home tab should fire
     * the hijack. Suppresses when:
     *  - hijack is disabled
     *  - we're inside an explicit long-press bypass window
     *  - we just fired a hijack (debounce)
     *  - a d-pad nav key is responsible for this focus change (the
     *    flag is set on the d-pad key DOWN and consumed by the next
     *    launcher focus event, so a single d-pad press attributes
     *    exactly one focus change to navigation; everything after is
     *    fair game for the home-press inference)
     *  - a visit to Amazon's UI showed a sign within the last
     *    {@link ShellVisit#FOCUS_QUIET_MS}
     */
    private boolean shouldInferHomePress(boolean dpadDriven) {
        if (!prefs.isHijackEnabled()) return false;
        // Fire OS announces Home presses on this device, so there is nothing to infer.
        if (homePress.announces()) return false;
        long now = System.currentTimeMillis();
        if (now < bypassUntil) return false;
        if (now - lastHijackAt < HIJACK_DEBOUNCE_MS) return false;
        // The target is still loading after an alarm start.
        if (alarmLaunch.isOnItsWay(now)) return false;
        if (dpadDriven) return false;
        // Right after an escape, Settings or a move inside Amazon's UI, Amazon home moves
        // its focus to the Home tab by itself. Later on the jump is a Home press again.
        if (visit.suppressFocusInference(now)) return false;
        return true;
    }

    /**
     * Window-state-path fallback to {@link #handleFocusEvent}. Used
     * when the launcher activity does not emit TYPE_VIEW_FOCUSED but
     * the OS has nevertheless already set default focus on the Home
     * tab; we read it straight off the current root.
     *
     * Given up for good once the launcher reports the focus on its whole screen, see
     * {@link #windowCaptureUseless}.
     */
    private void tryCaptureFromCurrentFocus() {
        if (!pendingHomeTabCapture || windowCaptureUseless) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            // Only capture when the launcher itself owns the active
            // window. Otherwise we'd grab bounds from whatever overlay
            // (typically Quick-Settings during a long-press redirect)
            // happens to be on top and store nonsense in the cache.
            CharSequence rootPkg = root.getPackageName();
            if (rootPkg == null || !AMAZON_LAUNCHER.equals(rootPkg.toString())) {
                return;
            }
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null) focused = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            if (focused == null) return;
            try {
                android.graphics.Rect b = new android.graphics.Rect();
                focused.getBoundsInScreen(b);
                storeBoundsIfPlausible(b, focused.getClassName(), "window-state path");
                android.graphics.Rect rootBounds = new android.graphics.Rect();
                root.getBoundsInScreen(rootBounds);
                if (!isSlowStart() && b.equals(rootBounds)
                        && "android.view.View".equals(String.valueOf(focused.getClassName()))) {
                    windowCaptureUseless = true;
                    if (prefs.isVerboseLogging()) {
                        Log.i(TAG, "window-state capture off: the launcher reports focus"
                                + " on its whole screen");
                    }
                }
            } finally {
                focused.recycle();
            }
        } finally {
            root.recycle();
        }
    }

    /**
     * Shared store-on-plausible step for both capture paths. If the
     * bounds look like a tab icon, cache them and clear the pending
     * flag. The pathLabel is "focus path" or "window-state path" and
     * appears in the diagnostic + confirmation log lines.
     */
    private void storeBoundsIfPlausible(android.graphics.Rect b,
                                         CharSequence cls,
                                         String pathLabel) {
        boolean plausible = isPlausibleTabBounds(b);
        if (prefs.isVerboseLogging()) {
            Log.i(TAG, pathLabel.replace(" path", "") + " capture attempt"
                    + " bounds=" + b.flattenToString()
                    + " cls=" + cls
                    + " plausible=" + plausible);
        }
        if (!plausible) return;
        cachedHomeTabBounds = new android.graphics.Rect(b);
        pendingHomeTabCapture = false;
        Log.i(TAG, "Captured Home tab bounds (" + pathLabel + "): "
                + b.flattenToString());
    }

    /** True for the four d-pad arrow keys. Used to attribute focus changes to navigation. */
    private static boolean isDpadNavKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    /**
     * True for keys the user may bind as a launch key. Excludes the navigation
     * and system keys the config screen needs (d-pad, OK/Enter, Back, Menu,
     * Home) so it stays operable while learning; everything else (color,
     * number, media, captions, teletext, ...) is fair game.
     */
    private static boolean isAssignableKey(int keyCode) {
        return !isDpadNavKey(keyCode)
                && keyCode != KeyEvent.KEYCODE_DPAD_CENTER
                && keyCode != KeyEvent.KEYCODE_ENTER
                && keyCode != KeyEvent.KEYCODE_BACK
                && keyCode != KeyEvent.KEYCODE_MENU
                && keyCode != KeyEvent.KEYCODE_HOME
                && keyCode != KeyEvent.KEYCODE_UNKNOWN;
    }

    /** Config screen: capture the next assignable key press, then report it. */
    public static void startLearning(KeyLearnListener listener) {
        sLearnListener = listener;
    }

    /** Config screen: stop waiting for a key (on pause or cancel). */
    public static void stopLearning() {
        sLearnListener = null;
    }

    /** Config screen: capture the next foreground app window (a branded button press). */
    public static void startWindowLearning(WindowLearnListener listener) {
        sWindowLearnListener = listener;
    }

    /** Config screen: stop waiting for a branded-button window (on pause or cancel). */
    public static void stopWindowLearning() {
        sWindowLearnListener = null;
    }

    /**
     * Sanity check applied to a candidate Home-tab capture: the node
     * has to look like a small, roughly-square icon button rather
     * than a content tile or a wide banner.
     */
    private static boolean isPlausibleTabBounds(android.graphics.Rect b) {
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return false;
        if (w > MAX_TAB_DIM_PX || h > MAX_TAB_DIM_PX) return false;
        return Math.abs(w - h) <= MAX_TAB_ASPECT_DELTA;
    }

    /** Largest side length (px) a node may have to still count as a tab icon. */
    private static final int MAX_TAB_DIM_PX = 300;

    /** Largest allowed width-vs-height difference (px) for "square-ish". */
    private static final int MAX_TAB_ASPECT_DELTA = 80;

    /** Per-axis pixel tolerance when comparing focused vs. cached tab bounds. */
    private static final int TAB_MATCH_TOLERANCE_PX = 30;

    /**
     * Posts a delayed Runnable that opens this app's configuration
     * activity after {@link #MENU_LONG_PRESS_THRESHOLD_MS}. The
     * Runnable re-checks the user preferences and foreground at fire
     * time so a quick release (short Menu press) leaves the system
     * Menu behavior alone.
     */
    private void scheduleMenuLongPress() {
        cancelMenuLongPress();
        if (mainHandler == null) {
            mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        pendingMenuLongPress = new Runnable() {
            @Override
            public void run() {
                pendingMenuLongPress = null;
                if (!prefs.isMenuLongPressLaunch()) return;
                String fg = currentForegroundPackage();
                if (fg == null) fg = currentForegroundPkg;
                String tgt = prefs.getTargetPackage();
                boolean inAmazon = fg != null && fg.startsWith("com.amazon.");
                boolean inTarget = tgt != null && !tgt.isEmpty() && tgt.equals(fg);
                if (inAmazon || inTarget) {
                    menuLongPressFired = true;
                    openSelf();
                }
            }
        };
        mainHandler.postDelayed(pendingMenuLongPress, MENU_LONG_PRESS_THRESHOLD_MS);
    }

    /** Cancels a pending Menu long-press fire if the key was released early. */
    private void cancelMenuLongPress() {
        if (pendingMenuLongPress != null && mainHandler != null) {
            mainHandler.removeCallbacks(pendingMenuLongPress);
        }
        pendingMenuLongPress = null;
        menuLongPressFired = false;
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        cancelMenuLongPress();
        // Flush every pending main-handler post (the wake-from-standby
        // runnable in particular) so nothing fires after the service
        // disconnects.
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        consumedDownKey = -1;
        endAlarmLaunch();
        cancelMask();
        if (prefs != null) AlarmStarter.syncSetting(this, prefs, false);
        if (homeKeyWindow != null) {
            homeKeyWindow.stop();
            homeKeyWindow = null;
        }
        if (mainHandler != null) mainHandler.removeCallbacks(bootFrontCheck);
        if (screenOnReceiver != null) {
            try {
                unregisterReceiver(screenOnReceiver);
            } catch (Exception ignored) {
                // already unregistered, or never registered on this run
            }
            screenOnReceiver = null;
        }
        if (sInstance == this) sInstance = null;
        HomeService.sync(this, "accessibility service disconnected");
        return super.onUnbind(intent);
    }

    /**
     * Brings the config activity back to the front after a learned app-button opened its
     * app. Called by the config screen once it has captured a window. Runs from the
     * service (which outlives the Activity and is BAL-exempt while bound), and fires
     * twice with a delay so it wins against the app's own multi-activity launch chain
     * (e.g. Prime's DeepLinkRouting then Landing) that would otherwise re-cover us.
     */
    /** How long we keep pulling the config screen back after a learn capture. */
    private static final long CONFIG_FRONT_DEADLINE_MS = 12_000L;
    /** Gap between attempts while something else holds the foreground. */
    private static final long CONFIG_FRONT_RETRY_MS = 600L;

    public static void bringConfigToFrontDelayed() {
        final HijackService svc = sInstance;
        if (svc == null || svc.mainHandler == null) return;
        svc.scheduleConfigFront(System.currentTimeMillis() + CONFIG_FRONT_DEADLINE_MS);
    }

    /**
     * Keeps the config screen in front until the learn result has been dealt with. Two
     * fixed attempts at 700 and 1500 ms were not enough: a COLD Prime Video start kept
     * opening activities for 5.4 s (measured 2026-09-15) and buried the warning dialog,
     * which then had to be dug out with a Menu long-press. Warm starts of the same app
     * finished in 84 ms, so no pair of fixed delays can cover both. Instead we re-assert
     * whenever something else has taken the foreground, and stop as soon as nothing is
     * pending any more or the deadline passes, so a deliberate exit is not fought for
     * longer than that.
     */
    private void scheduleConfigFront(final long deadline) {
        if (mainHandler == null) return;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!getPackageName().equals(currentForegroundPkg)) {
                    try {
                        startActivity(new Intent(HijackService.this, MainActivity.class).addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    } catch (Exception ignored) { /* activity gone; nothing to do */ }
                }
                if (System.currentTimeMillis() < deadline && MainActivity.hasPendingLearn()) {
                    scheduleConfigFront(deadline);
                }
            }
        }, CONFIG_FRONT_RETRY_MS);
    }

    /** Opens this app's configuration activity. Used by the Menu long-press shortcut. */
    private void openSelf() {
        try {
            Intent intent = new Intent(this, MainActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            Log.i(TAG, "Long-press Menu. Opened Home on Fire");
        } catch (Exception e) {
            Log.e(TAG, "Failed to open self", e);
        }
    }

    // FOS7 5-second-delay masking overlay.
    //
    // On Android 9 (Fire OS 6/7) a background activity start issued after HOME
    // is deferred by ActivityManager's app-switch lock (APP_SWITCH_DELAY_TIME =
    // 5s), so the target launcher only appears ~5s after Amazon's home flashes.
    // An alarm start gets around the lock (AlarmStarter), and then there is
    // nothing to cover. Where that is not available or fails, we MASK the
    // wait: a full-screen TYPE_ACCESSIBILITY_OVERLAY (a window add, which is
    // NOT subject to the app-switch lock) covers the gap; once the target
    // window actually appears it stays opaque for a short hold (so the
    // launcher can finish painting) and then cross-fades out.
    //
    // It is self-calibrating, not an assumption: the overlay is only shown if
    // the target has not become foreground within a short grace window (so
    // prompt launches, e.g. Fire OS 8 where there is no delay, never flash it),
    // and it is removed on the real target window-state event (faded, because
    // that event can precede the first painted frame, and a same-frame removal
    // would briefly reveal a blank frame). A hard timeout plus onInterrupt and
    // onUnbind are safety nets so the overlay can never strand on screen. Gated
    // to SDK_INT <= 28: Android 10+ (Fire OS 8) has no such delay.

    /**
     * True where the Android app-switch delay exists: API &lt;= 28, i.e. Fire OS 7 and
     * older. Fire OS 8 (API 30) has no such delay and is excluded. Kept at &lt;= 28 rather
     * than == 28 in case some Fire OS 6 variant runs the app, but note that Home on Fire
     * likely does not work on Fire OS 6 at all for unrelated reasons (accessibility
     * restrictions), so in practice this gates the masking to Fire OS 7.
     */
    private static final boolean MASK_SUPPORTED = Build.VERSION.SDK_INT <= 28;
    // Start-cover grace, end-hold and cross-fade duration are tunable at runtime via
    // Prefs (the hidden overlay-timing rows): prefs.getMaskGraceMs() / getMaskHoldMs() /
    // getMaskFadeMs(); the defaults live in Prefs.DEFAULT_MASK_GRACE / HOLD / FADE (kept
    // there only, so this comment cannot drift). The grace is read live so a tester can
    // probe the start flash; the hold gives the launcher time to paint before the fade,
    // closing the end flash.
    /**
     * Safety net: force-remove the overlay if the target window never announces itself.
     * The app-switch lock alone holds a launch for 5 s and a cold start of the launcher
     * comes on top. A shorter timeout removes the overlay while the launch is still
     * queued, and Amazon's home stays visible until the launcher starts.
     */
    private static final long MASK_HARD_TIMEOUT_MS = 10_000L;
    /** Delay after the service connects before prewarming the overlay path. */
    private static final long MASK_PREWARM_DELAY_MS = 600L;
    /** How long the invisible prewarm overlay stays up (long enough to render a few frames). */
    private static final long MASK_PREWARM_MS = 160L;
    /**
     * Cap on waiting for the target's real content window before lifting the mask anyway.
     * A slow Fire OS 7 stick took up to 1.5 s from the transitional window to the
     * launcher's first frame, so 800 ms lifted the mask too early there.
     */
    private static final long MASK_TEARDOWN_CAP_MS = 2_000L;

    private WindowManager windowManager;
    private LoaderView maskView;
    private boolean maskAttached = false;
    private volatile boolean maskArmed = false;
    private volatile String maskTargetPkg = null;
    /** When the launch behind the current mask was issued, for the timings in the log. */
    private volatile long maskArmedAt = 0L;
    private Runnable maskGraceRunnable = null;
    private Runnable maskTimeoutRunnable = null;
    /** Throwaway overlay added once at service start to warm the render path. */
    private LoaderView maskPrewarmView;
    private Runnable maskPrewarmRemove = null;
    /** Set after the first target event arrives while the mask is up, until the real content window confirms the lift. */
    private volatile boolean maskTeardownPending = false;
    private Runnable maskTeardownCapRunnable = null;
    /** Pending opaque-hold between the teardown trigger and the cross-fade. */
    private Runnable maskHoldRunnable = null;

    /**
     * Arms the masking overlay for a freshly issued redirect (called from
     * {@link #launchTarget} after a successful start). No-op on Fire OS 8+.
     * Resets any in-flight mask first so overlapping redirects cannot stack
     * overlays.
     */
    private void armMask(final String target) {
        if (!MASK_SUPPORTED) return;
        if (target == null || target.isEmpty()) return;
        cancelMask();
        if (mainHandler == null) {
            mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        maskArmed = true;
        maskTargetPkg = target;
        maskArmedAt = System.currentTimeMillis();
        maskGraceRunnable = new Runnable() {
            @Override
            public void run() {
                maskGraceRunnable = null;
                // Target still not foreground after the grace window: the launch
                // is being deferred (the Android 9 case), so cover the gap.
                if (maskArmed && !maskAttached && !target.equals(currentForegroundPkg)) {
                    showMask();
                }
            }
        };
        mainHandler.postDelayed(maskGraceRunnable, prefs.getMaskGraceMs());
    }

    /**
     * Our last launch of this app has not shown a window yet: Fire OS holds it back behind
     * the mask, or it went through an alarm and the app is loading.
     */
    private boolean launchPending(String pkg) {
        if (pkg == null) return false;
        long now = System.currentTimeMillis();
        if (pkg.equals(alarmLaunchPkg)
                && (alarmLaunch.isOnItsWay(now) || alarmLaunch.isHeld(now))) {
            return true;
        }
        return maskArmed && pkg.equals(maskTargetPkg)
                && sinceMaskArmed() < MASK_HARD_TIMEOUT_MS;
    }

    /**
     * Drives the mask teardown from the target's window-state events. The first target
     * event cancels a pending grace-show (and, if the mask was never shown, finishes).
     * If the mask is up, we do NOT lift it on that first event, because it can be a
     * transitional decor/FrameLayout window that fires up to ~1.5s before the launcher's
     * real content. Instead we wait for an event from the target's own (app-specific)
     * content window, with {@link #MASK_TEARDOWN_CAP_MS} as a safety cap, then cross-fade.
     */
    private void onMaskTargetEvent(CharSequence cls) {
        if (maskArmed) {
            maskArmed = false;
            if (maskGraceRunnable != null && mainHandler != null) {
                mainHandler.removeCallbacks(maskGraceRunnable);
                maskGraceRunnable = null;
            }
            if (!maskAttached) {
                // Fast launch: the target came up before the grace elapsed, so the mask
                // was never shown. Nothing to tear down.
                maskTargetPkg = null;
                return;
            }
            maskTeardownPending = true;
            scheduleTeardownCap();
        }
        if (maskTeardownPending && isRealContentClass(cls)) {
            Log.i(TAG, "Lifting the mask on the target's content window " + sinceMaskArmed()
                    + "ms after the launch, cls=" + cls);
            holdThenFadeMask();
        }
    }

    /**
     * True for a window-state event whose class is app-specific rather than a generic
     * {@code android.*} container. The target's transitional window reports e.g.
     * {@code android.widget.FrameLayout}; its real content window reports its Activity class.
     */
    private static boolean isRealContentClass(CharSequence cls) {
        return cls != null && !cls.toString().startsWith("android.");
    }

    /** Forces the fade once the cap elapses, in case the target never emits a non-android window. */
    private void scheduleTeardownCap() {
        cancelTeardownCap();
        if (mainHandler == null) return;
        maskTeardownCapRunnable = new Runnable() {
            @Override
            public void run() {
                maskTeardownCapRunnable = null;
                if (maskTeardownPending) {
                    Log.i(TAG, "Mask teardown cap reached, fading without a confirmed content window");
                    holdThenFadeMask();
                }
            }
        };
        mainHandler.postDelayed(maskTeardownCapRunnable, MASK_TEARDOWN_CAP_MS);
    }

    private void cancelTeardownCap() {
        if (maskTeardownCapRunnable != null && mainHandler != null) {
            mainHandler.removeCallbacks(maskTeardownCapRunnable);
            maskTeardownCapRunnable = null;
        }
    }

    /**
     * Adds the full-screen loading overlay. The view paints an opaque background
     * so it fully hides what is behind while shown; the window format is
     * translucent so the fade-out can cross-dissolve to the launcher underneath.
     */
    private void showMask() {
        if (maskAttached) return;
        if (windowManager == null) {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (windowManager == null) return;
        }
        removePrewarm();
        try {
            LoaderView view = new LoaderView(this);
            // The launcher caption only fits the launcher; a relaunched button app gets a
            // neutral one.
            boolean forLauncher = maskTargetPkg != null
                    && maskTargetPkg.equals(prefs.getTargetPackage());
            view.setCaptions(getString(forLauncher
                            ? R.string.loader_caption_loading : R.string.loader_caption_loading_app),
                    getString(R.string.loader_caption_ready));
            view.setLooping(false); // one-shot: play once, hold on the "Ready" frame
            view.setBlackScreen(prefs.isMaskBlackScreen()); // plain black instead of the animation
            windowManager.addView(view, maskLayoutParams());
            maskView = view;
            maskAttached = true;
            scheduleMaskTimeout();
            Log.i(TAG, "Mask shown for deferred launch of " + maskTargetPkg);
        } catch (Exception e) {
            Log.e(TAG, "Failed to show mask", e);
            maskView = null;
            maskAttached = false;
        }
    }

    /** Shared overlay LayoutParams for the real mask and the prewarm. */
    private WindowManager.LayoutParams maskLayoutParams() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    /**
     * Schedules a one-time, invisible run of the overlay path shortly after the service
     * connects. The first real mask otherwise pays a cold-start cost (class load, shader
     * build, first GPU draw) that shows up as a ~0.5s Amazon-home flash on the first Home
     * press; warming the path here makes the first mask render as fast as later ones.
     */
    private void schedulePrewarm() {
        if (!MASK_SUPPORTED || mainHandler == null) return;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                prewarmMask();
            }
        }, MASK_PREWARM_DELAY_MS);
    }

    /**
     * Briefly adds a 1x1 loader overlay to warm the render path (gradient-shader compilation and
     * the first hardware-overlay composite, which are the process-global costs behind the
     * first-press flash), then removes it. Drawn at full alpha in a corner rather than transparent
     * or off-screen, because the renderer can skip a non-visible window entirely; 1px keeps it
     * imperceptible while still forcing a real draw.
     */
    private void prewarmMask() {
        if (!MASK_SUPPORTED || maskAttached || maskPrewarmView != null) return;
        if (windowManager == null) {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (windowManager == null) return;
        }
        try {
            LoaderView warm = new LoaderView(this);
            warm.setCaptions(getString(R.string.loader_caption_loading),
                    getString(R.string.loader_caption_ready));
            warm.setLooping(false);
            WindowManager.LayoutParams lp = maskLayoutParams();
            lp.width = 1;
            lp.height = 1;
            windowManager.addView(warm, lp);
            maskPrewarmView = warm;
            maskPrewarmRemove = new Runnable() {
                @Override
                public void run() {
                    maskPrewarmRemove = null;
                    removePrewarm();
                }
            };
            mainHandler.postDelayed(maskPrewarmRemove, MASK_PREWARM_MS);
            Log.i(TAG, "Mask path prewarmed");
        } catch (Exception e) {
            Log.e(TAG, "Mask prewarm failed", e);
            maskPrewarmView = null;
        }
    }

    /** Removes the invisible prewarm overlay if present. */
    private void removePrewarm() {
        if (maskPrewarmRemove != null && mainHandler != null) {
            mainHandler.removeCallbacks(maskPrewarmRemove);
            maskPrewarmRemove = null;
        }
        if (maskPrewarmView != null) {
            try {
                if (windowManager != null) windowManager.removeView(maskPrewarmView);
            } catch (Exception ignored) {
            }
            maskPrewarmView.stop();
            maskPrewarmView = null;
        }
    }

    /**
     * Keeps the overlay fully opaque for the configured End-hold after the teardown
     * trigger, then cross-fades. The window-state event that triggers teardown can
     * precede the launcher's first painted frame; holding opaque for that span means
     * the fade reveals the launcher rather than the Amazon home still behind the
     * overlay. Reached only after the target has appeared (real content event or the
     * teardown cap), so the hard timeout is repurposed here as a teardown backstop.
     */
    private void holdThenFadeMask() {
        maskTeardownPending = false;
        cancelTeardownCap();
        cancelMaskHold();
        if (!maskAttached || maskView == null) {
            removeMask();
            return;
        }
        long hold = prefs.getMaskHoldMs();
        final long fade = prefs.getMaskFadeMs();
        // Backstop: guarantee the overlay is gone within the hold + fade span even if a
        // dropped animation callback would otherwise leave it up. The fade duration is
        // read once here and passed through so backstop and animation always agree.
        rescheduleMaskTimeout(hold + fade + 400L,
                "Mask teardown backstop reached, removing");
        if (hold <= 0L || mainHandler == null) {
            fadeMask(fade);
            return;
        }
        maskHoldRunnable = new Runnable() {
            @Override
            public void run() {
                maskHoldRunnable = null;
                fadeMask(fade);
            }
        };
        mainHandler.postDelayed(maskHoldRunnable, hold);
    }

    /** Cross-fades the overlay out uniformly (revealing the launcher underneath), then detaches it. */
    private void fadeMask(long fadeMs) {
        if (!maskAttached || maskView == null) {
            removeMask();
            return;
        }
        maskView.animate().alpha(0f).setDuration(fadeMs)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        removeMask();
                    }
                }).start();
    }

    /** Cancels a pending opaque-hold scheduled before the fade. */
    private void cancelMaskHold() {
        if (maskHoldRunnable != null && mainHandler != null) {
            mainHandler.removeCallbacks(maskHoldRunnable);
            maskHoldRunnable = null;
        }
    }

    /** Idempotent teardown: cancels the timeout, detaches the view, resets state. */
    private void removeMask() {
        cancelMaskTimeout();
        cancelTeardownCap();
        cancelMaskHold();
        maskTeardownPending = false;
        if (maskView != null) {
            try {
                maskView.animate().cancel();
            } catch (Exception ignored) {
            }
            try {
                if (maskAttached && windowManager != null) {
                    windowManager.removeView(maskView);
                }
            } catch (Exception ignored) {
                // already detached / never attached
            }
            maskView.stop();
            maskView = null;
        }
        maskAttached = false;
        maskArmed = false;
        maskTargetPkg = null;
    }

    /** Cancels a pending grace show and removes any shown overlay. */
    private void cancelMask() {
        if (maskGraceRunnable != null && mainHandler != null) {
            mainHandler.removeCallbacks(maskGraceRunnable);
            maskGraceRunnable = null;
        }
        removePrewarm();
        removeMask();
    }

    /** Arms the initial hard timeout for a freshly shown mask (target never appears). */
    private void scheduleMaskTimeout() {
        rescheduleMaskTimeout(MASK_HARD_TIMEOUT_MS,
                "Mask hard-timeout: target window never appeared, removing");
    }

    private void cancelMaskTimeout() {
        if (maskTimeoutRunnable != null && mainHandler != null) {
            mainHandler.removeCallbacks(maskTimeoutRunnable);
            maskTimeoutRunnable = null;
        }
    }

    /**
     * (Re-)arms the mask removal backstop. Single builder for both the initial
     * hard timeout and the teardown backstop, so a future fix to the runnable
     * cannot be applied to one copy and missed in the other.
     */
    private void rescheduleMaskTimeout(long delayMs, final String logMsg) {
        cancelMaskTimeout();
        if (mainHandler == null) return;
        maskTimeoutRunnable = new Runnable() {
            @Override
            public void run() {
                maskTimeoutRunnable = null;
                if (maskAttached) {
                    // With the state appended, a single log tells a launch that was only
                    // slow from one that never arrived, and names what took the screen.
                    Log.i(TAG, logMsg + " (foreground=" + currentForegroundPkg
                            + ", " + sinceMaskArmed() + "ms since the launch)");
                    removeMask();
                }
            }
        };
        mainHandler.postDelayed(maskTimeoutRunnable, delayMs);
    }

    /** Milliseconds since the launch this mask belongs to, or -1 if none is on record. */
    private long sinceMaskArmed() {
        return maskArmedAt > 0L ? System.currentTimeMillis() - maskArmedAt : -1L;
    }

    @Override
    public void onInterrupt() {
        // Tear down any masking overlay so a system interrupt can never strand
        // it on screen.
        removeMask();
    }

    /**
     * Verbose-log helper: dumps the currently focused node's view-id
     * resource name, class, text, content description and screen
     * bounds. Used to discover language-independent identifiers for
     * the launcher's Home tab so we can stop relying on translated
     * label matching.
     */
    private void logFocusedNode(String context) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            Log.i(TAG, "verbose node " + context + " root=null");
            return;
        }
        try {
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null) focused = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
            if (focused == null) {
                Log.i(TAG, "verbose node " + context + " pkg=" + root.getPackageName()
                        + " focused=null");
                return;
            }
            try {
                android.graphics.Rect b = new android.graphics.Rect();
                focused.getBoundsInScreen(b);
                Log.i(TAG, "verbose node " + context
                        + " pkg=" + focused.getPackageName()
                        + " id=" + focused.getViewIdResourceName()
                        + " cls=" + focused.getClassName()
                        + " text=" + focused.getText()
                        + " desc=" + focused.getContentDescription()
                        + " bounds=" + b.flattenToString());
            } finally {
                focused.recycle();
            }
        } finally {
            root.recycle();
        }
    }
}

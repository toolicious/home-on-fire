// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Redirects Home on Fire OS 6 (Android 7.1), in place of {@link HijackService}: Fire OS 6
 * lists the accessibility service of a sideloaded app as enabled, but never starts it.
 *
 *  - A foreground service keeps the process alive and holds the {@link HomeKeyWindow}. As a
 *    system alert window it needs the permission SYSTEM_ALERT_WINDOW, granted via adb.
 *  - {@link HomePress} decides each press, as on Fire OS 8, and {@link JumpActivity} starts
 *    the launcher without the 5 s wait. {@link TaskLaunch} covers the case that this fails.
 *  - After a boot ({@link HomeBootReceiver}) the launcher starts as soon as Amazon home is
 *    ready ({@link BootCheck}), and on wake from standby if Amazon home is surely in front
 *    ({@link FrontCheck}).
 *
 * Everything that needs key events or the window in front is not available here: mapped
 * buttons, the Menu long press and the long-press escape.
 *
 * The manifest enables this service, {@link JumpActivity} and the two receivers up to
 * Android 7.1 only. If the accessibility service does connect on such a device, it takes
 * over and this service stops.
 *
 * Runs on the main thread. Times are {@code SystemClock.uptimeMillis()} values, because the
 * clock of a stick jumps by minutes during a boot.
 */
public final class HomeService extends Service implements HomeKeyWindow.Listener {

    private static final String TAG = HijackService.TAG;

    /** Android 7.1, the last version this service is meant for. */
    private static final int LAST_SDK = 25;

    private static final String EXTRA_REASON = "reason";
    private static final int NOTIFICATION_ID = 1;

    /** Delay between SCREEN_ON and the look at what is in front, as in HijackService. */
    private static final long WAKE_DELAY_MS = 500L;
    /** A Home press this short before starts the launcher by itself. */
    private static final long WAKE_PRESS_MS = 2_000L;
    /** At most one try in this time to put our own task in place. */
    private static final long CREATE_INTERVAL_MS = 10_000L;
    /** More tasks than Fire OS returns to us. */
    private static final int MAX_TASKS = 20;

    private static final long NEVER = Long.MIN_VALUE / 2;

    /** Asks {@link TaskLaunch} for Amazon home. Everything else it gets is a package. */
    private static final String AMAZON_HOME = "Amazon home";

    private static HomeService sInstance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HomePress press = new HomePress();
    private final TaskLaunch taskLaunch = new TaskLaunch();
    private final BootCheck boot = new BootCheck();

    private Prefs prefs;
    /** Null while the overlay permission is missing. */
    private HomeKeyWindow window;
    /** {@code elapsedRealtime} of the start, 0 before it. */
    private long startedAt;
    private boolean announceLogged;
    /** Of the last real press. */
    private long pressAt = NEVER;
    /** The current start repeats an earlier one for the same press. */
    private boolean again;
    /** Why the current start goes out after a boot. Null for a Home press. */
    private BootCheck.Reason bootReason;
    private long createdAt = NEVER;
    /** Why our own task is being put in place, null otherwise. */
    private String createReason;

    /** Whether this service redirects Home on this device, and not the accessibility service. */
    static boolean isUsed() {
        return Build.VERSION.SDK_INT <= LAST_SDK && !HijackService.isConnected();
    }

    /** Whether it does that and is switched on. */
    static boolean isOn(Context ctx) {
        return isUsed() && new Prefs(ctx).isHomeServiceOn();
    }

    /** Before Android 6 the permission comes with the installation. */
    static boolean isOverlayAllowed(Context ctx) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
    }

    /**
     * Starts or stops the service to match its switch. If it runs already, this only makes
     * sure that its window and its own task are there.
     */
    static void sync(Context ctx, String reason) {
        if (Build.VERSION.SDK_INT > LAST_SDK) return;
        Intent i = new Intent(ctx, HomeService.class);
        if (isOn(ctx)) {
            ctx.startService(i.putExtra(EXTRA_REASON, reason));
        } else {
            ctx.stopService(i);
        }
    }

    /** For the log. The clock of a stick jumps during a boot, so it does not help there. */
    static String sincePowerOn() {
        return String.format(Locale.US, "%.1f s after power-on",
                SystemClock.elapsedRealtime() / 1000f);
    }

    /** Log screen: when the service was started, or null if it is not running. */
    static String runningSince() {
        HomeService svc = sInstance;
        if (svc == null || svc.startedAt == 0L) return null;
        // Worked out now, because the clock may have been wrong when the service started.
        long since = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - svc.startedAt);
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(since));
    }

    /** Log screen: whether Fire OS announced a Home press since the service started. */
    static boolean homePressAnnounced() {
        HomeService svc = sInstance;
        return svc != null && svc.press.announces();
    }

    /** Log screen: how long a launch after Home takes. */
    static String homeDelay(Context ctx) {
        HomeService svc = sInstance;
        boolean skipped = svc != null && !svc.taskLaunch.fellBack()
                && Build.VERSION.SDK_INT >= 24 && JumpActivity.find(ctx) != null;
        return skipped ? "skipped" : "up to 5 s";
    }

    @Override public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        registerReceiver(screenReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
        if (Build.VERSION.SDK_INT >= 23) {
            appOps().startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, getPackageName(),
                    permissionListener);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!isUsed() || !prefs.isHomeServiceOn()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String reason = intent != null ? intent.getStringExtra(EXTRA_REASON) : null;
        if (reason == null) reason = "restarted by the system";
        startForeground(NOTIFICATION_ID, notification());
        if (startedAt == 0L) {
            startedAt = SystemClock.elapsedRealtime();
            sInstance = this;
            Log.i(TAG, "Background service connected (" + reason + "), " + sincePowerOn());
            AppInfo.logIdentity(this, TAG, "Background service");
        }
        applyPermission();
        if (HomeBootReceiver.LOCKED_BOOT.equals(reason) || HomeBootReceiver.BOOT.equals(reason)) {
            onBoot(reason);
        }
        restoreOwnTask(reason);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        getContentResolver().unregisterContentObserver(readyObserver);
        handler.removeCallbacksAndMessages(null);
        taskLaunch.cancel();
        if (Build.VERSION.SDK_INT >= 23) appOps().stopWatchingMode(permissionListener);
        unregisterReceiver(screenReceiver);
        if (window != null) window.stop();
        window = null;
        try {
            ActivityManager.AppTask task = JumpActivity.find(this);
            if (task != null) task.finishAndRemoveTask();
        } catch (RuntimeException e) {
            // It went away in the meantime.
        }
        if (sInstance == this) {
            sInstance = null;
            Log.i(TAG, "Background service stopped");
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private static long now() {
        return SystemClock.uptimeMillis();
    }

    /** The target launcher, or null if none is set. */
    private String target() {
        String target = prefs.getTargetPackage();
        return target == null || target.isEmpty() || target.equals(getPackageName())
                ? null : target;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_logo)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(isOverlayAllowed(this)
                        ? R.string.home_service_notification
                        : R.string.home_service_notification_blocked))
                .setContentIntent(open)
                .setPriority(Notification.PRIORITY_LOW)
                .setShowWhen(false)
                .setOngoing(true)
                .build();
    }

    // --- Overlay permission ---------------------------------------------------------------

    private AppOpsManager appOps() {
        return (AppOpsManager) getSystemService(APP_OPS_SERVICE);
    }

    private final AppOpsManager.OnOpChangedListener permissionListener =
            new AppOpsManager.OnOpChangedListener() {
                @Override public void onOpChanged(String op, String packageName) {
                    // Arrives on a binder thread.
                    handler.post(new Runnable() {
                        @Override public void run() {
                            boolean allowed = isOverlayAllowed(HomeService.this);
                            if (startedAt == 0L || allowed == (window != null)) return;
                            applyPermission();
                            if (allowed) restoreOwnTask("overlay permission granted");
                            startForeground(NOTIFICATION_ID, notification());
                        }
                    });
                }
            };

    /** Adds the window, or takes it away when the permission is gone. */
    private void applyPermission() {
        if (window != null && window.hasFailed()) {
            window.stop();
            window = null;
        }
        boolean allowed = isOverlayAllowed(this);
        if (allowed && window == null) {
            window = new HomeKeyWindow(this, (WindowManager) getSystemService(WINDOW_SERVICE),
                    handler, WindowManager.LayoutParams.TYPE_SYSTEM_ALERT, this);
            window.start();
        } else if (!allowed) {
            Log.w(TAG, "Overlay permission missing, Home presses are not heard");
            if (window != null) window.stop();
            window = null;
            cancelLaunch();
        }
    }

    // --- Home presses ---------------------------------------------------------------------

    private Runnable pendingLaunch;

    @Override public void onSystemDialogsClosed(String reason, long at, long uptimeAt) {
        if (window == null) return;
        boolean verbose = prefs.isVerboseLogging();
        long gap = press.sinceLastPress(uptimeAt);
        HomePress.Kind kind = press.onMessage(reason, prefs.isEscapeDoublePress(), uptimeAt);
        if (kind == HomePress.Kind.OTHER) {
            if (verbose) Log.i(TAG, "System dialogs closed, reason=" + reason);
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
        pressAt = uptimeAt;
        cancelLaunch();
        final String target = target();
        String second = kind == HomePress.Kind.DOUBLE ? " " + gap + "ms after the last" : "";
        HomePress.Outcome outcome = press.decide(kind, prefs.isHijackEnabled(), target != null,
                false, false, false, false, uptimeAt);
        boolean launch = outcome == HomePress.Outcome.LAUNCH;
        if (boot.onHomePress(launch)) {
            Log.i(TAG, "Home press" + second + " during the boot: "
                    + (launch ? "launching once Amazon home is ready" : "staying on Amazon home"));
            return;
        }
        bootReason = null;
        switch (outcome) {
            case LAUNCH:
                Log.i(TAG, "Home press");
                pendingLaunch = new Runnable() {
                    @Override public void run() {
                        pendingLaunch = null;
                        again = false;
                        launchThroughOwnTask(target);
                    }
                };
                handler.postAtTime(pendingLaunch, uptimeAt + HomePress.LAUNCH_DELAY_MS);
                break;
            case ESCAPE:
                Log.i(TAG, "Home press" + second
                        + ": staying on Amazon home (double-press escape)");
                // The launch for the first press may be waiting now. Any other start makes
                // Android work it off right away, and the one of Amazon home ends up on top.
                if (taskLaunch.overlaps(uptimeAt)) launchThroughOwnTask(AMAZON_HOME);
                break;
            default:
                Log.i(TAG, "Home press: Replace Home is off or no target is set");
                break;
        }
    }

    /** Drops a launch that has not gone out yet, and the check after one. */
    private void cancelLaunch() {
        if (pendingLaunch != null) handler.removeCallbacks(pendingLaunch);
        pendingLaunch = null;
        taskLaunch.cancel();
        handler.removeCallbacks(moveToFront);
        handler.removeCallbacks(launchTimeout);
        handler.removeCallbacks(recheck);
    }

    /** When the current start goes out, for the log. */
    private String launchTime() {
        return bootReason != null
                ? sincePowerOn() + " (boot, " + bootReason + ")"
                : (now() - pressAt) + "ms after the Home press";
    }

    // --- The launch, see TaskLaunch -------------------------------------------------------

    /** Brings our own task to the front, which then starts {@code app}. */
    private void launchThroughOwnTask(String app) {
        taskLaunch.begin(app);
        handler.postDelayed(launchTimeout, TaskLaunch.WAIT_MS);
        movedToFront = 0;
        moveToFront.run();
    }

    private int movedToFront;

    private final Runnable moveToFront = new Runnable() {
        @Override public void run() {
            if (!taskLaunch.isOpen()) return;
            ActivityManager.AppTask task = JumpActivity.find(HomeService.this);
            if (task == null) {
                Log.w(TAG, "Our own task is missing");
                restoreOwnTaskLater();
                return;
            }
            if (movedToFront++ > 0) Log.i(TAG, "Our own task is not in front yet, asking again");
            try {
                task.moveToFront();
                handler.postDelayed(this, TaskLaunch.RETRY_MS);
            } catch (RuntimeException e) {
                Log.w(TAG, "Our own task cannot come to the front", e);
            }
        }
    };

    /** {@link JumpActivity} is in front, so a start from there goes out at once. */
    static void onOwnTaskInFront(JumpActivity from) {
        HomeService svc = sInstance;
        if (svc != null) svc.launchFrom(from);
    }

    private void launchFrom(JumpActivity from) {
        boolean created = createReason != null;
        if (created) Log.i(TAG, "Our own task is ready (" + createReason + ")");
        createReason = null;
        String app = taskLaunch.onTaskInFront();
        if (app == null) {
            if (!created && prefs.isVerboseLogging()) {
                Log.i(TAG, "Our own task came to the front, nothing to start");
            }
            return;
        }
        handler.removeCallbacks(moveToFront);
        handler.removeCallbacks(launchTimeout);
        if (app.equals(AMAZON_HOME)) {
            start(from, app, "The first press may have a launch waiting,"
                    + " opened Amazon home over it");
            return;
        }
        if (!start(from, app, (again ? "Amazon home was still in front. " : "") + "Launched "
                + app + " " + launchTime())) {
            return;
        }
        taskLaunch.onStarted(now());
        if (again || bootReason != null) return;
        press.onLaunched(now());
        if (press.recheckArmed()) handler.postAtTime(recheck, press.recheckAt());
    }

    private final Runnable launchTimeout = new Runnable() {
        @Override public void run() {
            String app = taskLaunch.onTimeout();
            if (app == null) return;
            // Both starts wait in the same queue. Android puts all but the last one in the
            // background, so our own task is back without showing up over the launcher.
            restoreOwnTask("fallback");
            start(HomeService.this, app, "Our own task did not come to the front within "
                    + TaskLaunch.WAIT_MS + "ms. Launched " + app + " directly " + launchTime()
                    + ", Fire OS can hold that for up to 5 s after a Home press");
            restoreOwnTaskLater();
        }
    };

    /** Checks on our own task again when Android no longer holds new starts back. */
    private void restoreOwnTaskLater() {
        handler.removeCallbacks(restoreOwnTask);
        handler.postAtTime(restoreOwnTask,
                (bootReason != null ? now() : pressAt) + TaskLaunch.RESTORE_MS);
    }

    private final Runnable restoreOwnTask = new Runnable() {
        @Override public void run() {
            createReason = null;
            createdAt = NEVER;
            restoreOwnTask("it was missing");
        }
    };

    private boolean start(Context from, String app, String log) {
        try {
            if (app.equals(AMAZON_HOME)) {
                // Same as the Home key. Android only takes it for a home start without a component.
                from.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (!TargetIntents.start(from, app, true, true)) {
                Log.w(TAG, "Target package not installed or not launchable: " + app);
                return false;
            }
            Log.i(TAG, log);
            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to launch " + app, e);
            return false;
        }
    }

    /** Puts our own task in place if it is missing. After a boot, Amazon home comes first. */
    private void restoreOwnTask(String reason) {
        if (window == null || boot.isWaiting() || now() - createdAt < CREATE_INTERVAL_MS
                || JumpActivity.find(this) != null) {
            return;
        }
        createdAt = now();
        createReason = reason;
        try {
            JumpActivity.create(this);
        } catch (RuntimeException e) {
            createReason = null;
            Log.w(TAG, "Our own task could not be created", e);
        }
    }

    // --- The start after a boot, see BootCheck --------------------------------------------

    private void onBoot(String message) {
        boolean first = !boot.seen();
        // Before the first look at the value, so that no change gets lost.
        if (first) {
            getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(BootCheck.SETTING), false, readyObserver);
        }
        String value = readySetting();
        Log.i(TAG, "Boot: " + BootCheck.SETTING + " is " + value + " at " + message);
        BootCheck.Reason reason = boot.onBoot(HomeBootReceiver.BOOT.equals(message), value);
        if (first) handler.postDelayed(bootTimeout, boot.waitMs());
        if (reason != null) launchForBoot(reason);
    }

    private String readySetting() {
        return Settings.Secure.getString(getContentResolver(), BootCheck.SETTING);
    }

    private final ContentObserver readyObserver = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) {
            String value = readySetting();
            Log.i(TAG, "Boot: " + BootCheck.SETTING + " changed to " + value + " "
                    + sincePowerOn());
            BootCheck.Reason reason = boot.onChange(value);
            handler.removeCallbacks(bootTimeout);
            if (reason != null) {
                getContentResolver().unregisterContentObserver(this);
                launchForBoot(reason);
            } else {
                handler.postDelayed(bootTimeout, boot.waitMs());
            }
        }
    };

    private final Runnable bootTimeout = new Runnable() {
        @Override public void run() {
            getContentResolver().unregisterContentObserver(readyObserver);
            BootCheck.Reason reason = boot.onTimeout();
            if (reason != null) launchForBoot(reason);
        }
    };

    /** Puts our own task in place, which then starts the launcher. */
    private void launchForBoot(BootCheck.Reason reason) {
        // Only for the log: Amazon home is in front now, so this shows whether Fire OS lists it.
        amazonHomeInFront("at the end of the boot");
        String target = target();
        if (window != null && target != null && boot.wantsLauncher(prefs.getLaunchOnBoot())) {
            again = false;
            bootReason = reason;
            taskLaunch.begin(target);
            handler.postDelayed(launchTimeout, TaskLaunch.WAIT_MS);
            movedToFront = 0;
            if (JumpActivity.find(this) != null) moveToFront.run();
        } else {
            Log.i(TAG, "Boot: no launch (" + reason + ")");
        }
        restoreOwnTask("boot");
    }

    // --- What is in front -----------------------------------------------------------------

    /**
     * Whether Amazon home is in front, see {@link FrontCheck}. Always logged with all
     * activities Fire OS returned, because Amazon may have changed what it returns.
     */
    @SuppressWarnings("deprecation") // the replacement needs an accessibility service
    private FrontCheck.Answer amazonHomeInFront(String when) {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ComponentName top = null;
        StringBuilder all = new StringBuilder();
        try {
            for (ActivityManager.RunningTaskInfo task : am.getRunningTasks(MAX_TASKS)) {
                if (all.length() == 0) top = task.topActivity;
                else all.append(", ");
                all.append(task.topActivity != null
                        ? task.topActivity.flattenToShortString() : "?");
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Fire OS did not say what is in front", e);
        }
        boolean ownTask = JumpActivity.find(this) != null;
        boolean amazonHome = top != null
                && HijackService.isAmazonHomePackage(top.getPackageName());
        FrontCheck.Answer answer = FrontCheck.amazonHome(Build.VERSION.SDK_INT, ownTask,
                top != null, amazonHome);
        Log.i(TAG, "Amazon home in front " + when + "? " + answer + " ("
                + (all.length() > 0 ? all : "nothing returned") + ")"
                + (ownTask ? "" : ", our own task is missing"));
        return answer;
    }

    /** One second after a launch for a press: starts the launcher once more if needed. */
    private final Runnable recheck = new Runnable() {
        @Override public void run() {
            String target = target();
            if (!press.takeRecheck(now()) || target == null || !prefs.isHijackEnabled()) return;
            if (amazonHomeInFront("after the launch") != FrontCheck.Answer.YES) return;
            press.onRelaunched();
            again = true;
            launchThroughOwnTask(target);
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (prefs.isVerboseLogging()) Log.i(TAG, "Screen on");
            handler.removeCallbacks(wakeCheck);
            handler.postDelayed(wakeCheck, WAKE_DELAY_MS);
        }
    };

    /** Same conditions as {@code HijackService.handleWakeFromStandby}. */
    private final Runnable wakeCheck = new Runnable() {
        @Override public void run() {
            // Right before the first SCREEN_OFF after a boot, Android sends a SCREEN_ON.
            if (!((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) return;
            String target = target();
            if (window == null || target == null || !prefs.isHijackEnabled()
                    || !prefs.getLaunchOnBoot() || boot.isWaiting()
                    || now() - pressAt < WAKE_PRESS_MS) {
                return;
            }
            if (amazonHomeInFront("after the wake-up") != FrontCheck.Answer.YES) return;
            start(HomeService.this, target, "Wake from standby. Launched " + target);
        }
    };
}

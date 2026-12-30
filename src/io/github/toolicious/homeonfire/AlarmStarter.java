// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/**
 * Starts an app through Android's alarm service, for Fire OS 7 right after a Home press.
 *
 * The Android 9 source explains why: on Home, {@code PhoneWindowManager.startDockOrHome}
 * calls {@code stopAppSwitches}. For the next 5 s {@code ActivityStarter} queues every
 * start, unless the caller has the permission STOP_APP_SWITCHES. The PendingIntent of an
 * alarm is sent by the system, which has it, so that start goes through.
 *
 * {@code AlarmManagerService} moves an alarm to at least {@code min_futurity} from now, 5 s
 * by default. {@link #syncSetting} sets that to 0 while Replace Home is on. The permission
 * WRITE_SECURE_SETTINGS allows it, see {@link AlarmConstants}.
 *
 * A second alarm goes out with each start and only calls us back, so we know that alarms
 * fire. {@link AlarmLaunch} decides what to do if they do not.
 */
final class AlarmStarter {

    /** Android 7 brought alarms that call back, Android 9 is the last version with the 5 s. */
    static final boolean USABLE = Build.VERSION.SDK_INT >= 24 && Build.VERSION.SDK_INT <= 28;

    private static final int REQUEST_CODE = 7;
    private static final String CALLBACK_TAG = "HomeOnFire:callback";

    private final Context context;
    private final Handler mainHandler;
    private final AlarmManager alarmManager;

    /** The start we sent last, until {@link #drop}, and what it was made from. */
    private PendingIntent sent;
    private Intent sentIntent;
    /** The callback we still wait for. */
    private AlarmManager.OnAlarmListener awaited;
    private boolean calledBack;

    AlarmStarter(Context context, Handler mainHandler) {
        this.context = context;
        this.mainHandler = mainHandler;
        alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    }

    /** Whether alarms fire at once on this device, no matter who set it up that way. */
    static boolean firesAtOnce(Context ctx) {
        return USABLE && new AlarmConstants(readSetting(ctx)).allowImmediateAlarms();
    }

    private static String readSetting(Context ctx) {
        return Settings.Global.getString(ctx.getContentResolver(), AlarmConstants.SETTING);
    }

    /**
     * Brings the system setting in line with our options: when the service connects or
     * ends, and when Replace Home or the old Home method is switched. Also at every Home
     * press, because others write this setting too: Google Play services emptied it in the
     * emulator after each boot.
     */
    static void syncSetting(final Context ctx, final Prefs prefs, boolean serviceOn) {
        if (!USABLE) return;
        boolean wanted = serviceOn && prefs.isHijackEnabled() && !prefs.isOldHomeMethod();
        if (wanted && !AccessibilityHelper.hasWriteSecureSettings(ctx)) return;
        AlarmConstants.Change change = AlarmConstants.sync(wanted, new AlarmConstants.Access() {
            @Override public String readSetting() {
                return AlarmStarter.readSetting(ctx);
            }

            @Override public boolean writeSetting(String text) {
                try {
                    return Settings.Global.putString(ctx.getContentResolver(),
                            AlarmConstants.SETTING, text);
                } catch (SecurityException e) {
                    return false;
                }
            }

            @Override public String readNote() {
                return prefs.getMinFuturityNote();
            }

            @Override public boolean writeNote(String note) {
                return prefs.setMinFuturityNote(note);
            }

            @Override public void clearNote() {
                prefs.setMinFuturityNote(null);
            }
        });
        switch (change) {
            case OPENED:
                Log.i(HijackService.TAG, "Alarms may fire at once now: "
                        + AlarmConstants.SETTING + " is " + readSetting(ctx));
                break;
            case RESTORED:
                Log.i(HijackService.TAG, "Alarm setting restored: "
                        + AlarmConstants.SETTING + " is " + readSetting(ctx));
                break;
            case REFUSED:
                Log.w(HijackService.TAG, "Fire OS refused to change " + AlarmConstants.SETTING);
                break;
            default:
                break;
        }
    }

    /** Hands the start to the alarm service. False if that failed, then nothing is set. */
    boolean send(Intent intent) {
        drop();
        try {
            sent = pendingStart(intent, PendingIntent.FLAG_CANCEL_CURRENT);
            sentIntent = intent;
            if (standbyDelaysAlarms()) {
                alarmManager.setAlarmClock(new AlarmManager.AlarmClockInfo(
                        System.currentTimeMillis(), null), sent);
                return true;
            }
            final long now = SystemClock.elapsedRealtime();
            awaited = new AlarmManager.OnAlarmListener() {
                @Override public void onAlarm() {
                    if (awaited != this) return;
                    awaited = null;
                    calledBack = true;
                    Log.i(HijackService.TAG, "The alarm fired "
                            + (SystemClock.elapsedRealtime() - now) + "ms after it was set");
                }
            };
            // Wakeup alarms, because Android may put off the other kind while the screen
            // is just coming on.
            alarmManager.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now, sent);
            alarmManager.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now, CALLBACK_TAG,
                    awaited, mainHandler);
            return true;
        } catch (RuntimeException e) {
            Log.w(HijackService.TAG, "The alarm service refused the start", e);
            drop();
            return false;
        }
    }

    /** One shot, so it can start the app once at most. Null with FLAG_NO_CREATE if it is gone. */
    private PendingIntent pendingStart(Intent intent, int flag) {
        return PendingIntent.getActivity(context, REQUEST_CODE, intent,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE | flag);
    }

    /**
     * Whether the alarm service sent the last start. The callback can be late on a busy
     * device, and an alarm clock has none. Then the PendingIntent tells: a one-shot one no
     * longer exists once it was sent.
     */
    boolean wentOut() {
        return sent != null && (calledBack
                || pendingStart(sentIntent, PendingIntent.FLAG_NO_CREATE) == null);
    }

    /**
     * Takes back a start that did not go out. Left alone, it would fire at some later time
     * and put the launcher over whatever is on screen then.
     */
    void drop() {
        if (sent != null) {
            alarmManager.cancel(sent);
            sent.cancel();
        }
        if (awaited != null) alarmManager.cancel(awaited);
        sent = null;
        sentIntent = null;
        awaited = null;
        calledBack = false;
    }

    /**
     * App standby: outside of the top bucket, Android 9 delivers alarms of an app at most
     * every 6 minutes, in the lowest bucket every 10 days. Alarm clocks are exempt.
     */
    private boolean standbyDelaysAlarms() {
        if (Build.VERSION.SDK_INT < 28) return false;
        UsageStatsManager usage =
                (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        return usage != null
                && usage.getAppStandbyBucket() > UsageStatsManager.STANDBY_BUCKET_ACTIVE;
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;

/**
 * Starts {@link HomeService} after a boot of Fire OS 6, long before {@link BootReceiver}.
 *
 * Android hands a boot message to one app after the other, and the next message waits until
 * the last app is done. On the stick, BOOT_COMPLETED waited 8 s behind two other messages
 * and reached {@link BootReceiver} 43 s after power-on (2026-12-30). LOCKED_BOOT_COMPLETED is
 * the first one, sent about 23 s after power-on. It only goes to receivers that are marked as
 * directBootAware, and the priority puts this one first.
 *
 * It can come a moment before the user is unlocked. Android does not start the service and
 * may not have our settings before that, so the receiver waits for it. If the unlock takes
 * long, BOOT_COMPLETED does the job.
 */
public final class HomeBootReceiver extends BroadcastReceiver {

    /** Reasons for {@link HomeService#sync}. */
    static final String LOCKED_BOOT = "LOCKED_BOOT_COMPLETED";
    static final String BOOT = "BOOT_COMPLETED";

    private static final long UNLOCK_CHECK_MS = 50L;
    private static final long UNLOCK_WAIT_MS = 5_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        final boolean completed = Intent.ACTION_BOOT_COMPLETED.equals(action);
        if (!completed && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) return;

        final Context ctx = context.getApplicationContext();
        final String reason = completed ? BOOT : LOCKED_BOOT;
        Log.i(HijackService.TAG, "Boot: " + reason + " received " + HomeService.sincePowerOn());
        if (isUnlocked(ctx)) {
            HomeService.sync(ctx, reason);
            return;
        }
        // Until finish() this still counts as receiving, so Android keeps the process.
        final PendingResult result = goAsync();
        final Handler handler = new Handler(Looper.getMainLooper());
        final long until = SystemClock.uptimeMillis() + UNLOCK_WAIT_MS;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                boolean unlocked = isUnlocked(ctx);
                if (!unlocked && SystemClock.uptimeMillis() < until) {
                    handler.postDelayed(this, UNLOCK_CHECK_MS);
                    return;
                }
                if (unlocked) HomeService.sync(ctx, reason);
                else Log.i(HijackService.TAG, "Boot: the user is still locked");
                result.finish();
            }
        }, UNLOCK_CHECK_MS);
    }

    private static boolean isUnlocked(Context ctx) {
        return Build.VERSION.SDK_INT < 24
                || ((UserManager) ctx.getSystemService(Context.USER_SERVICE)).isUserUnlocked();
    }
}

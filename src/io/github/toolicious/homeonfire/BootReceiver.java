// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Receives BOOT_COMPLETED so we can launch the user's chosen target app
 * right after device boot. This replaces the need for a separate
 * Launch-on-Boot helper app.
 *
 * The action is only taken when the user has explicitly enabled the
 * "launch on boot" option AND our accessibility service is enabled
 * (the config UI grays launch-on-boot out as a dependency of the
 * service, so the two must agree); otherwise we do nothing and the
 * standard Amazon boot flow proceeds.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final long HOME_RECOVERY_WINDOW_MS = 30_000L;
    private static long recoverHomeUntil;

    static void cancelHomeRecovery() {
        recoverHomeUntil = 0;
    }

    static boolean isHomeRecoveryPending() {
        return recoverHomeUntil > SystemClock.elapsedRealtime();
    }

    static boolean consumeHomeRecovery() {
        boolean pending = isHomeRecoveryPending();
        cancelHomeRecovery();
        return pending;
    }


    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            return;
        }

        Prefs prefs = new Prefs(ctx);
        if (!prefs.getLaunchOnBoot()) return;
        // Honour the dependency the UI advertises: with the accessibility
        // service off, the grayed-out boot switch should be truthful and
        // no boot launch happens.
        if (!AccessibilityHelper.isOurServiceEnabled(ctx)) return;

        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) return;

        PackageManager pm = ctx.getPackageManager();
        // BOOT_COMPLETED arrives about a minute after power-on on Fire OS 8.1.8.5, while
        // the service is connected after about 22 s. Whoever opened an app in between
        // keeps it. Only a user-facing app (one with a Leanback entry) counts, so
        // Amazon's own screens shown during boot do not hold the launch back.
        String front = HijackService.trackedFrontPackage();
        if (target.equals(front)) {
            Log.i(HijackService.TAG, "Boot: target already in front");
            return;
        }
        if (front != null && !HijackService.isAmazonHomePackage(front)
                && pm.getLeanbackLaunchIntentForPackage(front) != null) {
            Log.i(HijackService.TAG, "Boot: " + front + " is in front, skipping the boot launch");
            return;
        }

        Intent launch = pm.getLeanbackLaunchIntentForPackage(target);
        if (launch == null) launch = pm.getLaunchIntentForPackage(target);
        if (launch == null) {
            Log.w(HijackService.TAG, "Boot: target not launchable: " + target);
            return;
        }
        // Mirror HijackService.launchTarget: if the target declares a HOME
        // activity, add CATEGORY_HOME so a Back press right after boot stops
        // in the target instead of falling through to the Amazon launcher.
        // addCategory must precede setFlags (setFlags replaces flags).
        Intent probe = new Intent(Intent.ACTION_MAIN);
        probe.addCategory(Intent.CATEGORY_HOME);
        probe.setPackage(target);
        if (!pm.queryIntentActivities(probe, 0).isEmpty()) {
            launch.addCategory(Intent.CATEGORY_HOME);
        }
        launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(launch);
            // Fire OS can finish starting Amazon Home after accepting this launch.
            // Let the accessibility service recover once if it sees that handoff.
            recoverHomeUntil = SystemClock.elapsedRealtime() + HOME_RECOVERY_WINDOW_MS;
            Log.i(HijackService.TAG, "Boot: launched " + target);
        } catch (Exception e) {
            Log.e(HijackService.TAG, "Boot: failed to launch " + target, e);
        }
    }
}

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
 *
 * The service usually starts the target half a minute earlier, see
 * {@link BootStart}. This receiver is the fallback for when it could not.
 */
public class BootReceiver extends BroadcastReceiver {
    /** The boot start, shared with {@link HijackService}, which runs in the same process. */
    static final BootStart BOOT = new BootStart();

    /**
     * A key, a Home press, a mapped button or the long press: the boot start is over, and
     * BOOT_COMPLETED does not start the target over what the user chose.
     */
    static void onUserAction() {
        BOOT.onUserAction(SystemClock.elapsedRealtime());
    }

    /** True while an Amazon home window may still start the target for the boot. */
    static boolean isBootStartPending() {
        return BOOT.pending(SystemClock.elapsedRealtime()) != BootStart.Stage.NONE;
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            return;
        }

        // Fire OS 6: HomeService starts the launcher. With its switch off, "Launch on boot" is
        // grayed out, and nothing starts.
        if (HomeService.isUsed()) return;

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
        boolean amazonHome = front != null && HijackService.isAmazonHomePackage(front);
        boolean appInFront = front != null && !amazonHome && !target.equals(front)
                && pm.getLeanbackLaunchIntentForPackage(front) != null;
        switch (BOOT.onBootCompleted(target.equals(front), appInFront, amazonHome,
                !prefs.isOldHomeMethod(), SystemClock.elapsedRealtime())) {
            case TARGET_IN_FRONT:
                Log.i(HijackService.TAG, "Boot (BOOT_COMPLETED): target already in front");
                return;
            case APP_IN_FRONT:
                Log.i(HijackService.TAG, "Boot (BOOT_COMPLETED): " + front
                        + " is in front, skipping the boot launch");
                return;
            case LEFT_TO_SERVICE:
                // 16:57:01 on 2026-12-30: a second start here threw the user out of the
                // device settings, 36 s after the service had started the target.
                Log.i(HijackService.TAG, "Boot (BOOT_COMPLETED): the service already started "
                        + target + ", " + (front != null ? front : "no window") + " in front,"
                        + " nothing to do");
                return;
            default:
                break;
        }

        // Mirror HijackService.launchTarget: the target's home page, and CATEGORY_HOME
        // if it declares a HOME activity, so a Back press right after boot stops in the
        // target instead of falling through to the Amazon launcher.
        try {
            if (!TargetIntents.start(ctx, target, true, true)) {
                Log.w(HijackService.TAG, "Boot (BOOT_COMPLETED): target not launchable: " + target);
                return;
            }
            // Fire OS can finish starting Amazon Home after accepting this launch.
            // Let the accessibility service recover once if it sees that handoff.
            BOOT.onBootLaunched(SystemClock.elapsedRealtime());
            Log.i(HijackService.TAG, "Boot (BOOT_COMPLETED): launched " + target);
        } catch (Exception e) {
            Log.e(HijackService.TAG, "Boot (BOOT_COMPLETED): failed to launch " + target, e);
        }
    }
}

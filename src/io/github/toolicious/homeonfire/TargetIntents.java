// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import java.util.List;

/**
 * Starts an app the way Home on Fire opens it: the Home redirect, the boot launch, the
 * config screen's launch button and the mapped buttons all come through here.
 *
 * For the target launcher this prefers its home page over its launcher entry when the
 * two differ. Couch TV's launcher entry opens its setup screen, and its home page is an
 * activity-alias that answers HOME and is only enabled once setup is done (issue #15).
 * Launchers whose HOME activity is their launcher entry (LTvLauncher, Projectivy) start
 * the same activity as before.
 */
final class TargetIntents {
    private TargetIntents() {}

    /** The app's Leanback launcher entry, else its regular launcher entry, else null. */
    static Intent appEntry(PackageManager pm, String pkg) {
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        return i;
    }

    /** True if the package has an enabled activity that handles HOME. */
    static boolean canHandleHome(PackageManager pm, String pkg) {
        return !queryHome(pm, pkg).isEmpty();
    }

    /**
     * The app's own home page, or null when it is the same activity as {@code entry} or
     * the app has none. Only enabled, exported activities count, since nothing else can
     * be started from here. Aliases are compared by the activity they point to.
     */
    static Intent homePage(PackageManager pm, String pkg, Intent entry) {
        String entryActivity = realActivity(pm, entry.getComponent());
        ActivityInfo found = null;
        for (ResolveInfo ri : queryHome(pm, pkg)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null || !ai.exported) continue;
            String real = ai.targetActivity != null ? ai.targetActivity : ai.name;
            if (real.equals(entryActivity)) return null;
            if (found == null) found = ai;
        }
        if (found == null) return null;
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setComponent(new ComponentName(found.packageName, found.name));
        return i;
    }

    /**
     * The intent {@link #start} tries first, ready to be sent by somebody else, or null if
     * the app has no launcher entry. Same parameters as there.
     */
    static Intent intentFor(Context ctx, String pkg, boolean asTarget, boolean homeCategory) {
        PackageManager pm = ctx.getPackageManager();
        Intent entry = appEntry(pm, pkg);
        if (entry == null) return null;
        Intent page = asTarget ? homePage(pm, pkg, entry) : null;
        return prepare(page != null ? page : entry, homeCategory && canHandleHome(pm, pkg));
    }

    /**
     * Starts {@code pkg} as a new task.
     *
     * @param asTarget the app is the target launcher, so its home page goes first. If
     *   that start fails, the launcher entry is started instead.
     * @param homeCategory add CATEGORY_HOME when the app handles HOME, so a Back press
     *   inside it stops there instead of falling through to Amazon's launcher
     * @return false if the app has no launcher entry
     * @throws RuntimeException if starting the launcher entry fails
     */
    static boolean start(Context ctx, String pkg, boolean asTarget, boolean homeCategory) {
        PackageManager pm = ctx.getPackageManager();
        Intent entry = appEntry(pm, pkg);
        if (entry == null) return false;
        boolean home = homeCategory && canHandleHome(pm, pkg);
        if (asTarget) {
            Intent page = homePage(pm, pkg, entry);
            if (page != null) {
                try {
                    ctx.startActivity(prepare(page, home));
                    Log.i(HijackService.TAG, "Started the home page " + page.getComponent()
                            .flattenToShortString());
                    return true;
                } catch (RuntimeException e) {
                    Log.w(HijackService.TAG, "Home page of " + pkg
                            + " failed to start, using the launcher entry", e);
                }
            }
        }
        ctx.startActivity(prepare(entry, home));
        return true;
    }

    // addCategory must come before setFlags, which replaces all flags.
    private static Intent prepare(Intent i, boolean home) {
        if (home) i.addCategory(Intent.CATEGORY_HOME);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    private static List<ResolveInfo> queryHome(PackageManager pm, String pkg) {
        Intent probe = new Intent(Intent.ACTION_MAIN);
        probe.addCategory(Intent.CATEGORY_HOME);
        probe.setPackage(pkg);
        return pm.queryIntentActivities(probe, 0);
    }

    private static String realActivity(PackageManager pm, ComponentName cn) {
        if (cn == null) return null;
        try {
            ActivityInfo ai = pm.getActivityInfo(cn, 0);
            return ai.targetActivity != null ? ai.targetActivity : ai.name;
        } catch (PackageManager.NameNotFoundException e) {
            return cn.getClassName();
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;

/**
 * Invisible activity in a task of its own that waits in the background. {@link HomeService}
 * needs it on Fire OS 6 for two things.
 *
 * It gets the launcher past the wait after Home. Android 7.1 queues every start for 5 s
 * after a Home press, also one from the alarm service. But {@code AppTask.moveToFront()}
 * checks that lock as the system, so this task comes to the front right away. And
 * {@code ActivityStarter} skips the lock for the app whose activity is resumed, so from here
 * the launcher starts at once. Android 5 and 6 check the lock as us, so there the task stays
 * where it is and {@link TaskLaunch} falls back.
 *
 * It also makes {@link FrontCheck} work, which tells whether Amazon home is in front.
 *
 * Whenever it comes to the front, it goes back right after, with or without a launcher to
 * start. Its window takes no keys and no touches.
 */
public final class JumpActivity extends Activity {

    /** It goes back within a few ms. If it is still there after this long, it closes itself. */
    private static final long STUCK_MS = 1_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable closeIfStuck = new Runnable() {
        @Override public void run() {
            Log.w(HijackService.TAG, "Our own task did not go back, closing it");
            finish();
        }
    };

    /** Puts the task in place. It comes to the front once and goes back by itself. */
    static void create(Context ctx) {
        ctx.startActivity(new Intent(ctx, JumpActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    /** The task, or null if it is not there or has no activity left. */
    static ActivityManager.AppTask find(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        ComponentName self = new ComponentName(ctx, JumpActivity.class);
        for (ActivityManager.AppTask task : am.getAppTasks()) {
            try {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                // The id is -1 for a task that is only left in the list of recent apps.
                if (info.id != -1 && info.baseIntent != null
                        && self.equals(info.baseIntent.getComponent())) {
                    return task;
                }
            } catch (RuntimeException e) {
                // This task went away in the meantime.
            }
        }
        return null;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        overridePendingTransition(0, 0);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.postDelayed(closeIfStuck, STUCK_MS);
        HomeService.onOwnTaskInFront(this);
        moveTaskToBack(true);
        overridePendingTransition(0, 0);
        HomeService.onOwnTaskBack();
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(closeIfStuck);
        overridePendingTransition(0, 0);
    }
}

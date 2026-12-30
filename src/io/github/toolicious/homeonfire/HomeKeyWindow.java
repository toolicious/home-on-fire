// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * An invisible one-pixel overlay window that hears about Home presses, see
 * {@link HomePress}. {@link HijackService} holds it, or on Fire OS 6 {@link HomeService}.
 *
 * On a Home press the window manager calls {@code closeSystemDialogs("homekey")} on every
 * window that has a surface, and ViewRootImpl hands that to the window's root view as
 * {@code View.onCloseSystemDialogs(String)}. That method is hidden in the SDK (greylist
 * on Android 10, 11 and 14), so {@link Root} declares it without {@code @Override}, and
 * ART links it as an override at runtime.
 *
 * The window lives on its own thread. The main thread of the service can be stuck in
 * node queries for over a second, and the time of each message has to be right, or two
 * quick presses would look further apart than they were. The thread only takes the time
 * and hands the message to the service's main thread.
 */
final class HomeKeyWindow {

    /** Receives each message on the main thread, with the time it reached the window. */
    interface Listener {
        void onSystemDialogsClosed(String reason, long at, long uptimeAt);
    }

    private final Context context;
    private final WindowManager windowManager;
    private final Handler mainHandler;
    /** TYPE_ACCESSIBILITY_OVERLAY, or TYPE_SYSTEM_ALERT without an accessibility service. */
    private final int type;
    private final Listener listener;
    private HandlerThread thread;
    private Handler handler;
    /** Touched on the window thread only. */
    private Root root;
    private volatile boolean failed;

    HomeKeyWindow(Context context, WindowManager windowManager, Handler mainHandler, int type,
                  Listener listener) {
        this.context = context;
        this.windowManager = windowManager;
        this.mainHandler = mainHandler;
        this.type = type;
        this.listener = listener;
    }

    /** Whether Android refused the window. */
    boolean hasFailed() {
        return failed;
    }

    /** Starts the thread and adds the window there. A failure is logged, nothing else. */
    void start() {
        if (thread != null) return;
        try {
            thread = new HandlerThread("HomeOnFire-homekey");
            thread.start();
            handler = new Handler(thread.getLooper());
        } catch (RuntimeException e) {
            failed = true;
            Log.w(HijackService.TAG, "Home key window: no thread", e);
            thread = null;
            return;
        }
        handler.post(new Runnable() {
            @Override public void run() { attach(); }
        });
    }

    /** Removes the window on its thread, then ends the thread. */
    void stop() {
        if (thread == null) return;
        handler.post(new Runnable() {
            @Override public void run() {
                detach();
                Looper looper = Looper.myLooper();
                if (looper != null) looper.quitSafely();
            }
        });
        thread = null;
        handler = null;
    }

    private void attach() {
        try {
            Root view = new Root(context, mainHandler, listener);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSPARENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            // Invisible, but the view itself stays VISIBLE: a window without a surface
            // gets no message.
            lp.alpha = 0f;
            windowManager.addView(view, lp);
            root = view;
            Log.i(HijackService.TAG, "Home key window added");
        } catch (Exception e) {
            failed = true;
            Log.w(HijackService.TAG, "Home key window failed, Home presses are "
                    + (type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            ? "inferred from Amazon home as before" : "not heard"), e);
        }
    }

    private void detach() {
        if (root == null) return;
        try {
            // Immediate, because the thread ends right after and a queued removal would
            // be dropped with it.
            windowManager.removeViewImmediate(root);
        } catch (Exception e) {
            Log.w(HijackService.TAG, "Home key window removal failed", e);
        }
        root = null;
    }

    /** Root view of the window. */
    static final class Root extends View {
        private final Handler mainHandler;
        private final Listener listener;

        Root(Context context, Handler mainHandler, Listener listener) {
            super(context);
            this.mainHandler = mainHandler;
            this.listener = listener;
            // Keeps this window out of the accessibility events the service tracks.
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        /** Hidden in the SDK, called by ViewRootImpl. See the class comment. */
        public void onCloseSystemDialogs(final String reason) {
            final long at = System.currentTimeMillis();
            final long uptimeAt = SystemClock.uptimeMillis();
            mainHandler.post(new Runnable() {
                @Override public void run() { listener.onSystemDialogsClosed(reason, at, uptimeAt); }
            });
        }
    }
}

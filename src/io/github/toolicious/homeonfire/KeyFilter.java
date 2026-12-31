// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Applies the "Fix volume or sound problems" option (issue #14) to the running
 * service. {@link KeyFilterGate} decides, this class switches
 * {@code FLAG_REQUEST_FILTER_KEY_EVENTS} with {@code setServiceInfo()} and logs it.
 *
 * With the option off it never calls {@code setServiceInfo()}. The one exception is a
 * filter the system still reports off from an earlier run, which is put back once.
 *
 * Switching is posted, so it runs after the event that asked for it has been handled.
 * A redirect from Amazon home therefore starts the target first and pays for the switch
 * afterwards. The gate takes the time of the request, so {@code keysUnseenSince} is off
 * by one turn of the main loop at most.
 */
final class KeyFilter {

    private final AccessibilityService service;
    private final Prefs prefs;
    private final Handler handler;
    private final KeyFilterGate gate = new KeyFilterGate();

    /** What the system reported after the last switch. */
    private boolean applied;
    /** Window or reason behind the pending switch, for the log. */
    private String reason;

    private final Runnable sync = new Runnable() {
        @Override public void run() { apply(); }
    };

    KeyFilter(AccessibilityService service, Prefs prefs, Handler handler) {
        this.service = service;
        this.prefs = prefs;
        this.handler = handler;
    }

    /**
     * The service connected. Reads the flag from the system instead of assuming the XML
     * value: the system keeps a flag set at runtime across a restart of our process.
     *
     * @param front what the window in front asks for
     */
    void onConnected(KeyFilterGate.Need front) {
        applied = systemFilterOn();
        gate.reset(applied);
        if (applied) return;
        if (!prefs.isSkipKeysInApps()) {
            step(gate.request(KeyFilterGate.Need.ON, System.currentTimeMillis()),
                    "option is off, put back after a restart");
        } else {
            step(gate.request(front, System.currentTimeMillis()), "service connected");
        }
    }

    /** A window or focus event asks for {@code need}. Does nothing with the option off. */
    void onWindow(KeyFilterGate.Need need, String what) {
        if (!prefs.isSkipKeysInApps()) return;
        step(gate.request(need, System.currentTimeMillis()), what);
    }

    /** Every key the service sees. Tracks held keys while the option is on. */
    void onKey(KeyEvent event) {
        if (!prefs.isSkipKeysInApps()) return;
        boolean isDown = event.getAction() == KeyEvent.ACTION_DOWN;
        KeyFilterGate.Step s = gate.onKey(event.getKeyCode(), isDown, event.getRepeatCount(),
                System.currentTimeMillis());
        if (s == KeyFilterGate.Step.SWITCH) {
            reason = "key " + event.getKeyCode() + " came up";
            post();
        }
    }

    /** The config screen switched the option. Off puts the filter back at once. */
    void onOptionChanged() {
        if (prefs.isSkipKeysInApps()) return;
        step(gate.request(KeyFilterGate.Need.ON, System.currentTimeMillis()), "option turned off");
    }

    /** See {@link KeyFilterGate#keysUnseenSince}. */
    boolean keysUnseenSince(long t) {
        return gate.keysUnseenSince(t);
    }

    private void step(KeyFilterGate.Step s, String what) {
        if (s == KeyFilterGate.Step.SWITCH) {
            reason = what;
            post();
        } else if (s == KeyFilterGate.Step.HELD) {
            Log.i(HijackService.TAG, "Key filter off held back until key " + gate.heldKey()
                    + " is released" + forLog(what));
        }
    }

    /** The reason can name the app in front, so only verbose logging shows it. */
    private String forLog(String what) {
        return prefs.isVerboseLogging() ? " (" + what + ")" : "";
    }

    private void post() {
        handler.removeCallbacks(sync);
        handler.post(sync);
    }

    private void apply() {
        boolean want = gate.isOn();
        if (want == applied) return;
        long start = SystemClock.uptimeMillis();
        boolean now = applied;
        try {
            // Built on the full info the system holds. A fresh AccessibilityServiceInfo
            // would clear the event types and the other flags.
            AccessibilityServiceInfo info = service.getServiceInfo();
            if (info != null) {
                if (want) {
                    info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                } else {
                    info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                }
                service.setServiceInfo(info);
                now = systemFilterOn();
            }
        } catch (RuntimeException e) {
            Log.w(HijackService.TAG, "Key filter " + (want ? "on" : "off") + " failed", e);
        }
        applied = now;
        Log.i(HijackService.TAG, "Key filter " + (want ? "on" : "off") + forLog(reason) + " in "
                + (SystemClock.uptimeMillis() - start) + " ms"
                + (now != want ? ", but the system still reports it " + (now ? "on" : "off") : ""));
    }

    private boolean systemFilterOn() {
        AccessibilityServiceInfo info = service.getServiceInfo();
        return info == null
                || (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0;
    }
}

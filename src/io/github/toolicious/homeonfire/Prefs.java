// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.List;

/**
 * Thin wrapper around SharedPreferences holding the user choices:
 *  - target package: which app to launch in place of the Amazon launcher
 *  - home service: the background service that redirects Home on Fire OS 6
 *  - hijack enabled: master toggle for the Home-button redirect
 *  - launch on boot: start the target app once at device boot
 *  - menu long-press: open our config screen on a held Menu key
 *  - verbose logging: extra logcat output for debugging the hijack
 *  - custom mappings: extra "this button opens that app" pairs
 */
public class Prefs {

    private static final String FILE = "home_on_fire";

    private static final String KEY_TARGET = "target_package";
    private static final String KEY_BOOT = "launch_on_boot";
    private static final String KEY_ENABLED = "hijack_enabled";
    private static final String KEY_VERBOSE = "verbose_logging";
    private static final String KEY_MENU_LP = "menu_longpress_launch";

    // Instant, delay-free launcher shortcuts that do NOT go through the Home
    // button (so the Fire OS 7 app-switch lock is never armed): a redirect off
    // the Amazon Apps-grid window, and a user-assigned remote keycode.
    private static final String KEY_APPS_REDIRECT = "redirect_apps_button";
    private static final String KEY_LAUNCH_KEY_ENABLED = "launch_key_enabled";
    private static final String KEY_LAUNCH_KEYCODE = "launch_keycode";
    private static final String KEY_AMAZON_KEYCODE = "amazon_keycode";

    /** No custom launch key assigned. */
    public static final int DEFAULT_LAUNCH_KEYCODE = -1;

    // Beta overlay-timing tuning (milliseconds). Read live by HijackService on
    // each redirect, written by the tuning rows in MainActivity. Only effective
    // on Fire OS 6/7, where the masking overlay actually runs.
    private static final String KEY_MASK_GRACE = "mask_grace_ms";
    private static final String KEY_MASK_HOLD = "mask_hold_ms";
    private static final String KEY_MASK_FADE = "mask_fade_ms";

    public static final int DEFAULT_MASK_GRACE = 0;
    public static final int DEFAULT_MASK_HOLD = 700;
    public static final int DEFAULT_MASK_FADE = 100;

    /** What the Fire OS 7 masking overlay shows: the loading animation, or a plain black screen. */
    private static final String KEY_MASK_BLACK = "mask_black_screen";

    /**
     * Empty by default; the user is expected to pick a target via the
     * configuration screen before anything is launched. The hijack,
     * boot launcher and "Open target" button all early-return on an
     * empty target package.
     */
    private static final String DEFAULT_TARGET = "";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
        maybeMigrateAppsToMap();
    }

    public String getTargetPackage() {
        return sp.getString(KEY_TARGET, DEFAULT_TARGET);
    }

    public void setTargetPackage(String pkg) {
        sp.edit().putString(KEY_TARGET, pkg).apply();
    }

    /** Defaults to true so a fresh install starts the target on next boot. */
    public boolean getLaunchOnBoot() {
        return sp.getBoolean(KEY_BOOT, true);
    }

    public void setLaunchOnBoot(boolean enabled) {
        sp.edit().putBoolean(KEY_BOOT, enabled).apply();
    }

    private static final String KEY_HOME_SERVICE = "home_service";

    /**
     * Fire OS 6: whether {@link HomeService} should run. Off by default, because it needs a
     * permission that only adb can grant.
     */
    public boolean isHomeServiceOn() {
        return sp.getBoolean(KEY_HOME_SERVICE, false);
    }

    public void setHomeServiceOn(boolean enabled) {
        sp.edit().putBoolean(KEY_HOME_SERVICE, enabled).apply();
    }

    /** Defaults to true so the redirect works right after install. */
    public boolean isHijackEnabled() {
        return sp.getBoolean(KEY_ENABLED, true);
    }

    public void setHijackEnabled(boolean enabled) {
        sp.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    /**
     * When true, the hijack service logs every key event and every
     * window-state event it receives. Useful for diagnosing why the
     * hijack didn't fire in a particular situation. Off by default to
     * keep production logs clean.
     */
    public boolean isVerboseLogging() {
        return sp.getBoolean(KEY_VERBOSE, false);
    }

    public void setVerboseLogging(boolean enabled) {
        sp.edit().putBoolean(KEY_VERBOSE, enabled).apply();
    }

    /**
     * When true, a long press of the remote's Menu key opens this
     * configuration app. Useful as a "from anywhere" shortcut into
     * Home on Fire without having to navigate to its tile.
     */
    public boolean isMenuLongPressLaunch() {
        return sp.getBoolean(KEY_MENU_LP, true);
    }

    public void setMenuLongPressLaunch(boolean enabled) {
        sp.edit().putBoolean(KEY_MENU_LP, enabled).apply();
    }

    private static final String KEY_SKIP_KEYS_IN_APPS = "skip_keys_in_apps";

    /**
     * When true, the service stops filtering keys while another app is in front, see
     * {@link KeyFilter}. Off by default (issue #14).
     */
    public boolean isSkipKeysInApps() {
        return sp.getBoolean(KEY_SKIP_KEYS_IN_APPS, false);
    }

    public void setSkipKeysInApps(boolean enabled) {
        sp.edit().putBoolean(KEY_SKIP_KEYS_IN_APPS, enabled).apply();
    }

    private static final String KEY_OLD_HOME_METHOD = "old_home_method";

    /**
     * When true, Home presses are read from the Amazon home window again, as in 1.5.2: no
     * {@link HomeKeyWindow}, and no alarm start on Fire OS 7. Off by default, a way out for
     * devices where the newer method causes trouble.
     */
    public boolean isOldHomeMethod() {
        return sp.getBoolean(KEY_OLD_HOME_METHOD, false);
    }

    public void setOldHomeMethod(boolean enabled) {
        sp.edit().putBoolean(KEY_OLD_HOME_METHOD, enabled).apply();
    }

    private static final String KEY_MIN_FUTURITY_NOTE = "min_futurity_note";

    /** Fire OS 7: see {@link AlarmConstants.Access#readNote}. */
    String getMinFuturityNote() {
        return sp.getString(KEY_MIN_FUTURITY_NOTE, null);
    }

    /**
     * Null clears it. Written with commit(), because it has to be on disk before the system
     * setting changes.
     */
    @android.annotation.SuppressLint("ApplySharedPref")
    boolean setMinFuturityNote(String note) {
        return sp.edit().putString(KEY_MIN_FUTURITY_NOTE, note).commit();
    }

    private static final String KEY_BOOT_START_COUNT = "boot_start_count";

    /**
     * {@code Settings.Global.BOOT_COUNT} of the boot whose start the service took, so a
     * service that connects again in the same boot (an update, a toggle) leaves it alone.
     */
    public int getBootStartCount() {
        return sp.getInt(KEY_BOOT_START_COUNT, -1);
    }

    public void setBootStartCount(int count) {
        sp.edit().putInt(KEY_BOOT_START_COUNT, count).apply();
    }

    // KEY_APPS_REDIRECT is legacy: the old standalone "Replace Apps button" toggle. It
    // is only read once by maybeMigrateAppsToMap() to fold that setting into the launcher
    // slot, then cleared. No runtime code consumes it anymore.

    /**
     * Master toggle for the custom launch key. Kept separate from the
     * assigned keycode so the user can switch the feature off without
     * losing which button they picked. The key only fires when this is
     * true AND a keycode is assigned. Off by default.
     */
    public boolean isLaunchKeyEnabled() {
        return sp.getBoolean(KEY_LAUNCH_KEY_ENABLED, false);
    }

    public void setLaunchKeyEnabled(boolean enabled) {
        sp.edit().putBoolean(KEY_LAUNCH_KEY_ENABLED, enabled).apply();
    }

    /**
     * Keycode of a remote button the user assigned to open the target
     * launcher directly (no Home-button detour, so no Fire OS 7 delay).
     * {@link #DEFAULT_LAUNCH_KEYCODE} (-1) means none assigned. Gated by
     * {@link #isLaunchKeyEnabled()}.
     */
    public int getLaunchKeycode() {
        return sp.getInt(KEY_LAUNCH_KEYCODE, DEFAULT_LAUNCH_KEYCODE);
    }

    public void setLaunchKeycode(int keyCode) {
        sp.edit().putInt(KEY_LAUNCH_KEYCODE, keyCode).apply();
    }

    /**
     * Keycode of a remote button the user assigned to open the Amazon home
     * screen (an escape from the redirect back to the stock launcher). -1 means
     * none. Also gated by {@link #isLaunchKeyEnabled()}.
     */
    public int getAmazonKeycode() {
        return sp.getInt(KEY_AMAZON_KEYCODE, DEFAULT_LAUNCH_KEYCODE);
    }

    public void setAmazonKeycode(int keyCode) {
        sp.edit().putInt(KEY_AMAZON_KEYCODE, keyCode).apply();
    }

    // A "Map custom buttons" slot can be bound to either a keycode (the button
    // sends a key) OR a window trigger (the button opens an Amazon app, e.g. Apps,
    // Live TV, Guide, which emit no keycode). The window binding is a single
    // "package/activity" string per slot; "" means none. Learning sets one form
    // and clears the other, so a slot is never both at once.
    private static final String KEY_LAUNCH_WINDOW = "launch_window";
    private static final String KEY_AMAZON_WINDOW = "amazon_window";

    /** No window binding for this slot. */
    public static final String NO_WINDOW = "";

    // The two escape gestures that leave the target for Amazon's home. Both default to
    // on (the behavior that shipped before they were configurable). They are separate
    // because the complaints about them are separate: the long-press swallows the panel
    // a remote's settings button also opens (issue #5) and hides its tiles (issue #7),
    // while the double-press surprises users who simply press Home twice impatiently.
    private static final String KEY_ESCAPE_LONGPRESS = "escape_longpress";
    private static final String KEY_ESCAPE_DOUBLEPRESS = "escape_doublepress";

    /** Long-press Home acts as an escape to Amazon's home (and back). */
    public boolean isEscapeLongPress() {
        return sp.getBoolean(KEY_ESCAPE_LONGPRESS, true);
    }

    public void setEscapeLongPress(boolean enabled) {
        sp.edit().putBoolean(KEY_ESCAPE_LONGPRESS, enabled).apply();
    }

    /** A second Home press within the debounce window escapes to Amazon's home. */
    public boolean isEscapeDoublePress() {
        return sp.getBoolean(KEY_ESCAPE_DOUBLEPRESS, true);
    }

    public void setEscapeDoublePress(boolean enabled) {
        sp.edit().putBoolean(KEY_ESCAPE_DOUBLEPRESS, enabled).apply();
    }

    /**
     * Stable sentinel for the ⊞ Apps button's window binding. The Apps grid's window
     * class varies by device / Fire OS (it can be a bare android.widget.FrameLayout),
     * so instead of a captured "pkg/activity" string this fixed value is stored, and
     * HijackService matches it by PACKAGE ({@code com.amazon.venezia}). It has no slash,
     * so it never collides with a real captured "pkg/activity" binding.
     */
    public static final String APPS_WINDOW = "com.amazon.venezia";

    /** One-time flag: the old "Replace Apps button" toggle has been folded into a slot. */
    private static final String KEY_MIGRATED_APPS = "migrated_apps_to_map";

    /** Window trigger ("pkg/activity") bound to the target-launcher slot, or "". */
    public String getLaunchWindow() {
        return sp.getString(KEY_LAUNCH_WINDOW, NO_WINDOW);
    }

    public void setLaunchWindow(String pkgActivity) {
        sp.edit().putString(KEY_LAUNCH_WINDOW, pkgActivity).apply();
    }

    /** Window trigger ("pkg/activity") bound to the Amazon-home slot, or "". */
    public String getAmazonWindow() {
        return sp.getString(KEY_AMAZON_WINDOW, NO_WINDOW);
    }

    public void setAmazonWindow(String pkgActivity) {
        sp.edit().putString(KEY_AMAZON_WINDOW, pkgActivity).apply();
    }

    /**
     * User-defined mappings beyond the two fixed slots: any button opens any installed
     * app. Serialized by {@link CustomMap}; see there for the line format.
     */
    private static final String KEY_CUSTOM_MAPS = "custom_maps";

    /**
     * Upper bound on custom mappings. Not a layout constraint (the dialog scrolls and
     * the row behind it summarises with an ellipsis), just a sanity limit: a remote has
     * nowhere near this many spare buttons, so hitting it means something went wrong.
     */
    public static final int MAX_CUSTOM_MAPS = 20;

    /** Raw string {@link #customCache} was parsed from, so we only re-parse after a change. */
    private String customRaw;
    private List<CustomMap> customCache = Collections.emptyList();

    /**
     * The custom mappings in stored order. Read on every key event, hence the cache:
     * SharedPreferences serves the string from memory, and re-parsing only happens
     * when that string actually changed. The returned list is immutable; build a new
     * one and hand it to {@link #setCustomMaps} to change anything.
     */
    public List<CustomMap> getCustomMaps() {
        String raw = sp.getString(KEY_CUSTOM_MAPS, "");
        if (!raw.equals(customRaw)) {
            customCache = Collections.unmodifiableList(CustomMap.parse(raw));
            customRaw = raw;
        }
        return customCache;
    }

    public void setCustomMaps(List<CustomMap> maps) {
        sp.edit().putString(KEY_CUSTOM_MAPS, CustomMap.serialize(maps)).apply();
    }

    /**
     * Migrates the old standalone "Replace Apps button" toggle into the new model: if it
     * was on and the Launcher slot is still free, enable Map custom buttons and bind
     * ⊞ Apps to the Launcher slot, so updating users keep the exact same behavior. Runs
     * once (guarded by {@link #KEY_MIGRATED_APPS}); a no-op for fresh installs.
     */
    private void maybeMigrateAppsToMap() {
        if (sp.getBoolean(KEY_MIGRATED_APPS, false)) return;
        boolean appsWasOn = sp.getBoolean(KEY_APPS_REDIRECT, false);
        boolean launcherSlotFree =
                sp.getInt(KEY_LAUNCH_KEYCODE, DEFAULT_LAUNCH_KEYCODE) == DEFAULT_LAUNCH_KEYCODE
                && NO_WINDOW.equals(sp.getString(KEY_LAUNCH_WINDOW, NO_WINDOW));
        SharedPreferences.Editor e = sp.edit();
        if (appsWasOn && launcherSlotFree) {
            e.putBoolean(KEY_LAUNCH_KEY_ENABLED, true);
            e.putString(KEY_LAUNCH_WINDOW, APPS_WINDOW);
        }
        e.remove(KEY_APPS_REDIRECT); // legacy toggle, no longer consumed at runtime
        e.putBoolean(KEY_MIGRATED_APPS, true).apply();
    }

    /** Start-cover grace before the masking overlay is shown (ms). */
    public int getMaskGraceMs() {
        return clamp(sp.getInt(KEY_MASK_GRACE, DEFAULT_MASK_GRACE), 0, 1000);
    }

    public void setMaskGraceMs(int ms) {
        sp.edit().putInt(KEY_MASK_GRACE, ms).apply();
    }

    /** Opaque hold after the target window appears, before the overlay fades (ms). */
    public int getMaskHoldMs() {
        return clamp(sp.getInt(KEY_MASK_HOLD, DEFAULT_MASK_HOLD), 0, 3000);
    }

    public void setMaskHoldMs(int ms) {
        sp.edit().putInt(KEY_MASK_HOLD, ms).apply();
    }

    /** Cross-fade duration when the overlay lifts (ms). */
    public int getMaskFadeMs() {
        return clamp(sp.getInt(KEY_MASK_FADE, DEFAULT_MASK_FADE), 0, 1000);
    }

    public void setMaskFadeMs(int ms) {
        sp.edit().putInt(KEY_MASK_FADE, ms).apply();
    }

    /**
     * When true, the Fire OS 7 masking overlay is a plain black screen with a loading
     * message instead of the loading animation. Off (animation) by default. Only has an
     * effect on Fire OS 6/7, where the overlay actually runs.
     */
    public boolean isMaskBlackScreen() {
        return sp.getBoolean(KEY_MASK_BLACK, false);
    }

    public void setMaskBlackScreen(boolean black) {
        sp.edit().putBoolean(KEY_MASK_BLACK, black).apply();
    }

    /** Restores all three overlay-timing values to their defaults. */
    public void resetMaskTuning() {
        sp.edit()
                .putInt(KEY_MASK_GRACE, DEFAULT_MASK_GRACE)
                .putInt(KEY_MASK_HOLD, DEFAULT_MASK_HOLD)
                .putInt(KEY_MASK_FADE, DEFAULT_MASK_FADE)
                .apply();
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}

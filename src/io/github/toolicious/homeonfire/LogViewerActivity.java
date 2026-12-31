// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Full-screen diagnostic screen, reachable from the round button in the
 * "Verbose logging" row of {@link MainActivity} (shown while the accessibility
 * service is on). OK or Back closes it.
 *
 * It shows the current runtime state first (Fire OS / Android version,
 * whether our accessibility service is actually <em>bound</em>, the chosen
 * target, granted permissions, feature toggles) and then a best-effort
 * tail of this app's own logcat output. The point is that a tester can
 * photograph one screen with their phone instead of setting up adb: a
 * single picture already answers most "is it working, and if not why"
 * questions. Nothing leaves the device; reading our own log via logcat
 * needs no extra permission and only ever returns this app's own lines.
 *
 * Next to the status card sits a "Troubleshooting" column with switches for
 * special cases: "Fix volume or sound problems" (issue #14) and "Use the old
 * Home method". Each shows just its name, and the bottom bar explains the
 * focused one, as on the main screen. Apart from those switches the screen is
 * read-only. On Fire OS 6 the column is left out, because both switches are about
 * the accessibility service. The card then shows {@link HomeService} and its
 * permission. The screen is built fully programmatically, matching the rest of the
 * app (no XML layouts, no AppCompat).
 */
@SuppressWarnings("deprecation")
public class LogViewerActivity extends Activity {

    private static final int OK_GREEN = 0xFF4CAF50;
    private static final int BAD_RED  = 0xFFFF6B6B;
    private static final int DIM      = 0xFF9AA0A6;
    private static final int BG       = 0xFF121212;
    private static final int CARD_BG  = 0xFF1E1E1E;
    private static final int LOG_FG   = 0xFFCAD2DA;

    private View okButton;
    /** Left part of the bottom bar: the close hint, or the tip of the focused switch. */
    private TextView hintView;
    /** The last switch row, target of UP from OK. Null on Fire OS 6. */
    private View lastOptionRow;
    /** The two values "Use the old Home method" changes. The second one is Fire OS 7 only. */
    private TextView homeButtonValue;
    private TextView homeDelayValue;
    /** Whether our accessibility service is actually bound; drives both the status row and the empty-log message. */
    private boolean serviceBound;
    /** Fire OS 6: {@link HomeService} redirects Home, not the accessibility service. */
    private boolean usesHomeService;

    /**
     * Builds the screen here and not in onCreate, so that it shows a Home press made while
     * it stayed open in the background.
     */
    @Override
    protected void onResume() {
        super.onResume();
        serviceBound = isServiceBound();
        usesHomeService = HomeService.isUsed();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        root.addView(buildTopBar());

        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(28), dp(18), dp(28), dp(24));

        content.addView(buildStatusRow());
        content.addView(buildLogSection());

        scroll.addView(content);
        // ScrollView takes the remaining height so the OK bar stays pinned.
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(buildBottomBar());
        // UP from OK always reaches the lower switch, and the ScrollView scrolls back up for
        // it when the log is long. From there, DOWN scrolls the log and then reaches OK.
        if (lastOptionRow != null) okButton.setNextFocusUpId(lastOptionRow.getId());

        setContentView(root);
        if (okButton != null) okButton.requestFocus();
    }

    /** Brand-colored title bar with the screen name and the app version. */
    private LinearLayout buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Colors.BRAND);
        bar.setPadding(dp(24), dp(12), dp(24), dp(12));
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.log_viewer_title);
        title.setTextSize(24);
        title.setTextColor(Colors.WHITE);
        bar.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView ver = new TextView(this);
        ver.setText(appVersion());
        ver.setTextSize(14);
        ver.setTextColor(0xFFF1C9C9);
        bar.addView(ver);
        return bar;
    }

    /**
     * The status card on the left and the troubleshooting column on the right, about 60 to
     * 40, so the log starts right below them. Both get the height of the taller one.
     */
    private LinearLayout buildStatusRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.addView(buildStatusCard(), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));
        if (usesHomeService) return row;
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 2f);
        right.leftMargin = dp(14);
        row.addView(buildTroubleshootingCard(), right);
        return row;
    }

    /** Right column: a heading, then one row per switch for a special case. */
    private LinearLayout buildTroubleshootingCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD_BG);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView heading = new TextView(this);
        heading.setText(R.string.log_troubleshooting);
        heading.setTextSize(15);
        heading.setTextColor(DIM);
        heading.setPadding(dp(8), 0, dp(8), dp(6));
        card.addView(heading);

        card.addView(buildKeysOption());
        lastOptionRow = buildOldHomeOption();
        card.addView(lastOptionRow);
        return card;
    }

    /** Status block: one label/value row per diagnostic fact. */
    private LinearLayout buildStatusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD_BG);
        card.setPadding(dp(20), dp(10), dp(20), dp(10));

        Prefs prefs = new Prefs(this);

        addRow(card, "Fire OS", fireOsVersion(), Colors.WHITE);
        addRow(card, "Android", Build.VERSION.RELEASE + "  (API " + Build.VERSION.SDK_INT + ")",
                Colors.WHITE);
        addRow(card, "Device", Build.MODEL + " / " + Build.DEVICE, Colors.WHITE);

        if (usesHomeService) addHomeServiceRows(card); else addAccessibilityRows(card);

        String target = prefs.getTargetPackage();
        if (target == null || target.isEmpty()) {
            addRow(card, "Target", "(none set)", BAD_RED);
        } else {
            boolean installed = isInstalled(target);
            addRow(card, "Target", target + (installed ? "  ✓" : "  (not installed)"),
                    installed ? Colors.WHITE : BAD_RED);
        }

        if (!usesHomeService) {
            boolean wss = AccessibilityHelper.hasWriteSecureSettings(this);
            addRow(card, "Write secure settings", wss ? "granted" : "not granted",
                    wss ? OK_GREEN : DIM);
        }
        addRow(card, "Replace Home", prefs.isHijackEnabled() ? "on" : "off", DIM);
        homeButtonValue = addRow(card, "Home button", "", DIM);
        // Fire OS 7 and older hold back a launch after Home.
        if (Build.VERSION.SDK_INT <= 28) homeDelayValue = addRow(card, "Home delay", "", DIM);
        // Somebody else may have changed the alarm setting. The next Home press would put it
        // back, so do that now, or the row below shows a delay that is not there.
        if (serviceBound) HijackService.onHomeOptionsChanged(this);
        updateHomeRows(prefs);
        addRow(card, "Launch on boot", prefs.getLaunchOnBoot() ? "on" : "off", DIM);
        if (!usesHomeService) addButtonAppsRow(card);

        return card;
    }

    private void addAccessibilityRows(LinearLayout card) {
        boolean bound = serviceBound;
        addRow(card, "Accessibility", bound ? "BOUND" : "NOT BOUND",
                bound ? OK_GREEN : BAD_RED);

        // Setting vs. actually-bound: a mismatch (set but not bound) is the
        // signature of a firmware/profile-owner lockdown, so flag it red.
        boolean inSettings = AccessibilityHelper.isOurServiceEnabled(this);
        addRow(card, "In settings", inSettings ? "enabled" : "off",
                (inSettings == bound) ? DIM : BAD_RED);
    }

    private void addHomeServiceRows(LinearLayout card) {
        String since = HomeService.runningSince();
        addRow(card, "Background service", since != null ? "running since " + since : "stopped",
                since != null ? OK_GREEN : BAD_RED);
        boolean allowed = HomeService.isOverlayAllowed(this);
        addRow(card, "Overlay permission", allowed ? "granted" : "missing",
                allowed ? OK_GREEN : BAD_RED);
    }

    private void updateHomeRows(Prefs prefs) {
        // Whether this device tells the service about Home presses (HomePress). Needed
        // in reports from Fire OS builds we cannot test.
        boolean announced = usesHomeService
                ? HomeService.homePressAnnounced() : HijackService.homePressAnnounced();
        homeButtonValue.setText(!usesHomeService && prefs.isOldHomeMethod() ? "old method"
                : announced ? "announced by Fire OS" : "no message yet");
        homeButtonValue.setTextColor(announced ? OK_GREEN : DIM);
        if (homeDelayValue != null) {
            homeDelayValue.setText(usesHomeService
                    ? HomeService.homeDelay(this) : HijackService.homeDelay(this, prefs));
        }
    }

    /** Apps behind the branded remote buttons, as package and display name. */
    private static final String[][] BUTTON_APPS = {
            {"com.amazon.tv.livetv", "Live TV"},
            {"com.amazon.firebat", "Prime Video"},
            {"com.amazon.venezia", "Appstore"},
    };

    /**
     * Debloat guides disable some of these apps. Their button then only brings
     * back the launcher, and a tester without a PC at the device can't check the
     * package state, so the screen lists it.
     */
    private void addButtonAppsRow(LinearLayout card) {
        StringBuilder disabled = new StringBuilder();
        StringBuilder missing = new StringBuilder();
        for (String[] app : BUTTON_APPS) {
            android.content.pm.ApplicationInfo ai;
            try {
                ai = getPackageManager().getApplicationInfo(app[0], 0);
            } catch (Exception e) {
                ai = null;
            }
            StringBuilder list = ai == null ? missing : (!ai.enabled ? disabled : null);
            if (list == null) continue;
            if (list.length() > 0) list.append(", ");
            list.append(app[1]);
        }
        StringBuilder value = new StringBuilder();
        if (disabled.length() > 0) value.append("disabled: ").append(disabled);
        if (missing.length() > 0) {
            if (value.length() > 0) value.append("; ");
            value.append("not installed: ").append(missing);
        }
        addRow(card, "Button apps", value.length() > 0 ? value.toString() : "all enabled",
                disabled.length() > 0 ? BAD_RED : DIM);
    }

    /** Called when a switch in the troubleshooting column was toggled. */
    private interface OptionListener {
        void onToggled(boolean on);
    }

    /** "Fix volume or sound problems" (pref {@code skip_keys_in_apps}, issue #14). */
    private LinearLayout buildKeysOption() {
        final Prefs prefs = new Prefs(this);
        return buildOption(R.string.switch_keys, getText(R.string.switch_keys_tip),
                prefs.isSkipKeysInApps(), new OptionListener() {
                    @Override public void onToggled(boolean on) {
                        prefs.setSkipKeysInApps(on);
                        HijackService.onKeyFilterOptionChanged();
                        if (on) showKeyCodeButtonsToast(prefs);
                    }
                });
    }

    /** "Use the old Home method" (pref {@code old_home_method}), a way back to 1.5.2. */
    private LinearLayout buildOldHomeOption() {
        final Prefs prefs = new Prefs(this);
        String tip = getString(R.string.switch_old_home_tip);
        if (Build.VERSION.SDK_INT <= 28) tip += " " + getString(R.string.switch_old_home_tip_fos7);
        return buildOption(R.string.switch_old_home, KeyBadges.wrap(this, tip),
                prefs.isOldHomeMethod(), new OptionListener() {
                    @Override public void onToggled(boolean on) {
                        prefs.setOldHomeMethod(on);
                        HijackService.onHomeOptionsChanged(LogViewerActivity.this);
                        updateHomeRows(prefs);
                    }
                });
    }

    /**
     * One switch of the troubleshooting column: a focusable row with the switch and its
     * name, like the switch rows on the main screen. While it has the focus, the bottom bar
     * shows {@code tip}. OK toggles it. The screen opens with the focus on OK, so the lower
     * row is one press of UP away.
     */
    private LinearLayout buildOption(int titleRes, final CharSequence tip, boolean checked,
                                     final OptionListener listener) {
        final LinearLayout row = new LinearLayout(this);
        row.setId(View.generateViewId());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(getDrawable(R.drawable.row_focus_bg));

        final Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setFocusable(false);
        sw.setClickable(false);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.rightMargin = dp(12);
        row.addView(sw, swLp);

        TextView title = new TextView(this);
        title.setText(titleRes);
        title.setTextSize(17);
        title.setTextColor(Colors.NEUTRAL);
        row.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                showTip(hasFocus ? tip : null);
            }
        });

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !sw.isChecked();
                sw.setChecked(on);
                listener.onToggled(on);
            }
        });
        return row;
    }

    /** Shows {@code tip} in the bottom bar, or the close hint for null. */
    private void showTip(CharSequence tip) {
        if (hintView != null) hintView.setText(tip != null ? tip : CLOSE_HINT);
    }

    /**
     * Turning the option on: names the mapped buttons that send a key code, since those
     * stop working inside other apps.
     */
    private void showKeyCodeButtonsToast(Prefs prefs) {
        List<String> names = KeyBadges.keyCodeButtonNames(this, prefs);
        if (names.isEmpty()) return;
        String joined = android.text.TextUtils.join(", ", names);
        Toast.makeText(this, getString(names.size() == 1
                ? R.string.toast_keys_one : R.string.toast_keys_many, joined),
                Toast.LENGTH_LONG).show();
    }

    /**
     * Heading + the log box. Real log lines are shown verbatim in
     * monospace. When there are none, a context-aware explanation takes
     * their place (in normal type for readability): if the service is
     * bound there simply are no events yet; if it is not bound, this Fire
     * OS build blocks it, so there is nothing to record and nothing to fix.
     * On Fire OS 6 the status rows above already say if something is missing.
     */
    private LinearLayout buildLogSection() {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setPadding(0, dp(18), 0, 0);

        TextView heading = new TextView(this);
        heading.setText("Recent log (tag HomeOnFire)");
        heading.setTextSize(15);
        heading.setTextColor(DIM);
        heading.setPadding(dp(2), 0, 0, dp(8));
        sec.addView(heading);

        TextView log = new TextView(this);
        log.setTextSize(13);
        log.setBackgroundColor(CARD_BG);
        log.setPadding(dp(16), dp(14), dp(16), dp(14));

        String tail = readOwnLog();
        if (!tail.isEmpty()) {
            log.setTypeface(Typeface.MONOSPACE);
            log.setTextColor(LOG_FG);
            log.setText(tail);
        } else {
            log.setTextColor(DIM);
            log.setLineSpacing(dp(2), 1f);
            log.setText(serviceBound || usesHomeService
                    ? "No events captured yet. Press Home or open the target app, then reopen this screen."
                    : "This Fire OS build blocks third-party accessibility services (shown as \"NOT BOUND\" above), so Home on Fire's Home-button redirect never starts and has nothing to record. This is an Amazon firmware restriction, not a missing setting or a bug, so there is nothing to enable or fix here.");
        }
        sec.addView(log);
        return sec;
    }

    private static final String CLOSE_HINT = "Press ◀ Back or OK to close";

    /**
     * Bottom bar: hint on the left, focusable OK button on the right. The hint uses the
     * size of the tip box on the main screen, so a switch tip reads from the couch.
     */
    private LinearLayout buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Colors.TIP_BG);
        bar.setPadding(dp(24), dp(10), dp(24), dp(10));
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView hint = new TextView(this);
        hint.setText(CLOSE_HINT);
        hint.setTextSize(16);
        hint.setTextColor(Colors.NEUTRAL);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.rightMargin = dp(16);
        bar.addView(hint, hintLp);
        hintView = hint;

        TextView ok = new TextView(this);
        ok.setText(R.string.info_dialog_ok);
        ok.setTextSize(17);
        ok.setGravity(Gravity.CENTER);
        ok.setTextColor(Colors.WHITE);
        ok.setBackground(getDrawable(R.drawable.row_focus_bg));
        ok.setFocusable(true);
        ok.setClickable(true);
        ok.setPadding(dp(30), dp(8), dp(30), dp(8));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(ok);
        okButton = ok;
        return bar;
    }

    /**
     * Adds a tightly-spaced "label   value" row, the value tinted with
     * {@code valueColor}. Vertical padding is kept small and the default
     * font padding is removed so the status block reads as a compact table
     * rather than a loosely-spaced list. Returns the view with the value.
     */
    private TextView addRow(LinearLayout parent, String label, String value, int valueColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(2));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(15);
        l.setTextColor(DIM);
        l.setIncludeFontPadding(false);
        row.addView(l, new LinearLayout.LayoutParams(
                dp(190), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(15);
        v.setTextColor(valueColor);
        v.setIncludeFontPadding(false);
        row.addView(v, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        parent.addView(row);
        return v;
    }

    /** True if our HijackService is in the list of currently bound services. */
    private boolean isServiceBound() {
        try {
            AccessibilityManager am =
                    (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (AccessibilityServiceInfo si : list) {
                String id = si.getId();
                if (id != null && id.startsWith(getPackageName())) return true;
            }
        } catch (Exception ignored) {
            // Treat any lookup failure as "not bound".
        }
        return false;
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String appVersion() {
        return "v" + AppInfo.versionName(this);
    }

    private String fireOsVersion() {
        return AppInfo.fireOsVersion();
    }

    /** How many of our own log lines the viewer keeps, newest last. */
    private static final int MAX_LOG_LINES = 400;

    /**
     * Best-effort tail of our own logcat (own-UID lines only, no permission
     * needed). The "--------- beginning of system/main" lines logcat prints
     * at each buffer boundary are stripped, so a build where the service has
     * never produced a line shows as genuinely empty rather than as a lone
     * marker.
     *
     * No -t: logcat takes its tail count off the whole device log before the
     * filter runs, so on a chatty device the last 400 lines hold a handful of
     * ours and the part worth reading is already gone. Dump everything we wrote
     * and cut it down here.
     */
    private String readOwnLog() {
        // Keep the newest lines while reading: a head cap would drop exactly those, and
        // holding the whole dump first costs memory for nothing.
        java.util.List<String> tail = AppInfo.runCmdTail(
                new String[]{"logcat", "-d", "-v", "time", "HomeOnFire:V", "*:S"},
                MAX_LOG_LINES,
                new AppInfo.LineFilter() {
                    @Override
                    public boolean skip(String line) {
                        // logcat's "--------- beginning of main" buffer markers
                        return line.trim().startsWith("---------");
                    }
                });
        return android.text.TextUtils.join("\n", tail).trim();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}

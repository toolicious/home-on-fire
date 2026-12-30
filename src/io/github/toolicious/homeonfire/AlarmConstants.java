// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The system setting {@code alarm_manager_constants}, read the way Android's
 * {@code KeyValueListParser} reads it: pairs such as {@code min_futurity=0}, separated by
 * commas. The last pair of a key wins, and one broken pair makes Android ignore them all.
 *
 * {@link AlarmStarter} needs {@code min_futurity} at 0, and {@link #sync} takes care of
 * that. adb or another app may use the setting too, so the other pairs stay as they are.
 *
 * Plain Java without Android classes, so test/AlarmConstantsTest.java can drive it.
 */
final class AlarmConstants {

    static final String SETTING = "alarm_manager_constants";

    /** How many ms ahead an alarm has to be at least. Android 9 ships with 5000. */
    private static final String MIN_FUTURITY = "min_futurity";

    /** The setting itself, and our note of the value from before our change. */
    interface Access {
        String readSetting();

        /** Null clears the setting. Returns false if the system refuses. */
        boolean writeSetting(String text);

        /** The note, or null while the setting is not changed by us. */
        String readNote();

        /** Returns true only once the note is on disk. */
        boolean writeNote(String note);

        void clearNote();
    }

    enum Change { NONE, OPENED, RESTORED, REFUSED }

    /** Note for a setting that had no {@code min_futurity} pair. */
    private static final String NO_PAIR = "";

    private final Map<String, String> pairs = new LinkedHashMap<String, String>();
    private boolean broken;

    AlarmConstants(String text) {
        if (text == null || text.isEmpty()) return;
        for (String pair : text.split(",")) {
            int sep = pair.indexOf('=');
            if (sep < 0) {
                broken = true;
                return;
            }
            pairs.put(pair.substring(0, sep).trim(), pair.substring(sep + 1).trim());
        }
    }

    /** Whether Android lets an alarm fire as soon as it is set. */
    boolean allowImmediateAlarms() {
        String ms = broken ? null : pairs.get(MIN_FUTURITY);
        if (ms == null) return false;
        try {
            return Long.parseLong(ms) <= 0L;
        } catch (NumberFormatException e) {
            return false; // Android falls back to its 5 s as well
        }
    }

    /** The setting as text, null if no pair is left. */
    private String text() {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> pair : pairs.entrySet()) {
            if (text.length() > 0) text.append(',');
            text.append(pair.getKey()).append('=').append(pair.getValue());
        }
        return text.length() == 0 ? null : text.toString();
    }

    /**
     * Opens the setting for immediate alarms, or undoes that.
     *
     * If it is open already without a note from us, somebody else did that. Then there is
     * nothing to change, and nothing to undo later. If somebody changed the value after us,
     * theirs stays.
     */
    static Change sync(boolean wanted, Access access) {
        AlarmConstants now = new AlarmConstants(access.readSetting());
        boolean open = now.allowImmediateAlarms();
        if (wanted) {
            if (open || now.broken) return Change.NONE;
            String before = now.pairs.get(MIN_FUTURITY);
            // The note goes first. If we died in between, the old value would be lost.
            if (!access.writeNote(before == null ? NO_PAIR : before)) return Change.REFUSED;
            now.pairs.put(MIN_FUTURITY, "0");
            if (access.writeSetting(now.text())) return Change.OPENED;
            access.clearNote();
            return Change.REFUSED;
        }
        String before = access.readNote();
        if (before == null) return Change.NONE;
        if (open) {
            if (before.equals(NO_PAIR)) {
                now.pairs.remove(MIN_FUTURITY);
            } else {
                now.pairs.put(MIN_FUTURITY, before);
            }
            // Without the permission the note stays, and the next call tries again.
            if (!access.writeSetting(now.text())) return Change.REFUSED;
        }
        access.clearNote();
        return open ? Change.RESTORED : Change.NONE;
    }
}

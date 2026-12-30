// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 toolicious
package io.github.toolicious.homeonfire;

import io.github.toolicious.homeonfire.AlarmConstants.Change;

/**
 * Drives {@link AlarmConstants} against a made-up system setting. build.ps1 runs it after
 * javac and stops on a failure.
 */
public final class AlarmConstantsTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name);
        }
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static final class Device implements AlarmConstants.Access {
        String setting;
        String note;
        boolean granted = true;
        boolean diskFull;
        /** Whether the note was there when the setting changed. */
        boolean noteFirst = true;

        Device(String setting) {
            this.setting = setting;
        }

        @Override public String readSetting() {
            return setting;
        }

        @Override public boolean writeSetting(String text) {
            if (!granted) return false;
            if (note == null) noteFirst = false;
            setting = text;
            return true;
        }

        @Override public String readNote() {
            return note;
        }

        @Override public boolean writeNote(String text) {
            if (diskFull) return false;
            note = text;
            return true;
        }

        @Override public void clearNote() {
            note = null;
        }

        Change on() {
            return AlarmConstants.sync(true, this);
        }

        Change off() {
            return AlarmConstants.sync(false, this);
        }
    }

    public static void main(String[] args) {
        reading();
        emptySetting();
        otherPairs();
        alreadyZero();
        changedMeanwhile();
        refused();
        System.out.println("AlarmConstantsTest: " + (checks - failures) + "/" + checks
                + " passed");
        if (failures > 0) System.exit(1);
    }

    private static boolean open(String text) {
        return new AlarmConstants(text).allowImmediateAlarms();
    }

    private static void reading() {
        check("no setting", !open(null));
        check("empty", !open(""));
        check("zero", open("min_futurity=0"));
        check("spaces", open("min_interval=60000, min_futurity = 0"));
        check("5 s", !open("min_futurity=5000"));
        check("other pair only", !open("min_interval=0"));
        check("the last pair counts", !open("min_futurity=0,min_futurity=5000"));
        check("not a number", !open("min_futurity=none"));
        check("a broken pair voids the rest", !open("min_futurity=0,broken"));
    }

    private static void emptySetting() {
        Device d = new Device(null);
        check("empty: opened", d.on() == Change.OPENED);
        check("empty: value", same(d.setting, "min_futurity=0"));
        check("empty: note first", d.noteFirst);
        check("empty: again changes nothing", d.on() == Change.NONE);
        check("empty: restored", d.off() == Change.RESTORED);
        check("empty: gone again", d.setting == null && d.note == null);
        check("empty: off again changes nothing", d.off() == Change.NONE);
    }

    private static void otherPairs() {
        Device d = new Device("min_interval=60000,min_futurity=2000,listener_timeout=5000");
        check("pairs: opened", d.on() == Change.OPENED);
        check("pairs: only ours changed", same(d.setting,
                "min_interval=60000,min_futurity=0,listener_timeout=5000"));
        // Somebody adds a pair of their own meanwhile.
        d.setting += ",max_interval=1";
        check("pairs: restored", d.off() == Change.RESTORED);
        check("pairs: old value back, new pair kept", same(d.setting,
                "min_interval=60000,min_futurity=2000,listener_timeout=5000,max_interval=1"));

        Device without = new Device("min_interval=60000");
        without.on();
        check("pairs: added", same(without.setting, "min_interval=60000,min_futurity=0"));
        without.off();
        check("pairs: removed again", same(without.setting, "min_interval=60000"));

        Device broken = new Device("broken,min_interval=60000");
        check("broken: left alone", broken.on() == Change.NONE
                && same(broken.setting, "broken,min_interval=60000") && broken.note == null);
    }

    /** From adb or another app: not ours to change, and not ours to undo. */
    private static void alreadyZero() {
        Device d = new Device("min_futurity=0");
        check("zero: nothing to do", d.on() == Change.NONE && d.note == null);
        check("zero: stays", d.off() == Change.NONE && same(d.setting, "min_futurity=0"));
    }

    private static void changedMeanwhile() {
        Device d = new Device(null);
        d.on();
        d.setting = "min_futurity=3000";
        check("changed: theirs stays", d.off() == Change.NONE
                && same(d.setting, "min_futurity=3000") && d.note == null);

        Device deleted = new Device("min_futurity=2000");
        deleted.on();
        deleted.setting = null;
        check("deleted: opened again", deleted.on() == Change.OPENED
                && same(deleted.setting, "min_futurity=0"));
        check("deleted: the deletion counts", deleted.off() == Change.RESTORED
                && deleted.setting == null);
    }

    private static void refused() {
        Device d = new Device("min_futurity=2000");
        d.granted = false;
        check("refused: no change", d.on() == Change.REFUSED
                && same(d.setting, "min_futurity=2000") && d.note == null);

        Device disk = new Device(null);
        disk.diskFull = true;
        check("no note: no change", disk.on() == Change.REFUSED && disk.setting == null);

        Device revoked = new Device("min_futurity=2000");
        revoked.on();
        revoked.granted = false;
        check("revoked: stays for now", revoked.off() == Change.REFUSED
                && same(revoked.setting, "min_futurity=0") && revoked.note != null);
        revoked.granted = true;
        check("revoked: restored later", revoked.off() == Change.RESTORED
                && same(revoked.setting, "min_futurity=2000") && revoked.note == null);
    }
}

package org.openfyt.companion;

import java.util.Map;
import java.util.TreeMap;

/** UI-thread, session-only observations. Registration may replay a cached value. */
final class SyuDiscovery {
    static int[] subscriptions() {
        int[] generic = {1000, DecoderStream.CODE, 1001, 1002, 1003, 1004, 1005, 1007, 1012, 1013, 1031, 1032};
        int[] reports = Wk2Reports.subscriptions();
        int[] passive = Wk2Observations.subscriptions();
        int[] all = java.util.Arrays.copyOf(generic, generic.length + reports.length + passive.length);
        System.arraycopy(passive, 0, all, generic.length + reports.length, passive.length);
        System.arraycopy(reports, 0, all, generic.length, reports.length);
        return all;
    }

    private static final class Slot {
        int first, last, changes;
        Slot(int value) { first = last = value; }
    }

    private final Map<Integer, Slot> slots = new TreeMap<>();
    private Integer profile, updaterId;
    private String version;

    void decoderVersion(String value) {
        version = value == null ? null : DecoderCapture.cleanLabel(value);
    }

    private static final String[] XP_RESULTS = {
        "idle or unset", "started", "transferring", "success", "failed",
        "mismatch", "file too large", "CRC error", "file error"
    };
    private int xpResult = -1, xpCurrent = -1, xpTotal = -1;

    void decoderUpdater(int code, int value) {
        if (code == 100) {
            if (updaterId == null || updaterId != value) xpResult = xpCurrent = xpTotal = -1;
            updaterId = value < 0 ? null : value;
            return;
        }
        // Only the reported XP handler establishes the meaning of these slots.
        if (updaterId == null || updaterId != 3 || value < 0) return;
        if (code == 2) {
            if (value <= 1 || (value == 2 && xpResult > 2)) xpCurrent = xpTotal = -1;
            xpResult = value;
        } else if (code == 0) xpCurrent = value;
        else if (code == 1) xpTotal = value;
    }

    // FinalCanUp constants are shared by both LiJun releases. These identify
    // the selected transfer handler, not a compatible firmware image.
    private static final String[] UPDATERS = {
        "none selected", "SBD", "WC", "XP", "AY", "DongJian", "DaoJun", "XFY",
        "MCL", "OD", "KeSaiWei", "LZ", "RZC", "ZHTD", "XinCheng", "BNR",
        "LZ2", "CYT", "CYT_LHT", "WY", "TD", "SW", "Bagu", "LCD"
    };

    private static String updaterName(int id) {
        return id < UPDATERS.length ? id + " (" + UPDATERS[id] + ")" : Integer.toString(id);
    }

    private final Wk2Observations observations = new Wk2Observations();
    private String nestedKey, nestedSetting, status490, ac416, panel;
    private final Decoder33 trip = new Decoder33();
    private final MotionCorrelation motion = new MotionCorrelation(512);

    void frame(long time, byte[] frame) {
        if (profile == null || !DecoderStream.valid(frame, frame.length)) return;
        if (profile == Wk2Reports.WK2) {
            observations.frame(time, frame);
            motion.frame(time, frame);
            return;
        }
        String ac = VendorFields.ac416(profile, frame);
        if (ac != null) ac416 = ac;
        String status = VendorFields.status490(profile, frame);
        if (status != null) status490 = status;
        int base = profile & 0xFFFF, variant = profile >>> 16;
        if (base == 424) trip.accept424(variant, frame);
        if (base == 373 && frame[1] == 0x19 && frame.length >= 6)
            panel = "19 · STEER_MAIN · 172=" + ((frame[3] >> 5) & 1);
        if (base == 374 && (variant == 12 || variant == 13 || variant == 88 || variant == 90 || variant == 91)
                && frame.length >= 7 && frame[1] == 0x40 && frame[3] == 0x70) {
            StringBuilder states = new StringBuilder("40 70 · ");
            if (variant == 12 || variant == 13) states.append("Grand Cherokee · ");
            states.append("Panel selections");
            Wk2Reports.extract(frame, (code, value) -> states.append('\n').append(code).append('=')
                    .append(value).append(" · ").append(Wk2Settings.panelName(code)));
            if (Wk2Observations.has524(frame)) {
                int bit = (frame[6] & 255) >> 7;
                states.append("\n524=").append(bit).append(" · ").append(Wk2Settings.panel524(bit));
            }
            panel = states.toString();
        }
        // LiJun k0.hb and k0.x3 switch on P0 inside these specific types.
        if (frame.length < 6 || frame[3] != 0x5C) return;
        int value = frame[4] & 255;
        if (base == 334 && frame[1] == 0x20)
            nestedKey = "20 P0=5C · key value " + value;
        if (base == 334 && frame[1] == 0x28)
            nestedSetting = "28 P0=5C · mapped 233=" + value;
        if (base == 139 && variant != 7 && frame[1] == 0x4E)
            nestedSetting = "4E P0=5C · mapped 241=" + value;
    }

    void reset() {
        motion.reset();
        observations.reset();
        profile = updaterId = null;
        xpResult = xpCurrent = xpTotal = -1;
        version = null;
        nestedKey = nestedSetting = status490 = ac416 = panel = null;
        trip.reset();
        slots.clear();
    }

    void accept(long time, int code, int[] values) {
        if (code == DecoderStream.CODE) return;
        if (code == 1000 && values.length != 1) { reset(); return; }
        if (code == 1000) {
            // Module 14 and cached version replies may precede the initial profile.
            if (profile != null && profile != values[0]) reset();
            else if (profile == null) slots.clear();
            profile = values[0];
        }
        if (profile != null && profile == Wk2Reports.WK2 && values.length > 0) {
            motion.callback(time, code, values[0]);
            if (values.length == 1) observations.callback(time, code, values[0]);
        }
        // Keep the live list bounded. JSONL retains the original array.
        for (int i = 0; i < Math.min(16, values.length); i++) {
            int key = code * 16 + i;
            Slot slot = slots.get(key);
            if (slot == null) slots.put(key, new Slot(values[i]));
            else if (slot.last != values[i]) {
                slot.last = values[i];
                slot.changes++;
            }
        }
    }

    void baseline() {
        motion.reset();
        observations.reset();
        for (Slot slot : slots.values()) {
            slot.first = slot.last;
            slot.changes = 0;
        }
    }

    String summary() {
        StringBuilder out = new StringBuilder("Module 7 · Profile ")
                .append(profile == null ? "unknown" : profile.toString());
        if (profile != null && (profile & 65535) == 374) {
            int variant = profile >>> 16;
            out.append("\nProfile updater family · ").append(updaterName(variant >= 14 && variant <= 18 ? 15 : 3));
        }
        if (updaterId != null) out.append("\nModule 14/100 · Last updater ID ").append(updaterName(updaterId));
        if (xpResult > 0) {
            out.append("\nXP updater (may be cached) · ").append(xpResult);
            if (xpResult < XP_RESULTS.length) out.append(" (").append(XP_RESULTS[xpResult]).append(")");
            if (xpResult == 2 && xpCurrent >= 0 && xpTotal > 0 && xpCurrent <= xpTotal)
                out.append(" · ").append(xpCurrent).append('/').append(xpTotal).append(" bytes");
        }
        if (version != null && !version.isEmpty())
            out.append("\nModule 7/1005 · Decoder version (may be cached) · ").append(version);
        out.append("\nRaw integers · first 16 slots per callback\nBaseline → latest · changes");
        out.append(trip.summary424());
        if (nestedKey != null || nestedSetting != null || status490 != null || ac416 != null || panel != null) {
            out.append("\n\nLast decoder fields · inferred from frames");
            if (ac416 != null) out.append('\n').append(ac416);
            if (panel != null) out.append('\n').append(panel);
            if (status490 != null) out.append('\n').append(status490);
            if (nestedKey != null) out.append('\n').append(nestedKey);
            if (nestedSetting != null) out.append('\n').append(nestedSetting);
        }
        for (int code : new int[]{1031, 1032}) {
            out.append(code == 1031 ? "\n\nPossible vehicle speed" : "\nPossible engine RPM");
            out.append(" (unverified)\n");
            if (!slots.containsKey(code * 16)) out.append(code).append("[0]  unseen");
            else row(out, code * 16, slots.get(code * 16));
        }
        if (profile != null && profile == Wk2Reports.WK2)
            out.append(observations.summary()).append(motion.summary()).append("\nLatest 512 per stream · estimates only");
        for (boolean changed : new boolean[]{true, false}) {
            boolean heading = false;
            for (Map.Entry<Integer, Slot> entry : slots.entrySet()) {
                int key = entry.getKey();
                if (key == 1031 * 16 || key == 1032 * 16 || key / 16 == 1000) continue;
                if ((entry.getValue().changes > 0) != changed) continue;
                if (!heading) out.append(changed ? "\n\nChanged" : "\n\nUnchanged");
                heading = true;
                out.append('\n');
                row(out, key, entry.getValue());
            }
        }
        return out.toString();
    }

    private static void row(StringBuilder out, int key, Slot slot) {
        out.append(key / 16).append('[').append(key % 16).append("]  ")
                .append(slot.first).append(" → ").append(slot.last).append(" · ").append(slot.changes);
    }
}

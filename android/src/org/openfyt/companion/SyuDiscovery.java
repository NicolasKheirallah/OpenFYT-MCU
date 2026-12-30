package org.openfyt.companion;

import java.util.Map;
import java.util.TreeMap;

/** UI-thread, session-only observations. Registration may replay a cached value. */
final class SyuDiscovery {
    static int[] subscriptions() {
        int[] generic = {1000, DecoderStream.CODE, 1001, 1002, 1003, 1004, 1005, 1007, 1012, 1013, 1031, 1032};
        int[] reports = Wk2Reports.subscriptions();
        int[] all = java.util.Arrays.copyOf(generic, generic.length + reports.length);
        System.arraycopy(reports, 0, all, generic.length, reports.length);
        return all;
    }

    private static final class Slot {
        int first, last, changes;
        Slot(int value) { first = last = value; }
    }

    private final Map<Integer, Slot> slots = new TreeMap<>();
    private Integer profile;
    private final MotionCorrelation motion = new MotionCorrelation(512);

    void frame(long time, byte[] frame) {
        if (profile != null && profile == Wk2Reports.WK2) motion.frame(time, frame);
    }

    void reset() {
        motion.reset();
        profile = null;
        slots.clear();
    }

    void accept(long time, int code, int[] values) {
        if (code == DecoderStream.CODE) return;
        if (code == 1000 && values.length != 1) { reset(); return; }
        if (code == 1000) {
            if (profile == null || profile != values[0]) reset();
            profile = values[0];
        }
        if (profile != null && profile == Wk2Reports.WK2 && values.length > 0)
            motion.callback(time, code, values[0]);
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
        for (Slot slot : slots.values()) {
            slot.first = slot.last;
            slot.changes = 0;
        }
    }

    String summary() {
        StringBuilder out = new StringBuilder("Module 7 · Profile ")
                .append(profile == null ? "unknown" : profile.toString())
                .append("\nRaw integers · first 16 slots per callback\nBaseline → latest · changes");
        for (int code : new int[]{1031, 1032}) {
            out.append(code == 1031 ? "\n\nPossible vehicle speed" : "\nPossible engine RPM");
            out.append(" (unverified)\n");
            if (!slots.containsKey(code * 16)) out.append(code).append("[0]  unseen");
            else row(out, code * 16, slots.get(code * 16));
        }
        if (profile != null && profile == Wk2Reports.WK2)
            out.append(motion.summary()).append("\nLatest 512 per stream · estimates only");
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

package org.openfyt.companion;

import java.util.Map;
import java.util.TreeMap;

/** One guided trial per recording. Only completed, uninterrupted trials count. */
final class GuidedEvidence {
    static final String IDLE = "Guide idle · ", ACTION = "Guide action · ", RESTORE = "Guide restore · ", END = "Guide end · ";
    private static final String[] STEPS = {IDLE, ACTION, RESTORE, END};
    private static final String[] CONTROL = {"Control idle · ", "Control hold · ", "Control check · ", "Control end · "};
    static String prefix(boolean control, int step) { return (control ? CONTROL : STEPS)[step]; }
    static final long WAIT = 5_000_000_000L;
    private static final class Trace {
        int base = -1, action = -1, end = -1;
        long first, last;
        boolean noisy, multiple, agreed, changed;
        int phases;
        boolean baseline() { return base >= 0 && last - first >= 2_000_000_000L; }
        boolean covered() { return baseline() && phases == 14; }
    }
    private final Map<Integer, Trace> traces = new TreeMap<>();
    private int phase;
    private boolean control;
    private long started;
    private String label;

    void boundary() {
        if (phase > 0 && phase < 4) phase = -1;
    }

    void marker(String name, long time) {
        if (phase == 0) {
            control = name.startsWith(CONTROL[0]);
            String start = prefix(control, 0);
            if (!name.startsWith(start) || name.length() <= start.length()) return;
            label = name.substring(start.length());
            phase = 1;
        } else if (phase > 0 && phase < 4) {
            String prefix = prefix(control, phase);
            if (!name.equals(prefix + label) || time - started < WAIT) { phase = -1; return; }
            phase++;
        }
        started = time;
    }

    void frame(int code, int value, long time) {
        if (phase < 1 || phase > 3) return;
        Trace t = traces.computeIfAbsent(code, k -> new Trace());
        if (time - started <= WAIT) t.phases |= 1 << phase;
        if (t.base >= 0 && value != t.base) t.changed = true;
        if (phase == 1) {
            if (t.base < 0) { t.base = value; t.first = time; }
            if (value != t.base) t.noisy = true;
            t.last = time;
        } else if (phase == 2) {
            if (t.action < 0 && time - started <= WAIT && value != t.base) t.action = value;
            if (t.action >= 0 && value != t.action) t.multiple = true;
        } else if (time - started <= WAIT) {
            t.end = value;
        }
    }

    void agree(String key) {
        if (phase != 4 || control) return;
        for (Map.Entry<Integer, Trace> e : traces.entrySet()) {
            Trace t = e.getValue();
            if (key.equals(ACTION + label + "\t" + e.getKey() + " · " + t.base + " → " + t.action)) t.agreed = true;
        }
    }

    String summary() {
        if (phase == 0) return "";
        if (phase != 4) return "\nGuided trial incomplete or interrupted. Excluded from action scoring.";
        StringBuilder s = new StringBuilder(control ? "\nIdle control · " : "\nGuided trial · ").append(label);
        for (int code : Wk2Reports.subscriptions()) {
            Trace t = traces.get(code);
            if (t == null) continue;
            s.append("\n").append(code).append(" · ");
            if (control) s.append(!t.covered() ? "insufficient coverage" : t.changed ? "changed at idle" : "stable");
            else if (t.noisy || t.multiple) s.append("unstable");
            else if (t.base < 0 || t.last - t.first < 2_000_000_000L) s.append("insufficient baseline");
            else if (t.action < 0) s.append("no observed response");
            else s.append(t.base).append(" → ").append(t.action)
                    .append(t.end == t.base ? " → baseline" : " · return unconfirmed")
                    .append(t.agreed ? " · SYU agrees" : "");
        }
        if (traces.isEmpty()) s.append("\nNo target frames");
        return s.toString();
    }

    void recommend(TrialPlan plan, boolean clean) {
        if (phase == 0) return;
        if (phase != 4 || !clean) {
            plan.add(0, 0, label, control, "Repeat the interrupted or incomplete trial in a fresh recording. Keep the WK2 connection active through all three windows.");
            return;
        }
        boolean covered = false;
        for (Trace t : traces.values()) if (t.covered()) covered = true;
        if (!covered) plan.add(1, 0, label, control, "Check the target frame stream first. Record a baseline spanning at least two seconds and keep receiving frames through restore.");
    }

    void score(DecoderComparison result, String id, DecoderAnalysis analysis) {
        if (phase != 4) return;
        for (int code : Wk2Reports.subscriptions()) {
            Trace t = traces.get(code);
            if (t == null || !t.baseline()) continue;
            if (control) {
                if (t.covered()) result.control(id, label, code, t.base, t.changed);
                continue;
            }
            result.observe(id, label, code, t.changed, t.covered());
            boolean response = !t.noisy && !t.multiple && t.action >= 0;
            result.trial(id, label, code, t.base, response ? t.base + " → " + t.action : null,
                    response && t.end == t.base, t.agreed && !analysis.disagreed(code));
        }
    }
}

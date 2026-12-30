package org.openfyt.companion;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Combine identical next steps across codes. A recommendation never sends a vehicle command. */
final class TrialPlan {
    static final class Step {
        final String label, instruction;
        final boolean control;
        String pause = "";
        final Set<Integer> codes = new TreeSet<>();

        Step(String label, boolean control, String instruction) {
            this.label = label;
            this.control = control;
            this.instruction = instruction;
        }

        String recovery() {
            if (pause.isEmpty()) return "";
            String advice;
            if (pause.contains("missing frames") || pause.contains("frame coverage") || pause.contains("Missing target")) {
                Set<String> sources = new TreeSet<>();
                for (int code : codes) sources.add(code == 370 ? "40 C0" : code == 416 ? "5D" : code >= 522 ? "40 80" : "40 70");
                advice = "Check module 7 update 1019 for 2E " + (sources.isEmpty() ? "target frames" : sources)
                        + ". Confirm frames continue through baseline and restore.";
            } else if (pause.contains("disagree")) {
                advice = "Check paired frame and callback values within 250 ms." + (control ? "" : " Repeat one slow change and restore it.");
            } else if (pause.contains("idle noise") || pause.contains("quiet control")) {
                advice = "Restore the original baseline. Wait for the signal to settle and check that all three idle windows contain frames.";
            } else if (pause.contains("no matching callback")) {
                advice = "Check that module 7 publishes direct callbacks during the change and return. A matching initial value alone is insufficient.";
            } else if (pause.contains("Retry paused")) {
                advice = "Check Follow-ups for a missing idle control or repeat. Move the needed trial to the front before retrying this step.";
            } else if (pause.contains("reopened") || pause.contains("score fell") || pause.contains("action absent")) {
                advice = "Compare the last two scored sessions for expired recordings. Reproduce the original baseline and check for idle noise.";
            } else if (pause.contains("no progress") || pause.contains("unchanged")) {
                advice = "Review the idle control and the other signals that changed. Check the starting state before repeating.";
            } else if (pause.contains("recording IDs")) {
                advice = "Capture a new baseline in a separate recording. Replaying a saved recording adds no evidence.";
            } else if (pause.contains("Archive")) {
                advice = "Export the buffer before clearing it. Check free space and retry saving with a fresh recording.";
            } else if (pause.contains("interrupted") || pause.contains("early") || pause.contains("connection")) {
                advice = "Check profile 2687350 and keep the guide in the foreground. Export any partial capture before clearing it.";
            } else if (label.isEmpty()) {
                advice = "Name one reversible parked action and use the same label for the control.";
            } else {
                advice = "Review the latest report and restore the starting state before starting a fresh baseline.";
            }
            return pause + "\n" + advice + (control ? "\nKeep all controls unchanged for 15 seconds." : "");
        }

        public String toString() {
            String title = control ? "Idle control" : "Action trial";
            return title + (label.isEmpty() ? "" : " · " + label)
                    + (codes.isEmpty() ? "" : " · " + codes) + "\n" + instruction + (pause.isEmpty() ? "" : "\nRecovery · " + recovery());
        }
    }

    private final TreeMap<String, Step> steps = new TreeMap<>();

    TrialPlan() {}
    TrialPlan(TrialPlan initial) { steps.putAll(initial.steps); }

    void add(int priority, int code, String label, boolean control, String instruction) {
        String key = priority + "\t" + label + "\t" + control + "\t" + instruction;
        Step step = steps.computeIfAbsent(key, k -> new Step(label, control, instruction));
        if (code > 0) step.codes.add(code);
    }

    void response(int code, String label, String base, int noise, int controls, Set<String> peers,
                  boolean peerCoverage, int hits, int total, int back, int paired, boolean conflict, boolean tracked) {
        String start = "Start at raw value " + base + ". ";
        if (noise > 0)
            add(1, code, label, true, start + "The signal changed at idle. Let it settle and run a fresh control before testing again.");
        else if (controls == 0)
            add(2, code, label, true, start + "Leave controls unchanged for 15 seconds to measure background changes.");
        else if (conflict)
            add(3, code, label, false, start + "Frame and callback disagree. Repeat slowly and inspect the paired values and lag.");
        else if (!peers.isEmpty())
            add(4, code, label, false, start + "Repeat only this action while keeping " + peers + " steady if possible. Check that their frames continue.");
        else if (back < hits)
            add(5, code, label, false, start + "Repeat and restore the original state immediately after Mark restore. Confirm the return in the frames.");
        else if (hits < total)
            add(5, code, label, false, start + "Responses varied. Repeat from the same state and compare the direction of change.");
        else if (paired < hits)
            add(5, code, label, false, start + "Check module 7 callbacks while repeating the change. Look for an equal value within 250 ms.");
        else if (!peerCoverage)
            add(6, code, label, false, start + "Repeat with other target frames visible in all three windows. Missing peers cannot establish isolation.");
        else if (hits < 2 || !tracked)
            add(6, code, label, false, start + "Repeat in a new recording. Capture both the change and return with matching callbacks.");
    }

    List<Step> list() { return new ArrayList<>(steps.values()); }

    String preview() {
        StringBuilder text = new StringBuilder("\n\nRecommended follow-ups");
        int shown = 0;
        for (Step step : steps.values()) {
            if (++shown > 3) break;
            text.append("\n\n").append(step);
        }
        if (steps.isEmpty()) text.append("\nNo further trials suggested for the observed evidence.");
        if (steps.size() > 3) text.append("\nMore in Follow-ups · ").append(steps.size() - 3);
        return text.toString();
    }
}

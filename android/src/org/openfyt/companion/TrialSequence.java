package org.openfyt.companion;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Foreground-only consent for a bounded series of queued baselines. */
final class TrialSequence {
    static final int LIMIT = 6;
    private int completed;
    private TrialPlan.Step current;

    private ConfidenceTrends trends;

    void started(TrialPlan.Step step) { current = step; trends = null; }

    List<TrialPlan.Step> prioritize(ConfidenceTrends analysis, List<TrialPlan.Step> ranked) {
        trends = analysis;
        List<TrialPlan.Step> ready = new ArrayList<>(), review = new ArrayList<>();
        List<TrialPlan.Step> unlabeled = new ArrayList<>();
        for (TrialPlan.Step step : ranked) {
            if (!step.codes.isEmpty() && analysis.holdReason(step) != null) review.add(step);
            else if (!step.codes.isEmpty() && step.label.isEmpty()) unlabeled.add(step);
            else ready.add(step);
        }
        if (review.isEmpty()) return ranked;
        ready.addAll(review);
        ready.addAll(unlabeled);
        return ready;
    }

    static List<TrialPlan.Step> remaining(List<TrialPlan.Step> steps, Set<Integer> satisfied) {
        List<TrialPlan.Step> result = new ArrayList<>();
        for (TrialPlan.Step step : steps) {
            TrialPlan.Step copy = new TrialPlan.Step(step.label, step.control, step.instruction);
            copy.codes.addAll(step.codes);
            copy.codes.removeAll(satisfied);
            if (step.codes.isEmpty() || !copy.codes.isEmpty()) result.add(copy);
        }
        return result;
    }

    String pauseReason(TrialPlan.Step next, Set<Integer> satisfied) {
        completed++;
        if (next == current) return "Missing target frames · retry kept";
        if (satisfied.size() == Wk2Reports.subscriptions().length) return "All evidence thresholds reached";
        if (next == null) return "Queue empty";
        if (!next.pause.isEmpty()) return next.pause;
        if (completed >= LIMIT) return "Session limit reached";
        if (next.codes.isEmpty()) return "Review frame coverage before continuing";
        if (satisfied.containsAll(next.codes)) return "Pinned targets reached threshold";
        if (trends != null) {
            String reason = trends.holdReason(next);
            if (reason != null) return reason;
        }
        if (next.label.isEmpty()) return "Choose an action label for the next trial";
        if (next.label.equals(current.label) && next.control == current.control
                && next.codes.equals(current.codes) && next.instruction.equals(current.instruction))
            return "Recommendation unchanged · review before repeating";
        return null;
    }
}

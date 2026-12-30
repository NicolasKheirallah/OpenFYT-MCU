package org.openfyt.companion;

import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;

/** One guided session. Queue history and the rolling comparison have different lifetimes. */
final class TrialSummary {
    private final Instant start = Instant.now();
    private final StringBuilder runs = new StringBuilder();
    private int actions, idle, interrupted, retries;
    private String current;
    private String targets;
    private boolean control;
    private boolean rolling;
    private Set<Integer> first;
    private String changes = "";
    private String retry = "";

    void retryOutcome(String text) { retry = "\n" + text; }

    void retryOutcome(String text, boolean retained) {
        retryOutcome(text);
        if (retained) retries++;
    }
    private String trend = "";
    private String evidence = "Confidence unavailable · no completed analysis";

    void begin(String label, boolean control, TrialPlan.Step queued) {
        this.control = control;
        rolling = queued != null;
        current = (control ? "Idle" : "Action") + " · " + label;
        targets = queued != null && !queued.codes.isEmpty() ? " · targets " + queued.codes : "";
    }

    void finish(boolean complete, boolean retry, String observation) {
        if (!complete) interrupted++;
        else if (control) idle++;
        else actions++;
        if (retry) retries++;
        runs.append("\n").append(actions + idle + interrupted).append(". ").append(observation).append(targets);
        current = null;
    }

    void compare(Set<Integer> satisfied, String report) {
        if (first == null) first = new TreeSet<>(satisfied);
        Set<Integer> gained = new TreeSet<>(satisfied), reopened = new TreeSet<>(first);
        gained.removeAll(first);
        reopened.removeAll(satisfied);
        changes = "\nThresholds met " + satisfied + "\nSince first comparison · newly met " + gained + " · reopened " + reopened;
        evidence = report;
    }

    void setTrend(String text) { trend = "\n\n" + text; }

    String title(String reason) {
        return start.truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + " · " + (actions + idle)
                + " completed · " + (rolling ? "rolling archive" : "single run") + " · " + reason;
    }

    String summary(String reason, TrialQueue queue) {
        return "WK2 guided session · " + start + "\n" + reason
                + "\nCompleted actions " + actions + " · idle " + idle + " · interrupted " + interrupted
                + " · retries needed " + retries + retry + changes + trend + "\n" + queue.size() + " queued"
                + (queue.next() == null ? "" : " · next " + queue.next())
                + "\n" + runs + (current == null ? "" : "\nUnfinished · " + current + targets);
    }

    String report(String reason, TrialQueue queue) {
        return summary(reason, queue) + "\n\nLast analysis available in this session\n" + evidence;
    }
}

package org.openfyt.companion;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Compare scores in session order. Overlapping snapshots never contribute extra confidence points. */
final class ConfidenceTrends {
    private final List<SessionHistory.Snapshot> series = new ArrayList<>();
    private final List<Long> numbers = new ArrayList<>();
    private final TrialPlan plan = new TrialPlan();
    private final TrialPlan priority = new TrialPlan();
    private final StringBuilder rows = new StringBuilder();
    private final Set<Integer> reopened = new TreeSet<>(), newlyMet = new TreeSet<>();
    private final Set<String> ids = new TreeSet<>();
    private int repeats, removed;
    private final Map<Integer, String> holds = new TreeMap<>();
    private boolean fresh;

    ConfidenceTrends(Map<Long, SessionHistory.Snapshot> sessions) {
        for (Map.Entry<Long, SessionHistory.Snapshot> entry : new TreeMap<>(sessions).entrySet()) {
            SessionHistory.Snapshot current = entry.getValue();
            if (current == null || current.recordings.isEmpty()) continue;
            // Keep the most recent occurrence of each identical recording set.
            for (int i = 0; i < series.size(); i++) {
                if (!series.get(i).recordings.equals(current.recordings)) continue;
                numbers.remove(i);
                series.remove(i);
                repeats++;
                break;
            }
            numbers.add(entry.getKey());
            series.add(current);
            fresh = ids.addAll(current.recordings);
        }
        if (series.size() < 2) return;
        for (int i = 1; i < series.size(); i++) {
            for (String id : series.get(i - 1).recordings)
                if (!series.get(i).recordings.contains(id)) removed++;
        }
        for (int code : Wk2Reports.subscriptions()) analyze(code);
    }

    private static String direction(List<Integer> scores) {
        boolean up = false, down = false;
        Integer last = null;
        int n = 0;
        for (Integer score : scores) {
            if (score == null) continue;
            n++;
            if (last != null && score > last) up = true;
            if (last != null && score < last) down = true;
            last = score;
        }
        if (n < 2) return "one observation";
        if (up && down) return "mixed";
        return up ? "rising" : down ? "falling" : "unchanged";
    }

    private void analyze(int code) {
        SessionHistory.Snapshot latest = series.get(series.size() - 1);
        boolean met = latest.met.contains(code);
        List<Integer> publication = new ArrayList<>();
        Set<String> keys = new TreeSet<>();
        int flips = 0;
        boolean previous = series.get(0).met.contains(code);
        String prefix = code + " · ";
        for (SessionHistory.Snapshot session : series) {
            publication.add(session.publication.get(code));
            if (previous != session.met.contains(code)) flips++;
            previous = session.met.contains(code);
            for (String key : session.actions.keySet())
                if (key.startsWith(prefix) && key.indexOf('\t') > prefix.length()) keys.add(key);
        }
        if (flips > 0) (met ? newlyMet : reopened).add(code);
        rows.append("\n\n").append(code).append(" · ").append(publication).append(" · ")
                .append(direction(publication)).append(met ? " · threshold met" : " · unresolved")
                .append("\nThreshold changes ").append(flips).append(" · latest matched changes in ")
                .append(latest.tracked.get(code)).append(" recordings · disagreements ")
                .append(latest.disagreements.get(code));

        String label = "";
        int weakest = 5, recent = -1;
        String candidate = "";
        for (String key : keys) {
            List<Integer> action = new ArrayList<>();
            for (int i = 0; i < series.size(); i++) {
                Integer score = series.get(i).actions.get(key);
                action.add(score);
                if (score != null && (i > recent || (i == recent && score < weakest))) {
                    recent = i;
                    weakest = score;
                    candidate = key;
                    label = key.substring(prefix.length(), key.indexOf('\t'));
                }
            }
            rows.append("\n").append(key.substring(prefix.length()).replace("\t", " · "))
                    .append(" · ").append(action.toString().replace("null", "—")).append(" · ").append(direction(action));
        }
        if (met) return;
        boolean unknown = code == 370 || code == 522 || code == 523;
        boolean current = recent == series.size() - 1;
        SessionHistory.Snapshot prior = series.get(series.size() - 2);
        Integer previousAction = prior.actions.get(candidate);
        String hold = null;
        if (latest.disagreements.get(code) > 0) hold = "frame and callback disagree";
        else if (prior.met.contains(code)) hold = "threshold reopened";
        else if (latest.publication.get(code) < prior.publication.get(code)) hold = "publication score fell";
        else if (unknown && current && previousAction != null && weakest < previousAction)
            hold = "action score fell";
        else if (!current && recent >= 0) hold = "earlier action absent";
        else if (stalled(code, candidate)) hold = "no progress across three sessions";
        if (hold != null) {
            holds.put(code, hold);
            rows.append("\nAuto-advance paused · ").append(hold);
        }
        if (latest.disagreements.get(code) > 0) {
            priority.add(0, code, label, false, "Frame and callback disagree. Repeat slowly and check the values and timing within 250 ms.");
        } else if (unknown && current && weakest == 0) {
            priority.add(1, code, label, true, "The action scored zero. Let the signal settle and repeat the idle control from the same baseline.");
        } else if (!current && recent >= 0) {
            priority.add(2, code, label, false, "The earlier response is absent from the latest analysis. Reproduce the labeled action and restore it in a fresh recording.");
        } else if (reopened.contains(code)) {
            priority.add(2, code, label, false, "The threshold reopened. Repeat the change and return from the same baseline. Check which earlier recordings left the comparison.");
        } else if (unknown && current && previousAction != null && weakest < previousAction) {
            priority.add(2, code, label, true, "Action confidence fell. Repeat the idle control from the same starting value before testing again.");
        } else if (unknown && current && previousAction != null && weakest == previousAction && weakest < 4) {
            priority.add(3, code, label, true, "Action confidence is unchanged below 4/4. Check for background changes with a matching idle control.");
        } else if (latest.publication.get(code) < prior.publication.get(code)) {
            priority.add(3, code, label, false, "Publication confidence fell. Check recording coverage and repeat with both frame and callback changes visible.");
        } else if (unknown && current && weakest < 4) {
            priority.add(3, code, label, false, "Repeat this action alone and restore it. Compare with a quiet idle control and keep other observed signals steady.");
        } else if (unknown && !current) {
            plan.add(5, code, "", false, "Choose one reversible parked action. Label the change and return, then capture a matching idle control.");
        } else if (latest.publication.get(code) == 0) {
            plan.add(6, code, label, false, "Check module 7 callbacks and matching 2E frames before testing one available parked control.");
        } else {
            plan.add(4, code, label, false, "Capture matching frame and callback changes in another clean recording. Check for agreement on the return.");
        }
    }

    private boolean stalled(int code, String candidate) {
        if (series.size() < 3) return false;
        SessionHistory.Snapshot last = series.get(series.size() - 1);
        // No observations is not evidence of a plateau.
        if (last.publication.get(code) == 0 && !last.actions.containsKey(candidate)) return false;
        Set<String> seen = new TreeSet<>();
        for (int i = 0; i < series.size(); i++) {
            SessionHistory.Snapshot s = series.get(i);
            boolean added = seen.addAll(s.recordings);
            if (i < series.size() - 3) continue;
            if (!added || s.met.contains(code) || !s.publication.get(code).equals(last.publication.get(code))
                    || !s.tracked.get(code).equals(last.tracked.get(code))
                    || !java.util.Objects.equals(s.actions.get(candidate), last.actions.get(candidate))) return false;
        }
        return true;
    }

    String holdReason(TrialPlan.Step step) {
        if (!fresh) return "No new recording IDs · review before repeating";
        if (series.size() < 2) return null;
        for (int code : step.codes) {
            if (holds.containsKey(code)) return "SYU " + code + " · " + holds.get(code);
        }
        return null;
    }

    List<TrialPlan.Step> followUps() {
        List<TrialPlan.Step> steps = priority.list();
        steps.addAll(plan.list());
        return steps;
    }

    boolean appliesTo(SessionHistory.Snapshot current) {
        return series.size() >= 2 && series.get(series.size() - 1).recordings.equals(current.recordings);
    }

    List<TrialPlan.Step> queueSteps(SessionHistory.Snapshot current, List<TrialPlan.Step> local) {
        if (!appliesTo(current)) return TrialSequence.remaining(local, current.met);
        Set<Integer> covered = new TreeSet<>(current.met);
        List<TrialPlan.Step> result = new ArrayList<>();
        // Preserve stream checks ahead of any action that needs those frames.
        for (TrialPlan.Step step : local) if (step.codes.isEmpty()) result.add(step);
        for (TrialPlan.Step step : priority.list()) {
            result.add(step);
            covered.addAll(step.codes);
        }
        // Keep detailed baseline and peer instructions for the other targets.
        for (TrialPlan.Step step : TrialSequence.remaining(local, covered)) {
            if (step.codes.isEmpty()) continue;
            result.add(step);
            covered.addAll(step.codes);
        }
        result.addAll(TrialSequence.remaining(plan.list(), covered));
        return result;
    }

    String summary() {
        if (series.size() < 2) return "Confidence trends need two scored sessions with different recording sets.";
        List<TrialPlan.Step> steps = followUps();
        return "Confidence trends · " + series.size() + " sessions · " + ids.size() + " distinct recordings"
                + (holds.isEmpty() ? "" : "\nReview before auto-advance " + holds.keySet())
                + "\nThreshold gains still met " + newlyMet + " · reopened " + reopened
                + (steps.isEmpty() ? "\nAll thresholds met." : "\nSuggested next trial · " + steps.get(0));
    }

    String report() {
        if (series.size() < 2) return summary();
        StringBuilder text = new StringBuilder("OpenFYT · WK2 confidence trends\n").append(summary())
                .append("\n\nSession numbers in order ").append(numbers)
                .append("\nRepeated recording sets skipped ").append(repeats)
                .append(" · recording removals between sessions ").append(removed)
                .append("\nScores may share recordings. Changes in coverage can change scores. No scores are pooled.")
                .append("\nPublication /3 · actions /4 · — means no qualifying response").append(rows);
        List<TrialPlan.Step> steps = followUps();
        if (!steps.isEmpty()) text.append("\n\nRecommended follow-ups");
        for (TrialPlan.Step step : steps) text.append("\n\n").append(step);
        return text.append("\n\nThresholds cannot establish a vehicle function or installed equipment.\n").toString();
    }
}

package org.openfyt.companion;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Count recordings, not successive snapshots or repeated frames. */
final class DecoderComparison {
    private final MotionConfidence motion1031 = new MotionConfidence(1031);
    private final MotionConfidence motion1032 = new MotionConfidence(1032);
    DashboardMotion.Mapping[] verifiedMotion() {
        DashboardMotion.Mapping second = motion1032.verified();
        if (second != null && (second.code != 1032 || !"RPM".equals(second.signal))) second = null;
        return new DashboardMotion.Mapping[]{motion1031.verified(), second};
    }

    private final Set<String> recordings = new HashSet<>();
    private final Map<String, Set<String>> labels = new TreeMap<>();
    private final Map<String, Set<String>> changes = new TreeMap<>();
    private final Map<String, Set<String>> confirmed = new TreeMap<>();
    private final Map<Integer, Set<String>> callbacks = new TreeMap<>(), matches = new TreeMap<>(), conflicts = new TreeMap<>();
    private final StringBuilder files = new StringBuilder();
    private int count;
    private boolean wk2;
    private final Map<Integer, Set<String>> frameCodes = new TreeMap<>();
    private final TrialPlan initial = new TrialPlan();
    private TrialPlan plan;
    private final Set<Integer> actionCodes = new TreeSet<>();
    private final Map<Integer, Set<String>> tracking = new TreeMap<>();
    private final Map<String, Set<String>> steady = new TreeMap<>(), moving = new TreeMap<>();
    private final Map<String, Set<String>> idle = new TreeMap<>(), idleNoise = new TreeMap<>();
    private final Map<String, String> baselines = new TreeMap<>();
    private final Map<String, Set<String>> trials = new TreeMap<>(), responses = new TreeMap<>(),
            restored = new TreeMap<>(), agreement = new TreeMap<>();

    void control(String id, String label, int code, int base, boolean changed) {
        String key = code + " · " + label + "\t" + base;
        add(idle, key, id);
        if (changed) add(idleNoise, key, id);
    }

    void observe(String id, String label, int code, boolean changed, boolean covered) {
        String key = label + "\t" + id;
        if (changed) add(moving, key, Integer.toString(code));
        else if (covered) add(steady, key, Integer.toString(code));
    }

    void trial(String id, String label, int code, int base, String direction, boolean returned, boolean paired) {
        String group = code + " · " + label;
        add(trials, group, id);
        if (direction == null) return;
        String key = group + "\t" + direction;
        baselines.put(key, group + "\t" + base);
        add(responses, key, id);
        if (returned) add(restored, key, id);
        if (paired) add(agreement, key, id);
    }

    private final Set<Integer> satisfied = new TreeSet<>();

    Set<Integer> satisfiedCodes() {
        if (plan == null) scores();
        return new TreeSet<>(satisfied);
    }

    private String confidence;
    private SessionHistory.Snapshot snapshot;

    SessionHistory.Snapshot snapshot() {
        if (plan == null) scores();
        return snapshot;
    }

    String confidenceReport(String source) {
        if (plan == null) scores();
        StringBuilder text = new StringBuilder("OpenFYT · WK2 confidence report · profile 2687350\n")
                .append(java.time.Instant.now()).append("\n").append(source)
                .append(" · ").append(recordings.size()).append(" distinct recording IDs across ").append(count).append(" inputs")
                .append("\nEvidence thresholds do not confirm a function or installed equipment.")
                .append("\n\nRecording counts · frames / callbacks / equal pairs / tracked changes / disagreements");
        for (int code : Wk2Reports.subscriptions()) {
            text.append("\n").append(code).append(" · ").append(DecoderAnalysis.label(code)).append(" · ")
                    .append(size(frameCodes, code)).append(" / ").append(size(callbacks, code)).append(" / ")
                    .append(size(matches, code)).append(" / ").append(size(tracking, code)).append(" / ").append(size(conflicts, code))
                    .append(satisfied.contains(code) ? " · threshold met" : " · unresolved");
        }
        return text.append(confidence).append('\n').toString();
    }

    String scores() {
        satisfied.clear();
        snapshot = new SessionHistory.Snapshot();
        snapshot.recordings.addAll(recordings);
        Set<Integer> published = new TreeSet<>();
        Set<Integer> unresolved = new TreeSet<>();
        plan = new TrialPlan(initial);
        actionCodes.clear();
        StringBuilder s = new StringBuilder("\n\nSYU publication confidence · 0–3 points");
        for (int code : Wk2Reports.subscriptions()) {
            int score = size(callbacks, code) == 0 ? 0 : size(matches, code) == 0 ? 1 : 2;
            if (size(tracking, code) >= 2) score = 3;
            if (size(conflicts, code) > 0) score = Math.min(score, 1);
            snapshot.publication.put(code, score);
            snapshot.tracked.put(code, size(tracking, code));
            snapshot.disagreements.put(code, size(conflicts, code));
            if (score == 3) {
                published.add(code);
                if (code == 416 || (code >= 514 && code <= 521)) satisfied.add(code);
            }
            s.append("\n").append(code).append(" · ").append(score).append("/3");
            if (size(conflicts, code) > 0) s.append(" · disagreement");
        }
        s.append("\n0 unseen · 1 callback · 2 equal pair · 3 matched changes in multiple recordings");
        s.append("\n\nGuided action confidence · 0–4 points");
        if (responses.isEmpty()) s.append("\nNo qualifying changes");
        for (String key : responses.keySet()) {
            String group = key.substring(0, key.indexOf('\t'));
            int hits = size(responses, key), total = size(trials, group);
            int back = size(restored, key), paired = size(agreement, key);
            int points = 1 + (back == hits ? 1 : 0) + (paired == hits ? 1 : 0) + (hits >= 2 ? 1 : 0);
            String code = group.substring(0, group.indexOf(" · "));
            String label = group.substring(group.indexOf(" · ") + 3);
            // A peer is separated only by a trial in which its frames stayed stable.
            Set<String> peers = new java.util.TreeSet<>(), separated = new java.util.TreeSet<>();
            for (String id : responses.get(key)) {
                String observation = label + "\t" + id;
                if (moving.containsKey(observation)) peers.addAll(moving.get(observation));
                if (steady.containsKey(observation)) separated.addAll(steady.get(observation));
            }
            peers.remove(code);
            peers.removeAll(separated);
            String baseline = baselines.get(key);
            int controls = size(idle, baseline), noise = size(idleNoise, baseline);
            if (noise > 0) points = 0;
            else if (controls == 0 || !peers.isEmpty() || separated.isEmpty()) points = Math.min(points, 3);
            if (hits != total) points = Math.min(points, 2);
            s.append("\n").append(key.replace("\t", " · ")).append(" · ").append(points).append("/4")
                    .append(" · observed ").append(hits).append('/').append(total)
                    .append(" · restored ").append(back).append(" · paired ").append(paired);
            s.append("\nIdle changes ").append(noise).append('/').append(controls);
            if (noise > 0) s.append(" · Excluded: also changed at idle");
            else if (controls == 0) s.append(" · Need a matching idle control");
            if (!peers.isEmpty()) s.append(" · Unresolved with ").append(peers);
            if (!separated.isEmpty()) s.append(" · Separated from ").append(separated);
            if (peers.isEmpty() && separated.isEmpty()) s.append(" · No peers with sufficient coverage");
            snapshot.actions.put(key, points);
            int number = Integer.parseInt(code);
            if (published.contains(number) && (number == 370 || number == 522 || number == 523)) {
                if (points == 4) satisfied.add(number);
                else unresolved.add(number);
            }
            actionCodes.add(number);
            plan.response(number, label, baseline.substring(baseline.lastIndexOf('\t') + 1), noise, controls,
                    peers, !separated.isEmpty(), hits, total, back, paired, size(conflicts, number) > 0,
                    size(tracking, number) >= 2);
            if (points == 4) s.append(" · Isolated among observed codes");

        }
        satisfied.removeAll(unresolved);
        snapshot.met.addAll(satisfied);
        s.append("\n\nAutomatic stop thresholds met · ").append(satisfied.isEmpty() ? "none" : satisfied)
                .append("\n416 and 514–521 need 3/3 publication. 370, 522 and 523 also need 4/4 for every observed response.");
        addCoverageSteps();
        s.insert(0, plan.preview());
        confidence = s.append("\nHeuristic points, not probabilities. Neither score establishes equipment or function.").toString();
        return confidence;
    }

    private void addCoverageSteps() {
        if (!wk2) {
            plan.add(0, 0, "", false, "Wait for module 7 code 1000 to report profile 2687350 before recording a WK2 baseline.");
            return;
        }
        Set<Integer> planned = new TreeSet<>(actionCodes);
        for (String key : idle.keySet()) {
            int split = key.indexOf(" · ");
            int code = Integer.parseInt(key.substring(0, split));
            String label = key.substring(split + 3, key.lastIndexOf('\t'));
            if (actionCodes.contains(code) || trials.containsKey(code + " · " + label)) continue;
            planned.add(code);
            if (idleNoise.containsKey(key))
                plan.add(1, code, label, true, "This signal changed at idle. Repeat after the background activity settles.");
            else
                plan.add(6, code, label, false, "Compare this quiet control with an action and restore trial from the same starting state.");
        }
        for (int code : Wk2Reports.subscriptions()) {
            if (planned.contains(code)) continue;
            if (!frameCodes.containsKey(code)) {
                String source = code == 370 ? "40 C0" : code == 416 ? "5D" : code >= 522 ? "40 80" : "40 70";
                plan.add(8, code, "", false, "No target frames. Check for 2E " + source + " in update 1019 before labeling a trial.");
            } else if (size(conflicts, code) > 0) {
                plan.add(3, code, "", false, "Repeat a single reversible change and compare the callback lag. The last data included disagreements.");
            } else if (code == 370 || code >= 522) {
                plan.add(7, code, "", false, "Test one parked, reversible action. Name it precisely and record the return. The field function is unknown.");
            } else if (size(tracking, code) < 2) {
                plan.add(7, code, "", false, "Check for matching changes in two separate runs using only an available, safe control. Shared vendor labels are provisional.");
            }
        }
    }

    java.util.List<TrialPlan.Step> followUps() {
        if (plan == null) scores();
        return plan.list();
    }

    private static <K> void add(Map<K, Set<String>> map, K key, String id) {
        map.computeIfAbsent(key, k -> new HashSet<>()).add(id);
    }

    private static <K> int size(Map<K, Set<String>> map, K key) {
        return map.containsKey(key) ? map.get(key).size() : 0;
    }

    void include(DecoderAnalysis a, long dropped) {
        plan = null;
        String id = a.recording;
        boolean fresh = recordings.add(id);
        boolean clean = dropped == 0 && a.clean();
        wk2 |= a.hasProfile();
        if (a.hasProfile()) a.guide.recommend(initial, clean);
        if (clean && a.hasProfile()) a.guide.score(this, id, a);
        files.append("\nFile ").append(++count).append(" · ").append(a.overview(dropped));
        if (!fresh) files.append(" · shared recording");
        if (a.truncated) files.append(" · label limit reached");
        if (a.hasProfile()) {
            files.append(a.motion.summary()).append("\n");
            boolean eligible = clean && !id.trim().isEmpty() && !id.startsWith("legacy-");
            motion1031.include(id, eligible, a.motion);
            motion1032.include(id, eligible, a.motion);
        }
        for (String label : a.labels) add(labels, label, id);
        for (String key : a.changesByLabel) add(changes, key, id);
        for (String key : a.pairedChanges) add(confirmed, key, id);
        for (int code : Wk2Reports.subscriptions()) {
            if (a.hasFrames(code)) add(frameCodes, code, id);
            if (clean && !id.trim().isEmpty() && !id.startsWith("legacy-") && a.tracks(code)) add(tracking, code, id);
            if (a.observed(code)) add(callbacks, code, id);
            if (a.matched(code)) add(matches, code, id);
            if (a.disagreed(code)) add(conflicts, code, id);
        }
    }

    static final class RetryOutcome {
        final boolean recovered;
        final String report;

        RetryOutcome(boolean recovered, String report) {
            this.recovered = recovered;
            this.report = report;
        }
    }

    RetryOutcome retryOutcome(TrialPlan.Step step, String id) {
        if (id == null || !recordings.contains(id) || id.isEmpty() || id.startsWith("legacy-"))
            return new RetryOutcome(false, "Retry unavailable · fresh recording missing");
        if (step.codes.isEmpty()) return new RetryOutcome(false, "Retry needs review · no target codes");
        SessionHistory.Snapshot scores = snapshot();
        boolean ok = true;
        StringBuilder rows = new StringBuilder();
        for (int code : step.codes) {
            String prefix = code + " · " + step.label + "\t";
            boolean unknown = code == 370 || code == 522 || code == 523;
            boolean observed = false;
            String detail;
            if (size(conflicts, code) > 0) {
                detail = "frame and callback disagree";
            } else if (step.control) {
                detail = "no matching quiet control";
                for (String key : idle.keySet()) {
                    if (!key.startsWith(prefix) || !idle.get(key).contains(id)) continue;
                    if (size(idleNoise, key) > 0) { detail = "idle noise"; break; }
                    if (unknown && !baselines.containsValue(key)) break;
                    observed = true;
                    detail = "quiet idle control";
                    break;
                }
            } else if (!tracking.containsKey(code) || !tracking.get(code).contains(id)) {
                detail = "no matching callback change in retry";
            } else if (unknown) {
                detail = "no paired change and return for this label";
                for (String key : responses.keySet()) {
                    if (!key.startsWith(prefix) || !responses.get(key).contains(id)) continue;
                    detail = "action " + scores.actions.get(key) + "/4";
                    observed = scores.actions.get(key) == 4 && restored.get(key).contains(id)
                            && agreement.get(key).contains(id);
                    break;
                }
            } else {
                observed = true;
                detail = "matching callback change";
            }
            boolean passed = observed && scores.met.contains(code);
            ok &= passed;
            rows.append("\n").append(code).append(" · publication ").append(scores.publication.get(code))
                    .append("/3 · ").append(detail).append(passed ? " · recovered" : " · review needed");
        }
        return new RetryOutcome(ok, (ok ? "Retry recovered" : "Retry paused") + rows);
    }

    boolean hasWk2() { return wk2; }

    String report() {
        if (count > 0 && !wk2) return "Module 7 · Recordings " + recordings.size() + files;
        StringBuilder out = new StringBuilder("WK2 374/41 · Recordings ").append(recordings.size());
        if (wk2) out.append("\n\nWK2 motion confidence · independent capture IDs")
                .append(motion1031.summary()).append(motion1032.summary())
                .append("\nScale checks compare SYU with raw 2E 28 words. Physical speed units remain unknown.");
        out.append(files);
        out.append(scores());
        out.append("\n\nLabeled changes · same value transition in 2+ recordings first");
        if (labels.isEmpty()) out.append("\nNo labeled WK2 markers. Use the same label before each action.");
        for (boolean repeated : new boolean[]{true, false}) {
            for (String key : changes.keySet()) {
                int n = size(changes, key);
                if ((n >= 2) != repeated) continue;
                String label = key.substring(0, key.indexOf('\t'));
                out.append("\n").append(key.replace("\t", " · ")).append(" · frames ").append(n)
                        .append('/').append(size(labels, label)).append(" · SYU agrees ").append(size(confirmed, key));
                if (out.length() > 16000) break;
            }
            if (out.length() > 16000) { out.append("\nMore patterns omitted"); break; }
        }
        if (!labels.isEmpty() && changes.isEmpty()) out.append("\nNo labeled changes with a recent frame baseline.");
        out.append("\n\nRecordings with callbacks / equal pairs / disagreements");
        for (int code : Wk2Reports.subscriptions())
            out.append("\n").append(code).append(" · ").append(DecoderAnalysis.label(code)).append(" · ")
                    .append(size(callbacks, code)).append(" / ").append(size(matches, code)).append(" / ").append(size(conflicts, code));
        return out.append("\n\nFrames count recordings with the change / recordings with the label. SYU agreement requires an equal callback within ±250 ms of that change. Associations do not prove equipment support.").toString();
    }
}

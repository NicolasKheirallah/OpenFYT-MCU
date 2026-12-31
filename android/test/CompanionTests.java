package org.openfyt.companion;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Pure JVM unit tests for UpdateValidator and OpenFytProtocol. Run with java -ea. */
public final class CompanionTests {
    private static byte[] makeStockImage(String version) {
        byte[] img = new byte[0x1001];
        Arrays.fill(img, (byte) 0xFF);
        // Little-endian SP = 0x20002000, Entry = 0x08002101
        putU32Le(img, 0, 0x20002000L);
        putU32Le(img, 4, 0x08002101L);
        System.arraycopy(UpdateValidator.FAMILY, 0, img, 0x200, UpdateValidator.FAMILY.length);
        byte[] prod = "FYT-3000\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(prod, 0, img, 0x240, prod.length);
        byte[] ver = (version + "\0").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ver, 0, img, 0x280, ver.length);
        int sum = 0;
        for (int i = 0; i < img.length - 1; i++) sum = (sum + (img[i] & 0xFF)) & 0xFF;
        img[img.length - 1] = (byte) ((0xFF - sum) & 0xFF);
        return img;
    }

    private static void putU32Le(byte[] b, int off, long v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void report(Wk2Vehicle vehicle, int type, int... data) {
        int[] chunk = new int[data.length + 4];
        chunk[0] = 46;
        chunk[1] = type;
        chunk[2] = data.length;
        System.arraycopy(data, 0, chunk, 3, data.length);
        int sum = type + data.length;
        for (int b : data) sum += b;
        chunk[chunk.length - 1] = (~sum) & 255;
        new DecoderStream().accept(chunk, vehicle::accept);
    }

    private static DecoderAnalysis guided(String id, boolean noisy, boolean complete, boolean conflict) {
        DecoderAnalysis a = new DecoderAnalysis();
        a.recording = id;
        int profile = Wk2Reports.WK2;
        long sec = 1000000000L;
        a.event(1, 0, profile, "marker", 1, GuidedEvidence.IDLE + "Switch");
        a.event(2, sec, profile, "frame", 0);
        a.frame(noisy ? "2E400480004000FB" : "2E4004800000003B");
        a.event(3, 4*sec, profile, "frame", 0);
        a.frame("2E4004800000003B");
        a.event(4, 5*sec, profile, "marker", 2, GuidedEvidence.ACTION + "Switch");
        a.event(5, 6*sec, profile, "frame", 0);
        a.frame("2E400480004000FB");
        a.event(6, 6*sec, profile, "callback", 0);
        a.callback(523, conflict ? 0 : 1);
        a.event(7, 10*sec, profile, "marker", 3, GuidedEvidence.RESTORE + "Switch");
        a.event(8, 11*sec, profile, "frame", 0);
        a.frame("2E4004800000003B");
        a.event(9, 11*sec, profile, "callback", 0);
        a.callback(523, 0);
        if (complete) a.event(10, 15*sec, profile, "marker", 4, GuidedEvidence.END + "Switch");
        return a;
    }

    private static DecoderAnalysis idleControl(String id, String label, boolean noise, boolean missing) {
        DecoderAnalysis a = new DecoderAnalysis();
        a.recording = id;
        int seq = 0;
        for (int step = 0; step < 4; step++) {
            long time = step * GuidedEvidence.WAIT;
            a.event(++seq, time, Wk2Reports.WK2, "marker", step + 1, GuidedEvidence.prefix(true, step) + label);
            if (step == 3 || (missing && step == 1)) continue;
            a.event(++seq, time + 1000000000L, Wk2Reports.WK2, "frame", 0);
            a.frame(step == 1 && noise ? "2E400480004000FB" : "2E4004800000003B");
            if (step == 0) {
                a.event(++seq, time + 4000000000L, Wk2Reports.WK2, "frame", 0);
                a.frame("2E4004800000003B");
            }
        }
        a.report(0);
        return a;
    }

    private static void retryOutcomes() throws Exception {
        DecoderComparison result = new DecoderComparison();
        TrialPlan.Step action = new TrialPlan.Step("Switch", false, "Retry");
        action.codes.add(523);
        TrialPlan.Step idle = new TrialPlan.Step("Switch", true, "Control");
        idle.codes.add(523);
        for (String id : new String[]{"one", "two"}) {
            DecoderAnalysis a = guided(id, false, true, false);
            a.report(0);
            result.include(a, 0);
        }
        assert !result.retryOutcome(action, "two").recovered;
        result.include(idleControl("quiet", "Switch", false, false), 0);
        assert result.retryOutcome(idle, "quiet").recovered;
        assert !result.retryOutcome(action, "quiet").recovered;
        assert !result.retryOutcome(action, "missing").recovered;
        DecoderComparison.RetryOutcome success = result.retryOutcome(action, "two");
        assert success.recovered && success.report.contains("action 4/4");
        result.include(idleControl("noise", "Switch", true, false), 0);
        assert !result.retryOutcome(idle, "noise").recovered;
        assert !result.retryOutcome(action, "two").recovered;
        TrialQueue queue = new TrialQueue();
        queue.add(action);
        queue.add(idle);
        queue.begin("Switch", false, true);
        TrialPlan.Step retry = queue.next();
        queue.frame(new byte[]{46, 64, 4, (byte)128, 0, 64, 0, 0});
        queue.finish(true, true);
        assert !TrialQueue.restore(queue.encode()).next().pause.isEmpty();
        assert !queue.resolveRetry(retry, result.retryOutcome(action, "two"));
        assert queue.size() == 2 && queue.next().pause.contains("Retry paused");
        queue.begin("Switch", false, true);
        retry = queue.next();
        queue.frame(new byte[]{46, 64, 4, (byte)128, 0, 64, 0, 0});
        queue.finish(true, true);
        assert queue.resolveRetry(retry, success);
        assert queue.next() == idle && queue.size() == 1;
        TrialPlan.Step group = new TrialPlan.Step("Panel", false, "Check");
        group.codes.add(416);
        group.codes.add(514);
        result.include(publication("panel1", false), 0);
        result.include(publication("panel2", false), 0);
        assert result.retryOutcome(group, "panel2").recovered;
        assert !result.retryOutcome(group, "two").recovered;
        result.include(publication("conflict", true), 0);
        assert !result.retryOutcome(group, "conflict").recovered;
    }

    private static void guidedRecovery() throws Exception {
        TrialQueue q = new TrialQueue();
        TrialPlan.Step action = new TrialPlan.Step("Lamp", false, "Restore");
        action.codes.add(523);
        q.refresh(Arrays.asList(action));
        q.pauseNext("SYU 523 · frame and callback disagree");
        assert !q.automatic(0) && action.pause.isEmpty();
        q = TrialQueue.restore(q.encode());
        q.refresh(java.util.Collections.emptyList());
        assert q.next().recovery().contains("250 ms") && q.next().label.equals("Lamp");
        q.begin("Separate", false, false);
        q.finish(true);
        assert q.next().recovery().contains("250 ms");
        q.begin("Lamp", false, true);
        q = TrialQueue.restore(q.encode());
        assert q.next().recovery().contains("2687350");
        q.begin("Lamp", false, true);
        TrialPlan.Step active = q.next();
        q.finish(true);
        assert q.next() == active && q.next().recovery().contains("40 80");
        q.begin("Lamp", false, true);
        q.frame(new byte[]{46, 64, 4, (byte)128, 0, 64, 0, 0});
        q.finish(true);
        assert q.size() == 0;
        q.add(new TrialPlan.Step("Lamp", true, "Idle"));
        q.pauseNext("SYU 523 · threshold reopened");
        assert q.next().recovery().contains("idle noise") && q.next().recovery().contains("15 seconds");
        q.pauseNext("No new recording IDs");
        assert q.next().recovery().contains("new baseline");
    }

    private static void trialQueue() throws Exception {
        TrialQueue q = TrialQueue.restore(null);
        TrialPlan.Step control = new TrialPlan.Step("Lamp", true, "Leave steady");
        control.codes.add(370);
        TrialPlan.Step action = new TrialPlan.Step("", false, "Repeat");
        action.codes.add(522);
        action.codes.add(523);
        assert q.add(action) && q.add(control) && !q.add(action);
        q.moveFirst(1);
        q = TrialQueue.restore(q.encode());
        assert q.size() == 2 && q.next().control && !q.add(control);
        q.begin("Lamp", true, true);
        q.frame(new byte[]{46, 64, 4, (byte)192, 0, 0, 0, 0});
        q = TrialQueue.restore(q.encode());
        assert !q.running() && q.size() == 2 && q.status().contains("1 interrupted");
        assert q.progress().contains("370 · 0 / 0 / 0");
        q.begin("Lamp", true, true);
        q.finish(true);
        assert q.size() == 2 && q.progress().contains("missing frames 370");
        q.begin("Lamp", true, true);
        q.frame(new byte[]{46, 64, 4, (byte)192, 0, 0, 1, 0});
        q.signal(370, 1);
        q.signal(370, 1);
        q.finish(true);
        q.finish(true);
        assert q.size() == 1 && q.progress().contains("370 · 1 / 0 / 1");
        q.begin("Test · Δ", false, true);
        q.finish(false);
        q = TrialQueue.restore(q.encode());
        assert q.next().label.equals("Test · Δ") && q.status().contains("2 interrupted");
        q.begin("Different", false, false);
        q.finish(true);
        assert q.size() == 1;
        q.begin("Test · Δ", false, true);
        q.frame(new byte[]{46, 64, 4, (byte)128, 0, 0, 0, 0});
        q.frame(new byte[]{46, 64, 4, (byte)128, 0, 64, 0, 0});
        q.signal(523, 1);
        q.signal(522, -1);
        q.finish(true);
        q = TrialQueue.restore(q.encode());
        assert q.next() == null && q.progress().contains("523 · 1 / 1 / 1");
        assert q.progress().contains("522 · 1 / 0 / 0") && q.progress().contains("dequeued");
        assert q.add(control);
        q.resetProgress();
        assert q.size() == 1 && !q.progress().contains("dequeued");
        q.remove(0);
        assert q.size() == 0;
        try {
            TrialQueue.restore("bad data");
            throw new AssertionError("Corrupt trial queue accepted");
        } catch (java.io.IOException expected) {}
    }

    private static void automaticQueue() throws Exception {
        TrialQueue q = new TrialQueue();
        TrialPlan.Step manual = new TrialPlan.Step("Lamp", false, "Manual");
        manual.codes.add(370);
        q.add(manual);
        // Version 1 had no pinned count. All pre-upgrade entries are user selections.
        byte[] current = java.util.Base64.getDecoder().decode(q.encode());
        byte[] legacy = Arrays.copyOfRange(current, 4, current.length);
        legacy[3] = 1;
        q = TrialQueue.restore(java.util.Base64.getEncoder().encodeToString(legacy));
        DecoderComparison saved = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        first.report(0);
        saved.include(first, 0);
        q.refresh(saved.followUps());
        assert q.next().label.equals("Lamp") && !q.automatic(0);
        assert q.automatic(1) && q.get(1).control && q.get(1).codes.contains(523);
        String snapshot = q.encode();
        q = TrialQueue.restore(snapshot);
        q.refresh(saved.followUps());
        assert snapshot.equals(q.encode());
        saved.include(idleControl("idle", "Switch", false, false), 0);
        q.refresh(saved.followUps());
        assert q.automatic(1) && !q.get(1).control && q.get(1).codes.contains(523);
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        saved.include(second, 0);
        q.refresh(saved.followUps());
        for (int i = 0; i < q.size(); i++) assert !q.get(i).codes.contains(523);
        assert q.size() > 1;
        q.remove(0);
        q.begin("Retry", q.next().control, true);
        String active = q.encode();
        q.refresh(java.util.Collections.emptyList());
        assert active.equals(q.encode());
        q.finish(true);
        q = TrialQueue.restore(q.encode());
        q.refresh(java.util.Collections.emptyList());
        assert q.size() == 1 && q.next().label.equals("Retry") && !q.automatic(0);
        java.util.List<TrialPlan.Step> many = new java.util.ArrayList<>();
        for (int i = 0; i < 65; i++) many.add(new TrialPlan.Step("Action " + i, false, "Repeat"));
        assert q.refresh(many).contains("2 over limit") && q.size() == 64;
        assert q.add(many.get(5)) && q.size() == 64;
        q.moveFirst(3);
        q.refresh(java.util.Collections.emptyList());
        assert q.size() == 3 && q.get(2) == many.get(5);
    }

    private static void followUps() {
        DecoderComparison result = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        assert first.report(0).contains("Recommended follow-ups");
        result.include(first, 0);
        TrialPlan.Step step = result.followUps().get(0);
        assert step.control && step.label.equals("Switch") && step.codes.contains(523);
        DecoderAnalysis idle = idleControl("idle", "Switch", false, false);
        DecoderComparison onlyIdle = new DecoderComparison();
        onlyIdle.include(idle, 0);
        assert !onlyIdle.followUps().get(0).control && onlyIdle.followUps().get(0).label.equals("Switch");
        result.include(idle, 0);
        assert result.followUps().stream().anyMatch(x -> x.codes.contains(523) && !x.control && x.instruction.contains("new recording"));
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        result.include(second, 0);
        assert result.followUps().stream().noneMatch(x -> x.codes.contains(523));
        result.include(idleControl("noise", "Switch", true, false), 0);
        assert result.followUps().get(0).control && result.followUps().get(0).instruction.contains("idle");
        assert guided("partial", false, false, false).report(0).contains("Repeat the interrupted");
        assert new DecoderAnalysis().report(0).contains("Module 7 · 0 events");
        TrialPlan plan = new TrialPlan();
        for (int code : new int[]{370, 522}) {
            plan.response(code, "Switch", "0", 0, 1, java.util.Collections.singleton("523"),
                    true, 2, 2, 2, 2, false, true);
        }
        assert plan.list().size() == 1 && plan.list().get(0).codes.size() == 2;
        assert plan.list().get(0).instruction.contains("[523]");
        plan.response(416, "Switch", "0", 0, 1, java.util.Collections.emptySet(),
                true, 2, 2, 2, 2, true, false);
        assert plan.list().get(0).instruction.contains("disagree");
    }

    private static DecoderAnalysis publication(String id, boolean disagree) {
        DecoderAnalysis a = new DecoderAnalysis();
        a.recording = id;
        int n = 0;
        for (int i = 0; i < 2; i++) {
            a.event(++n, i * 1000000000L + n, Wk2Reports.WK2, "frame", 0);
            a.frame(i == 0 ? "2E5D0200029E" : "2E5D0200039D");
            a.event(++n, i * 1000000000L + n, Wk2Reports.WK2, "callback", 0);
            a.callback(416, disagree ? 7 : i + 2);
            a.event(++n, i * 1000000000L + n, Wk2Reports.WK2, "frame", 0);
            a.frame(i == 0 ? "2E4004700000004B" : "2E40047000FF004C");
            for (int code = 514; code <= 521; code++) {
                a.event(++n, i * 1000000000L + n, Wk2Reports.WK2, "callback", 0);
                a.callback(code, i);
            }
        }
        a.report(0);
        return a;
    }

    private static void confidenceTrends() {
        java.util.Map<Long, SessionHistory.Snapshot> sessions = new java.util.TreeMap<>();
        assert new ConfidenceTrends(sessions).followUps().isEmpty();
        DecoderComparison result = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        first.report(0);
        result.include(first, 0);
        result.include(publication("support-one", false), 0);
        sessions.put(1L, result.snapshot());
        sessions.put(2L, SessionHistory.Snapshot.decode(result.snapshot().encode()));
        assert new ConfidenceTrends(sessions).followUps().isEmpty();
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        result.include(second, 0);
        sessions.put(3L, result.snapshot());
        ConfidenceTrends plateau = new ConfidenceTrends(sessions);
        assert plateau.report().contains("Repeated recording sets skipped 1");
        assert plateau.followUps().stream().anyMatch(x -> x.codes.contains(523) && x.control && x.label.equals("Switch"));
        result.include(idleControl("idle", "Switch", false, false), 0);
        result.include(publication("support-two", false), 0);
        sessions.put(4L, result.snapshot());
        ConfidenceTrends gained = new ConfidenceTrends(sessions);
        assert gained.report().contains("523 · [2, 3, 3] · rising") : gained.report();
        assert gained.report().contains("Switch · 0 → 1 · [3, 3, 4] · rising");
        assert gained.followUps().stream().noneMatch(x -> x.codes.contains(523) || x.codes.contains(416));
        result.include(idleControl("noise", "Switch", true, false), 0);
        result.include(publication("conflict", true), 0);
        sessions.put(5L, result.snapshot());
        ConfidenceTrends reopened = new ConfidenceTrends(sessions);
        assert reopened.summary().contains("reopened [416, 523]");
        assert reopened.report().contains("416 · [2, 2, 3, 1] · mixed");
        assert reopened.followUps().get(0).codes.contains(416);
        TrialPlan.Step blocked = reopened.followUps().get(0);
        TrialPlan.Step ready = new TrialPlan.Step("Lamp", false, "Repeat");
        ready.codes.add(370);
        TrialSequence auto = new TrialSequence();
        auto.started(ready);
        java.util.List<TrialPlan.Step> ordered = auto.prioritize(reopened, Arrays.asList(blocked, ready));
        assert ordered.get(0) == ready && ordered.get(1) == blocked;
        assert auto.pauseReason(blocked, result.satisfiedCodes()).contains("disagree");
        assert reopened.holdReason(reopened.followUps().get(1)).contains("reopened");
        auto.started(blocked);
        auto.prioritize(reopened, ordered);
        assert auto.pauseReason(ready, result.satisfiedCodes()) == null;
        java.util.Map<Long, SessionHistory.Snapshot> flat = new java.util.TreeMap<>();
        for (long i = 1; i <= 3; i++) {
            SessionHistory.Snapshot sample = SessionHistory.Snapshot.decode(sessions.get(1L).encode());
            sample.recordings.add("fresh-" + i);
            flat.put(i, sample);
        }
        assert new ConfidenceTrends(flat).holdReason(blocked).contains("three sessions");
        flat.put(4L, flat.get(1L));
        assert new ConfidenceTrends(flat).holdReason(blocked).contains("No new recording");
        assert plateau.holdReason(blocked) == null;
        assert reopened.followUps().stream().anyMatch(x -> x.codes.contains(523) && x.control);
        TrialQueue queue = new TrialQueue();
        assert queue.add(reopened.followUps().get(0)) && !queue.add(reopened.followUps().get(0));
        TrialPlan.Step grouped = new TrialPlan.Step("Lamp", false, "Keep baseline");
        grouped.codes.addAll(Arrays.asList(370, 416, 514, 523));
        TrialPlan.Step stream = new TrialPlan.Step("", false, "Check stream");
        java.util.List<TrialPlan.Step> local = Arrays.asList(stream, grouped);
        java.util.List<TrialPlan.Step> merged = reopened.queueSteps(result.snapshot(), local);
        assert merged.get(0) == stream && merged.get(1).codes.contains(416);
        assert merged.get(2).control && merged.get(2).codes.contains(523);
        assert merged.stream().anyMatch(x -> x.instruction.equals("Keep baseline")
                && x.codes.equals(java.util.Collections.singleton(370)));
        assert grouped.codes.size() == 4 && merged.stream().noneMatch(x -> x.codes.contains(514));
        assert !gained.appliesTo(result.snapshot());
        assert gained.queueSteps(result.snapshot(), local).size() == 2;
        queue.refresh(merged);
        String refreshed = queue.encode();
        queue.refresh(reopened.queueSteps(result.snapshot(), local));
        assert queue.encode().equals(refreshed) && !queue.automatic(0);
        queue.begin("Repeat", false, true);
        queue.finish(true);
        queue.refresh(gained.queueSteps(sessions.get(4L), local));
        assert queue.next().label.equals("Repeat") && !queue.automatic(0);
        for (int i = 1; i < queue.size(); i++)
            assert !queue.get(i).codes.contains(416) && !queue.get(i).codes.contains(523);
        TrialSummary summary = new TrialSummary();
        summary.setTrend(reopened.summary());
        assert summary.report("Stopped", queue).contains("reopened [416, 523]");
        DecoderComparison other = new DecoderComparison();
        other.include(publication("fresh", false), 0);
        sessions.put(6L, other.snapshot());
        ConfidenceTrends missing = new ConfidenceTrends(sessions);
        assert missing.report().contains("[3, 3, 4, 0, —] · mixed");
        assert missing.report().contains("recording removals between sessions 7");
        assert missing.followUps().stream().anyMatch(x -> x.codes.contains(523) && !x.control && x.label.equals("Switch"));
        for (int code : Wk2Reports.subscriptions()) assert missing.report().contains("\n" + code + " · [");
    }

    private static void sessionHistory() {
        java.util.Set<String> slots = new java.util.HashSet<>();
        for (int i = 1; i <= SessionHistory.LIMIT; i++) assert slots.add(SessionHistory.slot(i));
        assert SessionHistory.slot(1).equals(SessionHistory.slot(SessionHistory.LIMIT + 1));
        assert SessionHistory.Snapshot.decode(null) == null;
        assert SessionHistory.Snapshot.decode("broken") == null;
        DecoderComparison result = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        first.report(0);
        result.include(first, 0);
        result.include(first, 0);
        result.include(publication("support-one", false), 0);
        SessionHistory.Snapshot a = result.snapshot();
        String saved = a.encode();
        assert SessionHistory.Snapshot.decode(saved.substring(0, saved.length() - 6)) == null;
        SessionHistory.Snapshot restored = SessionHistory.Snapshot.decode(saved);
        assert restored.encode().equals(saved);
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        result.include(second, 0);
        result.include(idleControl("idle", "Switch", false, false), 0);
        result.include(publication("support-two", false), 0);
        SessionHistory.Snapshot b = SessionHistory.Snapshot.decode(result.snapshot().encode());
        assert saved.equals(a.encode());
        String change = SessionHistory.compare("A", restored, "B", b);
        assert change.contains("shared 2 · added 3 · removed 0") : change;
        assert change.contains("523 · 2 → 3 · 0 → 0 · threshold met");
        assert change.contains("523 · 1 → 2");
        assert change.contains("523 · Switch · 0 → 1 · 3 → 4");
        assert change.contains("Newly met [416, 514, 515, 516, 517, 518, 519, 520, 521, 523]");
        assert change.contains("370 · 0 → 0 · 0 → 0 · unresolved");
        assert change.contains("522 · 0 → 0 · 0 → 0 · unresolved");
        result.include(idleControl("noise", "Switch", true, false), 0);
        result.include(publication("conflict", true), 0);
        String loss = SessionHistory.compare("B", b, "C", result.snapshot());
        assert loss.contains("Reopened [416, 523]") && loss.contains("416 · 3 → 1 · 0 → 1");
        assert loss.contains("523 · Switch · 0 → 1 · 4 → 0");
        DecoderComparison other = new DecoderComparison();
        other.include(publication("support-two", false), 0);
        String expired = SessionHistory.compare("B", b, "D", other.snapshot());
        assert expired.contains("shared 1 · added 0 · removed 4") && expired.contains("4 → —");
    }

    private static void sessionReports() {
        TrialQueue queue = new TrialQueue();
        TrialPlan.Step step = new TrialPlan.Step("Lumière", false, "Test");
        step.codes.add(523);
        queue.add(step);
        TrialSummary session = new TrialSummary();
        queue.begin(step.label, false, true);
        session.begin(step.label, false, queue.next());
        assert session.report("Checkpoint", queue).contains("Unfinished · Action · Lumière");
        session.finish(true, true, queue.finish(true));
        DecoderComparison result = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        first.report(0);
        result.include(first, 0);
        result.include(first, 0);
        String report = result.confidenceReport("Rolling saved trials");
        assert report.contains("1 distinct recording IDs across 2 inputs");
        assert report.contains("523 · 40 80 P2 bit 6 · E-Save battery mode (vendor) · 1 / 1 / 1 / 1 / 0 · unresolved");
        assert report.contains("523 · 2/3") && report.contains("Switch · 0 → 1 · 3/4");
        for (int code : Wk2Reports.subscriptions())
            assert report.contains(code + " · " + DecoderAnalysis.label(code));
        session.compare(result.satisfiedCodes(), report);
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        result.include(second, 0);
        result.include(idleControl("idle", "Switch", false, false), 0);
        report = result.confidenceReport("Rolling saved trials");
        assert report.contains("523 · 3/3") && report.contains("threshold met");
        session.compare(result.satisfiedCodes(), report);
        session.begin("Switch", true, null);
        queue.begin("Switch", true, false);
        session.finish(false, false, queue.finish(false));
        String text = session.report("Interrupted", queue);
        assert text.contains("Completed actions 1 · idle 0 · interrupted 1 · retries needed 1");
        assert text.contains("newly met [523]") && text.contains("missing frames 523");
        assert text.contains("Lumière") && text.contains("Idle · Switch · interrupted");
        assert !text.contains("Unfinished") && !text.contains("2E400480");
        TrialSummary reopened = new TrialSummary();
        reopened.compare(result.satisfiedCodes(), report);
        result.include(idleControl("noise", "Switch", true, false), 0);
        reopened.compare(result.satisfiedCodes(), result.confidenceReport("Updated"));
        assert reopened.report("Stopped", queue).contains("reopened [523]");
    }

    private static void trialSequence() {
        DecoderComparison result = new DecoderComparison();
        result.include(publication("a", false), 0);
        result.include(publication("a", false), 0);
        result.include(publication("bad", false), 1);
        result.include(publication("legacy-1", false), 0);
        assert result.satisfiedCodes().isEmpty();
        result.include(publication("b", false), 0);
        assert result.satisfiedCodes().size() == 9 : result.report();
        result.include(publication("conflict", true), 0);
        assert !result.satisfiedCodes().contains(416) && result.satisfiedCodes().size() == 8;

        TrialPlan.Step a = new TrialPlan.Step("Lamp", false, "Act");
        a.codes.add(514);
        TrialPlan.Step b = new TrialPlan.Step("Lamp", true, "Idle");
        b.codes.add(523);
        b.codes.add(514);
        java.util.List<TrialPlan.Step> kept = TrialSequence.remaining(Arrays.asList(a, b), result.satisfiedCodes());
        assert kept.size() == 1 && kept.get(0).codes.equals(java.util.Collections.singleton(523));
        assert b.codes.size() == 2;
        TrialSequence session = new TrialSequence();
        for (int i = 1; i <= TrialSequence.LIMIT; i++) {
            session.started(i % 2 == 1 ? a : b);
            String reason = session.pauseReason(i % 2 == 1 ? b : a, java.util.Collections.emptySet());
            if (i < TrialSequence.LIMIT) assert reason == null;
            else assert reason.contains("limit");
        }
        session = new TrialSequence();
        session.started(b);
        assert session.pauseReason(b, result.satisfiedCodes()).contains("Missing");
        assert session.pauseReason(a, result.satisfiedCodes()).contains("threshold");
        assert session.pauseReason(null, result.satisfiedCodes()).contains("empty");
        TrialPlan.Step repeat = new TrialPlan.Step("Lamp", true, "Idle");
        repeat.codes.addAll(b.codes);
        assert session.pauseReason(repeat, result.satisfiedCodes()).contains("unchanged");
        TrialPlan.Step blank = new TrialPlan.Step("", false, "Choose");
        blank.codes.add(370);
        assert session.pauseReason(blank, result.satisfiedCodes()).contains("label");

        TrialQueue queue = new TrialQueue();
        queue.add(a);
        queue.add(b);
        session = new TrialSequence();
        queue.begin("Lamp", false, true);
        session.started(queue.next());
        queue.frame(new byte[]{46, 64, 4, 112, 0, 0, 0, 0});
        queue.finish(true);
        queue.refresh(java.util.Collections.emptyList());
        assert session.pauseReason(queue.next(), java.util.Collections.emptySet()) == null;
        queue.begin("Lamp", true, true);
        session.started(queue.next());
        queue.finish(true);
        queue.refresh(java.util.Collections.emptyList());
        assert session.pauseReason(queue.next(), java.util.Collections.emptySet()).contains("Missing");
    }

    private static void guidedTrials() {
        DecoderComparison result = new DecoderComparison();
        DecoderAnalysis first = guided("first", false, true, false);
        assert first.report(0).contains("Switch · 0 → 1 · 3/4");
        result.include(first, 0);
        result.include(first, 0);
        assert !result.report().contains("Switch · 0 → 1 · 4/4");
        DecoderAnalysis second = guided("second", false, true, false);
        second.report(0);
        result.include(second, 0);
        assert result.report().contains("Need a matching idle control");
        assert !result.satisfiedCodes().contains(523);
        result.include(idleControl("missing", "Switch", false, true), 0);
        result.include(idleControl("other", "Other", false, false), 0);
        assert !result.report().contains("Switch · 0 → 1 · 4/4");
        DecoderAnalysis idle = idleControl("idle", "Switch", false, false);
        result.include(idle, 0);
        result.include(idle, 0);
        assert result.report().contains("Idle changes 0/1") : result.report();
        assert result.report().contains("Switch · 0 → 1 · 4/4") : result.report();
        assert result.report().contains("Separated from [522] · Isolated among observed codes");
        assert result.satisfiedCodes().contains(523);
        result.include(idleControl("noise", "Switch", true, false), 0);
        assert result.report().contains("Switch · 0 → 1 · 0/4");
        assert result.report().contains("Idle changes 1/2");
        assert !result.satisfiedCodes().contains(523);
        DecoderComparison coupled = new DecoderComparison();
        for (String id : new String[]{"a", "b"}) {
            coupled.trial(id, "Test", 370, 0, "0 → 1", true, true);
            coupled.observe(id, "Test", 522, true, true);
        }
        coupled.control("idle", "Test", 370, 0, false);
        assert coupled.report().contains("Unresolved with [522]");
        assert coupled.report().contains("370 · Test · 0 → 1 · 3/4");
        coupled.trial("c", "Test", 370, 0, "0 → 1", true, true);
        coupled.observe("c", "Test", 522, false, false);
        assert coupled.report().contains("Unresolved with [522]");
        coupled.observe("c", "Test", 522, false, true);
        assert coupled.report().contains("Separated from [522] · Isolated among observed codes");
        assert result.report().contains("523 · 3/3");
        assert guided("partial", false, false, false).report(0).contains("incomplete");
        assert guided("noisy", true, true, false).report(0).contains("No qualifying changes");
        assert guided("lost", false, true, false).report(1).contains("No qualifying changes");
        assert guided("conflict", false, true, true).report(0).contains("523 · 1/3 · disagreement");
    }

    private static void decoderComparison() {
        DecoderCapture c = new DecoderCapture();
        c.toggle();
        c.mark("  Test \"A\"\n door  ");
        assert c.snapshot()[2].contains("\"label\":\"Test \\\"A\\\" door\"");
        DecoderComparison result = new DecoderComparison();
        for (String id : new String[]{"one", "one", "two", "three"}) {
            DecoderAnalysis a = new DecoderAnalysis();
            a.recording = id;
            a.event(1, 0, Wk2Reports.WK2, "frame", 0);
            a.frame("2E4004800000003B");
            a.event(2, 100000000, Wk2Reports.WK2, "marker", 1, "Test");
            a.event(3, 110000000, Wk2Reports.WK2, "callback", 0);
            a.callback(523, id.equals("three") ? 0 : 1);
            a.event(4, 120000000, Wk2Reports.WK2, "frame", 0);
            a.frame("2E400480004000FB");
            assert a.report(0).contains("Marker #1 · Test");
            result.include(a, 0);
        }
        String report = result.report();
        assert report.contains("Recordings 3") && report.contains("shared recording") : report;
        assert report.contains("Test · 523 · 0 → 1 · frames 3/3 · SYU agrees 2") : report;
        assert report.contains("523 · 40 80 P2 bit 6 · E-Save battery mode (vendor) · 3 / 2 / 1") : report;
    }

    private static void decoder5C() {
        DecoderAnalysis a = new DecoderAnalysis();
        String[] frames = {"2E20025C0180", "2E28025C0178", "2E4E025C0152", // sub-IDs
                "2E5C0101A1", "2E5C0101A1", "2E5C0101A0", // last checksum invalid
                "2E5C020100A0", "2E5C0102A0", "2E5C00A3"};
        for (int i = 0; i < frames.length; i++) {
            a.event(i + 1, i, Wk2Reports.WK2, "frame", 0);
            a.frame(frames[i]);
        }
        a.event(10, 10, 5308790, "frame", 0);
        a.frame("2E5C0101A1");
        String report = a.report(0);
        assert report.contains("Frames 8") && report.contains("1 invalid") : report;
        assert report.contains("2E 5C · payload 01 only 2 · other payloads 3") : report;
        assert report.contains("First different 5C · event 7 · 2E5C020100A0") : report;
        assert !a.hasFrames(370);
    }

    private static void decoderAnalysis() {
        decoder5C();
        DecoderAnalysis a = new DecoderAnalysis();
        int id = Wk2Reports.WK2;
        a.event(1, 0, id, "callback", 0);
        a.callback(416, 2);
        a.event(2, 10000000, id, "frame", 0);
        a.frame("2E5D0200029E");
        a.event(3, 500000000, id, "marker", 4);
        a.event(4, 600000000, id, "frame", 0);
        a.frame("2E5D0200039D");
        a.event(5, 650000000, id, "callback", 0);
        a.callback(416, 3);
        a.event(6, 660000000, id, "callback", 0);
        a.callback(416, 3);
        a.event(7, 670000000, id, "frame", 0);
        a.frame("2E400480004000FB");
        a.event(8, 680000000, id, "callback", 0);
        a.callback(523, 0);
        a.event(9, 690000000, id, "disconnect", 0);
        a.event(10, 700000000, id, "callback", 0);
        a.callback(522, 0);
        a.event(11, 710000000, id, "frame", 0);
        a.frame("2E5D02000200");
        a.event(12, 720000000, 374, "frame", 0);
        a.frame("2E5D0200029E");
        String report = a.report(3);
        for (String part : new String[]{"Frames 3 · Markers 1", "1 invalid", "3 dropped",
                "Equal 2 · Differ 0 · Matched changes 1", "Equal 0 · Differ 1",
                "#4 +100 ms · 416 frame 2 → 3", "#4 +150 ms · 416 SYU 2 → 3",
                "Frames 1 · SYU 1 · Last 0 / 0\nNo paired observations"})
            assert report.contains(part) : report;
    }

    private static void decoderCapture() {
        DecoderCapture c = new DecoderCapture();
        c.callback(1000, new int[]{2687350});
        assert c.empty();
        c.toggle();
        c.mark();
        DecoderStream stream = new DecoderStream();
        int[] first = {46, 64, 4, 128};
        int[] second = {0, 64, 0, 251, 46, 93, 2, 0, 2, 158};
        for (int[] chunk : new int[][]{first, second}) {
            c.callback(1019, chunk);
            stream.accept(chunk, c::frame);
        }
        c.callback(523, new int[]{1});
        String[] snap = c.snapshot();
        DecoderAnalysis inventory = new DecoderAnalysis();
        inventory.event(1,1,373,"frame",0);
        inventory.frame("2E5D0200029E");
        inventory.event(2,2,424,"callback",0);
        inventory.callback(416,2);
        inventory.event(3,3,424,"frame",0);
        inventory.frame("2E5D02000200");
        String summary = inventory.report(0);
        assert summary.contains("1 invalid") && summary.contains("5D×1") && summary.contains("416=1");
        assert !summary.contains("WK2") && !inventory.hasFrames(416) && !inventory.observed(416);
        DecoderComparison combined = new DecoderComparison();
        combined.include(inventory, 0);
        assert !combined.hasWk2() && combined.report().contains("5D×1") && !combined.report().contains("WK2");
        DecoderCapture generic = new DecoderCapture();
        generic.toggle();
        for (int id : new int[]{0, 373, 424}) {
            generic.callback(1000, new int[]{id});
            assert generic.profile() == id;
            generic.frame(new byte[]{46, 93, 2, 0, 2, (byte)158});
            String row = generic.snapshot()[generic.size()];
            assert row.contains("2E5D0200029E") && !row.contains("wk2_layout");
        }
        assert snap.length == 8 && snap[1].contains("\"profile\":2687350");
        assert snap[2].contains("\"number\":1") && snap[3].contains("\"event\":\"chunk\"");
        assert snap[5].contains("2E400480004000FB") && snap[5].contains("\"522\":0,\"523\":1");
        assert snap[6].contains("\"416\":2") && snap[7].contains("\"code\":523");
        c.disconnect();
        c.callback(370, new int[]{254});
        assert c.snapshot()[9].contains("\"profile\":null");
        c.toggle();
        int stopped = c.size();
        c.callback(523, new int[]{0});
        assert c.size() == stopped;
        c.clear();
        assert c.empty() && snap[7].contains("\"seq\":7");
        c = new DecoderCapture(500);
        c.toggle();
        for (int i = 0; i < 50; i++) c.mark();
        assert c.dropped() > 0 && c.size() + c.dropped() == 51;
        assert c.snapshot()[0].contains("\"dropped\":" + c.dropped());
    }

    private static void wk2Reports() {
        Wk2Reports r = new Wk2Reports();
        assert !r.signal(416, 2);
        assert r.signal(1000, 2687350);
        assert r.signal(416, 2) && !r.signal(522, -1);
        assert r.summary().contains("416   — / 2");
        DecoderStream stream = new DecoderStream();
        stream.accept(new int[]{46, 93, 2, 0, 2, 158}, r::frame);
        assert r.summary().contains("416   2 / 2  equal");
        for (int code : Wk2Reports.subscriptions()) assert r.signal(code, 1);
        stream.accept(new int[]{46, 64, 4, 112, 0, 128, 0, 203,
                46, 64, 4, 128, 0, 64, 0, 251, 46, 64, 4, 192, 0, 0, 254, 253}, r::frame);
        String s = r.summary();
        assert s.contains("514   1 / 1  equal") && s.contains("521   0 / 1  differ") : s;
        assert s.contains("522   0 / 1  differ") && s.contains("523   1 / 1  equal") : s;
        assert s.contains("370   254 / 1  differ") : s;
        assert !r.signal(1000, 374) && !r.signal(416, 1);
        assert r.signal(1000, 2687350) && !r.summary().contains("equal");
        r.reset();
        assert r.summary().contains("Waiting");
    }

    private static void syuSettingsLabels() {
        Wk2Vehicle v = new Wk2Vehicle(false);
        String[] panel = {"Auto start/stop", "Stability control", "Hill descent control", "Parking assist",
                "Eco mode", "Sport mode", "Collision warning", "Lane departure warning"};
        for (int active = 0; active < 8; active++) {
            report(v, 0x40, 0x70, 255, 128 >> active, 255);
            String snapshot = v.details();
            assert snapshot.contains("Shared FYT panel · WK2 mapping unverified");
            for (int i = 0; i < panel.length; i++) {
                String expected = (514 + i) + "=" + (i == active ? 1 : 0) + " · " + panel[i]
                        + (i == active ? " · checked" : " · unchecked");
                assert snapshot.contains(expected) : expected;
            }
        }
        report(v, 0x40, 0x80, 255, 0xBF, 255);
        report(v, 0x40, 0xB0, 0x15, 0, 0);
        report(v, 0x40, 0xC0, 0, 0x83, 0xFE);
        report(v, 0x5D, 0, 2);
        String d = v.details();
        for (String expected : new String[]{"142=5 · Compass point index", "147=131 · WIN_LIST",
                "218=1 · Power side steps · retract", "223=1 · Power side step · store", "370=254 · 40 C0 · P3 (raw)", "416=2 · 5D P1 · A/C mode on other variants only",
                "522=1 · 40 80 · P2 bit 7 (raw)", "523=0 · 40 80 · P2 bit 6 (raw)"})
            assert d.contains(expected) : expected;
        assert d.contains("Unknown vendor message");
        String[] prompts = {"No vendor prompt", "Entry blocked · vehicle moving", "brake pedal pressed",
                "parking brake applied", "outside Park or Neutral", "Exit blocked · vehicle moving",
                "Exit prompt", "Retraction reported", "Reset reported"};
        for (int i = 0; i < prompts.length; i++) {
            report(v, 0x40, 0xC0, 0, 0, i);
            assert v.details().contains("370=" + i + " ·") && v.details().contains(prompts[i]);
        }
        report(v, 0x40, 0x80, 0, 64);
        report(v, 0x40, 0xC0, 0, 1);
        assert v.details().contains("522=0") && v.details().contains("523=1") && !v.details().contains("370=");
    }

    private static void wk2Settings() {
        Wk2Vehicle v = new Wk2Vehicle(false);
        // Each row is a settings sub-ID, three bytes and an expected vendor update.
        int[][] groups = {
            {0, 3, 5, 0, 417, 5}, {1, 0xBF, 5, 0, 101, 1},
            {2, 1, 0, 0, 377, 1}, {3, 2, 0, 0, 168, 0}, {16, 1, 0, 0, 178, 1},
            {32, 158, 188, 0xA1, 104, 2}, {33, 0, 0, 0xF5, 179, 5},
            {48, 0x91, 5, 2, 115, 2}, {64, 90, 20, 3, 123, 2}, {65, 3, 40, 0, 303, 3},
            {80, 0x23, 0x82, 0x24, 402, 2}, {81, 255, 0, 0, 404, 255},
            {96, 0x89, 9, 0, 415, 2}, {112, 0, 0x80, 0, 514, 1}, {128, 0, 0x40, 0, 523, 1},
            {144, 2, 0, 0, 125, 2}, {160, 0x85, 0x69, 0x69, 133, 2},
            {161, 0x89, 0x94, 0xA0, 325, 0}, {176, 0x1F, 0xA5, 0, 142, 8},
            {192, 4, 2, 255, 371, 1}, {208, 0x14, 0, 4, 226, 1}, {224, 1, 2, 0x70, 394, 1}
        };
        for (int[] row : groups) {
            Wk2Vehicle single = new Wk2Vehicle(false);
            report(single, 0x40, row[0], row[1], row[2], row[3]);
            assert single.details().contains("\n" + row[4] + "=" + row[5]) : single.details();
            report(v, 0x40, row[0], row[1], row[2], row[3]);
        }
        report(v, 0x40, 254, 0xAB, 0xCD);
        report(v, 0x5D, 6, 255);
        report(v, 0x5F, 0x81, 9, 3, 6, 31);
        String d = v.details();
        for (String expected : new String[]{"Setting 254 · AB CD", "AUX 6 recall · on", "Power delay · 5 min",
                "Rear ParkSense volume · high", "Pressure · kPa", "Headlight delay · 30 s", "Valet mode · on",
                "Microphone · built-in", "Steering wheel A/C controls · on", "Beeper · on", "416=255",
                "199=1 · Road speed · on", "206=1 · 3-color jump · on", "Ambient color · blue-green", "210=31 · Blue"})
            assert d.contains(expected) : expected;
        report(v, 0x5F, 0, 1);
        report(v, 0x5D, 1);
        report(v, 0x40, 1);
        assert d.equals(v.details());
        report(v, 0x40, 1, 0);
        assert !v.details().contains("360=") && v.details().contains("Valet mode · on");
        report(v, 0x5F, 0, 255, 0, 0, 0);
        assert v.details().contains("207=255 · Ambient color") && !v.details().contains("blue-green");
        v.reset();
        assert v.details().isEmpty();
    }

    private static void mediaAndInputs() {
        Wk2Vehicle v = new Wk2Vehicle(false);
        for (int i = 1; i <= 10; i++) report(v, 0x19, i, 65, 48+i-1);
        for (int i = 1; i <= 4; i++) report(v, 0x44, i, 0, 1, 2, 0, 64+i);
        report(v, 0x10, 4);
        assert v.details().contains("Video request");
        report(v, 0x20, 66, 1);
        assert v.details().contains("Drive mode request");
        report(v, 0x51, 136, 231, 255, 2);
        assert v.details().contains("42=1 43=1 48=1 46=1 47=1 44=7 40=-3 67=1");
        report(v, 0x10, 8);
        report(v, 0x11, 1);
        report(v, 0x20, 23, 3);
        report(v, 0x41, 128);
        report(v, 0x42, 255, 0x15, 128);
        report(v, 0x43, 1, 2, 1, 12, 34, 0, 3, 5, 2, 0);
        report(v, 0x4C, 254);
        report(v, 0x48, 0, 0, 254);
        report(v, 0x53, 3, 255, 255, 0, 0, 0, 1);
        report(v, 0x57, 0x12, 0x34, 0x56, 0x78, 0xF9);
        report(v, 0x59, 0, 0, 0, 0x15);
        String d = v.details();
        for (int i = 0; i < 10; i++) assert d.contains("(" + (430+i) + ") · A" + i);
        for (String part : new String[]{"CarLink request", "source 5", "Volume +3", "right 0 · left 1",
                "181=255", "182=1", "183=0", "352=1 353=0 354=1 356=128",
                "CD track 258 / 512 · elapsed 00:03:05 · total 01:12:34", "title (192) · A",
                "album (193) · B", "artist (194) · C", "list (355) #258 · D", "490=254", "40=-1",
                "239=1 240=1 241=65535", "327=1 328=2", "334=8 383=9", "396=1 397=0 398=1 399=0 400=1"})
            assert d.contains(part) : part;
        report(v, 0x44, 1, 0, 0, 0, 255, 254, 90, 0);
        assert v.details().contains("title (192) · Z");
        report(v, 0x44, 1, 0, 0, 0, 65);
        report(v, 0x44, 4, 0, 0, 0, 0, 65);
        report(v, 0x43, 255, 255, 1, 12, 34, 0, 3, 5, 2, 0);
        assert v.details().contains("CD track unavailable");
        assert !v.details().contains("elapsed 00:03:05") && !v.details().contains("total 01:12:34");
        report(v, 0x43, 255, 254, 1, 12, 34, 0, 3, 5, 2, 0);
        assert v.details().contains("CD track 65534 / 512");
        report(v, 0x43, 1, 2);
        report(v, 0x42, 1);
        report(v, 0x20, 33);
        assert !v.details().contains("CD title") && !v.details().contains("CD list");
        assert !v.details().contains("CD track") && !v.details().contains("CD state");
        assert !v.details().contains("Volume +3");
        for (int type : new int[]{0x10,0x11,0x19,0x20,0x41,0x42,0x43,0x44,0x4C,0x51,0x53,0x54,0x55,0x56,0x57,0x58,0x59}) {
            for (int length = 0; length <= 16; length++) {
                int[] payload = new int[length];
                java.util.Arrays.fill(payload, 255);
                report(v, type, payload);
            }
        }
        assert v.details().contains("244=255") && v.details().contains("271=255");
        assert v.details().contains("309=255") && v.details().contains("340=255");
        assert Wk2Telemetry.rearTarget(0) == -2 && Wk2Telemetry.rearTarget(255) == -3;
        v.reset();
        assert v.details().isEmpty();
    }

    private static void nestedFields() {
        SyuDiscovery discovery = new SyuDiscovery();
        int[] packets = {46,32,2,92,1,128,46,40,2,92,1,120,46,78,2,92,1,82,46,92,1,1,161};
        for (int profile : new int[]{334,139,139+(7<<16),Wk2Reports.WK2,0}) {
            discovery.accept(0,1000,new int[]{profile});
            new DecoderStream().accept(packets, f -> discovery.frame(1,f));
            observeFrame(discovery, 0x5D, 0, 3);
            String s = discovery.summary();
            assert s.contains("20 P0=5C") == (profile == 334);
            assert s.contains("233=1") == (profile == 334);
            assert s.contains("241=1") == (profile == 139);
        }
    }

    private static void observeFrame(SyuDiscovery live, int type, int... data) {
        live.frame(0, vendorFrame(type, data));
    }

    private static byte[] vendorFrame(int type, int... data) {
        byte[] frame = new byte[data.length + 4];
        frame[0] = 46;
        frame[1] = (byte)type;
        frame[2] = (byte)data.length;
        int sum = type + data.length;
        for (int i = 0; i < data.length; i++) {
            frame[i+3] = (byte)data[i];
            sum += data[i];
        }
        frame[frame.length-1] = (byte)~sum;
        return frame;
    }

    private static void frame33AndPanel() {
        SyuDiscovery live = new SyuDiscovery();
        live.accept(0,1000,new int[]{Wk2Reports.WK2});
        observeFrame(live,0x33,255,255,128,0,255,255,255);
        observeFrame(live,0x33,0,0,0,0,0,0);
        observeFrame(live,0x30,1,2,3,4,5,6,7);
        observeFrame(live,0x40,112,0,255);
        observeFrame(live,0x40,112,0,128);
        assert live.summary().contains("Frames missing P3 · 2 · Checksum bit 7 set in 1");
        assert !live.summary().contains("Last 524");
        observeFrame(live,0x40,112,0,255,127);
        assert live.summary().contains("Last 524=0") && live.summary().contains("ON icon · standard");
        observeFrame(live,0x40,112,0,0,128);
        live.accept(1,197,new int[]{16777215});
        live.accept(2,197,new int[]{16777216});
        live.accept(3,524,new int[]{1});
        live.accept(4,524,new int[]{2});
        String text = live.summary();
        assert text.contains("33 · Frames 1 · Last 195=65535 196=32768 197=16777215") : text;
        assert text.contains("SYU 197 · Callbacks 1 · Last 16777215");
        assert text.contains("SYU 524 · Callbacks 1 · Last 1") && text.contains("ON icon · highlighted");
        assert !text.contains("Average fuel consumption");
        live.accept(5,1000,new int[]{373});
        assert !live.summary().contains("Frames missing P3");
        observeFrame(live,0x19,32,0);
        assert live.summary().contains("STEER_MAIN · 172=1") && !live.summary().contains("524=");
        live.accept(6,1000,new int[]{786806});
        observeFrame(live,0x40,112,0,0,128);
        assert live.summary().contains("524=1") && !live.summary().contains("172=1");
        observeFrame(live,0x40,112,0,129);
        assert live.summary().contains("Grand Cherokee · Panel selections") && !live.summary().contains("524=");
        assert live.summary().contains("514=1 · Auto start/stop") && live.summary().contains("515=0");
        assert live.summary().contains("521=1 · Lane departure warning");
        live.accept(6,1000,new int[]{852342});
        observeFrame(live,0x40,112,0,64);
        assert live.summary().contains("515=1") && live.summary().contains("514=0");
        live.accept(6,1000,new int[]{5308790});
        observeFrame(live,0x40,112,0,64);
        assert !live.summary().contains("Panel selections");
        live.accept(7,1000,new int[]{786856});
        observeFrame(live,0x33,0,76,1,244,1,2,3);
        assert live.summary().contains("7.6 (unit pending)") && live.summary().contains("50.0 km/h");
        observeFrame(live,0x38,10,0,0,0,0,0,0,0,0,0);
        assert live.summary().contains("7.6 mpg US") && live.summary().contains("6605.1 mi");
        live.accept(8,1000,new int[]{(25<<16)|424});
        observeFrame(live,0x33,1);
        assert !live.summary().contains("Average speed");
        observeFrame(live,0x33,255,255,255,255,255,255,255);
        assert live.summary().contains("2026 layout") && live.summary().contains("Total distance —");
        live.accept(9,1000,new int[]{(18<<16)|424});
        observeFrame(live,0x33,0,1,0,2,0,0,3);
        assert !live.summary().contains("Average fuel consumption");

        DecoderAnalysis capture = new DecoderAnalysis();
        capture.event(1,1,Wk2Reports.WK2,"frame",0);
        capture.frame("2E330700010002000003BF");
        capture.event(2,2,Wk2Reports.WK2,"frame",0);
        capture.frame("2E400470000080CB");
        capture.event(2,2,Wk2Reports.WK2,"frame",0);
        capture.frame("2E4003700080CC");
        assert capture.report(0).contains("Frames missing P3 · 1 · Checksum bit 7 set in 1");
        capture.event(3,3,Wk2Reports.WK2,"callback",0);
        capture.callback(195,1);
        String report = capture.report(0);
        assert report.contains("195=1 196=2 197=3") && report.contains("Last 524=1") : report;
        assert report.contains("SYU 195 · Callbacks 1") && !report.contains("SYU 524 · Callbacks");
        DecoderCapture recording = new DecoderCapture();
        recording.callback(1000, new int[]{Wk2Reports.WK2});
        recording.toggle();
        int[] packets = {46,51,7,0,1,0,2,0,0,3,191,46,64,4,112,0,0,128,203};
        new DecoderStream().accept(packets, recording::frame);
        recording.callback(1000, new int[]{786856});
        new DecoderStream().accept(packets, recording::frame);
        String[] rows = recording.snapshot();
        assert rows[2].contains("\"195\":1,\"196\":2,\"197\":3") && rows[3].contains("\"524\":1");
        assert !rows[5].contains("\"195\":") && !rows[6].contains("\"524\":");
    }

    private static void callbackLayouts() {
        SyuDiscovery live = new SyuDiscovery();
        live.accept(0,1000,new int[]{2687350});
        live.accept(0,342,new int[]{1});
        live.frame(250000000L,vendorFrame(0x42,0,16,0));
        live.accept(250000001L,354,new int[]{0});
        String row = "42 route flag · 354 0/1 | 342 1/1";
        assert live.summary().contains(row) : live.summary();
        live.accept(250000002L,342,new int[]{1});
        assert live.summary().contains(row);
        live.baseline();
        assert !live.summary().contains("Callback tables");
        live.frame(0,vendorFrame(0x59,0,0,0,2));
        live.accept(250000001L,385,new int[]{1});
        assert !live.summary().contains("Callback tables");
        live.frame(300000000L,vendorFrame(0x40,0x70,0,0,1));
        live.accept(300000001L,358,new int[]{1});
        assert !live.summary().contains("40 C0 message");
        live.frame(310000000L,vendorFrame(0x12,0,0,0,0,0,0,0,1,44));
        live.accept(310000001L,397,new int[]{300});
        assert live.summary().contains("12 rear right · 409 — | 397 1/1");
        live.accept(400000000L,1000,new int[]{374});
        assert !live.summary().contains("Callback tables");
        DecoderAnalysis a = new DecoderAnalysis();
        a.event(1,1,2687350,"frame",0);
        a.frame("2E4C010DA5");
        a.event(3,3,2687350,"callback",0);
        a.callback(478,13);
        assert !a.report(0).contains("4C status ·");
        a.event(4,4,2687350,"callback",0);
        a.callback(478,13);
        a.event(5,5,2687350,"frame",0);
        a.frame("2E4C010DA5");
        assert a.report(0).contains("4C status · 490 — | 478 1/1");
    }

    private static void passiveVendorSignals() {
        callbackLayouts();
        frame33AndPanel();
        SyuDiscovery live = new SyuDiscovery();
        live.accept(0, 1000, new int[]{Wk2Reports.WK2});
        DecoderStream stream = new DecoderStream();
        for (int pair = 0; pair < 4; pair++) {
            int media = pair << 3, hood = pair << 1;
            stream.accept(new int[]{46,66,3,0,media,0,186-media,46,89,4,0,0,0,hood,162-hood},
                    f -> live.frame(0, f));
            assert VendorFields.rearMedia(0, media, 0).contains("Car UI") == (pair != 0);
            assert VendorFields.cooldown(hood).contains("bits differ") == (pair == 1 || pair == 2);
        }
        live.accept(1,490,new int[]{14});
        live.accept(2,397,new int[]{2});
        String text = live.summary();
        assert text.contains("353 or 354) 3/4 · 354 alone 1") : text;
        assert text.contains("397 and 398 differ in 2/4") : text;
        assert text.contains("4C · Frames 0") && text.contains("SYU 490 · Callbacks 1 · Last 14");
        assert !text.contains("SYU 397 · Callbacks");
        live.baseline();
        assert !live.summary().contains("354 alone");
        live.accept(3,354,new int[]{1});
        live.accept(4,1000,new int[]{374});
        assert !live.summary().contains("SYU 354");

        DecoderAnalysis a = new DecoderAnalysis();
        String[] packets = {"2E4203001000AA", "2E590400000002A0", "2E4C010DA5",
                "2E4C010DA6", "2E4C00B3", "2E5C0101A1"};
        for (int i = 0; i < packets.length; i++) {
            a.event(i+1,i,Wk2Reports.WK2,"frame",0);
            a.frame(packets[i]);
        }
        a.event(7,7,Wk2Reports.WK2,"callback",0);
        a.callback(490,15);
        a.event(8,8,2883958,"callback",0);
        a.callback(490,1);
        String report = a.report(0);
        assert report.contains("354 alone 1") && report.contains("differ in 1/1") : report;
        assert report.contains("4C · Frames 1 · Last P0 13") && report.contains("SYU 490 · Callbacks 1 · Last 15");
        assert report.contains("payload 01 only 1") && report.contains("1 invalid");
        assert Wk2Reports.subscriptions().length == 12;
    }

    private static void vendorFields() {
        passiveVendorSignals();
        Wk2Vehicle v = new Wk2Vehicle(false);
        report(v, 0x12, 1, 1, 94, 255, 255, 1, 95, 1, 96);
        report(v, 0x13, 10);
        report(v, 0x42, 4, 12, 4);
        report(v, 0x49, 0x1B, 0xBC, 8, 0, 1, 2, 17, 18);
        report(v, 0x53, 2, 0, 0, 0, 0, 0, 0);
        report(v, 0x57, 0x19, 0x14, 0x52, 0x31, 2);
        report(v, 0x59, 1, 0, 0x11, 9);
        report(v, 0x63, 0xE0);
        report(v, 0x4C, 1);
        String d = v.details();
        for (String part : new String[]{"35.0 / — / 35.1 / 35.2 psi", "Hybrid 4WD", "Paused · Shuffle on",
                "Rear media · Source HDMI 2", "Transmission Sport", "Traction Street", "Suspension code 3",
                "Launch range 3500 rpm", "Gear 1 2000 rpm", "Gear 4 6250 rpm", "Gear 5–8 code 18",
                "Battery Charge on · Battery Save off", "AWD 50/50", "Stability Rock", "Race indicator Sport",
                "Launch control on", "Line lock on · Cooldown on", "Hood ajar (397/398) 0/0", "Battery status 1", "Rear screen on · Remote lock on · Front Aux",
                "490=1 · WK2 meaning unverified"}) assert d.contains(part) : part;
        assert !d.contains("Ford");
        report(v, 0x12, 255, 1, 94, 0, 0, 0, 0, 0, 0);
        assert !v.details().contains("Vendor tire pressure");
        assert VendorFields.hybrid(255).contains("code 255");
        assert VendorFields.screen(0x30).contains("code 3");
        assert VendorFields.cooldown(2).contains("1/0") && VendorFields.cooldown(4).contains("0/1");

        SyuDiscovery discovery = new SyuDiscovery();
        int[] packets = {46,76,1,1,177, 46,64,4,48,0,0,8,131};
        for (int id : new int[]{2883958,4981110,2687350,374+(62<<16),160,160+(6<<16),0}) {
            discovery.accept(0,1000,new int[]{id});
            new DecoderStream().accept(packets, f -> discovery.frame(1,f));
            observeFrame(discovery, 0x5D, 0, 3);
            String summary = discovery.summary();
            assert summary.contains("416=3 · 16 Auto") == (id == 2883958 || id == 4981110) : summary;
            assert summary.contains("Ford door keypad · 490=1") == (id == 2883958 || id == 4981110) : summary;
            assert summary.contains("490=2 · High") == (id == 160) : summary;
        }
        discovery.accept(0,1000,new int[]{2883958});
        observeFrame(discovery, 0x5D, 0);
        assert !discovery.summary().contains("416=");
        observeFrame(discovery, 0x5D, 0, 255);
        assert discovery.summary().contains("416=255 · code 255");
        discovery.frame(2, new byte[]{46,76,1,1,0});
        assert !discovery.summary().contains("490=");
    }

    private static void telemetry() {
        vendorFields();
        mediaAndInputs();
        nestedFields();
        int[] mapped = {10, 0, 2, 4, 6, 8, 9};
        for (int i = 0; i <= 255; i++) assert Wk2Telemetry.radar(i) == (i < 7 ? mapped[i] : 10);
        Wk2Vehicle v = new Wk2Vehicle(false);
        report(v, 0x22, 1, 2, 3, 4);
        report(v, 0x23, 5, 6, 0, 255);
        String parked = v.summary();
        assert parked.contains("Rear FYT levels (L → R) 0 / 2 / 4 / 6") : parked;
        assert parked.contains("Front FYT levels (L → R) 8 / 9 / 10 / 10");
        report(v, 0x22, 4, 5);
        assert parked.equals(v.summary());
        report(v, 0x4D, 255, 254, 0, 3);
        report(v, 0x4E, 1, 94, 1, 104, 0);
        report(v, 0x4F, 129, 128);
        report(v, 0x53, 0, 255, 254, 0, 5, 0, 3);
        report(v, 0x54, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14);
        report(v, 0x55, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1);
        report(v, 0x56, 1, 9, 5, 24, 0, 10, 0, 11, 0, 255, 0, 8, 10, 4, 20);
        report(v, 0x57, 0x30, 0, 0, 0);
        report(v, 0x58, 1, 60, 70, 80, 90, 255);
        report(v, 0x59, 0, 40, 0x21, 0);
        report(v, 0x5A, 4, 64, 50, 128, 12, 65, 0, 128, 42);
        report(v, 0x5D, 5, 6);
        report(v, 0x5F, 128, 1, 2, 3, 4);
        report(v, 0x60, 0, 100, 0, 20, 0, 30, 0, 40, 0, 101, 0, 102, 0, 103, 0, 104);
        String d = v.details();
        for (String expected : new String[]{"Camera mode flags (1013) 14", "Pitch -2° · Roll 3°", "35.0 psi / 36.0 psi", "-2 / 5 / 3",
                "Engine/battery 1/2", "Engine/battery 14/13", "09:05–full", "Next when plugged in", "Drive setup Snow",
                "3000 3500 4000 4500 —", "RPM 2000", "Gear D", "50 mph", "1.2 bar", "256 Nm", "42 kW",
                "358=1", "199=1 · Road speed · on", "200=0 · Engine RPM · off", "Current 1.00 / 0.20 / 0.30 / 0.40", "Peak 1.01 / 1.03 / 1.04 / 1.02"})
            assert d.contains(expected) : expected + " missing in " + d;
        report(v, 0x5A, 1, 2);
        assert d.equals(v.details());
    }

    private static void vendorLayouts() {
        Wk2Vehicle v = new Wk2Vehicle(false);
        report(v, 7, 1, 1, 2);
        report(v, 7, 10, 1, 2, 3);
        report(v, 0x12, 4, 0, 1, 0, 2, 0, 3, 0, 4);
        report(v, 0x13, 255);
        report(v, 0x33, 1, 2, 3, 4, 1, 2, 3);
        report(v, 0x48, 0xfc, 0xff, 70);
        report(v, 0x49, 0x1b, 0xa8, 1, 2, 3, 4, 5, 6);
        report(v, 0x63, 0xe0);
        report(v, 0x40, 0x70, 0, 0, 128);
        report(v, 0x40, 0x80, 0, 192);
        String s = v.details();
        for (String expected : new String[]{"156 · Driving mileage (raw) 258", "165 · Trip B time (raw) 66051",
                "405=4 406=1 407=2 408=3 409=4", "410=255", "195=258 196=772 197=66051",
                "42=1 43=1 86=1 67=1 46=1 47=1 44=15", "499=0 500=1 501=2 502=3 503=2 504=1",
                "513=6", "349=1 350=1 351=2", "524=1", "Max regeneration", "Battery Charge"})
            assert s.contains(expected) : expected + s;
        for (int type : new int[]{7, 0x12, 0x13, 0x33, 0x48, 0x49, 0x63})
            for (int size = 0; size < 10; size++) report(v, type, new int[size]);
    }

    private static void wk2Vehicle() {
        Wk2Vehicle v = new Wk2Vehicle(false);
        report(v, 0x24, 0x5C);
        report(v, 0x22, 0, 1, 128, 255);
        report(v, 0x30, 86, 49, 0);
        report(v, 0x51, 0x88, 0x47, 0, 1);
        String live = v.summary();
        assert live.contains("hood, front left, rear left, tailgate") : live;
        assert live.contains("0 / 1 / 128 / 255") && live.endsWith("Unlocked · Face");
        assert live.contains("version · V1") && live.contains("auto · LO · Fan 7");
        report(v, 0x22, 5);
        report(v, 0x51, 0, 0);
        assert live.equals(v.summary());
        Wk2Vehicle swapped = new Wk2Vehicle(true);
        report(swapped, 0x24, 0x40);
        assert swapped.summary().equals("Open · front right");
        report(v, 0x24, 0);
        assert v.summary().contains("All closed") && !v.summary().contains("tailgate");
        for (int type : new int[]{0x14, 0x15, 0x16, 0x18, 0x1A}) report(v, type, 65, 10, 66);
        for (int code : new int[]{426, 427, 428, 429, 496}) assert v.details().contains(code + " · A B");
        report(v, 0x17, 0xA1, 1, 2, 3, 4, 5, 6, 0x6B);
        report(v, 0x40, 16, 1, 2, 3);
        report(v, 0x40, 32, 255);
        report(v, 0x4D, 255, 254, 1, 2);
        report(v, 0x4E, 0, 3, 1, 0, 255);
        report(v, 0x52, 255, 165, 0, 16, 128, 201, 128, 201, 128, 147, 0, 191,
                146, 128, 93, 76, 248, 128, 40, 0, 55, 128, 0);
        report(v, 0x5A, 255, 1, 0, 2, 0, 3, 0, 4, 0);
        report(v, 0x60, 0, 1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6, 0, 7, 0, 8);
        report(v, 0x5C, 1);
        String fields = v.details();
        assert fields.contains("290=1 291=1") && fields.contains("298=1 299=11 385=2 418=10 419=1");
        assert fields.contains("Setting 16 · 01 02 03") && fields.contains("Setting 32 · FF");
        assert fields.contains("281=65534 282=258") && fields.contains("283=3 284=256 300=255");
        assert fields.contains("Steering -91° left") && fields.contains("Coolant 161 °F") && fields.contains("Battery 14.6 V");
        assert fields.contains("Oil pressure 19.1 psi") && fields.contains("Intake 53 °F");
        assert fields.contains("227=65445") && fields.contains("238=146 301=32861") && fields.contains("395=32768");
        assert fields.contains("343=255 344=256") && fields.contains("347=1024");
        assert fields.contains("368=6 375=7 376=8") && fields.contains("5C · WK2 periodic sample match · function unknown\nraw 01");
        for (int type : new int[]{0x17, 0x4D, 0x4E, 0x52, 0x5A, 0x60}) report(v, type, 1);
        assert fields.equals(v.details());
        report(v, 0x5C, 1, 0);
        assert v.details().contains("5C · raw 01 00") && !v.details().contains("periodic sample");
        report(v, 0x5C, 2);
        assert v.details().contains("5C · raw 02");
        new DecoderStream().accept(new int[]{46, 92, 1, 1, 160}, v::accept);
        assert v.details().contains("5C · raw 02");
        new DecoderStream().accept(new int[]{46, 92, 1, 1, 161}, v::accept);
        assert v.details().contains("periodic sample match");
        v.reset();
        assert v.summary().isEmpty() && v.details().isEmpty();
    }

    private static void wk2Motion() {
        Wk2Motion motion = new Wk2Motion();
        DecoderStream stream = new DecoderStream();
        // One callback contains idle followed by full left steering.
        stream.accept(new int[]{46, 40, 4, 0}, motion::accept);
        assert motion.summary().isEmpty();
        stream.accept(new int[]{0, 178, 2, 31, 46, 41, 2, 75, 235, 158}, motion::accept);
        String idle = motion.summary();
        assert idle.contains("Speed (raw) 0") && idle.contains("690 RPM") : idle;
        assert idle.contains("-530.1°") : idle;
        stream.accept(new int[]{46, 41, 2, 16, 0, 196}, motion::accept);
        assert motion.summary().contains("+1.6°") && motion.summary().contains("690 RPM");
        stream.accept(new int[]{46, 41, 2, 228, 20, 220}, motion::accept);
        assert motion.summary().contains("+534.8°");
        // Synthetic unsigned words 0x8123 and 0xABCD.
        stream.accept(new int[]{46, 40, 4, 35, 129, 205, 171, 183}, motion::accept);
        String moving = motion.summary();
        assert moving.contains("33059") && moving.contains("43981 RPM") : moving;
        assert moving.contains("+534.8°");
        // Bad checksum, wrong payload length, and unrelated valid outside temperature.
        stream.accept(new int[]{46, 41, 2, 0, 0, 0, 46, 40, 0, 215, 46, 39, 2, 77, 1, 136}, motion::accept);
        assert moving.equals(motion.summary());
        motion.reset();
        assert motion.summary().isEmpty();
        stream.accept(new int[]{46, 41, 2, 255, 255, 214}, motion::accept);
        assert motion.summary().contains("-0.1°") && motion.summary().contains("Engine —");
    }

    private static void wk2Climate() {
        Wk2Climate readings = new Wk2Climate(false);
        DecoderStream stream = new DecoderStream();
        // Published WK2 captures, split mid-climate and joined to outside temperature.
        stream.accept(new int[]{46, 33, 8, 204, 15, 69}, readings::accept);
        assert readings.summary().isEmpty();
        stream.accept(new int[]{68, 1, 0, 0, 0, 113, 46, 39, 2, 77, 1, 136}, readings::accept);
        String live = readings.summary();
        assert live.contains("Left 69 °F · Right 68 °F · Dual") : live;
        assert live.contains("Climate auto · A/C on · Fan auto") && live.contains("Outside 37 °F");
        stream.accept(new int[]{46, 39, 2, 0, 1, 0, 46, 32, 2, 1, 1, 219}, readings::accept);
        assert live.equals(readings.summary());
        stream.accept(new int[]{46, 39, 2, 78, 0, 136}, readings::accept);
        assert readings.summary().contains("Outside -0.5 °C") && readings.summary().contains("Left 69");
        stream.accept(new int[]{46, 39, 2, 0, 1, 213}, readings::accept);
        assert readings.summary().contains("Outside Unavailable");
        readings.reset();
        assert readings.summary().isEmpty();
        Wk2Climate swapped = new Wk2Climate(true);
        assert !swapped.accept(new byte[]{46, 33, 0, -34});
        byte[] frame = {46, 33, 8, (byte) 160, 99, 0, 68, 64, 33, 0, (byte) 147, 0};
        for (int i = 1; i < frame.length - 1; i++) frame[11] -= frame[i];
        frame[11]--;
        assert swapped.accept(frame) && !swapped.accept(frame);
        String text = swapped.summary();
        assert text.contains("Left 20.0 °C · Right LO · Linked") && text.contains("Fan 3");
        assert text.contains("Recirculation · Vents face feet") && text.contains("Rear on");
        assert text.contains("Heat 2/1 · Vent 1/3") && text.contains("Heated wheel on");
    }

    private static void decoderStream() {
        int[] sample = {0x2E, 0x20, 2, 1, 1, 0xDB};
        byte[] expected = {0x2E, 0x20, 2, 1, 1, (byte) 0xDB};
        java.util.List<byte[]> frames = new java.util.ArrayList<>();
        for (int split = 1; split < sample.length; split++) {
            DecoderStream stream = new DecoderStream();
            stream.accept(Arrays.copyOf(sample, split), frames::add);
            assert frames.isEmpty();
            stream.accept(Arrays.copyOfRange(sample, split, sample.length), frames::add);
            assert frames.size() == 1 && Arrays.equals(expected, frames.remove(0));
        }
        DecoderStream stream = new DecoderStream();
        stream.accept(new int[]{99, 0x2E, 0x20, 2, 1, 1, 0, 0x2E, 0x20, 2, 1, 1, -37,
                0x2E, 0x20, 2, 1, 1, 219}, frames::add);
        assert frames.size() == 2 && Arrays.equals(expected, frames.remove(0))
                && Arrays.equals(expected, frames.remove(0));
        stream.accept(new int[]{46, 32, 2}, frames::add);
        stream.profile(Wk2Reports.WK2);
        stream.accept(new int[]{1, 1, 219}, frames::add);
        assert frames.isEmpty();
        stream.accept(new int[]{46, 32, 2}, frames::add);
        stream.profile(Wk2Reports.WK2);
        stream.accept(new int[]{1, 1, 219}, frames::add);
        assert frames.size() == 1;
        frames.clear();
        stream.accept(new int[]{46, 32, 2}, frames::add);
        stream = new DecoderStream(); // reconnect
        stream.accept(new int[]{1, 1, 219}, frames::add);
        assert frames.isEmpty();
        // Replay the observed split across module 7 callbacks (1019).
        stream.accept(new int[]{0x2E, 0x52, 0x17, 0xFF, 0xA5, 0, 0x10, 0x80, 0xC9,
                0x80, 0xC9, 0x80, 0x93, 0, 0xBF, 0x92, 0x80, 0x5D}, frames::add);
        assert frames.isEmpty();
        stream.accept(new int[]{0x4C, 0xF8, 0x80, 0x28, 0, 0x37, 0x80, 0, 0x6C}, frames::add);
        assert frames.size() == 1 && frames.remove(0).length == 27;

        int[] longest = new int[259];
        longest[0] = 46;
        longest[2] = 255;
        longest[3] = 46;
        longest[258] = 210;
        for (int b : longest) stream.accept(new int[]{b}, frames::add);
        assert frames.size() == 1 && frames.get(0).length == 259;
    }

    private static DecoderAnalysis motionRun(String id, int scale, boolean swap) {
        DecoderAnalysis run = new DecoderAnalysis();
        run.recording = id;
        run.event(1, 0, Wk2Reports.WK2, "start", 0);
        for (int i = 0; i < 8; i++) {
            int speed = 1000 + i, rpm = 800 + i % 4 * 100;
            long time = i * 1000000000L;
            run.motion.frame(time, new byte[]{46, 40, 4, (byte)speed, (byte)(speed >> 8),
                    (byte)rpm, (byte)(rpm >> 8), 0});
            run.motion.callback(time, 1031, swap ? rpm : speed * scale);
            run.motion.callback(time, 1032, rpm);
        }
        return run;
    }

    private static GpsCalibration gpsRun(int frameScale, int syuScale, int base) {
        GpsCalibration fit = new GpsCalibration(0);
        for (int i = 0; i < 24; i++) {
            long t = 1000L * i;
            int kmh = base + (i % 8) * 9;
            fit.frame.raw(t, kmh * frameScale);
            if (syuScale != 0) fit.syu.raw(t, syuScale > 0 ? kmh * syuScale : 1000 - kmh);
            fit.fix(t, t, kmh / 3.6, .2);
            fit.advance(t + 400);
        }
        return fit;
    }

    private static void testGpsDrift() {
        DashboardMotion dash = new DashboardMotion();
        DashboardMotion.Mapping speed = new DashboardMotion.Mapping(1031, "speed", .01);
        dash.install(speed);
        dash.install(new DashboardMotion.Mapping(1032, "RPM", 1));
        dash.calibrate(.01);
        dash.callback(0, 1000, new int[]{Wk2Reports.WK2});
        byte[] frame = {46, 40, 4, (byte)0xd0, 7, 0, 0, 0};
        dash.frame(10, frame);
        dash.callback(11, 1031, new int[]{20});
        assert dash.display(11).contains("20.0 (SYU 1031)");
        GpsHistory h = new GpsHistory();
        h.add(java.util.UUID.randomUUID(), 1, gpsRun(100, 2, 18));
        dash.revalidate(h, 0);
        assert dash.pauseFlags() == 2 && dash.settings().contains("ratio conflict");
        dash.callback(500, 1031, new int[]{40});
        dash.callback(501, 1032, new int[]{800});
        assert dash.display(501).contains("20.0 (2E 28)") && dash.display(501).contains("800 (SYU 1032)");
        assert dash.display(501).contains("1031 paused");
        dash.revalidate(new GpsHistory(), dash.pauseFlags());
        assert dash.pauseFlags() == 2;
        GpsHistory recovery = new GpsHistory();
        for (int i = 1; i <= 3; i++) {
            java.util.UUID id = java.util.UUID.randomUUID();
            recovery.add(id, i, gpsRun(100, 1, 18));
            recovery.add(id, i, gpsRun(100, 1, 18));
            recovery.add(java.util.UUID.randomUUID(), i, new GpsCalibration(0));
            dash.revalidate(GpsHistory.restore(recovery.encode()), dash.pauseFlags());
            dash.revalidate(recovery, dash.pauseFlags());
            assert dash.pauseFlags() == (i == 3 ? 0 : 2);
        }
        assert dash.settings().contains("SYU 1031 · revalidated");
        dash.callback(600, 1031, new int[]{20});
        assert dash.display(600).contains("20.0 (SYU 1031)");
        recovery.add(java.util.UUID.randomUUID(), 9, gpsRun(120, 0, 18));
        dash.revalidate(recovery, 0);
        assert dash.pauseFlags() == 1;
        assert dash.display(601).contains("Speed (raw) 2000 (2E 28)");
        assert dash.display(601).contains("800 (SYU 1032)");
        DashboardMotion restored = new DashboardMotion();
        restored.install(speed);
        restored.calibrate(.01);
        restored.revalidate(new GpsHistory(), dash.pauseFlags());
        assert restored.pauseFlags() == 1;
        restored.revalidate(recovery, restored.pauseFlags());
        assert restored.pauseFlags() == 1;
        for (int i = 0; i < 3; i++) recovery.add(java.util.UUID.randomUUID(), 10 + i, gpsRun(100, 0, 18));
        restored.revalidate(recovery, restored.pauseFlags());
        assert restored.pauseFlags() == 0 && restored.validation().contains("2E 28 · revalidated");
        GpsHistory high = new GpsHistory();
        high.add(java.util.UUID.randomUUID(), 1, gpsRun(102, 0, 90));
        assert high.checkFrame(.01, false).paused; // under 3% drift, over 2 km/h prediction error
        assert h.check1031(0, speed, false).paused;
        assert !h.check1031(0, new DashboardMotion.Mapping(1031, "RPM", 1), false).paused;
        dash.clear();
        assert dash.pauseFlags() == 0 && !dash.configured();
    }

    private static void testGpsHistory() {
        GpsHistory h = new GpsHistory();
        java.util.UUID first = java.util.UUID.randomUUID();
        h.add(first, 1, gpsRun(100, 1, 18));
        h.add(first, 2, gpsRun(10, 2, 18));
        assert h.score(false).level == 1 && h.score(true).level == 1;
        h.add(java.util.UUID.randomUUID(), 3, gpsRun(101, 0, 18));
        assert h.score(false).level == 2 && h.score(true).level == 1;
        h.add(java.util.UUID.randomUUID(), 4, gpsRun(100, 1, 18));
        h.add(java.util.UUID.randomUUID(), 5, gpsRun(100, 1, 18));
        assert h.score(false).level == 3 && h.score(true).level == 3;
        assert Math.abs(h.dashboardScale(new DashboardMotion.Mapping(1031, "speed", .01)) - .01) < 1e-10;
        assert h.dashboardScale(new DashboardMotion.Mapping(1031, "speed", 1)) == 0;
        assert h.dashboardScale(new DashboardMotion.Mapping(1031, "RPM", 1)) == 0;
        String stored = h.encode();
        GpsHistory restored = GpsHistory.restore(stored + "\ninvalid");
        assert stored.equals(restored.encode());
        assert restored.report(null).equals(h.report(null));
        assert GpsHistory.restore(stored.replace("gps1|2687350", "gps1|374")).score(false).level == 0;
        assert GpsHistory.restore("gps1|2687350\n" + first + "|1|24,NaN,0,1|0,0,0,0").score(false).level == 0;
        restored.add(java.util.UUID.randomUUID(), 6, gpsRun(120, 1, 18));
        assert restored.score(false).level == 0 && restored.score(true).level == 3;
        assert restored.dashboardScale(null) == 0;
        h.add(java.util.UUID.randomUUID(), 7, gpsRun(100, -1, 18));
        assert h.score(false).level == 3 && h.score(true).level == 0;
        GpsHistory high = new GpsHistory();
        high.add(java.util.UUID.randomUUID(), 8, gpsRun(100, 1, 90));
        high.add(java.util.UUID.randomUUID(), 9, gpsRun(102, 1, 90));
        assert high.score(false).text.contains("held-out RMS") && high.score(false).level == 0;
        for (int i = 0; i < 20; i++) h.add(java.util.UUID.randomUUID(), 10 + i, new GpsCalibration(0));
        assert h.encode().split("\n").length == 21 && !h.encode().contains(first.toString());
        assert h.score(false).level == 0 && h.score(true).level == 0;
    }

    private static void testGpsCalibration() {
        GpsCalibration fit = new GpsCalibration(1000);
        GpsCalibration unstable = new GpsCalibration(1000);
        GpsCalibration constant = new GpsCalibration(1000);
        for (int i = 0; i < 20; i++) {
            long t = (i + 1) * 1000L;
            int kmh = 18 + 9 * (i % 8);
            fit.frame.raw(t - 200, 9999);
            fit.frame.raw(t + 100, kmh * 10);
            fit.syu.raw(t - 400, kmh);
            fit.fix(t + 200, t, kmh / 3.6, .25);
            fit.fix(t + 300, t, kmh / 3.6, .25);
            fit.advance(t + 399);
            assert fit.frame.count() == i;
            fit.advance(t + 400);
            if (i < 19) assert fit.frame.verified() == 0;
            unstable.frame.raw(t, kmh * (i % 2 + 1));
            unstable.syu.raw(t, 100 - kmh);
            unstable.fix(t, t, kmh / 3.6, .1);
            constant.frame.raw(t, 36);
            constant.fix(t, t, 10, .1);
            constant.advance(t + 500);
            unstable.advance(t + 500);
        }
        assert fit.frame.count() == 20 && fit.syu.count() == 20;
        assert Math.abs(fit.frame.verified() - .1) < 1e-8;
        assert Math.abs(fit.syu.verified() - 1) < 1e-8;
        assert fit.report().contains("1/10 km/h");
        assert !fit.conflicts(new DashboardMotion.Mapping(1031, "speed", .1));
        assert fit.conflicts(new DashboardMotion.Mapping(1031, "speed", 10));
        assert fit.conflicts(new DashboardMotion.Mapping(1031, "RPM", 1));
        assert constant.frame.verified() == 0;
        assert unstable.frame.verified() == 0 && unstable.syu.verified() == 0;
        assert GpsCalibration.units(1.609344).contains("mph");
        assert GpsCalibration.units(.036).contains("1/100 m/s");
        assert GpsCalibration.units(.7).contains("No common");
        GpsCalibration bad = new GpsCalibration(100);
        bad.fix(200, 50, 20, .1);
        bad.fix(200, 201, 20, .1);
        bad.fix(3000, 900, 20, .1);
        bad.fix(3000, 3000, 2, .1);
        bad.fix(3000, 3000, Double.NaN, .1);
        bad.fix(3000, 3000, 20, .6);
        assert bad.report().contains("0 accepted · 6 skipped");
        bad.frame.raw(2599, 72);
        bad.fix(3000, 3000, 20, .1);
        bad.advance(3500);
        assert bad.frame.count() == 0;
        DashboardMotion dash = new DashboardMotion();
        dash.calibrate(fit.frame.verified());
        dash.callback(1000, 1000, new int[]{Wk2Reports.WK2});
        dash.frame(1100, new byte[]{46, 40, 4, (byte)200, 0, 0, 0, 0});
        assert dash.display(1100).contains("20.0 (2E 28)");
        dash.install(new DashboardMotion.Mapping(1031, "speed", .1));
        dash.callback(1150, 1031, new int[]{20});
        assert dash.display(1150).contains("20.0 (SYU 1031)");
        dash.clear();
        assert !dash.configured();
    }

    private static void testDashboardMotion() {
        DecoderComparison comparison = new DecoderComparison();
        comparison.include(motionRun("one", 100, false), 0);
        comparison.include(motionRun("two", 100, false), 0);
        assert comparison.verifiedMotion()[0] == null && comparison.verifiedMotion()[1] == null;
        comparison.include(motionRun("three", 100, false), 0);
        DashboardMotion.Mapping[] verified = comparison.verifiedMotion();
        DashboardMotion dash = new DashboardMotion();
        for (DashboardMotion.Mapping m : verified) {
            assert m != null;
            dash.install(DashboardMotion.Mapping.decode(m.encode()));
        }
        assert DashboardMotion.Mapping.decode("v1|2687350|1031|speed|NaN") == null;
        assert DashboardMotion.Mapping.decode("v1|2687350|1031|speed|0") == null;
        assert DashboardMotion.Mapping.decode("v1|374|1031|speed|1") == null;
        assert DashboardMotion.Mapping.decode("bad") == null;
        dash.callback(1, 1031, new int[]{1500});
        assert dash.display(1).contains("waiting");
        dash.callback(2, 1000, new int[]{Wk2Reports.WK2});
        assert !dash.display(2).contains("SYU");
        dash.callback(3, 1031, new int[]{1500, 7});
        dash.callback(4, 1032, new int[]{760});
        assert dash.display(4).contains("15 (SYU 1031)") && dash.display(4).contains("760 (SYU 1032)");
        assert !dash.display(2003).contains("1031") && dash.display(2003).contains("1032");
        assert !dash.display(2004).contains("SYU");
        dash.frame(3000, new byte[]{46, 40, 4, 25, 0, 32, 3, 0});
        dash.callback(3010, 1031, new int[]{9000});
        dash.callback(3020, 1032, new int[]{801});
        assert dash.display(3020).contains("25 (2E 28)") && dash.display(3020).contains("801 (SYU 1032)");
        dash.callback(3030, 1032, new int[]{-1});
        assert dash.display(3030).contains("800 (2E 28)");
        dash.callback(3040, 1000, new int[]{374});
        assert dash.display(3040).contains("waiting");
        dash.callback(3050, 1000, new int[]{Wk2Reports.WK2});
        assert !dash.display(3050).contains("2E 28");
        dash.install(new DashboardMotion.Mapping(1031, "RPM", 0.5));
        dash.callback(3060, 1031, new int[]{400});
        assert dash.display(3060).contains("RPM 800 (SYU 1031)");
        dash.callback(3070, 1031, new int[]{Integer.MAX_VALUE});
        assert !dash.display(3070).contains("SYU");
        dash.disconnect();
        assert dash.configured() && dash.display(3080).contains("waiting");
        dash.clear();
        assert dash.display(3090).isEmpty();
        comparison.include(motionRun("four", 120, false), 0);
        assert comparison.verifiedMotion()[0] == null && comparison.verifiedMotion()[1] != null;
    }

    private static void testMotionConfidence() {
        DecoderComparison c = new DecoderComparison();
        DecoderAnalysis a = motionRun("a", 100, false);
        c.include(a, 0);
        c.include(a, 0);
        c.include(motionRun("legacy-12", 200, false), 0);
        c.include(motionRun("dropped", 200, false), 1);
        DecoderAnalysis broken = motionRun("broken", 200, false);
        broken.invalid();
        c.include(broken, 0);
        assert c.report().contains("1 usable IDs · 3 excluded files");
        assert c.report().contains("1/3 · speed");
        c.include(motionRun("b", 100, false), 0);
        assert c.report().contains("2/3 · speed");
        c.include(motionRun("c", 100, false), 0);
        assert c.report().contains("3/3 · scale verified across captures · speed × 100.000");
        assert c.report().contains("3/3 · scale verified across captures · RPM × 1.00000");
        c.include(motionRun("d", 101, false), 0);
        assert c.report().contains("prediction failed");
        c.include(motionRun("e", 110, false), 0);
        assert c.report().contains("conflicting scales");
        c.include(motionRun("f", 100, true), 0);
        assert c.report().contains("conflicting speed and RPM mappings");
        assert c.report().contains("3/3 · scale verified across captures · RPM");
        DecoderAnalysis sparse = motionRun("sparse", 100, false);
        for (int i = 0; i < 3; i++) sparse.motion.callback(9900000000L, 1031, 10);
        DecoderComparison low = new DecoderComparison();
        low.include(sparse, 0);
        assert low.report().contains("1031[0] · 0 usable IDs");
        DecoderAnalysis uncertain = motionRun("uncertain", 1, false);
        uncertain.motion.reset();
        for (int i = 1; i <= 8; i++) {
            uncertain.motion.frame(i, new byte[]{46, 40, 4, (byte)i, 0, (byte)(2*i), 0, 0});
            uncertain.motion.callback(i, 1031, i);
            uncertain.motion.callback(i, 1032, 10 - i);
        }
        low.include(uncertain, 0);
        assert low.report().contains("1031[0] · 0 usable IDs · 0 excluded files · 2 inconclusive files");
        assert low.report().contains("0/3 · varied capture failed both fits");
        DecoderComparison duplicate = new DecoderComparison();
        duplicate.include(a, 0);
        duplicate.include(motionRun("a", 100, true), 0);
        assert duplicate.report().contains("0/3 · conflicting snapshots");
    }

    private static void testMotionCorrelation() {
        DecoderAnalysis capture = new DecoderAnalysis();
        MotionCorrelation ambiguous = new MotionCorrelation(12);
        SyuDiscovery live = new SyuDiscovery();
        live.accept(0, 1000, new int[]{Wk2Reports.WK2});
        long seq = 0;
        for (int i = 1; i <= 8; i++) {
            long t = i * 1_000_000_000L;
            int speed = 100 * i, rpm = 800 + (i % 4) * 50;
            byte[] f = {46, 40, 4, (byte)speed, (byte)(speed >> 8), (byte)rpm, (byte)(rpm >> 8), -1};
            for (int j = 1; j < 7; j++) f[7] -= f[j];
            StringBuilder hex = new StringBuilder();
            for (byte b : f) hex.append(String.format("%02X", b & 255));
            capture.event(++seq, t - 10, Wk2Reports.WK2, "callback", 0);
            capture.callback(1031, i);
            capture.event(++seq, t, Wk2Reports.WK2, "frame", 0);
            capture.frame(hex.toString());
            capture.event(++seq, t + 10, Wk2Reports.WK2, "callback", 0);
            capture.callback(1032, rpm * 2);
            live.frame(t, f);
            live.accept(t, 1031, new int[]{rpm, 9});
            live.accept(t, 1032, new int[]{speed});
            ambiguous.frame(t, new byte[]{46, 40, 4, (byte)i, 0, (byte)(2*i), 0, 0});
            ambiguous.callback(t, 1031, i);
            ambiguous.callback(t, 1032, 0);
        }
        String report = capture.report(0);
        assert report.contains("1031[0] · 8/8 paired · speed candidate") : report;
        assert report.contains("Speed × 0.0100000") && report.contains("RPM × 2.00000");
        assert live.summary().contains("1031[0] · 8/8 paired · RPM candidate");
        assert live.summary().contains("1032[0] · 8/8 paired · speed candidate");
        assert ambiguous.summary().contains("8/8 paired · ambiguous");
        assert ambiguous.summary().contains("1032[0] · 8/8 paired · need");
        live.baseline();
        assert live.summary().contains("0/0 paired");
        live.frame(0, new byte[]{46, 40, 4, 1, 0, 2, 0, (byte) 0xD0});
        live.accept(250000000, 1031, new int[]{1});
        live.accept(250000000, 1031, new int[]{1});
        live.accept(250000001, 1032, new int[]{2});
        assert live.summary().contains("1/2 paired") && live.summary().contains("0/1 paired");
        capture.event(++seq, 9000000000L, Wk2Reports.WK2, "frame", 0);
        capture.frame("2E280400000000D3");
        seq++;
        capture.event(++seq, 9000000001L, Wk2Reports.WK2, "callback", 0);
        capture.callback(1031, 0);
        assert capture.report(0).contains("1031[0] · 8/9 paired");
    }

    private static void testDiscovery() {
        SyuDiscovery live = new SyuDiscovery();
        java.util.Set<Integer> codes = new java.util.HashSet<>();
        for (int code : SyuDiscovery.subscriptions()) assert codes.add(code);
        for (int code : new int[]{195,196,197,353,354,397,398,490,524}) assert codes.contains(code);
        live.decoderVersion("PA\u0000test\n1");
        live.decoderUpdater(100, 0);
        live.accept(0,1000,new int[]{2687350});
        assert live.summary().contains("Profile updater family · 3 (XP)");
        assert live.summary().contains("Last updater ID 0 (none selected)");
        assert live.summary().contains("Decoder version (may be cached) · PA test 1");
        live.decoderUpdater(2, 3);
        live.decoderUpdater(100, 3);
        assert !live.summary().contains("XP updater");
        live.decoderUpdater(2, 2);
        live.decoderUpdater(0, 64);
        live.decoderUpdater(1, 63);
        assert !live.summary().contains("64/63");
        live.decoderUpdater(1, 67648);
        assert live.summary().contains("2 (transferring) · 64/67648 bytes");
        live.decoderUpdater(2, 7);
        assert live.summary().contains("7 (CRC error)");
        live.decoderUpdater(2, 1);
        live.decoderUpdater(2, 2);
        assert !live.summary().contains("64/67648");
        live.decoderUpdater(2, 99);
        assert live.summary().contains("cached) · 99");
        live.decoderUpdater(100, 15);
        live.decoderUpdater(2, 3);
        assert !live.summary().contains("XP updater");
        assert live.summary().contains("Last updater ID 15 (BNR)");
        live.accept(1,1000,new int[]{(14<<16)|374});
        assert live.summary().contains("Profile updater family · 15 (BNR)");
        assert !live.summary().contains("Last updater ID") && !live.summary().contains("PA test");
        live.decoderVersion(null);
        for (int id : new int[]{Wk2Reports.WK2, 373, 424}) {
            live.accept(2,1000,new int[]{id});
            live.decoderVersion("CH-SS-07");
            assert live.summary().contains("Decoder version (may be cached) · CH-SS-07");
            assert !live.summary().contains("Grand Cherokee") && !live.summary().contains("Simple Soft");
        }
        live.decoderUpdater(100, 23);
        assert live.summary().contains("Last updater ID 23 (LCD)");
        live.decoderUpdater(100, 123);
        assert live.summary().contains("Last updater ID 123");
        live.reset();
        assert !live.summary().contains("updater");
        assert codes.contains(369) && codes.contains(227) && codes.contains(388);
        assert Wk2Telemetry.steering227(0).equals("Steering 0°");
        assert Wk2Telemetry.steering227(32768).equals("Steering -32768° left");
        assert Wk2Telemetry.ambient388(256).equals("Unavailable");
        assert Wk2Telemetry.ambient388(333).equals("37 °F");
        live.accept(0L, 1000, new int[]{Wk2Reports.WK2});
        live.accept(0L, 388, new int[]{79});
        live.accept(0L, 227, new int[]{90});
        assert live.summary().contains("Race cooldown ambient -0.5 °C");
        assert live.summary().contains("Steering 90° right");
        live.accept(0L, 1000, new int[]{Wk2Reports.WK2});
        observeFrame(live,0x28,0x34,0x80,0x56,0x12);
        assert live.summary().contains("Last raw speed (369/1031) 32820 · RPM (1032) 4694");
        assert !live.summary().contains("SYU 369 · Callbacks");
        live.accept(0L,369,new int[]{65535});
        live.accept(0L,369,new int[]{65536});
        assert live.summary().contains("SYU 369 · Callbacks 1 · Last 65535");
        DecoderCapture log = new DecoderCapture();
        log.callback(1000, new int[]{Wk2Reports.WK2});
        log.toggle();
        int[] packet = {46,40,4,52,128,86,18,183};
        new DecoderStream().accept(packet, log::frame);
        assert log.snapshot()[2].contains("\"369\":32820,\"1031\":32820,\"1032\":4694");
        log.frame(vendorFrame(0x27,77,1));
        log.frame(vendorFrame(0x27,0,1));
        assert log.snapshot()[3].contains("\"388\":333") && !log.snapshot()[4].contains("wk2_layout");
        int[] gauge = new int[23];
        gauge[0] = 255;
        gauge[1] = 165;
        log.frame(vendorFrame(0x52, gauge));
        assert log.snapshot()[5].contains("\"227\":65445");
        log.callback(1000, new int[]{374});
        new DecoderStream().accept(packet, log::frame);
        assert !log.snapshot()[7].contains("wk2_layout");
        live.accept(0L,1000,new int[]{374});
        assert !live.summary().contains("Last raw speed");
        assert codes.contains(1031) && codes.contains(1032) && codes.contains(1019);
        live.accept(0L, 1000, new int[]{Wk2Reports.WK2});
        live.accept(0L, 1019, new int[]{46});
        live.accept(0L, 1031, new int[]{0, 7});
        live.accept(0L, 1031, new int[]{0, 8});
        live.accept(0L, 1032, new int[]{750});
        live.accept(0L, 1032, new int[]{750});
        live.accept(0L, 1000, new int[]{Wk2Reports.WK2});
        assert live.summary().contains("1031[1]  7 → 8 · 1");
        assert live.summary().contains("1032[0]  750 → 750 · 0");
        assert !live.summary().contains("1019[");
        live.baseline();
        assert live.summary().contains("1031[1]  8 → 8 · 0");
        live.accept(0L, 1000, new int[]{374});
        assert live.summary().contains("1032[0]  unseen");
        live.accept(0L, 1032, new int[]{800});
        live.reset();
        assert !live.summary().contains("800");

        DecoderCapture recording = new DecoderCapture();
        recording.toggle();
        recording.callback(1031, new int[]{12, 4});
        recording.callback(1032, new int[]{875});
        recording.toggle();
        String jsonl = String.join("\n", recording.snapshot());
        assert jsonl.contains("\"code\":1031,\"ints\":[12, 4]");
        assert jsonl.contains("\"code\":1032,\"ints\":[875]");
    }

    private static void trialArchive() throws Exception {
        File root = java.nio.file.Files.createTempDirectory("trial-test").toFile();
        TrialArchive archive = new TrialArchive(root);
        assert archive.recent().length == 0;
        DecoderCapture recording = new DecoderCapture();
        recording.toggle();
        recording.mark("Température");
        recording.toggle();
        String[] snapshot = recording.snapshot();
        archive.save(snapshot);
        archive = new TrialArchive(root);
        File first = archive.recent()[0];
        assert Arrays.equals(java.nio.file.Files.readAllBytes(first.toPath()),
                String.join("", snapshot).getBytes(StandardCharsets.UTF_8));
        File partial = new File(first.getParentFile(), "pending.tmp");
        assert partial.createNewFile();
        assert archive.recent().length == 1;
        for (int i = 1; i <= 12; i++) archive.save(new String[]{"trial " + i});
        File[] files = archive.recent();
        assert files.length == 12 && !first.exists() && !partial.exists();
        for (int i = 0; i < files.length; i++)
            assert java.nio.file.Files.readAllLines(files[i].toPath()).get(0).equals("trial " + (12 - i));
        try {
            new TrialArchive(files[0]).save(snapshot);
            throw new AssertionError("Expected archive failure");
        } catch (java.io.IOException expected) {
            assert archive.recent().length == 12;
        }
        archive.clear();
        assert archive.recent().length == 0;
        assert first.getParentFile().delete() && root.delete();
    }

    public static void main(String[] args) throws Exception {
        trialArchive();
        automaticQueue();
        testGpsDrift();
        testGpsHistory();
        testGpsCalibration();
        testDashboardMotion();
        testMotionConfidence();
        testMotionCorrelation();
        testDiscovery();
        decoderStream();
        wk2Climate();
        wk2Motion();
        vendorLayouts();
        wk2Vehicle();
        telemetry();
        wk2Settings();
        wk2Reports();
        decoderCapture();
        decoderAnalysis();
        decoderComparison();
        confidenceTrends();
        sessionHistory();
        sessionReports();
        trialSequence();
        guidedTrials();
        followUps();
        retryOutcomes();
        guidedRecovery();
        trialQueue();
        syuSettingsLabels();
        // 1. Valid stock image
        byte[] goodStock = makeStockImage("2025.06.04 12:00:00 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT");
        UpdateValidator.Result r = UpdateValidator.validateBytes(goodStock);
        assert r.valid && r.hasL7870 && !r.isOpenFyt && r.blocks == 16 && r.warnings.isEmpty() : r.error;

        // 2. Bad checksum rejected
        byte[] badSum = Arrays.copyOf(goodStock, goodStock.length);
        badSum[badSum.length - 1] ^= 1;
        assert !UpdateValidator.validateBytes(badSum).valid;

        // 3. Missing _L7870_ rejected
        byte[] noTag = makeStockImage("2025.06.04 NOR_53_OTHER_N32P48F64");
        assert !UpdateValidator.validateBytes(noTag).valid;

        // 4. Built OpenFYT Stm32ud.bin (if passed on CLI)
        if (args.length > 0 && new File(args[0]).isFile()) {
            UpdateValidator.Result built = UpdateValidator.validateFile(new File(args[0]));
            assert built.valid && built.isOpenFyt && built.hasL7870 : built.error;
            System.out.println("Validated real OpenFYT image: " + built.version + " (" + built.blocks + " blocks)");
        }

        // 5. Protocol framing + round-trip codecs
        byte[] f0Payload = new byte[]{
            (byte) 0xF0, 1, 1, 4, 3, 0, 2, 0, 0, 0x0F, (byte) 0x80, 0, 0, 0, 42, 0, 0, 0, 0, 1, 2, 20, 0
        };
        OpenFytProtocol.ParseResult pr = OpenFytProtocol.parseFrames(OpenFytProtocol.frame(f0Payload));
        assert pr.payloads.size() == 1 && pr.leftover.length == 0;
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(pr.payloads.get(0));
        assert h != null && h.uptimeSeconds == 42 && h.storage == 4 && h.trialSummary().equals("confirmed");

        byte[] f2Payload = new byte[]{
            (byte) 0xF2, 1, (byte) 200, (byte) 180, (byte) 255, (byte) 255, (byte) 255,
            (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255,
            1, 0x3F, 50, 68, 0, 3,
            0x01, 0x20, 0x00, 0x40, 1, 2, 0, 0, 0x01, (byte) 0x80
        };
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(f2Payload);
        assert d != null && d.supply == 200 && d.acc() && !d.reverse() && d.fanOn() && d.unmuted()
                && d.socTemp == 68 && d.busErrors == 3 && d.hasCanStats
                && d.busRxBytes == 0x0120 && d.busTxBytes == 0x0040
                && d.busOre == 1 && d.busFe == 2 && d.baud == 38400 && !d.hasCanTotals;
        byte[] f2Long = Arrays.copyOf(f2Payload, 58);
        f2Long[14] = (byte) 0xFF;
        f2Long[30] = 1; f2Long[31] = 1; f2Long[32] = 44; f2Long[38] = 1; f2Long[42] = 2; f2Long[48] = 9;
        f2Long[50] = 3; f2Long[52] = 4; f2Long[54] = 5; f2Long[55] = 1; f2Long[56] = 2; f2Long[57] = 0x05;
        OpenFytProtocol.DiagSnapshot dl = OpenFytProtocol.decodeDiag(f2Long);
        assert dl.hasCanTotals && dl.busOre == 1 && dl.busFe == 300 && dl.canRx == 65536 && dl.canQueued == 131072
                && dl.canSent == 9 && dl.canRxDropped == 3 && dl.canTxDropped == 4 && dl.canDamaged == 5 && dl.canTxPin
                && dl.ampOn() && dl.antOn() && dl.hasAudioDiag && dl.panelAvdd == 2 && dl.muteReason == 0x05;
        assert !dl.secondMute();
        f2Long[13] |= 8;
        assert OpenFytProtocol.decodeDiag(f2Long).secondMute();
        assert OpenFytProtocol.EVENT_NAMES[12].equals("CRANK_MUTE");
        assert OpenFytProtocol.EVENT_NAMES[13].equals("AMP");
        assert OpenFytProtocol.EVENT_NAMES[14].equals("MUTE");
        assert OpenFytProtocol.FEATURE_NAMES.length == 24;
        assert OpenFytProtocol.EVENT_NAMES[16].equals("BUS_LOST");
        assert OpenFytProtocol.EVENT_NAMES[17].equals("BUS_BAUD");
        assert OpenFytProtocol.EVENT_NAMES[20].equals("DEEP");
        assert OpenFytProtocol.EVENT_NAMES[21].equals("WAKE_REFUSED");
        assert OpenFytProtocol.decodeBusErrArg((2 << 6) | 16).equals("FE ×16");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x2E, 0x20, 2, 1, 1, (byte) 0xDB}).contains("CRC OK");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x5A, (byte) 0xA5, 3, 0x12, 1, 2, 3, 0x1A}).contains("CRC OK");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFF}).equals("ACK (FF)");
        byte[] f5s = new byte[56];
        f5s[0] = (byte) 0xF5; f5s[1] = 0; f5s[2] = 0x12; f5s[3] = 0x34; f5s[4] = 5;
        f5s[7] = (byte) 0x96; f5s[11] = (byte) 0x96; f5s[14] = 1; f5s[15] = 1; f5s[17] = 1;
        f5s[23] = 9; f5s[29] = 4; f5s[39] = 42;
        OpenFytProtocol.CanStatus cs = OpenFytProtocol.decodeCanStatus(f5s);
        assert cs != null && cs.protoHi == 0x12 && cs.protoLo == 0x34 && cs.hwBaud == 38400
                && cs.rxFrames == 9 && cs.autoAcks == 4 && cs.dmaHwm == 42;
        byte[] f5t = new byte[]{(byte) 0xF5, 1, 0, 0, 10, 1, 0x2E, 0x20, 2, 1, 1, (byte) 0xDB};
        OpenFytProtocol.CanTapFrame tap = OpenFytProtocol.decodeCanTap(f5t);
        assert tap != null && !tap.tx && tap.tsMs == 10 && tap.data.length == 6;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAmp(true)).payloads.get(0)[2] == 0x57;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAntenna(true)).payloads.get(0)[2] == 0x63;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAntenna(false)).payloads.get(0)[2] == 0x62;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeyBeep(true)).payloads.get(0)[2] == 0x54;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeyBeep(false)).payloads.get(0)[2] == 0x53;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdFan(true)).payloads.get(0)[1] == 1;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeepAlive()).payloads.get(0)[2] == 0x60;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdMuteToggle()).payloads.get(0)[2] == 5;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUnmute()).payloads.get(0)[2] == 6;
        assert OpenFytProtocol.decodeMuteReason(0).equals("Unmuted");
        assert OpenFytProtocol.decodeMuteReason(0x09).equals("host-muted, reverse-mute");
        assert OpenFytProtocol.decodeAmpReason(0).equals("Off (host)");
        assert OpenFytProtocol.decodeAmpReason(1).equals("ON");
        assert OpenFytProtocol.decodeAmpReason(2).equals("Off (power)");

        // 6. Policy cross-field validation and write ordering
        int[] validPol = OpenFytProtocol.Policy.defaults().raw;
        assert Arrays.equals(OpenFytProtocol.parseFrames(OpenFytProtocol.cmdPolicyReset()).payloads.get(0),
                new byte[]{(byte) 0xF4, 1});
        byte[] resetReadback = new byte[26];
        resetReadback[0] = (byte) 0xF1;
        Arrays.fill(resetReadback, 14, 17, (byte) 255);
        assert Arrays.equals(OpenFytProtocol.Policy.decode(resetReadback).raw, validPol);
        assert OpenFytProtocol.Policy.decode(Arrays.copyOf(resetReadback, 25)) == null;
        resetReadback[8] = resetReadback[9] = (byte) 255;
        int[] maxTiming = OpenFytProtocol.Policy.decode(resetReadback).raw;
        assert maxTiming[6] == 255 && maxTiming[7] == 255 && OpenFytProtocol.validatePolicyValues(maxTiming) == null;
        assert OpenFytProtocol.validatePolicyValues(validPol) == null;
        int[] badLow = Arrays.copyOf(validPol, validPol.length);
        badLow[0] = 80; badLow[1] = 75;
        assert OpenFytProtocol.validatePolicyValues(badLow) != null;
        int[] badFan = Arrays.copyOf(validPol, validPol.length);
        badFan[4] = 60; badFan[5] = 65;
        assert OpenFytProtocol.validatePolicyValues(badFan) != null;

        int[] prev = OpenFytProtocol.Policy.defaults().raw;
        prev[0] = 64; prev[1] = 70; prev[4] = 65; prev[5] = 55;
        // Raising both low_off/low_on must write low_on (1) before low_off (0)
        int[][] raised = OpenFytProtocol.orderPolicyWrites(new int[][]{{0, 80}, {1, 90}, {4, 75}, {5, 68}}, prev);
        assert raised[0][0] == 1 && raised[1][0] == 0;
        assert raised[2][0] == 4 && raised[3][0] == 5;
        // Lowering both low_off/low_on must write low_off (0) before low_on (1), and fan_off (5) before fan_on (4)
        int[][] lowered = OpenFytProtocol.orderPolicyWrites(new int[][]{{1, 55}, {0, 50}, {4, 50}, {5, 40}}, prev);
        assert lowered[0][0] == 0 && lowered[1][0] == 1;
        assert lowered[2][0] == 5 && lowered[3][0] == 4;

        byte[] f3Payload = new byte[]{
            (byte) 0xF3, 1, 0x08, 0x00, 0x23, 0x41, 0x08, 0x00, 0x2A, 0x01, 0, 2, 1, 0, 10, 4, 55
        };
        OpenFytProtocol.BlackboxLog bb = OpenFytProtocol.decodeBlackbox(f3Payload);
        assert bb != null && bb.faultPc == 0x08002341L && bb.faultLr == 0x08002A01L && bb.busErrors == 2
                && bb.events.size() == 1 && bb.events.get(0).name().equals("LOW_VOLT") && bb.events.get(0).arg == 55;

        byte[] f4Payload = new byte[]{(byte) 0xF4, 2, 0, 0, 1, (byte) 0xFF, 'O', 'F'};
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(f4Payload);
        assert fi != null && fi.mask == 0x1FFL && fi.version.equals("OF");

        audioData();
        audioControl();
        linkStateAndTransactions();
        effectiveReverse();
        timingPresets();
        ampTimingWizard();
        buzzerPatterns();
        reverseProfiles();
        gpioOnlyBoundary();
        rejectsAndWarnings(goodStock);
        framing();
        limits();
        githubReleases();
        variants();
        signatures();
        pollLoop();
        System.out.println("CompanionTests: all assertions passed");
    }

    private static byte[] diag(int length, int flags, int causes) {
        byte[] p = new byte[length];
        p[0] = (byte) 0xF2; p[1] = 1; p[13] = 1; p[14] = 0x7F;
        p[57] = (byte) causes;
        if (length >= 68) { p[58] = (byte) flags; p[59] = 3; }
        return p;
    }

    private static void audioData() {
        byte[] full = diag(70, 0, 0);
        for (int n = 0; n <= full.length; n++) {
            boolean complete = n == 19 || n == 29 || n == 56 || n == 58 || n == 68 || n == 70;
            assert (OpenFytProtocol.decodeDiag(Arrays.copyOf(full, n)) != null) == complete : n;
        }
        assert AudioData.why(null).size() == 1;
        assert AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 0, 0))).get(0).contains("nothing muted");
        java.util.List<String> why = AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 3, 0x49)));
        assert why.size() == 4 && why.get(0).contains("user mute") && why.get(1).contains("Waiting for Android") : why;

        // Optional DSP gate state shares mute_more bits 4..5; no F2 length change.
        for (int[] pair : new int[][]{{0x13, 1}, {0x23, 2}, {0x33, 3}, {0x01, 0}}) {
            byte[] dspPayload = diag(70, 0, 0);
            dspPayload[69] = (byte) pair[0];
            OpenFytProtocol.DiagSnapshot dsp = OpenFytProtocol.decodeDiag(dspPayload);
            assert dsp != null && dsp.dspState == pair[1] && (dsp.muteMore & 1) != 0;
            assert AudioData.why(dsp).toString().contains("DSP");
        }
        byte[] probe = diag(70, 0, 0);
        OpenFytProtocol.DiagSnapshot probeBase = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(1, probeBase) && AudioData.audioTestMatched(3, probeBase)
                && !AudioData.audioTestMatched(0, probeBase) && !AudioData.audioTestMatched(2, probeBase)
                && !AudioData.audioTestMatched(4, probeBase) && !AudioData.audioTestMatched(5, probeBase)
                && AudioData.audioTestMatched(6, probeBase);
        probe[58] = 1;
        probe[14] &= ~0x20;                                       // PB6 low for the user-mute assertion.
        OpenFytProtocol.DiagSnapshot muted = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(0, muted) && !AudioData.audioTestMatched(1, muted);
        probe[58] = 0;
        probe[14] |= 0x20;
        OpenFytProtocol.DiagSnapshot userOff = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(1, userOff) && !AudioData.audioTestMatched(0, userOff);
        probe[58] = 1;
        probe[14] &= ~0x20;
        probe[13] |= 8;
        OpenFytProtocol.DiagSnapshot second = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(2, second) && !AudioData.audioTestMatched(3, second);
        probe[14] &= ~0x40;
        probe[58] &= ~1;
        OpenFytProtocol.DiagSnapshot ampOff = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(4, ampOff) && !AudioData.audioTestMatched(5, ampOff);
        probe[14] |= 0x40;
        probe[58] |= 0x20;
        OpenFytProtocol.DiagSnapshot ampOn = OpenFytProtocol.decodeDiag(probe);
        assert AudioData.audioTestMatched(5, ampOn) && !AudioData.audioTestMatched(4, ampOn);
        assert !AudioData.audioTestMatched(0, OpenFytProtocol.decodeDiag(diag(58, 0, 0)));

        int[] v = new int[AudioData.SIZE];
        for (int s = 0; s < AudioData.SLOTS; s++) { v[2 * s] = s; v[2 * s + 1] = 1 + s % 4; }
        assert AudioData.check(v) == null;
        byte[] sent = OpenFytProtocol.parseFrames(AudioData.cmdSetOptions(v)).payloads.get(0);
        assert sent.length == 26 && sent[1] == 12;
        sent[1] = 11;
        assert Arrays.equals(AudioData.options(sent), v);
        v[AudioData.SPARE] = 1;
        assert AudioData.check(v) != null;

        int[] base = new int[24], edit = new int[24], live = new int[24];
        edit[16] = 32; live[16] = 2; live[6] = 255;
        int[] merged = AudioData.mergeFlags(base, edit, live, 16);
        assert merged[16] == 34 && merged[6] == 255;
        edit[22] = 1; live[22] = 4;
        assert AudioData.mergeOptions(base, edit, live)[22] == 5;
        edit[0] = 3; edit[1] = 2; live[0] = 7; live[1] = 4;
        assert AudioData.mergeOptions(base, edit, live) == null;
        live[0] = live[1] = 0; live[2] = 3; live[3] = 1;
        assert AudioData.mergeOptions(base, edit, live) == null;
        assert Arrays.equals(AudioData.merge(new int[]{1, 2, 3}, new int[]{1, 9, 3}, new int[]{5, 2, 7}), new int[]{5, 9, 7});
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65;
        for (String name : new String[]{"No amplifier", "Factory amplifier", "External amplifier"}) {
            int[] p = AudioData.profilePolicy(name, policy);
            assert p[4] == 65 && OpenFytProtocol.validatePolicyValues(p) == null && AudioData.check(AudioData.profileOptions(name)) == null;
            int[][] back = AudioData.restore(AudioData.backup(p, AudioData.profileOptions(name)));
            assert Arrays.equals(back[0], p) && Arrays.equals(back[1], AudioData.profileOptions(name));
        }
        for (String bad : new String[]{null, "", "{}", AudioData.backup(new int[24], new int[23]), AudioData.backup(policy, v),
                AudioData.backup(policy, new int[24]).replace("65", "x")}) assert AudioData.restore(bad) == null;

        byte[] trace = {(byte) 0xF4, 9, 1, 0, 0, 16, 0, 0, 2, 2, 0, 0, 1, 0, 15, 1, 0, 0, 1, 10, 9, 0x10};
        java.util.List<AudioData.Entry> list = AudioData.trace(trace);
        assert list.size() == 2 && list.get(1).ms == 266 && AudioData.text(list.get(0)).equals("PB13 amplifier: high");
        assert AudioData.timeline(list).contains("amp-warming") && AudioData.trace(Arrays.copyOf(trace, 21)) == null;
        assert AudioData.timeline(Arrays.asList(new AudioData.Entry(0xFFFFFFFEL, 1, 0),
                new AudioData.Entry(2, 1, 1))).contains("+4 ");
        byte[] reversing = new byte[70];
        reversing[0] = (byte) 0xF2; reversing[1] = 1; reversing[13] = 3; reversing[14] = 32;
        assert AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
        assert !AudioData.canDuck(null) && !AudioData.canDuck(OpenFytProtocol.decodeDiag(Arrays.copyOf(reversing, 58)));
        for (int field : new int[]{61, 58, 57, 14, 13}) {
            byte old = reversing[field];
            reversing[field] = field == 14 ? (byte) 0 : (byte) 1;
            assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
            reversing[field] = old;
        }
        reversing[13] = 11;
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
        assert AudioData.stats(new byte[35]) == null;
        byte[] stats = new byte[35];
        stats[0] = (byte) 0xF4; stats[1] = 10; stats[2] = 1; stats[4] = 3; stats[25] = 100; stats[26] = -1;
        assert AudioData.stats(stats).contains("3 starts") && AudioData.stats(stats).contains("ADC 100") && AudioData.stats(stats).contains("none at");
        policy[6] = 40;
        assert AudioData.warnings(policy, new int[24]).size() == 1;
    }

    /** Commands wait for the controller's answer, are never repeated, and end in a known state. */
    private static void audioControl() {
        java.util.List<byte[]> sent = new java.util.ArrayList<>();
        java.util.List<Runnable> timers = new java.util.ArrayList<>();
        String[] shown = new String[1];
        boolean[] up = {true};
        int[] cleared = {0};
        Runnable[] failure = new Runnable[1];
        java.util.function.BooleanSupplier[] valid = new java.util.function.BooleanSupplier[1];
        AudioControl a = new AudioControl(new AudioControl.Port() {
            public boolean send(byte[] f) { if (up[0]) sent.add(OpenFytProtocol.parseFrames(f).payloads.get(0)); return up[0]; }
            public boolean sendCommand(byte[] f, java.util.function.BooleanSupplier current, Runnable failed) {
                valid[0] = current;
                failure[0] = failed;
                return send(f);
            }
            public void later(Runnable r, int ms) { timers.add(r); }
            public void status(String m, boolean busy) { if (m != null) shown[0] = m; }
            public void beep(Boolean on) {}
            public void invalidate() { cleared[0]++; }
        });
        a.mute(true);
        assert sent.isEmpty();                                    // Nothing is known about the controller yet.
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(true);
        a.mute(true);
        assert sent.size() == 1 && a.busy() && sent.get(0)[2] == 1;
        a.frame(new byte[]{(byte) 0xF1, 5, 0});
        assert a.busy();                                          // Someone else's answer.
        a.frame(new byte[]{(byte) 0xF1, 5, 1});
        assert !a.busy() && shown[0].contains("acknowledged");
        timers.clear();
        a.beep(true);
        timers.get(0).run();
        assert !a.busy() && shown[0].contains("timeout");
        a.mute(false);
        a.frame(new byte[]{(byte) 0xF1, -1, 5, 0});
        assert !a.busy() && shown[0].contains("rejected");
        up[0] = false;
        a.line(true, true);
        assert !a.busy() && shown[0].contains("unavailable");
        up[0] = true;
        int before = cleared[0];
        a.reset();
        assert cleared[0] == before + 1 && !a.extended();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(58, 0, 0)));
        sent.clear();
        a.mute(true);
        assert sent.isEmpty();                                    // Older firmware only knows the toggle.
        a.toggle();
        assert sent.get(0)[2] == 5;
        a.frame(new byte[]{1, 0, 0, 2});
        assert !a.busy() && shown[0].contains("User mute on");

        // A superseded expiry must leave the new snapshot usable.
        timers.clear();
        sent.clear();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 1, 0)));
        timers.get(0).run();
        assert a.extended();
        timers.get(1).run();
        a.mute(false);
        assert !a.extended() && sent.isEmpty();

        byte[] health = new byte[19];
        health[0] = (byte) 0xF0;
        health[1] = 1;
        health[14] = 10;
        assert !a.health(OpenFytProtocol.decodeHealth(health));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 1, 0)));
        a.mute(false);
        assert a.busy();
        a.frame(new byte[]{1, 0, 0, 2}); // External mute cannot acknowledge our absolute command.
        assert a.busy();
        health[6]++;
        assert a.health(OpenFytProtocol.decodeHealth(health));
        assert !a.busy() && !a.extended();
        for (Runnable timer : timers) timer.run();
        assert sent.size() == 1;
        health[14] = 1;
        assert a.health(OpenFytProtocol.decodeHealth(health)); // Same boot counter, uptime went backwards.
        health[2] = 2; // Reset cause changed with the same boot counter and higher uptime.
        assert a.health(OpenFytProtocol.decodeHealth(health));

        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(true);
        assert valid[0].getAsBoolean();
        Runnable shortWrite = failure[0];
        shortWrite.run();
        assert !a.busy() && !a.extended() && !valid[0].getAsBoolean() && shown[0].contains("incomplete");
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(false);
        shortWrite.run();
        assert a.busy() && valid[0].getAsBoolean();
        timers.get(timers.size() - 1).run();
        assert !valid[0].getAsBoolean() && !a.busy();
    }

    /** AIP-022: repeated taps, stale replies, epoch invalidation, short writes, no replay. */
    private static void linkStateAndTransactions() {
        AudioData.WriteEpoch epoch = new AudioData.WriteEpoch();
        int first = epoch.current();
        assert epoch.valid(first);
        assert epoch.invalidate() == first + 1 && !epoch.valid(first) && epoch.valid(first + 1);

        PollLoop.SnapshotSchedule schedule = new PollLoop.SnapshotSchedule(2000, 500, 15000);
        assert schedule.due(100, false) && schedule.interval(true) == 500;
        schedule.mark(100);
        assert !schedule.due(2099, false) && schedule.due(2100, false);
        assert !schedule.due(599, true) && schedule.due(600, true);
        assert schedule.fresh(100) && schedule.fresh(15099) && !schedule.fresh(15100);
        schedule.invalidate();
        assert !schedule.fresh(100) && schedule.due(100, false);

        java.util.List<byte[]> sent = new java.util.ArrayList<>();
        java.util.List<Runnable> timers = new java.util.ArrayList<>();
        String[] shown = new String[1];
        boolean[] up = {true};
        int[] invalidations = {0};
        java.util.function.BooleanSupplier[] valid = new java.util.function.BooleanSupplier[1];
        Runnable[] failure = new Runnable[1];
        AudioControl a = new AudioControl(new AudioControl.Port() {
            public boolean send(byte[] f) { if (up[0]) sent.add(OpenFytProtocol.parseFrames(f).payloads.get(0)); return up[0]; }
            public boolean sendCommand(byte[] f, java.util.function.BooleanSupplier current, Runnable failed) {
                valid[0] = current;
                failure[0] = failed;
                return send(f);
            }
            public void later(Runnable r, int ms) { timers.add(r); }
            public void status(String m, boolean busy) { if (m != null) shown[0] = m; }
            public void beep(Boolean on) {}
            public void invalidate() {}
            public void invalidateWrites() { invalidations[0]++; }
        });
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(true);
        a.mute(true);
        a.mute(false);                                          // Repeated taps coalesce into one write.
        assert sent.size() == 1 && a.busy() && sent.get(0)[2] == 1;
        a.frame(new byte[]{(byte) 0xF1, 5, 0});                 // Opposite / stale reply cannot ack.
        assert a.busy();
        a.frame(new byte[]{1, (byte) 0xAA, 0x56});              // Host-up clears user_muted.
        assert !a.busy() && shown[0].contains("host start cleared");
        timers.get(timers.size() - 1).run();
        assert sent.size() == 2 && sent.get(1)[0] == (byte) 0xF2;  // One diag refresh, no F1 05 replay.
        assert invalidations[0] == 0;

        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(true);
        timers.get(timers.size() - 1).run();                    // ACK timeout invalidates epoch.
        assert !a.busy() && invalidations[0] == 1;
        int sentBeforeShort = sent.size();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(false);
        failure[0].run();                                       // Short write invalidates, never replays.
        assert !a.busy() && invalidations[0] == 2;
        assert sent.size() == sentBeforeShort + 1 && !valid[0].getAsBoolean();

        // Health restart detection with epoch invalidation.
        assert !AudioControl.isRestart(-1, 0, new OpenFytProtocol.HealthReport(0, 0, 0, 1, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        assert !AudioControl.isRestart(2, 9, new OpenFytProtocol.HealthReport(0, 0, 0, 2, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        assert AudioControl.isRestart(2, 9, new OpenFytProtocol.HealthReport(0, 0, 0, 3, 0, 0, 1, 0, 0, false, 0, 0, 0, 0));
        assert AudioControl.isRestart(2, 10, new OpenFytProtocol.HealthReport(0, 0, 0, 2, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        int beforeRestart = invalidations[0];
        assert !a.health(new OpenFytProtocol.HealthReport(0, 0, 0, 4, 0, 0, 10, 0, 0, false, 0, 0, 0, 0));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(false);
        assert a.busy();
        assert a.health(new OpenFytProtocol.HealthReport(0, 0, 0, 5, 0, 0, 1, 0, 0, false, 0, 0, 0, 0));
        assert !a.busy() && !a.extended() && invalidations[0] == beforeRestart + 1;
        assert sent.size() == sentBeforeShort + 2;  // Restart did not replay the pending command.
    }

    /** AIP-023: field/flag profile merge, backup format, RAM vs flash reporting, F1 05 guard. */
    private static void profileMergeAndVerification() {
        int[] base = new int[24], edit = new int[24], live = new int[24];
        edit[16] = 0x10;
        live[16] = 0x20;
        live[6] = 25;
        int[] merged = AudioData.mergePolicy(base, edit, live);
        assert merged[16] == 0x30 && merged[6] == 25;
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65;
        int[] profiled = AudioData.profilePolicy("External amplifier", policy);
        assert profiled[4] == 65 && profiled[6] == 5 && profiled[17] == 10
                && OpenFytProtocol.validatePolicyValues(profiled) == null;
        int[][] back = AudioData.restore(AudioData.backup(profiled, AudioData.profileOptions("External amplifier")));
        assert Arrays.equals(back[0], profiled) && back[1][AudioData.AMP_REST] == 20;
        assert AudioData.mergeOptions(base, edit, live) != null;
        edit[0] = 3; edit[1] = 2; live[0] = 7; live[1] = 4;
        assert AudioData.mergeOptions(base, edit, live) == null;   // Conflicting gain slot guarded.

        String both = AudioData.verification(true, true, 0);
        assert both.contains("verified in MCU RAM") && both.contains("flash save asynchronous");
        assert AudioData.verification(true, true, 1).contains("flash save pending");
        assert AudioData.verification(true, true, 2).contains("flash save failed");
        assert AudioData.verification(false, true, 0).contains("Policy RAM read-back mismatch");
        assert AudioData.verification(true, false, 0).contains("Audio options RAM read-back mismatch");
        assert AudioData.verification("Audio options verified in MCU RAM", 0)
                .contains("Audio options verified in MCU RAM; flash save");

        byte[] muteOn = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUserMute(true)).payloads.get(0);
        byte[] muteOff = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUserMute(false)).payloads.get(0);
        byte[] hostUp = {1, (byte) 0xAA, 0x56};
        byte[] hostKeep = {1, (byte) 0xAA, 0x60};
        byte[] ampOff = {1, 0, 0x56};
        assert AudioData.isUserMuteCommand(muteOn) && AudioData.isUserMuteCommand(muteOff);
        assert !AudioData.isUserMuteCommand(OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAmp(false)).payloads.get(0));
        assert AudioData.isHostUp(hostUp) && !AudioData.isHostUp(hostKeep);
        assert AudioData.isHostAmpOff(ampOff) && !AudioData.isHostUp(ampOff);
        assert AudioData.hostUpClearsUserMute(muteOn, hostUp);
        assert !AudioData.hostUpClearsUserMute(muteOn, hostKeep);
        assert !AudioData.hostUpClearsUserMute(muteOn, ampOff);
    }

    /** AIP-024: effective reverse combines physical dig_in and F5 00 status_bits bit5. */
    private static void effectiveReverse() {
        byte[] f2 = diag(70, 0, 0);
        f2[13] = 1;                                              // ACC on, physical reverse off.
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(f2);
        assert d != null && d.acc() && !d.reverse();
        byte[] f5 = new byte[56];
        f5[0] = (byte) 0xF5; f5[1] = 0; f5[19] = (byte) (8 | 32); // vehValid + vehReverse (bit5).
        OpenFytProtocol.CanStatus can = OpenFytProtocol.decodeCanStatus(f5);
        assert can != null && can.vehValid() && can.vehReverse();
        assert AudioData.effectiveReverse(d, can) && AudioData.canDuck(d, can);
        assert !AudioData.effectiveReverse(d, null) && !AudioData.canDuck(d, null);

        f5[19] = 8;
        assert !AudioData.effectiveReverse(d, OpenFytProtocol.decodeCanStatus(f5));
        f2[13] |= 2;                                             // Physical dig_in reverse.
        assert AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
        f2[57] = 8;                                              // MCU reverse-mute engaged.
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
        f2[57] = 0;
        f2[58] = 1;                                              // user_muted.
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
    }

    /** Timing presets write only the eight active fields, clamped to MCU bounds, and never the retired gain_mute byte. */
    private static void timingPresets() {
        assert Arrays.equals(AudioData.TIMING_PROFILES, new String[]{"Stock", "Gentle", "Fast"});
        assert AudioData.TIMING_LIMITS.length == 8
                && AudioData.TIMING_POLICY_INDEX.length == 8 && AudioData.TIMING_OPTIONS_INDEX.length == 8;
        assert Arrays.equals(AudioData.timingValues("Stock"), new int[8]);
        assert AudioData.timingValues("Unknown") == null && AudioData.timingPatch(null) == null;

        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65; policy[6] = 30; policy[16] = 0x7F; policy[18] = 11;
        int[] options = new int[AudioData.SIZE];
        options[0] = 3; options[1] = 2; options[14] = 3; options[15] = 4; options[16] = 5; options[21] = 7;
        for (String name : AudioData.TIMING_PROFILES) {
            int[] values = AudioData.timingValues(name);
            for (int i = 0; i < values.length; i++) {
                assert values[i] >= 0 && values[i] <= AudioData.TIMING_LIMITS[i] : name + " field " + i;
            }
            int[][] patch = AudioData.timingPatch(name);
            for (int i = 0; i < patch[0].length; i++)
                assert patch[0][i] == -1 || i == 6 || i == 7 || i == 17 || i == 18;
            for (int i = 0; i < patch[1].length; i++)
                assert patch[1][i] == -1 || i == 17 || i == 18 || i == 19 || i == 20;
            assert patch[1][16] == -1;
            int[][] applied = AudioData.timingProfile(name, policy, options);
            assert applied != null;
            assert OpenFytProtocol.validatePolicyValues(applied[0]) == null && AudioData.check(applied[1]) == null;
            assert applied[0][4] == 65 && applied[0][16] == 0x7F;
            assert applied[1][0] == 3 && applied[1][1] == 2 && applied[1][16] == 5 && applied[1][21] == 7;
            for (int i = 0; i < values.length; i++) {
                int p = AudioData.TIMING_POLICY_INDEX[i], o = AudioData.TIMING_OPTIONS_INDEX[i];
                if (p >= 0) assert applied[0][p] == values[i];
                if (o >= 0) assert applied[1][o] == values[i];
            }
            // Coalesced field merge on a live baseline never writes untouched bytes.
            int[] livePolicy = policy.clone(), liveOptions = options.clone();
            livePolicy[0] = 70; livePolicy[1] = 80; liveOptions[17] = 40;
            int[] mergedPolicy = AudioData.mergePatch(livePolicy, patch[0]);
            int[] mergedOptions = AudioData.mergePatch(liveOptions, patch[1]);
            assert OpenFytProtocol.validatePolicyValues(mergedPolicy) == null && AudioData.check(mergedOptions) == null;
            assert mergedPolicy[0] == 70 && mergedPolicy[1] == 80;
            assert mergedOptions[0] == 3 && mergedOptions[16] == 5 && mergedOptions[21] == 7;
        }
        // Stock restores all eight active fields to zero while keeping everything else, including retired gain_mute.
        int[][] stock = AudioData.timingProfile("Stock", policy, options);
        assert stock[0][6] == 0 && stock[0][7] == 0 && stock[0][17] == 0 && stock[0][18] == 0
                && stock[1][16] == 5 && stock[1][17] == 0 && stock[1][18] == 0
                && stock[1][19] == 0 && stock[1][20] == 0;
    }

    /** Seven-step wizard validation and sparse field patches. */
    private static void ampTimingWizard() {
        assert AudioData.AMP_TIMING_NAMES.length == 7 && AudioData.AMP_TIMING_FIELDS.length == 7
                && AudioData.AMP_TIMING_POLICY.length == 7 && AudioData.AMP_TIMING_OPTIONS.length == 7;
        assert Arrays.equals(AudioData.AMP_TIMING_MAX, new int[]{150, 150, 100, 255, 100, 50, 50});
        int[] zero = new int[7], max = AudioData.AMP_TIMING_MAX.clone();
        assert AudioData.validateAmpTiming(zero) == null && AudioData.validateAmpTiming(max) == null;
        assert AudioData.validateAmpTiming(null) != null && AudioData.validateAmpTiming(new int[6]) != null;
        for (int i = 0; i < max.length; i++) {
            int[] low = max.clone(); low[i] = -1;
            int[] high = max.clone(); high[i]++;
            assert AudioData.validateAmpTiming(low).contains(AudioData.AMP_TIMING_FIELDS[i]);
            assert AudioData.validateAmpTiming(high).contains(AudioData.AMP_TIMING_FIELDS[i]);
            assert AudioData.ampTimingPatch(low) == null && AudioData.ampTimingPatch(high) == null;
        }
        int[] values = {65, 20, 20, 5, 4, 10, 5};
        int[][] patch = AudioData.ampTimingPatch(values);
        assert patch != null;
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        int[] options = new int[AudioData.SIZE];
        options[21] = 9;
        int[] mergedPolicy = AudioData.mergePatch(policy, patch[0]);
        int[] mergedOptions = AudioData.mergePatch(options, patch[1]);
        assert OpenFytProtocol.validatePolicyValues(mergedPolicy) == null && AudioData.check(mergedOptions) == null;
        assert mergedPolicy[6] == 5 && mergedPolicy[7] == 4 && mergedPolicy[17] == 10 && mergedPolicy[18] == 5;
        assert mergedOptions[18] == 20 && mergedOptions[19] == 65 && mergedOptions[20] == 20 && mergedOptions[21] == 9;
        for (int i = 0; i < patch[0].length; i++) assert patch[0][i] == -1 || i == 6 || i == 7 || i == 17 || i == 18;
        for (int i = 0; i < patch[1].length; i++) assert patch[1][i] == -1 || i == 18 || i == 19 || i == 20;
    }

    /** T_BEEP_AGAIN spacing, beep-off guard, AUDIO_BEEP_LONG/WARN flags and epoch cancellation. */
    private static void buzzerPatterns() {
        assert AudioData.BEEP_AGAIN_MS == 100 && AudioData.BEEP_PATTERN_GAP_MS >= AudioData.BEEP_AGAIN_MS;
        assert AudioData.buzzerPulses("Confirm", 0) == 1;
        assert AudioData.buzzerPulses("Double", 0) == 1 && AudioData.buzzerPulses("Double", AudioData.LONG_BEEP) == 2;
        assert AudioData.buzzerPulses("Warning", 0) == 1 && AudioData.buzzerPulses("Warning", AudioData.WARN_BEEP) == 3;
        assert AudioData.buzzerPulses("Unknown", 7) == 0;

        byte[] f2 = diag(70, 0x10, 0);                             // f bit 4 = !beep_off -> buzzer on.
        OpenFytProtocol.DiagSnapshot on = OpenFytProtocol.decodeDiag(f2);
        OpenFytProtocol.DiagSnapshot off = OpenFytProtocol.decodeDiag(diag(70, 0, 0));
        assert on != null && on.beepEnabled() && !AudioData.beepOff(on);
        assert off != null && !off.beepEnabled() && AudioData.beepOff(off);
        assert AudioData.beepOff(null) && AudioData.beepOff(OpenFytProtocol.decodeDiag(diag(58, 0x10, 0)));
        for (byte[][] frames : new byte[][][]{AudioData.buzzerPatternFrames("Confirm", false, 0),
                AudioData.buzzerPatternFrames("Double", false, AudioData.LONG_BEEP),
                AudioData.buzzerPatternFrames("Warning", false, AudioData.WARN_BEEP)}) {
            for (byte[] f : frames)
                assert Arrays.equals(OpenFytProtocol.parseFrames(f).payloads.get(0), new byte[]{1, 0, 0x52});
        }
        assert AudioData.buzzerPatternFrames("Warning", true, AudioData.WARN_BEEP).length == 0;
        assert AudioData.buzzerPatternFrames("Double", false, 0).length == 1;

        final java.util.List<String> sent = new java.util.ArrayList<>();
        final java.util.List<Integer> delays = new java.util.ArrayList<>();
        final java.util.List<Integer> epochs = new java.util.ArrayList<>();
        final java.util.List<Runnable> timers = new java.util.ArrayList<>();
        final String[] status = new String[1];
        final int[] epoch = {4};
        AudioData.BuzzerSchedule.Port port = new AudioData.BuzzerSchedule.Port() {
            public int epoch() { return epoch[0]; }
            public boolean send(byte[] framed, int expected) {
                if (expected != epoch[0]) return false;
                byte[] p = OpenFytProtocol.parseFrames(framed).payloads.get(0);
                sent.add(String.format("%02X %02X", p[1], p[2]));
                return true;
            }
            public void later(Runnable task, int ms) { timers.add(task); delays.add(ms); }
            public void status(String message) { status[0] = message; }
        };
        AudioData.BuzzerSchedule schedule = new AudioData.BuzzerSchedule(port);
        assert !schedule.start("Warning", off, AudioData.WARN_BEEP) && sent.isEmpty();
        assert status[0].contains("off");
        assert !schedule.start("Warning", null, AudioData.WARN_BEEP) && sent.isEmpty();
        assert schedule.start("Warning", on, AudioData.WARN_BEEP | AudioData.KEEP_BEEP);
        int count = timers.size();
        assert count == 3;
        for (int i = 0; i < count; i++) {
            assert i == 0 || delays.get(i) - delays.get(i - 1) >= AudioData.BEEP_AGAIN_MS;
            timers.get(i).run();
            epochs.add(epoch[0]);
        }
        assert sent.equals(java.util.Arrays.asList("00 52", "00 52", "00 52")) : sent;
        assert status[0].contains("3 tones");

        timers.clear(); sent.clear();
        assert schedule.start("Double", on, AudioData.LONG_BEEP);
        timers.get(0).run();
        epoch[0]++;                                                // Disconnect or MCU restart invalidates queued pulses.
        timers.get(1).run();
        assert sent.size() == 1 && status[0].contains("link state changed");

        timers.clear(); sent.clear();
        assert schedule.start("Warning", on, AudioData.WARN_BEEP);
        schedule.cancel();                                         // Explicit cancellation before any pulse.
        for (Runnable t : timers) t.run();
        assert sent.isEmpty();
    }

    /** Mutually exclusive reverse policies and companion focus preference. */
    private static void reverseProfiles() {
        assert Arrays.equals(AudioData.REVERSE_PROFILES,
                new String[]{"Mute in reverse", "Focus ducking", "Unchanged playback"});
        AudioData.ReverseProfile mute = AudioData.reverseProfile("Mute in reverse");
        AudioData.ReverseProfile duck = AudioData.reverseProfile("Focus ducking");
        AudioData.ReverseProfile none = AudioData.reverseProfile("Unchanged playback");
        assert mute != null && mute.revMute && !mute.duck;
        assert duck != null && !duck.revMute && duck.duck;
        assert none != null && !none.revMute && !none.duck;
        assert AudioData.reverseProfile("Bad") == null;

        int[] base = OpenFytProtocol.Policy.defaults().raw;
        base[16] = 0x7F;                                           // All policy flags set by other clients.
        assert AudioData.reversePolicyFlags(base[16], true) == 0x7F;
        assert AudioData.reversePolicyFlags(base[16], false) == 0x5F;
        int[] sparse = AudioData.patch(OpenFytProtocol.POLICY_SIZE);
        assert Arrays.stream(sparse).allMatch(v -> v == -1);
        for (AudioData.ReverseProfile p : new AudioData.ReverseProfile[]{mute, duck, none}) {
            int set = p.revMute ? OpenFytProtocol.POLICY_REV_MUTE : 0;
            int mask = set | OpenFytProtocol.POLICY_REV_MUTE;
            int[] live = base.clone();
            live[16] = (live[16] & ~mask) | set;
            assert ((live[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0) == p.revMute;
            assert (live[16] & (0x7F & ~OpenFytProtocol.POLICY_REV_MUTE)) == (0x7F & ~OpenFytProtocol.POLICY_REV_MUTE);
            assert OpenFytProtocol.validatePolicyValues(live) == null;
            assert AudioData.mergePatch(live, sparse) != null;     // No options bytes touched.
        }
    }

    /** AIP-025 / AIP-024: GPIO-only audio boundary and single manual F1 06 owner. */
    private static void gpioOnlyBoundary() throws Exception {
        File src = new File("src/org/openfyt/companion");
        if (!src.isDirectory()) src = new File("android/src/org/openfyt/companion");
        assert src.isDirectory() : "Companion sources not found from " + src.getAbsolutePath();
        File[] files = src.listFiles((dir, name) -> name.endsWith(".java"));
        assert files != null && files.length > 10;
        String[] banned = {".setStreamVolume(", ".adjustStreamVolume(", ".setStreamMute(", ".setStreamSolo("};
        int vehicleStateCalls = 0;
        for (File f : files) {
            String text = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            for (String call : banned) assert !text.contains(call) : "Android stream-volume write in " + f.getName();
            int at = 0;
            while ((at = text.indexOf("cmdVehicleState(", at)) >= 0) { vehicleStateCalls++; at += 16; }
            if (f.getName().equals("ReverseDucking.java")) {
                assert text.contains("AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK");
                assert text.contains("Never call setStreamVolume");
            }
        }
        assert AudioData.MANUAL_F1_06_ONLY;
        assert vehicleStateCalls == 2 : "Expected definition plus one manual F1 06 call site, got " + vehicleStateCalls;
    }

    /** Puts the additive checksum back after a test has changed an image. */
    private static byte[] resum(byte[] img) {
        int sum = 0;
        for (int i = 0; i < img.length - 1; i++) sum = (sum + (img[i] & 0xFF)) & 0xFF;
        img[img.length - 1] = (byte) ((0xFF - sum) & 0xFF);
        return img;
    }

    private static boolean refused(byte[] img, String why) {
        UpdateValidator.Result r = UpdateValidator.validateBytes(img);
        return !r.valid && r.error.contains(why);
    }

    private static void rejectsAndWarnings(byte[] good) {
        assert refused(Arrays.copyOf(good, 0x340), "too small");
        assert refused(resum(Arrays.copyOf(good, 0xE002)), "56 KiB");
        byte[] bad = good.clone();
        bad[0x200] ^= 1;
        assert refused(resum(bad), "Family");
        for (long sp : new long[]{0x20000000L, 0x20002004L}) {
            bad = good.clone();
            putU32Le(bad, 0, sp);
            assert refused(resum(bad), "vectors");
        }
        for (long pc : new long[]{0x08002100L, 0x08001001L, 0x08010001L}) {
            bad = good.clone();
            putU32Le(bad, 4, pc);
            assert refused(resum(bad), "vectors");
        }
        UpdateValidator.Result r = UpdateValidator.validateBytes(
                makeStockImage("2025.06.04 NOR_53_L7870_N32P48F64_3G_V:1.0_FYT"));
        assert r.valid && r.warnings.size() == 2;

        byte[] own = openFytImage(0x2000);
        assert UpdateValidator.validateBytes(own).valid && UpdateValidator.validateBytes(own).isOpenFyt;
        bad = own.clone();
        bad[0x1000] ^= 1;
        assert refused(resum(bad), "CRC-32");
        bad = own.clone();
        putU32Le(bad, UpdateValidator.CHECK_AT + 4, 0x1000);
        assert refused(resum(bad), "CRC-32");
        assert UpdateValidator.validateBytes(openFytImage(0xC000)).valid;
        assert refused(openFytImage(0xC001), "48 KiB");
    }

    private static byte[] openFytImage(int appLen) {
        byte[] stock = makeStockImage("OpenFYT _L7870_ test");
        byte[] img = new byte[appLen + 1];
        System.arraycopy(stock, 0, img, 0, stock.length - 1);
        System.arraycopy(UpdateValidator.MAGIC, 0, img, UpdateValidator.CHECK_AT, 4);
        putU32Le(img, UpdateValidator.CHECK_AT + 4, appLen);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(img, 0, UpdateValidator.CHECK_END - 4);
        crc.update(img, UpdateValidator.CHECK_END, appLen - UpdateValidator.CHECK_END);
        putU32Le(img, UpdateValidator.CHECK_END - 4, crc.getValue());
        return resum(img);
    }

    private static void framing() {
        byte[] one = OpenFytProtocol.cmdFan(true), two = OpenFytProtocol.cmdAmp(true);
        byte[] stream = new byte[3 + one.length + two.length];
        stream[0] = 1; stream[1] = (byte) 0x88; stream[2] = 7;
        System.arraycopy(one, 0, stream, 3, one.length);
        System.arraycopy(two, 0, stream, 3 + one.length, two.length);
        OpenFytProtocol.ParseResult r = OpenFytProtocol.parseFrames(stream);
        assert r.payloads.size() == 2 && r.leftover.length == 0;
        for (int cut = 1; cut < one.length; cut++) {
            // Junk before an unfinished frame is dropped, the frame itself is kept.
            byte[] part = new byte[2 + cut];
            System.arraycopy(one, 0, part, 2, cut);
            r = OpenFytProtocol.parseFrames(part);
            assert r.payloads.isEmpty() && r.leftover.length == cut : cut;
        }
        byte[] damaged = one.clone();
        damaged[damaged.length - 1] ^= 1;
        r = OpenFytProtocol.parseFrames(damaged);
        assert r.payloads.isEmpty() && r.leftover.length == 0;
        for (int len : new int[]{0, 301}) {
            r = OpenFytProtocol.parseFrames(new byte[]{(byte) 0x88, 0x55, (byte) (len >> 8), (byte) len, 0, 0});
            assert r.payloads.isEmpty() && r.leftover.length == 0;
        }
    }

    private static void limits() {
        int[] base = OpenFytProtocol.Policy.defaults().raw;
        int[][] highest = {{0, 105}, {1, 115}, {8, 100}, {15, 100}, {17, 50}, {18, 50}, {19, 100}, {20, 50}};
        for (int[] at : highest) {
            int[] p = base.clone();
            p[at[0]] = at[1];
            if (at[0] == 0) p[1] = at[1] + 1;
            assert OpenFytProtocol.validatePolicyValues(p) == null : at[0];
            if (at[0] == 0) {
                p[1] = at[1];
                assert OpenFytProtocol.validatePolicyValues(p) != null : "equal low_off/low_on must fail";
            }
            p[at[0]] = at[1] + 1;
            if (at[0] == 0) p[1] = at[1] + 2;
            assert OpenFytProtocol.validatePolicyValues(p) != null : at[0];
        }
        byte[] reply = new byte[26];
        reply[0] = (byte) 0xF1; reply[2] = 80;
        assert OpenFytProtocol.Policy.decode(reply).raw[0] == 80;
        assert OpenFytProtocol.Policy.decode(Arrays.copyOf(reply, 25)) == null;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdRgb(1, 2, 3, 4)).payloads.get(0)[5] == 4;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdSocTemp(999)).payloads.get(0)[2] == (byte) 150;
        assert new OpenFytProtocol.HealthReport(0, 0, 0, 0, 0, 0, 0, 0, 0, true, 2, 1, 8, 0)
                .trialSummary().startsWith("retrying");
        byte[] diag = new byte[58];
        diag[0] = (byte) 0xF2; diag[1] = 1; diag[2] = (byte) OpenFytProtocol.FLASH_SUPPLY_MIN; diag[13] = 5;
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(diag);
        assert d.handbrake() && OpenFytProtocol.canFlash(d, 0) && !OpenFytProtocol.canFlash(d, 5000);
        diag[2]--;
        assert !OpenFytProtocol.canFlash(OpenFytProtocol.decodeDiag(diag), 0);

        // 68-byte F2 extended audio diagnostics
        byte[] ext = Arrays.copyOf(diag, 68);
        ext[58] = 0x31; ext[59] = 3; ext[60] = 0x0E; ext[61] = 0; ext[66] = 4; ext[67] = 1;
        OpenFytProtocol.DiagSnapshot ed = OpenFytProtocol.decodeDiag(ext);
        assert ed != null && ed.extendedAudio && ed.userMuted() && ed.beepEnabled() && ed.ampRequested();
        assert ed.ampState == 3 && ed.pa13Cause == 4 && ed.settingsState == 1;

        // 23-byte F4 05 status with wear-budget saves counter
        byte[] st23 = new byte[23];
        st23[0] = (byte) 0xF4; st23[1] = 5; st23[18] = 2; st23[19] = 1; st23[20] = 3; st23[21] = 0; st23[22] = 42;
        OpenFytProtocol.StatusReport sr = OpenFytProtocol.decodeStatus(st23);
        assert sr != null && sr.fanMode == 2 && sr.overtemp && sr.saveFailures == 3 && sr.hasSaves && sr.saves == 42;

        // 23-bit F4 02 capability mask
        byte[] feat = new byte[]{(byte) 0xF4, 2, 0, 0x7F, (byte) 0xFF, (byte) 0xFF, 'O', 'K'};
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(feat);
        assert fi != null && fi.mask == 0x007FFFFFL && OpenFytProtocol.FEATURE_NAMES.length == 24;
        assert OpenFytProtocol.CAN_PROFILES.length == 13;
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xA5, 0x5A, 2, 0x20, 1, 1, (byte) 0xDC}).contains("A55A");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFD, 5, 0x24, 1, 0, 0x20}).contains("FD");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x02, 0x24, 1, 0x25, 0x03}).contains("STX");
        assert OpenFytProtocol.decodeCanFrame("t12320102\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).contains("SLCAN");

        // Version/downgrade/variant comparison
        String cur = "2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT";
        assert UpdateValidator.compareVersions(cur, cur).size() == 1;
        java.util.List<String> cmp = UpdateValidator.compareVersions(cur, "2025.06.04 SHTU_53_L7870_N32P48F64_3G_V:1.0_FYT");
        assert cmp.size() == 3;

        // Steering key macros (F4 06 / F4 07)
        byte[] mset = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdMacroSet(0, 3, 2, 6, 5)).payloads.get(0);
        assert (mset[0] & 0xFF) == 0xF4 && mset[1] == 7 && mset[2] == 0 && mset[3] == 3 && mset[5] == 6 && mset[6] == 5;
        byte[] mraw = new byte[34];
        mraw[0] = (byte) 0xF4; mraw[1] = 6;
        mraw[2] = 3; mraw[3] = 2; mraw[4] = 6; mraw[5] = 5;
        java.util.List<OpenFytProtocol.MacroEntry> macros = OpenFytProtocol.decodeMacros(mraw);
        assert macros != null && macros.size() == 8 && macros.get(0).active() && !macros.get(1).active();
        assert macros.get(0).describe().contains("remap");
    }

    private static GitHubReleaseChecker.Release release(String... names) {
        java.util.List<GitHubReleaseChecker.Asset> assets = new java.util.ArrayList<>();
        for (String n : names) assets.add(new GitHubReleaseChecker.Asset(n, "https://github.com/" + n, 1));
        return new GitHubReleaseChecker.Release("mcu-v1", "", "", "", false, assets);
    }

    /** The offered file must have the branch and the camera tag of the unit, or nothing is offered. */
    private static void variants() {
        String[] units = {"NOR_53_L7870_N32P48F64_3G", "NOR_53_L7870_N32P48F64_3G_E60",
                "SHTU_53_L7870_N32P48F64_3G", "SHTU_53_L7870_N32P48F64_3G_E60"};
        String[] files = {"Stm32ud.bin", "Stm32ud_E60.bin", "Stm32ud_SHTU.bin", "Stm32ud_SHTU_E60.bin"};
        for (int unit = 0; unit < units.length; unit++) {
            String installed = "2026.07.21 17:25:34 " + units[unit] + "_V:1.0_FYT";
            for (int listed = 0; listed < 16; listed++) {
                java.util.List<String> names = new java.util.ArrayList<>();
                for (int f = files.length - 1; f >= 0; f--) if ((listed >> f & 1) != 0) names.add(files[f]);
                GitHubReleaseChecker.Asset got = release(names.toArray(new String[0])).findStm32Asset(installed);
                assert (listed >> unit & 1) != 0 ? got != null && got.name.equals(files[unit]) : got == null
                        : installed + " " + names + " " + (got == null ? null : got.name);
            }
            for (int other = 0; other < units.length; other++) {
                java.util.List<String> said = UpdateValidator.compareVersions(installed,
                        "2026.12.27 10:00:00 " + units[other] + "_V:0.5_OpenFYT");
                int wrong = (unit / 2 != other / 2 ? 1 : 0) + (unit % 2 != other % 2 ? 1 : 0);
                assert said.size() == wrong : units[unit] + " " + units[other] + " " + said;
            }
        }
        for (String unknown : new String[]{null, "", "OpenFYT test"})
            assert release(files).findStm32Asset(unknown) == null : unknown;
        assert release("Stm32ud_OTHER_E60_x.bin", "stm32ud (1).bin").findStm32Asset("NOR_53_L7870_3G") == null;

        // A UIS7862 unit is offered none of these files, and is warned about each.
        String ts10 = "2022.11.17 15:09:47 NOR_53_L6315_N32P48F64_E60_V:1.0_FYT";
        assert release(files).findStm32Asset(ts10) == null;
        assert UpdateValidator.compareVersions(ts10, "2026.12.27 10:00:00 NOR_53_L7870_N32P48F64_3G_E60_V:0.5_OpenFYT")
                .get(0).startsWith("Wrong head unit");

        // A release without a file for this unit is named, but an older one is not offered in its place.
        GitHubReleaseChecker.CheckResult none = GitHubReleaseChecker.evaluateReleases(
                Arrays.asList(release("Stm32ud_SHTU.bin"), release("Stm32ud.bin")), "0.2.0", "NOR_53_L7870_3G");
        assert none.latestFirmware != null && none.firmwareAsset == null;

        String was = "2026.12.27 09:00:00 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT";
        assert UpdateValidator.compareVersions(was, was.replace("09:", "10:")).isEmpty();
        assert UpdateValidator.compareVersions(was, was.replace("09:", "08:")).get(0).contains("older");
        assert UpdateValidator.compareVersions(was, was).get(0).contains("already installed");
        byte[] own = openFytImage(0x2000);
        long id = UpdateValidator.validateBytes(own).imageId;
        assert id == u32(own, UpdateValidator.CHECK_END - 4) && id >= 0;
        assert UpdateValidator.validateBytes(makeStockImage("2025.06.04 NOR_53_L7870_N32P48F64_3G_V:1.0_FYT")).imageId == -1;
    }

    private static long u32(byte[] b, int at) {
        return (b[at] & 0xFFL) | (b[at + 1] & 0xFFL) << 8 | (b[at + 2] & 0xFFL) << 16 | (b[at + 3] & 0xFFL) << 24;
    }

    private static void signatures() throws Exception {
        java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        java.security.KeyPair ours = gen.generateKeyPair(), other = gen.generateKeyPair();
        String key = java.util.Base64.getEncoder().encodeToString(ours.getPublic().getEncoded());
        java.io.File dir = java.nio.file.Files.createTempDirectory("openfyt").toFile();
        java.io.File bin = new java.io.File(dir, "Stm32ud.bin"), sig = new java.io.File(dir, "update.sig");
        byte[] image = openFytImage(0xC000);
        java.nio.file.Files.write(bin.toPath(), image);
        assert !UpdateValidator.signed(bin, sig, key) : "missing signature";
        java.nio.file.Files.write(sig.toPath(), sign(image, other));
        assert !UpdateValidator.signed(bin, sig, key) : "wrong key";
        java.nio.file.Files.write(sig.toPath(), sign(image, ours));
        assert UpdateValidator.signed(bin, sig, key);
        assert !UpdateValidator.signed(bin, sig, "") && !UpdateValidator.signed(bin, sig, "no key");
        image[0x1000] ^= 1;
        java.nio.file.Files.write(bin.toPath(), image);
        assert !UpdateValidator.signed(bin, sig, key) : "changed byte";
        bin.delete(); sig.delete(); dir.delete();

        GitHubReleaseChecker.Release r = release("Stm32ud.bin.sig", "Stm32ud.bin", "Stm32ud_E60.bin");
        assert r.findStm32Asset("NOR_53_L7870_3G").name.equals("Stm32ud.bin");
        assert r.findSignature(r.assets.get(1)).name.equals("Stm32ud.bin.sig");
        assert r.findSignature(r.assets.get(2)) == null;
    }

    private static byte[] sign(byte[] data, java.security.KeyPair with) throws Exception {
        java.security.Signature s = java.security.Signature.getInstance("SHA256withRSA");
        s.initSign(with.getPrivate());
        s.update(data);
        return s.sign();
    }

    /** Stops a loop while it reads and starts another, as Android does with a service. */
    private static void pollLoop() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> thrown = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ScheduledThreadPoolExecutor main = new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        PollLoop.Main looper = (task, ms) -> main.schedule(() -> {
            try { task.run(); } catch (Throwable t) { thrown.set(t); }
        }, ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger first = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger second = new java.util.concurrent.atomic.AtomicInteger();
        PollLoop a = new PollLoop(looper, () -> {
            reading.countDown();
            try { finish.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            return 40;
        }, t -> first.incrementAndGet(), 20);
        PollLoop b = new PollLoop(looper, () -> 41, t -> second.incrementAndGet(), 20);
        a.start();
        reading.await();
        a.stop();
        b.start();
        b.start();
        finish.countDown();
        Thread.sleep(400);
        b.stop();
        int fed = second.get();
        Thread.sleep(100);
        main.shutdownNow();
        assert thrown.get() == null : thrown.get();
        assert first.get() == 0 : "a stopped loop fed the controller";
        assert fed >= 5 && fed <= 21 && second.get() <= fed + 1 : fed + " then " + second.get();
    }

    private static void githubReleases() {
        assert GitHubReleaseChecker.isNewerVersion("companion-v0.3.0", "0.2.0");
        assert GitHubReleaseChecker.isNewerVersion("v0.2.1", "0.2.0");
        assert !GitHubReleaseChecker.isNewerVersion("companion-v0.2.0", "0.2.0");
        assert !GitHubReleaseChecker.isNewerVersion("companion-v0.1.9", "0.2.0");

        assert GitHubReleaseChecker.isAllowedUrl("https://api.github.com/repos/NicolasKheirallah/OpenFYT-MCU/releases");
        assert GitHubReleaseChecker.isAllowedUrl("https://objects.githubusercontent.com/github-production-release-asset/123");
        assert !GitHubReleaseChecker.isAllowedUrl("http://github.com/NicolasKheirallah/OpenFYT-MCU/releases");
        assert !GitHubReleaseChecker.isAllowedUrl("https://evil.example.com/Stm32ud.bin");

        String sample = "["
                + "{\"tag_name\":\"draft-v9.9.9\",\"draft\":true,\"assets\":[]},"
                + "{\"tag_name\":\"mcu-v0.5.0\",\"name\":\"OpenFYT MCU v0.5.0\",\"draft\":false,\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/mcu-v0.5.0\","
                + "\"published_at\":\"2026-12-27T00:00:00Z\",\"assets\":["
                + "{\"name\":\"Stm32ud.bin\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/mcu-v0.5.0/Stm32ud.bin\",\"size\":36000},"
                + "{\"name\":\"Stm32ud_E60.bin\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/mcu-v0.5.0/Stm32ud_E60.bin\",\"size\":36000}"
                + "]},"
                + "{\"tag_name\":\"companion-v0.3.0\",\"name\":\"Companion v0.3.0\",\"draft\":false,\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/companion-v0.3.0\","
                + "\"published_at\":\"2026-12-26T12:00:00Z\",\"assets\":["
                + "{\"name\":\"OpenFYT-Companion.apk\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/companion-v0.3.0/OpenFYT-Companion.apk\",\"size\":120000}"
                + "]}"
                + "]";
        try {
            java.util.List<GitHubReleaseChecker.Release> rels = GitHubReleaseChecker.parseReleasesJson(sample);
            assert rels.size() == 2;
            GitHubReleaseChecker.CheckResult norm = GitHubReleaseChecker.evaluateReleases(rels, "0.2.0", "NOR_53_L7870_3G");
            assert norm.latestFirmware != null && norm.latestFirmware.tagName.equals("mcu-v0.5.0");
            assert norm.firmwareAsset != null && norm.firmwareAsset.name.equals("Stm32ud.bin");
            assert norm.companionUpdateAvailable && norm.latestCompanion.tagName.equals("companion-v0.3.0");

            GitHubReleaseChecker.CheckResult e60 = GitHubReleaseChecker.evaluateReleases(rels, "0.3.0", "NOR_53_L7870_E60");
            assert e60.firmwareAsset != null && e60.firmwareAsset.name.equals("Stm32ud_E60.bin");
            assert !e60.companionUpdateAvailable;
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        // UsbCanBridge SLCAN, ELM327, tap exports, and F5 05/06/09 commands
        assert OpenFytProtocol.CAN_PROFILES.length == 13;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanConfigGet()).payloads.get(0)[1] == 3;
        OpenFytProtocol.CanConfigHeader cch = OpenFytProtocol.decodeCanConfigHeader(
                new byte[]{(byte) 0xF5, 3, 0, 2, 1, 20, 0x17, 15, 45, 0, 0});
        assert cch != null && cch.profile == 2 && cch.uartMode == 1 && cch.autoAckMs == 20
                && cch.flags == 0x17 && cch.silentS == 15 && cch.stuckKeyDs == 45;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanLoopback()).payloads.get(0)[1] == 9;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanFilterSet(0, 0x24, 2, 10)).payloads.get(0)[1] == 5;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanRuleSet(0, 1, 0x24, 0, 1, 1, 1, 0, 0)).payloads.get(0)[1] == 6;
        UsbCanBridge.CanFrame sf = UsbCanBridge.parseSlcan("t12320102\r");
        assert sf != null && sf.id == 0x123 && !sf.extended && sf.data.length == 2 && sf.data[0] == 1 && sf.data[1] == 2;
        assert UsbCanBridge.encodeSlcan(sf).equals("t12320102\r");
        UsbCanBridge.CanFrame ef = UsbCanBridge.parseElm327("7E8 04 41 0C 1A F8");
        assert ef != null && ef.id == 0x7E8 && ef.data.length == 5 && (ef.data[4] & 0xFF) == 0xF8;
        java.util.List<OpenFytProtocol.CanTapFrame> taps = java.util.Collections.singletonList(
                new OpenFytProtocol.CanTapFrame(false, 1234, 1, new byte[]{0x2E, 0x20, 0x02, 0x01, 0x01, (byte) 0xDB}));
        assert UsbCanBridge.exportJsonl(taps).contains("2e20020101db");

        // CAN tile state tests (dead box != green, Android silent, TX pin off, errors+drops combined, active)
        assert OpenFytProtocol.EVENT_NAMES[18].equals("BUS_DROP");
        assert OpenFytProtocol.EVENT_NAMES[19].equals("BUS_BAD");
        assert OpenFytProtocol.decodeBusDropArg(0x03).equals("RX drop ×3");
        assert OpenFytProtocol.decodeBusDropArg(0x82).equals("TX drop ×2");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFD, 5, 0x20, 1, 2, 0x00, 0x28}).contains("CRC16 OK");
        byte[] baseCan = new byte[56];
        baseCan[0] = (byte) 0xF2; baseCan[1] = 1; baseCan[27] = 1; baseCan[28] = (byte) 0x80; baseCan[55] = 1;
        // 1. Dead/no-data box -> NEUTRAL ("No data"), never green
        OpenFytProtocol.CanTileState tDead = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(baseCan), null);
        assert tDead.severity == OpenFytProtocol.CanTileState.SEVERITY_NEUTRAL && tDead.chipLabel.equals("No data") : tDead.chipLabel;
        // 2. Android silent (RX > 0, queued == 0) -> WARN ("Android silent")
        byte[] silentHost = baseCan.clone(); silentHost[40] = 10;
        OpenFytProtocol.CanTileState tSilent = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(silentHost), null);
        assert tSilent.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tSilent.chipLabel.equals("Android silent") : tSilent.chipLabel;
        // 3. TX pin off while queued > 0 -> WARN ("TX pin off")
        byte[] txOff = silentHost.clone(); txOff[44] = 5; txOff[55] = 0;
        OpenFytProtocol.CanTileState tTxOff = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(txOff), null);
        assert tTxOff.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tTxOff.chipLabel.equals("TX pin off") : tTxOff.chipLabel;
        // 4. Active healthy (RX > 0, queued > 0, TX pin ON, 0 faults) -> OK ("Active")
        byte[] activeCan = silentHost.clone(); activeCan[44] = 5; activeCan[48] = 5;
        OpenFytProtocol.CanTileState tActive = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), null);
        assert tActive.severity == OpenFytProtocol.CanTileState.SEVERITY_OK && tActive.chipLabel.equals("Active") : tActive.chipLabel;
        // 5. Errors + overflow + drops combined -> WARN, shows all non-zero counters (drops never hidden)
        byte[] errDrop = activeCan.clone(); errDrop[18] = 2; errDrop[36] = 1; errDrop[50] = 3;
        OpenFytProtocol.CanTileState tErrDrop = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(errDrop), null);
        assert tErrDrop.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN
                && tErrDrop.chipLabel.contains("2 err") && tErrDrop.chipLabel.contains("1 ovf")
                && tErrDrop.chipLabel.contains("3 drop") : tErrDrop.chipLabel;
        // 6. CanStatus baud mismatch and busLost override active
        byte[] f5bm = new byte[56]; f5bm[0] = (byte) 0xF5; f5bm[1] = 0; f5bm[7] = (byte) 0x96; f5bm[19] = 1;
        OpenFytProtocol.CanTileState tBm = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), OpenFytProtocol.decodeCanStatus(f5bm));
        assert tBm.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tBm.chipLabel.equals("Baud mismatch") : tBm.chipLabel;
        byte[] f5lost = new byte[56]; f5lost[0] = (byte) 0xF5; f5lost[1] = 0; f5lost[7] = (byte) 0x96; f5lost[19] = 2;
        OpenFytProtocol.CanTileState tLost = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), OpenFytProtocol.decodeCanStatus(f5lost));
        assert tLost.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tLost.chipLabel.equals("Box silent") : tLost.chipLabel;
        assert UsbCanBridge.exportJsonl(taps).contains("\"hex\":\"e92e20020101db\"");
        assert UsbCanBridge.exportCsv(taps).contains("1234,RX,1,6,2e20020101db");
        // AND-005: candump must refuse non-CAN-frame (2E) captures, accept real SLCAN/BIN_CAN, and unwrap 16-bit times.
        boolean refused2e = false;
        try { UsbCanBridge.exportCandump(taps); } catch (IllegalArgumentException e) { refused2e = true; }
        assert refused2e : "2E CAN-box capture must not be exported as candump";
        java.util.List<OpenFytProtocol.CanTapFrame> wrapped = java.util.Arrays.asList(
                new OpenFytProtocol.CanTapFrame(false, 65500, 1, "t12320102\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 40, 1, "t12320304\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 65520, 1, "t12320506\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 10, 1, "t12320708\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        long[] unwrapped = UsbCanBridge.unwrapTimestamps(wrapped);
        assert unwrapped[0] == 65500 && unwrapped[1] == 65576 && unwrapped[2] == 131056 && unwrapped[3] == 131082;
        String candump = UsbCanBridge.exportCandump(wrapped);
        assert candump.contains("(065.500000) can0 123#0102") && candump.contains("(065.576000) can0 123#0304")
                && candump.contains("(131.082000) can0 123#0708") : candump;
        String csvWrap = UsbCanBridge.exportCsv(wrapped);
        assert csvWrap.contains("65500,RX") && csvWrap.contains("65576,RX") && csvWrap.contains("131082,RX") : csvWrap;

        // GitHubReleaseChecker hardening: depth limit, bad unicode escape -> IOException, version overflow
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 200; i++) deep.append('[');
        for (int i = 0; i < 200; i++) deep.append(']');
        boolean threwDepth = false;
        try { GitHubReleaseChecker.parseReleasesJson(deep.toString()); } catch (java.io.IOException e) { threwDepth = true; }
        assert threwDepth : "deeply nested JSON should throw IOException instead of StackOverflowError";
        boolean threwUni = false;
        try { GitHubReleaseChecker.parseReleasesJson("[{\"tag_name\":\"\\uZZZZ\"}]"); } catch (java.io.IOException e) { threwUni = true; }
        assert threwUni : "bad unicode escape should throw IOException";
        assert GitHubReleaseChecker.isNewerVersion("v9999999999.0", "1.0.0") : "large version segment should saturate, not overflow negative";

        // 24-bit FEATURE_NAMES (including F6 bit 23)
        assert OpenFytProtocol.FEATURE_NAMES.length == 24 : OpenFytProtocol.FEATURE_NAMES.length;
        assert OpenFytProtocol.FEATURE_NAMES[23].contains("F6");

        // Coupled F1 + F6 low_hyst_adc validation
        int[] coupledPol = OpenFytProtocol.Policy.defaults().raw;
        coupledPol[0] = 105; coupledPol[1] = 115;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 0) == null;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 35) == null;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 36) != null;

        // F4 04 bench confirm & F4 08 raw settings builders
        byte[] bc = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdBenchConfirm(0x12345678L)).payloads.get(0);
        assert bc.length == 6 && (bc[0] & 0xFF) == 0xF4 && bc[1] == 4
                && bc[2] == 0x12 && bc[3] == 0x34 && bc[4] == 0x56 && bc[5] == 0x78;
        byte[] rs = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdRawSettings()).payloads.get(0);
        assert rs.length == 2 && (rs[0] & 0xFF) == 0xF4 && rs[1] == 8;

        // F5 03 01 rules, F5 03 02 filters, F5 08 auto-baud, F5 00 veh flags
        byte[] rulesP = new byte[51];
        rulesP[0] = (byte) 0xF5; rulesP[1] = 3; rulesP[2] = 1;
        rulesP[3] = 1; rulesP[4] = 0x24; rulesP[5] = 0; rulesP[6] = 0x01; rulesP[7] = 0x01; rulesP[8] = 4; rulesP[9] = 0; rulesP[10] = 0;
        java.util.List<OpenFytProtocol.CanRuleEntry> rules = OpenFytProtocol.decodeCanRules(rulesP);
        assert rules != null && rules.size() == 6 && rules.get(0).active() && rules.get(0).describe().contains("door_driver");
        byte[] filtP = new byte[35];
        filtP[0] = (byte) 0xF5; filtP[1] = 3; filtP[2] = 2;
        filtP[3] = 0x24; filtP[4] = 2; filtP[5] = 10; filtP[6] = 0;
        java.util.List<OpenFytProtocol.CanFilterEntry> filts = OpenFytProtocol.decodeCanFilters(filtP);
        assert filts != null && filts.size() == 8 && filts.get(0).active() && filts.get(0).describe().contains("dedup");
        byte[] abP = new byte[]{(byte) 0xF5, 8, 2, 0, 0, (byte) 0x96, 0, 1};
        OpenFytProtocol.CanAutoBaudStatus ab = OpenFytProtocol.decodeCanAutoBaud(abP);
        assert ab != null && ab.state == 2 && ab.baud == 38400 && ab.detProfile == 1 && ab.stateName().equals("Locked");
        byte[] f5veh = new byte[56]; f5veh[0] = (byte) 0xF5; f5veh[1] = 0; f5veh[19] = (byte) (32 | 64 | 128);
        OpenFytProtocol.CanStatus csVeh = OpenFytProtocol.decodeCanStatus(f5veh);
        assert csVeh != null && csVeh.vehReverse() && csVeh.vehNight() && csVeh.vehDoor();

        // BinCAN-FD (Profile 12, AA FD) with 12-byte CAN-FD payload + CRC-8 SMBus
        byte[] binFd = new byte[9 + 12];
        binFd[0] = (byte) 0xAA; binFd[1] = (byte) 0xFD; binFd[2] = 0x04;
        binFd[3] = 0; binFd[4] = 0; binFd[5] = 0x01; binFd[6] = 0x23; binFd[7] = 12;
        for (int i = 0; i < 12; i++) binFd[8 + i] = (byte) (i + 1);
        binFd[20] = (byte) OpenFytProtocol.crc8Smbus(binFd, 2, 18);
        String fdDec = OpenFytProtocol.decodeCanFrame(binFd);
        assert fdDec.contains("BinCAN-FD") && fdDec.contains("0x123") && fdDec.contains("CRC8 OK") : fdDec;
        String fdDump = UsbCanBridge.exportCandump(java.util.Collections.singletonList(
                new OpenFytProtocol.CanTapFrame(false, 500, 1, binFd)));
        assert fdDump.contains("123##00102030405060708090A0B0C") : fdDump;

        // AdbTelemetry: JSON snapshot, JSONL logcat lines, ring-buffer cap, escaping, file export
        AdbTelemetry adb = new AdbTelemetry();
        adb.setFytStatus("connected \"ok\"\nline2", true);
        adb.setSerialStatus("USB 115200", true);
        adb.setMcuVersion("OpenFYT-v0.5.0");
        adb.recordFeatures(new OpenFytProtocol.FeatureInfo(0x00FFFFBFL, "v0.5.0"));
        adb.recordHealth(new OpenFytProtocol.HealthReport(1, 1, 3, 2, 0, 1024, 42, 0, 0, true, 1, 2, 20, 0), 1000L);
        byte[] adbF2 = new byte[58];
        adbF2[0] = (byte) 0xF2; adbF2[1] = 1; adbF2[2] = (byte) 140; adbF2[3] = (byte) 200;
        adbF2[4] = (byte) 255; adbF2[5] = (byte) 255; adbF2[6] = (byte) 255;
        for (int i = 7; i < 13; i++) adbF2[i] = (byte) 255;
        adbF2[13] = 1; adbF2[14] = 0x3F; adbF2[15] = 50; adbF2[16] = 60;
        adbF2[27] = 1; adbF2[28] = (byte) 0x80; // 38400
        adbF2[38] = 1; // canRx = 65536
        OpenFytProtocol.DiagSnapshot adbDiag = OpenFytProtocol.decodeDiag(adbF2);
        String diagJson = adb.recordDiag(adbDiag, 1001L);
        assert diagJson != null && diagJson.contains("\"panel\":[255,255]") && diagJson.contains("\"steering\":[255,255,255,255,255,255]")
                && diagJson.contains("\"baud\":38400") && diagJson.contains("\"canRx\":65536") : diagJson;
        adb.recordCanStatus(csVeh, 1002L);
        adb.recordCanRules(rules);
        adb.recordCanFilters(filts);
        String fytLine = adb.recordFytSignal("can", 12, "[1, 2]", 1003L);
        assert fytLine.contains("\"kind\":\"can\"") && fytLine.contains("\"code\":12") : fytLine;
        for (int i = 0; i < AdbTelemetry.MAX_TAP_FRAMES + 5; i++) {
            byte[] frame = new byte[]{0x2E, 0x20, 2, (byte) (i & 0xFF), 1, (byte) 0xDB};
            String tapLine = adb.recordCanTap(new OpenFytProtocol.CanTapFrame(false, i, 1, frame), 2000L + i);
            assert tapLine != null && tapLine.contains("\"dir\":\"RX\"") && tapLine.contains("\"hex\":\"2E 20 02");
        }
        assert adb.tapCount() == AdbTelemetry.MAX_TAP_FRAMES && adb.tapTotal() == AdbTelemetry.MAX_TAP_FRAMES + 5;
        String snap = adb.snapshotJson(3000L);
        assert snap.contains("\"schema\":\"openfyt-adb-v1\"")
                && snap.contains("connected \\\"ok\\\"\\nline2")
                && snap.contains("\"mcuVersion\":\"OpenFYT-v0.5.0\"")
                && snap.contains("\"tapCount\":256")
                && snap.contains("\"tapTotal\":261")
                && snap.contains("\"fytSignals\":[{\"wallMs\":1003") : snap;
        try {
            java.io.File tmpDir = java.nio.file.Files.createTempDirectory("openfyt-adb-test").toFile();
            try {
                String exp = adb.exportToDir(tmpDir, 3001L);
                assert exp.contains("\"ok\":true") && exp.contains("snapshot.json") && exp.contains("can_tap.jsonl") : exp;
                java.io.File snapF = new java.io.File(tmpDir, "snapshot.json");
                java.io.File tapF = new java.io.File(tmpDir, "can_tap.jsonl");
                assert snapF.isFile() && snapF.length() > 100 && tapF.isFile() && tapF.length() > 100;
                String tapLines = new String(java.nio.file.Files.readAllBytes(tapF.toPath()), StandardCharsets.UTF_8);
                assert tapLines.split("\n").length == AdbTelemetry.MAX_TAP_FRAMES;
            } finally {
                new java.io.File(tmpDir, "snapshot.json").delete();
                new java.io.File(tmpDir, "can_tap.jsonl").delete();
                tmpDir.delete();
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        assert adb.clearTapFrames() == AdbTelemetry.MAX_TAP_FRAMES && adb.tapCount() == 0;
        testStockMcu();
        testPr9Helpers();
    }

    private static void testStockMcu() {
        // Verify framing of stock MCU commands
        byte[][] cmds = {
            StockMcu.cmdFullState(),
            StockMcu.cmdSteerOption(true),
            StockMcu.cmdSteerLearn(1),
            StockMcu.cmdSteerStore(5),
            StockMcu.cmdSteerKeyMode(5, 3),
            StockMcu.cmdPanelLearn(1),
            StockMcu.cmdPanelKeyId(12),
            StockMcu.cmdPanelTableRead(),
            StockMcu.cmdIrCode(16),
            StockMcu.cmdIrFixed(true),
            StockMcu.cmdIrTouch(400, 240),
            StockMcu.cmdClockSet(26, 12, 28, 1, 2, 3),
            StockMcu.cmdNightWindowPart(0, 19),
            StockMcu.cmdPanelSchedule(true),
            StockMcu.cmdPanelLight(true),
            StockMcu.cmdCamera(false),
            StockMcu.cmdHandbrakeReport(true),
            StockMcu.cmdOptionMask(0x40),
            StockMcu.cmdOptionBit(11, true),
            StockMcu.cmdShutdownDelay(30),
            StockMcu.cmdSuspendDelay(15)
        };
        int decoded = 0;
        for (byte[] f : cmds) {
            OpenFytProtocol.ParseResult pr = OpenFytProtocol.parseFrames(f);
            assert pr.payloads.size() == 1 && pr.leftover.length == 0;
            decoded++;
        }
        assert decoded == cmds.length : "Decoded " + decoded + " of " + cmds.length;

        assert StockMcu.powerDelayAllowed(0x7F, 30, 2, 0);
        assert !StockMcu.powerDelayAllowed(0x7F, 120, 2, 0);   // non-STOCK 7F capped at 30 min
        assert StockMcu.powerDelayAllowed(0x7F, 120, 0, 0);    // STOCK still allows 1440 min
        assert !StockMcu.powerDelayAllowed(0x7E, 0, 0, 1);     // active RAP
        assert !StockMcu.powerDelayAllowed(0x7F, 0, 0, 2);     // suspend asked (incl. PWR_SUSPEND)
        byte[] tBytes = new byte[27];
        tBytes[0] = (byte) 0xF6; tBytes[1] = 12; tBytes[2] = 1;
        tBytes[3] = 5;                               // IPM_SUSPEND_PENDING (PWR_SUSPEND)
        tBytes[26] = 2;                              // F6 0C asked bit
        Power.Timers t = (Power.Timers) Power.parse(tBytes);
        assert t.asked() && t.suspendPending();
        tBytes[3] = 4;                               // PWR_ASK still belongs to the same asked window
        assert ((Power.Timers) Power.parse(tBytes)).suspendPending();
        tBytes[3] = 5;                               // PWR_SUSPEND / IPM_SUSPEND_PENDING
        assert ((Power.Timers) Power.parse(tBytes)).suspendPending();
        tBytes[26] = 0;                              // no asked bit: no pending suspend
        assert !((Power.Timers) Power.parse(tBytes)).suspendPending();

        // Invalid IR touch corner rejected
        boolean threw = false;
        try { StockMcu.cmdIrTouch(50, 50); } catch (IllegalArgumentException e) { threw = true; }
        assert threw;

        for (int code : new int[]{11, 15, 24}) {
            threw = false;
            try { StockMcu.cmdIrCode(code); } catch (IllegalArgumentException e) { threw = true; }
            assert threw : "IR code " + code;
        }

        // The answer of the N32 core to 01 00 00, with mask 41, 0C bits 0, 13 and 15, and 1000 s stored
        String[] full = {"01012101", "01009601", "0A410000", "7E0203E8", "01002401",
                "3300000100020003000400050306000700080009000A000B000C000D000E000F0010001100",
                "062313", "062400", "062507", "06261E"};
        StockMcu.State st = new StockMcu.State();
        for (int bit = 0; bit < 16; bit++) {
            assert !st.loaded();
            assert st.accept(new byte[]{0x0C, (byte) bit, (byte) (bit == 0 || bit == 13 || bit == 15 ? 1 : 0)});
        }
        for (String f : full) {
            assert !st.loaded() : "Complete before " + f;
            st.accept(hexBytes(f));
        }
        assert st.loaded() && st.lastEvent.equals("Settings read from the MCU.");
        assert st.optionBit(0) && st.optionBit(13) && st.optionBit(15) && !st.optionBit(11);
        assert st.shutdownDelaySec == 1000 && st.handbrakeReport && st.panelSchedule && st.keyModes[5] == 3;
        assert Arrays.equals(st.window, new int[]{19, 0, 7, 30});
        // The other bits of the option byte survive
        assert st.maskWithSuspend(false) == 0x01 && st.maskWithSuspend(true) == 0x41;
        assert !st.steerOptionKnown;                 // Not part of that answer
        st.reset();
        assert !st.loaded() && st.lastEvent.isEmpty();

        // One answer alone does not make the rest known
        assert st.accept(hexBytes("01002401")) && !st.loaded();

        // The MCU lists all keys after a clear. That is not a stored key.
        assert st.accept(hexBytes("01101000")) && st.accept(hexBytes("01105000"));
        for (int k = 0; k < StockMcu.STEER_KEYS; k++) assert !st.accept(new byte[]{0x36, (byte) k, 50});
        assert st.lastEvent.equals("Steering keys cleared") && st.lastStoredKey == -1;
        assert st.steerOptionKnown && !st.steerOption;
        st.storeRequested(5);
        assert !st.accept(new byte[]{0x36, 4, 24});
        assert st.accept(new byte[]{0x36, 5, 24}) && st.lastStoredKey == 5 && st.lastStoredLevel == 24;
        assert !st.accept(new byte[]{0x36, 5, 24});

        // C4 FF 00 comes before every key press too
        assert !st.accept(hexBytes("C4FF00"));
        assert st.accept(hexBytes("C40701")) && st.lastEvent.equals("Panel key pressed: ID 7");
        assert !st.accept(hexBytes("C40700"));
        st.panelStopRequested();
        assert st.accept(hexBytes("C4FF00")) && st.lastEvent.equals("Panel learning stopped");

        assert st.accept(hexBytes("0D1A0C1C010203")) && "2026-12-28 01:02:03".equals(st.lastClock);
        byte[] c5 = new byte[1 + StockMcu.PANEL_TABLE_BYTES];
        Arrays.fill(c5, (byte) 0xFF);
        c5[0] = (byte) 0xC5;
        c5[1] = 42; c5[2] = 7;
        assert st.accept(c5) && st.hasPanelTable && st.formatPanelTable().contains("id=7@42");
        assert st.accept(hexBytes("C3FF")) && st.lastEvent.equals("No panel keys assigned") && !st.hasPanelTable;
        assert st.accept(hexBytes("C30107")) && st.lastEvent.equals("Panel key IDs in use: 1, 7");
    }

    private static void testPr9Helpers() {
        // MainActivity.pollKey: 3-byte key separates F5 03 00/01/02 and rejects short frames.
        int k0 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanConfigGet());
        int k1 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanRulesGet());
        int k2 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanFiltersGet());
        assert k0 == 0xF50300 && k1 == 0xF50301 && k2 == 0xF50302 : k0 + "," + k1 + "," + k2;
        assert k0 != k1 && k1 != k2 && k0 != k2;
        int kc = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanStatus());
        assert kc != k0 && kc != k1 && kc != k2 && (kc >>> 16) == 0xF5;
        assert CompanionHelpers.pollKey(null) == -1;
        for (int len = 0; len < 5; len++) assert CompanionHelpers.pollKey(new byte[len]) == -1 : len;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, 0x12}) == 0x120000;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, (byte) 0xF5, 3}) == 0xF50300;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, (byte) 0xF5, 3, 2, (byte) 0xFF}) == 0xF50302;

        // FytServiceClient / SerialLink backoff stays within 1000..15000 ms for attempts 0..6.
        long[] delays = {1000, 2000, 4000, 8000, 15000, 15000, 15000};
        for (int attempt = 0; attempt <= 6; attempt++) {
            long delay = CompanionHelpers.backoffDelayMs(attempt);
            assert delay == delays[attempt] : "attempt " + attempt + " -> " + delay;
        }
        assert CompanionHelpers.backoffDelayMs(-5) == 1000;
        assert CompanionHelpers.backoffDelayMs(64) == 15000;

        // SerialLink refcount: shared() is non-retaining; each retain()/close() owner counts once.
        int refs = 0;
        for (int owner = 0; owner < 2; owner++) {
            refs = CompanionHelpers.nextRefs(refs, true);
            for (int call = 0; call < 4; call++) {
                // Eight shared() calls across two owners must not change sharedRefs.
                assert refs == owner + 1;
            }
        }
        assert refs == 2;
        assert CompanionHelpers.nextRefs(refs, false) == 1;
        assert CompanionHelpers.nextRefs(1, false) == 0;
        assert CompanionHelpers.nextRefs(0, false) == 0;      // duplicate close stays clamped at zero
        assert CompanionHelpers.nextRefs(0, true) == 1;       // link can be retained again
        assert CompanionHelpers.nextRefs(1, true) == 2 && CompanionHelpers.nextRefs(2, false) == 1;

        // AdbTelemetry lazy decode and cached CAN frames match OpenFytProtocol.decodeCanFrame.
        byte[] binFd = new byte[9 + 12];
        System.arraycopy(hexBytes("AAFD04000001230C"), 0, binFd, 0, 8);
        for (int i = 0; i < 12; i++) binFd[8 + i] = (byte) (i + 1);
        binFd[20] = (byte) OpenFytProtocol.crc8Smbus(binFd, 2, 18);
        byte[][] frames = {
            new byte[0], new byte[]{(byte) 0xFF}, hexBytes("2E2002AABBCC01DB"),
            hexBytes("A55A03041122334455"), binFd
        };
        for (byte[] frame : frames) {
            String expected = OpenFytProtocol.decodeCanFrame(frame);
            assert expected.equals(AdbTelemetry.decodeCanFrameCached(frame)) : AdbTelemetry.toHex(frame);
            assert expected.equals(AdbTelemetry.decodeCanFrameCached(Arrays.copyOf(frame, frame.length)));
        }
        assert "".equals(AdbTelemetry.decodeCanFrameCached(null));
        byte[] tapData = hexBytes("2E2002AABBCC01DB");
        String tapExpected = OpenFytProtocol.decodeCanFrame(tapData);
        AdbTelemetry.TapRecord rec = new AdbTelemetry.TapRecord(10L,
                new OpenFytProtocol.CanTapFrame(false, 5, 1, tapData));
        assert rec.hex == null && rec.decoded == null;        // lazy until first read
        tapData[3] ^= 0x55;                                   // TapRecord owns a copy
        assert "2E 20 02 AA BB CC 01 DB".equals(rec.hex());
        String lazyDecoded = rec.decoded();
        assert tapExpected.equals(lazyDecoded) && lazyDecoded == rec.decoded();
        assert tapExpected.equals(AdbTelemetry.decodeCanFrameCached(hexBytes("2E2002AABBCC01DB")));

        // PR #9 event names for deep cut and refused wake.
        assert OpenFytProtocol.EVENT_NAMES.length == 23;
        assert "DEEP".equals(OpenFytProtocol.EVENT_NAMES[20]);
        assert "WAKE_REFUSED".equals(OpenFytProtocol.EVENT_NAMES[21]);
        assert "CLOCK_GAP".equals(OpenFytProtocol.EVENT_NAMES[22]);
        assert "CLOCK_GAP".equals(new OpenFytProtocol.EventEntry(0, 22, 0).name());

        assert java.util.Arrays.equals(NativeUart.request(OpenFytProtocol.cmdDiag()),
                new int[]{0xF7, 'O', 'F', 1, 0xF2});
        assert java.util.Arrays.equals(NativeUart.request(OpenFytProtocol.cmdFan(true)), new int[]{0x7C, 1});
        assert NativeUart.request(OpenFytProtocol.cmdKeepAlive()) == null;
        assert NativeUart.request(OpenFytProtocol.frame(new byte[]{(byte)0xEB,0,1})) == null;
        assert NativeUart.request(OpenFytProtocol.cmdBenchConfirm(123)) == null;
        byte[] damaged = OpenFytProtocol.cmdDiag();
        damaged[5] ^= 1;
        assert NativeUart.request(damaged) == null;
        for (int length : new int[]{19, 70, 260}) {
            byte[] bridge = new byte[length+4];
            bridge[0]=31; bridge[1]='O'; bridge[2]='F'; bridge[3]=1;
            bridge[4]=(byte)0xF2; bridge[5]=1;
            byte[] wire = OpenFytProtocol.frame(bridge);
            int[] callback = new int[length+6];
            for (int i=4; i<wire.length; i++) callback[i-4]=wire[i]&255;
            callback[callback.length-1]=0x88;
            assert OpenFytProtocol.decodeDiag(NativeUart.reply(callback)) != null;
            callback[6]^=1;
            assert NativeUart.reply(callback)==null;
            callback[6]^=1;
            callback[3]=2;
            assert NativeUart.reply(callback)==null;
        }
        assert NativeUart.reply(new int[]{31, 0, 0}) == null;

        // FYT signal formatting must drop [null] / empty-only string arrays and parse valid MCU versions.
        assert CompanionHelpers.extractMcuVersion(null) == null;
        assert CompanionHelpers.extractMcuVersion(new String[]{null}) == null;
        assert CompanionHelpers.extractMcuVersion(new String[]{"", "  ", "null"}) == null;
        assert "2026.07.21 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT".equals(
                CompanionHelpers.extractMcuVersion(new String[]{null, " 2026.07.21 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT "}));
        assert CompanionHelpers.formatFytSignal(null, null, new String[]{null}) == null;
        assert CompanionHelpers.formatFytSignal(null, null, new String[]{"", "null"}) == null;
        assert "[0]".equals(CompanionHelpers.formatFytSignal(new int[]{0}, null, null));
        assert "[-1]".equals(CompanionHelpers.formatFytSignal(new int[]{-1}, null, null));
        assert "[ok]".equals(CompanionHelpers.formatFytSignal(null, null, new String[]{"ok"}));
        assert CompanionHelpers.looksLikeMcuVersion("2026.07.21 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT");
        assert !CompanionHelpers.looksLikeMcuVersion("0");

        // USB-UART bridge classification: CDC-ACM takes precedence for dual-mode WCH chips (CH9102/CH343).
        assert "CP210x".equals(CompanionHelpers.serialBridgeKind(0x10C4, false));
        assert "FTDI".equals(CompanionHelpers.serialBridgeKind(0x0403, false));
        assert "CH340".equals(CompanionHelpers.serialBridgeKind(0x1A86, false));
        assert "CDC-ACM".equals(CompanionHelpers.serialBridgeKind(0x1A86, true));
        assert "PL2303".equals(CompanionHelpers.serialBridgeKind(0x067B, false));
        assert "CDC-ACM".equals(CompanionHelpers.serialBridgeKind(0x2E8A, true));
        assert CompanionHelpers.serialBridgeKind(0x1234, false) == null;
    }

    private static byte[] hexBytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}

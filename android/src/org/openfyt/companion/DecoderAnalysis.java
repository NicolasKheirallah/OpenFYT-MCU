package org.openfyt.companion;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** One pass over ordered, profile-scoped v1 events. Pair by time, never by value. */
final class DecoderAnalysis {
    private static final long WINDOW = 250_000_000L;
    private static final long MARK_WINDOW = 5_000_000_000L;
    private final Map<Integer, Stats> codes = new TreeMap<>();
    private final StringBuilder changes = new StringBuilder();
    private int frames, skipped, gaps, markers, omitted, bad, rows;
    private long markerSeq, previous, lastTime, markerTime, marker;
    private boolean wk2;
    private final Map<Integer, Inventory> otherProfiles = new TreeMap<>();
    private Inventory current;
    private int unlistedRows;

    private static final class Inventory {
        int markers;
        final Map<Integer, Integer> types = new TreeMap<>(), callbacks = new TreeMap<>();
        boolean capped;

        void count(Map<Integer, Integer> counts, int key) {
            Integer n = counts.get(key);
            if (n == null && counts.size() >= 256) { capped = true; return; }
            counts.put(key, n == null ? 1 : n + 1);
        }

        void append(StringBuilder out) {
            out.append(" · Markers ").append(markers).append("\n2E frames by type (hex)");
            if (types.isEmpty()) out.append(" · none");
            for (Map.Entry<Integer, Integer> e : types.entrySet())
                out.append(String.format(java.util.Locale.ROOT, " %02X×%d", e.getKey(), e.getValue()));
            out.append("\nSYU callback counts ").append(callbacks);
            if (capped) out.append(" (first 256 codes)");
        }
    }

    private String inventory() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, Inventory> e : otherProfiles.entrySet()) {
            out.append("\nProfile ").append(e.getKey() == 0 ? "unknown" : e.getKey().toString());
            e.getValue().append(out);
        }
        if (unlistedRows > 0) out.append("\nAdditional profile rows omitted · ").append(unlistedRows);
        return out.toString();
    }
    private final Wk2Observations observations = new Wk2Observations();
    private int sample5C, other5C;
    private String firstOther5C;
    final MotionCorrelation motion = new MotionCorrelation(30000);
    String recording = "";
    boolean truncated;
    final GuidedEvidence guide = new GuidedEvidence();
    boolean clean() { return bad == 0 && gaps == 0 && !truncated; }
    boolean tracks(int code) { return codes.get(code).transitions > 0; }
    private String action = "";
    final java.util.Set<String> labels = new java.util.HashSet<>();
    final java.util.Set<String> changesByLabel = new java.util.HashSet<>();
    final java.util.Set<String> pairedChanges = new java.util.HashSet<>();

    boolean hasProfile() { return rows > skipped; }
    boolean hasFrames(int code) { return codes.get(code).count > 0; }
    boolean observed(int code) { return codes.get(code).callbacks > 0; }
    boolean matched(int code) { return codes.get(code).equal > 0; }
    boolean disagreed(int code) { return codes.get(code).different > 0; }
    String overview(long dropped) {
        if (!hasProfile()) return report(dropped);
        return frames + " frames, " + markers + " markers, " + bad + " invalid, " + gaps + " gaps, " + dropped + " dropped" + inventory();
    }

    DecoderAnalysis() {
        for (int code : Wk2Reports.subscriptions()) codes.put(code, new Stats());
    }

    private static final class Sample {
        final long time;
        final int value;
        String change;
        long markerSeq;
        Sample(long time, int value) { this.time = time; this.value = value; }
    }

    private static final class RawRef {
        final Sample sample;
        final long time;
        final int index;
        RawRef(Sample sample, int index) {
            this.sample = sample;
            this.time = sample.time;
            this.index = index;
        }
        RawRef(long time, int index) { this.sample = null; this.time = time; this.index = index; }
    }

    private final class Stats {
        final ArrayList<Sample> raw = new ArrayList<>(), direct = new ArrayList<>();
        int count, callbacks, equal, different, transitions;
        int lastRaw = -1, lastDirect = -1;
        long lastLag;
        boolean paired;

        void finish() {
            int prior = -1;
            if (!raw.isEmpty() && !direct.isEmpty()) {
                TreeSet<RawRef> unused = new TreeSet<>((a, b) -> {
                    int byTime = Long.compare(a.time, b.time);
                    return byTime != 0 ? byTime : Integer.compare(a.index, b.index);
                });
                for (int j = 0; j < raw.size(); j++) unused.add(new RawRef(raw.get(j), j));
                for (Sample cb : direct) {
                    RawRef after = unused.ceiling(new RawRef(cb.time, Integer.MIN_VALUE));
                    RawRef floor = unused.floor(new RawRef(cb.time, Integer.MAX_VALUE));
                    RawRef chosen = null;
                    if (floor != null && floor.time == cb.time) {
                        chosen = after;
                    } else {
                        RawRef before = null;
                        if (floor != null && floor.time < cb.time) {
                            before = unused.ceiling(new RawRef(floor.time, Integer.MIN_VALUE));
                        }
                        long beforeDistance = before == null ? Long.MAX_VALUE : cb.time - before.time;
                        long afterDistance = after == null ? Long.MAX_VALUE : after.time - cb.time;
                        if (before != null && beforeDistance <= afterDistance) chosen = before;
                        else if (after != null) chosen = after;
                    }
                    if (chosen == null) continue;
                    long distance = Math.abs(cb.time - chosen.time);
                    if (distance > WINDOW) continue;
                    unused.remove(chosen);
                    Sample f = chosen.sample;
                    paired = true;
                    lastLag = (cb.time - f.time) / 1_000_000;
                    if (cb.value == f.value) {
                        equal++;
                        if (f.change != null && f.markerSeq == cb.markerSeq) {
                            pairedChanges.add(f.change);
                            guide.agree(f.change);
                        }
                        if (prior >= 0 && prior != f.value) transitions++;
                        prior = f.value;
                    } else {
                        different++;
                        prior = -1;
                    }
                }
            }
            raw.clear();
            direct.clear();
        }
    }

    private void boundary() {
        for (Stats s : codes.values()) s.finish();
        observations.boundary();
        motion.boundary();
        guide.boundary();
        marker = 0;
        action = "";
    }

    void event(long seq, long time, int profile, String kind, long number) {
        event(seq, time, profile, kind, number, "");
    }

    void event(long seq, long time, int profile, String kind, long number, String label) {
        if (recording.isEmpty()) recording = "legacy-" + time;
        rows++;
        boolean discontinuity = previous != 0 && (seq != previous + 1 || time < lastTime);
        if (discontinuity) gaps++;
        boolean target = profile == Wk2Reports.WK2;
        if (discontinuity || target != wk2 || kind.equals("disconnect") || kind.equals("stop") || kind.equals("start"))
            boundary();
        previous = seq;
        lastTime = time;
        wk2 = target;
        current = null;
        if (!wk2) {
            skipped++;
            current = otherProfiles.get(profile);
            if (current == null && otherProfiles.size() < 32) {
                current = new Inventory();
                otherProfiles.put(profile, current);
            }
            if (current == null) unlistedRows++;
            else if (kind.equals("marker")) current.markers++;
            return;
        }
        if (kind.equals("marker")) {
            marker = number;
            markerSeq = seq;
            action = DecoderCapture.cleanLabel(label);
            guide.marker(action, time);
            if (!action.isEmpty()) {
                if (labels.size() < 256 || labels.contains(action)) labels.add(action);
                else { truncated = true; action = ""; }
            }
            markerTime = time;
            markers++;
            if (changes.length() < 16000) changes.append("\nMarker #").append(number).append(action.isEmpty() ? "" : " · " + action).append(" · event ").append(seq);
            else omitted++;
        }
    }

    void invalid() { bad++; boundary(); }

    void frame(String hex) {
        if (hex.length() < 8 || hex.length() > 518 || (hex.length() & 1) != 0) { invalid(); return; }
        byte[] f = new byte[hex.length()/2];
        for (int i = 0; i < f.length; i++) {
            int hi = Character.digit(hex.charAt(i*2), 16), lo = Character.digit(hex.charAt(i*2+1), 16);
            if (hi < 0 || lo < 0) { invalid(); return; }
            f[i] = (byte) (hi * 16 + lo);
        }
        if (!DecoderStream.valid(f, f.length)) { invalid(); return; }
        if (!wk2) {
            if (current != null) current.count(current.types, f[1] & 255);
            return;
        }
        frames++;
        observations.frame(lastTime, f);
        if (f[1] == 0x5C) {
            if (Wk2Telemetry.matches5C(f)) sample5C++;
            else if (++other5C == 1) firstOther5C = "event " + previous + " · " + hex;
        }
        motion.frame(lastTime, f);
        Wk2Reports.extract(f, (code, value) -> sample(code, value, false));
    }

    void callback(int code, int value) {
        if (!wk2) {
            if (current != null) current.count(current.callbacks, code);
            return;
        }
        observations.callback(lastTime, code, value);
        motion.callback(lastTime, code, value);
        if (!codes.containsKey(code)) return;
        if (value < 0 || value > (code >= 514 ? 1 : 255)) { invalid(); return; }
        sample(code, value, true);
    }

    private void sample(int code, int value, boolean direct) {
        if (!direct) guide.frame(code, value, lastTime);
        Stats s = codes.get(code);
        ArrayList<Sample> series = direct ? s.direct : s.raw;
        if (direct) { s.callbacks++; s.lastDirect = value; }
        else { s.count++; s.lastRaw = value; }
        Sample before = series.isEmpty() ? null : series.get(series.size()-1);
        Sample now = new Sample(lastTime, value);
        series.add(now);
        if (marker != 0 && lastTime - markerTime <= MARK_WINDOW) now.markerSeq = markerSeq;
        if (marker == 0 || lastTime - markerTime > MARK_WINDOW || before == null
                || before.value == value || lastTime - before.time > MARK_WINDOW) return;
        if (!direct && !action.isEmpty()) {
            String key = action + "\t" + code + " · " + before.value + " → " + value;
            if (changesByLabel.size() < 512 || changesByLabel.contains(key)) {
                changesByLabel.add(key);
                now.change = key;
            } else truncated = true;
        }
        if (changes.length() > 16000) { omitted++; return; }
        changes.append("\n#").append(marker).append(" +").append((lastTime - markerTime)/1_000_000)
                .append(" ms · ").append(code).append(direct ? " SYU " : " frame ")
                .append(before.value).append(" → ").append(value);
    }

    static String label(int code) {
        if (code == 370) return "40 C0 P3 · Brake service message (vendor)";
        if (code == 416) return "5D P1 · WK2 meaning unknown";
        if (code >= 522) return "40 80 P2 bit " + (529 - code) + " · " + Wk2Settings.hybridLabel(code) + " (vendor)";
        return Wk2Settings.panelName(code) + " (shared panel)";
    }

    String report(long dropped) {
        boundary();
        if (!hasProfile()) return "Module 7 · " + rows + " events · " + bad + " invalid · "
                + gaps + " gaps · " + dropped + " dropped" + inventory();
        StringBuilder out = new StringBuilder("WK2 374/41 · Frames ").append(frames).append(" · Markers ")
                .append(markers).append("\nOther/unknown profile rows ").append(skipped).append(" · ")
                .append(bad).append(" invalid · ").append(gaps).append(" gaps · ").append(dropped).append(" dropped");
        out.append(observations.summary());
        if (sample5C + other5C > 0) {
            out.append("\n2E 5C · payload 01 only ").append(sample5C)
                    .append(" · other payloads ").append(other5C).append(" · function unknown");
            if (firstOther5C != null) out.append("\nFirst different 5C · ").append(firstOther5C);
        }
        DecoderComparison confidence = new DecoderComparison();
        confidence.include(this, dropped);
        if (hasProfile()) out.append(motion.summary());
        out.append(guide.summary()).append(confidence.scores());
        out.append(inventory());
        StringBuilder repeated = new StringBuilder(), observed = new StringBuilder();
        for (Map.Entry<Integer, Stats> entry : codes.entrySet()) {
            Stats stats = entry.getValue();
            if (stats.callbacks > 0) observed.append(' ').append(entry.getKey());
            if (stats.transitions >= 2 && stats.different == 0) repeated.append(' ').append(entry.getKey());
        }
        out.append("\nDirect callbacks ·").append(observed.length() == 0 ? " none" : observed);
        out.append("\nAt least two matched changes, no disagreements ·").append(repeated.length() == 0 ? " none" : repeated);
        out.append("\n\nNearest unused frame within ±250 ms per callback. Positive lag means SYU arrived later.");
        for (Map.Entry<Integer, Stats> e : codes.entrySet()) {
            int code = e.getKey();
            Stats s = e.getValue();
            out.append("\n\n").append(code).append(" · ").append(label(code));
            if (s.count + s.callbacks == 0) { out.append("\nUnseen"); continue; }
            out.append("\nFrames ").append(s.count).append(" · SYU ").append(s.callbacks)
                    .append(" · Last ").append(s.lastRaw < 0 ? "—" : Integer.toString(s.lastRaw))
                    .append(" / ").append(s.lastDirect < 0 ? "—" : Integer.toString(s.lastDirect));
            if (!s.paired) out.append("\nNo paired observations");
            else out.append("\nEqual ").append(s.equal).append(" · Differ ").append(s.different)
                    .append(" · Matched changes ").append(s.transitions).append(" · Last lag ").append(s.lastLag).append(" ms");
        }
        out.append("\n\nMarkers and changes within 5 s (baseline within 5 s)");
        if (changes.length() == 0) out.append("\nNone with a recent baseline.");
        else out.append(changes);
        if (omitted > 0) out.append("\nAdditional entries omitted: ").append(omitted);
        return out.append("\n\nCompare repeated changes with your action notes. Cached callbacks and timing alone cannot establish function or equipment support.").toString();
    }
}

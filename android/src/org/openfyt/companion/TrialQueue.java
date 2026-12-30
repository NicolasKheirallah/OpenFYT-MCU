package org.openfyt.companion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** UI-thread state. Save a single versioned snapshot at each queue or trial boundary. */
final class TrialQueue {
    private static final int LIMIT = 64;
    private static final String PENDING = "Retry analysis pending · review saved recording";
    private static final int[] CODES = Wk2Reports.subscriptions();
    private final List<TrialPlan.Step> pending = new ArrayList<>();
    private final List<String> history = new ArrayList<>();
    private final int[] frames = new int[CODES.length], callbacks = new int[CODES.length],
            changes = new int[CODES.length], last = new int[CODES.length];
    private int actions, controls, interrupted, frameMask, callbackMask, changeMask;
    // Manual selections and started retries precede the replaceable recommendations.
    private int pinned;
    private String active;
    private boolean control, queued;

    int size() { return pending.size(); }
    TrialPlan.Step get(int i) { return pending.get(i); }
    TrialPlan.Step next() { return pending.isEmpty() ? null : pending.get(0); }
    boolean running() { return active != null; }

    boolean automatic(int i) { return i >= pinned; }

    private int indexOf(TrialPlan.Step step) {
        for (int i = 0; i < size(); i++) {
            TrialPlan.Step other = get(i);
            if (other.label.equals(step.label) && other.control == step.control
                    && other.instruction.equals(step.instruction) && other.codes.equals(step.codes)) return i;
        }
        return -1;
    }

    boolean add(TrialPlan.Step step) {
        int i = indexOf(step);
        if (i >= 0) {
            if (!automatic(i)) return false;
            pending.remove(i);
        } else if (size() == LIMIT) {
            if (pinned == LIMIT) return false;
            pending.remove(LIMIT - 1);
        }
        pending.add(pinned++, step);
        return true;
    }

    String refresh(List<TrialPlan.Step> ranked) {
        if (running()) return "Active trial · queue unchanged";
        pending.subList(pinned, size()).clear();
        int skipped = 0;
        for (TrialPlan.Step step : ranked) {
            if (indexOf(step) >= 0) continue;
            if (size() == LIMIT) skipped++;
            else pending.add(step);
        }
        return "Trial queue · " + pinned + " kept · " + (size() - pinned) + " automatic"
                + (skipped == 0 ? "" : " · " + skipped + " over limit");
    }

    void moveFirst(int i) {
        if (running()) return;
        if (automatic(i)) pinned++;
        pending.add(0, pending.remove(i));
    }

    void remove(int i) {
        if (running()) return;
        if (!automatic(i)) pinned--;
        pending.remove(i);
    }

    void pauseNext(String reason) {
        if (next() == null || reason.isEmpty()) return;
        if (running()) { next().pause = reason; return; }
        TrialPlan.Step old = next();
        TrialPlan.Step paused = new TrialPlan.Step(old.label, old.control, old.instruction);
        paused.codes.addAll(old.codes);
        paused.pause = reason;
        pending.set(0, paused);
        pinned = Math.max(1, pinned);
    }

    void begin(String label, boolean idle, boolean useQueue) {
        if (running()) throw new IllegalStateException("Trial already active");
        queued = useQueue && next() != null;
        if (queued) {
            pinned = Math.max(1, pinned);
            TrialPlan.Step step = next();
            TrialPlan.Step edited = new TrialPlan.Step(label, idle, step.instruction);
            edited.codes.addAll(step.codes);
            pending.set(0, edited);
        }
        active = label;
        control = idle;
        frameMask = callbackMask = changeMask = 0;
        Arrays.fill(last, -1);
    }

    void frame(byte[] data) {
        if (!running()) return;
        Wk2Reports.extract(data, (code, value) -> {
            int i = Arrays.binarySearch(CODES, code);
            if (i < 0) return;
            frameMask |= 1 << i;
            if (last[i] >= 0 && last[i] != value) changeMask |= 1 << i;
            last[i] = value;
        });
    }

    void signal(int code, int value) {
        int i = Arrays.binarySearch(CODES, code);
        if (running() && i >= 0 && value >= 0 && value <= (code >= 514 ? 1 : 255)) callbackMask |= 1 << i;
    }

    private static String seen(int mask) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < CODES.length; i++) if ((mask & (1 << i)) != 0) text.append(' ').append(CODES[i]);
        return text.length() == 0 ? " none" : text.toString();
    }

    String finish(boolean complete) { return finish(complete, false); }

    String finish(boolean complete, boolean awaitingRetry) {
        if (!running()) return "";
        String note = (control ? "Idle · " : "Action · ") + active;
        if (!complete) {
            interrupted++;
            if (queued) pauseNext("Trial interrupted");
            note += " · interrupted";
        } else {
            if (control) controls++; else actions++;
            for (int i = 0; i < CODES.length; i++) {
                frames[i] += (frameMask >> i) & 1;
                callbacks[i] += (callbackMask >> i) & 1;
                changes[i] += (changeMask >> i) & 1;
            }
            if (queued) {
                int missing = 0;
                for (int code : next().codes) missing |= 1 << Arrays.binarySearch(CODES, code);
                missing &= ~frameMask;
                if (frameMask != 0 && missing == 0) {
                    if (awaitingRetry) {
                        pauseNext(PENDING);
                        note += " · retry analysis pending";
                    } else {
                        pending.remove(0);
                        pinned--;
                        note += " · dequeued";
                    }
                } else {
                    String reason = frameMask == 0 && missing == 0 ? "Missing target frames" : "Retry, missing frames" + seen(missing);
                    pauseNext(reason);
                    note += " · " + reason;
                }
            }
            note += "\nFrames" + seen(frameMask) + " · SYU" + seen(callbackMask);
        }
        history.add(0, note);
        if (history.size() > 20) history.remove(20);
        active = null;
        return note;
    }

    boolean resolveRetry(TrialPlan.Step step, DecoderComparison.RetryOutcome outcome) {
        if (running() || next() != step || !PENDING.equals(step.pause)) return false;
        if (outcome.recovered) remove(0);
        else pauseNext(outcome.report);
        if (!history.isEmpty()) history.set(0, history.get(0).replace("retry analysis pending", outcome.report));
        return outcome.recovered;
    }

    String status() {
        return size() + " queued · " + actions + " actions · " + controls + " controls · " + interrupted + " interrupted";
    }

    String progress() {
        StringBuilder out = new StringBuilder(status());
        out.append("\n\nCompleted runs with frames / value changes / SYU callbacks");
        for (int i = 0; i < CODES.length; i++) {
            int waiting = 0;
            for (TrialPlan.Step step : pending) if (step.codes.contains(CODES[i])) waiting++;
            out.append("\n").append(CODES[i]).append(" · ").append(frames[i]).append(" / ")
                    .append(changes[i]).append(" / ").append(callbacks[i]).append(" · queued ").append(waiting);
        }
        out.append("\n\nCounts include idle trials. They do not measure callback agreement or confirm equipment. Compare saved JSONL files for confidence scores.");
        for (String item : history) out.append("\n\n").append(item);
        return out.toString();
    }

    void resetProgress() {
        actions = controls = interrupted = 0;
        history.clear();
        Arrays.fill(frames, 0);
        Arrays.fill(callbacks, 0);
        Arrays.fill(changes, 0);
    }

    String encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(3);
            out.writeInt(pinned);
            out.writeInt(actions);
            out.writeInt(controls);
            out.writeInt(interrupted);
            for (int i = 0; i < CODES.length; i++) {
                out.writeInt(frames[i]);
                out.writeInt(changes[i]);
                out.writeInt(callbacks[i]);
            }
            out.writeInt(size());
            for (TrialPlan.Step step : pending) {
                out.writeUTF(step.label);
                out.writeBoolean(step.control);
                out.writeUTF(step.instruction);
                out.writeInt(step.codes.size());
                for (int code : step.codes) out.writeInt(code);
            }
            out.writeInt(history.size());
            for (String item : history) out.writeUTF(item);
            out.writeBoolean(running());
            if (running()) {
                out.writeUTF(active);
                out.writeBoolean(control);
                out.writeBoolean(queued);
            }
            for (TrialPlan.Step step : pending) out.writeUTF(step.pause);
        } catch (IOException e) { throw new IllegalStateException(e); }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    static TrialQueue restore(String data) throws IOException {
        TrialQueue q = new TrialQueue();
        if (data == null) return q;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(data)))) {
            int version = in.readInt();
            if (version < 1 || version > 3) throw new IOException("Unknown trial queue version");
            if (version >= 2) q.pinned = in.readInt();
            q.actions = in.readInt();
            q.controls = in.readInt();
            q.interrupted = in.readInt();
            for (int i = 0; i < CODES.length; i++) {
                q.frames[i] = in.readInt();
                q.changes[i] = in.readInt();
                q.callbacks[i] = in.readInt();
            }
            int count = in.readInt();
            if (version == 1) q.pinned = count;
            if (q.pinned < 0 || q.pinned > count || count < 0 || count > LIMIT) throw new IOException("Invalid queue");
            for (int i = 0; i < count; i++) {
                TrialPlan.Step step = new TrialPlan.Step(in.readUTF(), in.readBoolean(), in.readUTF());
                int targets = in.readInt();
                if (targets < 0 || targets > CODES.length) throw new IOException("Invalid targets");
                for (int j = 0; j < targets; j++) {
                    int code = in.readInt();
                    if (Arrays.binarySearch(CODES, code) < 0) throw new IOException("Unknown target");
                    step.codes.add(code);
                }
                q.pending.add(step);
            }
            int history = in.readInt();
            if (history < 0 || history > 20) throw new IOException("Invalid history");
            for (int i = 0; i < history; i++) q.history.add(in.readUTF());
            if (in.readBoolean()) {
                q.active = in.readUTF();
                q.control = in.readBoolean();
                q.queued = version >= 3 && in.readBoolean();
            }
            if (version >= 3) for (TrialPlan.Step step : q.pending) step.pause = in.readUTF();
            if (q.running()) q.finish(false);
        } catch (IllegalArgumentException e) { throw new IOException("Invalid trial queue", e); }
        return q;
    }
}

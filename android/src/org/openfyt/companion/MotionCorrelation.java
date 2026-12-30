package org.openfyt.companion;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;

/** Compare callback[0] with both WK2 2E 28 words without assuming units. */
final class MotionCorrelation {
    private static final long WINDOW = 250_000_000L;
    private static final class Reading {
        final long time;
        final int segment, speed, rpm;
        Reading(long time, int segment, int speed, int rpm) {
            this.time = time;
            this.segment = segment;
            this.speed = speed;
            this.rpm = rpm;
        }
    }

    private final int limit;
    private final ArrayDeque<Reading> frames = new ArrayDeque<>();
    private final ArrayDeque<Reading> first = new ArrayDeque<>(), second = new ArrayDeque<>();
    private int segment;
    private Result[] results;

    MotionCorrelation(int limit) { this.limit = limit; }

    void boundary() { segment++; }

    void reset() {
        results = null;
        frames.clear();
        first.clear();
        second.clear();
        segment = 0;
    }

    private void add(ArrayDeque<Reading> stream, Reading reading) {
        results = null;
        if (stream.size() == limit) stream.removeFirst();
        stream.addLast(reading);
    }

    void frame(long time, byte[] f) {
        if (f.length == 8 && f[1] == 0x28)
            add(frames, new Reading(time, segment, Wk2Motion.littleEndian(f, 3), Wk2Motion.littleEndian(f, 5)));
    }

    void callback(long time, int code, int value) {
        if (code == 1031 || code == 1032)
            add(code == 1031 ? first : second, new Reading(time, segment, value, 0));
    }

    private static final class Fit {
        double xx, xy, yy;
        final HashSet<Integer> levels = new HashSet<>();
        void add(int x, int y) {
            xx += (double)x * x;
            xy += (double)x * y;
            yy += (double)y * y;
            if (levels.size() < 4) levels.add(x);
        }

        // Least squares through zero. Normalize residuals by callback variation.
        double error(double variation) {
            if (xx == 0 || xy <= 0 || variation <= 0) return Double.POSITIVE_INFINITY;
            return Math.sqrt(Math.max(0, yy - xy * xy / xx) / variation);
        }

        String describe(String name, double error) {
            return name + (Double.isInfinite(error) ? " unavailable" :
                    String.format(Locale.US, " × %.6g (error %.1f%%)", xy / xx, 100 * error));
        }
    }

    static final class Result {
        final String text, signal;
        final int pairs, callbacks;
        final boolean rejected;
        final double factor, error;
        private final double sensitivity;

        Result(String text, String signal, int pairs, int callbacks, Fit fit, double variation, boolean rejected) {
            this.rejected = rejected;
            this.text = text;
            this.signal = signal;
            this.pairs = pairs;
            this.callbacks = callbacks;
            factor = fit == null ? 0 : fit.xy / fit.xx;
            error = fit == null ? Double.POSITIVE_INFINITY : fit.error(variation);
            sensitivity = fit == null ? 0 : Math.sqrt(fit.xx / variation);
        }

        // Orthogonality of least-squares residuals gives the exact normalized
        // prediction error for a different multiplier without retaining samples.
        double predictionError(double multiplier) {
            return Math.hypot(error, (factor - multiplier) * sensitivity);
        }
    }

    private static Result compare(int code, ArrayDeque<Reading> callbacks, ArrayList<Reading> raw) {
        Fit speed = new Fit(), rpm = new Fit();
        HashSet<Integer> values = new HashSet<>();
        int cursor = 0, pairs = 0;
        double mean = 0, variation = 0;
        for (Reading cb : callbacks) {
            while (cursor < raw.size()) {
                Reading f = raw.get(cursor);
                if (f.segment > cb.segment || (f.segment == cb.segment && f.time >= cb.time - WINDOW)) break;
                cursor++;
            }
            if (cursor == raw.size()) break;
            Reading f = raw.get(cursor);
            if (f.segment != cb.segment || f.time - cb.time > WINDOW) continue;
            // Each code gets an independent, chronological one-to-one pairing.
            // Locate the first frame at or after the callback, even with repeated timestamps.
            int low = cursor, high = raw.size();
            while (low < high) {
                int mid = (low + high) >>> 1;
                Reading candidate = raw.get(mid);
                if (candidate.segment == cb.segment && candidate.time < cb.time) low = mid + 1;
                else high = mid;
            }
            if (low > cursor) {
                long before = raw.get(low - 1).time;
                if (low == raw.size() || raw.get(low).segment != cb.segment
                        || cb.time - before <= raw.get(low).time - cb.time) {
                    // Preserve unused frames with the same timestamp.
                    high = low;
                    low = cursor;
                    while (low < high) {
                        int mid = (low + high) >>> 1;
                        if (raw.get(mid).time < before) low = mid + 1;
                        else high = mid;
                    }
                }
            }
            cursor = low;
            f = raw.get(cursor);
            cursor++;
            int y = cb.speed;
            double delta = y - mean;
            mean += delta / ++pairs;
            variation += delta * (y - mean);
            if (values.size() < 4) values.add(y);
            speed.add(f.speed, y);
            rpm.add(f.rpm, y);
        }
        String header = "\n" + code + "[0] · " + pairs + "/" + callbacks.size() + " paired · ";
        if (pairs < 6 || values.size() < 4) return new Result(
                header + "need 6 pairs and 4 distinct callback values", "", pairs, callbacks.size(), null, 0, false);
        double s = speed.error(variation), r = rpm.error(variation);
        boolean speedFits = s <= .10 && speed.levels.size() >= 4;
        boolean rpmFits = r <= .10 && rpm.levels.size() >= 4;
        String signal = speedFits && r >= .25 ? "speed" : rpmFits && s >= .25 ? "RPM" : "";
        String result = !signal.isEmpty() ? signal + " candidate" :
                speedFits || rpmFits ? "ambiguous" : "no clear fit";
        String text = header + result + "\n" + speed.describe("Speed", s) + " · " + rpm.describe("RPM", r);
        return new Result(text, signal, pairs, callbacks.size(),
                signal.isEmpty() ? null : speedFits ? speed : rpm, variation, !speedFits && !rpmFits);
    }

    Result result(int code) {
        if (results == null) {
            ArrayList<Reading> raw = new ArrayList<>(frames);
            results = new Result[]{compare(1031, first, raw), compare(1032, second, raw)};
        }
        return results[code - 1031];
    }

    String summary() {
        return "\n\nWK2 2E 28 · ±250 ms · SYU ≈ raw × factor"
                + result(1031).text + result(1032).text;
    }
}

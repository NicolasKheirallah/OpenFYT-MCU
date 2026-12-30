package org.openfyt.companion;

import java.util.ArrayDeque;
import java.util.Locale;

/** One foreground WK2 session. All timestamps are elapsed realtime milliseconds. */
final class GpsCalibration {
    private static final long WINDOW = 400;
    private static final class Sample {
        final long time;
        final double value;
        Sample(long time, double value) { this.time = time; this.value = value; }
    }

    private static final class Fit {
        int count;
        double xx, xy, yy, low = Double.POSITIVE_INFINITY, high;
        void add(double raw, double kmh) {
            count++;
            xx += raw * raw;
            xy += raw * kmh;
            yy += kmh * kmh;
            low = Math.min(low, kmh);
            high = Math.max(high, kmh);
        }
        double factor() { return xy / xx; }
        double error(double k) {
            return Math.sqrt(Math.max(0, yy - 2 * k * xy + k * k * xx) / count);
        }
    }

    static final class Source {
        private final ArrayDeque<Sample> recent = new ArrayDeque<>();
        private final Fit all = new Fit(), even = new Fit(), odd = new Fit();

        void raw(long time, int value) {
            if (recent.size() == 512) recent.removeFirst();
            recent.addLast(new Sample(time, value));
        }

        void pair(Sample fix) {
            while (!recent.isEmpty() && recent.peekFirst().time < fix.time - WINDOW) recent.removeFirst();
            Sample best = null;
            for (Sample sample : recent) {
                if (sample.time > fix.time + WINDOW) break;
                if (best == null || Math.abs(sample.time - fix.time) < Math.abs(best.time - fix.time)) best = sample;
            }
            if (best == null) return;
            while (recent.removeFirst() != best) { /* consume through nearest sample */ }
            (all.count % 2 == 0 ? even : odd).add(best.value, fix.value);
            all.add(best.value, fix.value);
        }

        int count() { return all.count; }

        boolean varied() {
            return all.count >= 20 && even.high - even.low >= 20 && odd.high - odd.low >= 20;
        }

        double rms() { return all.error(all.factor()); }
        double rawRms() { return Math.sqrt(all.xx / all.count); }

        double verified() {
            if (!varied()) return 0;
            double a = even.factor(), b = odd.factor();
            if (!(a > 0 && b > 0 && Math.max(a, b) <= 1.03 * Math.min(a, b)
                    && even.error(b) <= 2 && odd.error(a) <= 2)) return 0;
            return all.factor();
        }

        String report(String label) {
            String prefix = "\n\n" + label + " · " + all.count + " pairs";
            if (all.count < 20) return prefix + " · need 20";
            if (even.high - even.low < 20 || odd.high - odd.low < 20)
                return prefix + " · need a wider speed range";
            double k = verified();
            if (k == 0) return prefix + " · inconsistent scale or poor GPS fit";
            return prefix + String.format(Locale.US, "\nGPS fit · raw × %.6g km/h · RMS %.2f km/h\n%s",
                    k, all.error(k), units(k));
        }
    }

    static String units(double factor) {
        double[] base = {1, 1.609344, 3.6};
        String[] names = {"km/h", "mph", "m/s"};
        for (int i = 0; i < base.length; i++) {
            for (int divisor : new int[]{1, 10, 100, 1000}) {
                if (Math.abs(factor * divisor / base[i] - 1) <= .02)
                    return "Consistent with " + (divisor == 1 ? "" : "1/" + divisor + " ") + names[i];
            }
        }
        return "No common unit match";
    }

    final Source frame = new Source(), syu = new Source();
    private final ArrayDeque<Sample> pending = new ArrayDeque<>();
    private final long start;
    private long last = -1;
    private int accepted, rejected;

    GpsCalibration(long start) { this.start = start; }

    void fix(long now, long time, double mps, double uncertainty) {
        if (time < start || time > now || now - time > 2000 || (last >= 0 && time - last < 900)
                || !(mps >= 3 && mps <= 100 && uncertainty >= 0 && uncertainty <= .5)) {
            rejected++;
            return;
        }
        last = time;
        accepted++;
        pending.addLast(new Sample(time, mps * 3.6));
    }

    void advance(long now) {
        while (!pending.isEmpty() && now - pending.peekFirst().time >= WINDOW) {
            Sample fix = pending.removeFirst();
            frame.pair(fix);
            syu.pair(fix);
        }
    }

    boolean conflicts(DashboardMotion.Mapping mapping) {
        return conflicts(mapping, frame.verified(), syu.verified());
    }

    static boolean conflicts(DashboardMotion.Mapping mapping, double direct, double callback) {
        if (mapping == null || direct == 0 || callback == 0) return false;
        // A saved speed mapping predicts SYU = frame × factor.
        return !"speed".equals(mapping.signal) || Math.abs(callback * mapping.factor / direct - 1) > .05;
    }

    String report() {
        return "GPS · " + accepted + " accepted · " + rejected + " skipped"
                + frame.report("2E 28 speed") + syu.report("SYU 1031[0]");
    }
}

package org.openfyt.companion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** One fit per recording. A long drive cannot outvote a shorter recording. */
final class MotionConfidence {
    private final int code;
    private final Map<String, MotionCorrelation.Result> fits = new TreeMap<>();
    private int excluded, inconclusive;
    private boolean conflictingSnapshot, rejected;
    private double min = Double.POSITIVE_INFINITY, max;

    MotionConfidence(int code) { this.code = code; }

    void include(String id, boolean eligible, MotionCorrelation motion) {
        MotionCorrelation.Result r = motion.result(code);
        if (!eligible) { excluded++; return; }
        if (code == 1032 && "speed".equals(r.signal)) { inconclusive++; return; }
        if (r.rejected && r.pairs * 5 >= r.callbacks * 4) rejected = true;
        if (r.signal.isEmpty() || r.pairs * 5 < r.callbacks * 4) {
            inconclusive++;
            return;
        }
        min = Math.min(min, r.factor);
        max = Math.max(max, r.factor);
        MotionCorrelation.Result old = fits.get(id);
        if (old != null) {
            if (!old.signal.equals(r.signal))
                conflictingSnapshot = true;
            if (old.pairs > r.pairs || (old.pairs == r.pairs && (old.error < r.error
                    || (old.error == r.error && old.factor <= r.factor)))) return;
        }
        fits.put(id, r);
    }

    private static double median(ArrayList<Double> factors) {
        Collections.sort(factors);
        int n = factors.size();
        return (factors.get((n - 1) / 2) + factors.get(n / 2)) / 2;
    }

    private static final class Verdict {
        final String text;
        final DashboardMotion.Mapping mapping;
        Verdict(String text) { this(text, null); }
        Verdict(String text, DashboardMotion.Mapping mapping) {
            this.text = text;
            this.mapping = mapping;
        }
    }

    String summary() { return evaluate().text; }
    DashboardMotion.Mapping verified() { return evaluate().mapping; }

    private Verdict evaluate() {
        int n = fits.size();
        String header = "\n" + code + "[0] · " + n + " usable IDs · " + excluded
                + " excluded files · " + inconclusive + " inconclusive files\n";
        if (conflictingSnapshot) return new Verdict(header + "0/3 · conflicting snapshots");
        if (rejected) return new Verdict(header + "0/3 · varied capture failed both fits");
        if (n == 0) return new Verdict(header + "0/3 · need clean, varied captures with ≥80% paired");
        String signal = fits.values().iterator().next().signal;
        if (code == 1032 && !"RPM".equals(signal))
            return new Verdict(header + "0/3 · 1032 accepts RPM mappings only");
        ArrayList<Double> factors = new ArrayList<>();
        for (MotionCorrelation.Result fit : fits.values()) {
            if (!signal.equals(fit.signal)) return new Verdict(header + "0/3 · conflicting speed and RPM mappings");
            factors.add(fit.factor);
        }
        double factor = median(factors);
        String estimate = String.format(Locale.US, "%s × %.6g", signal, factor);
        double spread = max / min - 1;
        if (spread > .0200000001) return new Verdict(header + String.format(Locale.US,
                "1/3 · %s · conflicting scales %.6g to %.6g", signal, min, max));
        if (n == 1) return new Verdict(header + "1/3 · " + estimate + " · single candidate");

        double worst = 0;
        for (MotionCorrelation.Result fit : fits.values()) {
            ArrayList<Double> others = new ArrayList<>(factors);
            others.remove(Double.valueOf(fit.factor));
            worst = Math.max(worst, fit.predictionError(median(others)));
        }
        String details = String.format(Locale.US, "%s · spread %.2f%% · worst held-out error %.2f%%",
                estimate, spread * 100, worst * 100);
        if (worst > .10) return new Verdict(header + "1/3 · " + details + " · prediction failed");
        if (n == 2) return new Verdict(header + "2/3 · " + details + " · repeat in a third capture");
        return new Verdict(header + "3/3 · scale verified across captures · " + details,
                new DashboardMotion.Mapping(code, signal, factor));
    }
}

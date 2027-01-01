package org.openfyt.companion;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/** WK2 session summaries only. No locations, fixes or time series. */
final class GpsHistory {
    private static final int LIMIT = 20;
    private static final String VERSION = "gps1|" + Wk2Reports.WK2;
    private final ArrayList<Entry> entries = new ArrayList<>();

    private static final class Fit {
        final int count;
        final double scale, error, rawRms;
        // Zero means insufficient variation, -1 means varied but inconsistent.
        Fit(GpsCalibration.Source source) {
            count = source.count();
            double k = source.verified();
            scale = k > 0 ? k : source.varied() ? -1 : 0;
            error = scale > 0 ? source.rms() : 0;
            rawRms = scale > 0 ? source.rawRms() : 0;
        }

        Fit(String data) {
            String[] fields = data.split(",", -1);
            if (fields.length != 4) throw new IllegalArgumentException();
            count = Integer.parseInt(fields[0]);
            scale = Double.parseDouble(fields[1]);
            error = Double.parseDouble(fields[2]);
            rawRms = Double.parseDouble(fields[3]);
            if (count < 0 || (scale != 0 && count < 20)
                    || !(scale == 0 || scale == -1 || (scale > 0 && scale <= 360))
                    || !(error >= 0 && error <= 2.000001)
                    || !(rawRms >= 0 && rawRms <= Integer.MAX_VALUE)
                    || (scale > 0 ? rawRms == 0 : rawRms != 0 || error != 0))
                throw new IllegalArgumentException();
        }

        String encode() { return count + "," + scale + "," + error + "," + rawRms; }

        String describe() {
            return count + " pairs · " + (scale == 0 ? "insufficient data" : scale < 0 ? "poor fit" :
                    String.format(Locale.US, "× %.6g · RMS %.2f km/h", scale, error));
        }
    }

    private static final class Entry {
        final UUID id;
        final long time;
        final Fit frame, syu;

        Entry(UUID id, long time, Fit frame, Fit syu) {
            this.id = id;
            this.time = time;
            this.frame = frame;
            this.syu = syu;
        }
    }

    void add(UUID id, long time, GpsCalibration session) {
        append(new Entry(id, time, new Fit(session.frame), new Fit(session.syu)));
    }

    private void append(Entry entry) {
        for (Entry old : entries) if (old.id.equals(entry.id)) return;
        entries.add(entry);
        if (entries.size() > LIMIT) entries.remove(0);
    }

    String encode() {
        StringBuilder text = new StringBuilder(VERSION);
        for (Entry e : entries) text.append('\n').append(e.id).append('|').append(e.time)
                .append('|').append(e.frame.encode()).append('|').append(e.syu.encode());
        return text.toString();
    }

    static GpsHistory restore(String data) {
        GpsHistory result = new GpsHistory();
        if (data == null || data.length() > 16384) return result;
        String[] lines = data.split("\n");
        if (lines.length == 0 || !VERSION.equals(lines[0])) return result;
        for (int i = 1; i < lines.length; i++) {
            String[] fields = lines[i].split("\\|", -1);
            if (fields.length != 4) continue;
            try {
                long time = Long.parseLong(fields[1]);
                if (time > 0) result.append(new Entry(UUID.fromString(fields[0]), time,
                        new Fit(fields[2]), new Fit(fields[3])));
            } catch (IllegalArgumentException ignored) { /* isolate malformed rows */ }
        }
        return result;
    }

    static final class Score {
        final int level;
        final double factor;
        final String text;
        Score(int level, double factor, String detail) {
            this.level = level;
            this.factor = factor;
            text = level + "/3 · " + detail;
        }
    }

    private static double median(ArrayList<Double> ordered) {
        int n = ordered.size();
        return (ordered.get((n - 1) / 2) + ordered.get(n / 2)) / 2;
    }

    Score score(boolean syu) {
        ArrayList<Fit> fits = new ArrayList<>();
        ArrayList<Double> scales = new ArrayList<>();
        int failed = 0;
        for (Entry e : entries) {
            Fit f = syu ? e.syu : e.frame;
            if (f.scale < 0) failed++;
            if (f.scale <= 0) continue;
            fits.add(f);
            scales.add(f.scale);
        }
        if (failed > 0) return new Score(0, 0, failed + " varied sessions failed the fit");
        int n = fits.size();
        if (n == 0) return new Score(0, 0, "no qualifying sessions");
        Collections.sort(scales);
        double k = median(scales);
        if (scales.get(n - 1) > scales.get(0) * 1.03)
            return new Score(0, 0, "session scales differ by more than 3%");
        double worst = 0;
        if (n > 1) for (Fit f : fits) {
            ArrayList<Double> others = new ArrayList<>(scales);
            others.remove(Double.valueOf(f.scale));
            // For a through-zero fit, the residual is orthogonal to the input.
            worst = Math.max(worst, Math.hypot(f.error, (median(others) - f.scale) * f.rawRms));
        }
        if (worst > 2) return new Score(0, 0, String.format(Locale.US,
                "held-out RMS %.2f km/h exceeds 2", worst));
        String status = n >= 3 ? "verified" : "provisional";
        String detail = String.format(Locale.US, "%s · %d qualifying · × %.6g km/h", status, n, k);
        if (n > 1) detail += String.format(Locale.US, "\nWorst held-out RMS %.2f km/h", worst);
        return new Score(Math.min(n, 3), k, detail + "\n" + GpsCalibration.units(k));
    }

    /** Rebuild progress in insertion order. Reopening a report never adds a vote. */
    static final class Check {
        boolean paused;
        int matches;
        String detail = "awaiting qualifying GPS data";

        Check(boolean paused) { this.paused = paused; }

        void observe(Fit fit, double expected, double tolerance, boolean mappingConflict) {
            if (fit.scale == 0) return;
            if (fit.scale < 0) {
                matches = 0;
                detail = "poor fit · repeat calibration";
                return;
            }
            double delta = fit.scale / expected - 1;
            double error = Math.hypot(fit.error, (expected - fit.scale) * fit.rawRms);
            detail = String.format(Locale.US, "Scale change %+.2f%% · saved RMS %.2f km/h", delta * 100, error);
            if (mappingConflict || Math.abs(delta) > tolerance + 1e-10 || error > 2) {
                if (mappingConflict) detail += " · 1031/frame ratio conflict";
                paused = true;
                matches = 0;
            } else {
                matches = Math.min(3, matches + 1);
                if (matches == 3) paused = false;
            }
        }

        String describe(String label) {
            String state = paused ? "drift · paused" : matches == 3 ? "revalidated" : "monitoring";
            return label + " · " + state + " · " + matches + "/3\n" + detail;
        }
    }

    Check checkFrame(double saved, boolean paused) {
        Check check = new Check(paused);
        if (saved > 0) for (Entry entry : entries) check.observe(entry.frame, saved, .03, false);
        return check;
    }

    Check check1031(double saved, DashboardMotion.Mapping mapping, boolean paused) {
        Check check = new Check(paused);
        if (mapping == null || mapping.code != 1031 || !"speed".equals(mapping.signal)) return check;
        for (Entry entry : entries) {
            // Without a saved physical scale, use only a paired session's frame fit.
            double reference = saved > 0 ? saved : entry.frame.scale;
            if (reference <= 0) continue;
            boolean conflict = entry.frame.scale > 0 && entry.syu.scale > 0
                    && GpsCalibration.conflicts(mapping, entry.frame.scale, entry.syu.scale);
            check.observe(entry.syu, reference / mapping.factor, .05, conflict);
        }
        return check;
    }

    double dashboardScale(DashboardMotion.Mapping mapping) {
        double direct = score(false).factor;
        if (direct == 0 || mapping == null) return direct;
        for (Entry entry : entries) {
            if (entry.syu.scale <= 0) continue;
            if (mapping.code != 1031 || !"speed".equals(mapping.signal)) return 0;
            double frame = entry.frame.scale > 0 ? entry.frame.scale : direct;
            if (GpsCalibration.conflicts(mapping, frame, entry.syu.scale)
                    || GpsCalibration.conflicts(mapping, direct, entry.syu.scale)) return 0;
        }
        return direct;
    }

    String report(DashboardMotion.Mapping mapping) {
        Score frame = score(false);
        StringBuilder out = new StringBuilder("WK2 · ").append(entries.size()).append("/20 finished sessions")
                .append("\n\n2E 28 · ").append(frame.text).append("\n\nSYU 1031 · ").append(score(true).text);
        if (frame.factor > 0 && dashboardScale(mapping) == 0)
            out.append("\n\nGPS disagrees with saved SYU 1031. Review the mapping before saving.");
        DateFormat date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            out.append("\n\n").append(date.format(new Date(e.time))).append("\n2E 28 · ")
                    .append(e.frame.describe()).append("\n1031 · ").append(e.syu.describe());
        }
        return out.toString();
    }
}

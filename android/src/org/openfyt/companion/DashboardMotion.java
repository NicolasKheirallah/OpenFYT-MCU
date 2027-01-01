package org.openfyt.companion;

import java.util.Locale;

/** Only verified scales persist. All samples belong to one live WK2 connection. */
final class DashboardMotion {
    static final class Mapping {
        final int code;
        final String signal;
        final double factor;

        Mapping(int code, String signal, double factor) {
            this.code = code;
            this.signal = signal;
            this.factor = factor;
        }

        String encode() { return "v1|" + Wk2Reports.WK2 + "|" + code + "|" + signal + "|" + factor; }

        static Mapping decode(String text) {
            if (text == null) return null;
            String[] fields = text.split("\\|", -1);
            if (fields.length != 5 || !"v1".equals(fields[0]) ||
                    !Integer.toString(Wk2Reports.WK2).equals(fields[1]) ||
                    !("1031".equals(fields[2]) || "1032".equals(fields[2])) ||
                    !("speed".equals(fields[3]) || "RPM".equals(fields[3]))) return null;
            if ("1032".equals(fields[2]) && "speed".equals(fields[3])) return null;
            try {
                double k = Double.parseDouble(fields[4]);
                return Double.isFinite(k) && k > 0 ? new Mapping(Integer.parseInt(fields[2]), fields[3], k) : null;
            } catch (NumberFormatException ignored) { return null; }
        }

        String description() {
            return String.format(Locale.US, "SYU %d[0] ÷ %.6g → %s", code, factor,
                    signal.equals("speed") ? "speed (raw)" : "RPM");
        }
    }

    private static final long FRESH_MS = 2000;
    private final Mapping[] saved = new Mapping[2];
    private final int[] values = new int[2];
    private final long[] times = new long[2];
    private long frameTime;
    private int speed, rpm;
    private boolean wk2;
    private double kmh;
    private GpsHistory.Check frameCheck = new GpsHistory.Check(false);
    private GpsHistory.Check syuCheck = new GpsHistory.Check(false);

    int pauseFlags() {
        return (frameCheck.paused ? 1 : 0) | (syuCheck.paused ? 2 : 0);
    }

    void revalidate(GpsHistory history, int previousFlags) {
        frameCheck = history.checkFrame(kmh, kmh > 0 && (previousFlags & 1) != 0);
        Mapping m = mapping1031();
        boolean syuSpeed = m != null && m.code == 1031 && "speed".equals(m.signal);
        syuCheck = history.check1031(kmh, m, syuSpeed && (previousFlags & 2) != 0);
        if (syuCheck.paused) times[0] = -1;
    }

    String validation() {
        StringBuilder text = new StringBuilder();
        if (kmh > 0) text.append(frameCheck.describe("2E 28")).append("\n");
        if (saved[0] != null && saved[0].code == 1031 && "speed".equals(saved[0].signal))
            text.append(syuCheck.describe("SYU 1031")).append("\n");
        if (pauseFlags() != 0) text.append("Run GPS calibration until three qualifying checks agree.\n");
        return text.toString();
    }

    private boolean physical() { return kmh > 0 && !frameCheck.paused; }

    boolean wk2() { return wk2; }
    Mapping mapping1031() { return saved[0]; }

    void calibrate(double factor) {
        double next = Double.isFinite(factor) && factor > 0 && factor <= 360 ? factor : 0;
        if (kmh != next) {
            frameCheck = new GpsHistory.Check(false);
            syuCheck = new GpsHistory.Check(syuCheck.paused);
        }
        kmh = next;
    }

    private String format(String signal, int value) {
        if (!physical() || !signal.equals("speed")) return Integer.toString(value);
        double speedKmh = value * kmh;
        return speedKmh <= 360 ? String.format(Locale.US, "%.1f", speedKmh) : "—";
    }

    DashboardMotion() { disconnect(); }

    void disconnect() {
        wk2 = false;
        frameTime = times[0] = times[1] = -1;
    }

    void install(Mapping m) {
        if (m == null) return;
        if ((m.code != 1031 && m.code != 1032) || (m.code == 1032 && "speed".equals(m.signal))) return;
        int i = m.code - 1031;
        if (i == 0 && (saved[0] == null || !saved[0].encode().equals(m.encode())))
            syuCheck = new GpsHistory.Check(false);
        saved[i] = m;
        times[i] = -1;
    }

    void clear() {
        kmh = 0;
        frameCheck = new GpsHistory.Check(false);
        syuCheck = new GpsHistory.Check(false);
        saved[0] = saved[1] = null;
        times[0] = times[1] = -1;
    }

    boolean configured() { return kmh > 0 || saved[0] != null || saved[1] != null; }

    String settings() {
        StringBuilder text = new StringBuilder("WK2 374/41");
        for (Mapping m : saved) if (m != null) text.append('\n').append(m.description());
        if (kmh > 0) text.append(String.format(Locale.US, "\nGPS · 2E 28 × %.6g → km/h", kmh));
        return text.append('\n').append(validation()).toString();
    }

    void callback(long now, int code, int[] ints) {
        if (code == 1000) {
            boolean target = ints != null && ints.length == 1 && ints[0] == Wk2Reports.WK2;
            if (!target || !wk2) disconnect();
            wk2 = target;
            return;
        }
        if (!wk2 || (code != 1031 && code != 1032)) return;
        int i = code - 1031;
        Mapping m = saved[i];
        if (m == null || m.code != code || (m.code == 1032 && "speed".equals(m.signal))
                || (i == 0 && syuCheck.paused)) return;
        times[i] = -1;
        if (ints == null || ints.length == 0 || ints[0] < 0) return;
        double raw = ints[0] / m.factor;
        if (raw > 65535) return;
        values[i] = (int)Math.round(raw);
        // A near-simultaneous direct frame takes precedence on a large mismatch.
        int reference = m.signal.equals("speed") ? speed : rpm;
        if (fresh(now, frameTime) && now - frameTime <= 250
                && Math.abs(reference - values[i]) > Math.max(2, reference * .10)) return;
        times[i] = now;
    }

    void frame(long now, byte[] f) {
        if (!wk2 || f.length != 8 || f[1] != 0x28) return;
        frameTime = now;
        speed = Wk2Motion.littleEndian(f, 3);
        rpm = Wk2Motion.littleEndian(f, 5);
    }

    private static boolean fresh(long now, long time) {
        return time >= 0 && now >= time && now - time < FRESH_MS;
    }

    private String reading(long now, String signal, int raw) {
        if (frameCheck.paused && signal.equals("speed"))
            return fresh(now, frameTime) ? raw + " (2E 28)" : "—";
        int best = -1;
        for (int i = 0; i < saved.length; i++) {
            if (saved[i] != null && saved[i].signal.equals(signal) && fresh(now, times[i])
                    && (best < 0 || times[i] > times[best])) best = i;
        }
        if (best >= 0 && (!fresh(now, frameTime) || times[best] >= frameTime))
            return format(signal, values[best]) + " (SYU " + saved[best].code + ")";
        return fresh(now, frameTime) ? format(signal, raw) + " (2E 28)" : "—";
    }

    String display(long now) {
        if (!configured()) return "";
        if (!wk2) return "Saved motion mappings · waiting for WK2 374/41";
        return (physical() ? "WK2 · Speed (km/h) " : "WK2 · Speed (raw) ") + reading(now, "speed", speed) + " · RPM " + reading(now, "RPM", rpm)
                + (frameCheck.paused ? " · 2E 28 scale paused" : "")
                + (syuCheck.paused ? " · SYU 1031 paused" : "");
    }
}

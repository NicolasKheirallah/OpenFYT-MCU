package org.openfyt.companion;

import static org.openfyt.companion.Wk2Vehicle.u;
import static org.openfyt.companion.Wk2Vehicle.word;

/** Same byte widths, different SYU namespaces. Input has passed DecoderStream. */
final class Decoder33 {
    private static final String[] FUEL = {"L/100 km", "km/L", "mpg US", "mpg UK"};
    private int units = -1;
    private byte[] trip;
    private int variant;

    static boolean complete(byte[] f) { return f[1] == 0x33 && f.length >= 11; }

    static String raw374(byte[] f) {
        return "195=" + word(f,0) + " 196=" + word(f,2) + " 197=" + Wk2Telemetry.triple(f,4);
    }

    void reset() { units = -1; trip = null; }

    void accept424(int id, byte[] f) {
        // Variant 0 selects a different parser. In 2025, 25–30 used a
        // language byte instead. Never treat a short report as trip data.
        if (id != 12 && id != 16 && id != 17 && (id < 22 || id > 30)) return;
        if (f[1] == 0x38 && f.length >= 14) units = u(f,0);
        if (complete(f)) {
            trip = f;
            variant = id;
        }
    }

    private static String tenths(int value, int missing, String unit) {
        if (value == missing) return "—";
        return value / 10 + "." + value % 10 + " " + unit;
    }

    String summary424() {
        if (trip == null) return "";
        String fuel = units < 0 ? "(unit pending)" : FUEL[units & 3];
        String distance = units < 0 ? "(unit pending)" : (units & 8) == 0 ? "km" : "mi";
        return "\n33 · Base 424" + (variant >= 25 ? " · 2026 layout" : "")
                + "\n101 · Average fuel consumption " + tenths(word(trip,0), 65535, fuel)
                + "\n104 · Average speed " + tenths(word(trip,2), 65535, "km/h")
                + "\n102 · Total distance " + tenths(Wk2Telemetry.triple(trip,4), 16777215, distance);
    }
}

package org.openfyt.companion;

import java.util.Arrays;

/** Compare last observations only. Callback registration can replay cached data. */
final class Wk2Reports {
    static final int WK2 = (41 << 16) | 374;
    private static final int[] CODES = {370, 416, 514, 515, 516, 517, 518, 519, 520, 521, 522, 523};
    private final Integer[] raw = new Integer[CODES.length], syu = new Integer[CODES.length];
    private int profile;

    static int[] subscriptions() { return CODES.clone(); }

    void reset() {
        profile = 0;
        Arrays.fill(raw, null);
        Arrays.fill(syu, null);
    }

    boolean signal(int code, int value) {
        if (code == 1000) {
            if (profile != value) reset();
            profile = value;
            return profile == WK2;
        }
        if (profile != WK2) return false;
        int i = Arrays.binarySearch(CODES, code);
        if (i < 0 || value < 0 || value > (code >= 514 ? 1 : 255)) return false;
        syu[i] = value;
        return true;
    }

    void frame(byte[] f) {
        if (profile != WK2) return;
        if (f[1] == 0x40 && f.length == 7 && (f[3] & 255) == 0xC0) raw[0] = null;
        extract(f, (code, value) -> raw[Arrays.binarySearch(CODES, code)] = value);
    }

    interface FieldSink { void accept(int code, int value); }

    static void extract(byte[] f, FieldSink sink) {
        if (f[1] == 0x5D && f.length >= 6) sink.accept(416, f[4] & 255);
        if (f[1] != 0x40 || f.length < 7) return;
        int id = f[3] & 255;
        if (id == 0xC0 && f.length >= 8) sink.accept(370, f[6] & 255);
        if (id == 0x70 || id == 0x80) {
            int start = id == 0x70 ? 514 : 522;
            for (int i = 0; i < (id == 0x70 ? 8 : 2); i++)
                sink.accept(start + i, (f[5] >> (7 - i)) & 1);
        }
    }

    String summary() {
        if (profile != WK2) return profile == 0 ? "Waiting for FYT profile (1000)" : "Profile " + profile + " · WK2 comparison disabled";
        StringBuilder s = new StringBuilder("WK2 374/41 · Last frame / SYU callback");
        for (int i = 0; i < CODES.length; i++) {
            s.append('\n').append(CODES[i]).append("   ").append(raw[i] == null ? "—" : raw[i].toString())
                    .append(" / ").append(syu[i] == null ? "—" : syu[i].toString());
            if (raw[i] != null && syu[i] != null) s.append(raw[i].equals(syu[i]) ? "  equal" : "  differ");
            if (CODES[i] == 370 && syu[i] != null)
                s.append(" · SYU brake service · ").append(Wk2Settings.brakeMessage(syu[i]));
        }
        return s.append("\n— unseen · Callbacks may be cached. Values do not confirm equipment support.").toString();
    }
}

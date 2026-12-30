package org.openfyt.companion;

import java.util.Arrays;

/** Passive WK2 observations outside the guided trial scores. Only compare bits
 * within a single frame. Vendor callbacks may be cached, local or reordered. */
final class Wk2Observations {
    private static final int[] CODES = {353, 354, 397, 398, 490};
    static int[] subscriptions() { return CODES.clone(); }
    private final int[] callbacks = new int[CODES.length];
    private final int[] last = new int[CODES.length];
    private int media, carUi, only354, cooldown, different, frames490, last490;

    void reset() {
        Arrays.fill(callbacks, 0);
        media = carUi = only354 = cooldown = different = frames490 = 0;
    }

    void callback(int code, int value) {
        int i = Arrays.binarySearch(CODES, code);
        if (i < 0 || value < 0 || value > (code == 490 ? 255 : 1)) return;
        callbacks[i]++;
        last[i] = value;
    }

    // DecoderStream or DecoderAnalysis already verified length and checksum.
    void frame(byte[] f) {
        if (f[1] == 0x42 && f.length >= 7) {
            int flags = f[4] & 0x18;
            media++;
            if (flags != 0) carUi++;
            if (flags == 0x10) only354++;
        } else if (f[1] == 0x59 && f.length >= 8) {
            int flags = f[6] & 6;
            cooldown++;
            if (flags == 2 || flags == 4) different++;
        } else if (f[1] == 0x4C && f.length >= 5) {
            frames490++;
            last490 = f[3] & 255;
        }
    }

    String summary() {
        StringBuilder s = new StringBuilder();
        if (media > 0) s.append("\n42 · Car UI condition (353 or 354) ").append(carUi).append('/').append(media)
                .append(" · 354 alone ").append(only354);
        if (cooldown > 0) s.append("\n59 · Shared Hood Ajar indicator · 397 and 398 differ in ")
                .append(different).append('/').append(cooldown).append(" frames");
        if (frames490 > 0 || callbacks[4] > 0) {
            s.append("\n4C · Frames ").append(frames490);
            if (frames490 > 0) s.append(" · Last P0 ").append(last490);
            s.append(" · SYU 490 can be generated locally. WK2 meaning unverified.");
        }
        for (int i = 0; i < CODES.length; i++) {
            if (callbacks[i] == 0) continue;
            s.append("\nSYU ").append(CODES[i]).append(" · Callbacks ").append(callbacks[i])
                    .append(" · Last ").append(last[i]);
        }
        return s.toString();
    }
}

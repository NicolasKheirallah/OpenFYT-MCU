package org.openfyt.companion;

import java.util.Arrays;

/** Passive WK2 observations outside the guided trial scores. Only compare bits
 * within a single frame. Vendor callbacks may be cached, local or reordered. */
final class Wk2Observations {
    private static final int[] CODES = {195, 196, 197, 227, 353, 354, 369, 388, 397, 398, 490, 524};
    static int[] subscriptions() { return Wk2Layouts.subscriptions(CODES); }
    private final int[] callbacks = new int[CODES.length];
    private final int[] last = new int[CODES.length];
    private Wk2Layouts layouts = new Wk2Layouts();
    private String last33;
    private int frames28, speed, rpm;
    private int frames33, frames524, last524;
    private int shortPanels, checksumHigh;
    private int media, carUi, only354, cooldown, different, frames490, last490;

    void reset() {
        layouts = new Wk2Layouts();
        Arrays.fill(callbacks, 0);
        last33 = null;
        frames28 = frames33 = frames524 = 0;
        shortPanels = checksumHigh = 0;
        media = carUi = only354 = cooldown = different = frames490 = 0;
    }

    void boundary() { layouts.boundary(); }

    void callback(long time, int code, int value) {
        layouts.callback(time, code, value);
        int max;
        switch (code) {
            case 197: max = 0xFFFFFF; break;
            case 195: case 196: case 369: case 388: max = 65535; break;
            case 490: max = 255; break;
            default: max = 1;
        }
        if (code == 227) {
            if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) return;
        } else if (value < 0 || value > max) {
            return;
        }
        int i = Arrays.binarySearch(CODES, code);
        if (i < 0) return;
        callbacks[i]++;
        last[i] = value;
    }

    static boolean has524(byte[] f) {
        return f.length >= 8 && f[1] == 0x40 && f[3] == 0x70;
    }

    // DecoderStream or DecoderAnalysis already verified length and checksum.
    void frame(long time, byte[] f) {
        layouts.frame(time, f);
        if (f.length == 8 && f[1] == 0x28) {
            frames28++;
            speed = Wk2Motion.littleEndian(f, 3);
            rpm = Wk2Motion.littleEndian(f, 5);
        } else if (Decoder33.complete(f)) {
            frames33++;
            last33 = Decoder33.raw374(f);
        } else if (f.length == 7 && f[1] == 0x40 && f[3] == 0x70) {
            // 2026 k0.rc reads command+5 without checking for P3.
            // Here that byte is the checksum. Never count it as a 524 field.
            shortPanels++;
            checksumHigh += (f[6] & 255) >> 7;
        } else if (has524(f)) {
            frames524++;
            last524 = (f[6] & 255) >> 7;
        } else if (f[1] == 0x42 && f.length >= 7) {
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
        if (frames28 > 0) s.append("\n28 · Frames ").append(frames28)
                .append(" · Last raw speed (369/1031) ").append(speed)
                .append(" · RPM (1032) ").append(rpm)
                .append("\nVendor G-force screen · 369 in km/h · scale unverified on vehicle");
        if (frames33 > 0) s.append("\n33 · Frames ").append(frames33).append(" · Last ").append(last33)
                .append(" · WK2 units unknown");
        if (shortPanels > 0) s.append("\n40 70 · Frames missing P3 · ").append(shortPanels)
                .append(" · Checksum bit 7 set in ").append(checksumHigh)
                .append(" · 2026 FYT may report the checksum bit as SYU 524");
        if (frames524 > 0) s.append("\n40 70 · Frames with P3 ").append(frames524)
                .append(" · Last 524=").append(last524).append(" · ").append(Wk2Settings.panel524(last524));
        if (media > 0) s.append("\n42 · Car UI condition (353 or 354) ").append(carUi).append('/').append(media)
                .append(" · 354 alone ").append(only354);
        if (cooldown > 0) s.append("\n59 · Shared Hood Ajar indicator · 397 and 398 differ in ")
                .append(different).append('/').append(cooldown).append(" frames");
        if (frames490 > 0 || callbacks[Arrays.binarySearch(CODES, 490)] > 0) {
            s.append("\n4C · Frames ").append(frames490);
            if (frames490 > 0) s.append(" · Last P0 ").append(last490);
            s.append(" · SYU 490 can be generated locally. WK2 meaning unverified.");
        }
        for (int i = 0; i < CODES.length; i++) {
            if (callbacks[i] == 0) continue;
            s.append("\nSYU ").append(CODES[i]).append(" · Callbacks ").append(callbacks[i])
                    .append(" · Last ").append(last[i]);
            if (CODES[i] == 227) s.append(" · ").append(Wk2Telemetry.steering227(last[i]));
            if (CODES[i] == 388) s.append(" · Race cooldown ambient ").append(Wk2Telemetry.ambient388(last[i]));
            if (CODES[i] == 369) s.append(" km/h (vendor display)");
        }
        return s.append(layouts.summary()).toString();
    }
}

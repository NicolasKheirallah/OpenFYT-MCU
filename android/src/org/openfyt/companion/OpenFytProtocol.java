package org.openfyt.companion;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Wire codec for FYT 88 55 frames and OpenFYT 0xF0-0xF4 extension payloads.
 * See docs/protocol.md.
 */
public final class OpenFytProtocol {
    public static final int POLICY_SIZE = 24;
    public static final int POLICY_GAMMA = 1;
    public static final int POLICY_CRANK_MUTE = 2;
    public static final int POLICY_HW_RECOVERY = 4;
    public static final int POLICY_BUS_CHECK = 8;
    public static final int POLICY_AMP_ALWAYS_ON = 16;
    public static final int POLICY_REV_MUTE = 32;

    public static final String[] STORAGE_NAMES = {
        "empty", "ok", "failed", "other version kept", "imported from stock"
    };
    public static final String[] RESET_CAUSES = {
        "none", "power", "watchdog", "software", "unknown"
    };
    public static final String[] POWER_STATES = {
        "OFF", "SUPPLY", "HOST", "RUN", "ASK", "CONFIRM", "SETTLE", "SUSPEND", "SLEEP", "DEEP", "WAKE"
    };
    public static final String[] EVENT_NAMES = {
        "NONE", "BOOT", "ACC_ON", "ACC_OFF", "LOW_VOLT", "SLEEP", "WAKE",
        "HOST_RESTART", "FAN_ON", "FAN_OFF", "BOOTLOADER", "BUS_ERR", "CRANK_MUTE",
        "AMP", "MUTE"
    };
    public static final String[] FEATURE_NAMES = {
        "Integrity Check",
        "Trial Mode",
        "Stock Import",
        "Black-Box",
        "Policy (F1)",
        "Thermal Fan",
        "Gamma / Fade",
        "SWC Double-Click",
        "Live Diag (F2)",
        "CAN Totals & Filter"
    };
    public static final String[] MUTE_REASON_NAMES = {
        "host-muted", "temp-mute", "crank-mute", "reverse-mute",
        "amp-warming", "amp-stop/lead", "power/host-down", "unmute-lag"
    };

    public static String decodeMuteReason(int mask) {
        if (mask == 0) return "Unmuted";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MUTE_REASON_NAMES.length; i++) {
            if ((mask & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(MUTE_REASON_NAMES[i]);
            }
        }
        return sb.length() > 0 ? sb.toString() : String.format("0x%02X", mask & 0xFF);
    }

    public static String decodeAmpReason(int arg) {
        if (arg == 0) return "Off (host)";
        if (arg == 1) return "ON";
        if (arg == 2) return "Off (power)";
        return "State " + arg;
    }

    /**
     * Validates cross-field policy invariants matching target/n32g031/app/core.c settings_valid().
     * Returns null when valid, or a human-readable error message.
     */
    public static String validatePolicyValues(int[] raw) {
        if (raw == null || raw.length < 21) return "Incomplete policy array";
        int lo = raw[0] != 0 ? raw[0] : 64;
        int hi = raw[1] != 0 ? raw[1] : 70;
        if (hi < lo) {
            return "Low-voltage recovery (" + hi + ") must be >= shutoff (" + lo + ")";
        }
        if (raw[4] != 0 && raw[5] > raw[4]) {
            return "Fan OFF (" + raw[5] + " °C) must be <= Fan ON (" + raw[4] + " °C)";
        }
        if (raw[8] > 100) return "Night backlight floor must be 0..100%";
        if (raw[15] > 100) return "RGB night dim must be 0..100%";
        if (raw[17] > 50) return "AMP ON delay must be 0..5.0 s";
        if (raw[18] > 50) return "AMP OFF delay must be 0..5.0 s";
        if (raw[19] > 100) return "Temp mute duration must be 0..10.0 s";
        if (raw[20] > 50) return "Key-beep duration must be 0..500 ms";
        return null;
    }

    /**
     * Orders coupled policy writes (low_off/low_on and fan_on_c/fan_off_c) so that no
     * intermediate single-byte F1 01 write violates MCU settings_valid() invariants.
     */
    public static int[][] orderPolicyWrites(int[][] pairs, int[] prevRaw) {
        int[][] out = new int[pairs.length][];
        for (int i = 0; i < pairs.length; i++) out[i] = new int[]{pairs[i][0], pairs[i][1]};
        int oldHi = (prevRaw != null && prevRaw.length > 1 && prevRaw[1] != 0) ? prevRaw[1] : 70;
        int oldFanOn = (prevRaw != null && prevRaw.length > 4) ? prevRaw[4] : 0;

        int idx0 = findOffset(out, 0), idx1 = findOffset(out, 1);
        if (idx0 >= 0 && idx1 >= 0) {
            int newHi = out[idx1][1] != 0 ? out[idx1][1] : 70;
            boolean wantHiFirst = newHi >= oldHi;
            if (wantHiFirst && idx0 < idx1) swap(out, idx0, idx1);
            if (!wantHiFirst && idx1 < idx0) swap(out, idx0, idx1);
        }

        int idx4 = findOffset(out, 4), idx5 = findOffset(out, 5);
        if (idx4 >= 0 && idx5 >= 0) {
            int newFanOn = out[idx4][1];
            // Setting fan_on_c = 0 disables the hysteresis check immediately; otherwise raise fan_on first, lower fan_off first.
            boolean wantOnFirst = (newFanOn == 0) || (newFanOn >= oldFanOn);
            if (wantOnFirst && idx5 < idx4) swap(out, idx4, idx5);
            if (!wantOnFirst && idx4 < idx5) swap(out, idx4, idx5);
        }
        return out;
    }

    private static int findOffset(int[][] pairs, int offset) {
        for (int i = 0; i < pairs.length; i++) if (pairs[i][0] == offset) return i;
        return -1;
    }

    private static void swap(int[][] a, int i, int j) {
        int[] t = a[i];
        a[i] = a[j];
        a[j] = t;
    }

    private OpenFytProtocol() {}

    public static byte[] frame(byte[] payload) {
        int n = payload.length;
        byte[] out = new byte[n + 5];
        out[0] = (byte) 0x88;
        out[1] = (byte) 0x55;
        out[2] = (byte) ((n >> 8) & 0xFF);
        out[3] = (byte) (n & 0xFF);
        int xor = (out[2] & 0xFF) ^ (out[3] & 0xFF);
        for (int i = 0; i < n; i++) {
            out[4 + i] = payload[i];
            xor ^= (payload[i] & 0xFF);
        }
        out[4 + n] = (byte) (xor & 0xFF);
        return out;
    }

    public static final class ParseResult {
        public final List<byte[]> payloads;
        public final byte[] leftover;
        ParseResult(List<byte[]> payloads, byte[] leftover) {
            this.payloads = payloads;
            this.leftover = leftover;
        }
    }

    public static ParseResult parseFrames(byte[] data) {
        List<byte[]> out = new ArrayList<>();
        ByteArrayOutputStream junk = new ByteArrayOutputStream();
        int at = 0;
        while (at < data.length) {
            if (at + 5 <= data.length && (data[at] & 0xFF) == 0x88 && (data[at + 1] & 0xFF) == 0x55) {
                int len = ((data[at + 2] & 0xFF) << 8) | (data[at + 3] & 0xFF);
                int end = at + 5 + len;
                if (len > 0 && len <= 300 && end <= data.length) {
                    int xor = 0;
                    for (int i = at + 2; i < end - 1; i++) xor ^= (data[i] & 0xFF);
                    if ((xor & 0xFF) == (data[end - 1] & 0xFF)) {
                        out.add(Arrays.copyOfRange(data, at + 4, end - 1));
                        at = end;
                        continue;
                    }
                }
            }
            junk.write(data[at++] & 0xFF);
        }
        return new ParseResult(out, junk.toByteArray());
    }

    // --- Command builders ---
    public static byte[] cmdHealth() { return frame(new byte[]{(byte) 0xF0}); }
    public static byte[] cmdPolicyGet() { return frame(new byte[]{(byte) 0xF1, 0}); }
    public static byte[] cmdPolicySet(int offset, int value) {
        return frame(new byte[]{(byte) 0xF1, 1, (byte) offset, (byte) value});
    }
    public static byte[] cmdSocTemp(int celsius) {
        return frame(new byte[]{(byte) 0xF1, 2, (byte) Math.max(0, Math.min(150, celsius))});
    }
    public static byte[] cmdRgb(int r, int g, int b, int nightPct) {
        return frame(new byte[]{(byte) 0xF1, 3, (byte) r, (byte) g, (byte) b, (byte) nightPct});
    }
    public static byte[] cmdDiag() { return frame(new byte[]{(byte) 0xF2}); }
    public static byte[] cmdBlackbox() { return frame(new byte[]{(byte) 0xF3}); }
    public static byte[] cmdPolicyReset() { return frame(new byte[]{(byte) 0xF4, 1}); }
    public static byte[] cmdCanClear() { return frame(new byte[]{(byte) 0xF4, 3}); }
    public static byte[] cmdKeepAlive() { return frame(new byte[]{1, (byte) 0xAA, 0x60}); }
    public static byte[] cmdMuteToggle() { return frame(new byte[]{1, 0, 5}); }
    public static byte[] cmdUnmute() { return frame(new byte[]{1, 0, 6}); }
    public static byte[] cmdAmp(boolean on) { return frame(new byte[]{1, 0, (byte) (on ? 0x57 : 0x56)}); }
    public static byte[] cmdAntenna(boolean on) { return frame(new byte[]{1, 0, (byte) (on ? 0x63 : 0x62)}); }
    public static byte[] cmdKeyBeep(boolean enabled) { return frame(new byte[]{1, 0, (byte) (enabled ? 0x54 : 0x53)}); }
    public static byte[] cmdFan(boolean on) { return frame(new byte[]{0x7C, (byte) (on ? 1 : 0)}); }
    public static byte[] cmdBrightness(int percent) {
        return frame(new byte[]{0x0B, 3, (byte) Math.max(0, Math.min(100, percent))});
    }
    public static byte[] cmdGain(int gain) { return frame(new byte[]{0x0B, 5, (byte) Math.max(0, Math.min(3, gain))}); }
    public static byte[] cmdFeatures() { return frame(new byte[]{(byte) 0xF4, 2}); }

    // --- Decoded structures ---
    public static final class HealthReport {
        public final int resetCause, storage, power, boots, faults, stackFree, dropped, badFrames;
        public final long uptimeSeconds;
        public final boolean hasTrial;
        public final int trialState, trialSpent, trialLimit, trialFallbacks;

        public HealthReport(int resetCause, int storage, int power, int boots, int faults, int stackFree,
                            long uptimeSeconds, int dropped, int badFrames,
                            boolean hasTrial, int trialState, int trialSpent, int trialLimit, int trialFallbacks) {
            this.resetCause = resetCause;
            this.storage = storage;
            this.power = power;
            this.boots = boots;
            this.faults = faults;
            this.stackFree = stackFree;
            this.uptimeSeconds = uptimeSeconds;
            this.dropped = dropped;
            this.badFrames = badFrames;
            this.hasTrial = hasTrial;
            this.trialState = trialState;
            this.trialSpent = trialSpent;
            this.trialLimit = trialLimit;
            this.trialFallbacks = trialFallbacks;
        }

        public String trialSummary() {
            if (!hasTrial) return "n/a";
            String base = (trialState & 0x7F) == 1
                    ? "confirmed"
                    : String.format("on trial (%d/%d slices, %d hand-overs)", trialSpent, trialLimit, trialFallbacks);
            return (trialState & 0x80) != 0 ? base + " [not stored]" : base;
        }
    }

    public static HealthReport decodeHealth(byte[] p) {
        if (p == null || p.length < 19 || (p[0] & 0xFF) != 0xF0 || (p[1] & 0xFF) != 1) return null;
        boolean hasTrial = p.length >= 23;
        return new HealthReport(
                p[2] & 0xFF, p[3] & 0xFF, p[4] & 0xFF,
                u16(p, 5), u16(p, 7), u16(p, 9), u32(p, 11), u16(p, 15), u16(p, 17),
                hasTrial,
                hasTrial ? (p[19] & 0xFF) : 0,
                hasTrial ? (p[20] & 0xFF) : 0,
                hasTrial ? (p[21] & 0xFF) : 0,
                hasTrial ? (p[22] & 0xFF) : 0);
    }

    public static final class Policy {
        public final int[] raw = new int[POLICY_SIZE];

        public static Policy defaults() {
            Policy pol = new Policy();
            pol.raw[12] = 255;
            pol.raw[13] = 255;
            pol.raw[14] = 255;
            return pol;
        }

        public static Policy decode(byte[] p) {
            if (p == null || p.length < 2 + POLICY_SIZE || (p[0] & 0xFF) != 0xF1 || (p[1] & 0xFF) != 0) return null;
            Policy pol = new Policy();
            for (int i = 0; i < POLICY_SIZE; i++) pol.raw[i] = p[2 + i] & 0xFF;
            return pol;
        }
    }

    public static final class DiagSnapshot {
        public final int supply, light, panel0, panel1, knob;
        public final int[] steering = new int[6];
        public final int digIn, digOut, backlight, socTemp, busErrors;
        public final boolean hasCanStats;
        public final int busRxBytes, busTxBytes, busOre, busFe, busNe, busOvf, baud;
        public final boolean hasCanTotals, canTxPin, hasAudioDiag;
        public final long canRx, canQueued, canSent;
        public final int canRxDropped, canTxDropped, canDamaged, gain, muteReason;

        DiagSnapshot(byte[] p) {
            supply = p[2] & 0xFF;
            light = p[3] & 0xFF;
            panel0 = p[4] & 0xFF;
            panel1 = p[5] & 0xFF;
            knob = p[6] & 0xFF;
            for (int i = 0; i < 6; i++) steering[i] = p[7 + i] & 0xFF;
            digIn = p[13] & 0xFF;
            digOut = p[14] & 0xFF;
            backlight = p[15] & 0xFF;
            socTemp = p[16] & 0xFF;
            busErrors = u16(p, 17);
            hasCanStats = p.length >= 29;
            busRxBytes = hasCanStats ? u16(p, 19) : 0;
            busTxBytes = hasCanStats ? u16(p, 21) : 0;
            busOre = p.length >= 56 ? u16(p, 29) : hasCanStats ? (p[23] & 0xFF) : 0;
            busFe = p.length >= 56 ? u16(p, 31) : hasCanStats ? (p[24] & 0xFF) : 0;
            busNe = p.length >= 56 ? u16(p, 33) : hasCanStats ? (p[25] & 0xFF) : 0;
            busOvf = p.length >= 56 ? u16(p, 35) : hasCanStats ? (p[26] & 0xFF) : 0;
            baud = hasCanStats ? (u16(p, 27) * 100) : 0;
            hasCanTotals = p.length >= 56;
            canRx = hasCanTotals ? u32(p, 37) : 0;
            canQueued = hasCanTotals ? u32(p, 41) : 0;
            canSent = hasCanTotals ? u32(p, 45) : 0;
            canRxDropped = hasCanTotals ? u16(p, 49) : 0;
            canTxDropped = hasCanTotals ? u16(p, 51) : 0;
            canDamaged = hasCanTotals ? u16(p, 53) : 0;
            canTxPin = hasCanTotals && p[55] != 0;
            hasAudioDiag = p.length >= 58;
            gain = hasAudioDiag ? (p[56] & 0xFF) : 0;
            muteReason = hasAudioDiag ? (p[57] & 0xFF) : 0;
        }

        public boolean acc() { return (digIn & 1) != 0; }
        public boolean reverse() { return (digIn & 2) != 0; }
        /** The second audio mute (PA13), set by the host or while power is going. */
        public boolean secondMute() { return (digIn & 8) != 0; }
        public boolean fanOn() { return (digOut & 16) != 0; }
        public boolean unmuted() { return (digOut & 32) != 0; }
        public boolean ampOn() { return (digOut & 64) != 0; }
        public boolean antOn() { return (digOut & 128) != 0; }
    }

    public static DiagSnapshot decodeDiag(byte[] p) {
        if (p == null || p.length < 19 || (p[0] & 0xFF) != 0xF2 || (p[1] & 0xFF) != 1) return null;
        return new DiagSnapshot(p);
    }

    public static final class EventEntry {
        public final int uptimeS, code, arg;
        EventEntry(int uptimeS, int code, int arg) {
            this.uptimeS = uptimeS;
            this.code = code;
            this.arg = arg;
        }
        public String name() {
            return code >= 0 && code < EVENT_NAMES.length ? EVENT_NAMES[code] : ("EVT_" + code);
        }
    }

    public static final class BlackboxLog {
        public final long faultPc, faultLr;
        public final int busErrors;
        public final List<EventEntry> events;
        BlackboxLog(long faultPc, long faultLr, int busErrors, List<EventEntry> events) {
            this.faultPc = faultPc;
            this.faultLr = faultLr;
            this.busErrors = busErrors;
            this.events = events;
        }
    }

    public static BlackboxLog decodeBlackbox(byte[] p) {
        if (p == null || p.length < 13 || (p[0] & 0xFF) != 0xF3 || (p[1] & 0xFF) != 1) return null;
        long pc = u32(p, 2);
        long lr = u32(p, 6);
        int busErr = u16(p, 10);
        int count = p[12] & 0xFF;
        List<EventEntry> list = new ArrayList<>();
        for (int i = 0; i < count && 13 + 4 * i + 3 < p.length; i++) {
            int off = 13 + 4 * i;
            list.add(new EventEntry(u16(p, off), p[off + 2] & 0xFF, p[off + 3] & 0xFF));
        }
        return new BlackboxLog(pc, lr, busErr, list);
    }

    public static final class FeatureInfo {
        public final long mask;
        public final String version;
        FeatureInfo(long mask, String version) {
            this.mask = mask;
            this.version = version;
        }
    }

    public static FeatureInfo decodeFeatures(byte[] p) {
        if (p == null || p.length < 6 || (p[0] & 0xFF) != 0xF4 || (p[1] & 0xFF) != 2) return null;
        long mask = u32(p, 2);
        String ver = new String(Arrays.copyOfRange(p, 6, p.length), StandardCharsets.US_ASCII);
        return new FeatureInfo(mask, ver);
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }
}

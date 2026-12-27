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
    public static final int POLICY_DBL_DELAY = 64;

    public static final String[] STORAGE_NAMES = {
        "empty", "ok", "failed", "other version kept", "imported from stock", "set by the image"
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
        "AMP", "MUTE", "OVERTEMP", "BUS_LOST", "BUS_BAUD", "BUS_DROP", "BUS_BAD"
    };
    public static final String[] CAN_PROFILES = {
        "Auto", "2E (Raise/XP)", "5A A5 (Hiworld)", "AA 55 [len,type]", "AA 55 [type,len]",
        "55 AA [len,type]", "55 AA [type,len]", "FD/FC/FE", "Raw", "SLCAN",
        "A5 5A (Rev Hiworld)", "STX..ETX (02..03)", "BinCAN-FD"
    };
    public static final String[] CAN_UART_MODES = { "8N1", "8E1", "8O1", "8N2" };
    public static final String[] BUS_ERR_CLASSES = { "OVF", "ORE", "FE", "NE" };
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
        "CAN Totals & Filter",
        "Batch Policy & NACK",
        "Explicit User Mute",
        "Wide Black-Box & Overtemp",
        "Bench Confirm & Status",
        "SWC Macros & Raw Dump",
        "Bus Checksum & Failsafe",
        "Extended Audio Diag",
        "PVD Gate & Wear Stats",
        "CAN Status, Tap & Auto-Baud (F5)",
        "CAN Profiles & Auto-ACK",
        "Host Vehicle Bridge (F1 06)",
        "CAN Rules & Traffic Shaping",
        "Audio Options & Trace",
        "Intelligent Power Management (F6)"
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

    public static String decodeBusErrArg(int arg) {
        int cls = (arg >> 6) & 3;
        int cnt = arg & 0x3F;
        return BUS_ERR_CLASSES[cls] + " ×" + cnt;
    }

    public static String decodeBusDropArg(int arg) {
        boolean tx = (arg & 0x80) != 0;
        int cnt = arg & 0x7F;
        return (tx ? "TX" : "RX") + " drop ×" + cnt;
    }

    /** Best-effort human-readable decode of a CAN-box payload (Raise 2E, Hiworld 5A A5, AA 55, 55 AA, ACKs). */
    public static String decodeCanFrame(byte[] d) {
        if (d == null || d.length == 0) return "";
        int b0 = d[0] & 0xFF;
        if (d.length == 1) {
            if (b0 == 0xFF) return "ACK (FF)";
            if (b0 == 0xF0) return "NACK CRC (F0)";
            if (b0 == 0xF3) return "NACK BUSY (F3)";
            if (b0 == 0xFC || b0 == 0xF1 || b0 == 0xF2) return String.format("NACK (%02X)", b0);
        }
        if (d.length >= 4 && b0 == 0x2E && ((d[2] & 0xFF) + 4 == d.length)) {
            int sum = 0;
            for (int i = 1; i < d.length - 1; i++) sum = (sum + (d[i] & 0xFF)) & 0xFF;
            boolean ok = (d[d.length - 1] & 0xFF) == ((~sum) & 0xFF);
            return String.format("2E type=0x%02X len=%d [%s] %s",
                    d[1] & 0xFF, d[2] & 0xFF, hexRange(d, 3, d.length - 1), ok ? "CRC OK" : "CRC BAD");
        }
        if (d.length >= 5) {
            int b1 = d[1] & 0xFF;
            if ((b0 == 0x5A && b1 == 0xA5) || (b0 == 0xA5 && b1 == 0x5A)
                    || (b0 == 0xAA && b1 == 0x55) || (b0 == 0x55 && b1 == 0xAA)) {
                String hdr = String.format("%02X%02X", b0, b1);
                int sum = 0, xr = 0;
                for (int i = 2; i < d.length - 1; i++) {
                    int v = d[i] & 0xFF;
                    sum = (sum + v) & 0xFF;
                    xr ^= v;
                }
                int chk = d[d.length - 1] & 0xFF;
                boolean ok = chk == ((sum - 1) & 0xFF) || chk == sum || chk == xr || chk == ((~sum) & 0xFF);
                if ((d[2] & 0xFF) + 5 == d.length) {
                    return String.format("%s type=0x%02X len=%d [%s] %s",
                            hdr, d[3] & 0xFF, d[2] & 0xFF, hexRange(d, 4, d.length - 1), ok ? "CRC OK" : "CRC BAD");
                }
                if ((d[3] & 0xFF) + 5 == d.length) {
                    return String.format("%s[TL] type=0x%02X len=%d [%s] %s",
                            hdr, d[2] & 0xFF, d[3] & 0xFF, hexRange(d, 4, d.length - 1), ok ? "CRC OK" : "CRC BAD");
                }
            }
        }
        if (d.length >= 4 && b0 >= 0xFC) {
            int lenByte = d[1] & 0xFF;
            if (lenByte + 1 == d.length) {
                int sum = 0, xr = 0;
                for (int i = 1; i < d.length - 1; i++) {
                    int v = d[i] & 0xFF;
                    sum = (sum + v) & 0xFF;
                    xr ^= v;
                }
                int chk = d[d.length - 1] & 0xFF;
                boolean ok = chk == ((sum - 1) & 0xFF) || chk == sum || chk == xr || chk == ((~sum) & 0xFF);
                return String.format("%02X type=0x%02X len=%d [%s] %s",
                        b0, d[2] & 0xFF, d.length - 4, hexRange(d, 3, d.length - 1), ok ? "CRC OK" : "CRC BAD");
            }
            if (lenByte >= 3 && lenByte + 2 == d.length) {
                int s1 = 0;
                for (int i = 1; i < lenByte; i++) s1 = (s1 + (d[i] & 0xFF)) & 0xFFFF;
                int s0 = (s1 + b0) & 0xFFFF;
                int got = ((d[lenByte] & 0xFF) << 8) | (d[lenByte + 1] & 0xFF);
                boolean ok = got == s1 || got == s0;
                return String.format("%02X16 type=0x%02X len=%d [%s] %s",
                        b0, d[2] & 0xFF, d.length - 5, hexRange(d, 3, lenByte), ok ? "CRC16 OK" : "CRC16 BAD");
            }
        }
        if (d.length >= 9 && b0 == 0xAA && (d[1] & 0xFF) == 0xFD) {
            int dlc = d[7] & 0xFF;
            if (dlc <= 64 && dlc + 9 == d.length) {
                int fl = d[2] & 0xFF;
                long id = u32(d, 3);
                boolean ext = (fl & 1) != 0 || id > 0x7FF;
                boolean rtr = (fl & 2) != 0;
                boolean fd = (fl & 4) != 0 || dlc > 8;
                boolean ok = (d[d.length - 1] & 0xFF) == crc8Smbus(d, 2, d.length - 3);
                return String.format("%s id=0x%0" + (ext ? "8" : "3") + "X%s dlc=%d [%s] %s",
                        fd ? "BinCAN-FD" : "BinCAN", id, rtr ? " RTR" : "", dlc,
                        hexRange(d, 8, 8 + dlc), ok ? "CRC8 OK" : "CRC8 BAD");
            }
        }
        if (d.length >= 3 && b0 == 0x02 && (d[d.length - 1] & 0xFF) == 0x03) {
            return String.format("STX type=0x%02X [%s]", d[1] & 0xFF, hexRange(d, 2, d.length - 1));
        }
        if (d.length >= 6 && (d[d.length - 1] & 0xFF) == '\r'
                && (b0 == 't' || b0 == 'T' || b0 == 'r' || b0 == 'R')) {
            return "SLCAN " + new String(d, 0, d.length - 1, java.nio.charset.StandardCharsets.US_ASCII);
        }
        return hexRange(d, 0, d.length);
    }

    public static int crc8Smbus(byte[] d, int off, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= d[off + i] & 0xFF;
            for (int b = 0; b < 8; b++) {
                crc = ((crc & 0x80) != 0 ? ((crc << 1) ^ 0x07) : (crc << 1)) & 0xFF;
            }
        }
        return crc;
    }

    private static String hexRange(byte[] d, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append(' ');
            sb.append(String.format("%02X", d[i] & 0xFF));
        }
        return sb.toString();
    }

    /**
     * Validates cross-field policy invariants matching target/n32g031/app/core.c settings_valid().
     * Returns null when valid, or a human-readable error message.
     */
    public static String validatePolicyValues(int[] raw) {
        return validatePolicyValues(raw, 0);
    }

    /**
     * Validates cross-field policy invariants matching target/n32g031/app/core.c settings_valid(),
     * including the coupled F6 power low_hyst_adc limit when active.
     */
    public static String validatePolicyValues(int[] raw, int powerLowHystAdc) {
        if (raw == null || raw.length < 21) return "Incomplete policy array";
        for (int v : raw) if (v < 0 || v > 255) return "Expected unsigned bytes";
        if (raw[0] > 105 || raw[1] > 115 || raw[2] > 100 || raw[3] > 120 || raw[4] > 120 || raw[5] > 120
                || raw[9] > 50 || raw[10] > 100 || raw[11] > 50 || raw[16] > 127
                || (raw.length >= 24 && (raw[21] > 4 || raw[23] > 150))) return "Value outside firmware limits";
        int lo = raw[0] != 0 ? raw[0] : 64;
        int hi = raw[1] != 0 ? raw[1] : 70;
        if (hi <= lo) {
            return "Low-voltage recovery (" + hi + ") must be > shutoff (" + lo + ")";
        }
        if (powerLowHystAdc > 0 && lo + powerLowHystAdc > 140) {
            return "Low-voltage shutoff (" + lo + ") + F6 hysteresis (" + powerLowHystAdc + ") exceeds 140 ADC";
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
        int keep = -1;   // First byte, within junk, of a frame that may still be arriving.
        while (at < data.length) {
            if (keep < 0 && (data[at] & 0xFF) == 0x88 && (at + 1 >= data.length || (data[at + 1] & 0xFF) == 0x55)) {
                int need = at + 4 > data.length ? data.length - at + 1
                        : 5 + (((data[at + 2] & 0xFF) << 8) | (data[at + 3] & 0xFF));
                if (need <= 305 && at + need > data.length) keep = junk.size();
            }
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
        byte[] rest = junk.toByteArray();
        return new ParseResult(out, keep < 0 ? new byte[0] : Arrays.copyOfRange(rest, keep, rest.length));
    }

    // --- Command builders ---
    public static byte[] cmdApply(int[] values) {
        if (values == null || values.length != POLICY_SIZE || validatePolicyValues(values) != null)
            throw new IllegalArgumentException("Invalid policy");
        byte[] payload = new byte[2 + POLICY_SIZE];
        payload[0] = (byte) 0xF1;
        payload[1] = 4;
        for (int i = 0; i < POLICY_SIZE; ++i) payload[i + 2] = (byte) values[i];
        return frame(payload);
    }

    /** About 11 V: enough margin for a flash write (12 V reads about 136). */
    public static final int FLASH_SUPPLY_MIN = 125;

    public static boolean canFlash(DiagSnapshot d, long ageMs) {
        return d != null && ageMs >= 0 && ageMs < 5000 && d.acc() && d.supply >= FLASH_SUPPLY_MIN;
    }

    public static byte[] cmdStatus() { return frame(new byte[]{(byte) 0xF4, 5}); }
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
    public static byte[] cmdBlackbox() { return frame(new byte[]{(byte) 0xF3, 2}); }
    public static byte[] cmdPolicyReset() { return frame(new byte[]{(byte) 0xF4, 1}); }
    public static byte[] cmdCanClear() { return frame(new byte[]{(byte) 0xF4, 3}); }
    public static byte[] cmdKeepAlive() { return frame(new byte[]{1, (byte) 0xAA, 0x60}); }
    public static byte[] cmdUserMute(boolean muted) {
        return frame(new byte[]{(byte) 0xF1, 5, (byte) (muted ? 1 : 0)});
    }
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
    public static byte[] cmdCanStatus() { return frame(new byte[]{(byte) 0xF5, 0}); }
    public static byte[] cmdCanConfigGet() { return frame(new byte[]{(byte) 0xF5, 3, 0}); }
    public static byte[] cmdCanRulesGet() { return frame(new byte[]{(byte) 0xF5, 3, 1}); }
    public static byte[] cmdCanFiltersGet() { return frame(new byte[]{(byte) 0xF5, 3, 2}); }
    public static byte[] cmdBenchConfirm(long imageId) {
        return frame(new byte[]{(byte) 0xF4, 4,
                (byte) ((imageId >> 24) & 0xFF), (byte) ((imageId >> 16) & 0xFF),
                (byte) ((imageId >> 8) & 0xFF), (byte) (imageId & 0xFF)});
    }
    public static byte[] cmdRawSettings() { return frame(new byte[]{(byte) 0xF4, 8}); }
    public static byte[] cmdCanTap(int mask) { return frame(new byte[]{(byte) 0xF5, 1, (byte) (mask & 3)}); }
    public static byte[] cmdCanInject(boolean tx, byte[] data) {
        byte[] p = new byte[3 + data.length];
        p[0] = (byte) 0xF5; p[1] = 2; p[2] = (byte) (tx ? 1 : 0);
        System.arraycopy(data, 0, p, 3, data.length);
        return frame(p);
    }
    public static byte[] cmdCanConfigSet(int profile, int uartMode, int autoAckMs, int flags, int silentS, int stuckKeyDs) {
        return frame(new byte[]{(byte) 0xF5, 4, (byte) profile, (byte) uartMode, (byte) autoAckMs,
                (byte) flags, (byte) silentS, (byte) stuckKeyDs, 0, 0});
    }
    public static byte[] cmdCanReset() { return frame(new byte[]{(byte) 0xF5, 7}); }
    public static byte[] cmdCanAutoBaud(boolean start) { return frame(new byte[]{(byte) 0xF5, 8, (byte) (start ? 1 : 0)}); }
    public static byte[] cmdCanLoopback() { return frame(new byte[]{(byte) 0xF5, 9}); }
    public static byte[] cmdCanFilterSet(int slot, int type, int action, int intervalDs) {
        return frame(new byte[]{(byte) 0xF5, 5, (byte) slot, (byte) type, (byte) action, (byte) intervalDs, 0});
    }
    public static byte[] cmdCanRuleSet(int slot, int profile, int type, int offset, int mask, int match, int target, int arg, int flags) {
        return frame(new byte[]{(byte) 0xF5, 6, (byte) slot, (byte) profile, (byte) type,
                (byte) offset, (byte) mask, (byte) match, (byte) target, (byte) arg, (byte) flags});
    }
    public static byte[] cmdCanBaud(int baud) {
        return frame(new byte[]{0x67, (byte) ((baud >> 16) & 0xFF), (byte) ((baud >> 8) & 0xFF), (byte) (baud & 0xFF)});
    }
    public static byte[] cmdCanProtocol(int hi, int lo) { return frame(new byte[]{0x61, (byte) hi, (byte) lo}); }
    public static byte[] cmdVehicleState(int flags, int speedKmh, int illumPct) {
        return frame(new byte[]{(byte) 0xF1, 6, (byte) flags, (byte) speedKmh, (byte) illumPct});
    }
    public static byte[] cmdMacrosGet() { return frame(new byte[]{(byte) 0xF4, 6}); }
    public static byte[] cmdMacroSet(int slot, int key, int trigger, int action, int arg) {
        return frame(new byte[]{(byte) 0xF4, 7, (byte) slot, (byte) key, (byte) trigger, (byte) action, (byte) arg});
    }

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
                    : String.format("%s (%d/%d slices, %d hand-overs)",
                            (trialState & 0x7F) == 2 ? "retrying" : "on trial", trialSpent, trialLimit, trialFallbacks);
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

        public final boolean extendedAudio;
        public final int audioFlags, ampState, source, call, ampRemainingMs, pa13RemainingMs, pa13Cause, settingsState;
        /** The gain in use, which can differ from the one set, or -1. Bits: gain, source, after reverse, buzzer. */
        public final int gainNow, muteMore;
        static final String[] AMP = {"off", "pending", "warming", "on", "stopping", "inhibited"};
        static final String[] PA13 = {"clear", "debug", "power/dip", "host", "startup",
                "temporary", "source", "pulse", "reverse", "dip recovery"};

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
            extendedAudio = p.length >= 68;
            audioFlags = extendedAudio ? p[58] & 255 : 0;
            ampState = extendedAudio ? p[59] & 255 : -1;
            source = extendedAudio ? p[60] & 255 : -1;
            call = extendedAudio ? p[61] & 255 : -1;
            ampRemainingMs = extendedAudio ? u16(p, 62) : -1;
            pa13RemainingMs = extendedAudio ? u16(p, 64) : -1;
            pa13Cause = extendedAudio ? p[66] & 255 : -1;
            settingsState = extendedAudio ? p[67] & 255 : -1;
            gainNow = p.length >= 70 ? p[68] & 255 : -1;
            muteMore = p.length >= 70 ? p[69] & 255 : 0;
        }

        public boolean userMuted() { return (audioFlags & 1) != 0; }
        public boolean beepEnabled() { return (audioFlags & 16) != 0; }
        public boolean ampRequested() { return (audioFlags & 32) != 0; }

        public String gates() {
            String pb6 = unmuted() ? "open" : "muted";
            if (hasAudioDiag && muteReason != 0) {
                String reason = decodeMuteReason(muteReason);
                if (extendedAudio && (muteReason & 1) != 0) {
                    String intent = userMuted() ? "user" : "";
                    if ((audioFlags & 2) != 0) intent += (intent.isEmpty() ? "" : " + ") + "waiting for host";
                    if (!intent.isEmpty()) reason = reason.replace("host-muted", intent);
                }
                pb6 += " (" + reason + ")";
            }
            String pa13 = secondMute() ? "muted" : "unknown";
            if (extendedAudio) {
                if ((audioFlags & 4) != 0) pa13 = "released";
                else if (!secondMute()) pa13 = "open";
                if (pa13Cause != 0) pa13 += " (" + (pa13Cause < PA13.length ? PA13[pa13Cause] : pa13Cause) + ")";
                if ((audioFlags & 8) != 0 && pa13Cause != 3) pa13 += " · host silence";
                if (pa13RemainingMs > 0) pa13 += " · " + pa13RemainingMs + " ms";
            }
            return "PB6 " + pb6 + " · PA13 " + pa13;
        }

        public String amplifier() {
            String pin = (audioFlags & 128) != 0 ? "released" : ampOn() ? "high" : extendedAudio ? "low" : "low or released";
            String text = "PB13 " + pin;
            if (extendedAudio) {
                text += " · " + (ampState < AMP.length ? AMP[ampState] : "unknown");
                if (ampRemainingMs > 0) text += " · " + ampRemainingMs + " ms";
                if ((audioFlags & 64) != 0) text += " · explicit off";
            }
            return text;
        }

        public String storageStatus() {
            return settingsState == 2 ? "Save failed" : settingsState == 1 ? "Save pending"
                    : settingsState == 0 ? "No pending save" : "Flash unverified";
        }

        public boolean acc() { return (digIn & 1) != 0; }
        public boolean handbrake() { return (digIn & 4) != 0; }
        public boolean supplyHeld() { return (digOut & 1) != 0; }
        public boolean hostPowered() { return (digOut & 2) != 0; }
        public boolean panelOn() { return (digOut & 4) != 0; }
        public boolean accOut() { return (digOut & 8) != 0; }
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
        // Reject partial extensions rather than accidentally offering the legacy toggle.
        if (p.length != 19 && p.length != 29 && p.length != 56 && p.length != 58 && p.length != 68 && p.length < 70) return null;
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
        if (p == null || p.length < 13 || (p[0] & 0xFF) != 0xF3 || (p[1] != 1 && p[1] != 2)) return null;
        long pc = u32(p, 2);
        long lr = u32(p, 6);
        int busErr = u16(p, 10);
        int count = p[12] & 0xFF;
        List<EventEntry> list = new ArrayList<>();
        int stride = p[1] == 2 ? 6 : 4;
        if (p.length != 13 + stride * count) return null;
        for (int i = 0; i < count; i++) {
            int off = 13 + stride * i;
            int seconds = stride == 6 ? (int) u32(p, off) : u16(p, off);
            list.add(new EventEntry(seconds, p[off + stride - 2] & 255, p[off + stride - 1] & 255));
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

    public static final class CanStatus {
        public final int protoHi, protoLo, canOpt, cfgProfile, detProfile, uartMode, autoAckMs, canFlags, statusFlags;
        public final long hwBaud, reqBaud, rxFrames, txFrames;
        public final boolean baudHold;
        public final int autoAcks, rxDroppedBytes, txSwdDropped, dedupDropped, filteredDropped;
        public final int dmaHwm, txHwm, lastRxAgeMs, lastValidAgeMs, lastFrameLen;
        public final byte[] lastFrame;

        CanStatus(byte[] p) {
            protoHi = p[2] & 0xFF; protoLo = p[3] & 0xFF; canOpt = p[4] & 0xFF;
            hwBaud = u32(p, 5); reqBaud = u32(p, 9); baudHold = p[13] != 0;
            cfgProfile = p[14] & 0xFF; detProfile = p[15] & 0xFF; uartMode = p[16] & 0xFF;
            autoAckMs = p[17] & 0xFF; canFlags = p[18] & 0xFF; statusFlags = p[19] & 0xFF;
            rxFrames = u32(p, 20); txFrames = u32(p, 24);
            autoAcks = u16(p, 28); rxDroppedBytes = u16(p, 30); txSwdDropped = u16(p, 32);
            dedupDropped = u16(p, 34); filteredDropped = u16(p, 36);
            dmaHwm = u16(p, 38); txHwm = u16(p, 40);
            lastRxAgeMs = u16(p, 42); lastValidAgeMs = u16(p, 44);
            lastFrameLen = p[46] & 0xFF;
            lastFrame = Arrays.copyOfRange(p, 47, 55);
        }

        public boolean baudMismatch() { return (statusFlags & 1) != 0; }
        public boolean busLost() { return (statusFlags & 2) != 0; }
        public boolean tapActive() { return (statusFlags & 4) != 0; }
        public boolean vehValid() { return (statusFlags & 8) != 0; }
        public boolean vehMoving() { return (statusFlags & 16) != 0; }
        public boolean vehReverse() { return (statusFlags & 32) != 0; }
        public boolean vehNight() { return (statusFlags & 64) != 0; }
        public boolean vehDoor() { return (statusFlags & 128) != 0; }
    }

    public static CanStatus decodeCanStatus(byte[] p) {
        if (p == null || p.length < 56 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 0) return null;
        return new CanStatus(p);
    }

    /** Computed state for the Dashboard CAN tile (pure JVM so CompanionTests can cover every state). */
    public static final class CanTileState {
        public static final int SEVERITY_NEUTRAL = 0;
        public static final int SEVERITY_OK = 1;
        public static final int SEVERITY_WARN = 2;
        public final String value, chipLabel, subtitle;
        public final int severity;

        public CanTileState(String value, String chipLabel, String subtitle, int severity) {
            this.value = value;
            this.chipLabel = chipLabel;
            this.subtitle = subtitle;
            this.severity = severity;
        }
    }

    public static CanTileState canTileState(DiagSnapshot d, CanStatus s) {
        if (d == null) {
            return new CanTileState("—", "Idle", "Baud rate · RX/TX totals · serial error & drop counters",
                    CanTileState.SEVERITY_NEUTRAL);
        }
        if (!d.hasCanStats) {
            boolean warn = d.busErrors > 0;
            return new CanTileState(
                    d.busErrors + " err",
                    warn ? (d.busErrors + " err") : "Idle",
                    "UART2 bus counters active",
                    warn ? CanTileState.SEVERITY_WARN : CanTileState.SEVERITY_NEUTRAL);
        }
        long activeBaud = (s != null && s.hwBaud > 0) ? s.hwBaud : d.baud;
        String value = String.format(java.util.Locale.US, "%d bps", activeBaud);
        int dropped = d.canRxDropped + d.canTxDropped + (s != null ? s.txSwdDropped : 0);
        long rxBytes = d.hasCanTotals ? d.canRx : d.busRxBytes;
        long txBytes = d.hasCanTotals ? d.canSent : d.busTxBytes;
        boolean hasFault = d.busErrors > 0 || d.busOvf > 0 || dropped > 0 || d.canDamaged > 0;

        String chip;
        int sev;
        if (s != null && s.baudMismatch()) {
            chip = "Baud mismatch";
            sev = CanTileState.SEVERITY_WARN;
        } else if (s != null && s.busLost()) {
            chip = "Box silent";
            sev = CanTileState.SEVERITY_WARN;
        } else if (hasFault) {
            List<String> parts = new ArrayList<>();
            if (d.busErrors > 0) parts.add(d.busErrors + " err");
            if (d.busOvf > 0) parts.add(d.busOvf + " ovf");
            if (dropped > 0) parts.add(dropped + " drop");
            if (d.canDamaged > 0) parts.add(d.canDamaged + " bad");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(parts.get(i));
            }
            chip = sb.toString();
            sev = CanTileState.SEVERITY_WARN;
        } else if (d.hasCanTotals && !d.canTxPin && d.canQueued > 0) {
            chip = "TX pin off";
            sev = CanTileState.SEVERITY_WARN;
        } else if (rxBytes == 0 && (s == null || s.rxFrames == 0)) {
            chip = "No data";
            sev = CanTileState.SEVERITY_NEUTRAL;
        } else if (d.hasCanTotals && d.canRx > 0 && d.canQueued == 0) {
            chip = "Android silent";
            sev = CanTileState.SEVERITY_WARN;
        } else {
            chip = "Active";
            sev = CanTileState.SEVERITY_OK;
        }

        StringBuilder sub = new StringBuilder();
        if (d.hasCanTotals) {
            sub.append(String.format(java.util.Locale.US, "RX %.1f KB · TX %.1f KB · TX pin %s",
                    rxBytes / 1024f, txBytes / 1024f, d.canTxPin ? "ON" : "OFF"));
        } else {
            sub.append(String.format(java.util.Locale.US, "RX %d B · TX %d B", rxBytes, txBytes));
        }
        if (hasFault) {
            sub.append(String.format(java.util.Locale.US, " · err %d · ovf %d · drop %d · bad %d",
                    d.busErrors, d.busOvf, dropped, d.canDamaged));
        }
        return new CanTileState(value, chip, sub.toString(), sev);
    }

    public static final class CanConfigHeader {
        public final int profile, uartMode, autoAckMs, flags, silentS, stuckKeyDs;
        CanConfigHeader(byte[] p) {
            profile = p[3] & 0xFF;
            uartMode = p[4] & 0xFF;
            autoAckMs = p[5] & 0xFF;
            flags = p[6] & 0xFF;
            silentS = p[7] & 0xFF;
            stuckKeyDs = p[8] & 0xFF;
        }
    }

    public static CanConfigHeader decodeCanConfigHeader(byte[] p) {
        if (p == null || p.length < 11 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 3 || (p[2] & 0xFF) != 0) return null;
        return new CanConfigHeader(p);
    }

    public static final String[] CAN_FILTER_ACTIONS = {"off", "priority", "dedup", "drop"};
    public static final String[] CAN_RULE_TARGETS = {"off", "reverse", "illum", "handbrake", "door_driver", "swc_macro", "pdc_boot"};

    public static final class CanFilterEntry {
        public final int slot, type, action, intervalDs;
        CanFilterEntry(int slot, int type, int action, int intervalDs) {
            this.slot = slot; this.type = type; this.action = action; this.intervalDs = intervalDs;
        }
        public boolean active() { return action != 0; }
        public String describe() {
            if (action == 0) return "Slot " + slot + ": empty";
            String act = action >= 0 && action < CAN_FILTER_ACTIONS.length ? CAN_FILTER_ACTIONS[action] : String.valueOf(action);
            return String.format(java.util.Locale.US, "Slot %d: type 0x%02X -> %s (iv %d ds)", slot, type, act, intervalDs);
        }
    }

    public static List<CanFilterEntry> decodeCanFilters(byte[] p) {
        if (p == null || p.length < 35 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 3 || (p[2] & 0xFF) != 2) return null;
        List<CanFilterEntry> out = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            int off = 3 + i * 4;
            out.add(new CanFilterEntry(i, p[off] & 0xFF, p[off + 1] & 0xFF, p[off + 2] & 0xFF));
        }
        return out;
    }

    public static final class CanRuleEntry {
        public final int slot, profile, type, offset, mask, match, target, arg, flags;
        CanRuleEntry(int slot, int profile, int type, int offset, int mask, int match, int target, int arg, int flags) {
            this.slot = slot; this.profile = profile; this.type = type; this.offset = offset;
            this.mask = mask; this.match = match; this.target = target; this.arg = arg; this.flags = flags;
        }
        public boolean active() { return target != 0; }
        public String describe() {
            if (target == 0) return "Slot " + slot + ": empty";
            String tgt = target >= 0 && target < CAN_RULE_TARGETS.length ? CAN_RULE_TARGETS[target] : String.valueOf(target);
            return String.format(java.util.Locale.US,
                    "Slot %d: prof %d type 0x%02X [%d]&0x%02X==0x%02X -> %s (arg %d, fl 0x%02X)",
                    slot, profile, type, offset, mask, match, tgt, arg, flags);
        }
    }

    public static List<CanRuleEntry> decodeCanRules(byte[] p) {
        if (p == null || p.length < 51 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 3 || (p[2] & 0xFF) != 1) return null;
        List<CanRuleEntry> out = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            int off = 3 + i * 8;
            out.add(new CanRuleEntry(i, p[off] & 0xFF, p[off + 1] & 0xFF, p[off + 2] & 0xFF,
                    p[off + 3] & 0xFF, p[off + 4] & 0xFF, p[off + 5] & 0xFF, p[off + 6] & 0xFF, p[off + 7] & 0xFF));
        }
        return out;
    }

    public static final class CanAutoBaudStatus {
        public final int state, detProfile;
        public final long baud;
        CanAutoBaudStatus(int state, long baud, int detProfile) {
            this.state = state; this.baud = baud; this.detProfile = detProfile;
        }
        public String stateName() {
            if (state == 0) return "Stopped";
            if (state == 1) return "Scanning";
            if (state == 2) return "Locked";
            if (state == 3) return "Failed";
            return "State " + state;
        }
    }

    public static CanAutoBaudStatus decodeCanAutoBaud(byte[] p) {
        if (p == null || p.length < 8 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 8) return null;
        return new CanAutoBaudStatus(p[2] & 0xFF, u32(p, 3), p[7] & 0xFF);
    }

    public static final class CanTapFrame {
        public final boolean tx;
        public final int tsMs, flags;
        public final byte[] data;
        CanTapFrame(boolean tx, int tsMs, int flags, byte[] data) {
            this.tx = tx; this.tsMs = tsMs; this.flags = flags; this.data = data;
        }
    }

    public static CanTapFrame decodeCanTap(byte[] p) {
        if (p == null || p.length < 7 || (p[0] & 0xFF) != 0xF5 || (p[1] & 0xFF) != 1) return null;
        return new CanTapFrame(p[2] != 0, u16(p, 3), p[5] & 0xFF, Arrays.copyOfRange(p, 6, p.length));
    }

    public static final class StatusReport {
        public final long imageId, faultSp;
        public final int resetFlags, faultIpsr, uartOre, uartFe, uartOvf, fanMode, saveFailures, saves;
        public final boolean overtemp, hasSaves;
        StatusReport(byte[] p) {
            imageId = u32(p, 2);
            resetFlags = p[6] & 0xFF;
            faultIpsr = p[7] & 0xFF;
            faultSp = u32(p, 8);
            uartOre = u16(p, 12);
            uartFe = u16(p, 14);
            uartOvf = u16(p, 16);
            fanMode = p[18] & 0xFF;
            overtemp = p[19] != 0;
            saveFailures = p[20] & 0xFF;
            hasSaves = p.length >= 23;
            saves = hasSaves ? u16(p, 21) : 0;
        }
    }

    public static StatusReport decodeStatus(byte[] p) {
        if (p == null || p.length < 21 || (p[0] & 0xFF) != 0xF4 || (p[1] & 0xFF) != 5) return null;
        return new StatusReport(p);
    }

    public static final String[] MACRO_TRIGGERS = {"none", "short", "long", "double"};
    public static final String[] MACRO_ACTIONS = {"free", "mute", "fan", "backlight", "infrared", "ignore", "remap"};

    public static final class MacroEntry {
        public final int slot, key, trigger, action, arg;
        MacroEntry(int slot, int key, int trigger, int action, int arg) {
            this.slot = slot;
            this.key = key;
            this.trigger = trigger;
            this.action = action;
            this.arg = arg;
        }
        public boolean active() { return action != 0; }
        public String describe() {
            if (action == 0) return "Slot " + slot + ": empty";
            String trig = trigger >= 0 && trigger < MACRO_TRIGGERS.length ? MACRO_TRIGGERS[trigger] : String.valueOf(trigger);
            String act = action >= 0 && action < MACRO_ACTIONS.length ? MACRO_ACTIONS[action] : String.valueOf(action);
            return "Slot " + slot + ": Key " + key + " (" + trig + ") -> " + act + " (" + arg + ")";
        }
    }

    public static List<MacroEntry> decodeMacros(byte[] p) {
        if (p == null || p.length < 34 || (p[0] & 0xFF) != 0xF4 || (p[1] & 0xFF) != 6) return null;
        List<MacroEntry> out = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            int off = 2 + i * 4;
            out.add(new MacroEntry(i, p[off] & 0xFF, p[off + 1] & 0xFF, p[off + 2] & 0xFF, p[off + 3] & 0xFF));
        }
        return out;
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

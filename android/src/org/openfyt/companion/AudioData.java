package org.openfyt.companion;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.openfyt.companion.OpenFytProtocol.DiagSnapshot;

/** Audio options, timeline, counters and explanations (F4 09 to 0C). No Android classes. */
final class AudioData {
    static final int SLOTS = 7, SIZE = 24;
    static final int CALL_GAIN = 14, REVERSE_GAIN = 15, GAIN_MUTE = 16, SOURCE_MUTE = 17, AMP_REST = 18,
            AMP_START = 19, AMP_WARM = 20, REVERSE_LAG = 21, FLAGS = 22, SPARE = 23;
    static final int KEEP_BEEP = 1, LONG_BEEP = 2, WARN_BEEP = 4;
    private static final int[] LIMITS = {4, 4, 50, 100, 100, 150, 150, 50, 7, 0};
    private static final String PREFIX = "{\"schema\":\"openfyt.audio-set/1\",\"policy\":";

    private AudioData() {}

    static byte[] cmdTrace() { return OpenFytProtocol.frame(new byte[]{(byte) 0xF4, 9}); }
    static byte[] cmdStats(boolean clear) {
        return OpenFytProtocol.frame(clear ? new byte[]{(byte) 0xF4, 10, 1} : new byte[]{(byte) 0xF4, 10});
    }
    static byte[] cmdOptions() { return OpenFytProtocol.frame(new byte[]{(byte) 0xF4, 11}); }
    static byte[] cmdSetOptions(int[] values) {
        if (check(values) != null) throw new IllegalArgumentException(check(values));
        byte[] p = new byte[2 + SIZE];
        p[0] = (byte) 0xF4;
        p[1] = 12;
        for (int i = 0; i < SIZE; i++) p[2 + i] = (byte) values[i];
        return OpenFytProtocol.frame(p);
    }

    /** The options of an F4 0B reply, or null. The remembered beep state is not an option. */
    static int[] options(byte[] p) {
        if (p == null || p.length != 2 + SIZE || (p[0] & 255) != 0xF4 || p[1] != 11) return null;
        int[] v = new int[SIZE];
        for (int i = 0; i < SIZE; i++) v[i] = p[2 + i] & 255;
        v[FLAGS] &= 7;
        return v;
    }

    static String check(int[] v) {
        if (v == null || v.length != SIZE) return "Expected 24 audio values";
        for (int i = 0; i < SLOTS; i++)
            if (v[2 * i] < 0 || v[2 * i] > 255 || v[2 * i + 1] < 0 || v[2 * i + 1] > 4) return "Source gain out of range";
        for (int i = 0; i < LIMITS.length; i++)
            if (v[CALL_GAIN + i] < 0 || v[CALL_GAIN + i] > LIMITS[i]) return "Audio option out of range";
        return null;
    }

    /** Gives a source its own gain, or the common one again with gain -1. False: no free slot. */
    static boolean setSourceGain(int[] v, int source, int gain) {
        int free = -1;
        for (int i = 0; i < SLOTS; i++) {
            boolean used = v[2 * i + 1] != 0;
            if (used && v[2 * i] == source) { free = i; break; }
            if (!used && free < 0) free = i;
        }
        if (gain < 0) {
            if (free >= 0 && v[2 * free] == source) v[2 * free] = v[2 * free + 1] = 0;
            return true;
        }
        if (free < 0) return false;
        v[2 * free] = source;
        v[2 * free + 1] = gain + 1;
        return true;
    }

    static String sourceGains(int[] v) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < SLOTS; i++) if (v[2 * i + 1] != 0)
            s.append(s.length() > 0 ? " · " : "").append(String.format(Locale.US, "0x%02X → G%d", v[2 * i], v[2 * i + 1] - 1));
        return s.length() > 0 ? s.toString() : "None. Every source uses the common gain.";
    }

    /** Starting points, not measured values. Null if the name is unknown. */
    static int[] profileOptions(String name) {
        int[] v = new int[SIZE];
        if (name.equals("External amplifier")) {
            v[GAIN_MUTE] = 5;
            v[AMP_REST] = 20;
        } else if (!name.equals("No amplifier") && !name.equals("Factory amplifier")) return null;
        return v;
    }

    /** The policy with the sound bytes of a profile. All other bytes stay as they are. */
    static int[] profilePolicy(String name, int[] policy) {
        int[] p = Arrays.copyOf(policy, policy.length);
        boolean external = name.equals("External amplifier");
        p[6] = external ? 5 : 0;
        p[7] = 0;
        p[17] = external ? 10 : 0;
        p[18] = external ? 5 : 0;
        // An installed factory amplifier may depend on this, so its present setting is kept.
        if (external) p[16] |= OpenFytProtocol.POLICY_AMP_ALWAYS_ON;
        else if (name.equals("No amplifier")) p[16] &= ~OpenFytProtocol.POLICY_AMP_ALWAYS_ON;
        return p;
    }

    /** What the user changed goes on top of what the controller holds now. */
    static int[] merge(int[] baseline, int[] edited, int[] current) {
        int[] out = Arrays.copyOf(current, current.length);
        for (int i = 0; i < out.length; i++) if (edited[i] != baseline[i]) out[i] = edited[i];
        return out;
    }

    // A changed flag must not revert a different switch set by another client.
    static int[] mergeFlags(int[] baseline, int[] edited, int[] current, int index) {
        int[] out = merge(baseline, edited, current);
        int changed = baseline[index] ^ edited[index];
        out[index] = (current[index] & ~changed) | (edited[index] & changed);
        return out;
    }

    static int[] mergeOptions(int[] baseline, int[] edited, int[] current) {
        int[] out = mergeFlags(baseline, edited, current, FLAGS);
        // A slot is one (source, gain) pair. Mixing bytes can change the wrong source.
        for (int i = 0; i < CALL_GAIN; i += 2) {
            boolean ours = edited[i] != baseline[i] || edited[i+1] != baseline[i+1];
            boolean theirs = current[i] != baseline[i] || current[i+1] != baseline[i+1];
            if (ours && theirs && (current[i] != edited[i] || current[i+1] != edited[i+1])) return null;
            if (out[i+1] != 0) for (int j = 0; j < i; j += 2)
                if (out[j+1] != 0 && out[j] == out[i]) return null;
        }
        return out;
    }

    static List<String> warnings(int[] policy, int[] v) {
        List<String> w = new ArrayList<>();
        if (policy != null && policy.length >= 21) {
            if (Math.max(policy[6], policy[18]) > 30)
                w.add("The amplifier stays on for more than 3 s after ignition off and draws from the battery.");
            if ((policy[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0)
                w.add("Mute in reverse also silences parking tones that play through the speakers.");
            if (v != null && v[REVERSE_LAG] != 0 && (policy[16] & OpenFytProtocol.POLICY_REV_MUTE) == 0)
                w.add("The delay after reverse has no effect until mute in reverse is on (Policy, Audio & Amp).");
            if (policy[17] != 0 && policy[17] < 3) w.add("A warm-up under 0.3 s may not hide the amplifier's switch-on noise.");
        }
        if (v != null) {
            if (v[AMP_START] != 0 && v[AMP_START] < 30)
                w.add("The amplifier starts less than 3 s after Android's request. Stock waits 6 to 7 s.");
            if (v[SOURCE_MUTE] > 50) w.add("Every source change mutes for more than 0.5 s.");
        }
        return w;
    }

    static final class Entry {
        final long ms;
        final int signal, value;
        Entry(long ms, int signal, int value) { this.ms = ms; this.signal = signal; this.value = value; }
    }

    static List<Entry> trace(byte[] p) {
        if (p == null || p.length < 10 || (p[0] & 255) != 0xF4 || p[1] != 9 || p[2] != 1
                || p.length != 10 + 6 * (p[9] & 255)) return null;
        List<Entry> list = new ArrayList<>();
        for (int i = 10; i < p.length; i += 6) list.add(new Entry(u32(p, i), p[i + 4] & 255, p[i + 5] & 255));
        return list;
    }

    private static final String[] SIGNALS = {"Power state", "Ignition", "Low supply", "Crank mute", "Reverse", "Android ready",
            "Source", "Call", "User mute", "Mute causes", "More causes", "PB6 sound", "PA13 mute", "PA13 cause",
            "Amplifier", "PB13 amplifier", "Gain", "Buzzer"};
    private static final String[] PINS = {"low", "high", "released"};

    static String text(Entry e) {
        if (e.signal == 32) return "Android asks amplifier " + (e.value != 0 ? "on" : "off");
        if (e.signal == 33) return "Amplifier request refused while power is going";
        if (e.signal >= SIGNALS.length) return "Signal " + e.signal + " = " + e.value;
        String v;
        switch (e.signal) {
            case 0: v = name(OpenFytProtocol.POWER_STATES, e.value); break;
            case 6: v = String.format(Locale.US, "0x%02X", e.value); break;
            case 9: v = e.value == 0 ? "none" : OpenFytProtocol.decodeMuteReason(e.value); break;
            case 10: v = e.value == 0 ? "none" : more(e.value); break;
            case 11: case 12: case 15: v = name(PINS, e.value); break;
            case 13: v = name(DiagSnapshot.PA13, e.value); break;
            case 14: v = name(DiagSnapshot.AMP, e.value); break;
            case 16: v = e.value == 255 ? "released" : "G" + e.value; break;
            default: v = e.value != 0 ? "on" : "off";
        }
        return SIGNALS[e.signal] + ": " + v;
    }

    private static String name(String[] names, int i) { return i < names.length ? names[i] : String.valueOf(i); }

    private static String more(int bits) {
        String[] names = {"gain change", "source change", "after reverse"};
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < names.length; i++) if ((bits & 1 << i) != 0) s.append(s.length() > 0 ? ", " : "").append(names[i]);
        return s.toString();
    }

    static String timeline(List<Entry> list) {
        StringBuilder s = new StringBuilder();
        long before = -1;
        for (Entry e : list) {
            s.append(String.format(Locale.US, "%10.3f s  ", e.ms / 1000.0));
            s.append(before < 0 ? "          " : String.format(Locale.US, "+%-9d", (e.ms - before) & 0xFFFFFFFFL)).append(text(e)).append('\n');
            before = e.ms;
        }
        return s.length() > 0 ? s.toString() : "No changes recorded";
    }

    static String stats(byte[] p) {
        if (p == null || p.length != 35 || (p[0] & 255) != 0xF4 || p[1] != 10 || p[2] != 1) return null;
        return String.format(Locale.US,
                "Amplifier: %d starts, %d stops, %d requests refused, on for %d s in total\n"
                + "Mutes: %d for cranking, longest %d ms, present %d ms\n"
                + "Gain: set G%d, in use G%d, %d changes\n"
                + "Lowest supply reading: %s this drive, %s at the last amplifier start",
                u16(p, 3), u16(p, 5), u16(p, 7), u32(p, 13), u16(p, 9), u32(p, 21), u32(p, 17),
                p[27] & 255, p[28] & 255, u16(p, 11), reading(p[25]), reading(p[26]));
    }

    private static String reading(byte b) { return (b & 255) == 255 ? "none" : "ADC " + (b & 255); }

    /** Everything that keeps the sound off, in plain sentences. */
    static boolean canDuck(DiagSnapshot d) {
        return d != null && d.extendedAudio && d.acc() && d.reverse() && d.call == 0
                && d.unmuted() && !d.secondMute() && (d.audioFlags & 7) == 0 && d.muteReason == 0;
    }

    static List<String> why(DiagSnapshot d) {
        List<String> s = new ArrayList<>();
        if (d == null) { s.add("Unknown. Connect the USB-UART adapter and refresh."); return s; }
        if (!d.extendedAudio) { s.add("This firmware does not report the audio state."); return s; }
        int m = d.muteReason, f = d.audioFlags;
        if ((f & 1) != 0) s.add("The user mute is on.");
        if ((f & 2) != 0) s.add("Waiting for Android after a start or an ignition return.");
        if ((m & 2) != 0) s.add("Android asked for a short mute.");
        if ((m & 4) != 0) s.add("The supply dipped, as when cranking.");
        if ((m & 8) != 0) s.add((d.muteMore & 4) != 0 ? "The mute after reverse still runs." : "Reverse is engaged and set to mute.");
        if ((m & 16) != 0) s.add("The amplifier is warming up.");
        if ((m & 32) != 0) s.add("The amplifier is about to be switched off.");
        if ((m & 64) != 0) s.add("The ignition, the supply or Android is not up.");
        if ((d.muteMore & 1) != 0) s.add("The gain is changing.");
        if ((d.muteMore & 2) != 0) s.add("The source just changed.");
        if ((m & 128) != 0 && (d.muteMore & 3) == 0) s.add("The unmute delay still runs.");
        if (d.secondMute()) s.add("The second mute, PA13, is on (" + name(DiagSnapshot.PA13, d.pa13Cause) + ").");
        else if ((f & 4) != 0) s.add("PA13 is not driven yet, so its level depends on the board.");
        if (d.ampState != 3) s.add("The amplifier output is " + name(DiagSnapshot.AMP, d.ampState)
                + ". That matters only if an amplifier is wired to it.");
        if (s.isEmpty()) s.add("The controller has nothing muted and the amplifier output is on. "
                + "Check the Android volume, the source, the wiring and the amplifier.");
        return s;
    }

    static String backup(int[] policy, int[] options) {
        return PREFIX + Arrays.toString(policy) + ",\"options\":" + Arrays.toString(options) + "}";
    }

    /** Policy and options of a backup, or null if it is not one or a value is out of range. */
    static int[][] restore(String text) {
        if (text == null) return null;
        String t = text.replaceAll("\\s", "");
        int middle = t.indexOf(",\"options\":");
        if (!t.startsWith(PREFIX) || middle < 0 || !t.endsWith("}")) return null;
        try {
            int[] policy = numbers(t.substring(PREFIX.length(), middle));
            int[] options = numbers(t.substring(middle + 11, t.length() - 1));
            return policy.length == OpenFytProtocol.POLICY_SIZE && OpenFytProtocol.validatePolicyValues(policy) == null
                    && check(options) == null ? new int[][]{policy, options} : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int[] numbers(String t) {
        if (!t.startsWith("[") || !t.endsWith("]")) throw new IllegalArgumentException();
        String[] parts = t.substring(1, t.length() - 1).split(",", -1);
        int[] v = new int[parts.length];
        for (int i = 0; i < v.length; i++) v[i] = Integer.parseInt(parts[i]);
        return v;
    }

    private static int u16(byte[] b, int i) { return (b[i] & 255) << 8 | b[i + 1] & 255; }
    private static long u32(byte[] b, int i) { return (long) u16(b, i) << 16 | u16(b, i + 2); }
}

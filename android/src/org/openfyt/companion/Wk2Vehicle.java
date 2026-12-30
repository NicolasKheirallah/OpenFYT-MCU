package org.openfyt.companion;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** WK2 variant 41, after DecoderStream has checked framing and checksum.
 * Layouts from Chrisuthe's 7870 wiki, "The decoder box protocol".
 * Unnamed values use SYU update numbers, never inferred physical units.
 */
final class Wk2Vehicle {
    private final boolean swapFront;
    private final Map<Integer, String> readings = new TreeMap<>();
    // DecoderStream emits an independent array per frame. Format fast-changing
    // gauge fields only when the user requests a snapshot.
    private final Map<Integer, byte[]> gauges = new TreeMap<>();
    private final Map<Integer, String> fields = new TreeMap<>();

    Wk2Vehicle(boolean swapFront) {
        this.swapFront = swapFront;
    }

    void reset() {
        readings.clear();
        fields.clear();
        gauges.clear();
    }

    String summary() { return lines(readings); }
    String details() {
        Map<Integer, String> snapshot = new TreeMap<>(fields);
        for (Map.Entry<Integer, byte[]> entry : gauges.entrySet()) {
            int type = entry.getKey();
            byte[] frame = entry.getValue();
            snapshot.put(type, label(type) + Wk2Telemetry.gauges(type, frame) + "\n" + numeric(type, frame));
        }
        return lines(snapshot);
    }

    private static String lines(Map<Integer, String> values) {
        StringBuilder text = new StringBuilder();
        for (String line : values.values()) {
            if (text.length() > 0) text.append('\n');
            text.append(line);
        }
        return text.toString();
    }

    private static boolean put(Map<Integer, String> values, int key, String line) {
        return !line.equals(values.put(key, line));
    }

    boolean accept(byte[] frame) {
        if (frame.length < 4 || frame[0] != 0x2E || (frame[2] & 255) != frame.length - 4) return false;
        int type = frame[1] & 255;
        int n = frame.length - 4;
        switch (type) {
            case 0x21: case 0x27: case 0x28: case 0x29:
                return false; // Wk2Climate and Wk2Motion own these.
            case 0x14: case 0x15: case 0x16: case 0x18: case 0x1A: case 0x30:
                if (n == 0) return false;
                String text = new String(frame, 3, n, StandardCharsets.UTF_8)
                        .replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
                if (text.isEmpty()) return false;
                if (type == 0x30) return put(readings, type, "Decoder version · " + text);
                int code = type == 0x1A ? 496 : type == 0x18 ? 429 : 426 + type - 0x14;
                String name = code == 426 ? "Radio frequency" : "RDS " + (code == 496 ? 4 : code - 426);
                return put(fields, type, label(type) + code + " · " + text + " · " + name);
            case 0x22: case 0x23:
                if (n < 4) return false;
                return put(readings, type, (type == 0x22 ? "Rear " : "Front ") + Wk2Telemetry.sensors(frame));
            case 0x24:
                return n >= 1 && put(readings, type, doors(u(frame, 0)));
            case 0x51:
                if (n < 4) return false;
                int mode = u(frame,0), air = u(frame,1);
                boolean changed = put(fields, type, label(type) + "Rear climate · 42=" + (mode >> 7)
                        + " 43=" + ((mode >> 3) & 1) + " 48=" + (air >> 7)
                        + " 46=" + ((air >> 6) & 1) + " 47=" + ((air >> 5) & 1)
                        + " 44=" + (air & 15) + " 40=" + Wk2Telemetry.rearTarget(u(frame,2))
                        + " 67=" + ((u(frame,3) >> 1) & 1));
                return put(readings, type, rear(frame)) || changed;
            case 0x40:
                if (n < 2) return false;
                int id = u(frame, 0);
                return put(fields, 256 + id, "40 · Setting " + id + " · "
                        + OpenFytProtocol.hexRange(frame, 4, frame.length - 1) + Wk2Settings.decode(frame));
            case 0x5D: case 0x5F:
                if (n < (type == 0x5D ? 2 : 5)) return false;
                String settings = type == 0x5D ? Wk2Settings.other(frame) : Wk2Settings.ambient(frame);
                return put(fields, type, label(type) + settings + "\nraw " + OpenFytProtocol.hexRange(frame, 3, frame.length - 1));
            case 0x17: case 0x4D: case 0x4E: case 0x52: case 0x5A: case 0x60:
                if (n < gaugeLength(type)) return false;
                return !java.util.Arrays.equals(gauges.put(type, frame), frame);
            default:
                String extra = Wk2Telemetry.extra(type, frame);
                if (extra == null) extra = Wk2Media.decode(type, frame);
                int key = type == 7 && n > 0 ? 512 + u(frame, 0) : Wk2Media.slot(type, frame);
                return put(fields, key, label(type) + (extra == null ? "" : extra + "\n") + "raw " + OpenFytProtocol.hexRange(frame, 3, frame.length - 1));
        }
    }

    private String doors(int bits) {
        StringBuilder open = new StringBuilder();
        if ((bits & 4) != 0) open.append(", hood");
        if ((bits & (swapFront ? 128 : 64)) != 0) open.append(", front left");
        if ((bits & (swapFront ? 64 : 128)) != 0) open.append(", front right");
        if ((bits & 16) != 0) open.append(", rear left");
        if ((bits & 32) != 0) open.append(", rear right");
        if ((bits & 8) != 0) open.append(", tailgate");
        return open.length() == 0 ? "Doors · All closed" : "Open · " + open.substring(2);
    }

    private static String rear(byte[] f) {
        int mode = u(f, 0), air = u(f, 1), fan = air & 15;
        return "Rear climate report · " + ((mode & 128) == 0 ? "off" : (mode & 8) != 0 ? "auto" : "on")
                + " · " + Wk2Climate.target(u(f, 2), true)
                + " · Fan " + (fan == 15 ? "auto" : Integer.toString(fan))
                + ((u(f, 3) & 2) != 0 ? " · Locked" : " · Unlocked")
                + ((air & 128) != 0 ? " · Up" : "") + ((air & 64) != 0 ? " · Face" : "")
                + ((air & 32) != 0 ? " · Feet" : "");
    }

    private static String label(int type) {
        return (type < 16 ? "0" : "") + Integer.toHexString(type).toUpperCase(java.util.Locale.US) + " · ";
    }

    static int u(byte[] f, int p) { return f[3 + p] & 255; }
    static int word(byte[] f, int p) { return (u(f, p) << 8) | u(f, p + 1); }

    private static int gaugeLength(int type) {
        switch (type) {
            case 0x17: return 8;
            case 0x4D: return 4;
            case 0x4E: return 5;
            case 0x52: return 23;
            case 0x5A: return 9;
            case 0x60: return 16;
            default: throw new IllegalArgumentException("Unexpected gauge type");
        }
    }

    private static String numeric(int type, byte[] f) {
        StringBuilder s = new StringBuilder();
        switch (type) {
            case 0x17:
                int first = u(f, 0), last = u(f, 7);
                s.append("290=").append(first & 1);
                for (int i = 1; i <= 7; i++) s.append(' ').append(290 + i).append('=').append(u(f, i));
                return s + " 298=" + ((last >> 6) & 1) + " 299=" + (last & 15)
                        + " 385=" + ((last >> 4) & 3) + " 418=" + (first >> 4) + " 419=" + ((last >> 5) & 1);
            case 0x4D:
                return "281=" + word(f, 0) + " 282=" + word(f, 2);
            case 0x4E:
                return "283=" + word(f, 0) + " 284=" + word(f, 2) + " 300=" + u(f, 4);
            case 0x52:
                int b = u(f, 2), c = u(f, 3);
                return "227=" + word(f, 0) + " 228=" + (b >> 5) + " 229=" + ((b >> 3) & 3)
                        + " 230=" + ((b >> 1) & 3) + " 231=" + (b & 1)
                        + " 232=" + (c >> 4) + " 233=" + (c & 15)
                        + " 234=" + word(f, 4) + " 235=" + word(f, 6) + " 236=" + word(f, 8)
                        + " 237=" + word(f, 10) + " 238=" + u(f, 12) + " 301=" + word(f, 13)
                        + " 372=" + word(f, 15) + " 373=" + word(f, 17) + " 374=" + word(f, 19)
                        + " 395=" + word(f, 21);
            case 0x5A:
                s.append("343=").append(u(f, 0));
                for (int i = 0; i < 4; i++) s.append(' ').append(344 + i).append('=').append(word(f, 1 + i * 2));
                return s.toString();
            case 0x60:
                for (int i = 0; i < 8; i++) {
                    if (i > 0) s.append(' ');
                    s.append(i < 6 ? 363 + i : 369 + i).append('=').append(word(f, i * 2));
                }
                return s.toString();
            default: return null;
        }
    }
}

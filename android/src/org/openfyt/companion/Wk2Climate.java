package org.openfyt.companion;

import java.util.Locale;

/** Last readings from checksum-verified 2E frames, WK2 decoder variant 41. */
final class Wk2Climate {
    private final boolean reverse;
    private String climate, outside;

    Wk2Climate(boolean reverse) {
        this.reverse = reverse;
    }

    void reset() {
        climate = outside = null;
    }

    String summary() {
        if (climate == null && outside == null) return "";
        return "WK2 variant 41 · Last readings\nOutside " + (outside == null ? "—" : outside)
                + "\n" + (climate == null ? "Climate —" : climate);
    }

    boolean accept(byte[] frame) {
        if (frame.length == 6 && frame[1] == 0x27) {
            int t = frame[3] & 255;
            String value = t == 0 ? "Unavailable" : frame[4] == 1
                    ? (t - 40) + " °F" : String.format(Locale.US, "%.1f °C", (t - 79) / 2.0);
            if (value.equals(outside)) return false;
            outside = value;
            return true;
        }
        if (frame.length != 12 || frame[1] != 0x21) return false;
        int mode = frame[3], air = frame[4], flags = frame[7];
        int fan = air & 15;
        boolean fahrenheit = (flags & 1) != 0;
        String vents = ((air & 128) != 0 ? " windshield" : "")
                + ((air & 64) != 0 ? " face" : "") + ((air & 32) != 0 ? " feet" : "");
        String value = "Left " + target(frame[reverse ? 6 : 5] & 255, fahrenheit)
                + " · Right " + target(frame[reverse ? 5 : 6] & 255, fahrenheit)
                + ((mode & 4) != 0 ? " · Dual" : " · Linked")
                + "\nClimate " + ((mode & 128) == 0 ? "off" : (mode & 8) != 0 ? "auto" : "on")
                + " · A/C " + ((flags & 8) != 0 ? "max" : on(mode, 64))
                + " · Fan " + (fan == 15 ? "auto" : Integer.toString(fan))
                + "\n" + ((flags & 2) != 0 ? "Auto recirculation" : (mode & 32) != 0 ? "Recirculation" : "Fresh air")
                + (vents.isEmpty() ? "" : " · Vents" + vents)
                + "\nDefrost · Front " + ((mode & 2) != 0 ? "max" : on(flags, 128))
                + " · Rear " + on(flags, 64)
                + "\nSeats L/R · Heat " + levels(frame[8]) + " · Vent " + levels(frame[10])
                + "\nHeated wheel " + on(frame[10], 128);
        if (value.equals(climate)) return false;
        climate = value;
        return true;
    }

    private static String on(int bits, int mask) {
        return (bits & mask) == 0 ? "off" : "on";
    }

    private static String levels(int b) {
        return ((b >> 4) & 7) + "/" + (b & 7);
    }

    static String target(int f, boolean fahrenheit) {
        if (f == 0) return "LO";
        if (f >= 254) return "—"; // Neither sentinel has a confirmed display meaning.
        return fahrenheit ? f + " °F" : String.format(Locale.US, "%.1f °C", (f - 32) / 1.8);
    }
}

package org.openfyt.companion;

import java.util.Locale;

/** Last independent readings from verified WK2 decoder frames on FYT 7/1019. */
final class Wk2Motion {
    private int speed, rpm, angleTenths;
    private boolean hasSpeed, hasAngle;

    void reset() {
        hasSpeed = hasAngle = false;
    }

    boolean accept(byte[] frame) {
        if (frame.length == 8 && frame[1] == 0x28) {
            int nextSpeed = littleEndian(frame, 3);
            int nextRpm = littleEndian(frame, 5);
            if (hasSpeed && speed == nextSpeed && rpm == nextRpm) return false;
            speed = nextSpeed;
            rpm = nextRpm;
            hasSpeed = true;
            return true;
        }
        if (frame.length == 6 && frame[1] == 0x29) {
            int nextAngle = (short) littleEndian(frame, 3);
            if (hasAngle && angleTenths == nextAngle) return false;
            angleTenths = nextAngle;
            hasAngle = true;
            return true;
        }
        return false;
    }

    static int littleEndian(byte[] frame, int offset) {
        return (frame[offset] & 255) | ((frame[offset + 1] & 255) << 8);
    }

    String summary() {
        if (!hasSpeed && !hasAngle) return "";
        // The stationary capture establishes byte order but no road-speed scale.
        return "WK2 · Last readings\nSpeed (raw) " + (hasSpeed ? Integer.toString(speed) : "—")
                + " · Engine " + (hasSpeed ? rpm + " RPM" : "—")
                + "\nSteering " + (hasAngle ? String.format(Locale.US, "%+.1f°", angleTenths / 10.0) : "—");
    }
}

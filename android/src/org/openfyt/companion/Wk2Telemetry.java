package org.openfyt.companion;

import java.util.Locale;
import static org.openfyt.companion.Wk2Vehicle.u;
import static org.openfyt.companion.Wk2Vehicle.word;

/** FYT 374/41. Vendor service dispatch and PA Jeep display conventions.
 * Inputs have passed DecoderStream. Optional gauges can report placeholder data.
 */
final class Wk2Telemetry {
    private static final String[] DRIVE = {"4H Auto", "2WD", "2WD Low", "2WD Hi", "4H Part Time", "4WD Low", "4WD Hi", "N"};
    private static final String[] HEIGHT = {"Auto", "Normal", "Entry/Exit", "Aero", "Off Road 1", "Off Road 2", "Rising", "Lowering"};
    private static final String[] TERRAIN = {"Auto", "Normal", "Snow", "Mud", "Sand", "Rock", "Sport", "Eco"};
    private static final String[] GEAR = {"—", "P", "R", "N", "D", "D1", "D2", "D3", "D4", "D5", "D6", "D7"};
    private static final String[] MODE = {"—", "Sport", "Tow", "Snow", "Auto", "Custom", "Mud/Sand", "Rock", "Baja", "Track"};

    static int radar(int raw) {
        if (raw >= 1 && raw <= 5) return (raw - 1) * 2;
        return raw == 6 ? 9 : 10;
    }

    static String sensors(byte[] f) {
        StringBuilder levels = new StringBuilder(), raw = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) { levels.append(" / "); raw.append(" / "); }
            levels.append(radar(u(f, i)));
            raw.append(u(f, i));
        }
        return "FYT levels (L → R) " + levels + "\nRaw " + raw + " · 10 = default";
    }

    private static String option(String[] names, int i) {
        return i < names.length ? names[i] : "code " + i;
    }

    private static String temp(int w) {
        return ((w & 32767) - 40) + ((w & 32768) != 0 ? " °F" : " °C");
    }

    private static String pressure(int value, int unit, String base) {
        String suffix = unit == 0 ? base : unit == 1 ? "kPa" : unit == 2 ? "bar" : "unit " + unit;
        return (value / 10.0) + " " + suffix;
    }

    private static String g(byte[] f, int offset) {
        return String.format(Locale.US, "%.2f", word(f, offset) / 100.0);
    }

    private static String switchLabel(int value) {
        return value == 0 ? "off" : value == 1 ? "on" : "code " + value;
    }

    private static String rpm(int b) { return b == 255 ? "—" : Integer.toString(b * 50); }

    private static String locker(int code) {
        return code == 0 ? "unlocked" : code == 1 ? "engaged" : "code " + code;
    }

    static String steering227(int raw) {
        int angle = (short) raw;
        return "Steering " + angle + "°" + (angle < 0 ? " left" : angle > 0 ? " right" : "");
    }

    // PAJeepRaceCoolDown uses a different Celsius offset from the main climate screen.
    static String ambient388(int packed) {
        int t = packed & 255;
        if (t == 0) return "Unavailable";
        return (packed >> 8) == 1 ? (t - 40) + " °F"
                : String.format(Locale.US, "%.1f °C", (t - 80) / 2.0);
    }

    static String gauges(int type, byte[] f) {
        switch (type) {
            case 0x17:
                return "Amplifier " + ((u(f, 0) & 1) != 0 ? "on" : "off") + " · Volume " + u(f, 1)
                        + " · Fade " + (u(f, 2) - 10) + " · Balance " + (u(f, 3) - 10)
                        + "\nBass " + (u(f, 4) - 10) + " · Treble " + (u(f, 5) - 10) + " · Mid " + (u(f, 6) - 10)
                        + " · Surround " + ((u(f, 7) & 64) != 0 ? "on" : "off") + " · Speed volume " + (u(f, 7) & 15);
            case 0x4D:
                return "Pitch " + (short) word(f, 0) + "° · Roll " + (short) word(f, 2) + "°";
            case 0x4E:
                return "Tire fill targets · " + pressure(word(f, 0), u(f, 4), "psi")
                        + " / " + pressure(word(f, 2), u(f, 4), "psi");
            case 0x52:
                int boost = word(f, 15), oil = word(f, 10);
                return steering227(word(f, 0)) + " · " + DRIVE[u(f, 2) >> 5]
                        + " · Suspension " + option(HEIGHT, u(f, 3) >> 4) + " · Terrain " + option(TERRAIN, u(f, 3) & 15)
                        + "\nFront locker " + locker((u(f, 2) >> 1) & 3) + " · Rear locker " + locker((u(f, 2) >> 3) & 3)
                        + " · Sway bar " + ((u(f, 2) & 1) == 0 ? "disconnected" : "connected")
                        + "\nCoolant " + temp(word(f, 4)) + " · Oil " + temp(word(f, 6)) + " · Transmission " + temp(word(f, 8))
                        + "\nOil pressure " + pressure(oil & 16383, oil >> 14, "psi") + " · Battery " + u(f, 12) / 10.0 + " V"
                        + "\nIntake " + temp(word(f, 13)) + " · Boost " + pressure((boost & 16383) - 2000, boost >> 14, "inHg")
                        + "\nIntercooler " + temp(word(f, 17)) + " · Air/fuel " + word(f, 19) / 10.0
                        + " · Cooldown target " + temp(word(f, 21));
            case 0x5A:
                int speed = word(f, 1), p = word(f, 3), torque = word(f, 5), power = word(f, 7);
                return "Gear " + option(GEAR, u(f, 0) & 15) + " · Dyno speed " + (speed & 16383)
                        + option(new String[]{" km/h", " mph", " (unit 2)", " (unit 3)"}, speed >> 14)
                        + " · Pressure " + pressure(p & 16383, p >> 14, "psi")
                        + "\nTorque " + (torque & 16383) + option(new String[]{" lb-ft", " Nm", " (unit 2)", " (unit 3)"}, torque >> 14)
                        + " · Power " + (power & 16383) + option(new String[]{" hp (US)", " hp (UK)", " kW", " (unit 3)"}, power >> 14);
            case 0x60:
                return "G-force · Brake / accel / left / right\nCurrent " + g(f, 0) + " / " + g(f, 2) + " / " + g(f, 4) + " / " + g(f, 6)
                        + "\nPeak " + g(f, 8) + " / " + g(f, 12) + " / " + g(f, 14) + " / " + g(f, 10);
            default: throw new IllegalArgumentException("Unexpected gauge type");
        }
    }

    private static String time(byte[] f, int offset) {
        int hour = u(f, offset), minute = u(f, offset + 1);
        if (offset == 9 && hour == 255) return "when plugged in";
        if ((offset == 3 || offset == 7) && hour == 24) return "full";
        if (hour == 255 || minute >= 60) return "—";
        return String.format(Locale.US, "%02d:%02d", hour, minute);
    }

    private static final String[] TRIP = {"Driving mileage", "Current fuel consumption",
            "Trip A average consumption", "Trip A average speed", "Trip A distance", "Trip A time",
            "Trip B average consumption", "Trip B average speed", "Trip B distance", "Trip B time"};

    // Base 374 service fields. Keep native integers until units are independently checked.
    static int triple(byte[] f, int p) { return (word(f, p) << 8) | u(f, p + 2); }

    // Called after frame validation. A payload sub-ID of 5C is unrelated.
    static boolean matches5C(byte[] f) {
        return f.length == 5 && f[1] == 0x5C && f[3] == 1;
    }

    static int rearTarget(int raw) {
        return raw == 0 ? -2 : raw == 254 ? -1 : raw == 255 ? -3 : raw;
    }

    private static String bytes(byte[] f, int start, int count, int code) {
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) values.append(' ');
            values.append(code + i).append('=').append(u(f, start + i));
        }
        return values.toString();
    }

    static String extra(int type, byte[] f) {
        int n = f.length - 4;
        switch (type) {
            case 0x07:
                if (n < 3) return null;
                int id = u(f, 0);
                if (id < 1 || id > TRIP.length) return null;
                boolean wide = id == 5 || id == 6 || id == 9 || id == 10;
                if (wide && n < 4) return null;
                return (155 + id) + " · " + TRIP[id - 1] + " (raw) " + (wide ? triple(f, 1) : word(f, 1));
            case 0x12:
                if (n < 9) return null;
                StringBuilder data = new StringBuilder("405=").append(u(f, 0));
                for (int i = 0; i < 4; i++) data.append(' ').append(406 + i).append('=').append(word(f, 1 + 2*i));
                int units = u(f,0);
                if (units <= 2) {
                    data.append("\nVendor tire pressure FL / FR / RL / RR · ");
                    for (int i = 0; i < 4; i++) {
                        int value = word(f, 1 + 2*i);
                        if (i > 0) data.append(" / ");
                        data.append(value == 65535 ? "—" : (value / 10) + "." + (value % 10));
                    }
                    data.append(new String[]{" kPa", " psi", " bar"}[units]);
                }
                return data.toString();
            case 0x13:
                return n < 1 ? null : "410=" + u(f, 0) + VendorFields.hybrid(u(f,0));
            case 0x33:
                return Decoder33.complete(f) ? Decoder33.raw374(f) + " · Unsigned 16/16/24-bit · Units unknown" : null;
            case 0x48:
                if (n < 3) return null;
                int r = u(f, 0);
                return "Rear climate (vendor) · 42=" + (r >> 7) + " 43=" + ((r >> 6) & 1)
                        + " 86=" + ((r >> 5) & 1) + " 67=" + ((r >> 4) & 1)
                        + " 46=" + ((r >> 3) & 1) + " 47=" + ((r >> 2) & 1)
                        + " 44=" + (u(f, 1) & 15) + " 40 raw=" + u(f, 2) + " 40=" + rearTarget(u(f,2));
            case 0x49:
                if (n < 8) return null;
                StringBuilder packed = new StringBuilder();
                for (int i = 0; i < 5; i++) packed.append(499 + i).append('=').append((u(f, i/4) >> (6 - 2*(i%4))) & 3).append(' ');
                for (int i = 0; i < 4; i++) packed.append(504 + i).append('=').append((u(f, 1) >> (5-i)) & 1).append(' ');
                for (int i = 2; i < 8; i++) packed.append(506 + i).append('=').append(u(f, i)).append(' ');
                return packed.toString().trim() + VendorFields.raceSettings(f);
            case 0x5C:
                // Chrisuthe wiki page 15. Match only the observed payload.
                return matches5C(f)
                        ? "WK2 periodic sample match · function unknown" : null;
            case 0x63:
                if (n < 1) return null;
                int flags63 = u(f, 0);
                return "349=" + (flags63 >> 7) + " 350=" + ((flags63 >> 6) & 1) + " 351=" + ((flags63 >> 4) & 3) + VendorFields.screen(flags63);
            case 0x4F:
                if (n < 2) return null;
                int left = u(f, 0), right = u(f, 1);
                int flags = ((left >> 7) << 3) | ((left & 1) << 2) | ((right >> 7) << 1) | (right & 1);
                return "Camera mode flags (1013) " + flags;
            case 0x53:
                return n < 7 ? null : "Hybrid kW · Engine / battery / climate " + (short) word(f, 1) + " / " + (short) word(f, 3) + " / " + (short) word(f, 5)
                        + "\n239=" + ((u(f,0) >> 1) & 1) + " 240=" + (u(f,0) & 1)
                        + " 241=" + word(f,1) + " 242=" + word(f,3) + " 243=" + word(f,5) + VendorFields.eSave(u(f,0));
            case 0x54: case 0x55:
                if (n < 14) return null;
                StringBuilder history = new StringBuilder("Driving history · Engine/battery");
                for (int i = 0; i < 14; i += 2) history.append(' ').append(u(f, i)).append('/').append(u(f, i + 1));
                return history + "\n" + bytes(f, 0, 14, type == 0x54 ? 244 : 258);
            case 0x56:
                return n < 15 ? null : "Charge schedule " + ((u(f, 0) & 1) == 1 ? "on" : "off")
                        + " · Weekdays " + time(f, 1) + "–" + time(f, 3) + " · Weekends " + time(f, 5) + "–" + time(f, 7)
                        + "\nNext " + time(f, 9) + " · 120 V " + time(f, 11) + " · 240 V " + time(f, 13)
                        + "\n272=" + (u(f,0) & 1) + " " + bytes(f, 1, 8, 273) + " " + bytes(f, 9, 6, 304);
            case 0x57:
                if (n < 4) return null;
                StringBuilder drive = new StringBuilder("Drive setup ").append(option(MODE, u(f, 0) >> 4));
                for (int i = 0; i < 8; i++)
                    drive.append(" ").append(327 + i).append('=').append((u(f,i/2) >> (4 - 4*(i%2))) & 15);
                if (n >= 5) drive.append(" 383=").append(u(f,4) & 15);
                return drive.append(VendorFields.driveSetup(f)).toString();
            case 0x58:
                if (n < 6) return null;
                StringBuilder shift = new StringBuilder("Shift light ").append(switchLabel(u(f, 0) & 15)).append(" · RPM");
                for (int i = 1; i <= 5; i++) shift.append(" ").append(rpm(u(f, i)));
                return shift + "\n335=" + (u(f,0) & 15) + " " + bytes(f, 1, 5, 336);
            case 0x59:
                return n < 3 ? null : "Launch control " + switchLabel(u(f, 0) & 15) + " · RPM " + rpm(u(f, 1)) + " · Line lock " + switchLabel(u(f, 2) & 15)
                        + " · Cooldown " + switchLabel(u(f, 2) >> 4)
                        + "\n341=" + (u(f,0) & 15) + " 342=" + u(f,1) + " 362=" + (u(f,2) & 15) + " 387=" + (u(f,2) >> 4)
                        + (n < 4 ? "" : " · 396=" + (u(f,3) & 1) + " 397=" + ((u(f,3) >> 1) & 1)
                            + " 398=" + ((u(f,3) >> 2) & 1) + " 399=" + ((u(f,3) >> 3) & 1)
                            + " 400=" + ((u(f,3) >> 4) & 1) + VendorFields.cooldown(u(f,3)));
            default: return null;
        }
    }
}

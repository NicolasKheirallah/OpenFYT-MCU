package org.openfyt.companion;

import static org.openfyt.companion.Wk2Vehicle.u;

/** Read-only settings reports for FYT base 374, variant 41. IDs are decimal SYU updates. */
final class Wk2Settings {
    // Activity_374_PanelButton lists these in P2 bit 7 to bit 0 order.
    private static final String[] PANEL = {
        "Auto start/stop", "Stability control", "Hill descent control", "Parking assist",
        "Eco mode", "Sport mode", "Collision warning", "Lane departure warning"
    };

    static String panel524(int bit) {
        return "2026 steering-wheel ON icon · " + (bit == 1 ? "highlighted" : "standard")
                + " · Base 373 reference STEER_MAIN · function unverified";
    }

    static String panelName(int code) { return PANEL[code - 514]; }

    static String hybridLabel(int code) {
        return code == 522 ? "Max regeneration" : "E-Save battery mode";
    }

    // DataPack forwards nonzero 370 values to UIPAJeepBrakeMode.initTip.
    // These are vendor messages, never commands or verified physical brake states.
    static String brakeMessage(int value) {
        switch (value) {
            case 0: return "No vendor prompt";
            case 1: return "Entry blocked · vehicle moving";
            case 2: return "Entry blocked · brake pedal pressed";
            case 3: return "Entry blocked · parking brake applied";
            case 4: return "Entry blocked · outside Park or Neutral";
            case 5: return "Exit blocked · vehicle moving";
            case 6: return "Exit prompt · pedal and parking brake switch";
            case 7: return "Retraction reported · reset prompt";
            case 8: return "Reset reported · service mode exited";
            default: return "Unknown vendor message";
        }
    }

    private final StringBuilder text = new StringBuilder();

    private void field(int code, String label, int value, String... options) {
        if (text.length() > 0) text.append('\n');
        text.append(code).append('=').append(value);
        if (!label.isEmpty()) text.append(" · ").append(label);
        if (value >= 0 && value < options.length) text.append(" · ").append(options[value]);
    }

    private void flag(int code, String label, int bits, int bit) {
        field(code, label, (bits >> bit) & 1, "off", "on");
    }

    private void flags(int first, int bits, String... names) {
        for (int i = 0; i < names.length; i++) flag(first + i, names[i], bits, i);
    }

    static String other(byte[] frame) {
        Wk2Settings s = new Wk2Settings();
        int bits = u(frame, 0);
        s.field(217, "Microphone", bits & 1, "built-in", "OEM");
        s.flag(357, "Steering wheel A/C controls", bits, 1);
        s.flag(358, "Beeper", bits, 2);
        // The vendor labels 416 on other variants only.
        s.field(416, "5D P1 · A/C mode on other variants only", u(frame, 1));
        return s.text.toString();
    }

    static String ambient(byte[] frame) {
        Wk2Settings s = new Wk2Settings();
        String[] effects = {"Road speed", "Engine RPM", "Accelerator", "Radar",
                "7-color fade", "7-color jump", "3-color fade", "3-color jump"};
        for (int i = 0; i < effects.length; i++) s.flag(199 + i, effects[i], u(frame, 0), 7 - i);
        s.field(207, "Ambient color", u(frame, 1), "off", "blue", "red", "green", "earth yellow",
                "orange", "pink", "purple", "light blue", "blue-green", "white");
        s.field(208, "Red", u(frame, 2));
        s.field(209, "Green", u(frame, 3));
        s.field(210, "Blue", u(frame, 4));
        return "Ambient lighting\n" + s.text;
    }

    private void delay(int code, String name, int raw, boolean power) {
        int value = power ? (raw == 3 ? 1 : raw == 20 ? 2 : raw == 40 ? 3 : 0)
                : (raw == 30 || raw == 60 || raw == 90 ? raw / 30 : 0);
        if (power && value == 0 && raw != 0 && (code == 302 || code == 303)) return;
        if (power) field(code, name, value, "0 s", "45 s", "5 min", "10 min");
        else field(code, name, value, "0 s", "30 s", "60 s", "90 s");
    }

    private void aux(int index, int bits) {
        int code = index < 4 ? 311 + index * 3 : 389 + (index - 4) * 3;
        String label = "AUX " + (index + 1);
        field(code, label + " type", bits & 1, "latching", "momentary");
        field(code + 1, label + " power", (bits >> 1) & 1, "battery", "ignition");
        flag(code + 2, label + " recall", bits, 2);
    }

    // Some reports are shorter than the full four-byte layout. Never synthesize absent fields.
    static String decode(byte[] f) {
        int n = f.length - 4;
        if (n < 2) return "";
        Wk2Settings s = new Wk2Settings();
        int a = u(f, 1);
        int b = n >= 3 ? u(f, 2) : -1;
        int c = n >= 4 ? u(f, 3) : -1;
        s.group(u(f, 0), a, b, c);
        return s.text.length() == 0 ? "" : "\n" + s.text;
    }

    private void group(int id, int a, int b, int c) {
        switch (id) {
            case 0x00:
                field(154, "Selection", (byte) a > 0 ? a - 1 : 1);
                if (b >= 0) field(417, "Cluster theme index", b);
                break;
            case 0x01:
                field(97, "Units", a & 1, "US", "metric");
                field(98, "Fuel economy", (a >> 1) & 3, "L/100 km", "km/L", "US mpg", "UK mpg");
                field(99, "Distance", (a >> 3) & 1, "km", "miles");
                field(100, "Temperature", (a >> 4) & 1, "°C", "°F");
                field(101, "Pressure", (a >> 5) & 3, "psi", "kPa", "bar");
                field(221, "Speed", a >> 7, "km/h", "mph");
                if (b < 0) break;
                field(360, "Power", b & 3, "hp (US)", "kW", "hp (UK)");
                field(361, "Torque", (b >> 2) & 1, "lb-ft", "Nm");
                break;
            case 0x02: flag(377, "Cluster fuel saver", a, 0); break;
            case 0x03: flag(168, "Trip B display", a, 0); break;
            case 0x10: flag(178, "Hill start assist", a, 0); break;
            case 0x20:
                flag(171, "Headlights with wipers", a, 7);
                delay(102, "Headlight delay", a & 127, false);
                if (b < 0) break;
                flag(103, "Flash on lock", b, 7);
                delay(104, "Approach lighting", b & 127, false);
                if (c < 0) break;
                flags(105, c, "Daytime lights", "Cornering lights", "Headlights with wipers", "Rearview mirror", "Auto high beams");
                field(110, "Headlight sensitivity", (c >> 5) & 3, "1", "2", "3");
                flag(111, "Greeting light", c, 7);
                break;
            case 0x21:
                if (c >= 0) field(179, "Interior lighting level", c & 15);
                break;
            case 0x30:
                flags(112, a, "Auto door locks", "Unlock on exit", "Flash on lock");
                field(115, "Lock horn", (a >> 3) & 3, "off", "first press", "second press");
                flag(116, "Key fob preferences", a, 5);
                flag(222, "Rear door alarm", a, 6);
                flag(117, "Liftgate alert", a, 7);
                if (b < 0) break;
                field(118, "First unlock", b & 1, "all doors", "driver door");
                flag(173, "Auto close", b, 1);
                flag(119, "Passive entry", b, 2);
                if (c >= 0) flags(120, c, "Remote start horn", "Remote door unlock");
                break;
            case 0x40:
                delay(122, "Headlight delay", a, false);
                if (b >= 0) delay(123, "Power delay", b, true);
                if (c < 0) break;
                flag(124, "Easy exit seats", c, 0);
                field(198, "Shutdown", (c >> 1) & 1, "ACC off and door open", "ACC off");
                break;
            case 0x41:
                delay(302, "Door open power delay", a, true);
                if (b >= 0) delay(303, "Door closed power delay", b, true);
                break;
            case 0x50:
                int trailer = a >> 4;
                field(174, "Trailer", trailer >= 1 && trailer <= 3 ? trailer - 1 : 3, "1", "2", "3", "4");
                field(175, "Brake type", (a & 15) <= 3 ? a & 15 : 0, "light electric", "heavy electric", "light electrohydraulic", "heavy electrohydraulic");
                if (b < 0) break;
                field(323, "Trailer length", b >> 7, "auto", "max");
                field(401, "Trailer name", b & 31, "—", "trailer", "boat", "car", "cargo", "dump", "equipment", "flatbed",
                        "gooseneck", "livestock", "horse", "motorcycle", "snowmobile", "travel", "utility", "fifth wheel");
                if (c < 0) break;
                field(402, "Axles", c >> 4);
                field(403, "Tire count index", c & 15, "0", "2", "4", "6", "8", "10", "12", "14", "16", "18", "20", "22", "24", "26", "28", "30");
                break;
            case 0x51: field(404, "Trailer tire target index", a); break;
            case 0x60:
                field(378, "Collision sensitivity", a & 3, "off", "near", "far");
                field(379, "Park assist", (a >> 2) & 3, "off", "sound", "sound and display");
                flag(380, "Steering headlights", a, 4);
                flag(381, "Auto heated seat and wheel", a, 5);
                flag(382, "SRT mode", a, 6);
                flag(386, "Adaptive headlights", a, 7);
                if (b < 0) break;
                field(414, "Parallel parking", b & 3, "off", "sound", "sound and display");
                field(415, "Parallel parking level", (b >> 2) & 3, "low", "medium", "high");
                break;
            case 0x70:
                if (b < 0) break;
                text.append("Shared FYT panel · WK2 mapping unverified");
                for (int i = 0; i < PANEL.length; i++)
                    field(514 + i, PANEL[i], (b >> (7 - i)) & 1, "unchecked", "checked");
                if (c >= 0) field(524, panel524(c >> 7), c >> 7);
                break;
            case 0x80:
                if (b < 0) break;
                field(522, "40 80 · P2 bit 7 (raw) · " + hybridLabel(522) + " (vendor)", b >> 7);
                field(523, "40 80 · P2 bit 6 (raw) · " + hybridLabel(523) + " (vendor)", (b >> 6) & 1, "Battery Save", "Battery Charge");
                break;
            case 0x90:
                field(125, "Auto seat and wheel comfort", a & 3, "off", "remote start", "all starts");
                break;
            case 0xA0:
                field(126, "ParkSense", a & 1, "sound", "sound and display");
                flags(127, a >> 1, "Rear ParkSense", "Dynamic guidelines", "Fixed guidelines", "Hill start assist");
                flag(220, "Tire fill assist", a, 5);
                field(131, "Blind spot warning", a >> 6, "off", "light", "light and chime");
                if (b < 0) break;
                field(132, "Front ParkSense volume", b & 3, "low", "medium", "high");
                field(133, "Rear ParkSense volume", (b >> 2) & 3, "low", "medium", "high");
                field(134, "Collision sensitivity", (b >> 4) & 1, "near", "far");
                field(135, "Collision response", (b >> 5) & 3, "off", "alarm", "brake", "alarm and brake");
                flag(136, "Tilt mirrors in reverse", b, 7);
                if (c < 0) break;
                field(137, "LaneSense strength", c & 3, "low", "medium", "high");
                flags(138, c >> 2, "Rain sensing wipers", "Rear ParkSense braking", "Auto parking brake");
                flag(219, "Front camera guidelines", c, 5);
                field(141, "Lane warning", c >> 6, "early", "middle", "late");
                break;
            case 0xA1:
                field(211, "Collision sensitivity", a >> 6, "near", "far", "middle");
                flag(212, "Paddle shifting", a, 3);
                field(213, "Power steering", a & 3, "standard", "sport", "comfort");
                if (b < 0) break;
                field(214, "LaneSense warning", b >> 6, "off", "sound", "sound and display");
                field(215, "LaneSense volume", (b >> 4) & 3, "low", "medium", "high");
                field(216, "Pedestrian braking", (b >> 2) & 3, "off", "brake", "alarm", "alarm and brake");
                if (c < 0) break;
                flag(324, "Cargo camera centerline", c, 7);
                flag(325, "Surround guidelines", c, 6);
                flag(326, "Rear guidance lights", c, 5);
                break;
            case 0xB0:
                field(142, "Compass point index", Math.min(a & 15, 8));
                flag(143, "Compass calibration", a, 4);
                if (b >= 0) field(144, "Compass deviation", b & 15);
                break;
            case 0xC0:
                flags(145, a, "Brake service", "Auto parking brake");
                flag(371, "Valet mode", a, 2);
                if (b < 0) break;
                field(147, "WIN_LIST · Raw byte, side steps in bits 0–1", b);
                field(218, "Power side steps", b & 1, "deploy", "retract");
                field(223, "Power side step", (b >> 1) & 1, "auto", "store");
                if (c >= 0) field(370, "40 C0 · P3 (raw) · Brake service (vendor) · " + brakeMessage(c), c);
                break;
            case 0xD0:
                flags(148, a, "Auto entry suspension", "Jack mode", "Transport mode", "Alignment mode");
                field(152, "Suspension messages", (a >> 4) & 1, "all", "warnings only");
                if (c >= 0) flags(224, c, "Flash on lowering", "Horn on lowering", "Aero mode");
                break;
            case 0xE0:
                aux(0, a);
                aux(1, a >> 4);
                if (b < 0) break;
                aux(2, b);
                aux(3, b >> 4);
                if (c < 0) break;
                aux(4, c);
                aux(5, c >> 4);
                break;
        }
    }
}

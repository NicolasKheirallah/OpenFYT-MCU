package org.openfyt.companion;

import static org.openfyt.companion.Wk2Vehicle.u;

/** Read-only labels from the LiJun CAN application. A callback number is local to a profile. */
final class VendorFields {
    private static String option(int value, String... names) {
        return value < names.length && names[value] != null ? names[value] : "code " + value;
    }

    private static String state(int bit) { return bit == 1 ? "on" : "off"; }

    private static boolean paFord(int profile) {
        int variant = profile >>> 16;
        return (profile & 65535) == 374 && ((variant >= 44 && variant <= 61) || (variant >= 65 && variant <= 76));
    }

    static String ac416(int profile, byte[] f) {
        if (!paFord(profile) || f[1] != 0x5D || f.length < 6) return null;
        int value = u(f,1);
        return "5D · Ford A/C selector · 416=" + value + " · "
                + option(value, "14 Hand", "14 Auto", "16 Hand", "16 Auto", "18 Hand");
    }

    // Only the base-374 Ford entries routed to PAFordAllIndexActi and the
    // base-160 variants listed by ConstGolf.isRZCGolf in the 2026 build.
    static String status490(int profile, byte[] f) {
        int base = profile & 65535, variant = profile >>> 16;
        if (paFord(profile)
                && f[1] == 0x4C && f.length >= 5) {
            int value = u(f,0);
            String message;
            switch (value) {
                case 1: message = "Incorrect entry"; break;
                case 2: message = "Code added"; break;
                case 3: message = "Code erased"; break;
                case 4: message = "Edit selection"; break;
                case 13: message = "Factory entry screen"; break;
                case 14: message = "Confirmation mismatch"; break;
                case 15: message = "New entry screen"; break;
                default: message = "Unknown status";
            }
            return "4C · Ford door keypad · 490=" + value + " · " + message;
        }
        if (base == 160 && variant <= 62 && variant != 1 && variant != 6 && variant != 17
                && variant != 19 && variant != 59 && f[1] == 0x40 && f.length >= 8 && u(f,0) == 0x30) {
            int value = (u(f,3) >> 2) & 3;
            return "40 30 · RZC 2026 attention warning sensitivity · 490=" + value
                    + " · " + option(value, "Low", "Medium", "High");
        }
        return null;
    }

    static String rearMedia(int cd, int flags, int source) {
        return "\nVendor CD · " + option(cd, "No disc", "Loading", "Reading", "Playing", "Paused", "Ejecting", "Error")
                + " · Shuffle " + state((flags >> 2) & 1)
                + ((flags & 8) == 0 ? " · Front media" : " · Rear media")
                + " · Source " + option(source, "Disc", "AV1", "AV2", "HDMI 1", "HDMI 2")
                + "\nVendor media route (353 or 354) · "
                + ((flags & 0x18) != 0 ? "Car UI" : "Rear speakers page eligible");
    }

    static String screen(int flags) {
        return "\nRear screen " + state(flags >> 7) + " · Remote lock " + state((flags >> 6) & 1)
                + " · " + option((flags >> 4) & 3, "Rear Aux", "Front Source", "Front Aux");
    }

    static String hybrid(int value) {
        return " · Vendor hybrid · " + option(value, "Engine 4WD", "Battery 2WD", "Hybrid 2WD",
                "Engine charging battery", "Engine 2WD", "Auto stop", "Idle", "Battery 4WD",
                "Battery charging", "Battery 2WD", "Hybrid 4WD", "Engine idle");
    }

    static String eSave(int flags) {
        return "\nE-Save · Battery Charge " + state((flags >> 1) & 1) + " · Battery Save " + state(flags & 1);
    }

    private static String rpm(int index, int start, int max) {
        return index > max ? "code " + index : (start + index * 250) + " rpm";
    }

    static String raceSettings(byte[] f) {
        int a = u(f,0), b = u(f,1);
        String[] handling = {"Track", "Sport", "Street"};
        StringBuilder text = new StringBuilder("\nVendor drive mode ")
                .append(option(a >> 6, "Default", "Track", "Sport", "Custom"))
                .append(" · Transmission ").append(option((a >> 4) & 3, handling))
                .append(" · Traction ").append(option((a >> 2) & 3, handling))
                .append(" · Suspension ").append(option(a & 3, handling))
                .append(" · Steering ").append(option(b >> 6, handling))
                .append("\nPaddles ").append(state((b >> 5) & 1))
                .append(" · Eco ").append(state((b >> 4) & 1))
                .append(" · Launch selection ").append((b & 8) == 0 ? "Cancel" : "Activate")
                .append(" · Launch range ").append(rpm(u(f,2), 1500, 8))
                .append("\nShift light ").append(state((b >> 2) & 1));
        for (int i = 0; i < 5; i++)
            text.append(" · Gear ").append(i == 4 ? "5–8" : Integer.toString(i+1))
                    .append(' ').append(rpm(u(f,i+3), 2000, 17));
        return text.toString();
    }

    static String driveSetup(byte[] f) {
        int a = u(f,0), b = u(f,1), c = u(f,2), d = u(f,3);
        return "\nTransmission " + option(a & 15, null, "Sport", "Tow", "Snow", "Auto", "Custom",
                "Mud/Sand", "Rock", "Baja", "Track", "Eco", "Street")
                + " · Paddles " + option(b >> 4, "Off", "On")
                + " · AWD " + option(b & 15, null, "Track", "Sport", "Street", "50/50")
                + " · Stability " + option(c >> 4, null, "Track", "Sport", "Street", "Full", "Rock", "Baja")
                + "\nSuspension " + option(c & 15, null, "Track", "Sport", "Street", "Baja")
                + " · Steering " + option(d >> 4, null, "Track", "Sport", "Street", "Rock")
                + " · Eco " + option(d & 15, "Off", "On")
                + (f.length < 9 ? "" : " · Race indicator " + option(u(f,4) & 15, "Off", "Track", "Sport"));
    }

    static String cooldown(int flags) {
        // The vendor binds 397 and 398 to the same button. Do not merge the bits.
        return "\nCooldown indicators · Engine off " + (flags & 1)
                + " · Hood ajar (397/398) " + ((flags >> 1) & 1) + "/" + ((flags >> 2) & 1)
                + ((flags & 6) == 2 || (flags & 6) == 4 ? " · bits differ" : "")
                + " · Battery status " + ((flags >> 3) & 1) + " · System status " + ((flags >> 4) & 1);
    }
}

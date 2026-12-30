package org.openfyt.companion;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import static org.openfyt.companion.Wk2Vehicle.u;
import static org.openfyt.companion.Wk2Vehicle.word;

/** Read-only projections of base 374 radio, CD and input reports. */
final class Wk2Media {
    private static String text(byte[] f, int offset, boolean unicode) {
        return new String(f, 3 + offset, f.length - 4 - offset,
                unicode ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8)
                .replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
    }

    private static String time(byte[] f, int p) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d", u(f,p), u(f,p+1), u(f,p+2));
    }

    // Use independent slots for each preset and metadata kind. Keep only the
    // latest indexed CD list item so arbitrary list indices cannot grow the UI.
    static int slot(int type, byte[] f) {
        if (f.length > 4) {
            int id = u(f, 0);
            if (type == 0x19 && id >= 1 && id <= 10) return 768 + id;
            if (type == 0x44 && id >= 1 && id <= 4) return 1024 + id;
        }
        return type;
    }

    static String decode(int type, byte[] f) {
        int n = f.length - 4;
        if (n == 0) return null;
        int a = u(f, 0);
        switch (type) {
            case 0x10:
                switch (a) {
                    case 1: case 2: return "Radio request " + a;
                    case 4: return "Video request";
                    case 3: return "Input 3 · FYT key 54";
                    case 5: return "Input 5 · FYT key 76";
                    case 6: return "Input 6 · FYT key 53";
                    case 7: return "Input 7 · FYT key 1";
                    case 8: return "Input 8 · CarLink request";
                    default: return null;
                }
            case 0x11:
                return "Audio source flag " + a + (a == 1 ? " · source 5" : " · current source");
            case 0x19:
                if (a < 1 || a > 10) return null;
                return "Radio frequency " + a + " (" + (429 + a) + ") · " + text(f, 1, false);
            case 0x20:
                return n >= 2 ? key(a, u(f,1)) : null;
            case 0x41:
                return "Turn signal flags · right " + ((a >> 6) & 1) + " · left " + (a >> 7);
            case 0x42:
                if (n < 3) return null;
                int flags = u(f,1);
                return "CD state 181=" + a + " · repeat 182=" + (flags & 1)
                        + " · random 183=" + ((flags >> 1) & 1)
                        + " · 352=" + ((flags >> 2) & 1) + " 353=" + ((flags >> 3) & 1)
                        + " 354=" + ((flags >> 4) & 1) + " 356=" + u(f,2) + VendorFields.rearMedia(a, flags, u(f,2));
            case 0x43:
                if (n < 10) return null;
                // ActivityPA_Peep_RearSpeaker clears track and both clocks when 190 is FFFF.
                if (word(f,0) == 0xFFFF) return "CD track unavailable";
                return "CD track " + word(f,0) + " / " + word(f,8)
                        + " · elapsed " + time(f,5) + " · total " + time(f,2);
            case 0x44:
                if (n < 4 || (n & 1) != 0) return null;
                String value = text(f, 4, true);
                if (a == 1) return "CD title (192) · " + value;
                if (a == 2) return "CD album (193) · " + value;
                if (a == 3) return "CD artist (194) · " + value;
                if (a == 4 && word(f,2) > 0) return "CD list (355) #" + word(f,2) + " · " + value;
                return null;
            case 0x4C:
                return "490=" + a + " · WK2 meaning unverified";
            default:
                return null;
        }
    }

    private static final int[] KEYS = {-1,7,8,4,3,-1,12,2,13,18,26,-1,-1,-1,-1,-1,-1,-1,
            16,12,25,6,16,-1,-1,-1,-1,0,-1,-1,-1,-1,0};

    private static String key(int id, int value) {
        String prefix = "Key " + id + " · ";
        switch (id) {
            case 23: return prefix + "Volume +" + value;
            case 24: return prefix + "Volume −" + value;
            case 25: return prefix + "FYT key 31 × " + value;
            case 26: return prefix + "FYT key 30 × " + value;
            case 64: return prefix + "Off-road page (310) · " + value;
            case 65: return prefix + "Race options (359) · " + value;
            case 66: return prefix + "Drive mode request · " + value;
            case 67: return prefix + "Race options (384) · " + value;
            default:
                if (id >= KEYS.length || KEYS[id] < 0) return prefix + "value " + value;
                return prefix + "FYT key " + KEYS[id] + " · "
                        + (value == 0 ? "release" : value == 1 ? "press" : "value " + value);
        }
    }
}

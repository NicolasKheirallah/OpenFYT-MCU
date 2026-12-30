package org.openfyt.companion;

import java.util.TreeSet;

/** Compare two vendor callback tables for the same profile. No automatic
 * selection. A replayed value or shared zero can match either table. */
final class Wk2Layouts {
    private static final long WINDOW_NS = 250_000_000L;
    private static final class Pair {
        final int code;
        long time;
        int value, matched, total;
        boolean waiting, fromFrame;

        Pair(int code) { this.code = code; }

        void sample(long now, int next, boolean frame) {
            if (waiting && frame != fromFrame && now >= time && now - time <= WINDOW_NS) {
                total++;
                if (next == value) matched++;
                waiting = false;
            } else {
                time = now;
                value = next;
                fromFrame = frame;
                waiting = true;
            }
        }

        void append(StringBuilder s) {
            s.append(code).append(' ');
            if (total == 0) s.append("—");
            else s.append(matched).append('/').append(total);
        }
    }

    private static final class Field {
        final String label;
        final int type, offset, mask, shift;
        final Pair lijun, alternate;
        Field(String label, int type, int offset, int mask, int shift, int current, int other) {
            this.label = label;
            this.type = type;
            this.offset = offset;
            this.mask = mask;
            this.shift = shift;
            lijun = new Pair(current);
            alternate = new Pair(other);
        }
    }

    // Only fields with explicit byte locations in both tables. In particular,
    // the D30 names do not prove that the alternate parser reads frame 33.
    private final Field[] fields = {
        new Field("42 media", 0x42, 1, 8, 3, 353, 341),
        new Field("42 route flag", 0x42, 1, 16, 4, 354, 342),
        new Field("59 hood bit 1", 0x59, 3, 2, 1, 397, 385),
        new Field("59 hood bit 2", 0x59, 3, 4, 2, 398, 386),
        new Field("4C status", 0x4C, 0, 255, 0, 490, 478),
        new Field("5D selector", 0x5D, 1, 255, 0, 416, 404),
        new Field("40 C0 message", 0x40, 3, 255, 0, 370, 358),
        new Field("12 rear right", 0x12, 7, 65535, 0, 409, 397),
        new Field("13 hybrid", 0x13, 0, 255, 0, 410, 398),
        new Field("60 left G", 0x60, 4, 65535, 0, 365, 353),
        new Field("60 right G", 0x60, 6, 65535, 0, 366, 354)
    };

    static int[] subscriptions(int[] passive) {
        TreeSet<Integer> codes = new TreeSet<>();
        for (int id : passive) codes.add(id);
        for (Field f : new Wk2Layouts().fields) {
            codes.add(f.lijun.code);
            codes.add(f.alternate.code);
        }
        for (int id : Wk2Reports.subscriptions()) codes.remove(id);
        int[] result = new int[codes.size()];
        int i = 0;
        for (int id : codes) result[i++] = id;
        return result;
    }

    void boundary() {
        for (Field f : fields) f.lijun.waiting = f.alternate.waiting = false;
    }

    void callback(long time, int code, int value) {
        if (value < 0 || value > 65535) return;
        for (Field f : fields) {
            if (f.lijun.code == code) f.lijun.sample(time, value, false);
            if (f.alternate.code == code) f.alternate.sample(time, value, false);
        }
    }

    void frame(long time, byte[] packet) {
        int length = packet.length - 4;
        for (Field f : fields) {
            if (packet[1] != f.type || length <= f.offset) continue;
            if (f.type == 0x40 && (packet[3] & 255) != 0xC0) continue;
            if (f.type == 0x42 && length < 3) continue;
            if (f.type == 0x60 && length < 16) continue;
            if (f.mask == 65535 && length <= f.offset + 1) continue;
            int value = f.mask == 65535 ? Wk2Vehicle.word(packet, f.offset)
                    : (Wk2Vehicle.u(packet, f.offset) & f.mask) >> f.shift;
            f.lijun.sample(time, value, true);
            f.alternate.sample(time, value, true);
        }
    }

    String summary() {
        StringBuilder s = new StringBuilder();
        for (Field f : fields) {
            if (f.lijun.total + f.alternate.total == 0) continue;
            if (s.length() == 0) s.append("\nCallback tables · LiJun / alternate (U_CNT_MAX 487)")
                    .append("\nEqual values / pairs within 250 ms · matches alone cannot identify a build");
            s.append('\n').append(f.label).append(" · ");
            f.lijun.append(s);
            s.append(" | ");
            f.alternate.append(s);
        }
        return s.toString();
    }
}

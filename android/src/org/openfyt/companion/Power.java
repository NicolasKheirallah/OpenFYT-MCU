package org.openfyt.companion;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** F6 v1. Offsets include the opcode on the wire, exclude it in Policy. */
final class Power {
    static final String[] STATES = {"Off", "Starting", "Running", "Cranking", "Retained Accessory",
            "Suspend Pending", "Fast Sleep", "Deep Sleep", "Low Battery Shutdown", "Wake", "Fault Recovery"};
    /** IPM_RUNNING in STATES. The raw power state in F6 04 uses other numbers: there PWR_RUN is 3. */
    static final int RUNNING = 2;
    static final String[] PROFILES = {"Stock", "Economy", "Balanced", "Fast Resume", "Custom"};
    static final String[] MODES = {"Stock", "Immediate", "Fast resume", "Timed deep", "Adaptive"};
    static final String[] ERRORS = {"Unknown", "Wrong command length", "Value outside MCU range",
            "Maintenance arm missing or expired", "Vehicle moving", "Calibration required"};
    static String reason(boolean wake, int code) {
        String[] names = wake
                ? new String[] {"None", "Power on", "Ignition", "Valid CAN", "Watchdog", "Unexpected wake"}
                : new String[] {"None", "ACC timeout", "Driver door", "Immediate", "Fast sleep expired",
                          "Parking limit", "Low battery", "Android timeout", "Host request", "Wake loop",
                          "Fault"};
        return code < names.length ? names[code] : "Unknown #" + code;
    }
    static void check(boolean ok, String why) {
        if (!ok)
            throw new IllegalArgumentException(why);
    }
    static final class Policy extends Reply {
        final int[] b = new int[36];
        Policy() {
            super(1);
        }
        Policy(Policy p) {
            this();
            System.arraycopy(p.b, 0, b, 0, 36);
        }
        boolean same(Policy p) {
            return p != null && Arrays.equals(b, p.b);
        }
        int get(int i) {
            int v = b[i];
            if (i == 4 || i == 8 || i == 22 || i == 24 || i == 26 || i == 28)
                v += 256 * b[i + 1];
            return i == 28 ? (short) v : v;
        }
        void set(int i, int v) {
            b[i] = v & 255;
            if (i == 4 || i == 8 || i == 22 || i == 24 || i == 26 || i == 28)
                b[i + 1] = (v >>> 8) & 255;
        }
        int mv(int raw) {
            return Math.max(0, Math.min(30000, (raw * get(26) >> 8) + get(28)));
        }
        int adc(int mv) {
            return Math.max(0, ((mv - get(28)) * 256 + get(26) / 2) / get(26));
        }
        static final int[] MIN = {
                0, 0, 0, 0, 0, 0, 0, 5, 0, 0, 0, 5, 5, 2, 0, 2, 0, 5, 0, 2, 2, 40, 9000, 0, 9001};
        static final int[] MAX = {1, 4, 127, 4, 1800, 0, 100, 180, 1440, 0, 168, 255, 150, 100, 10, 20, 120,
                255, 4, 200, 40, 115, 13000, 0, 14500};
        void validate(int legacyLow) {
            for (int v : b) check(v >= 0 && v <= 255, "Invalid byte");
            if (same(new Policy()))
                return;
            check(b[0] == 1, "Unsupported policy version");
            for (int i = 1; i <= 24; i++)
                if (MAX[i] > 0)
                    check(get(i) == 0 || get(i) >= MIN[i] && get(i) <= MAX[i], "Invalid policy field " + i);
            for (int i = 31; i < 36; i++) check(b[i] == 0, "Reserved field set");
            check(legacyLow + b[20] <= 140, "F1 cutoff + hysteresis exceeds 140 ADC");
            check(b[30] == 0 ? get(26) == 0 && get(28) == 0
                             : b[30] == 1 && get(26) >= 10000 && Math.abs(get(28)) <= 5000,
                    "Invalid calibration");
            int lo = get(22), hi = get(24);
            if (lo + hi != 0) {
                check(b[30] == 1, "Calibrate before setting mV limits");
                check(lo >= 9000 && hi > lo, "Set both limits with recovery above cutoff");
                check(adc(lo) >= 40 && adc(hi) <= 250 && adc(hi) > adc(lo),
                        "Limits must resolve to distinct ADC counts within 40–250");
            }
        }
        // Exact v1 preset prefixes for preview and read-back verification only.
        static final int[][] PRESETS = {{},
                {1, 1, 121, 1, 60, 0, 2, 45, 0, 0, 0, 15, 30, 15, 4, 5, 15, 120, 2, 0, 8, 0},
                {1, 2, 125, 4, 44, 1, 2, 60, 30, 0, 48, 15, 40, 15, 5, 5, 15, 60, 2, 0, 8, 0},
                {1, 3, 121, 2, 88, 2, 2, 60, 120, 0, 72, 10, 40, 15, 5, 5, 15, 60, 2, 0, 8, 0}};
        Policy profile(int id) {
            check(id >= 0 && id <= 4, "Unknown profile");
            if (id == 0)
                return new Policy();
            Policy p = new Policy(this);
            if (id == 4) {
                p.b[0] = 1;
                p.b[1] = 4;
            } else
                System.arraycopy(PRESETS[id], 0, p.b, 0, 22);
            return p;
        }
        Policy clear() {
            Policy p = new Policy(this);
            Arrays.fill(p.b, 22, 31, 0);
            return p;
        }
        Policy fit(int a, int x, int c, int y) {
            check(a > 0 && c > 0 && a < 255 && c < 255 && a != c && x > 0 && x <= 30000 && y > 0
                            && y <= 30000,
                    "Use two distinct, unsaturated readings and meter values in mV");
            int scale = (int) Math.round(256.0 * (y - x) / (c - a)), offset = x - (a * scale >> 8);
            check(scale >= 10000 && scale <= 65535 && Math.abs(offset) <= 5000,
                    "Scale or offset outside MCU range");
            Policy p = b[0] == 0 ? profile(4) : new Policy(this);
            p.set(26, scale);
            p.set(28, offset);
            p.b[30] = 1;
            p.validate(0);
            check(Math.abs(p.mv(c) - y) <= 1, "Reference mismatch");
            return p;
        }
    }
    static final class Request {
        final int sub;
        final byte[] frame;
        final int ack;
        private Request(int s, int response, int... args) {
            sub = s;
            ack = response;
            byte[] p = new byte[args.length + 2];
            p[0] = (byte) 246;
            p[1] = (byte) s;
            for (int i = 0; i < args.length; i++) {
                check(args[i] >= 0 && args[i] <= 255, "Invalid byte");
                p[i + 2] = (byte) args[i];
            }
            frame = OpenFytProtocol.frame(p);
        }
        boolean matches(Ack a) {
            return sub == a.sub && ack == a.value;
        }
    }
    enum Read {
        CAPS(0),
        POLICY(1),
        LIVE(4),
        SUPPLY(5),
        STATS(6),
        HISTORY(7),
        CAL(9),
        TIMERS(12);
        final int id;
        Read(int i) {
            id = i;
        }
        Request request() {
            return new Request(id, -1);
        }
    }
    static Request update(int off, int val) {
        check(off >= 0 && off < 36 && (off < 22 || off > 30), "Coupled or protected field");
        return new Request(2, off * 256 + val, off, val);
    }
    static Request write(Policy p) {
        p.validate(0);
        return new Request(3, 0, p.b);
    }
    static Request select(int id) {
        check(id >= 0 && id < 5, "Unknown profile");
        return new Request(8, id, id);
    }
    static Request arm() {
        return new Request(10, 2, 0);
    }
    static Request commit(Policy p) {
        p.validate(0);
        check(p.b[30] == 1, "Missing calibration");
        return new Request(10, 0, 1, p.b[27], p.b[26], p.b[29], p.b[28]);
    }
    static Request clear() {
        return new Request(10, 0, 2);
    }
    static Request reset() {
        return new Request(11, 0);
    }
    static abstract class Reply {
        final int sub;
        Reply(int s) {
            sub = s;
        }
    }
    static final class Failure extends Reply {
        final int code;
        Failure(int s, int v) {
            super(s);
            code = v;
        }
    }
    static final class Ack extends Reply {
        final int value;
        Ack(int s, int v) {
            super(s);
            value = v;
        }
    }
    static final class Caps extends Reply {
        int version, policy, size, max, history;
        long mask;
        Caps() {
            super(0);
        }
        boolean supported() {
            return version == 1 && policy == 1 && size == 36 && max <= 4 && history <= 8;
        }
        boolean has(int bit) {
            return (mask & bit) != 0;
        }
    }
    static final class Live extends Reply {
        int state, previous, wire, profile, flags, wake, shutdown, raw, filtered, mv, trend;
        boolean acc, door, cal;
        Live() {
            super(4);
        }
    }
    static final class Supply extends Reply {
        int raw, filtered, min, max, crank, mv, minMv, maxMv, crankMv, trend, faults, lows;
        boolean cal, fault;
        Supply() {
            super(5);
        }
    }
    static final class Stats extends Reply {
        int ignition, doors, cranks, lastMs, maxMs, ackMs, failures, unexpected, loops;
        long parked;
        long[] seconds = new long[11];
        Stats() {
            super(6);
        }
    }
    static final class Event {
        long uptime;
        boolean wake;
        int reason, state, adc;
    }
    static final class History extends Reply {
        Event[] events;
        History() {
            super(7);
        }
    }
    static final class Calibration extends Reply {
        Policy data = new Policy();
        int raw, mv;
        Calibration() {
            super(9);
        }
    }
    static final class Timers extends Reply {
        int state, flags, crankMs;
        long rap, suspend, sleep, parkSeconds, lock;
        Timers() {
            super(12);
        }
        /** F6 0C bit 1 covers PWR_ASK..PWR_SUSPEND (IPM_SUSPEND_PENDING=5); the whole window is suspend pending. */
        boolean asked() { return (flags & 2) != 0; }
        boolean suspendPending() { return asked(); }
        boolean running() { return state == RUNNING; }
    }
    private final ByteBuffer in;
    private Power(byte[] p) {
        in = ByteBuffer.wrap(p);
    }
    int u() {
        return in.get() & 255;
    }
    int word() {
        return in.getShort() & 65535;
    }
    long wide() {
        return in.getInt() & 0xffffffffL;
    }
    int limit(int n) {
        int v = u();
        check(v <= n, "Invalid F6 field");
        return v;
    }
    boolean bit() {
        return limit(1) == 1;
    }
    int trend() {
        int t = in.get();
        check(Math.abs(t) <= 1, "Invalid trend");
        return t;
    }
    static void voltage(boolean valid, int mv) {
        check(mv <= (valid ? 30000 : 0), "Invalid voltage");
    }
    static Reply parse(byte[] p) {
        check(p != null && p.length >= 2 && p[0] == (byte) 246, "Invalid F6 header");
        return new Power(p).decode();
    }
    private Reply decode() {
        u();
        int s = u();
        int[] lengths = {11, 38, 4, 3, 18, 23, 69, 0, 3, 15, 3, 3, 27};
        if (s == 255) {
            check(in.remaining() == 2, "Invalid error length");
            return new Failure(u(), u());
        }
        check(s <= 12 && (s == 7 ? in.capacity() >= 4 : in.capacity() == lengths[s]),
                "Invalid F6 command or length");
        if (s >= 4 && s <= 7 || s == 9 || s == 12)
            check(u() == 1, "Unknown telemetry version");
        switch (s) {
            case 0:
                Caps c = new Caps();
                c.version = u();
                c.policy = u();
                c.size = u();
                c.mask = wide();
                c.max = u();
                c.history = u();
                return c;
            case 1:
                Policy p = new Policy();
                for (int i = 0; i < 36; i++) p.b[i] = u();
                p.validate(0);
                return p;
            case 2:
                int off = limit(35);
                check(off < 26 || off > 30, "Protected offset");
                return new Ack(s, off * 256 + u());
            case 3:
            case 11:
                return new Ack(s, limit(0));
            case 8:
                return new Ack(s, limit(4));
            case 10:
                int a = limit(2);
                check(a != 1, "Unknown maintenance response");
                return new Ack(s, a);
            case 4:
                Live l = new Live();
                l.state = limit(10);
                l.previous = limit(10);
                l.wire = limit(10);
                l.profile = limit(4);
                l.flags = limit(127);
                l.wake = u();
                l.shutdown = u();
                l.acc = bit();
                l.door = bit();
                l.raw = u();
                l.filtered = u();
                l.mv = word();
                l.trend = trend();
                l.cal = bit();
                check(l.cal == ((l.flags & 64) != 0), "Calibration mismatch");
                voltage(l.cal, l.mv);
                return l;
            case 5:
                Supply v = new Supply();
                v.raw = u();
                v.filtered = u();
                v.min = u();
                v.max = u();
                v.crank = u();
                v.mv = word();
                v.minMv = word();
                v.maxMv = word();
                v.crankMv = word();
                v.trend = trend();
                v.cal = bit();
                v.fault = bit();
                v.faults = word();
                v.lows = word();
                voltage(v.cal, v.mv);
                voltage(v.cal && v.min != 255, v.minMv);
                voltage(v.cal, v.maxMv);
                voltage(v.cal && v.crank != 255, v.crankMv);
                return v;
            case 6:
                Stats t = new Stats();
                t.ignition = word();
                t.doors = word();
                t.cranks = word();
                t.lastMs = word();
                t.maxMs = word();
                t.ackMs = word();
                t.failures = word();
                t.unexpected = word();
                t.loops = word();
                t.parked = wide();
                for (int i = 0; i < 11; i++) t.seconds[i] = wide();
                return t;
            case 7:
                History h = new History();
                int count = limit(8);
                check(in.remaining() == 8 * count, "History count mismatch");
                h.events = new Event[count];
                for (int i = 0; i < count; i++) {
                    Event e = h.events[i] = new Event();
                    e.uptime = wide();
                    int k = limit(2);
                    check(k != 0, "Unknown event");
                    e.wake = k == 1;
                    e.reason = u();
                    e.state = limit(10);
                    e.adc = u();
                }
                return h;
            case 9:
                Calibration cal = new Calibration();
                Policy d = cal.data;
                d.b[0] = 1;
                d.b[30] = limit(1);
                d.set(26, word());
                d.set(28, word());
                d.set(22, word());
                d.set(24, word());
                d.validate(0);
                cal.raw = u();
                cal.mv = word();
                check(cal.mv == d.mv(cal.raw), "Calibration formula mismatch");
                return cal;
            default:
                Timers r = new Timers();
                r.state = limit(10);
                r.rap = wide();
                r.suspend = wide();
                r.sleep = wide();
                r.parkSeconds = wide();
                r.crankMs = word();
                r.lock = wide();
                r.flags = limit(31);
                return r;
        }
    }
}

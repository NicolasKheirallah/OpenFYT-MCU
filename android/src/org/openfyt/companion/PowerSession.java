package org.openfyt.companion;

import static org.openfyt.companion.Power.*;
import static org.openfyt.companion.Power.Read.*;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Main-thread state machine. Only the transfer fence is read on SerialLink's writer. */
final class PowerSession {
    static final long FAIL_COOLDOWN_MS = 45000L;
    interface Port {
        boolean send(byte[] frame, BooleanSupplier valid, Runnable failed);
    }
    final Port port;
    PowerSession(Port port, java.util.function.LongSupplier clock) {
        this.port = port;
        this.clock = clock;
    }
    boolean connected, missing;
    volatile boolean moving, vehicle;
    private boolean isolatedBench;
    private boolean f5Valid, f5Moving, f1Valid, f1Moving;
    private long f5At, f1At;
    private final java.util.function.LongSupplier clock;
    int epoch, legacyLow = -1;
    volatile long vehicleAt;
    long wall;
    Caps caps;
    Policy current, base, draft;
    Live live;
    Supply supply;
    Timers timers;
    Stats stats;
    History history;
    Calibration calibration;
    String notice = "";
    final long[] at = new long[13], due = new long[13];
    final int[] failures = new int[13];
    private volatile int token;
    private Request pending, action;
    private Policy expected, before;
    private long deadline, armed;
    private enum Phase { IDLE, CHECK, ARM, WRITE, VERIFY, CAL_READBACK }
    private Phase phase = Phase.IDLE;
    boolean busy() {
        return phase != Phase.IDLE;
    }
    boolean dirty() {
        return draft != null && !draft.same(base);
    }
    boolean conflict() {
        return dirty() && !base.same(current);
    }
    boolean ready() {
        return connected && !missing && caps != null && caps.supported();
    }
    boolean fresh(int s, long now) {
        return ready() && at[s] > 0 && now - at[s] < (s == 4 || s == 12 ? 3500 : 12000);
    }
    boolean stationary(long now) { return canConfirm(now); }
    /** True only with a genuine stationary vehicle proof (not the isolated-bench fallback). */
    boolean vehicleStationary(long now) {
        if (moving || vehicleAt <= 0 || now < vehicleAt || now - vehicleAt >= 3500 || !vehicle)
            return false;
        boolean f5Fresh = f5Valid && !f5Moving && f5At > 0 && now >= f5At && now - f5At < 3500;
        if (f5Fresh) return true;
        return f1Valid && !f1Moving && f1At > 0 && now >= f1At && now - f1At < 3500
                && fresh(4, now) && fresh(12, now)
                && live != null && live.acc && !live.door;
    }
    boolean canConfirm(long now) {
        if (moving || vehicleAt <= 0 || now < vehicleAt || now - vehicleAt >= 3500)
            return false;
        boolean f5Fresh = f5Valid && !f5Moving && f5At > 0 && now >= f5At && now - f5At < 3500;
        boolean f5StatusFresh = !f5Moving && f5At > 0 && now >= f5At && now - f5At < 3500;
        if (!vehicle) {
            // Isolated bench: a fresh non-moving F5 status without a valid speed report allows
            // operator-declared bench confirmation. With no F5 at all there is no bench proof.
            return f5StatusFresh || (f5At == 0 && f1At == 0 && !moving);
        }
        if (f5Fresh)
            return true;
        // CAN-less builds: F1 06 stationary injection plus fresh F6 04 (acc/door) and F6 0C.
        return f1Valid && !f1Moving && f1At > 0 && now >= f1At && now - f1At < 3500
                && fresh(4, now) && fresh(12, now)
                && live != null && live.acc && !live.door;
    }
    void canStatus(boolean valid, boolean isMoving, long now) {
        f5Valid = valid;
        f5Moving = isMoving;
        f5At = now;
        refreshVehicle(now);
    }
    void vehicleState(boolean isMoving, long now) {
        f1Valid = !isMoving;
        f1Moving = isMoving;
        f1At = now;
        refreshVehicle(now);
    }
    /** Recomputes the stationary proof whenever F5 00, F1 06, F6 04 or F6 0C arrives. */
    void refreshVehicle(long now) {
        boolean f5Fresh = f5At > 0 && now >= f5At && now - f5At < 3500;
        boolean f1Fresh = f1At > 0 && now >= f1At && now - f1At < 3500;
        moving = (f5Moving && f5Fresh) || (f1Moving && f1Fresh);
        boolean f5 = f5Valid && f5Fresh && !f5Moving;
        boolean lean = f1Valid && f1Fresh && !f1Moving
                && fresh(4, now) && fresh(12, now)
                && live != null && live.acc && !live.door;
        vehicle = !moving && (f5 || lean);
        if (vehicleAt > 0 && now < vehicleAt) vehicleAt = 0;   // clock moved backwards
        if (f5)
            vehicleAt = f5At;
        else if (lean)
            vehicleAt = f1At;
        else if (!moving && f5Fresh)
            vehicleAt = f5At;   // fresh non-moving F5 status with no valid speed proof: bench only
        else if (f5At > 0 || f1At > 0)
            vehicleAt = 0;      // proof existed and was lost or expired
    }
    void link(boolean on) {
        boolean interrupted = busy();
        stop(interrupted ? "Interrupted. Write unverified. Read MCU before retrying."
                         : notice.contains("unverified") ? notice : "");
        epoch++;
        connected = on;
        missing = false;
        caps = null;
        current = null;
        vehicle = moving = false;
        f5Valid = f5Moving = f1Valid = f1Moving = false;
        f5At = f1At = 0;
        vehicleAt = 0;
        legacyLow = -1;
        supply = null;
        timers = null;
        history = null;
        stats = null;
        calibration = null;
        Arrays.fill(at, 0);
        Arrays.fill(due, 0);
        Arrays.fill(failures, 0);
        if (!dirty())
            base = draft = null;
    }
    void reload() {
        base = current;
        draft = current == null ? null : new Policy(current);
    }
    void stop(String why) {
        token++;
        waiting = false;
        pending = action = null;
        phase = Phase.IDLE;
        notice = why;
    }
    void fail(String why) {
        if (pending != null) {
            int id = pending.sub;
            if (++failures[id] >= 3)
                due[id] = clock.getAsLong() + FAIL_COOLDOWN_MS;
        }
        if (busy()) {
            at[1] = 0;
            due[1] = 0;
            why += " · Change unverified";
        }
        stop(why);
    }
    boolean send(Request q, long now) {
        pending = q;
        deadline = now + 1400;
        int id = ++token;
        boolean guarded = phase == Phase.ARM || phase == Phase.WRITE;
        boolean bench = isolatedBench;
        long until = guarded ? Math.min(deadline, Math.max(vehicleAt, 0) + 3500) : deadline;
        if (!port.send(q.frame, () -> id == token && clock.getAsLong() < until
                                && (!guarded || (!moving && vehicle != bench)), () -> {
                if (token == id)
                    fail("USB transfer failed");
            })) {
            fail("USB unavailable");
            return false;
        }
        return true;
    }
    void start(Request q, Policy source, Policy target, long now, boolean bench) {
        if (q.sub == 10 && q.frame[6] == 1 && live != null && (live.flags & 16) != 0) {
            notice = "ADC fault. Calibration stopped.";
            return;
        }
        if (busy() || !fresh(1, now) || !fresh(4, now) || !canConfirm(now) || (vehicle == bench)
                || !source.same(current) || conflict()) {
            notice = "Check stationary vehicle signal and refresh policy first";
            return;
        }
        try {
            target.validate(legacyLow < 0 ? 105 : legacyLow);
        } catch (IllegalArgumentException ex) {
            notice = ex.getMessage();
            return;
        }
        isolatedBench = bench;
        before = source;
        expected = target;
        action = q;
        phase = Phase.CHECK;
        notice = "Checking MCU configuration…";
        // Finish a pending background read first. Never use it as the write preflight.
        if (pending == null)
            send(POLICY.request(), now);
        else
            waiting = true;
    }
    private boolean waiting;
    void tick(long now, int section, boolean dashboard) {
        if (!connected || missing)
            return;
        refreshVehicle(now);
        if (pending != null) {
            if (now >= deadline)
                fail("Timeout on F6 " + Integer.toHexString(pending.sub));
            return;
        }
        if (caps == null) {
            poll(CAPS, now, 1800);
            return;
        }
        if (!ready() || section < 0 && !dashboard)
            return;
        if (poll(LIVE, now, dashboard ? 2000 : 1000))
            return;
        if (poll(POLICY, now, 6000) || dashboard)
            return;
        if ((section == 0 || section == 2) && poll(TIMERS, now, 1000))
            return;
        if ((section == 3 || section == 4 || section == 7) && poll(SUPPLY, now, 2000))
            return;
        if ((section == 4 || section == 5) && poll(STATS, now, 3000))
            return;
        if (section == 6 && caps.has(128))
            poll(HISTORY, now, 5000);
        if (section == 7 && caps.has(4))
            poll(CAL, now, 2000);
    }
    boolean poll(Read r, long now, int period) {
        if (now < due[r.id])
            return false;
        if (send(r.request(), now))
            due[r.id] = now + period;
        return true;
    }
    /** Requests one fresh read immediately for a safety interlock; never clobbers a pending exchange. */
    boolean refresh(Read r, long now) {
        if (!connected || missing || busy() || pending != null || caps == null || !caps.supported())
            return false;
        due[r.id] = 0;
        return poll(r, now, 0);
    }
    void receive(byte[] frame, long now, long date) {
        if (pending == null)
            return;
        Reply r;
        try {
            r = parse(frame);
        } catch (IllegalArgumentException ex) {
            fail(ex.getMessage());
            return;
        }
        if (r.sub != pending.sub)
            return;
        if (now >= deadline) {
            fail("Late response");
            return;
        }
        if (r instanceof Failure) {
            int code = ((Failure) r).code;
            fail(code > 0 && code < ERRORS.length ? ERRORS[code] : "MCU error " + code);
            return;
        }
        if (r instanceof Ack && !pending.matches((Ack) r))
            return;
        if (r instanceof History && ((History) r).events.length > caps.history) {
            fail("History exceeds capabilities");
            return;
        }
        if (r instanceof Live && ((Live) r).profile > caps.max
                || r instanceof Policy && ((Policy) r).b[1] > caps.max) {
            fail("Profile exceeds capabilities");
            return;
        }
        token++;
        pending = null;
        at[r.sub] = now;
        failures[r.sub] = 0;
        refreshVehicle(now);
        if (r instanceof Caps)
            caps = (Caps) r;
        if (r instanceof Policy) {
            current = (Policy) r;
            if (!dirty() && !current.same(base))
                reload();
        }

        if (r instanceof Live) {
            live = (Live) r;
            wall = date;
        }
        if (r instanceof Timers)
            timers = (Timers) r;
        if (r instanceof Supply)
            supply = (Supply) r;
        if (r instanceof Stats)
            stats = (Stats) r;
        if (r instanceof History)
            history = (History) r;
        if (r instanceof Calibration)
            calibration = (Calibration) r;
        if (!busy()) {
            if (notice.equals("Timeout on F6 " + Integer.toHexString(r.sub)))
                notice = "";
            return;
        }
        if (waiting) {
            waiting = false;
            send(POLICY.request(), now);
            return;
        }
        if (phase == Phase.VERIFY && expected.same(current) && action.sub == 10) {
            phase = Phase.CAL_READBACK;
            send(CAL.request(), now);
            return;
        }
        if (phase == Phase.CAL_READBACK) {
            for (int i = 22; i <= 30; i++)
                if (calibration.data.b[i] != expected.b[i]) {
                    fail("Calibration read-back mismatch");
                    return;
                }
        }
        if (phase == Phase.VERIFY || phase == Phase.CAL_READBACK) {
            if (expected.same(current)) {
                reload();
                at[4] = at[5] = 0;
                stop("Verified in MCU memory");
            } else
                stop("Verification failed · Policy differs from request");
            due[4] = due[9] = due[5] = 0;
            return;
        }
        if (phase == Phase.WRITE) {
            phase = Phase.VERIFY;
            send(POLICY.request(), now);
            return;
        }
        if (!canConfirm(now) || vehicle == isolatedBench || !before.same(current) || !fresh(4, now)) {
            fail("Movement signal lost or policy changed");
            return;
        }
        if (phase == Phase.CHECK && action.sub == 10) {
            phase = Phase.ARM;
            armed = now;
            send(arm(), now);
            return;
        }
        if (phase == Phase.ARM && now - armed >= 5000) {
            fail("Maintenance window expired");
            return;
        }
        phase = Phase.WRITE;
        send(action, now);
    }
    long remaining(long ms, long now) {
        return Math.max(0, ms - (fresh(12, now) ? now - at[12] : 0));
    }
}

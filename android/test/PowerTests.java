package org.openfyt.companion;

import static org.openfyt.companion.Power.*;

import java.io.*;
import java.util.*;

public class PowerTests {
    static byte[] msg(int... v) {
        byte[] b = new byte[v.length + 1];
        b[0] = (byte) 246;
        for (int i = 0; i < v.length; i++) b[i + 1] = (byte) v[i];
        return b;
    }
    static byte[] packet(int sub, int len) {
        byte[] p = new byte[len];
        p[0] = (byte) 246;
        p[1] = (byte) sub;
        p[2] = 1;
        return p;
    }
    static void invalid(Runnable r) {
        try {
            r.run();
            throw new AssertionError("Expected rejection");
        } catch (IllegalArgumentException ok) {
        }
    }
    static void rejectLengths(byte[] frame) {
        for (int i = 0; i < frame.length; i++) {
            byte[] shortFrame = Arrays.copyOf(frame, i);
            invalid(() -> parse(shortFrame));
        }
        invalid(() -> parse(Arrays.copyOf(frame, frame.length + 1)));
    }
    static void protocol() {
        byte[] l = packet(4, 18);
        l[16] = -1;
        for (int i = 0; i < 11; i++) {
            l[3] = (byte) i;
            Live v = (Live) parse(l);
            assert v.state == i && v.trend == -1;
        }
        l[4] = 11;
        invalid(() -> parse(l));
        l[4] = 0;
        l[2] = 2;
        invalid(() -> parse(l));
        byte[] h = packet(7, 4);
        assert ((History) parse(h)).events.length == 0;
        byte[] full = packet(7, 68);
        full[3] = 8;
        for (int i = 8; i < 68; i += 8) full[i] = 1;
        assert ((History) parse(full)).events.length == 8;
        rejectLengths(full);
        full[3] = 9;
        invalid(() -> parse(full));
        full[3] = 7;
        invalid(() -> parse(full));
        byte[] stats = packet(6, 69);
        Arrays.fill(stats, 3, 69, (byte) 255);
        Stats st = (Stats) parse(stats);
        assert st.loops == 65535 && st.parked == 4294967295L && st.seconds[10] == 4294967295L;
        rejectLengths(stats);
        byte[] wire = OpenFytProtocol.frame(stats);
        for (int i = 0; i < wire.length; i++) {
            OpenFytProtocol.ParseResult partial = OpenFytProtocol.parseFrames(Arrays.copyOf(wire, i));
            assert partial.payloads.isEmpty() && partial.leftover.length == i;
        }
        wire[73] ^= 1;
        assert OpenFytProtocol.parseFrames(wire).payloads.isEmpty();
        for (int i = 1; i <= 5; i++) assert ((Failure) parse(msg(255, 10, i))).code == i;
        assert !((Caps) parse(msg(0, 2, 1, 36, 0, 0, 0, 255, 4, 8))).supported();
        byte[] timers = packet(12, 27);
        timers[7] = 7;
        timers[19] = 10;
        timers[21] = -1;
        Timers t = (Timers) parse(timers);
        assert t.rap == 7 && t.parkSeconds == 10 && t.crankMs == 255;
        Policy p = new Policy().fit(110, 10950, 140, 13950);
        assert p.get(26) == 25600 && p.get(28) == -50;
        p.set(22, 11000);
        p.set(24, 12000);
        p.validate(64);
        for (int i = 1; i < 5; i++) {
            Policy q = p.profile(i);
            q.validate(64);
            assert q.get(28) == -50 && q.get(22) == 11000;
        }
        assert p.profile(0).same(new Policy()) && p.clear().get(22) == 0;
        p.set(24, 11001);
        invalid(() -> write(p));
        p.set(24, 10999);
        invalid(() -> write(p));
        p.set(24, 12000);
        p.b[35] = 1;
        invalid(() -> write(p));
        p.b[35] = 0;
        p.b[20] = 40;
        invalid(() -> p.validate(105));
        invalid(() -> update(26, 3));
        invalid(() -> update(23, 1));
        invalid(() -> select(5));
        invalid(() -> new Policy().fit(120, 12000, 120, 12500));
        Policy stock = new Policy();
        stock.set(22, 11000);
        stock.set(24, 12500);
        invalid(() -> write(stock));
    }
    static byte[] policy(Policy p) {
        byte[] b = Arrays.copyOfRange(write(p).frame, 4, 42);
        b[1] = 1;
        return b;
    }
    static void session() {
        List<byte[]> sent = new ArrayList<>();
        PowerSession s = new PowerSession((f, v, e) -> {
            sent.add(f);
            return true;
        }, () -> 1);
        s.link(true);
        s.missing = true;
        s.tick(100, 0, false);
        assert sent.isEmpty();
        s.link(true);
        s.tick(100, 0, false);
        s.receive(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8), 101, 1);
        s.tick(200, 0, false);
        s.receive(packet(4, 18), 201, 1);
        s.tick(300, 0, false);
        s.receive(policy(new Policy()), 301, 1);
        s.tick(400, 0, false);
        s.receive(packet(12, 27), 401, 1);
        assert s.remaining(1000, 701) == 700 && !s.fresh(12, 5000);
        s.canStatus(true, false, 450);
        Policy p = s.current.profile(2);
        s.start(select(2), s.current, p, 500, false);
        s.receive(policy(new Policy()), 501, 1);
        s.receive(msg(8, 3), 502, 1);
        assert s.busy();
        s.receive(msg(8, 2), 503, 1);
        s.receive(msg(8, 2), 504, 1);
        assert s.busy();
        s.receive(policy(p), 505, 1);
        assert !s.busy() && s.current.same(p) && s.notice.startsWith("Verified");
        s.at[4] = 509;
        s.start(reset(), p, new Policy(), 510, false);
        s.receive(policy(p), 511, 1);
        s.receive(msg(11, 0), 512, 1);
        s.receive(policy(p), 513, 1);
        assert s.notice.contains("failed");
        s.start(clear(), p, p.clear(), 520, false);
        s.receive(policy(p), 521, 1);
        int count = sent.size();
        s.receive(msg(10, 2), 5522, 1);
        assert !s.busy() && sent.size() == count;
        s.at[1] = 530;
        s.start(reset(), p, new Policy(), 540, false);
        s.receive(policy(p), 541, 1);
        assert s.busy();
        s.link(false);
        s.receive(msg(11, 0), 542, 1);
        assert !s.busy() && s.notice.contains("unverified") && !s.fresh(4, 543);
        s.link(true);
        assert s.caps == null && s.current == null && s.live != null;
        for (int i = 0; i < 20; i++) s.tick(600 + i * 2000, 0, false);
        assert s.failures[0] == 3 && s.due[0] > 0 && s.due[0] < Long.MAX_VALUE
                && s.due[0] <= 1 + PowerSession.FAIL_COOLDOWN_MS;
        // Bounded cooldown expires, the read retries, and a valid reply recovers capabilities.
        s.tick(50000, 0, false);
        s.receive(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8), 50001, 1);
        assert s.caps != null && s.failures[0] == 0;
        // Reconnect drops the cooldown immediately.
        s.link(false);
        s.link(true);
        assert s.due[0] == 0 && s.failures[0] == 0;
    }
    static void sendAndProof() {
        // Failed port admission must not advance due[], so the next tick retries.
        PowerSession s = new PowerSession((f, v, e) -> false, () -> 100);
        s.link(true);
        s.tick(100, 0, false);
        assert s.due[0] == 0 && s.failures[0] == 1;
        // Stationary proof without F5 00: F1 06 stationary + fresh F6 04 (acc/door) + F6 0C.
        List<byte[]> sent = new ArrayList<>();
        PowerSession p = new PowerSession((f, v, e) -> {
            sent.add(f);
            return true;
        }, () -> 100);
        p.link(true);
        p.caps = (Caps) parse(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8));
        Policy base = new Policy(), target = base.fit(100, 9900, 150, 14900);
        p.current = base;
        p.reload();
        p.vehicleState(false, 1000);
        assert !p.canConfirm(1000);
        p.tick(1000, 0, false);
        byte[] live = packet(4, 18);
        live[10] = 1; // acc on, door closed
        p.receive(live, 1001, 1);
        p.tick(1002, 0, false);
        p.receive(policy(base), 1003, 1);
        p.tick(1004, 0, false);
        p.receive(packet(12, 27), 1005, 1);
        assert p.vehicle && !p.moving && p.canConfirm(1008);
        // A moving F1 06 report fails closed even if F6 04/0C are fresh.
        p.vehicleState(true, 1009);
        assert p.moving && !p.vehicle && p.vehicleAt == 0 && !p.canConfirm(1009);
        p.vehicleState(false, 1010);
        assert p.vehicle && p.vehicleAt == 1010;
        assert p.canConfirm(1011);
        p.start(select(2), base, target, 1012, false);
        assert p.busy();
    }
    static void benchAndProof() {
        List<byte[]> sent = new ArrayList<>();
        PowerSession s = new PowerSession((f, v, e) -> {
            sent.add(f);
            return true;
        }, () -> 1000);
        s.link(true);
        s.caps = (Caps) parse(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8));
        Policy base = new Policy(), target = base.fit(100, 9900, 150, 14900);
        s.current = base;
        s.reload();
        s.at[1] = s.at[4] = 1000;
        // No F5 or F1 06 proof at all: F6 changes are disabled.
        assert !s.canConfirm(1000) && s.vehicleAt == 0;
        s.start(commit(target), base, target, 1000, true);
        assert !s.busy() && s.notice.contains("Check stationary");
        // Fresh F5 status valid=false/moving=false, no valid speed feed: isolated bench only.
        s.canStatus(false, false, 1000);
        assert !s.vehicle && !s.moving && s.vehicleAt == 1000;
        assert s.canConfirm(1000) && s.canConfirm(4499) && !s.canConfirm(4500) && !s.canConfirm(999);
        assert !s.vehicleStationary(1000) && !s.vehicleStationary(4499);
        s.start(commit(target), base, target, 1000, false);
        assert !s.busy() && s.notice.contains("Check stationary");
        s.start(commit(target), base, target, 1000, true);
        assert s.busy() && sent.size() == 1 && Arrays.equals(sent.get(0), Read.POLICY.request().frame);
        s.receive(policy(base), 1001, 1);
        assert s.busy() && sent.size() == 2 && Arrays.equals(sent.get(1), arm().frame);
        s.receive(msg(10, 2), 1002, 1);
        assert s.busy() && sent.size() == 3 && Arrays.equals(sent.get(2), commit(target).frame);
        // Proof loss clears vehicleAt and blocks further confirmation.
        s.canStatus(true, true, 1010);
        assert s.moving && !s.vehicle && s.vehicleAt == 0 && !s.canConfirm(1010);

        PowerSession p = new PowerSession((f, v, e) -> true, () -> 1000);
        p.link(true);
        p.caps = (Caps) parse(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8));
        // Valid F5 stationary proof, then expiry clears vehicleAt.
        p.canStatus(true, false, 1000);
        assert p.vehicle && !p.moving && p.vehicleAt == 1000 && p.canConfirm(1000) && p.vehicleStationary(1000);
        p.refreshVehicle(4499);
        assert p.vehicle && p.canConfirm(4499);
        p.refreshVehicle(4500);
        assert !p.vehicle && p.vehicleAt == 0 && !p.canConfirm(4500);
        // Negative clock / age guard.
        p.canStatus(true, false, 5000);
        assert p.vehicleAt == 5000 && p.canConfirm(5000);
        assert !p.canConfirm(4999);
        p.refreshVehicle(4999);
        assert p.vehicleAt == 0 && !p.canConfirm(4999);
        // Fresh moving F5 is not a proof; a later fresh stationary status restores it.
        p.canStatus(true, true, 2000);
        assert p.moving && !p.vehicle && p.vehicleAt == 0 && !p.canConfirm(2000);
        p.canStatus(true, false, 3000);
        assert p.vehicle && p.vehicleAt == 3000 && p.canConfirm(3000);
        // Fresh non-moving F5 without a valid speed feed is bench-only and expires.
        p.canStatus(false, false, 4000);
        assert !p.vehicle && !p.moving && p.vehicleAt == 4000 && p.canConfirm(4000) && p.canConfirm(7499);
        assert !p.vehicleStationary(4000) && !p.vehicleStationary(7499);
        p.refreshVehicle(7500);
        assert p.vehicleAt == 0 && !p.canConfirm(7500);
        // F1 06 moving report loses proof and clears vehicleAt.
        p.vehicleState(true, 8000);
        assert p.moving && !p.vehicle && p.vehicleAt == 0 && !p.canConfirm(8000);
    }
    static void maintenance() {
        List<byte[]> sent = new ArrayList<>();
        PowerSession s = new PowerSession((f, v, e) -> {
            sent.add(f);
            return true;
        }, () -> 100);
        s.link(true);
        s.caps = (Caps) parse(msg(0, 1, 1, 36, 0, 0, 0, 255, 4, 8));
        Policy base = new Policy(), p = base.fit(100, 9900, 150, 14900);
        s.current = base;
        s.reload();
        s.at[1] = s.at[4] = s.vehicleAt = 100;
        s.start(commit(p), base, p, 110, false);
        assert sent.isEmpty();
        s.moving = true;
        s.start(commit(p), base, p, 110, true);
        assert sent.isEmpty();
        s.moving = false;
        s.start(commit(p), base, p, 111, true);
        s.receive(policy(base), 112, 1);
        assert Arrays.equals(sent.get(1), arm().frame);
        s.receive(msg(10, 2), 113, 1);
        assert Arrays.equals(sent.get(2), commit(p).frame);
        s.receive(msg(10, 2), 114, 1);
        assert sent.size() == 3;
        s.receive(msg(10, 0), 115, 1);
        s.receive(policy(p), 116, 1);
        assert s.busy();
        s.receive(msg(9, 1, 1, 100, 0, 255, 156, 0, 0, 0, 0, 100, 38, 172), 117, 1);
        assert s.notice.startsWith("Verified") && !s.busy();
        s.draft.b[6] = 9;
        s.at[4] = 118;
        s.start(write(s.draft), p, s.draft, 120, true);
        int n = sent.size();
        s.receive(policy(p.profile(1)), 121, 1);
        assert s.conflict() && s.draft.b[6] == 9 && !s.busy() && n == sent.size();
        s.reload();
        assert !s.conflict() && !s.dirty();
        s.due[4] = 1000;
        s.tick(125, 0, false);
        s.receive(policy(p.profile(1)), 126, 1);
        s.start(reset(), s.current, new Policy(), 130, true);
        s.link(true);
        assert !s.busy() && s.notice.contains("unverified");
        s.tick(200, 0, false);
        s.receive(msg(0, 2, 1, 36, 0, 0, 0, 255, 4, 8), 201, 1);
        n = sent.size();
        s.tick(5000, 0, false);
        assert n == sent.size();
    }
    static void cross(String exe) throws Exception {
        List<Request> list = new ArrayList<>();
        for (Read r : Read.values()) list.add(r.request());
        Policy cal = new Policy().fit(110, 10950, 140, 13950);
        Collections.addAll(list, update(6, 2), write(new Policy()), arm(), commit(cal), Read.CAL.request());
        for (int i = 1; i <= 4; i++) Collections.addAll(list, select(i), Read.POLICY.request());
        Collections.addAll(list, arm(), clear(), select(0), reset(), Read.POLICY.request());
        Process proc = new ProcessBuilder(exe).start();
        try (OutputStream out = proc.getOutputStream()) {
            for (Request r : list) {
                out.write(r.frame.length);
                out.write(r.frame);
            }
        }
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int b;
        while ((b = proc.getInputStream().read()) >= 0) data.write(b);
        assert proc.waitFor() == 0;
        int i = 0, id = 0;
        Policy expected = cal;
        for (byte[] packet : OpenFytProtocol.parseFrames(data.toByteArray()).payloads) {
            if (packet[0] != (byte) 246)
                continue;
            Request q = list.get(i++);
            Reply r = parse(packet);
            rejectLengths(packet);
            assert r.sub == q.sub && !(r instanceof Failure) : "Unexpected reply " + Arrays.toString(packet);
            if (r instanceof Ack)
                assert q.matches((Ack) r);
            if (r instanceof Calibration && i > 8)
                assert ((Calibration) r).data.get(28) == -50;
            if (q.sub == 8) {
                id = q.ack;
                expected = expected.profile(id);
            }
            if (r instanceof Policy && i > 8)
                assert expected.same((Policy) r) : "Profile " + id;
        }
        assert i == list.size() : i + " replies";
    }
    public static void main(String[] args) throws Exception {
        protocol();
        session();
        sendAndProof();
        benchAndProof();
        maintenance();
        if (args.length > 0)
            cross(args[0]);
        System.out.println("PowerTests passed" + (args.length > 0 ? " with N32 core" : ""));
    }
}

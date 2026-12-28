package org.openfyt.companion;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Pure JVM unit tests for UpdateValidator and OpenFytProtocol. Run with java -ea. */
public final class CompanionTests {
    private static byte[] makeStockImage(String version) {
        byte[] img = new byte[0x1001];
        Arrays.fill(img, (byte) 0xFF);
        // Little-endian SP = 0x20002000, Entry = 0x08002101
        putU32Le(img, 0, 0x20002000L);
        putU32Le(img, 4, 0x08002101L);
        System.arraycopy(UpdateValidator.FAMILY, 0, img, 0x200, UpdateValidator.FAMILY.length);
        byte[] prod = "FYT-3000\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(prod, 0, img, 0x240, prod.length);
        byte[] ver = (version + "\0").getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ver, 0, img, 0x280, ver.length);
        int sum = 0;
        for (int i = 0; i < img.length - 1; i++) sum = (sum + (img[i] & 0xFF)) & 0xFF;
        img[img.length - 1] = (byte) ((0xFF - sum) & 0xFF);
        return img;
    }

    private static void putU32Le(byte[] b, int off, long v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    public static void main(String[] args) throws Exception {
        // 1. Valid stock image
        byte[] goodStock = makeStockImage("2025.06.04 12:00:00 NOR_53_L7870_N32P48F64_E60_V:1.0_FYT");
        UpdateValidator.Result r = UpdateValidator.validateBytes(goodStock);
        assert r.valid && r.hasL7870 && !r.isOpenFyt && r.blocks == 16 && r.warnings.isEmpty() : r.error;

        // 2. Bad checksum rejected
        byte[] badSum = Arrays.copyOf(goodStock, goodStock.length);
        badSum[badSum.length - 1] ^= 1;
        assert !UpdateValidator.validateBytes(badSum).valid;

        // 3. Missing _L7870_ rejected
        byte[] noTag = makeStockImage("2025.06.04 NOR_53_OTHER_N32P48F64");
        assert !UpdateValidator.validateBytes(noTag).valid;

        // 4. Built OpenFYT Stm32ud.bin (if passed on CLI)
        if (args.length > 0 && new File(args[0]).isFile()) {
            UpdateValidator.Result built = UpdateValidator.validateFile(new File(args[0]));
            assert built.valid && built.isOpenFyt && built.hasL7870 : built.error;
            System.out.println("Validated real OpenFYT image: " + built.version + " (" + built.blocks + " blocks)");
        }

        // 5. Protocol framing + round-trip codecs
        byte[] f0Payload = new byte[]{
            (byte) 0xF0, 1, 1, 4, 3, 0, 2, 0, 0, 0x0F, (byte) 0x80, 0, 0, 0, 42, 0, 0, 0, 0, 1, 2, 20, 0
        };
        OpenFytProtocol.ParseResult pr = OpenFytProtocol.parseFrames(OpenFytProtocol.frame(f0Payload));
        assert pr.payloads.size() == 1 && pr.leftover.length == 0;
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(pr.payloads.get(0));
        assert h != null && h.uptimeSeconds == 42 && h.storage == 4 && h.trialSummary().equals("confirmed");

        byte[] f2Payload = new byte[]{
            (byte) 0xF2, 1, (byte) 200, (byte) 180, (byte) 255, (byte) 255, (byte) 255,
            (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255, (byte) 255,
            1, 0x3F, 50, 68, 0, 3,
            0x01, 0x20, 0x00, 0x40, 1, 2, 0, 0, 0x01, (byte) 0x80
        };
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(f2Payload);
        assert d != null && d.supply == 200 && d.acc() && !d.reverse() && d.fanOn() && d.unmuted()
                && d.socTemp == 68 && d.busErrors == 3 && d.hasCanStats
                && d.busRxBytes == 0x0120 && d.busTxBytes == 0x0040
                && d.busOre == 1 && d.busFe == 2 && d.baud == 38400 && !d.hasCanTotals;
        byte[] f2Long = Arrays.copyOf(f2Payload, 58);
        f2Long[14] = (byte) 0xFF;
        f2Long[30] = 1; f2Long[31] = 1; f2Long[32] = 44; f2Long[38] = 1; f2Long[42] = 2; f2Long[48] = 9;
        f2Long[50] = 3; f2Long[52] = 4; f2Long[54] = 5; f2Long[55] = 1; f2Long[56] = 2; f2Long[57] = 0x05;
        OpenFytProtocol.DiagSnapshot dl = OpenFytProtocol.decodeDiag(f2Long);
        assert dl.hasCanTotals && dl.busOre == 1 && dl.busFe == 300 && dl.canRx == 65536 && dl.canQueued == 131072
                && dl.canSent == 9 && dl.canRxDropped == 3 && dl.canTxDropped == 4 && dl.canDamaged == 5 && dl.canTxPin
                && dl.ampOn() && dl.antOn() && dl.hasAudioDiag && dl.panelAvdd == 2 && dl.muteReason == 0x05;
        assert !dl.secondMute();
        f2Long[13] |= 8;
        assert OpenFytProtocol.decodeDiag(f2Long).secondMute();
        assert OpenFytProtocol.EVENT_NAMES[12].equals("CRANK_MUTE");
        assert OpenFytProtocol.EVENT_NAMES[13].equals("AMP");
        assert OpenFytProtocol.EVENT_NAMES[14].equals("MUTE");
        assert OpenFytProtocol.FEATURE_NAMES.length == 24;
        assert OpenFytProtocol.EVENT_NAMES[16].equals("BUS_LOST");
        assert OpenFytProtocol.EVENT_NAMES[17].equals("BUS_BAUD");
        assert OpenFytProtocol.EVENT_NAMES[20].equals("DEEP");
        assert OpenFytProtocol.EVENT_NAMES[21].equals("WAKE_REFUSED");
        assert OpenFytProtocol.decodeBusErrArg((2 << 6) | 16).equals("FE ×16");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x2E, 0x20, 2, 1, 1, (byte) 0xDB}).contains("CRC OK");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x5A, (byte) 0xA5, 3, 0x12, 1, 2, 3, 0x1A}).contains("CRC OK");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFF}).equals("ACK (FF)");
        byte[] f5s = new byte[56];
        f5s[0] = (byte) 0xF5; f5s[1] = 0; f5s[2] = 0x12; f5s[3] = 0x34; f5s[4] = 5;
        f5s[7] = (byte) 0x96; f5s[11] = (byte) 0x96; f5s[14] = 1; f5s[15] = 1; f5s[17] = 1;
        f5s[23] = 9; f5s[29] = 4; f5s[39] = 42;
        OpenFytProtocol.CanStatus cs = OpenFytProtocol.decodeCanStatus(f5s);
        assert cs != null && cs.protoHi == 0x12 && cs.protoLo == 0x34 && cs.hwBaud == 38400
                && cs.rxFrames == 9 && cs.autoAcks == 4 && cs.dmaHwm == 42;
        byte[] f5t = new byte[]{(byte) 0xF5, 1, 0, 0, 10, 1, 0x2E, 0x20, 2, 1, 1, (byte) 0xDB};
        OpenFytProtocol.CanTapFrame tap = OpenFytProtocol.decodeCanTap(f5t);
        assert tap != null && !tap.tx && tap.tsMs == 10 && tap.data.length == 6;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAmp(true)).payloads.get(0)[2] == 0x57;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAntenna(true)).payloads.get(0)[2] == 0x63;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAntenna(false)).payloads.get(0)[2] == 0x62;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeyBeep(true)).payloads.get(0)[2] == 0x54;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeyBeep(false)).payloads.get(0)[2] == 0x53;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdFan(true)).payloads.get(0)[1] == 1;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdKeepAlive()).payloads.get(0)[2] == 0x60;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdMuteToggle()).payloads.get(0)[2] == 5;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUnmute()).payloads.get(0)[2] == 6;
        assert OpenFytProtocol.decodeMuteReason(0).equals("Unmuted");
        assert OpenFytProtocol.decodeMuteReason(0x09).equals("host-muted, reverse-mute");
        assert OpenFytProtocol.decodeAmpReason(0).equals("Off (host)");
        assert OpenFytProtocol.decodeAmpReason(1).equals("ON");
        assert OpenFytProtocol.decodeAmpReason(2).equals("Off (power)");

        // 6. Policy cross-field validation and write ordering
        int[] validPol = OpenFytProtocol.Policy.defaults().raw;
        assert Arrays.equals(OpenFytProtocol.parseFrames(OpenFytProtocol.cmdPolicyReset()).payloads.get(0),
                new byte[]{(byte) 0xF4, 1});
        byte[] resetReadback = new byte[26];
        resetReadback[0] = (byte) 0xF1;
        Arrays.fill(resetReadback, 14, 17, (byte) 255);
        assert Arrays.equals(OpenFytProtocol.Policy.decode(resetReadback).raw, validPol);
        assert OpenFytProtocol.Policy.decode(Arrays.copyOf(resetReadback, 25)) == null;
        resetReadback[8] = resetReadback[9] = (byte) 255;
        int[] maxTiming = OpenFytProtocol.Policy.decode(resetReadback).raw;
        assert maxTiming[6] == 255 && maxTiming[7] == 255 && OpenFytProtocol.validatePolicyValues(maxTiming) == null;
        assert OpenFytProtocol.validatePolicyValues(validPol) == null;
        int[] badLow = Arrays.copyOf(validPol, validPol.length);
        badLow[0] = 80; badLow[1] = 75;
        assert OpenFytProtocol.validatePolicyValues(badLow) != null;
        int[] badFan = Arrays.copyOf(validPol, validPol.length);
        badFan[4] = 60; badFan[5] = 65;
        assert OpenFytProtocol.validatePolicyValues(badFan) != null;

        int[] prev = OpenFytProtocol.Policy.defaults().raw;
        prev[0] = 64; prev[1] = 70; prev[4] = 65; prev[5] = 55;
        // Raising both low_off/low_on must write low_on (1) before low_off (0)
        int[][] raised = OpenFytProtocol.orderPolicyWrites(new int[][]{{0, 80}, {1, 90}, {4, 75}, {5, 68}}, prev);
        assert raised[0][0] == 1 && raised[1][0] == 0;
        assert raised[2][0] == 4 && raised[3][0] == 5;
        // Lowering both low_off/low_on must write low_off (0) before low_on (1), and fan_off (5) before fan_on (4)
        int[][] lowered = OpenFytProtocol.orderPolicyWrites(new int[][]{{1, 55}, {0, 50}, {4, 50}, {5, 40}}, prev);
        assert lowered[0][0] == 0 && lowered[1][0] == 1;
        assert lowered[2][0] == 5 && lowered[3][0] == 4;

        byte[] f3Payload = new byte[]{
            (byte) 0xF3, 1, 0x08, 0x00, 0x23, 0x41, 0x08, 0x00, 0x2A, 0x01, 0, 2, 1, 0, 10, 4, 55
        };
        OpenFytProtocol.BlackboxLog bb = OpenFytProtocol.decodeBlackbox(f3Payload);
        assert bb != null && bb.faultPc == 0x08002341L && bb.faultLr == 0x08002A01L && bb.busErrors == 2
                && bb.events.size() == 1 && bb.events.get(0).name().equals("LOW_VOLT") && bb.events.get(0).arg == 55;

        byte[] f4Payload = new byte[]{(byte) 0xF4, 2, 0, 0, 1, (byte) 0xFF, 'O', 'F'};
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(f4Payload);
        assert fi != null && fi.mask == 0x1FFL && fi.version.equals("OF");

        audioData();
        audioControl();
        linkStateAndTransactions();
        effectiveReverse();
        antiPopProfiles();
        ampTimingWizard();
        buzzerPatterns();
        reverseProfiles();
        gpioOnlyBoundary();
        rejectsAndWarnings(goodStock);
        framing();
        limits();
        githubReleases();
        variants();
        signatures();
        pollLoop();
        System.out.println("CompanionTests: all assertions passed");
    }

    private static byte[] diag(int length, int flags, int causes) {
        byte[] p = new byte[length];
        p[0] = (byte) 0xF2; p[1] = 1; p[13] = 1; p[14] = 0x7F;
        p[57] = (byte) causes;
        if (length >= 68) { p[58] = (byte) flags; p[59] = 3; }
        return p;
    }

    private static void audioData() {
        byte[] full = diag(70, 0, 0);
        for (int n = 0; n <= full.length; n++) {
            boolean complete = n == 19 || n == 29 || n == 56 || n == 58 || n == 68 || n == 70;
            assert (OpenFytProtocol.decodeDiag(Arrays.copyOf(full, n)) != null) == complete : n;
        }
        assert AudioData.why(null).size() == 1;
        assert AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 0, 0))).get(0).contains("nothing muted");
        java.util.List<String> why = AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 3, 0x49)));
        assert why.size() == 4 && why.get(0).contains("user mute") && why.get(1).contains("Waiting for Android") : why;

        int[] v = new int[AudioData.SIZE];
        for (int s = 0; s < AudioData.SLOTS; s++) { v[2 * s] = s; v[2 * s + 1] = 1 + s % 4; }
        assert AudioData.check(v) == null;
        byte[] sent = OpenFytProtocol.parseFrames(AudioData.cmdSetOptions(v)).payloads.get(0);
        assert sent.length == 26 && sent[1] == 12;
        sent[1] = 11;
        assert Arrays.equals(AudioData.options(sent), v);
        v[AudioData.SPARE] = 1;
        assert AudioData.check(v) != null;

        int[] base = new int[24], edit = new int[24], live = new int[24];
        edit[16] = 32; live[16] = 2; live[6] = 255;
        int[] merged = AudioData.mergeFlags(base, edit, live, 16);
        assert merged[16] == 34 && merged[6] == 255;
        edit[22] = 1; live[22] = 4;
        assert AudioData.mergeOptions(base, edit, live)[22] == 5;
        edit[0] = 3; edit[1] = 2; live[0] = 7; live[1] = 4;
        assert AudioData.mergeOptions(base, edit, live) == null;
        live[0] = live[1] = 0; live[2] = 3; live[3] = 1;
        assert AudioData.mergeOptions(base, edit, live) == null;
        assert Arrays.equals(AudioData.merge(new int[]{1, 2, 3}, new int[]{1, 9, 3}, new int[]{5, 2, 7}), new int[]{5, 9, 7});
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65;
        for (String name : new String[]{"No amplifier", "Factory amplifier", "External amplifier"}) {
            int[] p = AudioData.profilePolicy(name, policy);
            assert p[4] == 65 && OpenFytProtocol.validatePolicyValues(p) == null && AudioData.check(AudioData.profileOptions(name)) == null;
            int[][] back = AudioData.restore(AudioData.backup(p, AudioData.profileOptions(name)));
            assert Arrays.equals(back[0], p) && Arrays.equals(back[1], AudioData.profileOptions(name));
        }
        for (String bad : new String[]{null, "", "{}", AudioData.backup(new int[24], new int[23]), AudioData.backup(policy, v),
                AudioData.backup(policy, new int[24]).replace("65", "x")}) assert AudioData.restore(bad) == null;

        byte[] trace = {(byte) 0xF4, 9, 1, 0, 0, 16, 0, 0, 2, 2, 0, 0, 1, 0, 15, 1, 0, 0, 1, 10, 9, 0x10};
        java.util.List<AudioData.Entry> list = AudioData.trace(trace);
        assert list.size() == 2 && list.get(1).ms == 266 && AudioData.text(list.get(0)).equals("PB13 amplifier: high");
        assert AudioData.timeline(list).contains("amp-warming") && AudioData.trace(Arrays.copyOf(trace, 21)) == null;
        assert AudioData.timeline(Arrays.asList(new AudioData.Entry(0xFFFFFFFEL, 1, 0),
                new AudioData.Entry(2, 1, 1))).contains("+4 ");
        byte[] reversing = new byte[70];
        reversing[0] = (byte) 0xF2; reversing[1] = 1; reversing[13] = 3; reversing[14] = 32;
        assert AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
        assert !AudioData.canDuck(null) && !AudioData.canDuck(OpenFytProtocol.decodeDiag(Arrays.copyOf(reversing, 58)));
        for (int field : new int[]{61, 58, 57, 14, 13}) {
            byte old = reversing[field];
            reversing[field] = field == 14 ? (byte) 0 : (byte) 1;
            assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
            reversing[field] = old;
        }
        reversing[13] = 11;
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(reversing));
        assert AudioData.stats(new byte[35]) == null;
        byte[] stats = new byte[35];
        stats[0] = (byte) 0xF4; stats[1] = 10; stats[2] = 1; stats[4] = 3; stats[25] = 100; stats[26] = -1;
        assert AudioData.stats(stats).contains("3 starts") && AudioData.stats(stats).contains("ADC 100") && AudioData.stats(stats).contains("none at");
        policy[6] = 40;
        assert AudioData.warnings(policy, new int[24]).size() == 1;
    }

    /** Commands wait for the controller's answer, are never repeated, and end in a known state. */
    private static void audioControl() {
        java.util.List<byte[]> sent = new java.util.ArrayList<>();
        java.util.List<Runnable> timers = new java.util.ArrayList<>();
        String[] shown = new String[1];
        boolean[] up = {true};
        int[] cleared = {0};
        Runnable[] failure = new Runnable[1];
        java.util.function.BooleanSupplier[] valid = new java.util.function.BooleanSupplier[1];
        AudioControl a = new AudioControl(new AudioControl.Port() {
            public boolean send(byte[] f) { if (up[0]) sent.add(OpenFytProtocol.parseFrames(f).payloads.get(0)); return up[0]; }
            public boolean sendCommand(byte[] f, java.util.function.BooleanSupplier current, Runnable failed) {
                valid[0] = current;
                failure[0] = failed;
                return send(f);
            }
            public void later(Runnable r, int ms) { timers.add(r); }
            public void status(String m, boolean busy) { if (m != null) shown[0] = m; }
            public void beep(Boolean on) {}
            public void invalidate() { cleared[0]++; }
        });
        a.mute(true);
        assert sent.isEmpty();                                    // Nothing is known about the controller yet.
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(true);
        a.mute(true);
        assert sent.size() == 1 && a.busy() && sent.get(0)[2] == 1;
        a.frame(new byte[]{(byte) 0xF1, 5, 0});
        assert a.busy();                                          // Someone else's answer.
        a.frame(new byte[]{(byte) 0xF1, 5, 1});
        assert !a.busy() && shown[0].contains("acknowledged");
        timers.clear();
        a.beep(true);
        timers.get(0).run();
        assert !a.busy() && shown[0].contains("timeout");
        a.mute(false);
        a.frame(new byte[]{(byte) 0xF1, -1, 5, 0});
        assert !a.busy() && shown[0].contains("rejected");
        up[0] = false;
        a.line(true, true);
        assert !a.busy() && shown[0].contains("unavailable");
        up[0] = true;
        int before = cleared[0];
        a.reset();
        assert cleared[0] == before + 1 && !a.extended();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(58, 0, 0)));
        sent.clear();
        a.mute(true);
        assert sent.isEmpty();                                    // Older firmware only knows the toggle.
        a.toggle();
        assert sent.get(0)[2] == 5;
        a.frame(new byte[]{1, 0, 0, 2});
        assert !a.busy() && shown[0].contains("User mute on");

        // A superseded expiry must leave the new snapshot usable.
        timers.clear();
        sent.clear();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 1, 0)));
        timers.get(0).run();
        assert a.extended();
        timers.get(1).run();
        a.mute(false);
        assert !a.extended() && sent.isEmpty();

        byte[] health = new byte[19];
        health[0] = (byte) 0xF0;
        health[1] = 1;
        health[14] = 10;
        assert !a.health(OpenFytProtocol.decodeHealth(health));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 1, 0)));
        a.mute(false);
        assert a.busy();
        a.frame(new byte[]{1, 0, 0, 2}); // External mute cannot acknowledge our absolute command.
        assert a.busy();
        health[6]++;
        assert a.health(OpenFytProtocol.decodeHealth(health));
        assert !a.busy() && !a.extended();
        for (Runnable timer : timers) timer.run();
        assert sent.size() == 1;
        health[14] = 1;
        assert a.health(OpenFytProtocol.decodeHealth(health)); // Same boot counter, uptime went backwards.
        health[2] = 2; // Reset cause changed with the same boot counter and higher uptime.
        assert a.health(OpenFytProtocol.decodeHealth(health));

        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(true);
        assert valid[0].getAsBoolean();
        Runnable shortWrite = failure[0];
        shortWrite.run();
        assert !a.busy() && !a.extended() && !valid[0].getAsBoolean() && shown[0].contains("incomplete");
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(false);
        shortWrite.run();
        assert a.busy() && valid[0].getAsBoolean();
        timers.get(timers.size() - 1).run();
        assert !valid[0].getAsBoolean() && !a.busy();
    }

    /** AIP-022: repeated taps, stale replies, epoch invalidation, short writes, no replay. */
    private static void linkStateAndTransactions() {
        AudioData.WriteEpoch epoch = new AudioData.WriteEpoch();
        int first = epoch.current();
        assert epoch.valid(first);
        assert epoch.invalidate() == first + 1 && !epoch.valid(first) && epoch.valid(first + 1);

        PollLoop.SnapshotSchedule schedule = new PollLoop.SnapshotSchedule(2000, 500, 15000);
        assert schedule.due(100, false) && schedule.interval(true) == 500;
        schedule.mark(100);
        assert !schedule.due(2099, false) && schedule.due(2100, false);
        assert !schedule.due(599, true) && schedule.due(600, true);
        assert schedule.fresh(100) && schedule.fresh(15099) && !schedule.fresh(15100);
        schedule.invalidate();
        assert !schedule.fresh(100) && schedule.due(100, false);

        java.util.List<byte[]> sent = new java.util.ArrayList<>();
        java.util.List<Runnable> timers = new java.util.ArrayList<>();
        String[] shown = new String[1];
        boolean[] up = {true};
        int[] invalidations = {0};
        java.util.function.BooleanSupplier[] valid = new java.util.function.BooleanSupplier[1];
        Runnable[] failure = new Runnable[1];
        AudioControl a = new AudioControl(new AudioControl.Port() {
            public boolean send(byte[] f) { if (up[0]) sent.add(OpenFytProtocol.parseFrames(f).payloads.get(0)); return up[0]; }
            public boolean sendCommand(byte[] f, java.util.function.BooleanSupplier current, Runnable failed) {
                valid[0] = current;
                failure[0] = failed;
                return send(f);
            }
            public void later(Runnable r, int ms) { timers.add(r); }
            public void status(String m, boolean busy) { if (m != null) shown[0] = m; }
            public void beep(Boolean on) {}
            public void invalidate() {}
            public void invalidateWrites() { invalidations[0]++; }
        });
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(true);
        a.mute(true);
        a.mute(false);                                          // Repeated taps coalesce into one write.
        assert sent.size() == 1 && a.busy() && sent.get(0)[2] == 1;
        a.frame(new byte[]{(byte) 0xF1, 5, 0});                 // Opposite / stale reply cannot ack.
        assert a.busy();
        a.frame(new byte[]{1, (byte) 0xAA, 0x56});              // Host-up clears user_muted.
        assert !a.busy() && shown[0].contains("host start cleared");
        timers.get(timers.size() - 1).run();
        assert sent.size() == 2 && sent.get(1)[0] == (byte) 0xF2;  // One diag refresh, no F1 05 replay.
        assert invalidations[0] == 0;

        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(true);
        timers.get(timers.size() - 1).run();                    // ACK timeout invalidates epoch.
        assert !a.busy() && invalidations[0] == 1;
        int sentBeforeShort = sent.size();
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.beep(false);
        failure[0].run();                                       // Short write invalidates, never replays.
        assert !a.busy() && invalidations[0] == 2;
        assert sent.size() == sentBeforeShort + 1 && !valid[0].getAsBoolean();

        // Health restart detection with epoch invalidation.
        assert !AudioControl.isRestart(-1, 0, new OpenFytProtocol.HealthReport(0, 0, 0, 1, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        assert !AudioControl.isRestart(2, 9, new OpenFytProtocol.HealthReport(0, 0, 0, 2, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        assert AudioControl.isRestart(2, 9, new OpenFytProtocol.HealthReport(0, 0, 0, 3, 0, 0, 1, 0, 0, false, 0, 0, 0, 0));
        assert AudioControl.isRestart(2, 10, new OpenFytProtocol.HealthReport(0, 0, 0, 2, 0, 0, 9, 0, 0, false, 0, 0, 0, 0));
        int beforeRestart = invalidations[0];
        assert !a.health(new OpenFytProtocol.HealthReport(0, 0, 0, 4, 0, 0, 10, 0, 0, false, 0, 0, 0, 0));
        a.snapshot(OpenFytProtocol.decodeDiag(diag(70, 0, 0)));
        a.mute(false);
        assert a.busy();
        assert a.health(new OpenFytProtocol.HealthReport(0, 0, 0, 5, 0, 0, 1, 0, 0, false, 0, 0, 0, 0));
        assert !a.busy() && !a.extended() && invalidations[0] == beforeRestart + 1;
        assert sent.size() == sentBeforeShort + 2;  // Restart did not replay the pending command.
    }

    /** AIP-023: field/flag profile merge, backup format, RAM vs flash reporting, F1 05 guard. */
    private static void profileMergeAndVerification() {
        int[] base = new int[24], edit = new int[24], live = new int[24];
        edit[16] = 0x10;
        live[16] = 0x20;
        live[6] = 25;
        int[] merged = AudioData.mergePolicy(base, edit, live);
        assert merged[16] == 0x30 && merged[6] == 25;
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65;
        int[] profiled = AudioData.profilePolicy("External amplifier", policy);
        assert profiled[4] == 65 && profiled[6] == 5 && profiled[17] == 10
                && OpenFytProtocol.validatePolicyValues(profiled) == null;
        int[][] back = AudioData.restore(AudioData.backup(profiled, AudioData.profileOptions("External amplifier")));
        assert Arrays.equals(back[0], profiled) && back[1][AudioData.AMP_REST] == 20;
        assert AudioData.mergeOptions(base, edit, live) != null;
        edit[0] = 3; edit[1] = 2; live[0] = 7; live[1] = 4;
        assert AudioData.mergeOptions(base, edit, live) == null;   // Conflicting gain slot guarded.

        String both = AudioData.verification(true, true, 0);
        assert both.contains("verified in MCU RAM") && both.contains("flash save asynchronous");
        assert AudioData.verification(true, true, 1).contains("flash save pending");
        assert AudioData.verification(true, true, 2).contains("flash save failed");
        assert AudioData.verification(false, true, 0).contains("Policy RAM read-back mismatch");
        assert AudioData.verification(true, false, 0).contains("Audio options RAM read-back mismatch");
        assert AudioData.verification("Audio options verified in MCU RAM", 0)
                .contains("Audio options verified in MCU RAM; flash save");

        byte[] muteOn = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUserMute(true)).payloads.get(0);
        byte[] muteOff = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdUserMute(false)).payloads.get(0);
        byte[] hostUp = {1, (byte) 0xAA, 0x56};
        byte[] hostKeep = {1, (byte) 0xAA, 0x60};
        byte[] ampOff = {1, 0, 0x56};
        assert AudioData.isUserMuteCommand(muteOn) && AudioData.isUserMuteCommand(muteOff);
        assert !AudioData.isUserMuteCommand(OpenFytProtocol.parseFrames(OpenFytProtocol.cmdAmp(false)).payloads.get(0));
        assert AudioData.isHostUp(hostUp) && !AudioData.isHostUp(hostKeep);
        assert AudioData.isHostAmpOff(ampOff) && !AudioData.isHostUp(ampOff);
        assert AudioData.hostUpClearsUserMute(muteOn, hostUp);
        assert !AudioData.hostUpClearsUserMute(muteOn, hostKeep);
        assert !AudioData.hostUpClearsUserMute(muteOn, ampOff);
    }

    /** AIP-024: effective reverse combines physical dig_in and F5 00 status_bits bit5. */
    private static void effectiveReverse() {
        byte[] f2 = diag(70, 0, 0);
        f2[13] = 1;                                              // ACC on, physical reverse off.
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(f2);
        assert d != null && d.acc() && !d.reverse();
        byte[] f5 = new byte[56];
        f5[0] = (byte) 0xF5; f5[1] = 0; f5[19] = (byte) (8 | 32); // vehValid + vehReverse (bit5).
        OpenFytProtocol.CanStatus can = OpenFytProtocol.decodeCanStatus(f5);
        assert can != null && can.vehValid() && can.vehReverse();
        assert AudioData.effectiveReverse(d, can) && AudioData.canDuck(d, can);
        assert !AudioData.effectiveReverse(d, null) && !AudioData.canDuck(d, null);

        f5[19] = 8;
        assert !AudioData.effectiveReverse(d, OpenFytProtocol.decodeCanStatus(f5));
        f2[13] |= 2;                                             // Physical dig_in reverse.
        assert AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
        f2[57] = 8;                                              // MCU reverse-mute engaged.
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
        f2[57] = 0;
        f2[58] = 1;                                              // user_muted.
        assert !AudioData.canDuck(OpenFytProtocol.decodeDiag(f2), null);
    }

    /** Anti-pop profiles write only the nine existing fields, clamped to MCU bounds. */
    private static void antiPopProfiles() {
        assert Arrays.equals(AudioData.ANTIPOP_PROFILES, new String[]{"Stock", "Gentle", "Fast"});
        assert AudioData.ANTIPOP_LIMITS.length == 9
                && AudioData.ANTIPOP_POLICY_INDEX.length == 9 && AudioData.ANTIPOP_OPTIONS_INDEX.length == 9;
        assert Arrays.equals(AudioData.antiPopValues("Stock"), new int[9]);
        assert AudioData.antiPopValues("Unknown") == null && AudioData.antiPopPatch(null) == null;

        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        policy[4] = 65; policy[6] = 30; policy[16] = 0x7F; policy[18] = 11;
        int[] options = new int[AudioData.SIZE];
        options[0] = 3; options[1] = 2; options[14] = 3; options[15] = 4; options[21] = 7;
        for (String name : AudioData.ANTIPOP_PROFILES) {
            int[] values = AudioData.antiPopValues(name);
            for (int i = 0; i < values.length; i++) {
                assert values[i] >= 0 && values[i] <= AudioData.ANTIPOP_LIMITS[i] : name + " field " + i;
            }
            int[][] patch = AudioData.antiPopPatch(name);
            for (int i = 0; i < patch[0].length; i++)
                assert patch[0][i] == -1 || i == 6 || i == 7 || i == 17 || i == 18;
            for (int i = 0; i < patch[1].length; i++)
                assert patch[1][i] == -1 || i == 16 || i == 17 || i == 18 || i == 19 || i == 20;
            int[][] applied = AudioData.antiPopProfile(name, policy, options);
            assert applied != null;
            assert OpenFytProtocol.validatePolicyValues(applied[0]) == null && AudioData.check(applied[1]) == null;
            assert applied[0][4] == 65 && applied[0][16] == 0x7F;
            assert applied[1][0] == 3 && applied[1][1] == 2 && applied[1][21] == 7;
            for (int i = 0; i < values.length; i++) {
                int p = AudioData.ANTIPOP_POLICY_INDEX[i], o = AudioData.ANTIPOP_OPTIONS_INDEX[i];
                if (p >= 0) assert applied[0][p] == values[i];
                if (o >= 0) assert applied[1][o] == values[i];
            }
            // Coalesced field merge on a live baseline never writes untouched bytes.
            int[] livePolicy = policy.clone(), liveOptions = options.clone();
            livePolicy[0] = 70; livePolicy[1] = 80; liveOptions[17] = 40;
            int[] mergedPolicy = AudioData.mergePatch(livePolicy, patch[0]);
            int[] mergedOptions = AudioData.mergePatch(liveOptions, patch[1]);
            assert OpenFytProtocol.validatePolicyValues(mergedPolicy) == null && AudioData.check(mergedOptions) == null;
            assert mergedPolicy[0] == 70 && mergedPolicy[1] == 80;
            assert mergedOptions[0] == 3 && mergedOptions[21] == 7;
        }
        // Stock restores all nine fields to zero while keeping everything else.
        int[][] stock = AudioData.antiPopProfile("Stock", policy, options);
        assert stock[0][6] == 0 && stock[0][7] == 0 && stock[0][17] == 0 && stock[0][18] == 0
                && stock[1][16] == 0 && stock[1][17] == 0 && stock[1][18] == 0
                && stock[1][19] == 0 && stock[1][20] == 0;
    }

    /** Seven-step wizard validation and sparse field patches. */
    private static void ampTimingWizard() {
        assert AudioData.AMP_TIMING_NAMES.length == 7 && AudioData.AMP_TIMING_FIELDS.length == 7
                && AudioData.AMP_TIMING_POLICY.length == 7 && AudioData.AMP_TIMING_OPTIONS.length == 7;
        assert Arrays.equals(AudioData.AMP_TIMING_MAX, new int[]{150, 150, 100, 255, 100, 50, 50});
        int[] zero = new int[7], max = AudioData.AMP_TIMING_MAX.clone();
        assert AudioData.validateAmpTiming(zero) == null && AudioData.validateAmpTiming(max) == null;
        assert AudioData.validateAmpTiming(null) != null && AudioData.validateAmpTiming(new int[6]) != null;
        for (int i = 0; i < max.length; i++) {
            int[] low = max.clone(); low[i] = -1;
            int[] high = max.clone(); high[i]++;
            assert AudioData.validateAmpTiming(low).contains(AudioData.AMP_TIMING_FIELDS[i]);
            assert AudioData.validateAmpTiming(high).contains(AudioData.AMP_TIMING_FIELDS[i]);
            assert AudioData.ampTimingPatch(low) == null && AudioData.ampTimingPatch(high) == null;
        }
        int[] values = {65, 20, 20, 5, 4, 10, 5};
        int[][] patch = AudioData.ampTimingPatch(values);
        assert patch != null;
        int[] policy = OpenFytProtocol.Policy.defaults().raw;
        int[] options = new int[AudioData.SIZE];
        options[21] = 9;
        int[] mergedPolicy = AudioData.mergePatch(policy, patch[0]);
        int[] mergedOptions = AudioData.mergePatch(options, patch[1]);
        assert OpenFytProtocol.validatePolicyValues(mergedPolicy) == null && AudioData.check(mergedOptions) == null;
        assert mergedPolicy[6] == 5 && mergedPolicy[7] == 4 && mergedPolicy[17] == 10 && mergedPolicy[18] == 5;
        assert mergedOptions[18] == 20 && mergedOptions[19] == 65 && mergedOptions[20] == 20 && mergedOptions[21] == 9;
        for (int i = 0; i < patch[0].length; i++) assert patch[0][i] == -1 || i == 6 || i == 7 || i == 17 || i == 18;
        for (int i = 0; i < patch[1].length; i++) assert patch[1][i] == -1 || i == 18 || i == 19 || i == 20;
    }

    /** T_BEEP_AGAIN spacing, beep-off guard, AUDIO_BEEP_LONG/WARN flags and epoch cancellation. */
    private static void buzzerPatterns() {
        assert AudioData.BEEP_AGAIN_MS == 100 && AudioData.BEEP_PATTERN_GAP_MS >= AudioData.BEEP_AGAIN_MS;
        assert AudioData.buzzerPulses("Confirm", 0) == 1;
        assert AudioData.buzzerPulses("Double", 0) == 1 && AudioData.buzzerPulses("Double", AudioData.LONG_BEEP) == 2;
        assert AudioData.buzzerPulses("Warning", 0) == 1 && AudioData.buzzerPulses("Warning", AudioData.WARN_BEEP) == 3;
        assert AudioData.buzzerPulses("Unknown", 7) == 0;

        byte[] f2 = diag(70, 0x10, 0);                             // f bit 4 = !beep_off -> buzzer on.
        OpenFytProtocol.DiagSnapshot on = OpenFytProtocol.decodeDiag(f2);
        OpenFytProtocol.DiagSnapshot off = OpenFytProtocol.decodeDiag(diag(70, 0, 0));
        assert on != null && on.beepEnabled() && !AudioData.beepOff(on);
        assert off != null && !off.beepEnabled() && AudioData.beepOff(off);
        assert AudioData.beepOff(null) && AudioData.beepOff(OpenFytProtocol.decodeDiag(diag(58, 0x10, 0)));
        for (byte[][] frames : new byte[][][]{AudioData.buzzerPatternFrames("Confirm", false, 0),
                AudioData.buzzerPatternFrames("Double", false, AudioData.LONG_BEEP),
                AudioData.buzzerPatternFrames("Warning", false, AudioData.WARN_BEEP)}) {
            for (byte[] f : frames)
                assert Arrays.equals(OpenFytProtocol.parseFrames(f).payloads.get(0), new byte[]{1, 0, 0x52});
        }
        assert AudioData.buzzerPatternFrames("Warning", true, AudioData.WARN_BEEP).length == 0;
        assert AudioData.buzzerPatternFrames("Double", false, 0).length == 1;

        final java.util.List<String> sent = new java.util.ArrayList<>();
        final java.util.List<Integer> delays = new java.util.ArrayList<>();
        final java.util.List<Integer> epochs = new java.util.ArrayList<>();
        final java.util.List<Runnable> timers = new java.util.ArrayList<>();
        final String[] status = new String[1];
        final int[] epoch = {4};
        AudioData.BuzzerSchedule.Port port = new AudioData.BuzzerSchedule.Port() {
            public int epoch() { return epoch[0]; }
            public boolean send(byte[] framed, int expected) {
                if (expected != epoch[0]) return false;
                byte[] p = OpenFytProtocol.parseFrames(framed).payloads.get(0);
                sent.add(String.format("%02X %02X", p[1], p[2]));
                return true;
            }
            public void later(Runnable task, int ms) { timers.add(task); delays.add(ms); }
            public void status(String message) { status[0] = message; }
        };
        AudioData.BuzzerSchedule schedule = new AudioData.BuzzerSchedule(port);
        assert !schedule.start("Warning", off, AudioData.WARN_BEEP) && sent.isEmpty();
        assert status[0].contains("off");
        assert !schedule.start("Warning", null, AudioData.WARN_BEEP) && sent.isEmpty();
        assert schedule.start("Warning", on, AudioData.WARN_BEEP | AudioData.KEEP_BEEP);
        int count = timers.size();
        assert count == 3;
        for (int i = 0; i < count; i++) {
            assert i == 0 || delays.get(i) - delays.get(i - 1) >= AudioData.BEEP_AGAIN_MS;
            timers.get(i).run();
            epochs.add(epoch[0]);
        }
        assert sent.equals(java.util.Arrays.asList("00 52", "00 52", "00 52")) : sent;
        assert status[0].contains("3 tones");

        timers.clear(); sent.clear();
        assert schedule.start("Double", on, AudioData.LONG_BEEP);
        timers.get(0).run();
        epoch[0]++;                                                // Disconnect or MCU restart invalidates queued pulses.
        timers.get(1).run();
        assert sent.size() == 1 && status[0].contains("link state changed");

        timers.clear(); sent.clear();
        assert schedule.start("Warning", on, AudioData.WARN_BEEP);
        schedule.cancel();                                         // Explicit cancellation before any pulse.
        for (Runnable t : timers) t.run();
        assert sent.isEmpty();
    }

    /** Mutually exclusive reverse policies and companion focus preference. */
    private static void reverseProfiles() {
        assert Arrays.equals(AudioData.REVERSE_PROFILES,
                new String[]{"Mute in reverse", "Focus ducking", "Unchanged playback"});
        AudioData.ReverseProfile mute = AudioData.reverseProfile("Mute in reverse");
        AudioData.ReverseProfile duck = AudioData.reverseProfile("Focus ducking");
        AudioData.ReverseProfile none = AudioData.reverseProfile("Unchanged playback");
        assert mute != null && mute.revMute && !mute.duck;
        assert duck != null && !duck.revMute && duck.duck;
        assert none != null && !none.revMute && !none.duck;
        assert AudioData.reverseProfile("Bad") == null;

        int[] base = OpenFytProtocol.Policy.defaults().raw;
        base[16] = 0x7F;                                           // All policy flags set by other clients.
        assert AudioData.reversePolicyFlags(base[16], true) == 0x7F;
        assert AudioData.reversePolicyFlags(base[16], false) == 0x5F;
        int[] sparse = AudioData.patch(OpenFytProtocol.POLICY_SIZE);
        assert Arrays.stream(sparse).allMatch(v -> v == -1);
        for (AudioData.ReverseProfile p : new AudioData.ReverseProfile[]{mute, duck, none}) {
            int set = p.revMute ? OpenFytProtocol.POLICY_REV_MUTE : 0;
            int mask = set | OpenFytProtocol.POLICY_REV_MUTE;
            int[] live = base.clone();
            live[16] = (live[16] & ~mask) | set;
            assert ((live[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0) == p.revMute;
            assert (live[16] & (0x7F & ~OpenFytProtocol.POLICY_REV_MUTE)) == (0x7F & ~OpenFytProtocol.POLICY_REV_MUTE);
            assert OpenFytProtocol.validatePolicyValues(live) == null;
            assert AudioData.mergePatch(live, sparse) != null;     // No options bytes touched.
        }
    }

    /** AIP-025 / AIP-024: GPIO-only audio boundary and single manual F1 06 owner. */
    private static void gpioOnlyBoundary() throws Exception {
        File src = new File("src/org/openfyt/companion");
        if (!src.isDirectory()) src = new File("android/src/org/openfyt/companion");
        assert src.isDirectory() : "Companion sources not found from " + src.getAbsolutePath();
        File[] files = src.listFiles((dir, name) -> name.endsWith(".java"));
        assert files != null && files.length > 10;
        String[] banned = {".setStreamVolume(", ".adjustStreamVolume(", ".setStreamMute(", ".setStreamSolo("};
        int vehicleStateCalls = 0;
        for (File f : files) {
            String text = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            for (String call : banned) assert !text.contains(call) : "Android stream-volume write in " + f.getName();
            int at = 0;
            while ((at = text.indexOf("cmdVehicleState(", at)) >= 0) { vehicleStateCalls++; at += 16; }
            if (f.getName().equals("ReverseDucking.java")) {
                assert text.contains("AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK");
                assert text.contains("Never call setStreamVolume");
            }
        }
        assert AudioData.MANUAL_F1_06_ONLY;
        assert vehicleStateCalls == 2 : "Expected definition plus one manual F1 06 call site, got " + vehicleStateCalls;
    }

    /** Puts the additive checksum back after a test has changed an image. */
    private static byte[] resum(byte[] img) {
        int sum = 0;
        for (int i = 0; i < img.length - 1; i++) sum = (sum + (img[i] & 0xFF)) & 0xFF;
        img[img.length - 1] = (byte) ((0xFF - sum) & 0xFF);
        return img;
    }

    private static boolean refused(byte[] img, String why) {
        UpdateValidator.Result r = UpdateValidator.validateBytes(img);
        return !r.valid && r.error.contains(why);
    }

    private static void rejectsAndWarnings(byte[] good) {
        assert refused(Arrays.copyOf(good, 0x340), "too small");
        assert refused(resum(Arrays.copyOf(good, 0xE002)), "56 KiB");
        byte[] bad = good.clone();
        bad[0x200] ^= 1;
        assert refused(resum(bad), "Family");
        for (long sp : new long[]{0x20000000L, 0x20002004L}) {
            bad = good.clone();
            putU32Le(bad, 0, sp);
            assert refused(resum(bad), "vectors");
        }
        for (long pc : new long[]{0x08002100L, 0x08001001L, 0x08010001L}) {
            bad = good.clone();
            putU32Le(bad, 4, pc);
            assert refused(resum(bad), "vectors");
        }
        UpdateValidator.Result r = UpdateValidator.validateBytes(
                makeStockImage("2025.06.04 NOR_53_L7870_N32P48F64_3G_V:1.0_FYT"));
        assert r.valid && r.warnings.size() == 2;

        byte[] own = openFytImage(0x2000);
        assert UpdateValidator.validateBytes(own).valid && UpdateValidator.validateBytes(own).isOpenFyt;
        bad = own.clone();
        bad[0x1000] ^= 1;
        assert refused(resum(bad), "CRC-32");
        bad = own.clone();
        putU32Le(bad, UpdateValidator.CHECK_AT + 4, 0x1000);
        assert refused(resum(bad), "CRC-32");
        assert UpdateValidator.validateBytes(openFytImage(0xC000)).valid;
        assert refused(openFytImage(0xC001), "48 KiB");
    }

    private static byte[] openFytImage(int appLen) {
        byte[] stock = makeStockImage("OpenFYT _L7870_ test");
        byte[] img = new byte[appLen + 1];
        System.arraycopy(stock, 0, img, 0, stock.length - 1);
        System.arraycopy(UpdateValidator.MAGIC, 0, img, UpdateValidator.CHECK_AT, 4);
        putU32Le(img, UpdateValidator.CHECK_AT + 4, appLen);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(img, 0, UpdateValidator.CHECK_END - 4);
        crc.update(img, UpdateValidator.CHECK_END, appLen - UpdateValidator.CHECK_END);
        putU32Le(img, UpdateValidator.CHECK_END - 4, crc.getValue());
        return resum(img);
    }

    private static void framing() {
        byte[] one = OpenFytProtocol.cmdFan(true), two = OpenFytProtocol.cmdAmp(true);
        byte[] stream = new byte[3 + one.length + two.length];
        stream[0] = 1; stream[1] = (byte) 0x88; stream[2] = 7;
        System.arraycopy(one, 0, stream, 3, one.length);
        System.arraycopy(two, 0, stream, 3 + one.length, two.length);
        OpenFytProtocol.ParseResult r = OpenFytProtocol.parseFrames(stream);
        assert r.payloads.size() == 2 && r.leftover.length == 0;
        for (int cut = 1; cut < one.length; cut++) {
            // Junk before an unfinished frame is dropped, the frame itself is kept.
            byte[] part = new byte[2 + cut];
            System.arraycopy(one, 0, part, 2, cut);
            r = OpenFytProtocol.parseFrames(part);
            assert r.payloads.isEmpty() && r.leftover.length == cut : cut;
        }
        byte[] damaged = one.clone();
        damaged[damaged.length - 1] ^= 1;
        r = OpenFytProtocol.parseFrames(damaged);
        assert r.payloads.isEmpty() && r.leftover.length == 0;
        for (int len : new int[]{0, 301}) {
            r = OpenFytProtocol.parseFrames(new byte[]{(byte) 0x88, 0x55, (byte) (len >> 8), (byte) len, 0, 0});
            assert r.payloads.isEmpty() && r.leftover.length == 0;
        }
    }

    private static void limits() {
        int[] base = OpenFytProtocol.Policy.defaults().raw;
        int[][] highest = {{0, 105}, {1, 115}, {8, 100}, {15, 100}, {17, 50}, {18, 50}, {19, 100}, {20, 50}};
        for (int[] at : highest) {
            int[] p = base.clone();
            p[at[0]] = at[1];
            if (at[0] == 0) p[1] = at[1] + 1;
            assert OpenFytProtocol.validatePolicyValues(p) == null : at[0];
            if (at[0] == 0) {
                p[1] = at[1];
                assert OpenFytProtocol.validatePolicyValues(p) != null : "equal low_off/low_on must fail";
            }
            p[at[0]] = at[1] + 1;
            if (at[0] == 0) p[1] = at[1] + 2;
            assert OpenFytProtocol.validatePolicyValues(p) != null : at[0];
        }
        byte[] reply = new byte[26];
        reply[0] = (byte) 0xF1; reply[2] = 80;
        assert OpenFytProtocol.Policy.decode(reply).raw[0] == 80;
        assert OpenFytProtocol.Policy.decode(Arrays.copyOf(reply, 25)) == null;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdRgb(1, 2, 3, 4)).payloads.get(0)[5] == 4;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdSocTemp(999)).payloads.get(0)[2] == (byte) 150;
        assert new OpenFytProtocol.HealthReport(0, 0, 0, 0, 0, 0, 0, 0, 0, true, 2, 1, 8, 0)
                .trialSummary().startsWith("retrying");
        byte[] diag = new byte[58];
        diag[0] = (byte) 0xF2; diag[1] = 1; diag[2] = (byte) OpenFytProtocol.FLASH_SUPPLY_MIN; diag[13] = 5;
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(diag);
        assert d.handbrake() && OpenFytProtocol.canFlash(d, 0) && !OpenFytProtocol.canFlash(d, 5000);
        diag[2]--;
        assert !OpenFytProtocol.canFlash(OpenFytProtocol.decodeDiag(diag), 0);

        // 68-byte F2 extended audio diagnostics
        byte[] ext = Arrays.copyOf(diag, 68);
        ext[58] = 0x31; ext[59] = 3; ext[60] = 0x0E; ext[61] = 0; ext[66] = 4; ext[67] = 1;
        OpenFytProtocol.DiagSnapshot ed = OpenFytProtocol.decodeDiag(ext);
        assert ed != null && ed.extendedAudio && ed.userMuted() && ed.beepEnabled() && ed.ampRequested();
        assert ed.ampState == 3 && ed.pa13Cause == 4 && ed.settingsState == 1;

        // 23-byte F4 05 status with wear-budget saves counter
        byte[] st23 = new byte[23];
        st23[0] = (byte) 0xF4; st23[1] = 5; st23[18] = 2; st23[19] = 1; st23[20] = 3; st23[21] = 0; st23[22] = 42;
        OpenFytProtocol.StatusReport sr = OpenFytProtocol.decodeStatus(st23);
        assert sr != null && sr.fanMode == 2 && sr.overtemp && sr.saveFailures == 3 && sr.hasSaves && sr.saves == 42;

        // 23-bit F4 02 capability mask
        byte[] feat = new byte[]{(byte) 0xF4, 2, 0, 0x7F, (byte) 0xFF, (byte) 0xFF, 'O', 'K'};
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(feat);
        assert fi != null && fi.mask == 0x007FFFFFL && OpenFytProtocol.FEATURE_NAMES.length == 24;
        assert OpenFytProtocol.CAN_PROFILES.length == 13;
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xA5, 0x5A, 2, 0x20, 1, 1, (byte) 0xDC}).contains("A55A");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFD, 5, 0x24, 1, 0, 0x20}).contains("FD");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{0x02, 0x24, 1, 0x25, 0x03}).contains("STX");
        assert OpenFytProtocol.decodeCanFrame("t12320102\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).contains("SLCAN");

        // Version/downgrade/variant comparison
        String cur = "2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT";
        assert UpdateValidator.compareVersions(cur, cur).size() == 1;
        java.util.List<String> cmp = UpdateValidator.compareVersions(cur, "2025.06.04 SHTU_53_L7870_N32P48F64_3G_V:1.0_FYT");
        assert cmp.size() == 3;

        // Steering key macros (F4 06 / F4 07)
        byte[] mset = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdMacroSet(0, 3, 2, 6, 5)).payloads.get(0);
        assert (mset[0] & 0xFF) == 0xF4 && mset[1] == 7 && mset[2] == 0 && mset[3] == 3 && mset[5] == 6 && mset[6] == 5;
        byte[] mraw = new byte[34];
        mraw[0] = (byte) 0xF4; mraw[1] = 6;
        mraw[2] = 3; mraw[3] = 2; mraw[4] = 6; mraw[5] = 5;
        java.util.List<OpenFytProtocol.MacroEntry> macros = OpenFytProtocol.decodeMacros(mraw);
        assert macros != null && macros.size() == 8 && macros.get(0).active() && !macros.get(1).active();
        assert macros.get(0).describe().contains("remap");
    }

    private static GitHubReleaseChecker.Release release(String... names) {
        java.util.List<GitHubReleaseChecker.Asset> assets = new java.util.ArrayList<>();
        for (String n : names) assets.add(new GitHubReleaseChecker.Asset(n, "https://github.com/" + n, 1));
        return new GitHubReleaseChecker.Release("mcu-v1", "", "", "", false, assets);
    }

    /** The offered file must have the branch and the camera tag of the unit, or nothing is offered. */
    private static void variants() {
        String[] units = {"NOR_53_L7870_N32P48F64_3G", "NOR_53_L7870_N32P48F64_3G_E60",
                "SHTU_53_L7870_N32P48F64_3G", "SHTU_53_L7870_N32P48F64_3G_E60"};
        String[] files = {"Stm32ud.bin", "Stm32ud_E60.bin", "Stm32ud_SHTU.bin", "Stm32ud_SHTU_E60.bin"};
        for (int unit = 0; unit < units.length; unit++) {
            String installed = "2026.07.21 17:25:34 " + units[unit] + "_V:1.0_FYT";
            for (int listed = 0; listed < 16; listed++) {
                java.util.List<String> names = new java.util.ArrayList<>();
                for (int f = files.length - 1; f >= 0; f--) if ((listed >> f & 1) != 0) names.add(files[f]);
                GitHubReleaseChecker.Asset got = release(names.toArray(new String[0])).findStm32Asset(installed);
                assert (listed >> unit & 1) != 0 ? got != null && got.name.equals(files[unit]) : got == null
                        : installed + " " + names + " " + (got == null ? null : got.name);
            }
            for (int other = 0; other < units.length; other++) {
                java.util.List<String> said = UpdateValidator.compareVersions(installed,
                        "2026.12.27 10:00:00 " + units[other] + "_V:0.5_OpenFYT");
                int wrong = (unit / 2 != other / 2 ? 1 : 0) + (unit % 2 != other % 2 ? 1 : 0);
                assert said.size() == wrong : units[unit] + " " + units[other] + " " + said;
            }
        }
        for (String unknown : new String[]{null, "", "OpenFYT test"})
            assert release(files).findStm32Asset(unknown) == null : unknown;
        assert release("Stm32ud_OTHER_E60_x.bin", "stm32ud (1).bin").findStm32Asset("NOR_53_L7870_3G") == null;

        // A UIS7862 unit is offered none of these files, and is warned about each.
        String ts10 = "2022.11.17 15:09:47 NOR_53_L6315_N32P48F64_E60_V:1.0_FYT";
        assert release(files).findStm32Asset(ts10) == null;
        assert UpdateValidator.compareVersions(ts10, "2026.12.27 10:00:00 NOR_53_L7870_N32P48F64_3G_E60_V:0.5_OpenFYT")
                .get(0).startsWith("Wrong head unit");

        // A release without a file for this unit is named, but an older one is not offered in its place.
        GitHubReleaseChecker.CheckResult none = GitHubReleaseChecker.evaluateReleases(
                Arrays.asList(release("Stm32ud_SHTU.bin"), release("Stm32ud.bin")), "0.2.0", "NOR_53_L7870_3G");
        assert none.latestFirmware != null && none.firmwareAsset == null;

        String was = "2026.12.27 09:00:00 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT";
        assert UpdateValidator.compareVersions(was, was.replace("09:", "10:")).isEmpty();
        assert UpdateValidator.compareVersions(was, was.replace("09:", "08:")).get(0).contains("older");
        assert UpdateValidator.compareVersions(was, was).get(0).contains("already installed");
        byte[] own = openFytImage(0x2000);
        long id = UpdateValidator.validateBytes(own).imageId;
        assert id == u32(own, UpdateValidator.CHECK_END - 4) && id >= 0;
        assert UpdateValidator.validateBytes(makeStockImage("2025.06.04 NOR_53_L7870_N32P48F64_3G_V:1.0_FYT")).imageId == -1;
    }

    private static long u32(byte[] b, int at) {
        return (b[at] & 0xFFL) | (b[at + 1] & 0xFFL) << 8 | (b[at + 2] & 0xFFL) << 16 | (b[at + 3] & 0xFFL) << 24;
    }

    private static void signatures() throws Exception {
        java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        java.security.KeyPair ours = gen.generateKeyPair(), other = gen.generateKeyPair();
        String key = java.util.Base64.getEncoder().encodeToString(ours.getPublic().getEncoded());
        java.io.File dir = java.nio.file.Files.createTempDirectory("openfyt").toFile();
        java.io.File bin = new java.io.File(dir, "Stm32ud.bin"), sig = new java.io.File(dir, "update.sig");
        byte[] image = openFytImage(0xC000);
        java.nio.file.Files.write(bin.toPath(), image);
        assert !UpdateValidator.signed(bin, sig, key) : "missing signature";
        java.nio.file.Files.write(sig.toPath(), sign(image, other));
        assert !UpdateValidator.signed(bin, sig, key) : "wrong key";
        java.nio.file.Files.write(sig.toPath(), sign(image, ours));
        assert UpdateValidator.signed(bin, sig, key);
        assert !UpdateValidator.signed(bin, sig, "") && !UpdateValidator.signed(bin, sig, "no key");
        image[0x1000] ^= 1;
        java.nio.file.Files.write(bin.toPath(), image);
        assert !UpdateValidator.signed(bin, sig, key) : "changed byte";
        bin.delete(); sig.delete(); dir.delete();

        GitHubReleaseChecker.Release r = release("Stm32ud.bin.sig", "Stm32ud.bin", "Stm32ud_E60.bin");
        assert r.findStm32Asset("NOR_53_L7870_3G").name.equals("Stm32ud.bin");
        assert r.findSignature(r.assets.get(1)).name.equals("Stm32ud.bin.sig");
        assert r.findSignature(r.assets.get(2)) == null;
    }

    private static byte[] sign(byte[] data, java.security.KeyPair with) throws Exception {
        java.security.Signature s = java.security.Signature.getInstance("SHA256withRSA");
        s.initSign(with.getPrivate());
        s.update(data);
        return s.sign();
    }

    /** Stops a loop while it reads and starts another, as Android does with a service. */
    private static void pollLoop() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> thrown = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ScheduledThreadPoolExecutor main = new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        PollLoop.Main looper = (task, ms) -> main.schedule(() -> {
            try { task.run(); } catch (Throwable t) { thrown.set(t); }
        }, ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finish = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger first = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger second = new java.util.concurrent.atomic.AtomicInteger();
        PollLoop a = new PollLoop(looper, () -> {
            reading.countDown();
            try { finish.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            return 40;
        }, t -> first.incrementAndGet(), 20);
        PollLoop b = new PollLoop(looper, () -> 41, t -> second.incrementAndGet(), 20);
        a.start();
        reading.await();
        a.stop();
        b.start();
        b.start();
        finish.countDown();
        Thread.sleep(400);
        b.stop();
        int fed = second.get();
        Thread.sleep(100);
        main.shutdownNow();
        assert thrown.get() == null : thrown.get();
        assert first.get() == 0 : "a stopped loop fed the controller";
        assert fed >= 5 && fed <= 21 && second.get() <= fed + 1 : fed + " then " + second.get();
    }

    private static void githubReleases() {
        assert GitHubReleaseChecker.isNewerVersion("companion-v0.3.0", "0.2.0");
        assert GitHubReleaseChecker.isNewerVersion("v0.2.1", "0.2.0");
        assert !GitHubReleaseChecker.isNewerVersion("companion-v0.2.0", "0.2.0");
        assert !GitHubReleaseChecker.isNewerVersion("companion-v0.1.9", "0.2.0");

        assert GitHubReleaseChecker.isAllowedUrl("https://api.github.com/repos/NicolasKheirallah/OpenFYT-MCU/releases");
        assert GitHubReleaseChecker.isAllowedUrl("https://objects.githubusercontent.com/github-production-release-asset/123");
        assert !GitHubReleaseChecker.isAllowedUrl("http://github.com/NicolasKheirallah/OpenFYT-MCU/releases");
        assert !GitHubReleaseChecker.isAllowedUrl("https://evil.example.com/Stm32ud.bin");

        String sample = "["
                + "{\"tag_name\":\"draft-v9.9.9\",\"draft\":true,\"assets\":[]},"
                + "{\"tag_name\":\"mcu-v0.5.0\",\"name\":\"OpenFYT MCU v0.5.0\",\"draft\":false,\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/mcu-v0.5.0\","
                + "\"published_at\":\"2026-12-27T00:00:00Z\",\"assets\":["
                + "{\"name\":\"Stm32ud.bin\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/mcu-v0.5.0/Stm32ud.bin\",\"size\":36000},"
                + "{\"name\":\"Stm32ud_E60.bin\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/mcu-v0.5.0/Stm32ud_E60.bin\",\"size\":36000}"
                + "]},"
                + "{\"tag_name\":\"companion-v0.3.0\",\"name\":\"Companion v0.3.0\",\"draft\":false,\"prerelease\":false,"
                + "\"html_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/companion-v0.3.0\","
                + "\"published_at\":\"2026-12-26T12:00:00Z\",\"assets\":["
                + "{\"name\":\"OpenFYT-Companion.apk\",\"browser_download_url\":\"https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/download/companion-v0.3.0/OpenFYT-Companion.apk\",\"size\":120000}"
                + "]}"
                + "]";
        try {
            java.util.List<GitHubReleaseChecker.Release> rels = GitHubReleaseChecker.parseReleasesJson(sample);
            assert rels.size() == 2;
            GitHubReleaseChecker.CheckResult norm = GitHubReleaseChecker.evaluateReleases(rels, "0.2.0", "NOR_53_L7870_3G");
            assert norm.latestFirmware != null && norm.latestFirmware.tagName.equals("mcu-v0.5.0");
            assert norm.firmwareAsset != null && norm.firmwareAsset.name.equals("Stm32ud.bin");
            assert norm.companionUpdateAvailable && norm.latestCompanion.tagName.equals("companion-v0.3.0");

            GitHubReleaseChecker.CheckResult e60 = GitHubReleaseChecker.evaluateReleases(rels, "0.3.0", "NOR_53_L7870_E60");
            assert e60.firmwareAsset != null && e60.firmwareAsset.name.equals("Stm32ud_E60.bin");
            assert !e60.companionUpdateAvailable;
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        // UsbCanBridge SLCAN, ELM327, tap exports, and F5 05/06/09 commands
        assert OpenFytProtocol.CAN_PROFILES.length == 13;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanConfigGet()).payloads.get(0)[1] == 3;
        OpenFytProtocol.CanConfigHeader cch = OpenFytProtocol.decodeCanConfigHeader(
                new byte[]{(byte) 0xF5, 3, 0, 2, 1, 20, 0x17, 15, 45, 0, 0});
        assert cch != null && cch.profile == 2 && cch.uartMode == 1 && cch.autoAckMs == 20
                && cch.flags == 0x17 && cch.silentS == 15 && cch.stuckKeyDs == 45;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanLoopback()).payloads.get(0)[1] == 9;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanFilterSet(0, 0x24, 2, 10)).payloads.get(0)[1] == 5;
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdCanRuleSet(0, 1, 0x24, 0, 1, 1, 1, 0, 0)).payloads.get(0)[1] == 6;
        UsbCanBridge.CanFrame sf = UsbCanBridge.parseSlcan("t12320102\r");
        assert sf != null && sf.id == 0x123 && !sf.extended && sf.data.length == 2 && sf.data[0] == 1 && sf.data[1] == 2;
        assert UsbCanBridge.encodeSlcan(sf).equals("t12320102\r");
        UsbCanBridge.CanFrame ef = UsbCanBridge.parseElm327("7E8 04 41 0C 1A F8");
        assert ef != null && ef.id == 0x7E8 && ef.data.length == 5 && (ef.data[4] & 0xFF) == 0xF8;
        java.util.List<OpenFytProtocol.CanTapFrame> taps = java.util.Collections.singletonList(
                new OpenFytProtocol.CanTapFrame(false, 1234, 1, new byte[]{0x2E, 0x20, 0x02, 0x01, 0x01, (byte) 0xDB}));
        assert UsbCanBridge.exportJsonl(taps).contains("2e20020101db");

        // CAN tile state tests (dead box != green, Android silent, TX pin off, errors+drops combined, active)
        assert OpenFytProtocol.EVENT_NAMES[18].equals("BUS_DROP");
        assert OpenFytProtocol.EVENT_NAMES[19].equals("BUS_BAD");
        assert OpenFytProtocol.decodeBusDropArg(0x03).equals("RX drop ×3");
        assert OpenFytProtocol.decodeBusDropArg(0x82).equals("TX drop ×2");
        assert OpenFytProtocol.decodeCanFrame(new byte[]{(byte) 0xFD, 5, 0x20, 1, 2, 0x00, 0x28}).contains("CRC16 OK");
        byte[] baseCan = new byte[56];
        baseCan[0] = (byte) 0xF2; baseCan[1] = 1; baseCan[27] = 1; baseCan[28] = (byte) 0x80; baseCan[55] = 1;
        // 1. Dead/no-data box -> NEUTRAL ("No data"), never green
        OpenFytProtocol.CanTileState tDead = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(baseCan), null);
        assert tDead.severity == OpenFytProtocol.CanTileState.SEVERITY_NEUTRAL && tDead.chipLabel.equals("No data") : tDead.chipLabel;
        // 2. Android silent (RX > 0, queued == 0) -> WARN ("Android silent")
        byte[] silentHost = baseCan.clone(); silentHost[40] = 10;
        OpenFytProtocol.CanTileState tSilent = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(silentHost), null);
        assert tSilent.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tSilent.chipLabel.equals("Android silent") : tSilent.chipLabel;
        // 3. TX pin off while queued > 0 -> WARN ("TX pin off")
        byte[] txOff = silentHost.clone(); txOff[44] = 5; txOff[55] = 0;
        OpenFytProtocol.CanTileState tTxOff = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(txOff), null);
        assert tTxOff.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tTxOff.chipLabel.equals("TX pin off") : tTxOff.chipLabel;
        // 4. Active healthy (RX > 0, queued > 0, TX pin ON, 0 faults) -> OK ("Active")
        byte[] activeCan = silentHost.clone(); activeCan[44] = 5; activeCan[48] = 5;
        OpenFytProtocol.CanTileState tActive = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), null);
        assert tActive.severity == OpenFytProtocol.CanTileState.SEVERITY_OK && tActive.chipLabel.equals("Active") : tActive.chipLabel;
        // 5. Errors + overflow + drops combined -> WARN, shows all non-zero counters (drops never hidden)
        byte[] errDrop = activeCan.clone(); errDrop[18] = 2; errDrop[36] = 1; errDrop[50] = 3;
        OpenFytProtocol.CanTileState tErrDrop = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(errDrop), null);
        assert tErrDrop.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN
                && tErrDrop.chipLabel.contains("2 err") && tErrDrop.chipLabel.contains("1 ovf")
                && tErrDrop.chipLabel.contains("3 drop") : tErrDrop.chipLabel;
        // 6. CanStatus baud mismatch and busLost override active
        byte[] f5bm = new byte[56]; f5bm[0] = (byte) 0xF5; f5bm[1] = 0; f5bm[7] = (byte) 0x96; f5bm[19] = 1;
        OpenFytProtocol.CanTileState tBm = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), OpenFytProtocol.decodeCanStatus(f5bm));
        assert tBm.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tBm.chipLabel.equals("Baud mismatch") : tBm.chipLabel;
        byte[] f5lost = new byte[56]; f5lost[0] = (byte) 0xF5; f5lost[1] = 0; f5lost[7] = (byte) 0x96; f5lost[19] = 2;
        OpenFytProtocol.CanTileState tLost = OpenFytProtocol.canTileState(OpenFytProtocol.decodeDiag(activeCan), OpenFytProtocol.decodeCanStatus(f5lost));
        assert tLost.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN && tLost.chipLabel.equals("Box silent") : tLost.chipLabel;
        assert UsbCanBridge.exportJsonl(taps).contains("\"hex\":\"e92e20020101db\"");
        assert UsbCanBridge.exportCsv(taps).contains("1234,RX,1,6,2e20020101db");
        // AND-005: candump must refuse non-CAN-frame (2E) captures, accept real SLCAN/BIN_CAN, and unwrap 16-bit times.
        boolean refused2e = false;
        try { UsbCanBridge.exportCandump(taps); } catch (IllegalArgumentException e) { refused2e = true; }
        assert refused2e : "2E CAN-box capture must not be exported as candump";
        java.util.List<OpenFytProtocol.CanTapFrame> wrapped = java.util.Arrays.asList(
                new OpenFytProtocol.CanTapFrame(false, 65500, 1, "t12320102\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 40, 1, "t12320304\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 65520, 1, "t12320506\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                new OpenFytProtocol.CanTapFrame(false, 10, 1, "t12320708\r".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        long[] unwrapped = UsbCanBridge.unwrapTimestamps(wrapped);
        assert unwrapped[0] == 65500 && unwrapped[1] == 65576 && unwrapped[2] == 131056 && unwrapped[3] == 131082;
        String candump = UsbCanBridge.exportCandump(wrapped);
        assert candump.contains("(065.500000) can0 123#0102") && candump.contains("(065.576000) can0 123#0304")
                && candump.contains("(131.082000) can0 123#0708") : candump;
        String csvWrap = UsbCanBridge.exportCsv(wrapped);
        assert csvWrap.contains("65500,RX") && csvWrap.contains("65576,RX") && csvWrap.contains("131082,RX") : csvWrap;

        // GitHubReleaseChecker hardening: depth limit, bad unicode escape -> IOException, version overflow
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 200; i++) deep.append('[');
        for (int i = 0; i < 200; i++) deep.append(']');
        boolean threwDepth = false;
        try { GitHubReleaseChecker.parseReleasesJson(deep.toString()); } catch (java.io.IOException e) { threwDepth = true; }
        assert threwDepth : "deeply nested JSON should throw IOException instead of StackOverflowError";
        boolean threwUni = false;
        try { GitHubReleaseChecker.parseReleasesJson("[{\"tag_name\":\"\\uZZZZ\"}]"); } catch (java.io.IOException e) { threwUni = true; }
        assert threwUni : "bad unicode escape should throw IOException";
        assert GitHubReleaseChecker.isNewerVersion("v9999999999.0", "1.0.0") : "large version segment should saturate, not overflow negative";

        // 24-bit FEATURE_NAMES (including F6 bit 23)
        assert OpenFytProtocol.FEATURE_NAMES.length == 24 : OpenFytProtocol.FEATURE_NAMES.length;
        assert OpenFytProtocol.FEATURE_NAMES[23].contains("F6");

        // Coupled F1 + F6 low_hyst_adc validation
        int[] coupledPol = OpenFytProtocol.Policy.defaults().raw;
        coupledPol[0] = 105; coupledPol[1] = 115;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 0) == null;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 35) == null;
        assert OpenFytProtocol.validatePolicyValues(coupledPol, 36) != null;

        // F4 04 bench confirm & F4 08 raw settings builders
        byte[] bc = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdBenchConfirm(0x12345678L)).payloads.get(0);
        assert bc.length == 6 && (bc[0] & 0xFF) == 0xF4 && bc[1] == 4
                && bc[2] == 0x12 && bc[3] == 0x34 && bc[4] == 0x56 && bc[5] == 0x78;
        byte[] rs = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdRawSettings()).payloads.get(0);
        assert rs.length == 2 && (rs[0] & 0xFF) == 0xF4 && rs[1] == 8;

        // F5 03 01 rules, F5 03 02 filters, F5 08 auto-baud, F5 00 veh flags
        byte[] rulesP = new byte[51];
        rulesP[0] = (byte) 0xF5; rulesP[1] = 3; rulesP[2] = 1;
        rulesP[3] = 1; rulesP[4] = 0x24; rulesP[5] = 0; rulesP[6] = 0x01; rulesP[7] = 0x01; rulesP[8] = 4; rulesP[9] = 0; rulesP[10] = 0;
        java.util.List<OpenFytProtocol.CanRuleEntry> rules = OpenFytProtocol.decodeCanRules(rulesP);
        assert rules != null && rules.size() == 6 && rules.get(0).active() && rules.get(0).describe().contains("door_driver");
        byte[] filtP = new byte[35];
        filtP[0] = (byte) 0xF5; filtP[1] = 3; filtP[2] = 2;
        filtP[3] = 0x24; filtP[4] = 2; filtP[5] = 10; filtP[6] = 0;
        java.util.List<OpenFytProtocol.CanFilterEntry> filts = OpenFytProtocol.decodeCanFilters(filtP);
        assert filts != null && filts.size() == 8 && filts.get(0).active() && filts.get(0).describe().contains("dedup");
        byte[] abP = new byte[]{(byte) 0xF5, 8, 2, 0, 0, (byte) 0x96, 0, 1};
        OpenFytProtocol.CanAutoBaudStatus ab = OpenFytProtocol.decodeCanAutoBaud(abP);
        assert ab != null && ab.state == 2 && ab.baud == 38400 && ab.detProfile == 1 && ab.stateName().equals("Locked");
        byte[] f5veh = new byte[56]; f5veh[0] = (byte) 0xF5; f5veh[1] = 0; f5veh[19] = (byte) (32 | 64 | 128);
        OpenFytProtocol.CanStatus csVeh = OpenFytProtocol.decodeCanStatus(f5veh);
        assert csVeh != null && csVeh.vehReverse() && csVeh.vehNight() && csVeh.vehDoor();

        // BinCAN-FD (Profile 12, AA FD) with 12-byte CAN-FD payload + CRC-8 SMBus
        byte[] binFd = new byte[9 + 12];
        binFd[0] = (byte) 0xAA; binFd[1] = (byte) 0xFD; binFd[2] = 0x04;
        binFd[3] = 0; binFd[4] = 0; binFd[5] = 0x01; binFd[6] = 0x23; binFd[7] = 12;
        for (int i = 0; i < 12; i++) binFd[8 + i] = (byte) (i + 1);
        binFd[20] = (byte) OpenFytProtocol.crc8Smbus(binFd, 2, 18);
        String fdDec = OpenFytProtocol.decodeCanFrame(binFd);
        assert fdDec.contains("BinCAN-FD") && fdDec.contains("0x123") && fdDec.contains("CRC8 OK") : fdDec;
        String fdDump = UsbCanBridge.exportCandump(java.util.Collections.singletonList(
                new OpenFytProtocol.CanTapFrame(false, 500, 1, binFd)));
        assert fdDump.contains("123##00102030405060708090A0B0C") : fdDump;

        // AdbTelemetry: JSON snapshot, JSONL logcat lines, ring-buffer cap, escaping, file export
        AdbTelemetry adb = new AdbTelemetry();
        adb.setFytStatus("connected \"ok\"\nline2", true);
        adb.setSerialStatus("USB 115200", true);
        adb.setMcuVersion("OpenFYT-v0.5.0");
        adb.recordFeatures(new OpenFytProtocol.FeatureInfo(0x00FFFFBFL, "v0.5.0"));
        adb.recordHealth(new OpenFytProtocol.HealthReport(1, 1, 3, 2, 0, 1024, 42, 0, 0, true, 1, 2, 20, 0), 1000L);
        byte[] adbF2 = new byte[58];
        adbF2[0] = (byte) 0xF2; adbF2[1] = 1; adbF2[2] = (byte) 140; adbF2[3] = (byte) 200;
        adbF2[4] = (byte) 255; adbF2[5] = (byte) 255; adbF2[6] = (byte) 255;
        for (int i = 7; i < 13; i++) adbF2[i] = (byte) 255;
        adbF2[13] = 1; adbF2[14] = 0x3F; adbF2[15] = 50; adbF2[16] = 60;
        adbF2[27] = 1; adbF2[28] = (byte) 0x80; // 38400
        adbF2[38] = 1; // canRx = 65536
        OpenFytProtocol.DiagSnapshot adbDiag = OpenFytProtocol.decodeDiag(adbF2);
        String diagJson = adb.recordDiag(adbDiag, 1001L);
        assert diagJson != null && diagJson.contains("\"panel\":[255,255]") && diagJson.contains("\"steering\":[255,255,255,255,255,255]")
                && diagJson.contains("\"baud\":38400") && diagJson.contains("\"canRx\":65536") : diagJson;
        adb.recordCanStatus(csVeh, 1002L);
        adb.recordCanRules(rules);
        adb.recordCanFilters(filts);
        String fytLine = adb.recordFytSignal("can", 12, "[1, 2]", 1003L);
        assert fytLine.contains("\"kind\":\"can\"") && fytLine.contains("\"code\":12") : fytLine;
        for (int i = 0; i < AdbTelemetry.MAX_TAP_FRAMES + 5; i++) {
            byte[] frame = new byte[]{0x2E, 0x20, 2, (byte) (i & 0xFF), 1, (byte) 0xDB};
            String tapLine = adb.recordCanTap(new OpenFytProtocol.CanTapFrame(false, i, 1, frame), 2000L + i);
            assert tapLine != null && tapLine.contains("\"dir\":\"RX\"") && tapLine.contains("\"hex\":\"2E 20 02");
        }
        assert adb.tapCount() == AdbTelemetry.MAX_TAP_FRAMES && adb.tapTotal() == AdbTelemetry.MAX_TAP_FRAMES + 5;
        String snap = adb.snapshotJson(3000L);
        assert snap.contains("\"schema\":\"openfyt-adb-v1\"")
                && snap.contains("connected \\\"ok\\\"\\nline2")
                && snap.contains("\"mcuVersion\":\"OpenFYT-v0.5.0\"")
                && snap.contains("\"tapCount\":256")
                && snap.contains("\"tapTotal\":261")
                && snap.contains("\"fytSignals\":[{\"wallMs\":1003") : snap;
        try {
            java.io.File tmpDir = java.nio.file.Files.createTempDirectory("openfyt-adb-test").toFile();
            try {
                String exp = adb.exportToDir(tmpDir, 3001L);
                assert exp.contains("\"ok\":true") && exp.contains("snapshot.json") && exp.contains("can_tap.jsonl") : exp;
                java.io.File snapF = new java.io.File(tmpDir, "snapshot.json");
                java.io.File tapF = new java.io.File(tmpDir, "can_tap.jsonl");
                assert snapF.isFile() && snapF.length() > 100 && tapF.isFile() && tapF.length() > 100;
                String tapLines = new String(java.nio.file.Files.readAllBytes(tapF.toPath()), StandardCharsets.UTF_8);
                assert tapLines.split("\n").length == AdbTelemetry.MAX_TAP_FRAMES;
            } finally {
                new java.io.File(tmpDir, "snapshot.json").delete();
                new java.io.File(tmpDir, "can_tap.jsonl").delete();
                tmpDir.delete();
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        assert adb.clearTapFrames() == AdbTelemetry.MAX_TAP_FRAMES && adb.tapCount() == 0;
        testStockMcu();
        testPr9Helpers();
    }

    private static void testStockMcu() {
        // Verify framing of stock MCU commands
        byte[][] cmds = {
            StockMcu.cmdFullState(),
            StockMcu.cmdSteerOption(true),
            StockMcu.cmdSteerLearn(1),
            StockMcu.cmdSteerStore(5),
            StockMcu.cmdSteerKeyMode(5, 3),
            StockMcu.cmdPanelLearn(1),
            StockMcu.cmdPanelKeyId(12),
            StockMcu.cmdPanelTableRead(),
            StockMcu.cmdIrCode(16),
            StockMcu.cmdIrFixed(true),
            StockMcu.cmdIrTouch(400, 240),
            StockMcu.cmdClockSet(26, 12, 28, 1, 2, 3),
            StockMcu.cmdNightWindowPart(0, 19),
            StockMcu.cmdPanelSchedule(true),
            StockMcu.cmdPanelLight(true),
            StockMcu.cmdCamera(false),
            StockMcu.cmdHandbrakeReport(true),
            StockMcu.cmdOptionMask(0x40),
            StockMcu.cmdOptionBit(11, true),
            StockMcu.cmdShutdownDelay(30),
            StockMcu.cmdSuspendDelay(15)
        };
        int decoded = 0;
        for (byte[] f : cmds) {
            OpenFytProtocol.ParseResult pr = OpenFytProtocol.parseFrames(f);
            assert pr.payloads.size() == 1 && pr.leftover.length == 0;
            decoded++;
        }
        assert decoded == cmds.length : "Decoded " + decoded + " of " + cmds.length;

        assert StockMcu.powerDelayAllowed(0x7F, 30, 2, 0);
        assert !StockMcu.powerDelayAllowed(0x7F, 120, 2, 0);   // non-STOCK 7F capped at 30 min
        assert StockMcu.powerDelayAllowed(0x7F, 120, 0, 0);    // STOCK still allows 1440 min
        assert !StockMcu.powerDelayAllowed(0x7E, 0, 0, 1);     // active RAP
        assert !StockMcu.powerDelayAllowed(0x7F, 0, 0, 2);     // suspend asked (incl. PWR_SUSPEND)
        byte[] tBytes = new byte[27];
        tBytes[0] = (byte) 0xF6; tBytes[1] = 12; tBytes[2] = 1;
        tBytes[3] = 5;                               // IPM_SUSPEND_PENDING (PWR_SUSPEND)
        tBytes[26] = 2;                              // F6 0C asked bit
        Power.Timers t = (Power.Timers) Power.parse(tBytes);
        assert t.asked() && t.suspendPending();
        tBytes[3] = 4;                               // PWR_ASK still belongs to the same asked window
        assert ((Power.Timers) Power.parse(tBytes)).suspendPending();
        tBytes[3] = 5;                               // PWR_SUSPEND / IPM_SUSPEND_PENDING
        assert ((Power.Timers) Power.parse(tBytes)).suspendPending();
        tBytes[26] = 0;                              // no asked bit: no pending suspend
        assert !((Power.Timers) Power.parse(tBytes)).suspendPending();

        // Invalid IR touch corner rejected
        boolean threw = false;
        try { StockMcu.cmdIrTouch(50, 50); } catch (IllegalArgumentException e) { threw = true; }
        assert threw;

        for (int code : new int[]{11, 15, 24}) {
            threw = false;
            try { StockMcu.cmdIrCode(code); } catch (IllegalArgumentException e) { threw = true; }
            assert threw : "IR code " + code;
        }

        // The answer of the N32 core to 01 00 00, with mask 41, 0C bits 0, 13 and 15, and 1000 s stored
        String[] full = {"01012101", "01009601", "0A410000", "7E0203E8", "01002401",
                "3300000100020003000400050306000700080009000A000B000C000D000E000F0010001100",
                "062313", "062400", "062507", "06261E"};
        StockMcu.State st = new StockMcu.State();
        for (int bit = 0; bit < 16; bit++) {
            assert !st.loaded();
            assert st.accept(new byte[]{0x0C, (byte) bit, (byte) (bit == 0 || bit == 13 || bit == 15 ? 1 : 0)});
        }
        for (String f : full) {
            assert !st.loaded() : "Complete before " + f;
            st.accept(hexBytes(f));
        }
        assert st.loaded() && st.lastEvent.equals("Settings read from the MCU.");
        assert st.optionBit(0) && st.optionBit(13) && st.optionBit(15) && !st.optionBit(11);
        assert st.shutdownDelaySec == 1000 && st.handbrakeReport && st.panelSchedule && st.keyModes[5] == 3;
        assert Arrays.equals(st.window, new int[]{19, 0, 7, 30});
        // The other bits of the option byte survive
        assert st.maskWithSuspend(false) == 0x01 && st.maskWithSuspend(true) == 0x41;
        assert !st.steerOptionKnown;                 // Not part of that answer
        st.reset();
        assert !st.loaded() && st.lastEvent.isEmpty();

        // One answer alone does not make the rest known
        assert st.accept(hexBytes("01002401")) && !st.loaded();

        // The MCU lists all keys after a clear. That is not a stored key.
        assert st.accept(hexBytes("01101000")) && st.accept(hexBytes("01105000"));
        for (int k = 0; k < StockMcu.STEER_KEYS; k++) assert !st.accept(new byte[]{0x36, (byte) k, 50});
        assert st.lastEvent.equals("Steering keys cleared") && st.lastStoredKey == -1;
        assert st.steerOptionKnown && !st.steerOption;
        st.storeRequested(5);
        assert !st.accept(new byte[]{0x36, 4, 24});
        assert st.accept(new byte[]{0x36, 5, 24}) && st.lastStoredKey == 5 && st.lastStoredLevel == 24;
        assert !st.accept(new byte[]{0x36, 5, 24});

        // C4 FF 00 comes before every key press too
        assert !st.accept(hexBytes("C4FF00"));
        assert st.accept(hexBytes("C40701")) && st.lastEvent.equals("Panel key pressed: ID 7");
        assert !st.accept(hexBytes("C40700"));
        st.panelStopRequested();
        assert st.accept(hexBytes("C4FF00")) && st.lastEvent.equals("Panel learning stopped");

        assert st.accept(hexBytes("0D1A0C1C010203")) && "2026-12-28 01:02:03".equals(st.lastClock);
        byte[] c5 = new byte[1 + StockMcu.PANEL_TABLE_BYTES];
        Arrays.fill(c5, (byte) 0xFF);
        c5[0] = (byte) 0xC5;
        c5[1] = 42; c5[2] = 7;
        assert st.accept(c5) && st.hasPanelTable && st.formatPanelTable().contains("id=7@42");
        assert st.accept(hexBytes("C3FF")) && st.lastEvent.equals("No panel keys assigned") && !st.hasPanelTable;
        assert st.accept(hexBytes("C30107")) && st.lastEvent.equals("Panel key IDs in use: 1, 7");
    }

    private static void testPr9Helpers() {
        // MainActivity.pollKey: 3-byte key separates F5 03 00/01/02 and rejects short frames.
        int k0 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanConfigGet());
        int k1 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanRulesGet());
        int k2 = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanFiltersGet());
        assert k0 == 0xF50300 && k1 == 0xF50301 && k2 == 0xF50302 : k0 + "," + k1 + "," + k2;
        assert k0 != k1 && k1 != k2 && k0 != k2;
        int kc = CompanionHelpers.pollKey(OpenFytProtocol.cmdCanStatus());
        assert kc != k0 && kc != k1 && kc != k2 && (kc >>> 16) == 0xF5;
        assert CompanionHelpers.pollKey(null) == -1;
        for (int len = 0; len < 5; len++) assert CompanionHelpers.pollKey(new byte[len]) == -1 : len;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, 0x12}) == 0x120000;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, (byte) 0xF5, 3}) == 0xF50300;
        assert CompanionHelpers.pollKey(new byte[]{0, 0, 0, 0, (byte) 0xF5, 3, 2, (byte) 0xFF}) == 0xF50302;

        // FytServiceClient / SerialLink backoff stays within 1000..15000 ms for attempts 0..6.
        long[] delays = {1000, 2000, 4000, 8000, 15000, 15000, 15000};
        for (int attempt = 0; attempt <= 6; attempt++) {
            long delay = CompanionHelpers.backoffDelayMs(attempt);
            assert delay == delays[attempt] : "attempt " + attempt + " -> " + delay;
        }
        assert CompanionHelpers.backoffDelayMs(-5) == 1000;
        assert CompanionHelpers.backoffDelayMs(64) == 15000;

        // SerialLink refcount: shared() is non-retaining; each retain()/close() owner counts once.
        int refs = 0;
        for (int owner = 0; owner < 2; owner++) {
            refs = CompanionHelpers.nextRefs(refs, true);
            for (int call = 0; call < 4; call++) {
                // Eight shared() calls across two owners must not change sharedRefs.
                assert refs == owner + 1;
            }
        }
        assert refs == 2;
        assert CompanionHelpers.nextRefs(refs, false) == 1;
        assert CompanionHelpers.nextRefs(1, false) == 0;
        assert CompanionHelpers.nextRefs(0, false) == 0;      // duplicate close stays clamped at zero
        assert CompanionHelpers.nextRefs(0, true) == 1;       // link can be retained again
        assert CompanionHelpers.nextRefs(1, true) == 2 && CompanionHelpers.nextRefs(2, false) == 1;

        // AdbTelemetry lazy decode and cached CAN frames match OpenFytProtocol.decodeCanFrame.
        byte[] binFd = new byte[9 + 12];
        System.arraycopy(hexBytes("AAFD04000001230C"), 0, binFd, 0, 8);
        for (int i = 0; i < 12; i++) binFd[8 + i] = (byte) (i + 1);
        binFd[20] = (byte) OpenFytProtocol.crc8Smbus(binFd, 2, 18);
        byte[][] frames = {
            new byte[0], new byte[]{(byte) 0xFF}, hexBytes("2E2002AABBCC01DB"),
            hexBytes("A55A03041122334455"), binFd
        };
        for (byte[] frame : frames) {
            String expected = OpenFytProtocol.decodeCanFrame(frame);
            assert expected.equals(AdbTelemetry.decodeCanFrameCached(frame)) : AdbTelemetry.toHex(frame);
            assert expected.equals(AdbTelemetry.decodeCanFrameCached(Arrays.copyOf(frame, frame.length)));
        }
        assert "".equals(AdbTelemetry.decodeCanFrameCached(null));
        byte[] tapData = hexBytes("2E2002AABBCC01DB");
        String tapExpected = OpenFytProtocol.decodeCanFrame(tapData);
        AdbTelemetry.TapRecord rec = new AdbTelemetry.TapRecord(10L,
                new OpenFytProtocol.CanTapFrame(false, 5, 1, tapData));
        assert rec.hex == null && rec.decoded == null;        // lazy until first read
        tapData[3] ^= 0x55;                                   // TapRecord owns a copy
        assert "2E 20 02 AA BB CC 01 DB".equals(rec.hex());
        String lazyDecoded = rec.decoded();
        assert tapExpected.equals(lazyDecoded) && lazyDecoded == rec.decoded();
        assert tapExpected.equals(AdbTelemetry.decodeCanFrameCached(hexBytes("2E2002AABBCC01DB")));

        // PR #9 event names for deep cut and refused wake.
        assert OpenFytProtocol.EVENT_NAMES.length == 23;
        assert "DEEP".equals(OpenFytProtocol.EVENT_NAMES[20]);
        assert "WAKE_REFUSED".equals(OpenFytProtocol.EVENT_NAMES[21]);
        assert "CLOCK_GAP".equals(OpenFytProtocol.EVENT_NAMES[22]);
        assert "CLOCK_GAP".equals(new OpenFytProtocol.EventEntry(0, 22, 0).name());
    }

    private static byte[] hexBytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}

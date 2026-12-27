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

    public static void main(String[] args) {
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
                && dl.ampOn() && dl.antOn() && dl.hasAudioDiag && dl.gain == 2 && dl.muteReason == 0x05;
        assert !dl.secondMute();
        f2Long[13] |= 8;
        assert OpenFytProtocol.decodeDiag(f2Long).secondMute();
        assert OpenFytProtocol.EVENT_NAMES[12].equals("CRANK_MUTE");
        assert OpenFytProtocol.EVENT_NAMES[13].equals("AMP");
        assert OpenFytProtocol.EVENT_NAMES[14].equals("MUTE");
        assert OpenFytProtocol.FEATURE_NAMES.length == 23;
        assert OpenFytProtocol.EVENT_NAMES[16].equals("BUS_LOST");
        assert OpenFytProtocol.EVENT_NAMES[17].equals("BUS_BAUD");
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
        assert OpenFytProtocol.parseFrames(OpenFytProtocol.cmdGain(3)).payloads.get(0)[2] == 3;
        byte[] br = OpenFytProtocol.parseFrames(OpenFytProtocol.cmdBrightness(75)).payloads.get(0);
        assert br.length == 3 && br[0] == 0x0B && br[1] == 3 && br[2] == 75;
        assert OpenFytProtocol.decodeMuteReason(0).equals("Unmuted");
        assert OpenFytProtocol.decodeMuteReason(0x09).equals("host-muted, reverse-mute");
        assert OpenFytProtocol.decodeAmpReason(0).equals("Off (host)");
        assert OpenFytProtocol.decodeAmpReason(1).equals("ON");
        assert OpenFytProtocol.decodeAmpReason(2).equals("Off (power)");

        // 6. Policy cross-field validation and write ordering
        int[] validPol = OpenFytProtocol.Policy.defaults().raw;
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
        rejectsAndWarnings(goodStock);
        framing();
        limits();
        githubReleases();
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
        assert OpenFytProtocol.decodeDiag(diag(70, 0, 0)).gainNow == 0 && OpenFytProtocol.decodeDiag(diag(68, 0, 0)).gainNow == -1;
        assert OpenFytProtocol.decodeDiag(new byte[60]) == null;
        assert AudioData.why(null).size() == 1;
        assert AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 0, 0))).get(0).contains("nothing muted");
        java.util.List<String> why = AudioData.why(OpenFytProtocol.decodeDiag(diag(70, 3, 0x49)));
        assert why.size() == 4 && why.get(0).contains("user mute") && why.get(1).contains("Waiting for Android") : why;

        int[] v = new int[AudioData.SIZE];
        for (int s = 0; s < AudioData.SLOTS; s++) assert AudioData.setSourceGain(v, s, s % 4);
        assert !AudioData.setSourceGain(v, 9, 1) && AudioData.setSourceGain(v, 3, 0) && v[7] == 1;
        assert AudioData.setSourceGain(v, 3, -1) && v[7] == 0 && AudioData.setSourceGain(v, 9, 1) && v[6] == 9;
        assert AudioData.check(v) == null;
        byte[] sent = OpenFytProtocol.parseFrames(AudioData.cmdSetOptions(v)).payloads.get(0);
        assert sent.length == 26 && sent[1] == 12;
        sent[1] = 11;
        assert Arrays.equals(AudioData.options(sent), v);
        v[AudioData.SPARE] = 1;
        assert AudioData.check(v) != null;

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
        AudioControl a = new AudioControl(new AudioControl.Port() {
            public boolean send(byte[] f) { if (up[0]) sent.add(OpenFytProtocol.parseFrames(f).payloads.get(0)); return up[0]; }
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
        a.gain(2);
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
        byte[] one = OpenFytProtocol.cmdBrightness(10), two = OpenFytProtocol.cmdGain(2);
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
        assert fi != null && fi.mask == 0x007FFFFFL && OpenFytProtocol.FEATURE_NAMES.length == 23;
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
        assert UsbCanBridge.exportJsonl(taps).contains("\"hex\":\"e92e20020101db\"");
        assert UsbCanBridge.exportCsv(taps).contains("1234,RX,1,6,2e20020101db");
        assert UsbCanBridge.exportCandump(taps).contains("can0 ");
    }
}

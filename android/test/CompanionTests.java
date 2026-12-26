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
        assert OpenFytProtocol.FEATURE_NAMES.length == 10;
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

        System.out.println("CompanionTests: all assertions passed");
    }
}

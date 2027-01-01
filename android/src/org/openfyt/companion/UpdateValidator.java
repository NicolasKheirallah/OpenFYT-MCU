package org.openfyt.companion;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Pure-Java pre-flight validator for N32G031 Stm32ud.bin update images.
 * Mirrors target/n32g031/bench.py so Route B never sends a damaged or mismatched file.
 */
public final class UpdateValidator {
    public static final int BLOCK = 256;
    public static final int LIMIT = 0xC800;
    public static final int OPENFYT_LIMIT = LIMIT;
    public static final int MIGRATION_SAFE_LIMIT = 0xC600;
    public static final int CHECK_AT = 0x304;
    public static final int CHECK_END = 0x310;
    public static final byte[] FAMILY = "N32G031.Page0_5K.Flash64K.FYT.".getBytes(StandardCharsets.US_ASCII);
    public static final byte[] MAGIC = "OFCK".getBytes(StandardCharsets.US_ASCII);

    public static final class Result {
        public final boolean valid;
        public final boolean hasL7870;
        public final boolean isOpenFyt;
        public final String platform;
        public final int totalSize;
        public final int appSize;
        public final int blocks;
        /** What F4 05 reports while this image runs, or -1 for a stock image. */
        public final long imageId;
        public final String sha256;
        public final String family;
        public final String product;
        public final String version;
        public final String error;
        public final List<String> warnings;

        Result(boolean valid, boolean hasL7870, boolean isOpenFyt, String platform,
               int totalSize, int appSize, int blocks, long imageId, String sha256, String family,
               String product, String version, String error, List<String> warnings) {
            this.valid = valid;
            this.hasL7870 = hasL7870;
            this.isOpenFyt = isOpenFyt;
            this.platform = platform;
            this.totalSize = totalSize;
            this.appSize = appSize;
            this.blocks = blocks;
            this.imageId = imageId;
            this.sha256 = sha256;
            this.family = family;
            this.product = product;
            this.version = version;
            this.error = error;
            this.warnings = warnings;
        }
    }

    private UpdateValidator() {}

    public static boolean signed(File file, File signature, String key) {
        if (file == null || signature == null || key == null || key.isEmpty()
                || !file.isFile() || !signature.isFile() || signature.length() == 0
                || signature.length() > 1024 || file.length() > OPENFYT_LIMIT + 1L) return false;
        try {
            return signedBytes(java.nio.file.Files.readAllBytes(file.toPath()),
                    java.nio.file.Files.readAllBytes(signature.toPath()), key);
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Verifies a signature against the exact byte snapshot already validated by the caller. */
    public static boolean signedBytes(byte[] data, byte[] signature, String key) {
        if (data == null || signature == null || key == null || key.isEmpty()
                || data.length > OPENFYT_LIMIT + 1L || signature.length == 0 || signature.length > 1024) return false;
        try {
            java.security.Signature verifier = java.security.Signature.getInstance("SHA256withRSA");
            verifier.initVerify(java.security.KeyFactory.getInstance("RSA").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(key))));
            verifier.update(data);
            return verifier.verify(signature);
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    public static Result validateFile(File file) {
        if (file == null || !file.isFile()) {
            return fail("File not found: " + (file == null ? "null" : file.getPath()));
        }
        long len = file.length();
        if (len <= 0 || len > LIMIT + 1) {
            return fail("File size out of range (" + len + " bytes; max " + (LIMIT + 1) + ")");
        }
        byte[] data = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off != data.length) return fail("Short read on " + file.getName());
        } catch (IOException e) {
            return fail("Read failed: " + e.getMessage());
        }
        return validateBytes(data);
    }

    public static Result validateBytes(byte[] data) {
        if (data == null || data.length < 0x341) {
            return fail("Image too small (" + (data == null ? 0 : data.length) + " bytes)");
        }
        int sum = 0;
        for (byte b : data) sum = (sum + (b & 0xFF)) & 0xFF;
        if (sum != 0xFF) {
            return fail(String.format("Checksum mismatch (byte sum 0x%02X, expected 0xFF)", sum));
        }
        int appLen = data.length - 1;
        if (appLen > LIMIT) {
            return fail("Application exceeds 50 KiB application region limit (" + appLen + " bytes)");
        }
        if (!matchesAt(data, 0x200, FAMILY)) {
            return fail("Family header mismatch (not an N32G031 FYT image)");
        }
        long sp = u32le(data, 0);
        long entry = u32le(data, 4);
        if (!(sp > 0x20000000L && sp <= 0x20002000L && (entry & 1L) == 1L
                && entry >= 0x080020C0L && entry < 0x08002000L + appLen)) {
            return fail(String.format("Invalid Cortex-M0 vectors (SP=0x%08X, PC=0x%08X)", sp, entry));
        }
        String family = cstr(data, 0x200, 64);
        String product = cstr(data, 0x240, 64);
        String version = cstr(data, 0x280, 128);
        boolean hasMagic = matchesAt(data, CHECK_AT, MAGIC);
        boolean isOpenFyt = hasMagic || hasOpenFytMarker(version);
        if (isOpenFyt) {
            if (appLen > OPENFYT_LIMIT) {
                return fail("OpenFYT image exceeds its 50 KiB region and would overwrite settings");
            }
            long storedLen = u32le(data, CHECK_AT + 4);
            long storedCrc = u32le(data, CHECK_END - 4);
            CRC32 crc = new CRC32();
            crc.update(data, 0, CHECK_END - 4);
            crc.update(data, CHECK_END, appLen - CHECK_END);
            if (!hasMagic || storedLen != appLen || storedCrc != crc.getValue()) {
                return fail("Damaged OpenFYT image: embedded length or CRC-32 mismatch");
            }
        }
        String platform = platformOf(version);
        boolean hasL7870 = "L7870".equals(platform);
        List<String> warnings = new ArrayList<>();
        if (!hasL7870) {
            warnings.add(platform == null
                    ? "Version string lacks a supported _53_L7870_ platform tag"
                    : "Companion Route B supports L7870 only; this image is structurally valid for " + platform);
        }
        if (appLen > MIGRATION_SAFE_LIMIT) {
            warnings.add("Image extends over 0x0800E600 and cannot recover the surviving 4+4-layout OpenFYT settings page; legacy mcu-v0.6.0/0.6.1 upgrades are blocked");
        }
        if (version.contains("_3G_")) warnings.add("Version carries _3G_ tag");
        if (!version.contains("E60") && !isOpenFyt) warnings.add("Version lacks E60 tag");
        int blocks = (appLen + BLOCK - 1) / BLOCK;
        return new Result(true, hasL7870, isOpenFyt, platform, data.length, appLen, blocks,
                isOpenFyt ? u32le(data, CHECK_END - 4) : -1,
                sha256Hex(data), family, product, version, null, warnings);
    }

    /** Compare installed MCU version string against a candidate update image version string. */
    public static List<String> compareVersions(String installed, String candidate) {
        List<String> out = new ArrayList<>();
        if (installed == null || installed.isEmpty() || candidate == null || candidate.isEmpty()) return out;
        if (candidate.equals(installed)) {
            out.add("This version is already installed");
            return out;
        }
        String instPlatform = platformOf(installed), candPlatform = platformOf(candidate);
        if (instPlatform != null && candPlatform != null && !instPlatform.equals(candPlatform)) {
            out.add("Wrong head unit: installed " + instPlatform + " vs file " + candPlatform + ". Do not flash this file");
        }
        String instBranch = branchOf(installed), candBranch = branchOf(candidate);
        if (instBranch != null && candBranch != null && !instBranch.equals(candBranch)) {
            out.add("Variant mismatch: installed " + instBranch + " vs file " + candBranch);
        }
        if (installed.contains("E60") && !candidate.contains("E60")) {
            out.add("Installed MCU has E60 (360° camera) tag, but candidate file lacks E60");
        } else if (candidate.contains("E60") && !installed.contains("E60")) {
            out.add("Candidate file has E60 (360° camera) tag, but installed MCU lacks E60");
        }
        String instDate = dateOf(installed), candDate = dateOf(candidate);
        if (instDate != null && candDate != null && candDate.compareTo(instDate) < 0) {
            out.add("Downgrade detected: " + candDate + " is older than installed " + instDate);
        }
        return out;
    }

    /** The part after _53_, such as L7870 or L6315, or null. */
    static String platformOf(String ver) {
        if (ver == null || ver.isEmpty()) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("_53_(L\\d{4})_").matcher(ver);
        return m.find() ? m.group(1) : null;
    }

    static boolean hasOpenFytMarker(String ver) {
        if (ver == null || ver.isEmpty()) return false;
        return java.util.regex.Pattern.compile("(^|[_ .:/-])OpenFYT($|[+_ .:/-])")
                .matcher(ver).find();
    }

    /** The part before _53_, such as NOR or SHTU, or null. */
    static String branchOf(String ver) {
        int idx = ver.indexOf("_53_");
        if (idx <= 0) return null;
        int start = ver.lastIndexOf(' ', idx);
        return ver.substring(start + 1, idx).trim();
    }

    private static String dateOf(String ver) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\d{4}\\.\\d{2}\\.\\d{2}( \\d{2}:\\d{2}:\\d{2})?").matcher(ver);
        return m.find() ? m.group() : null;
    }

    private static Result fail(String err) {
        return new Result(false, false, false, null, 0, 0, 0, -1, "", "", "", "", err, new ArrayList<>());
    }

    private static boolean matchesAt(byte[] data, int off, byte[] needle) {
        if (off + needle.length > data.length) return false;
        for (int i = 0; i < needle.length; i++) {
            if (data[off + i] != needle[i]) return false;
        }
        return true;
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static String cstr(byte[] b, int off, int max) {
        int end = off;
        int lim = Math.min(b.length, off + max);
        while (end < lim && b[end] != 0 && (b[end] & 0xFF) != 0xFF) end++;
        return new String(Arrays.copyOfRange(b, off, end), StandardCharsets.US_ASCII);
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            Hex.appendLower(sb, digest);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}

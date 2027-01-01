package org.openfyt.companion;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM update policy helpers shared by the Route B client and updater screen:
 * flash-time verification, readiness, version warnings, and post-flash outcomes.
 */
public final class UpdaterRules {
    private static final Pattern OPENFYT_RELEASE = Pattern.compile("V:(\\d+)\\.(\\d+)\\.(\\d+)_OpenFYT");
    public static final String POST_VERIFIED = "VERIFIED";
    public static final String POST_CHANGED = "CHANGED";
    public static final String POST_UNCHANGED = "UNCHANGED";
    public static final String POST_UNKNOWN = "UNKNOWN";

    private UpdaterRules() {}

    /**
     * One bounded file read plus all validation/signature decisions. The image and signature bytes
     * are retained so later staging is bound to the exact accepted snapshot, not a mutable path.
     */
    public static final class PreparedFlash {
        public final String error;
        public final UpdateValidator.Result validation;
        private final byte[] image;
        private final byte[] signature;
        private final String rsaKey;

        PreparedFlash(String error, UpdateValidator.Result validation, byte[] image,
                      byte[] signature, String rsaKey) {
            this.error = error;
            this.validation = validation;
            this.image = image == null ? null : Arrays.copyOf(image, image.length);
            this.signature = signature == null ? null : Arrays.copyOf(signature, signature.length);
            this.rsaKey = rsaKey == null ? "" : rsaKey;
        }

        public boolean ready() { return error == null; }

        byte[] imageBytes() { return image == null ? null : Arrays.copyOf(image, image.length); }
        byte[] signatureBytes() { return signature == null ? null : Arrays.copyOf(signature, signature.length); }
        String rsaKey() { return rsaKey; }
    }

    /** Bound allocation and reject truncation or growth while reading a shared file. */
    static byte[] readExact(File file, int maximum) throws java.io.IOException {
        long size = file.length();
        if (size <= 0 || size > maximum) throw new java.io.IOException("File size out of range");
        byte[] bytes = new byte[(int) size];
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                java.nio.file.Files.newInputStream(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
            in.readFully(bytes);
            if (in.read() != -1) throw new java.io.IOException("File grew during verification");
        }
        return bytes;
    }

    /**
     * Reads and verifies the source image once. Platform support is policy, not file validity.
     */
    public static PreparedFlash prepareForFlash(File file, File signature, String expectedSha256,
                                                String rsaKey, boolean allowUnsigned) {
        if (file == null || !file.isFile()) return failed("Refused: File not found");
        if (file.length() <= 0 || file.length() > UpdateValidator.LIMIT + 1L)
            return failed("Refused: File size out of range");
        byte[] data;
        try {
            data = readExact(file, UpdateValidator.LIMIT + 1);
        } catch (java.io.IOException e) {
            return failed("Refused: Read failed: " + e.getMessage());
        }
        UpdateValidator.Result check = UpdateValidator.validateBytes(data);
        if (!check.valid) {
            return failed("Refused: " + (check.error != null ? check.error : "Invalid update image"), check);
        }
        if (!check.hasL7870) {
            return failed("Refused: Companion Route B supports L7870 only; this structurally valid image is for "
                    + (check.platform == null ? "an unknown platform" : check.platform), check);
        }
        String expected = expectedSha256 == null ? "" : expectedSha256.trim();
        String key = rsaKey == null ? "" : rsaKey;
        if (!key.isEmpty() && expected.isEmpty())
            return failed("Refused: Missing verified image SHA-256", check);
        if (!expected.isEmpty() && !expected.equalsIgnoreCase(check.sha256)) {
            return failed("Refused: Image changed since verification (SHA-256 mismatch)", check);
        }
        byte[] signatureBytes = null;
        if (!key.isEmpty()) {
            if (signature == null || !signature.isFile() || signature.length() <= 0
                    || signature.length() > 1024) {
                return failed("Refused: Update signature does not match this file and the OpenFYT release key", check);
            }
            try {
                signatureBytes = readExact(signature, 1024);
                if (!UpdateValidator.signedBytes(data, signatureBytes, key)) {
                    return failed("Refused: Update signature does not match this file and the OpenFYT release key", check);
                }
            } catch (java.io.IOException e) {
                return failed("Refused: Signature read failed: " + e.getMessage(), check);
            }
        } else if (!allowUnsigned) {
            return failed("Refused: Update signature verification is disabled in this build", check);
        }
        return new PreparedFlash(null, check, data, signatureBytes, key);
    }

    /** Binds the protected staged bytes back to the accepted source snapshot and signature. */
    public static String verifyStagedBytes(PreparedFlash prepared, byte[] staged) {
        if (prepared == null || !prepared.ready() || prepared.image == null)
            return "Staged image has no verified source snapshot";
        if (staged == null || !Arrays.equals(prepared.image, staged))
            return "Staged image differs from the single verified snapshot";
        UpdateValidator.Result check = UpdateValidator.validateBytes(staged);
        if (!check.valid || !check.hasL7870)
            return check.error == null ? "Staged image platform is not supported by Route B" : check.error;
        if (!prepared.validation.sha256.equals(check.sha256))
            return "Staged image SHA-256 changed";
        if (!prepared.rsaKey.isEmpty()
                && !UpdateValidator.signedBytes(staged, prepared.signature, prepared.rsaKey)) {
            return "Staged image no longer matches its publisher signature";
        }
        return null;
    }

    /**
     * Backward-compatible convenience. Route B uses {@link #prepareForFlash} directly so it can
     * stage the retained bytes instead of re-opening the mutable path.
     */
    public static String verifyForFlash(File file, File signature, String expectedSha256,
                                        String rsaKey, boolean allowUnsigned) {
        return prepareForFlash(file, signature, expectedSha256, rsaKey, allowUnsigned).error;
    }

    private static PreparedFlash failed(String error) {
        return failed(error, null);
    }

    private static PreparedFlash failed(String error, UpdateValidator.Result result) {
        return new PreparedFlash(error, result, null, null, null);
    }

    /** Route B readiness requires an active FYT bind and fresh flash-safe telemetry. */
    public static boolean ready(boolean fytReady, OpenFytProtocol.DiagSnapshot diag, long ageMs) {
        return fytReady && OpenFytProtocol.canFlash(diag, ageMs);
    }

    /** Version-based pre-flight warnings for the installed MCU against a candidate image. */
    public static List<String> versionWarnings(String installed, String candidate) {
        if (candidate != null && !candidate.isEmpty() && (installed == null || installed.isEmpty())) {
            return java.util.Collections.singletonList(
                    "Installed MCU version unknown — confirm variant and downgrade risk");
        }
        return UpdateValidator.compareVersions(installed, candidate);
    }

    /** The 4+4 log layout cannot survive an application that crosses 0x0800E600. */
    public static boolean legacyMigrationBlocked(String installedVersion, int candidateAppSize) {
        if (candidateAppSize <= UpdateValidator.MIGRATION_SAFE_LIMIT || installedVersion == null)
            return false;
        Matcher m = OPENFYT_RELEASE.matcher(installedVersion);
        if (!m.find()) return false;
        try {
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            int patch = Integer.parseInt(m.group(3));
            return major < 0 || major == 0 && (minor < 6 || minor == 6 && patch < 2);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Classifies the MCU version reported after an update was dispatched. */
    public static String postFlashOutcome(String candidateVersion, String preFlashVersion, String report) {
        if (report == null || report.isEmpty()) return POST_UNKNOWN;
        if (preFlashVersion != null && report.equals(preFlashVersion)) return POST_UNCHANGED;
        if (candidateVersion != null && !candidateVersion.isEmpty() && report.equals(candidateVersion)) {
            return POST_VERIFIED;
        }
        if (preFlashVersion != null) return POST_CHANGED;
        return POST_UNKNOWN;
    }
}

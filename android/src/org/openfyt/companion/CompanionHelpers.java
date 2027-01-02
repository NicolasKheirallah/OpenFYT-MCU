package org.openfyt.companion;

/** Pure-JVM helpers for Android class logic that unit tests can exercise without a device. */
final class CompanionHelpers {
    private CompanionHelpers() {}

    /** Three-byte single-flight poll key from frame[4..6]; -1 for frames too short to key. */
    static int pollKey(byte[] frame) {
        return frame != null && frame.length >= 5
                ? ((frame[4] & 0xFF) << 16) | ((frame.length >= 6 ? frame[5] & 0xFF : 0) << 8)
                  | (frame.length >= 7 ? frame[6] & 0xFF : 0) : -1;
    }

    /** Bounded 1..15 s exponential backoff used by FytServiceClient and SerialLink. */
    static long backoffDelayMs(int attempt) {
        return Math.min(15000L, 1000L << Math.min(Math.max(attempt, 0), 10));
    }

    /** Process-wide SerialLink reference count after one retain (true) or close (false). */
    static int nextRefs(int refs, boolean retained) {
        if (refs <= 0) return retained ? 1 : 0;
        return retained ? refs + 1 : refs - 1;
    }

    /** Returns the first usable non-empty, non-"null" string from an FYT callback payload. */
    static String extractMcuVersion(String[] strs) {
        if (strs == null) return null;
        for (String s : strs) {
            if (s == null) continue;
            String trimmed = s.trim();
            if (!trimmed.isEmpty() && !"null".equalsIgnoreCase(trimmed)) {
                return trimmed;
            }
        }
        return null;
    }

    /** Heuristic for FYT/OpenFYT MCU version strings if announced on an alternate string code. */
    static boolean looksLikeMcuVersion(String s) {
        if (s == null || s.length() < 8) return false;
        return s.contains("_L7870_") || s.contains("_L6315_")
                || s.contains("N32P48") || s.contains("OPENFYT")
                || (s.contains("FYT") && (s.contains("NOR_") || s.contains("SHTU_") || s.contains("V:")));
    }

    /** Formats an FYT callback payload, returning null when only empty or null-only arrays are present. */
    static String formatFytSignal(int[] ints, float[] floats, String[] strs) {
        if (ints != null && ints.length > 0) return java.util.Arrays.toString(ints);
        if (strs != null && strs.length > 0) {
            boolean anyNonNull = false;
            for (String s : strs) {
                if (s != null && !s.trim().isEmpty() && !"null".equalsIgnoreCase(s.trim())) {
                    anyNonNull = true;
                    break;
                }
            }
            if (anyNonNull) return java.util.Arrays.toString(strs);
        }
        if (floats != null && floats.length > 0) return java.util.Arrays.toString(floats);
        return null;
    }

    /** Classifies a USB serial bridge chip; CDC-ACM takes precedence for dual-mode vendors (e.g. CH9102/CH343). */
    static String serialBridgeKind(int vid, boolean hasCdcControl) {
        if (vid == 0x10C4) return "CP210x";
        if (vid == 0x0403) return "FTDI";
        if (hasCdcControl) return "CDC-ACM";
        if (vid == 0x1A86) return "CH340";
        if (vid == 0x067B) return "PL2303";
        return null;
    }

    /** What went wrong, or the kind of error if it carries no text. */
    static String message(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}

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
}

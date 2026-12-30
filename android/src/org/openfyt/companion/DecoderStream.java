package org.openfyt.companion;

import java.util.Arrays;

/** One module 7 subscription. Callback boundaries have no framing significance. */
final class DecoderStream {
    static final int CODE = 1019;
    interface Sink { void frame(byte[] data); }

    private final byte[] pending = new byte[255 + 4];
    private int used, profile;

    void profile(int value) {
        if (value != profile) used = 0;
        profile = value;
    }

    static boolean valid(byte[] frame, int length) {
        if (length < 4 || length > frame.length || frame[0] != 46 || (frame[2] & 255) + 4 != length) return false;
        int sum = 0;
        for (int i = 1; i < length; i++) sum += frame[i];
        return (sum & 255) == 255;
    }

    void accept(int[] chunk, Sink sink) {
        for (int value : chunk) {
            if (value < -128 || value > 255) {
                used = 0;
                continue;
            }
            pending[used++] = (byte) value;
            while (used > 0) {
                if (pending[0] == 0x2E) {
                    if (used < 3) break;
                    int size = (pending[2] & 255) + 4;
                    if (used < size) break;
                    if (valid(pending, size)) {
                        sink.frame(Arrays.copyOf(pending, size));
                        discard(size);
                        continue;
                    }
                }
                // Retry from the next marker, including one inside a damaged frame.
                int skip = 1;
                while (skip < used && pending[skip] != 0x2E) skip++;
                discard(skip);
            }
        }
    }

    private void discard(int count) {
        used -= count;
        if (used > 0) System.arraycopy(pending, count, pending, 0, used);
    }
}

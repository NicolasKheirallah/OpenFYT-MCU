package org.openfyt.companion;

/** FYT module 8 command 503 adds 88 55 framing. Its callback forwards opcode 1F,
 * the frame XOR and one extra byte from the service's receive buffer. */
final class NativeUart {
    static final int MODULE = 8, CHANNEL = 503;
    static int[] request(byte[] frame) {
        if (frame == null || frame.length < 6 || frame[0] != (byte)0x88 || frame[1] != 0x55) return null;
        int n = (frame[2] & 255) * 256 + (frame[3] & 255);
        if (n != frame.length - 5 || n > 300) return null;
        int xor = 0;
        for (int i = 2; i < frame.length; i++) xor ^= frame[i];
        if (xor != 0) return null;
        int op = frame[4] & 255;
        boolean extension = op >= 0xF0 && op <= 0xF6;
        // The system service owns heartbeat and bootloader entry.
        if (op == 0xEB || op >= 0xF7 || (op == 1 && n > 1 && frame[5] == (byte)0xAA)) return null;
        if (op == 0xF4 && n > 1 && frame[5] == 4) return null; // USB bench confirmation only
        int offset = extension ? 4 : 0;
        if (n + offset > 300) return null;
        int[] data = new int[n + offset];
        if (extension) {
            data[0] = 0xF7;
            data[1] = 'O';
            data[2] = 'F';
            data[3] = 1;
        }
        for (int i = 0; i < n; i++) data[offset+i] = frame[4+i] & 255;
        return data;
    }

    static byte[] reply(int[] data) {
        if (data == null || data.length < 7 || data.length > 306 ||
                data[0] != 0x1F || data[1] != 'O' || data[2] != 'F' || data[3] != 1 ||
                data[4] < 0xF0 || data[4] > 0xF6) return null;
        int n = data.length - 2;
        int xor = (n >> 8) ^ (n & 255);
        for (int i = 0; i <= n; i++) {
            if ((data[i] & ~255) != 0) return null;
            xor ^= data[i];
        }
        if (xor != 0) return null;
        byte[] payload = new byte[n-4];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte)data[i+4];
        return payload;
    }
}

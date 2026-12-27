package org.openfyt.companion;

import java.util.List;
import java.util.Locale;

/**
 * Pure-JVM CAN-bus utility bridge for OpenFYT Companion:
 * - Parses and encodes Lawicel SLCAN (t/T/r/R) and ELM327 ASCII CAN frames for USB-CAN adapters.
 * - Exports captured OpenFYT tap frames to JSONL, CSV, and Linux candump log formats.
 */
public final class UsbCanBridge {
    public static final class CanFrame {
        public final int id;
        public final boolean extended;
        public final boolean rtr;
        public final boolean fd;
        public final byte[] data;

        public CanFrame(int id, boolean extended, boolean rtr, byte[] data) {
            this(id, extended, rtr, false, data);
        }

        public CanFrame(int id, boolean extended, boolean rtr, boolean fd, byte[] data) {
            this.id = id;
            this.extended = extended;
            this.rtr = rtr;
            this.fd = fd;
            this.data = data;
        }
    }

    /** Parse a Lawicel SLCAN ASCII line (with or without trailing CR/LF). */
    public static CanFrame parseSlcan(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.length() < 5) return null;
        char c = s.charAt(0);
        boolean ext = (c == 'T' || c == 'R');
        boolean rtr = (c == 'r' || c == 'R');
        if (c != 't' && c != 'T' && c != 'r' && c != 'R') return null;
        int idLen = ext ? 8 : 3;
        if (s.length() < 1 + idLen + 1) return null;
        try {
            int id = Integer.parseInt(s.substring(1, 1 + idLen), 16);
            int dlc = Integer.parseInt(s.substring(1 + idLen, 2 + idLen), 16);
            if (dlc < 0 || dlc > 8) return null;
            byte[] data = new byte[rtr ? 0 : dlc];
            if (!rtr) {
                if (s.length() < 2 + idLen + dlc * 2) return null;
                for (int i = 0; i < dlc; i++) {
                    int pos = 2 + idLen + i * 2;
                    data[i] = (byte) Integer.parseInt(s.substring(pos, pos + 2), 16);
                }
            }
            return new CanFrame(id, ext, rtr, data);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Encode a CAN frame as a Lawicel SLCAN ASCII command terminated with CR. */
    public static String encodeSlcan(CanFrame f) {
        StringBuilder sb = new StringBuilder();
        sb.append(f.rtr ? (f.extended ? 'R' : 'r') : (f.extended ? 'T' : 't'));
        sb.append(String.format(Locale.US, f.extended ? "%08X" : "%03X", f.id & (f.extended ? 0x1FFFFFFF : 0x7FF)));
        sb.append(Integer.toHexString(f.data.length & 0xF).toUpperCase(Locale.US));
        if (!f.rtr) {
            for (byte b : f.data) sb.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        sb.append('\r');
        return sb.toString();
    }

    /** Parse an ELM327 hex monitor line (e.g. "7E8 04 41 0C 1A F8" or "18DAF110 03 41 0D 28"). */
    public static CanFrame parseElm327(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.isEmpty() || s.startsWith("AT") || s.startsWith(">") || s.equals("OK") || s.equals("NO DATA")) return null;
        String[] parts = s.split("\\s+");
        if (parts.length < 2) return null;
        try {
            boolean ext = parts[0].length() > 3;
            int id = Integer.parseInt(parts[0], 16);
            int n = Math.min(8, parts.length - 1);
            byte[] data = new byte[n];
            for (int i = 0; i < n; i++) data[i] = (byte) Integer.parseInt(parts[i + 1], 16);
            return new CanFrame(id, ext, false, data);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Unwrap 16-bit millisecond tap timestamps into monotonically non-decreasing milliseconds. */
    static long[] unwrapTimestamps(List<OpenFytProtocol.CanTapFrame> frames) {
        long[] out = new long[frames.size()];
        long acc = 0;
        int prev = -1;
        for (int i = 0; i < frames.size(); i++) {
            int raw = frames.get(i).tsMs & 0xFFFF;
            if (prev < 0) {
                acc = raw;
            } else {
                acc += (raw - prev) & 0xFFFF;
            }
            prev = raw;
            out[i] = acc;
        }
        return out;
    }

    /** Decode a real CAN frame (SLCAN or BIN_CAN/FD), or return null for CAN-box protocol frames. */
    static CanFrame decodeRealCan(byte[] data) {
        if (data == null || data.length < 5) return null;
        if ((data[0] & 0xFF) == 0xAA && (data[1] & 0xFF) == 0xFD && data.length >= 9) {
            int dlc = data[7] & 0xFF;
            if (dlc <= 64 && dlc + 9 == data.length
                    && (data[data.length - 1] & 0xFF) == OpenFytProtocol.crc8Smbus(data, 2, data.length - 3)) {
                int flags = data[2] & 0xFF;
                int id = ((data[3] & 0xFF) << 24) | ((data[4] & 0xFF) << 16)
                        | ((data[5] & 0xFF) << 8) | (data[6] & 0xFF);
                boolean ext = (flags & 1) != 0 || id > 0x7FF;
                boolean rtr = (flags & 2) != 0;
                boolean fd = (flags & 4) != 0 || dlc > 8;
                byte[] payload = new byte[rtr ? 0 : dlc];
                if (!rtr) System.arraycopy(data, 8, payload, 0, dlc);
                return new CanFrame(id, ext, rtr, fd, payload);
            }
        }
        return parseSlcan(new String(data, java.nio.charset.StandardCharsets.US_ASCII));
    }

    /** Export captured tap frames as JSONL (compatible with control.py can-replay & bench.py). */
    public static String exportJsonl(List<OpenFytProtocol.CanTapFrame> frames) {
        long[] ts = unwrapTimestamps(frames);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            OpenFytProtocol.CanTapFrame f = frames.get(i);
            sb.append("{\"time\":").append(String.format(Locale.US, "%.3f", ts[i] / 1000.0))
              .append(",\"dir\":\"").append(f.tx ? "host" : "mcu")
              .append("\",\"hex\":\"e9").append(toHex(f.data))
              .append("\",\"crc_ok\":").append((f.flags & 1) != 0)
              .append("}\n");
        }
        return sb.toString();
    }

    /** Export captured tap frames as CSV. */
    public static String exportCsv(List<OpenFytProtocol.CanTapFrame> frames) {
        long[] ts = unwrapTimestamps(frames);
        StringBuilder sb = new StringBuilder("ts_ms,dir,crc_ok,len,hex,decoded\n");
        for (int i = 0; i < frames.size(); i++) {
            OpenFytProtocol.CanTapFrame f = frames.get(i);
            sb.append(ts[i]).append(',')
              .append(f.tx ? "TX" : "RX").append(',')
              .append((f.flags & 1) != 0 ? 1 : 0).append(',')
              .append(f.data.length).append(',')
              .append(toHex(f.data)).append(",\"")
              .append(OpenFytProtocol.decodeCanFrame(f.data).replace("\"", "'")).append("\"\n");
        }
        return sb.toString();
    }

    /** Export captured real CAN frames (SLCAN or BIN_CAN) in standard SocketCAN candump format. */
    public static String exportCandump(List<OpenFytProtocol.CanTapFrame> frames) {
        long[] ts = unwrapTimestamps(frames);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            OpenFytProtocol.CanTapFrame f = frames.get(i);
            CanFrame cf = decodeRealCan(f.data);
            if (cf == null) {
                throw new IllegalArgumentException(
                        "Candump export requires real CAN frames (SLCAN or BIN_CAN), not CAN-box protocol frames");
            }
            String idFmt = cf.extended ? "%08X" : "%03X";
            String idStr = String.format(Locale.US, idFmt, cf.id & (cf.extended ? 0x1FFFFFFF : 0x7FF));
            if (cf.fd) {
                sb.append(String.format(Locale.US, "(%010.6f) can0 %s##0%s\n",
                        ts[i] / 1000.0, idStr, toHex(cf.data).toUpperCase(Locale.US)));
            } else {
                sb.append(String.format(Locale.US, "(%010.6f) can0 %s#%s\n",
                        ts[i] / 1000.0, idStr, cf.rtr ? "R" : toHex(cf.data).toUpperCase(Locale.US)));
            }
        }
        return sb.toString();
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v & 0xFF));
        return sb.toString();
    }
}

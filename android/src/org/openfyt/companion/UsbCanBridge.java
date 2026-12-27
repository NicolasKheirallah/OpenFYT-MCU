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
        public final byte[] data;

        public CanFrame(int id, boolean extended, boolean rtr, byte[] data) {
            this.id = id;
            this.extended = extended;
            this.rtr = rtr;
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

    /** Export captured tap frames as JSONL (compatible with control.py can-replay & bench.py). */
    public static String exportJsonl(List<OpenFytProtocol.CanTapFrame> frames) {
        StringBuilder sb = new StringBuilder();
        for (OpenFytProtocol.CanTapFrame f : frames) {
            sb.append("{\"time\":").append(String.format(Locale.US, "%.3f", f.tsMs / 1000.0))
              .append(",\"dir\":\"").append(f.tx ? "host" : "mcu")
              .append("\",\"hex\":\"e9").append(toHex(f.data))
              .append("\",\"crc_ok\":").append((f.flags & 1) != 0)
              .append("}\n");
        }
        return sb.toString();
    }

    /** Export captured tap frames as CSV. */
    public static String exportCsv(List<OpenFytProtocol.CanTapFrame> frames) {
        StringBuilder sb = new StringBuilder("ts_ms,dir,crc_ok,len,hex,decoded\n");
        for (OpenFytProtocol.CanTapFrame f : frames) {
            sb.append(f.tsMs).append(',')
              .append(f.tx ? "TX" : "RX").append(',')
              .append((f.flags & 1) != 0 ? 1 : 0).append(',')
              .append(f.data.length).append(',')
              .append(toHex(f.data)).append(",\"")
              .append(OpenFytProtocol.decodeCanFrame(f.data).replace("\"", "'")).append("\"\n");
        }
        return sb.toString();
    }

    /** Export captured tap frames in standard SocketCAN candump format. */
    public static String exportCandump(List<OpenFytProtocol.CanTapFrame> frames) {
        StringBuilder sb = new StringBuilder();
        for (OpenFytProtocol.CanTapFrame f : frames) {
            int pseudoId = f.data.length >= 2 ? ((f.data[0] & 0x07) << 8) | (f.data[1] & 0xFF) : 0x0FF;
            sb.append(String.format(Locale.US, "(%010.6f) can0 %03X#%s\n",
                    f.tsMs / 1000.0, pseudoId, toHex(f.data).toUpperCase(Locale.US)));
        }
        return sb.toString();
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v & 0xFF));
        return sb.toString();
    }
}

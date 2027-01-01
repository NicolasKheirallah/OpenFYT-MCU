package org.openfyt.companion;

final class Hex {
    private static final char[] UPPER = "0123456789ABCDEF".toCharArray();
    private static final char[] LOWER = "0123456789abcdef".toCharArray();

    private Hex() {}

    static String upper(byte[] data) {
        return data == null ? "" : upper(data, 0, data.length);
    }

    static String lower(byte[] data) {
        return data == null ? "" : lower(data, 0, data.length);
    }

    static String upper(byte[] data, int from, int to) {
        return encode(data, from, to, '\0', UPPER);
    }

    static String lower(byte[] data, int from, int to) {
        return encode(data, from, to, '\0', LOWER);
    }

    static String spacedUpper(byte[] data) {
        return data == null ? "" : spacedUpper(data, 0, data.length);
    }

    static String spacedUpper(byte[] data, int from, int to) {
        return encode(data, from, to, ' ', UPPER);
    }

    static void appendUpper(StringBuilder out, byte[] data) {
        append(out, data, 0, data.length, '\0', UPPER);
    }

    static void appendUpper(StringBuilder out, byte[] data, int from, int to) {
        append(out, data, from, to, '\0', UPPER);
    }

    static void appendLower(StringBuilder out, byte[] data) {
        append(out, data, 0, data.length, '\0', LOWER);
    }

    private static String encode(byte[] data, int from, int to, char separator, char[] digits) {
        int count = Math.max(0, to - from);
        int capacity = count * 2 + (separator == 0 || count == 0 ? 0 : count - 1);
        StringBuilder out = new StringBuilder(capacity);
        append(out, data, from, to, separator, digits);
        return out.toString();
    }

    private static void append(StringBuilder out, byte[] data, int from, int to,
                               char separator, char[] digits) {
        for (int i = from; i < to; i++) {
            if (separator != 0 && i > from) out.append(separator);
            int value = data[i] & 0xFF;
            out.append(digits[value >>> 4]).append(digits[value & 0x0F]);
        }
    }
}

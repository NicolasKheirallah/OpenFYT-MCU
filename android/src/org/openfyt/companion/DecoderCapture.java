package org.openfyt.companion;

import java.util.ArrayDeque;
import java.util.Arrays;

/** UI-thread capture. Immutable JSON lines can be saved off-thread. */
final class DecoderCapture {
    private static final String HEX = "0123456789ABCDEF";
    private final ArrayDeque<String> rows = new ArrayDeque<>();
    private final int budget;
    private int chars, markers, profile;
    private long sequence, dropped;
    private boolean running;
    private String recording = java.util.UUID.randomUUID().toString();

    DecoderCapture() { this(2 * 1024 * 1024); }
    DecoderCapture(int budget) { this.budget = budget; }

    int profile() { return profile; }
    boolean wk2() { return profile == Wk2Reports.WK2; }
    boolean running() { return running; }
    boolean empty() { return rows.isEmpty(); }
    int size() { return rows.size(); }
    long dropped() { return dropped; }
    int markers() { return markers; }

    void clear() {
        rows.clear();
        recording = java.util.UUID.randomUUID().toString();
        running = false;
        chars = markers = 0;
        sequence = dropped = 0;
    }

    void toggle() {
        if (running) {
            add("stop", "");
            running = false;
        } else {
            running = true;
            add("start", "");
        }
    }

    void mark() { mark(""); }

    void mark(String label) {
        if (!running) return;
        String cleaned = cleanLabel(label);
        String escaped = cleaned.replace("\\", "\\\\").replace("\"", "\\\"");
        add("marker", ",\"number\":" + (++markers) + (escaped.isEmpty() ? "" : ",\"label\":\"" + escaped + "\""));
    }

    static String cleanLabel(String label) {
        String text = label.replaceAll("[\\p{Cc}\\p{Cf}\\s]+", " ").trim();
        return text.length() <= 64 ? text : text.substring(0, Character.isHighSurrogate(text.charAt(63)) ? 63 : 64);
    }

    void disconnect() {
        if (running) add("disconnect", "");
        profile = 0;
    }

    void callback(int code, int[] values) {
        if (code == 1000) profile = values.length == 1 ? values[0] : 0;
        if (!running) return;
        add(code == DecoderStream.CODE ? "chunk" : "callback",
                ",\"code\":" + code + ",\"ints\":" + Arrays.toString(values));
    }

    void frame(byte[] frame) {
        if (!running) return;
        StringBuilder hex = new StringBuilder(frame.length * 2);
        for (byte b : frame) hex.append(HEX.charAt((b & 255) >> 4)).append(HEX.charAt(b & 15));
        StringBuilder fields = new StringBuilder();
        Wk2Reports.FieldSink append = (code, value) -> {
            if (fields.length() > 0) fields.append(',');
            fields.append('"').append(code).append("\":").append(value);
        };
        if (wk2()) Wk2Reports.extract(frame, append);
        // Keep these out of guided scoring. Other profiles reuse these layouts.
        // Zero temperature follows a separate service path without a 388 update.
        if (wk2() && frame.length == 6 && frame[1] == 0x27 && frame[3] != 0)
            append.accept(388, Wk2Motion.littleEndian(frame, 3));
        if (wk2() && frame.length >= 27 && frame[1] == 0x52)
            append.accept(227, Wk2Vehicle.word(frame, 0));
        if (wk2() && frame.length == 8 && frame[1] == 0x28) {
            int speed = Wk2Motion.littleEndian(frame, 3);
            append.accept(369, speed);
            append.accept(1031, speed);
            append.accept(1032, Wk2Motion.littleEndian(frame, 5));
        }
        if (wk2() && Decoder33.complete(frame)) {
            append.accept(195, Wk2Vehicle.word(frame,0));
            append.accept(196, Wk2Vehicle.word(frame,2));
            append.accept(197, Wk2Telemetry.triple(frame,4));
        }
        if (wk2() && Wk2Observations.has524(frame)) append.accept(524, (frame[6] & 255) >> 7);
        add("frame", ",\"code\":1019,\"hex\":\"" + hex + "\""
                + (fields.length() == 0 ? "" : ",\"wk2_layout\":{" + fields + "}"));
    }

    private void add(String kind, String data) {
        String row = "{\"seq\":" + (++sequence) + ",\"unix_ms\":" + System.currentTimeMillis()
                + ",\"mono_ns\":" + System.nanoTime() + ",\"module\":7,\"profile\":"
                + (profile == 0 ? "null" : Integer.toString(profile)) + ",\"event\":\"" + kind + "\"" + data + "}\n";
        rows.addLast(row);
        chars += row.length();
        while (chars > budget) {
            chars -= rows.removeFirst().length();
            dropped++;
        }
    }

    String recordingId() { return recording; }

    String[] snapshot() {
        String[] result = new String[rows.size() + 1];
        result[0] = "{\"event\":\"snapshot\",\"format\":\"OpenFYT-2E-v1\",\"dropped\":" + dropped
                + ",\"capture_id\":\"" + recording + "\",\"recording\":" + running + "}\n";
        int i = 1;
        for (String line : rows) result[i++] = line;
        return result;
    }
}

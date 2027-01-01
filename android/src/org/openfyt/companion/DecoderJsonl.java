package org.openfyt.companion;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Bounded reader for DecoderCapture exports. Never trust precomputed wk2_layout. */
final class DecoderJsonl {
    private static final long MAX_UTF8_BYTES = 4L * 1024 * 1024;
    private static final int MAX_ROW_BYTES = 65536;
    private static final int MAX_EVENTS = 30000;

    static String analyze(Reader input) throws IOException {
        return analyze(input, null);
    }

    static String analyze(Reader input, DecoderComparison comparison) throws IOException {
        DecoderAnalysis analysis = new DecoderAnalysis();
        char[] buffer = new char[8192];
        StringBuilder line = new StringBuilder();
        Utf8Counter utf8 = new Utf8Counter();
        int lines = 0;
        long dropped = -1;
        for (int n; (n = input.read(buffer)) != -1;) {
            for (int i = 0; i < n; i++) {
                char c = buffer[i];
                utf8.add(c);
                if (c != '\n') {
                    if (line.length() >= MAX_ROW_BYTES) throw new IOException("Capture row too long");
                    line.append(c);
                    continue;
                }
                String row = line.toString().trim();
                line.setLength(0);
                if (row.isEmpty()) continue;
                if (row.getBytes(StandardCharsets.UTF_8).length > MAX_ROW_BYTES)
                    throw new IOException("Capture row too long");
                if (++lines > MAX_EVENTS) throw new IOException("Too many events");
                if (dropped < 0) dropped = header(row, analysis);
                else parse(analysis, row);
            }
        }
        utf8.finish();
        String row = line.toString().trim();
        if (!row.isEmpty()) {
            if (row.getBytes(StandardCharsets.UTF_8).length > MAX_ROW_BYTES)
                throw new IOException("Capture row too long");
            if (++lines > MAX_EVENTS) throw new IOException("Too many events");
            if (dropped < 0) dropped = header(row, analysis);
            else parse(analysis, row);
        }
        if (dropped < 0) throw new IOException("Expected an OpenFYT 2E JSONL export");
        String report = analysis.report(dropped);
        if (comparison != null) comparison.include(analysis, dropped);
        return report;
    }

    private static final class Utf8Counter {
        long bytes;
        boolean pendingHigh;

        void add(char c) throws IOException {
            if (pendingHigh) {
                pendingHigh = false;
                if (Character.isLowSurrogate(c)) {
                    bytes += 4;
                    check();
                    return;
                }
                bytes += 1;
            }
            if (Character.isHighSurrogate(c)) pendingHigh = true;
            else if (Character.isLowSurrogate(c)) { bytes += 1; check(); }
            else if (c <= 0x7F) { bytes += 1; check(); }
            else if (c <= 0x7FF) { bytes += 2; check(); }
            else { bytes += 3; check(); }
        }

        void finish() throws IOException {
            if (pendingHigh) { pendingHigh = false; bytes += 1; }
            check();
        }

        void check() throws IOException {
            if (bytes > MAX_UTF8_BYTES) throw new IOException("Capture exceeds 4 MiB");
        }
    }

    // v1 only contains a top-level object with flat arrays or one nested map.
    private static Map<?, ?> object(String row) {
        Object parsed = MiniJson.parse(row);
        if (!(parsed instanceof Map)) throw new MiniJson.ParseException("Expected object");
        return (Map<?, ?>) parsed;
    }

    private static Long integer(Object value) {
        return value instanceof Long ? (Long) value : null;
    }

    private static long header(String row, DecoderAnalysis analysis) throws IOException {
        try {
            Map<?, ?> h = object(row);
            if (!"snapshot".equals(h.get("event")) || !"OpenFYT-2E-v1".equals(h.get("format")))
                throw new IOException("Expected an OpenFYT 2E v1 snapshot");
            Long dropped = integer(h.get("dropped"));
            if (dropped == null || dropped < 0) throw new IOException("Expected an OpenFYT 2E v1 snapshot");
            Object capture = h.get("capture_id");
            if (capture != null && !(capture instanceof String))
                throw new IOException("Expected an OpenFYT 2E v1 snapshot");
            analysis.recording = capture instanceof String ? (String) capture : "";
            return dropped;
        } catch (RuntimeException e) {
            throw new IOException("Expected an OpenFYT 2E v1 snapshot");
        }
    }

    private static boolean sensibleValue(int code, long value) {
        if (code == 227) return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE;
        if (value < 0 || value > Integer.MAX_VALUE) return false;
        switch (code) {
            case 197: return value <= 0xFFFFFFL;
            case 195: case 196: case 369: case 388: case 1031: case 1032: return value <= 65535L;
            case 370: case 416: case 490: return value <= 255L;
            default:
                if (code >= 514 && code <= 523) return value <= 1L;
                return true;
        }
    }

    private static boolean validLayout(Object value) {
        if (!(value instanceof Map)) return false;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof Long)) return false;
            try {
                int code = Integer.parseInt((String) entry.getKey());
                if (code < 0) return false;
            } catch (NumberFormatException e) {
                return false;
            }
            long v = (Long) entry.getValue();
            if (v < 0 || v > Integer.MAX_VALUE) return false;
        }
        return true;
    }

    private static void parse(DecoderAnalysis a, String row) {
        Map<?, ?> o;
        try {
            o = object(row);
        } catch (RuntimeException e) {
            a.invalid();
            return;
        }
        String kind;
        long seq, mono;
        int profile;
        long number = 0;
        String label = "";
        try {
            Object event = o.get("event");
            if (!(event instanceof String)) { a.invalid(); return; }
            kind = (String) event;
            Long module = integer(o.get("module"));
            if (module == null || module != 7) { a.invalid(); return; }
            Long seqValue = integer(o.get("seq"));
            if (seqValue == null || seqValue <= 0) { a.invalid(); return; }
            seq = seqValue;
            Long monoValue = integer(o.get("mono_ns"));
            if (monoValue == null) { a.invalid(); return; }
            mono = monoValue;
            profile = 0;
            if (o.get("profile") != null) {
                Long profileValue = integer(o.get("profile"));
                if (profileValue == null || profileValue < 0 || profileValue > Integer.MAX_VALUE) {
                    a.invalid();
                    return;
                }
                profile = profileValue.intValue();
            }
            if (o.containsKey("label")) {
                Object labelValue = o.get("label");
                if (!(labelValue instanceof String)) { a.invalid(); return; }
                label = (String) labelValue;
            }
            if ("marker".equals(kind)) {
                Long numberValue = integer(o.get("number"));
                if (numberValue == null || numberValue <= 0) { a.invalid(); return; }
                number = numberValue;
            }
        } catch (RuntimeException e) {
            a.invalid();
            return;
        }
        a.event(seq, mono, profile, kind, number, label);
        try {
            switch (kind) {
                case "frame": {
                    Long code = integer(o.get("code"));
                    Object hex = o.get("hex");
                    if (code == null || code != 1019 || !(hex instanceof String)) { a.invalid(); return; }
                    if (o.containsKey("wk2_layout") && !validLayout(o.get("wk2_layout"))) { a.invalid(); return; }
                    a.frame((String) hex);
                    break;
                }
                case "callback": {
                    Long codeValue = integer(o.get("code"));
                    if (codeValue == null || codeValue < 0 || codeValue > Integer.MAX_VALUE) { a.invalid(); return; }
                    int code = codeValue.intValue();
                    if (code == 1019) { a.invalid(); return; }
                    Object intsValue = o.get("ints");
                    if (!(intsValue instanceof List)) { a.invalid(); return; }
                    List<?> ints = (List<?>) intsValue;
                    int count = ints.size();
                    if (count == 0 || (count != 1 && code != 1031 && code != 1032)) { a.invalid(); return; }
                    long first = 0;
                    for (int i = 0; i < count; i++) {
                        Object item = ints.get(i);
                        if (!(item instanceof Long)) { a.invalid(); return; }
                        long value = (Long) item;
                        if (!sensibleValue(code, value)) { a.invalid(); return; }
                        if (i == 0) first = value;
                    }
                    a.callback(code, (int) first);
                    break;
                }
                case "start": case "stop": case "marker": case "disconnect": case "chunk": break;
                default: a.invalid(); break;
            }
        } catch (RuntimeException e) {
            a.invalid();
        }
    }
}

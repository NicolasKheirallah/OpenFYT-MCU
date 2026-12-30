package org.openfyt.companion;

import java.io.IOException;
import java.io.Reader;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded reader for DecoderCapture exports. Never trust precomputed wk2_layout. */
final class DecoderJsonl {
    static String analyze(Reader input) throws IOException {
        return analyze(input, null);
    }

    static String analyze(Reader input, DecoderComparison comparison) throws IOException {
        DecoderAnalysis analysis = new DecoderAnalysis();
        char[] buffer = new char[8192];
        StringBuilder line = new StringBuilder();
        int total = 0, lines = 0;
        long dropped = -1;
        for (int n; (n = input.read(buffer)) != -1;) {
            total += n;
            if (total > 4 * 1024 * 1024) throw new IOException("Capture exceeds 4 MiB");
            for (int i = 0; i < n; i++) {
                if (buffer[i] != '\n') {
                    if (line.length() >= 65536) throw new IOException("Capture row too long");
                    line.append(buffer[i]);
                    continue;
                }
                String row = line.toString().trim();
                line.setLength(0);
                if (row.isEmpty()) continue;
                if (++lines > 30000) throw new IOException("Too many events");
                if (lines == 1) dropped = header(row, analysis);
                else parse(analysis, row);
            }
        }
        if (dropped < 0) throw new IOException("Expected an OpenFYT 2E JSONL export");
        if (!line.toString().trim().isEmpty()) parse(analysis, line.toString().trim());
        String report = analysis.report(dropped);
        if (comparison != null) comparison.include(analysis, dropped);
        return report;
    }

    // v1 only contains a top-level object with flat arrays or one nested map.
    private static JSONObject object(String row) throws JSONException {
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < row.length(); i++) {
            char c = row.charAt(i);
            if (quoted && c == '\\') { i++; continue; }
            if (c == '"') { quoted = !quoted; continue; }
            if (quoted) continue;
            if (c == '{'  || c == '[') depth++;
            if (c == '}' || c == ']') depth--;
            if (depth < 0 || depth > 2) throw new JSONException("Invalid v1 nesting");
        }
        if (quoted || depth != 0) throw new JSONException("Incomplete event");
        return new JSONObject(row);
    }

    private static long header(String row, DecoderAnalysis analysis) throws IOException {
        try {
            JSONObject h = object(row);
            analysis.recording = h.optString("capture_id", "");
            if ("snapshot".equals(h.getString("event")) && "OpenFYT-2E-v1".equals(h.getString("format")))
                return h.getLong("dropped");
        } catch (JSONException ignored) {}
        throw new IOException("Expected an OpenFYT 2E v1 snapshot");
    }

    private static void parse(DecoderAnalysis a, String row) {
        try {
            JSONObject o = object(row);
            String kind = o.getString("event");
            if (o.getInt("module") != 7 || o.getLong("seq") <= 0) { a.invalid(); return; }
            int profile = o.isNull("profile") ? 0 : o.getInt("profile");
            a.event(o.getLong("seq"), o.getLong("mono_ns"), profile, kind,
                    kind.equals("marker") ? o.getLong("number") : 0, o.optString("label", ""));
            switch (kind) {
                case "frame":
                    if (o.getInt("code") == DecoderStream.CODE) a.frame(o.getString("hex"));
                    else a.invalid();
                    break;
                case "callback":
                    int code = o.getInt("code");
                    JSONArray ints = o.getJSONArray("ints");
                    if (ints.length() == 1 || (ints.length() > 0 && (code == 1031 || code == 1032))) a.callback(code, ints.getInt(0));
                    else if (code < 1000) a.invalid();
                    break;
                case "start": case "stop": case "marker": case "disconnect": case "chunk": break;
                default: a.invalid();
            }
        } catch (JSONException e) { a.invalid(); }
    }
}

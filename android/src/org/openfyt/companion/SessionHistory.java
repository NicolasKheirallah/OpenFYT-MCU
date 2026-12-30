package org.openfyt.companion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** A checkpoint replaces the current slot. Only starting a session advances the ring. */
final class SessionHistory {
    static final int LIMIT = 20;
    static String slot(long session) { return "session_" + (session % LIMIT); }

    static final class Snapshot {
        final Set<String> recordings = new TreeSet<>();
        final Set<Integer> met = new TreeSet<>();
        final Map<Integer, Integer> publication = new TreeMap<>();
        final Map<Integer, Integer> tracked = new TreeMap<>();
        final Map<Integer, Integer> disagreements = new TreeMap<>();
        final Map<String, Integer> actions = new TreeMap<>();

        String encode() {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeInt(1);
                out.writeInt(recordings.size());
                for (String id : recordings) out.writeUTF(id);
                for (int code : Wk2Reports.subscriptions()) {
                    out.writeInt(code);
                    out.writeByte(publication.get(code));
                    out.writeInt(disagreements.get(code));
                    out.writeInt(tracked.get(code));
                    out.writeBoolean(met.contains(code));
                }
                out.writeInt(actions.size());
                for (Map.Entry<String, Integer> entry : actions.entrySet()) {
                    out.writeUTF(entry.getKey());
                    out.writeByte(entry.getValue());
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }

        static Snapshot decode(String data) {
            if (data == null) return null;
            Snapshot s = new Snapshot();
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(data)))) {
                if (in.readInt() != 1) return null;
                int count = in.readInt();
                if (count < 1 || count > 12) return null;
                for (int i = 0; i < count; i++) s.recordings.add(in.readUTF());
                for (int code : Wk2Reports.subscriptions()) {
                    if (in.readInt() != code) return null;
                    int score = in.readUnsignedByte(), conflicts = in.readInt();
                    int changes = in.readInt();
                    if (score > 3 || conflicts < 0 || conflicts > count || changes < 0 || changes > count) return null;
                    s.tracked.put(code, changes);
                    s.publication.put(code, score);
                    s.disagreements.put(code, conflicts);
                    if (in.readBoolean()) s.met.add(code);
                }
                int actions = in.readInt();
                if (actions < 0 || actions > count * Wk2Reports.subscriptions().length) return null;
                for (int i = 0; i < actions; i++) {
                    String key = in.readUTF();
                    int score = in.readUnsignedByte();
                    if (score > 4) return null;
                    s.actions.put(key, score);
                }
                return in.available() == 0 ? s : null;
            } catch (IOException | IllegalArgumentException e) { return null; }
        }
    }

    private static <T> Set<T> difference(Set<T> left, Set<T> right) {
        Set<T> result = new TreeSet<>(left);
        result.removeAll(right);
        return result;
    }

    static String compare(String older, Snapshot a, String newer, Snapshot b) {
        int added = difference(b.recordings, a.recordings).size();
        int removed = difference(a.recordings, b.recordings).size();
        StringBuilder text = new StringBuilder("OpenFYT · WK2 session comparison\nEarlier · ").append(older)
                .append("\nLater · ").append(newer)
                .append("\n\nRecording IDs · shared ").append(b.recordings.size() - added)
                .append(" · added ").append(added).append(" · removed ").append(removed)
                .append("\nSnapshots use each session’s last available analysis. Rolling evidence can expire.")
                .append("\nNewly met ").append(difference(b.met, a.met))
                .append("\nReopened ").append(difference(a.met, b.met))
                .append("\n\nPublication /3 · disagreement recordings · later status");
        for (int code : Wk2Reports.subscriptions()) {
            text.append("\n").append(code).append(" · ").append(a.publication.get(code)).append(" → ")
                    .append(b.publication.get(code)).append(" · ").append(a.disagreements.get(code))
                    .append(" → ").append(b.disagreements.get(code))
                    .append(b.met.contains(code) ? " · threshold met" : " · unresolved");
        }
        text.append("\n\nClean recordings with matching frame and callback changes");
        for (int code : Wk2Reports.subscriptions()) {
            text.append("\n").append(code).append(" · ").append(a.tracked.get(code)).append(" → ").append(b.tracked.get(code));
        }
        Set<String> keys = new TreeSet<>(a.actions.keySet());
        keys.addAll(b.actions.keySet());
        text.append("\n\nAction confidence /4 · — means no qualifying response");
        for (String key : keys) {
            text.append("\n").append(key.replace("\t", " · ")).append(" · ")
                    .append(a.actions.containsKey(key) ? a.actions.get(key).toString() : "—").append(" → ")
                    .append(b.actions.containsKey(key) ? b.actions.get(key).toString() : "—");
        }
        return text.append("\n\nThese scores cannot establish a vehicle function or installed equipment.\n").toString();
    }
}

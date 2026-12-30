package org.openfyt.companion;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;

/** Private FIFO of stopped JSONL recordings. Only published files enter comparisons. */
final class TrialArchive {
    private static final int LIMIT = 12;
    private final File dir;

    TrialArchive(File root) {
        dir = new File(root, "wk2-trials");
    }

    private File[] files() throws IOException {
        Files.createDirectories(dir.toPath());
        File[] files = dir.listFiles((d, name) -> name.matches("[0-9]{19}\\.jsonl"));
        if (files == null) throw new IOException("Cannot read trial archive");
        Arrays.sort(files, Comparator.reverseOrder());
        return files;
    }

    File[] recent() throws IOException {
        File[] files = files();
        return files.length <= LIMIT ? files : Arrays.copyOf(files, LIMIT);
    }

    void save(String[] rows) throws IOException {
        synchronized (TrialArchive.class) {
            File[] old = files();
            long id = System.currentTimeMillis();
            if (old.length > 0) id = Math.max(id, Long.parseLong(old[0].getName().substring(0, 19)) + 1);
            File dest = new File(dir, String.format(java.util.Locale.ROOT, "%019d.jsonl", id));
            File tmp = new File(dir, "pending.tmp");
            try {
                try (BufferedWriter out = Files.newBufferedWriter(tmp.toPath())) {
                    for (String row : rows) out.write(row);
                }
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp.toPath());
            }
            for (int i = LIMIT - 1; i < old.length; i++) Files.deleteIfExists(old[i].toPath());
        }
    }

    void clear() throws IOException {
        synchronized (TrialArchive.class) {
            for (File file : files()) Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(new File(dir, "pending.tmp").toPath());
        }
    }
}

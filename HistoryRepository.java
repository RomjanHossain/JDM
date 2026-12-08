
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Append-only TSV history. Simple, human-readable and dependency-free. */
public final class HistoryRepository {
    private final Path file;

    public HistoryRepository(Path file) {
        this.file = file;
    }

    public synchronized void append(HistoryEntry entry) {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            String line = String.join("\t",
                    Integer.toString(entry.id()),
                    clean(entry.url()),
                    clean(entry.filename()),
                    entry.state(),
                    Long.toString(entry.bytes()),
                    Long.toString(entry.total()),
                    entry.at().toString(),
                    clean(entry.detail())) + System.lineSeparator();
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(line);
            }
        } catch (IOException e) {
            System.err.println("Warning: could not write history: " + e.getMessage());
        }
    }

    public List<HistoryEntry> recent(int limit) {
        if (!Files.exists(file)) return List.of();
        List<HistoryEntry> all = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] p = line.split("\\t", -1);
                if (p.length < 8) continue;
                try {
                    all.add(new HistoryEntry(
                            Integer.parseInt(p[0]), p[1], p[2], p[3],
                            Long.parseLong(p[4]), Long.parseLong(p[5]),
                            Instant.parse(p[6]), p[7]));
                } catch (RuntimeException ignored) {
                    // Skip a corrupt row instead of failing the whole history view.
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        Collections.reverse(all);
        return all.stream().limit(Math.max(0, limit)).toList();
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }
}

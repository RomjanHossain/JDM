
import java.time.Instant;

public record HistoryEntry(
        int id,
        String url,
        String filename,
        String state,
        long bytes,
        long total,
        Instant at,
        String detail) {
}


import java.time.Instant;

/** Immutable snapshot handed to the renderer, so no lock is held while drawing. */
public record TaskView(
        int id,
        String filename,
        DownloadState state,
        long bytes,
        long total,
        double speed,
        String error,
        String target,
        Instant startedAt,
        int attempts) {
}

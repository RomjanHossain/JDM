
import java.net.URI;
import java.time.Duration;

/** @param rangeStart -1 means "no Range header". */
public record DownloadRequest(
        URI uri,
        long rangeStart,
        String ifRange,
        Duration timeout) {
}

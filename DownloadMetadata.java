
import java.net.URI;

/** Immutable view of the headers that matter to a download. */
public record DownloadMetadata(
        String filename,
        long contentLength,
        String contentType,
        boolean acceptRanges,
        String etag,
        String lastModified,
        int statusCode,
        URI finalUri) {
}

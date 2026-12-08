
import java.io.IOException;
import java.io.InputStream;

public record DownloadResponse(
        DownloadMetadata metadata,
        InputStream body,
        boolean partial,
        long rangeStart,
        String contentRange) implements AutoCloseable {

    public DownloadResponse(DownloadMetadata metadata, InputStream body, boolean partial, long rangeStart) {
        this(metadata, body, partial, rangeStart, null);
    }

    @Override
    public void close() throws IOException {
        if (body != null) body.close();
    }
}

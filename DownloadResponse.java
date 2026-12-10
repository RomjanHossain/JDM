
import java.io.IOException;
import java.io.InputStream;

public record DownloadResponse(
    DownloadMetadata metadata,
    InputStream body,
    boolean partial,
    long rangeStart,
    String contentRange) implements AutoCloseable {

  @Override
  public void close() throws IOException {
    if (body != null) body.close();
  }
}

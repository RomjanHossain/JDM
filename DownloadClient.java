

import java.net.URI;

/** Abstraction over HTTP so the engine can be tested without the real network. */
public interface DownloadClient extends AutoCloseable {
    DownloadMetadata probe(URI uri) throws DownloadException;

    DownloadResponse open(DownloadRequest request) throws DownloadException;

    @Override
    default void close() {}
}

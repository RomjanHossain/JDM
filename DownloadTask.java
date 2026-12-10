import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One download and its live state.
 *
 * <p>The worker thread writes the counters and flags; the UI thread reads
 * them. AtomicLong makes the byte counter safe, volatile makes the rest
 * visible across threads. The UI only ever reads immutable {@link View}s.
 */
public final class DownloadTask {

    /** Immutable snapshot for the renderer, so no lock is held while drawing. */
    public record View(int id, String filename, DownloadState state, long bytes,
            long total, double speed, String error) {
    }

    private final int id;
    private final URI url;
    private final String filename;
    private final Path target;
    private final Path partial;

    private volatile DownloadState state = DownloadState.QUEUED;
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private volatile long total = -1;
    private volatile double speed;
    private volatile String error = "";
    private volatile int attempts;
    private volatile String etag;
    private volatile String lastModified;

    private volatile boolean pauseRequested;
    private volatile boolean cancelRequested;
    private volatile boolean deleteOnCancel;
    private volatile InputStream stream;

    private long speedBytes;
    private long speedNanos = System.nanoTime();

    public DownloadTask(int id, URI url, String filename, FileStore store) {
        this.id = id;
        this.url = url;
        this.filename = filename;
        this.target = store.target(filename);
        this.partial = store.partial(filename);
    }

    public int id() {
        return id;
    }

    public URI url() {
        return url;
    }

    public String filename() {
        return filename;
    }

    public Path target() {
        return target;
    }

    public Path partial() {
        return partial;
    }

    public DownloadState state() {
        return state;
    }

    public void state(DownloadState value) {
        state = value;
    }

    public long bytes() {
        return bytes.get();
    }

    public void bytes(long value) {
        bytes.set(value);
        speedBytes = value;
        speedNanos = System.nanoTime();
    }

    public long total() {
        return total;
    }

    public void total(long value) {
        total = value;
    }

    public double speed() {
        return speed;
    }

    public String error() {
        return error;
    }

    public void error(String value) {
        error = value == null ? "" : value;
    }

    public int attempts() {
        return attempts;
    }

    public void attempt() {
        attempts++;
    }

    public void resetAttempts() {
        attempts = 0;
    }

    public String etag() {
        return etag;
    }

    public String lastModified() {
        return lastModified;
    }

    public void validators(String etag, String lastModified) {
        this.etag = etag;
        this.lastModified = lastModified;
    }

    /** True only for the caller that gets to run this task. */
    public boolean begin() {
        return scheduled.compareAndSet(false, true);
    }

    public void end() {
        scheduled.set(false);
    }

    public boolean pauseRequested() {
        return pauseRequested;
    }

    public boolean cancelRequested() {
        return cancelRequested;
    }

    public boolean deleteOnCancel() {
        return deleteOnCancel;
    }

    public void requestPause() {
        pauseRequested = true;
    }

    public void requestCancel(boolean deletePartial) {
        cancelRequested = true;
        deleteOnCancel = deletePartial;
    }

    public void clearFlags() {
        pauseRequested = false;
        cancelRequested = false;
    }

    /** Add a chunk and refresh the speed estimate at most twice a second. */
    public void addBytes(long chunk) {
        long done = bytes.addAndGet(chunk);
        long now = System.nanoTime();
        if (now - speedNanos >= 500_000_000L) {
            speed = (done - speedBytes) * 1_000_000_000.0 / (now - speedNanos);
            speedBytes = done;
            speedNanos = now;
        }
    }

    public void stream(InputStream value) {
        stream = value;
    }

    /** Closing the stream unblocks a worker that is stuck in read(). */
    public void closeStream() {
        InputStream current = stream;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {
                // The worker notices the flag on its next loop.
            }
        }
    }

    public View view() {
        return new View(id, filename, state, bytes.get(), total, speed, error);
    }
}

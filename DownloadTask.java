
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** One download: identity, target, state, counters and cooperative stop flags. */
public final class DownloadTask {
    private final int id;
    private final URI url;
    private final String filename;
    private final Path target;
    private final Path partial;
    private final Optional<String> checksum;
    private final Instant created = Instant.now();

    private final AtomicReference<DownloadState> state = new AtomicReference<>(DownloadState.QUEUED);
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final SpeedTracker tracker = new SpeedTracker();

    private volatile long totalBytes = -1;
    private volatile double speed;
    private volatile String error;
    private volatile String etag;
    private volatile String lastModified;
    private volatile String contentType;
    private volatile boolean ranges;
    private volatile boolean pauseRequested;
    private volatile boolean cancelRequested;
    private volatile boolean shutdownRequested;
    private volatile boolean deleteOnCancel;
    private volatile InputStream activeStream;
    private volatile Instant finishedAt;

    public DownloadTask(int id, URI url, String filename, Path downloadDir, Optional<String> checksum) {
        this.id = id;
        this.url = url;
        this.filename = filename;
        this.target = downloadDir.resolve(filename);
        this.partial = downloadDir.resolve(filename + ".part");
        this.checksum = checksum == null ? Optional.empty() : checksum;
    }

    public int id() { return id; }
    public URI url() { return url; }
    public String filename() { return filename; }
    public Path target() { return target; }
    public Path partial() { return partial; }
    public Optional<String> checksum() { return checksum; }
    public Instant created() { return created; }
    public Instant finishedAt() { return finishedAt; }

    public DownloadState state() { return state.get(); }
    public void state(DownloadState value) { state.set(value); }

    public long bytes() { return bytes.get(); }
    public void bytes(long value) { bytes.set(value); }
    public void addBytes(long delta) { bytes.addAndGet(delta); }

    public long totalBytes() { return totalBytes; }
    public void totalBytes(long value) { this.totalBytes = value; }

    public double speed() { return speed; }
    public void speed(double value) { this.speed = value; }

    public String error() { return error; }
    public void error(String value) { this.error = value; }

    public String etag() { return etag; }
    public String lastModified() { return lastModified; }
    public String contentType() { return contentType; }
    public boolean ranges() { return ranges; }

    public AtomicInteger attempts() { return attempts; }
    public AtomicBoolean scheduled() { return scheduled; }
    public SpeedTracker tracker() { return tracker; }

    public boolean pauseRequested() { return pauseRequested; }
    public boolean cancelRequested() { return cancelRequested; }
    public boolean shutdownRequested() { return shutdownRequested; }
    public boolean deleteOnCancel() { return deleteOnCancel; }

    public void updateMetadata(long total, String etag, String lastModified, String contentType, boolean ranges) {
        if (total > 0) this.totalBytes = total;
        this.etag = etag;
        this.lastModified = lastModified;
        this.contentType = contentType;
        this.ranges = ranges;
    }

    public void requestPause() { this.pauseRequested = true; }
    public void requestCancel(boolean deletePartial) {
        this.cancelRequested = true;
        this.deleteOnCancel = deletePartial;
    }
    public void requestShutdown() { this.shutdownRequested = true; }

    public void clearFlags() {
        this.pauseRequested = false;
        this.cancelRequested = false;
        this.shutdownRequested = false;
    }

    public void stream(InputStream stream) { this.activeStream = stream; }

    /** Closing the stream unblocks a worker that is stuck in InputStream.read(). */
    public void closeStream() {
        InputStream stream = this.activeStream;
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // The worker will notice the flag on its next loop iteration.
            }
        }
    }

    public void markFinished() { this.finishedAt = Instant.now(); }

    public TaskView view() {
        return new TaskView(id, filename, state.get(), bytes.get(), totalBytes, speed,
                error, target.toString(), created, attempts.get());
    }
}


import java.io.IOException;

/**
 * Shared token bucket. All workers pull from the same bucket, so the configured
 * limit is a global bandwidth cap rather than a per-download cap.
 */
public final class RateLimiter {
    private volatile double bytesPerSecond;
    private double tokens;
    private long lastNanos;

    public RateLimiter(long bytesPerSecond) {
        this.bytesPerSecond = bytesPerSecond;
        this.tokens = bytesPerSecond;
        this.lastNanos = System.nanoTime();
    }

    public void setRate(long bytesPerSecond) {
        synchronized (this) {
            this.bytesPerSecond = bytesPerSecond;
            this.tokens = bytesPerSecond;
            this.lastNanos = System.nanoTime();
        }
    }

    public long rate() { return (long) bytesPerSecond; }

    /** Block until enough tokens exist to send {@code bytes}. */
    public void acquire(long bytes) throws IOException {
        double rate = bytesPerSecond;
        if (rate <= 0 || bytes <= 0) return;

        while (true) {
            long waitNanos;
            synchronized (this) {
                rate = bytesPerSecond;
                if (rate <= 0) return;
                long now = System.nanoTime();
                double elapsed = (now - lastNanos) / 1_000_000_000.0;
                lastNanos = now;
                tokens = Math.min(rate, tokens + elapsed * rate);
                if (tokens >= bytes) {
                    tokens -= bytes;
                    return;
                }
                waitNanos = (long) (((bytes - tokens) / rate) * 1_000_000_000.0);
            }
            try {
                // Sleep outside the monitor so other workers can keep making progress.
                Thread.sleep(Math.max(1, Math.min(waitNanos, 200_000_000L) / 1_000_000L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for bandwidth", e);
            }
        }
    }
}

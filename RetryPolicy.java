
import java.util.Optional;

/** Exponential backoff with bounded jitter, expressed as an immutable record. */
public record RetryPolicy(int maxRetries, long baseDelayMillis, double multiplier, long maxDelayMillis) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(3, 1_000, 2.0, 30_000);

    public RetryPolicy {
        if (maxRetries < 0) throw new IllegalArgumentException("maxRetries must be >= 0");
        if (baseDelayMillis < 1) throw new IllegalArgumentException("baseDelay must be positive");
        if (multiplier < 1) throw new IllegalArgumentException("multiplier must be >= 1");
        if (maxDelayMillis < baseDelayMillis) throw new IllegalArgumentException("maxDelay must be >= baseDelay");
    }

    /** {@code attempt} is 1-based. Empty means "give up". */
    public Optional<Long> delayFor(int attempt) {
        if (attempt < 1 || attempt > maxRetries) return Optional.empty();
        double delay = Math.min(baseDelayMillis * Math.pow(multiplier, attempt - 1), maxDelayMillis);
        long jitter = (long) (delay * 0.2 * (Math.random() * 2 - 1));
        return Optional.of(Math.max(100, Math.round(delay + jitter)));
    }

    public boolean canRetry(int attempt) {
        return attempt <= maxRetries;
    }
}

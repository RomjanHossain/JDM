
import java.util.ArrayDeque;

/** Two-second sliding window used for smooth speed / ETA numbers. */
public final class SpeedTracker {
    private record Sample(long timeNanos, long bytes) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private static final long WINDOW_NANOS = 2_000_000_000L;

    public synchronized void add(long bytes) {
        if (bytes <= 0) return;
        long now = System.nanoTime();
        prune(now);
        samples.addLast(new Sample(now, bytes));
    }

    public synchronized double perSecond() {
        long now = System.nanoTime();
        prune(now);
        if (samples.isEmpty()) return 0;
        long sum = 0;
        for (Sample s : samples) sum += s.bytes();
        long span = Math.max(250_000_000L, now - samples.peekFirst().timeNanos());
        return sum * 1_000_000_000.0 / span;
    }

    public synchronized void reset() {
        samples.clear();
    }

    private void prune(long now) {
        while (!samples.isEmpty() && now - samples.peekFirst().timeNanos() > WINDOW_NANOS) {
            samples.removeFirst();
        }
    }
}

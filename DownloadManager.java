

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the queue, workers, retry scheduler and persistence. The CLI never
 * touches network or file APIs directly.
 */
public final class DownloadManager {
    private static final Logger LOG = Logger.getLogger(DownloadManager.class.getName());
    private static final long META_INTERVAL_NANOS = 1_000_000_000L;

    private final Config config;
    private final ConfigRepository configRepository;
    private final Path dataDir;
    private final FileStore fileStore;
    private final HistoryRepository history;
    private final DownloadClient client;
    private final DownloadQueue queue = new DownloadQueue();

    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "jdm-retry");
        t.setDaemon(true);
        return t;
    });
    private final Semaphore permits;
    private final RateLimiter limiter;
    private volatile RetryPolicy retryPolicy;

    private final AtomicInteger nextId = new AtomicInteger(1);
    private final AtomicInteger active = new AtomicInteger();
    private final Map<Integer, Future<?>> futures = new ConcurrentHashMap<>();
    private volatile boolean accepting = true;

    public DownloadManager(Config config, ConfigRepository configRepository, Path dataDir) throws IOException {
        this.config = config;
        this.configRepository = configRepository;
        this.dataDir = dataDir;
        Files.createDirectories(dataDir);
        this.fileStore = new FileStore(config.downloadDir());
        this.history = new HistoryRepository(dataDir.resolve("history.tsv"));
        this.client = new JdkDownloadClient(Duration.ofSeconds(config.timeoutSeconds()));
        this.permits = new Semaphore(config.maxConcurrent());
        this.limiter = new RateLimiter(config.speedLimitBytes());
        this.retryPolicy = new RetryPolicy(config.maxRetries(), 1_000, 2.0, 30_000);
        restoreUnfinished();
    }

    /**
     * Rebuild the queue from the .meta sidecars left by earlier runs. Without
     * this, the queue only lived in memory and unfinished downloads vanished
     * as soon as the application was closed.
     */
    private void restoreUnfinished() {
        int maxId = 0;
        for (String filename : fileStore.metaFiles()) {
            ResumeState saved = fileStore.readMeta(filename).orElse(null);
            if (saved == null) continue;
            // A final file means the transfer was already completed and
            // finalised; its .meta is stale and there is nothing to resume.
            if (Files.exists(fileStore.target(filename))) continue;

            URI uri;
            try {
                uri = UrlValidator.validate(saved.url());
            } catch (InvalidUrlException e) {
                continue;
            }

            int id = saved.id() > 0 ? saved.id() : nextId.getAndIncrement();
            DownloadTask task = new DownloadTask(id, uri, filename, config.downloadDir(),
                    saved.checksum() == null ? Optional.empty() : Optional.of(saved.checksum()));
            task.updateMetadata(saved.totalSize(), saved.etag(), saved.lastModified(), null, true);

            Path partial = fileStore.partial(filename);
            boolean hasPartial = Files.exists(partial) && saved.bytesWritten() > 0;
            if (hasPartial) {
                task.bytes(Math.min(saved.bytesWritten(), fileStore.sizeOf(partial)));
            } else {
                task.bytes(0);
                fileStore.deletePartialQuietly(filename);
            }

            DownloadState state = parseState(saved.state());
            if (state == null || state.isActive() || state == DownloadState.RETRYING) {
                state = hasPartial ? DownloadState.PAUSED : DownloadState.QUEUED;
            }
            task.state(state);
            queue.add(task);
            maxId = Math.max(maxId, id);
        }
        nextId.set(Math.max(nextId.get(), maxId + 1));
    }

    private static DownloadState parseState(String value) {
        try {
            return DownloadState.valueOf(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public Path dataDir() { return dataDir; }
    public FileStore fileStore() { return fileStore; }
    public Config config() { return config; }
    public int activeCount() { return active.get(); }
    public int size() { return queue.size(); }

    /** Re-read runtime-tunable settings after `config key value`. */
    public void applyConfigChanges() {
        limiter.setRate(config.speedLimitBytes());
        retryPolicy = new RetryPolicy(config.maxRetries(), 1_000, 2.0, 30_000);
        try {
            configRepository.save();
        } catch (IOException e) {
            LOG.warning("Could not save config: " + e.getMessage());
        }
    }

    /** Probe now so `add` can report name/size, but queue even if offline. */
    public DownloadTask add(URI url, Optional<String> checksum, Optional<String> name) throws DownloadException {
        if (!accepting) throw new DownloadException("Download manager is shutting down");

        DownloadMetadata meta = null;
        try {
            meta = client.probe(url);
        } catch (DownloadException e) {
            LOG.fine("Deferred probe for " + url + ": " + e.getMessage());
        }

        final DownloadMetadata metadata = meta;
        String desired = name.filter(s -> !s.isBlank())
                .map(FilenameSanitizer::sanitize)
                .orElseGet(() -> metadata != null ? FilenameSanitizer.sanitize(metadata.filename())
                        : FilenameSanitizer.fromUri(url));
        String filename = fileStore.uniqueName(desired);

        DownloadTask task = new DownloadTask(nextId.getAndIncrement(), url, filename, config.downloadDir(), checksum);
        if (metadata != null) {
            updateMetadata(task, metadata);
            task.totalBytes(metadata.contentLength());
        } else {
            task.error("Server metadata unavailable; will retry on start");
        }
        writeInitialMeta(task);
        queue.add(task);
        return task;
    }

    private void updateMetadata(DownloadTask task, DownloadMetadata meta) {
        task.updateMetadata(meta.contentLength(), meta.etag(), meta.lastModified(),
                meta.contentType(), meta.acceptRanges());
    }

    private void writeInitialMeta(DownloadTask task) {
        ResumeState state = fileStore.newState(task.id(), task.url().toString(), task.filename(),
                task.etag(), task.lastModified(), task.totalBytes(), task.checksum().orElse(null),
                "QUEUED", 0);
        try {
            fileStore.writeMeta(state);
        } catch (IOException e) {
            LOG.warning("Could not write resume metadata: " + e.getMessage());
        }
    }

    private DownloadTask existing(int id) {
        DownloadTask task = queue.get(id);
        if (task == null) throw new IllegalArgumentException("No download with id " + id);
        return task;
    }

    public void start(int id) {
        DownloadTask task = existing(id);
        if (task.state() == DownloadState.COMPLETED) return;
        if (task.state() == DownloadState.CANCELLED) {
            task.state(DownloadState.QUEUED);
            task.attempts().set(0);
            task.error(null);
            task.bytes(0);
            task.tracker().reset();
        } else if (task.state() == DownloadState.FAILED) {
            task.attempts().set(0);
            task.error(null);
            task.bytes(0);
            task.tracker().reset();
        }
        task.clearFlags();
        queue.removeFromPending(task);
        submit(task);
    }

    public int startAll() {
        int count = 0;
        for (DownloadTask task : queue.snapshot()) {
            if (task.state() == DownloadState.QUEUED || task.state() == DownloadState.PAUSED
                    || task.state() == DownloadState.FAILED) {
                start(task.id());
                count++;
            }
        }
        return count;
    }

    public void pause(int id) {
        DownloadTask task = existing(id);
        if (task.state().isActive()) {
            task.requestPause();
            task.closeStream();
        } else if (task.state() == DownloadState.QUEUED || task.state() == DownloadState.RETRYING) {
            task.state(DownloadState.PAUSED);
        }
    }

    public int pauseAll() {
        int count = 0;
        for (DownloadTask task : queue.snapshot()) {
            if (task.state().isActive() || task.state() == DownloadState.QUEUED
                    || task.state() == DownloadState.RETRYING) {
                pause(task.id());
                count++;
            }
        }
        return count;
    }

    public void resume(int id) {
        DownloadTask task = existing(id);
        task.clearFlags();
        switch (task.state()) {
            case PAUSED, FAILED, CANCELLED -> start(id);
            case QUEUED -> submit(task);
            default -> { /* already running: clearing the flag is enough */ }
        }
    }

    public int resumeAll() {
        int count = 0;
        for (DownloadTask task : queue.snapshot()) {
            if (task.state() == DownloadState.PAUSED || task.state() == DownloadState.FAILED) {
                resume(task.id());
                count++;
            }
        }
        return count;
    }

    public void cancel(int id, boolean deletePartial) {
        DownloadTask task = existing(id);
        task.requestCancel(deletePartial);
        task.closeStream();
        if (!task.state().isActive()) {
            finishCancel(task);
        }
    }

    public int cancelAll(boolean deletePartial) {
        int count = 0;
        for (DownloadTask task : queue.snapshot()) {
            if (!task.state().isTerminal()) {
                cancel(task.id(), deletePartial);
                count++;
            }
        }
        return count;
    }

    private void finishCancel(DownloadTask task) {
        task.state(DownloadState.CANCELLED);
        task.error(null);
        task.speed(0);
        if (task.deleteOnCancel()) {
            try {
                fileStore.deleteAll(task.filename());
            } catch (IOException e) {
                LOG.warning("Could not delete partial file: " + e.getMessage());
            }
        } else {
            persistProgress(task);
        }
        recordHistory(task, DownloadState.CANCELLED, "cancelled by user");
    }

    public boolean remove(int id) {
        DownloadTask task = queue.get(id);
        if (task == null) return false;
        if (task.state().isActive()) cancel(id, false);
        queue.remove(id);
        return true;
    }

    public Optional<TaskView> status(int id) {
        DownloadTask task = queue.get(id);
        return task == null ? Optional.empty() : Optional.of(task.view());
    }

    public List<TaskView> list() {
        return queue.snapshot().stream().map(DownloadTask::view).toList();
    }

    public List<HistoryEntry> history(int limit) {
        return history.recent(limit);
    }

    private void submit(DownloadTask task) {
        if (task.pauseRequested()) {
            task.state(DownloadState.PAUSED);
            task.scheduled().set(false);
            return;
        }
        if (task.cancelRequested()) {
            finishCancel(task);
            task.scheduled().set(false);
            return;
        }
        if (task.state() == DownloadState.COMPLETED || task.state() == DownloadState.CANCELLED) {
            task.scheduled().set(false);
            return;
        }
        if (!accepting) return;
        if (!task.scheduled().compareAndSet(false, true)) return;

        task.state(DownloadState.CONNECTING);
        task.error(null);
        try {
            Future<?> future = workers.submit(() -> run(task));
            futures.put(task.id(), future);
        } catch (RuntimeException e) {
            task.scheduled().set(false);
            task.state(DownloadState.QUEUED);
            LOG.warning("Could not schedule task " + task.id() + ": " + e.getMessage());
        }
    }

    private void run(DownloadTask task) {
        boolean hasPermit = false;
        AtomicLong lastMetaWrite = new AtomicLong();
        try {
            permits.acquire();
            hasPermit = true;
            active.incrementAndGet();
            checkFlags(task);

            // Re-probe on start: the URL may have been unreachable when `add` ran.
            DownloadMetadata meta = client.probe(task.url());
            updateMetadata(task, meta);
            checkFlags(task);

            long offset = chooseOffset(task, meta);
            if (offset <= 0) {
                fileStore.deletePartial(task.filename());
                task.bytes(0);
                task.tracker().reset();
            } else {
                task.bytes(offset);
            }

            String validator = meta.etag() != null ? meta.etag() : meta.lastModified();
            long expectedTotal = expectedTotal(meta, offset);
            task.totalBytes(expectedTotal);
            fileStore.checkSpace(expectedTotal > 0 ? expectedTotal - offset : 0);

            try (DownloadResponse response = client.open(new DownloadRequest(
                    task.url(), offset > 0 ? offset : -1,
                    offset > 0 ? validator : null,
                    Duration.ofSeconds(config.timeoutSeconds())))) {
                checkFlags(task);

                if (offset > 0 && !response.partial()) {
                    // Server ignored Range (or If-Range rejected): restart cleanly.
                    fileStore.deletePartial(task.filename());
                    task.bytes(0);
                    task.tracker().reset();
                    offset = 0;
                    expectedTotal = meta.contentLength();
                    task.totalBytes(expectedTotal);
                } else if (response.partial()) {
                    // Content-Range is authoritative: for 206, Content-Length is
                    // only the length of the *remaining* slice, not the file.
                    long serverTotal = RangeSupport.totalOf(response.contentRange());
                    if (serverTotal > 0) {
                        expectedTotal = serverTotal;
                    } else if (offset > 0 && response.metadata().contentLength() > 0) {
                        expectedTotal = offset + response.metadata().contentLength();
                    }
                    task.totalBytes(expectedTotal);
                }

                task.state(DownloadState.DOWNLOADING);
                task.stream(response.body());
                final long startOffset = offset;
                final long total = expectedTotal;

                long appended = fileStore.transfer(response.body(), fileStore.partial(task.filename()),
                        total > 0 ? total - startOffset : -1,
                        (chunk, written) -> {
                            checkFlags(task);
                            if (chunk > 0) task.tracker().add(chunk);
                            task.bytes(startOffset + written);
                            task.speed(task.tracker().perSecond());
                            long now = System.nanoTime();
                            if (now - lastMetaWrite.get() > META_INTERVAL_NANOS) {
                                lastMetaWrite.set(now);
                                persistProgress(task);
                            }
                        }, limiter);
                task.stream(null);

                long finalBytes = startOffset + appended;
                task.bytes(finalBytes);
                task.speed(task.tracker().perSecond());
                persistProgress(task);

                Path finalPath = fileStore.finalize(task.filename(),
                        total > 0 ? total : finalBytes, task.checksum());
                task.state(DownloadState.COMPLETED);
                task.error("Saved as " + finalPath.getFileName());
                task.markFinished();
                task.speed(0);
                recordHistory(task, DownloadState.COMPLETED, finalPath.toString());
            }
        } catch (TransferAbortedException e) {
            handleAbort(task, e.reason());
        } catch (ResumeNotSupportedException e) {
            // Validate-before-resume failed: throw away the partial and start over.
            fileStore.deletePartialQuietly(task.filename());
            task.bytes(0);
            task.tracker().reset();
            handleFailure(task, e, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            handleAbort(task, TransferAbortedException.Reason.SHUTDOWN);
        } catch (IOException e) {
            try {
                checkFlags(task); // stream may have been closed by pause/cancel
                handleFailure(task, new NetworkException("I/O error: " + e.getMessage(),
                        task.url().toString(), e), true);
            } catch (TransferAbortedException aborted) {
                handleAbort(task, aborted.reason());
            }
        } catch (DownloadException e) {
            handleFailure(task, e, isRetryable(e));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Unexpected error in task " + task.id(), e);
            handleFailure(task, e, false);
        } finally {
            task.stream(null);
            futures.remove(task.id());
            task.scheduled().set(false);
            if (hasPermit) {
                permits.release();
                active.decrementAndGet();
            }
        }
    }

    private long chooseOffset(DownloadTask task, DownloadMetadata meta) {
        if (!RangeSupport.resumable(meta)) return 0;
        ResumeState saved = fileStore.readMeta(task.filename()).orElse(null);
        if (saved == null || saved.bytesWritten() <= 0) return 0;
        // A .part that already holds the whole file is stale (crash before
        // finalisation) — asking for Range at EOF would get a 416.
        if (saved.totalSize() > 0 && saved.bytesWritten() >= saved.totalSize()) return 0;
        long partialSize = fileStore.sizeOf(task.partial());
        if (partialSize < saved.bytesWritten()) return 0;
        if (!RangeSupport.sameResource(meta, saved.etag(), saved.lastModified())) return 0;
        return Math.min(partialSize, saved.bytesWritten());
    }

    private static long expectedTotal(DownloadMetadata meta, long offset) {
        if (meta.contentLength() <= 0) return -1;
        return offset > 0 ? offset + meta.contentLength() : meta.contentLength();
    }

    private static void checkFlags(DownloadTask task) throws TransferAbortedException {
        if (task.cancelRequested()) throw new TransferAbortedException(TransferAbortedException.Reason.CANCEL);
        if (task.shutdownRequested()) throw new TransferAbortedException(TransferAbortedException.Reason.SHUTDOWN);
        if (task.pauseRequested()) throw new TransferAbortedException(TransferAbortedException.Reason.PAUSE);
    }

    private void handleAbort(DownloadTask task, TransferAbortedException.Reason reason) {
        switch (reason) {
            case PAUSE -> {
                task.state(DownloadState.PAUSED);
                task.speed(0);
                persistProgress(task);
            }
            case CANCEL -> finishCancel(task);
            case SHUTDOWN -> {
                task.state(DownloadState.QUEUED);
                task.speed(0);
                persistProgress(task);
            }
        }
    }

    private void handleFailure(DownloadTask task, Throwable failure, boolean retryable) {
        String message = failure.getMessage() == null
                ? failure.getClass().getSimpleName() : failure.getMessage();
        task.error(message);
        task.speed(0);

        if (retryable) {
            int attempt = task.attempts().incrementAndGet();
            Optional<Long> delay = retryPolicy.delayFor(attempt);
            if (delay.isPresent()) {
                task.state(DownloadState.RETRYING);
                final long millis = delay.get();
                scheduler.schedule(() -> submit(task), millis, TimeUnit.MILLISECONDS);
                LOG.info("Task " + task.id() + " retry " + attempt + " in " + millis + "ms: " + message);
                return;
            }
        }
        task.state(DownloadState.FAILED);
        task.markFinished();
        recordHistory(task, DownloadState.FAILED, message);
    }

    private static boolean isRetryable(Throwable t) {
        if (t instanceof HttpStatusException h) return h.retryable();
        if (t instanceof NetworkException n) return n.retryable();
        if (t instanceof InsufficientSpaceException || t instanceof ChecksumMismatchException
                || t instanceof InvalidUrlException) return false;
        return t instanceof IOException;
    }

    private void persistProgress(DownloadTask task) {
        ResumeState state = new ResumeState(task.id(), task.url().toString(), task.target().toString(),
                task.partial().toString(), task.bytes(), task.etag(), task.lastModified(),
                task.totalBytes(), task.checksum().orElse(null), task.state().name(),
                task.created(), Instant.now());
        try {
            fileStore.writeMeta(state);
        } catch (IOException e) {
            LOG.fine("Could not persist progress: " + e.getMessage());
        }
    }

    private void recordHistory(DownloadTask task, DownloadState state, String detail) {
        history.append(new HistoryEntry(task.id(), task.url().toString(), task.filename(),
                state.name(), task.bytes(), task.totalBytes(), Instant.now(), detail));
    }

    /** Cooperative shutdown: stop accepting, interrupt workers, save state. */
    public void shutdown() {
        if (!accepting) return;
        accepting = false;
        for (DownloadTask task : queue.snapshot()) {
            if (task.state().isActive() || task.state() == DownloadState.RETRYING) {
                task.requestShutdown();
                task.closeStream();
            }
        }
        workers.shutdownNow();
        scheduler.shutdownNow();
        try {
            workers.awaitTermination(5, TimeUnit.SECONDS);
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        client.close();
    }
}

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns the queue, the worker pool and the lifecycle of every download.
 * The UI talks to this class and to nothing else.
 */
public final class DownloadManager {
    private static final long META_INTERVAL_NANOS = 1_000_000_000L;

    private final Config config;
    private final FileStore files;
    private final HttpDownloadClient http;
    private final Map<Integer, DownloadTask> tasks = new ConcurrentHashMap<>();
    private final ExecutorService workers;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile boolean accepting = true;

    public DownloadManager(Config config) throws IOException {
        this.config = config;
        this.files = new FileStore(config.downloadDir());
        this.http = new HttpDownloadClient(Duration.ofSeconds(config.timeoutSeconds()));
        this.workers = Executors.newFixedThreadPool(config.maxConcurrent());
        restore();
    }

    public Config config() {
        return config;
    }

    public FileStore files() {
        return files;
    }

    public int activeCount() {
        return (int) tasks.values().stream().filter(task -> task.state().isActive()).count();
    }

    // ------------------------------------------------------------------- add

    /** Probe the URL (if possible), reserve a filename, and put it in the queue. */
    public DownloadTask add(URI url, Optional<String> name) throws DownloadException {
        if (!accepting) {
            throw new DownloadException("Download manager is shutting down");
        }
        HttpDownloadClient.Metadata probed = null;
        try {
            probed = http.probe(url);
        } catch (DownloadException e) {
            // The server may be offline right now; queue it and probe again on start.
        }
        final HttpDownloadClient.Metadata meta = probed;
        String desired = name.filter(value -> !value.isBlank())
                .map(Util::safeName)
                .orElseGet(() -> meta != null
                        ? Util.safeName(meta.filename())
                        : Util.nameFromUri(url));
        String filename;
        try {
            filename = files.reserveName(desired);
        } catch (IOException e) {
            throw new DownloadException("Cannot reserve a file for " + desired + ": "
                    + e.getMessage(), url.toString(), false, e);
        }

        DownloadTask task = new DownloadTask(nextId.getAndIncrement(), url, filename, files);
        if (meta != null) {
            task.total(meta.length());
            task.validators(meta.etag(), meta.lastModified());
        } else {
            task.error("Server unavailable; will retry on start");
        }
        saveMeta(task);
        tasks.put(task.id(), task);
        return task;
    }

    // -------------------------------------------------------------- controls

    public void start(int id) {
        DownloadTask task = existing(id);
        if (task.state() == DownloadState.COMPLETED) {
            return;
        }
        if (!task.begin()) {
            return; // already running or waiting for a worker
        }
        task.clearFlags();
        task.resetAttempts();
        task.error("");
        task.state(DownloadState.CONNECTING);
        workers.submit(() -> run(task));
    }

    public int startAll() {
        int count = 0;
        for (DownloadTask task : snapshot()) {
            if (task.state() == DownloadState.QUEUED
                    || task.state() == DownloadState.PAUSED
                    || task.state() == DownloadState.FAILED) {
                start(task.id());
                count++;
            }
        }
        return count;
    }

    public void pause(int id) {
        DownloadTask task = existing(id);
        task.requestPause();
        task.closeStream();
        if (!task.state().isActive()) {
            task.state(DownloadState.PAUSED);
            saveMeta(task);
        }
    }

    public int pauseAll() {
        int count = 0;
        for (DownloadTask task : snapshot()) {
            if (!task.state().isTerminal()) {
                pause(task.id());
                count++;
            }
        }
        return count;
    }

    public void resume(int id) {
        DownloadTask task = existing(id);
        task.clearFlags();
        start(id);
    }

    public int resumeAll() {
        int count = 0;
        for (DownloadTask task : snapshot()) {
            if (task.state() == DownloadState.PAUSED
                    || task.state() == DownloadState.FAILED) {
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
        for (DownloadTask task : snapshot()) {
            if (!task.state().isTerminal()) {
                cancel(task.id(), deletePartial);
                count++;
            }
        }
        return count;
    }

    public boolean remove(int id) {
        DownloadTask task = tasks.get(id);
        if (task == null) {
            return false;
        }
        if (!task.state().isTerminal()) {
            cancel(id, true);
        }
        tasks.remove(id);
        try {
            files.deleteAll(task.filename());
        } catch (IOException ignored) {
            // Best effort; the entry is gone from the queue either way.
        }
        return true;
    }

    public Optional<DownloadTask.View> status(int id) {
        DownloadTask task = tasks.get(id);
        return task == null ? Optional.empty() : Optional.of(task.view());
    }

    public List<DownloadTask.View> list() {
        return snapshot().stream().map(DownloadTask::view).toList();
    }

    /** Stop accepting work, stop the workers, and keep every partial file. */
    public void shutdown() {
        if (!accepting) {
            return;
        }
        accepting = false;
        for (DownloadTask task : snapshot()) {
            if (task.state().isActive() || task.state() == DownloadState.RETRYING) {
                task.requestPause();
                task.closeStream();
                saveMeta(task);
            }
        }
        workers.shutdownNow();
        try {
            workers.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        http.close();
    }

    // ------------------------------------------------------------- internals

    private DownloadTask existing(int id) {
        DownloadTask task = tasks.get(id);
        if (task == null) {
            throw new IllegalArgumentException("No download with id " + id);
        }
        return task;
    }

    private List<DownloadTask> snapshot() {
        List<DownloadTask> all = new ArrayList<>(tasks.values());
        all.sort(Comparator.comparingInt(DownloadTask::id));
        return all;
    }

    private void run(DownloadTask task) {
        try {
            if (task.pauseRequested()) {
                task.state(DownloadState.PAUSED);
                return;
            }
            if (task.cancelRequested()) {
                finishCancel(task);
                return;
            }
            for (int attempt = 0; ; attempt++) {
                try {
                    transfer(task);
                    return;
                } catch (DownloadException e) {
                    if (!e.retryable() || attempt >= config.maxRetries()) {
                        fail(task, e);
                        return;
                    }
                    task.attempt();
                    task.state(DownloadState.RETRYING);
                    task.error(e.context());
                    sleep(1000L * (attempt + 1));
                    if (task.pauseRequested() || task.cancelRequested()) {
                        stop(task);
                        return;
                    }
                    task.state(DownloadState.CONNECTING);
                } catch (IOException e) {
                    if (task.cancelRequested()) {
                        finishCancel(task);
                        return;
                    }
                    if (task.pauseRequested()) {
                        task.state(DownloadState.PAUSED);
                        saveMeta(task);
                        return;
                    }
                    if (attempt >= config.maxRetries()) {
                        fail(task, new DownloadException("I/O error: " + e.getMessage(),
                                task.url().toString(), false, e));
                        return;
                    }
                    task.attempt();
                    task.state(DownloadState.RETRYING);
                    task.error("I/O error: " + e.getMessage());
                    sleep(1000L * (attempt + 1));
                    task.state(DownloadState.CONNECTING);
                }
            }
        } catch (RuntimeException e) {
            fail(task, new DownloadException("Unexpected error: " + e,
                    task.url().toString(), false, e));
        } finally {
            task.end();
        }
    }

    /** One HTTP attempt: probe, resume if possible, stream, finalize. */
    private void transfer(DownloadTask task) throws DownloadException, IOException {
        HttpDownloadClient.Metadata meta = http.probe(task.url());
        task.total(meta.length());
        task.validators(meta.etag(), meta.lastModified());

        long offset = resumeOffset(task, meta);
        task.bytes(offset);

        String validator = HttpDownloadClient.strong(meta.etag());
        if (validator == null) {
            validator = meta.lastModified();
        }
        long total = meta.length();
        long[] lastMetaWrite = {0L};

        try (HttpDownloadClient.Response response = http.open(new HttpDownloadClient.Request(
                task.url(), offset > 0 ? offset : -1, offset > 0 ? validator : null,
                Duration.ofSeconds(config.timeoutSeconds())))) {

            if (task.pauseRequested() || task.cancelRequested()) {
                stop(task);
                return;
            }
            if (offset > 0 && !response.partial()) {
                // The server ignored the Range header (or If-Range rejected it).
                files.deleteAll(task.filename());
                offset = 0;
                task.bytes(0);
            } else if (response.partial()) {
                // On a 206, Content-Range is authoritative for the total size.
                long serverTotal = HttpDownloadClient.totalOf(response.contentRange());
                if (serverTotal > 0) {
                    total = serverTotal;
                }
                task.total(total);
            }

            task.state(DownloadState.DOWNLOADING);
            task.stream(response.body());
            final long start = offset;
            final long expected = total;
            long appended = files.transfer(response.body(), task.partial(), start,
                    (chunk, written) -> {
                        if (task.cancelRequested()) {
                            throw new IOException("cancelled");
                        }
                        if (task.pauseRequested()) {
                            throw new IOException("paused");
                        }
                        if (chunk > 0) {
                            task.addBytes(chunk);
                        }
                        long now = System.nanoTime();
                        if (now - lastMetaWrite[0] > META_INTERVAL_NANOS) {
                            lastMetaWrite[0] = now;
                            saveMeta(task);
                        }
                    });
            task.stream(null);

            long finalBytes = start + appended;
            task.bytes(finalBytes);
            saveMeta(task);

            Path saved;
            try {
                saved = files.finish(task.filename(), expected > 0 ? expected : finalBytes);
            } catch (IOException e) {
                throw new DownloadException(e.getMessage(), task.url().toString(), false, e);
            }
            task.state(DownloadState.COMPLETED);
            task.error("Saved as " + saved.getFileName());
        }
    }

    /** The byte to continue from, or 0 when a resume would be unsafe. */
    private long resumeOffset(DownloadTask task, HttpDownloadClient.Metadata meta) {
        if (!meta.ranges()) {
            return 0;
        }
        FileStore.ResumeState saved = files.readMeta(task.filename()).orElse(null);
        if (saved == null || saved.bytesWritten() <= 0) {
            return 0;
        }
        // A .part that is already the whole file is stale (a crash before finalisation).
        if (saved.totalSize() > 0 && saved.bytesWritten() >= saved.totalSize()) {
            return 0;
        }
        long partSize = files.sizeOf(task.partial());
        if (partSize < saved.bytesWritten()) {
            return 0;
        }
        if (!HttpDownloadClient.sameResource(meta, saved.etag(), saved.lastModified())) {
            return 0;
        }
        return Math.min(partSize, saved.bytesWritten());
    }

    private void stop(DownloadTask task) {
        if (task.cancelRequested()) {
            finishCancel(task);
            return;
        }
        task.state(DownloadState.PAUSED);
        saveMeta(task);
    }

    private void finishCancel(DownloadTask task) {
        task.state(DownloadState.CANCELLED);
        if (task.deleteOnCancel()) {
            try {
                files.deleteAll(task.filename());
            } catch (IOException ignored) {
                // The entry is cancelled either way.
            }
        } else {
            saveMeta(task);
        }
    }

    private void fail(DownloadTask task, DownloadException error) {
        task.state(DownloadState.FAILED);
        task.error(error.context());
    }

    private void saveMeta(DownloadTask task) {
        FileStore.ResumeState state = new FileStore.ResumeState(task.id(),
                task.url().toString(), task.target().toString(), task.partial().toString(),
                task.bytes(), task.etag(), task.lastModified(), task.total(),
                task.state().name(), Instant.now());
        try {
            files.writeMeta(state);
        } catch (IOException ignored) {
            // A failed sidecar write must not kill the transfer.
        }
    }

    /** Rebuild the queue from the .meta files left by earlier runs. */
    private void restore() {
        int maxId = 0;
        for (String filename : files.metaFiles()) {
            FileStore.ResumeState saved = files.readMeta(filename).orElse(null);
            if (saved == null || Files.exists(files.target(filename))) {
                continue;
            }
            URI url;
            try {
                url = Util.url(saved.url());
            } catch (DownloadException e) {
                continue;
            }
            int id = saved.id() > 0 ? saved.id() : nextId.getAndIncrement();
            DownloadTask task = new DownloadTask(id, url, filename, files);
            task.validators(saved.etag(), saved.lastModified());
            task.total(saved.totalSize());
            long partSize = files.sizeOf(files.partial(filename));
            task.bytes(Math.min(saved.bytesWritten(), partSize));

            DownloadState state = parseState(saved.state());
            if (state == null || state.isActive() || state == DownloadState.RETRYING) {
                state = partSize > 0 ? DownloadState.PAUSED : DownloadState.QUEUED;
            }
            task.state(state);
            tasks.put(id, task);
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

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

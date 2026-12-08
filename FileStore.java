

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;

/** Owns .part files, sidecar metadata, atomic finalisation and disk checks. */
public final class FileStore {
    private static final int BUFFER = 64 * 1024;

    @FunctionalInterface
    public interface ProgressCallback {
        /** Called before and after every chunk. Throws to implement pause/cancel. */
        void onProgress(long chunkBytes, long totalWritten) throws IOException;
    }

    private final Path directory;

    public FileStore(Path directory) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
    }

    public Path directory() { return directory; }
    public Path partial(String filename) { return directory.resolve(filename + ".part"); }
    public Path meta(String filename) { return directory.resolve(filename + ".meta"); }
    public Path target(String filename) { return directory.resolve(filename); }

    public long sizeOf(Path path) {
        return Files.exists(path) ? safeSize(path) : 0;
    }

    private long safeSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0;
        }
    }

    /** Avoid colliding with final files, partial files and metadata files. */
    public String uniqueName(String desired) {
        if (!Files.exists(target(desired)) && !Files.exists(partial(desired)) && !Files.exists(meta(desired))) {
            return desired;
        }
        int dot = desired.lastIndexOf('.');
        String base = dot > 0 ? desired.substring(0, dot) : desired;
        String ext = dot > 0 ? desired.substring(dot) : "";
        for (int i = 1; i < 10_000; i++) {
            String candidate = base + "-" + i + ext;
            if (!Files.exists(target(candidate)) && !Files.exists(partial(candidate)) && !Files.exists(meta(candidate))) {
                return candidate;
            }
        }
        return base + "-" + System.nanoTime() + ext;
    }

    public Optional<ResumeState> readMeta(String filename) {
        Path path = meta(filename);
        if (!Files.exists(path)) return Optional.empty();
        try (InputStream in = Files.newInputStream(path)) {
            Properties props = new Properties();
            props.load(in);
            return ResumeState.fromProperties(props);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void writeMeta(ResumeState state) throws IOException {
        Path path = meta(filenameOf(state));
        Path tmp = Path.of(path + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            state.toProperties().store(out, "JDM resume metadata");
        }
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String filenameOf(ResumeState state) {
        String partial = state.partial();
        if (partial != null && partial.endsWith(".part")) {
            String name = Path.of(partial).getFileName().toString();
            return name.substring(0, name.length() - 5);
        }
        String target = state.target();
        return target == null ? "download" : Path.of(target).getFileName().toString();
    }

    public void deleteMeta(String filename) throws IOException {
        Files.deleteIfExists(meta(filename));
    }

    public void deletePartial(String filename) throws IOException {
        Files.deleteIfExists(partial(filename));
    }

    public void deletePartialQuietly(String filename) {
        try {
            deletePartial(filename);
        } catch (IOException ignored) {
            // Best effort: a later start will overwrite the stale partial.
        }
    }

    public void deleteAll(String filename) throws IOException {
        deletePartial(filename);
        deleteMeta(filename);
    }

    public long usableSpace() {
        try {
            return Files.getFileStore(directory).getUsableSpace();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    public void checkSpace(long neededBytes) throws InsufficientSpaceException {
        long free = usableSpace();
        if (neededBytes > 0 && free < neededBytes) {
            throw new InsufficientSpaceException(neededBytes, free, directory.toString());
        }
    }

    /**
     * Stream a response into the .part file, appending after {@code alreadyWritten}.
     * The callback is invoked even with zero bytes so flags are checked on slow streams.
     */
    public long transfer(InputStream in, Path partialPath, long expectedTotal,
                         ProgressCallback callback, RateLimiter limiter)
            throws IOException, InsufficientSpaceException {
        checkSpace(expectedTotal > 0 ? expectedTotal : 0);
        long written = 0;
        try (OutputStream out = new BufferedOutputStream(
                Files.newOutputStream(partialPath, StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE, StandardOpenOption.APPEND), BUFFER)) {
            byte[] buffer = new byte[BUFFER];
            callback.onProgress(0, 0);
            int read;
            while ((read = in.read(buffer)) != -1) {
                limiter.acquire(read);
                out.write(buffer, 0, read);
                written += read;
                callback.onProgress(read, written);
            }
            out.flush();
        }
        return written;
    }

    /** Verify, then atomically promote .part to its final name. */
    public Path finalize(String filename, long expectedTotal, Optional<String> checksum)
            throws IOException, ChecksumMismatchException {
        Path part = partial(filename);
        Path dest = target(filename);
        if (!Files.exists(part)) throw new IOException("Partial file missing: " + part);

        long size = Files.size(part);
        if (expectedTotal > 0 && size != expectedTotal) {
            throw new IOException("Size mismatch: expected " + expectedTotal + " bytes, got " + size);
        }
        if (checksum.isPresent()) {
            ChecksumVerifier.verifyOrThrow(part, checksum.get());
        }

        try {
            Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        deleteMeta(filename);
        return dest;
    }

    /** Base names (without .meta) of every resume sidecar in the download directory. */
    public java.util.List<String> metaFiles() {
        java.util.List<String> names = new java.util.ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> files =
                     Files.newDirectoryStream(directory, "*.meta")) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                names.add(name.substring(0, name.length() - 5));
            }
        } catch (IOException e) {
            // No directory or no permission: nothing to restore.
        }
        java.util.Collections.sort(names);
        return names;
    }

    public ResumeState newState(String url, String filename, String etag, String lastModified,
                                long totalSize, String checksum, long bytesWritten) {
        return newState(0, url, filename, etag, lastModified, totalSize, checksum, "QUEUED", bytesWritten);
    }

    public ResumeState newState(int id, String url, String filename, String etag, String lastModified,
                                long totalSize, String checksum, String state, long bytesWritten) {
        Instant now = Instant.now();
        return new ResumeState(id, url, target(filename).toString(), partial(filename).toString(),
                bytesWritten, etag, lastModified, totalSize, checksum, state, now, now);
    }
}

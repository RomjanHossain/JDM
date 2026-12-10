import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * Owns the three files of a download:
 *
 * <pre>
 *   name.part   bytes received so far
 *   name.meta   resume information (url, offset, validators, size, state)
 *   name        the finished file - it exists only after a complete transfer
 * </pre>
 */
public final class FileStore {

    /** The contents of one .meta sidecar. */
    public record ResumeState(int id, String url, String target, String partial,
            long bytesWritten, String etag, String lastModified, long totalSize,
            String state, Instant updated) {

        public Properties toProperties() {
            Properties props = new Properties();
            props.setProperty("id", Integer.toString(id));
            props.setProperty("url", url == null ? "" : url);
            props.setProperty("target", target == null ? "" : target);
            props.setProperty("partial", partial == null ? "" : partial);
            props.setProperty("bytesWritten", Long.toString(bytesWritten));
            props.setProperty("etag", etag == null ? "" : etag);
            props.setProperty("lastModified", lastModified == null ? "" : lastModified);
            props.setProperty("totalSize", Long.toString(totalSize));
            props.setProperty("state", state == null ? "QUEUED" : state);
            props.setProperty("updated", updated == null ? Instant.now().toString() : updated.toString());
            return props;
        }

        /** Empty when the sidecar is unreadable; a corrupt file must not crash the app. */
        public static Optional<ResumeState> fromProperties(Properties props) {
            try {
                String url = props.getProperty("url", "");
                if (url.isBlank()) {
                    return Optional.empty();
                }
                return Optional.of(new ResumeState(
                        Integer.parseInt(props.getProperty("id", "0")),
                        url,
                        props.getProperty("target", ""),
                        props.getProperty("partial", ""),
                        Long.parseLong(props.getProperty("bytesWritten", "0")),
                        blankToNull(props.getProperty("etag")),
                        blankToNull(props.getProperty("lastModified")),
                        Long.parseLong(props.getProperty("totalSize", "-1")),
                        props.getProperty("state", "QUEUED"),
                        parseInstant(props.getProperty("updated"))));
            } catch (RuntimeException e) {
                return Optional.empty();
            }
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value;
        }

        private static Instant parseInstant(String value) {
            try {
                return value == null || value.isBlank() ? Instant.now() : Instant.parse(value);
            } catch (RuntimeException e) {
                return Instant.now();
            }
        }
    }

    @FunctionalInterface
    public interface Progress {
        /** Called after every chunk. Throw an IOException to stop the transfer. */
        void onProgress(long chunk, long written) throws IOException;
    }

    private static final int BUFFER = 64 * 1024;

    private final Path directory;

    public FileStore(Path directory) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
    }

    public Path target(String filename) {
        return directory.resolve(filename);
    }

    public Path partial(String filename) {
        return directory.resolve(filename + ".part");
    }

    public Path meta(String filename) {
        return directory.resolve(filename + ".meta");
    }

    public long sizeOf(Path path) {
        try {
            return Files.exists(path) ? Files.size(path) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Pick a free name and reserve it by creating the .part file with
     * CREATE_NEW, which fails if anyone already owns that name.
     */
    public String reserveName(String desired) throws IOException {
        int dot = desired.lastIndexOf('.');
        String base = dot > 0 ? desired.substring(0, dot) : desired;
        String ext = dot > 0 ? desired.substring(dot) : "";
        for (int i = 0; i < 10_000; i++) {
            String candidate = i == 0 ? desired : base + "-" + i + ext;
            if (Files.exists(target(candidate)) || Files.exists(meta(candidate))) {
                continue;
            }
            try (SeekableByteChannel ignored = Files.newByteChannel(partial(candidate),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                return candidate;
            } catch (FileAlreadyExistsException e) {
                // Another download claimed it; try the next name.
            }
        }
        throw new IOException("No free filename for " + desired);
    }

    // ------------------------------------------------------------- sidecar I/O

    public Optional<ResumeState> readMeta(String filename) {
        Path path = meta(filename);
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(path)) {
            Properties props = new Properties();
            props.load(in);
            return ResumeState.fromProperties(props);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void writeMeta(ResumeState state) throws IOException {
        try (OutputStream out = Files.newOutputStream(meta(filenameOf(state)),
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            state.toProperties().store(out, "JDM resume metadata");
        }
    }

    private String filenameOf(ResumeState state) {
        String partial = state.partial();
        if (partial != null && partial.endsWith(".part")) {
            String name = Path.of(partial).getFileName().toString();
            return name.substring(0, name.length() - 5);
        }
        return Path.of(state.target()).getFileName().toString();
    }

    public void deleteAll(String filename) throws IOException {
        Files.deleteIfExists(partial(filename));
        Files.deleteIfExists(meta(filename));
    }

    /** Base names (without .meta) of every sidecar in the download folder. */
    public List<String> metaFiles() {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.meta")) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                names.add(name.substring(0, name.length() - 5));
            }
        } catch (IOException e) {
            // No folder or no permission: nothing to restore.
        }
        names.sort(String::compareTo);
        return names;
    }

    // -------------------------------------------------------------- the bytes

    /**
     * Stream {@code in} into the .part file starting at {@code startOffset}.
     * Stale bytes past that offset are discarded first, so a .part and its
     * sidecar that disagree can never leave a gap in the middle of the file.
     */
    public long transfer(InputStream in, Path partialPath, long startOffset,
            Progress progress) throws IOException {
        long written = 0;
        try (SeekableByteChannel out = Files.newByteChannel(partialPath,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            out.truncate(startOffset);
            out.position(startOffset);
            byte[] buffer = new byte[BUFFER];
            progress.onProgress(0, 0);
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(ByteBuffer.wrap(buffer, 0, read));
                written += read;
                progress.onProgress(read, written);
            }
        }
        return written;
    }

    /** Publish a finished .part under its real name, atomically when possible. */
    public Path finish(String filename, long expectedTotal) throws IOException {
        Path part = partial(filename);
        Path dest = target(filename);
        if (!Files.exists(part)) {
            throw new IOException("Partial file missing: " + part);
        }
        long size = Files.size(part);
        if (expectedTotal > 0 && size != expectedTotal) {
            throw new IOException("Size mismatch: expected " + expectedTotal + ", got " + size);
        }
        if (Files.exists(dest)) {
            throw new IOException("Target already exists: " + dest);
        }
        try {
            Files.move(part, dest, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.deleteIfExists(meta(filename));
        return dest;
    }
}

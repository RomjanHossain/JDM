

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AtomicMoveNotSupportedException;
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

/** Owns .part files, sidecar metadata, atomic finalisation and disk checks. */
public final class FileStore {
  private static final java.util.logging.Logger LOG =
      java.util.logging.Logger.getLogger(FileStore.class.getName());
  private static final int BUFFER = 64 * 1024;
  /** Re-check free space every 8 MiB when the server did not give a length. */
  private static final long SPACE_RECHECK = 8L * 1024 * 1024;
  private static final long SPACE_RESERVE = 1024 * 1024;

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

  /**
  * Pick a free name and reserve it atomically by creating its .part file
  * with CREATE_NEW. Two concurrent additions can never claim the same name.
  */
  public String reserveName(String desired) throws IOException {
    int dot = desired.lastIndexOf('.');
    String base = dot > 0 ? desired.substring(0, dot) : desired;
    String ext = dot > 0 ? desired.substring(dot) : "";
    List<String> candidates = new ArrayList<>();
    candidates.add(desired);
    for (int i = 1; i < 10_000; i++) {
      candidates.add(base + "-" + i + ext);
    }
    candidates.add(base + "-" + System.nanoTime() + ext);
    for (String candidate : candidates) {
      if (Files.exists(target(candidate)) || Files.exists(meta(candidate))) continue;
      try (SeekableByteChannel channel = Files.newByteChannel(
          partial(candidate), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        return candidate;
      } catch (FileAlreadyExistsException e) {
        // Another task owns this name; try the next candidate.
      }
    }
    throw new IOException("No free filename for " + desired);
  }

  public Optional<ResumeState> readMeta(String filename) {
    Path path = meta(filename);
    if (!Files.exists(path)) return Optional.empty();
    try (InputStream in = Files.newInputStream(path)) {
      Properties props = new Properties();
      props.load(in);
      Optional<ResumeState> state = ResumeState.fromProperties(props);
      if (state.isEmpty()) {
        LOG.warning("Ignoring unreadable resume metadata: " + path);
      }
      return state;
    } catch (IOException e) {
      LOG.warning("Cannot read resume metadata " + path + ": " + e.getMessage());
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

  /** Free bytes, or -1 when they cannot be determined. */
  public long usableSpace() {
    try {
      return Files.getFileStore(directory).getUsableSpace();
    } catch (IOException e) {
      return -1;
    }
  }

  public void checkSpace(long neededBytes) throws InsufficientSpaceException {
    if (neededBytes <= 0) return;
    long free = usableSpace();
    if (free < 0) {
      LOG.warning("Cannot determine free disk space in " + directory + ": skipping the check");
      return;
    }
    if (free < neededBytes) {
      throw new InsufficientSpaceException(neededBytes, free, directory.toString());
    }
  }

  /**
  * Stream a response into the .part file starting at {@code startOffset}.
  * Stale bytes beyond that offset are discarded first: when the .part and
  * its sidecar disagree about progress, writing at the saved offset can
  * never leave a gap in the resumed file.
  * The callback is invoked even with zero bytes so flags are checked on slow streams.
  */
  public long transfer(InputStream in, Path partialPath, long startOffset, long expectedTotal,
            ProgressCallback callback, RateLimiter limiter)
      throws IOException, InsufficientSpaceException {
    checkSpace(expectedTotal > 0 ? expectedTotal : 0);
    long written = 0;
    long lastSpaceCheck = 0;
    try (SeekableByteChannel out = Files.newByteChannel(partialPath,
        StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
      out.truncate(startOffset);
      out.position(startOffset);
      byte[] buffer = new byte[BUFFER];
      callback.onProgress(0, 0);
      int read;
      while ((read = in.read(buffer)) != -1) {
        limiter.acquire(read);
        out.write(ByteBuffer.wrap(buffer, 0, read));
        written += read;
        if (expectedTotal <= 0 && written - lastSpaceCheck >= SPACE_RECHECK) {
          // Unknown length: nothing can be checked up front, so keep a reserve.
          lastSpaceCheck = written;
          long free = usableSpace();
          if (free >= 0 && free < SPACE_RESERVE) {
            throw new InsufficientSpaceException(SPACE_RESERVE, free, directory.toString());
          }
        }
        callback.onProgress(read, written);
      }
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

    // Claim the final name atomically: CREATE_NEW fails if a user file is
    // there. ATOMIC_MOVE then replaces only our own empty placeholder.
    try (SeekableByteChannel placeholder = Files.newByteChannel(dest,
        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      // Reserved; the move below consumes it.
    }
    try {
      Files.move(part, dest, StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(part, dest, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      Files.deleteIfExists(dest);
      throw e;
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

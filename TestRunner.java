
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Dependency-free test runner: unit + HTTP integration + manager lifecycle. */
public final class TestRunner {
  private static int passed;
  private static int failed;

  @FunctionalInterface
  private interface Case {
    void run() throws Exception;
  }

  public static void main(String[] args) throws Exception {
    Path temp = Files.createTempDirectory("jdm-test");
    try {
      final Path dir = temp;
      run("ByteFormatter", () -> testBytes());
      run("FilenameSanitizer", () -> testSanitizer());
      run("UrlValidator", () -> testUrl());
      run("RangeSupport", () -> testRange());
      run("RetryPolicy", () -> testRetry());
      run("ChecksumVerifier", () -> testChecksum(dir));
      run("CommandParser", () -> testParser());
    run("Locale independence", () -> testLocale());
      run("Config persistence", () -> testConfig(dir));
      run("ResumeState round-trip", () -> testResumeState());

      int port = DemoServer.start(0);
      try {
        String base = "http://127.0.0.1:" + port;
        run("HTTP probe", () -> testProbe(base));
        run("HTTP full download", () -> testFullDownload(base));
        run("HTTP range download", () -> testRangeDownload(base));
        run("HTTP error classification", () -> testErrors(base));
        run("FileStore resume + checksum", () -> testResume(base, dir));
        run("Manager end-to-end", () -> testManager(base, dir));
        run("Restart persistence", () -> testRestart(base, dir));
        run("Resume offset mismatch", () -> testResumeGap(base, dir));
        run("Remove persists", () -> testRemovePersists(base, dir));
        run("Name reservation", () -> testNameReservation(base, dir));
        run("Finalize no overwrite", () -> testFinalizeNoOverwrite(dir));
        run("Concurrency limit", () -> testConcurrency(base, dir));
      } finally {
        DemoServer.stop();
      }
    } finally {
      try (Stream<Path> paths = Files.walk(temp)) {
        paths.sorted(Comparator.reverseOrder()).forEach(p -> {
          try {
            Files.deleteIfExists(p);
          } catch (Exception ignored) {
            // best effort cleanup
          }
        });
      }
    }

    System.out.println();
    System.out.println(passed + " passed, " + failed + " failed");
    if (failed > 0) System.exit(1);
  }

  private static void run(String name, Case test) {
    try {
      test.run();
      passed++;
      System.out.println("PASS  " + name);
    } catch (Throwable t) {
      failed++;
      System.out.println("FAIL  " + name + ": " + t);
      t.printStackTrace(System.out);
    }
  }

  private static void testBytes() {
    eq(ByteFormatter.bytes(0), "0 B");
    eq(ByteFormatter.bytes(1536), "1.5 KB");
    eq(ByteFormatter.bytes(-1), "--");
    eq(ByteFormatter.speed(1572864), "1.5 MB/s");
    eq(ByteFormatter.eta(100, 10), "00:00:10");
    eq(ByteFormatter.eta(100, 0), "--:--:--");
  }

  private static void testSanitizer() {
    eq(FilenameSanitizer.sanitize("../../etc/passwd"), "passwd");
    eq(FilenameSanitizer.sanitize("a<b>c:d"), "a_b_c_d");
    eq(FilenameSanitizer.sanitize("CON"), "_CON");
    eq(FilenameSanitizer.sanitize("nul.txt"), "_nul.txt");
    eq(FilenameSanitizer.sanitize("com1"), "_com1");
    eq(FilenameSanitizer.sanitize("console.txt"), "console.txt");
    eq(FilenameSanitizer.fromContentDisposition("attachment; filename=\"my file.zip\"").orElse(""),
        "my file.zip");
    eq(FilenameSanitizer.fromContentDisposition("attachment; filename*=UTF-8''caf%C3%A9.zip").orElse(""),
        "café.zip");
  }

  private static void testUrl() {
    check(UrlValidator.isValid("https://example.com/a?b=1"), "valid https URL rejected");
    check(!UrlValidator.isValid("ftp://example.com"), "ftp should be rejected");
    check(!UrlValidator.isValid("hello world"), "whitespace URL should be rejected");
  }

  private static void testRange() {
    eq(RangeSupport.startOf("bytes 100-199/200"), 100L);
    eq(RangeSupport.endOf("bytes 100-199/200"), 199L);
    eq(RangeSupport.totalOf("bytes 100-199/*"), -1L);
    // Hostile Content-Range values must not throw.
    eq(RangeSupport.startOf("bytes 99999999999999999999999-5/10"), -1L);
    eq(RangeSupport.endOf("bytes 0-99999999999999999999999/10"), -1L);
    eq(RangeSupport.startOf("garbage"), -1L);
    DownloadMetadata metadata = new DownloadMetadata("f", 10, "x", true, "\"v1\"", "date");
    check(RangeSupport.resumable(metadata), "ranges should be detected");
    check(RangeSupport.sameResource(metadata, "\"v1\"", null), "matching ETag should validate");
    check(!RangeSupport.sameResource(metadata, "\"v2\"", null), "changed ETag must invalidate resume");
    DownloadMetadata unvalidated = new DownloadMetadata("f", 10, "x", true, null, null);
    check(!RangeSupport.sameResource(unvalidated, null, null),
        "no validator on either side must restart, not merge");
    check(RangeSupport.strongEtag("W/\"weak\"") == null, "weak ETag is not a strong validator");
    check(!RangeSupport.sameResource(metadata, "W/\"v1\"", null), "weak ETag cannot validate a range");
  }

  private static void testRetry() {
    RetryPolicy policy = new RetryPolicy(3, 1000, 2.0, 30_000);
    long delay = policy.delayFor(1).orElseThrow();
    check(delay >= 800 && delay <= 1200, "jittered first delay: " + delay);
    check(policy.delayFor(4).isEmpty(), "attempt 4 must be refused");
  }

  private static void testChecksum(Path dir) throws Exception {
    Path file = dir.resolve("sum.bin");
    Files.write(file, new byte[]{1, 2, 3, 4});
    String sum = ChecksumVerifier.sha256(file);
    check(ChecksumVerifier.verify(file, sum).matches(), "matching checksum");
    check(!ChecksumVerifier.verify(file, "00".repeat(32)).matches(), "mismatching checksum");
  }

  private static void testParser() {
    CommandParser parser = new CommandParser();
    Command.Add add = (Command.Add) parser.parse("add https://example.com/x --checksum abc --name y");
    eq(add.checksum().orElse(""), "abc");
    eq(add.name().orElse(""), "y");
    Command.Pause pause = (Command.Pause) parser.parse("pause all");
    check(pause.target() instanceof Command.Target.All, "pause all target");
    Command.Cancel cancel = (Command.Cancel) parser.parse("cancel 2 --delete");
    eq(((Command.Target.One) cancel.target()).id(), 2);
    check(cancel.deletePartial(), "--delete flag");
    check(parser.parse("# a comment") == null, "comments ignored");
    check(parser.parse("bogus") instanceof Command.Unknown, "unknown command");
    eq(((Command.History) parser.parse("history --limit 5")).limit(), 5);
    eq(((Command.History) parser.parse("history --limit=7")).limit(), 7);
    eq(((Command.History) parser.parse("history")).limit(), 10);
    check(parser.parse("history --limit") instanceof Command.Unknown, "missing limit value");
  }

  /** Case folding must not depend on the default locale (Turkish 'ı'). */
  private static void testLocale() {
    Locale saved = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      CommandParser parser = new CommandParser();
      check(parser.parse("LIST") instanceof Command.ListDownloads, "LIST must parse under tr-TR");
      Config config = new Config();
      check(config.set("TIMEOUT-SECONDS", "5"), "config key must fold under tr-TR");
      eq(config.timeoutSeconds(), 5);
    } finally {
      Locale.setDefault(saved);
    }
  }

  private static void testConfig(Path dir) throws Exception {
    Config config = new Config();
    config.maxConcurrent(7);
    config.set("speed-limit-kbps", "500");
    eq(config.maxConcurrent(), 7);
    eq(config.speedLimitBytes(), 500L * 1024);

    Path file = dir.resolve("config.properties");
    ConfigRepository repository = new ConfigRepository(file);
    repository.config().maxConcurrent(4);
    repository.save();
    eq(new ConfigRepository(file).load().maxConcurrent(), 4);
  }

  private static void testResumeState() {
    ResumeState state = new ResumeState("http://x/f", "/t/f", "/t/f.part", 100,
        "etag", null, 500, "abc", Instant.now(), Instant.now());
    Optional<ResumeState> restored = ResumeState.fromProperties(state.toProperties());
    check(restored.isPresent(), "resume state round-trip");
    eq(restored.get().bytesWritten(), 100L);
    eq(restored.get().etag(), "etag");

    java.util.Properties future = state.toProperties();
    future.setProperty("version", "999");
    check(ResumeState.fromProperties(future).isEmpty(), "unknown sidecar version must be refused");
  }

  private static void testProbe(String base) throws Exception {
    try (JdkDownloadClient client = new JdkDownloadClient(Duration.ofSeconds(10))) {
      DownloadMetadata meta = client.probe(URI.create(base + "/file.bin"));
      eq(meta.filename(), "demo-package.bin");
      eq(meta.contentLength(), DemoServer.FULL_SIZE);
      check(meta.acceptRanges(), "Accept-Ranges not detected");
      eq(meta.etag(), DemoServer.ETAG);
    }
  }

  private static void testFullDownload(String base) throws Exception {
    try (JdkDownloadClient client = new JdkDownloadClient(Duration.ofSeconds(10));
      DownloadResponse response = client.open(new DownloadRequest(
          URI.create(base + "/file.bin"), -1, null, Duration.ofSeconds(20)))) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[8192];
      long total = 0;
      int read;
      while ((read = response.body().read(buffer)) != -1) {
        digest.update(buffer, 0, read);
        total += read;
      }
      eq(total, DemoServer.FULL_SIZE);
      eq(hex(digest.digest()), expected(DemoServer.FULL_SIZE));
    }
  }

  private static void testRangeDownload(String base) throws Exception {
    try (JdkDownloadClient client = new JdkDownloadClient(Duration.ofSeconds(10));
      DownloadResponse response = client.open(new DownloadRequest(
          URI.create(base + "/file.bin"), 1000, DemoServer.ETAG, Duration.ofSeconds(20)))) {
      check(response.partial(), "expected 206 Partial Content");
      eq(RangeSupport.startOf(response.contentRange()), 1000L);
      byte[] buffer = new byte[8192];
      long position = 1000;
      int read;
      while ((read = response.body().read(buffer)) != -1) {
        for (int i = 0; i < read; i++) {
          if (buffer[i] != DemoServer.byteAt(position + i)) {
            throw new AssertionError("byte mismatch at " + (position + i));
          }
        }
        position += read;
      }
      eq(position, DemoServer.FULL_SIZE);
    }
  }

  private static void testErrors(String base) throws Exception {
    try (JdkDownloadClient client = new JdkDownloadClient(Duration.ofSeconds(10))) {
      try {
        client.open(new DownloadRequest(URI.create(base + "/notfound"), -1, null, Duration.ofSeconds(10)));
        throw new AssertionError("404 expected");
      } catch (HttpStatusException e) {
        eq(e.status(), 404);
        check(!e.retryable(), "404 must not be retried");
      }
      try {
        client.open(new DownloadRequest(URI.create(base + "/error"), -1, null, Duration.ofSeconds(10)));
        throw new AssertionError("500 expected");
      } catch (HttpStatusException e) {
        eq(e.status(), 500);
        check(e.retryable(), "500 should be retried");
      }
    }
  }

  private static void testResume(String base, Path dir) throws Exception {
    String name = "resume.bin";
    FileStore store = new FileStore(dir.resolve("store"));
    byte[] head = new byte[1000];
    for (int i = 0; i < head.length; i++) head[i] = DemoServer.byteAt(i);
    store.transfer(new ByteArrayInputStream(head), store.partial(name), 0, -1,
        (chunk, written) -> {}, new RateLimiter(0));
    store.writeMeta(store.newState(base + "/file.bin", name, DemoServer.ETAG, null,
        DemoServer.FULL_SIZE, null, 1000));

    try (JdkDownloadClient client = new JdkDownloadClient(Duration.ofSeconds(10));
      DownloadResponse response = client.open(new DownloadRequest(
          URI.create(base + "/file.bin"), 1000, DemoServer.ETAG, Duration.ofSeconds(20)))) {
      check(response.partial(), "resume must return 206");
      store.transfer(response.body(), store.partial(name), 1000, DemoServer.FULL_SIZE - 1000,
          (chunk, written) -> {}, new RateLimiter(0));
    }
    Path finalFile = store.finalize(name, DemoServer.FULL_SIZE, Optional.of(expected(DemoServer.FULL_SIZE)));
    eq(ChecksumVerifier.sha256(finalFile), expected(DemoServer.FULL_SIZE));
  }

  private static void testManager(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("managed"));
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("manager-config.properties"));
    DownloadManager manager = new DownloadManager(config, repository, dir.resolve("manager-state"));
    try {
      String sum = expected(DemoServer.FULL_SIZE);
      DownloadTask task = manager.add(URI.create(base + "/file.bin"),
          Optional.of(sum), Optional.of("managed.bin"));
      eq(task.filename(), "managed.bin");
      manager.start(task.id());
      waitUntil(() -> manager.status(task.id()).orElseThrow().state() == DownloadState.COMPLETED,
          30_000, "download did not complete");
      Path file = config.downloadDir().resolve("managed.bin");
      check(Files.exists(file), "final file missing");
      eq(ChecksumVerifier.sha256(file), sum);
    } finally {
      manager.shutdown();
    }
  }

  private static void testRestart(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("restart"));
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("restart-config.properties"));
    Path state = dir.resolve("restart-state");

    DownloadTask first;
    DownloadManager before = new DownloadManager(config, repository, state);
    try {
      first = before.add(URI.create(base + "/file.bin"), Optional.empty(), Optional.of("persist.bin"));
      check(Files.exists(config.downloadDir().resolve("persist.bin.meta")),
          "meta sidecar written on add");
    } finally {
      before.shutdown();
    }

    DownloadManager after = new DownloadManager(config, repository, state);
    try {
      check(after.size() == 1, "unfinished download should be restored, got " + after.size());
      TaskView restored = after.list().get(0);
      eq(restored.id(), first.id());
      eq(restored.filename(), "persist.bin");
      eq(restored.state(), DownloadState.QUEUED);
    } finally {
      after.shutdown();
    }

    // A partial file with saved progress must come back as PAUSED at that offset.
    FileStore store = new FileStore(config.downloadDir());
    String name = "paused.bin";
    byte[] head = new byte[2048];
    for (int i = 0; i < head.length; i++) head[i] = DemoServer.byteAt(i);
    store.transfer(new ByteArrayInputStream(head), store.partial(name), 0, -1,
        (chunk, written) -> {}, new RateLimiter(0));
    store.writeMeta(store.newState(9, base + "/file.bin", name, DemoServer.ETAG, null,
        DemoServer.FULL_SIZE, null, "PAUSED", 2048));

    DownloadManager resumed = new DownloadManager(config, repository, state);
    try {
      TaskView task = resumed.status(9).orElseThrow();
      eq(task.state(), DownloadState.PAUSED);
      eq(task.bytes(), 2048L);
      eq(resumed.size(), 2);
    } finally {
      resumed.shutdown();
    }
  }

  /** A .part larger than the saved offset must be truncated, not appended after. */
  private static void testResumeGap(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("gap"));
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("gap-config.properties"));
    String sum = expected(DemoServer.FULL_SIZE);
    String name = "gap.bin";

    FileStore store = new FileStore(config.downloadDir());
    byte[] head = new byte[1000];
    for (int i = 0; i < head.length; i++) head[i] = DemoServer.byteAt(i);
    store.transfer(new ByteArrayInputStream(head), store.partial(name), 0, -1,
        (chunk, written) -> {}, new RateLimiter(0));
    // The sidecar claims 500 bytes even though the .part holds 1000.
    store.writeMeta(store.newState(7, base + "/file.bin", name, DemoServer.ETAG, null,
        DemoServer.FULL_SIZE, sum, "PAUSED", 500));

    DownloadManager manager = new DownloadManager(config, repository, dir.resolve("gap-state"));
    try {
      manager.start(7);
      waitUntil(() -> manager.status(7).orElseThrow().state() == DownloadState.COMPLETED,
          30_000, "resume after offset mismatch did not complete");
      Path file = config.downloadDir().resolve(name);
      eq(ChecksumVerifier.sha256(file), sum);
    } finally {
      manager.shutdown();
    }
  }

  /** Removing a download must also remove its sidecar so it does not come back. */
  private static void testRemovePersists(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("removed"));
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("removed-config.properties"));
    Path state = dir.resolve("removed-state");

    DownloadManager before = new DownloadManager(config, repository, state);
    int id;
    try {
      id = before.add(URI.create(base + "/file.bin"), Optional.empty(),
          Optional.of("removed.bin")).id();
      check(before.remove(id), "remove should succeed");
      eq(before.size(), 0);
    } finally {
      before.shutdown();
    }

    DownloadManager after = new DownloadManager(config, repository, state);
    try {
      eq(after.size(), 0);
      check(after.status(id).isEmpty(), "removed download was restored after restart");
    } finally {
      after.shutdown();
    }
  }

  /** Two adds with the same desired name must not share a file. */
  private static void testNameReservation(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("names"));
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("names-config.properties"));
    DownloadManager manager = new DownloadManager(config, repository, dir.resolve("names-state"));
    try {
      DownloadTask first = manager.add(URI.create(base + "/file.bin"), Optional.empty(),
          Optional.of("dup.bin"));
      DownloadTask second = manager.add(URI.create(base + "/file.bin"), Optional.empty(),
          Optional.of("dup.bin"));
      eq(first.filename(), "dup.bin");
      eq(second.filename(), "dup-1.bin");
    } finally {
      manager.shutdown();
    }
  }

  /** finalize must never clobber an existing user file. */
  private static void testFinalizeNoOverwrite(Path dir) throws Exception {
    FileStore store = new FileStore(dir.resolve("no-overwrite"));
    String name = "keep.bin";
    byte[] userData = "user data".getBytes(StandardCharsets.UTF_8);
    Files.write(store.target(name), userData);
    byte[] part = new byte[4];
    store.transfer(new ByteArrayInputStream(part), store.partial(name), 0, -1,
        (chunk, written) -> {}, new RateLimiter(0));
    boolean refused = false;
    try {
      store.finalize(name, -1, Optional.empty());
    } catch (java.io.IOException e) {
      refused = true;
    }
    check(refused, "finalize overwrote an existing file");
    eq(Files.readString(store.target(name)), "user data");
  }

  private static void testConcurrency(String base, Path dir) throws Exception {
    Config config = new Config();
    config.downloadDir(dir.resolve("concurrent"));
    config.maxConcurrent(2);
    config.maxRetries(0);
    ConfigRepository repository = new ConfigRepository(dir.resolve("concurrent-config.properties"));
    DownloadManager manager = new DownloadManager(config, repository, dir.resolve("concurrent-state"));
    try {
      for (int i = 0; i < 5; i++) {
        DownloadTask task = manager.add(URI.create(base + "/file.bin"),
            Optional.empty(), Optional.of("parallel-" + i + ".bin"));
        manager.start(task.id());
      }
      long deadline = System.currentTimeMillis() + 5_000;
      while (System.currentTimeMillis() < deadline) {
        check(manager.activeCount() <= 2, "concurrency limit exceeded: " + manager.activeCount());
        if (manager.list().stream().allMatch(t -> t.state() == DownloadState.COMPLETED)) break;
        Thread.sleep(25);
      }
      waitUntil(() -> manager.list().stream().allMatch(t -> t.state() == DownloadState.COMPLETED),
          60_000, "parallel downloads did not finish");
    } finally {
      manager.shutdown();
    }
  }

  private static void waitUntil(BooleanSupplier condition, long timeoutMillis, String message)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMillis;
    while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
    }
    check(condition.getAsBoolean(), message);
  }

  private static String expected(long size) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    for (long i = 0; i < size; i++) digest.update(DemoServer.byteAt(i));
    return hex(digest.digest());
  }

  private static String hex(byte[] bytes) {
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
    return sb.toString();
  }

  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private static void eq(Object actual, Object expected) {
    if (!Objects.equals(actual, expected)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}

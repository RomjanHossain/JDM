import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Dependency-free checks: units, HTTP, the file store and the manager lifecycle. */
public final class TestRunner {
    private static int passed;
    private static int failed;

    @FunctionalInterface
    interface Case {
        void run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("jdm-test");
        try {
            run("Byte formatting", TestRunner::testBytes);
            run("URL validation", TestRunner::testUrl);
            run("Safe filenames", TestRunner::testNames);
            run("Command parsing", TestRunner::testParser);
            run("File store round trip", () -> testStore(temp));

            int port = DemoServer.start(0);
            try {
                String base = "http://127.0.0.1:" + port;
                run("HTTP probe", () -> testProbe(base));
                run("HTTP download", () -> testDownload(base, temp));
                run("Range download", () -> testRange(base, temp));
                run("Manager end to end", () -> testManager(base, temp));
                run("Queue survives restart", () -> testRestart(base, temp));
            } finally {
                DemoServer.stop();
            }
        } finally {
            cleanup(temp);
        }

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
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

    // ------------------------------------------------------------------ units

    private static void testBytes() {
        eq(Util.bytes(0), "0 B");
        eq(Util.bytes(1536), "1.5 KB");
        eq(Util.bytes(-1), "--");
        eq(Util.percent(50, 100), " 50%");
        eq(Util.percent(5, -1), "  --");
    }

    private static void testUrl() {
        check(Util.validUrl("https://example.com/a?b=1"), "https URL rejected");
        check(!Util.validUrl("ftp://example.com"), "ftp should be rejected");
        check(!Util.validUrl("hello world"), "whitespace should be rejected");
        check(!Util.validUrl("https://"), "empty host should be rejected");
    }

    private static void testNames() {
        eq(Util.safeName("../../etc/passwd"), "passwd");
        eq(Util.safeName("a<b>c:d"), "a_b_c_d");
        eq(Util.safeName("CON"), "_CON");
        eq(Util.safeName("console.txt"), "console.txt");
        eq(Util.nameFromDisposition("attachment; filename=\"my file.zip\"").orElse(""),
                "my file.zip");
        eq(Util.nameFromDisposition("attachment; filename*=UTF-8''caf%C3%A9.zip").orElse(""),
                "café.zip");
    }

    private static void testParser() {
        CommandParser parser = new CommandParser();
        Command add = parser.parse("add http://example.com/x --name y");
        eq(add.verb(), Command.Verb.ADD);
        eq(add.args().get(1), "y");
        eq(parser.parse("pause all").first(), "all");
        check(parser.parse("cancel 2 --delete").deletePartial(), "--delete flag");
        check(parser.parse("bogus").verb() == Command.Verb.UNKNOWN, "unknown command");
        check(parser.parse("# a comment") == null, "comment should be ignored");
        check(parser.parse("start notanumber").verb() == Command.Verb.UNKNOWN,
                "bad id should be rejected");
    }

    // -------------------------------------------------------------- file store

    private static void testStore(Path temp) throws Exception {
        FileStore store = new FileStore(temp.resolve("store"));
        byte[] data = new byte[4096];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        long written = store.transfer(new ByteArrayInputStream(data),
                store.partial("round.bin"), 0, (chunk, total) -> {
                });
        eq(written, (long) data.length);

        store.writeMeta(new FileStore.ResumeState(3, "http://x/f",
                store.target("round.bin").toString(), store.partial("round.bin").toString(),
                written, "etag", null, data.length, "PAUSED", java.time.Instant.now()));
        FileStore.ResumeState meta = store.readMeta("round.bin").orElseThrow();
        eq(meta.bytesWritten(), (long) data.length);
        eq(meta.etag(), "etag");

        Path done = store.finish("round.bin", data.length);
        eq(Files.size(done), (long) data.length);
        check(store.readMeta("round.bin").isEmpty(), "meta should be deleted after finish");
    }

    // ------------------------------------------------------------------- HTTP

    private static void testProbe(String base) throws Exception {
        try (HttpDownloadClient http = new HttpDownloadClient(Duration.ofSeconds(10))) {
            HttpDownloadClient.Metadata meta = http.probe(URI.create(base + "/file.bin"));
            eq(meta.length(), DemoServer.FULL_SIZE);
            check(meta.ranges(), "Accept-Ranges not detected");
            eq(meta.filename(), "demo-package.bin");
            eq(meta.etag(), DemoServer.ETAG);
        }
    }

    private static void testDownload(String base, Path temp) throws Exception {
        FileStore store = new FileStore(temp.resolve("download"));
        try (HttpDownloadClient http = new HttpDownloadClient(Duration.ofSeconds(10));
                HttpDownloadClient.Response response = http.open(HttpDownloadClient.Request
                        .plain(URI.create(base + "/file.bin"), Duration.ofSeconds(20)))) {
            long written = store.transfer(response.body(), store.partial("full.bin"), 0,
                    (chunk, total) -> {
                    });
            eq(written, DemoServer.FULL_SIZE);
        }
        Path done = store.finish("full.bin", DemoServer.FULL_SIZE);
        eq(Files.size(done), DemoServer.FULL_SIZE);
    }

    private static void testRange(String base, Path temp) throws Exception {
        FileStore store = new FileStore(temp.resolve("range"));
        String name = "resume.bin";
        byte[] head = new byte[1000];
        for (int i = 0; i < head.length; i++) {
            head[i] = DemoServer.byteAt(i);
        }
        store.transfer(new ByteArrayInputStream(head), store.partial(name), 0, (chunk, total) -> {
        });

        try (HttpDownloadClient http = new HttpDownloadClient(Duration.ofSeconds(10));
                HttpDownloadClient.Response response = http.open(new HttpDownloadClient.Request(
                        URI.create(base + "/file.bin"), 1000, DemoServer.ETAG,
                        Duration.ofSeconds(20)))) {
            check(response.partial(), "expected 206 Partial Content");
            eq(HttpDownloadClient.startOf(response.contentRange()), 1000L);
            eq(HttpDownloadClient.totalOf(response.contentRange()), DemoServer.FULL_SIZE);
            store.transfer(response.body(), store.partial(name), 1000, (chunk, total) -> {
            });
        }

        Path done = store.finish(name, DemoServer.FULL_SIZE);
        byte[] all = Files.readAllBytes(done);
        for (int i = 0; i < all.length; i++) {
            if (all[i] != DemoServer.byteAt(i)) {
                throw new AssertionError("byte mismatch at " + i);
            }
        }
    }

    // ---------------------------------------------------------------- manager

    private static void testManager(String base, Path temp) throws Exception {
        Config config = new Config();
        config.downloadDir(temp.resolve("managed"));
        config.maxConcurrent(2);
        config.maxRetries(0);
        DownloadManager manager = new DownloadManager(config);
        try {
            DownloadTask task = manager.add(URI.create(base + "/file.bin"),
                    Optional.of("managed.bin"));
            eq(task.filename(), "managed.bin");
            manager.start(task.id());
            waitUntil(() -> manager.status(task.id()).orElseThrow().state()
                    == DownloadState.COMPLETED, 30_000, "download did not complete");
            check(Files.exists(config.downloadDir().resolve("managed.bin")), "final file missing");
        } finally {
            manager.shutdown();
        }
    }

    private static void testRestart(String base, Path temp) throws Exception {
        Config config = new Config();
        config.downloadDir(temp.resolve("restart"));
        config.maxRetries(0);

        int id;
        DownloadManager first = new DownloadManager(config);
        try {
            DownloadTask task = first.add(URI.create(base + "/file.bin"),
                    Optional.of("persist.bin"));
            id = task.id();
            check(Files.exists(config.downloadDir().resolve("persist.bin.meta")),
                    "meta sidecar should be written on add");
        } finally {
            first.shutdown();
        }

        DownloadManager second = new DownloadManager(config);
        try {
            eq((long) second.list().size(), 1L);
            DownloadTask.View view = second.list().get(0);
            eq(view.id(), id);
            eq(view.filename(), "persist.bin");
            eq(view.state(), DownloadState.QUEUED);
        } finally {
            second.shutdown();
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void waitUntil(BooleanSupplier condition, long timeoutMillis, String message)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        check(condition.getAsBoolean(), message);
    }

    private static void cleanup(Path folder) {
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // best effort
                }
            });
        } catch (Exception ignored) {
            // best effort
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void eq(Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}

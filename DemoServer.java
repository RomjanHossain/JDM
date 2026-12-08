import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/**
 * Tiny local HTTP server for the demo and the integration tests.
 * It supports HEAD, Range requests, redirect, slow responses and error codes.
 */
public final class DemoServer {
    public static final long FULL_SIZE = 3L * 1024 * 1024;
    public static final long SLOW_SIZE = 512L * 1024;
    public static final long NO_RANGE_SIZE = 256L * 1024;
    public static final String ETAG = "\"jdm-demo-v1\"";

    private static HttpServer server;

    private DemoServer() {}

    public static int start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/file.bin", exchange -> serve(exchange, FULL_SIZE, false, true));
        server.createContext("/slow.bin", exchange -> serve(exchange, SLOW_SIZE, true, true));
        server.createContext("/no-range.bin", exchange -> serve(exchange, NO_RANGE_SIZE, false, false));
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/file.bin");
            respond(exchange, 302, -1);
        });
        server.createContext("/notfound", exchange -> respond(exchange, 404, -1));
        server.createContext("/error", exchange -> respond(exchange, 500, -1));
        server.createContext("/health", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            respond(exchange, 200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server.getAddress().getPort();
    }

    public static void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public static byte byteAt(long index) {
        return (byte) ((index * 31 + 7) & 0xff);
    }

    private static void respond(HttpExchange exchange, int status, long length) throws IOException {
        if (length >= 0) exchange.getResponseHeaders().set("Content-Length", Long.toString(length));
        exchange.sendResponseHeaders(status, length);
    }

    private static void serve(HttpExchange exchange, long size, boolean slow, boolean range) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod()) && !"HEAD".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, -1);
            exchange.close();
            return;
        }

        long start = 0;
        long length = size;
        int status = 200;
        String requested = exchange.getRequestHeaders().getFirst("Range");
        if (range && requested != null && requested.startsWith("bytes=")) {
            String spec = requested.substring(6);
            int dash = spec.indexOf('-');
            if (dash > 0) {
                try {
                    start = Long.parseLong(spec.substring(0, dash));
                    if (start < size) {
                        length = size - start;
                        status = 206;
                        exchange.getResponseHeaders().set("Content-Range",
                                "bytes " + start + "-" + (size - 1) + "/" + size);
                    } else {
                        status = 416;
                        length = -1;
                    }
                } catch (NumberFormatException e) {
                    status = 400;
                    length = -1;
                }
            }
        }

        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"demo-package.bin\"");
        exchange.getResponseHeaders().set("ETag", ETAG);
        exchange.getResponseHeaders().set("Last-Modified", "Tue, 15 Nov 2022 12:00:00 GMT");
        exchange.getResponseHeaders().set("Accept-Ranges", range ? "bytes" : "none");
        boolean head = "HEAD".equals(exchange.getRequestMethod());
        if (head && status < 400) {
            // Manual header avoids HttpServer's "content length for HEAD" warning.
            exchange.getResponseHeaders().set("Content-Length", Long.toString(length));
        }
        respond(exchange, status, status >= 400 || head ? -1 : length);

        if (status >= 400 || head) {
            exchange.close();
            return;
        }

        byte[] buffer = new byte[4096];
        try (OutputStream out = exchange.getResponseBody()) {
            for (long position = start; position < size; ) {
                int count = 0;
                while (count < buffer.length && position + count < size) {
                    buffer[count] = byteAt(position + count);
                    count++;
                }
                out.write(buffer, 0, count);
                out.flush();
                position += count;
                if (slow) {
                    try {
                        Thread.sleep(40);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int requested = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        int port = start(requested);
        System.out.println("PORT=" + port);
        System.out.flush();
        Runtime.getRuntime().addShutdownHook(new Thread(DemoServer::stop, "demo-stop"));
        new CountDownLatch(1).await();
    }
}

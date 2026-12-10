import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The only class that speaks HTTP: probing metadata and streaming GETs,
 * including Range requests for resuming.
 */
public final class HttpDownloadClient implements AutoCloseable {

    /** The headers the rest of the program cares about. */
    public record Metadata(String filename, long length, String contentType,
            boolean ranges, String etag, String lastModified) {
    }

    /** rangeStart -1 means "no Range header". */
    public record Request(URI uri, long rangeStart, String ifRange, Duration timeout) {
        public static Request plain(URI uri, Duration timeout) {
            return new Request(uri, -1, null, timeout);
        }
    }

    public record Response(Metadata metadata, InputStream body, boolean partial,
            String contentRange) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            body.close();
        }
    }

    private static final Pattern CONTENT_RANGE =
            Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", Pattern.CASE_INSENSITIVE);

    private final HttpClient client;

    public HttpDownloadClient(Duration connectTimeout) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    // ---------------------------------------------------------------- probing

    public Metadata probe(URI uri) throws DownloadException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .HEAD()
                .build();
        try {
            HttpResponse<InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                int status = response.statusCode();
                if (status == 405 || status == 501) {
                    return probeWithGet(uri); // some servers do not implement HEAD
                }
                if (status < 200 || status >= 400) {
                    throw classify(status, uri);
                }
                return metadata(response, uri);
            }
        } catch (IOException e) {
            throw new DownloadException("Cannot reach " + uri + ": " + e.getMessage(),
                    uri.toString(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DownloadException("Probe interrupted", uri.toString(), false, e);
        }
    }

    private Metadata probeWithGet(URI uri) throws DownloadException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .GET()
                .header("Accept-Encoding", "identity")
                .build();
        try {
            HttpResponse<InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() >= 400) {
                    throw classify(response.statusCode(), uri);
                }
                return metadata(response, uri);
            }
        } catch (IOException e) {
            throw new DownloadException("Cannot reach " + uri + ": " + e.getMessage(),
                    uri.toString(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DownloadException("Probe interrupted", uri.toString(), false, e);
        }
    }

    // ------------------------------------------------------------- downloading

    public Response open(Request request) throws DownloadException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
                .GET()
                // Keep byte offsets honest: no transparent gzip decoding.
                .header("Accept-Encoding", "identity")
                .timeout(request.timeout());
        if (request.rangeStart() > 0) {
            builder.header("Range", "bytes=" + request.rangeStart() + "-");
            if (strong(request.ifRange()) != null || httpDate(request.ifRange())) {
                builder.header("If-Range", request.ifRange());
            }
        }

        try {
            HttpResponse<InputStream> response =
                    client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status < 200 || (status >= 300 && status != 206)) {
                response.body().close();
                throw classify(status, request.uri());
            }

            String contentRange = response.headers().firstValue("content-range").orElse(null);
            boolean partial = status == 206;
            if (partial) {
                long start = startOf(contentRange);
                long end = endOf(contentRange);
                long total = totalOf(contentRange);
                if (start < 0 || end < start || (total >= 0 && end >= total)) {
                    response.body().close();
                    throw new DownloadException("Invalid Content-Range: " + contentRange,
                            request.uri().toString(), false, null);
                }
                if (request.rangeStart() > 0 && start != request.rangeStart()) {
                    response.body().close();
                    throw new DownloadException("Server started at " + start + " but "
                            + request.rangeStart() + " was requested",
                            request.uri().toString(), false, null);
                }
            }
            return new Response(metadata(response, request.uri()), response.body(),
                    partial, contentRange);
        } catch (IOException e) {
            throw new DownloadException("Download failed: " + e.getMessage(),
                    request.uri().toString(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DownloadException("Download interrupted",
                    request.uri().toString(), false, e);
        }
    }

    // ----------------------------------------------------------------- helpers

    private Metadata metadata(HttpResponse<?> response, URI fallback) {
        var headers = response.headers();
        long length = -1;
        String rawLength = headers.firstValue("content-length").orElse(null);
        if (rawLength != null) {
            try {
                length = Long.parseLong(rawLength.trim());
            } catch (NumberFormatException ignored) {
                length = -1;
            }
        }
        String disposition = headers.firstValue("content-disposition").orElse(null);
        String filename = Util.nameFromDisposition(disposition)
                .orElseGet(() -> Util.nameFromUri(
                        response.uri() != null ? response.uri() : fallback));
        boolean ranges = headers.firstValue("accept-ranges")
                .map(value -> value.equalsIgnoreCase("bytes"))
                .orElse(false);
        return new Metadata(filename, length,
                headers.firstValue("content-type").orElse(null),
                ranges,
                headers.firstValue("etag").orElse(null),
                headers.firstValue("last-modified").orElse(null));
    }

    private static DownloadException classify(int status, URI uri) {
        boolean retryable = switch (status) {
            case 408, 425, 429, 500, 502, 503, 504 -> true;
            default -> false;
        };
        return new DownloadException("HTTP " + status, uri.toString(), retryable, null);
    }

    /** First byte of a Content-Range header, or -1. */
    public static long startOf(String contentRange) {
        return group(contentRange, 1);
    }

    /** Last byte of a Content-Range header, or -1. */
    public static long endOf(String contentRange) {
        return group(contentRange, 2);
    }

    /** Total size of a Content-Range header, or -1 when the server used *. */
    public static long totalOf(String contentRange) {
        return group(contentRange, 3);
    }

    private static long group(String contentRange, int index) {
        if (contentRange == null) {
            return -1;
        }
        Matcher matcher = CONTENT_RANGE.matcher(contentRange.trim());
        if (!matcher.find()) {
            return -1;
        }
        try {
            return Long.parseLong(matcher.group(index));
        } catch (NumberFormatException e) {
            return -1; // a hostile header must never crash a download
        }
    }

    /** A strong ETag, or null. Weak ETags (W/"...") cannot validate a range. */
    public static String strong(String etag) {
        if (etag == null || etag.isBlank()) {
            return null;
        }
        String value = etag.trim();
        return value.regionMatches(true, 0, "W/", 0, 2) ? null : value;
    }

    /**
     * Is the remote resource still the one saved beside the .part file?
     * If it cannot be proven, the answer is false and the download restarts.
     */
    public static boolean sameResource(Metadata current, String savedEtag,
            String savedLastModified) {
        if (current == null) {
            return false;
        }
        String now = strong(current.etag());
        String old = strong(savedEtag);
        if (old != null && now != null) {
            return old.equals(now);
        }
        if (old != null || now != null) {
            return false;
        }
        if (savedLastModified != null && current.lastModified() != null) {
            return savedLastModified.equalsIgnoreCase(current.lastModified());
        }
        return false;
    }

    private static boolean httpDate(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public void close() {
        client.close();
    }
}



import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Standard-library HTTP implementation: no wget, no curl, no external library. */
public final class JdkDownloadClient implements DownloadClient {
  private final HttpClient client;

  public JdkDownloadClient(Duration connectTimeout) {
    this.client = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
  }

  @Override
  public DownloadMetadata probe(URI uri) throws DownloadException {
    HttpRequest request = HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(20))
        .HEAD()
        .build();
    try {
      HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      int status = response.statusCode();
      if (status == 405 || status == 501) {
        response.body().close();
        return probeWithGet(uri);
      }
      try (InputStream ignored = response.body()) {
        if (status < 200 || status >= 400) throw classify(status, response, uri);
        return metadata(response, uri);
      }
    } catch (IOException e) {
      throw new NetworkException("Cannot probe " + uri + ": " + e.getMessage(), uri.toString(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NetworkException("Probe interrupted: " + uri, uri.toString(), e);
    }
  }

  private DownloadMetadata probeWithGet(URI uri) throws DownloadException {
    HttpRequest request = HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(20))
        .GET()
        .header("Accept-Encoding", "identity")
        .build();
    try {
      HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream ignored = response.body()) {
        if (response.statusCode() >= 400) throw classify(response.statusCode(), response, uri);
        return metadata(response, uri);
      }
    } catch (IOException e) {
      throw new NetworkException("Cannot probe " + uri + ": " + e.getMessage(), uri.toString(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NetworkException("Probe interrupted: " + uri, uri.toString(), e);
    }
  }

  @Override
  public DownloadResponse open(DownloadRequest request) throws DownloadException {
    HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
        .GET()
        // Keep byte offsets honest: no transparent gzip decoding.
        .header("Accept-Encoding", "identity");
    if (request.timeout() != null) builder.timeout(request.timeout());
    if (request.rangeStart() > 0) {
      builder.header("Range", RangeSupport.header(request.rangeStart()));
      // A weak validator must not be sent: the server would ignore If-Range
      // or, worse, a cache could serve a mix of two versions.
      if (RangeSupport.strongEtag(request.ifRange()) != null
          || isHttpDate(request.ifRange())) {
        builder.header("If-Range", request.ifRange());
      }
    }

    try {
      HttpResponse<InputStream> response = client.send(builder.build(),
          HttpResponse.BodyHandlers.ofInputStream());
      int status = response.statusCode();
      if (status < 200 || (status >= 300 && status != 206)) {
        DownloadException error = classify(status, response, request.uri());
        response.body().close();
        throw error;
      }

      DownloadMetadata metadata = metadata(response, request.uri());
      boolean partial = status == 206;
      String contentRange = response.headers().firstValue("content-range").orElse(null);
      if (partial) {
        long actualStart = RangeSupport.startOf(contentRange);
        long actualEnd = RangeSupport.endOf(contentRange);
        long serverTotal = RangeSupport.totalOf(contentRange);
        if (actualStart < 0 || actualEnd < actualStart || (serverTotal >= 0 && actualEnd >= serverTotal)) {
          response.body().close();
          throw new ResumeNotSupportedException(
              "Server sent an invalid Content-Range: " + contentRange);
        }
        if (request.rangeStart() > 0 && actualStart != request.rangeStart()) {
          response.body().close();
          throw new ResumeNotSupportedException(
              "Server returned Content-Range starting at " + actualStart
                  + " but " + request.rangeStart() + " was requested");
        }
      }
      return new DownloadResponse(metadata, response.body(), partial, request.rangeStart(), contentRange);
    } catch (IOException e) {
      throw new NetworkException("Download failed for " + request.uri() + ": " + e.getMessage(),
          request.uri().toString(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NetworkException("Download interrupted: " + request.uri(),
          request.uri().toString(), e);
    }
  }

  private DownloadMetadata metadata(HttpResponse<?> response, URI fallbackUri) {
    HttpHeaders headers = response.headers();
    long length = headers.firstValue("content-length")
        .map(JdkDownloadClient::parseLength).orElse(-1L);
    String contentType = headers.firstValue("content-type").orElse(null);
    String disposition = headers.firstValue("content-disposition").orElse(null);
    String filename = FilenameSanitizer.fromContentDisposition(disposition)
        .orElseGet(() -> FilenameSanitizer.fromUri(
            response.uri() != null ? response.uri() : fallbackUri));
    boolean ranges = headers.firstValue("accept-ranges")
        .map(v -> v.equalsIgnoreCase("bytes")).orElse(false);
    String etag = headers.firstValue("etag").orElse(null);
    String lastModified = headers.firstValue("last-modified").orElse(null);
    return new DownloadMetadata(filename, length, contentType, ranges, etag, lastModified);
  }

  private static boolean isHttpDate(String value) {
    if (value == null || value.isBlank()) return false;
    try {
      java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
      return true;
    } catch (java.time.format.DateTimeParseException e) {
      return false;
    }
  }

  private static long parseLength(String value) {
    try {
      long n = Long.parseLong(value.trim());
      return n >= 0 ? n : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private DownloadException classify(int status, HttpResponse<?> response, URI uri) {
    String reason = response.headers().firstValue("reason").orElse(null);
    boolean retryable = switch (status) {
      case 408, 425, 429, 500, 502, 503, 504 -> true;
      default -> false;
    };
    return new HttpStatusException(status, reason, uri.toString(), retryable);
  }

  @Override
  public void close() {
    client.close();
  }
}

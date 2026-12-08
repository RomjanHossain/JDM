
/** Non-2xx HTTP response. Replayability is decided from the status class. */
public class HttpStatusException extends DownloadException {
    private final int status;
    private final boolean retryable;

    public HttpStatusException(int status, String reason, String url, boolean retryable) {
        super("HTTP " + status + (reason == null || reason.isBlank() ? "" : " " + reason),
                url, "status=" + status, null);
        this.status = status;
        this.retryable = retryable;
    }

    public int status() { return status; }
    public boolean retryable() { return retryable; }
}

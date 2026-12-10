/**
 * One exception type for every download problem: bad URL, network error,
 * HTTP error, disk error. {@code retryable} tells the manager what to do next.
 */
public class DownloadException extends Exception {
    private static final long serialVersionUID = 1L;

    private final String url;
    private final boolean retryable;

    public DownloadException(String message) {
        this(message, null, false, null);
    }

    public DownloadException(String message, String url, boolean retryable, Throwable cause) {
        super(message, cause);
        this.url = url;
        this.retryable = retryable;
    }

    public String url() {
        return url;
    }

    public boolean retryable() {
        return retryable;
    }

    /** The message plus the URL, ready to show in the UI. */
    public String context() {
        return url == null ? getMessage() : getMessage() + " [url=" + url + "]";
    }
}

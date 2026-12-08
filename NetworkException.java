
public class NetworkException extends DownloadException {
    private final boolean retryable;

    public NetworkException(String message, Throwable cause, boolean retryable) {
        super(message, null, null, cause);
        this.retryable = retryable;
    }

    public NetworkException(String message, String url, Throwable cause) {
        super(message, url, null, cause);
        this.retryable = true;
    }

    public boolean retryable() { return retryable; }
}

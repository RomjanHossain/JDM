
/** Base domain exception. Carries context so the UI can print useful errors. */
public class DownloadException extends Exception {
    private final String url;
    private final String detail;

    public DownloadException(String message) {
        this(message, null, null, null);
    }

    public DownloadException(String message, Throwable cause) {
        this(message, null, null, cause);
    }

    public DownloadException(String message, String url, String detail, Throwable cause) {
        super(message, cause);
        this.url = url;
        this.detail = detail;
    }

    public String url() { return url; }
    public String detail() { return detail; }

    public String context() {
        StringBuilder sb = new StringBuilder(getMessage());
        if (url != null) sb.append(" [url=").append(url).append(']');
        if (detail != null) sb.append(" [").append(detail).append(']');
        return sb.toString();
    }
}

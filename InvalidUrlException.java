
public class InvalidUrlException extends DownloadException {
    private final String rawUrl;

    public InvalidUrlException(String rawUrl, String reason) {
        super("Invalid URL: " + reason, rawUrl, reason, null);
        this.rawUrl = rawUrl;
    }

    public String rawUrl() { return rawUrl; }
}

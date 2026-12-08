
public class ChecksumMismatchException extends DownloadException {
    private final String expected;
    private final String actual;

    public ChecksumMismatchException(String expected, String actual, String path) {
        super("SHA-256 mismatch: expected " + expected + " but got " + actual,
                null, "path=" + path, null);
        this.expected = expected;
        this.actual = actual;
    }

    public String expected() { return expected; }
    public String actual() { return actual; }
}
